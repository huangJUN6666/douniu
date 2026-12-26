package com.doudi.module.vpn;

/**
 * VPN 服务的运行状态。VpnActivity 和 DouDiVpnService 同在模块 App 主进程，
 * 直接共享静态字段即可，不用跨进程通信。
 */
public final class VpnState {

    public static volatile boolean connected;
    public static volatile String status = "未连接";
    public static volatile String nodeName = "";
    public static volatile String egressIp = "";
    public static volatile String egressRegion = "";
    public static volatile String egressIsp = "";
    public static volatile String lastError = "";
    public static volatile long connectedAt = 0L;

    private VpnState() {
    }

    public static synchronized void reset(String msg) {
        connected = false;
        status = msg;
        nodeName = "";
        egressIp = "";
        egressRegion = "";
        egressIsp = "";
        lastError = "";
        connectedAt = 0L;
    }
}
