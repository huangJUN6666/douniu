package com.doudi.module.hook;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * IM 消息数据库监听 —— 换掉「等气泡画出来」那条识别路。
 *
 * <p>为什么必须要这一层：
 * <ul>
 *   <li>{@code Message#getMsgType} 是列表绑定的热路径，人不在聊天页就没人问类型；</li>
 *   <li>{@code Message#setContent} 那条后台通道在抖音 41.5 上实测不触发
 *       （日志里 20:57 之后一条「会话识别」都没有，而群里明明在刷消息）；</li>
 *   <li>结果就是「开了群，AI 一条都不回」，而且日志里连"收到了但被丢了"都没有。</li>
 * </ul>
 *
 * <p>消息最终一定要落库（IM 的可靠投递就是这样），落库时是**明文 ContentValues**
 * （文件加密在更底层做，Java 层拿到的还是明文）。所以挂在
 * {@code SQLiteDatabase#insert/insertWithOnConflict} 上，只要表名像消息表，
 * 就能稳定拿到 conversation_id + 正文 + 发送者 + 时间 —— 不依赖任何界面。
 *
 * <p>这一版先做「看得见」：把表名和字段打出来（限流），确认字段名之后再决定
 * 怎么接回复链路。瞎接会导致乱回，宁可多一轮。
 */
public final class ImDbWatcher {

    private static final String TAG = "DouDi/Db";

    /** 只看这几张表：抖音 IM 的消息表名各版本不同，用名字含 message/msg 兜住。 */
    private static boolean interestingTable(String table) {
        if (table == null || table.isEmpty()) {
            return false;
        }
        String t = table.toLowerCase();
        if (t.contains("fts") || t.contains("log") || t.contains("stat")) {
            return false;
        }
        return t.contains("message") || t.contains("msg") || t.contains("conversation");
    }

    private static final AtomicInteger DUMP = new AtomicInteger();

    /** 已经打过的「表名+字段组合」，避免同一张表刷屏。 */
    private static final java.util.Set<String> SEEN =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    public static void install(XposedModule module) {
        boolean ok = hookInsert(module) | hookInsertWithOnConflict(module);
        ok |= hookExecSql(module, true);
        ok |= hookExecSql(module, false);
        Logs.add("消息库监听：" + (ok ? "已挂接（insert / insertWithOnConflict / execSQL）"
                : "挂接失败，识别仍走界面这条路"));
        android.util.Log.i(TAG, "install ok=" + ok);
    }

    /**
     * execSQL 这条一定要挂：抖音的 IM 层多数走「拼 SQL 再 execSQL」，
     * insert()/insertWithOnConflict() 常常一条都不经过 ——
     * 只挂 insert 会得到「监听装上了，却一条消息都看不到」。
     */
    private static boolean hookExecSql(XposedModule module, boolean withArgs) {
        try {
            Method m = withArgs
                    ? SQLiteDatabase.class.getDeclaredMethod("execSQL", String.class, Object[].class)
                    : SQLiteDatabase.class.getDeclaredMethod("execSQL", String.class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object sqlArg = chain.getArg(0);
                    if (sqlArg instanceof String) {
                        inspectSql((String) sqlArg,
                                withArgs ? chain.getArg(1) : null);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void inspectSql(String sql, Object bindArg) {
        if (sql == null || sql.length() < 12) {
            return;
        }
        String low = sql.toLowerCase();
        if (!low.contains("insert") && !low.contains("replace into")) {
            return;
        }
        if (!interestingTable(low)) {
            return;
        }
        // 表名：INSERT INTO xxx ( ... )
        String table = "?";
        int into = low.indexOf("into");
        if (into > 0) {
            String rest = sql.substring(into + 4).trim();
            int end = 0;
            while (end < rest.length()
                    && !Character.isWhitespace(rest.charAt(end))
                    && rest.charAt(end) != '(') {
                end++;
            }
            if (end > 0) {
                table = rest.substring(0, Math.min(end, 40));
            }
        }
        String key = "sql:" + table;
        if (!SEEN.add(key) || DUMP.get() > 40) {
            return;
        }
        DUMP.incrementAndGet();
        StringBuilder args = new StringBuilder();
        if (bindArg instanceof Object[]) {
            for (Object o : (Object[]) bindArg) {
                String v = String.valueOf(o);
                if (args.length() > 300) {
                    break;
                }
                args.append(v.length() > 40 ? v.substring(0, 40) + "…" : v).append(" | ");
            }
        }
        String body = sql.length() > 300 ? sql.substring(0, 300) + "…" : sql;
        Logs.add("消息库[execSQL] 表=" + table + " args={" + args + "} sql=" + body);
    }

    private static boolean hookInsert(XposedModule module) {
        try {
            Method m = SQLiteDatabase.class.getDeclaredMethod("insert",
                    String.class, String.class, ContentValues.class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    saveDb(chain.getThisObject());
                    inspect("insert", chain.getArg(0), chain.getArg(2));
                } catch (Throwable ignored) {
                }
                return result;
            });
            return true;
        } catch (Throwable t) {
            Logs.add("消息库监听：insert 挂不上（" + t.getClass().getSimpleName() + "）");
            return false;
        }
    }

    private static boolean hookInsertWithOnConflict(XposedModule module) {
        try {
            Method m = SQLiteDatabase.class.getDeclaredMethod("insertWithOnConflict",
                    String.class, String.class, ContentValues.class, int.class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    saveDb(chain.getThisObject());
                    inspect("insertWithOnConflict", chain.getArg(0), chain.getArg(2));
                } catch (Throwable ignored) {
                }
                return result;
            });
            return true;
        } catch (Throwable t) {
            Logs.add("消息库监听：insertWithOnConflict 挂不上（"
                    + t.getClass().getSimpleName() + "）");
            return false;
        }
    }

    /** 宿主正在写的那个 IM 库连接（优先主库 encrypted_<uid>_im.db） */
    private static volatile SQLiteDatabase sImDb;

    private static void saveDb(Object o) {
        if (!(o instanceof SQLiteDatabase)) {
            return;
        }
        SQLiteDatabase d = (SQLiteDatabase) o;
        try {
            String path = d.getPath();
            if (path == null) {
                return;
            }
            String low = path.toLowerCase(java.util.Locale.ROOT);
            // 主库：encrypted_<uid>_im.db。fts / biz / customer_box 都排除。
            if (low.contains("_im.db") && !low.contains("fts")
                    && !low.contains("biz") && !low.contains("customer")) {
                sImDb = d;
            } else if (sImDb == null && low.contains("im")) {
                sImDb = d;      // 兜底：先留着，能查到 im_conversation 就用
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 枚举全部会话：{会话ID, 群名, conversation_type, participant_count, update_time}。
     *
     * <p>这是**唯一权威**的来源：`im_conversation` 是抖音自己维护的会话表，
     * 一行一个会话，群名就是群名，不是 OCR、不是消息摘要。
     * 表结构已在真机确认：
     * <pre>
     *   conversation_id TEXT | name TEXT | conversation_type INTEGER
     *   | participant_count INTEGER | update_time INTEGER
     * </pre>
     *
     * <p>库文件本身是 SQLCipher 加密的（直接打开报 file is not a database），
     * 但宿主给我们的这个连接是解密后的，所以只能借它的实例查。
     */
    public static java.util.List<String[]> conversations() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        SQLiteDatabase d = sImDb;
        if (d == null) {
            // 系统 SQLiteDatabase 这条根本没连上会话库 —— 交给 WCDB（宿主真实的 IM 连接）。
            return ImWcdb.conversations();
        }
        android.database.Cursor c = null;
        try {
            if (!d.isOpen()) {
                return out;
            }
            c = d.rawQuery("select conversation_id,name,conversation_type,"
                    + "participant_count,update_time from im_conversation", null);
            while (c != null && c.moveToNext()) {
                String id = c.getString(0);
                if (id == null || id.isEmpty()) {
                    continue;
                }
                out.add(new String[]{id, c.getString(1) == null ? "" : c.getString(1),
                        String.valueOf(c.getInt(2)), String.valueOf(c.getInt(3)),
                        String.valueOf(c.getLong(4))});
            }
            Logs.add("消息库：im_conversation 读到 " + out.size() + " 个会话（"
                    + shortPath(d) + "）");
        } catch (Throwable t) {
            Logs.add("消息库：查 im_conversation 失败 " + t.getClass().getSimpleName());
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (out.isEmpty()) {
            // 连接在、表读不出来（不是那个库）—— 还是回到 WCDB。
            return ImWcdb.conversations();
        }
        return out;
    }

    /** 有没有可用的 IM 库连接 */
    public static boolean hasDb() {
        return sImDb != null;
    }

    private static String shortPath(SQLiteDatabase d) {
        try {
            String p = d.getPath();
            if (p == null) {
                return "?";
            }
            int i = p.lastIndexOf('/');
            return i > 0 ? p.substring(i + 1) : p;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void inspect(String op, Object tableArg, Object valuesArg) {
        String table = tableArg instanceof String ? (String) tableArg : null;
        if (!interestingTable(table)) {
            return;
        }
        if (!(valuesArg instanceof ContentValues)) {
            return;
        }
        ContentValues values = (ContentValues) valuesArg;
        String conv = firstValue(values, "conversation_id", "conversationId", "conv_id",
                "session_id", "cid");
        String text = firstValue(values, "content", "msg_content", "text", "body");
        String sender = firstValue(values, "sender", "from_uid", "uid", "sender_uid");
        String created = firstValue(values, "created_time", "create_time", "time", "timestamp");

        String sig = table + "|" + (conv == null ? "-" : "conv")
                + (text == null ? "" : "+text") + (sender == null ? "" : "+sender");
        if (!SEEN.add(sig) || DUMP.get() > 40) {
            return;
        }
        DUMP.incrementAndGet();
        StringBuilder keys = new StringBuilder();
        for (Map.Entry<String, Object> e : values.valueSet()) {
            if (keys.length() > 260) {
                break;
            }
            keys.append(e.getKey()).append('=');
            String v = String.valueOf(e.getValue());
            keys.append(v.length() > 42 ? v.substring(0, 42) + "…" : v).append(" | ");
        }
        Logs.add("消息库[" + op + "] 表=" + table
                + " conv=" + conv
                + " text=" + (text == null ? "-" : (text.length() > 60
                ? text.substring(0, 60) + "…" : text))
                + " sender=" + sender
                + " time=" + created
                + " 字段{" + keys + "}");
    }

    private static String firstValue(ContentValues values, String... keys) {
        for (String key : keys) {
            try {
                String v = values.getAsString(key);
                if (v != null && !v.isEmpty()) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private ImDbWatcher() {
    }
}
