package com.doudi.module.hook;

import android.util.Log;

import com.doudi.module.util.Logs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 红果免费短剧会员（自动生效，不走功能开关）。
 *
 * <p>红果 7.x 的会员判定分两层：
 * <ul>
 *   <li>{@code PrivilegeManager}：一部分是 Java 实现的权益判断（hasReadPaidBookPrivilege /
 *       hasVipShortSeriesPrivilege / hasTtsPrivilege…），一部分是 native 方法（isVip /
 *       hasNoAdPrivilege / hasNoAdFollAllScene…，JNI 注册，Java 层 hook 不到）；</li>
 *   <li>{@code NsVipImpl}：对业务暴露的 isVip / isAnyVip / canReadPaidBook 等。</li>
 * </ul>
 *
 * <p>做法：把 Java 实现的那批布尔判定统一改成 true（isNormalUser 改 false），
 * 并把 {@code getVipInfo()} 返回的 {@code VipInfoModel} 原地改成已开通状态
 * （isVip="1" / isAdVip=true / isUnionVip=true），让 native 层读模型时也按会员走。
 * 每个 hook 单独 try/catch，拿不到方法就跳过，不影响宿主。
 */
public final class HongguoVip {

    private static final String TAG = "DouDi/HgVip";

    private static final String PRIVILEGE =
            "com.dragon.read.component.biz.impl.privilege.PrivilegeManager";
    private static final String NSVIP = "com.dragon.read.component.biz.impl.NsVipImpl";

    /** PrivilegeManager 上按 Java 实现、可直接置 true 的权益判断方法。 */
    private static final Set<String> PRIVILEGE_TRUE = new HashSet<>(Arrays.asList(
            "isAnyVip",
            "hasReadPaidBookPrivilege",
            "hasVipShortSeriesPrivilege",
            "hasTtsPrivilege",
            "hasTtsNaturePrivilege",
            "hasTtsConsumptionPrivilege",
            "hasTtsNewUserPrivilege",
            "hasOfflineReadingPrivilege",
            "hasAutoPagePrivilege",
            "hasBookDownloadPrivilege",
            "hasLocalOfflineReadPrivilege",
            "gotLocalOfflineReadPrivilege",
            "canReadShortStory",
            "hasNewUserFreeDownloadPrivilege",
            "hasInspireBookPrivilege",
            "isHasFansStickerPrivilege",
            "adVipAvailable",
            "isFakeVipActive",
            // d(VipCommonSubType) = 指定会员类型是否生效，isSpecificVipOrHigher 走它
            "d"
    ));

    /** NsVipImpl 上置 true 的方法。 */
    private static final Set<String> NSVIP_TRUE = new HashSet<>(Arrays.asList(
            "isAnyVip",
            "isVipEnable",
            "isSpecificVipOrHigher",
            "canReadPaidBook",
            "canReadPaidBookEnhance",
            "canListenPaidBook"
    ));

    private HongguoVip() {
    }

    public static void install(XposedModule module, ClassLoader loader) {
        int pm = hookPrivilege(module, loader);
        int ns = hookNsVip(module, loader);
        int model = hookVipModel(module, loader);
        Logs.add("红果会员：PrivilegeManager " + pm + " 项 · NsVipImpl " + ns
                + " 项 · 会员模型补丁 " + model + " 处");
    }

    private static int hookPrivilege(XposedModule module, ClassLoader loader) {
        Class<?> cls = load(loader, PRIVILEGE);
        if (cls == null) {
            Logs.add("红果会员：未找到 PrivilegeManager");
            return 0;
        }
        int count = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || Modifier.isNative(m.getModifiers())) {
                continue;
            }
            if (m.getReturnType() != boolean.class || !PRIVILEGE_TRUE.contains(m.getName())) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> true);
                count++;
            } catch (Throwable t) {
                Log.w(TAG, "挂 PrivilegeManager#" + m.getName() + " 失败: " + t);
            }
        }
        return count;
    }

    private static int hookNsVip(XposedModule module, ClassLoader loader) {
        Class<?> cls = load(loader, NSVIP);
        if (cls == null) {
            Logs.add("红果会员：未找到 NsVipImpl");
            return 0;
        }
        int count = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || Modifier.isNative(m.getModifiers())) {
                continue;
            }
            if (m.getReturnType() != boolean.class) {
                continue;
            }
            final boolean normalUser = "isNormalUser".equals(m.getName());
            if (!normalUser && !NSVIP_TRUE.contains(m.getName())) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> !normalUser);
                count++;
            } catch (Throwable t) {
                Log.w(TAG, "挂 NsVipImpl#" + m.getName() + " 失败: " + t);
            }
        }
        return count;
    }

    /**
     * 把 getVipInfo() 返回的 VipInfoModel 原地改成已开通，以及 PrivilegeInfoModel 的过期时间拉长。
     * 只改模型字段，不换对象，宿主内部引用保持一致。
     */
    private static int hookVipModel(XposedModule module, ClassLoader loader) {
        Class<?> cls = load(loader, PRIVILEGE);
        if (cls == null) {
            return 0;
        }
        int count = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() > 1) {
                continue;
            }
            String ret = m.getReturnType().getName();
            boolean vipInfo = "com.dragon.read.user.model.VipInfoModel".equals(ret);
            boolean privilegeInfo = "com.dragon.read.user.model.PrivilegeInfoModel".equals(ret);
            if (!vipInfo && !privilegeInfo) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    if (result == null) {
                        return null;
                    }
                    try {
                        if (vipInfo) {
                            patchVipInfo(result);
                        } else {
                            patchPrivilegeInfo(result);
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                count++;
            } catch (Throwable t) {
                Log.w(TAG, "挂 " + m.getName() + " 失败: " + t);
            }
        }
        return count;
    }

    private static void patchVipInfo(Object model) throws Exception {
        Class<?> c = model.getClass();
        setField(c, model, "isVip", "1");
        setField(c, model, "isAdVip", Boolean.TRUE);
        setField(c, model, "isUnionVip", Boolean.TRUE);
    }

    private static void patchPrivilegeInfo(Object model) throws Exception {
        Class<?> c = model.getClass();
        long far = System.currentTimeMillis() + 10L * 365 * 24 * 3600 * 1000L;
        setField(c, model, "expireTime", Long.valueOf(far));
        setField(c, model, "isForever", Integer.valueOf(1));
        setField(c, model, "remainTimes", Long.valueOf(999999L));
        setField(c, model, "leftTime", Long.valueOf(999999L));
    }

    private static void setField(Class<?> c, Object target, String name, Object value)
            throws Exception {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Class<?> load(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable t) {
            return null;
        }
    }
}
