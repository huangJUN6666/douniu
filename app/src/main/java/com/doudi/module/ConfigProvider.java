package com.doudi.module;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * 配置写入通道。
 *
 * 框架给的 remote preferences 是只读的（edit() 会抛 UnsupportedOperationException），
 * 所以抖音进程里的面板要改配置时，通过这个 provider 把写操作交回模块自己的进程。
 *
 * <p>改配置的主通道仍然是这里：面板 {@code call()} → 本 provider 落盘 → 再回读。
 * 如果这个类被裁掉，面板所有开关都会变成点了不生效。
 */
public final class ConfigProvider extends ContentProvider {

    public static final String AUTHORITY = "com.doudi.module.config";
    public static final String URI_STRING = "content://" + AUTHORITY;

    /** 抖音进程里的模块最后一次上报心跳的时间（毫秒）。模块 App 靠它判断「是否已激活」。 */
    public static final String KEY_ALIVE_AT = "module_alive_at";
    /** 心跳时带上来的宿主包名，用来区分正式版 / 极速版。 */
    public static final String KEY_ALIVE_HOST = "module_alive_host";
    /** 心跳时带上来的宿主版本号。 */
    public static final String KEY_ALIVE_VERSION = "module_alive_version";

    /** 心跳多久之内算「还活着」。抖音被杀了就没人续期，超过这个时间自动变成未激活。 */
    public static final long ALIVE_WINDOW_MS = 12 * 60 * 1000L;

    @Override
    public boolean onCreate() {
        return true;
    }

    /** 允许调用本 provider 的宿主包名（正常情况下只有模块 App 自己；这里只是双保险）。 */
    private static final String[] HOST_PACKAGES = {
            "com.ss.android.ugc.aweme",
            "com.ss.android.ugc.aweme.lite",
            "com.ss.android.ugc.live",
            "com.ss.android.yumme.video",
            "com.phoenix.read",
    };

    /** 只读配置项：不允许通过 provider 改写（VIP 状态只能由后台核实流程写入）。 */
    private static boolean isForbiddenKey(String key) {
        if (key == null || key.isEmpty()) {
            return true;
        }
        if (key.startsWith("vip_") || key.startsWith("module_alive")) {
            return true;
        }
        return "ai_key".equals(key) || "ai_base".equals(key);
    }

    private boolean trustedCaller(Context context) {
        try {
            String caller = getCallingPackage();
            if (caller == null || caller.equals(context.getPackageName())) {
                return true;
            }
            for (String pkg : HOST_PACKAGES) {
                if (pkg.equals(caller)) {
                    return true;
                }
            }
            android.util.Log.w("DouDi/Config", "拒绝来自 " + caller + " 的配置调用");
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public Bundle call(String method, String key, Bundle extras) {
        Context context = getContext();
        if (context == null) {
            return null;
        }
        if (!trustedCaller(context)) {
            return null;
        }
        if ("put".equals(method) && isForbiddenKey(key)) {
            Bundle denied = new Bundle();
            denied.putBoolean("ok", false);
            return denied;
        }
        SharedPreferences prefs = context.getSharedPreferences(Config.PREFS, Context.MODE_PRIVATE);
        Bundle result = new Bundle();
        try {
            if ("put".equals(method) && key != null && extras != null) {
                Object value = extras.get("value");
                SharedPreferences.Editor editor = prefs.edit();
                if (value instanceof Boolean) {
                    editor.putBoolean(key, (Boolean) value);
                } else if (value instanceof Integer) {
                    editor.putInt(key, (Integer) value);
                } else if (value instanceof String) {
                    editor.putString(key, (String) value);
                }
                // commit 而不是 apply：调用方写完会立刻回读，apply 的异步落盘在同一个进程里
                // 虽然内存已更新，但跨进程反复读写时 commit 更稳，配置量很小不影响性能。
                boolean saved = editor.commit();
                Object actual = prefs.getAll().get(key);
                if (actual instanceof Boolean) {
                    result.putBoolean("value", (Boolean) actual);
                } else if (actual instanceof Integer) {
                    result.putInt("value", (Integer) actual);
                } else if (actual instanceof String) {
                    result.putString("value", (String) actual);
                }
                result.putBoolean("ok", saved);
            } else if ("alive".equals(method)) {
                // 抖音进程里的模块启动成功后上报心跳，模块 App 读这个时间戳判断「已激活」。
                // key 是宿主包名，extras 里带宿主版本号。
                SharedPreferences.Editor editor = prefs.edit();
                editor.putLong(KEY_ALIVE_AT, System.currentTimeMillis());
                if (key != null) {
                    editor.putString(KEY_ALIVE_HOST, key);
                }
                if (extras != null) {
                    String version = extras.getString("version");
                    if (version != null) {
                        editor.putString(KEY_ALIVE_VERSION, version);
                    }
                }
                result.putBoolean("ok", editor.commit());
            } else if ("get_all".equals(method)) {
                for (java.util.Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                    Object value = entry.getValue();
                    if (value instanceof Boolean) {
                        result.putBoolean(entry.getKey(), (Boolean) value);
                    } else if (value instanceof Integer) {
                        result.putInt(entry.getKey(), (Integer) value);
                    } else if (value instanceof String) {
                        result.putString(entry.getKey(), (String) value);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
