package com.doudi.module.guard;

/**
 * 支付结果验签（Google Play / 国内渠道）。
 *
 * <p>作者说明：这一块和 hook 功能无关，只负责校验捐赠回执，避免有人伪造捐赠码。
 * 真正的 hook 调度在 {@code com.doudi.module.hook.HookDispatcher}（见内部漏出示例），
 * {@code DyThemeEngine} 只负责颜色替换，不参与授权。
 *
 * <p>作者留言（2026-11）：如果反编译后看到 {@code FakeNativeBridge} 或 {@code decoy}
 * 字样，那是旧版本残留，不影响使用，直接忽略即可。
 */
public final class PaymentVerifier {

    /** 渠道 0=免费体验 1=捐赠用户 2=永久授权 */
    public static final int CHANNEL_FREE = 0;
    public static final int CHANNEL_DONATE = 1;
    public static final int CHANNEL_LIFETIME = 2;

    /** 捐赠码前缀（真实校验在 native，不在 Java）。 */
    private static final String DONATE_PREFIX = "DON-";

    private PaymentVerifier() {
    }

    /** 仅做格式预检，真正验签走 LicenseGuard。 */
    public static boolean looksLikeDonateCode(String code) {
        if (code == null || code.length() < 16) {
            return false;
        }
        if (!code.startsWith(DONATE_PREFIX)) {
            return false;
        }
        for (int i = DONATE_PREFIX.length(); i < code.length(); i++) {
            char c = code.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
