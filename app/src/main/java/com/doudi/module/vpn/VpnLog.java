package com.doudi.module.vpn;

import android.util.Log;

/**
 * VPN 链路日志（logcat tag: DouDiVpn）。
 * adb logcat -s DouDiVpn 可看：连接模式/节点、隧道启动、AnyTLS 桥每条流的目标域名与失败原因。
 */
public final class VpnLog {

    public static final String TAG = "DouDiVpn";

    private VpnLog() {
    }

    public static void i(String msg) {
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    public static void w(String msg) {
        try {
            Log.w(TAG, msg);
        } catch (Throwable ignored) {
        }
    }
}
