package com.doudi.module.hook;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.doudi.module.util.Logs;

/**
 * IM 库结构探针（2026-12-06，一次性）。
 *
 * <h3>为什么必须探一次</h3>
 * 抖音的 IM 会话表是字节自己那套，表名/列名都被混淆（{@code conversation}、
 * {@code SHORT_ID}、{@code conversation_type} 这些在真机上未必叫这名），
 * 而且库常常是加密的 —— 自己 {@code openDatabase} 打不开。
 *
 * <p>但宿主自己一定是明文读的（它要解密后建 {@link SQLiteDatabase}）。
 * 所以这里不自己开库，而是<b>借宿主的实例</b>：
 * hook {@code rawQuery} 拿到第一个可用的 DB 引用，延迟几秒在后台线程
 * {@code select name from sqlite_master} + {@code PRAGMA table_info}，
 * 把真实表名列名写进日志。拿到结构后再写正式查询。
 *
 * <h3>只读，零副作用</h3>
 * 只调 {@code rawQuery} 和 {@code PRAGMA}，不写库、不改任何表。
 * 每个进程只跑一次，日志上限十条 SQL。
 */
public final class ImSchemaProbe {

    private static volatile boolean installed;
    private static volatile boolean dumped;
    private static volatile SQLiteDatabase db;
    private static int sqlLogged;
    private static final java.util.Set<String> SEEN = new java.util.HashSet<>();

    private ImSchemaProbe() {
    }

    public static void install(io.github.libxposed.api.XposedModule module) {
        if (installed) {
            return;
        }
        installed = true;

        // 1) rawQuery：既记「宿主查过哪些会话 SQL」（真实列名就在里面），
        //    也顺手保存 DB 实例。
        try {
            java.lang.reflect.Method raw = SQLiteDatabase.class.getDeclaredMethod(
                    "rawQuery", String.class, String[].class);
            module.hook(raw).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                try {
                    Object arg0 = chain.getArg(0);
                    String sql0 = arg0 instanceof String
                            ? ((String) arg0).toLowerCase(java.util.Locale.ROOT) : "";
                    noteDb(chain.getThisObject(), sql0.contains("from session")
                            || sql0.contains("from `session`") || sql0.contains("into session"));
                    Object arg = chain.getArg(0);
                    if (arg instanceof String) {
                        String sql = (String) arg;
                        String low = sql.toLowerCase(java.util.Locale.ROOT);
                        if (sqlLogged < 20 && (low.contains("session") || low.contains("conversation")
                                || low.contains("conv"))) {
                            synchronized (SEEN) {
                                if (SEEN.add(sql) && sqlLogged++ < 20) {
                                    Logs.add("IM探针 SQL：" + brief(sql));
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Logs.error("IM探针 rawQuery 挂接失败 " + t.getClass().getSimpleName());
        }

        // 2) query(table,...)：表名更直接，一并记
        try {
            java.lang.reflect.Method q = SQLiteDatabase.class.getDeclaredMethod("query",
                    String.class, String[].class, String.class, String[].class,
                    String.class, String.class, String.class, String.class);
            module.hook(q).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                try {
                    Object table = chain.getArg(0);
                    String t = table instanceof String ? (String) table : "";
                    String low = t.toLowerCase(java.util.Locale.ROOT);
                    boolean isSession = low.equals("session") || low.contains("conversation")
                            || low.contains("conv");
                    noteDb(chain.getThisObject(), low.equals("session") || low.contains("conversation"));
                    if (isSession && sqlLogged < 20) {
                        Object cols = chain.getArg(1);
                        StringBuilder cb = new StringBuilder();
                        if (cols instanceof String[]) {
                            for (String one : (String[]) cols) {
                                cb.append(one).append(',');
                            }
                        }
                        synchronized (SEEN) {
                            if (SEEN.add("table:" + t) && sqlLogged++ < 20) {
                                Logs.add("IM探针 表名：" + t + " 列=" + (cb.length() == 0 ? "null" : cb)
                                        + " where=" + chain.getArg(2));
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {
        }

        // 3) 记录所有被打开的库路径：IM 库叫什么名字，这一条就能看出来
        try {
            java.lang.reflect.Method open = SQLiteDatabase.class.getDeclaredMethod("openDatabase",
                    String.class, SQLiteDatabase.CursorFactory.class, int.class);
            module.hook(open).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    String path = String.valueOf(chain.getArg(0));
                    notePath(path);
                    // IM 主库 = encrypted_<uid>_im.db（SQLCipher 加密，但宿主给我们的
                    // 这个实例已经是解密后的连接，rawQuery 能读到明文表名）。
                    String low = path == null ? "" : path.toLowerCase(java.util.Locale.ROOT);
                    if (low.contains("_im.db") && !low.contains("fts") && !low.contains("biz")
                            && !low.contains("customer")) {
                        noteDb(result, true);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Method open2 = SQLiteDatabase.class.getDeclaredMethod(
                    "openOrCreateDatabase", java.io.File.class, SQLiteDatabase.CursorFactory.class);
            module.hook(open2).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                try {
                    notePath(String.valueOf(chain.getArg(0)));
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {
        }

        // 4) 宿主的库目录清单：一次列全，IM 库藏不住
        new Thread(() -> {
            try {
                Thread.sleep(5000L);
                Class<?> at = Class.forName("android.app.ActivityThread");
                java.lang.reflect.Method cur = at.getDeclaredMethod("currentActivityThread");
                cur.setAccessible(true);
                Object thread = cur.invoke(null);
                if (thread == null) {
                    return;
                }
                java.lang.reflect.Method getApp = at.getDeclaredMethod("getApplication");
                getApp.setAccessible(true);
                Object app = getApp.invoke(thread);
                if (app instanceof android.content.Context) {
                    String[] dbs = ((android.content.Context) app).databaseList();
                    java.util.List<String> list = new java.util.ArrayList<>();
                    if (dbs != null) {
                        java.util.Collections.addAll(list, dbs);
                    }
                    Logs.add("IM探针 库列表(" + list.size() + ")：" + join(list));
                }
            } catch (Throwable t) {
                Logs.add("IM探针 库列表失败 " + t.getClass().getSimpleName());
            }
        }, "doudi-db-list").start();

        Logs.add("IM探针：已挂接，等宿主第一次查库后 dump 结构");
    }

    private static final java.util.Set<String> PATHS = new java.util.HashSet<>();

    /** 记录被打开的库路径，去重、限量，专找 IM 库 */
    private static void notePath(String path) {
        if (path == null || path.isEmpty() || "null".equals(path)) {
            return;
        }
        String low = path.toLowerCase(java.util.Locale.ROOT);
        if (!low.endsWith(".db") && !low.endsWith(".sqlite")) {
            return;
        }
        synchronized (PATHS) {
            if (PATHS.size() >= 40 || !PATHS.add(path)) {
                return;
            }
        }
        String name = path.substring(path.lastIndexOf('/') + 1);
        Logs.add("IM探针 打开库：" + name);
    }

    /** strong=true：这个 DB 里出现过 session 表，一定是 IM 库，优先 dump */
    private static volatile boolean strongDumped;

    private static void noteDb(Object o, boolean strong) {
        if (!(o instanceof SQLiteDatabase)) {
            return;
        }
        SQLiteDatabase d = (SQLiteDatabase) o;
        if (strong) {
            db = d;
            if (strongDumped) {
                return;
            }
            strongDumped = true;
            new Thread(() -> {
                try {
                    Thread.sleep(4000L);
                } catch (InterruptedException ignored) {
                }
                dump(d, true);
            }, "doudi-im-schema").start();
            return;
        }
        if (dumped || strongDumped) {
            return;
        }
        db = d;
        dumped = true;
        new Thread(() -> {
            try {
                Thread.sleep(6000L);
            } catch (InterruptedException ignored) {
            }
            dump(d, false);
        }, "doudi-im-schema").start();
    }

    /** 只读：列出所有表 → 对可疑表列出列 → 写日志 */
    private static void dump(SQLiteDatabase d, boolean strong) {
        try {
            if (d == null || !d.isOpen()) {
                Logs.add("IM探针：DB 已关闭，跳过");
                return;
            }
            Logs.add("IM探针：库路径 = " + safePath(d));
            java.util.List<String> tables = new java.util.ArrayList<>();
            Cursor c = null;
            try {
                c = d.rawQuery("select name from sqlite_master where type='table'", null);
                while (c != null && c.moveToNext()) {
                    String name = c.getString(0);
                    if (name != null && !name.startsWith("sqlite_") && !name.startsWith("android_")) {
                        tables.add(name);
                    }
                }
            } catch (Throwable t) {
                Logs.add("IM探针：读表失败 " + t.getClass().getSimpleName());
            } finally {
                if (c != null) {
                    try {
                        c.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            Logs.add("IM探针：共 " + tables.size() + " 张表 | " + join(tables));
            // 只对有会话嫌疑的表看列结构，避免刷屏
            int dumpedTables = 0;
            for (String table : tables) {
                String low = table.toLowerCase(java.util.Locale.ROOT);
                boolean suspect = strong
                        ? (low.contains("conv") || low.contains("session") || low.contains("msg")
                            || low.contains("group") || low.contains("contact")
                            || low.contains("short") || low.contains("user"))
                        : (low.equals("session") || low.contains("conv")
                            || low.contains("contact") || low.contains("group"));
                if (!suspect || dumpedTables >= (strong ? 14 : 8)) {
                    continue;
                }
                dumpedTables++;
                Logs.add("IM探针：表 " + table + " 列 = " + columns(d, table));
            }
        } catch (Throwable t) {
            Logs.add("IM探针：dump 失败 " + t.getClass().getSimpleName());
        }
    }

    /** PRAGMA table_info("表名")：列名:类型 列表 */
    private static String columns(SQLiteDatabase d, String table) {
        Cursor c = null;
        StringBuilder sb = new StringBuilder();
        try {
            String quoted = "\"" + table.replace("\"", "\"\"") + "\"";
            c = d.rawQuery("PRAGMA table_info(" + quoted + ")", null);
            while (c != null && c.moveToNext()) {
                String name = c.getString(1);
                String type = c.getString(2);
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(name).append(':').append(type);
            }
        } catch (Throwable t) {
            sb.append("读取失败 ").append(t.getClass().getSimpleName());
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return sb.toString();
    }

    private static String safePath(SQLiteDatabase d) {
        try {
            return String.valueOf(d.getPath());
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String join(java.util.List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(s);
        }
        return sb.toString();
    }

    private static String brief(String sql) {
        String s = sql.replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return s.length() <= 220 ? s : s.substring(0, 220) + "…";
    }
}
