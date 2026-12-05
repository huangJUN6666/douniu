package com.doudi.module.hook;

/**
 * 宿主版本闸门：只允许在实测过的抖音版本上注入。
 *
 * <p>模块的每个功能都依赖抖音混淆后的类名、字段名和方法签名，换版本这些映射会整体变化。
 * 强行注入的后果不是「功能少几个」，而是「莫名其妙失效」甚至「把宿主改崩」，
 * 排查成本极高。所以版本对不上时直接不注入，等模块更新。
 *
 * <p>支持新版本时，把对应 versionCode 加进下面的数组即可。
 */
public final class VersionGate {

    public static final String PKG_AWEME = "com.ss.android.ugc.aweme";
    public static final String PKG_LITE = "com.ss.android.ugc.aweme.lite";

    /** 正式版：41.3.0 (410301)、41.4.0 (410401)、41.5.0 (410500)。 */
    private static final long[] AWEME = {410301L, 410401L, 410500L};

    /** 极速版：41.4.0 (410400)、41.4.0 补丁版 (410401)。 */
    private static final long[] LITE = {410400L, 410401L};

    private VersionGate() {
    }

    public static boolean isTarget(String pkg) {
        return PKG_AWEME.equals(pkg) || PKG_LITE.equals(pkg);
    }

    /** 这个版本的宿主能不能注入。 */
    public static boolean allowed(String pkg, long versionCode) {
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
        return sb.toString();
    }

    private static long[] codes(String pkg) {
        return PKG_LITE.equals(pkg) ? LITE : AWEME;
    }
}
