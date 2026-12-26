package com.doudi.module.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import com.doudi.module.ui.VpnActivity;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

import hev.sockstun.TProxyService;

/**
 * 「IP 属地定位」的 VPN 服务。
 *
 * <p>只接管抖音（addAllowedApplication），其余 App 以及模块 App 自己的流量都直连。
 * 底层用 hev-socks5-tunnel（sockstun 的 native 库）做 tun2socks：
 * 抖音的 TCP/UDP 包进 TUN → 原生库经 SOCKS5 节点发出 → 抖音看到的出口 IP 就是节点所在省份。
 * IPv6 也加了 ::/0 路由进隧道，避免抖音绕过 IPv4 走 IPv6 把真实地址漏出去。
 */
public final class DouDiVpnService extends VpnService {

    public static final String ACTION_CONNECT = "com.doudi.module.vpn.CONNECT";
    public static final String ACTION_DISCONNECT = "com.doudi.module.vpn.DISCONNECT";
    public static final String EXTRA_NODE = "node";
    public static final String EXTRA_HOST_PKG = "host_pkg";

    private static final String CHANNEL_ID = "doudi_vpn";
    private static final int NOTIF_ID = 2001;

    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile boolean wantConnected;
    private volatile VpnNode currentNode;
    private volatile String hostPkg = "com.ss.android.ugc.aweme";
    private ParcelFileDescriptor tunFd;
    private LocalBridge bridge;
    private ConnectivityManager.NetworkCallback netCallback;
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!wantConnected) {
                return;
            }
            try {
                if (tunFd != null && !TProxyService.TProxyIsRunning()) {
                    VpnState.lastError = "隧道已停止，正在自动重连";
                    restartTunnel();
                }
            } catch (Throwable ignored) {
            }
            main.postDelayed(this, 12000L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_DISCONNECT.equals(action)) {
            wantConnected = false;
            main.removeCallbacks(watchdog);
            teardown();
            VpnState.reset("已断开");
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        // 未捐赠：任何连接请求都不放行（VPN 是捐赠开启全部功能后才有的能力）
        if (!com.doudi.module.vip.VipManager.isVipInApp(this)) {
            VpnState.reset("未捐赠：需先捐赠开启全部功能");
            try {
                startForegroundCompat("未捐赠，已拦截");
            } catch (Throwable ignored) {
            }
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        // 先起前台通知，避免 startForegroundService 5 秒超时
        startForegroundCompat("正在连接…");

        VpnNode node = null;
        String raw = intent == null ? null : intent.getStringExtra(EXTRA_NODE);
        if (raw != null && !raw.isEmpty()) {
            try {
                node = VpnNode.fromJson(new JSONObject(raw));
            } catch (Throwable ignored) {
            }
        }
        if (node == null) {
            node = VpnStore.findById(VpnStore.nodes(this), VpnStore.selectedId(this));
        }
        String pkg = intent == null ? null : intent.getStringExtra(EXTRA_HOST_PKG);
        if (pkg == null || pkg.isEmpty()) {
            pkg = VpnStore.hostPkg(this);
        }
        if (node == null) {
            VpnState.reset("未选择节点");
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        final VpnNode target = node;
        final String targetPkg = pkg;
        wantConnected = true;
        currentNode = target;
        hostPkg = targetPkg;
        VpnState.status = "正在连接…";
        VpnState.nodeName = target.name;
        VpnState.lastError = "";
        new Thread(() -> doConnect(target, targetPkg), "doudi-vpn-connect").start();
        return START_STICKY;
    }

    private void doConnect(VpnNode node, String pkg) {
        try {
            teardown();
            VpnState.connected = false;
            VpnState.egressIp = "";
            VpnState.egressRegion = "";
            VpnState.egressIsp = "";
            VpnState.status = "正在连接…";

            String upstreamAddr;
            int upstreamPort;
            if (node.isHttp()) {
                HttpBridge b = new HttpBridge(node.host, node.port, node.user, node.pass);
                b.start();
                bridge = b;
                upstreamAddr = "127.0.0.1";
                upstreamPort = b.localPort();
            } else if (node.isAnyTls()) {
                // AnyTLS 节点：隧道上游指向本地 SOCKS5→AnyTLS 桥，由桥走 TLS 多路复用
                AnyTlsBridge b = new AnyTlsBridge(node);
                b.start();
                bridge = b;
                upstreamAddr = "127.0.0.1";
                upstreamPort = b.localPort();
            } else {
                String resolved = resolveIpv4(node.host);
                if (resolved == null) {
                    fail("解析节点地址失败: " + node.host);
                    return;
                }
                upstreamAddr = resolved;
                upstreamPort = node.port;
            }

            Builder builder = new Builder();
            builder.setBlocking(false);
            builder.setMtu(8500);
            builder.addAddress("198.18.0.1", 32);
            builder.addRoute("0.0.0.0", 0);
            // 不把 IPv6 拉进 VPN：AnyTLS 机场服务端多为 IPv4-only，抖音走 IPv6 目标会
            // “no IPv4 address available” 全部失败（评论发不出去、连接风暴）。
            // VPN 网络只给 IPv4，App 的 IPv6 连接会立刻 unreachable 并回退 IPv4 进隧道，不会泄漏。
            builder.addDnsServer("198.18.0.2");
            boolean global = VpnStore.globalMode(this);
            VpnLog.i("connect node=" + node.name + " proto=" + node.protoLabel() + " ep=" + node.endpoint()
                    + " mode=" + (global ? "global" : "only:" + pkg) + " hevPort=" + upstreamPort);
            builder.setSession("DouDi VPN · " + (global ? "全局" : "仅抖音") + " · " + (node.name == null ? "" : node.name));
            if (global) {
                // 全局模式：不限制 allowed apps，所有 App 走隧道；只排除模块自身，防止节点连接自己绕回 TUN 成环
                try {
                    builder.addDisallowedApplication(getPackageName());
                } catch (Throwable t) {
                    fail("全局模式排除模块自身失败: " + t.getClass().getSimpleName());
                    return;
                }
            } else {
                // 仅抖音模式：只让宿主（抖音）的流量走隧道，浏览器/其它 App 仍直连真实网络
                try {
                    builder.addAllowedApplication(pkg);
                } catch (PackageManager.NameNotFoundException e) {
                    fail("找不到宿主应用 " + pkg);
                    return;
                }
            }
            ParcelFileDescriptor fd = builder.establish();
            if (fd == null) {
                fail("VPN 未授权或被系统拒绝");
                return;
            }

            File conf = new File(getCacheDir(), "hev-vpn.conf");
            String yaml = buildConfig(upstreamAddr, upstreamPort, node);
            try (FileOutputStream fos = new FileOutputStream(conf, false)) {
                fos.write(yaml.getBytes(StandardCharsets.UTF_8));
            }
            TProxyService.load();
            boolean started = TProxyService.TProxyStartService(conf.getAbsolutePath(), fd.getFd());
            VpnLog.i("hev start=" + started);
            if (!started) {
                try {
                    fd.close();
                } catch (Throwable ignored) {
                }
                fail("隧道启动失败（节点不可达或配置错误）");
                return;
            }
            tunFd = fd;
            VpnState.connected = true;
            VpnState.status = global ? "已连接（全局）" : "已连接（仅抖音）";
            VpnState.nodeName = node.name;
            VpnState.connectedAt = System.currentTimeMillis();
            VpnState.lastError = "";
            updateNotification("已连接 · " + (global ? "全局" : "仅抖音") + " · " + node.name + " · " + node.endpoint());
            main.removeCallbacks(watchdog);
            main.postDelayed(watchdog, 12000L);
            registerNetworkCallback();
            runEgressCheck(node);
        } catch (Throwable t) {
            fail("连接失败: " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    private void runEgressCheck(VpnNode node) {
        new Thread(() -> {
            EgressChecker.Result r = EgressChecker.check(node, 8000);
            VpnLog.i("egress check ok=" + r.ok + " ip=" + r.ip + " region=" + r.region + " ms=" + r.ms
                    + " err=" + (r.error == null ? "" : r.error));
            if (r.ok) {
                VpnState.egressIp = r.ip;
                VpnState.egressRegion = r.region;
                VpnState.egressIsp = r.isp;
                updateNotification("已连接 · " + VpnState.egressRegion + " · " + r.ip);
            } else {
                VpnState.lastError = "出口检测失败: " + r.error;
            }
        }, "doudi-vpn-egress").start();
    }

    private void fail(String msg) {
        VpnState.connected = false;
        VpnState.status = "连接失败";
        VpnState.lastError = msg;
        wantConnected = false;
        teardown();
        stopForeground(true);
        stopSelf();
    }

    private String resolveIpv4(String host) {
        try {
            InetAddress[] all = InetAddress.getAllByName(host);
            for (InetAddress a : all) {
                if (a.getAddress().length == 4) {
                    return a.getHostAddress();
                }
            }
            if (all.length > 0) {
                return all[0].getHostAddress();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String yamlQuote(String s) {
        if (s == null) {
            return "''";
        }
        return "'" + s.replace("'", "''") + "'";
    }

    private static String buildConfig(String addr, int port, VpnNode node) {
        StringBuilder sb = new StringBuilder();
        sb.append("misc:\n");
        sb.append("  task-stack-size: 81920\n");
        sb.append("tunnel:\n");
        sb.append("  mtu: 8500\n");
        sb.append("  ipv4: 198.18.0.1\n");
        sb.append("  ipv6: 'fc00::1'\n");
        sb.append("  icmp: 'reply'\n");
        sb.append("socks5:\n");
        sb.append("  port: ").append(port).append("\n");
        sb.append("  address: ").append(yamlQuote(addr)).append("\n");
        sb.append("  domain-address-type: 'unspec'\n");
        sb.append("  udp: 'udp'\n");
        if (node.user != null && !node.user.isEmpty()) {
            sb.append("  username: ").append(yamlQuote(node.user)).append("\n");
            sb.append("  password: ").append(yamlQuote(node.pass == null ? "" : node.pass)).append("\n");
        }
        sb.append("mapdns:\n");
        sb.append("  address: 198.18.0.2\n");
        sb.append("  port: 53\n");
        sb.append("  network: 100.64.0.0\n");
        sb.append("  netmask: 255.192.0.0\n");
        sb.append("  cache-size: 10000\n");
        return sb.toString();
    }

    /** 网络切换（WiFi/移动数据互换）后重建隧道；做 1.5 秒防抖。 */
    private void registerNetworkCallback() {
        try {
            if (netCallback != null) {
                return;
            }
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            netCallback = new ConnectivityManager.NetworkCallback() {
                /** 注册时刻。registerNetworkCallback 会对「当前已存在的网络」立刻回调一次 onAvailable，
                 *  那不是网络切换；忽略注册后 1 秒内的回调，否则每次连上就触发重连，隧道永远在「正在重连…」。 */
                private final long registeredAt = android.os.SystemClock.elapsedRealtime();
                private boolean initialSkipped;

                @Override
                public void onAvailable(Network network) {
                    long age = android.os.SystemClock.elapsedRealtime() - registeredAt;
                    if (!initialSkipped && age < 1000L) {
                        initialSkipped = true;
                        return;
                    }
                    if (wantConnected) {
                        VpnLog.i("network available (age=" + age + "ms)，1.5s 后重连隧道");
                        main.removeCallbacks(reconnectTask);
                        main.postDelayed(reconnectTask, 1500L);
                    }
                }

                @Override
                public void onLost(Network network) {
                    if (wantConnected) {
                        VpnLog.i("network lost，1.5s 后重连隧道");
                        main.removeCallbacks(reconnectTask);
                        main.postDelayed(reconnectTask, 1500L);
                    }
                }
            };
            // 只监听真实的非 VPN 网络：请求里带 NOT_VPN，否则 VPN 自身建成也会触发 onAvailable → 又重连 → 死循环
            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build();
            cm.registerNetworkCallback(req, netCallback);
        } catch (Throwable ignored) {
        }
    }

    private final Runnable reconnectTask = new Runnable() {
        @Override
        public void run() {
            if (wantConnected && currentNode != null) {
                VpnState.status = "网络切换，正在重连…";
                restartTunnel();
            }
        }
    };

    private void restartTunnel() {
        if (!wantConnected || currentNode == null) {
            return;
        }
        final VpnNode node = currentNode;
        final String pkg = hostPkg;
        new Thread(() -> {
            teardown();
            if (wantConnected) {
                doConnect(node, pkg);
            }
        }, "doudi-vpn-reconnect").start();
    }

    /** 停掉隧道与桥，但不改 wantConnected。 */
    private void teardown() {
        unregisterNetworkCallback();
        try {
            TProxyService.TProxyStopService();
        } catch (Throwable ignored) {
        }
        if (tunFd != null) {
            try {
                tunFd.close();
            } catch (Throwable ignored) {
            }
            tunFd = null;
        }
        if (bridge != null) {
            try {
                bridge.stop();
            } catch (Throwable ignored) {
            }
            bridge = null;
        }
        VpnState.connected = false;
    }

    private void unregisterNetworkCallback() {
        if (netCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    cm.unregisterNetworkCallback(netCallback);
                }
            } catch (Throwable ignored) {
            }
            netCallback = null;
        }
    }

    @Override
    public void onRevoke() {
        wantConnected = false;
        main.removeCallbacks(watchdog);
        main.removeCallbacks(reconnectTask);
        teardown();
        VpnState.reset("已断开（系统撤销授权）");
        stopForeground(true);
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        wantConnected = false;
        main.removeCallbacks(watchdog);
        main.removeCallbacks(reconnectTask);
        teardown();
        super.onDestroy();
    }

    // ---------------- 通知 ----------------

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "抖牛 IP 属地定位",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, VpnActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, DouDiVpnService.class).setAction(ACTION_DISCONNECT);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle("抖牛 · IP 属地定位")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentIntent(pi)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "断开", stopPi).build());
        return b.build();
    }

    private void startForegroundCompat(String text) {
        Notification n = buildNotification(text);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification(text));
            }
        } catch (Throwable ignored) {
        }
    }
}
