package com.doudi.module.vpn;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 出口自检：不经过 VPN，直接连到节点，再经节点访问 IP 查询接口，
 * 拿到「这个节点在抖音眼里是什么出口 IP / 归属地」。
 */
public final class EgressChecker {

    public static final class Result {
        public boolean ok;
        public String ip = "";
        public String region = "";
        public String isp = "";
        public String error = "";
        public String raw = "";
        /** 整次探测耗时（毫秒），节点列表里像 Clash 那样显示延迟数字。 */
        public int ms;
    }

    private EgressChecker() {
    }

    public static Result check(VpnNode node, int timeoutMs) {
        long t0 = System.nanoTime();
        Result r = (node != null && node.isAnyTls())
                ? checkViaBridge(node, timeoutMs, false)
                : checkInner(node, timeoutMs);
        r.ms = (int) ((System.nanoTime() - t0) / 1000000L);
        return r;
    }

    /**
     * AnyTLS 节点没法像 SOCKS5/HTTP 那样用裸 Socket 直接说协议，就在本地起一个临时
     * SOCKS5→AnyTLS 桥，然后拿「127.0.0.1:桥端口」当普通 SOCKS5 节点跑完整自检。
     */
    private static Result checkViaBridge(VpnNode node, int timeoutMs, boolean fast) {
        AnyTlsBridge b = null;
        try {
            b = new AnyTlsBridge(node);
            b.start();
            VpnNode local = node.copy();
            local.type = "socks5";
            local.host = "127.0.0.1";
            local.port = b.localPort();
            local.user = "";
            local.pass = "";
            Result r = fast ? checkFastInner(local, timeoutMs) : checkInner(local, timeoutMs);
            if (!r.ok) {
                String be = b.lastError();
                if (be != null && !be.isEmpty()) {
                    r.error = be + (r.error == null || r.error.isEmpty() ? "" : " (" + r.error + ")");
                }
            }
            return r;
        } catch (Throwable t) {
            Result r = new Result();
            r.error = "AnyTLS: " + t.getClass().getSimpleName() + " " + t.getMessage();
            return r;
        } finally {
            if (b != null) {
                try {
                    b.stop();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 国内节点（province 为大陆省份）：免费国内代理一般只放行国内域名，境外查询接口会被 503/超时。 */
    static boolean isDomestic(VpnNode node) {
        String p = node == null || node.province == null ? "" : node.province.trim();
        if (p.isEmpty() || "境外".equals(p) || "香港".equals(p) || "澳门".equals(p) || "台湾".equals(p)) {
            return false;
        }
        for (String x : VpnStore.PROVINCES) {
            if (x.equals(p)) {
                return true;
            }
        }
        return false;
    }

    private static void appendErr(StringBuilder sb, String tag, String msg) {
        if (msg == null || msg.isEmpty()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(" | ");
        }
        sb.append(tag).append(": ").append(msg);
    }

    private static Result checkInner(VpnNode node, int timeoutMs) {
        Result r = new Result();
        if (node == null || node.host == null || node.host.trim().isEmpty()) {
            r.error = "节点未填写服务器地址";
            return r;
        }
        boolean domestic = isDomestic(node);
        // 国内节点优先国内查询点（myip.ipip.net / cip.cc）；境外节点优先 ip-api / ipinfo
        String[] order = domestic
                ? new String[]{"ipip", "cip", "ipapi", "ipinfo"}
                : new String[]{"ipapi", "ipinfo", "ipip", "cip"};
        StringBuilder errs = new StringBuilder();
        for (String k : order) {
            try {
                Result x;
                if ("ipapi".equals(k)) {
                    x = checkIpApi(node, timeoutMs);
                } else if ("ipinfo".equals(k)) {
                    x = checkIpInfo(node, timeoutMs);
                } else if ("ipip".equals(k)) {
                    x = checkIpip(node, timeoutMs);
                } else {
                    x = checkCip(node, timeoutMs);
                }
                if (x.ok) {
                    return x;
                }
                appendErr(errs, k, x.error);
            } catch (Throwable t) {
                appendErr(errs, k, t.getClass().getSimpleName() + " " + t.getMessage());
            }
        }
        r.error = errs.length() > 0 ? errs.toString() : "节点无响应";
        return r;
    }

    /**
     * 经节点向 host:80 发 HTTP GET。
     *
     * <p>HTTP 代理优先按 VPN 实际转发方式走 CONNECT 隧道（和 {@link HttpBridge} 一致），
     * CONNECT 失败（少数代理只支持绝对 URI）再退回 {@link #proxyHttpGet}。
     * SOCKS5 节点本来就走隧道。
     */
    private static String httpNodeGet(VpnNode node, String host, String path, int timeoutMs) throws IOException {
        if (node.isHttp()) {
            Socket s = null;
            try {
                s = openTunnel(node, host, 80, timeoutMs);
                return httpGet(s, host, 80, path, false);
            } catch (IOException first) {
                closeQuietly(s);
                try {
                    return proxyHttpGet(node, host, path, timeoutMs);
                } catch (IOException second) {
                    throw first;
                }
            }
        }
        Socket s = openTunnel(node, host, 80, timeoutMs);
        try {
            return httpGet(s, host, 80, path, false);
        } finally {
            closeQuietly(s);
        }
    }

    /** 国内节点出口检测 1：myip.ipip.net（纯 HTTP 文本，国内代理基本都放行）。 */
    private static Result checkIpip(VpnNode node, int timeoutMs) throws IOException {
        Result r = new Result();
        String body = httpNodeGet(node, "myip.ipip.net", "/", timeoutMs);
        r.raw = body;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d{1,3}(?:\\.\\d{1,3}){3})").matcher(body);
        if (!m.find()) {
            r.error = "ipip 返回格式异常";
            return r;
        }
        r.ip = m.group(1);
        int idx = body.indexOf("来自于");
        if (idx >= 0) {
            String rest = body.substring(idx + 3);
            rest = rest.replace("：", " ").replace(":", " ").trim();
            int nl = rest.indexOf('\n');
            if (nl >= 0) {
                rest = rest.substring(0, nl);
            }
            r.region = rest.replaceAll("\\s+", " ").trim();
        }
        r.ok = !r.ip.isEmpty();
        if (!r.ok) {
            r.error = "ipip 未返回 IP";
        }
        return r;
    }

    /** 国内节点出口检测 2：cip.cc（纯 HTTP 文本）。 */
    private static Result checkCip(VpnNode node, int timeoutMs) throws IOException {
        Result r = new Result();
        String body = httpNodeGet(node, "cip.cc", "/", timeoutMs);
        r.raw = body;
        String region = "";
        String isp = "";
        for (String line : body.split("\\r?\\n")) {
            String t = line.trim();
            int c = t.indexOf(':');
            if (c < 0) {
                continue;
            }
            String key = t.substring(0, c).trim();
            String val = t.substring(c + 1).trim();
            if ("IP".equalsIgnoreCase(key)) {
                r.ip = val;
            } else if ("地址".equals(key) && region.isEmpty()) {
                region = val;
            } else if ("运营商".equals(key) && isp.isEmpty()) {
                isp = val;
            }
        }
        r.region = region;
        r.isp = isp;
        r.ok = !r.ip.isEmpty() && !region.isEmpty();
        if (!r.ok) {
            r.error = "cip 返回格式异常";
        }
        return r;
    }

    /** 经 HTTP 代理用「绝对 URI」发 GET（不建 CONNECT 隧道），适合 HTTP 代理 + 80 端口目标。 */
    static String proxyHttpGet(VpnNode node, String host, String path, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(node.host, node.port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            OutputStream out = s.getOutputStream();
            StringBuilder sb = new StringBuilder();
            sb.append("GET http://").append(host).append(path).append(" HTTP/1.1\r\n");
            sb.append("Host: ").append(host).append("\r\n");
            if (node.user != null && !node.user.isEmpty()) {
                String token = android.util.Base64.encodeToString(
                        (node.user + ":" + (node.pass == null ? "" : node.pass)).getBytes(StandardCharsets.UTF_8),
                        android.util.Base64.NO_WRAP);
                sb.append("Proxy-Authorization: Basic ").append(token).append("\r\n");
            }
            sb.append("User-Agent: Mozilla/5.0 (Linux; Android 14) DouDi/1.0\r\n");
            sb.append("Accept: */*\r\nConnection: close\r\n\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            try {
                while ((n = in.read(buf)) > 0) {
                    all.write(buf, 0, n);
                    if (all.size() > 256 * 1024) {
                        break;
                    }
                }
            } catch (IOException ignored) {
            }
            String text = new String(all.toByteArray(), StandardCharsets.UTF_8);
            int idx = text.indexOf("\r\n\r\n");
            if (idx < 0) {
                throw new IOException("HTTP 响应不完整");
            }
            String headers = text.substring(0, idx);
            String body = text.substring(idx + 4);
            String first = headers.split("\r\n", 2)[0];
            if (!(first.contains(" 200") || first.contains(" 204") || first.contains(" 301") || first.contains(" 302"))) {
                throw new IOException("HTTP " + first);
            }
            if (headers.toLowerCase().contains("transfer-encoding: chunked")) {
                body = dechunk(body);
            }
            return body;
        } finally {
            closeQuietly(s);
        }
    }

    /** 只走 ip-api 的快速检测，给批量导入免费节点用（失败就跳过，不兜底重试）。 */
    public static Result checkFast(VpnNode node, int timeoutMs) {
        long t0 = System.nanoTime();
        Result r = (node != null && node.isAnyTls())
                ? checkViaBridge(node, timeoutMs, true)
                : checkFastInner(node, timeoutMs);
        r.ms = (int) ((System.nanoTime() - t0) / 1000000L);
        return r;
    }

    private static Result checkFastInner(VpnNode node, int timeoutMs) {
        Result r = new Result();
        if (node == null || node.host == null || node.host.trim().isEmpty()) {
            r.error = "节点未填写服务器地址";
            return r;
        }
        try {
            return checkIpApi(node, timeoutMs);
        } catch (Throwable t) {
            r.error = t.getClass().getSimpleName() + " " + t.getMessage();
            return r;
        }
    }

    private static Result checkIpApi(VpnNode node, int timeoutMs) throws IOException {
        Result r = new Result();
        String ipApiPath = "/json/?lang=zh-CN&fields=status,message,country,regionName,city,isp,query";
        String body = httpNodeGet(node, "ip-api.com", ipApiPath, timeoutMs);
        try {
            r.raw = body;
            JSONObject o = new JSONObject(body.trim());
            if (!"success".equalsIgnoreCase(o.optString("status"))) {
                r.error = "ip-api: " + o.optString("message", "查询失败");
                return r;
            }
            r.ip = o.optString("query", "");
            String country = o.optString("country", "");
            String region = o.optString("regionName", "");
            String city = o.optString("city", "");
            StringBuilder sb = new StringBuilder();
            if (!country.isEmpty()) {
                sb.append(country).append(' ');
            }
            if (!region.isEmpty()) {
                sb.append(region).append(' ');
            }
            if (!city.isEmpty()) {
                sb.append(city);
            }
            r.region = sb.toString().trim();
            r.isp = o.optString("isp", "");
            r.ok = !r.ip.isEmpty();
            return r;
        } catch (Exception e) {
            r.error = "ip-api 解析失败: " + e.getMessage();
            return r;
        }
    }

    private static Result checkIpInfo(VpnNode node, int timeoutMs) throws IOException {
        Result r = new Result();
        Socket s = openTunnel(node, "ipinfo.io", 443, timeoutMs);
        try {
            String body = httpGet(s, "ipinfo.io", 443, "/json", true);
            r.raw = body;
            JSONObject o = new JSONObject(body.trim());
            r.ip = o.optString("ip", "");
            String country = o.optString("country", "");
            String region = o.optString("region", "");
            String city = o.optString("city", "");
            r.region = (country + " " + region + " " + city).trim();
            r.isp = o.optString("org", "");
            r.ok = !r.ip.isEmpty();
            if (!r.ok) {
                r.error = "ipinfo 返回空 IP";
            }
            return r;
        } catch (Exception e) {
            r.error = "ipinfo 解析失败: " + e.getMessage();
            return r;
        } finally {
            closeQuietly(s);
        }
    }

    /** 建立一条经节点到 targetHost:targetPort 的 TCP 隧道（NodeLatencyTester 也复用）。 */
    static Socket openTunnel(VpnNode node, String targetHost, int targetPort, int timeoutMs) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(node.host, node.port), timeoutMs);
        s.setSoTimeout(timeoutMs);
        try {
            if (node.isHttp()) {
                httpConnect(s, node, targetHost, targetPort);
            } else {
                socks5Connect(s, node, targetHost, targetPort);
            }
            return s;
        } catch (IOException e) {
            closeQuietly(s);
            throw e;
        }
    }

    private static void socks5Connect(Socket s, VpnNode node, String host, int port) throws IOException {
        OutputStream out = s.getOutputStream();
        InputStream in = s.getInputStream();
        boolean auth = node.user != null && !node.user.isEmpty();
        // greeting
        if (auth) {
            out.write(new byte[]{0x05, 0x02, 0x00, 0x02});
        } else {
            out.write(new byte[]{0x05, 0x01, 0x00});
        }
        out.flush();
        byte[] head = readN(in, 2);
        if (head[0] != 0x05) {
            throw new IOException("SOCKS5 版本不对: " + (head[0] & 0xFF));
        }
        int method = head[1] & 0xFF;
        if (method == 0x02) {
            if (!auth) {
                throw new IOException("节点要求账号密码");
            }
            byte[] u = node.user.getBytes(StandardCharsets.UTF_8);
            byte[] p = node.pass == null ? new byte[0] : node.pass.getBytes(StandardCharsets.UTF_8);
            if (u.length > 255 || p.length > 255) {
                throw new IOException("账号或密码过长");
            }
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            buf.write(0x01);
            buf.write(u.length);
            buf.write(u);
            buf.write(p.length);
            buf.write(p);
            out.write(buf.toByteArray());
            out.flush();
            byte[] authReply = readN(in, 2);
            if (authReply[1] != 0x00) {
                throw new IOException("SOCKS5 账号密码错误");
            }
        } else if (method == 0xFF) {
            throw new IOException("节点不接受认证方式");
        } else if (method != 0x00) {
            throw new IOException("SOCKS5 方法不支持: " + method);
        }
        // CONNECT domain
        byte[] hb = host.getBytes(StandardCharsets.UTF_8);
        if (hb.length > 255) {
            throw new IOException("目标域名过长");
        }
        ByteArrayOutputStream req = new ByteArrayOutputStream();
        req.write(0x05);
        req.write(0x01);
        req.write(0x00);
        req.write(0x03);
        req.write(hb.length);
        req.write(hb);
        req.write((port >> 8) & 0xFF);
        req.write(port & 0xFF);
        out.write(req.toByteArray());
        out.flush();
        byte[] rep = readN(in, 4);
        if (rep[0] != 0x05) {
            throw new IOException("SOCKS5 应答异常");
        }
        if (rep[1] != 0x00) {
            throw new IOException("SOCKS5 CONNECT 失败 code=" + (rep[1] & 0xFF));
        }
        int atyp = rep[3] & 0xFF;
        if (atyp == 0x01) {
            readN(in, 4 + 2);
        } else if (atyp == 0x04) {
            readN(in, 16 + 2);
        } else if (atyp == 0x03) {
            int len = readN(in, 1)[0] & 0xFF;
            readN(in, len + 2);
        } else {
            throw new IOException("SOCKS5 地址类型异常: " + atyp);
        }
    }

    private static void httpConnect(Socket s, VpnNode node, String host, int port) throws IOException {
        OutputStream out = s.getOutputStream();
        InputStream in = s.getInputStream();
        StringBuilder sb = new StringBuilder();
        sb.append("CONNECT ").append(host).append(':').append(port).append(" HTTP/1.1\r\n");
        sb.append("Host: ").append(host).append(':').append(port).append("\r\n");
        if (node.user != null && !node.user.isEmpty()) {
            String token = android.util.Base64.encodeToString(
                    (node.user + ":" + (node.pass == null ? "" : node.pass)).getBytes(StandardCharsets.UTF_8),
                    android.util.Base64.NO_WRAP);
            sb.append("Proxy-Authorization: Basic ").append(token).append("\r\n");
        }
        sb.append("Proxy-Connection: keep-alive\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        String headers = readHeaders(in, 8192);
        String first = headers.split("\r\n", 2)[0];
        if (!first.contains(" 200")) {
            throw new IOException("HTTP 代理 CONNECT 失败: " + first);
        }
    }

    private static String httpGet(Socket sock, String host, int port, String path, boolean tls) throws IOException {
        Socket s = sock;
        if (tls) {
            SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) sf.createSocket(sock, host, port, true);
            ssl.setSoTimeout(sock.getSoTimeout());
            ssl.startHandshake();
            s = ssl;
        }
        OutputStream out = s.getOutputStream();
        String req = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + "\r\n"
                + "User-Agent: Mozilla/5.0 (Linux; Android 14) DouDi/1.0\r\n"
                + "Accept: application/json,*/*\r\n"
                + "Connection: close\r\n\r\n";
        out.write(req.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        InputStream in = s.getInputStream();
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                all.write(buf, 0, n);
                if (all.size() > 256 * 1024) {
                    break;
                }
            }
        } catch (IOException ignored) {
            // Connection: close 下对端直接断开是正常情况
        }
        String text = new String(all.toByteArray(), StandardCharsets.UTF_8);
        int idx = text.indexOf("\r\n\r\n");
        if (idx < 0) {
            throw new IOException("HTTP 响应不完整");
        }
        String headers = text.substring(0, idx);
        String body = text.substring(idx + 4);
        String first = headers.split("\r\n", 2)[0];
        if (!first.contains(" 200")) {
            throw new IOException("HTTP " + first);
        }
        if (headers.toLowerCase().contains("transfer-encoding: chunked")) {
            body = dechunk(body);
        }
        return body;
    }

    private static String dechunk(String body) {
        try {
            StringBuilder out = new StringBuilder();
            int i = 0;
            while (i < body.length()) {
                int nl = body.indexOf("\r\n", i);
                if (nl < 0) {
                    break;
                }
                String sizeHex = body.substring(i, nl).trim();
                int semi = sizeHex.indexOf(';');
                if (semi >= 0) {
                    sizeHex = sizeHex.substring(0, semi);
                }
                int len = Integer.parseInt(sizeHex, 16);
                if (len <= 0) {
                    break;
                }
                int start = nl + 2;
                out.append(body, start, Math.min(body.length(), start + len));
                i = start + len + 2;
            }
            return out.toString();
        } catch (Throwable t) {
            return body;
        }
    }

    private static String readHeaders(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0;
        while (buf.size() < cap) {
            int c = in.read();
            if (c < 0) {
                break;
            }
            buf.write(c);
            if (state == 0 && c == '\r') {
                state = 1;
            } else if (state == 1 && c == '\n') {
                state = 2;
            } else if (state == 2 && c == '\r') {
                state = 3;
            } else if (state == 3 && c == '\n') {
                break;
            } else {
                state = (c == '\r') ? 1 : 0;
            }
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) {
                throw new IOException("连接被对端关闭");
            }
            off += r;
        }
        return b;
    }

    private static void closeQuietly(Socket s) {
        try {
            if (s != null) {
                s.close();
            }
        } catch (Throwable ignored) {
        }
    }
}
