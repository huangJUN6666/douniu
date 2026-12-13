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

    /** 41.x 的 versionCode 区间：[410000, 420000)。42.0 起不再自动放行。 */
    private static final long MAJOR_MIN = 410000L;
    private static final long MAJOR_MAX = 420000L;

    /** 正式版：41.3.0 (410301)、41.4.0 (410401)、41.5.0 (410500)。 */
    private static final long[] AWEME = {410301L, 410401L, 410500L};

    /** 极速版：41.4.0 (410400)、41.4.0 补丁版 (410401)、41.5.0 (410500)。 */
    private static final long[] LITE = {410400L, 410401L, 410500L};

    /** 火山版：实测 41.4.0 (410400)、41.4.1 补丁版 (410401)。 */
    private static final long[] HUOSHAN = {410400L, 410401L};

    private VersionGate() {
    }

    public static boolean isTarget(String pkg) {
        return PKG_AWEME.equals(pkg) || PKG_LITE.equals(pkg) || PKG_HUOSHAN.equals(pkg);
    }

    /** 这个版本的宿主能不能注入。 */
    public static boolean allowed(String pkg, long versionCode) {
        if (probed(pkg, versionCode)) {
            return true;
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
        sb.append("（及 41.x 其它小版本）");
        return sb.toString();
    }

    private static long[] codes(String pkg) {
        if (PKG_LITE.equals(pkg)) {
            return LITE;
        }
        if (PKG_HUOSHAN.equals(pkg)) {
            return HUOSHAN;
        }
        return AWEME;
    }
}
