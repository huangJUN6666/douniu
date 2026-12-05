package com.doudi.module.util;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 红包 / 转账的金额统计。
 *
 * <p>数据来源只有一处可信：**领取回执**。消息体里的金额是服务端加密的，
 * 本地算不出来，所以只在回执里读到 amount / money 这类字段时才记一笔。
 *
 * <p>落在抖音沙盒的 SharedPreferences（{@code doudi_stats}）：
 * Hook 与面板都跑在抖音进程里，读的是同一份文件，不需要跨进程通道。
 * 从模块 App 打开面板时读不到（不同沙盒），此时显示 0 并提示进抖音看。
 */
public final class MoneyStats {

    private static final String SP = "doudi_stats";

    private static final String K_TOTAL = "total_fen";
    private static final String K_TODAY = "today_fen";
    private static final String K_COUNT = "count";
    private static final String K_DATE = "date";
    private static final String K_LAST = "last";
    private static final String K_KEYS = "keys";

    /** 「12.34 元」「¥12.34」都认 */
    private static final Pattern YUAN = Pattern.compile(
            "(?:[¥￥]\\s*)?([0-9]{1,6}(?:\\.[0-9]{1,2})?)\\s*元");
    /** 回执文本里的 amount=123 / money=456 这类（单位：分） */
    private static final Pattern FEN_FIELD = Pattern.compile(
            "(?:amount|money|cash|total_amount|totalAmount|fen)\\s*[=:]\\s*\"?([0-9]{1,9})");
    /** 名字里带 yuan 的字段，单位是元 */
    private static final Pattern YUAN_FIELD = Pattern.compile(
            "(?:[a-zA-Z_]*[Yy]uan[a-zA-Z_]*|amountText)\\s*[=:]\\s*\"?([0-9]{1,6}(?:\\.[0-9]{1,2})?)");

    private static final Object LOCK = new Object();
    private static volatile SharedPreferences sSp;

    private MoneyStats() {
    }

    public static void init(Context context) {
        if (context == null || sSp != null) {
            return;
        }
        try {
            Context app = context.getApplicationContext();
            if (app == null) {
                app = context;
            }
            sSp = app.getSharedPreferences(SP, Context.MODE_PRIVATE);
        } catch (Throwable ignored) {
        }
    }

    /** 抖音进程里没有现成 Context 时，从 ActivityThread 拿 Application。 */
    private static synchronized SharedPreferences sp() {
        if (sSp != null) {
            return sSp;
        }
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Object thread = threadClass.getMethod("currentActivityThread").invoke(null);
            Object app = thread == null ? null
                    : threadClass.getMethod("getApplication").invoke(thread);
            if (app instanceof Context) {
                init((Context) app);
            }
        } catch (Throwable ignored) {
        }
        return sSp;
    }

    /**
     * 记一笔。
     *
     * @param kind rp=红包 tf=转账
     * @param key  去重键（orderNo / transferId），同一笔只记一次
     * @param fen  金额（分）
     * @param note 备注（标题 / 对方）
     */
    public static boolean add(String kind, String key, long fen, String note) {
        SharedPreferences sp = sp();
        if (sp == null || kind == null) {
            return false;
        }
        if (fen < 0) {
            fen = 0;
        }
        synchronized (LOCK) {
            try {
                String today = today();
                String keys = sp.getString(K_KEYS + "_" + kind, "");
                if (key != null && key.length() > 0) {
                    if (keys.contains("|" + key + "|")) {
                        return false;
                    }
                    keys = "|" + key + "|" + keys;
                    if (keys.length() > 4000) {
                        keys = keys.substring(0, 4000);
                    }
                    sp.edit().putString(K_KEYS + "_" + kind, keys).apply();
                }
                String date = sp.getString(K_DATE + "_" + kind, "");
                long todayFen = today.equals(date) ? sp.getLong(K_TODAY + "_" + kind, 0L) : 0L;
                long total = sp.getLong(K_TOTAL + "_" + kind, 0L) + fen;
                int count = sp.getInt(K_COUNT + "_" + kind, 0) + 1;

                sp.edit()
                        .putString(K_KEYS + "_" + kind, keys)
                        .putLong(K_TOTAL + "_" + kind, total)
                        .putLong(K_TODAY + "_" + kind, todayFen + fen)
                        .putString(K_DATE + "_" + kind, today)
                        .putInt(K_COUNT + "_" + kind, count)
                        .putString(K_LAST + "_" + kind,
                                time() + (note == null || note.isEmpty() ? "" : " " + note)
                                        + (fen > 0 ? " " + yuan(fen) : " 金额未识别"))
                        .apply();
                return true;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    public static long totalFen(String kind) {
        SharedPreferences sp = sp();
        if (sp == null) {
            return 0L;
        }
        try {
            return sp.getLong(K_TOTAL + "_" + kind, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static long todayFen(String kind) {
        SharedPreferences sp = sp();
        if (sp == null) {
            return 0L;
        }
        try {
            if (!today().equals(sp.getString(K_DATE + "_" + kind, ""))) {
                return 0L;
            }
            return sp.getLong(K_TODAY + "_" + kind, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static int count(String kind) {
        SharedPreferences sp = sp();
        if (sp == null) {
            return 0;
        }
        try {
            return sp.getInt(K_COUNT + "_" + kind, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static String lastLine(String kind) {
        SharedPreferences sp = sp();
        if (sp == null) {
            return "";
        }
        try {
            return sp.getString(K_LAST + "_" + kind, "");
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 从回执对象里抓金额（分）。
     *
     * <p>抖音的红包回执是一个 bean，字段名不止一种（amount / money / cash），
     * 单位也不一定——名字里带 yuan 的按元算，其余按分算。
     */
    public static long amountOf(Object value) {
        return amountOf(value, 0);
    }

    private static long amountOf(Object value, int depth) {
        if (value == null || depth > 3) {
            return -1L;
        }
        if (value instanceof Number) {
            return -1L;
        }
        long best = -1L;
        Class<?> type = value.getClass();
        int guard = 0;
        while (type != null && type != Object.class && guard < 40) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (guard++ >= 40 || java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    break;
                }
                String name = field.getName();
                String lower = name.toLowerCase(Locale.US);
                boolean money = lower.contains("amount") || lower.contains("money")
                        || lower.contains("cash") || lower.equals("fen") || lower.equals("fee");
                if (!money) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object v = field.get(value);
                    if (v instanceof Number) {
                        long raw = ((Number) v).longValue();
                        if (raw <= 0) {
                            continue;
                        }
                        // 「yuan」结尾的按元算，其余按分
                        long fen = lower.contains("yuan") ? raw * 100L : raw;
                        if (fen > best) {
                            best = fen;
                        }
                    } else if (v instanceof String) {
                        long parsed = parseFen((String) v);
                        if (parsed > best) {
                            best = parsed;
                        }
                    } else if (v != null && depth < 2) {
                        long nested = amountOf(v, depth + 1);
                        if (nested > best) {
                            best = nested;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            type = type.getSuperclass();
        }
        return best;
    }

    /** 从回执文本里抓金额（分），抓不到返回 -1。 */
    public static long parseFen(String text) {
        if (text == null || text.isEmpty()) {
            return -1L;
        }
        Matcher yuan = YUAN.matcher(text);
        if (yuan.find()) {
            try {
                double v = Double.parseDouble(yuan.group(1));
                if (v > 0 && v <= 1000000d) {
                    return Math.round(v * 100d);
                }
            } catch (Throwable ignored) {
            }
        }
        Matcher yuanField = YUAN_FIELD.matcher(text);
        if (yuanField.find()) {
            try {
                double v = Double.parseDouble(yuanField.group(1));
                if (v > 0 && v <= 1000000d) {
                    return Math.round(v * 100d);
                }
            } catch (Throwable ignored) {
            }
        }
        Matcher fen = FEN_FIELD.matcher(text);
        if (fen.find()) {
            try {
                long v = Long.parseLong(fen.group(1));
                if (v > 0 && v <= 100000000L) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
        }
        return -1L;
    }

    /** 清零（两种都清）。面板上「清零」按钮用。 */
    public static void reset() {
        SharedPreferences sp = sp();
        if (sp == null) {
            return;
        }
        synchronized (LOCK) {
            try {
                sp.edit().clear().apply();
            } catch (Throwable ignored) {
            }
        }
    }

    public static String yuan(long fen) {
        if (fen < 0) {
            fen = 0;
        }
        return String.format(Locale.US, "%.2f 元", fen / 100d);
    }

    private static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    private static String time() {
        return new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
    }
}
