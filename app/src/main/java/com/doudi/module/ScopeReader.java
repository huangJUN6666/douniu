package com.doudi.module;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.doudi.module.hook.HostGate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * 读框架里的作用域（勾选列表），写进远程 prefs，供宿主进程的 {@link HostGate}
 * 判断「四个宿主是不是都勾选了」。
 *
 * <h3>数据通道</h3>
 * 宿主进程里的 {@code getRemotePreferences} 是<b>只读</b>的（编辑会抛
 * {@code UnsupportedOperationException: Read only implementation}），写只能由模块 App
 * 通过框架的 {@code XposedService} 来做：
 * <ul>
 *   <li>{@code XposedService.getScope()} 直接返回框架里本模块的勾选列表；</li>
 *   <li>{@code XposedService.getRemotePreferences(group)} 可读可写，数据存在框架那边
 *       （modules_config.db 的 {@code configs} 表），宿主进程读同一份。</li>
 * </ul>
 * 服务 binder 由框架在模块 App 进程启动时通过 {@code <包名>.XposedService} 这个
 * ContentProvider（service AAR 的清单里已自动声明）发过来，注册监听即可拿到。
 *
 * <h3>刷新时机</h3>
 * <ul>
 *   <li>服务刚连上时；</li>
 *   <li>宿主发来心跳 / 刷新请求广播时（{@link AliveReceiver}）；</li>
 *   <li>用户打开模块 App 或点「重新检测」时。</li>
 * </ul>
 *
 * <p>宿主进程的远程 prefs 在每个进程里只读一次快照，所以改完勾选要重启宿主应用才生效。
 */
public final class ScopeReader {

    private static final String TAG = "DouDi/Scope";
    private static final long MIN_GAP_MS = 1200L;

    private static volatile XposedService sService;
    private static volatile boolean sRegistered;
    private static volatile long sLastAt;
    private static volatile boolean sRunning;
    private static volatile boolean sPending;
    private static volatile boolean sLastOk;
    private static volatile String sLastDetail = "";

    public interface Callback {
        void onDone(boolean ok, String detail);
    }

    private ScopeReader() {
    }

    public static boolean lastOk() {
        return sLastOk;
    }

    public static String lastDetail() {
        return sLastDetail;
    }

    /**
     * 注册框架服务监听（只做一次）。服务 binder 可能先于本调用到达，
     * {@link XposedServiceHelper} 会缓存，注册时立刻回调 onServiceBind。
     */
    public static void init(Context ctx) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        synchronized (ScopeReader.class) {
            if (sRegistered) {
                return;
            }
            sRegistered = true;
        }
        try {
            XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
                @Override
                public void onServiceBind(XposedService service) {
                    sService = service;
                    Log.i(TAG, "已连上框架服务 " + describe(service));
                    refreshAsync(app, null);
                }

                @Override
                public void onServiceDied(XposedService service) {
                    if (sService == service) {
                        sService = null;
                    }
                }
            });
        } catch (Throwable t) {
            synchronized (ScopeReader.class) {
                sRegistered = false;
            }
            Log.w(TAG, "注册框架服务监听失败: " + t);
        }
    }

    private static String describe(XposedService service) {
        try {
            return service.getFrameworkName() + " " + service.getFrameworkVersion()
                    + " api=" + service.getApiVersion();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 异步刷新；同一时刻只跑一个，距上次不足 {@link #MIN_GAP_MS} 直接回调上次结果。 */
    public static void refreshAsync(final Context ctx, final Callback cb) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        if (sRunning) {
            // 正在刷新：记一笔，等这次跑完立刻补刷一遍，避免 VIP 状态写入被拖到下一次心跳
            sPending = true;
            if (cb != null) {
                cb.onDone(sLastOk, sLastDetail);
            }
            return;
        }
        if (sLastAt > 0 && now - sLastAt < MIN_GAP_MS) {
            if (cb != null) {
                cb.onDone(sLastOk, sLastDetail);
            }
            return;
        }
        sRunning = true;
        sLastAt = now;
        Thread t = new Thread(() -> {
            boolean ok;
            String detail;
            try {
                detail = refreshSync(app);
                ok = true;
            } catch (Throwable e) {
                ok = false;
                detail = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage());
                Log.w(TAG, "读勾选状态失败: " + detail);
            } finally {
                sRunning = false;
            }
            sLastOk = ok;
            sLastDetail = detail;
            if (cb != null) {
                try {
                    cb.onDone(ok, detail);
                } catch (Throwable ignored) {
                }
            }
            if (sPending) {
                sPending = false;
                sLastAt = 0L;
                refreshAsync(app, null);
            }
        }, "doudi-scope");
        t.setDaemon(true);
        t.start();
    }

    /** 跳过节流立刻读一遍作用域（VIP 状态刚变化时用，保证远程 prefs 马上更新）。 */
    public static void refreshNow(Context ctx, Callback cb) {
        sLastAt = 0L;
        refreshAsync(ctx, cb);
    }

    private static String refreshSync(Context ctx) throws Exception {
        XposedService service = sService;
        if (service == null) {
            throw new IllegalStateException("还没连上框架服务（重启抖牛 App 再试）");
        }
        List<String> scope = service.getScope();
        Set<String> set = new HashSet<>();
        if (scope != null) {
            for (String pkg : scope) {
                if (pkg != null && !pkg.isEmpty()) {
                    set.add(pkg);
                }
            }
        }
        String list = join(set);
        long now = System.currentTimeMillis();
        SharedPreferences local = ctx.getSharedPreferences(HostGate.GROUP, Context.MODE_PRIVATE);
        // 只有「后台核实过 + 设备绑定令牌验签通过 + 令牌 d 等于同步过来的设备标识」的 VIP
        // 才能写进远程 prefs 给其他宿主用。
        String vipToken = local.getString(HostGate.KEY_VIP_TOKEN, "");
        String vipDev = local.getString(HostGate.KEY_VIP_DEV_ID, "");
        boolean vipOk = local.getBoolean(HostGate.KEY_VIP_OK, false)
                && local.getBoolean(HostGate.KEY_VIP_VERIFIED, false)
                && vipDev != null && !vipDev.isEmpty()
                && vipDev.equals(com.doudi.module.vip.VipManager.tokenDev(vipToken))
                && com.doudi.module.vip.VipManager.tokenValidStandalone(vipToken);
        String vipUid = local.getString(HostGate.KEY_VIP_UID, "");
        long vipAt = local.getLong(HostGate.KEY_VIP_AT, 0L);
        // 1) 写远程 prefs：宿主进程的 getRemotePreferences 读的就是这一份（由框架保存）。
        SharedPreferences remote = service.getRemotePreferences(HostGate.GROUP);
        if (remote == null) {
            throw new IllegalStateException("框架没有返回远程 prefs");
        }
        // 广播签名密钥：首次生成后本地与远程 prefs 各存一份（宿主只读远程拿，第三方 App 读不到）。
        // 本地丢了就从远程沿用，避免两端短暂不是同一把钥匙导致签名校验失败。
        String syncKey = local.getString(HostGate.KEY_SYNC_KEY, "");
        if (syncKey == null || syncKey.length() < 16) {
            String remoteKey = "";
            try {
                remoteKey = remote.getString(HostGate.KEY_SYNC_KEY, "");
            } catch (Throwable ignored) {
            }
            if (remoteKey != null && remoteKey.length() >= 16) {
                syncKey = remoteKey;
            } else {
                syncKey = UUID.randomUUID().toString().replace("-", "")
                        + UUID.randomUUID().toString().replace("-", "");
            }
        }
        SharedPreferences.Editor re = remote.edit();
        re.putLong(HostGate.KEY_AT, now);
        for (String req : HostGate.REQUIRED) {
            re.putBoolean(HostGate.CHECKED + req, set.contains(req));
        }
        re.putString("scope_list", list);
        // VIP 状态与资料（其他宿主靠它显示「捐赠用户」并解锁功能）
        re.putBoolean(HostGate.KEY_VIP_OK, vipOk);
        re.putString(HostGate.KEY_VIP_UID, vipUid == null ? "" : vipUid);
        re.putLong(HostGate.KEY_VIP_AT, vipAt);
        re.putString(HostGate.KEY_VIP_ORDER, local.getString(HostGate.KEY_VIP_ORDER, ""));
        re.putString(HostGate.KEY_VIP_STATUS, local.getString(HostGate.KEY_VIP_STATUS, ""));
        re.putString(HostGate.KEY_VIP_REASON, local.getString(HostGate.KEY_VIP_REASON, ""));
        re.putString(HostGate.KEY_VIP_NICK, local.getString(HostGate.KEY_VIP_NICK, ""));
        re.putLong(HostGate.KEY_VIP_EXPIRE, local.getLong(HostGate.KEY_VIP_EXPIRE, 0L));
        re.putString(HostGate.KEY_VIP_PLAN, local.getString(HostGate.KEY_VIP_PLAN, ""));
        re.putLong(HostGate.KEY_VIP_DAYS, local.getLong(HostGate.KEY_VIP_DAYS, 0L));
        re.putString(HostGate.KEY_VIP_TOKEN, vipOk && vipToken != null ? vipToken : "");
        re.putString(HostGate.KEY_VIP_DEV_ID, vipOk && vipDev != null ? vipDev : "");
        re.putString(HostGate.KEY_SYNC_KEY, syncKey);
        if (!re.commit()) {
            throw new IllegalStateException("写远程 prefs 失败");
        }

        // 2) 本地也存一份：模块 App 的「勾选校验」卡片直接读本地，不依赖服务随时在线。
        SharedPreferences.Editor le = local.edit();
        le.putLong(HostGate.KEY_AT, now);
        for (String req : HostGate.REQUIRED) {
            le.putBoolean(HostGate.CHECKED + req, set.contains(req));
        }
        le.putString("scope_list", list);
        le.putString(HostGate.KEY_SYNC_KEY, syncKey);
        le.commit();

        return "已读到 " + set.size() + " 个勾选宿主";
    }

    public interface UnlockCallback {
        void onDone(boolean ok, String message);
    }

    /** 当前作用域里还缺哪些「VIP 附加宿主」（极速版 / 火山版 / 精选 / 红果）。 */
    public static List<String> missingExtra() {
        List<String> out = new ArrayList<>();
        Set<String> have = new HashSet<>();
        try {
            XposedService service = sService;
            List<String> cur = service == null ? null : service.getScope();
            if (cur != null) {
                have.addAll(cur);
            }
        } catch (Throwable ignored) {
        }
        for (String pkg : HostGate.EXTRA) {
            if (!have.contains(pkg)) {
                out.add(pkg);
            }
        }
        return out;
    }

    /**
     * VIP 解锁其他应用：向框架申请把 {@link HostGate#EXTRA} 这 4 个宿主加进作用域。
     *
     * <p>APK 里 {@code scope.list} 只固定了抖音一个，所以未捐赠时 LSPosed 的作用域页
     * 只显示抖音；成为 VIP 后调用这里，由框架弹出确认（不同 LSPosed 版本表现不同），
     * 同意后这 4 个应用就会出现在作用域列表里并开始被hook。
     * 框架不支持或拒绝时通过 {@code cb} 返回原因，宿主面板会提示手动勾选。
     */
    public static void unlockExtra(final Context ctx, final UnlockCallback cb) {
        final XposedService service = sService;
        if (service == null) {
            if (cb != null) {
                cb.onDone(false, "还没连上 LSPosed 服务，重启抖牛 App 再试");
            }
            return;
        }
        final List<String> want = missingExtra();
        if (want.isEmpty()) {
            if (ctx != null) {
                refreshAsync(ctx, null);
            }
            if (cb != null) {
                cb.onDone(true, "其他应用都已解锁");
            }
            return;
        }
        try {
            service.requestScope(want, new XposedService.OnScopeEventListener() {
                @Override
                public void onScopeRequestApproved(List<String> scopes) {
                    if (ctx != null) {
                        refreshAsync(ctx, null);
                    }
                    if (cb != null) {
                        cb.onDone(true, "已解锁 " + want.size() + " 个应用，重新打开对应应用即可生效");
                    }
                }

                @Override
                public void onScopeRequestFailed(String message) {
                    if (cb != null) {
                        cb.onDone(false, message == null || message.isEmpty()
                                ? "LSPosed 没有同意这次作用域申请"
                                : message);
                    }
                }
            });
        } catch (Throwable t) {
            if (cb != null) {
                cb.onDone(false, "当前框架不支持自动解锁（" + t.getClass().getSimpleName()
                        + "），请在 LSPosed 里手动勾选另外 4 个应用");
            }
        }
    }

    private static String join(Set<String> set) {
        StringBuilder sb = new StringBuilder();
        for (String s : set) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(s);
        }
        return sb.toString();
    }
}
