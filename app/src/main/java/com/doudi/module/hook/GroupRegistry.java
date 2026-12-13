package com.doudi.module.hook;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 群档案：识别一次，长期锁死。
 *
 * <h3>为什么要有它</h3>
 * 以前每次打开「按群开关」都要现场枚举会话：会话服务给不全、界面只扫得到
 * 当前屏幕那十来个，于是列表忽多忽少，用户看到的就是「只能看 10 个」。
 *
 * <p>抖音的会话 ID 本身不会变（同一个群换 id 是极少数情况），名字和群号也稳定。
 * 所以正确做法是：<b>花一次时间把它全量识别出来，存成档案</b>，之后所有界面
 * 都读档案 —— 不再依赖当前屏幕、不再依赖服务返回多少。
 *
 * <h3>数据从哪来（三路合并，都只读）</h3>
 * <ol>
 *   <li><b>会话服务</b> {@code IImConversationService}：id + 名字，最准，但条数不定；</li>
 *   <li><b>历史所见</b> {@code Config.orderedSeenSessions()}：凡来过消息的会话都记过，
 *       数量最多，基本等于「全部群」；</li>
 *   <li><b>已有档案</b>：上一轮识别的结果，群号就是从这里继承下来的。</li>
 * </ol>
 *
 * <p>三路按会话 ID 合并，再补群号（{@code Config.groupNoOf}）和名字，
 * 最后<b>只保留群聊</b>（单聊不参与自动回复，也不该出现在这个列表里）。
 *
 * <h3>群聊怎么判定</h3>
 * 抖音不给现成的 type 字段可读，所以用三条可观测证据：
 * <ul>
 *   <li>名字带人数后缀 {@code (183)} —— 只有群才这么显示，最硬；</li>
 *   <li>会话 ID 形态：{@code 0:1:uid:uid} 是单聊，{@code 0:2:...} 是群；</li>
 *   <li>有群号 —— 单聊没有群号。</li>
 * </ul>
 * 纯数字长 ID（消息页那套）默认按群处理：宁可多列一个，也不要把用户的群漏掉。
 */
public final class GroupRegistry {

    /** 档案的存储键（prefs 里一串 JSON） */
    private static final String KEY = "group_archive_v1";

    /** 一条档案 */
    public static final class Group {
        public String id = "";
        public String no = "";
        public String name = "";
        public long at;
        public boolean group = true;
        /** 这条是从哪来的：存档 / 服务 / 历史，排查时看它 */
        public String source = "";

        public String key() {
            return id != null && !id.isEmpty() ? id : "name:" + (name == null ? "" : name);
        }
    }

    /** 识别进度回调（在主线程之外调用，调用方自己切主线程） */
    public interface Progress {
        void onStep(int done, int total, String label);
    }

    private GroupRegistry() {
    }

    // ---------------- 存取 ----------------

    public static synchronized List<Group> all() {
        List<Group> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(Config.text(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Group g = new Group();
                g.id = o.optString("id", "");
                g.no = o.optString("no", "");
                // 旧版本把 19 位 short_id 当群号存过，读的时候直接作废，
                // 否则错的值会一直留在档案里，越识别越乱。
                if (!g.no.isEmpty() && !g.no.matches("\\d{6,15}")) {
                    g.no = "";
                }
                g.name = o.optString("name", "");
                g.at = o.optLong("at", 0L);
                g.group = o.optBoolean("g", true);
                g.source = o.optString("src", "");
                if (g.name.isEmpty() && g.id.isEmpty()) {
                    continue;
                }
                out.add(g);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static synchronized void save(List<Group> list) {
        JSONArray arr = new JSONArray();
        // 按 key 去重：同一个会话 ID 只留第一条。
        // 之前重复行就是这么来的 —— 同一群一条「有 ID」、一条「只有名字」。
        java.util.LinkedHashMap<String, Group> uniq = new java.util.LinkedHashMap<>();
        for (Group g : list) {
            if (g == null) {
                continue;
            }
            if (isEmpty(g.id) && isEmpty(g.name)) {
                continue;
            }
            String k = g.key();
            if (!uniq.containsKey(k)) {
                uniq.put(k, g);
            }
        }
        try {
            for (Group g : uniq.values()) {
                JSONObject o = new JSONObject();
                o.put("id", g.id == null ? "" : g.id);
                o.put("no", g.no == null ? "" : g.no);
                o.put("name", g.name == null ? "" : g.name);
                o.put("at", g.at);
                o.put("g", g.group);
                o.put("src", g.source == null ? "" : g.source);
                arr.put(o);
            }
        } catch (Throwable ignored) {
        }
        Config.putStringFor(KEY, arr.toString());
    }

    /** 档案里的群聊数量 */
    public static synchronized int count() {
        int n = 0;
        for (Group g : all()) {
            if (g.group) {
                n++;
            }
        }
        return n;
    }

    public static synchronized void clear() {
        Config.putStringFor(KEY, "[]");
    }

    /** 按会话 id 找档案 */
    public static Group byId(String id) {
        if (isEmpty(id)) {
            return null;
        }
        for (Group g : all()) {
            if (id.equals(g.id)) {
                return g;
            }
        }
        return null;
    }

    /**
     * 全量识别：合并三路数据 → 判定群聊 → 落盘。
     *
     * <p>纯读取，不发消息、不进群、不碰导航。可以在任何线程调用（内部只读反射 + prefs）。
     */
    public static List<Group> discover(ClassLoader cl, Progress p) {
        return discover(cl, null, p);
    }

    /**
     * 全量识别（带界面扫描）。
     *
     * <p>多这一路的原因：会话服务和历史记录都依赖「以前来过消息」，
     * 新加的群、很久没说话的群两边都没有。当前消息页上看得见的那些名字，
     * 正好补这个缺口（id 留空，靠 name:群名 和白名单对齐）。
     */
    public static List<Group> discover(ClassLoader cl, android.app.Activity activity,
                                       Progress p) {
        final int total = 6;
        Map<String, Group> map = new LinkedHashMap<>();

        // 1) 已有档案：群号只在这里有，必须最先装进来
        for (Group g : all()) {
            map.put(g.key(), g);
        }
        if (p != null) {
            p.onStep(1, total, "读取存档 " + map.size() + " 条");
        }

        // 2) IM 会话表：**唯一权威**来源（id + 群名 + 类型 + 人数）
        //
        // 表结构已在真机确认（im_conversation）：
        //   conversation_id | name | conversation_type | participant_count | update_time
        // 加密库打不开，但宿主给我们的连接是解密后的，借它查就行。
        // 这一路拿到的名字**不做 OCR 校验** —— 它就是抖音自己写的群名。
        int fromDb = 0;      // 库里读到的「ID+群名+群号」行数（不是新增数）
        int dumped = 0;
        try {
            // 刚启动时 IM 层还没查过库，连接要等一会儿才抓得到。
            // 识别跑在后台线程，等 2.5 秒不影响手感，却能救「开机就点识别」这条路。
            if (p != null && !ImWcdb.hasDb()) {
                p.onStep(2, total, "等待会话库…");
            }
            ImWcdb.awaitDb(2500L);
            // 上一次档案里的 ID，用来对比「这次为什么少了」
            java.util.Set<String> archiveIds = new java.util.HashSet<>();
            for (Group g : map.values()) {
                if (!isEmpty(g.id)) {
                    archiveIds.add(g.id);
                }
            }
            java.util.Set<String> seenIds = new java.util.HashSet<>();
            // **一个群只有一个会话 ID**，所以按 ID 去重就够了。
            // 以前看到「重复」，是同一群既有「有 ID 的一条」又有「只有名字的一条」，
            // 两条各自成了一行；现在只认三样齐全（ID + 群名 + 群号）的行。
            for (String[] row : ImDbWatcher.conversations()) {
                if (row == null || row.length < 6) {
                    continue;
                }
                String id = row[0];
                String name = MessageListScanner.normalize(row[1]);
                String no = row[5] == null ? "" : row[5].trim();
                if (isEmpty(id) || isEmpty(name)) {
                    continue;
                }
                // 库里没带群号时，用群资料页抓到的补（Config 已按会话 ID 存好）
                if (isEmpty(no)) {
                    no = Config.groupNoOf(id);
                }
                // 群号必须是 6~15 位纯数字，否则这条不算群（私聊/服务号都没有）
                if (!no.matches("\\d{6,15}")) {
                    continue;
                }
                fromDb++;
                seenIds.add(id);
                Group g = map.get(id);
                if (g == null) {
                    g = new Group();
                    g.id = id;
                    map.put(id, g);
                }
                g.name = name;
                g.no = no;
                g.group = true;
                g.source = "数据库";
                long at = parseLong(row[4]);
                if (at > 0) {
                    g.at = at;
                }
                dumped++;
                if (dumped <= 5) {
                    Logs.add("群档案源[库] id=" + id + " 名=" + name + " 群号=" + no);
                }
            }
            // 上次档案里有、这次库里没有的 ID：单独打出来，用来判断是不是被踢/退群。
            if (!archiveIds.isEmpty()) {
                StringBuilder gone = new StringBuilder();
                int goneCount = 0;
                for (String id : archiveIds) {
                    if (seenIds.contains(id)) {
                        continue;
                    }
                    goneCount++;
                    if (goneCount <= 10) {
                        gone.append(id.length() > 8
                                ? id.substring(id.length() - 8) : id).append(' ');
                    }
                }
                if (goneCount > 0) {
                    Logs.add("群档案：上次有、这次没有 " + goneCount + " 个（尾号 "
                            + gone + "）→ 库里已无这个会话或读不到群号，通常是被踢/退群");
                }
            }
        } catch (Throwable ignored) {
        }
        // 三样不齐的一律不出现：没有 ID（界面扫来的）、没有群号（不是群）都清掉。
        // 库没读到时一条都不删，免得把整个档案清空。
        if (fromDb > 0) {
            List<String> drop = new ArrayList<>();
            for (Map.Entry<String, Group> en : map.entrySet()) {
                Group g = en.getValue();
                if (isEmpty(g.id) || isEmpty(g.no) || isEmpty(g.name)) {
                    drop.add(en.getKey());
                }
            }
            for (String k : drop) {
                map.remove(k);
            }
            if (!drop.isEmpty()) {
                Logs.add("群档案：清掉 " + drop.size() + " 条「ID/群名/群号」不全的行");
            }
        }
        if (p != null) {
            p.onStep(2, total, "会话表 +" + fromDb + "，共 " + map.size());
        }

        // 2) 会话服务：id + 名字
        int fromService = 0;
        try {
            List<ForwardPicker.Conv> convs = ForwardPicker.loadFromService(cl);
            for (ForwardPicker.Conv c : convs) {
                if (c == null || isEmpty(c.id)) {
                    continue;
                }
                Group g = map.get(c.id);
                if (g == null) {
                    g = new Group();
                    g.id = c.id;
                    map.put(c.id, g);
                    fromService++;
                }
                String name = MessageListScanner.normalize(c.name);
                if (!name.isEmpty() && !looksLikeSummary(name)) {
                    // 服务给的名字最可信，但没有人数后缀时不要覆盖已有的「群名 (N)」
                    if (g.name.isEmpty() || !hasCountSuffix(g.name)) {
                        g.name = name;
                    }
                }
                if (isEmpty(g.source)) {
                    g.source = "服务";
                }
            }
        } catch (Throwable ignored) {
        }
        if (p != null) {
            p.onStep(3, total, "会话服务 +" + fromService + "，共 " + map.size());
        }

        // 3) 历史所见：凡来过消息的都记过，数量最全
        int fromSeen = 0;
        try {
            for (Map.Entry<String, String> e : Config.orderedSeenSessions()) {
                String id = e.getKey();
                if (isEmpty(id)) {
                    continue;
                }
                Group g = map.get(id);
                if (g == null) {
                    g = new Group();
                    g.id = id;
                    map.put(id, g);
                    fromSeen++;
                }
                String name = MessageListScanner.normalize(e.getValue());
                if (g.name.isEmpty() && !name.isEmpty() && !looksLikeSummary(name)) {
                    g.name = name;
                }
                if (isEmpty(g.source)) {
                    g.source = "历史";
                }
            }
        } catch (Throwable ignored) {
        }
        if (p != null) {
            p.onStep(4, total, "历史会话 +" + fromSeen + "，共 " + map.size());
        }

        // 4) 界面扫描：当前消息页上看得到的会话名（补「从没来过消息」的新群）
        int fromUi = 0;
        try {
            if (activity != null && activity.getWindow() != null) {
                android.view.View decor = activity.getWindow().getDecorView();
                MessageListScanner.dumpRowTags(decor);
                for (MessageListScanner.Item item : MessageListScanner.scan(decor, 0)) {
                    String name = MessageListScanner.normalize(item == null ? null : item.name);
                    if (isEmpty(name) || looksLikeSummary(name)) {
                        continue;
                    }
                    String key = "name:" + name;
                    Group g = map.get(key);
                    if (g == null) {
                        g = new Group();
                        g.name = name;
                        map.put(key, g);
                        fromUi++;
                    }
                    if (isEmpty(g.name)) {
                        g.name = name;
                    }
                    if (isEmpty(g.source)) {
                        g.source = "界面";
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (p != null) {
            p.onStep(5, total, "界面扫描 +" + fromUi + "，共 " + map.size());
        }

        // 5) 补群号 / 补名字 / 判类型 / 只留群聊
        java.util.Set<String> ignoreSet = ignored();
        List<Group> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Group g : map.values()) {
            // 库读到了东西就按「三样齐全」的硬标准：会话 ID + 群名 + 群号。
            // 少一样都不出现 —— 用户要的是「能对上号的群」，不是一堆猜出来的名字。
            if (fromDb > 0 && (isEmpty(g.id) || isEmpty(g.no))) {
                continue;
            }
            if (isEmpty(g.no)) {
                g.no = Config.groupNoOf(g.id);
            }
            if (isEmpty(g.name)) {
                g.name = MessageListScanner.normalize(Config.sessionNameLoose(g.id));
            }
            if (isEmpty(g.name)) {
                continue;   // 名字都没有的，列出来也没法让用户认，等下次
            }
            // 挡历史脏名字：「北海」「在线」「3条新消息」这类，都是早年把
            // 消息正文/状态文字当成群名记下来的。仓库里既然有现成的校验就一定要用，
            // 否则存档会把这些垃圾永久固化 —— 用户的原话是「我都没北海这个群」。
            if (!"数据库".equals(g.source)) {
                // 只有 OCR / 历史来的名字才需要这层校验。
                // 会话表里的 name 是抖音自己写的，不存在「把消息正文当群名」的问题。
                if (!Config.usableSessionName(g.name)
                        || !MessageListScanner.plausibleName(g.name)
                        || !looksLikeGroupName(g.name)) {
                    continue;
                }
            }
            if (ignoreSet.contains(g.name.trim())) {
                continue;   // 用户长按删过的，不再列
            }
            if (g.at <= 0) {
                g.at = now;
            }
            if (looksGroup(g)) {
                out.add(g);
            }
        }
        out.sort((a, b) -> Long.compare(b.at, a.at));
        // **库没读到就绝对不许覆盖档案**。
        // 这是「刚识别好的群，过一会儿又没了 / 又多出几个没群号的」的真正原因：
        // 启动时还有一次自动识别，那时候 WCDB 连接常常还没抓到，库这一路是 0 条，
        // 结果它拿「存档 + 界面扫到的名字」又写了一遍，把好的档案冲掉了。
        if (fromDb == 0 && !all().isEmpty()) {
            if (p != null) {
                p.onStep(6, total, "没读到会话库，保留原档案");
            }
            Logs.add("群档案：这次没读到会话库，保留原档案（" + all().size() + " 条不动）");
            return all();
        }
        save(out);
        if (p != null) {
            p.onStep(6, total, "写入档案 " + out.size() + " 个群聊");
        }
        Logs.add("群档案：识别完成，群聊 " + out.size() + " 个 / 候选 " + map.size()
                + "（来源：存档 " + map.size() + "、服务 " + fromService
                + "、历史 " + fromSeen + "、界面 " + fromUi + "）");
        int probe = 0;
        for (Group g : out) {
            if (probe++ >= 12) {
                break;
            }
            Logs.add("群档案条目：" + (g.id.isEmpty() ? "-" : shortId(g.id))
                    + " | " + g.name + " | 群号=" + (g.no.isEmpty() ? "-" : g.no)
                    + " | " + g.source);
        }
        return out;
    }

    // ---------------- 判定 ----------------

    /** 群聊判定：三条可观测证据，命中任意一条即群 */
    private static boolean looksGroup(Group g) {
        String id = g.id == null ? "" : g.id;
        String name = g.name == null ? "" : g.name;
        if (hasCountSuffix(name)) {
            return true;                    // 「群名 (183)」只有群这么显示
        }
        if (!isEmpty(g.no)) {
            return true;                    // 单聊没有群号
        }
        if (id.startsWith("0:1:")) {
            return false;                   // 0:1:uid:uid = 单聊（双人群会在名字后缀那条命中）
        }
        if (id.startsWith("0:2:") || id.startsWith("0:0:")) {
            return true;
        }
        // 界面扫到的名字：先按群列（消息页顶部大多是群，用户要的是能看到它们）
        if ("界面".equals(g.source)) {
            return true;
        }
        if (id.isEmpty()) {
            return true;
        }
        // 历史/服务来的，既没人数后缀、也没群号、id 也不像群 ——
        // 大概率是单聊（比如某人昵称被当成会话名）。**不列**。
        // 以前这里一律 return true，结果单聊混进群列表，用户看到「北海」这种不认识的条目。
        return false;
    }

    /**
     * 「像不像一个群名」。
     *
     * <p>为什么光靠 {@code plausibleName} 不够：消息页是 OCR 读的，标题和正文只按
     * y 坐标分行，很容易把**消息正文**当成标题 —— 用户的真实反馈是
     * 「我都没有『北海』这个群」「『让你们下载快点』不是群」。
     *
     * <p>这里按「群名的形态」再筛一遍：
     * <ul>
     *   <li>长度 2~22：群名不会是一整句话；</li>
     *   <li>不含句读（。！？，；）：那是有语气的话，不是名字；</li>
     *   <li>不含第二人称/口语连接词（你们、我们、什么、怎么、可以、已经…）；</li>
     *   <li>不是纯数字/纯符号。</li>
     * </ul>
     * 宁可少列一个群，也不要再让用户看到不认识的条目。
     */
    private static boolean looksLikeGroupName(String name) {
        if (name == null) {
            return false;
        }
        String t = name.trim();
        if (t.length() < 2 || t.length() > 22) {
            return false;
        }
        if (t.matches(".*[。！？!?，,；;].*")) {
            return false;
        }
        String[] talk = {"你们", "我们", "他们", "什么", "怎么", "为什么",
                "可以", "已经", "还是", "就是", "不是", "这个", "那个",
                "吗", "吧", "呢", "啊", "了"};
        for (String w : talk) {
            if (t.contains(w)) {
                return false;
            }
        }
        if (t.matches("^[\\d\\s\\p{Punct}]+$")) {
            return false;
        }
        return true;
    }

    private static boolean hasCountSuffix(String name) {
        return name != null && name.matches(".*[(（]\\d+[)）]\\s*$");
    }

    /** 消息摘要被当成群名的情况：「张三：在吗」「[语音] 3"」 */
    private static boolean looksLikeSummary(String name) {
        if (name == null) {
            return true;
        }
        String t = name.trim();
        if (t.isEmpty()) {
            return true;
        }
        if (t.contains("：") || t.contains(": ")) {
            return true;
        }
        if (t.startsWith("[") || t.startsWith("【")) {
            return true;
        }
        return t.length() > 40;
    }

    private static String shortId(String id) {
        if (id == null) {
            return "-";
        }
        return id.length() <= 14 ? id : "…" + id.substring(id.length() - 10);
    }

    // ---------------- 人工忽略 ----------------

    private static final String KEY_IGNORE = "group_archive_ignore";

    /**
     * 用户手动删掉的条目。
     *
     * <p>为什么需要它：消息页是 OCR 读的，「让你们下载快点」这种消息正文
     * 会被当成群名，任何规则都挡不全。与其追求 100% 自动准确，
     * 不如让用户长按删一次 —— 记进忽略表，以后识别也不会再加回来。
     */
    public static synchronized java.util.Set<String> ignored() {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        try {
            JSONArray arr = new JSONArray(Config.text(KEY_IGNORE, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String v = arr.optString(i, "");
                if (!isEmpty(v)) {
                    out.add(v);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 长按删除：加入忽略表 + 从档案里移除 */
    public static synchronized void ignore(String name) {
        if (isEmpty(name)) {
            return;
        }
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>(ignored());
        set.add(name.trim());
        JSONArray arr = new JSONArray();
        for (String v : set) {
            arr.put(v);
        }
        Config.putStringFor(KEY_IGNORE, arr.toString());
        java.util.List<Group> keep = new ArrayList<>();
        for (Group g : all()) {
            if (!name.trim().equals(g.name)) {
                keep.add(g);
            }
        }
        save(keep);
        Logs.add("群档案：已忽略「" + name + "」，之后不再列出");
    }

    /**
     * 把「开关」和「白名单」对齐一次。
     *
     * <p>做三件事，都是「开了却不回」的直接原因：
     * <ol>
     *   <li>白名单里的会话 ID 在档案里已经不存在（退群/被踢）→ 删掉，别占位；</li>
     *   <li>白名单只存了 {@code name:群名} 的 → 补上会话 ID，回复链路按 ID 匹配才命中；</li>
     *   <li>只存了 ID 的 → 补上 {@code name:群名}，群改名/换号时还能对上。</li>
     * </ol>
     * 纯本地整理，不动 deny，不碰总开关。
     */
    public static void reconcileSessions() {
        try {
            List<Group> all = all();
            java.util.Map<String, Group> byId = new java.util.LinkedHashMap<>();
            java.util.Map<String, Group> byName = new java.util.LinkedHashMap<>();
            for (Group g : all) {
                if (g == null || !g.group) {
                    continue;
                }
                if (!isEmpty(g.id)) {
                    byId.put(g.id, g);
                }
                if (!isEmpty(g.name)) {
                    byName.put(Config.bareName(g.name), g);
                }
            }
            java.util.Set<String> allow = Config.fatFishSessionAllow();
            if (allow.isEmpty()) {
                return;
            }
            java.util.Set<String> fresh = new java.util.LinkedHashSet<>();
            int dropped = 0;
            int filled = 0;
            for (String key : allow) {
                if (isEmpty(key)) {
                    continue;
                }
                if (key.startsWith("name:")) {
                    Group g = byName.get(Config.bareName(key.substring(5)));
                    if (g == null) {
                        dropped++;
                        continue;       // 档案里没这个群了，清掉
                    }
                    fresh.add(key);
                    if (!isEmpty(g.id) && fresh.add(g.id)) {
                        filled++;
                    }
                } else {
                    Group g = byId.get(key);
                    if (g == null) {
                        dropped++;
                        continue;       // 退群/被踢，白名单里不该再留
                    }
                    fresh.add(key);
                    if (!isEmpty(g.name) && fresh.add("name:" + Config.bareName(g.name))) {
                        filled++;
                    }
                }
            }
            if (dropped > 0 || filled > 0 || fresh.size() != allow.size()) {
                Config.setFatFishSessionAllow(fresh);
                Logs.add("大肥鱼按群：白名单已对齐（补 " + filled + " 条 / 清 "
                        + dropped + " 条，现 " + fresh.size() + " 条）");
            }
        } catch (Throwable t) {
            Logs.add("大肥鱼按群：白名单对齐失败 " + t.getClass().getSimpleName());
        }
    }

    private static int parseInt(String v) {
        try {
            return Integer.parseInt(v.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long parseLong(String v) {
        try {
            return Long.parseLong(v.trim());
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    /**
     * 从会话 ext 里找群号。
     *
     * <p>抖音把「群号」叫法不统一：有的版本写 {@code short_id}，
     * 有的在 {@code conversation_short_id}，还有 {*_no / group_number} 之类的变体。
     * 这里不猜死一个键，凡是键名带 short / groupno / group_no / number 的
     * 且值是纯数字（4~20 位）就当群号。
     */
    public static String groupNoFromExt(String ext) {
        if (isEmpty(ext)) {
            return "";
        }
        try {
            JSONObject o = new JSONObject(ext);
            String hit = pickNo(o);
            if (!hit.isEmpty()) {
                return hit;
            }
        } catch (Throwable ignored) {
        }
        // 不是合法 JSON 时退回「正则捞 short_id」
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"[a-zA-Z_]*short[a-zA-Z_]*\"\\s*:\\s*\"?(\\d{4,20})\"?")
                    .matcher(ext);
            if (m.find()) {
                return m.group(1);
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String pickNo(JSONObject o) {
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            String lk = k.toLowerCase(java.util.Locale.ROOT);
            boolean named = lk.contains("short") || lk.contains("groupno")
                    || lk.contains("group_no") || lk.contains("groupnumber")
                    || lk.contains("group_number");
            if (!named) {
                continue;
            }
            String v = o.optString(k, "").trim();
            if (v.matches("\\d{4,20}") && !"0".equals(v)) {
                return v;
            }
        }
        return "";
    }

    /** 只把 ext 的键名打出来（排查字段用），值不落日志 */
    private static String extKeys(String ext) {
        if (isEmpty(ext)) {
            return "-";
        }
        try {
            JSONObject o = new JSONObject(ext);
            StringBuilder sb = new StringBuilder();
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext() && sb.length() < 240) {
                String k = it.next();
                if (k.toLowerCase(java.util.Locale.ROOT).contains("short")
                        || k.toLowerCase(java.util.Locale.ROOT).contains("group")) {
                    sb.append(k).append('=').append(o.optString(k, "")).append(' ');
                }
            }
            return sb.length() == 0 ? "无short/group键" : sb.toString();
        } catch (Throwable t) {
            return "非JSON";
        }
    }
}
