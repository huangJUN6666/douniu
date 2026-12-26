package com.doudi.module.vpn;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 一个「配置」：一条订阅链接（或一次导入/内置快照）对应的一组节点。
 *
 * <p>用户可以配置多个订阅链接，在配置页里点哪个配置，节点页就显示哪个配置的节点；
 * 连接 VPN 时使用的也是当前激活配置里的选中节点。
 */
public final class VpnProfile {

    public String id = "";
    public String name = "";
    /** 订阅链接；内置快照 / 手动导入的配置为空串。 */
    public String url = "";
    /** 最近一次导入/更新的时间（毫秒）。 */
    public long updatedAt = 0L;
    public List<VpnNode> nodes = new ArrayList<>();

    public static VpnProfile of(String name, String url, List<VpnNode> nodes) {
        VpnProfile p = new VpnProfile();
        p.id = UUID.randomUUID().toString();
        p.name = name == null ? "" : name;
        p.url = url == null ? "" : url;
        p.updatedAt = System.currentTimeMillis();
        if (nodes != null) {
            p.nodes = new ArrayList<>(nodes);
        }
        return p;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("url", url);
            o.put("updatedAt", updatedAt);
            JSONArray arr = new JSONArray();
            for (VpnNode n : nodes) {
                arr.put(n.toJson());
            }
            o.put("nodes", arr);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public static VpnProfile fromJson(JSONObject o) {
        VpnProfile p = new VpnProfile();
        p.id = o.optString("id", "");
        if (p.id.isEmpty()) {
            p.id = UUID.randomUUID().toString();
        }
        p.name = o.optString("name", "");
        p.url = o.optString("url", "");
        p.updatedAt = o.optLong("updatedAt", 0L);
        JSONArray arr = o.optJSONArray("nodes");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject no = arr.optJSONObject(i);
                if (no != null) {
                    p.nodes.add(VpnNode.fromJson(no));
                }
            }
        }
        return p;
    }
}
