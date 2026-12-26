package com.doudi.module.vpn.anytls;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;

/**
 * AnyTLS 上的一条多路复用流，接口按「阻塞读 + 阻塞写」暴露给本地 SOCKS5 桥。
 *
 * <p>收到的 PSH 数据进队列，读方在队列空时 wait；对端 FIN / 会话断开时唤醒并返回 EOF / 抛错。
 */
public final class AnyTlsStream {

    private static final class Chunk {
        final byte[] data;
        int pos;

        Chunk(byte[] d) {
            data = d;
            pos = 0;
        }

        int remaining() {
            return data.length - pos;
        }
    }

    private final AnyTlsSession session;
    final int sid;
    private final Object lock = new Object();
    private final ArrayDeque<Chunk> chunks = new ArrayDeque<>();
    private volatile boolean eof;
    private volatile IOException error;
    private boolean acked;
    private boolean localClosed;

    AnyTlsStream(AnyTlsSession session, int sid) {
        this.session = session;
        this.sid = sid;
    }

    void offer(byte[] data) {
        if (data == null || data.length == 0) {
            return;
        }
        synchronized (lock) {
            if (eof || localClosed) {
                return;
            }
            chunks.addLast(new Chunk(data));
            lock.notifyAll();
        }
    }

    void remoteFin() {
        synchronized (lock) {
            eof = true;
            lock.notifyAll();
        }
    }

    void remoteError(IOException e) {
        synchronized (lock) {
            if (error == null) {
                error = e;
            }
            eof = true;
            lock.notifyAll();
        }
    }

    void ack() {
        synchronized (lock) {
            acked = true;
            lock.notifyAll();
        }
    }

    /** 等服务器发 SYNACK（确认目标已连上 / 报错），超时就先当成功继续。 */
    void awaitAck(long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (!acked && !eof && error == null) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    return;
                }
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (!acked) {
                if (error != null) {
                    throw error;
                }
                throw new IOException("AnyTLS 远端关闭了流");
            }
        }
    }

    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) {
            return 0;
        }
        synchronized (lock) {
            while (chunks.isEmpty() && !eof && !localClosed) {
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("AnyTLS 读被中断");
                }
            }
            Chunk first = chunks.peekFirst();
            if (first != null) {
                int n = Math.min(len, first.remaining());
                System.arraycopy(first.data, first.pos, b, off, n);
                first.pos += n;
                if (first.remaining() <= 0) {
                    chunks.removeFirst();
                }
                return n;
            }
            if (error != null) {
                throw error;
            }
            return -1;
        }
    }

    public void write(byte[] b, int off, int len) throws IOException {
        synchronized (lock) {
            if (localClosed) {
                throw new IOException("AnyTLS 流已关闭");
            }
            if (error != null) {
                throw error;
            }
        }
        session.writeData(sid, b, off, len);
    }

    public void close() {
        synchronized (lock) {
            if (localClosed) {
                return;
            }
            localClosed = true;
            lock.notifyAll();
        }
        session.closeStream(sid);
    }
}
