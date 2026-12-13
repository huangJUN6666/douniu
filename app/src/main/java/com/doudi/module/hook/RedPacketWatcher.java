package com.doudi.module.hook;

import android.app.Activity;
import android.util.Log;

import com.doudi.module.Config;
import com.doudi.module.DouDiModule;
import com.doudi.module.util.Logs;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 后台红包监控。
 *
 * <h3>为什么原来的后台通道不生效</h3>
 * 旧实现在 {@link MessageRouter} 里挂 {@code Message} 的构造器，靠「构造参数里出现
 * order_no 字样的字符串」判断是不是红包。实测 41.3.0 上三个构造器都挂上了，
 * 但那条判断从来不成立 —— 抖音的 Message 是从 protobuf 反序列化出来的，
 * 构造参数是 proto 对象/基本类型，原始 JSON 根本不在参数里，
 * 于是后台通道一直是「挂着但从不触发」，表现就是必须把抖音切到前台才领得到。
 *
 * <h3>这一版怎么改</h3>
 * 换判据，不换思路：红包消息无论从哪条路进内存，最后都要把 <b>content 字符串</b>
 * 写进对象。所以挂三处，任一命中就算：
 * <ol>
 *   <li><b>setContent(String)</b>：反序列化/同步/补全都会走，字符串里带 order_no 就是红包。
 *       这条是主力通道，和界面完全无关，抖音在后台也照样走。</li>
 *   <li><b>setMsgType(int)</b>：类型单独赋值时拿到 74，延迟一拍再读 content。</li>
 *   <li><b>构造器</b>：保留旧的参数判断，顺带补一个「构造完 msgType 已经是 74」的判断。</li>
 * </ol>
 *
 * <p>三条通道都只做很便宜的过滤（一次 indexOf / 一次 int 比较），命中之后才排队，
 * 在 IM 线程上不会拖慢消息处理。
 *
 * <h3>监控</h3>
 * 除了触发，还维护一份计数器：每条通道命中多少、其中多少次发生在后台、
 * 最近一次是什么时候。面板「后台监控」页读的就是这些数 —— 后台到底有没有在干活，
 * 看数字就知道，不用猜。
 */
public final class RedPacketWatcher {

    private static final String TAG = "DouDi/Watch";

    /** 红包消息类型。 */
    private static final int TYPE_RED_PACKET = 74;

    /** 红包 content 的辅助标记：和 order_no 同时出现才认定是红包。 */
    private static final String[] EXTRA_MARKERS = {
            "open_command", "openCommand", "redpacket_no", "redpacket_type"
    };

    // ---------------- 监控计数（面板直接读） ----------------

    private static final AtomicInteger HIT_CONTENT = new AtomicInteger();
    private static final AtomicInteger HIT_TYPE = new AtomicInteger();
    private static final AtomicInteger HIT_CTOR = new AtomicInteger();
    private static final AtomicInteger HIT_BG = new AtomicInteger();
    private static final AtomicInteger HIT_FG = new AtomicInteger();
    private static final AtomicInteger CANDIDATE = new AtomicInteger();

    private static volatile long sLastHitAt;
    private static volatile String sLastHitText = "还没有捕获过红包";
    private static volatile boolean sForeground = true;
    private static volatile String sChannelText = "未安装";
    private static volatile boolean sInstalled;

    /** 已计入统计的 msgId：同一个红包被多条通道命中时只算一次。 */
    private static final Map<Long, Boolean> CAPTURED = Collections.synchronizedMap(
            new LinkedHashMap<Long, Boolean>(512, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
                    return size() > 512;
                }
            });

    private static Method sGetContent;
    private static Method sGetMsgId;
    private static Field sMsgTypeField;
    private static boolean sFieldProbed;

    private RedPacketWatcher() {
    }

    // ---------------- 安装 ----------------

    /** 由 {@link MessageRouter} 在拿到 Message 类之后调用，幂等。 */
    public static synchronized void install(XposedModule module, Class<?> messageClass) {
        if (sInstalled || messageClass == null) {
            return;
        }
        sInstalled = true;
        try {
            sGetContent = messageClass.getDeclaredMethod("getContent");
            sGetContent.setAccessible(true);
        } catch (Throwable t) {
            Logs.error("后台监控：拿不到 getContent，红包内容无法读取");
        }
        try {
            sGetMsgId = messageClass.getDeclaredMethod("getMsgId");
            sGetMsgId.setAccessible(true);
        } catch (Throwable t) {
            // 没有 msgId 也能领，只是去重退化成按内容哈希
        }

        StringBuilder channels = new StringBuilder();
        channels.append(hookContentSetter(module, messageClass) ? "内容✓" : "内容✗");
        channels.append(' ').append(hookTypeSetter(module, messageClass) ? "类型✓" : "类型✗");
        channels.append(' ').append(hookConstructors(module, messageClass)).append("构造");
        sChannelText = channels.toString();

        trackForeground(module);
        startHeartbeat();

        Logs.add("后台红包监控已启动：" + sChannelText
                + (Config.bgWatch() ? "" : "（面板里没开）"));
    }

    /**
     * 主力通道：content 写入。
     *
     * <p>为什么只扫 {@code order_no}：这是红包 content 的必填字段，
     * 普通文本/图片/转账消息的 JSON 里不会有。一次 indexOf 的成本远小于
     * 解析 JSON，放在 IM 线程上也不会被察觉。
     */
    /** 骰子写入 dump 次数：抓几条看清结构就够。 */
    private static final java.util.concurrent.atomic.AtomicInteger DICE_WRITE_DUMP =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 写入 dump 去重（按前 60 字符）。 */
    private static final java.util.Set<String> DICE_WRITE_SEEN =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

    private static boolean hookContentSetter(XposedModule module, Class<?> messageClass) {
        try {
            final Method setContent = messageClass.getDeclaredMethod("setContent", String.class);
            setContent.setAccessible(true);
            module.hook(setContent).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object arg = chain.getArg(0);
                    if (arg instanceof String) {
                        String text = (String) arg;
                        if (looksLikeRedPacket(text)) {
                            HIT_CONTENT.incrementAndGet();
                            onCandidate(chain.getThisObject(), "内容");
                        } else {
                            // 同一条通道顺带喂给群聊自动回复：
                            // 这样人不在聊天页（在刷视频/在消息列表）也能收到消息，
                            // 不再依赖「气泡被画出来」那条界面路径。
                            GroupAutoReply.onImContent(chain.getThisObject(), text);
                            // 骰子诊断：极速版骰子消息在渲染路径上一条都采不到，
                            // 只能在这里抓「写入」的那一份。含 507/骰 的都打出来。
                            // 不再按关键词筛：骰子消息里既没有 507 也没有「骰」字，
                            // 之前筛掉了最关键的那一条。改成按内容前缀去重全量 dump，
                            // 最多 30 条，够看清发送骰子时到底写进去什么。
                            if (Config.debugLog() && !text.isEmpty() && DICE_WRITE_DUMP.get() < 30) {
                                String sig = text.length() > 60 ? text.substring(0, 60) : text;
                                if (DICE_WRITE_SEEN.add(sig)) {
                                    DICE_WRITE_DUMP.incrementAndGet();
                                    Logs.add("写入 dump[" + DICE_WRITE_DUMP.get() + "] len="
                                            + text.length() + " = "
                                            + (text.length() <= 900 ? text
                                            : text.substring(0, 900) + "…"));
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "setContent 挂接失败", t);
            Logs.add("后台监控：setContent 挂不上（" + t.getClass().getSimpleName() + "）");
            return false;
        }
    }

    /** 次要通道：类型赋值。部分版本先写类型再补内容，这条能比 setContent 早一拍。 */
    private static boolean hookTypeSetter(XposedModule module, Class<?> messageClass) {
        try {
            final Method setType = messageClass.getDeclaredMethod("setMsgType", int.class);
            setType.setAccessible(true);
            module.hook(setType).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object arg = chain.getArg(0);
                    if (arg instanceof Integer && (Integer) arg == TYPE_RED_PACKET) {
                        HIT_TYPE.incrementAndGet();
                        onCandidate(chain.getThisObject(), "类型");
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            return true;
        } catch (Throwable t) {
            // 没有这个 setter 很正常，说明类型是构造时一起传的 —— 还有构造器那条路
            return false;
        }
    }

    /** 兜底通道：构造器。保留旧实现，并补一个「构造完已经是 74」的判断。 */
    private static String hookConstructors(XposedModule module, Class<?> messageClass) {
        Constructor<?>[] ctors;
        try {
            ctors = messageClass.getDeclaredConstructors();
        } catch (Throwable t) {
            return "0/0";
        }
        int hooked = 0;
        for (final Constructor<?> ctor : ctors) {
            try {
                ctor.setAccessible(true);
                module.hook(ctor).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self != null && (looksLikeRedPacketArgs(chain.getArgs())
                                || typeOf(self) == TYPE_RED_PACKET)) {
                            HIT_CTOR.incrementAndGet();
                            onCandidate(self, "构造");
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                hooked++;
            } catch (Throwable ignored) {
                // 挂不上的构造器跳过，还有另外两条通道
            }
        }
        return hooked + "/" + ctors.length;
    }

    /**
     * 前台/后台状态跟踪。
     *
     * <p>只为了让监控知道「这次捕获发生在后台」——这正是用户报障时最需要的一条信息。
     * 用 onStop 而不是 onPause：弹窗、下拉通知栏都会触发 onPause，那不是真后台。
     */
    private static void trackForeground(XposedModule module) {
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            module.hook(onResume).intercept((XposedInterface.Chain chain) -> {
                sForeground = true;
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "前台跟踪（onResume）挂接失败", t);
        }
        try {
            Method onStop = Activity.class.getDeclaredMethod("onStop");
            module.hook(onStop).intercept((XposedInterface.Chain chain) -> {
                sForeground = false;
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "后台跟踪（onStop）挂接失败", t);
        }
    }

    // ---------------- 候选处理 ----------------

    /**
     * 三条通道的汇合点。
     *
     * <p>构造/类型通道命中时 content 可能还没写进来，所以不能当场读；
     * 统一延迟一拍再检查，读不到就再等一拍（最多 3 次）。
     */
    private static void onCandidate(Object message, String source) {
        if (message == null || !Config.bgWatch()) {
            return;
        }
        schedule(() -> check(message, source, 0), 450L);
    }

    private static void check(Object message, String source, int attempt) {
        try {
            String content = contentOf(message);
            if (content == null || !looksLikeRedPacket(content)) {
                // 构造/类型先到、内容后写的常见情况：再等一拍
                if (attempt < 3) {
                    schedule(() -> check(message, source, attempt + 1), 400L);
                }
                return;
            }
            long msgId = msgIdOf(message);
            int type = typeOf(message);
            // 计数器按「红包」算，不按「触发」算：同一个红包会先后被类型通道和内容通道
            // 各命中一次，按触发数会让面板显示「捕获 16 个」而实际只有 8 个包。
            boolean fresh = msgId == 0L || CAPTURED.put(msgId, Boolean.TRUE) == null;
            if (fresh) {
                CANDIDATE.incrementAndGet();
                if (sForeground) {
                    HIT_FG.incrementAndGet();
                } else {
                    HIT_BG.incrementAndGet();
                }
                sLastHitAt = System.currentTimeMillis();
                sLastHitText = now() + " " + source + "通道 · " + (sForeground ? "前台" : "后台");
                // 这条进面板也落文件：用户报障时「后台到底抓到没有」全靠它说话
                Logs.add("后台监控捕获 " + source + "通道 msgType=" + type + " msgId=" + msgId
                        + " " + (sForeground ? "前台" : "后台"));
            }
            RedPacketHook.handleRedPacket(message, content, msgId, MessageRouter.redPacketApi());
        } catch (Throwable t) {
            Logs.error("后台监控检查异常 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 内容是不是红包。
     *
     * <p>只看 order_no 会误判：抖音有些动态卡片消息（msgType 110 之类）的原始 JSON
     * 里嵌着带 order_no 字样的配置串，实测刷出来过「发现红包消息 orderNo=空」。
     * 真正红包的 content 一定有 open_command / redpacket_no 这些字段，
     * 两段一起判才稳；顺便限长，红包 JSON 只有几百字符。
     */
    private static boolean looksLikeRedPacket(String text) {
        if (text == null || text.length() < 16 || text.length() > 4096) {
            return false;
        }
        if (text.indexOf("order_no") < 0 && text.indexOf("orderNo") < 0) {
            return false;
        }
        for (String marker : EXTRA_MARKERS) {
            if (text.indexOf(marker) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikeRedPacketArgs(List<Object> args) {
        if (args == null || args.isEmpty()) {
            return false;
        }
        for (Object arg : args) {
            if (arg instanceof String && looksLikeRedPacket((String) arg)) {
                return true;
            }
        }
        return false;
    }

    private static String contentOf(Object message) {
        if (message == null || sGetContent == null) {
            return null;
        }
        try {
            Object value = sGetContent.invoke(message);
            return value instanceof String ? (String) value : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static long msgIdOf(Object message) {
        if (message == null || sGetMsgId == null) {
            return 0L;
        }
        try {
            Object value = sGetMsgId.invoke(message);
            return value instanceof Number ? ((Number) value).longValue() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /**
     * 读 msgType 字段。
     *
     * <p>刻意不去调 getMsgType()：那个方法自己挂着分发链，反射调用会再进一次
     * hook，等于给自己绕圈。字段读一次就够了。
     */
    private static int typeOf(Object message) {
        if (message == null) {
            return -1;
        }
        if (!sFieldProbed) {
            synchronized (RedPacketWatcher.class) {
                if (!sFieldProbed) {
                    sFieldProbed = true;
                    for (String name : new String[]{"msgType", "mMsgType"}) {
                        try {
                            Field field = message.getClass().getDeclaredField(name);
                            field.setAccessible(true);
                            sMsgTypeField = field;
                            break;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        if (sMsgTypeField == null) {
            return -1;
        }
        try {
            Object value = sMsgTypeField.get(message);
            return value instanceof Number ? ((Number) value).intValue() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    // ---------------- 心跳 ----------------

    private static final ScheduledExecutorService POOL =
            Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "doudi-watch");
                    t.setDaemon(true);
                    return t;
                }
            });

    private static void schedule(Runnable task, long delayMs) {
        try {
            POOL.schedule(() -> {
                try {
                    task.run();
                } catch (Throwable t) {
                    Log.e(DouDiModule.TAG, "后台监控任务异常", t);
                }
            }, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            try {
                task.run();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 上次心跳时报过的候选数，用来判断「这 30 秒有没有新动静」。 */
    private static volatile int sBeaten = -1;
    /** 心跳计数：每 4 拍（2 分钟）无条件写一行，作为「监控还活着」的证据。 */
    private static final AtomicInteger BEATS = new AtomicInteger();

    /**
     * 心跳：每 30 秒看一眼计数有没有涨。
     *
     * <p>只在有变化时写面板日志（没变化不刷屏），但每 2 分钟必写一条，
     * 这样「监控还活着」和「监控早就死了」在日志里能一眼分开。
     *
     * <p><b>必须是独立线程。</b>以前它跑在共用的单线程 ScheduledExecutor 上，
     * 只要任何一个任务在那条线程上卡住（磁盘 IO、等锁），后面的调度全部排队，
     * 心跳就彻底停了 —— 日志里表现为「某一秒之后再没有任何心跳」，
     * 而界面其实还活着，非常容易误判成进程被冻结。
     */
    private static void startHeartbeat() {
        Thread beat = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(30_000L);
                } catch (InterruptedException e) {
                    return;
                }
                // 循环体自带 try：一次失败不能终止整个心跳。
                try {
                    RedPacketWatcher.beat();
                } catch (Throwable ignored) {
                }
            }
        }, "doudi-beat");
        beat.setDaemon(true);
        beat.start();
        Logs.add("后台监控心跳已启动（独立线程，30s 一拍）");
    }

    private static void beat() {
        int current = CANDIDATE.get();
        boolean changed = current != sBeaten;
        int beat = BEATS.incrementAndGet();
        // 计数没变化时不用每 30 秒都写，但也不能一直不写 ——
        // 心跳停了就说明进程被系统冻结/回收了，这条是判断「后台还在不在」的唯一依据。
        if (changed || beat % 4 == 0) {
            sBeaten = current;
            Logs.trace("后台监控心跳 前台=" + sForeground + " 候选=" + current
                    + " [内容" + HIT_CONTENT.get() + " 类型" + HIT_TYPE.get()
                    + " 构造" + HIT_CTOR.get() + "] 后台命中=" + HIT_BG.get());
        }
    }

    // ---------------- 面板要读的状态 ----------------

    /** 一行摘要，分类列表里用。 */
    public static String shortStatus() {
        if (!sInstalled) {
            return "宿主进程里没装上（重启抖音后再看）";
        }
        int total = CANDIDATE.get();
        if (total == 0) {
            return (Config.bgWatch() ? "监控中" : "已关闭") + " · 还没捕获到红包 · " + sChannelText;
        }
        return (Config.bgWatch() ? "监控中" : "已关闭")
                + " · 捕获 " + total + " 个（后台 " + HIT_BG.get() + "）· " + sLastHitText;
    }

    /** 多行详情，弹窗里用。 */
    public static String detail() {
        if (!sInstalled) {
            return "本机没有装上后台监控。\n"
                    + "抖音里打开这个面板才读得到；在模块 App 里看永远是未安装。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("状态：").append(Config.bgWatch() ? "监控中" : "已关闭（下面可开）").append('\n');
        sb.append("当前：").append(sForeground ? "前台" : "后台").append('\n');
        sb.append("通道：").append(sChannelText).append('\n');
        sb.append("命中：内容 ").append(HIT_CONTENT.get())
                .append(" · 类型 ").append(HIT_TYPE.get())
                .append(" · 构造 ").append(HIT_CTOR.get()).append('\n');
        sb.append("去重后候选：").append(CANDIDATE.get())
                .append("（后台 ").append(HIT_BG.get())
                .append(" / 前台 ").append(HIT_FG.get()).append("）\n");
        sb.append("最近一次：").append(sLastHitText);
        return sb.toString();
    }

    /** 面板上的「清空计数」。 */
    public static void reset() {
        CAPTURED.clear();
        HIT_CONTENT.set(0);
        HIT_TYPE.set(0);
        HIT_CTOR.set(0);
        HIT_BG.set(0);
        HIT_FG.set(0);
        CANDIDATE.set(0);
        sBeaten = -1;
        sLastHitText = "还没有捕获过红包";
        sLastHitAt = 0L;
    }

    public static boolean foreground() {
        return sForeground;
    }

    private static String now() {
        try {
            return new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date());
        } catch (Throwable t) {
            return "??:??:??";
        }
    }
}
