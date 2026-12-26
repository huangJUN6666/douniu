package com.doudi.module.hook;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import com.doudi.module.DouDiModule;

import io.github.libxposed.api.XposedModule;

/**
 * 君臣关系（勾选校验）：抖音、抖音极速版、抖音精选版、红果四个宿主全部勾选，
 * 抖牛入口才会出现。
 *
 * <h3>数据从哪来</h3>
 * 宿主进程里的远程 prefs 是<b>只读</b>的（{@code edit()} 会抛
 * {@code UnsupportedOperationException: Read only implementation}），写只能由模块 App
 * 通过框架服务 {@code XposedService} 来做：{@link com.doudi.module.ScopeReader}
 * 调 {@code getScope()} 拿到勾选列表，再把「四个宿主勾没勾」写进远程 prefs
 * （存在框架的 modules_config.db {@code configs} 表里，所有宿主进程读同一份）。
 * 这里只负责读：{@code getRemotePreferences("doudi_hosts")}。
 *
 * <p>宿主进程的远程 prefs 是进程启动时读的一份快照，所以改完勾选要重启宿主应用。
 *
 * <h3>兜底</h3>
 * 还没有任何勾选数据（模块 App 没跑过 / 框架没发来服务）时放行，按老版本行为显示入口，
 * 绝不因为读不到数据把整个模块锁死。
 */
public final class HostGate {

    private static final String TAG = "DouDi/Gate";

    /** 模块 App 与宿主共用的 prefs 文件名（远程 prefs 分组名）。 */
    public static final String GROUP = "doudi_hosts";

    /** 最近一次成功读取作用域的时间；0 表示还没有数据。 */
    public static final String KEY_AT = "scope_at";

    /** 每个宿主一条布尔：{@code checked_<包名>}。 */
    public static final String CHECKED = "checked_";

    /** 宿主进程向模块 App 请求刷新作用域数据的广播 action。 */
    public static final String ACTION_REFRESH = "com.doudi.module.SCOPE_REFRESH";

    /** 宿主（面板）向模块 App 请求把其余 4 个应用加进作用域的广播 action。 */
    public static final String ACTION_UNLOCK = "com.doudi.module.UNLOCK_EXTRA";

    /** 宿主（面板）把「当前是否 VIP」同步给模块 App 的广播 action。 */
    public static final String ACTION_VIP_SYNC = "com.doudi.module.VIP_SYNC";

    /** 远程 prefs 里记录 VIP 是否生效（非抖音宿主靠它判断能不能显示入口）。 */
    public static final String KEY_VIP_OK = "vip_ok";
    public static final String KEY_VIP_UID = "vip_uid";
    public static final String KEY_VIP_AT = "vip_at";

    /**
     * VIP_SYNC 广播是任意 App 都能发的，所以模块 App 收到 vip=true 后必须拿
     * 「订单号 + 抖音号」去后台核实，核实通过才：
     * <ul>
     *   <li>写 {@link #KEY_VIP_OK}=true 且 {@link #KEY_VIP_VERIFIED}=true；</li>
     *   <li>由 ScopeReader 把 vip_ok 写进远程 prefs 给另外 4 个宿主用。</li>
     * </ul>
     * 这两个键都只在模块 App 自己的私有 prefs 里，第三方 App 改不到。
     * 只有 verified=true 时 {@link #KEY_VIP_OK} 才算数（旧版本留下的未核实数据一律不认）。
     */
    public static final String KEY_VIP_VERIFIED = "vip_verified";
    /** 最近一次核实通过时的「订单号|抖音号」，换号后缓存自动失效。 */
    public static final String KEY_VIP_VERIFY_KEY = "vip_verify_key";
    /** 最近一次核实通过的时间（毫秒）。 */
    public static final String KEY_VIP_VERIFY_AT = "vip_verify_at";

    /** VIP 完整资料（同步给其他宿主 / 模块 App 用，键名与远程 prefs 一致）。 */
    public static final String KEY_VIP_ORDER = "vip_order";
    public static final String KEY_VIP_STATUS = "vip_status";
    public static final String KEY_VIP_REASON = "vip_reason";
    public static final String KEY_VIP_NICK = "vip_nick";
    public static final String KEY_VIP_EXPIRE = "vip_expire";
    public static final String KEY_VIP_PLAN = "vip_plan";
    public static final String KEY_VIP_DAYS = "vip_days";
    public static final String KEY_VIP_TOKEN = "vip_token";
    /** 令牌绑定的设备标识（模块 App 私有 prefs 存一份；ScopeReader 写进远程 prefs 给附加宿主核对）。 */
    public static final String KEY_VIP_DEV_ID = "vip_dev_id";
    /** 设备公钥（base64url SPKI，模块 App 仅留作排查/日志，不参与授权）。 */
    public static final String KEY_VIP_DEV_PUB = "vip_dev_pub";

    /**
     * 宿主与模块 App 之间的广播签名密钥。
     * 由模块 App 随远程 prefs 下发（宿主只读），宿主发 VIP_SYNC 时用它算
     * HMAC-SHA256 放进 {@link #EXTRA_VIP_SIGN}；模块 App 校验通过才接受「撤销」类同步，
     * 避免任意第三方 App 发一条 vip=false 广播就把已捐赠用户清成未捐赠。
     */
    public static final String KEY_SYNC_KEY = "sync_key";

    /** VIP_SYNC 广播的 extra：是否 VIP、绑定的账号及完整资料。 */
    public static final String EXTRA_VIP_OK = "vip";
    public static final String EXTRA_VIP_UID = "uid";
    public static final String EXTRA_VIP_ORDER = "order";
    public static final String EXTRA_VIP_STATUS = "status";
    public static final String EXTRA_VIP_REASON = "reason";
    public static final String EXTRA_VIP_NICK = "nick";
    public static final String EXTRA_VIP_EXPIRE = "expire";
    public static final String EXTRA_VIP_PLAN = "plan";
    public static final String EXTRA_VIP_DAYS = "days";
    public static final String EXTRA_VIP_TOKEN = "token";
    /** VIP_SYNC 广播的签名（见 {@link #KEY_SYNC_KEY}）。 */
    public static final String EXTRA_VIP_SIGN = "sign";
    /** 设备公钥（base64url SPKI）与宿主设备私钥对「开通同步」的签名（模块 App 用它们验明广播真伪）。 */
    public static final String EXTRA_VIP_DEV_PUB = "dev_pub";
    public static final String EXTRA_VIP_DEV_SIGN = "dev_sign";

    /**
     * 全部 5 个宿主（顺序即展示顺序）。
     *
     * <p>APK 的 {@code scope.list} 里只固定了第一个「抖音」：未捐赠时 LSPosed 作用域里
     * 只有抖音一个选项；捐赠成为 VIP 后由面板向模块 App 发 {@link #ACTION_UNLOCK}，
     * 模块 App 通过框架的 {@code requestScope} 把 {@link #EXTRA} 这 4 个加进作用域。
     */
    public static final String[] REQUIRED = {
            DouDiModule.PKG_DOUYIN,
            DouDiModule.PKG_LITE,
            DouDiModule.PKG_HUOSHAN,
            DouDiModule.PKG_YUMME,
            DouDiModule.PKG_HONGGUO,
    };

    /** 与 {@link #REQUIRED} 一一对应的显示名。 */
    public static final String[] LABELS = {
            "抖音", "抖音极速版", "抖音火山版", "抖音精选", "红果免费短剧",
    };

    /** 捐赠成为 VIP 后才解锁的 4 个附加宿主（抖音之外的全部）。 */
    public static final String[] EXTRA = {
            DouDiModule.PKG_LITE,
            DouDiModule.PKG_HUOSHAN,
            DouDiModule.PKG_YUMME,
            DouDiModule.PKG_HONGGUO,
    };

    private static volatile XposedModule sModule;

    /** 判定结果缓存：入口注入会在布局回调里被反复调用，别每次都读一遍远程 prefs。 */
    private static volatile long cachedAt;
    private static volatile boolean cachedOk;
    private static volatile String cachedMissing = "";

    private static volatile long lastAskAt;
    private static volatile long lastLogAt;
    private static volatile boolean dumped;

    private HostGate() {
    }

    /** 宿主进程里接上模块实例（由 DouDiModule 在 Config.attach 之后调用一次）。 */
    public static void attach(XposedModule module) {
        sModule = module;
    }

    public static boolean isRequired(String pkg) {
        for (String p : REQUIRED) {
            if (p.equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 当前宿主是否已经进作用域（= 抖牛能不能在这个宿主里显示入口）。
     *
     * <p>新规则（「只固定抖音，其余 VIP 解锁」）：
     * <ul>
     *   <li>远程 prefs 读不到，或还没有勾选数据（{@code scope_at<=0}）→ 放行；</li>
     *   <li>本宿主自己就算已勾选 —— 模块已经在这个进程里跑起来了，说明它一定在作用域里；</li>
     *   <li>其余 4 个宿主不再要求全勾，捐了 VIP 在面板里点一下解锁才会出现。</li>
     * </ul>
     */
    public static boolean allChecked() {
        long now = System.currentTimeMillis();
        if (cachedAt > 0 && now - cachedAt < 1200L) {
            return cachedOk;
        }
        boolean ok = true;
        String missing = "";
        try {
            XposedModule m = sModule;
            SharedPreferences r = m == null ? null : m.getRemotePreferences(GROUP);
            if (r != null) {
                long at = r.getLong(KEY_AT, 0L);
                if (!dumped) {
                    dumped = true;
                    Log.i(TAG, "远程prefs: at=" + at + " keys=" + r.getAll());
                }
                if (at > 0L) {
                    // 模块都已经在这个宿主进程里跑了，这个宿主本身必然已勾选；
                    // 只有框架明确记着「没勾」时才拦（防止远程数据陈旧误伤）。
                    String self = DouDiModule.hostPackage();
                    boolean selfChecked = r.getBoolean(CHECKED + self, true);
                    ok = selfChecked;
                    if (!selfChecked) {
                        missing = labelOf(self);
                    }
                }
            }
        } catch (Throwable t) {
            // 读远程 prefs 出任何问题都放行，绝不把模块锁死
            missing = "";
            ok = true;
        }
        cachedAt = now;
        cachedOk = ok;
        cachedMissing = missing;
        return ok;
    }

    /** 包名对应的显示名；不在列表里返回空串。 */
    public static String labelOf(String pkg) {
        for (int i = 0; i < REQUIRED.length; i++) {
            if (REQUIRED[i].equals(pkg)) {
                return LABELS[i];
            }
        }
        return "";
    }

    /**
     * 宿主进程（面板）里：VIP「解锁其他应用」已经生效了几个（0~4）。
     *
     * <p>读的是框架远程 prefs 里由模块 App {@code ScopeReader} 写进来的勾选状态。
     * 刚解锁完可能还没来得及刷新，调用前不妨让模块 App 刷新一次。
     */
    public static int extraUnlockedRemote() {
        int n = 0;
        try {
            XposedModule m = sModule;
            SharedPreferences r = m == null ? null : m.getRemotePreferences(GROUP);
            if (r != null && r.getLong(KEY_AT, 0L) > 0L) {
                for (String p : EXTRA) {
                    if (r.getBoolean(CHECKED + p, false)) {
                        n++;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 模块 App 进程里：本地缓存的作用域里已解锁几个附加宿主（0~4）。 */
    public static int extraUnlockedLocal(Context ctx) {
        int n = 0;
        try {
            SharedPreferences p = ctx.getSharedPreferences(GROUP, Context.MODE_PRIVATE);
            if (p.getLong(KEY_AT, 0L) > 0L) {
                for (String pkg : EXTRA) {
                    if (p.getBoolean(CHECKED + pkg, false)) {
                        n++;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 未勾选的宿主名（如「抖音极速版、抖音精选版」）；全部勾选返回空串。 */
    public static String missingLabels() {
        allChecked();
        return cachedMissing;
    }

    /**
     * 非抖音宿主是否已经有 VIP 授权（远程 prefs 里由模块 App 写入的 {@code vip_ok}）。
     *
     * <p>极速版 / 火山版 / 精选 / 红果 四个应用：没捐赠时即使被手动勾进作用域，
     * 也不显示设置里的「抖牛」入口（{@link #allowEntry()} 会拦掉）；
     * 面板里捐赠审核通过后会把 VIP 状态同步过来，重启对应应用即可出现。
     */
    public static boolean vipSynced() {
        try {
            XposedModule m = sModule;
            SharedPreferences r = m == null ? null : m.getRemotePreferences(GROUP);
            if (r != null) {
                if (!r.getBoolean(KEY_VIP_OK, false)) {
                    return false;
                }
                // 必须是后台签发、验签通过的设备绑定短令牌：改远程 prefs 里的 vip_ok 混不过去，
                // 令牌里的 d 还必须等于模块 App 同步下来的设备标识（换设备拷令牌无效），过期也自动失效。
                String token = r.getString(KEY_VIP_TOKEN, "");
                String dev = r.getString(KEY_VIP_DEV_ID, "");
                if (dev == null || dev.isEmpty()) {
                    return false;
                }
                return dev.equals(com.doudi.module.vip.VipManager.tokenDev(token))
                        && com.doudi.module.vip.VipManager.tokenValidStandalone(token);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 宿主进程里读远程 prefs 的 VIP 资料（其他宿主本地没有捐赠记录时兜底用）。
     * 读不到返回默认值。
     */
    public static String vipRemoteString(String key, String def) {
        try {
            XposedModule m = sModule;
            SharedPreferences r = m == null ? null : m.getRemotePreferences(GROUP);
            if (r != null) {
                String v = r.getString(key, "");
                if (v != null && !v.isEmpty()) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    public static long vipRemoteLong(String key, long def) {
        try {
            XposedModule m = sModule;
            SharedPreferences r = m == null ? null : m.getRemotePreferences(GROUP);
            if (r != null) {
                Object v = r.getAll().get(key);
                if (v instanceof Number) {
                    return ((Number) v).longValue();
                }
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    /** 模块 App 进程里读本地 prefs 的 VIP 资料（AliveReceiver 收到 VIP_SYNC 后写入）。 */
    public static String vipLocalString(Context ctx, String key, String def) {
        try {
            String v = ctx.getSharedPreferences(GROUP, Context.MODE_PRIVATE).getString(key, "");
            return v == null || v.isEmpty() ? def : v;
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static long vipLocalLong(Context ctx, String key, long def) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(GROUP, Context.MODE_PRIVATE);
            if (!sp.contains(key)) {
                return def;
            }
            return sp.getLong(key, def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    /**
     * 入口注入前的判定 + 日志：通过返回 true；没通过写一行（节流 5 秒）、
     * 顺手请模块 App 重新读一遍作用域（节流 15 秒），并返回 false。
     *
     * <p>抖音宿主：只要在作用域里就放行。
     * 其余 4 个宿主：除了在作用域里，还必须是捐赠后的 VIP（{@link #vipSynced()}）。
     */
    public static boolean allowEntry() {
        String self = DouDiModule.hostPackage();
        boolean mainHost = DouDiModule.PKG_DOUYIN.equals(self);
        boolean passed = allChecked() && (mainHost || vipSynced());
        if (passed) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now - lastLogAt > 5000L) {
            lastLogAt = now;
            Log.i(TAG, "勾选未齐（缺 " + cachedMissing + "），抖牛入口暂不显示");
        }
        if (now - lastAskAt > 15000L) {
            lastAskAt = now;
            askRefresh();
        }
        return false;
    }

    /** 请模块 App 重新读一遍框架作用域。 */
    public static void askRefresh() {
        try {
            Context ctx = com.doudi.module.Config.context();
            if (ctx == null) {
                return;
            }
            Intent intent = new Intent(ACTION_REFRESH);
            intent.setPackage("com.doudi.module");
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            ctx.sendBroadcast(intent);
        } catch (Throwable ignored) {
        }
    }

    /* ------------------------------------------------- 模块 App 侧（勾选状态页） */

    /** 模块 App 里：最近一次勾选数据的时间；0 表示还没读到过。 */
    public static long scopeAt(Context ctx) {
        try {
            return ctx.getSharedPreferences(GROUP, Context.MODE_PRIVATE).getLong(KEY_AT, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 模块 App 里：某个宿主是否已勾选。 */
    public static boolean checked(Context ctx, String pkg) {
        try {
            return ctx.getSharedPreferences(GROUP, Context.MODE_PRIVATE)
                    .getBoolean(CHECKED + pkg, false);
        } catch (Throwable t) {
            return false;
        }
    }
}
