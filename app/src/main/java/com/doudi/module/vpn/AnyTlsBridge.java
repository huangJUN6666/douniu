package com.doudi.module.vpn;

import com.doudi.module.vpn.anytls.AnyTlsClient;
import com.doudi.module.vpn.anytls.AnyTlsStream;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 本地 SOCKS5 → AnyTLS 节点的桥。
 *
 * <p>hev-socks5-tunnel 只认 SOCKS5 上游；AnyTLS 节点（机场订阅常见协议）由这里在 127.0.0.1
 * 起一个临时 SOCKS5 端口，把每条本地 TCP 连接翻成 AnyTLS 的一条流：
 * 请求里的目标域名/端口原样交给节点去解析并连接（不在本机泄漏 DNS）。
 * 仅支持 TCP CONNECT；UDP ASSOCIATE 直接拒绝，抖音自动回退 TCP。
 */
public final class AnyTlsBridge implements LocalBridge {

    private final ServerSocket server;
    private final AnyTlsClient client;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile boolean running;
    private volatile String lastError = "";
    private Thread acceptThread;

    public AnyTlsBridge(VpnNode node) throws IOException {
        this.client = new AnyTlsClient(node.host, node.port, node.pass, node.sni, node.insecure);
        this.server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
    }

    @Override
    public int localPort() {
        return server.getLocalPort();
    }

    /** 最近一次开流失败的原因，给节点测速展示用。 */
    public String lastError() {
        return lastError;
    }

    @Override
    public void start() {
        running = true;
        acceptThread = new Thread(this::acceptLoop, "doudi-anytls-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    @Override
    public void stop() {
        running = false;
        try {
            server.close();
        } catch (Throwable ignored) {
        }
        client.close();
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket c = server.accept();
                c.setTcpNoDelay(true);
                pool.execute(() -> handle(c));
            } catch (Throwable t) {
                if (!running) {
                    break;
                }
            }
        }
    }

    private void handle(Socket clientSock) {
        AnyTlsStream stream = null;
        try {
            DataInputStream in = new DataInputStream(clientSock.getInputStream());
            OutputStream out = clientSock.getOutputStream();
            int ver = in.readUnsignedByte();
            if (ver != 0x05) {
                return;
            }
            int nMethods = in.readUnsignedByte();
            for (int i = 0; i < nMethods; i++) {
                in.readUnsignedByte();
            }
            out.write(new byte[]{0x05, 0x00});
            out.flush();

            int rVer = in.readUnsignedByte();
            int cmd = in.readUnsignedByte();
            in.readUnsignedByte(); // rsv
            int atyp = in.readUnsignedByte();
            if (rVer != 0x05) {
                return;
            }
            String dstHost;
            if (atyp == 0x01) {
                byte[] b = new byte[4];
                in.readFully(b);
                dstHost = InetAddress.getByAddress(b).getHostAddress();
            } else if (atyp == 0x03) {
                int len = in.readUnsignedByte();
                byte[] b = new byte[len];
                in.readFully(b);
                dstHost = new String(b, StandardCharsets.UTF_8);
            } else if (atyp == 0x04) {
                byte[] b = new byte[16];
                in.readFully(b);
                dstHost = InetAddress.getByAddress(b).getHostAddress();
            } else {
                return;
            }
            int dstPort = in.readUnsignedShort();
            if (cmd != 0x01) {
                out.write(new byte[]{0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
                out.flush();
                return;
            }
            try {
                stream = client.open(dstHost, dstPort, 8000);
                VpnLog.i("anytls open ok " + dstHost + ":" + dstPort);
            } catch (IOException e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                VpnLog.w("anytls open fail " + dstHost + ":" + dstPort + " " + lastError);
                out.write(new byte[]{0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
                out.flush();
                return;
            }
            out.write(new byte[]{0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
            out.flush();

            final AnyTlsStream st = stream;
            Thread down = new Thread(() -> pumpDown(st, clientSock), "doudi-anytls-down");
            down.setDaemon(true);
            down.start();

            byte[] buf = new byte[16384];
            int n;
            InputStream cIn = clientSock.getInputStream();
            while ((n = cIn.read(buf)) > 0) {
                st.write(buf, 0, n);
            }
            // 本地上行结束：给远端发 FIN，再等下行把剩余数据收完（最多 15 秒）
            st.close();
            try {
                down.join(15000L);
            } catch (InterruptedException ignored) {
            }
        } catch (Throwable ignored) {
        } finally {
            if (stream != null) {
                try {
                    stream.close();
                } catch (Throwable ignored) {
                }
            }
            closeQuietly(clientSock);
        }
    }

    private static void pumpDown(AnyTlsStream st, Socket sock) {
        try {
            byte[] buf = new byte[16384];
            int n;
            OutputStream out = sock.getOutputStream();
            while ((n = st.read(buf, 0, buf.length)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                sock.shutdownOutput();
            } catch (Throwable ignored) {
            }
            closeQuietly(sock);
        }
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
