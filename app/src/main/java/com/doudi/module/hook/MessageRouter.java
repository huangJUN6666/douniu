package com.doudi.module.hook;

import com.doudi.module.util.Logs;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 消息类型统一分发器。
 *
 * <p>之前红包、转账各自 {@code module.hook(Message#getMsgType)}，骰子采样又挂了一次。
 * getMsgType 是列表绑定的热路径：聊天页每渲染一个气泡就问一次类型，
 * 快速滑动时一秒几百次。三条 hook 链意味着每条消息：
 * 两次反射 {@code getContent()}、一次 {@code toLowerCase()}（整段字符串复制）、
 * 两次关键词匹配 —— 全在主线程，滑动就是被这些拖下来的。
 *
 * <p>现在只挂一次，按类型分发：
 * <ul>
 *   <li>74（红包）→ 红包处理</li>
 *   <li>其它非 0 → 转账识别 + 「领取了红包」文案识别</li>
 * </ul>
 * {@code getContent()} 与 {@code getMsgId()} 每条消息各取一次，
 * 各 handler 拿到的就是已经取好的值，不再自己反射。
 *
 * <p>设计成「先装 hook、后绑接口」：DexKit 定位 API 是异步的（后台线程），
 * 而 hook 必须尽早挂上，否则早到的消息会漏。所以两边解耦，谁先到都行。
 */
public final class MessageRouter {

    private static final String TAG = "DouDi/Router";
    private static final String MESSAGE_CLASS = "com.bytedance.im.core.model.Message";
    private static final int TYPE_RED_PACKET = 74;

    private static volatile boolean sInstalled;
    private static volatile boolean sBindingLogged;
    private static volatile int sTypeProbe;

    /** 表情 JSON 的 dump 次数（极速版骰子诊断用）。 */
    private static final java.util.concurrent.atomic.AtomicInteger DICE_JSON =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 表情 JSON 去重集合（按前 80 字符）。 */
    private static final java.util.Set<String> DICE_JSON_SEEN =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

    /** 红包/转账 Api 的静态入口（由各自模块在 DexKit 定位成功后绑定） */
    private static volatile Method sRedPacketApi;
    private static volatile Method sTransferApi;
    /** 宿主 APK 路径，供后台探针复用 DexKit */
    private static volatile String sApkPath;

    private MessageRouter() {
    }

    public static void bindRedPacket(Method api) {
        sRedPacketApi = api;
    }

    public static void bindTransfer(Method api) {
        sTransferApi = api;
    }

    /** 红包 API 的静态入口；后台监控走自己的通道，领取时要靠它。 */
    static Method redPacketApi() {
        return sRedPacketApi;
    }

    /** 幂等：多个模块都会调，但只会真正挂一次。 */
    public static synchronized void install(XposedModule module, ClassLoader classLoader) {
        install(module, classLoader, null);
    }

    public static synchronized void install(XposedModule module, ClassLoader classLoader,
                                            String apkPath) {
        if (sInstalled) {
            return;
        }
        if (apkPath != null && !apkPath.isEmpty()) {
            sApkPath = apkPath;
        }
        try {
            Class<?> messageClass = MessageClass.find(classLoader);
            if (messageClass == null) {
                Logs.error("消息分发器：没找到 Message 模型类，红包/转账不可用");
                return;
            }
            final Method getMsgType = messageClass.getDeclaredMethod("getMsgType");
            final Method getContent = messageClass.getDeclaredMethod("getContent");
            final Method getMsgId = messageClass.getDeclaredMethod("getMsgId");
            getMsgType.setAccessible(true);
            getContent.setAccessible(true);
            getMsgId.setAccessible(true);

            module.hook(getMsgType).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                if (!(result instanceof Integer)) {
                    return result;
                }
                int type = (Integer) result;
                // type 0 是「未知/无类型」。
                //
                // 以前这里无条件早退，理由是「占绝大多数、最便宜」。
                // 但实测这个版本把**普通文字消息**的 msgType 也报成 0 ——
                // 于是表情、卡片、系统提示都能进来，真人打的一句话反而一句都进不来，
                // 表现就是「群里明明开了大肥鱼，它一声不吭」。
                //
                // 现在只放行「像文字」的 content：以 { 或 [ 开头的是卡片 JSON，
                // 继续挡在门外，热路径的开销只多一次首字符判断。
                if (type == 0) {
                    Object message = chain.getThisObject();
                    if (message == null) {
                        return result;
                    }
                    String peek = textOf(message, getContent);
                    if (peek == null || peek.isEmpty()) {
                        return result;
                    }
                    char head = peek.charAt(0);
                    if (head == '{' || head == '[') {
                        return result;
                    }
                    try {
                        dispatch(message, type, getContent, getMsgId);
                    } catch (Throwable t) {
                        Logs.error("消息分发异常 " + t.getClass().getSimpleName());
                    }
                    return result;
                }
                Object message = chain.getThisObject();
                if (message == null) {
                    return result;
                }
                // 自定义骰子搭这条顺风车：极速版里骰子自己的注入点全都不触发，
                // 只有这里（同一个 getMsgType）是真的在跑。没选点数时它第一行就返回，
                // 热路径上只多一次静态字段读。
                try {
                    ChatTweaks.tryRewriteDice(message);
                } catch (Throwable ignored) {
                }
                try {
                    dispatch(message, type, getContent, getMsgId);
                } catch (Throwable t) {
                    Logs.error("消息分发异常 " + t.getClass().getSimpleName());
                }
                return result;
            });
            sInstalled = true;
            Logs.add("消息分发器已挂接 Message#getMsgType（红包/转账共用一条链）");

            // 第二条通道：Message#getContent。
            //
            // 为什么要多挂一个点：这个版本的抖音，**普通文字消息**在列表里
            // 走的是通用气泡渲染，压根不调 getMsgType；只有表情、分享、卡片
            // 这种「要先知道类型才能选渲染器」的才会调。
            // 于是以前的表现是：群里全是表情和卡片能进钩子，真人打的一句话
            // 一句都进不来 —— 用户看到的就是「开了大肥鱼，它一声不吭」。
            // 文字气泡每次渲染都要取正文，挂这里一定能拿到。
            module.hook(getContent).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                if (!(result instanceof String)) {
                    return result;
                }
                String text = (String) result;
                if (text.isEmpty()) {
                    return result;
                }
                // 卡片/系统 JSON 不在这里处理：它们本来就会走 getMsgType 那条，
                // 两边都处理等于同一条消息算两次。
                char head = text.charAt(0);
                if (head == '{' || head == '[') {
                    // 骰子/表情消息就是 JSON，以前在这里一律早退，
                    // 导致「骰子到底长什么样」一条都没抓到。
                    // 只对带 aweType 的表情 JSON 开个小口，限 10 条。
                    // 按前缀去重：同一个气泡会反复取 content，不去重配额立刻被刷满。
                    // 骰子改写：这里是最合适的时机。
                    // 发送前一定要读 content 取图，读的这一刻把点数换掉，
                    // 发出去的就是目标点数 —— 不依赖任何界面路径。
                    String rewritten = ChatTweaks.rewriteForRead(text);
                    if (rewritten != null) {
                        return rewritten;
                    }
                    if (com.doudi.module.Config.debugLog()
                            && text.contains("aweType") && DICE_JSON.get() < 20) {
                        String sig = text.length() > 80 ? text.substring(0, 80) : text;
                        if (DICE_JSON_SEEN.add(sig)) {
                            DICE_JSON.incrementAndGet();
                            // 长的是骰子（6000+ 字节，含 animate_url / 多张图）。
                            // 截断会正好切掉点数列表，所以长内容拆成几段分开打。
                            if (text.length() <= 1200) {
                                Logs.add("表情JSON[" + DICE_JSON.get() + "] len=" + text.length()
                                        + " = " + text);
                            } else {
                                Logs.add("表情JSON[" + DICE_JSON.get() + "] len=" + text.length()
                                        + " A段 = " + text.substring(0, 1500));
                                int mid = text.length() / 2;
                                Logs.add("表情JSON[" + DICE_JSON.get() + "] B段 = "
                                        + text.substring(mid, Math.min(text.length(), mid + 1500)));
                                Logs.add("表情JSON[" + DICE_JSON.get() + "] C段尾 = "
                                        + text.substring(Math.max(0, text.length() - 1500)));
                            }
                        }
                    }
                    return result;
                }
                Object message = chain.getThisObject();
                if (message == null) {
                    return result;
                }
                try {
                    GroupAutoReply.onMessage(message, text, 1, msgIdOf(message, getMsgId));
                } catch (Throwable t) {
                    Logs.error("文字分发异常 " + t.getClass().getSimpleName());
                }
                return result;
            });
            Logs.add("消息分发器已挂接 Message#getContent（文字消息通道）");
            // 后台监控独立成套：它自己挂 setContent / setMsgType / 构造器，
            // 不依赖界面渲染，抖音在后台也能拿到红包消息。
            RedPacketWatcher.install(module, messageClass);
        } catch (Throwable t) {
            Logs.error("消息分发器挂接失败 " + t.getClass().getSimpleName());
        }
    }

    private static void dispatch(Object message, int type, Method getContent, Method getMsgId) {
        String content = textOf(message, getContent);
        long msgId = msgIdOf(message, getMsgId);
        // 文字探针：只打「不像卡片 JSON」的正文，前 200 条。
        // 群里不回的时候，先看这里有没有真人的话 —— 有就说明消息进来了、
        // 卡在后面的判断上；一条都没有，说明文字消息根本没到这条链路。
        if (content != null && !content.isEmpty() && sTypeProbe < 200) {
            char head = content.charAt(0);
            if (head != '{' && head != '[') {
                sTypeProbe++;
                String peek = content.length() > 24 ? content.substring(0, 24) + "…" : content;
                Logs.add("文字消息 type=" + type + " content=" + peek);
            }
        }
        if (type == TYPE_RED_PACKET) {
            if (content == null) {
                Logs.add("红包消息 msgId=" + msgId + " 但 content 不是字符串");
                return;
            }
            RedPacketHook.handleRedPacket(message, content, msgId, sRedPacketApi);
            return;
        }
        if (content == null || content.isEmpty()) {
            return;
        }
        // 群聊自动回复（大肥鱼·会话）：只统计别人发的文字消息
        GroupAutoReply.onMessage(message, content, type, msgId);
        // 转账与「领取了红包」系统文案共用这次 content，避免各取一次
        RedPacketHook.handleAmountText(content);
        TransferHook.handleTransfer(message, type, content, msgId, sTransferApi);
        if (!sBindingLogged && (sRedPacketApi != null || sTransferApi != null)) {
            sBindingLogged = true;
        }
    }

    private static String textOf(Object message, Method getContent) {
        try {
            Object raw = getContent.invoke(message);
            return raw instanceof String ? (String) raw : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static long msgIdOf(Object message, Method getMsgId) {
        try {
            Object value = getMsgId.invoke(message);
            return value instanceof Number ? ((Number) value).longValue() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    static String TAG() {
        return TAG;
    }
}
