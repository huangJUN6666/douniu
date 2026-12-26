package com.doudi.module.vpn;

/**
 * 本地 SOCKS5 桥：hev-socks5-tunnel 只认 SOCKS5 上游，HTTP / AnyTLS 节点都由桥翻译。
 * 桥只监听 127.0.0.1 的临时端口，随 VPN 服务起停。
 */
public interface LocalBridge {
    int localPort();

    void start();

    void stop();
}
