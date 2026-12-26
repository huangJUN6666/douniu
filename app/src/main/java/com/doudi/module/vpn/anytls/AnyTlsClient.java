package com.doudi.module.vpn.anytls;

import java.io.IOException;

/**
 * AnyTLS 客户端：一条 TLS 会话多路复用所有连接，断了下一次开流自动重拨。
 *
 * <p>由 {@code AnyTlsBridge} 每启动一个节点实例化一个；本地 SOCKS5 连接进来就
 * {@link #open(String, int, int)} 开一条流，目标地址交给服务端去连。
 *
 * <p>并发要点：开流（以及等 SYNACK）全程不持有任何共享锁，否则抖音那种瞬间
 * 开几十条并发连接的场景会把组流排成一条长队，排在后面的等 ACK 超时还会把整条
 * 会话一起关掉（导致所有进行中的请求陪葬、评论发不出去）。这里只在「取/建会话」
 * 这一步加锁，单条流失败只关自己那条流。
 */
public final class AnyTlsClient {

    private static final long IDLE_REFRESH_MS = 90000L;

    private final String host;
    private final int port;
    private final String password;
    private final String sni;
    private final boolean insecure;

    private AnyTlsSession session;
    private long lastUsed;

    public AnyTlsClient(String host, int port, String password, String sni, boolean insecure) {
        this.host = host;
        this.port = port;
        this.password = password == null ? "" : password;
        this.sni = sni == null ? "" : sni;
        this.insecure = insecure;
    }

    public AnyTlsStream open(String destHost, int destPort, int timeoutMs) throws IOException {
        AnyTlsSession s = acquireSession(timeoutMs);
        AnyTlsStream st;
        try {
            st = s.openStream(destHost, destPort);
        } catch (IOException e) {
            // 只有「会话已断、写帧失败」这一种情况才重建 TLS 会话并重试一次
            resetSession(s);
            AnyTlsSession s2 = acquireSession(timeoutMs);
            try {
                st = s2.openStream(destHost, destPort);
            } catch (IOException e2) {
                resetSession(s2);
                throw e2;
            }
            s = s2;
        }
        if (s.peerV2()) {
            // 等服务端 SYNACK：目标连上/连不上由它告知。只在锁外等这一条流，超时/失败只关这一条流。
            try {
                st.awaitAck(Math.min(3500L, Math.max(1200L, timeoutMs - 2000L)));
            } catch (IOException e) {
                st.close();
                throw e;
            }
        }
        return st;
    }

    private synchronized AnyTlsSession acquireSession(int timeoutMs) throws IOException {
        AnyTlsSession s = session;
        long now = System.currentTimeMillis();
        if (s == null || s.isClosed()
                || (s.streamCount() == 0 && now - lastUsed > IDLE_REFRESH_MS)) {
            if (s != null) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
            s = new AnyTlsSession(host, port, password, sni, insecure, Math.max(3000, timeoutMs));
            session = s;
        }
        lastUsed = now;
        return s;
    }

    private synchronized void resetSession(AnyTlsSession s) {
        if (session == s) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
            session = null;
        }
    }

    public synchronized void close() {
        if (session != null) {
            try {
                session.close();
            } catch (Throwable ignored) {
            }
            session = null;
        }
    }
}
