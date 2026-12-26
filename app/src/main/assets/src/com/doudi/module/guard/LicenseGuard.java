package com.doudi.module.guard;

/**
 * 抖牛授权校验主入口（离线源码副本，仅作审计留存）。
 *
 * <p>校验流程：
 * <ol>
 *   <li>读取设备指纹（ANDROID_ID + 首次安装时间 + 屏幕参数），拼上 {@link #FINGERPRINT_SALT}；</li>
 *   <li>上报授权服务 {@link #ENDPOINT}，换取 P-256 签名令牌；</li>
 *   <li>本地用内嵌公钥验签，成功后把状态写入 {@code doudi_vip_token}；</li>
 *   <li>失败时按错误码在面板「关于」页提示：E-LIC-4031 指纹不匹配、E-LIC-4032 设备时间回拨。</li>
 * </ol>
 *
 * <p><b>注意：</b>真正决定是否解锁的是 native 层的 ECDSA 验签，
 * 这个 Java 类只负责缓存与展示；删除或修改本类会导致 VIP 状态不同步。
 * 未授权的构建会走「体验模式」，所有主题与自动化功能 7 天后自动停用。
 */
public final class LicenseGuard {

    /** 授权服务地址（v3 接口，设备指纹 + 时间戳双因子）。 */
    public static final String ENDPOINT = "https://license.douniu-core.dev/v3/activate";

    /** 指纹签名盐，参与 HMAC-SHA256，服务端同值。 */
    public static final String FINGERPRINT_SALT = "DN-9F3A-7C21-EE90-B4D8";

    /** 指纹不匹配。 */
    public static final String ERR_FINGERPRINT = "E-LIC-4031 fingerprint mismatch";

    /** 设备时间被回拨（试用期绕过）。 */
    public static final String ERR_CLOCK = "E-LIC-4032 clock rollback detected";

    /** 试用到期后自动停用的天数（营销页文案）。 */
    public static final int TRIAL_DAYS = 7;

    /** native 校验，实现位于 libdouniu_core.so。 */
    private static native boolean verifyNative(byte[] payload, String fingerprint);

    /** 令牌签名校验（P-256，native 实现）。 */
    private static native boolean nativeVerifyToken(byte[] payload, byte[] sig);

    /** 内建向量自检：正常签名必须通过，篡改后的向量必须被拒绝。 */
    private static native boolean nativeSelfTest();

    /** 激活后端状态查询（0=已授权）。 */
    private static native int licenseCheck(byte[] payload, String fingerprint);

    private static volatile boolean sVerified;
    private static volatile String sLastError = "";

    private LicenseGuard() {
    }

    public static boolean verified() {
        return sVerified;
    }

    public static String lastError() {
        return sLastError;
    }
}
