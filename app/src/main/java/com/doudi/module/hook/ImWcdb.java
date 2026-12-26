package com.doudi.module.hook;

import android.database.Cursor;

import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 抖音 IM 真正的数据库连接 —— 腾讯 WCDB（{@code com.tencent.wcdb.compat.SQLiteDatabase}）。
 *
 * <h3>为什么要单独一个类</h3>
 * {@link ImDbWatcher} 挂的是系统的 {@code android.database.sqlite.SQLiteDatabase}，
 * 实测只挂到 {@code ss_app_log.db}、{@code verifystorage.db} 这些边角库 ——
 * 会话表一条也读不到（日志里「来源：数据库」永远是 0）。
 *
 * <p>根因：抖音 IM 走 WCDB2，进程里加载的是 {@code libwcdb2.so}，
 * Java 层是 {@code com.tencent.wcdb.compat.SQLiteDatabase} —— 和系统类
 * <b>没有任何继承关系</b>，所以系统那套 hook 全部落空。
 *
 * <h3>表名不是 im_conversation</h3>
 * 41.5 的真机上，会话表叫 {@code conversation_core} / {@code conversation_list}
 * （老版本/副库才是 {@code im_conversation}）。所以这里不写死表名，
 * 先查 {@code sqlite_master} 看哪个在，再 {@code PRAGMA table_info} 拿列，
 * 按列名语义挑（id / name / type / 人数 / 时间 / pinned）。
 * 这样换版本也不用改代码。
 */
public final class ImWcdb {

    private static final String WCDB = "com.tencent.wcdb.compat.SQLiteDatabase";

    /** 会话表的候选名，按优先级 */
    private static final String[] TABLES = {
            "conversation_core", "im_conversation", "conversation_list", "conversation"
    };

    private static volatile Object sDb;
    private static volatile long sCapturedAt;
    private static volatile Method sGetPath;
    private static volatile String sPath = "";

    /** 最近一次读到的表结构，置顶写库时复用 */
    private static volatile String sTable = "";
    private static volatile Map<String, String> sCols = new LinkedHashMap<>();

    /** 已经打过列名日志的表，避免每次置顶都刷屏 */
    private static final java.util.Set<String> sProbed =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** 探针只跑一次 */
    private static volatile boolean sProbedExtras;

    private ImWcdb() {
    }

    public static void install(XposedModule module, ClassLoader cl) {
        try {
            Class<?> c = Class.forName(WCDB, false, cl);
            boolean a = hookRawQuery(module, c);
            boolean b = hookExec(module, c, true);
            boolean d = hookExec(module, c, false);
            boolean e = hookInsert(module, c);
            // 打开库的静态工厂：抖音启动时一定会走，比其他入口都早。
            // 不挂这个，热启动时它可能一次 rawQuery 都不经过，我们就永远抓不到连接。
            int f = hookOpenFactory(module, c);
            Logs.add("WCDB 监听：" + ((a || b || d || e || f > 0) ? "已挂接" : "挂接失败")
                    + "（rawQuery=" + a + " execSQL=" + (b || d) + " insert=" + e
                    + " open=" + f + "）");
        } catch (Throwable t) {
            Logs.add("WCDB 监听：类不存在（" + t.getClass().getSimpleName() + "）");
        }
    }

    /**
     * 挂静态工厂（混淆名 LIZIZ 之类）：返回类型是本类、第一个参数是 String。
     * 这是 openDatabase 的位置，返回值就是连接实例。
     */
    private static int hookOpenFactory(XposedModule module, Class<?> c) {
        int n = 0;
        try {
            for (Method m : c.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (m.getReturnType() != c) {
                    continue;
                }
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length < 1 || ps[0] != String.class) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object r = chain.proceed();
                    try {
                        grab(r);
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
                n++;
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    private static boolean hookRawQuery(XposedModule module, Class<?> c) {
        try {
            Method m = c.getDeclaredMethod("rawQuery", String.class, Object[].class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object r = chain.proceed();
                try {
                    grab(chain.getThisObject());
                } catch (Throwable ignored) {
                }
                return r;
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean hookExec(XposedModule module, Class<?> c, boolean withArgs) {
        try {
            Method m = withArgs
                    ? c.getDeclaredMethod("execSQL", String.class, Object[].class)
                    : c.getDeclaredMethod("execSQL", String.class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object r = chain.proceed();
                try {
                    grab(chain.getThisObject());
                    Object sql = chain.getArg(0);
                    if (sql instanceof String) {
                        spyWrite((String) sql, withArgs ? chain.getArg(1) : null);
                    }
                } catch (Throwable ignored) {
                }
                return r;
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 监听宿主自己对「会话设置 / 会话列表」的写入。
     *
     * <p>目的是**抄抖音的答案**：用户手动「置顶聊天」时，抖音会写哪张表、哪些列、
     * 什么值，全部打出来。照着写比自己猜 stick_top / flags / sort_order 可靠得多。
     */
    private static void spyWrite(String sql, Object bindArg) {
        if (sql == null || SPY.get() > 40) {
            return;
        }
        String low = sql.toLowerCase(Locale.ROOT);
        boolean hit = low.contains("conversation_setting")
                || (low.contains("conversation_list") && (low.contains("update")
                        || low.contains("insert") || low.contains("replace")));
        if (!hit) {
            return;
        }
        SPY.incrementAndGet();
        StringBuilder args = new StringBuilder();
        if (bindArg instanceof Object[]) {
            for (Object o : (Object[]) bindArg) {
                if (args.length() > 200) {
                    break;
                }
                args.append(o).append('|');
            }
        }
        Logs.add("WCDB写库： " + (sql.length() > 400 ? sql.substring(0, 400) + "…" : sql)
                + (args.length() == 0 ? "" : "  args=" + args));
    }

    private static final java.util.concurrent.atomic.AtomicInteger SPY =
            new java.util.concurrent.atomic.AtomicInteger();

    private static boolean hookInsert(XposedModule module, Class<?> c) {
        try {
            Method m = c.getDeclaredMethod("insertWithOnConflict", String.class, String.class,
                    android.content.ContentValues.class, int.class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object r = chain.proceed();
                try {
                    grab(chain.getThisObject());
                    Object table = chain.getArg(0);
                    if (table instanceof String && SPY.get() <= 40
                            && ((String) table).toLowerCase(Locale.ROOT).contains("conversation")) {
                        Object v = chain.getArg(2);
                        if (v instanceof android.content.ContentValues) {
                            SPY.incrementAndGet();
                            Logs.add("WCDB写库[insert] " + table + " = " + v);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return r;
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 只认会话主库 encrypted_<uid>_im.db；fts / biz / customer_box 一律排除 */
    private static void grab(Object o) {
        if (o == null || o == sDb) {
            return;     // 热路径：一次引用比较就返回
        }
        try {
            Method gp = sGetPath;
            if (gp == null) {
                gp = o.getClass().getMethod("getPath");
                gp.setAccessible(true);
                sGetPath = gp;
            }
            Object p = gp.invoke(o);
            if (!(p instanceof String)) {
                return;
            }
            String path = (String) p;
            String low = path.toLowerCase(Locale.ROOT);
            if (!low.contains("_im.db") || low.contains("fts")
                    || low.contains("biz") || low.contains("customer")) {
                return;
            }
            sDb = o;
            sPath = path;
            sCapturedAt = System.currentTimeMillis();
            Logs.add("WCDB：已抓到会话库 " + shortPath(path));
        } catch (Throwable ignored) {
        }
    }

    public static boolean hasDb() {
        return sDb != null;
    }

    /**
     * 静默读「每个会话最后一条消息的时间」，给群巡逻判断有没有新消息。
     *
     * <p>为什么不看界面角标：抖音消息页的行描述时好时坏 —— 真机实测
     * 「阿轩的搞机群,未读15条消息,…」带了未读，紧挨着的
     * 「炒股赔100个以上的」那一行却完全没有「未读」字样（红点是自绘的，
     * 没并进内容描述）。按文本判断会漏掉一半群，用户看到的就是
     * 「群里有消息但大肥鱼不进群」。
     *
     * <p>库里 {@code conversation_list.updated_time} 是消息落地时间，
     * 新消息一定会把它推大，和界面怎么画无关。
     *
     * @return 会话ID → 最后消息时间（毫秒）；库没就绪时返回空
     */
    public static java.util.Map<String, Long> lastMessageTimes() {
        java.util.Map<String, Long> out = new java.util.LinkedHashMap<>();
        Object db = sDb;
        if (db == null) {
            return out;
        }
        // 巡逻每 5 秒问一次「有没有新消息」，顺手把消息表探一遍（只跑一次）。
        // 面板是独立窗口，uiautomator 和识别入口都够不着，这里是最稳的触发点。
        // 探明之后就别再花这一次开销了：查 schema + 样本行是几百毫秒，
        // 而这里是主线程（巡逻的 Handler），会话页上会明显卡一下。
        if (sMsgProbeWanted) {
            probeMessageTables(db);
        }
        final String table = "conversation_list";
        java.util.Map<String, String> cols = columns(db, table);
        if (cols.isEmpty()) {
            return out;
        }
        String cId = pick(cols, "conversation_id", "id");
        String cTime = pick(cols, "updated_time", "update_time", "sort_time", "time");
        if (cId == null || cTime == null) {
            return out;
        }
        Cursor c = null;
        try {
            c = rawQuery(db, "select " + cId + "," + cTime + " from " + table);
            while (c != null && c.moveToNext()) {
                String id = c.getString(0);
                long t = c.getLong(1);
                if (id != null && !id.isEmpty() && t > 0L) {
                    out.put(id, t);
                }
            }
        } catch (Throwable ignored) {
            // 静默：巡逻每几秒问一次，查不到就当这轮没有新消息，不刷日志
        } finally {
            close(c);
        }
        return out;
    }

    /**
     * 等连接就绪。
     *
     * <p>刚启动时 IM 层还没查库，抓不到实例 —— 以前就在这里直接返回 0 条，
     * 用户看到的就是「点了识别但什么都没变」。识别本来就在后台线程跑，
     * 等一两秒完全不影响手感，却能把「刚开机就点识别」这条最常见的路径救回来。
     */
    public static boolean awaitDb(long timeoutMs) {
        long end = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (sDb == null && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(120L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return sDb != null;
    }

    public static String dbPath() {
        return sPath;
    }

    // ---------------- 查询 ----------------

    /**
     * 读全部会话：名字在 {@code conversation_core}，类型 / 人数 / 群号在 {@code conversation_list}。
     * 两张表按 conversation_id 合并（在 Java 里合，不走 SQL JOIN，免得版本差异导致整条失败）。
     *
     * @return 每行 {会话ID, 名字, 类型, 人数, 更新时间, 群号 short_id, 置顶}
     */
    public static List<String[]> conversations() {
        List<String[]> out = new ArrayList<>();
        Object db = sDb;
        if (db == null) {
            Logs.add("WCDB：还没抓到会话库连接");
            return out;
        }

        // 1) 名字表
        Map<String, String> names = new LinkedHashMap<>();
        probeOnce(db);
        probeMessageTables(db);
        Cursor c1 = null;
        try {
            c1 = rawQuery(db, "select conversation_id,name from conversation_core");
            while (c1 != null && c1.moveToNext()) {
                String id = c1.getString(0);
                if (id != null && !id.isEmpty()) {
                    names.put(id, c1.getString(1) == null ? "" : c1.getString(1));
                }
            }
            Logs.add("WCDB：名字表 conversation_core " + names.size() + " 条");
        } catch (Throwable t) {
            Logs.add("WCDB：读名字表失败 " + rootCause(t));
        } finally {
            close(c1);
        }

        // 1.5) **群号**：真群在 conversation_core.ext 里带 `a:s_group_number`。
        // 这是唯一能一次读全、又和群资料页对得上的来源（真机核对：
        // 阿轩的搞机群 s_group_number=233715487789，与群聊设置页一致）。
        // 没有这个键的会话，压根不是群 —— 直接不列。
        Map<String, String> groupNos = new LinkedHashMap<>();
        Cursor ce = null;
        try {
            ce = rawQuery(db, "select conversation_id,ext from conversation_core "
                    + "where ext is not null and length(ext)>2");
            while (ce != null && ce.moveToNext()) {
                String id = ce.getString(0);
                String no = groupNoFromExt(ce.getString(1));
                if (id != null && !id.isEmpty() && !no.isEmpty()) {
                    groupNos.put(id, no);
                }
            }
            Logs.add("WCDB：带群号(s_group_number)的会话 " + groupNos.size() + " 个");
        } catch (Throwable t) {
            Logs.add("WCDB：读群号失败 " + rootCause(t));
        } finally {
            close(ce);
        }

        // 2) 列表表：type / member_count / short_id 都在这
        String table = "conversation_list";
        Map<String, String> cols = columns(db, table);
        if (cols.isEmpty()) {
            Logs.add("WCDB：没有 conversation_list，退回 conversation_core");
            table = "conversation_core";
            cols = columns(db, table);
        }
        sTable = table;
        sCols = cols;
        String cId = pick(cols, "conversation_id", "id");
        String cType = pick(cols, "type", "conversation_type", "chat_type");
        String cCount = pick(cols, "member_count", "participant_count", "count");
        String cTime = pick(cols, "updated_time", "update_time", "sort_time", "time");
        String cShort = pick(cols, "short_id", "conversation_short_id", "group_no");
        String cPin = pick(cols, "pinned", "is_pinned", "pin", "is_top", "top");
        if (cId == null) {
            Logs.add("WCDB：表 " + table + " 没有会话 ID 列，列 = " + cols.keySet());
            return out;
        }
        Logs.add("WCDB：表 " + table + " 共 " + cols.size() + " 列，用 "
                + cId + "/" + (cType == null ? "-" : cType)
                + "/" + (cCount == null ? "-" : cCount)
                + "/" + (cShort == null ? "-" : cShort)
                + "/" + (cPin == null ? "-" : cPin));

        StringBuilder sql = new StringBuilder("select ").append(cId)
                .append(',').append(cType == null ? "0" : cType)
                .append(',').append(cCount == null ? "0" : cCount)
                .append(',').append(cTime == null ? "0" : cTime)
                .append(',').append(cShort == null ? "''" : cShort)
                .append(',').append(cPin == null ? "0" : cPin)
                .append(" from ").append(table);
        // 已删除的会话不要（不同版本列名不一样，有才加）
        String cDel = pick(cols, "deleted", "is_deleted");
        if (cDel != null) {
            sql.append(" where ").append(cDel).append("=0");
        }
        // 和消息页一致：最近说话的排前面
        if (cTime != null) {
            sql.append(" order by ").append(cTime).append(" desc");
        }

        Map<Integer, Integer> typeCount = new LinkedHashMap<>();
        Cursor c2 = null;
        try {
            c2 = rawQuery(db, sql.toString());
            while (c2 != null && c2.moveToNext()) {
                String id = c2.getString(0);
                if (id == null || id.isEmpty()) {
                    continue;
                }
                int type = c2.getInt(1);
                int members = c2.getInt(2);
                typeCount.put(type, typeCount.containsKey(type) ? typeCount.get(type) + 1 : 1);
                out.add(new String[]{
                        id,
                        names.containsKey(id) ? names.get(id) : "",
                        String.valueOf(type),
                        String.valueOf(members),
                        String.valueOf(c2.getLong(3)),
                        groupNos.containsKey(id) ? groupNos.get(id) : "",
                        String.valueOf(c2.getInt(5))
                });
            }
            Logs.add("WCDB：" + table + " 读到 " + out.size() + " 个会话（名字表 " + names.size()
                    + " 个），type 分布 = " + typeCount);
            // 被 deleted 过滤掉多少：用来判断「上次有这次没有」是不是退群/被踢
            if (cDel != null) {
                Cursor ct = null;
                try {
                    ct = rawQuery(db, "select count(*) from " + table);
                    if (ct != null && ct.moveToFirst()) {
                        int all = ct.getInt(0);
                        if (all != out.size()) {
                            Logs.add("WCDB：" + table + " 共 " + all + " 行，其中 "
                                    + (all - out.size()) + " 行标记为已删除（已过滤）");
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    close(ct);
                }
            }
        } catch (Throwable t) {
            Logs.add("WCDB：查 " + table + " 失败 " + rootCause(t) + " | SQL=" + sql);
        } finally {
            close(c2);
        }
        return out;
    }

    /**
     * 置顶 / 取消置顶。
     *
     * <h3>为什么是 sort_order（真机抓包定案）</h3>
     * 手动「置顶聊天」时抖音自己写的是这两条：
     * <pre>
     *   update conversation_list set updated_time=? where conversation_id=?
     *   update conversation_list set sort_order=?   where conversation_id=?
     *       args=501796569161430|7693765044403782193
     * </pre>
     * 也就是把 {@code sort_order} 顶到一个远大于时间戳的量级（5.0e14 级别），
     * 消息页按它倒序排，就跑到置顶区了。之前写的
     * {@code conversation_setting.stick_top} 抖音根本不看 —— 所以「读回=1 但列表不动」。
     *
     * <p>取消置顶就是把它还原成 {@code updated_time}，自然掉回时间序。
     */
    public static boolean setPinned(String conversationId, boolean pinned) {
        Object db = sDb;
        if (db == null) {
            Logs.add("WCDB：置顶跳过 —— 还没抓到会话库连接");
            return false;
        }
        if (conversationId == null || conversationId.isEmpty()) {
            Logs.add("WCDB：置顶跳过 —— 这条没有会话ID");
            return false;
        }
        try {
            long updated = queryLong(db, "select updated_time from conversation_list"
                    + " where conversation_id=?", conversationId);
            if (pinned) {
                // 比现有所有置顶再大 1，保证刚点的那条排在最上面
                long max = queryLong(db, "select ifnull(max(sort_order),0) from conversation_list");
                long base = Math.max(max, 501796569100000L) + 1L;
                execSql(db, "update conversation_list set sort_order=? where conversation_id=?",
                        base, conversationId);
                Logs.add("WCDB：置顶 " + conversationId + " sort_order=" + base);
            } else {
                long back = updated > 0 ? updated : System.currentTimeMillis();
                execSql(db, "update conversation_list set sort_order=? where conversation_id=?",
                        back, conversationId);
                Logs.add("WCDB：取消置顶 " + conversationId + " sort_order=" + back);
            }
            return true;
        } catch (Throwable t) {
            Logs.add("WCDB：写置顶失败 " + rootCause(t));
            return false;
        }
    }

    private static long queryLong(Object db, String sql) throws Exception {
        return queryLong(db, sql, null);
    }

    private static long queryLong(Object db, String sql, String arg) throws Exception {
        Cursor c = null;
        try {
            Method q = db.getClass().getMethod("rawQuery", String.class, Object[].class);
            q.setAccessible(true);
            Object r = q.invoke(db, sql, arg == null ? new Object[0] : new Object[]{arg});
            if (!(r instanceof Cursor)) {
                return 0L;
            }
            c = (Cursor) r;
            return c.moveToFirst() ? c.getLong(0) : 0L;
        } finally {
            close(c);
        }
    }

    private static void execSql(Object db, String sql, long v1, String v2) throws Exception {
        Method m = db.getClass().getMethod("execSQL", String.class, Object[].class);
        m.setAccessible(true);
        m.invoke(db, sql, new Object[]{v1, v2});
    }

    /** 当前读到的表名（排查用） */
    public static String table() {
        return sTable;
    }

    // ---------------- 内部 ----------------

    /**
     * 一次性探针：把 conversation_kv / conversation_setting 的列名打进日志。
     * 群号已经走 {@link #groupNoFromExt(String)} 正式解析了，不再靠这里 dump。
     */
    /**
     * 读某个会话最近的几条消息（时间正序返回）。
     *
     * <p>为什么必须从库里读：抖音 41.5 的聊天页是 Flare 虚拟节点，
     * 界面上拿不到气泡文字（{@code uiautomator dump} 也只有 tab 描述），
     * 所以「群里刚说了什么」只能问数据库。
     *
     * <p>表结构（真机探明）：{@code msg(conversation_id, sender, content, created_time, …)}，
     * {@code content} 是 JSON，正文在 {@code "text"} 里。
     *
     * @return 每行 {sender, 正文, 时间戳}；读不到返回空
     */
    public static List<String[]> recentMessages(String convId, int limit) {
        List<String[]> out = new ArrayList<>();
        Object db = sDb;
        if (db == null || convId == null || convId.isEmpty()) {
            return out;
        }
        int n = Math.max(1, Math.min(20, limit));
        Cursor c = null;
        try {
            c = rawQuery(db, "select sender,content,created_time from msg"
                    + " where conversation_id='" + convId.replace("'", "''") + "'"
                    + " order by created_time desc limit " + n);
            while (c != null && c.moveToNext()) {
                String text = textOfContent(c.getString(1));
                if (text == null || text.isEmpty()) {
                    continue;
                }
                out.add(new String[]{c.getString(0), text, String.valueOf(c.getLong(2))});
            }
        } catch (Throwable t) {
            Logs.add("WCDB：读 msg 失败 " + rootCause(t));
        } finally {
            close(c);
        }
        java.util.Collections.reverse(out);     // 改回时间正序，最后一条在末尾
        return out;
    }

    /**
     * 从 {@code msg.content} 里抠出正文。
     *
     * <p>大部分是 {@code {"type":0,…,"text":"在吗"}}，也有纯文本。
     * 这里不引 JSON 库（在 hook 热路径上，开销越小越好），手写一个只认
     * {@code "text":"…"} 的提取器，带转义处理。
     */
    static String textOfContent(String raw) {
        if (raw == null) {
            return "";
        }
        String t = raw.trim();
        if (t.isEmpty()) {
            return "";
        }
        if (!t.startsWith("{")) {
            return t;                       // 纯文本消息
        }
        int at = t.indexOf("\"text\":");
        if (at < 0) {
            return "";
        }
        int q = t.indexOf('"', at + 7);
        if (q < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = q + 1; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch == '\\' && i + 1 < t.length()) {
                char nx = t.charAt(i + 1);
                if (nx == 'n') {
                    sb.append('\n');
                } else if (nx == '"') {
                    sb.append('"');
                } else if (nx == '\\') {
                    sb.append('\\');
                } else {
                    sb.append(nx);
                }
                i++;
            } else if (ch == '"') {
                break;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString().trim();
    }

    /** 消息表探针只跑一次，避免每次识别都刷屏 */
    private static volatile boolean sMsgProbed;
    /** 还要不要跑探针。表结构已经探明（msg 表），默认关掉，省掉主线程那一次查库。 */
    private static final boolean sMsgProbeWanted = false;

    /**
     * 探针：列出库里所有「像消息表」的表，并对带正文列的表打印列名和前两条样本。
     *
     * <p>为什么要它：抖音 41.5 的聊天页是 Flare 虚拟节点，界面上读不到气泡文字
     * （{@code uiautomator dump} 也只拿到「消息，未读消息数376」这类 tab 描述）。
     * 想让大肥鱼知道「群里刚说了什么」，唯一稳定的来源就是数据库里的消息表。
     */
    static void probeMessageTables(Object db) {
        if (sMsgProbed || db == null) {
            return;
        }
        sMsgProbed = true;
        List<String> names = new ArrayList<>();
        Cursor c = null;
        try {
            c = rawQuery(db, "select name from sqlite_master where type='table'"
                    + " and (name like '%msg%' or name like '%message%')");
            while (c != null && c.moveToNext()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) {
                    names.add(n);
                }
            }
        } catch (Throwable t) {
            Logs.add("消息表探针：查表名失败 " + rootCause(t));
            return;
        } finally {
            close(c);
        }
        Logs.add("消息表探针：共 " + names.size() + " 个 = " + names);
        for (String t : names) {
            Map<String, String> cols = columns(db, t);
            String body = pick(cols, "content", "body", "text", "msg_content");
            String conv = pick(cols, "conversation_id", "conv_id", "cid", "session_id");
            String sender = pick(cols, "sender", "from_uid", "uid", "sender_name", "nick_name");
            String time = pick(cols, "created_time", "create_time", "timestamp",
                    "msg_time", "sort_time", "updated_time");
            Logs.add("消息表探针 [" + t + "] 列=" + cols.size()
                    + " body=" + body + " conv=" + conv
                    + " sender=" + sender + " time=" + time);
            if (body == null || conv == null) {
                continue;
            }
            Cursor s = null;
            try {
                s = rawQuery(db, "select " + conv + ","
                        + (sender == null ? "''" : sender) + ","
                        + (time == null ? "0" : time) + ","
                        + body + " from " + t
                        + (time == null ? "" : " order by " + time + " desc")
                        + " limit 2");
                int n = 0;
                while (s != null && s.moveToNext() && n < 2) {
                    n++;
                    String txt = s.getString(3);
                    Logs.add("消息表样本 [" + t + "] conv=" + tail(s.getString(0))
                            + " sender=" + s.getString(1) + " body="
                            + (txt == null ? "null"
                            : (txt.length() > 70 ? txt.substring(0, 70) : txt)));
                }
            } catch (Throwable t2) {
                Logs.add("消息表样本 [" + t + "] 读取失败 " + rootCause(t2));
            } finally {
                close(s);
            }
        }
    }

    // ---------------- 火花（自动续火花用） ----------------

    /**
     * 一个会话当前的火花信息，全部从 {@code conversation_core.ext} 里读出来。
     *
     * <p>抖音把火花状态写在这个会话的扩展字段里（真机抓到的结构）：
     * <pre>
     *   "a:consecutive_level": "normal"        // 火花颜色/等级
     *   "a:consecutive_chat_data": "{...}"     // 字符串里再套一层 JSON
     *     expire_time    火花彻底熄灭的时间（秒）
     *     flame_infos[]  按天排好的时间片：{days,start,end,level,state}
     *       state=1 当天已互动（level=normal|normal）
     *       state=2 当天还没互动（level=gray|normal，到点不互动就变灰）
     *       state=3 已断、处于待重燃期（level=to_recover|normal）
     * </pre>
     * 续火花只需要判断「今天这个时间片是不是 state=1」：不是就该发一条。
     */
    public static final class Spark {
        public final String cid;
        public final String name;
        public final boolean group;
        /** 当前火花天数 */
        public final int days;
        /** 今日时段状态：1 今日已互动 / 2 今日未互动 / 3 待重燃 / 0 无今日时段 */
        public final int todayState;
        /** 火花彻底熄灭的时间（秒） */
        public final long expireAt;
        /** 今日时段起止（秒） */
        public final long todayStart;
        public final long todayEnd;
        /** 火花等级（normal / blue / purple …） */
        public final String level;
        /** 今日时段的原始 level（如 normal|normal、gray|normal） */
        public final String todayLevel;

        Spark(String cid, String name, boolean group, int days, int todayState,
              long expireAt, long todayStart, long todayEnd, String level, String todayLevel) {
            this.cid = cid;
            this.name = name;
            this.group = group;
            this.days = days;
            this.todayState = todayState;
            this.expireAt = expireAt;
            this.todayStart = todayStart;
            this.todayEnd = todayEnd;
            this.level = level;
            this.todayLevel = todayLevel;
        }

        /** 今天已经互动过（不用再发）。 */
        public boolean doneToday() {
            return todayState == 1;
        }

        @Override
        public String toString() {
            return name + (group ? "[群]" : "") + " " + days + "天"
                    + " state=" + todayState + " level=" + todayLevel;
        }
    }

    /**
     * 读出所有带火花记录的会话。
     *
     * <p>只在 ext 里带 {@code consecutive_chat_data} 的会话才查，不扫全表；
     * 数据库连接还没就绪时返回空列表（调用方决定要不要等，见 {@link #awaitDb}）。
     */
    public static List<Spark> sparks() {
        List<Spark> out = new ArrayList<>();
        Object db = sDb;
        if (db == null) {
            return out;
        }
        long nowSec = System.currentTimeMillis() / 1000L;
        Cursor c = null;
        try {
            c = rawQuery(db, "select conversation_id,name,ext from conversation_core"
                    + " where ext is not null and ext like '%consecutive_chat_data%'");
            while (c != null && c.moveToNext()) {
                String id = c.getString(0);
                if (id == null || id.isEmpty()) {
                    continue;
                }
                Spark s = parseSpark(id, c.getString(1), c.getString(2), nowSec);
                if (s != null) {
                    out.add(s);
                }
            }
        } catch (Throwable t) {
            Logs.add("WCDB：读火花会话失败 " + rootCause(t));
        } finally {
            close(c);
        }
        return out;
    }

    private static Spark parseSpark(String cid, String name, String ext, long nowSec) {
        if (ext == null || ext.length() < 16) {
            return null;
        }
        try {
            org.json.JSONObject o = new org.json.JSONObject(ext);
            Object cdRaw = o.opt("a:consecutive_chat_data");
            org.json.JSONObject cd = null;
            if (cdRaw instanceof org.json.JSONObject) {
                cd = (org.json.JSONObject) cdRaw;
            } else if (cdRaw instanceof String && ((String) cdRaw).startsWith("{")) {
                cd = new org.json.JSONObject((String) cdRaw);
            }
            if (cd == null) {
                return null;
            }
            long expire = cd.optLong("expire_time", 0L);
            org.json.JSONArray infos = cd.optJSONArray("flame_infos");
            if (infos == null || infos.length() == 0) {
                return null;
            }
            int days = 0;
            int todayState = 0;
            long todayStart = 0L;
            long todayEnd = 0L;
            String todayLevel = "";
            boolean found = false;
            for (int i = 0; i < infos.length(); i++) {
                org.json.JSONObject fi = infos.optJSONObject(i);
                if (fi == null) {
                    continue;
                }
                int d = fi.optInt("days", 0);
                if (d > days) {
                    days = d;
                }
                long start = fi.optLong("start", 0L);
                long end = fi.optLong("end", 0L);
                if (start <= nowSec && nowSec < end) {
                    todayStart = start;
                    todayEnd = end;
                    todayState = fi.optInt("state", 0);
                    todayLevel = fi.optString("level", "");
                    found = true;
                }
            }
            if (!found) {
                // 今天的时间片还没下发（或已过期）：还在有效期内就当作「今天还没互动」，
                // 过期了保留 0，由调用方按 expireAt 过滤。
                if (expire <= nowSec) {
                    return null;
                }
                todayState = 2;
            }
            String level = o.optString("a:consecutive_level", "");
            boolean group = isGroupExt(o);
            String display = name == null ? "" : name.trim();
            if (display.isEmpty()) {
                display = "会话" + (cid.length() > 4 ? cid.substring(cid.length() - 4) : cid);
            }
            return new Spark(cid, display, group, days, todayState,
                    expire, todayStart, todayEnd, level, todayLevel);
        } catch (Throwable ignored) {
            // ext 结构变了的会话直接跳过，不影响其它会话
            return null;
        }
    }

    /** 群聊判断：群会话的 ext 里带 a:s_group_* / a:group_* 这些群配置键。 */
    private static boolean isGroupExt(org.json.JSONObject o) {
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k != null && (k.startsWith("a:s_group") || k.startsWith("a:group_"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 只读诊断：扫一遍全部会话的 ext，看看「火花相关字段」都叫什么名字、
     * 有多少会话带；用于确认私聊火花和群火花是不是存在同一个字段里。
     */
    public static String sparkKeySummary() {
        Object db = sDb;
        if (db == null) {
            return "库未就绪";
        }
        int total = 0;
        int withConsecutive = 0;
        int privateWithConsecutive = 0;
        Map<String, Integer> keyHits = new LinkedHashMap<>();
        Cursor c = null;
        try {
            c = rawQuery(db, "select ext from conversation_core where ext is not null");
            while (c != null && c.moveToNext()) {
                String ext = c.getString(0);
                if (ext == null || ext.length() < 8) {
                    continue;
                }
                total++;
                try {
                    org.json.JSONObject o = new org.json.JSONObject(ext);
                    java.util.Iterator<String> it = o.keys();
                    boolean cons = false;
                    while (it.hasNext()) {
                        String k = it.next();
                        if (k == null) {
                            continue;
                        }
                        String lk = k.toLowerCase(Locale.ROOT);
                        if (lk.contains("consec") || lk.contains("spark")
                                || lk.contains("flame") || lk.contains("fire")
                                || lk.contains("streak")) {
                            keyHits.put(k, keyHits.containsKey(k) ? keyHits.get(k) + 1 : 1);
                        }
                        if (k.contains("consecutive_chat_data")) {
                            cons = true;
                        }
                    }
                    if (cons) {
                        withConsecutive++;
                        if (!isGroupExt(o)) {
                            privateWithConsecutive++;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            return "扫描失败 " + rootCause(t);
        } finally {
            close(c);
        }
        return "总会话 " + total + "，带 consecutive_chat_data " + withConsecutive
                + "（其中私聊 " + privateWithConsecutive + "），相关键=" + keyHits;
    }

    private static void probeOnce(Object db) {
        // 1) conversation_kv：每个会话的自定义键值
        Map<String, String> kvCols = columns(db, "conversation_kv");
        if (!kvCols.isEmpty()) {
            Logs.add("WCDB探针 conversation_kv 列 = " + kvCols.keySet());
        }

        // 2) 设置表列名（置顶 stick_top 就在这张表）
        Map<String, String> setCols = columns(db, "conversation_setting");
        if (!setCols.isEmpty()) {
            Logs.add("WCDB探针 conversation_setting 列 = " + setCols.keySet());
        }
    }

    /**
     * 从 {@code conversation_core.ext} 里取群号。
     *
     * <p>真机实测的键是 {@code a:s_group_number}（值形如 286931196871）。
     * 前缀 {@code a:} 是抖音自己的命名空间，版本间可能变，所以按「键名含
     * group_number / groupno」匹配，不写死。
     *
     * @return 6~15 位纯数字才算；取不到返回空串
     */
    public static String groupNoFromExt(String ext) {
        if (ext == null || ext.length() < 8) {
            return "";
        }
        try {
            org.json.JSONObject o = new org.json.JSONObject(ext);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String lk = k.toLowerCase(Locale.ROOT);
                if (!lk.contains("group_number") && !lk.contains("groupno")
                        && !lk.contains("group_no")) {
                    continue;
                }
                String v = o.optString(k, "").trim();
                if (v.matches("\\d{6,15}")) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String tail(String s) {
        if (s == null) {
            return "-";
        }
        return s.length() <= 8 ? s : s.substring(s.length() - 8);
    }

    private static String pickTable(Object db) {
        for (String t : TABLES) {
            Cursor c = null;
            try {
                c = rawQuery(db, "select count(*) from " + t + " limit 1");
                if (c != null && c.moveToFirst()) {
                    return t;
                }
            } catch (Throwable ignored) {
            } finally {
                close(c);
            }
        }
        return null;
    }

    /** 把其它会话表的列名也打出来，方便一次定位「哪个表有 type/人数/置顶」 */
    private static void dumpOtherSchemas(Object db, String chosen) {
        for (String t : TABLES) {
            if (t.equals(chosen)) {
                continue;
            }
            Cursor c = null;
            try {
                c = rawQuery(db, "select count(*) from " + t + " limit 1");
                if (c == null || !c.moveToFirst()) {
                    continue;
                }
            } catch (Throwable ignored) {
                close(c);
                continue;
            } finally {
                close(c);
            }
            Map<String, String> cols = columns(db, t);
            if (!cols.isEmpty()) {
                Logs.add("WCDB：表 " + t + " 共 " + cols.size() + " 列 = " + cols.keySet());
            }
        }
    }

    private static Map<String, String> columns(Object db, String table) {
        Map<String, String> map = new LinkedHashMap<>();
        Cursor c = null;
        try {
            c = rawQuery(db, "PRAGMA table_info(" + table + ")");
            if (c == null) {
                return map;
            }
            int nameIdx = -1;
            int typeIdx = -1;
            for (int i = 0; i < c.getColumnCount(); i++) {
                String n = c.getColumnName(i);
                if ("name".equalsIgnoreCase(n)) {
                    nameIdx = i;
                } else if ("type".equalsIgnoreCase(n)) {
                    typeIdx = i;
                }
            }
            while (c.moveToNext() && nameIdx >= 0) {
                String n = c.getString(nameIdx);
                if (n != null) {
                    map.put(n, typeIdx >= 0 ? c.getString(typeIdx) : "");
                }
            }
        } catch (Throwable t) {
            Logs.add("WCDB：读表结构失败 " + rootCause(t));
        } finally {
            close(c);
        }
        return map;
    }

    private static String pick(Map<String, String> cols, String... names) {
        for (String want : names) {
            for (String have : cols.keySet()) {
                if (have.equalsIgnoreCase(want)) {
                    return have;
                }
            }
        }
        // 退一步：包含匹配（id / name 这类不能模糊，容易撞上 message_id）
        for (String want : names) {
            if (want.length() < 5) {
                continue;
            }
            for (String have : cols.keySet()) {
                if (have.toLowerCase(Locale.ROOT).contains(want.toLowerCase(Locale.ROOT))) {
                    return have;
                }
            }
        }
        return null;
    }

    private static Cursor rawQuery(Object db, String sql) throws Exception {
        Method q = db.getClass().getMethod("rawQuery", String.class, Object[].class);
        q.setAccessible(true);
        Object r = q.invoke(db, sql, new Object[0]);
        return r instanceof Cursor ? (Cursor) r : null;
    }

    private static void close(Cursor c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String rootCause(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        return c.getClass().getSimpleName() + ": " + c.getMessage();
    }

    private static String shortPath(String p) {
        if (p == null) {
            return "?";
        }
        int i = p.lastIndexOf('/');
        return i > 0 ? p.substring(i + 1) : p;
    }
}
