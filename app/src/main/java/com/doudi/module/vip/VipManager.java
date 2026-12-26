package com.doudi.module.vip;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;

import com.doudi.module.Config;
import com.doudi.module.DouDiModule;
import com.doudi.module.hook.HongguoUser;
import com.doudi.module.hook.HostGate;
import com.doudi.module.hook.HostUser;
import com.doudi.module.util.Logs;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 捐赠 / VIP 授权（走 Cloudflare Worker 后台，见 {@code cloudflare/worker.js}）。
 *
 * <p>流程：
 * <ol>
 *   <li>用户在捐赠页扫码付款，把微信 / 支付宝账单里的订单号填进来；</li>
 *   <li>{@link #apply} 把「订单号 + 当前抖音号 + 昵称」提交到后台，状态 pending（待审核）；</li>
 *   <li>作者在自己的「抖牛审核」App 里核对到账，点通过 / 拒绝；</li>
 *   <li>{@link #queryStatus} 轮询到 approved 后，把到期时间与抖音号写进宿主 SharedPreferences；</li>
 *   <li>{@link #isVip(Context)} 每次判定都要求「绑定抖音号 == 当前登录抖音号」且未过期，
 *       所以换账号后自动失效，换回原账号恢复。</li>
 * </ol>
 *
 * <p>所有状态都存在宿主沙盒的 {@code doudi_config} 里（面板就在宿主进程内跑），
 * 不依赖模块 App 进程。
 */
public final class VipManager {

    private static final String TAG = "DouDi/Vip";

    /** 默认后台地址（Cloudflare Worker）。国内直连不通时可在面板里改成自定义域名。 */
    public static final String DEFAULT_API = "https://vip.chongwuyongsheng.eu.cc";
    /** 旧默认地址（workers.dev 国内被 DNS 污染/阻断），读到它时自动迁移到新域名。 */
    private static final String OLD_API = "https://douniu-vip.2812012657.workers.dev";

    public static final String KEY_API = "vip_api";
    public static final String KEY_ORDER = "vip_order";
    public static final String KEY_STATUS = "vip_order_status";
    public static final String KEY_REASON = "vip_order_reason";
    public static final String KEY_UID = "vip_uid";
    public static final String KEY_NICK = "vip_nick";
    public static final String KEY_EXPIRE = "vip_expire_at";
    public static final String KEY_PLAN = "vip_plan";
    public static final String KEY_DAYS = "vip_days";
    public static final String KEY_TOKEN = "vip_token";
    /** 提交订单时所选的付款方式：wx / ali。 */
    public static final String KEY_PAY = "vip_pay";

    /* ---------------- 设备密钥 / 令牌时效（v2.40 起） ---------------- */

    /**
     * 本机设备私钥（PKCS8 Base64）。只在主宿主（抖音）的配置里生成并保存，
     * 用于给「领令牌」请求签名；后台只认这把私钥对应的公钥，所以换一台手机/重装
     * 都拿不到别人的令牌。附加宿主不签名，只读模块 App 同步过来的令牌。
     */
    public static final String KEY_DEV_PRIV = "vip_dev_priv";
    public static final String KEY_DEV_PUB = "vip_dev_pub";

    /** 最近一次后台响应的 Date 头（服务器时间锚点），用于抵抗本地改时间续命。 */
    private static final String KEY_SRV_AT = "vip_srv_at";
    private static final String KEY_SRV_ELAPSED = "vip_srv_elapsed";
    private static final String KEY_SRV_LOCAL = "vip_srv_local";

    /** 令牌有效期 14 天（后台签发），剩不到 7 天时主宿主自动续签。 */
    public static final long TOKEN_TTL_MS = 14L * 86400000L;
    public static final long REFRESH_WINDOW_MS = 7L * 86400000L;
    /** 续签失败/重复打开面板时，两次续签请求的最小间隔。 */
    private static final long REFRESH_GAP_MS = 10L * 60L * 1000L;

    private static volatile String sDevId;
    private static volatile String sDevPub;
    private static volatile PrivateKey sDevPriv;
    private static volatile long sRefreshAt;
    private static volatile long sSrvAt;
    private static volatile long sSrvElapsed;
    private static volatile long sSrvLocal;

    /** 当前是不是主宿主（抖音）；只有它持有设备私钥、负责领/续令牌。 */
    public static boolean isMainHost() {
        try {
            return DouDiModule.PKG_DOUYIN.equals(DouDiModule.hostPackage());
        } catch (Throwable t) {
            return false;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private VipManager() {
    }

    /** 回调解构后的结果；成功时 data 是后台返回的 JSON，失败时 error 是给用户看的一句话。 */
    public interface Callback {
        void onResult(boolean ok, JSONObject data, String error);
    }

    /** 当前宿主登录账号：uid 用抖音号（或红果号）做绑定键，nickname 只用于展示。 */
    public static final class Account {
        public final String uid;
        public final String nickname;

        Account(String uid, String nickname) {
            this.uid = uid;
            this.nickname = nickname == null ? "" : nickname;
        }
    }

    public static Account currentAccount(Context ctx) {
        if (ctx == null) {
            return null;
        }
        try {
            ClassLoader loader = ctx.getClassLoader();
            if (DouDiModule.isHongguo()) {
                HongguoUser.Info info = HongguoUser.get(loader);
                if (info != null && info.account != null && !info.account.isEmpty()) {
                    return new Account(info.account, info.nickname);
                }
                return null;
            }
            HostUser.Info info = HostUser.get(loader);
            if (info != null && info.uniqueId != null && !info.uniqueId.isEmpty()) {
                return new Account(info.uniqueId, info.nickname);
            }
        } catch (Throwable t) {
            Logs.add("VIP：读取当前账号失败 " + t.getClass().getSimpleName());
        }
        return null;
    }

    /** 后台地址：配置为空时用默认地址；去掉末尾斜杠。 */
    public static String apiBase() {
        String v = Config.text(KEY_API, DEFAULT_API);
        if (v == null) {
            v = DEFAULT_API;
        }
        v = v.trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        if (v.isEmpty()) {
            return DEFAULT_API;
        }
        if (OLD_API.equalsIgnoreCase(v)) {
            Config.putStringFor(KEY_API, DEFAULT_API);
            return DEFAULT_API;
        }
        return v;
    }

    /** 订单号只允许字母、数字、下划线、横线，6~64 位（与后台校验一致）。 */
    public static String cleanOrder(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("\\s+", "");
    }

    public static boolean validOrder(String order) {
        return order != null && order.matches("^[A-Za-z0-9_-]{6,64}$");
    }

    /**
     * 读 VIP 资料：先读本宿主自己的配置（在抖音里捐献时的主记录）；
     * 其他宿主（极速版 / 火山版 / 精选 / 红果）本地没有记录，改读框架远程 prefs 里同步过来的资料。
     */
    private static String vipText(String configKey, String remoteKey, String def) {
        String v = Config.text(configKey, "");
        if (v != null && !v.isEmpty()) {
            return v;
        }
        String r = HostGate.vipRemoteString(remoteKey, "");
        return r == null || r.isEmpty() ? def : r;
    }

    /** 数值型 VIP 字段（expire / days）；缺省返回 missing（默认 -1）。 */
    private static long vipLong(String configKey, String remoteKey, long missing) {
        long v = Config.longValue(configKey, missing);
        if (v != missing) {
            return v;
        }
        return HostGate.vipRemoteLong(remoteKey, missing);
    }

    public static String savedOrder() {
        return vipText(KEY_ORDER, HostGate.KEY_VIP_ORDER, "");
    }

    public static String savedStatus() {
        return vipText(KEY_STATUS, HostGate.KEY_VIP_STATUS, "");
    }

    public static String savedReason() {
        return vipText(KEY_REASON, HostGate.KEY_VIP_REASON, "");
    }

    /** 绑定账号的到期毫秒；0 表示永久（以验签通过的令牌为准，令牌无效时退回本地显示值）。 */
    public static long expiryAt() {
        JSONObject tk = verifyToken(token());
        if (tk != null) {
            if (tk.optInt("p", 0) == 1) {
                return 0L;          // 永久：令牌是短期的，但权益本身永久
            }
            long x = tk.optLong("x", 0L);
            if (x > 0L) {
                return x;           // 期限卡的真实到期时间在 x
            }
            long e = tk.optLong("e", -1L);
            if (e >= 0L) {
                return e;
            }
        }
        long v = vipLong(KEY_EXPIRE, HostGate.KEY_VIP_EXPIRE, -1L);
        return v < 0 ? 0L : v;
    }

    /** 期限卡天数（永久为 0）。 */
    public static long vipDays() {
        long v = vipLong(KEY_DAYS, HostGate.KEY_VIP_DAYS, -1L);
        return v < 0 ? 0L : v;
    }

    public static String token() {
        return vipText(KEY_TOKEN, HostGate.KEY_VIP_TOKEN, "");
    }

    /**
     * 后台 VIP 令牌的验签公钥（ECDSA P-256，X.509 DER 的 Base64）。
     * 对应的私钥只存在 Cloudflare Worker 的 SIGN_PRIV secret 里；就算 APK 被反编译，
     * 拿到的也只是公钥，伪造不出合法令牌。
     *
     * <p>v2.40 起公钥以异或形式存放，运行时还原（防静态搜常量直接替换）。
     */
    private static final String VIP_PUB_XOR_B64 =
            "agNqSVxdcNwSlGdYW1xScNwSlGdZW11ZGFpeqg3l7S9uLQaftfaTxNjDPzfgJRc8ofJc56BFk/XStfepsOWjphY9VbNv8VzlKW8/UpqdZcYts2Qqk8SLRK20/A==";

    private static volatile PublicKey sVipPublicKey;

    private static PublicKey vipPublicKey() throws Exception {
        PublicKey k = sVipPublicKey;
        if (k != null) {
            return k;
        }
        synchronized (VipManager.class) {
            if (sVipPublicKey == null) {
                byte[] x = Base64.decode(VIP_PUB_XOR_B64, Base64.DEFAULT);
                byte[] der = new byte[x.length];
                for (int i = 0; i < x.length; i++) {
                    der[i] = (byte) (x[i] ^ 0x5A);
                }
                sVipPublicKey = KeyFactory.getInstance("EC")
                        .generatePublic(new X509EncodedKeySpec(der));
            }
            return sVipPublicKey;
        }
    }

    private static byte[] b64UrlDecode(String s) {
        String t = s.replace('-', '+').replace('_', '/');
        while (t.length() % 4 != 0) {
            t += "=";
        }
        return Base64.decode(t, Base64.NO_WRAP);
    }

    /**
     * 令牌签名校验：优先走 native 核心（LicenseGuard，公钥只存在 so 里，
     * dex 反编译看不到验签材料），只有 native 真正不可用时才退回 Java 软实现。
     */
    private static boolean verifySignature(byte[] payload, byte[] sig) {
        int st = com.doudi.module.guard.LicenseGuard.ensureNative();
        if (st == 1) {
            return com.doudi.module.guard.LicenseGuard.nativeVerify(payload, sig);
        }
        if (st == -1) {
            // native 已加载但内建向量自检失败：视为被改包，直接拒绝
            Logs.add("VIP：native 授权核心自检失败，拒绝验签");
            return false;
        }
        return verifySignatureJava(payload, sig);
    }

    /** 软兜底：和旧版一致的 JCA 验签，仅在 so 加载失败的设备上使用。 */
    private static boolean verifySignatureJava(byte[] payload, byte[] sig) {
        try {
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(vipPublicKey());
            v.update(payload);
            return v.verify(sig);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 验证后台签发的 VIP 令牌：{@code base64url(payload).base64url(ECDSA DER 签名)}。
     *
     * <p>后台签名的是 base64url(payload) 这串字符本身（不是解码后的 JSON）。
     * v2.40 起 payload 形如
     * {@code {o:订单号,u:抖音号,d:设备标识,e:令牌到期毫秒,p:是否永久,x:权益到期毫秒,i:签发毫秒}}：
     * {@code d} 必须存在且与设备匹配，{@code e} 是短期令牌的到期时间，到期必须在线续签。
     *
     * @return 验签通过返回 payload；格式错误 / 验签失败 / 关键字段缺失返回 null
     */
    public static JSONObject verifyToken(String rawToken) {
        if (rawToken == null) {
            return null;
        }
        String tk = rawToken.trim();
        int dot = tk.indexOf('.');
        if (dot <= 0 || dot >= tk.length() - 1 || tk.indexOf('.', dot + 1) >= 0) {
            return null;
        }
        String p = tk.substring(0, dot);
        String sig = tk.substring(dot + 1);
        try {
            byte[] sigBytes = b64UrlDecode(sig);
            if (sigBytes.length < 8) {
                return null;
            }
            byte[] payloadBytes = p.getBytes(StandardCharsets.UTF_8);
            if (!verifySignature(payloadBytes, sigBytes)) {
                return null;
            }
            JSONObject obj = new JSONObject(
                    new String(b64UrlDecode(p), StandardCharsets.UTF_8));
            if (obj.optString("u", "").isEmpty()
                    || obj.optString("d", "").isEmpty()
                    || obj.optLong("e", 0L) <= 0L) {
                return null;
            }
            return obj;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 令牌里绑定的抖音号；验签失败返回空串。 */
    public static String tokenUid(String rawToken) {
        JSONObject obj = verifyToken(rawToken);
        return obj == null ? "" : obj.optString("u", "");
    }

    /** 令牌里绑定的设备标识；验签失败返回空串。 */
    public static String tokenDev(String rawToken) {
        JSONObject obj = verifyToken(rawToken);
        return obj == null ? "" : obj.optString("d", "");
    }

    /** 令牌是否标明「永久」（权益本身永久，令牌仍是短期的）。 */
    public static boolean tokenPermanent(String rawToken) {
        JSONObject obj = verifyToken(rawToken);
        return obj != null && obj.optInt("p", 0) == 1;
    }

    /** 令牌签名有效且未过期（不校验抖音号与设备；调用方另行绑定校验）。 */
    public static boolean tokenValidStandalone(String rawToken) {
        JSONObject obj = verifyToken(rawToken);
        if (obj == null) {
            return false;
        }
        return obj.optLong("e", 0L) > nowMs();
    }

    /** 令牌签名有效、未过期、抖音号与绑定号一致、且设备标识等于本机设备。 */
    public static boolean tokenValidBound(String rawToken) {
        JSONObject obj = verifyToken(rawToken);
        if (obj == null) {
            return false;
        }
        String bound = boundUid();
        if (bound.isEmpty() || !bound.equals(obj.optString("u", ""))) {
            return false;
        }
        String dev = localDevId();
        if (dev.isEmpty() || !dev.equals(obj.optString("d", ""))) {
            return false;
        }
        return obj.optLong("e", 0L) > nowMs();
    }

    /* ================= 设备密钥（ECDSA P-256，软件生成，存在主宿主配置里） ================= */

    private static String b64UrlNoPad(byte[] data) {
        return Base64.encodeToString(data, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String devIdOfPub(byte[] spkiDer) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(spkiDer);
            byte[] cut = new byte[16];
            System.arraycopy(h, 0, cut, 0, 16);
            return b64UrlNoPad(cut);
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean verifyPair(PrivateKey priv, PublicKey pub) {
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(priv);
            byte[] msg = "douniu-key-check".getBytes(StandardCharsets.UTF_8);
            s.update(msg);
            byte[] sig = s.sign();
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(pub);
            v.update(msg);
            return v.verify(sig);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 确保主宿主有设备密钥；没有就生成一对 EC P-256 并写入配置。
     * 只在主宿主（抖音）里调用；附加宿主不持有私钥。
     */
    private static synchronized boolean ensureDevice() {
        if (sDevPriv != null && sDevPub != null && sDevId != null) {
            return true;
        }
        try {
            KeyFactory kf = KeyFactory.getInstance("EC");
            PrivateKey priv = null;
            PublicKey pub = null;
            String privB64 = Config.text(KEY_DEV_PRIV, "");
            String pubB64 = Config.text(KEY_DEV_PUB, "");
            if (!privB64.isEmpty() && !pubB64.isEmpty()) {
                try {
                    priv = kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.DEFAULT)));
                    pub = kf.generatePublic(new X509EncodedKeySpec(Base64.decode(pubB64, Base64.DEFAULT)));
                    if (!verifyPair(priv, pub)) {
                        priv = null;
                        pub = null;
                    }
                } catch (Throwable t) {
                    priv = null;
                    pub = null;
                }
            }
            if (priv == null || pub == null) {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
                KeyPair kp = g.generateKeyPair();
                priv = kp.getPrivate();
                pub = kp.getPublic();
                pubB64 = Base64.encodeToString(pub.getEncoded(), Base64.NO_WRAP);
                privB64 = Base64.encodeToString(priv.getEncoded(), Base64.NO_WRAP);
                // 先写公钥再写私钥：中途被杀也只是重新生成，不会出现半截可用状态
                Config.putStringFor(KEY_DEV_PUB, pubB64);
                Config.putStringFor(KEY_DEV_PRIV, privB64);
                Logs.add("VIP：已生成新的设备密钥 " + devIdOfPub(pub.getEncoded()));
            }
            sDevPriv = priv;
            sDevPub = b64UrlNoPad(pub.getEncoded());
            sDevId = devIdOfPub(pub.getEncoded());
            return !sDevId.isEmpty();
        } catch (Throwable t) {
            Logs.add("VIP：设备密钥初始化失败 " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 本机设备标识（不触发生成；没有返回空串）。 */
    public static String localDevId() {
        String id = sDevId;
        if (id != null) {
            return id;
        }
        try {
            String pub = Config.text(KEY_DEV_PUB, "");
            if (pub.isEmpty()) {
                return "";
            }
            String d = devIdOfPub(Base64.decode(pub, Base64.DEFAULT));
            sDevId = d;
            return d;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 设备公钥（base64url SPKI），给广播带出去让模块 App 验签。 */
    public static String devicePublic() {
        try {
            if (!ensureDevice()) {
                return "";
            }
            return sDevPub == null ? "" : sDevPub;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 用设备私钥给一段文字签名（base64url DER）；失败返回空串。 */
    public static String signWithDevice(String msg) {
        try {
            if (!ensureDevice()) {
                return "";
            }
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(sDevPriv);
            s.update(msg.getBytes(StandardCharsets.UTF_8));
            return b64UrlNoPad(s.sign());
        } catch (Throwable t) {
            return "";
        }
    }

    /** 用给定的设备公钥（base64url SPKI）验证一段文字的 ECDSA 签名。 */
    public static boolean verifyWithDevice(String pubB64Url, String msg, String sigB64Url) {
        if (pubB64Url == null || pubB64Url.isEmpty() || msg == null
                || sigB64Url == null || sigB64Url.isEmpty()) {
            return false;
        }
        try {
            byte[] der = b64UrlDecode(pubB64Url);
            PublicKey pub = KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(der));
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(pub);
            v.update(msg.getBytes(StandardCharsets.UTF_8));
            return v.verify(b64UrlDecode(sigB64Url));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 公钥（base64url SPKI）对应的设备标识；格式不对返回空串。 */
    public static String devIdOfPublic(String pubB64Url) {
        try {
            return devIdOfPub(b64UrlDecode(pubB64Url));
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 设备绑定校验：令牌签名有效、未过期、uid 对得上、设备标识 == 公钥哈希。
     * 给模块 App 校验宿主广播用（不依赖后台）。
     */
    public static boolean tokenBoundToDevice(String token, String uid, String pubB64Url) {
        JSONObject tk = verifyToken(token);
        if (tk == null || uid == null || uid.isEmpty() || pubB64Url == null || pubB64Url.isEmpty()) {
            return false;
        }
        if (!uid.equals(tk.optString("u", ""))) {
            return false;
        }
        if (!tk.optString("d", "").equals(devIdOfPublic(pubB64Url))) {
            return false;
        }
        return tk.optLong("e", 0L) > nowMs();
    }

    /** 设备签名请求的待签字符串（客户端与测试脚本保持一致）。 */
    public static String deviceRequestMessage(String action, String uid, String d, long ts, String nonce) {
        return "douniu-dev-v1|" + nz(action) + "|" + nz(uid) + "|" + nz(d) + "|" + ts + "|" + nz(nonce);
    }

    /** 宿主向模块 App 同步 VIP 的待签字符串。 */
    public static String syncDeviceMessage(boolean ok, String uid, String token, String devPub) {
        return "douniu-sync-v1|" + (ok ? "1" : "0") + "|" + nz(uid) + "|" + nz(token) + "|" + nz(devPub);
    }

    private static String randomNonce() {
        byte[] b = new byte[12];
        new SecureRandom().nextBytes(b);
        return b64UrlNoPad(b);
    }

    /** 拼一个带设备签名的 /api/vip 查询串。 */
    private static String signedVipQuery(String uid) throws Exception {
        if (!ensureDevice()) {
            throw new IllegalStateException("设备密钥不可用");
        }
        long ts = System.currentTimeMillis();
        String nonce = randomNonce();
        String msg = deviceRequestMessage("vip", uid, sDevId, ts, nonce);
        String sig = signWithDevice(msg);
        if (sig == null || sig.isEmpty()) {
            throw new IllegalStateException("设备签名失败");
        }
        return "uid=" + URLEncoder.encode(uid, "UTF-8")
                + "&d=" + URLEncoder.encode(sDevId, "UTF-8")
                + "&pub=" + URLEncoder.encode(sDevPub, "UTF-8")
                + "&ts=" + ts
                + "&nonce=" + URLEncoder.encode(nonce, "UTF-8")
                + "&sig=" + URLEncoder.encode(sig, "UTF-8");
    }

    /** 带设备签名向后台领/续 VIP 短令牌（主宿主专用）。 */
    private static JSONObject fetchSignedVip(String uid) throws Exception {
        String url = apiBase() + "/api/vip?" + signedVipQuery(uid);
        return http("GET", url, null);
    }

    /**
     * 处理 /api/vip 响应：验签 + 绑定校验通过才写本地 VIP。
     * @return true = 写入/更新了 VIP
     */
    private static boolean applyVipResponse(JSONObject res, String queryUid, String prevOrder,
                                            String fallbackNick) {
        if (res == null || !res.optBoolean("ok", false)) {
            if (res != null) {
                Logs.add("VIP：领令牌被拒 " + res.optString("error", ""));
            }
            return false;
        }
        if (res.optBoolean("deviceLimit", false)) {
            Logs.add("VIP：设备数已达上限 " + res.optString("error", ""));
            return false;
        }
        if (!res.optBoolean("vip", false)) {
            return false;
        }
        String token = res.optString("token", "");
        String uid = res.optString("uid", queryUid);
        if (uid.isEmpty()) {
            uid = queryUid;
        }
        if (token.isEmpty() || !tokenValidStandalone(token) || !uid.equals(tokenUid(token))) {
            Logs.add("VIP：后台返回的令牌验签失败，已忽略");
            return false;
        }
        String dev = localDevId();
        String td = tokenDev(token);
        if (dev.isEmpty() || !dev.equals(td)) {
            Logs.add("VIP：令牌设备标识与本机不一致，已忽略");
            return false;
        }
        JSONObject tk = verifyToken(token);
        if (tk == null) {
            return false;
        }
        boolean permanent = tk.optInt("p", 0) == 1;
        long realExpire = permanent ? 0L : tk.optLong("x", 0L);
        if (!permanent && realExpire <= 0L) {
            realExpire = res.optLong("expireAt", 0L);
        }
        if (!permanent && realExpire > 0L && realExpire <= nowMs()) {
            return false;
        }
        String order = res.optString("order", "");
        if (order.isEmpty()) {
            order = prevOrder == null ? "" : prevOrder;
        }
        String nick = res.optString("nickname", "");
        if (nick.isEmpty()) {
            nick = fallbackNick == null ? "" : fallbackNick;
        }
        writeVip(order, uid, nick, realExpire,
                res.optString("plan", ""),
                res.optInt("days", 0), token);
        Logs.add("VIP：设备 " + dev + " 领到短令牌（" + (permanent ? "永久权益" : formatTime(realExpire))
                + "，令牌到期 " + formatTime(tk.optLong("e", 0L)) + "）");
        return true;
    }

    /** 当前可信时间：优先用上次后台响应的服务器时间 + 开机单调时钟推算。 */
    public static long nowMs() {
        long srvAt = sSrvAt;
        long srvEl = sSrvElapsed;
        long srvLoc = sSrvLocal;
        if (srvAt <= 0L) {
            try {
                srvAt = Config.longValue(KEY_SRV_AT, 0L);
                srvEl = Config.longValue(KEY_SRV_ELAPSED, 0L);
                srvLoc = Config.longValue(KEY_SRV_LOCAL, 0L);
            } catch (Throwable ignored) {
            }
        }
        if (srvAt > 0L) {
            long el = SystemClock.elapsedRealtime();
            if (srvEl > 0L && el >= srvEl) {
                return srvAt + (el - srvEl);
            }
            long wall = System.currentTimeMillis();
            if (wall > 0L) {
                return wall;
            }
            return srvAt;
        }
        return System.currentTimeMillis();
    }

    private static synchronized void anchorServerTime(long serverMs) {
        if (serverMs <= 0L) {
            return;
        }
        sSrvAt = serverMs;
        sSrvElapsed = SystemClock.elapsedRealtime();
        sSrvLocal = System.currentTimeMillis();
        try {
            Config.putLongFor(KEY_SRV_AT, sSrvAt);
            Config.putLongFor(KEY_SRV_ELAPSED, sSrvElapsed);
            Config.putLongFor(KEY_SRV_LOCAL, sSrvLocal);
        } catch (Throwable ignored) {
        }
    }

    /** 令牌还剩多少毫秒（无效/已过期返回 <=0）。 */
    private static long tokenRemainingMs(String raw) {
        JSONObject tk = verifyToken(raw);
        if (tk == null) {
            return 0L;
        }
        return tk.optLong("e", 0L) - nowMs();
    }

    /**
     * 当前是否 VIP：已审核通过并绑定了抖音号，且绑定的抖音号就是当前登录的抖音号。
     * 永久 VIP 不设到期时间：expireAt 为 0 表示永久；换号后自动失效，换回原号恢复。
     */
    public static boolean isVip(Context ctx) {
        // 附加宿主（极速版 / 火山版 / 精选 / 红果）：捐赠资料由抖音主宿主的同步广播
        // 写进框架远程 prefs，各宿主账号体系并不统一（红果是独立的红果号，读到的 uid
        // 与绑定的抖音号对不上），所以这几个宿主直接以主宿主同步过来的 vip_ok 为准；
        // HostGate.vipSynced() 内部会校验远程 prefs 里的 vip_token 签名（改数据无效）。
        if (ctx != null) {
            String host = DouDiModule.hostPackage();
            for (String p : HostGate.EXTRA) {
                if (p.equals(host)) {
                    return HostGate.vipSynced();
                }
            }
        }
        String boundUid = boundUid();
        if (boundUid.isEmpty()) {
            return false;
        }
        // 必须是后台签发、验签通过的设备绑定短令牌：改本地配置 / 伪造广播 / 把别人的令牌
        // 拷过来都过不了（d 必须等于本机设备密钥算出来的标识），一律无效。
        JSONObject tk = verifyToken(token());
        if (tk == null) {
            return false;
        }
        if (!boundUid.equals(tk.optString("u", ""))) {
            return false;
        }
        String dev = localDevId();
        if (dev.isEmpty() || !dev.equals(tk.optString("d", ""))) {
            return false;
        }
        if (tk.optLong("e", 0L) <= nowMs()) {
            return false;
        }
        Account account = currentAccount(ctx);
        return account != null && boundUid.equals(account.uid);
    }

    /**
     * 模块 App 进程（VPN 等）里判断是否已捐赠：没有宿主 ClassLoader，读不到当前抖音号，
     * 所以看「有绑定账号 + 令牌验签通过 + 后台核实过」。
     * 本地没有记录时从模块 App 的 doudi_hosts（AliveReceiver 收到的同步）读取。
     */
    public static boolean isVipInApp(Context ctx) {
        String boundUid = Config.text(KEY_UID, "");
        if (boundUid.isEmpty() && ctx != null) {
            boundUid = HostGate.vipLocalString(ctx, HostGate.KEY_VIP_UID, "");
        }
        if (boundUid.isEmpty()) {
            return false;
        }
        String token = Config.text(KEY_TOKEN, "");
        if (token.isEmpty() && ctx != null) {
            token = HostGate.vipLocalString(ctx, HostGate.KEY_VIP_TOKEN, "");
        }
        JSONObject tk = verifyToken(token);
        if (tk == null || !boundUid.equals(tk.optString("u", ""))) {
            return false;
        }
        if (tk.optLong("e", 0L) <= nowMs()) {
            return false;
        }
        if (ctx == null) {
            return false;
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(HostGate.GROUP,
                    Context.MODE_PRIVATE);
            // 必须明确是「后台核实过」的状态：缺键、vip_ok=false、未核实一律不算
            if (!sp.getBoolean(HostGate.KEY_VIP_OK, false)) {
                return false;
            }
            if (!sp.getBoolean(HostGate.KEY_VIP_VERIFIED, false)) {
                return false;
            }
            // 令牌必须绑定到本机设备（模块 App 记的是宿主验签后同步过来的设备标识）
            String dev = sp.getString(HostGate.KEY_VIP_DEV_ID, "");
            if (dev == null || dev.isEmpty() || !dev.equals(tk.optString("d", ""))) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return true;
    }

    /** 是否永久 VIP（不限时间）。 */
    public static boolean isPermanent() {
        return !boundUid().isEmpty() && expiryAt() <= 0L;
    }

    public static String boundUid() {
        return vipText(KEY_UID, HostGate.KEY_VIP_UID, "");
    }

    public static String boundNickname() {
        return vipText(KEY_NICK, HostGate.KEY_VIP_NICK, "");
    }

    public static String vipPlan() {
        return vipText(KEY_PLAN, HostGate.KEY_VIP_PLAN, "");
    }

    public static String formatTime(long ms) {
        if (ms <= 0) {
            return "";
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(ms));
    }

    /** 首页卡片 / 设置页那一行右侧的状态摘要。 */
    public static String statusSummary(Context ctx) {
        long expireAt = expiryAt();
        if (isVip(ctx)) {
            return expireAt > 0 ? "已捐赠 · 至 " + formatTime(expireAt) : "已捐赠（永久）";
        }
        String boundUid = boundUid();
        if (!boundUid.isEmpty()) {
            // 有绑定记录、但当前登录的不是绑定的那个号
            Account account = currentAccount(ctx);
            if (account != null && !boundUid.equals(account.uid)) {
                return "捐赠绑定其他抖音号";
            }
            if (expireAt > 0 && expireAt <= System.currentTimeMillis()) {
                return "捐赠已过期";
            }
        }
        String status = savedStatus();
        if ("pending".equals(status)) {
            return "订单待审核";
        }
        return "捐赠后填订单号开通";
    }

    /** 已提交订单的展示文案（订单号 + 审核状态）。 */
    public static String orderStatusText() {
        String order = savedOrder();
        if (order.isEmpty()) {
            return "";
        }
        String status = savedStatus();
        if ("approved".equals(status)) {
            return "已通过";
        }
        if ("rejected".equals(status)) {
            String reason = savedReason();
            return reason.isEmpty() ? "未通过" : "未通过：" + reason;
        }
        if ("pending".equals(status)) {
            return "待审核";
        }
        return "";
    }

    /**
     * 提交订单号（绑定当前账号）。
     * 成功后写本地：订单号 + 待审核状态；若后台返回已通过（同一订单重复提交）直接写 VIP。
     */
    public static void apply(final Context ctx, String rawOrder, final String pay, final Callback cb) {
        final String order = cleanOrder(rawOrder);
        if (!validOrder(order)) {
            deliver(cb, false, null, "订单号格式不对（6~64 位字母、数字、下划线或横线）");
            return;
        }
        final Account account = currentAccount(ctx);
        if (account == null) {
            deliver(cb, false, null, "没读取到当前抖音号，请先进入抖音首页再试");
            return;
        }
        final String base = apiBase();
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("order", order);
                body.put("uid", account.uid);
                body.put("nickname", account.nickname);
                body.put("pay", pay == null ? "" : pay);
                // 带上主设备：审核通过时后台直接把它登记为这台抖音号的首台设备
                if (isMainHost() && ensureDevice()) {
                    body.put("d", sDevId);
                    body.put("pub", sDevPub);
                }
                JSONObject res = http("POST", base + "/api/apply", body);
                boolean ok = res.optBoolean("ok", false);
                if (ok) {
                    Config.putStringFor(KEY_ORDER, order);
                    Config.putStringFor(KEY_PAY, pay == null ? "" : pay);
                    Config.putStringFor(KEY_REASON, "");
                    String status = res.optString("status", "pending");
                    Config.putStringFor(KEY_STATUS, status);
                    if ("approved".equals(status)) {
                        // 审核接口不再下发令牌：主宿主用设备签名去 /api/vip 领
                        if (isMainHost()) {
                            try {
                                JSONObject vr = fetchSignedVip(account.uid);
                                applyVipResponse(vr, account.uid, order, account.nickname);
                            } catch (Throwable te) {
                                Logs.add("VIP：订单已通过但领令牌失败 " + te.getClass().getSimpleName());
                            }
                        }
                    }
                    Logs.add("VIP：订单 " + order + " 已提交，状态=" + status + " 账号=" + account.uid);
                } else {
                    Logs.add("VIP：订单 " + order + " 提交被拒 " + res.optString("error", ""));
                }
                deliver(cb, ok, res, ok ? "" : res.optString("error", "提交失败"));
            } catch (Throwable t) {
                Logs.add("VIP：提交订单异常 " + t.getClass().getSimpleName());
                deliver(cb, false, null, "连不上后台：" + t.getClass().getSimpleName());
            }
        }, "douniu-vip-apply").start();
    }

    /** 查询订单审核状态；approve 后写本地 VIP 绑定。 */
    public static void queryStatus(final Context ctx, String rawOrder, final Callback cb) {
        final String order = cleanOrder(rawOrder);
        if (!validOrder(order)) {
            deliver(cb, false, null, "订单号格式不对（6~64 位字母、数字、下划线或横线）");
            return;
        }
        final Account account = currentAccount(ctx);
        if (account == null) {
            deliver(cb, false, null, "没读取到当前抖音号，请先进入抖音首页再试");
            return;
        }
        final String base = apiBase();
        new Thread(() -> {
            try {
                String url = base + "/api/status?order=" + URLEncoder.encode(order, "UTF-8")
                        + "&uid=" + URLEncoder.encode(account.uid, "UTF-8");
                JSONObject res = http("GET", url, null);
                boolean ok = res.optBoolean("ok", false);
                if (ok) {
                    String status = res.optString("status", "unknown");
                    if ("approved".equals(status)) {
                        String uid = res.optString("uid", account.uid);
                        String nick = res.optString("nickname", account.nickname);
                        if (!uid.isEmpty() && uid.equals(account.uid)) {
                            Config.putStringFor(KEY_ORDER, order);
                            Config.putStringFor(KEY_STATUS, "approved");
                            Config.putStringFor(KEY_REASON, "");
                            if (isMainHost()) {
                                // 审核通过后不直接发令牌：用设备签名去 /api/vip 领短令牌
                                JSONObject vr = null;
                                String fetchErr = "";
                                try {
                                    vr = fetchSignedVip(uid);
                                } catch (Throwable te) {
                                    fetchErr = "领取授权失败：" + te.getClass().getSimpleName();
                                }
                                if (vr != null && vr.optBoolean("deviceLimit", false)) {
                                    deliver(cb, false, vr, vr.optString("error", "设备数已达上限"));
                                    return;
                                }
                                if (vr != null && applyVipResponse(vr, uid, order, nick)) {
                                    Logs.add("VIP：订单 " + order + " 审核通过，设备 " + localDevId()
                                            + " 已领取短令牌");
                                } else if (!fetchErr.isEmpty()) {
                                    Logs.add("VIP：" + fetchErr);
                                } else if (vr != null && !vr.optString("error", "").isEmpty()) {
                                    Logs.add("VIP：订单已通过但未领到令牌 " + vr.optString("error", ""));
                                }
                            }
                        } else {
                            Logs.add("VIP：订单 " + order + " 返回的 uid 与当前账号不一致");
                        }
                    } else if ("rejected".equals(status)) {
                        Config.putStringFor(KEY_ORDER, order);
                        Config.putStringFor(KEY_STATUS, "rejected");
                        Config.putStringFor(KEY_REASON, res.optString("rejectReason", ""));
                        Logs.add("VIP：订单 " + order + " 审核未通过 " + res.optString("rejectReason", ""));
                    } else if ("pending".equals(status)) {
                        Config.putStringFor(KEY_ORDER, order);
                        Config.putStringFor(KEY_STATUS, "pending");
                        Config.putStringFor(KEY_REASON, "");
                    }
                }
                deliver(cb, ok, res, ok ? "" : res.optString("error", "查询失败"));
            } catch (Throwable t) {
                Logs.add("VIP：查询状态异常 " + t.getClass().getSimpleName());
                deliver(cb, false, null, "连不上后台：" + t.getClass().getSimpleName());
            }
        }, "douniu-vip-status").start();
    }

    private static volatile long sRestoreAt;
    private static volatile boolean sRestoring;

    /**
     * 换机恢复：本机还没有绑定记录时，按「当前登录的抖音号」到后台查一次。
     *
     * <p>后台的捐赠数据是按抖音号（uid）存的（KV {@code user:<uid>}），不是按手机/设备存。
     * 所以换手机后用同一个抖音号登录，这里一查就能把永久 / 未过期的捐赠状态写回本机，
     * 不需要重新填订单号；查不到就什么都不做，让用户照常提交订单。
     *
     * <p>只在本机完全没有绑定记录（{@link #boundUid()} 为空）且当前不是 VIP 时触发；
     * 已有记录（换号、过期）不会去覆盖，避免把「绑定其他号」的状态冲掉。
     */
    public static void syncByUid(final Context ctx, final Runnable onRestored) {
        if (ctx == null || sRestoring) {
            return;
        }
        // 红果是独立账号体系（红果号 != 抖音号），不参与按抖音号的恢复/绑定
        if (DouDiModule.isHongguo()) {
            return;
        }
        // 只有主宿主（抖音）持有设备私钥能领/续令牌；附加宿主只读远程 prefs 同步的令牌
        if (!isMainHost()) {
            return;
        }
        final String bound = boundUid();
        final String prevOrder = savedOrder();
        final Account account = currentAccount(ctx);
        final String nick = account == null ? "" : account.nickname;
        final String nowToken = token();

        if (isVip(ctx)) {
            // 令牌还早：不联网。剩不到 7 天：后台换一张绑同一设备的短令牌（掉线/重启自动续）
            long left = tokenRemainingMs(nowToken);
            if (left <= 0L || left > REFRESH_WINDOW_MS) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - sRefreshAt < REFRESH_GAP_MS) {
                return;
            }
            sRefreshAt = now;
            sRestoring = true;
            final String uidFix = bound.isEmpty() ? (account == null ? "" : account.uid) : bound;
            if (uidFix.isEmpty()) {
                sRestoring = false;
                return;
            }
            new Thread(() -> {
                boolean refreshed = false;
                try {
                    JSONObject res = fetchSignedVip(uidFix);
                    refreshed = applyVipResponse(res, uidFix, prevOrder, nick);
                } catch (Throwable t) {
                    Logs.add("VIP：续签短令牌失败 " + t.getClass().getSimpleName());
                } finally {
                    sRestoring = false;
                }
                if (refreshed && onRestored != null) {
                    MAIN.post(onRestored);
                }
            }, "douniu-vip-refresh").start();
            return;
        }

        final String queryUid = !bound.isEmpty() ? bound : (account == null ? "" : account.uid);
        if (queryUid.isEmpty()) {
            return;
        }
        // 已绑定且手里的令牌验签通过：说明是「换了号」，不做覆盖
        if (!bound.isEmpty() && tokenValidBound(nowToken)) {
            return;
        }
        // 绑定为空（换机恢复），或已有绑定但令牌无效 / 已过期 / 是旧版令牌 → 设备签名换新令牌
        long now = System.currentTimeMillis();
        if (now - sRestoreAt < 20_000L) {
            return;
        }
        sRestoreAt = now;
        sRestoring = true;
        new Thread(() -> {
            boolean restored = false;
            try {
                JSONObject res = fetchSignedVip(queryUid);
                restored = applyVipResponse(res, queryUid, prevOrder, nick);
                if (!restored && res != null) {
                    if (res.optBoolean("deviceLimit", false)
                            || !res.optBoolean("ok", true)) {
                        Logs.add("VIP：恢复/领令牌被拒 " + res.optString("error", ""));
                    }
                }
            } catch (Throwable t) {
                Logs.add("VIP：恢复/领令牌失败 " + t.getClass().getSimpleName());
            } finally {
                sRestoring = false;
            }
            if (restored && onRestored != null) {
                MAIN.post(onRestored);
            }
        }, "douniu-vip-restore").start();
    }

    /** {@link #verifyVipBySync} 的结果：后台有没有答复、答复是否确认了 VIP。 */
    public static final class VerifyResult {
        /** 后台明确返回了「通过且未过期」。 */
        public final boolean verified;
        /** 后台请求本身成功拿到了响应（false = 网络不通 / 超时，无法判断）。 */
        public final boolean reachable;
        /** 后台确认通过时的响应 JSON；其它情况为 null。 */
        public final JSONObject data;

        VerifyResult(boolean verified, boolean reachable, JSONObject data) {
            this.verified = verified;
            this.reachable = reachable;
            this.data = data;
        }
    }

    /**
     * 模块 App 进程里向后台核实一次「这个订单号 + 抖音号是否真的已审核通过且未过期」。
     *
     * <p>给 {@code AliveReceiver} 校验 VIP_SYNC 广播用：VIP_SYNC 是普通广播，
     * 任何第三方 App 都能伪造 {@code vip=true}，所以模块 App 不能直接相信广播里的布尔值，
     * 必须拿广播里的订单号 / 抖音号问一次后台（HTTPS，走默认后台地址）。
     */
    public static VerifyResult verifyVipBySync(String rawOrder, String rawUid) {
        String order = cleanOrder(rawOrder);
        String uid = rawUid == null ? "" : rawUid.trim();
        if (uid.isEmpty()) {
            // 没有抖音号就无法向后台核实：按「无法判断」处理、保持原状，
            // 不能当成后台否决去清掉已核实的 VIP（附加宿主面板没带 uid 时会走到这里）。
            return new VerifyResult(false, false, null);
        }
        String base = apiBase();
        try {
            if (validOrder(order)) {
                String url = base + "/api/status?order=" + URLEncoder.encode(order, "UTF-8")
                        + "&uid=" + URLEncoder.encode(uid, "UTF-8");
                JSONObject res = http("GET", url, null);
                boolean ok = res.optBoolean("ok", false)
                        && "approved".equals(res.optString("status", ""))
                        && uid.equals(res.optString("uid", ""))
                        && stillValid(res);
                return new VerifyResult(ok, true, ok ? res : null);
            }
            // 极少数没有订单号的旧记录：退一步只按抖音号查
            String url = base + "/api/vip?uid=" + URLEncoder.encode(uid, "UTF-8");
            JSONObject res = http("GET", url, null);
            boolean ok = res.optBoolean("ok", false)
                    && res.optBoolean("vip", false)
                    && stillValid(res);
            return new VerifyResult(ok, true, ok ? res : null);
        } catch (Throwable t) {
            Logs.add("VIP：后台核实同步状态失败 " + t.getClass().getSimpleName());
            return new VerifyResult(false, false, null);
        }
    }

    /** 永久（expireAt=0）或在有效期内。 */
    private static boolean stillValid(JSONObject res) {
        if (res.optBoolean("permanent", false)) {
            return true;
        }
        long expireAt = res.optLong("expireAt", 0L);
        return expireAt <= 0L || expireAt > System.currentTimeMillis();
    }

    /* ------------------------------------------------ VIP_SYNC 广播签名 */

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String syncSignInternal(String key, boolean ok, String uid, String order,
                                           String status, long expire) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String data = "vip|" + (ok ? "1" : "0") + "|" + nz(uid) + "|" + nz(order)
                + "|" + nz(status) + "|" + expire;
        byte[] out = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(out.length * 2);
        for (byte b : out) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /**
     * 宿主侧算 VIP_SYNC 广播签名：密钥从远程 prefs 的 {@code sync_key} 读（普通 App 读不到）。
     * 拿不到密钥时返回空串（模块 App 会忽略「撤销」类同步，不影响 vip=true 的后台核实）。
     */
    public static String syncSignHost(boolean ok, String uid, String order, String status,
                                      long expire) {
        try {
            String key = HostGate.vipRemoteString(HostGate.KEY_SYNC_KEY, "");
            if (key == null || key.isEmpty()) {
                return "";
            }
            return syncSignInternal(key, ok, uid, order, status, expire);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 模块 App 侧校验 VIP_SYNC 广播签名：密钥读模块 App 私有 prefs 里的同一份 {@code sync_key}。 */
    public static boolean verifySyncSign(Context ctx, boolean ok, String uid, String order,
                                         String status, long expire, String sign) {
        if (ctx == null || sign == null || sign.isEmpty()) {
            return false;
        }
        try {
            String key = ctx.getSharedPreferences(HostGate.GROUP, Context.MODE_PRIVATE)
                    .getString(HostGate.KEY_SYNC_KEY, "");
            if (key == null || key.isEmpty()) {
                return false;
            }
            String expect = syncSignInternal(key, ok, uid, order, status, expire);
            return MessageDigest.isEqual(
                    expect.getBytes(StandardCharsets.UTF_8),
                    sign.toLowerCase(Locale.US).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 有待审核订单时才自动查一次；没提交过（或已通过 / 已拒绝）就不发请求。 */
    public static void syncIfPending(Context ctx, Callback cb) {
        String order = savedOrder();
        if (order.isEmpty() || !"pending".equals(savedStatus())) {
            if (cb != null) {
                cb.onResult(true, null, "");
            }
            return;
        }
        queryStatus(ctx, order, cb);
    }

    private static void writeVip(String order, String uid, String nickname, long expireAt,
                                 String plan, int days, String token) {
        Config.putStringFor(KEY_UID, uid);
        Config.putStringFor(KEY_NICK, nickname == null ? "" : nickname);
        Config.putLongFor(KEY_EXPIRE, expireAt);
        Config.putStringFor(KEY_PLAN, plan == null ? "" : plan);
        Config.putIntFor(KEY_DAYS, days);
        Config.putStringFor(KEY_TOKEN, token == null ? "" : token);
        Config.putStringFor(KEY_ORDER, order);
        Config.putStringFor(KEY_STATUS, "approved");
        Config.putStringFor(KEY_REASON, "");
    }

    private static void deliver(final Callback cb, final boolean ok, final JSONObject data,
                                final String error) {
        if (cb == null) {
            return;
        }
        MAIN.post(() -> {
            try {
                cb.onResult(ok, data, error);
            } catch (Throwable t) {
                Logs.add("VIP：回调异常 " + t.getClass().getSimpleName());
            }
        });
    }

    private static JSONObject http(String method, String urlStr, JSONObject body) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(9000);
            conn.setReadTimeout(12000);
            conn.setRequestMethod(method);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "DouNiu-VIP/1.0");
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(data);
                    os.flush();
                }
            }
            int code = conn.getResponseCode();
            // 用后台响应的 Date 头锚定可信时间：本地把时钟往前/往回拨都不影响令牌过期判断
            try {
                long sd = conn.getDate();
                if (sd > 0L) {
                    anchorServerTime(sd);
                }
            } catch (Throwable ignored) {
            }
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String text = readAll(in);
            JSONObject out;
            try {
                out = new JSONObject(text);
            } catch (Throwable parse) {
                out = new JSONObject();
                out.put("ok", false);
                out.put("error", "后台返回异常（HTTP " + code + "）");
            }
            if (code >= 400 && out.optString("error").isEmpty()) {
                out.put("ok", false);
                out.put("error", "HTTP " + code);
            }
            return out;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in; ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int n;
            while ((n = stream.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return buf.toString("UTF-8");
        }
    }
}
