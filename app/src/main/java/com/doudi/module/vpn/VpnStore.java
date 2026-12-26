package com.doudi.module.vpn;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * VPN 节点与选择状态的持久化（存在模块 App 自己的私有 prefs 里）。
 *
 * <p>为什么不放宿主沙盒：VPN 服务跑在模块 App 进程，面板在抖音进程，
 * 两边读不到对方的私有配置；节点/选择/连接状态统一由模块 App 保存，
 * 面板只负责把用户带到这里。
 *
 * <p>v1.72 起支持多个「配置」（{@link VpnProfile}）：每个配置是一份节点列表
 * （来自订阅链接 / 内置快照 / 手动导入）。配置页列出全部配置，点进去才是该配置的节点页；
 * {@link #nodes(Context)} 返回当前激活配置的节点，旧的调用方无需改动。
 */
public final class VpnStore {

    private static final String PREFS = "doudi_vpn";
    private static final String KEY_NODES = "nodes";
    private static final String KEY_PROFILES = "profiles";
    private static final String KEY_ACTIVE = "active_profile";
    private static final String KEY_SELECTED = "selected_id";
    private static final String KEY_PROVINCE = "target_province";
    private static final String KEY_HOST_PKG = "host_pkg";
    /** 代理范围：false=仅抖音（默认，只放行宿主包走隧道），true=全局（所有 App 走隧道，排除模块自身防回环）。 */
    private static final String KEY_GLOBAL_MODE = "global_mode";
    /** 订阅快照版本：变了就清空旧节点列表、换成 APK 里最新的订阅节点快照（用户手动增删在此之前会被覆盖）。 */
    private static final String KEY_SUB_SNAPSHOT = "sub_snapshot_ver";
    private static final String SUB_SNAPSHOT_VER = "2026-12-26T2110";
    /** 订阅节点快照已灌入的旧标记（保留兼容旧数据）。 */
    private static final String KEY_SEEDED_SUB = "seeded_sub_v1";
    /** 打包进 APK 的「海外IP」节点快照：GitHub 公开免费代理列表实测 HTTPS CONNECT 可用的境外 HTTP/SOCKS5 节点。 */
    private static final String ASSET_SUB = "sub_nodes.json";
    /** 海外节点快照版本：变了就把旧的海外节点（含老的内置 AnyTLS 订阅）整体替换成最新免费节点。 */
    private static final String KEY_OVERSEAS_SEEDED = "seeded_overseas_v1";
    private static final String OVERSEAS_SEED_VER = "2026-12-26T2110";
    private static final String OVERSEAS_PROFILE_ID = "builtin";
    private static final String OVERSEAS_PROFILE_NAME = "海外IP";
    /** 内置「国内IP」配置：从 GitHub 免费代理列表实测出的中国大陆出口节点（HTTP/SOCKS5）。 */
    private static final String KEY_CN_SEEDED = "seeded_cn_ip_v2";
    private static final String CN_SEED_VER = "2026-12-26T2110";
    private static final String ASSET_CN = "cn_nodes.json";
    private static final String CN_PROFILE_ID = "cn_ip";
    private static final String CN_PROFILE_NAME = "国内IP";

    /** 进程内缓存，避免每次读节点都重新解析几十 KB 的 JSON。 */
    private static List<VpnProfile> cache;

    /** 34 个省级行政区，顺序按常用排列（广东/广西靠前方便找）。 */
    public static final String[] PROVINCES = {
            "广东", "广西", "海南", "福建", "湖南", "江西", "浙江", "江苏", "上海",
            "北京", "天津", "河北", "山西", "内蒙古", "辽宁", "吉林", "黑龙江",
            "安徽", "山东", "河南", "湖北", "重庆", "四川", "贵州", "云南", "西藏",
            "陕西", "甘肃", "青海", "宁夏", "新疆", "香港", "澳门", "台湾"
    };

    private VpnStore() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------------- 配置（profiles） ----------------

    private static synchronized List<VpnProfile> loadProfiles(Context ctx) {
        if (cache != null) {
            return cache;
        }
        SharedPreferences sp = prefs(ctx);
        String raw = sp.getString(KEY_PROFILES, "");
        List<VpnProfile> out = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) {
                        out.add(VpnProfile.fromJson(o));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (out.isEmpty()) {
            // 首次升级到多配置：把旧版单节点列表（内置快照/旧数据）迁移成默认配置「内置订阅」
            VpnProfile p = new VpnProfile();
            p.id = "builtin";
            p.name = "内置订阅";
            p.url = "";
            p.updatedAt = System.currentTimeMillis();
            p.nodes = new ArrayList<>(legacyNodes(ctx));
            out.add(p);
            prefs(ctx).edit().putString(KEY_ACTIVE, p.id).apply();
            persist(ctx, out);
        }
        // 灌入/刷新「海外IP」配置：版本号变了就把旧节点（含之前内置的 AnyTLS 机场订阅）整体换成最新的免费海外节点
        if (!OVERSEAS_SEED_VER.equals(sp.getString(KEY_OVERSEAS_SEEDED, ""))) {
            List<VpnNode> overseas = loadSeed(ctx, ASSET_SUB);
            if (!overseas.isEmpty()) {
                VpnProfile found = null;
                for (VpnProfile p : out) {
                    if (OVERSEAS_PROFILE_ID.equals(p.id)
                            || OVERSEAS_PROFILE_NAME.equals(p.name)
                            || "内置订阅".equals(p.name)) {
                        found = p;
                        break;
                    }
                }
                if (found == null) {
                    VpnProfile p = new VpnProfile();
                    p.id = OVERSEAS_PROFILE_ID;
                    p.name = OVERSEAS_PROFILE_NAME;
                    p.url = "";
                    p.updatedAt = System.currentTimeMillis();
                    p.nodes = new ArrayList<>(overseas);
                    out.add(0, p);
                } else {
                    found.name = OVERSEAS_PROFILE_NAME;
                    found.url = "";
                    found.nodes = new ArrayList<>(overseas);
                    found.updatedAt = System.currentTimeMillis();
                }
                persist(ctx, out);
            }
            // 旧版单列表预置里的 AnyTLS 节点一并清掉，避免残留旧数据被再次迁移回来
            prefs(ctx).edit()
                    .putString(KEY_OVERSEAS_SEEDED, OVERSEAS_SEED_VER)
                    .remove(KEY_NODES)
                    .apply();
        }
        // 灌入/刷新「国内IP」配置（实测可用的中国大陆出口免费节点）；版本号变了才刷新节点，用户删掉后不会再加回来
        if (!CN_SEED_VER.equals(sp.getString(KEY_CN_SEEDED, ""))) {
            List<VpnNode> cn = loadSeed(ctx, ASSET_CN);
            if (!cn.isEmpty()) {
                VpnProfile found = null;
                for (VpnProfile p : out) {
                    if (CN_PROFILE_ID.equals(p.id) || CN_PROFILE_NAME.equals(p.name)) {
                        found = p;
                        break;
                    }
                }
                if (found == null) {
                    VpnProfile p = new VpnProfile();
                    p.id = CN_PROFILE_ID;
                    p.name = CN_PROFILE_NAME;
                    p.url = "";
                    p.updatedAt = System.currentTimeMillis();
                    p.nodes = new ArrayList<>(cn);
                    out.add(p);
                } else {
                    found.nodes = new ArrayList<>(cn);
                    found.updatedAt = System.currentTimeMillis();
                }
                persist(ctx, out);
            }
            prefs(ctx).edit().putString(KEY_CN_SEEDED, CN_SEED_VER).apply();
        }
        // 节点刷新后旧的 selected_id 可能已经不存在：自动选回当前激活配置的第一个节点，避免列表没有高亮
        String sel = sp.getString(KEY_SELECTED, "");
        boolean selExists = false;
        if (!sel.isEmpty()) {
            for (VpnProfile p : out) {
                if (findById(p.nodes, sel) != null) {
                    selExists = true;
                    break;
                }
            }
        }
        if (sel.isEmpty() || !selExists) {
            String act = sp.getString(KEY_ACTIVE, "");
            VpnProfile ap = null;
            for (VpnProfile p : out) {
                if (p.id.equals(act)) {
                    ap = p;
                    break;
                }
            }
            if (ap == null && !out.isEmpty()) {
                ap = out.get(0);
            }
            String fallback = (ap != null && !ap.nodes.isEmpty()) ? ap.nodes.get(0).id : "";
            prefs(ctx).edit()
                    .putString(KEY_SELECTED, fallback)
                    .putString(KEY_ACTIVE, ap != null ? ap.id : act)
                    .apply();
        }
        cache = out;
        return out;
    }

    private static void persist(Context ctx, List<VpnProfile> list) {
        JSONArray arr = new JSONArray();
        for (VpnProfile p : list) {
            arr.put(p.toJson());
        }
        prefs(ctx).edit().putString(KEY_PROFILES, arr.toString()).apply();
    }

    public static synchronized List<VpnProfile> profiles(Context ctx) {
        return new ArrayList<>(loadProfiles(ctx));
    }

    public static synchronized VpnProfile activeProfile(Context ctx) {
        List<VpnProfile> list = loadProfiles(ctx);
        String id = prefs(ctx).getString(KEY_ACTIVE, "");
        for (VpnProfile p : list) {
            if (p.id.equals(id)) {
                return p;
            }
        }
        VpnProfile p = list.get(0);
        prefs(ctx).edit().putString(KEY_ACTIVE, p.id).apply();
        return p;
    }

    public static synchronized String activeProfileId(Context ctx) {
        return activeProfile(ctx).id;
    }

    public static synchronized void setActiveProfile(Context ctx, String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        prefs(ctx).edit().putString(KEY_ACTIVE, id).apply();
    }

    public static synchronized VpnProfile findProfile(Context ctx, String id) {
        if (id == null) {
            return null;
        }
        for (VpnProfile p : loadProfiles(ctx)) {
            if (p.id.equals(id)) {
                return p;
            }
        }
        return null;
    }

    public static synchronized VpnProfile createProfile(Context ctx, String name, String url, List<VpnNode> nodes) {
        List<VpnProfile> list = loadProfiles(ctx);
        VpnProfile p = VpnProfile.of(name, url, nodes);
        list.add(p);
        persist(ctx, list);
        prefs(ctx).edit().putString(KEY_ACTIVE, p.id).apply();
        return p;
    }

    public static synchronized boolean deleteProfile(Context ctx, String id) {
        List<VpnProfile> list = loadProfiles(ctx);
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id.equals(id)) {
                list.remove(i);
                removed = true;
            }
        }
        if (removed) {
            persist(ctx, list);
            if (id != null && id.equals(prefs(ctx).getString(KEY_ACTIVE, ""))) {
                prefs(ctx).edit().putString(KEY_ACTIVE, list.isEmpty() ? "" : list.get(0).id).apply();
            }
        }
        return removed;
    }

    public static synchronized void renameProfile(Context ctx, String id, String name) {
        VpnProfile p = findProfile(ctx, id);
        if (p != null && name != null && !name.trim().isEmpty()) {
            p.name = name.trim();
            persist(ctx, loadProfiles(ctx));
        }
    }

    public static synchronized void updateProfileNodes(Context ctx, String id, List<VpnNode> nodes) {
        VpnProfile p = findProfile(ctx, id);
        if (p != null) {
            p.nodes = new ArrayList<>(nodes);
            p.updatedAt = System.currentTimeMillis();
            persist(ctx, loadProfiles(ctx));
        }
    }

    // ---------------- 节点（当前激活配置的节点） ----------------

    public static synchronized List<VpnNode> nodes(Context ctx) {
        List<VpnNode> out = new ArrayList<>(activeProfile(ctx).nodes);
        // 旧版预置过「本地端口模板 / 空地址示例」节点（127.0.0.1:7890、10808、空 host），
        // 在手机上根本连不通，这里顺手把这类脏数据清掉。
        boolean dropped = false;
        for (int i = out.size() - 1; i >= 0; i--) {
            VpnNode n = out.get(i);
            String h = n.host == null ? "" : n.host.trim();
            if (h.isEmpty() || h.startsWith("127.") || "localhost".equalsIgnoreCase(h) || "::1".equals(h)) {
                out.remove(i);
                dropped = true;
            }
        }
        if (dropped) {
            saveNodes(ctx, out);
        }
        return out;
    }

    public static synchronized void saveNodes(Context ctx, List<VpnNode> list) {
        VpnProfile p = activeProfile(ctx);
        p.nodes = new ArrayList<>(list);
        p.updatedAt = System.currentTimeMillis();
        persist(ctx, loadProfiles(ctx));
    }

    /** 旧版单节点列表逻辑（内置快照灌入 + 读取 KEY_NODES），仅用于首次迁移成默认配置。 */
    private static List<VpnNode> legacyNodes(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        if (!SUB_SNAPSHOT_VER.equals(sp.getString(KEY_SUB_SNAPSHOT, ""))) {
            List<VpnNode> sub = loadSeed(ctx, ASSET_SUB);
            if (!sub.isEmpty()) {
                legacySave(ctx, sub);
                prefs(ctx).edit()
                        .putString(KEY_SUB_SNAPSHOT, SUB_SNAPSHOT_VER)
                        .putBoolean(KEY_SEEDED_SUB, true)
                        .putString(KEY_PROVINCE, "")
                        .apply();
                if (findById(sub, sp.getString(KEY_SELECTED, "")) == null) {
                    prefs(ctx).edit().putString(KEY_SELECTED, "").apply();
                }
                return sub;
            }
        }
        String raw = sp.getString(KEY_NODES, "");
        List<VpnNode> out = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) {
                        out.add(VpnNode.fromJson(o));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static void legacySave(Context ctx, List<VpnNode> list) {
        JSONArray arr = new JSONArray();
        for (VpnNode n : list) {
            arr.put(n.toJson());
        }
        prefs(ctx).edit().putString(KEY_NODES, arr.toString()).apply();
    }

    /** 从 assets 读取内置节点。读不到就当没有，不影响手动添加的节点。 */
    private static List<VpnNode> loadSeed(Context ctx, String assetName) {
        List<VpnNode> list = new ArrayList<>();
        java.io.InputStream in = null;
        try {
            in = ctx.getApplicationContext().getAssets().open(assetName);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int read;
            while ((read = in.read(buf)) > 0) {
                bo.write(buf, 0, read);
            }
            JSONArray arr = new JSONArray(new String(bo.toByteArray(), "UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                VpnNode n = VpnNode.fromJson(o);
                n.builtin = true;
                if (n.host != null && !n.host.trim().isEmpty()) {
                    list.add(n);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
        }
        return list;
    }

    public static String selectedId(Context ctx) {
        return prefs(ctx).getString(KEY_SELECTED, "");
    }

    public static void setSelectedId(Context ctx, String id) {
        prefs(ctx).edit().putString(KEY_SELECTED, id == null ? "" : id).apply();
    }

    public static String province(Context ctx) {
        return prefs(ctx).getString(KEY_PROVINCE, "");
    }

    public static void setProvince(Context ctx, String province) {
        prefs(ctx).edit().putString(KEY_PROVINCE, province == null ? "" : province).apply();
    }

    public static String hostPkg(Context ctx) {
        return prefs(ctx).getString(KEY_HOST_PKG, "com.ss.android.ugc.aweme");
    }

    public static void setHostPkg(Context ctx, String pkg) {
        if (pkg != null && !pkg.isEmpty()) {
            prefs(ctx).edit().putString(KEY_HOST_PKG, pkg).apply();
        }
    }

    /** 是否全局代理：默认 false，只代理抖音。 */
    public static boolean globalMode(Context ctx) {
        return prefs(ctx).getBoolean(KEY_GLOBAL_MODE, false);
    }

    public static void setGlobalMode(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_GLOBAL_MODE, on).apply();
    }

    public static VpnNode findById(List<VpnNode> list, String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (VpnNode n : list) {
            if (id.equals(n.id)) {
                return n;
            }
        }
        return null;
    }
}
