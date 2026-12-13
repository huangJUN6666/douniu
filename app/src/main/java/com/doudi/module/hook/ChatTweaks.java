package com.doudi.module.hook;

import android.util.Log;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import org.json.JSONArray;
import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 聊天类增强：防撤回 + 自定义骰子。
 *
 * 两个实现都对齐开源项目 NukeApp-OSS（GPL-3.0）的做法：
 *  - 防撤回：hook com.bytedance.im.core.model.Message#isRecalled()，原本返回 true 时改成 false，
 *    列表就不会把消息替换成「撤回了一条消息」。自己的消息默认放过。
 *  - 自定义自定义骰子：骰子是一条 msgType=5 的文本消息，content JSON 里 aweType=507、display_name="摇骰子"，
 *    potential_static_url_list 按点数顺序排好 6 张图。发送前把 url/width/height/image_type
 *    改成目标点数那一张，对方看到的就是指定点数。
 */
public final class ChatTweaks {

    private static final String TAG = "DouDi/Chat";

    private static final String MESSAGE_CLASS = "com.bytedance.im.core.model.Message";
    private static final String[] SEND_MARKERS = {
            "sendMessage msg.contentObj == null && msg.content == null"
    };
    private static final int TEXT_MESSAGE = 5;
    private static final long AWE_TYPE_DICE = 507L;

    // 这几个 Method 在 doudi-chat 线程里赋值、在主线程拦截器里读取，
    // 必须 volatile，否则主线程可能长期看到一个半初始化的对象。
    private static volatile Method setContent;
    private static volatile Method getContent;
    private static volatile Method getMsgType;
    private static volatile Method getMsgId;
    private static volatile Method getCreatedTime;
    private static volatile Method getSender;
    /**
     * 原始的 {@code Message#isRecalled}。
     *
     * 轮询入口要用它主动问「这条是不是撤回过」：撤回发生后宿主不一定回头调用这个方法
     * （实测有时只在整屏绑定时才问），光等钩子触发就会一条红字都看不到。
     */
    private static volatile Method sIsRecalled;
    /** 时间也可能只存在于字段里（方法名被混淆掉了）。 */
    private static volatile java.lang.reflect.Field createdTimeField;

    /**
     * 历史版本写进正文的标记。
     *
     * 早期做法是把「已撤回」拼在消息正文后面，但那条标记会被宿主
     * 连同消息一起持久化到本地库 —— 换版本也清不掉，只能在读取时剥掉。
     * 现在改用视图层角标（RecallBadge），正文里不该再出现任何标记文字。
     */
    private static final String[] LEGACY_TAGS = {
            "\u200b（用户已撤回）",
            "（用户已撤回）",
            "  〔已撤回〕",
            "〔已撤回〕",
    };

    /**
     * 被撤回过的消息 id。
     *
     * 为什么需要记：isRecalled 在列表每次绑定都会调一次，
     * 不去重的话同一条会反复弹提示；而 getContent 又要靠这个集合
     * 判断"这条该不该加已撤回标记"。
     */
    private static final java.util.LinkedHashMap<String, String> RECALLED =
            new java.util.LinkedHashMap<String, String>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, String> eldest) {
                    // 只留最近 200 条：再多也没有回溯价值，还会占内存。
                    return size() > 200;
                }
            };

    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /**
     * 极速版插件链的排查钩子开关。
     *
     * <p>这些钩子（ClassLoader#loadClass、BaseDexClassLoader 构造器、插件 apk 全量扫描、
     * Message 构造追踪）是为了查「极速版骰子为什么不生效」临时加的，每个类加载都要过一遍，
     * 真机上会把冷启动拖到一分半以上 —— 启动页一直等不到 MainActivity，看着就像卡死。
     *
     * <p>问题已经查清（走 getContent 改写那条路），这里默认关掉。
     * 以后要再查插件链，把它改成 true 即可，代码都还在。
     */
    private static final boolean PLUGIN_DEBUG = false;

    /** 撤回日志只打前几条，避免刷屏时把日志缓冲冲掉。 */
    private static final java.util.concurrent.atomic.AtomicInteger RECALL_LOGGED =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 骰子消息采样计数：只打印前若干条，避免刷屏。 */
    private static final java.util.concurrent.atomic.AtomicInteger SAMPLED =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 类不匹配诊断计数：只在前 20 条时记录，避免刷屏。 */
    private static final java.util.concurrent.atomic.AtomicInteger DIAG =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 上一次改写的原始 content 哈希与结果。
     *
     * <p>同一条骰子消息会被多个 hook 反复读到，靠这两个字段保证「只算一次」，
     * 否则长按选的点数会被后面几次读到面板默认值覆盖掉。
     */
    private static volatile int LAST_RAW_HASH;
    private static volatile String LAST_REWRITE;
    private static volatile long LAST_REWRITE_AT;

    /** getContent 被调用次数：用来确认钩子在极速版里到底活没活。 */
    private static final java.util.concurrent.atomic.AtomicInteger CONTENT_CALLS =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 骰子开关的 1 秒缓存。
     *
     * <p>这条判断要挂在 {@code Message#getContent} 钩子的最前面 —— 聊天页每渲染一条消息
     * 就会调用好几次，一次会话下来实测能到 50 万次。以前不管骰子开没开，都要往下走
     * 三趟字符串 contains（正文可能四五千字），再判一次 isSelf。
     * 这些「白干」全压在主线程上，返回键的 down/up 跟踪就被挤断了 ——
     * 表现就是「会话里返回点了没反应」。
     *
     * <p>骰子点数 0 表示「不指定、保持原样」，也就是这个功能没在用，直接放行。
     * 缓存 1 秒：面板里改完点数最迟 1 秒生效，人感觉不到。
     */
    private static volatile int sDiceValue;
    private static volatile long sDiceAt = -1L;

    private static boolean diceOff() {
        long now = System.currentTimeMillis();
        if (now - sDiceAt > 1000L) {
            sDiceValue = Config.diceValue();
            sDiceAt = now;
        }
        return sDiceValue == 0;
    }

    /** 自己发的骰子原文只打前几条（每行 1200 字，多了会冲掉日志）。 */
    private static final java.util.concurrent.atomic.AtomicInteger SELF_DICE_DUMP =
            new java.util.concurrent.atomic.AtomicInteger();

    private ChatTweaks() {
    }

    public static void install(XposedModule module, XposedModuleInterface.PackageReadyParam param) {
        final ClassLoader classLoader = param.getClassLoader();
        final String apkPath = param.getApplicationInfo().sourceDir;

        Thread worker = new Thread(() -> {
            if (!installAntiRecall(module, classLoader)) {
                Logs.error("防撤回安装失败");
            }
            installDice(module, classLoader, apkPath);
        }, "doudi-chat");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean installAntiRecall(XposedModule module, ClassLoader classLoader) {
        try {
            Class<?> messageClass = MessageClass.find(classLoader);
            if (messageClass == null) {
                Logs.error("防撤回：没找到 Message 模型类");
                return false;
            }
            Method isRecalled = messageClass.getDeclaredMethod("isRecalled");
            isRecalled.setAccessible(true);
            sIsRecalled = isRecalled;
            // 必须在这里初始化，不能指望 installDice 里那次赋值：
            // 两个方法是同一个线程里先后执行的，防撤回先跑，
            // 那时 getContent 还是 null，下面的"内容还在不在"校验就会
            // 永远判定为空、直接放行 —— 表现就是防撤回完全不起作用。
            if (getContent == null) {
                try {
                    getContent = messageClass.getDeclaredMethod("getContent");
                    getContent.setAccessible(true);
                } catch (Throwable ignored) {
                    getContent = null;
                }
            }
            if (getMsgId == null) {
                getMsgId = findNoArg(messageClass, "getMsgId", "getMsgIdStr", "getUuid");
            }
            if (getCreatedTime == null) {
                getCreatedTime = findNoArg(messageClass,
                        "getCreatedTime", "getCreateTime", "getTimestamp", "getTime");
            }
            if (getCreatedTime == null && createdTimeField == null) {
                createdTimeField = findField(messageClass,
                        "createdAt", "createTime", "msgTime", "timestamp", "time");
            }
            if (getSender == null) {
                getSender = findNoArg(messageClass,
                        "getSender", "getSenderUid", "getFromUid", "getSenderId");
            }

            module.hook(isRecalled).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                if (!Config.antiRecall() || !Boolean.TRUE.equals(result)) {
                    return result;
                }
                Object message = chain.getThisObject();
                if (message == null) {
                    return result;
                }
                // 撤回之后宿主多半已经把 content 清空/替换成撤回占位。
                // 这时把 isRecalled 强制改回 false，下游会拿着空 content 当正常消息解析，
                // 聊天列表绑定阶段直接 NPE —— 这是"防撤回"类模块最常见的闪退原因。
                // 所以内容不在了就放行，只保留还能读到正文的那些。
                //
                // 这里不再区分"是不是自己发的"：以前放过自己的消息，
                // 结果自己撤回一条什么标记都没有，测功能时看着像没生效。
                Object content = null;
                if (getContent != null) {
                    try {
                        content = getContent.invoke(message);
                    } catch (Throwable ignored) {
                    }
                }
                if (!(content instanceof String) || ((String) content).isEmpty()) {
                    // 正文已经被宿主清空（现场表现：气泡变成 "Recall Content Hided"）。
                    // 这时不能把 isRecalled 改成 false —— 下游会拿空正文当正常消息解析、直接 NPE。
                    // 但**必须记下 id**：正文没了，红字角标还能靠 id 标上去，
                    // 否则用户看到的就是「防撤回失效、也没有任何提示」。
                    rememberRecalled(message, null);
                    return result;
                }
                if (RECALL_LOGGED.get() < 5) {
                    // 排查「撤回表情包显示英文」用：把类型和原始 content 打出来，
                    // 就能看出宿主拿到的到底是不是表情数据。
                    String type = "?";
                    try {
                        type = getMsgType == null ? "?" : String.valueOf(getMsgType.invoke(message));
                    } catch (Throwable ignored) {
                    }
                    Logs.trace("防撤回：type=" + type + " content=" + head((String) content));
                }
                // 消息保住了：记下 id 和正文，让角标层去对应那一行右下角写「用户已撤回」。
                rememberRecalled(message, (String) content);
                return Boolean.FALSE;
            });
            // 旧标记清理已经删除：它 hook 的是 Message#getContent，只为了把老版本
            // 拼进正文的「（用户已撤回）」抹掉 —— 收益极小，代价是会话页返回失录。
            // 2026-12-06 实测：hook getContent 这条链会让宿主返回键彻底失效
            // （按键收到了、onBackPressed 也走了，页面就是不动），
            // 而防撤回真正依赖的是 isRecalled，跟这个方法无关。
            // 聊天列表每次绑定都会问 msgType，正好当作"该重画角标了"的触发点：
            // 滚动复用、重新绑定、进页面都会经过这里。
            installBadgeTrigger(module, messageClass);
            // 光靠宿主回调不够：再起一个只在会话页跑的轮询，主动去问每行「撤回了吗」。
            RecallBadge.start();
            Logs.add("防撤回已挂接 Message#isRecalled，撤回消息右下角标注「用户已撤回」");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "防撤回失败", t);
            return false;
        }
    }

    /**
     * 角标触发：把聊天列表的"绑定"变成"重画角标"的时机。
     *
     * 选 getMsgType 是因为它由消息模型自己声明（不依赖混淆名），
     * 列表每绑一行就会问一次类型 —— 滚动、切页、重绑全都覆盖到。
     */
    private static void installBadgeTrigger(XposedModule module, Class<?> messageClass) {
        try {
            Method getType = messageClass.getDeclaredMethod("getMsgType");
            getType.setAccessible(true);
            module.hook(getType).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    // 没拦到过撤回时完全不扫，免得在信息流里白跑。
                    if (Config.antiRecall() && hasRecalled()) {
                        RecallBadge.requestScan(200L);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
        } catch (Throwable t) {
            Log.w(TAG, "角标触发挂接失败 " + t);
        }
    }

    /**
     * 剥掉正文里的历史标记，返回 null 表示"没改"。
     *
     * 只做字符串替换，不解析 JSON：老标记一定在 text 字段里，
     * 直接换掉比解析再序列化安全（序列化会改变转义方式，可能弄坏消息）。
     */
    private static String stripLegacyTag(String raw) {
        if (raw == null || raw.indexOf("已撤回") < 0) {
            return null;
        }
        String cleaned = raw;
        for (String tag : LEGACY_TAGS) {
            cleaned = cleaned.replace(tag, "");
        }
        cleaned = cleaned.replace("\u200b", "");
        return cleaned.equals(raw) ? null : cleaned;
    }

    /**
     * 记下一条被撤回的消息。
     *
     * 为什么必须去重：isRecalled 在列表每次绑定都会调用，
     * 同一条消息一屏内可能被问十几次，不去重就会反复触发扫描。
     */
    private static void rememberRecalled(Object message, String content) {
        String id = msgIdOf(message);
        // 除了 id，还要存正文：这个版本的列表行拿不到消息对象（现场日志 消息行=0），
        // 角标只能靠「屏幕上这段文字」反查气泡，正文就是唯一的锚点。
        String text = textFromContent(content);
        boolean first;
        synchronized (RECALLED) {
            first = !RECALLED.containsKey(id);
            RECALLED.put(id, text == null ? "" : text);
        }
        if (!first) {
            return;
        }
        if (RECALL_LOGGED.getAndIncrement() < 5) {
            // 只进 logcat：确认这条撤回的发送者和时间，排查"角标没出现"时用。
            Logs.trace("防撤回：id=" + id + " uid=" + senderOf(message)
                    + " 时间=" + msgTimeOf(message));
        }
        // 列表重绑、滚动复用都会把角标抹掉，这里补几次扫描重新画上。
        RecallBadge.requestBurst();
    }

    private static String senderOf(Object message) {
        Method getter = getSender;
        if (getter == null || message == null) {
            return null;
        }
        try {
            Object value = getter.invoke(message);
            if (value instanceof Number) {
                long uid = ((Number) value).longValue();
                return uid > 0 ? String.valueOf(uid) : null;
            }
            if (value instanceof String && !((String) value).isEmpty()) {
                return (String) value;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 消息创建时间（毫秒）。拿不到返回 -1。
     *
     * 抖音不同版本可能存秒或毫秒，按数量级判断：10 位是秒，13 位是毫秒。
     */
    private static long msgTimeOf(Object message) {
        if (message == null) {
            return -1L;
        }
        long raw = -1L;
        Method getter = getCreatedTime;
        if (getter != null) {
            try {
                Object value = getter.invoke(message);
                if (value instanceof Number) {
                    raw = ((Number) value).longValue();
                }
            } catch (Throwable ignored) {
            }
        }
        if (raw <= 0) {
            java.lang.reflect.Field field = createdTimeField;
            if (field != null) {
                try {
                    Object value = field.get(message);
                    if (value instanceof Number) {
                        raw = ((Number) value).longValue();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (raw <= 0) {
            return -1L;
        }
        // 抖音不同版本可能存秒或毫秒，按数量级判断：10 位是秒，13 位是毫秒。
        return raw < 100_000_000_000L ? raw * 1000L : raw;
    }

    /** 有没有拦到过撤回。角标扫描拿它当总开关，没拦到就完全不扫。 */
    static boolean hasRecalled() {
        synchronized (RECALLED) {
            return !RECALLED.isEmpty();
        }
    }

    /**
     * 从消息正文里抽出人能看见的那段文字。
     *
     * <p>这个版本的 content 是一段 JSON：{@code {"type":0,...,"text":"Xxw",...}}，
     * 也见过直接是纯文本的老格式。不做完整 JSON 解析 —— 正文里可能带表情、
     * 转义和嵌套结构，手写解析器出错概率比正则高，而这里只需要一个「锚点字符串」。
     */
    static String textFromContent(String content) {
        if (content == null) {
            return null;
        }
        String raw = content.trim();
        if (raw.isEmpty()) {
            return null;
        }
        int at = raw.indexOf("\"text\":\"");
        if (at < 0) {
            // 纯文本消息：整段就是正文。
            return raw.length() <= 120 ? raw : raw.substring(0, 120);
        }
        StringBuilder out = new StringBuilder();
        for (int i = at + 8; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\') {
                // 跳过转义：双引号、反斜杠、换行这类都只取本体，反正只用来比对。
                if (i + 1 < raw.length()) {
                    char next = raw.charAt(++i);
                    if (next == 'n' || next == 't' || next == 'r') {
                        out.append(' ');
                    } else if (next != 'u') {
                        out.append(next);
                    }
                }
                continue;
            }
            if (c == '"') {
                break;
            }
            out.append(c);
        }
        String text = out.toString().trim();
        return text.isEmpty() ? null : text;
    }

    /** 已撤回消息的正文快照，角标层用它在屏幕上反查气泡。 */
    static String[] recalledTexts() {
        synchronized (RECALLED) {
            java.util.ArrayList<String> out = new java.util.ArrayList<>(RECALLED.size());
            for (String text : RECALLED.values()) {
                if (text != null && !text.isEmpty()) {
                    out.add(text);
                }
            }
            return out.toArray(new String[0]);
        }
    }

    /**
     * 主动问一条消息「你有没有被撤回」。
     *
     * <p>调的是宿主原始的 isRecalled，会经过我们自己的钩子，于是「记录 id + 请求重画角标」
     * 这套副作用照样发生 —— 不必依赖宿主什么时候才愿意主动调用这个方法。
     * 实测撤回发生后宿主并不一定会回头问一遍，光等钩子触发就会一条红字都看不到。
     */
    static void probeRecalled(Object message) {
        Method method = sIsRecalled;
        if (method == null || message == null) {
            return;
        }
        try {
            method.invoke(message);
        } catch (Throwable ignored) {
        }
    }

    static boolean isRecalledId(String id) {
        if (id == null) {
            return false;
        }
        synchronized (RECALLED) {
            return RECALLED.containsKey(id);
        }
    }

    /**
     * 消息 id。
     *
     * 拿不到就退回对象身份哈希：列表复用时同一条消息的 Message 实例通常是同一个，
     * 足够支撑"同一条只提示一次"这个去重需求。
     */
    static String msgIdOf(Object message) {
        if (message == null) {
            return null;
        }
        if (getMsgId != null) {
            try {
                Object id = getMsgId.invoke(message);
                if (id != null) {
                    String text = String.valueOf(id);
                    if (!text.isEmpty() && !"0".equals(text)) {
                        return text;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return "obj:" + System.identityHashCode(message);
    }

    private static Method findNoArg(Class<?> type, String... names) {
        for (String name : names) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (Throwable ignored) {
                // 试下一个候选名。
            }
        }
        return null;
    }

    private static java.lang.reflect.Field findField(Class<?> type, String... names) {
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (String name : names) {
                try {
                    java.lang.reflect.Field field = current.getDeclaredField(name);
                    field.setAccessible(true);
                    return field;
                } catch (Throwable ignored) {
                    // 试下一个候选名。
                }
            }
        }
        return null;
    }

    private static void installDice(XposedModule module, ClassLoader classLoader, String apkPath) {
        // 先存一份模块引用：插件扫描要几十秒，期间用户可能已经在长按骰子，
        // 那时 tryInstallFor 里 module 还是 null 就直接返回了，白等一轮。
        sModule = module;
        try {
            if (!RedPacketHook.loadDexKitNative(module)) {
                Logs.error("自定义骰子：libdexkit.so 加载失败");
                return;
            }
            Class<?> messageClass = MessageClass.find(classLoader);
            setContent = messageClass.getDeclaredMethod("setContent", String.class);
            setContent.setAccessible(true);
            getContent = messageClass.getDeclaredMethod("getContent");
            getContent.setAccessible(true);
            getMsgType = messageClass.getDeclaredMethod("getMsgType");
            getMsgType.setAccessible(true);

            // 诊断：所有消息都会走 getMsgType，这里把带「骰」字的消息原样打出来，
            // 用来确认抖音当前版本骰子消息的真实 msgType 和 content 结构。
            if (PLUGIN_DEBUG) {
                installMessageSampler(module, getMsgType);
            }

            MethodDataList candidates = DexKit.findMethod(apkPath, new FindMethod()
                    .matcher(new MethodMatcher().usingStrings(SEND_MARKERS)));
            int hooked = 0;
            for (int i = 0; i < candidates.size(); i++) {
                MethodData data = (MethodData) candidates.get(i);
                Class<?> owner;
                try {
                    owner = Class.forName(data.getDeclaredClassName(), false, classLoader);
                } catch (Throwable t) {
                    continue;
                }
                java.util.List<Method> exact = new java.util.ArrayList<>();
                java.util.List<Method> loose = new java.util.ArrayList<>();
                for (Method step : owner.getDeclaredMethods()) {
                    // 不再限定方法名：极速版可能走的是同一个类的另一个重载。
                    // 判据只保留「首参是 Message、实例方法、返回 void」。
                    if (step.getParameterCount() < 1) {
                        continue;
                    }
                    // 用 isAssignableFrom 而不是 !=：抖音是多 ClassLoader，
                    // 同一个 Message 类可能被不同 loader 加载，身份比较会全部失配、一个都挂不上。
                    if (!messageClass.isAssignableFrom(step.getParameterTypes()[0])) {
                        continue;
                    }
                    if (!Modifier.isStatic(step.getModifiers()) && step.getReturnType() == void.class) {
                        exact.add(step);        // 发送步骤的标准形态：实例方法 + 返回 void
                    } else if (Modifier.isStatic(step.getModifiers())
                            && step.getParameterCount() == 1) {
                        loose.add(step);        // 备选：静态转换方法，只在找不到标准形态时用
                    }
                }
                // 优先只挂标准形态。静态方法常是"接收/解析"路径，
                // 挂上去会把对方发来的骰子也按本地设置改写 —— 不该改的也改了。
                java.util.List<Method> targets = exact.isEmpty() ? loose : exact;
                for (Method step : targets) {
                    step.setAccessible(true);
                    final String stepName = owner.getName() + "#" + step.getName()
                            + "/" + step.getParameterCount() + "参";
                    module.hook(step).intercept((XposedInterface.Chain chain) -> {
                        try {
                            rewriteDice(chain.getArg(0));
                        } catch (Throwable t) {
                            Log.w(TAG, "骰子改写失败 " + t);
                        }
                        return chain.proceed();
                    });
                    hooked++;
                    Logs.add("骰子挂接 " + stepName + (exact.isEmpty() ? "（备选路径）" : ""));
                }
            }
            Logs.add(hooked > 0
                    ? ("自定义骰子已挂接 " + hooked + " 个发送步骤，当前点数=" + Config.diceValue())
                    : "自定义骰子：没找到发送步骤");

            // 极速版真正的那条链：IM 是插件，发送步骤在插件 apk 里。
            // 宿主 apk 里那份同名类只是壳，发送时根本不用它。
            // 排查结束，默认关闭：插件全量扫描 + loadClass 全局钩子会把启动拖到一分多钟。
            if (PLUGIN_DEBUG) {
                installPluginDiceHooks(module, apkPath);
            }

            // 诊断：把 Message 的方法表打出来。
            // 极速版两条兜底（getContent / setContent）都没被调用过，说明它取内容用的是
            // 别的方法名 —— 不看一眼方法表就只能瞎猜。
            if (PLUGIN_DEBUG) {
                dumpMessageMethods(classLoader, messageClass);
            }

            // 诊断：发骰子时到底构造了哪个消息对象。
            // 如果连构造器都没被触发，说明极速版用的是另一套消息模型（或另一个
            // ClassLoader 加载的同名类），继续在 getContent 上打转就是白费劲。
            if (PLUGIN_DEBUG) {
                installMessageConstructorTrace(module, messageClass);
            }

            // 关键：监听 Message 类的加载。
            // 极速版的 IM 是插件化的，同一个 com.bytedance.im.core.model.Message
            // 可能被两个 ClassLoader 各加载一份 —— 挂在 A 上的钩子对 B 的实例完全不生效，
            // 表现就是「钩子显示已挂接，实际一次都不触发」。谁加载出来就挂谁。
            if (PLUGIN_DEBUG) {
                installMessageClassWatcher(module);
                installDexWatcher(module);
            }

            // 再挂一层兜底：直接改 getContent() 的返回值。
            installDiceContentHook(module, getContent, classLoader);

            // 极速版专用：写入时改写。
            // 极速版发送骰子不经过正式版那条「发送步骤」，也不读 getContent()
            // （日志里 getContent 钩子的心跳从来没涨过），它是在构造消息时把模板
            // content 写进去的 —— 那就只能在这个写入点上拦。
            installDiceSetContentHook(module, setContent, "包装 setContent");
            try {
                Class<?> sdkMessage = Class.forName(
                        "com.bytedance.im.core.model.Message", false, classLoader);
                Method sdkSetContent = sdkMessage.getDeclaredMethod("setContent", String.class);
                sdkSetContent.setAccessible(true);
                installDiceSetContentHook(module, sdkSetContent, "SDK setContent");
            } catch (Throwable t) {
                Logs.add("骰子写入兜底：SDK setContent 取不到 "
                        + t.getClass().getSimpleName());
            }
        } catch (Throwable t) {
            Log.e(TAG, "骰子安装失败", t);
            Logs.error("自定义骰子安装失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 兜底注入点：改 {@code Message.getContent()} 的返回值。
     *
     * <p>为什么要多这一层：正式版发骰子会经过「发送步骤」（{@code LIZIZ/5参} 那类方法），
     * 但极速版不走那条路 —— 日志里 hook 明明挂上了
     * （{@code 骰子挂接 X.0Xd2#LIZIZ/5参}），实际发骰子时一次都没被调用，
     * 所以改写永远不生效。{@code getContent} 是发送和渲染都必经的地方，两版通用。
     *
     * <p>三条限制，避免误伤：
     * <ol>
     *   <li>只处理自己发的消息（isSelf），不改对方发来的骰子；</li>
     *   <li>先看长度和关键字，绝大多数消息在字符串比较这一步就返回，开销可忽略；</li>
     *   <li>点数没设置（0）时完全不介入。</li>
     * </ol>
     */
    /**
     * 骰子改写要不要挂 {@code Message#getContent}。
     *
     * <p><b>默认关闭，且必须保持关闭。</b>实测这一条钩子在会话页每秒被调几十万次
     * （日志：{@code 骰子诊断[包装 Message]：getContent 已调用 5300000 次}），
     * 代价有三层：
     * <ol>
     *   <li>主线程被拖慢，列表绑定卡顿；</li>
     *   <li>它是 {@code getContent} 注入点 —— 2026-12-06 的对照实验证明，
     *       这个注入点正是「会话页返回键失灵」的直接原因；</li>
     *   <li>改写会让撤回消息的正文读不到原文，连带影响防撤回角标。</li>
     * </ol>
     * 主版抖音的骰子改写另有三个注入点（发送步骤 / setContent / 分发器），
     * 不依赖这一条；极速版要再查时，改成 {@code true} 单独验证。
     */
    private static final boolean DICE_CONTENT_HOOK = false;

    /**
     * 极速版是否允许挂 {@code getContent} 改写骰子。
     *
     * <p>主版一律不挂：那个注入点是会话页返回键的死穴。
     * 极速版单独放行 —— 它的会话返回链路和主版不同（历史实测未受影响），
     * 而骰子改写只有这条路在极速版上真的会被调用。
     * 若极速版也出现返回失灵，把这里改成 {@code false} 即可。
     */
    private static boolean diceContentHookOn() {
        if (DICE_CONTENT_HOOK) {
            return true;
        }
        String host = com.doudi.module.DouDiModule.hostPackage();
        return host != null && host.endsWith(".lite");
    }

    private static void installDiceContentHook(XposedModule module, Method contentMethod,
                                               ClassLoader loader) {
        if (!diceContentHookOn()) {
            Logs.add("骰子内容改写：主版已停用 getContent 钩子（返回键死穴），仅极速版启用");
            return;
        }
        // 先挂 SDK 里那个真正的 Message。
        // MessageClass.find() 认回来的是抖音自己那层包装，而发送链路上流转的是
        // com.bytedance.im.core.model.Message（SDK 类，未混淆，两版同名）——
        // 前面挂在包装类上的 hook 在极速版一次都没触发，就是差在这一层。
        try {
            Class<?> sdkMessage = Class.forName(
                    "com.bytedance.im.core.model.Message", false, loader);
            Method sdkGetContent = sdkMessage.getDeclaredMethod("getContent");
            sdkGetContent.setAccessible(true);
            hookContentMethod(module, sdkGetContent, "SDK Message");
        } catch (Throwable t) {
            Logs.add("骰子内容兜底：SDK Message 取不到 "
                    + t.getClass().getSimpleName());
        }
        hookContentMethod(module, contentMethod, "包装 Message");
    }

    /** 已经挂过钩的 Message 类（多 ClassLoader 会有多份）。 */
    private static final java.util.Set<Class<?>> HOOKED_MESSAGE_CLASSES =
            java.util.Collections.synchronizedSet(
                    new java.util.LinkedHashSet<Class<?>>());

    /** 插件 apk 里「发送步骤」的类名 → 方法名。 */
    private static final java.util.Map<String, java.util.Set<String>> PLUGIN_SENDERS =
            java.util.Collections.synchronizedMap(
                    new java.util.HashMap<String, java.util.Set<String>>());

    /** 模块实例，供 UI 侧回调时挂插件类用。 */
    private static volatile XposedModule sModule;

    /**
     * 由消息分发器（MessageRouter）在每条消息上调用一次：如果是自己刚发的骰子，就地改写。
     *
     * <p>为什么借分发器这条路：极速版里骰子自己的三个注入点全都静默不触发
     * （getContent / setContent / 发送步骤），但 MessageRouter 挂在同一个
     * {@code Message#getMsgType} 上的钩子是确实在跑的（红包消息能收到）。
     * 同一个方法上重复挂钩子会被忽略，所以直接复用那条已经在跑的链。
     *
     * @return 是否改写过
     */
    /** 防重入：改写函数可能被同一个钩子间接再调一次（比如读 getMsgType 又触发钩子）。 */
    private static final ThreadLocal<Boolean> IN_DICE = new ThreadLocal<>();

    public static boolean tryRewriteDice(Object message) {
        if (message == null) {
            return false;
        }
        if (DicePicker.peekPending() <= 0) {
            // 没选点时也要采样：极速版骰子的 content 结构和正式版完全不一样，
            // 不先把真实结构打出来，改写就永远是在猜。
            // 只采前若干个不同的表情名，采够就彻底不动了（不拖慢聊天页）。
            if (Config.debugLog() && SEEN_NAMES.size() < SAMPLE_LIMIT) {
                sampleContent(message);
            }
            return false;
        }
        if (Boolean.TRUE.equals(IN_DICE.get())) {
            return false;
        }
        IN_DICE.set(Boolean.TRUE);
        try {
            Class<?> type = message.getClass();
            Method getRaw = methodOf(type, "getContent");
            Method setRaw = methodOf(type, "setContent", String.class);
            if (getRaw == null || setRaw == null) {
                return false;
            }
            Object rawValue = getRaw.invoke(message);
            if (!(rawValue instanceof String)) {
                return false;
            }
            String raw = (String) rawValue;
            if (raw.length() >= 4000
                    || !(raw.contains("骰") || raw.contains("dice") || raw.contains("507"))) {
                if (DICE_SEEN.getAndIncrement() < 8) {
                    Logs.add("骰子诊断：有选中点数但这条不是骰子 content=" + head(raw));
                }
                return false;
            }
            String rewritten = rewriteDiceContent(raw);
            if (rewritten == null) {
                return false;
            }
            setRaw.invoke(message, rewritten);
            Logs.add("骰子改写通道=分发器 实例=" + type.getSimpleName());
            return true;
        } catch (Throwable t) {
            // InvocationTargetException 只说明「被调的方法自己抛了」，真因在 cause 里，
            // 不打出来就只能瞎猜（这一条曾经浪费了很久）。
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            if (DICE_FAILED.getAndIncrement() < 4) {
                Logs.add("骰子分发器改写失败 " + cause.getClass().getSimpleName()
                        + " msg=" + cause.getMessage()
                        + " 实例=" + message.getClass().getName());
            }
            return false;
        } finally {
            IN_DICE.remove();
        }
    }

    /** 「display_name 不是骰」的诊断打印次数：这条以前刷屏，限 3 次。 */
    /** 「骰子原文 dump」次数：抓一条真实结构就够，限 4 次防刷屏。 */
    private static final java.util.concurrent.atomic.AtomicInteger DICE_RAW_DUMP =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 已经 dump 过的表情名：每个名字只打一次完整 content。 */
    private static final java.util.Set<String> SEEN_NAMES =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

    private static final java.util.concurrent.atomic.AtomicInteger DICE_NAME_DUMP =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 采样上限：不同表情名最多记这么多个，够用且不会一直占用热路径。 */
    private static final int SAMPLE_LIMIT = 12;
    /** 采样总次数上限：超过就完全放弃采样（防止列表疯狂刷新时反复 JSON 解析）。 */
    private static final java.util.concurrent.atomic.AtomicInteger SAMPLE_CALLS =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 把一条消息的 content 结构打出来。
     *
     * <p>极速版的表情消息和正式版不是一套模型：实测 {@code aweType} 同样是 507，
     * 但没有 {@code potential_static_url_list}，六个点数的图根本没挂在消息上。
     * 所以必须先看清骰子消息靠什么字段区分点数，才谈得上改写。
     */
    private static void sampleContent(Object message) {
        // 采样必须极省：getMsgType 是聊天页每渲染一个气泡就调一次的热路径。
        // 反射 + JSON 解析放在这里，滑动和点击都会被拖慢，
        // 用户感受到的就是「点骰子没反应」。24 条足够看清结构。
        if (SAMPLE_CALLS.getAndIncrement() > 24) {
            return;
        }
        try {
            Method getRaw = methodOf(message.getClass(), "getContent");
            if (getRaw == null) {
                return;
            }
            Object value = getRaw.invoke(message);
            if (!(value instanceof String)) {
                return;
            }
            String raw = (String) value;
            if (raw.length() < 20 || raw.length() > 4000) {
                return;
            }
            // 只关心表情类：骰子本身也是 aweType=507 的表情消息。
            // 之前卡「必须有 display_name」，结果骰子一条都没采到 —— 说明骰子的
            // display_name 可能是空串，用名字做判据就把最关键的那条漏掉了。
            if (!raw.contains("aweType")) {
                return;
            }
            org.json.JSONObject content = new org.json.JSONObject(raw);
            String name = content.optString("display_name", "");
            // 去重键用名字 + url 尾部：同名表情不同点数 url 不同，能区分开。
            String urlTail = "";
            org.json.JSONObject urlObj = content.optJSONObject("url");
            if (urlObj != null) {
                String uri = urlObj.optString("uri", "");
                urlTail = uri.length() > 40 ? uri.substring(uri.length() - 40) : uri;
            }
            String key = name + "|" + urlTail;
            if (SEEN_NAMES.size() >= SAMPLE_LIMIT || !SEEN_NAMES.add(key)) {
                return;
            }
            Logs.add("骰子结构样本[" + SEEN_NAMES.size() + "] name=" + name
                    + " aweType=" + content.optLong("aweType", 0L)
                    + " sticker=" + content.optInt("sticker_type", -1)
                    + " emoji_type=" + content.optString("emoji_type", "")
                    + " len=" + raw.length() + " = "
                    + (raw.length() <= 1500 ? raw : raw.substring(0, 1500) + "…"));
        } catch (Throwable ignored) {
        }
    }

    /** 改写日志条数：一次发送会读多次 content，不限制会刷屏。 */
    private static final java.util.concurrent.atomic.AtomicInteger REWRITE_LOG =
            new java.util.concurrent.atomic.AtomicInteger();

    private static final java.util.concurrent.atomic.AtomicInteger DICE_FAILED =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 分发器通道的诊断计数（只记前几条，避免刷屏）。 */
    private static final java.util.concurrent.atomic.AtomicInteger DICE_SEEN =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 用一个 ClassLoader 试着加载插件里的发送步骤类并挂上钩子。
     *
     * <p>为什么从 UI 侧传 loader 进来：极速版的聊天界面本身就来自 IM 插件，
     * 表情面板里的骰子 View 的 classLoader 就是插件 loader —— 这是进程里最容易
     * 拿到的「活着的」插件 ClassLoader，比 hook ClassLoader#loadClass 可靠得多
     * （后者在 boot class 上经常挂不住，还不报错）。
     */
    /**
     * 记住最后一个「不是 BootClassLoader」的 loader。
     *
     * <p>插件 apk 要用 DexKit 扫十几秒，而用户点骰子时 loader 是现成的 ——
     * 但扫描完成那一刻没有人再点骰子，两者永远碰不上。
     * 把 loader 缓存下来，扫描一结束就立刻用它补挂。
     */
    private static volatile ClassLoader sPluginLoader;

    /** 外部（视图树扫描）记下插件 loader。 */
    public static void noteLoader(ClassLoader loader) {
        if (loader == null) {
            return;
        }
        String name = loader.getClass().getSimpleName();
        if ("BootClassLoader".equals(name) || "PathClassLoader".equals(name)) {
            return;
        }
        sPluginLoader = loader;
    }

    public static void tryInstallFor(ClassLoader loader) {
        XposedModule module = sModule;
        if (loader != null && !"BootClassLoader".equals(loader.getClass().getSimpleName())) {
            sPluginLoader = loader;
        }
        if (LOADER_LOGGED.get() < 20) {
            LOADER_LOGGED.incrementAndGet();
            Logs.add("骰子诊断：tryInstall 进入 module=" + (module != null)
                    + " loader=" + (loader == null ? "null" : loader.getClass().getSimpleName())
                    + " 候选=" + PLUGIN_SENDERS.size());
        }
        if (module == null || loader == null || PLUGIN_SENDERS.isEmpty()) {
            return;
        }
        for (String name : PLUGIN_SENDERS.keySet()) {
            try {
                Class<?> type = Class.forName(name, false, loader);
                if (HOOK_LOG.getAndIncrement() < 20) {
                    Logs.add("骰子诊断：类加载成功 " + name + " loader="
                            + (type.getClassLoader() == null ? "boot"
                            : type.getClassLoader().getClass().getName()));
                }
                hookPluginSender(module, type);
            } catch (Throwable t) {
                if (HOOK_LOG.getAndIncrement() < 20) {
                    Logs.add("骰子诊断：类加载失败 " + name + " "
                            + t.getClass().getSimpleName());
                }
            }
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger LOADER_LOGGED =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 「类加载成功/失败」单独计数：它和「进入」不是同一件事，共用一个计数器会被吃掉。 */
    private static final java.util.concurrent.atomic.AtomicInteger HOOK_LOG =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 对插件 apk 重新扫一遍发送步骤，并等着它被加载时挂上去。
     *
     * <p>为什么必须这么绕：极速版的聊天在 {@code com.ss.android.ugc.aweme.im.biz.plugin}
     * 这个插件里（进程 maps 里能看到 base-1.apk），插件自带一份 IM SDK。宿主 apk 里
     * 也有同名类，但发送时用的是插件那份 —— 挂在宿主类上的钩子一次都不会触发，
     * 这就是「钩子显示已挂接、实际毫无效果」的真正原因。
     *
     * <p>插件类在 app 启动时不会全部加载，要等进聊天页才按需加载，所以这里只登记
     * 「哪些类、哪些方法该挂」，真正挂接放在 loadClass 回调里做。
     */
    private static void installPluginDiceHooks(XposedModule module, String hostApk) {
        sModule = module;
        try {
            String pkg = currentPackage();
            if (pkg == null) {
                Logs.add("骰子诊断：插件扫描跳过（拿不到包名）");
                return;
            }
            java.io.File plugins = new java.io.File(
                    "/data/data/" + pkg + "/files/plugins");
            java.io.File[] dirs = plugins.listFiles();
            if (dirs == null) {
                Logs.add("骰子诊断：插件目录读不到 " + plugins);
                return;
            }
            int scanned = 0;
            for (java.io.File dir : dirs) {
                // IM 插件名字里带 im；其它插件（直播/商城）跟骰子无关，跳过省时间。
                // 只扫 im.biz 这一个：电商客服 im、生活服务 im 跟聊天骰子无关，
                // 每多扫一个大 apk 就要多等十几秒，用户按下骰子时钩子还没挂上。
                String pluginName = dir.getName().toLowerCase(java.util.Locale.ROOT);
                if (!pluginName.contains("im.biz") && !pluginName.contains("im.plugin")) {
                    continue;
                }
                for (java.io.File apk : findPluginApks(dir)) {
                    scanned++;
                    collectSenders(apk.getAbsolutePath());
                }
            }
            Logs.add("骰子诊断：插件 apk 扫描 " + scanned + " 个，发送步骤候选类 "
                    + PLUGIN_SENDERS.size() + " 个");
            for (java.util.Map.Entry<String, java.util.Set<String>> entry : PLUGIN_SENDERS.entrySet()) {
                Logs.add("骰子诊断：候选 " + entry.getKey() + " 方法=" + entry.getValue());
            }
            if (PLUGIN_SENDERS.isEmpty()) {
                return;
            }
            installPluginClassWatcher(module);
            // 扫完了立刻补挂：用缓存的插件 loader（点骰子时抓到的 DyMiraClassLoader）。
            // 以前只走 DicePicker.retryInstall()，它依赖「当前有骰子 View」——
            // 用户不在表情面板时 anchor 为 null，补挂就直接放弃了。
            ClassLoader cached = sPluginLoader;
            Logs.add("骰子诊断：扫描完成，用缓存 loader 补挂 = "
                    + (cached == null ? "null" : cached.getClass().getSimpleName()));
            if (cached != null) {
                tryInstallFor(cached);
            }
            // 再从视图树找一次（有骰子 View 时能拿到更准的 loader）。
            DicePicker.retryInstall();
        } catch (Throwable t) {
            Logs.add("骰子诊断：插件扫描失败 " + t.getClass().getSimpleName());
        }
    }

    /** 插件目录是 version-xxx/apk/base-1.apk 这种结构，取最里层那个 apk。 */
    private static java.util.List<java.io.File> findPluginApks(java.io.File versionDir) {
        java.util.List<java.io.File> result = new java.util.ArrayList<>();
        java.io.File[] versions = versionDir.listFiles();
        if (versions == null) {
            return result;
        }
        for (java.io.File version : versions) {
            java.io.File apkDir = new java.io.File(version, "apk");
            java.io.File[] apks = apkDir.listFiles();
            if (apks == null) {
                continue;
            }
            for (java.io.File apk : apks) {
                if (apk.getName().endsWith(".apk")) {
                    result.add(apk);
                }
            }
        }
        return result;
    }

    /** 用 DexKit 扫一个 apk，把「引用了发送步骤特征串」的类/方法记下来。 */
    private static void collectSenders(String apkPath) {
        try {
            MethodDataList list = DexKit.findMethod(apkPath, new FindMethod()
                    .matcher(new MethodMatcher().usingStrings(SEND_MARKERS)));
            for (int i = 0; i < list.size(); i++) {
                MethodData data = (MethodData) list.get(i);
                String owner = data.getDeclaredClassName();
                java.util.Set<String> methods = PLUGIN_SENDERS.get(owner);
                if (methods == null) {
                    methods = new java.util.HashSet<>();
                    PLUGIN_SENDERS.put(owner, methods);
                }
                methods.add(data.getName());
            }
        } catch (Throwable t) {
            Logs.add("骰子诊断：扫插件失败 " + t.getClass().getSimpleName());
        }
    }

    /** 等插件类加载出来再挂。 */
    private static void installPluginClassWatcher(XposedModule module) {
        // 两个重载都挂：不同 ROM/ART 版本上，插件框架可能只走其中一个。
        final java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();
        boolean any = false;
        any |= hookLoadClass(module, "loadClass", new Class<?>[]{String.class}, calls);
        any |= hookLoadClass(module, "loadClass",
                new Class<?>[]{String.class, boolean.class}, calls);
        Logs.add("骰子诊断：插件类加载监听" + (any ? "已挂接" : "挂接失败"));
    }

    private static boolean hookLoadClass(XposedModule module, String name,
                                         Class<?>[] params,
                                         final java.util.concurrent.atomic.AtomicInteger calls) {
        try {
            Method loadClass = ClassLoader.class.getDeclaredMethod(name, params);
            loadClass.setAccessible(true);
            module.hook(loadClass).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    int n = calls.incrementAndGet();
                    if (n % 3000 == 0) {
                        Logs.add("骰子诊断：loadClass 已调用 " + n + " 次");
                    }
                    if (result instanceof Class) {
                        Class<?> type = (Class<?>) result;
                        if (PLUGIN_SENDERS.containsKey(type.getName())) {
                            hookPluginSender(module, type);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            return true;
        } catch (Throwable t) {
            Logs.add("骰子诊断：loadClass/" + params.length + " 挂接失败 "
                    + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 把插件类里登记过的方法挂上改写（幂等）。 */
    private static void hookPluginSender(XposedModule module, Class<?> type) {
        if (!HOOKED_MESSAGE_CLASSES.add(type)) {
            return;
        }
        java.util.Set<String> names = PLUGIN_SENDERS.get(type.getName());
        int count = 0;
        for (Method method : type.getDeclaredMethods()) {
            if (names == null || !names.contains(method.getName())) {
                continue;
            }
            if (method.getParameterCount() < 1 || method.getReturnType() != void.class) {
                continue;
            }
            try {
                method.setAccessible(true);
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    try {
                        rewriteDice(chain.getArg(0));
                    } catch (Throwable t) {
                        Log.w(TAG, "插件骰子改写失败 " + t);
                    }
                    return chain.proceed();
                });
                count++;
            } catch (Throwable ignored) {
            }
        }
        Logs.add("骰子诊断：插件发送步骤已挂接 " + type.getName() + " 共 " + count + " 个");
    }

    /** 当前宿主包名（模块跑在宿主进程里，拿 ActivityThread 的 Application 最稳）。 */
    private static String currentPackage() {
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Object app = thread.getMethod("currentApplication").invoke(null);
            if (app instanceof android.content.Context) {
                return ((android.content.Context) app).getPackageName();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 监听插件 dex 的加载，打印路径。
     *
     * <p>极速版把 IM 做成了插件（独立 dex/apk），DexKit 扫宿主 apk 根本扫不到它，
     * 所以「骰子挂接 X.0Xd2」那个钩子挂在宿主同名类上，发送时用插件里的那份，
     * 自然一次都不触发。先把插件 dex 的路径打出来，才能对它重新扫一遍。
     */
    private static void installDexWatcher(XposedModule module) {
        try {
            java.lang.reflect.Constructor<?> ctor = Class.forName("dalvik.system.BaseDexClassLoader")
                    .getDeclaredConstructor(String.class, java.io.File.class,
                            String.class, ClassLoader.class);
            module.hook(ctor).intercept((XposedInterface.Chain chain) -> {
                try {
                    Object path = chain.getArg(0);
                    if (path instanceof String) {
                        String text = ((String) path).toLowerCase(java.util.Locale.ROOT);
                        if (text.contains("aweme") || text.contains("im") || text.contains("plugin")) {
                            Logs.add("骰子诊断：插件 dex " + shorten((String) path));
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            });
            Logs.add("骰子诊断：插件 dex 监听已挂接");
        } catch (Throwable t) {
            Logs.add("骰子诊断：插件 dex 监听失败 " + t.getClass().getSimpleName());
        }
    }

    /** 路径太长只留尾部，够认出是哪个插件就行。 */
    private static String shorten(String path) {
        if (path == null) {
            return "";
        }
        return path.length() <= 120 ? path : "…" + path.substring(path.length() - 120);
    }

    /**
     * 监听 {@code Message} 类的加载，每加载出一份就挂一份钩子。
     *
     * <p>这是极速版的症结所在：它把 IM 做成了插件，宿主 ClassLoader 里那份 Message
     * 是「壳」，真正收发消息用的是插件 ClassLoader 里那份同名类。在宿主那份上挂
     * getContent / setContent，永远等不到调用 —— 日志里钩子显示挂上了、心跳却一直是 0，
     * 就是这个原因。
     */
    private static void installMessageClassWatcher(XposedModule module) {
        try {
            Method loadClass = ClassLoader.class.getDeclaredMethod(
                    "loadClass", String.class, boolean.class);
            module.hook(loadClass).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    if (result instanceof Class) {
                        Class<?> type = (Class<?>) result;
                        if (MESSAGE_CLASS.equals(type.getName())) {
                            hookMessageClass(module, type);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("骰子诊断：Message 类加载监听已挂接");
        } catch (Throwable t) {
            Logs.add("骰子诊断：类加载监听挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /** 给一份具体的 Message 类挂上改写钩子（幂等）。 */
    private static void hookMessageClass(XposedModule module, Class<?> type) {
        if (!HOOKED_MESSAGE_CLASSES.add(type)) {
            return;
        }
        ClassLoader loader = type.getClassLoader();
        Logs.add("骰子诊断：发现 Message 类 实例=" + System.identityHashCode(type)
                + " loader=" + (loader == null ? "boot" : loader.getClass().getName()
                + '@' + System.identityHashCode(loader)));
        try {
            Method method = type.getDeclaredMethod("getContent");
            method.setAccessible(true);
            hookContentMethod(module, method, "插件类" + System.identityHashCode(type));
        } catch (Throwable ignored) {
        }
        try {
            Method method = type.getDeclaredMethod("setContent", String.class);
            method.setAccessible(true);
            installDiceSetContentHook(module, method, "插件类" + System.identityHashCode(type));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 采样 Message 的构造调用栈。
     *
     * <p>目的只有一个：看清极速版发骰子时是从哪个类创建消息的。拿到那一层类名，
     * 就知道该把改写挂在发送链的哪一环，而不是继续在 getContent 上试。
     */
    private static void installMessageConstructorTrace(XposedModule module, Class<?> messageClass) {
        if (messageClass == null) {
            return;
        }
        final java.util.concurrent.atomic.AtomicInteger traced =
                new java.util.concurrent.atomic.AtomicInteger();
        for (java.lang.reflect.Constructor<?> ctor : messageClass.getDeclaredConstructors()) {
            try {
                ctor.setAccessible(true);
                module.hook(ctor).intercept((XposedInterface.Chain chain) -> {
                    if (traced.get() < 6) {
                        traced.incrementAndGet();
                        Logs.add("骰子诊断：Message 构造 参数=" + ctor.getParameterCount()
                                + " 栈=" + stack(10));
                    }
                    return chain.proceed();
                });
            } catch (Throwable ignored) {
                // 构造器挂不上就算了，不影响其他功能。
            }
        }
    }

    /** 取当前线程调用栈的前若干层（跳过反射/hook 自身）。 */
    private static String stack(int depth) {
        StackTraceElement[] elements = Thread.currentThread().getStackTrace();
        StringBuilder builder = new StringBuilder();
        int added = 0;
        for (StackTraceElement element : elements) {
            String name = element.getClassName();
            if (name.startsWith("java.lang.Thread")
                    || name.startsWith("io.github.libxposed")
                    // 用运行时类名：这条日志辅助在 release 混淆后类名会变，
                    // 写死字符串会导致自己的栈帧过滤不掉（只影响日志可读性，但没必要留着）。
                    || name.startsWith(ChatTweaks.class.getName())) {
                continue;
            }
            builder.append(element.getClassName())
                    .append('#').append(element.getMethodName()).append(" > ");
            if (++added >= depth) {
                break;
            }
        }
        return builder.toString();
    }

    /**
     * 打印 Message 的方法表（方法名/参数个数），用来定位极速版真正的取值入口。
     *
     * <p>只打一次、每行一条，长度可控。看日志里有没有 {@code getContentByType}、
     * {@code getContentObj} 这类名字，就知道该挂哪儿。
     */
    private static void dumpMessageMethods(ClassLoader loader, Class<?> wrapper) {
        for (String name : new String[]{MESSAGE_CLASS, wrapper == null ? null : wrapper.getName()}) {
            if (name == null) {
                continue;
            }
            try {
                Class<?> type = Class.forName(name, false, loader);
                StringBuilder builder = new StringBuilder();
                for (Method method : type.getDeclaredMethods()) {
                    String simple = method.getName();
                    if (simple.startsWith("get") || simple.startsWith("set")
                            || simple.startsWith("content") || simple.contains("Content")) {
                        builder.append(simple).append('/')
                                .append(method.getParameterCount()).append(' ');
                    }
                }
                Logs.add("骰子诊断：Message 方法表[" + type.getSimpleName() + "] "
                        + builder);
            } catch (Throwable t) {
                Logs.add("骰子诊断：方法表取不到[" + name + "] "
                        + t.getClass().getSimpleName());
            }
        }
    }

    /**
     * 写入兜底：拦 {@code Message#setContent(String)}，把骰子 content 换成目标点数。
     *
     * <p>为什么极速版必须靠这一步：它没有正式版那条「发送步骤」，日志里也看不到
     * {@code getContent} 钩子被调用 —— 说明它既不经过拦截点，也不靠读取方法取内容，
     * 而是在构造消息时把模板 content 写进去。写入是发送前唯一的必经点。
     *
     * <p>只在「刚选完点数」（窗口内）才改写：收到别人骰子时 PENDING 是空的，
     * 不会把对方发的骰子也改掉。
     */
    private static void installDiceSetContentHook(XposedModule module, Method method, String label) {
        if (method == null) {
            return;
        }
        try {
            module.hook(method).intercept((XposedInterface.Chain chain) -> {
                try {
                    Object arg = chain.getArg(0);
                    if (arg instanceof String && DicePicker.peekPending() > 0) {
                        String raw = (String) arg;
                        if (raw.length() < 4000
                                && (raw.contains("骰") || raw.contains("dice")
                                    || raw.contains("\"aweType\":507"))) {
                            String rewritten = rewriteDiceContent(raw);
                            if (rewritten != null) {
                                Logs.add("骰子改写通道=setContent[" + label + "]");
                                return chain.proceed(new Object[]{rewritten});
                            }
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "骰子写入兜底失败 " + t);
                }
                return chain.proceed();
            });
            Logs.add("骰子写入兜底已挂接（" + label + "）");
        } catch (Throwable t) {
            Logs.add("骰子写入兜底挂接失败[" + label + "] " + t.getClass().getSimpleName());
        }
    }

    /** 挂某个 getContent 方法，返回改写后的 content。 */
    private static void hookContentMethod(XposedModule module, Method contentMethod, String label) {
        if (contentMethod == null) {
            return;
        }
        try {
            module.hook(contentMethod).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                // 骰子没开就立刻放行，不做任何字符串扫描。
                // 这个钩子一次会话能跑几十万次，是聊天页主线程最大的固定开销。
                if (diceOff()) {
                    return result;
                }
                try {
                    if (result instanceof String) {
                        String raw = (String) result;
                        int calls = CONTENT_CALLS.incrementAndGet();
                        // 心跳：确认这条钩子在极速版里真的被调用过。
                        // 之前极速版改写不生效，最先要排除的就是「钩子根本没跑」。
                        if (calls == 10 || calls == 50 || calls == 200 || calls == 1000
                                || calls % 50000 == 0) {
                            Logs.add("骰子诊断[" + label + "]：getContent 已调用 "
                                    + calls + " 次");
                        }
                        // 自己发的消息原文完整打出来（前 6 条，任何内容）。
                        // 极速版的骰子 content 结构和正式版不一定一样，先看真的再改逻辑。
                        if (SELF_DICE_DUMP.get() < 6 && raw.length() < 3000) {
                            Object msg = chain.getThisObject();
                            if (msg != null && GroupAutoReply.isSelf(msg)) {
                                SELF_DICE_DUMP.incrementAndGet();
                                Logs.add("骰子诊断[" + label + "]：自己发的原文 len="
                                        + raw.length() + " = " + raw);
                            }
                        }
                        // 诊断：确认这条 hook 到底有没有被走到的消息类命中。
                        // 抖音是多 ClassLoader，同一份 Message 可能被不同 loader 加载成
                        // 两个 Class —— hook 挂在 A 上，实际消息是 B 的实例，hook 就永远不触发。
                        if (DIAG.get() < 20 && raw.length() < 4000) {
                            Object msg = chain.getThisObject();
                            if (msg != null && msg.getClass() != contentMethod.getDeclaringClass()) {
                                DIAG.incrementAndGet();
                                Logs.add("骰子诊断[" + label + "]：hook 类="
                                        + contentMethod.getDeclaringClass().getName()
                                        + " 实例类=" + msg.getClass().getName());
                            }
                            // 自己发的消息把原文打出来：极速版「骰子永远是 2 点」要靠这个定位
                            // —— 到底是没改写、还是改写后取错了图。
                            if (msg != null && GroupAutoReply.isSelf(msg) && !raw.isEmpty()) {
                                DIAG.incrementAndGet();
                                Logs.add("骰子诊断[" + label + "]：自己发的 content=" + head(raw));
                            }
                        }
                        // 快速挡掉：骰子 content 里一定带 aweType 507 或「骰」字
                        if (raw.length() < 4000
                                && (raw.contains("骰") || raw.contains("dice")
                                    || raw.contains("\"aweType\":507"))) {
                            Object message = chain.getThisObject();
                            if (message != null && GroupAutoReply.isSelf(message)) {
                                String rewritten = rewriteDiceContent(raw);
                                if (rewritten != null) {
                                    return rewritten;
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "骰子内容兜底失败 " + t);
                }
                return result;
            });
            Logs.add("骰子内容兜底已挂接（" + label + " 的 getContent）");
        } catch (Throwable t) {
            Logs.add("骰子内容兜底挂接失败[" + label + "] " + t.getClass().getSimpleName());
        }
    }

    /** 采样打印带骰子特征的消息，用来摸清当前抖音版本的骰子消息结构。 */
    private static void installMessageSampler(XposedModule module, Method typeMethod) {
        try {
            module.hook(typeMethod).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    if (result instanceof Integer && SAMPLED.get() < 8 && getContent != null) {
                        Object message = chain.getThisObject();
                        if (message != null) {
                            Object raw = getContent.invoke(message);
                            if (raw instanceof String) {
                                String text = (String) raw;
                                // 判据要精确。之前写的是 text.contains("507")，
                                // 结果消息 JSON 里的长数字 ID 几乎必然包含这三个连续数字，
                                // 等于每条消息都命中：一次打 8 行长文本，够把日志页刷爆。
                                if (text.contains("骰") || text.contains("dice")
                                        || text.contains("\"aweType\":507")
                                        || text.contains("\"awe_type\":507")) {
                                    SAMPLED.incrementAndGet();
                                    // 采样只进 logcat，不占面板的日志缓冲。
                                    Logs.trace("消息采样 type=" + result + " content=" + head(text));
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("骰子消息采样已挂接");
        } catch (Throwable t) {
            Log.w(TAG, "消息采样挂接失败 " + t);
        }
    }

    private static void rewriteDice(Object message) throws Exception {
        if (message == null) {
            return;
        }
        // 按实例自己的类取方法，不用缓存里那几个。
        // 极速版的消息是插件 ClassLoader 加载的另一份 Message 类，
        // 拿宿主那份的 Method 去 invoke 会直接抛 IllegalArgumentException。
        Class<?> type = message.getClass();
        Method getType = methodOf(type, "getMsgType");
        Method getRaw = methodOf(type, "getContent");
        Method setRaw = methodOf(type, "setContent", String.class);
        if (getType == null || getRaw == null || setRaw == null) {
            return;
        }
        Object msgType = getType.invoke(message);
        Object rawValue = getRaw.invoke(message);
        String raw = rawValue instanceof String ? (String) rawValue : "";
        boolean diceLike = raw.contains("507") || raw.contains("骰") || raw.contains("dice");
        if (!(msgType instanceof Integer) || ((Integer) msgType).intValue() != TEXT_MESSAGE) {
            if (diceLike) {
                Logs.add("跳过：msgType=" + msgType + " 不是 " + TEXT_MESSAGE);
            }
            return;
        }
        if (raw.isEmpty()) {
            if (diceLike) {
                Logs.add("跳过：content 不是字符串");
            }
            return;
        }
        if (diceLike) {
            Logs.add("发送步骤 msgType=" + msgType + " 类=" + type.getSimpleName()
                    + " content=" + head(raw));
        }
        String rewritten = rewriteDiceContent(raw);
        if (rewritten != null) {
            setRaw.invoke(message, rewritten);
        }
    }

    /** 取类上的方法（含父类），找不到返回 null。 */
    private static Method methodOf(Class<?> type, String name, Class<?>... params) {
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, params);
                method.setAccessible(true);
                return method;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 把一条骰子 content 改写成指定点数，返回新的 JSON；不是骰子、或改不了时返回 null。
     *
     * <p>做成纯函数是因为有两个注入点要用：正式版的「发送步骤」和两版通用的
     * {@code Message.getContent()} 返回值。判定和组装只写一份，避免两处行为不一致。
     */
    /**
     * 读取时改写骰子 content（由 MessageRouter 的 getContent 通道调用）。
     *
     * <p>为什么挂在「读」上：极速版的发送链路在 IM 插件里，拿不到可靠的写入钩子；
     * 但无论哪个版本，发送前都必须把 content 读出来取图片地址 ——
     * 在读取这一刻返回改写后的 JSON，发出去就是目标点数。
     *
     * <p>只在自己刚选过点数的窗口内生效，避免把别人发来的骰子也改掉。
     */
    public static String rewriteForRead(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        if (DicePicker.peekPending() <= 0) {
            return null;
        }
        // 先做最便宜的前置判断，避免每条消息都解析 JSON。
        if (!raw.contains("potential_static_url_list")) {
            return null;
        }
        return rewriteDiceContent(raw);
    }

    private static String rewriteDiceContent(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        // 同一个 content 会被多处读到（SDK Message 的 getContent、包装 Message 的 getContent、
        // 发送步骤），每处都走一次改写。而 takePending() 是「取走即清空」：
        // 第一处取走了长按选的 6，第二处只能读到面板默认值，于是把 6 覆盖回去 ——
        // 表现就是「明明选了 6，出来却是 2」。这里按 content 的哈希做幂等：
        // 同一条消息只算一次，后续重复读到直接返回同一个结果。
        //
        // 必须带时间窗：连续发两次骰子时 content 可能完全一样（同样那 6 张图），
        // 只比哈希会把第二次也当成第一次。同一次发送的多处读取都在毫秒级，
        // 两次发送之间至少隔几秒，3 秒足够区分。
        int hash = raw.hashCode();
        String cached = LAST_REWRITE;
        if (cached != null && hash == LAST_RAW_HASH
                && android.os.SystemClock.uptimeMillis() - LAST_REWRITE_AT < 3000L) {
            return cached;
        }
        boolean diceLike = raw.contains("507") || raw.contains("骰") || raw.contains("dice");
        JSONObject content;
        try {
            content = new JSONObject(raw);
        } catch (Throwable t) {
            if (diceLike) {
                Logs.add("跳过：content 不是 JSON");
            }
            return null;
        }
        if (content.optLong("aweType", 0L) != AWE_TYPE_DICE) {
            if (diceLike) {
                Logs.add("跳过：aweType=" + content.optLong("aweType", 0L) + " 不是 " + AWE_TYPE_DICE);
            }
            return null;
        }
        String displayName = content.optString("display_name", "");
        // 极速版的显示名不是「骰」（实测是「嗨」之类），靠名字判断会一律被挡。
        // 改成「名字含骰 或 结构确实是骰子表情」两条件之一通过；
        // 结构判据是 potential_static_url_list >= 6，普通表情没有这个列表。
        // 极速版没有 potential_static_url_list，改写方式完全不同 ——
        // 必须先把真实 content 打出来。这里按 display_name 去重，
        // 每个不同的表情名只 dump 一次，最多 12 个，既能拿到骰子又不刷屏。
        if (SEEN_NAMES.size() < 12 && SEEN_NAMES.add(displayName)) {
            Logs.add("骰子结构样本 name=" + displayName + " len=" + raw.length() + " = "
                    + (raw.length() <= 1200 ? raw : raw.substring(0, 1200) + "…"));
        }
        JSONArray maybePictures = content.optJSONArray("potential_static_url_list");
        boolean nameSaysDice = displayName.contains("骰");
        boolean listSaysDice = maybePictures != null && maybePictures.length() >= 6;
        if (!nameSaysDice && !listSaysDice) {
            if (diceLike && DICE_NAME_DUMP.getAndIncrement() < 3) {
                Logs.add("跳过：display_name=" + displayName
                        + " aweType=" + content.optLong("aweType", 0L)
                        + " 列表=" + (maybePictures == null ? "null" : maybePictures.length())
                        + " keys=" + keysOf(content));
            }
            return null;
        }
        if (!nameSaysDice && DICE_NAME_DUMP.getAndIncrement() < 3) {
            Logs.add("骰子按结构命中：display_name=" + displayName
                    + " 列表=" + maybePictures.length());
        }
        // 确认是骰子消息后才取点数：长按选择器优先，其次面板里的固定值。
        int dice = DicePicker.takePending();
        boolean fromPicker = dice >= 1 && dice <= 6;
        if (!fromPicker) {
            dice = Config.diceValue();
        }
        if (dice < 1 || dice > 6) {
            Logs.add("骰子点数为 0，未改写（长按骰子可直接选点数）");
            return null;
        }
        JSONArray pictures = content.optJSONArray("potential_static_url_list");
        if (pictures == null || pictures.length() < 6) {
            Logs.add("跳过：potential_static_url_list 个数="
                    + (pictures == null ? "null" : pictures.length())
                    + " keys=" + keysOf(content));
            return null;
        }
        JSONObject chosen = pictures.optJSONObject(pictureIndex(dice, pictures.length()));
        if (chosen == null) {
            return null;
        }
        JSONObject image = chosen.optJSONObject("static_url");
        if (image == null) {
            Logs.add("跳过：第 " + dice + " 张没有 static_url, keys=" + keysOf(chosen));
            return null;
        }
        try {
            content.put("url", image);
            content.put("width", image.optLong("width", 100L));
            content.put("height", image.optLong("height", 100L));
            content.put("image_type", chosen.optString("static_type", "png"));
        } catch (Throwable t) {
            return null;
        }
        // 同一次发送会被反复读 content，日志只需留前几条用于核对。
        if (REWRITE_LOG.getAndIncrement() < 3) {
        Logs.add("骰子已改写为 " + dice + " 点" + (fromPicker ? "（长按选择）" : "（面板固定）")
                + " 列表=" + pictures.length() + "项 取第"
                + (pictureIndex(dice, pictures.length()) + 1) + "项"
                + " 图=" + dumpPictures(pictures));
        }
        // 告诉选择器「这次点击真的发出去了」，它靠这个决定要不要补一次真实触摸。
        DicePicker.markConsumed();
        LAST_RAW_HASH = hash;
        LAST_REWRITE = content.toString();
        LAST_REWRITE_AT = android.os.SystemClock.uptimeMillis();
        return LAST_REWRITE;
    }

    /**
     * 从 {@code potential_static_url_list} 里挑出目标点数对应的那张图。
     *
     * <p>正式版是 6 项，顺序就是 1..6，取 {@code dice - 1}。
     * 极速版会多出一项（实测选 3 出 2、选 5 出 4，稳定差一位），
     * 说明真实的 1..6 是从第 2 项开始的，索引要整体后移一位。
     *
     * <p>用列表长度判断而不是判断包名：同一个包里也可能因为版本不同而变，
     * 长度是每次都能拿到的直接证据。
     */
    private static int pictureIndex(int dice, int length) {
        if (length >= 7 && dice < length) {
            return dice;
        }
        return dice - 1;
    }

    /**
     * 把列表里每张图的 uri 尾部拼成一串，用来确认「第几项是几点」。
     *
     * <p>文件名里通常带序号（…-1.png / …-6.webp），一眼就能看出顺序对不对。
     * 只在改写时打一条，不会刷屏。
     */
    private static String dumpPictures(JSONArray pictures) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < pictures.length() && i < 8; i++) {
            JSONObject item = pictures.optJSONObject(i);
            JSONObject image = item == null ? null : item.optJSONObject("static_url");
            String uri = image == null ? "?" : image.optString("uri", "?");
            // 取 im-resource/ 之后的一段：极速版这里带的是「骰子N.png」的 hex，
            // 之前只取尾部 26 字符，全是签名参数，六项看起来一模一样，白忙半天。
            int at = uri.indexOf("im-resource/");
            String piece = at >= 0
                    ? uri.substring(Math.min(uri.length(), at + 12),
                            Math.min(uri.length(), at + 52))
                    : uri;
            builder.append(i).append(':').append(piece).append(' ');
        }
        return builder.toString().trim();
    }

    private static String keysOf(JSONObject object) {
        StringBuilder builder = new StringBuilder();
        java.util.Iterator<String> it = object.keys();
        while (it.hasNext()) {
            builder.append(it.next()).append(',');
        }
        return builder.toString();
    }

    private static String head(String text) {
        if (text == null) {
            return "null";
        }
        return text.length() <= 300 ? text : text.substring(0, 300) + "...";
    }
}
