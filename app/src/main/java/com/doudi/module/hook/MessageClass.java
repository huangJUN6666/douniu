package com.doudi.module.hook;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * 定位 IM 的 {@code Message} 模型类。
 *
 * <p>为什么不能只写一个类名：抖音/极速版跨大版本时，IM SDK 的包名会迁移。
 * 现在老包 {@code com.bytedance.im.core.model.Message} 和新包
 * {@code com.bytedance.ies.im.core.*} 在同一份 APK 里并存（骰子那条链路挂的就是
 * 新包的 MessageSenderImpl），所以哪个先命中就用哪个，命中后按 ClassLoader 缓存。
 *
 * <p>极速版更新到 41.x 之后如果红包挂不上，第一个要看的就是这里 —— 日志会打出
 * 实际命中的类名和尝试过的候选。
 */
public final class MessageClass {

    /** 按「最可能」排序，命中第一个就用 */
    private static final String[] CANDIDATES = {
            "com.bytedance.im.core.model.Message",
            "com.bytedance.ies.im.core.model.Message",
            "com.bytedance.im.core.internal.model.Message",
            "com.bytedance.ies.im.core.internal.model.Message",
    };

    private static final Map<ClassLoader, Class<?>> CACHE = new WeakHashMap<>();

    private MessageClass() {
    }

    /** 找到就返回，全都没有返回 null（调用方自行判空）。 */
    public static synchronized Class<?> find(ClassLoader classLoader) {
        if (classLoader == null) {
            return null;
        }
        Class<?> cached = CACHE.get(classLoader);
        if (cached != null) {
            return cached;
        }
        for (String name : CANDIDATES) {
            try {
                Class<?> clazz = Class.forName(name, false, classLoader);
                if (clazz != null) {
                    CACHE.put(classLoader, clazz);
                    com.doudi.module.util.Logs.add("Message 模型类 = " + name);
                    return clazz;
                }
            } catch (Throwable ignored) {
                // 试下一个
            }
        }
        com.doudi.module.util.Logs.error("Message 模型类全部未命中，候选 "
                + CANDIDATES.length + " 个（宿主版本可能又改包名了）");
        return null;
    }

    /** 最近一次命中的类名，诊断用。 */
    public static String describe(Class<?> clazz) {
        return clazz == null ? "null" : clazz.getName();
    }

    /** 候选类名副本（自检锚点探测用，避免外部改到内部数组）。 */
    public static String[] candidates() {
        return CANDIDATES.clone();
    }
}
