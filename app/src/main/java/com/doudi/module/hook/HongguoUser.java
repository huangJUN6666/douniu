package com.doudi.module.hook;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 读取红果当前登录账号信息（昵称 / 红果号 / 头像），给面板「设置」页头像卡片用。
 *
 * <p>红果的账号能力挂在 {@code com.dragon.read.NsCommonDepend.IMPL.acctManager()}，
 * 实现类方法：{@code getUserName()}、{@code getUserId()}、{@code getAvatarUrl()}。
 * 用反射拿，避免直接引用宿主类。
 */
public final class HongguoUser {

    private static final String TAG = "DouDi/HgUser";

    public static final class Info {
        public final String nickname;
        public final String account;
        public final String avatar;

        Info(String nickname, String account, String avatar) {
            this.nickname = nickname;
            this.account = account;
            this.avatar = avatar;
        }
    }

    private static volatile Info cached;
    private static volatile long cachedAt;
    /** 成功缓存的时间：账号切换后最多 20 秒自动刷新。 */
    private static final long CACHE_TTL_MS = 20_000L;
    /** 读失败只冷却 3 秒，之后重试，绝不永久记住 null。 */
    private static final long FAIL_COOLDOWN_MS = 3_000L;

    private HongguoUser() {
    }

    public static Info get(ClassLoader loader) {
        long now = System.currentTimeMillis();
        Info cur = cached;
        long at = cachedAt;
        long ttl = cur != null ? CACHE_TTL_MS : FAIL_COOLDOWN_MS;
        if (at > 0L && now - at < ttl) {
            return cur;
        }
        synchronized (HongguoUser.class) {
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
        try {
            Object acct = acctManager(loader);
            if (acct == null) {
                Log.i(TAG, "没读到账号：acctManager 为空");
                return null;
            }
            String nickname = call(acct, "getUserName");
            String userId = call(acct, "getUserId");
            if (userId == null || userId.isEmpty()) {
                userId = call(acct, "getEncodeUserId");
            }
            String avatar = call(acct, "getAvatarUrl");
            Log.i(TAG, "昵称=" + nickname + " 红果号=" + userId + " 头像=" + avatar);
            if ((nickname == null || nickname.isEmpty()) && (userId == null || userId.isEmpty())) {
                return null;
            }
            return new Info(nickname, userId, avatar);
        } catch (Throwable t) {
            Log.w(TAG, "读取账号失败: " + t);
            return null;
        }
    }

    private static Object acctManager(ClassLoader loader) throws Exception {
        Class<?> depCls = Class.forName("com.dragon.read.NsCommonDepend", false, loader);
        Field implField = depCls.getField("IMPL");
        Object dep = implField.get(null);
        if (dep == null) {
            return null;
        }
        Method m = null;
        for (Method candidate : dep.getClass().getMethods()) {
            if ("acctManager".equals(candidate.getName()) && candidate.getParameterCount() == 0) {
                m = candidate;
                break;
            }
        }
        if (m == null) {
            return null;
        }
        m.setAccessible(true);
        return m.invoke(dep);
    }

    private static String call(Object target, String name) {
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            Object v = m.invoke(target);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return null;
        }
    }
}
