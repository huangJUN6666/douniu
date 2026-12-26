package com.doudi.module.vpn;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 订阅 / 配置文件解析器（对应 FlClash「添加配置」里的 二维码 / 文件 / URL 三种导入方式）。
 *
 * <p>支持三种输入：
 * <ul>
 *   <li>Clash 配置（YAML，proxies: 列表）——机场订阅最常见的格式；</li>
 *   <li>节点链接逐行文本（anytls://、socks5://、socks://、http://、https://）；</li>
 *   <li>整段 Base64 编码的订阅文本（先解码再按行解析）。</li>
 * </ul>
 * 本模块隧道只支持 AnyTLS / SOCKS5 / HTTP 三种协议，其它协议（VMess/VLESS/Trojan/SS/Hysteria 等）
 * 会跳过并计数，最后在提示里告诉用户。
 */
public final class NodeImportParser {

    public static final class Result {
        public final List<VpnNode> nodes = new ArrayList<>();
        public int skipped = 0;
        public String error = "";
    }

    private NodeImportParser() {
    }

    public static Result parse(String text) {
        Result r = new Result();
        if (text == null || text.trim().isEmpty()) {
            r.error = "内容为空";
            return r;
        }
        String t = text.trim();
        if (t.startsWith("\uFEFF")) {
            t = t.substring(1).trim();
        }
        // 1) Clash YAML
        if (looksLikeClashYaml(t)) {
            parseClashYaml(t, r);
            if (!r.nodes.isEmpty()) {
                return r;
            }
        }
        // 2) 整体 Base64 的订阅
        String decoded = tryBase64(t);
        if (decoded != null && (decoded.contains("://") || decoded.contains("\n"))) {
            parseLines(decoded, r);
            if (!r.nodes.isEmpty()) {
                return r;
            }
        }
        // 3) 明文链接逐行
        parseLines(t, r);
        if (r.nodes.isEmpty() && r.skipped == 0) {
            r.error = "没有识别到可用节点（支持 AnyTLS / SOCKS5 / HTTP）";
        }
        return r;
    }

    // ---------------- Clash YAML ----------------

    private static boolean looksLikeClashYaml(String t) {
        return t.contains("proxies:") && (t.contains("type:") || t.contains("server:"));
    }

    private static void parseClashYaml(String text, Result r) {
        boolean inProxies = false;
        String curName = null, curType = null, curServer = null, curPass = null, curUser = null, curSni = null;
        int curPort = 0;
        boolean curInsecure = false;
        Set<String> seen = new HashSet<>();
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.replace("\t", "    ");
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int indent = line.indexOf(trimmed);
            // 顶级键切换：proxies 段落结束
            if (indent == 0 && trimmed.endsWith(":")) {
                if (inProxies && curName != null) {
                    flushYamlNode(r, seen, curName, curType, curServer, curPort, curUser, curPass, curSni, curInsecure);
                }
                inProxies = "proxies:".equals(trimmed) || "proxies:".equals(trimmed.replace(" ", ""));
                curName = null;
                continue;
            }
            if (!inProxies) {
                continue;
            }
            if (trimmed.startsWith("- ")) {
                // 新节点开始
                if (curName != null) {
                    flushYamlNode(r, seen, curName, curType, curServer, curPort, curUser, curPass, curSni, curInsecure);
                }
                curName = null;
                curType = null;
                curServer = null;
                curPass = null;
                curUser = null;
                curSni = null;
                curPort = 0;
                curInsecure = false;
                trimmed = trimmed.substring(2).trim();
                if (trimmed.startsWith("{")) {
                    // 单行流式：- {name: xx, type: anytls, server: 1.2.3.4, port: 443}
                    String body = trimmed.substring(1, trimmed.endsWith("}") ? trimmed.length() - 1 : trimmed.length());
                    for (String kv : body.split(",")) {
                        int c = kv.indexOf(':');
                        if (c <= 0) {
                            continue;
                        }
                        String k = kv.substring(0, c).trim().toLowerCase(Locale.ROOT);
                        String v = stripQuotes(kv.substring(c + 1).trim());
                        switch (k) {
                            case "name": curName = v; break;
                            case "type": curType = v; break;
                            case "server": curServer = v; break;
                            case "port": curPort = parsePort(v); break;
                            case "password": curPass = v; break;
                            case "username": curUser = v; break;
                            case "sni": curSni = v; break;
                            case "skip-cert-verify": curInsecure = "true".equalsIgnoreCase(v); break;
                            default: break;
                        }
                    }
                    flushYamlNode(r, seen, curName, curType, curServer, curPort, curUser, curPass, curSni, curInsecure);
                    curName = null;
                    continue;
                }
            }
            int c = trimmed.indexOf(':');
            if (c <= 0) {
                continue;
            }
            String k = trimmed.substring(0, c).trim().toLowerCase(Locale.ROOT);
            String v = stripQuotes(trimmed.substring(c + 1).trim());
            switch (k) {
                case "name": curName = v; break;
                case "type": curType = v; break;
                case "server": curServer = v; break;
                case "port": curPort = parsePort(v); break;
                case "password": curPass = v; break;
                case "username": curUser = v; break;
                case "sni": curSni = v; break;
                case "skip-cert-verify": curInsecure = "true".equalsIgnoreCase(v); break;
                default: break;
            }
        }
        if (inProxies && curName != null) {
            flushYamlNode(r, seen, curName, curType, curServer, curPort, curUser, curPass, curSni, curInsecure);
        }
    }

    private static void flushYamlNode(Result r, Set<String> seen, String name, String type, String server,
                                      int port, String user, String pass, String sni, boolean insecure) {
        String mapped = mapType(type);
        if (mapped == null) {
            if (type != null && !type.isEmpty()) {
                r.skipped++;
            }
            return;
        }
        if (server == null || server.trim().isEmpty() || port <= 0 || port > 65535) {
            r.skipped++;
            return;
        }
        String key = mapped + "|" + server + ":" + port;
        if (!seen.add(key)) {
            return;
        }
        VpnNode n = VpnNode.of(name == null ? "" : name, "境外", mapped, server.trim(), port,
                user == null ? "" : user, pass == null ? "" : pass, false);
        if ("anytls".equals(mapped)) {
            n.sni = sni == null ? "" : sni;
            n.insecure = insecure;
        }
        if (n.name.isEmpty()) {
            n.name = "订阅·" + n.protoLabel() + "·" + server.trim();
        }
        r.nodes.add(n);
    }

    private static String mapType(String type) {
        if (type == null) {
            return null;
        }
        switch (type.trim().toLowerCase(Locale.ROOT)) {
            case "anytls":
                return "anytls";
            case "socks5":
            case "socks":
                return "socks5";
            case "http":
                return "http";
            default:
                return null;
        }
    }

    private static String stripQuotes(String v) {
        if (v == null) {
            return "";
        }
        v = v.trim();
        if (v.length() >= 2 && ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'")))) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    private static int parsePort(String v) {
        try {
            return Integer.parseInt(v.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    // ---------------- 节点链接 ----------------

    private static void parseLines(String text, Result r) {
        Set<String> seen = new HashSet<>();
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) {
                continue;
            }
            VpnNode n = parseLink(line);
            if (n == null) {
                if (line.contains("://")) {
                    r.skipped++;
                }
                continue;
            }
            String key = n.type + "|" + n.host + ":" + n.port;
            if (seen.add(key)) {
                r.nodes.add(n);
            }
        }
    }

    private static VpnNode parseLink(String line) {
        int idx = line.indexOf("://");
        if (idx <= 0) {
            return null;
        }
        String scheme = line.substring(0, idx).toLowerCase(Locale.ROOT);
        String rest = line.substring(idx + 3);
        String name = "";
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            name = urlDecode(rest.substring(hash + 1));
            rest = rest.substring(0, hash);
        }
        String query = "";
        int q = rest.indexOf('?');
        if (q >= 0) {
            query = rest.substring(q + 1);
            rest = rest.substring(0, q);
        }
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
        }
        String type;
        switch (scheme) {
            case "anytls":
                type = "anytls";
                break;
            case "socks5":
            case "socks":
                type = "socks5";
                break;
            case "http":
            case "https":
                type = "http";
                break;
            default:
                return null;
        }
        String user = "";
        String pass = "";
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            String auth = rest.substring(0, at);
            rest = rest.substring(at + 1);
            int colon = auth.indexOf(':');
            if (colon >= 0) {
                user = urlDecode(auth.substring(0, colon));
                pass = urlDecode(auth.substring(colon + 1));
            } else {
                // anytls://password@host:port 只有一段密码
                if ("anytls".equals(type)) {
                    pass = urlDecode(auth);
                } else {
                    user = urlDecode(auth);
                }
            }
        }
        int colon = rest.lastIndexOf(':');
        if (colon <= 0) {
            return null;
        }
        String host = rest.substring(0, colon).trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        int port = parsePort(rest.substring(colon + 1));
        if (host.isEmpty() || port <= 0 || port > 65535) {
            return null;
        }
        VpnNode n = VpnNode.of(name.isEmpty() ? ("订阅·" + type.toUpperCase(Locale.ROOT) + "·" + host) : name,
                "境外", type, host, port, user, pass, false);
        if ("anytls".equals(type) && !query.isEmpty()) {
            for (String kv : query.split("&")) {
                int e = kv.indexOf('=');
                if (e <= 0) {
                    continue;
                }
                String k = kv.substring(0, e).toLowerCase(Locale.ROOT);
                String v = urlDecode(kv.substring(e + 1));
                if ("sni".equals(k) || "peer".equals(k)) {
                    n.sni = v;
                } else if ("insecure".equals(k) || "allowinsecure".equals(k) || "skip-cert-verify".equals(k)) {
                    n.insecure = "1".equals(v) || "true".equalsIgnoreCase(v);
                }
            }
        }
        return n;
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    // ---------------- Base64 ----------------

    private static String tryBase64(String t) {
        String s = t.replaceAll("\\s+", "");
        if (s.length() < 8) {
            return null;
        }
        // 不像 base64 的字符直接放弃
        if (!s.matches("^[A-Za-z0-9+/_=-]+$")) {
            return null;
        }
        try {
            s = s.replace('-', '+').replace('_', '/');
            while (s.length() % 4 != 0) {
                s = s + "=";
            }
            byte[] data = android.util.Base64.decode(s, android.util.Base64.DEFAULT);
            if (data == null || data.length == 0) {
                return null;
            }
            String out = new String(data, "UTF-8");
            // 解码结果应该可打印（含链接或换行）
            int printable = 0;
            for (int i = 0; i < Math.min(out.length(), 200); i++) {
                char ch = out.charAt(i);
                if (ch == '\n' || ch == '\r' || (ch >= 32 && ch < 127)) {
                    printable++;
                }
            }
            if (printable < Math.min(out.length(), 200) * 0.9) {
                return null;
            }
            return out;
        } catch (Throwable e) {
            return null;
        }
    }
}
