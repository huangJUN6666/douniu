package com.doudi.module.hook;

import android.content.Context;
import android.content.SharedPreferences;

import com.doudi.module.Config;
import com.doudi.module.ui.PanelBuilder;
import com.doudi.module.util.Logs;

/**
 * 抖音进程里的配置存储。
 *
 * 位置就在抖音自己的沙盒（Context.MODE_PRIVATE），面板和 hook 共用同一个 SharedPreferences 实例，
 * 写进去立刻能读到，不再走 ContentResolver（跨应用可见性会拦掉，实测抛 Unknown authority）。
 */
public final class HostStore implements PanelBuilder.Store {

    private final SharedPreferences prefs;
    private String lastWrite = "无";

    public HostStore(Context context) {
        SharedPreferences p = Config.prefs();
        if (p == null && context != null) {
            p = context.getSharedPreferences(Config.PREFS, Context.MODE_PRIVATE);
        }
        this.prefs = p;
    }

    @Override
    public boolean getBoolean(String key, boolean def) {
        try {
            return prefs == null ? def : prefs.getBoolean(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    @Override
    public void putBoolean(String key, boolean value) {
        try {
            prefs.edit().putBoolean(key, value).apply();
            PanelBuilder.touchConfig();
            lastWrite = key + "=" + value + (landed() ? " 已落盘" : " 未落盘");
            Logs.add("写入 " + lastWrite);
        } catch (Throwable t) {
            lastWrite = key + " 写入失败 " + t.getClass().getSimpleName();
            Logs.error(lastWrite);
        }
    }

    /** 走文件存储时问它「刚才那次真的写进磁盘了吗」；宿主 prefs 只能按内存回读判断。 */
    private boolean landed() {
        if (prefs instanceof com.doudi.module.util.DurablePrefs) {
            return ((com.doudi.module.util.DurablePrefs) prefs).lastWriteOk();
        }
        return true;
    }

    @Override
    public int getInt(String key, int def) {
        try {
            return prefs == null ? def : prefs.getInt(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    @Override
    public void putInt(String key, int value) {
        try {
            prefs.edit().putInt(key, value).apply();
            PanelBuilder.touchConfig();
            lastWrite = key + "=" + value + (landed() ? " 已落盘" : " 未落盘");
            Logs.add("写入 " + lastWrite);
        } catch (Throwable t) {
            lastWrite = key + " 写入失败 " + t.getClass().getSimpleName();
            Logs.error(lastWrite);
        }
    }

    @Override
    public long getLong(String key, long def) {
        try {
            if (prefs == null) {
                return def;
            }
            try {
                return prefs.getLong(key, def);
            } catch (Throwable wrongType) {
                return prefs.getInt(key, (int) def);
            }
        } catch (Throwable t) {
            return def;
        }
    }

    @Override
    public void putLong(String key, long value) {
        try {
            prefs.edit().putLong(key, value).apply();
            PanelBuilder.touchConfig();
            boolean ok = prefs.getLong(key, Long.MIN_VALUE) == value;
            lastWrite = key + "=" + value + (ok ? " 已生效" : " 未生效");
            Logs.add("写入 " + lastWrite);
        } catch (Throwable t) {
            lastWrite = key + " 写入失败 " + t.getClass().getSimpleName();
            Logs.error(lastWrite);
        }
    }

    @Override
    public String getString(String key, String def) {
        try {
            return prefs == null ? def : prefs.getString(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    @Override
    public void putString(String key, String value) {
        try {
            prefs.edit().putString(key, value).apply();
            PanelBuilder.touchConfig();
            lastWrite = key + " 已写入";
            Logs.add("写入 " + lastWrite);
        } catch (Throwable t) {
            lastWrite = key + " 写入失败 " + t.getClass().getSimpleName();
            Logs.error(lastWrite);
        }
    }

    @Override
    public String diagnose() {
        StringBuilder builder = new StringBuilder();
        if (prefs instanceof com.doudi.module.util.DurablePrefs) {
            com.doudi.module.util.DurablePrefs durable =
                    (com.doudi.module.util.DurablePrefs) prefs;
            builder.append("存储位置: ").append(durable.path()).append('\n');
            builder.append("写入方式: 重读→改键→原子替换（单写者，跨进程不会被旧快照覆盖）\n");
        } else {
            builder.append("存储位置: 抖音沙盒 shared_prefs/").append(Config.PREFS).append(".xml\n");
        }
        builder.append("可写: ").append(prefs != null ? "是" : "否").append('\n');
        builder.append("上次写入: ").append(lastWrite).append("\n\n");
        builder.append("当前值:\n");
        if (prefs == null) {
            builder.append("（不可用）\n");
            return builder.toString();
        }
        builder.append("auto_grab = ").append(prefs.getBoolean(Config.KEY_ENABLED, false)).append('\n');
        builder.append("grab_private = ").append(prefs.getBoolean(Config.KEY_GRAB_PRIVATE, true)).append('\n');
        builder.append("grab_group = ").append(prefs.getBoolean(Config.KEY_GRAB_GROUP, true)).append('\n');
        builder.append("anti_recall = ").append(prefs.getBoolean(Config.KEY_ANTI_RECALL, false)).append('\n');
        builder.append("dice_value = ").append(prefs.getInt(Config.KEY_DICE, 0)).append('\n');
        builder.append("delay_private = ").append(prefs.getInt(Config.KEY_DELAY_MIN_PRIVATE, 200))
                .append('-').append(prefs.getInt(Config.KEY_DELAY_MAX_PRIVATE, 500)).append("ms\n");
        builder.append("delay_group = ").append(prefs.getInt(Config.KEY_DELAY_MIN_GROUP, 300))
                .append('-').append(prefs.getInt(Config.KEY_DELAY_MAX_GROUP, 800)).append("ms\n");
        long fixed = Config.balanceFixed();
        builder.append("balance_fixed = ").append(fixed < 0 ? "无" : (fixed / 100.0)).append('\n');
        builder.append("balance_offset = ").append(Config.balanceOffset() / 100.0).append('\n');
        builder.append("balance_follow = ").append(Config.balanceFollow()).append('\n');
        return builder.toString();
    }
}
