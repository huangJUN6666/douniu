package com.doudi.module.hook;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

public final class HostUser {

    private static final String TAG = "DouDi/User";

    public static final class Info {
        public final String nickname;
        public final String uniqueId;
        public final String avatar;

        Info(String nickname, String uniqueId, String avatar) {
            this.nickname = nickname;
            this.uniqueId = uniqueId;
            this.avatar = avatar;
        }
    }

    private static volatile Info cached;
    private static volatile long cachedAt;
    /** 成功缓存的时间：账号切换后最多 20 秒自动刷新。 */
    private static final long CACHE_TTL_MS = 20_000L;
    /** 读失败（账号服务还没就绪）只冷却 3 秒，之后重试，绝不永久记住 null。 */
    private static final long FAIL_COOLDOWN_MS = 3_000L;

    private HostUser() {
    }

    public static Info get(ClassLoader loader) {
        long now = System.currentTimeMillis();
        Info cur = cached;
        long at = cachedAt;
        long ttl = cur != null ? CACHE_TTL_MS : FAIL_COOLDOWN_MS;
        if (at > 0L && now - at < ttl) {
            return cur;
        }
        synchronized (HostUser.class) {
            now = System.currentTimeMillis();
            cur = cached;
            at = cachedAt;
            ttl = cur != null ? CACHE_TTL_MS : FAIL_COOLDOWN_MS;
            if (at > 0L && now - at < ttl) {
                return cur;
            }
            cur = read(loader);
            cached = cur;
            cachedAt = System.currentTimeMillis();
            return cur;
        }
    }

    private static Info read(ClassLoader loader) {
        Object user = currentUser(loader);
        if (user == null) {
            Log.i(TAG, "没读到账号");
            return null;
        }
        String nickname = str(user, "getNickname", "nickname");
        String uniqueId = str(user,
                "getUniqueId", "uniqueId", "unique_id",
                "getUniqueIdStr", "getShortId", "shortId");
        String avatar = avatarUrl(user);
        Log.i(TAG, "昵称=" + nickname + " 抖音号=" + uniqueId + " 头像=" + avatar);
        if (nickname == null && uniqueId == null) {
            Log.i(TAG, "方法=" + methods(user));
            return null;
        }
        return new Info(nickname, uniqueId, avatar);
    }

    private static Object currentUser(ClassLoader loader) {
        for (String name : new String[]{
                "com.ss.android.ugc.aweme.account.AccountProxyService",
                "com.ss.android.ugc.aweme.account.AccountProxy"}) {
            try {
                Class<?> proxy = Class.forName(name, false, loader);
                Object service = invokeStatic(proxy, "userService", "getService");
                if (service == null) {
                    continue;
                }
                Object user = invoke(service, "getCurUser");
                if (user != null) {
                    return user;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String avatarUrl(Object user) {
        Object model = any(user,
                "getAvatarThumb", "getAvatarMedium", "getAvatarLarger",
                "avatarThumb", "avatarMedium", "avatarLarger", "avatar_thumb");
        if (model == null) {
            return null;
        }
        Object list = any(model, "getUrlList", "urlList", "url_list");
        if (list instanceof List) {
            for (Object item : (List<?>) list) {
                if (item instanceof String && ((String) item).startsWith("http")) {
                    return ((String) item).replace("http://", "https://");
                }
            }
        }
        Object uri = any(model, "getUri", "uri");
        if (uri instanceof String && !((String) uri).isEmpty()) {
            String text = (String) uri;
            if (text.startsWith("http")) {
                return text.replace("http://", "https://");
            }
            return "https://p3-pc-sign.douyinpic.com/" + text;
        }
        return null;
    }

    private static Object invokeStatic(Class<?> type, String... names) {
        for (String name : names) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(null);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object invoke(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> type = target.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object any(Object target, String... names) {
        for (String name : names) {
            Object value = name.startsWith("get") ? invoke(target, name) : field(target, name);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Object field(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> type = target.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String str(Object target, String... names) {
        for (String name : names) {
            Object value = name.startsWith("get") ? invoke(target, name) : field(target, name);
            if (value instanceof String && !((String) value).isEmpty()) {
                return (String) value;
            }
        }
        return null;
    }

    private static String methods(Object target) {
        StringBuilder builder = new StringBuilder();
        for (Method method : target.getClass().getMethods()) {
            String name = method.getName();
            if (method.getParameterCount() == 0
                    && (name.contains("Id") || name.contains("id") || name.contains("Avatar"))) {
                builder.append(name).append(' ');
            }
        }
        return builder.toString();
    }
}
