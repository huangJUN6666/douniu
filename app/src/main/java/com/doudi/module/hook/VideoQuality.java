package com.doudi.module.hook;

import android.os.SystemClock;

import com.doudi.module.Config;
import com.doudi.module.diag.SelfCheck;
import com.doudi.module.util.Logs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 固定清晰度：让每个视频都按选定的画质档位起播，不随网络自动升降。
 *
 * <h3>为什么在模型层做，而不是 hook 播放器内部</h3>
 * 抖音的播放器和预加载器都会去读 {@code SimVideoUrlModel} 上的码率候选列表，
 * 按列表顺序挑第一条能用的流。列表本身来自服务端，是一个带 {@code gearName} /
 * {@code qualityType} / {@code bitRate} / {@code playAddr} 的对象数组。
 * 我们不碰播放器、不改网络请求，只在这个列表被取走时把目标档位排到第一位：
 * 预加载最先抓到的就是它，起播读到的也是它，两头天然对齐，不会出现
 * 「预加载缓存的是低清、起播命中不了、切流黑屏」。
 *
 * <h3>怎么认档位</h3>
 * 优先读 {@code playAddr.width/height}（真实分辨率），没有就从
 * {@code gearName} / {@code bitrateFormat} 里的数字猜。目标档位取「短边不超过目标
 * 的最大一档」，同分辨率挑码率最高的；没有低于目标的档位就选最接近的，至少不会
 * 因为选了 4K 反而去播一个不存在的档。原画模式直接按短边、码率、总像素取最大。
 *
 * <h3>版本变化兜底</h3>
 * 类名和字段名都是 41.3 实测的明文名，但即使某个版本改了：
 * 类找不到、方法挂不上、字段读不到，都只写一条日志然后原样返回候选列表，
 * 不会让视频播不出来。列表元素类型不对（音频码率 / 子媒体）直接放行。
 */
public final class VideoQuality {

    private static final String TAG = "DouDi/VideoQuality";
    /** 自检运行回执 id */
    private static final String LIVE_ID = "quality";

    /** 选项 id（顺序即面板里的展示顺序，第一个是默认值）。 */
    public static final String[] IDS = {
            "auto", "360p", "480p", "540p", "720p", "1080p", "2k", "4k", "origin"
    };
    public static final String[] NAMES = {
            "自动（不锁定）", "360P 流畅", "480P 标清", "540P 标清+",
            "720P 高清", "1080P 超清", "2K 超清", "4K 极清", "原画（最高码率）"
    };
    public static final String[] DESCS = {
            "抖音自己按网络和机型决定，不做任何干预",
            "最省流量；没有 360P 时自动选最接近的低档",
            "省流模式；没有 480P 时选最接近的档位",
            "介于标清与高清之间；没有 540P 时选最接近的档位",
            "大多数视频都有 720P，流量和画质比较均衡",
            "默认推荐；没有 1080P 时退到最高可用档",
            "短边 1440P；没有 2K 的视频用 1080P 顶格码率",
            "短边 2160P；没有 4K 的视频用最高可用档",
            "不设分辨率上限，挑分辨率与码率最高的原画流"
    };

    private static final String MODEL_CLASS =
            "com.ss.android.ugc.playerkit.simapicommon.model.SimVideoUrlModel";

    private static volatile boolean sInstalled;

    /* 配置缓存：码率列表在起播/预加载时会被取多次，不能每次翻 prefs。 */
    private static volatile long sCfgAt;
    private static volatile String sCfgId = "auto";
    /** 0 关闭；-1 原画；其余为短边像素目标（360 / 480 / ... / 2160）。 */
    private static volatile int sTargetShort;
    private static final long CFG_TTL_MS = 600L;

    private static volatile long sLastLogAt;
    private static volatile String sLastLogSig = "";

    private VideoQuality() {
    }

    public static String nameOf(String id) {
        if (id != null) {
            for (int i = 0; i < IDS.length; i++) {
                if (IDS[i].equals(id)) {
                    return NAMES[i];
                }
            }
        }
        return NAMES[0];
    }

    public static void install(XposedModule module, ClassLoader loader) {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        SelfCheck.watch(LIVE_ID, "固定清晰度", "固定清晰度",
                () -> Features.on(Features.QUALITY)
                        && !"auto".equalsIgnoreCase(Config.text(Config.KEY_VIDEO_QUALITY, "auto")),
                null);
        try {
            Class<?> model = Class.forName(MODEL_CLASS, false, loader);
            int hooked = 0;
            for (Method m : model.getDeclaredMethods()) {
                if (m.getParameterCount() != 0) {
                    continue;
                }
                if (!List.class.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) {
                    continue;
                }
                try {
                    module.hook(m).intercept((XposedInterface.Chain chain) -> {
                        Object result = chain.proceed();
                        if (!(result instanceof List)) {
                            return result;
                        }
                        try {
                            return reorder((List<?>) result);
                        } catch (Throwable t) {
                            return result;
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {
                    // 单个方法挂不上不影响其他入口。
                }
            }
            if (hooked > 0) {
                SelfCheck.clearIssue(LIVE_ID);
            } else {
                SelfCheck.issue(LIVE_ID, "找到码率模型但没有可挂接的候选列表方法，本版本未生效");
            }
            Logs.add("固定清晰度：已挂接码率模型 " + hooked + " 个列表入口（当前="
                    + nameOf(Config.text(Config.KEY_VIDEO_QUALITY, "auto")) + "）");
        } catch (Throwable t) {
            SelfCheck.issue(LIVE_ID, "未找到宿主码率模型 " + MODEL_CLASS + "（"
                    + t.getClass().getSimpleName() + "），本版本跳过");
            Logs.add("固定清晰度：未找到宿主码率模型（" + t.getClass().getSimpleName()
                    + "），本版本跳过，不影响正常播放");
        }
    }

    /** 把配置读成缓存，600ms 内的重复调用直接用旧值。 */
    private static void refreshCfg() {
        long now = SystemClock.uptimeMillis();
        if (sCfgAt != 0L && now - sCfgAt < CFG_TTL_MS) {
            return;
        }
        sCfgAt = now;
        String id = Config.text(Config.KEY_VIDEO_QUALITY, "auto");
        if (id == null) {
            id = "auto";
        }
        id = id.trim().toLowerCase(Locale.US);
        sCfgId = id;
        sTargetShort = targetShortOf(id);
    }

    private static int targetShortOf(String id) {
        switch (id) {
            case "360p":
                return 360;
            case "480p":
                return 480;
            case "540p":
                return 540;
            case "720p":
                return 720;
            case "1080p":
            case "1080":
                return 1080;
            case "2k":
            case "1440p":
                return 1440;
            case "4k":
            case "2160p":
                return 2160;
            case "origin":
                return -1;
            case "auto":
            default:
                return 0;
        }
    }

    /** 候选列表重新排序：目标档位放第一位，其余保持原顺序。 */
    private static List<?> reorder(List<?> src) {
        refreshCfg();
        if (sTargetShort == 0 || src == null || src.size() < 2) {
            return src;
        }
        List<RateInfo> infos = new ArrayList<>(src.size());
        for (int i = 0; i < src.size(); i++) {
            Object raw = src.get(i);
            RateInfo info = RateInfo.of(raw);
            if (info == null) {
                // 不是视频码率列表（音频码率 / 子媒体）：原样放行。
                return src;
            }
            infos.add(info);
        }
        RateInfo best = null;
        for (RateInfo info : infos) {
            if (best == null || better(info, best)) {
                best = info;
            }
        }
        if (best == null || src.get(0) == best.raw) {
            return src;
        }
        List<Object> out = new ArrayList<>(src.size());
        out.add(best.raw);
        for (int i = 0; i < src.size(); i++) {
            Object raw = src.get(i);
            if (raw != best.raw) {
                out.add(raw);
            }
        }
        long now = SystemClock.uptimeMillis();
        String sig = sCfgId + "|" + best.shortSide + "|" + best.bitRate;
        if (!sig.equals(sLastLogSig) || now - sLastLogAt > 4000L) {
            sLastLogSig = sig;
            sLastLogAt = now;
            SelfCheck.hit(LIVE_ID, "目标 " + nameOf(sCfgId) + " → 优先 "
                    + (best.shortSide > 0 ? best.shortSide + "p" : "未知分辨率"));
            Logs.add("固定清晰度：目标 " + nameOf(sCfgId)
                    + " → 优先 " + (best.shortSide > 0 ? best.shortSide + "p" : "未知分辨率")
                    + "/" + (best.bitRate / 1000) + "kbps  (候选 " + src.size() + " 档)");
        }
        return out;
    }

    /** a 是否比 b 更该排在前面。 */
    private static boolean better(RateInfo a, RateInfo b) {
        int target = sTargetShort;
        if (target > 0) {
            boolean ea = a.shortSide > 0 && a.shortSide <= target;
            boolean eb = b.shortSide > 0 && b.shortSide <= target;
            if (ea != eb) {
                return ea;
            }
            if (ea) {
                if (a.shortSide != b.shortSide) {
                    return a.shortSide > b.shortSide;
                }
                return a.bitRate > b.bitRate;
            }
            // 都比目标高或分辨率未知：选最接近目标的（未知排最后）。
            int sa = a.shortSide > 0 ? a.shortSide : Integer.MAX_VALUE;
            int sb = b.shortSide > 0 ? b.shortSide : Integer.MAX_VALUE;
            if (sa != sb) {
                return sa < sb;
            }
            return a.bitRate > b.bitRate;
        }
        // 原画：分辨率优先，其次码率，再其次总像素。
        if (a.shortSide != b.shortSide) {
            return a.shortSide > b.shortSide;
        }
        if (a.bitRate != b.bitRate) {
            return a.bitRate > b.bitRate;
        }
        return a.pixels > b.pixels;
    }

    /** 一条码率候选的只读摘要。 */
    private static final class RateInfo {
        final Object raw;
        final int shortSide;
        final int pixels;
        final int bitRate;

        RateInfo(Object raw, int width, int height, int bitRate) {
            this.raw = raw;
            this.shortSide = width > 0 && height > 0 ? Math.min(width, height) : 0;
            this.pixels = width > 0 && height > 0 ? width * height : 0;
            this.bitRate = bitRate;
        }

        /** 读不出来返回 null —— 说明这个元素不是视频码率档，调用方会原样放行。 */
        static RateInfo of(Object o) {
            if (o == null) {
                return null;
            }
            try {
                if (!hasField(o, "bitRate")) {
                    return null;
                }
                if (!hasField(o, "playAddr") && !hasField(o, "playAddrBytevc1")
                        && !hasField(o, "gearName") && !hasField(o, "qualityType")) {
                    return null;
                }
                Object play = field(o, "playAddr");
                int w = intField(play, "width");
                int h = intField(play, "height");
                if (w <= 0 || h <= 0) {
                    Object play2 = field(o, "playAddrBytevc1");
                    w = intField(play2, "width");
                    h = intField(play2, "height");
                }
                if (w <= 0 || h <= 0) {
                    String label = str(field(o, "gearName")) + " " + str(field(o, "bitrateFormat"));
                    int guess = parseGear(label);
                    if (guess > 0) {
                        w = guess;
                        h = guess;
                    }
                }
                int br = intField(o, "bitRate");
                return new RateInfo(o, w, h, br);
            } catch (Throwable t) {
                return null;
            }
        }
    }

    private static int parseGear(String label) {
        if (label == null) {
            return 0;
        }
        String s = label.toLowerCase(Locale.US);
        if (s.contains("4k") || s.contains("2160")) {
            return 2160;
        }
        if (s.contains("2k") || s.contains("1440")) {
            return 1440;
        }
        if (s.contains("1080")) {
            return 1080;
        }
        if (s.contains("720")) {
            return 720;
        }
        if (s.contains("540")) {
            return 540;
        }
        if (s.contains("480")) {
            return 480;
        }
        if (s.contains("360")) {
            return 360;
        }
        return 0;
    }

    private static boolean hasField(Object target, String name) {
        if (target == null) {
            return false;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                c.getDeclaredField(name);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static Object field(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static int intField(Object target, String name) {
        Object v = field(target, name);
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
