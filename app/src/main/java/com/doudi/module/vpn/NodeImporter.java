package com.doudi.module.vpn;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 导入节点：把订阅 URL 下载下来或直接把文本交给 {@link NodeImportParser} 解析，
 * 合并进节点列表（按 协议|host:port 去重），再回调结果。
 */
public final class NodeImporter {

    public interface Callback {
        void onDone(int added, String message);
    }

    /** 只解析不落盘的版本：用于「添加配置 / 更新订阅」，由界面决定把节点存到哪个配置。 */
    public interface ParseCallback {
        void onDone(java.util.List<VpnNode> nodes, String message);
    }

    private static final int MAX_BYTES = 5 * 1024 * 1024;

    private NodeImporter() {
    }

    /** 从订阅 URL 下载并导入（后台线程）。 */
    public static void importFromUrl(Context ctx, String url, Callback cb) {
        final Context app = ctx.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                String text = download(url);
                if (text == null || text.trim().isEmpty()) {
                    main.post(() -> cb.onDone(0, "下载订阅失败：返回为空或网络不通"));
                    return;
                }
                doImport(app, text, main, cb);
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                main.post(() -> cb.onDone(0, "下载订阅失败：" + msg));
            }
        }, "doudi-sub-url").start();
    }

    /** 直接导入一段文本（二维码扫出来的内容、文件内容）。 */
    public static void importFromText(Context ctx, String text, Callback cb) {
        final Context app = ctx.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                doImport(app, text, main, cb);
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                main.post(() -> cb.onDone(0, "导入失败：" + msg));
            }
        }, "doudi-sub-text").start();
    }

    /** 下载订阅链接并解析成节点列表（不写入配置，不合并到当前节点）。 */
    public static void parseFromUrl(Context ctx, String url, ParseCallback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                String text = download(url);
                if (text == null || text.trim().isEmpty()) {
                    main.post(() -> cb.onDone(null, "下载订阅失败：返回为空或网络不通"));
                    return;
                }
                deliverParse(text, main, cb);
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                main.post(() -> cb.onDone(null, "下载订阅失败：" + msg));
            }
        }, "doudi-sub-parse-url").start();
    }

    /** 解析一段节点文本（YAML / Base64 订阅 / 节点链接列表），不写入配置。 */
    public static void parseFromText(Context ctx, String text, ParseCallback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> deliverParse(text, main, cb), "doudi-sub-parse-text").start();
    }

    private static void deliverParse(String text, Handler main, ParseCallback cb) {
        NodeImportParser.Result r = NodeImportParser.parse(text);
        if (r.nodes.isEmpty()) {
            String err = r.error.isEmpty()
                    ? ("没有解析出可用节点（跳过 " + r.skipped + " 个不支持的协议）")
                    : r.error;
            main.post(() -> cb.onDone(null, err));
            return;
        }
        main.post(() -> cb.onDone(r.nodes, ""));
    }

    private static void doImport(Context app, String text, Handler main, Callback cb) {
        NodeImportParser.Result r = NodeImportParser.parse(text);
        if (r.nodes.isEmpty()) {
            final String err = r.error.isEmpty()
                    ? ("没有解析出可用节点（跳过 " + r.skipped + " 个不支持的协议）")
                    : r.error;
            main.post(() -> cb.onDone(0, err));
            return;
        }
        List<VpnNode> existing = VpnStore.nodes(app);
        Set<String> seen = new HashSet<>();
        for (VpnNode n : existing) {
            seen.add(n.type + "|" + n.host + ":" + n.port);
        }
        int added = 0;
        for (VpnNode n : r.nodes) {
            String key = n.type + "|" + n.host + ":" + n.port;
            if (seen.add(key)) {
                existing.add(n);
                added++;
            }
        }
        if (added > 0) {
            VpnStore.saveNodes(app, existing);
        }
        final int addedFinal = added;
        final int skipped = r.skipped;
        final int total = r.nodes.size();
        StringBuilder sb = new StringBuilder();
        sb.append("导入完成：新增 ").append(addedFinal).append(" 个节点");
        if (total > addedFinal) {
            sb.append("，").append(total - addedFinal).append(" 个已存在");
        }
        if (skipped > 0) {
            sb.append("，跳过 ").append(skipped).append(" 个不支持的协议");
        }
        main.post(() -> cb.onDone(addedFinal, sb.toString()));
    }

    public static String download(String url) throws Exception {
        String current = url.trim();
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(15000);
            // 机场订阅按 UA 返回不同格式，伪装成 Clash 客户端拿 Clash YAML 配置
            conn.setRequestProperty("User-Agent", "clash-verge/v1.7.7");
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    return null;
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new Exception("HTTP " + code);
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > MAX_BYTES) {
                        throw new Exception("订阅内容过大");
                    }
                }
                return new String(bos.toByteArray(), "UTF-8");
            } finally {
                conn.disconnect();
            }
        }
        return null;
    }
}
