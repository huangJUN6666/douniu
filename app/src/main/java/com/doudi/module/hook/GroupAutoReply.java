package com.doudi.module.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 大肥鱼·群聊自动回复。
 *
 * <p>需求：进入群聊会话后，按设定的频率自动回一句，频率可选
 * 「每条都回 / 三到五条回一次 / 十几条回一次」。
 *
 * <p>为什么不走 IM 的发送接口：`VoiceForwardHook` 里试过直接调消息服务的
 * `sendMessage`，参数不对时服务端会**静默丢弃**（不报错也不进群），
 * 排查成本极高。这里改用界面操作：在聊天页找到输入框，填入文案，
 * 再点「发送」。虽然土，但走的完全是官方路径，成功率最高。
 *
 * <p>限制（重要）：只在**当前就停留在该会话的聊天页**时才会回复。
 * 不做自动跳转 —— 那会打断用户正在做的事，也容易发错会话。
 */
public final class GroupAutoReply {

    /** 内置短句：不接 AI 时用，语气尽量中性。 */
    private static final String[] REPLIES = {
            "哈哈", "确实", "有道理", "说得好", "哈哈哈",
            "在的", "可以", "收到", "嗯嗯", "好的",
    };

    private static final Random RANDOM = new Random();

    /**
     * 「元评论」特征词：模型不接话，反而点评这场聊天该怎么聊。
     *
     * <p>这不是猜的 —— 是日志里真实吐出来的句子：
     * 「回啥呀，你倒是丢个正经话题让我接啊」「你说的最新就这些？没一条能接的」
     * 「行，那我先起个头，你顺着往下接就行」「点名了就别光喊个回字」。
     * 群友永远不会这么说话，发出去一眼就是机器人。
     */
    private static final String[] META_TALK = {
            "回啥", "回你啥", "让我回", "你倒是", "没一条能接", "没什么可接",
            "没话可接", "接不上", "丢个", "话头", "起个头", "顺着往下接",
            "你说的最新", "我是AI", "作为AI", "作为一个", "语言模型", "人工智能",
    };

    /** 这些外文词不算「凭空造的具体名词」，聊天里没出现也放行。 */
    private static final java.util.Set<String> ALLOWED_LATIN = new java.util.HashSet<>(
            java.util.Arrays.asList("http", "https", "www", "com", "okay", "haha",
                    "lol", "emmm", "hhhh", "app", "wifi", "vip", "pk"));
    /** AI 生成用单线程，避免并发打同一个接口。 */
    /**
     * AI 生成线程池：单线程 + **有界队列**。
     *
     * <p>原来用 {@code newSingleThreadExecutor}，它内部是**无界** LinkedBlockingQueue：
     * AI 接口一慢（2~5 秒），十几个群的消息就一路堆进来，每个任务还攥着
     * 消息正文和会话 id 的引用 —— 内存只涨不降，回复延迟越来越长，
     * 用户看到的是「越用越卡、越用越不回」。
     * 现在队列按 6 封顶，满了丢最老的：宁可漏一句，也不让积压拖死进程。
     */
    private static final java.util.concurrent.ExecutorService AI_POOL =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(6),
                    r -> {
                        Thread t = new Thread(r, "doudi-group-ai");
                        t.setDaemon(true);
                        return t;
                    },
                    new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());

    /** 保护「发送时间戳」这一组共享状态：全局节流和每会话冷却都靠它。 */
    private static final Object SEND_LOCK = new Object();

    /**
     * 后台消息通道用：延迟一拍再读消息对象。
     *
     * <p>为什么不直接处理：{@code setContent} 是在反序列化中途调的，
     * 那一刻会话 id / msgId 往往还没写进去。等 400ms 让这条消息装配完再读，
     * 比在这里猜字段顺序靠谱。单线程排队，不占 IM 线程。
     */
    private static final java.util.concurrent.ScheduledExecutorService IM_POOL =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "doudi-group-im");
                t.setDaemon(true);
                return t;
            });

    private static final java.util.LinkedHashSet<Long> RECENT_IDS =
            new java.util.LinkedHashSet<>();
    /** 每个会话上次尝试发送的时间，做 3 秒冷却。 */
    private static final Map<String, Long> LAST_SEND_AT = new ConcurrentHashMap<>();
    private static volatile boolean diagnosed;
    /** 每个会话已累计多少条「别人发的」消息。 */
    private static final Map<String, AtomicInteger> COUNTERS = new ConcurrentHashMap<>();
    /** 当前这批消息的阈值（回一次之后重新抽）。 */
    private static final Map<String, Integer> THRESHOLDS = new ConcurrentHashMap<>();

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 最近一条消息所在的会话：面板里用来把「当前会话」置顶。 */
    private static volatile String lastConvId;
    private static volatile String lastConvName;
    /** 当前聊天页顶部标题（群名/昵称），只在聊天页更新，不参与会话名映射。 */
    private static volatile String pageTitle;
    /** 最近会话类型：1=单聊 2=群聊 0=未知。 */
    private static volatile int lastConvType;
    /** 当前聊天页真正对应的会话 id（由 Activity intent 绑定），发送前用它校验。 */
    private static volatile String pageConvId;
    /** 全局发送节流：一批历史消息同时进来时，别把同一句话刷好几遍。 */
    private static long lastGlobalSendAt;
    /** 每个群最近几条消息，喂给模型当上下文，别回得像没看聊天。 */
    private static final Map<String, java.util.ArrayDeque<String>> RECENT_TALK =
            new ConcurrentHashMap<>();
    /**
     * 全局「自己刚发出去的话」，不分会话。
     *
     * <p>抖音回读自己发的消息时，文本会带空格、表情、换行差异，
     * 按会话存的精确比对挡不住，于是机器人会去接自己上一句 ——
     * 表现就是「自问自答、越说越起劲」。这里存归一化后的文本，且跨会话共享。
     */
    private static final java.util.ArrayDeque<String> RECENT_SENT =
            new java.util.ArrayDeque<>();
    /** 每个群最近说过的回复，避免连着复读同一句。 */
    private static final Map<String, java.util.ArrayDeque<String>> RECENT_REPLY =
            new ConcurrentHashMap<>();
    /** 页面上下文只打前几次，看清格式就够了 */
    private static int talkProbe;
    /** AI 未配置只记一次日志，别每条消息都写。 */
    private static volatile boolean aiLogged;
    /** 刚进/切到某个群时的静默期：抖音会把历史消息回放一遍，不能当新消息回。 */
    private static volatile long quietUntil;
    /** 自己刚发完的几秒，回读到自己那条就不要再接。 */
    private static volatile long selfSendUntil;
    private static int typeProbe;

    /**
     * 巡逻「主动进群看一眼」的窗口。
     *
     * <p>进群时抖音会把历史消息回放一遍，正常逻辑靠 {@link #quietUntil} 全挡掉。
     * 但用户开着的群，本来就是想让它自己进去接话 —— 挡掉之后就是「进了群、一句不说」。
     * 所以巡逻主动进入时开一个 30 秒的窗口，并且只给 1 次发言预算：
     * 既能对最后那句接上话，又不会把一屏历史消息全回一遍。
     */
    private static volatile long patrolVisitUntil;
    private static volatile int patrolBudget;

    /** 巡逻主动进群时调用：开窗口 + 给 1 次发言预算。 */
    public static void beginPatrolVisit() {
        patrolVisitUntil = System.currentTimeMillis() + 30_000L;
        patrolBudget = 1;
    }

    /** 收窗口（退出群时调用），避免预算泄漏到下一个会话。 */
    public static void endPatrolVisit() {
        patrolVisitUntil = 0L;
        patrolBudget = 0;
    }

    private static boolean inPatrolVisit() {
        return System.currentTimeMillis() < patrolVisitUntil;
    }

    /**
     * 「我说过的话」台账，落盘。
     *
     * <p>为什么必须落盘：模块一重启，内存里的记录全没了；而抖音进群会把
     * 最近几十条消息（包括机器人自己刚发的那些）重新回放一遍。
     * 那些句子在内存里查不到，就被当成「群友刚说的话」，于是逐条去回 ——
     * 你看到的一屏蓝色气泡，就是这么来的。存到 prefs 里，重启后照样认得。
     *
     * <p>存的是归一化文本（只留字母数字），一行一条：{@code 时间戳|会话|文本}。
     */
    private static final String SENT_LOG_KEY = "fatfish_sent_log";
    private static final java.util.ArrayDeque<String> SENT_LOG =
            new java.util.ArrayDeque<>();
    private static volatile boolean sentLogLoaded;

    /**
     * 我自己的 secSender（抖音消息里的发送者 id）。
     *
     * <p>这是「认自己」最硬的证据：Message 上有 {@code getSecSender()}，
     * 自己发的消息和别人的消息在这里一定不同，而且不用猜文本有没有被改过。
     * 第一次由「刚发出去的那条回读」学出来，之后落盘，重启照样认得。
     */
    private static volatile String mySecSender;
    /** 刚发完的 10 秒内，等着那条回读，用它把自己的 id 学下来。 */
    private static volatile long learnSelfUntil;
    private static volatile String learnSelfConv;
    /** 旧版「自己的 id」只作废一次。 */
    private static volatile boolean selfIdMigrated;
    /** 后台通道探针：只打前几条，确认这条路真的在收消息。 */
    private static int imProbe;
    /** 本账号昵称：用来判断「@ 的是不是我」。 */
    private static volatile String myNickname;
    private static volatile boolean myNameTried;
    /** 发送者 uid → 昵称（从聊天页气泡学到的真名）。 */
    private static final Map<String, String> SPEAKER_NAMES = new ConcurrentHashMap<>();

    /** 每个群最近一小时的发送时间，做「别一个人说个没完」的兜底。 */
    private static final Map<String, java.util.ArrayDeque<Long>> SEND_TIMES =
            new ConcurrentHashMap<>();
    private static final Map<String, Long> BUDGET_LOGGED = new ConcurrentHashMap<>();
    /** 「为什么不回」的日志节流：同一个群同一种原因 60 秒只写一次。 */
    private static final Map<String, Long> WHY_AT = new ConcurrentHashMap<>();

    /** 人设加载只在第一轮记一次日志，别每句都刷。 */
    private static boolean personaLogged;

    /**
     * 「不回」日志的全局闸门。
     *
     * <p>按会话的 60 秒节流不够用：全功能开着时十几个群轮流来消息，每轮都有一批
     * 不同的「会话+原因」组合，节流一个都拦不住 —— 实测 2.4 秒写了 10 条，
     * 而每条日志都要走一次 Log.i（跨进程写 logd）+ 分文件落盘。
     *
     * <p>这里再压一道：不论多少个群，每秒最多 2 条。日志是用来排障的，
     * 不需要把每一次「不回」都记下来 —— 满屏日志本身就会把主线程拖慢。
     */
    private static volatile long sWhySecAt;
    private static volatile int sWhyInSec;

    private static volatile Method getConversationId;
    private static volatile Method getSender;
    /** 发送者昵称的取值方法：只反射查一次，之后每条消息直接用。 */
    private static volatile Method nicknameMethod;
    private static volatile boolean nicknameProbed;

    private GroupAutoReply() {
    }

    /**
     * 界面驱动的一轮回复：人已经进到这个群里了，直接看页面上的字，生成一句发出去。
     *
     * <p>为什么必须补这条路：41.5 的 {@code Message#getMsgType} 只在气泡真正绑定时
     * 才被调用，从消息页点进群走的是缓存渲染，钩子一次都不响 —— 真机日志里
     * 连一条「大肥鱼群聊：不回（原因）」都没有，说明 onMessage 压根没被调用。
     * 页面上的字就在眼前，与其等一个不来的回调，不如自己读。
     *
     * <p>上下文不用在这里拼：{@link #aiReply} 内部已经会用聊天页气泡喂上下文
     * （{@code pageTalkText}），这里只要把"最后一句是谁说的"交出去。
     *
     * @param convId   进群后从页面读到的会话 id
     * @param convName 群名，只用于日志
     */
    static void onUiTurn(String convId, String convName) {
        onUiTurn(convId, convName, 0);
    }

    private static void onUiTurn(String convId, String convName, int attempt) {
        if (!Config.fatFishGroupReply()) {
            return;
        }
        if (convId == null || convId.isEmpty()) {
            return;
        }
        long nowAt = System.currentTimeMillis();
        Long lastSend = LAST_SEND_AT.get(convId);
        if (lastSend != null && nowAt - lastSend < 60_000L) {
            Logs.add("大肥鱼界面：这个群 " + ((nowAt - lastSend) / 1000) + " 秒前刚回过，这轮不接");
            return;
        }
        // 不再读界面。
        //
        // 两个硬理由：
        //   ① 抖音 41.5 的会话页是 Flare 虚拟节点，View 树里没有气泡文字 ——
        //      uiautomator dump 整页也只有「消息，未读消息数376」这类 tab 描述，
        //      PageContextReader 读出来永远是消息列表的会话行或顶部头像条；
        //   ② 它是全模块最贵的一次读：遍历整棵树 + 每个 Flare 宿主一次
        //      createAccessibilityNodeInfo 跨进程调用。会话页几百个宿主，主线程被占住，
        //      返回键的 down/up 被拆散 —— 用户看到的就是「进群后点返回没反应」。
        // 正文直接从 msg 表拿，稳定又不碰主线程。
        Activity activity = ActivityTracker.current();
        if (activity == null) {
            return;
        }
        String who = "群友";
        String body = "";
        java.util.List<String[]> rows = ImWcdb.recentMessages(convId, 6);
        if (!rows.isEmpty()) {
            String[] last = rows.get(rows.size() - 1);
            body = last[1] == null ? "" : last[1].trim();
        }
        if (body.isEmpty()) {
            Logs.add("大肥鱼界面：库里读不到这个群的消息，这轮跳过");
            return;
        }
        Logs.add("大肥鱼界面：库里最后一条「" + brief(body) + "」");
        // 被点名：最后一句里 @ 的是我在这个群里的昵称
        String me = myNickname == null ? "" : myNickname;
        boolean mentioned = !me.isEmpty() && body.contains("@" + me);
        LAST_SEND_AT.put(convId, nowAt);
        Logs.add("大肥鱼界面：准备生成，最后一句「" + brief(body) + "」"
                + (mentioned ? "（在叫我）" : ""));
        final String ask = body;
        final String speaker = who;
        AI_POOL.execute(() -> {
            String text = aiReply(ask, convId, mentioned, speaker, speaker);
            if (text == null || text.isEmpty()) {
                Logs.add("大肥鱼界面：这轮没生成回复，保持安静");
                return;
            }
            final String reply = humanizeReply(text);
            if (reply == null || reply.isEmpty()) {
                Logs.add("大肥鱼界面：清洗后为空，这轮不发");
                return;
            }
            Logs.add("大肥鱼群聊：AI 生成「" + reply + "」");
            // 真人不会秒回：0.8~2.4 秒
            MAIN.postDelayed(() -> {
                if (!Config.fatFishGroupReply()) {
                    Logs.add("大肥鱼界面：总开关已关，丢弃这条");
                    return;
                }
                int r = send(reply);
                Logs.add("大肥鱼界面：发出「" + reply + "」结果=" + r
                        + (r == SEND_OK ? "（成功）" : "（失败）"));
            }, 800L + (long) (Math.random() * 1600));
        });
    }

    /**
     * 由 MessageRouter 在消息分发时调用（已经在主线程/IM 线程，内部会切主线程）。
     *
     * <p>{@code synchronized}：抖音的消息分发有渲染线程和后台 IM 线程两条路，
     * 同一条消息可能同时进来两次。不加锁时 RECENT_IDS 的去重存在竞态，
     * 两条都判「没见过」，结果同一句回两遍。
     */
    static synchronized void onMessage(Object message, String content, int type, long msgId) {
        // 抖音有多个进程（主进程 + push + sandbox 等），Xposed 在每个进程都会加载一遍。
        // 不挡住的话同一条消息会被回好几遍 —— 看起来就是「一直发、关都关不掉」。
        if (Config.debugLog() && procProbe < 3) {
            procProbe++;
            Logs.add("大肥鱼探针：收到消息 进程=" + processName()
                    + " 主进程=" + inMainProcess() + " type=" + type);
            // 把 Message 上每个「零参、返回字符串」的方法**连值一起**打出来。
            //
            // 为什么要打值：这些方法在抖音里全是混淆名（LJI / LJIIIZ / LJIILIIL …），
            // 光看名字根本分不清哪个是昵称、哪个是会话名。之前 senderNameOf
            // 猜的 getSenderNickname 之类一个都不存在，所以「@ 对方」永远补不上。
            // 打三条真人消息的取值，一眼就能认出哪个是发送者昵称 —— 这是
            // 「针对性回复」的最后一块拼图。
            if (message != null) {
                StringBuilder sb = new StringBuilder();
                for (Method m : message.getClass().getMethods()) {
                    if (m.getParameterCount() != 0) {
                        continue;
                    }
                    Class<?> rt = m.getReturnType();
                    if (rt != String.class && rt != CharSequence.class) {
                        continue;
                    }
                    String name = m.getName();
                    if ("toString".equals(name) || "hashCode".equals(name)
                            || "getClass".equals(name)) {
                        continue;
                    }
                    try {
                        Object value = m.invoke(message);
                        if (value == null) {
                            continue;
                        }
                        String text = String.valueOf(value);
                        if (text.isEmpty()) {
                            continue;
                        }
                        if (text.length() > 400) {
                            text = text.substring(0, 400) + "…";
                        }
                        sb.append(name).append('=').append(text).append(" | ");
                    } catch (Throwable ignored) {
                    }
                }
                Logs.add("大肥鱼探针：Message 字段取值 = " + sb);
            }
        }
        if (!inMainProcess()) {
            why("", "不在主进程");
            return;
        }
        migrateSelfIdOnce();
        // 先记候选会话，再做后面所有拦截。
        //
        // 这一步必须放在总开关、静默期、去重之前：进群时回放的历史消息会被
        // 「刚进群静默期」挡掉，可它恰恰是「这个页面是哪个群」最好的证据。
        // 挡住了就一个候选都没有，面板又变成「还没收到这个群的消息」。
        if ((pageConvId == null || pageConvId.isEmpty())
                && pageTitle != null && !pageTitle.trim().isEmpty() && message != null) {
            try {
                String candidate = conversationOf(message);
                if (candidate != null && !candidate.isEmpty()) {
                    pageCandidateId = candidate;
                    pageCandidateAt = System.currentTimeMillis();
                }
            } catch (Throwable ignored) {
            }
        }
        if (!Config.fatFishGroupReply()) {
            why("", "群回复总开关是关的");
            return;
        }
        long nowMs = System.currentTimeMillis();
        // 静默期是为「刚进群时回放的一大批历史消息」准备的，靠它挡住刷屏。
        // 但 @ 是点名：用户进来就是想让它回这句，被静默期吞掉就变成「开了却不回」。
        // 历史消息里的 @ 还有下面「60 秒外丢弃」那道关，不会漏。
        boolean pointing = content != null && content.contains("@");
        if (nowMs < quietUntil && !pointing && !inPatrolVisit()) {
            why("", "刚进群静默期，还剩 " + ((quietUntil - nowMs) / 1000) + " 秒");
            return;     // 刚进群，正在回放历史消息
        }
        if (nowMs < selfSendUntil) {
            why("", "刚发完一条，等自己那条回读");
            return;     // 刚发完一条，这会儿收到的大概率是自己那条
        }
        // 同一条消息会被分发多次（多个 hook 点），必须去重，
        // 否则会反复往输入框里塞字、看起来就是「一直在刷文字」。
        if (msgId != 0) {
            synchronized (RECENT_IDS) {
                if (RECENT_IDS.contains(msgId)) {
                    return;     // 同一条重复分发，不值得记日志
                }
                RECENT_IDS.add(msgId);
                while (RECENT_IDS.size() > 40) {
                    RECENT_IDS.remove(RECENT_IDS.iterator().next());
                }
            }
        }
        if (message == null || content == null || content.isEmpty()) {
            return;
        }
        // 抖音很多群消息在文字层是一整段 JSON（分享卡、小程序卡、互动卡）。
        // 以前一律当垃圾丢掉，结果「群里明明在聊，它一句都不接」——
        // 日志里满屏「内容不值得接：{"type":0,"instr…」就是这么来的。
        // 现在先把卡片里的标题/文案抠出来当正文；抠不出来才算真的垃圾。
        boolean fromCard = false;
        String rawText = content;
        String unwrapped = unwrapCardText(content);
        if (unwrapped != null) {
            // 以前只要解开 JSON 就一律当「卡片」，然后「卡片不主动接」把整条丢掉 —
            // 互粉群、闲置群里绝大多数消息都是这种带文案的卡片，
            // 结果就是「开了十几个群，一句都不回」。
            // 现在只有真的是分享/视频/直播链接才算卡片；能解出人话的，就当普通消息接。
            fromCard = looksShareCard(rawText);
            content = unwrapped;
        }
        try {
            String conversation = conversationOf(message);
            if (conversation == null || conversation.isEmpty()) {
                why("", "消息上取不到会话 id");
                return;
            }
            // 顺手记群号：群消息的 ext 里通常带 conversation_short_id / short_id，
            // 这是「群号」最省事的来源 —— 不用点进群资料页、不用扫界面，
            // 群里来一条消息就自动补上。记过就跳过，不重复写盘。
            learnGroupNo(message, conversation);

            // ---- 极廉价早退：这条消息不在用户当前打开的那个会话 ----
            //
            // 2026-12-06：这是「开了会话大肥鱼，一进会话就返回不了」的直接原因。
            // 全功能开着时后台十几个群一起刷，绝大多数消息都属于「别的群」，
            // 可原来这道判断排在第 555 行 —— 走到那儿之前已经做完了：
            // 解 JSON 卡片、反射读本账号昵称、读会话类型和 chat_scene、
            // 写两趟 SharedPreferences（touchSession / rememberSession）、
            // 学自己发的消息、算一遍 isOwnMessage、跑一遍触发词正则……
            // 每条消息几十毫秒，十来条一起到就把主线程占满了，
            // 返回键的 DOWN/UP 跟踪随之失效，宿主那句 onBackPressed() 不会执行。
            //
            // liveConvId() 有 300ms 缓存，这里几乎零成本。命中「不在当前页」就直接走人，
            // 只保留两件必须做的事：登记会话时间（面板排序要用）、记一笔待处理（消息页巡逻要用）。
            if (!content.contains("@")) {
                String pageNow = liveConvId();
                if (!pageNow.isEmpty() && !pageNow.equals(conversation)) {
                    Config.touchSession(conversation);
                    markPendingConversation(conversation);
                    why(conversation, "当前页面停在别的会话");
                    return;
                }
            }

            // 顺手把本账号昵称读出来（只读一次）：判断「这条 @ 的是不是我」要用，
            // 放在这里是为了重启后第一条消息就能确认读到没读到。
            myNicknameOf(message.getClass().getClassLoader());
            // 登记会话，供面板里的「选择会话」列表使用。
            String convName = nameOf(message);
            //
            // 注意：不能无脑用「来消息的会话」覆盖「用户正在看的会话」。
            // 现在后台消息也走这条路（人不在聊天页也收得到），一分钟能有几十条，
            // 于是 lastConvId 一直被别的群刷新 —— 用户点开「一起加油」再拨开关，
            // 存进去的却是刚才那个群的 id。表现就是「明明开了却不回」。
            // 页面有绑定时，以页面为准。
            boolean onPage = pageConvId == null || pageConvId.isEmpty()
                    || pageConvId.equals(conversation);
            if (onPage) {
                lastConvId = conversation;
                lastConvName = convName;
            }
            // chat_scene 比 conversationType 准得多：抖音的双人群（就两个人那个）
            // conversationType 是 1，跟私聊一样，但 ext 里明写着 "chat_scene":"group"。
            int convType = convTypeOf(message);
            // chatSceneOf 要翻消息扩展字段，别在同一段里调两遍（下面诊断日志还要用）。
            String scene = chatSceneOf(message);
            if (scene.contains("group")) {
                convType = 2;
            }
            final int thisConvType = convType;
            lastConvType = convType;
            if (typeProbe < 60) {
                typeProbe++;
                String raw = "";
                if (typeProbe <= 4 && message != null) {
                    raw = String.valueOf(message);
                    if (raw.length() > 500) {
                        raw = raw.substring(0, 500);
                    }
                }
                Logs.add("会话识别：id=" + conversation + " type=" + lastConvType
                        + " scene=" + scene
                        + " sender=" + fieldOf(message, "sender")
                        + " name=" + convName
                        + (raw.isEmpty() ? "" : " raw=" + raw));
            }
            // 时间一定要记：消息页就是按「最后一条消息时间」倒序排的，
            // 记住它，面板里的顺序才能和消息页一致。
            Config.touchSession(conversation);
            // 名字只是兜底（getConversationName 经常给的是发言人昵称），
            // 一旦在聊天页读到标题，就会被标题覆盖。
            if (convName != null && !convName.trim().isEmpty()
                    && !looksLikeSentence(convName)) {
                // 只在「像名字」的时候才记：Message 上的 getName/getTitle
                // 在抖音 41.x 上经常直接返回消息正文，于是一个群的名字
                // 会被写成「没干啥，正翻着你们聊的墙上贴红灯记呢 (2)」——
                // 之后按名字匹配群、按标题校验页面，就全乱了。
                Config.rememberSession(conversation, convName, false);
            }
            // 先认「这句是不是我自己说的」，必须排在所有「要不要回」的判断之前。
            //
            // hook 挂在 Message#getMsgType 上，那是列表绑定的热路径：每个气泡渲染
            // 都会走一遍，自己发的消息同样会被回读进来。以前靠文本精确比对去挡，
            // 抖音回读时会改空格/加表情/拆 @，挡不住 —— 于是
            // 「回自己一句 → 这句又被当成群友说的 → 再回一句」，无限套娃。
            // 这才是同一群连发十几条的真正根因，不是节流不够紧。
            learnSelfSender(message, conversation, content);
            boolean mine = isOwnMessage(message, content, conversation);
            // 消息页巡逻用：不是我在看的那条会话、也不是我自己发的 ——
            // 这就是「有个群来了新消息」，记下来等回到消息页去处理。
            // 只登记，不动手：真的点进去回是 SessionPatrol 的事。
            if (!mine && !conversation.equals(pageConvId)) {
                markPendingConversation(conversation);
            }
            // 说话人：Message 上没有昵称方法（日志已确认），先问消息对象，
            // 问不到就去聊天页气泡里对一次 —— 气泡是「昵称 内容」两段文字，
            // 拿正文对上前半截，那半截就是昵称。这是目前唯一能拿到真名的地方，
            // 有了它才谈得上「针对性」：知道该接谁、也才 @ 得回去。
            String realName = mine ? "" : senderNameOf(message);
            if (!mine && realName.isEmpty()) {
                realName = nicknameFromPage(content);
            }
            if (!mine && !realName.isEmpty()) {
                // 记住「这个 uid 叫什么」：下一条他再说话，上下文里就是真名，
                // 不用每次都去页面上找
                rememberSpeakerName(message, realName);
            }
            final String senderName = realName;
            final String speaker = mine ? "我"
                    : (realName.isEmpty() ? speakerOf(message) : realName);
            rememberTalk(conversation, content, speaker);
            if (mine) {
                why(conversation, "这条是我自己发的〔" + selfReason(message, content, conversation)
                        + "〕内容=" + brief(content));
                return;
            }
            // 每个群独立开关：只有「在本群开启过」的群才回。
            // 白名单为空 = 一个群都没开，什么都不回（不是"全部"）。
            // 用户在这个会话上「明确关掉」的，优先级最高 ——
            // 哪怕「全部群都接」开着也必须不回。以前关了还在说话，
            // 就是因为没有这份否定名单，「关」只是从白名单里删掉而已。
            if (Config.sessionDenied(conversation, convName)) {
                why(conversation, "这个群被明确关掉了，不回");
                return;
            }
            java.util.Set<String> allow = Config.fatFishSessionAllow();
            boolean opted = Config.fatFishReplyAll()
                    || allowedBySession(allow, conversation, convName);
            // 单聊不自动回复：只在群里用（私聊乱回容易出事）。
            //
            // 但「用户自己在这个会话上拨了开关」是明确授权，要认。
            // 原因：抖音的双人群（就两个人那个「一起加油 (2)」）是以
            // 0:1:<uid>:<uid> 的单聊形态存在、conversationType 也是 1 的。
            // 以前一律按单聊拦掉，表现就是「群里明明开了、还被 @ 了，
            // 一点反应都没有」—— 而且日志里连原因都没有。
            // 用**这条消息自己的**会话类型，不要用 lastConvType ——
            // 后者是「最后一条进来的消息」的类型，会话之间一交错就判错：
            // 单聊刚来过一条，接下来群里的消息全被当成单聊丢掉。
            if (thisConvType == 1 && !opted) {
                why(conversation, "这是单聊，只在群里回（type=" + thisConvType + "）");
                return;
            }
            if (!opted) {
                // 把白名单原样打出来：群 id 和面板里存的那串是不是同一个，
                // 一眼就能看出来（经常差一个「:群号」后缀，或者只存了 name:群名）。
                // 注意：这里原来是每次「不回」都把整串白名单拼进日志（几十个 id / 群名，
                // 一串几千字符），而这条路径在消息绑定的热路径上，主线程会被这些字符串
                // 拼接拖住 —— 表现就是群里一刷屏，抖音跟着卡。默认只记一句短的，
                // 需要排查时（debugLog 打开）再把白名单原文打出来。
                if (Config.debugLog()) {
                    why(conversation, "这个群不在白名单里 本会话=" + conversation
                            + " 反查名字=" + (convName == null || convName.isEmpty()
                                ? Config.sessionNameOf(conversation) : convName)
                            + " 白名单=" + allow);
                } else {
                    why(conversation, "不在白名单（本会话=" + shortId(conversation) + "）");
                }
                return;
            }
            // 内存里最近发过的话再兜一层（台账是落盘的，这层只管当前进程）
            if (saidRecently(conversation, content.trim())) {
                Logs.add("大肥鱼群聊：这是自己刚发的，跳过");
                return;
            }
            // 是不是在叫大肥鱼：消息里出现触发词（默认「大肥鱼」）才算。
            // 以前只判断「有没有 @」，可互赞群里满屏都是 @别人，等于每一句都被当成点名。
            String trigger = Config.fatFishTrigger();
            String myName = myNickname == null ? "" : myNickname;
            // 「在叫它」有两种：喊了触发词，或者正文里 @ 的是我自己的昵称。
            // 第三条兜底：ext 里的 @ 名单里有我的 uid —— 正文被抖音改写时
            // （@ 后面只剩一个名字、或者干脆被替换掉）这条能把「被艾特」救回来。
            final boolean called = (trigger != null && !trigger.isEmpty() && content.contains(trigger))
                    || mentionsName(content, myName)
                    || atMeInExt(message);
            // 纯表情、图片、分享卡片、链接不接话 —— 硬接就是牛头不对马嘴。
            // 但「@了我」是例外：群里有人只发一句「@情」也是点名，
            // 以前卡在「三个字以上才算一句话」，于是艾特了也没反应。
            if (fromCard && !called) {
                // 分享卡片的标题能读到，但对着「某某的视频」硬评一句很容易驴唇不对马嘴。
                // 有人 @ 它再发卡片才接 —— 那是有明确指向的。
                why(conversation, "卡片消息（" + brief(content) + "），没点名就不主动接");
                return;
            }
            if (!worthReplying(content)) {
                if (!called || isJunk(content) || isTaskMessage(content)) {
                    why(conversation, "内容不值得接：" + brief(content));
                    return;
                }
            }
            // 群里 @ 别人也算「点着名在说话」，但点的是别人，不是它。
            // 以前这里一律当成「被点名」，于是互赞群里满屏「@张三」全被算作在叫它，
            // 每条都抢着接 —— 这恰恰是最不「针对性」的地方。
            final boolean atSomeone = content.contains("@");
            // 不主动接话时，没叫它就不说话
            if (!called && !Config.fatFishActiveChat()) {
                why(conversation, atSomeone
                        ? "在 @ 别人，不是在叫我"
                        : "没叫我也没 @ 我，且「主动接话」是关的");
                return;
            }
            final boolean mentioned = called;
            // senderName 已经在前面解析好了（消息对象 → 聊天页气泡，两层兜底）。
            // 注意：不能用正文里的「@某某」当发送者 —— 那是被 @ 的人，
            // 张三 @ 李四 说句话，机器人 @ 李四 就完全错位了。
            // 拿不到真名就不加 @，只保证「被点名一定回」。
            final String convKey = conversation;
            // 只回「刚发生」的消息：抖音进群/切号时会回放一大批历史消息，
            // 以前整批当新消息处理，一瞬间往群里连发十几条，看着就是刷屏。
            long created = timeOf(message);
            if (created > 0 && System.currentTimeMillis() - created > 60000L) {
                why(conversation, "是历史消息（" + ((System.currentTimeMillis() - created) / 1000) + " 秒前）");
                return;
            }
            // 页面身份还没定下来（intent 里没有会话 id、标题也没对上已知的群）时，
            // 用「这句话就显示在眼前这个页面上」把它认下来。
            //
            // 这是进新群时唯一可靠的一步：抖音的聊天页挂在 MainActivity 的
            // fragment 里，intent 上永远没有会话参数，不在这里认，
            // pageConvId 就会一直是上一个群 —— 之后「是不是这个群」全错，
            // 回复要么发错群、要么永远排队等不到。
            if ((pageConvId == null || pageConvId.isEmpty())
                    && pageTitle != null && !pageTitle.trim().isEmpty()) {
                String known = bareName(Config.sessionNameOf(conversation));
                boolean sameName = !known.isEmpty() && known.equals(bareName(pageTitle));
                boolean onPageText = false;
                if (!sameName) {
                    String head = content.replaceAll("\\s", "");
                    if (head.length() >= 4) {
                        if (head.length() > 12) {
                            head = head.substring(0, 12);
                        }
                        String pageText = pageTalkText().replaceAll("\\s", "");
                        onPageText = !pageText.isEmpty() && pageText.contains(head);
                    }
                }
                if (sameName || onPageText) {
                    Logs.add("大肥鱼页面：认下会话 " + shortId(conversation)
                            + "（标题=" + pageTitle + (onPageText ? "，聊天页上能看到这句" : "") + "）");
                    bindPageConversation(conversation);
                }
            }
            // 当前聊天页必须就是这个会话才发：发送是往「当前页面」的输入框里填字，
            // 页面不在这个群时硬发，会把 A 群的话发到 B 群。
            //
            // 例外是「被点名」：人在刷视频时被 @ 也要回。这时候先生成，
            // 生成完那道 pageMatches 会把它 hold 住，等用户切回这个群立刻补发 ——
            // 既不打断用户，也不会发错会话。
            //
            // 这里只认**实时读到的** id：pageConvId 是进群时绑的缓存，
            // 用户刚切走、还没触发下一次绑定时它还是上一个群 —— 拿它做判断，
            // 别的群的消息会被整批丢掉（开了却不回），或者反过来串群。
            String page = liveConvId();
            if (page != null && !page.isEmpty() && !page.equals(conversation) && !mentioned) {
                why(conversation, "当前页面停在别的会话");
                return;
            }
            AtomicInteger counter = COUNTERS.computeIfAbsent(conversation,
                    k -> new AtomicInteger());
            int now = counter.incrementAndGet();
            int need = thresholdOf(conversation);
            if (!mentioned && now < need) {
                why(conversation, "还没到条数（" + now + "/" + need + "）");
                return;
            }
            counter.set(0);
            THRESHOLDS.remove(conversation);
            long nowAt = System.currentTimeMillis();
            Long last = LAST_SEND_AT.get(conversation);
            if (last != null && nowAt - last < (mentioned ? 20000L : 60000L)) {
                why(conversation, "冷却中（" + ((nowAt - last) / 1000) + " 秒前刚回过）");
                return;     // 同一个会话 12 秒内只回一次，别把一句话刷成三条
            }
            LAST_SEND_AT.put(conversation, nowAt);
            // 兜底闸：哪怕自我识别全失效，一个群一小时内也只会说 10 句。
            // 这是给「认错人」留的最后一道保险，正常聊天根本碰不到。
            if (overBudget(conversation, nowAt)) {
                Long logged = BUDGET_LOGGED.get(conversation);
                if (logged == null || nowAt - logged > 3600000L) {
                    BUDGET_LOGGED.put(conversation, nowAt);
                    Logs.add("大肥鱼群聊：这个群一小时里已经说了 10 句，先安静下来");
                }
                return;
            }
            // 全局节流：一批消息同时进来时只放一条过去
            if (nowAt - lastGlobalSendAt < (mentioned ? 10000L : 20000L)) {
                why(conversation, "全局节流（" + ((nowAt - lastGlobalSendAt) / 1000) + " 秒前刚发过）");
                return;
            }
            final long prevGlobal;
            final Long prevLast = last;
            synchronized (SEND_LOCK) {
                prevGlobal = lastGlobalSendAt;
                lastGlobalSendAt = nowAt;
            }
            final String context = content;
            Logs.add("大肥鱼群聊：第 " + now + " 条，准备回复 会话=" + shortId(conversation)
                    + " 说话人=" + speaker);
            AI_POOL.execute(() -> {
                String text = aiReply(context, convKey, mentioned, senderName, speaker);
                if (text == null || text.isEmpty()) {
                    // 没生成出来就不发。以前这里用内置短句兜底，
                    // 结果就是「别人发表情，它回一句哈哈」——宁可沉默。
                    // 冷却/全局节流是「调 AI 之前」扣的，这里要还回去：
                    // 否则接口抖一次就等于白等 60 秒 + 20 秒全局节流。
                    if (prevLast == null) {
                        LAST_SEND_AT.remove(conversation);
                    } else {
                        LAST_SEND_AT.put(conversation, prevLast);
                    }
                    // 只有「当前值还是我们刚才写进去的那次」才回滚。
                    // 无条件写回 prevGlobal 会把别的会话刚更新的时间戳盖掉，
                    // 全局节流于是失效 —— 一批消息同时到达时连发好几条。
                    synchronized (SEND_LOCK) {
                        if (lastGlobalSendAt == nowAt) {
                            lastGlobalSendAt = prevGlobal;
                        }
                    }
                    Logs.add("大肥鱼群聊：这条没生成回复，保持安静");
                    return;
                }
                Logs.add("大肥鱼群聊：AI 生成「" + text + "」");
                final String reply = text;
                // 真人不会在 0.1 秒内回话。AI 生成完马上发，时间戳整齐得像脚本：
                // 每条都在「对方发言 + 固定 2~3 秒」的位置。这里加一段随机思考：
                // 被点名回得快些（0.6~1.5 秒），平常接话慢些（1.5~4.3 秒），
                // 时间戳就散了。人设再好，秒回也一眼是机器。
                MAIN.postDelayed(() -> {
                    // 发之前再查一次开关：用户刚关掉的时候，
                    // 队列里可能还压着几条已经在生成中的回复，不拦就又发出去了
                    if (!Config.fatFishGroupReply()) {
                        Logs.add("大肥鱼群聊：总开关已关，丢弃这条回复");
                        return;
                    }
                    // 最关键的一条：确认当前还停在「发起这条回复的那个群」。
                    // AI 是异步生成的，群里一条消息过来、模型要两三秒，
                    // 这段时间用户往往已经点进别的群了 —— 以前不校验 pageConvId，
                    // 于是 A 群的回复被塞进 B 群的输入框，看起来就是
                    // 「把好几个群的聊天发到一起」，而且是连发一大串。
                    // 以「此刻真实打开的页面」为准：pageConvId 是缓存的，
                    // 键盘弹出、列表刷新这类布局变化会把它误清成 null，
                    // 于是明明还停在这个群，回复却被当成「切走了」丢掉。
                    // liveConvId 读的是「Activity 上的会话参数」，而抖音 41.5 的聊天页
                    // 挂在 MainActivity 的 fragment 里，intent 上根本没有参数 —— 于是它
                    // 一直返回空串。表现就是 AI 明明生成好了（日志里 17 条），
                    // 却 16 条都卡在「当前页面停在别的会话 / 先存着」，一条都发不出去。
                    // 这里退一步：实时 id 拿不到时，用「进这个群时绑定下来的页面 id」，
                    // 但要求页面标题确实读到了（说明此刻真在某个聊天页上），
                    // 避免用户已经切走、拿旧 id 把回复发进别的群。
                    String current = liveConvId();
                    if (current == null || current.isEmpty()) {
                        String title = bareName(pageTitle);
                        if (!title.isEmpty() && pageConvId != null && !pageConvId.isEmpty()) {
                            current = pageConvId;
                        }
                    }
                    if (!pageMatches(current, convKey, convName, context)) {
                        // 当前页不是这句话该去的群：不许发，先钉在这个群名下。
                        // 以前这里直接丢弃 —— 结果是「切过去就永远收不到回」；
                        // 更早的版本不校验 —— 结果是「A 群的话发进 B 群」。
                        // 现在改成排队：切回这个群立刻补发。
                        hold(convKey, reply);
                        Logs.add("大肥鱼群聊：这条回复属于别的群，先存着（当前="
                                + shortId(String.valueOf(current)) + "）");
                        return;
                    }
                    if (!Config.fatFishReplyAll()
                            && !allowedBySession(Config.fatFishSessionAllow(), convKey, convName)) {
                        Logs.add("大肥鱼群聊：这个群已关，丢弃这条回复");
                        return;
                    }
                    // 巡逻主动进群时只有 1 次发言预算：进群会回放一屏历史消息，
                    // 不设预算就会一句接一句把旧消息全回一遍。
                    if (inPatrolVisit() && patrolBudget <= 0) {
                        return;
                    }
                    String outgoing = reply;
                    int sendResult = send(outgoing);
                    boolean sent = sendResult == SEND_OK;
                    if (sent && inPatrolVisit()) {
                        patrolBudget--;
                        Logs.add("群巡逻：主动进群后已接一句（预算用掉）");
                    }
                    // SEND_DEFERRED = 只是点开了假输入框，字还没填，
                    // 这时既不能降级重发（第二次点击会打断第一次），也不能报失败。
                    if (sendResult == SEND_FAIL && outgoing.startsWith("@")) {
                        // 带 @ 的句子偶尔发不出去：抖音的输入框看到 @ 会弹选人面板，
                        // 一弹出来原来那串文字就没了。降级成不带 @ 的原句再发一次，
                        // 内容照样回，只是少了那个 @。
                        int space = outgoing.indexOf(' ');
                        if (space > 0 && space < outgoing.length() - 1) {
                            String plain = outgoing.substring(space + 1).trim();
                            if (!plain.isEmpty() && send(plain) == SEND_OK) {
                                sent = true;
                                outgoing = plain;
                                Logs.add("大肥鱼群聊：带 @ 发不出去，已改为不带 @ 重发");
                            }
                        }
                    }
                    if (sent) {
                        afterSent(convKey, outgoing);
                    } else if (sendResult == SEND_DEFERRED) {
                        Logs.add("大肥鱼群聊：先展开了输入框，稍后自动发出「" + outgoing + "」");
                    } else {
                        Logs.add("大肥鱼群聊：发送失败（不在聊天页或没找到输入框）");
                    }
                }, thinkDelay(mentioned));
            });
        } catch (Throwable t) {
            Logs.error("大肥鱼群聊异常 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 后台通道：消息对象一写入内容就喂进来，不等界面渲染。
     *
     * <p>为什么必须补这条路：{@link #onMessage} 原来只由 {@code Message#getMsgType}
     * 触发，而那是**列表绑定**的路径 —— 只有气泡真的被画出来才会走。
     * 人不在聊天页（在刷视频、在消息列表、抖音在后台），消息到了也没人问类型，
     * 于是「被人 @ 了，一点反应都没有」。
     *
     * <p>红包模块早就踩过同一个坑，所以有了 RedPacketWatcher；群回复这边一直没补。
     * 这里复用那条已经挂好的 setContent，只做一次字符串判空就转过来。
     */
    static void onImContent(final Object message, final String content) {
        if (message == null || content == null || content.isEmpty()) {
            return;
        }
        if (!Config.fatFishGroupReply()) {
            return;
        }
        // 红包（type 74）走自己的链路，别在这里插一脚
        if (content.contains("order_no") || content.contains("\"redpacket")) {
            return;
        }
        try {
            // 探针改成「持续、限流」：旧版只打前 30 条，日志一滚动就再也看不出
            // 这条后台通道到底还活着没有 —— 排查时全靠猜。
            long now = System.currentTimeMillis();
            if (now - imProbeAt > 300_000L && imProbePer5Min < 3) {
                imProbeAt = now;
                imProbePer5Min++;
                Logs.add("大肥鱼后台通道：收到内容 " + brief(content));
            }
            IM_POOL.schedule(() -> dispatchIm(message, content, 0),
                    350L, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            Logs.error("大肥鱼后台通道排队失败 " + t.getClass().getSimpleName());
        }
    }

    private static long imProbeAt;
    private static int imProbePer5Min;
    private static int imMissSwap = 5;

    /**
     * 后台通道的取用：消息对象在 setContent 那一刻常常还没把 conversationId 装配上，
     * 旧版遇到空 id 直接 return —— 结果「消息明明到了，却一个字都不回」，
     * 日志里连痕迹都没有。现在最多补 3 次（每次 +500ms），装配上了就继续走。
     */
    private static void dispatchIm(final Object message, final String content, final int attempt) {
        try {
            String conv = conversationOf(message);
            if (conv == null || conv.isEmpty()) {
                if (attempt < 3) {
                    IM_POOL.schedule(() -> dispatchIm(message, content, attempt + 1),
                            500L, java.util.concurrent.TimeUnit.MILLISECONDS);
                } else if (imMissSwap > 0) {
                    imMissSwap--;
                    Logs.add("大肥鱼后台通道：消息始终装配不上会话 id，放弃 " + brief(content));
                }
                return;
            }
            int type = msgTypeOf(message);
            if (type == 74) {
                return;
            }
            long msgId = 0L;
            Method m = noArg(message.getClass(), "getMsgId");
            if (m != null) {
                Object v = m.invoke(message);
                if (v instanceof Number) {
                    msgId = ((Number) v).longValue();
                }
            }
            onMessage(message, content, type, msgId);
        } catch (Throwable t) {
            Logs.error("大肥鱼后台通道异常 " + t.getClass().getSimpleName());
        }
    }

    /** 读消息类型；拿不到按 0（未知）处理，不挡后面的判断。 */
    private static int msgTypeOf(Object message) {
        try {
            Method m = noArg(message.getClass(), "getMsgType");
            if (m != null) {
                Object v = m.invoke(message);
                if (v instanceof Number) {
                    return ((Number) v).intValue();
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /**
     * 当前页面对应的会话 id —— **只认 Activity intent**，不掺任何缓存。
     *
     * <p>这是「这个群该不该发」最硬的证据，所以必须干净。以前这里在
     * intent 取不到时会回落到 {@code pageConvId} 缓存，而抖音的聊天页
     * 基本都挂在 MainActivity 的 fragment 里、intent 上根本没有会话参数，
     * 于是这个函数几乎永远在返回缓存 —— 一个「上一个群」的 id。
     *
     * <p>后果很具体：人在 B 群，缓存还是 A，A 群待发的回复校验
     * {@code live == A} 通过，字就填进了 B 群的输入框。
     * 用户看到的就是「几个群的回复串在一起」。
     *
     * <p>现在只返回真实读到的 id，读不到就返回空串，
     * 由调用方改用「页面标题」「屏幕上能不能看到那句话」这两条证据去判。
     */
    /**
     * 页面会话 id 的短缓存。
     *
     * <p>为什么必须有：{@link #liveConvId()} 要反射翻 SessionInfo、再挨个扫 fragment 参数，
     * 而它被**每一条群消息**的评估调用一次。全功能开着时有十几个群同时有消息进来，
     * 2 秒内能评估十几次 —— 每次都做一遍反射，主线程直接被占满。
     * 主线程一占满，返回键的 down/up 跟踪就断了，宿主那句 onBackPressed() 不会执行，
     * 用户看到的就是「会话里返回点了没反应」。
     *
     * <p>300ms 足够短：切群之后最迟 300ms 就能读到新群，不会把消息发错会话；
     * 又足够长：同一批集中到达的消息只会算一次。
     */
    private static volatile String sLiveIdCache;
    private static volatile long sLiveIdCacheAt;

    private static String liveConvId() {
        long now = System.currentTimeMillis();
        if (now - sLiveIdCacheAt < 300L) {
            return sLiveIdCache == null ? "" : sLiveIdCache;
        }
        String result = "";
        try {
            Activity live = topActivity();
            if (live != null) {
                String id = conversationIdFromActivity(live);
                if (id != null && !id.isEmpty()) {
                    result = id;
                }
            }
        } catch (Throwable ignored) {
        }
        sLiveIdCache = result;
        sLiveIdCacheAt = now;
        return result;
    }

    /**
     * 当前页面「大概是哪个会话」：实时 id &gt; 进群时绑定的 id &gt; 最后来消息的会话。
     *
     * <p>只用于展示和排队键，**不能**当作发送前的证据 —— 后两级都是缓存。
     */
    /** 现在页面上打开的会话 id（巡逻要用它对一下「进对群没有」）。 */
    public static String currentPageConversation() {
        String live = liveConvId();
        if (live != null && !live.isEmpty()) {
            return live;
        }
        if (pageConvId != null && !pageConvId.isEmpty()) {
            return pageConvId;
        }
        return lastConvId == null ? "" : lastConvId;
    }

    /**
     * 此刻打开的这个页面，到底是不是目标群。
     *
     * <p>两条证据，能确定一条就够：
     * <ul>
     *   <li>会话 id 完全一致 —— 最硬；</li>
     *   <li>拿不到 id（抖音的聊天页常常挂在 MainActivity 的 fragment 里，
     *       intent 上没有会话参数）时，退化到比页面标题和群名。</li>
     * </ul>
     * 两条都判不出来就当作「不是」，宁可排队等一会儿，也不往错的群里发。
     */
    private static boolean pageMatches(String currentId, String conv, String convName,
                                       String evidence) {
        // 证据一：intent 里的会话 id 完全一致。最硬，但抖音的聊天页经常
        // 挂在 MainActivity 的 fragment 里，intent 上根本没有会话参数。
        if (currentId != null && !currentId.isEmpty() && currentId.equals(conv)) {
            return true;
        }
        // 证据二：页面顶部标题就是这个群的名字。
        //
        // 名字有两个来源：消息对象上的（常常是发言人昵称，不可靠），
        // 和「进这个群时读到的标题」（记在 Config 里，可靠）。两个都要试 ——
        // 以前只用消息带的名字，那是个昵称时标题永远对不上，回复就被无限挂起。
        String title = bareName(pageTitle);
        if (title.isEmpty()) {
            // 缓存里没有标题时**现读一次**。
            //
            // 桌宠搬到消息页之后，会话页不再有任何轮询（那正是返回键卡死的原因），
            // 所以 pageTitle 没人持续更新。这里只在「要发一句话之前」读一次，
            // 频率是「每次回复一次」而不是「每秒一次」，对主线程没有压力，
            // 又能保证串群判定拿到当前页面的真实标题。
            try {
                android.app.Activity now = ActivityTracker.current();
                if (now != null) {
                    title = bareName(nameOnly(titleFromUi(now)));
                    if (!title.isEmpty()) {
                        pageTitle = title;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (!title.isEmpty()) {
            String fromMessage = bareName(convName);
            String fromConfig = bareName(Config.sessionNameOf(conv));
            if (title.equals(fromMessage) || (!fromConfig.isEmpty() && title.equals(fromConfig))) {
                return true;
            }
        }
        // 证据三：屏幕上真的能看到「要回的那句话」。
        // 这是最直接的证据 —— 人就在这个会话里，当然看得见它。
        //
        // 注意：以前这里还有一条「三条证据都判不出来就当它是」的放行，
        // 那是「开了却不回」的补丁，代价是把回复发进错的群。
        // 现在宁可挂起等页面切过来（flushPending 会补发），也不赌。
        if (evidence != null) {
            String head = evidence.replaceAll("\\s", "");
            if (head.length() >= 6) {
                if (head.length() > 12) {
                    head = head.substring(0, 12);
                }
                String page = pageTalkText().replaceAll("\\s", "");
                if (!page.isEmpty() && page.contains(head)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 去掉群名尾部的人数后缀：「某某群 (183)」和「某某群」视为同一个。 */
    private static String bareName(String name) {
        if (name == null) {
            return "";
        }
        return name.replaceAll("\\s*[(（]\\d+[)）]\\s*$", "").trim();
    }

    /**
     * 给界面用的「只留名字」：面板上显示「群名 (37)」，但存进缓存 /
     * 和白名单 {@code name:群名} 比对时只能要「群名」本身。
     */
    public static String nameOnly(String label) {
        return bareName(label);
    }

    /**
     * 按页面标题判断「这个页面是哪个会话」。
     *
     * <p>两条线索，按可靠性排序：
     * <ol>
     *   <li>历史记录里学过「这个群名对应哪个 id」—— 最稳；</li>
     *   <li>标题和「最后一条消息的会话名」一致 —— 说明最后来的消息就是这个群的，
     *       借它的 id 用。这是冷启动时唯一的线索（还没学过名字），
     *       但必须**校验标题**：以前不校验，进新群时页面直接被绑到上一个群上，
     *       回复就跟着串群了。</li>
     * </ol>
     *
     * @return 认不出来返回 null，调用方当作「页面未知」，宁可不绑
     */
    public static String resolvePageConversation(String title) {
        String byName = resolveConversationByTitle(title);
        if (byName != null) {
            return byName;
        }
        String target = bareName(title);
        if (target.isEmpty()) {
            return null;
        }
        if (target.equals(bareName(lastConvName))
                && lastConvId != null && !lastConvId.isEmpty()) {
            return lastConvId;
        }
        return null;
    }

    /**
     * 按页面顶部标题反查会话 id。
     *
     * <p>抖音的聊天页基本都挂在 MainActivity 的 fragment 里，intent 上没有
     * 会话参数 —— 这时「顶部标题」是唯一能用的线索。
     * 用进群时记下的「id → 标题名」表反查，同名取最近活跃的那条。
     *
     * @return 认不出来返回 null。**不要**在失败时随便绑一个 id：
     *         绑错比不绑更糟，后面每一条回复都会跟着错。
     */
    public static String resolveConversationByTitle(String title) {
        String target = bareName(title);
        if (target.isEmpty()) {
            return null;
        }
        try {
            for (java.util.Map.Entry<String, String> entry : Config.orderedSeenSessions()) {
                if (target.equals(bareName(entry.getValue()))) {
                    return entry.getKey();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 把一句生成好的回复钉在它的会话上，等页面切过去再发。 */
    private static void hold(String conv, String text) {
        if (conv == null || conv.isEmpty() || text == null || text.isEmpty()) {
            return;
        }
        // 队列上限：按会话去重，但会话数量没有上限。一次刷很多群、
        // 或者长时间切来切去，这个表会一直变长（每条都压着 2 分钟才过期）。
        if (PENDING.size() >= 30) {
            String oldest = null;
            long oldestAt = Long.MAX_VALUE;
            for (java.util.Map.Entry<String, Long> e : PENDING_AT.entrySet()) {
                Long at = e.getValue();
                if (at != null && at < oldestAt) {
                    oldestAt = at;
                    oldest = e.getKey();
                }
            }
            if (oldest != null) {
                PENDING.remove(oldest);
                PENDING_AT.remove(oldest);
                Logs.add("大肥鱼群聊：待发队列满 30 条，丢掉最老的一条");
            }
        }
        // 两张表必须一起写：只写进去一张的话，flushPending 取到 text 却没有时间戳，
        // 「超过 2 分钟作废」那道判断就永远不成立，半小时前的旧话会被突然补发。
        synchronized (SEND_LOCK) {
            PENDING.put(conv, text);
            PENDING_AT.put(conv, System.currentTimeMillis());
        }
    }

    /**
     * 真正确认「发出去了」之后的记账，只此一处。
     *
     * <p>为什么必须集中：发送有两条路 —— 同步填字就点，
     * 和「先点开『按住说话』的假输入框、450ms 后再填」。以前只有同步那条记账，
     * 异步那条明明发出去了却没人记：记忆里缺一句、12 秒静默窗口也没开，
     * 于是回读聊天记录时把自己的话当成别人说的，转头又回了一句。
     */
    private static void afterSent(String conv, String text) {
        selfSendUntil = System.currentTimeMillis() + 12000L;
        if (conv != null && !conv.isEmpty()) {
            appendSentLog(conv, text);
            rememberTalk(conv, text, "我");
            // 发成功了就从待发队列里删掉，否则下次切回这个群会再发一遍
            PENDING.remove(conv);
            PENDING_AT.remove(conv);
            if (mySecSender == null || mySecSender.isEmpty()) {
                learnSelfConv = conv;
                learnSelfUntil = System.currentTimeMillis() + 10000L;
            }
        }
        Logs.add("大肥鱼群聊：已发送「" + text + "」");
        // 巡逻正在等这一句：发完立刻收尾返回消息页，不再干等 9 秒。
        try {
            SessionPatrol.onReplied(conv);
        } catch (Throwable ignored) {
        }
        // 先把输入法焦点放掉：发完文字，EditText 还拿着焦点，
        // 输入法就一直认为自己是「显示中」——之后每一次返回都被它吃掉，
        // 用户看到的就是「发了消息以后返回键没反应」。这一步必须在返回之前做。
        releaseImeFocus();
        // 用户自己点进群看的时候也一样：话说完就退回消息页，
        // 别把用户/巡逻留在会话里 —— 留久了返回键还会被输入法抢。
        goBackAfterSend(conv);
    }

    /**
     * 让输入法松手，把焦点从输入框上摘掉。
     *
     * <p>这是「发了消息之后返回键失灵」的直接原因：setText 之后输入框一直有焦点，
     * {@code mIsInputViewShown} 停在 true，之后每一下返回都先被输入法消费掉。
     * 摘焦点 + 显式 hideSoftInput 之后，返回键才会重新落到宿主身上。
     */
    private static void releaseImeFocus() {
        MAIN.post(() -> {
            try {
                android.app.Activity activity = ActivityTracker.current();
                if (activity == null) {
                    return;
                }
                View decor = activity.getWindow() == null
                        ? null : activity.getWindow().getDecorView();
                if (decor == null) {
                    return;
                }
                View focused = decor.findFocus();
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) activity
                                .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (imm != null && focused != null) {
                    imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
                }
                if (focused != null) {
                    focused.clearFocus();
                }
                // 输入框的内容已经发走了，别留残字
                EditText input = findEditText(decor, 0);
                if (input != null && input.getText() != null
                        && input.getText().length() > 0) {
                    input.setText("");
                }
                Logs.add("大肥鱼发送：已释放输入法焦点");
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * 发完这条，隔一秒多按一次返回，退回消息页。
     *
     * <p>延迟 1.5 秒是为了让刚发的气泡先上屏，不然看着像「字没了、人也没了」。
     * 只在页面「确实还是这个群、底部还有输入框」时才按，
     * 用户自己退出去了或者已经切到别的群，绝不再补一下返回。
     */
    private static void goBackAfterSend(final String conv) {
        MAIN.postDelayed(() -> {
            try {
                if (!Config.bool("fatfish_back_after_send", true)) {
                    return;
                }
                // 巡逻自己那一轮由 SessionPatrol.onReplied 收尾，这里再按就退两层
                if (SessionPatrol.busy()) {
                    return;
                }
                android.app.Activity activity = ActivityTracker.current();
                if (activity == null || activity.isFinishing()) {
                    return;
                }
                View decor = activity.getWindow() == null
                        ? null : activity.getWindow().getDecorView();
                // 还在不在会话页：有输入条（真 EditText 或「按住说话」）就算还在
                if (decor == null
                        || (findEditText(decor, 0) == null && findFakeInput(decor, 0) == null)) {
                    return;     // 已经退出来了，别再按
                }
                String now = currentPageConversation();
                if (conv != null && !conv.isEmpty() && now != null && !now.isEmpty()
                        && !now.equals(conv)) {
                    return;
                }
                // 第二次返回：第一次已经把输入面板收掉了，这一下才会真的退出会话。
                dispatchBackOnce();
                Logs.add("大肥鱼发送：已按返回退出会话页");
            } catch (Throwable ignored) {
            }
        }, 1500L);
    }

    /**
     * 退出会话页。
     *
     * <p>2026-12-07 实测两条路都不对：
     * 走 {@code OnBackPressedDispatcher} 时聊天页和消息列表在同一个 Activity，
     * 没有回调可弹 → finish 整个 MainActivity，直接退到桌面；
     * 直接派发 KeyEvent 又会把宿主的按键跟踪状态搞乱，
     * 之后用户自己按返回也像按了没反应。
     * 所以这里**点左上角那个返回箭头**：和用户手指点的是同一个 View，
     * 不碰按键状态，也不会越过宿主自己的拦截链。
     */
    private static void pressBackSafe(final android.app.Activity activity) {
        try {
            View decor = activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            View arrow = decor == null ? null : findBackArrow(decor, 0, new int[]{0}, new int[]{0});
            if (arrow != null && tapCenter(decor, arrow)) {
                Logs.add("大肥鱼发送：已点左上角返回，回到消息页");
                return;
            }
        } catch (Throwable ignored) {
        }
        // 找不到箭头才退回分发器（会退到桌面，所以只在前一条彻底失败时用）
        try {
            Object dispatcher = activity.getClass()
                    .getMethod("getOnBackPressedDispatcher").invoke(activity);
            if (dispatcher != null) {
                dispatcher.getClass().getMethod("onBackPressed").invoke(dispatcher);
                Logs.add("大肥鱼发送：没找到返回箭头，改用返回分发器");
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 找会话页左上角的返回箭头：顶部 300px 内、最靠左、看得见的可点击 View。
     *
     * <p>抖音这个箭头是个没文字没描述的 ImageView，只能按位置认。
     * best[0]/best[1] 是递归里传的「当前最优 x / 其 y」，用数组当可变引用。
     */
    private static View findBackArrow(View view, int depth, int[] bestX, int[] bestY) {
        if (view == null || depth > 30) {
            return null;
        }
        View best = null;
        try {
            if (view.isShown() && view.getWidth() > 0 && view.getHeight() > 0) {
                int[] loc = new int[2];
                view.getLocationOnScreen(loc);
                boolean top = loc[1] < 300 && loc[1] + view.getHeight() < 320;
                boolean narrow = view.getWidth() < view.getHeight() * 3;
                boolean clickable = view.isClickable() || view.getContentDescription() != null;
                if (top && narrow && clickable && loc[0] < bestX[0]) {
                    bestX[0] = loc[0];
                    bestY[0] = loc[1];
                    best = view;
                }
            }
        } catch (Throwable ignored) {
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findBackArrow(group.getChildAt(i), depth + 1, bestX, bestY);
                if (found != null) {
                    best = found;
                }
            }
        }
        return best;
    }

    /**
     * 当前页面对上了，就把存着的那句补发出去。
     *
     * <p>同一时刻只允许一条在路上（flushing 闸），否则 AI 的异步回调
     * 和页面切换回调会同时进 send()，两个人都往同一个输入框里塞字。
     */
    public static void flushPending() {
        if (flushing) {
            return;
        }
        // 补发也要看总开关：以前漏了这一道，用户关掉之后，
        // 队列里存着的回复还会在下一次页面切换时补发出去。
        if (!Config.fatFishGroupReply()) {
            if (!PENDING.isEmpty()) {
                PENDING.clear();
                PENDING_AT.clear();
                Logs.add("大肥鱼群聊：总开关已关，清掉待补发的回复");
            }
            return;
        }
        flushing = true;
        try {
            // 用「实时 id → 进群时绑定的 id → 最后来消息的会话」这条链找当前页面，
            // 但不能拿它直接当发布依据：后两级是缓存。下面还要过一道 pageMatches。
            String current = currentPageConversation();
            if (current == null || current.isEmpty()) {
                return;
            }
            String text = PENDING.get(current);
            if (text == null) {
                return;
            }
            Long at = PENDING_AT.get(current);
            long now = System.currentTimeMillis();
            // 存太久的那句已经不搭了，直接扔，不要隔半小时突然冒一句
            if (at != null && now - at > 120000L) {
                PENDING.remove(current);
                PENDING_AT.remove(current);
                Logs.add("大肥鱼群聊：存着的回复超过 2 分钟，作废");
                return;
            }
            // 补发同样要确认「人真的在这个群」。
            //
            // 以前只比 id，而 id 可能来自缓存：用户在 B 群，缓存还停在 A，
            // A 群那句待发的回复就被补进了 B 群。这是串群最直接的一条路。
            // 现在拿「这个群最后一句聊天」当证据，屏幕上能找到才发。
            if (!pageMatches(liveConvId(), current, Config.sessionNameOf(current),
                    lastTalkText(current))) {
                Logs.add("大肥鱼群聊：当前页面不是 " + shortId(current) + "，先不补发");
                return;
            }
            if (!Config.fatFishReplyAll()
                    && !allowedBySession(Config.fatFishSessionAllow(), current, lastConvName)) {
                PENDING.remove(current);
                PENDING_AT.remove(current);
                return;
            }
            PENDING.remove(current);
            PENDING_AT.remove(current);
            int flushResult = send(text);
            if (flushResult == SEND_OK) {
                afterSent(current, text);
                Logs.add("大肥鱼群聊：切到这个群，补发「" + text + "」");
            } else if (flushResult == SEND_DEFERRED) {
                // 输入框还停在「按住说话」，已经把那个假框点开了，
                // 450ms 后才真正填字发送 —— 这时既不能算成功，也不能重新入队，
                // 否则发完之后队列里还留着一份，切回来又发一遍。
                Logs.add("大肥鱼群聊：先展开了输入框，等它真正发出");
            } else {
                Logs.add("大肥鱼群聊：补发失败，重新存着");
                hold(current, text);
            }
        } finally {
            flushing = false;
        }
    }

    /**
     * 这个会话在不在白名单里。
     *
     * <p>白名单里的键有两种：
     * <ul>
     *   <li>会话 id —— 收到过消息就记下了，最准；</li>
     *   <li>{@code name:群名} —— 面板里从消息页直接看到、但还没收到过消息的群。
     *       抖音的消息对象上取不到可靠的会话名，这种就只能先按名字记着，
     *       等它真的来一条消息，再换成 id。</li>
     * </ul>
     */
    private static boolean allowedBySession(java.util.Set<String> allow,
                                            String conversation, String name) {
        if (conversation != null && allow.contains(conversation)) {
            return true;
        }
        // 群号形态：用户手动填的是群号（或面板里存的是 no:群号），
        // 消息这边只有会话 id —— 用记下来的映射对一次。
        if (conversation != null) {
            String groupNo = Config.groupNoOf(conversation);
            if (!groupNo.isEmpty() && allow.contains("no:" + groupNo)) {
                return true;
            }
        }
        // 名字多半是空的：Message#getConversationName 实测一直返回空串。
        // 面板里「全部群」那一列如果还没绑上 id，白名单里存的是 name:群名，
        // 而消息进来时 name 为空 —— 以前这里直接 return false，
        // 于是「群里明明拨到开了，它一句都不回」。用进群读标题学到的
        // id→名字 反查一次，这条链路才算闭合。
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() && conversation != null) {
            // 这里必须用「宽松取名」：后台消息的会话名不是从聊天页标题学来的，
            // sessionNameOf 会因为「不是标题」直接返回空，于是白名单里存的
            // name:群名 永远比不中 —— 用户看到的就是「这个群明明拨开了，却一句不回」。
            clean = Config.sessionNameLoose(conversation);
        }
        if (clean.isEmpty()) {
            return false;
        }
        if (allow.contains("name:" + clean)) {
            return true;
        }
        // 名字带人数后缀的情况：「某某群 (183)」和「某某群」视为同一个
        String bare = clean.replaceAll("\\s*[(（]\\d+[)）]\\s*$", "").trim();
        if (bare.length() > 0 && !bare.equals(clean) && allow.contains("name:" + bare)) {
            return true;
        }
        // 最后一道：按「名字」反查白名单里的每一个 id。
        //
        // 抖音的双人群（就两个人那个）同一个会话有两套 id：
        // 消息页/消息对象上是纯数字（7640309735589200418），
        // 而当初从 intent 里读到的可能是 0:1:<uid>:<uid> 这种形态。
        // 只比字符串就永远对不上 —— 用户明明开过，却一直判「不在白名单」。
        // 名字是同一份，用 id→名字 反查一遍就能接上。
        if (bare.isEmpty()) {
            return false;
        }
        for (String key : allow) {
            if (key == null || key.isEmpty() || key.startsWith("name:")) {
                continue;
            }
            String stored = Config.sessionNameLoose(key);
            if (stored == null || stored.isEmpty()) {
                continue;
            }
            String storedBare = stored.replaceAll("\\s*[(（]\\d+[)）]\\s*$", "").trim();
            if (!storedBare.isEmpty() && storedBare.equals(bare)) {
                Logs.add("大肥鱼群聊：白名单里 " + shortId(key) + " 和本会话是同一个群（"
                        + bare + "），按名字认下");
                return true;
            }
        }
        return false;
    }

    /** 消息创建时间（毫秒）。取不到返回 0（未知，交给节流兜底）。 */
    private static long timeOf(Object message) {
        try {
            Method m = noArg(message.getClass(), "getCreateTime", "getCreatedTime",
                    "getTimestamp", "getTime", "getCreateAt");
            if (m != null) {
                Object value = m.invoke(message);
                if (value instanceof Number) {
                    long t = ((Number) value).longValue();
                    if (t > 0 && t < 100000000000L) {
                        t *= 1000L;
                    }
                    return t;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** 回一次之后重新抽阈值：0=每条 1=3~5 条 2=10~16 条。 */
    private static String shortId(String id) {
        if (id == null) {
            return "";
        }
        return id.length() <= 8 ? id : id.substring(0, 8) + "…";
    }

    /**
     * 决策日志：这条消息为什么没回。
     *
     * <p>onMessage 里有十几处静默 return。群明明开着、消息也在进，
     * 就是不回 —— 以前日志里一条线索都没有，只能靠猜。
     * 现在每个关卡都留一句话，同一个群同一种原因 60 秒只写一次，不刷屏。
     */
    private static void why(String conv, String reason) {
        try {
            long now = System.currentTimeMillis();
            if (now - sWhySecAt >= 1000L) {
                sWhySecAt = now;
                sWhyInSec = 0;
            }
            if (sWhyInSec >= 2) {
                return;
            }
            String key = shortId(conv) + "/" + reason;
            Long last = WHY_AT.get(key);
            if (last != null && now - last < 60000L) {
                return;
            }
            if (WHY_AT.size() > 240) {
                WHY_AT.clear();
            }
            WHY_AT.put(key, now);
            sWhyInSec++;
            Logs.add("大肥鱼群聊：不回（" + reason + "）会话=" + shortId(conv));
        } catch (Throwable ignored) {
        }
    }

    /** 日志里只留一小截内容，够认出来就行。 */
    private static String brief(String text) {
        if (text == null) {
            return "";
        }
        String t = text.trim().replace('\n', ' ');
        return t.length() <= 16 ? t : t.substring(0, 16) + "…";
    }

    private static int thresholdOf(String conversation) {
        Integer cached = THRESHOLDS.get(conversation);
        if (cached != null) {
            return cached;
        }
        int need;
        switch (Config.fatFishGroupRate()) {
            case 0:
                need = 1;
                break;
            case 2:
                need = 10 + RANDOM.nextInt(7);
                break;
            default:
                need = 3 + RANDOM.nextInt(3);
        }
        THRESHOLDS.put(conversation, need);
        return need;
    }

    // ---------------- 界面操作 ----------------

    private static int send(String text) {
        Activity activity = ActivityTracker.current();
        if (activity == null) {
            return SEND_FAIL;
        }
        // 首选后台直发：不点输入框、不弹键盘，也就不会把返回键卡死。
        // 走界面填字那条路时，发完 EditText 一直拿着焦点，输入法停在
        // 「显示中」，宿主的返回拦截会一直认为「键盘还开着」——
        // 每一下返回都被它吃掉，这正是「发完消息返回键失灵」的根因。
        String directConv = currentPageConversation();
        if (directConv == null || directConv.isEmpty()) {
            directConv = conversationIdFromActivity(activity);
        }
        if (directConv != null && !directConv.isEmpty() && ImSender.send(directConv, text)) {
            afterSent(directConv, text);
            return SEND_OK;
        }
        View decorForFake = activity.getWindow() == null ? null
                : activity.getWindow().getDecorView();
        if (decorForFake != null && findEditText(decorForFake, 0) == null) {
            // 抖音的输入框在没聚焦时是个「按住 说话」的假框，
            // 点一下才会换成真正的 EditText，所以这里先点，再延时重试。
            View fake = findFakeInput(decorForFake, 0);
            if (fake != null) {
                // 这一下只是「展开了输入框」，字还没填、更没发出去。
                // 以前这里直接 return true，调用方立刻记成"已发送"：
                // 12 秒静默窗口白开、记忆里多一句根本没发出去的话，
                // 而真正失败的日志还藏在 diagnose 里没人看。
                final String conv = currentPageConversation();
                fake.performClick();
                // 2026-12-06：原来只等一次 450ms。真机上「按住 说话」换成真输入框
                // 要等输入法动画 + Flare 换节点，慢一点就错过，于是同一条回复反复
                // 「先存着」，看起来就是「开了会话大肥鱼却不回」。改成短轮询，
                // 最多 5 次 × 260ms（约 1.3 秒），拿到就立刻发，拿不到才放弃。
                MAIN.postDelayed(new Runnable() {
                    private int tries;

                    @Override
                    public void run() {
                        Activity again = ActivityTracker.current();
                        View decor = again == null || again.getWindow() == null ? null
                                : again.getWindow().getDecorView();
                        if (decor == null) {
                            return;
                        }
                        EditText input = findEditText(decor, 0);
                        if (input != null && input.isShown()) {
                            if (fillAndSend(input, decor, text)) {
                                afterSent(conv, text);
                            } else {
                                Logs.add("大肥鱼发送：输入框展开了但没发出去，先存着，切回来重试");
                                hold(conv, text);
                                // 输入框已经点开了，键盘也会跟着弹 —— 这里不收回，
                                // 用户按返回第一下就只是关输入法，看起来像「返回失灵」。
                                hideIme(decor, true);
                            }
                            return;
                        }
                        if (tries++ < 4) {
                            MAIN.postDelayed(this, 260L);
                            return;
                        }
                        diagnose(decor);
                        Logs.add("大肥鱼发送：点了输入框也没出 EditText（重试 5 次），先存着");
                        hold(conv, text);
                        hideIme(decor, true);
                    }
                }, 400L);
                return SEND_DEFERRED;
            }
        }
        // 不再用 Activity 类名判断（抖音聊天页在 MainActivity 里切页，类名不含 chat）。
        // 直接看页面里有没有那个输入框，有就是在聊天页。
        View decor = activity.getWindow() == null ? null
                : activity.getWindow().getDecorView();
        if (decor == null) {
            return SEND_FAIL;
        }
        EditText input = findEditText(decor, 0);
        if (input == null || !input.isShown()) {
            diagnose(decor);
            return SEND_FAIL;
        }
        try {
            input.setSelected(true);
            typeHuman(input, text);
        } catch (Throwable ignored) {
        }
        // 关键校验：抖音输入框停在表情模式时，setText 会被吞掉，
        // 里面留着的还是表情 —— 这时点发送就是发表情（群里那串狗头）。
        // 所以先确认「输入框里现在确实是我们想发的那句话」，不是就别按发送。
        if (!contentMatches(input, text)) {
            Logs.add("大肥鱼发送：输入框里不是要发的文字（多半停在表情模式），放弃本次");
            try {
                input.setText("");
            } catch (Throwable ignored) {
            }
            return SEND_FAIL;
        }
        // 发送键未必是「最右边那个 View」：抖音输入栏里还有表情、加号、语音，
        // 结构一变就点不准。这里把输入框右侧所有小控件都当候选，
        // 挨个点、每下之后看输入框清没清空 —— 清了就是点对了。
        // 打完字立刻点发送。原来这里有一句 sleep(180~440ms) 想模拟
        // 「扫一眼再按」，但它跑在主线程上，直接把这 0.2~0.4 秒的按键分发
        // 也一起挡住了 —— 返回键卡死的另一半原因就是它。
        // 拟人节奏已经由 onMessage 里 1.5~4.3 秒的 thinkDelay 承担，这里不必再睡。
        java.util.List<View> candidates = sendCandidates(decor, input);
        boolean ok = false;
        if (!candidates.isEmpty()) {
            ok = tapCenter(decor, candidates.get(0));
            tapNextCandidate(input, decor, candidates, 1);
        } else {
            ok = trySend(input, decor);
        }
        verifySent(input, decor);
        return ok ? SEND_OK : SEND_FAIL;
    }

    /** 从自身往上最多 8 层依次 performClick，任一层返回 true 就算点中。 */
    private static boolean clickWithParents(View view) {
        View current = view;
        for (int i = 0; i < 8 && current != null; i++) {
            try {
                if (current.performClick()) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /** 补一次回车：很多输入框 imeOptions 是 actionSend，回车即发送。 */
    /** 在输入框右侧派发一次点击。 */
    private static int dp(android.content.Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** 只打一次：把页面里的输入框、可点击文字、发送相关节点记下来。 */
    private static void diagnose(View decor) {
        if (diagnosed) {
            return;
        }
        diagnosed = true;
        try {
            java.util.List<String> edits = new java.util.ArrayList<>();
            java.util.List<String> texts = new java.util.ArrayList<>();
            collect(decor, 0, edits, texts);
            Logs.add("发送诊断 EditText=" + edits.size() + " → " + edits);
            Logs.add("发送诊断 文字/描述 → " + texts);
        } catch (Throwable ignored) {
        }
    }

    private static void collect(View view, int depth,
                                java.util.List<String> edits, java.util.List<String> texts) {
        if (view == null || depth > 26 || texts.size() > 60) {
            return;
        }
        if (view instanceof EditText) {
            EditText e = (EditText) view;
            edits.add(view.isShown() + "|hint=" + e.getHint() + "|id="
                    + safeId(view) + "|txt=" + cut(e.getText()));
        }
        CharSequence text = null;
        CharSequence desc = view.getContentDescription();
        if (view instanceof android.widget.TextView) {
            text = ((android.widget.TextView) view).getText();
        }
        if (view.isClickable() && (notEmpty(text) || notEmpty(desc))) {
            texts.add(cut(text) + "/" + cut(desc) + "/id=" + safeId(view));
        }
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                collect(g.getChildAt(i), depth + 1, edits, texts);
            }
        }
    }

    private static boolean notEmpty(CharSequence c) {
        return c != null && c.length() > 0;
    }

    private static String cut(CharSequence c) {
        if (c == null) {
            return "null";
        }
        String s = c.toString();
        return s.length() > 14 ? s.substring(0, 14) + "…" : s;
    }

    private static String safeId(View v) {
        try {
            return v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable t) {
            return String.valueOf(v.getId());
        }
    }

    /** 填文字 + 点发送。 */
    private static boolean fillAndSend(EditText input, View decor, String text) {
        try {
            input.requestFocus();
            // 抢到焦点后立刻把软键盘收掉：填字走的是 setText，不需要键盘。
            // 不收的话键盘会一直挂在会话页上 —— 用户按返回，第一下被输入法吃掉，
            // 页面不动，看起来就是「开了会话大肥鱼就不能返回」。
            hideIme(decor);
            typeHuman(input, text);
        } catch (Throwable ignored) {
        }
        // 和同步那条路一样先验一下内容：输入框停在表情模式时 setText 会被吞，
        // 这时按发送发出去的是表情，不是我们要说的那句话。
        if (!contentMatches(input, text)) {
            Logs.add("大肥鱼发送：输入框里不是要发的文字（多半停在表情模式），放弃本次");
            try {
                input.setText("");
            } catch (Throwable ignored) {
            }
            hideIme(decor, true);
            return false;
        }
        boolean ok = trySend(input, decor);
        verifySent(input, decor);
        if (!ok) {
            diagnose(decor);
        }
        // 发完（或失败）都收键盘、放掉焦点，绝不把输入法留在会话页上。
        hideIme(decor, true);
        // 面板靠「派发一次返回」收：实测宿主拿到返回第一件事就是关这个面板，
        // 比自己去找 ⊞ 开关可靠得多（那个开关没有 id 也没有描述，只能按位置猜）。
        // 这一次返回只关面板，不会退会话 —— 退会话是 goBackAfterSend 的第二次。
        dispatchBackOnce();
        return ok;
    }

    /**
     * 派发一次返回给宿主（只按一次，不做判断）。
     *
     * <p>宿主收到返回的第一件事就是关掉自己的输入面板；面板关掉之后，
     * 下一次返回才会退出会话页。两件事分开做，才不会像「一路按到底」那样
     * 把用户直接踹出抖音。
     */
    private static void dispatchBackOnce() {
        try {
            android.app.Activity activity = ActivityTracker.current();
            if (activity == null || activity.isFinishing()) {
                return;
            }
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
            Logs.add("大肥鱼发送：已派发一次返回（收面板）");
        } catch (Throwable ignored) {
        }
    }

    /** 收起输入法并把焦点从输入框上摘掉。页面没输入框时什么也不做。 */
    public static void hideIme() {
        try {
            Activity activity = ActivityTracker.current();
            View decor = activity == null || activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            hideIme(decor, true);
        } catch (Throwable ignored) {
        }
    }

    private static void hideIme(View decor) {
        hideIme(decor, false);
    }

    private static void hideIme(View decor, boolean clearFocus) {
        if (decor == null) {
            return;
        }
        try {
            View focus = decor.findFocus();
            Object service = decor.getContext()
                    .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (!(service instanceof android.view.inputmethod.InputMethodManager)) {
                return;
            }
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) service;
            if (focus != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
                if (clearFocus) {
                    focus.clearFocus();
                }
            } else {
                imm.hideSoftInputFromWindow(decor.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 输入框里的内容是不是正好等于要发的那句（含表情时一律判否）。 */
    private static boolean contentMatches(EditText input, String text) {
        try {
            android.text.Editable editable = input.getText();
            if (editable == null) {
                return false;
            }
            android.text.style.ImageSpan[] spans = editable.getSpans(
                    0, editable.length(), android.text.style.ImageSpan.class);
            if (spans != null && spans.length > 0) {
                return false;   // 里面还有表情
            }
            String now = editable.toString().trim();
            return now.equals(text == null ? "" : text.trim());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 用 ViewRootImpl 派发一次真实触摸。
     *
     * <p>抖音的发送键是自绘 View，没有点击监听，performClick() 返回 true 但其实
     * 什么都不会发生 —— 之前就是「日志写着已发送、群里啥也没有」。
     * 必须走真实触摸事件，才会走到它自己的手势处理里。
     */
    /**
     * 把模型的话修成像人在群里随口说的。
     *
     * <p>模型天生爱写完整句：句号、感叹号、「确实」、「您」、「总的来说」。
     * 这些在作文里没问题，在微信里一眼就是机器 —— 真人发消息很少打句号，
     * 更不会说「您」。这里做的是「减法」：不改意思，只把书面腔去掉。
     */
    private static String humanizeReply(String raw) {
        if (raw == null) {
            return "";
        }
        String t = raw.trim().replace("\n", " ").replace("\"", "");
        // 引号、书名号是模型给自己加的解释性标点
        t = t.replaceAll("^[「『\"']+|[」』\"']+$", "").trim();
        t = t.replace("您", "你");
        // 用户明确不要北方方言字眼。提示词里已经写了「不用方言词」，但模型偶尔还是漏，
        // 这里再兜一层：只做词一级替换，不碰「整活/整理」这种多义用法。
        t = t.replace("咋样", "怎么样")
                .replace("咋", "怎么")
                .replace("啥", "什么")
                .replace("得嘞", "好")
                .replace("老铁", "朋友")
                .replace("整挺好", "挺好")
                .replace("嗷", "啊")
                .replace("呗", "")
                .replace("咱", "我");
        // 开头的书面连词：群里没人这么起话
        t = t.replaceAll("^(不过|因此|所以|总之|总的来说|值得注意的是|另外|此外)[，,、\\s]+", "");
        // 中间的感叹号没有语气价值，换成逗号；句末的句号/感叹号直接去掉
        t = t.replace("！", "，").replace("!", "，");
        t = t.replaceAll("[。！!，,、\\s]+$", "");
        // 连续标点收一下
        t = t.replaceAll("[，,]{2,}", "，");
        t = t.trim();
        if (t.isEmpty()) {
            return "";
        }
        // 太长就按标点截，别在半句话上砍断
        if (t.length() > 34) {
            int cut = -1;
            for (int i = 0; i < t.length() && i < 34; i++) {
                char c = t.charAt(i);
                if (c == '，' || c == ',' || c == '？' || c == '?') {
                    cut = i;
                }
            }
            t = cut >= 10 ? t.substring(0, cut) : t.substring(0, 34);
        }
        return t.length() < 2 ? "" : t;
    }

    /**
     * 看到消息到开口，中间要有一段「想」的时间。
     *
     * <p>被点名回得快（人在线、直接被叫），平常接话慢一点，
     * 而且每次都不同 —— 固定 2 秒回复比不回还像脚本。
     */
    private static long thinkDelay(boolean mentioned) {
        long base = mentioned ? 600L : 1500L;
        long span = mentioned ? 900L : 2800L;
        return base + (long) (RANDOM.nextDouble() * span);
    }

    /**
     * 像人一样把字打进去：先敲大半，停一下，再补完。
     *
     * <p>一次性 setText 是「粘贴」，抖音的输入框不会逐字重绘，
     * 服务端看到的编辑行为也只有一个瞬时事件。分两段、中间留 100~300ms，
     * 才像真的在敲。总耗时控制在 0.5 秒内，不能把主线程焊住。
     */
    private static void typeHuman(EditText input, String text) {
        if (input == null) {
            return;
        }
        String value = text == null ? "" : text;
        if (value.length() < 6) {
            input.setText(value);
            input.setSelection(value.length());
            return;
        }
        // 2026-12-06 关键修复：这里原来有两处 SystemClock.sleep（合计 170~420ms），
        // 而 send() 又在主线程上多睡 180~440ms —— 一次发送能把主线程焊住
        // 0.35~0.9 秒。返回键的 DOWN/UP 分发全在主线程，被拖住之后 KeyEvent
        // 的跟踪状态就断了，宿主那句 onBackPressed() 不再执行 ——
        // 用户看到的就是「一进会话开了会话大肥鱼，返回就卡死」。
        // 两段 setText 保留（服务端能看到两次编辑事件，比一次性粘贴自然），
        // 但停顿交给调用方的 postDelayed 承接，主线程一秒都不睡。
        int cut = Math.max(2, value.length() * 2 / 3);
        input.setText(value.substring(0, cut));
        input.setSelection(cut);
        input.setText(value);
        input.setSelection(value.length());
    }

    /** 对外暴露一次真实点击（会话行、坐标点击都用它）。 */
    public static boolean tapAt(View decor, float x, float y) {
        return dispatchPointer(decor, x, y);
    }

    private static boolean dispatchPointer(View decor, float x, float y) {
        try {
            long now = android.os.SystemClock.uptimeMillis();
            android.view.MotionEvent down = android.view.MotionEvent.obtain(
                    now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
            android.view.MotionEvent up = android.view.MotionEvent.obtain(
                    now, now + 60, android.view.MotionEvent.ACTION_UP, x, y, 0);
            Object viewRoot = null;
            try {
                java.lang.reflect.Method getter = decor.getClass().getMethod("getViewRootImpl");
                viewRoot = getter.invoke(decor);
            } catch (Throwable ignored) {
            }
            boolean sent = false;
            if (viewRoot != null) {
                try {
                    java.lang.reflect.Method dispatch = viewRoot.getClass()
                            .getMethod("dispatchPointerEvent", android.view.MotionEvent.class);
                    dispatch.invoke(viewRoot, down);
                    dispatch.invoke(viewRoot, up);
                    sent = true;
                } catch (Throwable ignored) {
                }
            }
            if (!sent) {
                decor.dispatchTouchEvent(down);
                decor.dispatchTouchEvent(up);
            }
            down.recycle();
            up.recycle();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 点某个控件的正中心。
     *
     * <p>坐标取自真实控件的位置，所以不会像以前那样「按屏幕右侧固定 42dp 瞎点」——
     * 那个位置离表情键只有一两毫米，偏一点就把表情面板点出来了。
     */
    private static boolean tapCenter(View decor, View target) {
        try {
            if (target.getWidth() <= 0 || target.getHeight() <= 0) {
                return false;
            }
            int[] loc = new int[2];
            target.getLocationOnScreen(loc);
            return dispatchPointer(decor,
                    loc[0] + target.getWidth() / 2f,
                    loc[1] + target.getHeight() / 2f);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 输入框右侧那一排小控件（发送/表情/加号…），按从右到左排。 */
    private static java.util.List<View> sendCandidates(View decor, View input) {
        java.util.List<View> list = new java.util.ArrayList<View>();
        try {
            int[] inLoc = new int[2];
            input.getLocationOnScreen(inLoc);
            int centerY = inLoc[1] + input.getHeight() / 2;
            int band = Math.max(dp(input.getContext(), 40), input.getHeight());
            int guard = 0;
            java.util.ArrayDeque<View> queue = new java.util.ArrayDeque<View>();
            queue.add(decor);
            while (!queue.isEmpty() && guard++ < 6000) {
                View view = queue.poll();
                if (view == null || !view.isShown() || view == input) {
                    continue;
                }
                int[] loc = new int[2];
                view.getLocationOnScreen(loc);
                int mid = loc[1] + view.getHeight() / 2;
                boolean sameRow = Math.abs(mid - centerY) < band;
                boolean rightSide = loc[0] > inLoc[0] + input.getWidth() * 0.8;
                boolean small = view.getWidth() > 0 && view.getWidth() < input.getHeight() * 3
                        && view.getHeight() > 0 && view.getHeight() < input.getHeight() * 2;
                if (sameRow && rightSide && small && !looksLikeEmoji(view)) {
                    list.add(view);
                }
                if (view instanceof ViewGroup) {
                    ViewGroup group = (ViewGroup) view;
                    for (int i = 0; i < group.getChildCount(); i++) {
                        queue.add(group.getChildAt(i));
                    }
                }
            }
            java.util.Collections.sort(list, new java.util.Comparator<View>() {
                @Override
                public int compare(View a, View b) {
                    int[] la = new int[2];
                    int[] lb = new int[2];
                    a.getLocationOnScreen(la);
                    b.getLocationOnScreen(lb);
                    return lb[0] - la[0];
                }
            });
        } catch (Throwable ignored) {
        }
        return list;
    }

    /** 上一个候选点完 350ms 还没清空输入框，就试下一个。 */
    private static void tapNextCandidate(final EditText input, final View decor,
                                         final java.util.List<View> list, final int index) {
        if (index >= list.size()) {
            return;
        }
        MAIN.postDelayed(() -> {
            try {
                if (input.getText() == null || input.getText().length() == 0) {
                    return;     // 已经发出去了
                }
                tapCenter(decor, list.get(index));
                tapNextCandidate(input, decor, list, index + 1);
            } catch (Throwable ignored) {
            }
        }, 350L);
    }

    /** 这个 View 是不是表情键（id / 描述里带 emoji、expression、face、表情）。 */
    private static boolean looksLikeEmoji(View view) {
        try {
            String id = "";
            if (view.getId() != View.NO_ID) {
                id = view.getResources().getResourceEntryName(view.getId());
            }
            CharSequence desc = view.getContentDescription();
            String text = (id + " " + (desc == null ? "" : desc.toString())).toLowerCase();
            return text.contains("emoji") || text.contains("expression")
                    || text.contains("face") || text.contains("表情");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 点发送：先按资源 id 找（抖音那是个粉色圆 + 纸飞机，没有文字也没有描述），
     * 再按位置兜底，最后按坐标 + 回车双保险。
     */
    private static boolean trySend(EditText input, View decor) {
        View send = findSendById(decor, 0);
        if (send == null) {
            send = findSendByPosition(decor, input);
        }
        if (send != null && looksLikeEmoji(send)) {
            send = null;   // 找到的是表情键，不能用
        }
        if (send != null && tapCenter(decor, send)) {
            return true;
        }
        // 输入法 action 兜底：抖音输入框配了 actionSend，走这条不会误触其它键
        try {
            int action = input.getImeOptions()
                    & android.view.inputmethod.EditorInfo.IME_MASK_ACTION;
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || action == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                input.onEditorAction(action);
                return true;
            }
        } catch (Throwable ignored) {
        }
        // 关键：不再按坐标「往屏幕右下角硬点」。
        // 以前那一下经常点到发送键旁边的表情按钮，表情面板一弹出来，
        // 后续的点击/回车就把表情发出去了 —— 群里那串狗头就是这么来的。
        // 宁可这次不发，也不乱点。
        Logs.add("大肥鱼发送：没找到发送按钮，本次放弃（不乱点）");
        return false;
    }

    /**
     * 发送失败时把输入框这一排的真实结构打进日志（只打一次）。
     *
     * <p>抖音 41.5 的发送键既没有明文也没有 contentDescription，
     * 靠猜 id/位置经常点到旁边的容器上 —— 点完看着「发出去了」，
     * 其实字还在输入框里。要修就得先看清这一排到底有哪些 View。
     */
    private static void dumpInputRow(EditText input) {
        if (inputDumped || input == null) {
            return;
        }
        inputDumped = true;
        try {
            View row = input;
            for (int i = 0; i < 3 && row.getParent() instanceof View; i++) {
                row = (View) row.getParent();
            }
            StringBuilder sb = new StringBuilder();
            collectRow(row, sb, 0, new int[]{40});
            Logs.add("大肥鱼发送：输入框结构 " + sb);
        } catch (Throwable t) {
            Logs.add("大肥鱼发送：结构 dump 失败 " + t.getClass().getSimpleName());
        }
    }

    private static boolean inputDumped;

    private static void collectRow(View view, StringBuilder sb, int depth, int[] budget) {
        if (view == null || budget[0] <= 0 || depth > 8) {
            return;
        }
        budget[0]--;
        try {
            String id = "";
            try {
                if (view.getId() != View.NO_ID) {
                    id = view.getResources().getResourceEntryName(view.getId());
                }
            } catch (Throwable ignored) {
            }
            int[] loc = new int[2];
            view.getLocationOnScreen(loc);
            CharSequence desc = view.getContentDescription();
            sb.append('[').append(view.getClass().getSimpleName())
                    .append(id.isEmpty() ? "" : "#" + id)
                    .append(' ').append(loc[0]).append(',').append(loc[1])
                    .append(' ').append(view.getWidth()).append('x').append(view.getHeight())
                    .append(view.isShown() ? " 显" : " 隐")
                    .append(view.isClickable() ? " 可点" : "")
                    .append(desc == null || desc.length() == 0 ? "" : " desc=" + desc)
                    .append("] ");
        } catch (Throwable ignored) {
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount() && budget[0] > 0; i++) {
                collectRow(group.getChildAt(i), sb, depth + 1, budget);
            }
        }
    }

    /**
     * 发送后校验：文字还留在输入框，说明这一下根本没发出去。
     *
     * <p>以前不管成没成都记「已发送」，结果输入框里攒着一句「说得好」，
     * 谁一碰发送键就出去了 —— 看起来就像模块在乱刷。
     * 现在失败就再试一次，还不行就清空，绝不留残字。
     */
    private static void verifySent(final EditText input, final View decor) {
        MAIN.postDelayed(() -> {
            try {
                if (input.getText() == null || input.getText().length() == 0) {
                    Logs.add("大肥鱼发送：确认已进入聊天（输入框已清空）");
                    return;
                }
                Logs.add("大肥鱼发送：文字还在输入框，重试一次");
                dumpInputRow(input);
                trySend(input, decor);
                MAIN.postDelayed(() -> {
                    try {
                        if (input.getText() != null && input.getText().length() > 0) {
                            input.setText("");
                            input.setSelection(0);
                            Logs.add("大肥鱼发送：重试仍失败，已清空输入框");
                        }
                    } catch (Throwable ignored) {
                    }
                }, 700L);
            } catch (Throwable ignored) {
            }
        }, 500L);
    }

    /** 「按住 说话 / 发消息」那个假输入框。 */
    private static View findFakeInput(View view, int depth) {
        if (view == null || depth > 24) {
            return null;
        }
        if (view instanceof android.widget.TextView && view.isShown()) {
            CharSequence text = ((android.widget.TextView) view).getText();
            CharSequence hint = ((android.widget.TextView) view).getHint();
            if (contains(text, "按住") || contains(hint, "按住")
                    || contains(text, "发消息") || contains(hint, "发消息")) {
                return view;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findFakeInput(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean contains(CharSequence value, String key) {
        return value != null && value.toString().contains(key);
    }

    /**
     * 找聊天输入框。
     *
     * <p>不能「返回第一个可见 EditText」：聊天页里可能还有表情面板的搜索框、
     * 输入法自己的输入框，第一个未必是聊天框。以前就是往错的框里 setText，
     * 看着文字一直在跳，群里一条都没有。
     *
     * <p>现在按特征打分：hint 是「发消息/按住说话」、在屏幕下半部分、够宽、
     * 有焦点 —— 分最高的那个才是聊天框。
     */
    private static EditText findEditText(View decor, int depth) {
        java.util.List<EditText> all = new java.util.ArrayList<EditText>();
        collectEditTexts(decor, all, 0);
        if (all.isEmpty()) {
            return null;
        }
        int screenH = decor.getResources().getDisplayMetrics().heightPixels;
        int screenW = decor.getResources().getDisplayMetrics().widthPixels;
        EditText best = null;
        int bestScore = -1;
        for (EditText edit : all) {
            int score = 0;
            CharSequence hint = edit.getHint();
            String hintText = hint == null ? "" : hint.toString();
            if (hintText.contains("发消息") || hintText.contains("按住")
                    || hintText.contains("说点什么")) {
                score += 50;
            }
            int[] loc = new int[2];
            edit.getLocationOnScreen(loc);
            if (loc[1] > screenH * 0.55) {
                score += 30;
            }
            if (edit.getWidth() > screenW * 0.4) {
                score += 20;
            }
            if (edit.isFocused()) {
                score += 10;
            }
            if (score > bestScore) {
                bestScore = score;
                best = edit;
            }
        }
        return best;
    }

    private static void collectEditTexts(View view, java.util.List<EditText> out, int depth) {
        if (view == null || depth > 30 || out.size() > 20) {
            return;
        }
        if (view instanceof EditText && view.isShown()) {
            out.add((EditText) view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectEditTexts(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** 按资源 id 找发送键：抖音一般叫 xxx_send / send_btn 之类。 */
    private static View findSendById(View view, int depth) {
        if (view == null || depth > 30) {
            return null;
        }
        try {
            String id = view.getResources().getResourceEntryName(view.getId());
            if (id != null) {
                String lower = id.toLowerCase();
                if (lower.contains("send") && view.isShown()) {
                    return view;
                }
            }
        } catch (Throwable ignored) {
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findSendById(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * 位置兜底：输入框右侧、和输入框同一水平线上、最靠右的可点击 View。
     * 抖音的粉色发送键正好在这个位置。
     */
    private static View findSendByPosition(View decor, View input) {
        try {
            int[] inLoc = new int[2];
            int[] loc = new int[2];
            input.getLocationOnScreen(inLoc);
            int centerY = inLoc[1] + input.getHeight() / 2;
            int screenW = decor.getWidth() > 0 ? decor.getWidth()
                    : input.getResources().getDisplayMetrics().widthPixels;
            int rightEdge = screenW - dp(input.getContext(), 110);
            View best = null;
            int bestX = Integer.MIN_VALUE;
            java.util.ArrayDeque<View> queue = new java.util.ArrayDeque<>();
            queue.add(decor);
            int guard = 0;
            while (!queue.isEmpty() && guard++ < 4000) {
                View view = queue.poll();
                if (view == null || !view.isShown()) {
                    continue;
                }
                view.getLocationOnScreen(loc);
                int mid = loc[1] + view.getHeight() / 2;
                if (Math.abs(mid - centerY) < input.getHeight() * 2
                        && loc[0] >= rightEdge - 10
                        && view.getWidth() > 0 && view.getWidth() < input.getHeight() * 3) {
                    if (loc[0] > bestX) {
                        bestX = loc[0];
                        best = view;
                    }
                }
                if (view instanceof ViewGroup) {
                    ViewGroup group = (ViewGroup) view;
                    for (int i = 0; i < group.getChildCount(); i++) {
                        queue.add(group.getChildAt(i));
                    }
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    private static View findSend(View view, int depth) {
        if (view == null || depth > 30) {
            return null;
        }
        if (view instanceof TextView && view.isShown() && view.isClickable()) {
            CharSequence text = ((TextView) view).getText();
            CharSequence desc = view.getContentDescription();
            if ((text != null && "发送".contentEquals(text))
                    || (desc != null && desc.toString().contains("发送"))) {
                return view;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findSend(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // ---------------- 消息字段 ----------------

    private static String conversationOf(Object message) {
        try {
            if (getConversationId == null) {
                getConversationId = noArg(message.getClass(),
                        "getConversationId", "getConvId", "getConversation");
            }
            if (getConversationId == null) {
                return null;
            }
            Object value = getConversationId.invoke(message);
            return value == null ? null : String.valueOf(value);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 会话显示名：优先用消息自带的名称，没有就空（面板里显示 id 尾号）。 */
    /**
     * 发送者昵称（用来拼「@某某 」）。
     *
     * <p>抖音的消息对象上字段名各版本不一样，这里按常见的几个挨个试；
     * 都取不到就返回空，那就不加 @，只保证「被点名一定回」。
     */
    /**
     * 从「@情 在干嘛」里把「情」抠出来。
     *
     * <p>抖音的 @ 后面直接跟名字，再用空格（有时是全角空格/不换行空格）断开。
     * 遇到标点也停，避免把整句吞进去。
     */
    /**
     * 把消息对象里所有「无参、返回字符串/数字/布尔」的取值方法都试一遍。
     *
     * <p>用来找发送者昵称：{@code getConversationName} 一直是空的，
     * 但对象上未必没有别的口子（比如 sender 相关的方法）。
     * 只打前几条消息，找到就够。
     */
    private static String probeMessage(Object message) {
        StringBuilder sb = new StringBuilder();
        try {
            for (Method m : message.getClass().getMethods()) {
                if (m.getParameterTypes().length != 0) {
                    continue;
                }
                String name = m.getName();
                if ("hashCode".equals(name) || "toString".equals(name) || "getClass".equals(name)) {
                    continue;
                }
                Class<?> type = m.getReturnType();
                boolean simple = type == String.class || CharSequence.class.isAssignableFrom(type)
                        || type == int.class || type == long.class || type == boolean.class;
                if (!simple) {
                    continue;
                }
                try {
                    Object value = m.invoke(message);
                    if (value == null) {
                        continue;
                    }
                    String text = String.valueOf(value);
                    if (text.isEmpty()) {
                        continue;
                    }
                    if (text.length() > 28) {
                        text = text.substring(0, 28);
                    }
                    sb.append(name).append("=").append(text).append(" ");
                } catch (Throwable ignored) {
                }
                if (sb.length() > 700) {
                    break;
                }
            }
        } catch (Throwable t) {
            sb.append("ERR ").append(t);
        }
        return sb.toString();
    }

    /**
     * 正文里有没有「@我」。
     *
     * <p>抖音的 @ 后面有时带一个空格（甚至有全角空格），
     * {@code "@情"}/{@code "@ 情"} 都得算。以前只比对 {@code "@" + 昵称}，
     * 中间一有空格就漏，表现就是「明明艾特了，它装没看见」。
     */
    private static boolean mentionsName(String content, String name) {
        if (content == null || name == null || name.isEmpty()) {
            return false;
        }
        if (content.contains("@" + name)) {
            return true;
        }
        String compact = content.replaceAll("[\\s\\u00A0\\u3000]", "");
        return compact.contains("@" + name.replaceAll("[\\s\\u00A0\\u3000]", ""));
    }

    private static String atNameIn(String content) {
        if (content == null) {
            return "";
        }
        int at = content.indexOf('@');
        if (at < 0) {
            return "";
        }
        int end = at + 1;
        while (end < content.length() && end - at <= 20) {
            char c = content.charAt(end);
            if (c == ' ' || c == '\u00A0' || c == '\u3000' || c == ':' || c == '：'
                    || c == ',' || c == '，' || c == '。' || c == '\n' || c == '\r'
                    || c == '?' || c == '？' || c == '!' || c == '！') {
                break;
            }
            end++;
        }
        return content.substring(at + 1, end).trim();
    }

    private static String senderNameOf(Object message) {
        if (message == null) {
            return "";
        }
        try {
            if (!nicknameProbed) {
                nicknameProbed = true;
                nicknameMethod = noArg(message.getClass(),
                        "getSenderNickname", "getNickname", "getSenderName",
                        "getDisplayName", "getSenderDisplayName");
                if (nicknameMethod == null) {
                    Logs.add("大肥鱼说话人：Message 上没有昵称方法，改用发送者 id 尾号做别名");
                }
            }
            Method m = nicknameMethod;
            if (m == null) {
                return "";
            }
            Object value = m.invoke(message);
            if (value instanceof CharSequence) {
                String text = value.toString().trim();
                // 有些版本这个「昵称」返回的其实是会话名甚至正文，太长的不要
                if (text.length() > 0 && text.length() <= 20 && !looksLikeSentence(text)) {
                    return text;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /**
     * 这句话是谁说的 —— 喂给模型看的「人」。
     *
     * <p>为什么要一个别名而不是直接要昵称：抖音 41.x 的 Message 上
     * 根本没有 getSenderNickname 这类方法（日志里 name= 一直是空），
     * 猜是猜不出来的。但 {@code getSecSender()} 有值，而且稳定。
     * 于是退一步：能拿到昵称就用昵称，拿不到就用发送者 id 的尾号做别名
     * （{@code 群友·4F2A}）。
     *
     * <p>模型不需要知道真名，它只需要分清「这几句是不是同一个人说的」。
     * 有别名就够 —— 这正是「针对性回复」的地基：分不清谁是谁，
     * 就只能对着空气回一句「你说得对」。
     */
    private static String speakerOf(Object message) {
        String name = senderNameOf(message);
        if (!name.isEmpty()) {
            return name;
        }
        String uid = fieldOf(message, "sender");
        if (uid.isEmpty()) {
            uid = senderIdByMethod(message);
        }
        if (uid.isEmpty()) {
            String sec = secSenderOf(message);
            if (sec == null || sec.isEmpty()) {
                return "群友";
            }
            uid = sec;
        }
        // 之前从聊天页气泡里认出来的名字，按 uid 记住，后面直接复用
        String known = SPEAKER_NAMES.get(uid);
        if (known != null && !known.isEmpty()) {
            return known;
        }
        String tail = uid.length() <= 4 ? uid : uid.substring(uid.length() - 4);
        return "群友·" + tail;
    }

    /** 取发送者 id 用的 getter，第一次找到就缓存 —— 这条在热路径上，不能每次遍历方法表。 */
    private static Method senderIdMethod;
    private static boolean senderIdProbed;

    /**
     * 发送者 id，用来区分「谁在说话」。
     *
     * <p>抖音 41.x 的 {@code Message#toString()} 里根本没有 sender 字段
     * （日志里一直是空），但这类 getter 是有的。之前只解析 toString，
     * 于是整个群都变成同一个人「群友」，模型分不清谁是谁，
     * 只能接过路话 —— 这是「没有按人设说话」的一半原因。
     */
    private static String senderIdByMethod(Object message) {
        if (message == null) {
            return "";
        }
        try {
            if (!senderIdProbed) {
                senderIdProbed = true;
                senderIdMethod = noArg(message.getClass(),
                        "getSenderUid", "getSenderId", "getFromUid", "getFromUserId",
                        "getSenderUserId", "getUid", "getUserId");
            }
            Method m = senderIdMethod;
            if (m == null) {
                return "";
            }
            Object value = m.invoke(message);
            if (value == null) {
                return "";
            }
            String text = String.valueOf(value).trim();
            return text.isEmpty() || "0".equals(text) ? "" : text;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 记住「发送者 uid → 昵称」：从聊天页气泡认出来的真名，之后按 uid 复用。 */
    private static void rememberSpeakerName(Object message, String name) {
        if (name == null || name.isEmpty()) {
            return;
        }
        String uid = fieldOf(message, "sender");
        if (uid.isEmpty()) {
            return;
        }
        SPEAKER_NAMES.put(uid, name);
        if (SPEAKER_NAMES.size() > 400) {
            SPEAKER_NAMES.clear();
        }
    }

    /**
     * 从 {@code Message.toString()} 里抠一个字段。
     *
     * <p>这是这套代码里最重要的一处发现：抖音的 Message 上取值方法全是混淆名
     * （{@code LJI} / {@code LJIIIZ} / {@code LJJII} …），猜不出来；
     * 但它的 {@code toString()} 是明文的：
     * <pre>
     * Message{messageType:71, uuid:…, sender: 111040518439, msgStatus: 5,
     *         createdAt: 1796171590579, conversationId:7645422981685985851,
     *         conversationShortId: 7645422981685985851, msgId: 7714498209825064485}
     * </pre>
     *
     * <p>「谁发的」和「哪个会话」这两个最关键的信息，全在这里。
     * 之前一直拿不到发送者，就是因为只在找 getter 名字，没看 toString。
     */
    private static String fieldOf(Object message, String key) {
        if (message == null || key == null) {
            return "";
        }
        try {
            String text = String.valueOf(message);
            // 两种 toString 都要认：
            //   老格式 Message{messageType:71, sender: 111040518439, ...}
            //   新格式 {"conversationId":"...","sender":17168...,"secSender":"..."}
            // 之前只找 key + ":"，JSON 里是 "sender":（引号夹在中间），
            // 于是 sender 永远解析成空 —— 说话人认不出，@ 也就 @ 不回去。
            int at = text.indexOf(key + ":");
            int start;
            if (at >= 0) {
                start = at + key.length() + 1;
            } else {
                at = text.indexOf("\"" + key + "\":");
                if (at < 0) {
                    return "";
                }
                start = at + key.length() + 3;
            }
            while (start < text.length()
                    && (text.charAt(start) == ' ' || text.charAt(start) == '\t')) {
                start++;
            }
            // JSON 的字符串值带引号，剥掉
            if (start < text.length() && text.charAt(start) == '"') {
                int close = text.indexOf('"', start + 1);
                if (close > start) {
                    return text.substring(start + 1, close).trim();
                }
                return "";
            }
            int end = start;
            while (end < text.length()) {
                char c = text.charAt(end);
                if (c == ',' || c == '}') {
                    break;
                }
                end++;
            }
            return text.substring(start, end).trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 会话场景：{@code group} / {@code single}。
     *
     * <p>比 {@code getConversationType} 可靠得多 —— 抖音的双人群
     * （就两个人那个「一起加油 (2)」）的 conversationType 是 1，跟私聊一样，
     * 以前一律被「单聊不回复」拦掉。但它的 ext 里明明白白写着
     * {@code "chat_scene":"group"}，拿这个判不会错。
     */
    private static volatile boolean extProbed;

    /**
     * 从消息 ext 里学群号。
     *
     * <p>为什么要学：白名单和面板列表都希望显示「群名 + 群号 + 会话 ID」三件套，
     * 而群号不在 Message 的 getter 上，只在 ext（JSON 字符串）里。
     * 消息一来就顺手记，全网零成本；群资料页那条路（页面上写着「群号：xxx」）
     * 由 {@link #installGroupNoFromProfile} 兜底。
     */
    private static void learnGroupNo(Object message, String conv) {
        if (message == null || conv == null || conv.isEmpty()) {
            return;
        }
        if (!Config.groupNoOf(conv).isEmpty()) {
            return;     // 已经记过，不再解析
        }
        String ext;
        try {
            Method m = noArg(message.getClass(), "getExtStr");
            if (m == null) {
                return;
            }
            Object v = m.invoke(message);
            if (!(v instanceof CharSequence)) {
                return;
            }
            ext = v.toString();
        } catch (Throwable t) {
            return;
        }
        if (ext == null || ext.isEmpty()) {
            return;
        }
        String no = pickShortId(ext);
        if (!no.isEmpty()) {
            Config.rememberGroupNo(conv, no);
            return;
        }
        // 一次探针：把真实字段名打出来，下次就知道该找哪个 key
        if (!extProbed) {
            extProbed = true;
            Logs.add("群号探针：ext 里没有 short_id 类字段 | " + brief(ext));
        }
    }

    /** 从 ext JSON 里挑群号：按常见键名依次试，只认 6~20 位纯数字 */
    private static String pickShortId(String ext) {
        String[] keys = {"conversation_short_id", "short_id", "shortId", "conv_short_id",
                "group_no", "groupNo", "group_id", "groupCode"};
        for (String key : keys) {
            String v = jsonScalar(ext, key);
            if (v != null && v.matches("\\d{6,20}")) {
                return v;
            }
        }
        return "";
    }

    /** 极简 JSON 取值：只处理 "key":"字符串" 和 "key":数字 两种 */
    private static String jsonScalar(String json, String key) {
        String needle = "\"" + key + "\":";
        int at = json.indexOf(needle);
        if (at < 0) {
            return null;
        }
        int i = at + needle.length();
        while (i < json.length() && json.charAt(i) == ' ') {
            i++;
        }
        if (i >= json.length()) {
            return null;
        }
        if (json.charAt(i) == '"') {
            int end = json.indexOf('"', i + 1);
            return end > i ? json.substring(i + 1, end) : null;
        }
        int end = i;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        return end > i ? json.substring(i, end) : null;
    }

    /**
     * 群资料页兜底：用户点进「...」看到「群号：7708760712734114341」时，
     * 顺手把这串数字记到当前会话名下。
     *
     * <p>只挂 {@code TextView#setText}，且只判「短文本 + 含群号」两条，
     * 每次一个 contains，代价可以忽略。
     */
    static void installGroupNoFromProfile(io.github.libxposed.api.XposedModule module) {
        try {
            java.lang.reflect.Method setText = android.widget.TextView.class
                    .getDeclaredMethod("setText", CharSequence.class);
            module.hook(setText).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                try {
                    Object arg = chain.getArg(0);
                    if (arg instanceof CharSequence) {
                        String text = arg.toString();
                        if (text.length() > 4 && text.length() < 40 && text.contains("群号")) {
                            StringBuilder digits = new StringBuilder();
                            for (int i = 0; i < text.length(); i++) {
                                char c = text.charAt(i);
                                if (c >= '0' && c <= '9') {
                                    digits.append(c);
                                }
                            }
                            String no = digits.toString();
                            if (no.length() >= 6 && no.length() <= 20) {
                                String conv = liveConvId();
                                if (!conv.isEmpty() && !no.equals(Config.groupNoOf(conv))) {
                                    Config.rememberGroupNo(conv, no);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            });
            Logs.add("群号：群资料页兜底已挂接（读到「群号：xxx」就记下）");
        } catch (Throwable t) {
            Logs.error("群号兜底挂接失败 " + t.getClass().getSimpleName());
        }
    }

    private static String chatSceneOf(Object message) {
        if (message == null) {
            return "";
        }
        try {
            Method m = noArg(message.getClass(), "getExtStr");
            if (m == null) {
                return "";
            }
            Object v = m.invoke(message);
            if (!(v instanceof CharSequence)) {
                return "";
            }
            String ext = v.toString();
            int at = ext.indexOf("\"chat_scene\":\"");
            if (at < 0) {
                return "";
            }
            int start = at + "\"chat_scene\":\"".length();
            int end = ext.indexOf('"', start);
            if (end <= start) {
                return "";
            }
            return ext.substring(start, end);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 这条消息是不是 @ 了我 —— 从 {@code getExtStr()} 的 @ 名单里看。
     *
     * <p>正文里的 {@code @昵称} 不可靠：抖音发出来的是富文本，回读时昵称可能
     * 被截断、被替换成「@好友」，甚至只剩一个 {@code @}。真正准的是 ext 里的
     * @ 名单（{@code at_users} / {@code mention_*}），里面是 uid。
     * 所以两条路一起判：正文认昵称，ext 认 uid。
     */
    private static boolean atMeInExt(Object message) {
        if (message == null) {
            return false;
        }
        try {
            Method m = noArg(message.getClass(), "getExtStr");
            if (m == null) {
                return false;
            }
            Object v = m.invoke(message);
            if (!(v instanceof CharSequence)) {
                return false;
            }
            String ext = v.toString();
            if (ext.isEmpty()) {
                return false;
            }
            String lower = ext.toLowerCase();
            if (!lower.contains("at_") && !lower.contains("mention") && !lower.contains("atuser")) {
                return false;
            }
            String myUid = Config.text("fatfish_my_sender", "");
            String mySec = myNickname == null ? "" : myNickname;
            if (!myUid.isEmpty() && ext.contains(myUid)) {
                return true;
            }
            // 有些版本 @ 名单里只放 sec_uid（MS4wLjABAAAA… 那串）
            String selfSec = Config.text("fatfish_my_sec", "");
            return !selfSec.isEmpty() && ext.contains(selfSec);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 本账号的昵称 —— 用来判断「这条 @ 的是不是我」。
     *
     * <p>以前判断「有没有被点名」只看正文里有没有 {@code @}，于是群里
     * 「@张三 你昨天那个视频」这种消息也被当成在叫它，每条都抢着接。
     * 知道自己的昵称，才分得清「@我」和「@别人」。
     */
    private static String myNicknameOf(ClassLoader loader) {
        if (!myNameTried) {
            myNameTried = true;
            try {
                HostUser.Info info = HostUser.get(loader);
                if (info != null && info.nickname != null && !info.nickname.isEmpty()) {
                    myNickname = info.nickname;
                    Logs.add("大肥鱼：本账号昵称 = " + myNickname + "（用于判断 @ 的是不是我）");
                } else {
                    Logs.add("大肥鱼：读不到本账号昵称，只按触发词判断有没有被点名");
                }
            } catch (Throwable t) {
                Logs.add("大肥鱼：读昵称失败 " + t.getClass().getSimpleName());
            }
        }
        return myNickname == null ? "" : myNickname;
    }

    /**
     * 从聊天页气泡里把「这句话是谁说的」抠出来。
     *
     * <p>Message 上没有昵称方法（日志已确认，猜了几轮都没有），
     * 但界面上的气泡是「昵称 内容」两段文字。拿正文去页面对一次，
     * 前半截就是昵称 —— 这是目前唯一能拿到真名的地方。
     * 有了真名，回复才 @ 得回去，模型也才知道自己在接谁的话。
     */
    private static String nicknameFromPage(String content) {
        if (content == null || content.trim().isEmpty()) {
            return "";
        }
        try {
            Activity activity = topActivity();
            if (activity == null || activity.getWindow() == null) {
                return "";
            }
            String key = content.trim();
            if (key.length() > 12) {
                key = key.substring(0, 12);
            }
            for (PageContextReader.Line line : PageContextReader.recent(
                    activity.getWindow().getDecorView(), 12)) {
                if (line == null || line.text == null) {
                    continue;
                }
                int at = line.text.indexOf(key);
                if (at <= 0) {
                    continue;
                }
                String head = line.text.substring(0, at).trim();
                // 页面气泡的格式是「昵称：正文」：冒号前面就是昵称。
                // 以前一律把带冒号的排除，正好把我自己新加的格式全滤掉了，
                // 结果永远拿不到真名，上下文里全是「群友·4F2A」。
                if (head.endsWith("：") || head.endsWith(":")) {
                    head = head.substring(0, head.length() - 1).trim();
                } else if (head.contains("：") || head.contains(":")) {
                    continue;
                }
                if (head.isEmpty() || head.length() > 12 || head.startsWith("@")
                        || head.contains("·")) {
                    continue;
                }
                return head;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String nameOf(Object message) {
        try {
            Method m = noArg(message.getClass(),
                    "getConversationName", "getConversationTitle", "getName", "getTitle");
            if (m != null) {
                Object value = m.invoke(message);
                if (value instanceof CharSequence) {
                    return value.toString();
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /**
     * 这段文字像「群名/昵称」还是像「一句聊天」。
     *
     * <p>群名不长、一般不含标点；聊天正文往往带逗号句号问号，或者很长。
     */
    private static boolean looksLikeSentence(String name) {
        if (name == null) {
            return true;
        }
        String t = name.trim();
        if (t.isEmpty()) {
            return true;
        }
        if (t.length() > 14) {
            return true;
        }
        String[] marks = {"，", "。", "！", "？", "、", "；", "：", ",", ".", "!", "?"};
        for (String mark : marks) {
            if (t.contains(mark)) {
                return true;
            }
        }
        return false;
    }

    /** 群会话一般带 "group" 或 id 里有 `:`（抖音群 id 是 长串:群号 的形式）。 */
    private static boolean isGroupConversation(Object message, String conversation) {
        if (conversation.contains(":") || conversation.toLowerCase().contains("group")) {
            return true;
        }
        try {
            Method m = noArg(message.getClass(), "isGroup", "getIsGroup", "isGroupChat");
            if (m != null) {
                Object v = m.invoke(message);
                return v instanceof Boolean && (Boolean) v;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 这句是不是「我自己发的」。
     *
     * <p>两条独立证据，任意一条成立就认定是我：
     * <ol>
     *   <li>消息对象自带的标记（有些版本 Message 上有 isSelf/getIsSelf 之类）；</li>
     *   <li>落盘的发送台账 —— 文本归一化后比对，能扛住空格、表情、@ 前缀的差异。</li>
     * </ol>
     * 台账是主力：它不依赖抖音内部字段叫什么名字，也不怕重启。
     */
    private static boolean isOwnMessage(Object message, String content, String conv) {
        if (isSelf(message)) {
            return true;
        }
        return isOwnText(conv, content);
    }

    /**
     * 学「我自己的 secSender」。
     *
     * <p>刚发出去的那条会被渲染链路回读回来，它的发送者就是我自己。
     * 用它当锚点学一次，之后所有消息只要比这个 id 就能分清是不是自己，
     * 不再依赖「文字有没有被抖音改过」这种脆弱判断。
     */
    /**
     * 一次性作废旧版学到的「我的发送者 id」。
     *
     * <p>旧版是在「刚发完 10 秒内收到的第一条消息」上学的，不校验是不是自己发的 ——
     * 对方回得快，他的 id 就被当成我记下来，而且落盘。这种脏数据会让
     * 「认自己」永久反着来：对方说的每句话都判成我发的，于是永远不回他。
     *
     * <p>新逻辑必须先核对文字才敢记，所以把旧的清掉重学一次。只做一次。
     */
    private static void migrateSelfIdOnce() {
        if (selfIdMigrated) {
            return;
        }
        selfIdMigrated = true;
        try {
            if (!Config.text("fatfish_my_sender_v2", "").isEmpty()) {
                return;
            }
            String old = Config.text("fatfish_my_sender", "");
            Config.putStringFor("fatfish_my_sender", "");
            Config.putStringFor("fatfish_my_sender_v2", "1");
            mySecSender = null;
            if (old != null && !old.isEmpty()) {
                Logs.add("大肥鱼：旧版「自己的 id」可能认错人，已作废，下次发完重新认一次");
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 只为日志：这条到底为什么被判成「我自己发的」。
     *
     * <p>「认自己」有三条证据，任何一条命中都算我。判错的时候必须知道是哪条命中的，
     * 否则只能猜 —— 之前就是猜了三轮。
     */
    private static String selfReason(Object message, String content, String conv) {
        try {
            String mine = mySecSender;
            if (mine == null || mine.isEmpty()) {
                mine = Config.text("fatfish_my_sender", "");
            }
            String sender = secSenderOf(message);
            if (mine != null && !mine.isEmpty() && sender != null && sender.equals(mine)) {
                return "id 一致 " + shortId(sender);
            }
            Method self = noArg(message.getClass(), "isSelf", "getIsSelf", "isSend",
                    "isMine", "getIsMine", "isFromMe", "getIsFromMe");
            if (self != null) {
                Object v = self.invoke(message);
                if (v instanceof Boolean && (Boolean) v) {
                    return "Message." + self.getName() + "=true";
                }
            }
            if (isOwnText(conv, content)) {
                return "文字台账里有这句";
            }
            return "sender=" + (sender == null ? "空" : shortId(sender));
        } catch (Throwable t) {
            return "判定异常 " + t.getClass().getSimpleName();
        }
    }

    private static void learnSelfSender(Object message, String conv, String content) {
        if (mySecSender != null && !mySecSender.isEmpty()) {
            return;
        }
        long until = learnSelfUntil;
        if (until <= 0 || System.currentTimeMillis() > until) {
            return;
        }
        String target = learnSelfConv;
        if (target != null && conv != null && !target.equals(conv)) {
            return;
        }
        String sender = secSenderOf(message);
        if (sender == null || sender.isEmpty()) {
            return;
        }
        // 必须先用「文字台账」确认这条真的出自我手，才敢把它的发送者 id 记成自己。
        //
        // 这里以前是直接记的：只要在「刚发完 10 秒内」收到这个群的第一条消息，
        // 不管是谁发的，都当成自己 —— 对方在你发完后 10 秒内回一句，
        // 他的 id 就被永久记成「我」。之后他说的每一句都被判成
        // 「这条是我自己发的」，机器人对他彻底聋掉，而且重启也不会好
        // （落盘了）。「被人 @ 了一点反应都没有」就是这么来的。
        if (!isOwnText(conv, content)) {
            return;
        }
        mySecSender = sender;
        learnSelfUntil = 0L;
        try {
            Config.putStringFor("fatfish_my_sender", sender);
        } catch (Throwable ignored) {
        }
        Logs.add("大肥鱼：已记住自己的发送者 id（按文字核对过），之后按 id 认自己");
    }

    /** Message 上的发送者 id：抖音 41.x 上是 getSecSender / getSecuritySender。 */
    private static String secSenderOf(Object message) {
        if (message == null) {
            return null;
        }
        try {
            Method m = noArg(message.getClass(),
                    "getSecSender", "getSecuritySender", "getSenderSecId");
            if (m == null) {
                return null;
            }
            Object v = m.invoke(message);
            if (v == null) {
                return null;
            }
            String text = String.valueOf(v).trim();
            return text.isEmpty() ? null : text;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isOwnText(String conv, String text) {
        String key = finger(text);
        if (key.length() < 5) {
            return false;
        }
        loadSentLog();
        long now = System.currentTimeMillis();
        synchronized (SENT_LOG) {
            for (String line : SENT_LOG) {
                int b1 = line.indexOf('|');
                if (b1 <= 0) {
                    continue;
                }
                int b2 = line.indexOf('|', b1 + 1);
                if (b2 < 0) {
                    continue;
                }
                long ts;
                try {
                    ts = Long.parseLong(line.substring(0, b1));
                } catch (Throwable t) {
                    continue;
                }
                // 一天以前的就别认了，不然「哈哈」这种短句会被误判
                if (now - ts > 86400000L) {
                    continue;
                }
                String savedConv = line.substring(b1 + 1, b2);
                if (conv != null && !conv.isEmpty()
                        && !conv.equals(savedConv)) {
                    continue;
                }
                if (similar(key, line.substring(b2 + 1))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 归一化成「指纹」：只留字母数字，全小写。
     *
     * <p>顺便砍掉开头的 {@code @某某 }：我们发出去的是「@情 你说得对」，
     * 抖音回读时可能只剩正文，也可能把 @ 部分单独拆一段，不砍掉就永远比不上。
     */
    private static String finger(String text) {
        if (text == null) {
            return "";
        }
        String t = text.trim();
        if (t.startsWith("@")) {
            int sp = t.indexOf(' ');
            if (sp > 0 && sp < 24) {
                t = t.substring(sp + 1);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    /** 两句是不是同一句：完全一样、互相包含，或者前 10 个字一样。 */
    private static boolean similar(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        if (a.length() >= 8 && b.contains(a)) {
            return true;
        }
        if (b.length() >= 8 && a.contains(b)) {
            return true;
        }
        int n = Math.min(a.length(), b.length());
        int same = 0;
        while (same < n && a.charAt(same) == b.charAt(same)) {
            same++;
        }
        // 中文一句 20 字左右，前 10 字一样基本不可能撞车
        return same >= 10;
    }

    private static void loadSentLog() {
        if (sentLogLoaded) {
            return;
        }
        sentLogLoaded = true;
        try {
            String raw = Config.text(SENT_LOG_KEY, "");
            if (raw == null || raw.isEmpty()) {
                return;
            }
            for (String line : raw.split("\n")) {
                if (line == null || line.trim().isEmpty()) {
                    continue;
                }
                synchronized (SENT_LOG) {
                    SENT_LOG.addLast(line.trim());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void appendSentLog(String conv, String text) {
        String key = finger(text);
        if (key.isEmpty()) {
            return;
        }
        loadSentLog();
        StringBuilder sb = new StringBuilder();
        synchronized (SENT_LOG) {
            SENT_LOG.addLast(System.currentTimeMillis() + "|" + conv + "|" + key);
            while (SENT_LOG.size() > 150) {
                SENT_LOG.removeFirst();
            }
            for (String line : SENT_LOG) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(line);
            }
        }
        try {
            Config.putStringFor(SENT_LOG_KEY, sb.toString());
        } catch (Throwable ignored) {
        }
    }

    /**
     * 待发回复：会话 id → 这一句。
     *
     * <p>为什么要排队而不是「生成完立刻发」：发送只能往「当前打开的聊天页」的输入框里填字。
     * AI 生成要两三秒，这几秒足够你从 A 群切到 B 群 —— 于是 A 群的话落进了 B 群，
     * 也就是你说的「窜群」。现在每句话都钉在它自己的会话 id 上，
     * 当前页不是那个群就先存着，等你切回去再发。宁可晚几秒，也不发错群。
     */
    private static final Map<String, String> PENDING = new ConcurrentHashMap<>();
    private static final Map<String, Long> PENDING_AT = new ConcurrentHashMap<>();
    private static volatile boolean flushing;
    /**
     * send() 的三种结果。
     *
     * <p>原来用静态 boolean {@code sDeferred} 表达「只点开了假输入框、还没发」，
     * 可它是**全局单例**：A 群还在等输入框展开时，B 群的一次 send 一进来就把它
     * 重置成 false，于是 A 群的调用方判断成「发送失败」→ 重新入队 → 稍后重复发一遍。
     * 改成返回值以后每个调用点拿到的都是自己的结果，不再互相覆盖。
     */
    static final int SEND_OK = 1;
    static final int SEND_DEFERRED = 0;
    static final int SEND_FAIL = -1;

    /** 一个群一小时最多说 10 句，防「认错人」导致的连环输出。 */
    private static boolean overBudget(String conv, long now) {
        java.util.ArrayDeque<Long> times = SEND_TIMES.computeIfAbsent(conv,
                k -> new java.util.ArrayDeque<Long>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() > 3600000L) {
                times.removeFirst();
            }
            if (times.size() >= 10) {
                return true;
            }
            times.addLast(now);
            return false;
        }
    }

    public static boolean isSelf(Object message) {
        try {
            // 先按 id 认：最可靠，且不受抖音改写文本的影响
            String mine = mySecSender;
            if (mine == null || mine.isEmpty()) {
                mine = Config.text("fatfish_my_sender", "");
                if (mine != null && !mine.isEmpty()) {
                    mySecSender = mine;
                }
            }
            if (mine != null && !mine.isEmpty()) {
                String sender = secSenderOf(message);
                if (sender != null && sender.equals(mine)) {
                    return true;
                }
            }
            // 优先用消息自带的 isSelf（抖音 Message 上有这个标记，比拿 uid 比对可靠）
            Method self = noArg(message.getClass(), "isSelf", "getIsSelf", "isSend",
                    "isMine", "getIsMine", "isFromMe", "getIsFromMe");
            if (self != null) {
                Object v = self.invoke(message);
                if (v instanceof Boolean) {
                    return (Boolean) v;
                }
            }
            if (getSender == null) {
                getSender = noArg(message.getClass(),
                        "getSender", "getSenderUid", "getFromUid", "getSenderId");
            }
            if (getSender == null) {
                return false;
            }
            Object sender = getSender.invoke(message);
            String uid = sender == null ? null : String.valueOf(sender);
            if (uid == null) {
                return false;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Method noArg(Class<?> clazz, String... names) {
        for (String name : names) {
            try {
                Method m = clazz.getMethod(name);
                if (m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    return m;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 用配置里的 AI 接口生成一句回复。
     *
     * <p>人设走 Personas（skill 化的那段 prompt），上下文只取对方最后一句，
     * 让它像真人接话，而不是自顾自说。接口没配 / 调用失败就返回 null，
     * 上层回落到内置短句。
     */
    private static String aiReply(String context, String conv, boolean mentioned,
                                  String senderName, String speaker) {
        try {
            String base = Config.aiBase();
            String key = Config.aiKey();
            if (base == null || base.isEmpty() || key == null || key.isEmpty()) {
                if (!aiLogged) {
                    aiLogged = true;
                    Logs.add("大肥鱼AI：接口地址或 Key 为空（面板 → 大肥鱼 → 接口配置里填）");
                }
                return null;
            }
            String model = Config.text("ai_model", "");
            if (model.isEmpty()) {
                model = "gpt-4o-mini";
            }
            // 和刷视频/评论用同一份人设：预设或自定义，改一处三处都跟着变
            String persona = Config.fatFishPersona();
            if (!personaLogged) {
                personaLogged = true;
                String pv = persona == null ? "" : persona.trim();
                if (pv.isEmpty()) {
                    Logs.add("大肥鱼人设：空（回落通用口气，面板 → 大肥鱼 → 人设里选一个）");
                } else {
                    String head = pv.length() > 24 ? pv.substring(0, 24) + "…" : pv;
                    Logs.add("大肥鱼人设：已加载 " + pv.length() + " 字 开头「" + head + "」");
                }
            }
            String who = (speaker == null || speaker.trim().isEmpty()) ? "群友" : speaker.trim();
            // 人设放到最后，是因为模型对「离生成最近的指令」服从度最高。
            // 以前把 120 字人设放在最前面，后面压着 1200 字通用规则 + 四组正反例，
            // 出来的一律是「十点？你们老板真行」那种通用腔 —— 换哪个预设都一个味儿，
            // 用户说的「没有按照人设来」就是这么来的。
            // 现在规则只负责「不能做什么」，口气、用词、长短全部交最后那段人设，
            // 并且明写优先级：冲突时按人设来。
            String system = "你是一个真实的人，正在抖音群里跟人聊天。"
                    + "「硬约束」是边界，「怎么说话」是兜底；"
                    + "真正决定你口气、用词、句长的，是最后那节「你这个人」。"
                    + "两者冲突时，一律按「你这个人」。"
                    + (myNickname == null || myNickname.isEmpty() ? ""
                        : "\n你在群里的昵称是「" + myNickname + "」，别人 @ 这个名字就是在叫你。")
                    + "\n【硬约束】"
                    + "\n1. 只接最后一句：先弄清「谁、什么事、什么情绪」，再决定怎么接。"
                    + "上下文每行是「说话人：内容」，最后一句是「" + who + "」说的，"
                    + "你接的是「" + who + "」这句，不是接整段聊天。"
                    + (mentioned
                        ? "\n最后这句带 @：先判断是不是冲你来的。是就正面应一声，"
                          + "是在叫别人就别抢话。"
                        : "\n群里正在聊天，你顺着最后这一句接。")
                    + "\n2. 一句就够：不换行、不列点、不总结、不给建议清单、不写括号动作。"
                    + "\n3. 不复述对方原话，不重复别人（和你自己）刚说过的话，"
                    + "不用「确实、其实、总的来说、值得注意的是」这类词。"
                    + "\n4. 绝不评价这场聊天本身：不说「没话可接」「你倒是丢个话题」"
                    + "「我先起个头」。你是群友，不是主持人。接不上就 SKIP。"
                    + "\n5. 不编：家乡、小时候、看过的剧、去过的店、没在聊天里出现过的"
                    + "地名店名人名外文词，一个字都不许造。不知道就说不知道。"
                    + "\n6. 不提自己是 AI，不解释自己在干嘛，不加引号，不 @ 人（系统会加）。"
                    + "\n7. 对方在说正经事、在说难受事，一句玩笑都不许抖。"
                    + "\n8. 一次最多问一句，问完就停。"
                    + "\n9. 上下文里标「我：」的是你自己刚说的：不复读，也不回应它。"
                    + "「群里最近几句」只是背景，别把别人之间的对话当成对你说的。"
                    + "\n【怎么说话】只在你的人设没写清楚时兜底：像微信里随手打的一句，"
                    + "短、口语、可以有语气词，句末不加句号；"
                    + "不出现「辛苦了、注意休息」这种客服话；宁可胡说得好笑，也别正确得无聊。"
                    + "\n【合法输出只有两种】一句话；或者 SKIP"
                    + "（这句没可接的具体内容：纯表情、单字、口号、广告、看不懂、互赞口令）。"
                    + "不要输出解释、标注、括号里的心理活动。"
                    + "\n【你这个人】以下是你的性格、口气和你自己的群聊习惯，优先级高于上面全部：\n"
                    + (persona == null || persona.trim().isEmpty()
                        ? "普通人。说话直，不客套，偶尔贫一句。" : persona.trim());
            // 上下文优先用「消息流里攒下来的对话」：每条都带说话人（我/群友），
            // 模型才知道谁在跟谁说话。页面文字没有说话人，只在消息流是空的时候兜底。
            // 两个来源合并，而不是二选一：
            //   ① 聊天页气泡 —— 屏幕上真实看到的，带真名（昵称：内容），最准；
            //   ② 消息流 —— hook 攒下来的，能补上滚出屏幕的那几句。
            // 以前是「消息流优先」，可一进群历史消息不走 hook，history 是空的，
            // 于是模型完全没有上下文，只能闭嘴或者瞎接 —— 这就是
            // 「群里明明在聊，它就是接不上」的原因。
            // 只用「消息流 + 数据库」两路。
            // 界面那一路（pageTalkText）已经停用：会话页根本读不到气泡文字，
            // 而它要遍历整棵树、每个 Flare 宿主一次跨进程调用 —— 主线程被拖住，
            // 返回键的 down/up 被拆散，用户看到的就是「进群后点返回没反应」。
            String history = mergeContext(historyOf(conv, context), dbTalk(conv));
            if (talkProbe < 3) {
                talkProbe++;
                Logs.add("大肥鱼上下文[" + (history.isEmpty() ? "空" : history.replace('\n', ' ')) + "]");
            }
            // 上下文一片空白、又不是在叫它：这时候硬回必然是「没头没脑」。
            // 群里安静或者消息被过滤掉的时候，闭嘴比瞎接强。
            if (history.isEmpty() && !mentioned) {
                Logs.add("大肥鱼群聊：没有上下文，不硬回");
                return null;
            }
            // 每轮随机换一种「形状」：同一套规则连着说十句，句式会越来越像模板，
            // 一天下来就是同一种腔调在复读。这不是改人设，只是让长短和开头别固定。
            String[] shapes = {
                    "这句压短，十来个字就够",
                    "这句正常长度，接住对方话里那个具体的词",
                    "这句可以带你惯用的口头禅",
                    "这句先应一声再给内容，两句都别长",
                    "这句像被对方逗到，随口甩一句"
            };
            String shape = shapes[(int) (RANDOM.nextDouble() * shapes.length)];
            String user = (history.isEmpty() ? "" : "群里最近几句：\n" + history + "\n")
                    + (mentioned ? "「" + who + "」@ 你说：" : "「" + who + "」刚说：")
                    + (context == null ? "" : context)
                    + "\n" + shape + "。"
                    + "\n你现在就接「" + who + "」这句：";
            // max_tokens 必须给足：这个模型是推理型，光思考就要 800+ token，
            // 以前只给 200，思考没结束就被截断，content 是空的 → 回落成「哈哈」「确实」。
            String reply = com.doudi.module.util.AiClient.chat(
                    base, key, model, system, user, 0.7f, 20000, 900);
            if (reply == null) {
                return null;
            }
            reply = humanizeReply(reply);
            if (reply.isEmpty()) {
                return null;
            }
            // 被 @ 时把对方 @ 回去：群里被点名还自顾自说话，很像机器人
            if (mentioned && senderName != null && !senderName.isEmpty()
                    && !reply.startsWith("@")) {
                reply = "@" + senderName + " " + reply;
                if (reply.length() > 60) {
                    reply = reply.substring(0, 60);
                }
            }
            // 模型判断这句没法接：安静地看着，比硬回一句强
            if (reply.contains("SKIP")) {
                Logs.add("大肥鱼群聊：这句没内容可接，跳过");
                return null;
            }
            // 输出闸：点评聊天本身 / 编出聊天里没有的专名 —— 这两类发出去就是社死
            if (looksLikeMetaTalk(reply, history + "\n" + (context == null ? "" : context))) {
                Logs.add("大肥鱼群聊：这句不能发（元评论或编了专名），丢弃「" + reply + "」");
                return null;
            }
            // 连续说同一句很像机器人 —— 直接放弃这条，不再用内置短句顶上
            // （以前回落到「哈哈」「确实」，正是牛头不对马嘴的来源）
            if (saidRecently(conv, reply)) {
                Logs.add("大肥鱼群聊：这句刚说过，本条不发");
                return null;
            }
            markSaid(conv, reply);
            return reply;
        } catch (Throwable t) {
            Logs.error("大肥鱼群聊：AI 调用异常 " + t.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 这条内容值不值得接话。
     *
     * <p>表情包、图片、分享卡片、链接这些，文字层面只有「[表情]」「[分享]」，
     * 硬回一句就必然是牛头不对马嘴。宁可不回。
     */
    /**
     * 这条内容是「数据」还是「人话」。
     *
     * <p>分享视频、小程序、直播卡片在文字层是一整段 JSON：
     * {"aweType":700,"is_card":false,"text":"..."}。
     * 这些以前全被当成群友发言喂给了模型 —— 模型只能从乱码里挑词硬编，
     * 于是出现了「这 Disadeco Lodge 在哪儿啊」这种谁都没说过的句子。
     * 这是「回复驴唇不对马嘴」最直接的来源，必须在入口就丢掉。
     */
    /**
     * 从 JSON 卡片里抠出「人话」。
     *
     * <p>抖音的分享卡/小程序卡在文字层长这样：
     * {@code {"aweType":507,"text":"这个猫也太胖了","desc":...}}。
     * 以前整段当垃圾丢，群里就永远不回；现在按优先级取 text / desc / title / content，
     * 取到至少两个汉字才算解开，否则返回 null（真垃圾，照旧不回）。
     *
     * @return 抠出来的人话；抠不出来返回 null
     */
    /**
     * 这段 JSON 是不是「分享/视频/直播/商品」卡。
     *
     * <p>只有这类才不主动接 —— 对着一条视频链接硬评一句必然驴唇不对马嘴。
     * 判据看的是链接和卡片类型字段，不看有没有 text：
     * 带文案的卡片多了去了，全都当卡片会把整个群静音。
     */
    private static boolean looksShareCard(String raw) {
        if (raw == null) {
            return false;
        }
        String text = raw.toLowerCase();
        return text.contains("aweme://") || text.contains("aweme_id")
                || text.contains("share_url") || text.contains("live_room")
                || text.contains("\"card_type\"") || text.contains("item_id")
                || text.contains("\"type\":7") || text.contains("web_url");
    }

    private static String unwrapCardText(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (!(text.startsWith("{") || text.startsWith("["))) {
            return null;    // 本来就不是 JSON，不用管
        }
        // 不去猜字段名。抖音每个版本的字段名都在换（text / desc / title /
        // share_title / item_title …），猜一次错一次，错一次就「群里不回」。
        // 改成：把所有字符串值都抓出来，挑汉字最多的那个当正文。
        // 卡片里真正的人话一定比 schema、url、id 更像中文。
        String best = null;
        int bestHan = 0;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"((?:[^\"\\\\]|\\\\.){2,120})\"")
                .matcher(text);
        while (m.find()) {
            String value = m.group(1);
            if (value.startsWith("http") || value.contains("aweme://")
                    || value.contains("\"") || value.startsWith("{")) {
                continue;
            }
            int han = countHan(value);
            if (han < 2 || han <= bestHan) {
                continue;
            }
            bestHan = han;
            best = value;
        }
        return best;
    }

    /** 数一下有几个汉字：用来判断这段文字像不像人话。 */
    private static int countHan(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                count++;
            }
        }
        return count;
    }

    private static boolean isJunk(String text) {
        if (text == null) {
            return true;
        }
        String t = text.trim();
        if (t.isEmpty()) {
            return true;
        }
        // 结构化数据：以 { [ 开头，或者带抖音卡片的特征字段
        if ((t.startsWith("{") && t.contains("\":")) || t.startsWith("[")) {
            return true;
        }
        if (t.contains("\"aweType\"") || t.contains("\"aweme_info\"")
                || t.contains("\"activity_schema\"") || t.contains("\"ai_ext\"")) {
            return true;
        }
        // 一大坨没有标点的长串，基本也是序列化数据
        if (t.length() > 120 && t.indexOf(' ') < 0 && t.indexOf('，') < 0) {
            return true;
        }
        // 系统提示语不是聊天内容
        String[] system = {"撤回了一条消息", "加入了群聊", "退出了群聊", "领取了红包",
                "邀请你加入了", "修改群名为", "开启了群聊", "已成为群成员"};
        for (String word : system) {
            if (t.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 互赞群/任务群里高频出现的指令词。
     *
     * <p>这类消息不是「聊天」，是「口令」：@某人 回关回赞、互赞、上车、接龙……
     * 模型接到这种句子只能硬编一句，怎么回都像神经病。直接不接。
     */
    private static final String[] TASK_WORDS = {
            "互赞", "回赞", "回关", "互关", "互粉", "求赞", "点赞", "涨粉", "双击",
            "上车", "接龙", "打卡", "签到", "助力", "砍价", "领券", "评论回", "关注我",
            // 互赞群里真正高频的那几句：「赞下艾特我回」「@某某 回了」「求回」
            "艾特我", "赞下", "求回", "回一下", "互相", "关注回", "已回", "回你了"
    };

    private static boolean isTaskMessage(String text) {
        if (text == null) {
            return false;
        }
        for (String word : TASK_WORDS) {
            if (text.contains(word)) {
                return true;
            }
        }
        // 「@某某 回」这种两三个字的点名指令
        String compact = text.replaceAll("\\s", "");
        return compact.matches("@.{0,12}回") || compact.matches("@.{0,12}赞");
    }

    /**
     * 生成的这句，像不像「群友随口接的一句」。
     *
     * <p>挡两类，都是日志里真实出现过、一眼就露馅的：
     * <ol>
     *   <li><b>元评论</b>：模型不接话，反而点评这场聊天该怎么聊。
     *       「回啥呀，你倒是丢个正经话题让我接啊」「没一条能接的」
     *       「行，那我先起个头，你顺着往下接就行」。</li>
     *   <li><b>凭空造的具体名词</b>：「这 Disadeco Lodge 在哪儿啊」——
     *       句子里夹着外文词/生僻专名，而聊天里根本没出现过，那就是编的。</li>
     * </ol>
     *
     * @param reply 生成好的那句话
     * @param seen  模型这次看到的所有上下文（拼在一起，用来查专名有没有出现过）
     */
    private static boolean looksLikeMetaTalk(String reply, String seen) {
        if (reply == null || reply.isEmpty()) {
            return true;
        }
        for (String word : META_TALK) {
            if (reply.contains(word)) {
                return true;
            }
        }
        // 专名幻觉：4 个字母以上的外文词，上下文里没有，也不是白名单里的常见词
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("[A-Za-z][A-Za-z0-9'\\-]{3,}")
                .matcher(reply);
        String pool = seen == null ? "" : seen.toLowerCase();
        while (matcher.find()) {
            String word = matcher.group().toLowerCase();
            if (pool.contains(word) || ALLOWED_LATIN.contains(word)) {
                continue;
            }
            return true;
        }
        return false;
    }

    private static boolean worthReplying(String content) {
        if (content == null) {
            return false;
        }
        String text = content.trim();
        if (text.isEmpty()) {
            return false;
        }
        // 卡片/JSON/系统提示：不是人说的话，接不了
        if (isJunk(text)) {
            return false;
        }
        if (text.startsWith("http://") || text.startsWith("https://")) {
            return false;
        }
        // 抖音的图文/表情/分享在文字层是「[微笑]」「[图片]」这种方括号标签，
        // 先把它们整段去掉，剩下的才算「话」。
        String stripped = text.replaceAll("\\[[^\\]]{1,6}\\]", "").trim();
        if (stripped.isEmpty()) {
            return false;
        }
        if (stripped.startsWith("http://") || stripped.startsWith("https://")) {
            return false;
        }
        // 真正有信息量的字符：汉字、字母、数字。
        // emoji 属于 So 类，既不是字母也不是数字，会在这一步被排除 ——
        // 以前只按「长度 >= 2」判断，一整串 emoji 能顺利通过，模型只能瞎接。
        int meaningful = 0;
        for (int i = 0; i < stripped.length(); ) {
            int cp = stripped.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) {
                meaningful++;
            }
            i += Character.charCount(cp);
        }
        // 两个字以上就算一句话。
        // 原来是三个字，结果「互赞」「来了」全被挡在门外 —— 互粉群里的消息本来就短，
        // 这一条等于把整个群静音了。
        if (meaningful < 2) {
            return false;
        }
        // 「互赞」「接龙」这类口令以前直接不接，但互粉群里几乎全是这种，
        // 不接就等于不回。现在交给 AI 判断要不要搭一句，不再一刀切丢掉。
        return true;
    }

    /** 只在抖音主进程里干活，避免多进程各发一遍。 */
    private static int procProbe;

    private static String processName() {
        try {
            return String.valueOf(android.app.Application.getProcessName());
        } catch (Throwable t) {
            return "?";
        }
    }

    private static volatile Boolean sMainProcess;

    private static boolean inMainProcess() {
        Boolean cached = sMainProcess;
        if (cached != null) {
            return cached;
        }
        boolean main = true;
        try {
            String name = null;
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                name = android.app.Application.getProcessName();
            }
            if (name != null && name.contains(":")) {
                main = false;
            }
        } catch (Throwable ignored) {
        }
        sMainProcess = main;
        return main;
    }

    /**
     * 把一句话记进这个群的上下文窗口（最多 12 句）。
     *
     * <p>存的是「时间戳|说话人|内容」。说话人这一栏是「针对性回复」的关键：
     * 以前所有人一律写「群友」，模型看到的是一堵没有主语的墙，
     * 分不清是甲在问乙、还是丙在自言自语 —— 于是只能回一句放之四海皆准的废话。
     *
     * @param speaker 已解析好的说话人（「我」/昵称/「群友·尾号」）
     */
    /**
     * 合并两个来源的上下文：页面气泡（带真名，最准）+ 消息流（补上滚出屏幕的）。
     *
     * <p>顺序保持「旧 → 新」：消息流里页面没显示的行放前面，
     * 页面上的行放后面（页面最后一行就是刚说的那句）。
     * 去重按内容指纹，避免同一句话被两条 hook 通道喂两遍。
     */
    private static String mergeContext(String flow, String page) {
        java.util.List<String> pageLines = splitLines(page);
        java.util.Set<String> pageKeys = new java.util.HashSet<>();
        for (String line : pageLines) {
            pageKeys.add(finger(line.replace("·", "")));
        }
        StringBuilder sb = new StringBuilder();
        int added = 0;
        for (String line : splitLines(flow)) {
            if (pageKeys.contains(finger(line.replace("·", "")))) {
                continue;
            }
            sb.append(line).append('\n');
            if (++added >= 10) {
                break;
            }
        }
        for (String line : pageLines) {
            sb.append(line).append('\n');
            if (++added >= 14) {
                break;
            }
        }
        return sb.toString();
    }

    private static java.util.List<String> splitLines(String text) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        for (String line : text.split("\n")) {
            String v = line == null ? "" : line.trim();
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }

    private static void rememberTalk(String conv, String text, String speaker) {
        if (conv == null || text == null) {
            return;
        }
        String value = text.trim();
        if (value.isEmpty() || isJunk(value)) {
            return;     // JSON、卡片、系统提示不进上下文
        }
        // 互赞/接龙/进群广告这类「口令」也不进上下文：
        // 它们不是聊天，喂给模型只会让它对着广告回一句莫名其妙的话
        // （日志里「你说的最新就这些？进群广告加互赞通知，没一条能接的」就是这么来的）。
        if (isTaskMessage(value)) {
            return;
        }
        if (value.length() > 40) {
            value = value.substring(0, 40);
        }
        String who = (speaker == null || speaker.trim().isEmpty()) ? "群友" : speaker.trim();
        java.util.ArrayDeque<String> talk = RECENT_TALK.get(conv);
        if (talk == null) {
            talk = new java.util.ArrayDeque<String>();
            RECENT_TALK.put(conv, talk);
        }
        synchronized (talk) {
            // 同一句话被重复喂进来：抖音的消息有两条 hook 通道（getMsgType 和
            // getContent），拿不到 msgId 时去重挡不住，同一条会出现两次。
            // 上下文里出现「张三：在吗 / 张三：在吗」，模型会当成他说了两遍，
            // 于是接一句莫名其妙的话。这里按「3 秒内、同一个人、同一句」直接吞掉。
            long nowAt = System.currentTimeMillis();
            String last = talk.peekLast();
            if (last != null) {
                int bar = last.indexOf('|');
                if (bar > 0) {
                    long lastTs = 0L;
                    try {
                        lastTs = Long.parseLong(last.substring(0, bar));
                    } catch (Throwable ignored) {
                    }
                    String rest = last.substring(bar + 1);
                    if ((lastTs == 0L || nowAt - lastTs < 3000L) && rest.equals(who + "|" + value)) {
                        return;
                    }
                }
            }
            // 存成「时间戳|说话人|内容」：群里安静半天后突然有人说话，
            // 半天前那几句不能当成「正在聊的话题」，否则回复必然驴唇不对马嘴。
            talk.addLast(nowAt + "|" + who + "|" + value);
            while (talk.size() > 12) {
                talk.removeFirst();
            }
        }
    }

    /**
     * 这个群最后记住的一句话。
     *
     * <p>补发时拿它当「人确实还停在这个群」的证据：屏幕上能看到这句话，
     * 说明页面就是这个群 —— 比任何缓存 id 都可靠。
     */
    private static String lastTalkText(String conv) {
        java.util.ArrayDeque<String> talk = RECENT_TALK.get(conv);
        if (talk == null) {
            return "";
        }
        synchronized (talk) {
            java.util.Iterator<String> it = talk.descendingIterator();
            while (it.hasNext()) {
                String line = it.next();
                if (line == null || line.isEmpty()) {
                    continue;
                }
                int bar = line.indexOf('|');
                if (bar <= 0) {
                    return line;
                }
                String rest = line.substring(bar + 1);
                int bar2 = rest.indexOf('|');
                return bar2 >= 0 ? rest.substring(bar2 + 1) : rest;
            }
        }
        return "";
    }

    private static String historyOf(String conv) {
        return historyOf(conv, null);
    }

    /**
     * 这个群最近的几句对话，喂给模型当上下文。
     *
     * @param skipText 本次要回的那句。**按内容跳过**，不是"跳过最后一条"：
     *                 抖音两条 hook 通道 + 异步排队，等 AI 真的开始生成时，
     *                 群里可能已经又来了别人的话，最后一条就不是它了。
     *                 以前写死跳过最后一条，于是当前这句在上下文里再出现一次，
     *                 模型以为对方说了两遍，接出来的话自然拧巴。
     */
    private static String historyOf(String conv, String skipText) {
        java.util.ArrayDeque<String> talk = RECENT_TALK.get(conv);
        if (talk == null) {
            return "";
        }
        long now = System.currentTimeMillis();
        java.util.List<String[]> lines = new java.util.ArrayList<>();
        synchronized (talk) {
            for (String line : talk) {
                if (line == null) {
                    continue;
                }
                long ts = 0L;
                String who = "";
                String text = line;
                int bar = line.indexOf('|');
                if (bar > 0) {
                    try {
                        ts = Long.parseLong(line.substring(0, bar));
                    } catch (Throwable ignored) {
                    }
                    String rest = line.substring(bar + 1);
                    int bar2 = rest.indexOf('|');
                    if (bar2 >= 0) {
                        who = rest.substring(0, bar2).trim();
                        text = rest.substring(bar2 + 1);
                    } else {
                        text = rest;      // 兼容旧格式「ts|群友：内容」
                    }
                }
                // 只把最近 5 分钟内的对话当上下文
                if (ts > 0 && now - ts > 300000L) {
                    continue;
                }
                text = text.trim();
                if (text.isEmpty() || isJunk(text)) {
                    continue;
                }
                if (text.length() > 40) {
                    text = text.substring(0, 40);
                }
                lines.add(new String[]{who, text});
            }
        }
        // 跳过「本次要回的那句」：从后往前找第一条一样的。
        // 从后往前是因为连着发了两句一样的话时，要跳的是最新那条。
        if (skipText != null) {
            String key = skipText.trim();
            for (int i = lines.size() - 1; i >= 0; i--) {
                if (lines.get(i)[1].equals(key)) {
                    lines.remove(i);
                    break;
                }
            }
        } else if (!lines.isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        StringBuilder builder = new StringBuilder();
        for (String[] line : lines) {
            if (line[0].isEmpty()) {
                builder.append("· ").append(line[1]).append('\n');
            } else {
                builder.append("· ").append(line[0]).append("：").append(line[1]).append('\n');
            }
        }
        return builder.toString();
    }

    private static boolean saidRecently(String conv, String text) {
        String key = normalize(text);
        if (key.isEmpty()) {
            return false;
        }
        synchronized (RECENT_SENT) {
            for (String sent : RECENT_SENT) {
                if (sent.equals(key) || sent.startsWith(key) || key.startsWith(sent)) {
                    return true;
                }
            }
        }
        java.util.ArrayDeque<String> said = RECENT_REPLY.get(conv);
        if (said == null) {
            return false;
        }
        synchronized (said) {
            for (String line : said) {
                if (normalize(line).equals(key)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 只留汉字/字母/数字：抖音回读的文本常带表情、空格、换行差异。 */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        String value = sb.toString();
        return value.length() > 16 ? value.substring(0, 16) : value;
    }

    private static void markSaid(String conv, String text) {
        if (text == null || conv == null) {
            return;
        }
        String key = normalize(text);
        if (!key.isEmpty()) {
            synchronized (RECENT_SENT) {
                RECENT_SENT.addLast(key);
                while (RECENT_SENT.size() > 20) {
                    RECENT_SENT.removeFirst();
                }
            }
        }
        java.util.ArrayDeque<String> said = RECENT_REPLY.get(conv);
        if (said == null) {
            said = new java.util.ArrayDeque<String>();
            RECENT_REPLY.put(conv, said);
        }
        synchronized (said) {
            said.addLast(text);
            while (said.size() > 5) {
                said.removeFirst();
            }
        }
    }

    /** 手动回一句（面板/悬浮球里的「测试」按钮用）。 */
    /** 待回会话队列：巡逻在消息页按这个队列逐个进去处理。 */
    private static final java.util.LinkedHashSet<String> PENDING_CONVS =
            new java.util.LinkedHashSet<>();

    /** 记一个「有新消息、还没回」的会话。 */
    public static synchronized void markPendingConversation(String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        if (PENDING_CONVS.size() >= 12) {
            return;     // 积压太多说明处理不过来，别再堆
        }
        boolean existed = PENDING_CONVS.remove(id);
        PENDING_CONVS.add(id);
        if (!existed) {
            Logs.add("群巡逻：记下待回会话 " + shortId(id));
        }
    }

    /** 取下一个待回会话（没有就返回 null）。 */
    public static synchronized String nextPendingConversation() {
        java.util.Iterator<String> it = PENDING_CONVS.iterator();
        return it.hasNext() ? it.next() : null;
    }

    public static synchronized void clearPendingConversation(String id) {
        PENDING_CONVS.remove(id);
    }

    public static synchronized int pendingCount() {
        return PENDING_CONVS.size();
    }

    /** 调试通道用：把指定文字走一遍真实发送流程（不调 AI，只验发送链路）。 */
    public static void sendForTest(final String text) {
        MAIN.post(() -> {
            int result = send(text);
            Logs.add("大肥鱼发送：测试「" + text + "」结果=" + result);
            if (result == SEND_OK) {
                afterSent(currentPageConversation(), text);
            }
        });
    }

    public static void testReply() {
        final String text = REPLIES[RANDOM.nextInt(REPLIES.length)];
        MAIN.post(() -> {
            int testResult = send(text);
            if (testResult == SEND_OK) {
                afterSent(currentPageConversation(), text);
                Logs.add("大肥鱼群聊：手动发送「" + text + "」成功");
            } else if (testResult == SEND_DEFERRED) {
                Logs.add("大肥鱼群聊：手动发送先展开了输入框，稍后自动发出");
            } else {
                Logs.add("大肥鱼群聊：手动发送失败（不在聊天页或没找到输入框）");
            }
        });
    }

    /**
     * 聊天页 Activity 的 intent 里通常带着会话 id。
     *
     * <p>之前「当前会话」只能靠最后一条消息推断：进的群要是没新消息，
     * 拿到的是上一个群 —— 名字和开关都会错位。这里从 intent 精确取。
     * 只认 key 里带 conversation / conv / session / cid 的，避免把 uid 当会话。
     */
    public static String conversationIdFromActivity(android.app.Activity activity) {
        try {
            // 先看 SessionInfo：41.5 的聊天页只有这里有会话 id
            String fromSession = conversationIdFromSessionInfo(activity);
            if (fromSession != null && !fromSession.isEmpty()) {
                return fromSession;
            }
        } catch (Throwable ignored) {
        }
        try {
            android.content.Intent intent = activity.getIntent();
            // intent 空、或者没有 extras，都不是「没有会话」—— 会话 id 可能只在
            // fragment 的参数里。所以这两种情况都继续往下走，交给 fromFragments。
            android.os.Bundle extras = intent == null ? null : intent.getExtras();
            if (extras == null) {
                return fromFragments(activity);
            }
            for (String key : extras.keySet()) {
                if (key == null) {
                    continue;
                }
                String lower = key.toLowerCase();
                if (!(lower.contains("conversation") || lower.contains("conv")
                        || lower.contains("session") || lower.contains("cid"))) {
                    continue;
                }
                Object value = extras.get(key);
                if (!(value instanceof CharSequence)) {
                    continue;
                }
                String text = value.toString().trim();
                if (text.length() >= 6 && text.length() <= 40 && text.matches("[0-9:]+")) {
                    return text;
                }
            }
        } catch (Throwable ignored) {
        }
        return fromFragments(activity);
    }

    /**
     * 从聊天页的 SessionInfo 里取会话 id —— 这是最可靠的一条。
     *
     * <p>实测 41.5 的 {@code ChatRoomActivity} 上有两样东西：
     * 一个 {@code RipsChatRoomFragment} 和一个 {@code SessionInfo}。
     * intent 是干净的、fragment 参数也是空的，<b>会话 id 只在 SessionInfo 里</b>。
     * 字段名混淆成了单个字母（j / k），所以按「类型名含 SessionInfo」去找，
     * 不按字段名 —— 换版本也还能用。
     */
    // 会话 id 从 Activity 的 intent extras 里取，key 是 conversation_id / cid；
    // 取不到就说明页面不是从会话列表进来的，直接放弃绑定即可，不用再找别的地方。
    private static String conversationIdFromSessionInfo(android.app.Activity activity) {
        try {
            Object session = findFieldValueByType(activity, "SessionInfo");
            if (session == null) {
                // 聊天页多半是 MainActivity 里的 support fragment，
                // SessionInfo 挂在它身上（实测 RipsChatRoomFullScreenFragment）。
                session = findSessionInFragments(activity);
            }
            if (session == null) {
                return null;
            }
            if (!sProbedSession) {
                sProbedSession = true;
                StringBuilder sb = new StringBuilder("SessionInfo 探测：");
                for (java.lang.reflect.Method m : session.getClass().getMethods()) {
                    if (m.getParameterCount() != 0) {
                        continue;
                    }
                    Class<?> rt = m.getReturnType();
                    if (rt != String.class && rt != CharSequence.class
                            && rt != long.class && rt != Long.class) {
                        continue;
                    }
                    try {
                        Object v = m.invoke(session);
                        if (v != null) {
                            sb.append(m.getName()).append('=').append(v).append(" | ");
                        }
                    } catch (Throwable ignored) {
                    }
                }
                Logs.add(sb.toString());
            }
            String best = null;
            for (java.lang.reflect.Method m : session.getClass().getMethods()) {
                if (m.getParameterCount() != 0) {
                    continue;
                }
                Class<?> rt = m.getReturnType();
                Object v;
                try {
                    v = m.invoke(session);
                } catch (Throwable t) {
                    continue;
                }
                if (v == null) {
                    continue;
                }
                String text = String.valueOf(v).trim();
                if (text.length() < 6 || text.length() > 40 || !text.matches("[0-9:]+")) {
                    continue;
                }
                String lower = m.getName().toLowerCase();
                if (lower.contains("conversation") || lower.contains("conv")
                        || lower.contains("session") || lower.contains("cid")) {
                    return text;
                }
                if (best == null) {
                    best = text;
                }
            }
            // 方法名全混淆时退一步：SessionInfo 上唯一形如 id 的字符串就是它
            return best;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 挖一层对象：把「类型名像业务对象」的字段的零参字符串取值打出来（每个类一次）。 */
    private static void dumpNameCandidates(Object holder, String tag) {
        if (holder == null) {
            return;
        }
        String key = holder.getClass().getName();
        synchronized (PROBED) {
            if (!PROBED.add("obj:" + key)) {
                return;
            }
        }
        try {
            Class<?> cls = holder.getClass();
            while (cls != null && cls != Object.class) {
                for (java.lang.reflect.Field field : cls.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    String type = field.getType().getSimpleName();
                    if (!(type.contains("Group") || type.contains("Conversation")
                            || type.contains("Chat") || type.contains("Info")
                            || type.contains("Model") || type.contains("Param"))) {
                        continue;
                    }
                    if (field.getType().isPrimitive() || type.equals("String")) {
                        continue;
                    }
                    field.setAccessible(true);
                    Object value;
                    try {
                        value = field.get(holder);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (value == null) {
                        continue;
                    }
                    StringBuilder sb = new StringBuilder("名字候选：")
                            .append(tag).append(' ').append(field.getName())
                            .append(" (").append(type).append(") =");
                    int count = 0;
                    for (java.lang.reflect.Method m : value.getClass().getMethods()) {
                        if (m.getParameterCount() != 0) {
                            continue;
                        }
                        Class<?> rt = m.getReturnType();
                        if (rt != String.class && rt != CharSequence.class) {
                            continue;
                        }
                        try {
                            Object v = m.invoke(value);
                            if (v == null) {
                                continue;
                            }
                            String text = String.valueOf(v);
                            if (text.isEmpty() || text.length() > 40) {
                                continue;
                            }
                            sb.append(' ').append(m.getName()).append('=').append(text);
                            if (++count >= 12) {
                                break;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    if (count > 0) {
                        Logs.add(sb.toString());
                    }
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 群名探测：聊天页里哪些对象带「像群名」的字符串。找到就能自动取名。 */
    public static void probeNames(android.app.Activity activity) {
        if (activity == null) {
            return;
        }
        try {
            Object sfm = activity.getClass().getMethod("getSupportFragmentManager")
                    .invoke(activity);
            Object list = sfm.getClass().getMethod("getFragments").invoke(sfm);
            if (list instanceof java.util.List) {
                for (Object fragment : (java.util.List<?>) list) {
                    dumpNameCandidates(fragment, "fragment");
                    // fragment 里还套了 view/model，再挖一层
                    if (fragment != null) {
                        Class<?> cls = fragment.getClass();
                        while (cls != null && cls != Object.class) {
                            for (java.lang.reflect.Field field : cls.getDeclaredFields()) {
                                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                                    continue;
                                }
                                field.setAccessible(true);
                                Object v;
                                try {
                                    v = field.get(fragment);
                                } catch (Throwable t) {
                                    continue;
                                }
                                if (v == null || v instanceof android.view.View
                                        || v instanceof android.os.Bundle) {
                                    continue;
                                }
                                String type = v.getClass().getName();
                                if (!type.startsWith("com.ss.android")) {
                                    continue;
                                }
                                dumpNameCandidates(v, "inner:" + field.getName());
                            }
                            cls = cls.getSuperclass();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 在 support fragment（及其一层子对象）里找 SessionInfo。 */
    private static Object findSessionInFragments(android.app.Activity activity) {
        try {
            Object sfm = activity.getClass().getMethod("getSupportFragmentManager")
                    .invoke(activity);
            Object list = sfm.getClass().getMethod("getFragments").invoke(sfm);
            if (!(list instanceof java.util.List)) {
                return null;
            }
            for (Object fragment : (java.util.List<?>) list) {
                if (fragment == null) {
                    continue;
                }
                Object session = findFieldValueByType(fragment, "SessionInfo");
                if (session != null) {
                    return session;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 按「类型简单名包含 token」找一个非静态字段的值（含父类）。 */
    private static Object findFieldValueByType(Object target, String token) {
        if (target == null) {
            return null;
        }
        try {
            Class<?> cls = target.getClass();
            while (cls != null && cls != Object.class) {
                for (java.lang.reflect.Field field : cls.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    if (!field.getType().getSimpleName().contains(token)) {
                        continue;
                    }
                    field.setAccessible(true);
                    Object value = field.get(target);
                    if (value != null) {
                        return value;
                    }
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 从 Activity 里挂着的 Fragment 参数中找会话 id。
     *
     * <p>抖音 41.x 的聊天页基本都挂在 MainActivity 的 fragment 里，Activity 的
     * intent 是干净的（点通知进群、回到同一个 Activity），会话 id 只在
     * fragment 的 arguments 里。不翻这一层，「抓群号」就永远抓不到，
     * 只能等这个群来消息、再靠标题去猜。
     */
    private static String fromFragments(android.app.Activity activity) {
        try {
            Object fm = activity.getFragmentManager();
            if (fm == null) {
                return null;
            }
            java.lang.reflect.Method getFragments = fm.getClass().getMethod("getFragments");
            Object value = getFragments.invoke(fm);
            if (!(value instanceof java.util.List)) {
                return null;
            }
            for (Object fragment : (java.util.List<?>) value) {
                String id = conversationIdFromArguments(fragment);
                if (id != null) {
                    return id;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 反射读 Fragment 的 mArguments（Android 各版本字段名一致，都是私有字段）。 */
    private static String conversationIdFromArguments(Object fragment) {
        if (fragment == null) {
            return null;
        }
        try {
            Class<?> cls = fragment.getClass();
            while (cls != null && cls != Object.class) {
                for (java.lang.reflect.Field field : cls.getDeclaredFields()) {
                    if (!android.os.Bundle.class.isAssignableFrom(field.getType())) {
                        continue;
                    }
                    String name = field.getName();
                    if (!("mArguments".equals(name) || "arguments".equals(name))) {
                        continue;
                    }
                    field.setAccessible(true);
                    Object value = field.get(fragment);
                    if (!(value instanceof android.os.Bundle)) {
                        continue;
                    }
                    String id = conversationIdFromBundle((android.os.Bundle) value);
                    if (id != null) {
                        return id;
                    }
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 从 Bundle 里按 key 挑会话 id：只认带 conversation / conv / session / cid 的键。 */
    private static String conversationIdFromBundle(android.os.Bundle bundle) {
        if (bundle == null) {
            return null;
        }
        for (String key : bundle.keySet()) {
            if (key == null) {
                continue;
            }
            String lower = key.toLowerCase();
            if (!(lower.contains("conversation") || lower.contains("conv")
                    || lower.contains("session") || lower.contains("cid"))) {
                continue;
            }
            Object value = bundle.get(key);
            if (!(value instanceof CharSequence)) {
                continue;
            }
            String text = value.toString().trim();
            if (text.length() >= 6 && text.length() <= 40 && text.matches("[0-9:]+")) {
                return text;
            }
        }
        return null;
    }

    /** 候选会话 id：页面还没绑定时，用「此刻到达的消息」临时充当当前群。 */
    private static String pageCandidateId;
    private static long pageCandidateAt;
    /** 候选的有效期：5 分钟。太久的消息不能当成「眼前这个群」。 */
    private static final long CANDIDATE_TTL = 300000L;

    /** 最近一次聊天页绑定的会话 id（离开聊天页也留着，供群资料页配对群号）。 */
    private static String lastChatConvId;

    /** 诊断跑过没：按 Activity 类各跑一次，别把日志刷满。 */
    private static final java.util.Set<String> PROBED = new java.util.HashSet<>();
    private static boolean sProbedInfo;
    private static boolean sProbedSession;

    /**
     * 群资料页（顶部写「聊天信息」的那页）。
     *
     * <p>这页上有两样别处拿不到的东西：<b>群号</b>（「群号：710502591319」）
     * 和群名。群号是用户能看见、能报给我们、且不会变的标识，所以在这里采一次，
     * 存成「会话 id ↔ 群号」的映射 —— 之后白名单按群号也能对上。
     */
    // 群名和群号都在 SessionInfo 里，getConversationName() 直接给名字，
    // 所以资料页这里只是补一次群号，名字不读也不会缺。
    public static void captureGroupInfoPage(android.app.Activity activity, View decor) {
        try {
            String no = null;
            String title = null;
            no2Count = 0;
            String no2 = scanGroupNo(decor, 0);
            if (no2 != null) {
                no = no2;
            }
            if (no != null) {
                // 这个页面是从哪个群点进来的，优先用刚离开的聊天页 id
                String convId = pageConvId != null && !pageConvId.isEmpty()
                        ? pageConvId : lastChatConvId;
                // 这页是原生页面，群名和群号都是真文字（聊天页的标题是画在画布上的，
            // 读不到 —— 这就是「群名突然认不出来」的根本原因）。
            // 在这里读一次，名字就和会话 id 绑死，之后面板只用群名。
            String pageName = readTitleBySize(decor,
                    decor.getResources().getDisplayMetrics().heightPixels / 3);
            if (plausibleTitle(pageName)) {
                String conv = pageConvId != null && !pageConvId.isEmpty()
                        ? pageConvId : lastChatConvId;
                if (conv != null && !conv.isEmpty()) {
                    Config.rememberSession(conv, bareName(pageName));
                    Logs.add("群名：资料页绑定「" + bareName(pageName) + "」→ " + conv);
                }
            } else if (!pageName.isEmpty()) {
                Logs.add("群名：资料页读到的标题不像群名 → " + pageName);
            }
            Logs.add("群号：资料页读到 群号=" + no
                        + " 会话=" + (convId == null || convId.isEmpty() ? "未绑定" : convId));
                if (convId != null && !convId.isEmpty()) {
                    Config.rememberGroupNo(convId, no);
                }
            }
            if (!sProbedInfo) {
                sProbedInfo = true;
                StringBuilder sb = new StringBuilder("资料页探测：activity=")
                        .append(activity.getClass().getName());
                android.content.Intent intent = activity.getIntent();
                android.os.Bundle extras = intent == null ? null : intent.getExtras();
                if (extras != null) {
                    for (String key : extras.keySet()) {
                        Object v = extras.get(key);
                        if (v instanceof CharSequence) {
                            sb.append(' ').append(key).append('=').append(v);
                        }
                    }
                } else {
                    sb.append(" extras=无");
                }
                Logs.add(sb.toString());
            }
        } catch (Throwable t) {
            Logs.add("群号：资料页抓取失败 " + t.getClass().getSimpleName());
        }
    }

    /** 在视图树里找「群号：123456789012」这种文本，返回数字部分。 */
    private static String scanGroupNo(View view, int depth) {
        if (view == null || depth > 24 || no2Count > 400) {
            return null;
        }
        no2Count++;
        if (view instanceof android.widget.TextView) {
            CharSequence cs = ((android.widget.TextView) view).getText();
            if (cs != null) {
                String text = cs.toString();
                if (text.contains("群号")) {
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("群号\\D{0,3}([0-9]{6,20})").matcher(text);
                    if (m.find()) {
                        return m.group(1);
                    }
                }
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                String found = scanGroupNo(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static int no2Count;

    /**
     * 诊断：聊天页的 Activity 上到底哪里带着会话 id。
     *
     * <p>抖音 41.5 的聊天页自己有 Activity（ChatRoomActivity），但 intent 上没有
     * 会话参数、fragment 里也翻不到 —— 说明 id 存在业务对象里。这里把
     * Activity 的字段（含父类）挨个看一遍，只打印「看起来像会话 id 的值」，
     * 找到之后改成直接读那个字段，就不用再等消息来猜了。
     */
    public static void probeChatActivity(android.app.Activity activity) {
        if (activity == null) {
            return;
        }
        String probeKey = activity.getClass().getName();
        synchronized (PROBED) {
            if (!PROBED.add(probeKey)) {
                return;
            }
        }
        boolean sProbedChat = true;
        try {
            StringBuilder sb = new StringBuilder("群号探测：activity=")
                    .append(activity.getClass().getName());
            android.content.Intent intent = activity.getIntent();
            android.os.Bundle extras = intent == null ? null : intent.getExtras();
            if (extras == null) {
                sb.append(" extras=无");
            } else {
                sb.append(" extras={");
                for (String key : extras.keySet()) {
                    Object v = extras.get(key);
                    if (v instanceof CharSequence) {
                        sb.append(key).append('=').append(v).append(' ');
                    }
                }
                sb.append('}');
            }
            try {
                Object fm = activity.getFragmentManager();
                Object list = fm == null ? null
                        : fm.getClass().getMethod("getFragments").invoke(fm);
                sb.append(" fragments=").append(list instanceof java.util.List
                        ? ((java.util.List<?>) list).size() : -1);
            } catch (Throwable t) {
                sb.append(" fragments=?");
            }
            Logs.add(sb.toString());

            // 聊天页的 Activity 上可能有业务对象（session/param），
            // 先把字段的类型和值原样打出来，才知道会话 id 藏在哪。
            if (activity.getClass().getName().contains("ChatRoom")) {
                Class<?> dc = activity.getClass();
                int dumped = 0;
                while (dc != null && dc != Object.class && dumped < 40) {
                    for (java.lang.reflect.Field field : dc.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                            continue;
                        }
                        field.setAccessible(true);
                        Object v;
                        try {
                            v = field.get(activity);
                        } catch (Throwable t) {
                            continue;
                        }
                        String preview = v == null ? "null" : String.valueOf(v);
                        if (preview.length() > 90) {
                            preview = preview.substring(0, 90) + "...";
                        }
                        Logs.add("群号探测：ChatRoom 字段 " + field.getName()
                                + " (" + field.getType().getSimpleName() + ") = " + preview);
                        dumped++;
                    }
                    dc = dc.getSuperclass();
                }
            }
            Class<?> cls = activity.getClass();
            int shown = 0;
            while (cls != null && cls != Object.class && shown < 20) {
                for (java.lang.reflect.Field field : cls.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    field.setAccessible(true);
                    Object value;
                    try {
                        value = field.get(activity);
                    } catch (Throwable t) {
                        continue;
                    }
                    String text = value == null ? "" : String.valueOf(value);
                    boolean looksId = text.length() >= 6 && text.length() <= 60
                            && text.matches("[0-9:]+");
                    if (!looksId) {
                        continue;
                    }
                    Logs.add("群号探测：字段 " + field.getName() + " = " + text);
                    shown++;
                }
                cls = cls.getSuperclass();
            }
            if (shown == 0) {
                Logs.add("群号探测：Activity 字段里没有形如 id 的值，改找业务对象");
            }
            // androidx 的 FragmentManager：抖音的聊天页是 support fragment，
            // 平台 getFragmentManager 只拿到 ReportFragment，真正的东西在这里。
            try {
                Object sfm = activity.getClass().getMethod("getSupportFragmentManager")
                        .invoke(activity);
                Object list = sfm.getClass().getMethod("getFragments").invoke(sfm);
                if (list instanceof java.util.List) {
                    Logs.add("群号探测：support fragments=" + ((java.util.List<?>) list).size());
                    for (Object f : (java.util.List<?>) list) {
                        if (f == null) {
                            continue;
                        }
                        Logs.add("群号探测：support fragment=" + f.getClass().getName());
                        Object session = findFieldValueByType(f, "SessionInfo");
                        if (session != null) {
                            Logs.add("群号探测：support fragment 里有 SessionInfo");
                        }
                        // 群名一定也在某个对象上（页面画出来了），只是不在 SessionInfo 里。
                        // 把 fragment 里「类型名像业务对象」的字段挖一层，打印它们的字符串取值，
                        // 找到之后就能像 id 一样直接读，不用再由用户起名。
                        dumpNameCandidates(f, "  fragment");
                    }
                }
            } catch (Throwable t) {
                Logs.add("群号探测：support fragment 读不到 " + t.getClass().getSimpleName());
            }
            // 再看一眼 Fragment：会话 id 常常作为 fragment 参数或它的字段存在
            try {
                Object fm = activity.getFragmentManager();
                Object list = fm == null ? null
                        : fm.getClass().getMethod("getFragments").invoke(fm);
                if (list instanceof java.util.List) {
                    for (Object fragment : (java.util.List<?>) list) {
                        if (fragment == null) {
                            continue;
                        }
                        Logs.add("群号探测：fragment=" + fragment.getClass().getName());
                        Class<?> fc = fragment.getClass();
                        int fShown = 0;
                        while (fc != null && fc != Object.class && fShown < 12) {
                            for (java.lang.reflect.Field field : fc.getDeclaredFields()) {
                                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                                    continue;
                                }
                                field.setAccessible(true);
                                Object v;
                                try {
                                    v = field.get(fragment);
                                } catch (Throwable t) {
                                    continue;
                                }
                                if (v instanceof android.os.Bundle) {
                                    StringBuilder args = new StringBuilder();
                                    for (String k : ((android.os.Bundle) v).keySet()) {
                                        Object av = ((android.os.Bundle) v).get(k);
                                        if (av instanceof CharSequence) {
                                            args.append(' ').append(k).append('=').append(av);
                                        }
                                    }
                                    if (args.length() > 0) {
                                        Logs.add("群号探测：fragment 参数" + args);
                                        fShown++;
                                    }
                                    continue;
                                }
                                String text = v == null ? "" : String.valueOf(v);
                                if (text.length() >= 6 && text.length() <= 60
                                        && text.matches("[0-9:]+")) {
                                    Logs.add("群号探测：fragment 字段 " + field.getName()
                                            + " = " + text);
                                    fShown++;
                                }
                            }
                            fc = fc.getSuperclass();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Logs.add("群号探测失败：" + t.getClass().getSimpleName());
        }
    }

    /**
     * 在聊天页做一次「当前是哪个会话」的绑定（不碰任何 UI）。
     *
     * <p>这是大肥鱼能「精准发到对应群」的前提。旧版是会话页的桌宠顺手在做，
     * 桌宠搬到消息页之后就没人干了 —— {@code pageConvId} 永远是空，
     * 所有回复都被判成「当前页不是这个群」，全部挂起，表现就是
     * 「识别了一堆内容却一条也发不出去」。
     *
     * <p><b>必须廉价</b>：只读 Activity 的 intent / 会话参数（反射一两个字段），
     * 不扫标题、不挖 fragment、不加 View。会话页是整个 App 里视图树最大的一页，
     * 在这里每几秒做一次全树遍历，返回键的 down/up 就会被拖到跟踪失效 ——
     * 旧桌宠的 {@code probeChatActivity + OnGlobalLayout} 正是这么把返回键搞坏的。
     * 名字不在这里学：消息到达时（rememberSession）和用户点开关时都会补。
     */
    public static void bindCurrentPage(android.app.Activity activity) {
        if (activity == null) {
            return;
        }
        try {
            String id = conversationIdFromActivity(activity);
            if (id != null && !id.isEmpty()) {
                bindPageConversation(id);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把当前页面绑到某个会话 id：之后「开关」和「记名字」都以它为准。 */
    public static void bindPageConversation(String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        String prevPage = pageConvId;
        pageConvId = id;
        // 页面上真正打开的是哪个会话，只有这里知道 —— 排查「群里不回」时
        // 第一件事就是拿它和消息里的会话 id 对一下。
        if (!id.equals(prevPage)) {
            Logs.add("大肥鱼页面：当前会话 = " + id + "（标题=" + pageTitle + "）");
        }
        if (!id.equals(lastConvId)) {
            lastConvId = id;
            pageTitle = "";
            // 换群了：给 12 秒静默期，把回放的历史消息放过去
            quietUntil = System.currentTimeMillis() + 12000L;
        }
        // 如果用户刚在「全部群」里拨开了一个还没绑定的群，这里正好把 id 认下来
        SessionBinder.onConversation(id);
        // 切到这个群了：看看有没有属于它的回复在排队
        MAIN.postDelayed(GroupAutoReply::flushPending, 600L);
    }

    /**
     * 进了聊天页，但认不出是哪个会话（intent 没有 id、标题也对不上已知的群）。
     *
     * <p>这时候要把 pageConvId 清掉：留着就是上一个群的 id，
     * 后面的校验会拿它当「现在在这个群」的证据，回复一准发错。
     * 标题要留着 —— 它就是判定页面身份的依据。
     */
    public static void markPageUnknown() {
        pageConvId = null;
    }

    /**
     * 离开聊天页时调用：把「当前页面是哪个会话」清空。
     *
     * <p>不清的话，用户从 A 群退到消息页、再点进 B 群之前，
     * 那些还在生成中的 A 群回复会以为「还在 A 群」而发出去。
     */
    public static void clearPageConversation() {
        // 留着给「群资料页」用：从群里点进资料页时，聊天页的 id 刚被清掉，
        // 而群号就写在那页上 —— 没有这个备份，群号永远绑不到会话上。
        if (pageConvId != null && !pageConvId.isEmpty()) {
            lastChatConvId = pageConvId;
        }
        pageConvId = null;
        pageTitle = "";
        // 候选跟着页面走：离开聊天页就作废，否则下个群会拿到上个群的 id
        pageCandidateId = null;
    }

    /**
     * 调试用：一眼看清「现在这个页面到底被认成了哪个群」。
     *
     * <p>排查「发错群 / 不回」时最费时间的就是这一步 —— 日志里全是 id，
     * 而 id 换个数字就完全看不出区别。这里把三条证据（实时 id、绑定 id、标题）
     * 和最终的判定结果一起打出来，直接看出是哪一环错了。
     */
    public static String debugState() {
        StringBuilder sb = new StringBuilder();
        sb.append("实时id=").append(shortId(liveConvId()))
                .append(" 绑定id=").append(shortId(pageConvId))
                .append(" 标题=").append(pageTitle == null ? "" : pageTitle)
                .append(" 最近会话=").append(shortId(lastConvId))
                .append("/").append(lastConvName)
                .append(" 类型=").append(lastConvType)
                .append(" 群开关=").append(Config.fatFishGroupReply())
                .append(" 全部群=").append(Config.fatFishReplyAll())
                .append(" 主动接话=").append(Config.fatFishActiveChat())
                .append(" 触发词=").append(Config.fatFishTrigger())
                .append(" 白名单=").append(Config.fatFishSessionAllow());
        String current = currentPageConversation();
        if (current != null && !current.isEmpty()) {
            sb.append(" 本页判定=").append(pageMatches(liveConvId(), current,
                    Config.sessionNameOf(current), lastTalkText(current)));
        }
        return sb.toString();
    }

    /**
     * 当前（最近活跃）会话的 id，没有则 null。
     *
     * <p>以前直接返回 {@code lastConvId} —— 那是「最后一条消息进来的会话」，
     * 跟用户此刻打开的页面完全是两回事。于是「点进 A 群 → 打开开关」
     * 实际把 B 群的 id 写进了白名单：B 群（用户根本没开）开始回，
     * A 群（用户明明开了）一句不说。这正是「开了却不聊天」的根因。
     * 现在以页面为准，页面读不到才退回最后来消息的会话。
     */
    public static String currentConversationId() {
        String live = currentPageConversation();
        if (live != null && !live.isEmpty()) {
            return live;
        }
        return lastConvId;
    }

    /**
     * 面板「会话大肥鱼」专用的会话 id。
     *
     * <p>和 {@link #currentConversationId()} 的区别：**不退回 lastConvId**。
     * lastConvId 是「最后来消息的群」，人明明在 B 群、刚收到 A 群的推送时，
     * 它给的是 A —— 于是开关被绑到了 A 群上：B 群里一句都不回，A 群反而被开了。
     * 这正是「我在群里开了，它却没反应」的一个直接来源。
     *
     * <p>取不到就返回空串，由界面提示「先等一条新消息」，宁可不绑也不绑错。
     */
    public static String pageConversationForDialog(android.content.Context ctx) {
        String live = liveConvId();
        if (live != null && !live.isEmpty()) {
            return live;
        }
        if (pageConvId != null && !pageConvId.isEmpty()) {
            return pageConvId;
        }
        // 页面上刚来过消息：用它当「当前群」。这是 41.5 上唯一能立刻拿到 id 的路子。
        if (pageCandidateId != null && !pageCandidateId.isEmpty()
                && System.currentTimeMillis() - pageCandidateAt < CANDIDATE_TTL) {
            return pageCandidateId;
        }
        try {
            String byTitle = resolvePageConversation(titleFromUi(ctx));
            if (byTitle != null && !byTitle.isEmpty()) {
                return byTitle;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 当前会话是不是群聊（1=单聊 2=群聊 0=未知按群处理）。 */
    public static boolean currentIsGroup() {
        return lastConvType != 1;
    }

    private static int convTypeOf(Object message) {
        try {
            Method m = noArg(message.getClass(),
                    "getConversationType", "getConvType", "getConversationTypeV2");
            if (m != null) {
                Object value = m.invoke(message);
                if (value instanceof Number) {
                    return ((Number) value).intValue();
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    public static String currentConversationName() {
        return lastConvName;
    }

    /**
     * 当前页面对应的会话名。
     *
     * <p>优先读页面顶部标题：私聊页标题就是对方昵称，群聊页是群名 +（人数）。
     * 之前直接用「最后一条消息的会话名」，在私聊页会显示成上一个群的名字，是错的。
     */
    public static String currentSessionLabel(android.content.Context context) {
        // 实时读顶部标题最准：群聊是「群名 (人数)」，私聊是对方昵称。
        // 以前优先用 pageTitle 缓存，刚点进群的那一两秒还是上一个群的名字。
        String fromUi = titleFromUi(context);
        if (plausibleTitle(fromUi)) {
            return fromUi.trim();
        }
        String cached = pageTitle;
        if (plausibleTitle(cached)) {
            return cached.trim();
        }
        // 走到这里说明前两个候选都不像名字：宁可退回最近见过的真名，
        // 也不要把「消息」「在线」这种界面词当成会话名显示出来。
        if (Config.usableSessionName(lastConvName)) {
            return lastConvName.trim();
        }
        return "";
    }

    /** 顶部读到的那段字像不像会话名：把「23名群友在线」「公告」「简介」这类排除掉。 */
    private static boolean plausibleTitle(String value) {        if (value == null) {
            return false;
        }
        String text = value.trim();
        if (text.length() < 2 || text.length() > 30) {
            return false;
        }
        // 抖音把群名和人数拆成两个控件：「涨赞」和「(236)」。
        // 只拿到「(236)」的话群名就丢了，这种直接不算候选。
        if (text.matches("[(（][0-9]+[)）]") || text.matches("[0-9]+")) {
            return false;
        }
        return !(text.contains("在线") || text.contains("群友")
                || text.contains("公告") || text.contains("简介")
                || text.contains("互粉伙伴计划")
                || text.equals("消息") || text.equals("首页") || text.equals("我"));
    }

    /**
     * 群聊页顶部的人数：优先「群名 (183)」，其次「183名群友在线」。
     *
     * <p>只扫屏幕上方 1/8，避免把聊天记录里的「3人」当成群人数。
     */
    public static String memberCountOnPage(android.content.Context context) {
        try {
            if (!(context instanceof Activity)) {
                return "";
            }
            Activity activity = (Activity) context;
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (decor == null) {
                return "";
            }
            int limit = activity.getResources().getDisplayMetrics().heightPixels / 8;
            java.util.regex.Matcher bracket = java.util.regex.Pattern
                    .compile("[(（](\\d+)[)）]").matcher("");
            java.util.regex.Matcher plain = java.util.regex.Pattern
                    .compile("(\\d+)\\s*(?:名群友|名成员|位成员|人群友|人)").matcher("");
            java.util.List<String> found = new java.util.ArrayList<>();
            scanCount(decor, limit, found, 0);
            for (String text : found) {
                bracket.reset(text);
                if (bracket.find()) {
                    return bracket.group(1);
                }
            }
            for (String text : found) {
                plain.reset(text);
                if (plain.find()) {
                    return plain.group(1);
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void scanCount(View view, int limit, java.util.List<String> out, int depth) {
        if (view == null || depth > 30 || out.size() > 30) {
            return;
        }
        if (view instanceof android.widget.TextView && view.isShown()) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null && text.length() > 0 && text.length() < 40) {
                int[] location = new int[2];
                view.getLocationOnScreen(location);
                if (location[1] >= 0 && location[1] < limit) {
                    out.add(text.toString());
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                scanCount(group.getChildAt(i), limit, out, depth + 1);
            }
        }
    }

    /**
     * 页面稳定时把标题记下来（由 FatFishFab 在识别到聊天页时调用）。
     *
     * <p>点按钮那一刻再去取标题，容易受弹窗层级影响；在页面刚显示出聊天页时
     * 抓一次最可靠，群聊标题本身就带「(人数)」。
     */

    /**
     * 当前前台的 Activity。
     *
     * <p>反射读 ActivityThread 里未暂停的那个 —— 不 hook onResume，
     * 免得再踩一次「抖音某些页面不走回调」的坑。
     */
    private static Activity topActivity() {
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method current =
                    threadClass.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object thread = current.invoke(null);
            if (thread == null) {
                return null;
            }
            java.lang.reflect.Field field = threadClass.getDeclaredField("mActivities");
            field.setAccessible(true);
            Object value = field.get(thread);
            if (!(value instanceof java.util.Map)) {
                return null;
            }
            for (Object record : ((java.util.Map<?, ?>) value).values()) {
                if (record == null) {
                    continue;
                }
                java.lang.reflect.Field paused =
                        record.getClass().getDeclaredField("paused");
                paused.setAccessible(true);
                if (Boolean.TRUE.equals(paused.get(record))) {
                    continue;
                }
                java.lang.reflect.Field act =
                        record.getClass().getDeclaredField("activity");
                act.setAccessible(true);
                Object target = act.get(record);
                if (target instanceof Activity) {
                    return (Activity) target;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 从聊天页读最近几条消息（带说话人）。
     *
     * <p>内存里那几行只有内容没有主语，模型分不清谁在跟谁说话；
     * 界面上的气泡是「昵称：内容」，拿它当上下文，回复才对得上话题。
     */
    /**
     * 页面上下文，但先确认「眼前这一页就是目标群」。
     *
     * <p>hook 收到的消息可能是后台推来的，这时用户可能正停在消息列表、
     * 甚至别的群。把那一页的文字当成这个群的聊天记录喂给模型，
     * 它就会对着别人的会话回话 —— 这是「回复对不上」的另一种来源。
     * 标题对不上就返回空，让消息流自己兜底。
     */
    /**
     * 从数据库取这个群最近几句，拼成「谁：说了什么」。
     *
     * <p>为什么需要它：抖音 41.5 的聊天页是 Flare 虚拟节点，View 树里没有气泡文字，
     * {@code pageTalkText} 在会话页读出来永远是空的 —— 模型没有上下文就只能 SKIP，
     * 表现就是「进群了但一句都不回」。{@code msg} 表里 content/created_time 都是齐的。
     *
     * <p>msg 只有 sender 的数字 id、没有昵称，所以统一记「群友」：
     * 至少让模型知道有几个人在聊、最后一句说了什么。
     */
    private static String dbTalk(String conv) {
        if (conv == null || conv.isEmpty()) {
            return "";
        }
        java.util.List<String[]> rows = ImWcdb.recentMessages(conv, 6);
        if (rows.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String[] r : rows) {
            if (r == null || r.length < 2 || r[1] == null || r[1].isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            String text = r[1].replace('\n', ' ');
            if (text.length() > 60) {
                text = text.substring(0, 60);
            }
            sb.append("群友：").append(text);
        }
        return sb.toString();
    }

    private static String pageTalkText(String expect) {
        if (expect != null && !expect.isEmpty()) {
            String title = pageTitle;
            if (title != null && !title.trim().isEmpty()
                    && !bareName(title).equals(bareName(expect))) {
                return "";
            }
        }
        return pageTalkText();
    }

    /**
     * 屏幕上最近几条聊天文字的短缓存。
     *
     * <p>这是全模块最贵的一次读：{@link PageContextReader#recent} 要递归遍历整棵视图树，
     * 把每个气泡里的昵称、正文都读出来。以前它对**每条消息**都跑一遍，十几个群一起
     * 来消息时就是每秒十几次全树遍历 —— 主线程被占满，返回键的 down/up 跟踪随之失效。
     *
     * <p>300ms 内复用同一份结果：屏幕上不可能 300ms 就换一批消息，语义上没有损失。
     */
    private static volatile String sPageTextCache;
    private static volatile long sPageTextCacheAt;

    private static String pageTalkText() {
        long now = System.currentTimeMillis();
        if (now - sPageTextCacheAt < 300L) {
            return sPageTextCache == null ? "" : sPageTextCache;
        }
        String result = readPageTalkText();
        sPageTextCache = result;
        sPageTextCacheAt = now;
        return result;
    }

    private static String readPageTalkText() {
        try {
            Activity activity = topActivity();
            if (activity == null || activity.getWindow() == null) {
                return "";
            }
            java.util.List<PageContextReader.Line> lines =
                    PageContextReader.recent(activity.getWindow().getDecorView(), 10);
            // 只有一条也要：刚进群、或者群里刚有人说话时，屏幕上就只有一条。
            // 以前卡「至少两条」，于是偶尔能读到的真名也被丢掉，
            // 上下文永远退回到没有主语的「群友：…」。
            if (lines.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (PageContextReader.Line line : lines) {
                String text = line.text;
                if (text.length() > 40) {
                    text = text.substring(0, 40);
                }
                sb.append("· ").append(text).append('\n');
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 当前聊天页的标题（只有真的在聊天页才有值）。 */
    public static String currentPageTitle() {
        return pageTitle == null ? "" : pageTitle;
    }

    /**
     * 当前页面是不是群聊。
     *
     * <p>三层判断，从可靠到兜底：
     * 1. 消息自带的 conversationType（最准）；
     * 2. 页面底部工具栏有没有「群聊AI」——这个按钮只有群里有；
     * 3. 标题里带「(人数)」。
     */
    public static boolean currentIsGroupOnPage(android.content.Context context) {
        // 页面优先：聊天页底部有「群聊AI」、或标题带「(人数)」，就是群。
        //
        // 以前先看 lastConvType，而它是**最后一条消息**的类型 —— 群里偶尔来一条
        // 私聊卡片、或者刚点进群还没收到消息，lastConvType 就是 1/0，
        // 于是「会话大肥鱼」弹窗写着「已开启 · 只回这个私聊」，人就在群里。
        boolean pageSaysGroup = false;
        if (context instanceof Activity) {
            try {
                Activity activity = (Activity) context;
                View decor = activity.getWindow() == null ? null
                        : activity.getWindow().getDecorView();
                if (decor != null && hasText(decor, "群聊AI", 0)) {
                    pageSaysGroup = true;
                }
            } catch (Throwable ignored) {
            }
        }
        String label = titleFromUi(context);
        if (label == null || label.trim().isEmpty()) {
            label = pageTitle;
        }
        if (!pageSaysGroup && label != null && label.matches(".*[(（]\\d+[)）].*")) {
            pageSaysGroup = true;
        }
        if (pageSaysGroup) {
            return true;
        }
        if (lastConvType == 1) {
            return false;
        }
        return lastConvType >= 2;
    }

    /**
     * 页面稳定时把标题记下来（由桌宠在识别到聊天页时调用）。
     *
     * <p>点桌宠那一刻再去取标题，容易受弹窗层级影响；在页面刚显示出聊天页时
     * 抓一次最可靠，群聊标题本身就带「(人数)」。
     */
    public static void rememberTitleFromView(View decor) {
        try {
            if (decor == null) {
                return;
            }
            int limit = decor.getResources().getDisplayMetrics().heightPixels / 7;
            String best = readTitle(decor, limit);
            if (plausibleTitle(best)) {
                pageTitle = best.trim();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasText(View view, String key, int depth) {
        if (view == null || depth > 20) {
            return false;
        }
        if (view instanceof android.widget.TextView) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null && text.toString().contains(key)) {
                return true;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasText(group.getChildAt(i), key, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 从当前聊天页的标题栏取群名。
     *
     * <p>消息对象上没有可靠的 name 字段（反射试过 getConversationName 等，取不到），
     * 但聊天页顶部的标题就是群名 —— 直接读界面，比逆向对话服务简单得多。
     * 取屏幕上方 1/8 区域内、看起来像标题的那个文本。
     */
    public static String titleFromUi(android.content.Context context) {
        try {
            if (!(context instanceof Activity)) {
                return "";
            }
            Activity activity = (Activity) context;
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (decor == null) {
                return "";
            }
            int limit = activity.getResources().getDisplayMetrics().heightPixels / 8;
            String best = readTitle(decor, limit);
            if (best.length() < 2) {
                // 聊天页的群名有时不在 Activity 的主窗口里（顶部标题由另一个
                // 窗口/Surface 绘制）。把所有窗口都扫一遍，谁有像群名的字就用谁。
                best = readTitleFromAnyWindow(activity, limit);
            }
            if (best.length() >= 2) {
                lastConvName = best;
                // 名字只能记到**这个页面绑定的会话**上。用 lastConvId 会把
                // 「刚收到推送的那个群」和「眼前这个群」的名字写串，
                // 而且错的名字是落盘的，重启也好不了。
                //
                // 另外只有聊天页（底部有输入框）才写：消息列表顶部也有一排
                // 像名字的字（「全部」「未读」），写进去同样是污染。
                String target = (pageConvId != null && !pageConvId.isEmpty())
                        ? pageConvId : lastConvId;
                // 语音模式下输入框换成「按住 说话」，EditText 可能不在树上了。
                // 只认 EditText 会让「进群读标题记名字」整条链路停摆 ——
                // 名字记不下，白名单里的 name: 条目就永远对不上。
                boolean onChatPage = findEditText(decor, 0) != null
                        || hasVoiceBar(decor, 0);
                if (onChatPage && target != null && !target.isEmpty()) {
                    Config.rememberSession(target, bareName(best));
                }
            }
            return best;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 在「屏幕最上面一条」里挑出会话标题。
     *
     * <p>两件事分开做：先按**结构**把不该看的排除掉（聊天正文列表），
     * 再按字号/位置打分。之前只做打分，于是正文气泡（字号和标题相近、
     * 刚好滚到屏幕最上面）会把群名顶掉 —— 面板上显示的
     * 「炸天是打有概率爆高一级的 (37)」就是这么来的。
     *
     * <p>抖音 41.3 的标题栏是这样的：
     * <pre>
     *   DmtTextView='元气前传'   DmtTextView='(37)'   NumberSlipTextView='8'
     *   CustomRecyclerView   ← 下面这些才是聊天内容
     *     RichTextSpanInterceptNoTextView='炸天是打有概率爆高一级的'
     * </pre>
     * 群名和人数是**两个控件**，所以要拼一下才和手机上看到的一致。
     */
    private static String readTitle(View decor, int limit) {
        if (decor == null) {
            return "";
        }
        java.util.List<String> texts = new java.util.ArrayList<>();
        java.util.List<float[]> metrics = new java.util.ArrayList<>();
        // 第一遍：把列表整棵砍掉，剩下的基本只有标题栏。
        collectTitle(decor, new int[2], limit, texts, metrics, 0, true);
        String best = pickTitle(texts, metrics, false);
        if (!best.isEmpty()) {
            return best;
        }
        // 第二遍：有些版本整页就是一个 RecyclerView（标题也在里面），
        // 结构过滤会把标题一起挡掉。这时只认「名字 + 同一行的 (人数)」这一对，
        // 聊天正文旁边不会正好挂着一个「(37)」，不会认错。
        texts.clear();
        metrics.clear();
        collectTitle(decor, new int[2], limit, texts, metrics, 0, false);
        best = pickTitleWithCount(texts, metrics);
        if (!best.isEmpty()) {
            return best;
        }
        // 第三遍：退化成「谁自带 (人数) 就认谁」。
        best = pickTitle(texts, metrics, true);
        if (!best.isEmpty()) {
            return best;
        }
        // 第四遍：不猜结构，直接在屏幕最上面挑字号最大的一行字。
        //
        // 前三遍都依赖「标题栏不在列表里」这类结构假设，抖音改一次布局就全空，
        // 结果就是群名读不到 → 名字对不上 id → 白名单全失效。
        // 这一遍只看位置和字号，最不容易被布局改动影响。
        return readTitleBySize(decor, limit);
    }

    /** 兜底：屏幕最上方、字号最大、且不像界面词的那行字。 */
    /** 依次扫所有窗口根视图，取第一个像群名的标题。 */
    private static String readTitleFromAnyWindow(android.app.Activity activity, int limit) {
        try {
            for (View root : com.doudi.module.util.UiDump.roots(activity)) {
                if (root == null || root == activity.getWindow().getDecorView()) {
                    continue;
                }
                String found = readTitleBySize(root, limit);
                if (plausibleTitle(found)) {
                    return found;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 底部有没有「按住 说话」—— 语音模式下的聊天页判据。 */
    private static boolean hasVoiceBar(View view, int depth) {
        if (view == null || depth > 24) {
            return false;
        }
        if (view instanceof android.widget.TextView && view.isShown()) {
            CharSequence cs = ((android.widget.TextView) view).getText();
            String text = cs == null ? "" : cs.toString().replace(" ", "");
            if (text.contains("按住说话") || text.contains("松手发送")) {
                return true;
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasVoiceBar(group.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String readTitleBySize(View decor, int limit) {
        String[] junk = {"聊天", "公告", "置顶", "收藏", "设置", "消息", "在线",
                "群聊", "详情", "返回", "更多", "聊天信息", "群聊信息", "群聊成员"};
        String best = "";
        float bestSize = 0.0f;
        java.util.List<View> stack = new java.util.ArrayList<>();
        stack.add(decor);
        int visited = 0;
        while (!stack.isEmpty() && visited < 600) {
            View view = stack.remove(stack.size() - 1);
            visited++;
            if (!(view instanceof android.view.ViewGroup)
                    && view instanceof android.widget.TextView && view.isShown()) {
                CharSequence cs = ((android.widget.TextView) view).getText();
                String text = cs == null ? "" : cs.toString().trim();
                if (text.length() >= 2 && text.length() <= 30) {
                    int[] loc = new int[2];
                    view.getLocationOnScreen(loc);
                    if (loc[1] >= 0 && loc[1] < limit) {
                        boolean skip = false;
                        for (String word : junk) {
                            if (text.equals(word)) {
                                skip = true;
                                break;
                            }
                        }
                        if (!skip && !text.contains("群友在线") && !text.contains("名成员")
                                && !text.matches("[0-9:：.,%]+")) {
                            float size = ((android.widget.TextView) view).getTextSize();
                            if (size > bestSize) {
                                bestSize = size;
                                best = text;
                            }
                        }
                    }
                }
            }
            if (view instanceof android.view.ViewGroup) {
                android.view.ViewGroup group = (android.view.ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    stack.add(group.getChildAt(i));
                }
            }
        }
        return best;
    }

    /** 打分挑一个；{@code requireCount} 时只接受自带「(人数)」的。 */
    private static String pickTitle(java.util.List<String> texts,
                                    java.util.List<float[]> metrics,
                                    boolean requireCount) {
        String best = "";
        int bestIndex = -1;
        int bestScore = -1;
        for (int i = 0; i < texts.size(); i++) {
            float[] metric = metrics.get(i);
            if (metric.length > 4 && metric[4] > 0.5f) {
                continue;      // 「(37)」这种人数片段，只用来拼接，不单独当标题
            }
            String candidate = texts.get(i);
            if (requireCount && !candidate.matches(".*[(（]\\d+[)）].*")) {
                continue;
            }
            if (!plausibleTitle(candidate)) {
                continue;
            }
            int score = (int) (metric[1] * 10.0f);
            if (candidate.matches(".*[(（]\\d+[)）].*")) {
                score += 500;      // 「群名 (183)」几乎不会认错
            }
            score += Math.max(0, 60 - (int) metric[0] / 8);
            if (score > bestScore) {
                bestScore = score;
                bestIndex = i;
                best = candidate;
            }
        }
        return bestIndex < 0 ? "" : mergeCount(best, bestIndex, texts, metrics);
    }

    /** 只认「名字 + 同一行右边那个 (人数)」这一个组合。 */
    private static String pickTitleWithCount(java.util.List<String> texts,
                                             java.util.List<float[]> metrics) {
        String best = "";
        int bestIndex = -1;
        float bestSp = -1f;
        for (int i = 0; i < texts.size(); i++) {
            String candidate = texts.get(i);
            float[] metric = metrics.get(i);
            if ((metric.length > 4 && metric[4] > 0.5f) || !plausibleTitle(candidate)) {
                continue;
            }
            boolean paired = candidate.matches(".*[(（]\\d+[)）].*");
            for (int k = 0; k < texts.size() && !paired; k++) {
                float[] other = metrics.get(k);
                if (other.length < 5 || other[4] < 0.5f) {
                    continue;      // 只和人数片段配对
                }
                paired = Math.abs(other[0] - metric[0]) <= 28f;
            }
            if (paired && metric[1] > bestSp) {
                bestSp = metric[1];
                bestIndex = i;
                best = candidate;
            }
        }
        return bestIndex < 0 ? "" : mergeCount(best, bestIndex, texts, metrics);
    }

    /** 名字没带人数时，把同一行右边的「(37)」拼上来，和手机顶部显示一致。 */
    private static String mergeCount(String name, int index,
                                     java.util.List<String> texts,
                                     java.util.List<float[]> metrics) {
        if (name == null || name.isEmpty() || name.matches(".*[(（]\\d+[)）].*")) {
            return name;
        }
        float[] own = metrics.get(index);
        float y = own[0];
        float right = own[3];
        for (int i = 0; i < texts.size(); i++) {
            float[] other = metrics.get(i);
            if (other.length < 5 || other[4] < 0.5f) {
                continue;
            }
            if (Math.abs(other[0] - y) <= 28f && other[2] >= right - 8f) {
                return name + " " + texts.get(i);
            }
        }
        return name;
    }

    /**
     * 这个 View 是不是「聊天内容列表」。
     *
     * <p>标题栏永远在列表外面。抖音的消息区是 {@code CustomRecyclerView}
     * （名字里带 RecyclerView），正文控件是 {@code RichTextSpanInterceptNoTextView}
     * —— 认得这两个就不会再把「谁说了什么」当成群名。
     */
    private static boolean isListContainer(View view) {
        String cls = view.getClass().getName();
        return cls.contains("RecyclerView") || cls.contains("ListView")
                || cls.contains("GridView") || cls.contains("ScrollView")
                || cls.contains("ViewPager") || cls.contains("AdapterView");
    }

    private static void collectTitle(View view, int[] location, int limit,
                                     java.util.List<String> out,
                                     java.util.List<float[]> metrics, int depth,
                                     boolean skipLists) {
        if (view == null || depth > 30 || out.size() > 40) {
            return;
        }
        // 整棵列表子树都不看：标题不在里面，里面全是聊天记录。
        if (skipLists && isListContainer(view)) {
            return;
        }
        if (view instanceof android.widget.TextView && view.isShown()) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null) {
                String s = text.toString().trim();
                String cls = view.getClass().getName();
                // 正文控件：哪怕它滚到了屏幕最上面，也绝不可能是群名
                if (cls.contains("RichTextSpan") || cls.contains("SpanIntercept")) {
                    return;
                }
                // 标题判据：位置靠上、字号明显大于副标题、长度像名字、不是这些界面词
                // 只挡明确是界面控件的词；「赞」「更多」这类群名里很常见，不能挡
                boolean countToken = s.matches("[(（][0-9]{1,5}[)）]");
                boolean looksLikeTitle = countToken
                        || (s.length() >= 2 && s.length() <= 30
                        && !s.contains("公告") && !s.contains("简介") && !s.contains("高收益")
                        && !s.contains("在线") && !s.contains("群友") && !s.contains("成员")
                        && !s.equals("返回") && !s.contains("搜索") && !s.contains("粉丝")
                        && !s.equals("消息") && !s.equals("首页") && !s.equals("我"));
                if (looksLikeTitle) {
                    view.getLocationOnScreen(location);
                    if (location[1] >= 0 && location[1] < limit) {
                        float sp = ((android.widget.TextView) view).getTextSize()
                                / view.getResources().getDisplayMetrics().scaledDensity;
                        // 人数片段字号偏小也算（它只用于拼接，不参与打分）
                        if (sp >= 15f || countToken) {
                            out.add(s);
                            metrics.add(new float[]{location[1], sp, location[0],
                                    location[0] + view.getWidth(), countToken ? 1f : 0f});
                        }
                    }
                }
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectTitle(group.getChildAt(i), location, limit, out, metrics,
                        depth + 1, skipLists);
            }
        }
    }

}
