package com.doudi.module.vpn;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 从 GitHub 公开的免费代理列表（proxifly/free-proxy-list，HTTP/SOCKS5 里星标最高的之一）
 * 抓一批中国大陆候选，逐个真连一次：能连通的顺带用出口 IP 查归属地，
 * 自动打上「省份」标签后存进节点列表。
 *
 * <p>为什么不用那些几万星的「免费节点/机场」仓库：它们全是 VMess/VLESS/Trojan/SS 订阅，
 * 本模块的隧道只认 SOCKS5/HTTP；而且出口基本都在境外，用了属地会变成国外。
 * 公开 HTTP/SOCKS5 列表里的 CN 节点同样大多不可用、共享且不可信，
 * 所以这里只做「导入并实测存活」，不会默认启用，也不保证能用。
 */
public final class FreeNodeImporter {

    public interface Callback {
        void onProgress(String message);

        void onDone(int added, String message);
    }

    /** proxifly 的 CN 列表：原地址 + jsDelivr 镜像兜底。 */
    private static final String[] SOURCES = {
            "https://raw.githubusercontent.com/proxifly/free-proxy-list/main/proxies/countries/CN/data.txt",
            "https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/countries/CN/data.txt",
            "https://fastly.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/countries/CN/data.txt"
    };

    private static final int MAX_CANDIDATES = 90;
    private static final int THREADS = 12;
    private static final int PROBE_TIMEOUT_MS = 3500;

    private FreeNodeImporter() {
    }

    public static void importAsync(Context ctx, Callback cb) {
        final Context app = ctx.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                String text = download();
                if (text == null || text.trim().isEmpty()) {
                    main.post(() -> cb.onDone(0, "下载免费节点列表失败（网络不通或被拦截）"));
                    return;
                }
                List<VpnNode> candidates = parse(text);
                if (candidates.isEmpty()) {
                    main.post(() -> cb.onDone(0, "列表里没解析出可用格式的节点"));
                    return;
                }
                // 优先 socks5（支持 UDP），再 http
                List<VpnNode> socks = new ArrayList<>();
                List<VpnNode> https = new ArrayList<>();
                for (VpnNode n : candidates) {
                    if (n.isHttp()) {
                        https.add(n);
                    } else {
                        socks.add(n);
                    }
                }
                List<VpnNode> probe = new ArrayList<>();
                probe.addAll(socks);
                probe.addAll(https);
                if (probe.size() > MAX_CANDIDATES) {
                    probe = new ArrayList<>(probe.subList(0, MAX_CANDIDATES));
                }
                final int total = probe.size();
                main.post(() -> cb.onProgress("正在实测 " + total + " 个候选节点…"));

                ExecutorService pool = Executors.newFixedThreadPool(THREADS);
                List<Future<VpnNode>> futures = new ArrayList<>();
                final List<VpnNode> finalProbe = probe;
                for (final VpnNode n : finalProbe) {
                    futures.add(pool.submit((Callable<VpnNode>) () -> {
                        EgressChecker.Result r = EgressChecker.checkFast(n, PROBE_TIMEOUT_MS);
                        if (!r.ok || r.ip.isEmpty()) {
                            return null;
                        }
                        String province = matchProvince(r.region);
                        if (province.isEmpty()) {
                            // 只保留能对上 34 个省级行政区的，方便按省筛选
                            return null;
                        }
                        n.province = province;
                        n.name = "免费·" + province + "·" + shortIsp(r.isp);
                        n.builtin = false;
                        return n;
                    }));
                }
                pool.shutdown();

                List<VpnNode> alive = new ArrayList<>();
                int done = 0;
                for (Future<VpnNode> f : futures) {
                    done++;
                    try {
                        VpnNode n = f.get(PROBE_TIMEOUT_MS + 3000L, TimeUnit.MILLISECONDS);
                        if (n != null) {
                            alive.add(n);
                        }
                    } catch (Throwable ignored) {
                    }
                    if (done % 10 == 0) {
                        final int d = done;
                        main.post(() -> cb.onProgress("已测 " + d + "/" + total + "，可用 " + alive.size() + " 个"));
                    }
                }
                pool.shutdownNow();

                // 合并去重（按 host:port）
                List<VpnNode> existing = VpnStore.nodes(app);
                Set<String> seen = new HashSet<>();
                for (VpnNode n : existing) {
                    seen.add(n.host + ":" + n.port);
                }
                int added = 0;
                for (VpnNode n : alive) {
                    String key = n.host + ":" + n.port;
                    if (seen.add(key)) {
                        existing.add(n);
                        added++;
                    }
                }
                if (added > 0) {
                    VpnStore.saveNodes(app, existing);
                }
                final int addedFinal = added;
                final int aliveCount = alive.size();
                main.post(() -> cb.onDone(addedFinal,
                        "实测可用 " + aliveCount + " 个，新导入 " + addedFinal + " 个（已按省份自动归类）"));
            } catch (Throwable t) {
                main.post(() -> cb.onDone(0, "导入失败: " + t.getClass().getSimpleName() + " " + t.getMessage()));
            }
        }, "doudi-free-nodes").start();
    }

    private static String download() {
        for (String src : SOURCES) {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(src);
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", "DouDi/1.0");
                if (conn.getResponseCode() != 200) {
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                }
                if (sb.length() > 0) {
                    return sb.toString();
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    private static List<VpnNode> parse(String text) {
        List<VpnNode> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String line : text.split("\\r?\\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String type;
            String rest;
            if (line.startsWith("socks5://")) {
                type = "socks5";
                rest = line.substring("socks5://".length());
            } else if (line.startsWith("socks4://")) {
                continue; // 隧道不支持 socks4
            } else if (line.startsWith("http://")) {
                type = "http";
                rest = line.substring("http://".length());
            } else if (line.startsWith("https://")) {
                type = "http";
                rest = line.substring("https://".length());
            } else {
                continue;
            }
            int slash = rest.indexOf('/');
            if (slash >= 0) {
                rest = rest.substring(0, slash);
            }
            String user = "";
            String pass = "";
            int at = rest.lastIndexOf('@');
            if (at >= 0) {
                String auth = rest.substring(0, at);
                rest = rest.substring(at + 1);
                int colon = auth.indexOf(':');
                if (colon >= 0) {
                    user = auth.substring(0, colon);
                    pass = auth.substring(colon + 1);
                } else {
                    user = auth;
                }
            }
            int colon = rest.lastIndexOf(':');
            if (colon <= 0) {
                continue;
            }
            String host = rest.substring(0, colon).trim();
            String portStr = rest.substring(colon + 1).trim();
            int port;
            try {
                port = Integer.parseInt(portStr);
            } catch (Throwable t) {
                continue;
            }
            if (host.isEmpty() || port <= 0 || port > 65535) {
                continue;
            }
            // 排除本机地址
            if (host.startsWith("127.") || host.equals("localhost")) {
                continue;
            }
            String key = type + "|" + host + ":" + port;
            if (!seen.add(key)) {
                continue;
            }
            VpnNode n = VpnNode.of("", "", type, host, port, user, pass, false);
            out.add(n);
        }
        return out;
    }

    private static String matchProvince(String region) {
        if (region == null) {
            return "";
        }
        String r = region.replace("省", "").replace("市", "").replace("自治区", "")
                .replace("壮族", "").replace("回族", "").replace("维吾尔", "")
                .replace("特别行政区", "");
        for (String p : VpnStore.PROVINCES) {
            if (r.contains(p)) {
                return p;
            }
        }
        // 常见别名
        if (r.contains("内蒙")) {
            return "内蒙古";
        }
        return "";
    }

    private static String shortIsp(String isp) {
        if (isp == null || isp.isEmpty()) {
            return "未知线路";
        }
        String s = isp.replace("电信", "电信").replace("联通", "联通").replace("移动", "移动");
        if (s.length() > 8) {
            s = s.substring(0, 8);
        }
        return s;
    }
}
