package com.doudi.module.diag;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 主线程看门狗：主线程卡住超过阈值时抓下堆栈，进程被杀以后自检里还能看到。
 *
 * <p>原理：主线程上每 500ms 打一次心跳（一个 Handler 自循环），独立守护线程
 * 每 500ms 看一次「距上次心跳过了多久」。主线程被长任务 / 锁 / 同步 IO 卡住时心跳
 * 停摆，间隔就会超过阈值，此时从守护线程调用 {@code mainThread.getStackTrace()}
 * 拿到主线程当下的调用栈，写进配置存储（只保留最近 3 条，每条截断到 ~900 字符）。
 *
 * <p>为什么这样做：宿主 ANR / 卡死时模块进程往往一起没了，内存日志留不下来；
 * 把「当时主线程在干什么」落盘，自检的「退出原因与卡顿取证」分区才能给出证据。
 *
 * <p>开销：主线程每 500ms 一次空 Runnable（微秒级），守护线程每 500ms 读两个
 * volatile 字段后 sleep；未卡顿时不抓栈、不写盘、不打日志。
 */
public final class MainThreadWatchdog {

    private static final String TAG = "DouDi/Watchdog";
    private static final long BEAT_MS = 500L;
    private static final long WARN_MS = 2500L;
    private static final long SLOW_MS = 8000L;
    private static final long COOLDOWN_MS = 15000L;
    private static final long RECENT_MS = 24L * 3600L * 1000L;
    private static final int KEEP = 3;
    private static final int MAX_FRAMES = 10;
    private static final int MAX_EVENT_CHARS = 900;

    private static final String PREF_EVENTS = "selfcheck_watchdog_events";
    private static final String PREF_SLOW_AT = "selfcheck_watchdog_slow8_at";
    private static final char SEP = '\u001F';

    private static volatile boolean sInstalled;
    private static volatile long sStartedAt;
    private static volatile long sLastBeat;
    private static volatile long sMaxGap;
    private static volatile long sLastWarnAt;
    private static volatile int sBeats;

    private static Handler sMain;
    private static Runnable sBeat;

    private static final Object LOCK = new Object();
    private static final List<String> EVENTS = new ArrayList<>();

    private MainThreadWatchdog() {
    }

    /** 宿主进程启动时调用一次（可在任意线程调用，会切到主线程挂心跳）。 */
    public static void install() {
        if (sInstalled) {
            return;
        }
        Looper main = Looper.getMainLooper();
        if (main == null) {
            return;
        }
        if (Looper.myLooper() != main) {
            new Handler(main).post(MainThreadWatchdog::install);
            return;
        }
        synchronized (MainThreadWatchdog.class) {
            if (sInstalled) {
                return;
            }
            sInstalled = true;
        }
        sStartedAt = SystemClock.uptimeMillis();
        sLastBeat = sStartedAt;
        sMaxGap = 0L;
        sLastWarnAt = 0L;
        sBeats = 0;
        sMain = new Handler(main);
        sBeat = new Runnable() {
            @Override
            public void run() {
                sBeats++;
                sLastBeat = SystemClock.uptimeMillis();
                if (sMain != null) {
                    sMain.postDelayed(this, BEAT_MS);
                }
            }
        };
        sMain.postDelayed(sBeat, BEAT_MS);

        Thread t = new Thread(MainThreadWatchdog::loop, "doudi-watchdog");
        t.setDaemon(true);
        t.start();
        Logs.add("看门狗：已启动（主线程心跳 " + BEAT_MS + "ms · 超时阈值 " + WARN_MS + "ms）");
    }

    private static void loop() {
        for (;;) {
            try {
                Thread.sleep(BEAT_MS);
            } catch (InterruptedException e) {
                return;
            }
            try {
                long now = SystemClock.uptimeMillis();
                long gap = now - sLastBeat;
                if (gap > sMaxGap) {
                    sMaxGap = gap;
                }
                if (gap >= WARN_MS && now - sLastWarnAt >= COOLDOWN_MS) {
                    sLastWarnAt = now;
                    capture(gap);
                }
            } catch (Throwable t) {
                // 看门狗自身绝不能把宿主带崩
                Logs.add("看门狗：采样异常 " + t.getClass().getSimpleName());
            }
        }
    }

    private static void capture(long gapMs) {
        long wall = System.currentTimeMillis();
        String event;
        try {
            Thread mainThread = Looper.getMainLooper().getThread();
            StackTraceElement[] st = mainThread == null ? null : mainThread.getStackTrace();
            StringBuilder sb = new StringBuilder(512);
            sb.append(fmt(wall)).append(" 主线程阻塞约 ").append(dur(gapMs));
            int n = 0;
            if (st != null) {
                for (StackTraceElement e : st) {
                    if (e == null) {
                        continue;
                    }
                    if (e.getClassName().contains("doudi-watchdog")) {
                        continue;
                    }
                    sb.append("\n  at ").append(e.getClassName()).append('.')
                            .append(e.getMethodName());
                    if (e.getFileName() != null) {
                        sb.append('(').append(e.getFileName());
                        if (e.getLineNumber() >= 0) {
                            sb.append(':').append(e.getLineNumber());
                        }
                        sb.append(')');
                    }
                    if (++n >= MAX_FRAMES) {
                        break;
                    }
                }
            }
            event = sb.toString();
        } catch (Throwable t) {
            event = fmt(wall) + " 主线程阻塞约 " + dur(gapMs) + "（抓堆栈失败："
                    + t.getClass().getSimpleName() + "）";
        }
        if (event.length() > MAX_EVENT_CHARS) {
            event = event.substring(0, MAX_EVENT_CHARS) + "…";
        }
        synchronized (LOCK) {
            EVENTS.add(0, event);
            while (EVENTS.size() > KEEP) {
                EVENTS.remove(EVENTS.size() - 1);
            }
            saveLocked(gapMs >= SLOW_MS ? wall : 0L);
        }
        String firstLine = event;
        int nl = event.indexOf('\n');
        if (nl > 0) {
            firstLine = event.substring(0, nl);
        }
        Logs.add("看门狗：" + firstLine);
    }

    private static void saveLocked(long slowWall) {
        try {
            SharedPreferences p = Config.prefs();
            if (p == null) {
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (String e : EVENTS) {
                if (sb.length() > 0) {
                    sb.append(SEP);
                }
                sb.append(e);
            }
            SharedPreferences.Editor ed = p.edit().putString(PREF_EVENTS, sb.toString());
            if (slowWall > 0L) {
                ed.putLong(PREF_SLOW_AT, slowWall);
            }
            ed.apply();
        } catch (Throwable ignored) {
        }
    }

    private static List<String> eventsSnapshot() {
        synchronized (LOCK) {
            if (!EVENTS.isEmpty()) {
                return new ArrayList<>(EVENTS);
            }
        }
        List<String> out = new ArrayList<>();
        try {
            SharedPreferences p = Config.prefs();
            String raw = p == null ? "" : p.getString(PREF_EVENTS, "");
            if (raw == null || raw.isEmpty()) {
                return out;
            }
            int start = 0;
            for (int i = 0; i <= raw.length(); i++) {
                if (i == raw.length() || raw.charAt(i) == SEP) {
                    if (i > start) {
                        out.add(raw.substring(start, i));
                    }
                    start = i + 1;
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 看门狗是否已启动。 */
    public static boolean isInstalled() {
        return sInstalled;
    }

    /** 近 24 小时是否出现过 ≥5 秒的主线程卡顿。 */
    public static boolean recentSlow() {
        try {
            SharedPreferences p = Config.prefs();
            if (p == null) {
                return false;
            }
            long at = p.getLong(PREF_SLOW_AT, 0L);
            return at > 0L && System.currentTimeMillis() - at < RECENT_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 给自检用的一句话摘要 + 最近抓到的堆栈。 */
    public static String summaryText() {
        StringBuilder sb = new StringBuilder();
        if (sInstalled) {
            long up = SystemClock.uptimeMillis() - sStartedAt;
            sb.append("本次已监控 ").append(dur(up))
                    .append(" · 心跳 ").append(sBeats).append(" 次")
                    .append(" · 最长心跳间隔 ").append(sMaxGap).append("ms");
        } else {
            sb.append("看门狗未启动（模块可能还没走到安装流程）");
        }
        List<String> evs = eventsSnapshot();
        if (evs.isEmpty()) {
            sb.append(" · 暂未捕获到 ≥").append(WARN_MS).append("ms 的主线程卡顿");
        } else {
            sb.append(" · 已抓到 ").append(evs.size()).append(" 次卡顿：");
            int n = 0;
            for (String e : evs) {
                if (n++ >= 2) {
                    break;
                }
                sb.append('\n').append(e);
            }
        }
        return sb.toString();
    }

    private static String fmt(long wall) {
        try {
            return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date(wall));
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String dur(long ms) {
        if (ms < 1000L) {
            return ms + "ms";
        }
        return String.format(Locale.US, "%.1fs", ms / 1000.0);
    }
}
