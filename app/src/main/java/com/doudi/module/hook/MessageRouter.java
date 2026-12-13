package com.doudi.module.hook;

import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.util.concurrent.LinkedBlockingQueue;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 消息类型统一分发器。
 *
 * <h3>2026-12-06 定案：只准 hook {@code Message#getMsgType}，决不许碰 {@code getContent}</h3>
 *
 * <p>真机对照实验（OPPO / Android 14，抖音 41.5.0），同样的「进会话 → 按返回」：
 *
 * <pre>
 *   hook Message#getMsgType 空体（只 proceed）        → 返回正常
 *   hook Message#getContent 空体（只 proceed）        → 返回失灵
 *   hook Message 构造器 / setContent（RedPacketWatcher）→ 返回失灵
 *   完全不 hook（no_router）                          → 返回正常
 * </pre>
 *
 * <p>差别不在「钩子里做了什么」—— 三条都是空体，一个字都没读。差别只在**挂哪个方法**。
 * 抖音会话页的返回路由对 {@code getContent} 的调用路径有依赖，该方法一旦被 hook，
 * 返回就变成「按键收到了、onBackPressed 也走了，但页面不动」。
 *
 * <p>以前所有「会话里返回没反应」的版本，共同点都是挂了 getContent 或 Message 构造器：
 * RedPacketWatcher、文字通道、骰子抽样都在这条线上。
 *
 * <h3>现在的做法</h3>
 * 钩子里只做一件事：类型命中就把 {@code this} 丢进队列，立刻 return。
 * 取正文、解析 JSON、领红包全部搬到后台线程 —— 既不 hook getContent，
 * 也不在渲染热路径上做任何重活。
 */
public final class MessageRouter {

    private static final String TAG = "DouDi/Router";
    private static final int TYPE_RED_PACKET = 74;

    private static volatile boolean sInstalled;

    /**
     * 队列元素：消息 + 钩子里已经拿到的 msgType。
     *
     * <p><b>类型必须随消息一起带过来。</b>2026-12-06 的线程栈给出了铁证：
     * 后台线程为了读类型去反射调用 {@code getMsgType}，而这个方法正是我们 hook 的 ——
     * 每调一次都要穿一遍 Xposed 的回调桥（{@code HookBridge.callbackSnapshot}），
     * 栈顶就停在那里，{@code doudi-msg-worker} 常驻 96% CPU。
     * 钩子里本来就已经有 type 了，带过来就再也不用调它。
     */
    private static final class Item {
        final Object message;
        final int type;

        Item(Object message, int type) {
            this.message = message;
            this.type = type;
        }
    }

    /** 待处理消息队列：钩子只入队，正文在后台线程读。 */
    private static final LinkedBlockingQueue<Item> QUEUE = new LinkedBlockingQueue<>(512);
    private static volatile Thread sWorker;

    /**
     * 最近入队过的消息对象（identity + 时间戳）。
     *
     * <p>为什么要这个东西：{@code getMsgType} 在列表滚动/重绑时会对**同一条消息
     * 反复询问**（实测一条消息一屏内能问十几次）。全部入队的结果就是后台线程
     * 100% 忙于把同一条消息解析十几遍 —— 实测 {@code doudi-msg-worker} 常驻
     * 75% CPU，主线程也被它抢。1 秒内同一个对象只放行一次，功能不受影响
     * （正文如果在这 1 秒内才写好，下一秒的重绑还会再送进来）。
     *
     * <p>用定长数组而不是 Set：这里在主线程热路径上，identity 比较 64 次
     * 比装箱/哈希便宜得多，也不会产生垃圾。
     */
    private static final int RECENT_SIZE = 64;
    private static final Object[] RECENT = new Object[RECENT_SIZE];
    private static final long[] RECENT_AT = new long[RECENT_SIZE];
    private static int sRecentIndex;

    private static boolean recentlyQueued(Object message) {
        long now = android.os.SystemClock.uptimeMillis();
        int slot = -1;
        for (int i = 0; i < RECENT_SIZE; i++) {
            if (RECENT[i] == message) {
                slot = i;
                break;
            }
        }
        if (slot >= 0) {
            if (now - RECENT_AT[slot] < 1000L) {
                return true;
            }
            RECENT_AT[slot] = now;
            return false;
        }
        int index = (sRecentIndex++) & (RECENT_SIZE - 1);
        RECENT[index] = message;
        RECENT_AT[index] = now;
        return false;
    }

    /** 红包/转账 Api 的静态入口（由各自模块在 DexKit 定位成功后绑定） */
    private static volatile Method sRedPacketApi;
    private static volatile Method sTransferApi;

    /** Message 上的两个读取方法，后台线程用 */
    private static volatile Method sGetContent;
    private static volatile Method sGetMsgId;

    /** 各功能开关，装钩子时算好，热路径上只读布尔 */
    private static volatile boolean sFeatFatfish;
    private static volatile boolean sFeatTransfer;
    private static volatile boolean sFeatRed;

    private MessageRouter() {
    }

    public static void bindRedPacket(Method api) {
        sRedPacketApi = api;
    }

    public static void bindTransfer(Method api) {
        sTransferApi = api;
    }

    static Method redPacketApi() {
        return sRedPacketApi;
    }

    public static synchronized void install(XposedModule module, ClassLoader classLoader) {
        install(module, classLoader, null);
    }

    public static synchronized void install(XposedModule module, ClassLoader classLoader,
                                            String apkPath) {
        if (sInstalled) {
            return;
        }
        if (Features.on(Features.NO_ROUTER)) {
            Logs.add("消息分发器：已整体跳过（no_router）");
            return;
        }
        // 群号兜底：群资料页上读到「群号：xxx」就记到当前会话名下。
        // 挂在消息分发器里是因为它一定在主进程、且只装一次。
        try {
            GroupAutoReply.installGroupNoFromProfile(module);
        } catch (Throwable ignored) {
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

            sFeatFatfish = Features.on(Features.FATFISH);
            sFeatTransfer = Features.on(Features.TRANSFER);
            sFeatRed = Features.on(Features.RED);

            // 诊断分支：只挂空钩子，用来复现/验证「挂哪个方法会坏」
            if (Features.on(Features.EMPTY_HOOK)) {
                sInstalled = true;
                module.hook(getMsgType).intercept((XposedInterface.Chain chain) -> chain.proceed());
                Logs.add("消息分发器：空钩子已挂（empty_hook）");
                return;
            }
            if (Features.on(Features.ONLY_CONTENT)) {
                sInstalled = true;
                module.hook(getContent).intercept((XposedInterface.Chain chain) -> chain.proceed());
                Logs.add("消息分发器：只挂 getContent 空钩子（only_content）");
                return;
            }

            sGetContent = getContent;
            sGetMsgId = getMsgId;
            startWorker();

            // 唯一的注入点。钩子里只有「proceed → 判断类型 → 入队 → 返回」，
            // 不读 content、不解析、不写日志。
            module.hook(getMsgType).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                if (!(result instanceof Integer)) {
                    return result;
                }
                int type = (Integer) result;
                if (type == TYPE_RED_PACKET) {
                    if (!sFeatRed) {
                        return result;
                    }
                } else if (type == 0) {
                    // 这个版本把普通文字的 msgType 也报成 0，大肥鱼靠它取正文。
                    if (!sFeatFatfish) {
                        return result;
                    }
                } else if (!sFeatFatfish && !sFeatTransfer && !sFeatRed) {
                    return result;
                }
                Object message = chain.getThisObject();
                if (message == null) {
                    return result;
                }
                // 同一条消息 1 秒内只送一次：列表绑定时它会被问十几次，
                // 全送会让后台线程一直在解析同一份数据。
                if (recentlyQueued(message)) {
                    return result;
                }
                // 队列满了丢最老的，绝不阻塞主线程。
                if (!QUEUE.offer(new Item(message, type))) {
                    QUEUE.poll();
                    QUEUE.offer(new Item(message, type));
                }
                return result;
            });

            sInstalled = true;
            Logs.add("消息分发器：已挂 getMsgType（正文由后台线程读取，不 hook getContent）");
        } catch (Throwable t) {
            Logs.error("消息分发器挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /** 后台线程：取正文 → 分发。所有重活都在这里，主线程只入队。 */
    private static void startWorker() {
        if (sWorker != null) {
            return;
        }
        Thread t = new Thread(() -> {
            while (true) {
                Item item;
                try {
                    item = QUEUE.take();
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    handle(item.message, item.type);
                } catch (Throwable th) {
                    Logs.error("消息处理异常 " + th.getClass().getSimpleName());
                }
            }
        }, "doudi-msg-worker");
        t.setDaemon(true);
        t.start();
        sWorker = t;
        Logs.add("消息分发：后台处理线程已启动");
    }

    private static void handle(Object message, int type) {
        Method getContent = sGetContent;
        Method getMsgId = sGetMsgId;
        if (getContent == null) {
            return;
        }
        String content = textOf(message, getContent);
        long msgId = msgIdOf(message, getMsgId);

        if (type == TYPE_RED_PACKET) {
            if (content == null || content.isEmpty()) {
                return;
            }
            RedPacketHook.handleRedPacket(message, content, msgId, sRedPacketApi);
            return;
        }
        if (content == null || content.isEmpty()) {
            return;
        }
        char head = content.charAt(0);
        boolean json = head == '{' || head == '[';

        if (sFeatFatfish && !json) {
            GroupAutoReply.onMessage(message, content, type, msgId);
        }
        if (json) {
            // 卡片/表情不参与金额与转账识别
            return;
        }
        if (sFeatRed) {
            RedPacketHook.handleAmountText(content);
        }
        if (sFeatTransfer) {
            TransferHook.handleTransfer(message, type, content, msgId, sTransferApi);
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
