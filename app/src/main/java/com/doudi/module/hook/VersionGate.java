package com.doudi.module.hook;

/**
 * 宿主版本闸门。
 *
 * <p>模块的每个功能都依赖抖音混淆后的类名、字段名和方法签名，换大版本这些映射会整体变化。
 * 所以闸门仍然存在，但分成两档：
 *
 * <ul>
 *   <li><b>实测版本</b>：下面数组里列出的 versionCode，完全放行。</li>
 *   <li><b>同主版本（41.x）的其它小版本</b>：放行，并在日志里标注「未实测」。
 *       41.5.1 / 41.5.2 这种补丁包通常只改资源和少量逻辑，类名映射与 41.5.0 一致；
 *       卡死精确 versionCode 的结果是「换台手机、App 自动更新到 41.5.1，模块整个消失」，
 *       这比「个别功能失效」更难排查，也不是用户能自己解决的。</li>
 * </ul>
 *
 * <p>跨主版本（42.x 及以上）仍然拒绝注入：那时混淆映射整体重排，硬注入只会把宿主改崩。
 */
public final class VersionGate {

    public static final String PKG_AWEME = "com.ss.android.ugc.aweme";
    public static final String PKG_LITE = "com.ss.android.ugc.aweme.lite";
    public static final String PKG_HUOSHAN = "com.ss.android.ugc.live";
    /** 抖音精选版 */
    public static final String PKG_YUMME = "com.ss.android.yumme.video";
    /** 红果免费短剧 */
    public static final String PKG_HONGGUO = "com.phoenix.read";

    /** 41.x 的 versionCode 区间：[410000, 420000)。42.0 起不再自动放行。 */
    private static final long MAJOR_MIN = 410000L;
    private static final long MAJOR_MAX = 420000L;

    /** 正式版：41.3.0 (410301)、41.4.0 (410401)、41.5.0 (410500)。 */
    private static final long[] AWEME = {410301L, 410401L, 410500L};

    /** 极速版：41.4.0 (410400)、41.4.0 补丁版 (410401)、41.5.0 (410500)。 */
    private static final long[] LITE = {410400L, 410401L, 410500L};

    /** 火山版：实测 41.4.0 (410400)、41.4.1 补丁版 (410401)。 */
    private static final long[] HUOSHAN = {410400L, 410401L};

    /** 抖音精选版：实测 41.7.0 (410701)，同属 41.x 混淆映射。 */
    private static final long[] YUMME = {410701L};

    /** 红果免费短剧：实测 7.0.7.32 (70732)、7.5.1.32 (75132)。 */
    private static final long[] HONGGUO = {70732L, 75132L};

    /** 红果 7.x 的 versionCode 区间：[70000, 80000)。 */
    private static final long HG_MIN = 70000L;
    private static final long HG_MAX = 80000L;

    private VersionGate() {
    }

    public static boolean isTarget(String pkg) {
        return PKG_AWEME.equals(pkg) || PKG_LITE.equals(pkg) || PKG_HUOSHAN.equals(pkg)
                || PKG_YUMME.equals(pkg) || PKG_HONGGUO.equals(pkg);
    }

    /** 这个版本的宿主能不能注入。 */
    public static boolean allowed(String pkg, long versionCode) {
        if (probed(pkg, versionCode)) {
            return true;
        }
        if (PKG_HONGGUO.equals(pkg)) {
            // 红果 7.x 内部是同一套代码，小版本补丁不卡死；8.x 起重新确认。
            return versionCode >= HG_MIN && versionCode < HG_MAX;
        }
        // 同主版本宽容放行：41.5.0 与 41.5.1 的混淆映射一致，没必要为了一个补丁号把模块关死。
        return versionCode >= MAJOR_MIN && versionCode < MAJOR_MAX;
    }

    /** 是否是列表里实测过的精确版本（用于日志区分「实测」和「兼容放行」）。 */
    public static boolean probed(String pkg, long versionCode) {
        for (long item : codes(pkg)) {
            if (item == versionCode) {
                return true;
            }
        }
        return false;
    }

    /** 支持列表，用于日志和面板提示。 */
    public static String expected(String pkg) {
        StringBuilder sb = new StringBuilder();
        for (long item : codes(pkg)) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(item);
        }
        sb.append(PKG_HONGGUO.equals(pkg) ? "（及 7.x 其它小版本）" : "（及 41.x 其它小版本）");
        return sb.toString();
    }

    private static long[] codes(String pkg) {
        if (PKG_LITE.equals(pkg)) {
            return LITE;
        }
        if (PKG_HUOSHAN.equals(pkg)) {
            return HUOSHAN;
        }
        if (PKG_YUMME.equals(pkg)) {
            return YUMME;
        }
        if (PKG_HONGGUO.equals(pkg)) {
            return HONGGUO;
        }
        return AWEME;
    }
}
