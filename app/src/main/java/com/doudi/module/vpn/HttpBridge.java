package com.doudi.module.vpn;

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
 * 本地 SOCKS5 → 上游 HTTP 代理（CONNECT）桥。
 *
 * <p>hev-socks5-tunnel 只认 SOCKS5 上游；用户如果填的是 HTTP 代理节点，
 * 就在 127.0.0.1 起一个临时 SOCKS5 端口，把每条 TCP 连接翻译成
 * {@code CONNECT host:port} 转给 HTTP 代理。仅支持 TCP，UDP（QUIC）会被拒绝，
 * 抖音会自动回退到 TCP。
 */
public final class HttpBridge implements LocalBridge {

    private final ServerSocket server;
    private final String host;
    private final int port;
    private final String user;
    private final String pass;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile boolean running;
    private Thread acceptThread;

    public HttpBridge(String host, int port, String user, String pass) throws IOException {
        this.host = host;
        this.port = port;
        this.user = user == null ? "" : user;
        this.pass = pass == null ? "" : pass;
        this.server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
    }

    public int localPort() {
        return server.getLocalPort();
    }

    public void start() {
        running = true;
        acceptThread = new Thread(this::acceptLoop, "doudi-http-bridge");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        running = false;
        try {
            server.close();
        } catch (Throwable ignored) {
        }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = server.accept();
                client.setTcpNoDelay(true);
                pool.execute(() -> handle(client));
            } catch (Throwable t) {
                if (!running) {
                    break;
                }
            }
        }
    }

    private void handle(Socket client) {
        Socket upstream = null;
        try {
            DataInputStream in = new DataInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();
            // SOCKS5 greeting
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
            // request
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
                // 不支持 BIND / UDP ASSOCIATE
                out.write(new byte[]{0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
                out.flush();
                return;
            }
            upstream = new Socket();
            upstream.connect(new InetSocketAddress(host, port), 10000);
            upstream.setTcpNoDelay(true);
            upstream.setSoTimeout(20000);
            OutputStream uOut = upstream.getOutputStream();
            StringBuilder sb = new StringBuilder();
            sb.append("CONNECT ").append(dstHost).append(':').append(dstPort).append(" HTTP/1.1\r\n");
            sb.append("Host: ").append(dstHost).append(':').append(dstPort).append("\r\n");
            if (!user.isEmpty()) {
                String token = android.util.Base64.encodeToString(
                        (user + ":" + pass).getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
                sb.append("Proxy-Authorization: Basic ").append(token).append("\r\n");
            }
            sb.append("\r\n");
            uOut.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            uOut.flush();
            InputStream uIn = upstream.getInputStream();
            String headers = readHeaders(uIn);
            String first = headers.split("\r\n", 2)[0];
            if (!first.contains(" 200")) {
                out.write(new byte[]{0x05, 0x04, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
                out.flush();
                return;
            }
            out.write(new byte[]{0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
            out.flush();
            upstream.setSoTimeout(0);

            final Socket up = upstream;
            final InputStream cIn = client.getInputStream();
            final OutputStream cOut = client.getOutputStream();
            Thread up2client = new Thread(() -> pump(uIn, cOut, up, client), "bridge-down");
            up2client.setDaemon(true);
            up2client.start();
            pump(cIn, uOut, up, client);
            try {
                up2client.join(1000);
            } catch (InterruptedException ignored) {
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
        }
    }

    private static void pump(InputStream in, OutputStream out, Socket a, Socket b) {
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(a);
            closeQuietly(b);
        }
    }

    private static String readHeaders(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int state = 0;
        int count = 0;
        while (count < 8192) {
            int c = in.read();
            if (c < 0) {
                break;
            }
            count++;
            sb.append((char) c);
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
        return sb.toString();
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
