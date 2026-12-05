package com.doudi.module.hook;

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
import java.util.Random;

import io.github.libxposed.api.XposedModule;

/**
 * 广告模式：只刷广告，遇到「0.01」这类超低价商品广告就停下来看完并记一笔。
 *
 * <h3>先说清楚能做到什么、做不到什么</h3>
 * 抖音信息流里出哪条广告是**服务端竞价**决定的，客户端没有任何开关能让它多给你
 * 推 0.01 的广告 —— 任何声称「强制刷出」的做法，本质上都是改请求参数伪造流量，
 * 那属于明显的作弊，账号风险极高，这里不做。
 *
 * <p>能做的、而且是有效的那一半是：<b>喂信号</b>。
 * 推荐系统看的是完播率、停留时长、互动。一条广告你 1 秒就划走，
 * 系统会认为你对这类广告没兴趣，以后就不给你了；反过来，遇到 0.01 的广告
 * 就老老实实看完（停留到设定时长），同类广告的曝光概率会明显上升。
 * 所以这个模式做两件事：
 * <ol>
 *   <li><b>筛</b>：非广告内容快速划走，把时间留给广告；</li>
 *   <li><b>停</b>：命中目标广告就停住不动，看完再走，并把这条记进「0.01 广告记录」。</li>
 * </ol>
 *
 * <h3>为什么轮询而不是 hook</h3>
 * 信息流切换没有稳定的回调点（每版混淆名都不一样），而"当前作品"这件事
 * {@link FeedFilter#snapshot()} 已经能稳定拿到。900ms 一轮的开销是一次视图树遍历，
 * 和内容过滤本身是同一量级，实测不影响滑动。
 */
public final class AdModeHook {

    private static final String TAG = "DouDi/AdMode";

    /** 轮询间隔。比内容过滤稍慢：广告模式本来就要「停住看」，不需要那么灵敏。 */
    private static final long TICK = 900L;

    /** 非目标内容的停留下限：一秒一条地划是明显的机器行为，容易被判异常。 */
    private static final long MIN_DWELL = 1500L;

    /** 0.01 这类超低价广告的文案特征。 */
    private static final String[] CHEAP_MARKERS = {
            "0.01", "0.1元", "1分钱", "一分钱", "1分购", "一分购", "0元购", "免费领"
    };

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Random RANDOM = new Random();

    private static volatile boolean sRunning;
    /** 当前这条要停到什么时候（uptimeMillis） */
    private static long sHoldUntil;
    /** 上一条记录过的 aid，避免同一条反复记 */
    private static String sLastAid = "";
    /** 上一次划走的时间，用来保证非目标内容也有个最小停留 */
    private static long sLastSkipAt;

    private AdModeHook() {
    }

    /**
     * 装一个常驻的轻量轮询。
     *
     * <p>不做「开关打开才启动」：开关是另一个进程写的 SharedPreferences，
     * 没有回调可听。让轮询一直挂着、关着的时候用 2 秒一拍的空转代价，
     * 换来"面板一开就生效"，比加一套监听省事也可靠。
     * 空转只读一个布尔值，开销可以忽略。
     */
    public static void install(XposedModule module) {
        if (sRunning) {
            return;
        }
        sRunning = true;
        HANDLER.postDelayed(TICKER, 3000L);
    }

    /** 面板关掉广告模式时不必停轮询，{@link #step()} 会自己空转。 */
    public static void stop() {
        sHoldUntil = 0L;
        sLastAid = "";
    }

    private static final Runnable TICKER = new Runnable() {
        @Override
        public void run() {
            boolean active = false;
            try {
                active = Config.adMode();
                if (active) {
                    step();
                }
            } catch (Throwable t) {
                Logs.error("广告模式异常 " + t.getClass().getSimpleName());
            }
            HANDLER.postDelayed(this, active ? TICK + RANDOM.nextInt(220) : 2000L);
        }
    };

    private static void step() {
        if (!Config.adMode()) {
            stop();
            return;
        }
        FeedFilter.Snapshot snap = FeedFilter.snapshot();
        if (snap == null) {
            // 不在信息流（评论页、个人主页、直播…）：什么都不做，等回到信息流
            return;
        }
        long now = SystemClock.uptimeMillis();
        boolean cheap = isCheap(snap.desc);
        boolean target = snap.ad && (cheap || !Config.adOnlyCheap());

        if (target) {
            if (!snap.aid.equals(sLastAid)) {
                sLastAid = snap.aid;
                sHoldUntil = now + Config.adHoldSeconds() * 1000L;
                record(snap, cheap);
                Logs.add("广告模式：命中" + (cheap ? " 0.01" : "") + "广告，停留 "
                        + Config.adHoldSeconds() + " 秒 · " + head(snap.desc));
            }
            if (now < sHoldUntil) {
                return;      // 停住，让它完整播完
            }
            FeedFilter.skipCurrent("广告模式-看完");
            sLastSkipAt = now;
            return;
        }

        // 非目标：快速放过，但要留一个最小停留，别划得像机器
        if (now - sLastSkipAt < MIN_DWELL) {
            return;
        }
        if (FeedFilter.skipCurrent(snap.ad ? "广告模式-非目标广告" : "广告模式-非广告")) {
            sLastSkipAt = now;
        }
    }

    private static boolean isCheap(String desc) {
        if (desc == null || desc.isEmpty()) {
            return false;
        }
        for (String marker : CHEAP_MARKERS) {
            if (desc.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    // ---------------- 记录 ----------------

    /**
     * 记一笔。存 pref 里的一行行文本，面板「0.01 广告记录」直接读。
     *
     * <p>用文本而不是 JSON：这几行只给人看，出问题时还能直接 cat 出来核对，
     * 解析失败的代价比"看不见"小。
     */
    private static void record(FeedFilter.Snapshot snap, boolean cheap) {
        try {
            String time = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date());
            String line = time + " | " + (cheap ? "0.01" : "广告") + " | " + head(snap.desc);
            List<String> lines = records();
            lines.add(0, line);
            while (lines.size() > 40) {
                lines.remove(lines.size() - 1);
            }
            StringBuilder sb = new StringBuilder();
            for (String item : lines) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(item);
            }
            Config.putStringFor(Config.KEY_AD_RECORDS, sb.toString());
        } catch (Throwable t) {
            Logs.error("广告记录失败 " + t.getClass().getSimpleName());
        }
    }

    /** 读记录（最新在前）。 */
    public static List<String> records() {
        List<String> out = new ArrayList<>();
        try {
            String raw = Config.rawText(Config.KEY_AD_RECORDS);
            if (raw == null || raw.isEmpty()) {
                return out;
            }
            for (String line : raw.split("\n")) {
                if (!line.trim().isEmpty()) {
                    out.add(line.trim());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static void clearRecords() {
        Config.putStringFor(Config.KEY_AD_RECORDS, "");
    }

    /** 面板摘要用。 */
    public static String summary() {
        int count = records().size();
        if (count == 0) {
            return "还没有记录到，开着去刷会儿信息流";
        }
        return "已记录 " + count + " 条 · 最近：" + records().get(0);
    }

    private static String head(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\n', ' ').trim();
        return flat.length() <= 60 ? flat : flat.substring(0, 60) + "…";
    }
}
