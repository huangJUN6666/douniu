package com.doudi.module.vpn.anytls;

import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 一条 AnyTLS 会话（TLS 连接 + 多路复用帧），协议细节对照 anytls-go 0.0.13：
 *
 * <pre>
 * 握手：TCP → TLS(SNI + ALPN h2,http/1.1) → 32 字节 SHA256(password)
 *       → uint16 填充长度(=30) → 30 个 0
 * 帧头：cmd(1) + sid(4, 大端) + len(2, 大端) + payload
 *   cmd: 0 waste / 1 SYN / 2 PSH / 3 FIN / 4 settings / 5 alert
 *        6 update-padding / 7 SYNACK / 8 heartbeat-request / 9 heartbeat-response
 *        10 server-settings
 * 建流：SYN(sid) + PSH(sid, SOCKS5 地址格式的 host:port)，之后 PSH 双向搬运字节。
 * 会话第一条控制帧 settings：v=2 / client=anytls/0.0.13 / padding-md5=默认填充方案的 md5。
 * </pre>
 *
 * 上行不做流量填充（padding 只是流量特征伪装，服务端不校验）；下行由读线程统一分发到各条流。
 */
final class AnyTlsSession {

    private static final int CMD_WASTE = 0;
    private static final int CMD_SYN = 1;
    private static final int CMD_PSH = 2;
    private static final int CMD_FIN = 3;
    private static final int CMD_SETTINGS = 4;
    private static final int CMD_ALERT = 5;
    private static final int CMD_UPDATE_PADDING = 6;
    private static final int CMD_SYNACK = 7;
    private static final int CMD_HEART_REQ = 8;
    private static final int CMD_HEART_RESP = 9;
    private static final int CMD_SERVER_SETTINGS = 10;

    private static final int HANDSHAKE_PADDING = 30;
    private static final int MAX_PSH_CHUNK = 16384;

    /** anytls-go 默认填充方案（原样，无结尾换行），md5 要给服务端核对。 */
    private static final String DEFAULT_PADDING_SCHEME =
            "stop=8\n0=30-30\n1=100-400\n2=400-500,c,500-1000,c,500-1000,c,500-1000,c,500-1000\n"
                    + "3=9-9,500-1000\n4=500-1000\n5=500-1000\n6=500-1000\n7=500-1000";

    private static final byte[] EMPTY = new byte[0];

    private final Socket raw;
    private final SSLSocket ssl;
    private final InputStream in;
    private final OutputStream out;
    private final Object writeLock = new Object();
    private final Map<Integer, AnyTlsStream> streams = new ConcurrentHashMap<>();
    private final AtomicInteger nextSid = new AtomicInteger(0);
    private volatile boolean closed;
    private volatile boolean peerV2;
    private volatile String lastError = "";

    AnyTlsSession(String host, int port, String password, String sni, boolean insecure, int timeoutMs) throws IOException {
        Socket r = new Socket();
        SSLSocket s = null;
        try {
            r.connect(new InetSocketAddress(host, port), timeoutMs);
            r.setTcpNoDelay(true);
            r.setSoTimeout(Math.max(3000, timeoutMs));
            String serverName = sni != null && !sni.trim().isEmpty() ? sni.trim() : host;
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, insecure ? trustAll() : null, null);
            SSLSocketFactory f = ctx.getSocketFactory();
            s = (SSLSocket) f.createSocket(r, serverName, port, true);
            SSLParameters p = s.getSSLParameters();
            try {
                p.setServerNames(Collections.singletonList(new SNIHostName(serverName)));
            } catch (Throwable ignored) {
                // SNI 只接受域名：SNI 配置成 IP 时直接不发
            }
            try {
                if (!insecure) {
                    p.setEndpointIdentificationAlgorithm("HTTPS");
                }
            } catch (Throwable ignored) {
            }
            try {
                p.setApplicationProtocols(new String[]{"h2", "http/1.1"});
            } catch (Throwable ignored) {
            }
            s.setSSLParameters(p);
            s.startHandshake();
            r.setSoTimeout(0);

            this.raw = r;
            this.ssl = s;
            this.in = s.getInputStream();
            this.out = new BufferedOutputStream(s.getOutputStream(), 32768);

            byte[] hello = new byte[32 + 2 + HANDSHAKE_PADDING];
            System.arraycopy(sha256(password == null ? "" : password), 0, hello, 0, 32);
            hello[32] = (byte) ((HANDSHAKE_PADDING >>> 8) & 0xFF);
            hello[33] = (byte) (HANDSHAKE_PADDING & 0xFF);
            synchronized (writeLock) {
                out.write(hello);
                out.flush();
            }
            String settings = "v=2\nclient=anytls/0.0.13\npadding-md5=" + md5Hex(DEFAULT_PADDING_SCHEME);
            writeFrame(CMD_SETTINGS, 0, settings.getBytes(StandardCharsets.UTF_8));
            synchronized (writeLock) {
                out.flush();
            }

            Thread rx = new Thread(this::readLoop, "doudi-anytls-rx");
            rx.setDaemon(true);
            rx.start();
        } catch (Throwable t) {
            try {
                if (s != null) {
                    s.close();
                }
            } catch (Throwable ignored) {
            }
            try {
                r.close();
            } catch (Throwable ignored) {
            }
            if (t instanceof IOException) {
                throw (IOException) t;
            }
            throw new IOException("AnyTLS 握手失败: " + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " " + t.getMessage()));
        }
    }

    boolean isClosed() {
        return closed;
    }

    int streamCount() {
        return streams.size();
    }

    boolean peerV2() {
        return peerV2;
    }

    String lastError() {
        return lastError;
    }

    AnyTlsStream openStream(String destHost, int destPort) throws IOException {
        if (closed) {
            throw new IOException(lastError.isEmpty() ? "AnyTLS 会话已关闭" : lastError);
        }
        int sid = nextSid.incrementAndGet();
        AnyTlsStream st = new AnyTlsStream(this, sid);
        streams.put(sid, st);
        try {
            synchronized (writeLock) {
                writeFrame(CMD_SYN, sid, EMPTY);
                writeFrame(CMD_PSH, sid, socksAddr(destHost, destPort));
                out.flush();
            }
        } catch (IOException e) {
            streams.remove(sid);
            throw e;
        }
        return st;
    }

    void writeData(int sid, byte[] b, int off, int len) throws IOException {
        if (closed) {
            throw new IOException(lastError.isEmpty() ? "AnyTLS 会话已关闭" : lastError);
        }
        synchronized (writeLock) {
            while (len > 0) {
                int n = Math.min(len, MAX_PSH_CHUNK);
                writeFrame(CMD_PSH, sid, b, off, n);
                off += n;
                len -= n;
            }
            out.flush();
        }
    }

    void closeStream(int sid) {
        streams.remove(sid);
        if (closed) {
            return;
        }
        try {
            synchronized (writeLock) {
                writeFrame(CMD_FIN, sid, EMPTY);
                out.flush();
            }
        } catch (Throwable ignored) {
        }
    }

    void close() {
        closeAll("会话已关闭");
    }

    private void writeFrame(int cmd, int sid, byte[] data) throws IOException {
        writeFrame(cmd, sid, data, 0, data == null ? 0 : data.length);
    }

    private void writeFrame(int cmd, int sid, byte[] data, int off, int len) throws IOException {
        byte[] h = new byte[7];
        h[0] = (byte) cmd;
        h[1] = (byte) (sid >>> 24);
        h[2] = (byte) (sid >>> 16);
        h[3] = (byte) (sid >>> 8);
        h[4] = (byte) sid;
        h[5] = (byte) (len >>> 8);
        h[6] = (byte) len;
        synchronized (writeLock) {
            out.write(h, 0, 7);
            if (len > 0) {
                out.write(data, off, len);
            }
        }
    }

    private void readLoop() {
        String reason = "";
        try {
            byte[] hdr = new byte[7];
            while (!closed) {
                readFully(in, hdr, 0, 7);
                int cmd = hdr[0] & 0xFF;
                int sid = ((hdr[1] & 0xFF) << 24) | ((hdr[2] & 0xFF) << 16) | ((hdr[3] & 0xFF) << 8) | (hdr[4] & 0xFF);
                int len = ((hdr[5] & 0xFF) << 8) | (hdr[6] & 0xFF);
                byte[] payload = null;
                if (len > 0) {
                    payload = new byte[len];
                    readFully(in, payload, 0, len);
                }
                switch (cmd) {
                    case CMD_PSH: {
                        AnyTlsStream st = streams.get(sid);
                        if (st != null && payload != null) {
                            st.offer(payload);
                        }
                        break;
                    }
                    case CMD_FIN: {
                        AnyTlsStream st = streams.remove(sid);
                        if (st != null) {
                            st.remoteFin();
                        }
                        break;
                    }
                    case CMD_SYNACK: {
                        AnyTlsStream st = streams.get(sid);
                        if (payload != null && payload.length > 0) {
                            if (st != null) {
                                streams.remove(sid);
                                st.remoteError(new IOException("AnyTLS 目标连接失败: "
                                        + new String(payload, StandardCharsets.UTF_8)));
                            }
                        } else if (st != null) {
                            st.ack();
                        }
                        break;
                    }
                    case CMD_ALERT: {
                        reason = payload == null || payload.length == 0
                                ? "服务器告警" : new String(payload, StandardCharsets.UTF_8);
                        closed = true;
                        break;
                    }
                    case CMD_SERVER_SETTINGS: {
                        if (payload != null && new String(payload, StandardCharsets.UTF_8).contains("v=2")) {
                            peerV2 = true;
                        }
                        break;
                    }
                    case CMD_HEART_REQ: {
                        try {
                            synchronized (writeLock) {
                                writeFrame(CMD_HEART_RESP, sid, EMPTY);
                                out.flush();
                            }
                        } catch (Throwable ignored) {
                        }
                        break;
                    }
                    default:
                        // SYN / SETTINGS / WASTE / UPDATE_PADDING 下行用不到，payload 已读掉直接丢
                        break;
                }
                if (closed) {
                    break;
                }
            }
        } catch (Throwable t) {
            if (!closed) {
                reason = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : " " + t.getMessage());
            }
        } finally {
            closeAll(reason);
        }
    }

    private void closeAll(String reason) {
        if (reason != null && !reason.isEmpty()) {
            lastError = reason;
        }
        closed = true;
        try {
            ssl.close();
        } catch (Throwable ignored) {
        }
        try {
            raw.close();
        } catch (Throwable ignored) {
        }
        IOException err = new IOException(reason == null || reason.isEmpty()
                ? "AnyTLS 会话已断开" : "AnyTLS 会话已断开: " + reason);
        for (Integer sid : new ArrayList<>(streams.keySet())) {
            AnyTlsStream st = streams.remove(sid);
            if (st != null) {
                st.remoteError(err);
            }
        }
    }

    // ---------------- 工具 ----------------

    /** SOCKS5 地址格式（ATYP=域名），AnyTLS 服务端按这个格式解析目标。 */
    private static byte[] socksAddr(String host, int port) throws IOException {
        byte[] hb = host.getBytes(StandardCharsets.UTF_8);
        if (hb.length == 0 || hb.length > 255) {
            throw new IOException("目标域名长度异常: " + host);
        }
        byte[] out = new byte[1 + 1 + hb.length + 2];
        out[0] = 0x03;
        out[1] = (byte) hb.length;
        System.arraycopy(hb, 0, out, 2, hb.length);
        out[2 + hb.length] = (byte) ((port >>> 8) & 0xFF);
        out[3 + hb.length] = (byte) (port & 0xFF);
        return out;
    }

    private static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = in.read(b, off + got, len - got);
            if (n < 0) {
                throw new EOFException("连接被对端关闭");
            }
            got += n;
        }
    }

    private static byte[] sha256(String s) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("SHA-256 不可用");
        }
    }

    private static String md5Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte x : d) {
                sb.append(Character.forDigit((x >> 4) & 0xF, 16));
                sb.append(Character.forDigit(x & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static TrustManager[] trustAll() {
        return new TrustManager[]{new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }};
    }
}
