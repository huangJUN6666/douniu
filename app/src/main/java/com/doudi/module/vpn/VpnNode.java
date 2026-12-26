package com.doudi.module.vpn;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/**
 * 一个代理节点。
 *
 * <p>province 是给「目标省份」筛选用的标签：选广东时只列标签为广东的节点。
 * type 支持 socks5 / http / anytls：
 * <ul>
 *   <li>socks5：隧道直连节点；</li>
 *   <li>http：http 节点走本地 SOCKS5→HTTP CONNECT 桥，仅 TCP；</li>
 *   <li>anytls：AnyTLS 节点（机场订阅常见），经本地 SOCKS5→AnyTLS 桥转发，TLS 隧道复用，仅 TCP。</li>
 * </ul>
 */
public final class VpnNode {

    public String id = "";
    public String name = "";
    public String province = "";
    /** socks5 / http / anytls */
    public String type = "socks5";
    public String host = "";
    public int port = 1080;
    public String user = "";
    public String pass = "";
    /** AnyTLS 的 TLS SNI（留空则用服务器地址），其它协议忽略。 */
    public String sni = "";
    /** AnyTLS 是否跳过证书校验（对应订阅里的 skip-cert-verify），默认 false。 */
    public boolean insecure = false;
    /** 预置节点（可编辑，不可删或可删都行，这里只是展示标记） */
    public boolean builtin = false;

    public VpnNode() {
    }

    public static VpnNode of(String name, String province, String type, String host, int port,
                             String user, String pass, boolean builtin) {
        VpnNode n = new VpnNode();
        n.id = UUID.randomUUID().toString();
        n.name = name;
        n.province = province;
        n.type = type;
        n.host = host;
        n.port = port;
        n.user = user == null ? "" : user;
        n.pass = pass == null ? "" : pass;
        n.builtin = builtin;
        return n;
    }

    public boolean isHttp() {
        return "http".equalsIgnoreCase(type);
    }

    public boolean isAnyTls() {
        return "anytls".equalsIgnoreCase(type);
    }

    public String protoLabel() {
        if (isHttp()) {
            return "HTTP";
        }
        if (isAnyTls()) {
            return "AnyTLS";
        }
        return "SOCKS5";
    }

    public String endpoint() {
        return host + ":" + port;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("province", province);
            o.put("type", type);
            o.put("host", host);
            o.put("port", port);
            o.put("user", user);
            o.put("pass", pass);
            o.put("sni", sni);
            o.put("insecure", insecure);
            o.put("builtin", builtin);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public static VpnNode fromJson(JSONObject o) {
        VpnNode n = new VpnNode();
        n.id = o.optString("id", "");
        if (n.id.isEmpty()) {
            n.id = UUID.randomUUID().toString();
        }
        n.name = o.optString("name", "");
        n.province = o.optString("province", "");
        n.type = o.optString("type", "socks5");
        n.host = o.optString("host", "");
        n.port = o.optInt("port", 1080);
        n.user = o.optString("user", "");
        n.pass = o.optString("pass", "");
        n.sni = o.optString("sni", "");
        n.insecure = o.optBoolean("insecure", false);
        n.builtin = o.optBoolean("builtin", false);
        return n;
    }

    public VpnNode copy() {
        return fromJson(toJson());
    }
}
