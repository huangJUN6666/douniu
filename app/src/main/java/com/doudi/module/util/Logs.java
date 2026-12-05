package com.doudi.module.util;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;

/**
 * 轻量日志缓冲：既写 logcat，也留在内存里给「日志」页看。
 *
 * <h3>为什么时间格式化要按线程分开</h3>
 * 早期版本用一个 static 的 SimpleDateFormat 拼时间戳。这个类内部有可变的 Calendar，
 * 本身**不是线程安全的**，而 Logs.add 会被这些线程同时调用：主线程（各 hook 回调）、
 * okhttp 线程池（语音拦截）、预取线程、领取线程。并发 format 会抛
 * ArrayIndexOutOfBoundsException —— 由于很多调用点在绘制/绑定热路径上且没有 try，
 * 表现就是「偶尔莫名其妙闪退」，且极难复现。
 *
 * 现在改用 ThreadLocal，每个线程一个实例，不共享状态。
 * 另外整个方法体都包了 try：日志本身失败绝不能影响宿主。
 */
public final class Logs {

    private static final int MAX_LINES = 200;
    private static final Deque<String> LINES = new ArrayDeque<>();

    private static final ThreadLocal<SimpleDateFormat> TIME =
            new ThreadLocal<SimpleDateFormat>() {
                @Override
                protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
                }
            };

    private Logs() {
    }

    /** 只把「钱相关」的行落成文件：OPPO 把应用日志从 logcat 滤掉了，抓不到回执结构。 */
    private static void mirror(String message) {
        if (message == null) {
            return;
        }
        // 「后台监控」也要落文件：OPPO 的 logcat 缓冲被别的应用一冲就没，
        // 而「后台到底有没有在识别」这件事只能靠这份文件事后核对。
        if (!(message.contains("回执") || message.contains("到账") || message.contains("金额")
                || message.contains("转账") || message.contains("红包")
                || message.contains("后台监控"))) {
            return;
        }
        try {
            // 目录名必须是当前宿主包名：极速版（...aweme.lite）和正式版是两个沙盒，
            // 写死正式版会在极速版上抛 SecurityException，日志直接丢。
            String pkg = com.doudi.module.DouDiModule.hostPackage();
            if (pkg == null || pkg.isEmpty()) {
                pkg = com.doudi.module.DouDiModule.PKG_DOUYIN;
            }
            java.io.File dir = new java.io.File(
                    android.os.Environment.getExternalStorageDirectory(),
                    "Android/media/" + pkg);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            java.io.File file = new java.io.File(dir, "doudi_money.txt");
            if (file.length() > 512 * 1024) {
                file.delete();
            }
            java.io.FileWriter writer = new java.io.FileWriter(file, true);
            writer.write(new SimpleDateFormat("HH:mm:ss", Locale.CHINA)
                    .format(new java.util.Date()) + " " + message + "\n");
            writer.close();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 落盘日志：**异步 + 批量**。
     *
     * <p>这里原来是同步写的 —— 每次 Logs.add 都反射取一次 Application、
     * 取一次外部目录、开一次 FileWriter、写一行、关掉。而 Logs.add 在
     * 「每条消息」都会触发好几次（红包探测、转账探测、消息采样…），
     * 群聊消息一多，等于在 IM 线程上疯狂做磁盘 IO，直接把消息列表拖到刷不出来。
     * 这就是卡顿的真正根因。
     *
     * <p>现在：主线程只往队列里丢一行字符串（无反射、无 IO、无阻塞），
     * 由一个后台线程攒批写入；队列满了直接丢，绝不让业务线程等。
     */
    private static final java.util.concurrent.LinkedBlockingQueue<String> FILE_QUEUE =
            new java.util.concurrent.LinkedBlockingQueue<>(4000);
    private static volatile Thread fileWriter;
    private static volatile java.io.File logFile;

    private static void fileLog(String message) {
        try {
            if (logFile == null) {
                initLogFile();
            }
            if (logFile == null) {
                return;
            }
            if (FILE_QUEUE.size() > 3000) {
                return;     // 丢弃而不是阻塞
            }
            FILE_QUEUE.offer(String.valueOf(message));
            ensureFileWriter();
        } catch (Throwable ignored) {
        }
    }

    /** 只反射一次，把日志文件路径缓存下来。 */
    private static void initLogFile() {
        try {
            android.content.Context app = null;
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object obj = at.getMethod("currentApplication").invoke(null);
            if (obj instanceof android.content.Context) {
                app = (android.content.Context) obj;
            }
            if (app == null) {
                return;
            }
            java.io.File dir = (app.getExternalMediaDirs() != null
                    && app.getExternalMediaDirs().length > 0)
                    ? app.getExternalMediaDirs()[0] : null;
            if (dir == null) {
                return;
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            logFile = new java.io.File(dir, "doudi.log");
        } catch (Throwable ignored) {
        }
    }

    private static void ensureFileWriter() {
        if (fileWriter != null) {
            return;
        }
        synchronized (Logs.class) {
            if (fileWriter != null) {
                return;
            }
            Thread thread = new Thread(() -> {
                java.text.SimpleDateFormat format =
                        new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US);
                while (true) {
                    try {
                        String first = FILE_QUEUE.take();
                        StringBuilder batch = new StringBuilder(4096);
                        appendLine(batch, format, first);
                        java.util.List<String> more = new java.util.ArrayList<>();
                        FILE_QUEUE.drainTo(more, 199);
                        for (String line : more) {
                            appendLine(batch, format, line);
                        }
                        writeBatch(batch.toString());
                        Thread.sleep(120L);
                    } catch (InterruptedException ignored) {
                        return;
                    } catch (Throwable ignored) {
                    }
                }
            }, "doudi-log");
            thread.setDaemon(true);
            thread.start();
            fileWriter = thread;
        }
    }

    private static void appendLine(StringBuilder sb, java.text.SimpleDateFormat format, String line) {
        sb.append(format.format(new java.util.Date())).append("  ").append(line).append('\n');
    }

    private static void writeBatch(String text) {
        java.io.File file = logFile;
        if (file == null) {
            return;
        }
        try {
            if (file.length() > 1024 * 1024) {
                // 超过 1MB 时保留尾部，不能整个删。
                // 原来直接 delete：重启抖音后几十秒，启动阶段那些「模块已加载 / 各功能安装结果」
                // 就被大肥鱼的高频日志冲掉了，回头排查根本看不到当时装了什么。
                keepTail(file, 256 * 1024);
            }
            java.io.FileWriter writer = new java.io.FileWriter(file, true);
            writer.write(text);
            writer.close();
        } catch (Throwable ignored) {
        }
    }

    /** 只保留文件最后 keep 字节，前面的丢掉。按行边界切，避免留下半行乱码。 */
    private static void keepTail(java.io.File file, int keep) {
        java.io.RandomAccessFile raf = null;
        try {
            long length = file.length();
            if (length <= keep) {
                return;
            }
            raf = new java.io.RandomAccessFile(file, "r");
            long from = length - keep;
            raf.seek(from);
            byte[] buffer = new byte[keep];
            int read = raf.read(buffer);
            if (read <= 0) {
                return;
            }
            // 找到第一个换行，从下一行开始（否则会把半行截断在开头）
            int start = 0;
            while (start < read && buffer[start] != '\n') {
                start++;
            }
            if (start >= read - 1) {
                // 极端情况：这一整块里没有换行（被一条超长日志撑满）。
                // 不能直接返回，否则文件永远不会被截断，只会一路涨下去。
                start = -1;
            }
            raf.close();
            raf = null;
            java.io.FileWriter writer = new java.io.FileWriter(file, false);
            writer.write(start < 0
                    ? new String(buffer, 0, read, "UTF-8")
                    : new String(buffer, start + 1, read - start - 1, "UTF-8"));
            writer.close();
        } catch (Throwable ignored) {
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void add(String message) {
        try {
            Log.i("DouDi", String.valueOf(message));
        } catch (Throwable ignored) {
        }
        // 同时落盘：ColorOS 的 logcat 缓冲几秒就会被刷掉，
        // 启动阶段的探针输出经常来不及抓。写文件后可以随时 offline 查。
        fileLog(message);
        append("", message);
        mirror(message);
    }

    public static void error(String message) {
        try {
            Log.e("DouDi", String.valueOf(message));
        } catch (Throwable ignored) {
        }
        append("[错误] ", message);
        mirror("[错误] " + message);
    }

    /**
     * 是否把诊断日志也写进面板的日志页（对应设置里的「黑白调试」）。
     *
     * 默认关：采样/探针这类输出一次几百字符，几十条就能把 200 行缓冲冲干净。
     * 排查问题时在设置里打开，日志页就能看到完整细节。
     */
    private static volatile boolean verbose;

    public static void setVerbose(boolean on) {
        verbose = on;
    }

    public static boolean isVerbose() {
        return verbose;
    }

    /**
     * 只写 logcat，不进面板的环形缓冲。
     *
     * 给高频诊断日志用：采样类的输出一次几百个字符，几十条就能把面板里
     * 200 行的缓冲冲干净，用户点开「日志」只看到一堆噪音，真正有用的
     * 「某某挂接失败」反而被挤掉了。开发时用 adb logcat -s DouDi 看这些。
     */
    public static void trace(String message) {
        try {
            Log.i("DouDi", String.valueOf(message));
        } catch (Throwable ignored) {
        }
        if (verbose) {
            append("[调试] ", message);
        }
        mirror(message);
    }

    /** 时间戳拿不到就退化成纯文本，绝不让日志把调用方带崩。 */
    private static void append(String prefix, String message) {
        String text;
        try {
            text = TIME.get().format(new Date()) + "  " + prefix + message;
        } catch (Throwable t) {
            text = "??:??:??  " + prefix + message;
        }
        try {
            synchronized (LINES) {
                if (LINES.size() >= MAX_LINES) {
                    LINES.removeFirst();
                }
                LINES.addLast(text);
            }
        } catch (Throwable ignored) {
        }
    }

    public static String dump() {
        StringBuilder builder = new StringBuilder();
        synchronized (LINES) {
            for (String line : LINES) {
                builder.append(line).append('\n');
            }
        }
        return builder.length() == 0 ? "（暂无日志，去抖音里触发一次功能再回来）" : builder.toString();
    }

    public static void clear() {
        synchronized (LINES) {
            LINES.clear();
        }
    }
}
