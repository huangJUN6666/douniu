package com.doudi.module.vpn;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * 节点测速：给节点列表每行提供一个类似 Clash 的「延迟数字」（毫秒）。
 *
 * <p>做法是通过该节点真实访问一个 generate_204 探测地址，只要收到 HTTP 响应首行就算通，
 * 耗时即显示在节点行右侧；连续几个探测地址都不通则记为超时。
 * 只测 TCP（AnyTLS/HTTP 节点也只支持 TCP），不会改动 VPN 隧道状态。
 */
public final class NodeLatencyTester {

    private static final String[] PROBE_HOSTS = {
            "www.gstatic.com", "cp.cloudflare.com", "connect.rom.miui.com"
    };

    /** 国内节点用国内探测地址：国内代理常屏蔽 gstatic/cloudflare 等境外域名。 */
    private static final String[] PROBE_HOSTS_CN = {
            "myip.ipip.net", "cip.cc", "www.baidu.com"
    };

    /** 测速失败 / 超时。 */
    public static final int FAILED = -1;
    /** 正在测速中（占位状态）。 */
    public static final int TESTING = -2;

    private NodeLatencyTester() {
    }

    /**
     * 通过节点请求探测地址，返回耗时（毫秒）；失败返回 {@link #FAILED}。
     * 调用方应放在后台线程。
     */
    public static int measure(VpnNode node, int timeoutMs) {
        if (node == null || node.host == null || node.host.trim().isEmpty() || node.port <= 0) {
            return FAILED;
        }
        long t0 = System.nanoTime();
        if (node.isAnyTls()) {
            AnyTlsBridge bridge = null;
            try {
                bridge = new AnyTlsBridge(node);
                bridge.start();
                VpnNode local = node.copy();
                local.type = "socks5";
                local.host = "127.0.0.1";
                local.port = bridge.localPort();
                local.user = "";
                local.pass = "";
                if (!ping(local, timeoutMs)) {
                    return FAILED;
                }
                return (int) ((System.nanoTime() - t0) / 1000000L);
            } catch (Throwable t) {
                return FAILED;
            } finally {
                if (bridge != null) {
                    try {
                        bridge.stop();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (!ping(node, timeoutMs)) {
            return FAILED;
        }
        return (int) ((System.nanoTime() - t0) / 1000000L);
    }

    private static boolean ping(VpnNode node, int timeoutMs) {
        boolean cn = EgressChecker.isDomestic(node);
        String[] hosts = cn ? PROBE_HOSTS_CN : PROBE_HOSTS;
        String path = cn ? "/" : "/generate_204";
        for (String host : hosts) {
            // 按 VPN 实际转发路径测（HTTP 代理走 CONNECT 隧道，SOCKS5 走 SOCKS5）
            if (pingTunnel(node, host, path, timeoutMs)) {
                return true;
            }
            if (node.isHttp()) {
                // 少数 HTTP 代理只接受绝对 URI GET，CONNECT 隧道不通时退回老方式再试一次
                try {
                    EgressChecker.proxyHttpGet(node, host, path, timeoutMs);
                    return true;
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    /** 走节点隧道（HTTP 代理 CONNECT / SOCKS5）向 host:80 发一次 GET，收到任意 HTTP 响应行即算通。 */
    private static boolean pingTunnel(VpnNode node, String host, String path, int timeoutMs) {
        Socket s = null;
        try {
            s = EgressChecker.openTunnel(node, host, 80, timeoutMs);
            OutputStream out = s.getOutputStream();
            String req = "GET " + path + " HTTP/1.0\r\n"
                    + "Host: " + host + "\r\n"
                    + "User-Agent: DouDi/1.0\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = s.getInputStream();
            int c;
            int n = 0;
            boolean gotLine = false;
            while ((c = in.read()) >= 0) {
                n++;
                if (c == '\n' || n > 512) {
                    gotLine = true;
                    break;
                }
            }
            return gotLine;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (s != null) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
