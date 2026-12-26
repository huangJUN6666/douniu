package com.doudi.module.diag;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 退出原因取证：宿主上次为什么没了，自检里要能直接看到。
 *
 * <p>凭什么能知道：Android 11（API 30）起系统提供
 * {@link ActivityManager#getHistoricalProcessExitReasons}，按进程记录了最近若干次退出
 * 的原因（崩溃 / ANR / 低内存 / 被用户强停 / 被系统回收…）、时间、描述与状态码。
 * 这些是系统侧数据，模块进程被杀之后依然读得到，比「翻 logcat」靠谱得多。
 *
 * <p>怎么用：宿主进程启动时（{@code DouDiModule.onPackageReady}）调一次 {@link #record()}，
 * 后台线程读取并只保留本应用主进程最近 4 条写进配置存储；自检的
 * 「退出原因与卡顿取证」分区再读出来展示。用后台线程 + 重试是因为
 * {@code onPackageReady} 时机很早，宿主 Application 可能还没建好。
 *
 * <p>兜底：Android 11 以下读不到，明确写「不支持」而不是假装正常；
 * 任何异常都只写一行日志，绝不影响模块加载。
 */
public final class ExitReasonRecorder {

    private static final String TAG = "DouDi/ExitReason";
    private static final String PREF_LOG = "selfcheck_exit_log";
    private static final String PREF_AT = "selfcheck_exit_at";
    private static final String PREF_SEVERE_AT = "selfcheck_exit_severe_at";
    private static final int KEEP = 4;
    private static final long RECENT_MS = 24L * 3600L * 1000L;

    private static volatile boolean sStarted;
    private static volatile String sUnavailable = "";

    private ExitReasonRecorder() {
    }

    /** 在宿主进程启动时调用一次；同步返回，实际读取在后台线程。 */
    public static void record() {
        if (sStarted) {
            return;
        }
        synchronized (ExitReasonRecorder.class) {
            if (sStarted) {
                return;
            }
            sStarted = true;
        }
        Thread t = new Thread(() -> {
            // 给宿主 Application / Context 一点初始化时间，最多重试 4 次
            for (int attempt = 0; attempt < 4; attempt++) {
                try {
                    Context ctx = Config.context();
                    if (ctx != null && readAndSave(ctx)) {
                        return;
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(900L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "doudi-exitrec");
        t.setDaemon(true);
        t.start();
    }

    private static boolean readAndSave(Context ctx) {
        if (Build.VERSION.SDK_INT < 30) {
            sUnavailable = "当前 Android " + Build.VERSION.RELEASE + "（API "
                    + Build.VERSION.SDK_INT + "）不支持读取历史退出原因（需要 Android 11+）";
            return true;
        }
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) {
            return false;
        }
        String pkg = ctx.getPackageName();
        List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(pkg, 0, 12);
        if (list == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        long severeAt = 0L;
        int total = 0;
        StringBuilder sb = new StringBuilder();
        for (ApplicationExitInfo info : list) {
            if (info == null) {
                continue;
            }
            String proc = info.getProcessName();
            // 只看主进程：push / sandboxed 等子进程被系统回收是常态，放进来全是噪音
            if (proc != null && !proc.isEmpty() && !pkg.equals(proc)) {
                continue;
            }
            total++;
            if (total > KEEP) {
                continue;
            }
            long ts = info.getTimestamp();
            int reason = info.getReason();
            String label = reasonLabel(reason);
            String desc = info.getDescription();
            StringBuilder line = new StringBuilder();
            line.append(fmt(ts)).append(" [").append(label).append(']');
            if (desc != null && !desc.isEmpty()) {
                line.append(' ').append(clip(desc, 64));
            }
            line.append(" status=").append(info.getStatus());
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line);
            if (isSevere(reason) && now - ts < RECENT_MS) {
                severeAt = Math.max(severeAt, ts);
            }
        }
        if (total > KEEP) {
            sb.append("\n（共 ").append(total).append(" 条，只显示最近 ").append(KEEP).append(" 条）");
        }
        try {
            SharedPreferences p = Config.prefs();
            if (p == null) {
                return false;
            }
            SharedPreferences.Editor e = p.edit()
                    .putString(PREF_LOG, sb.length() == 0 ? "（最近没有主进程退出记录）" : sb.toString())
                    .putLong(PREF_AT, now)
                    .putLong(PREF_SEVERE_AT, severeAt);
            e.apply();
            Logs.add("退出取证：已读取主进程退出记录 " + total + " 条"
                    + (severeAt > 0 ? "（24 小时内有异常退出）" : ""));
            return true;
        } catch (Throwable t) {
            Logs.add("退出取证：写入失败 " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean isSevere(int reason) {
        if (Build.VERSION.SDK_INT < 30) {
            return false;
        }
        return reason == ApplicationExitInfo.REASON_CRASH
                || reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                || reason == ApplicationExitInfo.REASON_ANR
                || reason == ApplicationExitInfo.REASON_LOW_MEMORY;
    }

    private static String reasonLabel(int reason) {
        if (Build.VERSION.SDK_INT < 30) {
            return String.valueOf(reason);
        }
        switch (reason) {
            case ApplicationExitInfo.REASON_EXIT_SELF:
                return "主动退出";
            case ApplicationExitInfo.REASON_SIGNALED:
                return "被信号杀死";
            case ApplicationExitInfo.REASON_LOW_MEMORY:
                return "低内存";
            case ApplicationExitInfo.REASON_CRASH:
                return "Java 崩溃";
            case ApplicationExitInfo.REASON_CRASH_NATIVE:
                return "Native 崩溃";
            case ApplicationExitInfo.REASON_ANR:
                return "ANR";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED:
                return "依赖进程死亡";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE:
                return "初始化失败";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE:
                return "权限变更";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE:
                return "资源占用超限";
            case ApplicationExitInfo.REASON_USER_REQUESTED:
                return "用户强停";
            case ApplicationExitInfo.REASON_USER_STOPPED:
                return "用户停止";
            case ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE:
                return "包状态变更";
            case ApplicationExitInfo.REASON_PACKAGE_UPDATED:
                return "应用更新";
            case ApplicationExitInfo.REASON_OTHER:
                return "其他";
            default:
                return "未知(" + reason + ")";
        }
    }

    /** 已记录的历史退出文本，没有则空串。 */
    public static String logText() {
        try {
            SharedPreferences p = Config.prefs();
            String s = p == null ? "" : p.getString(PREF_LOG, "");
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 近 24 小时是否有崩溃 / ANR / 低内存退出记录。 */
    public static boolean recentSevere() {
        try {
            SharedPreferences p = Config.prefs();
            if (p == null) {
                return false;
            }
            long at = p.getLong(PREF_SEVERE_AT, 0L);
            return at > 0 && System.currentTimeMillis() - at < RECENT_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 没有记录时展示的说明。 */
    public static String unavailableReason() {
        String u = sUnavailable;
        if (u != null && !u.isEmpty()) {
            return u;
        }
        return "尚无历史退出记录（本次启动已登记；宿主下次退出 / 被杀后会出现在这里）";
    }

    private static String fmt(long ts) {
        try {
            return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(ts));
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ').trim();
        return one.length() > max ? one.substring(0, max) + "…" : one;
    }
}
