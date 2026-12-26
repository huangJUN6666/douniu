package com.doudi.module;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import com.doudi.module.hook.HostGate;
import com.doudi.module.util.Logs;
import com.doudi.module.vip.VipManager;

import org.json.JSONObject;

/**
 * 接收抖音进程里的模块心跳。
 *
 * <h3>为什么用广播而不是 ContentProvider</h3>
 * 模块本来是通过 {@link ConfigProvider} 回写的，但 Android 11 起有包可见性限制：
 * 抖音的 manifest 里没有（也不可能有）指向模块的 {@code <queries>}，
 * 于是它调用 {@code content://com.doudi.module.config} 会直接抛
 * {@code Unknown authority}。广播不受这个限制——只要包名对，系统就投递。
 *
 * <p>发送方要带 {@code FLAG_INCLUDE_STOPPED_PACKAGES}：模块 App 装完没点开过时
 * 处于 stopped 状态，普通广播会被丢掉，表现就是「模块明明在跑，这里却显示未激活」。
 *
 * <h3>安全（防伪造，v2.40 设备绑定版）</h3>
 * 广播是普通广播，任何第三方 App 都能给模块 App 发同样的 action。所以：
 * <ul>
 *   <li>{@code vip=true}：不再相信布尔值也不再打后台，而是要求广播里带
 *       <b>后台签发的设备绑定短令牌</b> + <b>宿主设备私钥对同步内容的 ECDSA 签名</b>：
 *       <ol>
 *         <li>令牌验签通过、未过期；</li>
 *         <li>令牌里的 {@code u} 等于广播 uid；</li>
 *         <li>令牌里的 {@code d} 等于「广播带来的设备公钥」的哈希（令牌确实签给这把设备密钥）；</li>
 *         <li>设备公钥验得过广播签名（广播确实出自持有该设备私钥的宿主）。</li>
 *       </ol>
 *       四条全过才落盘并打 {@link HostGate#KEY_VIP_VERIFIED}。别的设备拿别人的令牌过不了 ③④；
 *       没有令牌 / 旧版令牌一个都过不了；伪造 {@code vip=true} 只会被忽略，不会清掉已有状态。</li>
 *   <li>{@code vip=false}（换号 / 过期 / 撤销）：仍需带 {@code sync_key} 的 HMAC 签名
 *       （密钥在远程 prefs，第三方 App 拿不到）；未签名的撤销广播在本地已核实 VIP 时忽略。</li>
 *   <li>{@link HostGate#ACTION_UNLOCK}：只有本地存在已核实的设备绑定 VIP 才执行。</li>
 *   <li>{@link ScopeReader} 把「设备绑定令牌 + 设备标识」写进远程 prefs 给其他宿主用。</li>
 * </ul>
 */
public final class AliveReceiver extends BroadcastReceiver {

    private static final String TAG = "DouDi/Alive";

    /** 心跳广播的 action，和抖音进程里发的字符串必须一致。 */
    public static final String ACTION_ALIVE = "com.doudi.module.ALIVE";

    /** 串行处理 VIP_SYNC，避免短时间多条广播并发写 prefs。 */
    private static final Object VIP_LOCK = new Object();

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        final String action = intent.getAction();

        // 宿主（面板）同步 VIP 状态 → 必须设备签名 + 设备绑定令牌校验通过才落盘
        if (HostGate.ACTION_VIP_SYNC.equals(action)) {
            onVipSync(app, intent);
            return;
        }
        // 宿主请求刷新勾选状态：读一遍框架作用域写进远程 prefs，宿主那边判定入口要用
        if (HostGate.ACTION_REFRESH.equals(action)) {
            ScopeReader.init(app);
            ScopeReader.refreshAsync(app, null);
            return;
        }
        // 宿主（面板里 VIP 已生效）请求解锁其他应用：让框架把 4 个附加宿主加进作用域
        if (HostGate.ACTION_UNLOCK.equals(action)) {
            // 只认可已核实且设备绑定的捐赠状态，避免任意 App 发广播就能触发作用域申请
            if (isVerifiedVip(app)) {
                ScopeReader.init(app);
                ScopeReader.unlockExtra(app, (ok, msg) ->
                        Log.i("DouDi/Scope", "解锁其他应用: " + ok + " " + msg));
            } else {
                Log.i("DouDi/Scope", "忽略解锁请求：没有经核实的设备绑定捐赠状态");
            }
            return;
        }
        if (!ACTION_ALIVE.equals(action)) {
            return;
        }
        try {
            SharedPreferences prefs =
                    app.getSharedPreferences(Config.PREFS, Context.MODE_PRIVATE);
            SharedPreferences.Editor editor = prefs.edit();
            editor.putLong(ConfigProvider.KEY_ALIVE_AT, System.currentTimeMillis());

            String host = intent.getStringExtra("host");
            if (host != null) {
                editor.putString(ConfigProvider.KEY_ALIVE_HOST, host);
            }
            String version = intent.getStringExtra("version");
            if (version != null) {
                editor.putString(ConfigProvider.KEY_ALIVE_VERSION, version);
            }
            editor.apply();
        } catch (Throwable ignored) {
        }
        // 宿主起来了：顺手把最新的勾选状态读出来，入口判定才看得到
        ScopeReader.init(app);
        ScopeReader.refreshAsync(app, null);
    }

    /**
     * 处理 VIP_SYNC：
     * <ul>
     *   <li>{@code vip=false}：校验 sync_key HMAC 后清本地（原本就不是已核实 VIP 时直接清）；</li>
     *   <li>{@code vip=true}：校验设备绑定令牌 + 宿主设备签名后落盘（不联网）。</li>
     * </ul>
     */
    private void onVipSync(final Context app, Intent intent) {
        final boolean claimed = intent.getBooleanExtra(HostGate.EXTRA_VIP_OK, false);
        final String uid = safe(intent.getStringExtra(HostGate.EXTRA_VIP_UID));
        final String order = VipManager.cleanOrder(
                safe(intent.getStringExtra(HostGate.EXTRA_VIP_ORDER)));
        final String status = safe(intent.getStringExtra(HostGate.EXTRA_VIP_STATUS));
        final long expire = intent.getLongExtra(HostGate.EXTRA_VIP_EXPIRE, 0L);
        final String sign = safe(intent.getStringExtra(HostGate.EXTRA_VIP_SIGN));
        final String nick = safe(intent.getStringExtra(HostGate.EXTRA_VIP_NICK));
        final String plan = safe(intent.getStringExtra(HostGate.EXTRA_VIP_PLAN));
        final int days = intent.getIntExtra(HostGate.EXTRA_VIP_DAYS, 0);
        final String token = safe(intent.getStringExtra(HostGate.EXTRA_VIP_TOKEN));
        final String devPub = safe(intent.getStringExtra(HostGate.EXTRA_VIP_DEV_PUB));
        final String devSign = safe(intent.getStringExtra(HostGate.EXTRA_VIP_DEV_SIGN));

        if (!claimed) {
            // 撤销方向：必须带宿主签名（sync_key 在远程 prefs，普通第三方 App 拿不到）。
            // 本地本来就不是已验证 VIP 时直接接受（清成未捐赠无损害）。
            synchronized (VIP_LOCK) {
                if (isVerifiedVip(app)
                        && !VipManager.verifySyncSign(app, false, uid, order, status, expire, sign)) {
                    Logs.add("VIP：忽略未签名的撤销同步请求 uid=" + uid);
                    return;
                }
                writeLocal(app, false, uid, order, status,
                        safe(intent.getStringExtra(HostGate.EXTRA_VIP_REASON)),
                        nick, expire, plan, days, "", "", "");
            }
            ScopeReader.init(app);
            ScopeReader.refreshNow(app, null);
            return;
        }

        // 开通方向：令牌必须绑定广播里的设备公钥，且广播必须由该设备私钥签名
        final boolean tokenOk = VipManager.tokenBoundToDevice(token, uid, devPub);
        final boolean signOk = !devSign.isEmpty() && VipManager.verifyWithDevice(
                devPub, VipManager.syncDeviceMessage(true, uid, token, devPub), devSign);
        if (!tokenOk || !signOk) {
            Logs.add("VIP：忽略非法开通同步（token=" + tokenOk + " sign=" + signOk
                    + "） uid=" + uid);
            return;
        }
        final JSONObject tk = VipManager.verifyToken(token);
        if (tk == null) {
            return;
        }
        final boolean permanent = tk.optInt("p", 0) == 1;
        final long realExpire = permanent ? 0L : tk.optLong("x", 0L);
        if (!permanent && realExpire > 0L && realExpire <= VipManager.nowMs()) {
            Logs.add("VIP：忽略已过期的开通同步 uid=" + uid);
            return;
        }
        final String devId = tk.optString("d", "");
        final String tokenUid = tk.optString("u", "");
        final String realOrder = !order.isEmpty() ? order : tk.optString("o", "");
        synchronized (VIP_LOCK) {
            writeLocal(app, true, tokenUid, realOrder, "approved", "", nick,
                    realExpire, plan, days, token, devId, devPub);
        }
        Logs.add("VIP：设备 " + devId + " 同步通过，写入本机 uid=" + tokenUid
                + (permanent ? "（永久）" : " 到期 " + VipManager.formatTime(realExpire))
                + " 令牌到期 " + VipManager.formatTime(tk.optLong("e", 0L)));
        ScopeReader.init(app);
        ScopeReader.refreshNow(app, null);
    }

    /**
     * 写入模块 App 本地的 vip 同步资料（{@code doudi_hosts}）。
     * 只有 ok=true 且令牌验签、uid、设备标识全对上才把 {@link HostGate#KEY_VIP_VERIFIED} 置真。
     */
    private static void writeLocal(Context ctx, boolean ok, String uid, String order,
                                   String status, String reason, String nick, long expire,
                                   String plan, int days, String token, String devId,
                                   String devPub) {
        // 只有「令牌验签通过 + 未过期 + 令牌里的抖音号/设备标识与资料一致」才真正算 VIP
        final boolean valid = ok
                && !safe(uid).isEmpty()
                && !safe(devId).isEmpty()
                && safe(uid).equals(VipManager.tokenUid(token))
                && safe(devId).equals(VipManager.tokenDev(token))
                && VipManager.tokenValidStandalone(token);
        try {
            long now = System.currentTimeMillis();
            SharedPreferences.Editor e = ctx
                    .getSharedPreferences(HostGate.GROUP, Context.MODE_PRIVATE).edit();
            e.putBoolean(HostGate.KEY_VIP_OK, valid)
                    .putString(HostGate.KEY_VIP_UID, safe(uid))
                    .putLong(HostGate.KEY_VIP_AT, now)
                    .putString(HostGate.KEY_VIP_ORDER, safe(order))
                    .putString(HostGate.KEY_VIP_STATUS, safe(status))
                    .putString(HostGate.KEY_VIP_REASON, safe(reason))
                    .putString(HostGate.KEY_VIP_NICK, safe(nick))
                    .putLong(HostGate.KEY_VIP_EXPIRE, expire)
                    .putString(HostGate.KEY_VIP_PLAN, safe(plan))
                    .putLong(HostGate.KEY_VIP_DAYS, days)
                    .putString(HostGate.KEY_VIP_TOKEN, valid ? safe(token) : "")
                    .putString(HostGate.KEY_VIP_DEV_ID, valid ? safe(devId) : "")
                    .putString(HostGate.KEY_VIP_DEV_PUB, valid ? safe(devPub) : "")
                    .putBoolean(HostGate.KEY_VIP_VERIFIED, valid)
                    .putString(HostGate.KEY_VIP_VERIFY_KEY, valid ? safe(order) + "|" + uid : "")
                    .putLong(HostGate.KEY_VIP_VERIFY_AT, valid ? now : 0L)
                    .commit();
        } catch (Throwable ignored) {
        }
    }

    /** 本地是否已有「令牌验签通过 + 设备绑定对上」的 VIP 状态。 */
    private static boolean isVerifiedVip(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(HostGate.GROUP,
                    Context.MODE_PRIVATE);
            if (!sp.getBoolean(HostGate.KEY_VIP_OK, false)
                    || !sp.getBoolean(HostGate.KEY_VIP_VERIFIED, false)) {
                return false;
            }
            String token = sp.getString(HostGate.KEY_VIP_TOKEN, "");
            String dev = sp.getString(HostGate.KEY_VIP_DEV_ID, "");
            if (dev == null || dev.isEmpty()) {
                return false;
            }
            return dev.equals(VipManager.tokenDev(token))
                    && VipManager.tokenValidStandalone(token);
        } catch (Throwable t) {
            return false;
        }
    }
}
