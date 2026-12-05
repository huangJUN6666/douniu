package com.doudi.module.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.util.AiClient;
import com.doudi.module.util.Logs;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 大肥鱼：让 AI 按人设自己决定「这条视频看不看、看多久、要不要点赞评论」。
 *
 * <h3>一次决策的生命周期</h3>
 * <pre>
 * 检测到换视频（pager 的 currentIndex 变了）
 *   ↓ 主线程抓界面文字（标题/作者/文案，最多 12 条）
 *   ↓ 丢到单线程池里问 AI（主线程立刻返回，不阻塞播放）
 *   ↓ AI 回 JSON：{watch, why, like, comment}
 *   ↓ watch 秒到了 → 点赞已做 → 评论（延后到翻页前）→ 翻页
 * </pre>
 *
 * <h3>三条不显眼但很关键的约束</h3>
 * <ol>
 *   <li><b>主线程不碰网络，后台线程不碰 View</b>。View 属性必须在主线程读，
 *       否则偶发 ConcurrentModification / 读到半初始化状态。</li>
 *   <li><b>决策带代次</b>。AI 要 1~3 秒，这期间用户可能已经滑走了。
 *       过期的结果绝不能落到新视频头上，否则会出现「新视频刚出来就被翻走」。</li>
 *   <li><b>评论放在翻页前</b>。打开评论面板会暂停视频播放，
 *       如果在视频刚开始时评论，等于把「有效观看」打断了，金币白刷。</li>
 *   <li><b>评论面板和主界面同一个根</b>。面板是往 decorView 里加的子 View，
 *       直接 {@code activity.getWindow().getDecorView()} 就能找到，
 *       不用遍历 WindowManagerGlobal，那样反而会拿到已经销毁的旧窗口。</li>
 * </ol>
 */
public final class FatFishHook {

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static volatile Activity sCurrent;
    private static volatile boolean sRunning;

    /** 问 AI 的线程池：单线程，天然串行，不会因为连滑几屏就并发打爆接口 */
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "doudi-fatfish");
        t.setDaemon(true);
        return t;
    });

    // ------------------------------------------------------------ 一条龙（随机流）

    /** 本轮开始时间；0 = 还没开始 */
    private static volatile long sFlowStartAt;
    /** 本轮已刷条数 */
    private static volatile int sFlowVideos;
    /** 刷到第几条时插一个广告（每次随机重算） */
    private static volatile int sNextAdAt;
    /** 本轮是否已经自然结束 */
    private static volatile boolean sFlowDone;

    /** 已刷条数（面板展示）。 */
    public static int flowVideos() {
        return sFlowVideos;
    }

    /** 当前 Activity：给 AdWatcher 用，它也要在屏幕上找按钮。 */
    public static Activity currentActivity() {
        return sCurrent;
    }

    /** 上次主动退出直播间的时间：防止连按返回把整个 App 退掉。 */
    private static volatile long sLastLiveBackAt;

    /**
     * 信息流里混进来的直播间卡片。
     *
     * <p>推荐流并不是纯视频：中间会插直播预览卡（「直播中」「点击进入直播间」），
     * 这种卡片没有点赞/评论/收藏那一竖排。以前按视频处理，结果是
     * 每条都要问一次 AI、再去点评论，点不到就记一条「找不到评论入口」。
     * 认出来直接跳过，省一次 token，也省一次误判。
     */
    private static boolean isLiveCard(View root) {
        // 只认那个明确的入口胶囊（「点击进入直播间」/「进入直播间」）。
        // 不能只凭「直播中」三个字：正常视频的文案里也常出现，
        // 一误判就整条视频不评论，用户会以为评论功能坏了。
        // 只看当前这一屏：隔壁那条是直播卡片，不代表眼前这条也是
        return root != null && findByTextLoose(currentPage(root),
                new String[]{"点击进入直播间", "进入直播间"}) != null;
    }

    /**
     * 这条到底是普通视频，还是直播间 / 直播卡片。
     *
     * <p>以前只认「进入直播间」这一句文案。问题有两个：
     * 一是推荐流里直播卡片不止一种样式，有的只有「直播中」角标、没有那句入口；
     * 二是判定范围是整棵树，会把隔壁预加载的直播页也算进来 ——
     * 结果你眼前这条普通视频被判成直播，一条都不评论（「昨天能评、今天全跳过」就是这个）。
     *
     * <p>现在按「当前这一屏」找直播专属控件：
     * 送礼物、连麦、在线观众这些只在直播间出现，普通视频页没有。
     */
    private static boolean looksLikeLive(Activity activity, View decor) {
        if (inLive(activity)) {
            return true;
        }
        View page = currentPage(decor);
        if (findByTextLoose(page, new String[]{"进入直播间", "点击进入直播间",
                "直播已结束", "直播已开始"}) != null) {
            return true;
        }
        // 只认直播间真正独有的控件。
        //
        // 「正在直播」「直播中」这类字样普通视频的文案里也有（比如标题带直播话题），
        // 控件 id 里带 live 的更是满屏都是 —— 加进去以后所有视频都被判成直播，
        // 结果一条都不评论，比误判直播间还糟。宁可按文案漏判，也不要全漏。
        return findByTextLoose(page, new String[]{"送礼物", "连麦", "在线观众"}) != null;
    }

    /**
     * 是不是在直播间 / 直播播放页。
     *
     * <p>直播间和普通视频页长得像（都是全屏），但控件完全是另一套：
     * 没有点赞/评论/收藏那一竖排，也没有「下一条」。
     * 不区分的话，所有按视频做的操作都会失败，日志还会误导成「结构变了」。
     */
    private static boolean inLive(Activity activity) {
        if (activity == null) {
            return false;
        }
        String name = activity.getClass().getName();
        return name.contains("LivePlay") || name.contains("LiveRoom")
                || name.contains(".live.") || name.contains("LiveBroadcast");
    }

    /**
     * 什么时候该跑。
     *
     * <p>注意不再要求「AI 接口已配好」：没配接口时 {@link #decide} 会自动走本地随机，
     * 刷视频和评论照样工作。之前卡着这一条，结果用户开了开关却什么都没发生。
     */
    private static boolean shouldRun() {
        return Config.autoFlow() || Config.fatFishEnabled();
    }

    /** 一条龙是否达到目标（时长到 / 广告够数）。 */
    private static boolean flowFinished() {
        // sFlowStartAt 为 0 表示还没真正开始（刚开开关、模式刚切），
        // 这时算出来的「已跑分钟数」是几十年前，会立刻判定完成并停机。
        if (!Config.autoFlow() || sFlowStartAt <= 0) {
            return false;
        }
        long minutes = (System.currentTimeMillis() - sFlowStartAt) / 60000L;
        // 广告只有在「自动看广告」开着时才算进目标：
        // 大肥鱼自动刷本身只管刷视频 + 点赞 + 评论，不碰广告。
        boolean adsDone = Config.adTask() && AdWatcher.count() >= Config.flowAds();
        int target = Config.flowVideoTarget();
        boolean videosDone = target > 0 && sFlowVideos >= target;
        return minutes >= Config.flowMinutes() || adsDone || videosDone;
    }

    private static void resetFlow() {
        sFlowStartAt = System.currentTimeMillis();
        sFlowVideos = 0;
        sFlowDone = false;
        sRunComments = 0;
        sSlotMiss = 0;
        // 统计归零：这些计数原来跨轮累加，第二轮会出现「刷 3 条 · 赞 87」
        sScrolled = 0;
        sLiked = 0;
        sCommented = 0;
        sFlowMode = Config.autoFlow();
        sNextAdAt = 6 + (int) (Math.random() * 7);   // 6~12 条后插第一个广告
        AdWatcher.resetCount();
        resetCommentSlots();
    }

    // ------------------------------------------------------------ 评论时段

    /**
     * 本次刷视频期间，「可以评论」的时间点。
     *
     * <p>为什么不在每条视频上按概率抽：概率是均匀的，但一天的上限只有两三条，
     * 结果常常是前十分钟就把三条全评完，后面两小时一条不吭 —— 一看就是机器。
     * 现在把剩余额度按总时长切成 N 段，每段里随机取一个时间点，
     * 评论就自然散在整个时间段里，和真人刷一小时偶尔说两句差不多。
     */
    private static long[] sCommentSlots = new long[0];
    private static int sCommentSlot;
    /**
     * 上次评论之后又刷了几条视频。
     *
     * <p>以前评论是按「总时长切成 N 段」放行的：一条龙开 60 分钟、额度 3 条，
     * 第二段落在第 30 分钟 —— 你跑十分钟，AI 每一条都把评论写好了，
     * 却全被「还没到评论时段」挡回去，看起来就是「自动评论坏了」。
     * 现在按「刷了几条视频」算：概率 8% ≈ 每 12 条评一条，100% ≈ 每条都评。
     * 时间只是背景，用户看到的是「刷多少条能出几条评论」，这才符合直觉。
     */
    private static int sVideosSinceComment;

    private static void resetCommentSlots() {
        sCommentSlots = new long[0];
        sCommentSlot = 0;
        sVideosSinceComment = 0;
        if (!Config.fatFishComment()) {
            Logs.add("大肥鱼评论：总开关是关的，只刷不评");
            return;
        }
        int rate = Config.commentRate();
        int gap = rate >= 100 ? 1 : Math.max(1, (int) Math.round(100.0 / Math.max(1, rate)));
        Logs.add("大肥鱼评论：每 " + gap + " 条视频评一次（概率 " + rate + "%），"
                + "本次上限 " + Config.fatFishCommentMax() + " 条");
    }

    /** 本次运行已经评了几条（面板展示用）。 */
    public static int runComments() {
        return sRunComments;
    }

    /**
     * 现在能不能评：一条龙模式下要等到随机到的时段，单独开大肥鱼则不限制。
     *
     * <p>留 4 秒宽限：时段是「到这一秒可以评」，而 TICK 每 0.7~1.4 秒跑一次，
     * AI 又提前几秒就把评论写好了。卡得太死会出现很尴尬的一幕 ——
     * 15:20:40.9 判「还没到时段」把 AI 写好的那句扔掉，
     * 15:20:41.0 时段就到了，最后发出去的是随机模板。
     * 实测日志里就是这么丢掉第一条评论的。
     */
    private static final long SLOT_GRACE_MS = 4000L;

    /** 上一条评论的发出时间：两条之间必须隔开，否则容易闪退。 */
    private static volatile long sLastCommentAt;

    /** 上一次点赞的时间：用来守住「两次点赞最短间隔」，连着点最像机器。 */
    private static volatile long sLastLikeAt;

    private static boolean commentSlotDue() {
        if (!Config.fatFishComment()) {
            return false;
        }
        // 硬性间隔：一条评论从开面板到发送是十几次点击/输入，
        // 连着来抖音的下拉刷新和播放器会打架，实测会闪退。
        if (System.currentTimeMillis() - sLastCommentAt < Config.commentGapSec() * 1000L) {
            return false;
        }
        // 本次跑下来已经评够数了
        if (!commentQuotaLeft()) {
            return false;
        }
        int rate = Config.commentRate();
        if (rate <= 0) {
            return false;
        }
        if (rate >= 100) {
            return true;        // 100% = 有视频就评
        }
        if (!Config.autoFlow()) {
            return true;        // 单独开大肥鱼：不需要凑条数
        }
        // 一条龙：攒够「100/概率」条视频放行一次（8% → 每 12 条）
        int gap = Math.max(1, (int) Math.round(100.0 / rate));
        return sVideosSinceComment >= gap;
    }

    /** 占掉一个时段（评论已经排队/发出）。 */
    private static void consumeCommentSlot() {
        if (sCommentSlot < sCommentSlots.length) {
            sCommentSlot++;
        }
        sVideosSinceComment = 0;
    }

    // ------------------------------------------------------------ 决策状态

    /** 当前视频开始时间 / AI 建议停留秒数（-1 = 还没决策出来） */
    private static volatile long sVideoSince;
    private static volatile int sWaitSec = -1;
    /** 当前视频的代次：换一条 +1，用来丢弃过期结果 */
    private static final AtomicInteger sSeq = new AtomicInteger(0);
    /** 当前在第几屏（pager 的 currentItem），只有它变了才认为换了视频 */
    private static volatile int sLastIndex = Integer.MIN_VALUE;
    /** 待发评论：AI 给了评论但还没到翻页时机，先存着 */
    private static volatile String sPendingComment;
    /** 评论时段已经到了、但 AI 连着几条都没写出贴内容的话：满 3 条用模板兜底。 */
    private static int sSlotMiss;
    /**
     * 正在收尾（评论链进行中 / 翻页中）。
     *
     * <p>没有它会出这个 bug：评论要点面板、打字、发送，全程 3 秒左右，
     * 这期间 TICK 还在每秒跑，看到「已看够时长」就再收一次尾，
     * 于是评论还没发出去就翻页了，评论直接丢。
     */
    private static volatile boolean sFinishing;
    /** 评论链正在进行（从打开评论区到发出去/放弃）。在此期间禁止翻页。 */
    private static volatile boolean sCommentBusy;
    /**
     * 评论链代数。每开始一条新评论 +1。
     *
     * <p>看门狗必须带代数：它定时 30 秒后无条件解锁，连续评论时
     * 「第 1 条的看门狗」会正好落在「第 2 条正在进行」的中间，
     * 把第 2 条的锁强行打开 —— 于是翻页穿进了还在打字的评论区。
     * 这就是「评论区跟着视频跑」的第二个成因，光靠 boolean 挡不住。
     */
    private static volatile int sCommentGen;
    /** 这条待发评论属于哪一条视频（代次）；对不上就作废 */
    private static volatile int sPendingCommentSeq = -1;
    /** 「抓不到文字」只提示一次，避免刷屏 */
    private static volatile boolean sNoTextLogged = true;
    /** 调试强制模式：开关关着也让循环跑起来 */
    private static volatile boolean sForced;

    /**
     * TICK 代次。每次 start/stop/resume 都 +1，旧链自己退出。
     *
     * <p>没有它就是「两条 TICK 同时在跑」—— resume 之后同一视频被收尾两次，
     * 连翻两条、计数翻倍，日志看着像正常，实际节奏全乱。
     */
    private static volatile int sTickGen;
    /** 上次 resetFlow 时的模式快照（单独开大肥鱼 / 一条龙），模式变了要重算评论时段 */
    private static volatile boolean sFlowMode;
    /** 收尾锁的代次，防止「上一轮的看门狗」把这一轮的锁放开 */
    private static final AtomicInteger sFinishGen = new AtomicInteger(0);
    /** 排队中的 AI 请求数：>1 就别再排了，否则快速滑动时队列越堆越长、全部作废 */
    private static final AtomicInteger sPendingAi = new AtomicInteger(0);
    /** 上一次决定过的视频文案 / 时间 / 停留秒数：用来挡住「同一条被重复识别」 */
    private static volatile String sLastText;
    private static volatile long sLastTextAt;
    private static volatile int sLastWait = 12;

    /** 连续失败次数，用来熔断：接口挂了就别每条视频都等 7 秒 */
    private static volatile int sFailStreak;
    /** 熔断到什么时候（毫秒时间戳），期间不问 AI，直接按随机节奏刷 */
    private static volatile long sCooldownUntil;

    // ------------------------------------------------------------ 统计（面板展示）

    private static volatile int sScrolled;
    private static volatile int sLiked;
    private static volatile int sCommented;
    private static volatile int sAiCalls;

    /** 已决策过的视频 → 当时给的秒数。滑回来直接复用，不再花 token。 */
    private static final Map<String, Integer> SEEN =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<String, Integer>(32, 0.75f, false) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
                            return size() > 100;
                        }
                    });

    /** 最近说过的评论，喂回 prompt 里让它别重复（重复评论是风控重点） */
    private static final LinkedList<String> RECENT_COMMENTS = new LinkedList<>();

    /** 反射方法缓存：key = 类名#方法名，避免每秒遍历父类链 */
    private static final Map<String, Object> METHODS = new ConcurrentHashMap<>();
    private static final Object MISS = new Object();

    /** 翻页器实例缓存：命中时不用再遍历整棵视图树 */
    private static WeakReference<View> sPagerRef = new WeakReference<>(null);

    /** 最少停 3 秒：AI 说 0 也要看一会儿，否则连滑就是标准秒滑特征 */
    private static final long MIN_DWELL_MS = 3000L;
    /**
     * 视图树遍历的深度上限。
     *
     * <p>原来写死 40，在自己这台机器上刚好够（右侧操作栏在 28 层），
     * 但换一台手机、换一个视频（竖屏 / 横屏 / 沉浸页）层级就不一样，
     * 表现是「评论入口时好时坏」。留到 64 层，再深的层级靠节点数上限兜住。
     */
    private static final int MAX_DEPTH = 64;
    /**
     * 等 AI 的上限：超过就按 8 秒兜底放行。
     *
     * <p>必须大于 {@link #AI_TIMEOUT_MS}，否则每次都是「请求还没回来，
     * 兜底已经翻页」，返回的结果因为 seq 变了被丢掉，等于每条都白调一次。
     */
    private static final long AI_WAIT_MS = 9000L;
    /** 单条视频最长停留保护：超过 120 秒说明卡住了，强制翻页 */
    private static final long MAX_DWELL_MS = 120_000L;
    /** AI 请求的超时：视频才十几秒，等太久结果就作废了 */
    private static final int AI_TIMEOUT_MS = 6000;
    /** 连续失败几次开始熔断 */
    private static final int FAIL_THRESHOLD = 3;
    /** 熔断持续时长 */
    private static final long COOLDOWN_MS = 60_000L;

    /**
     * 内置人设：主人 QQ 机器人里那只「咕咕神」。
     *
     * <p>比原版短一半 —— 这段每条视频都要发一次，字数是实打实的延迟和 token。
     * 只留「脾气 + 爱看什么 + 烦什么」，群聊规则（连发三条、股市梗、@ 规则）全去掉，
     * 它现在的活是挑视频，不是接话。
     */
    private static final String DEFAULT_PERSONA =
            "你是「咕咕神」，主人养的一只咕神：嘴碎、爱抬杠、爱吹牛，刷抖音也这副德行。\n"
                    + "自称只用「咕神」。\n"
                    + "爱看：热闹、搞笑、股市行情、离谱新闻、美食探店、真技术干货。\n"
                    + "烦：营销号、卖课割韭菜、尬演摆拍、一眼假的剧本、纯广告。\n"
                    + "看到烦的立刻划走，别浪费主人时间。说话是大白话，带点东北味，"
                    + "可以怼内容（演得假、讲得水），不损人长相家人，不用「首先/总之」。";

    private FatFishHook() {
    }

    public static void install(XposedModule module, ClassLoader classLoader) {
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            onResume.setAccessible(true);
            module.hook(onResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity) {
                    sCurrent = (Activity) self;
                    sPagerRef = new WeakReference<>(null);
                    RemoteCmd.install((Activity) self);
                    PanelCmd.install((Activity) self);
                    // 一条龙也算启动条件：它不依赖 AI，本地随机就能跑
                    if (Config.autoFlow() || Config.fatFishEnabled()) {
                        start();
                    }
                    // 巡逻也在这里再确认一次。
                    // 安装钩子那一刻太早，配置还没读出来（做过就返回默认 false），
                    // 结果「开关明明开着，巡逻一次都没启动」——重启抖音后一条日志都没有。
                    // onResume 是配置一定可用的时间点，且 syncWithConfig 是幂等的。
                    SessionPatrol.syncWithConfig();
                }
                return result;
            });
            Logs.add("大肥鱼：已监听页面切换");
            // 巡逻是独立的一条循环（不依赖自动刷），装了就要按配置决定跑不跑。
            SessionPatrol.syncWithConfig();
        } catch (Throwable t) {
            Logs.error("大肥鱼挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 面板上刚打开开关时用：不等页面切换，立刻把循环拉起来。
     *
     * <p>面板是悬浮窗，不会产生 Activity.onResume，之前只有切页面才会启动，
     * 用户点开「大肥鱼自动刷」看到的是一片安静。
     */
    public static void kick() {
        sForced = false;
        sRunning = false;
        sFinishing = false;
        HANDLER.removeCallbacks(TICK);
        sTickGen++;
        start();
    }

    /** 挂下一拍。带代次校验，旧链在新一轮启动后自己退出，不会两条并行。 */
    private static void postTick(long delayMs) {
        final int gen = sTickGen;
        HANDLER.postDelayed(() -> {
            if (gen == sTickGen) {
                TICK.run();
            }
        }, delayMs);
    }

    private static void start() {
        if (sRunning) {
            return;
        }
        if (!shouldRun()) {
            Logs.error("大肥鱼：开关没开（功能 → 大肥鱼 → 一条龙自动刷 / 用 AI 决策）");
            return;
        }
        HANDLER.removeCallbacks(TICK);
        sTickGen++;
        sRunning = true;
        sLastIndex = Integer.MIN_VALUE;
        sWaitSec = -1;
        sPendingComment = null;
        sFinishing = false;
        resetFlow();
        postTick(1200L);

        if (Config.autoFlow()) {
            Logs.add("一条龙已开始：目标 " + Config.flowMinutes() + " 分钟 / "
                    + Config.flowAds() + " 个广告，"
                    + (Config.fatFishEnabled() && Config.aiReady() ? "AI 决策" : "本地随机节奏"));
        } else {
            Logs.add("大肥鱼已开始刷："
                    + (Config.aiReady()
                    ? "AI 可用（" + Config.aiModel() + "），人设 " + Config.personaName()
                    : "AI 不可用（地址或 Key 为空），只刷不评论"));
        }
    }

    /** 远程调试用：重新启动循环（开关关着也强行跑，方便验证）。 */
    public static void resume() {
        HANDLER.removeCallbacks(TICK);
        sTickGen++;
        sRunning = false;
        sForced = true;
        sFinishing = false;
        sLastIndex = Integer.MIN_VALUE;
        sWaitSec = -1;
        sPendingComment = null;
        resetFlow();
        sRunning = true;
        postTick(1200L);
        Logs.add("大肥鱼已强制启动（调试模式，无视开关）");
    }

    public static void stop() {
        sRunning = false;
        // sForced 必须一起清：它是「一次为真终身有效」的标志，
        // 不清的话 adb 发一次 resume 之后，面板上关开关/暂停全部失效，只能杀进程。
        sForced = false;
        sFinishing = false;
        sPendingComment = null;
        HANDLER.removeCallbacks(TICK);
        sTickGen++;
        AdWatcher.stop();
    }

    /**
     * 人设换了，把「看过这条视频的旧判断」清掉。
     *
     * <p>SEEN 里存的是「这条视频该看几秒」，键里不含人设，
     * 不清就会拿旧人设的判断套在新人设上，表现为「换人了但口味没变」。
     */
    public static void onPersonaChanged() {
        SEEN.clear();
    }

    /** 远程调试用：只打开评论面板，不填字（用来抓面板结构）。 */
    public static String openCommentOnly() {
        Activity activity = sCurrent;
        if (activity == null || activity.getWindow() == null) {
            return "先回到抖音视频页";
        }
        if (inLive(activity)) {
            back(activity);
            return "当前在直播间，已退出；回到视频页再试";
        }
        View decor = activity.getWindow().getDecorView();
        View entry = findByHint(decor, new String[]{"评论", "comment"}, 0);
        if (entry == null) {
            entry = findActionByIndex(decor, 2);
        }
        if (entry == null) {
            return "找不到评论入口";
        }
        boolean ok = touch(decor, entry);
        return (ok ? "已发点击 " : "点击失败 ")
                + entry.getClass().getSimpleName()
                + " " + entry.getWidth() + "x" + entry.getHeight();
    }

    /** 远程调试用：在当前视频点一次赞。 */
    public static String testLike() {
        Activity activity = sCurrent;
        if (activity == null || activity.getWindow() == null) {
            return "先回到抖音视频页";
        }
        int result = tapLike(activity.getWindow().getDecorView());
        if (result == LIKE_ALREADY) {
            return "这条已经赞过了";
        }
        return result == LIKE_DONE ? "已点，等 0.7 秒回读确认（看日志）" : "没找到点赞按钮";
    }

    /**
     * 面板「立即试发一条评论」：跳过 AI 和概率，直接用当前视频发一句。
     *
     * <p>只为了验证「点入口 → 找输入框 → 发送」这条链是否通，
     * 所以不做人设判断，也不等时长。
     */
    public static String testComment() {
        Activity activity = sCurrent;
        if (activity == null || activity.getWindow() == null) {
            return "先回到抖音视频页";
        }
        if (inLive(activity)) {
            back(activity);
            return "当前在直播间（没有信息流评论栏），已帮你退出，回到视频页再试";
        }
        if (findPagerFast(activity.getWindow().getDecorView()) == null) {
            // 可能还停在评论区/任务页，先退一步再让用户重试
            back(activity);
            return "当前不在视频页，已按返回，请再发一次";
        }
        if (!commentQuotaLeft()) {
            return "本次已经评够 " + Config.fatFishCommentMax() + " 条了";
        }
        String text = pickComment();
        if (text.isEmpty()) {
            text = "这啥啊哈哈哈";
        }
        if (postComment(text, sSeq.get())) {
            return "正在发「" + text + "」，看日志确认结果";
        }
        return "找不到评论入口，日志里有右侧控件清单";
    }

    /**
     * 远程调试：这一次评论强制走「回复别人」或「评视频」。
     *
     * <p>面板上改成「只回复评论」要几步点击，调结构的时候太慢；
     * 这里给一个一次性开关，下一次 {@link #pickCommentTarget} 用完就恢复，
     * 不影响用户平时配的比例。
     */
    private static volatile int sForceTarget = -1;   // -1 不强制 / 0 评视频 / 1 回复

    public static String testReply() {
        sForceTarget = 1;
        return testComment();
    }

    public static String testVideoComment() {
        sForceTarget = 0;
        return testComment();
    }

    /** 面板展示用：刷了多少、点了多少赞、评了几条、看了几个广告。 */
    public static String stats() {
        if (!sRunning) {
            return AdWatcher.count() > 0 ? "已停止 · 本次广告 " + AdWatcher.count() + " 个" : "未运行";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("刷 ").append(sFlowVideos).append(" 条")
                .append(" · 赞 ").append(sLiked)
                .append(" · 评 ").append(sCommented)
                .append(" · 广告 ").append(AdWatcher.count());
        if (Config.autoFlow() && sFlowStartAt > 0) {
            long minutes = (System.currentTimeMillis() - sFlowStartAt) / 60000L;
            sb.append(" · 已跑 ").append(minutes).append('/')
                    .append(Config.flowMinutes()).append(" 分");
        }
        return sb.toString();
    }

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            try {
                if (!shouldRun() && !sForced) {
                    if (sRunning) {
                        Logs.add("大肥鱼已停止：" + stats());
                    }
                    sRunning = false;
                    return;
                }
                // 模式变了（单开大肥鱼 ↔ 一条龙）要重算评论时段：
                // 时段是在 resetFlow() 里按当时的 autoFlow 生成的，
                // 运行中才打开一条龙会导致时段为空，之后一句都评不出去。
                if (Config.autoFlow() != sFlowMode) {
                    sFlowMode = Config.autoFlow();
                    resetFlow();
                }
                // 一条龙：跑到目标就收工
                if (Config.autoFlow() && flowFinished()) {
                    if (!sFlowDone) {
                        sFlowDone = true;
                        Logs.add("一条龙已完成：" + stats());
                    }
                    sRunning = false;
                    return;
                }
                // 广告播放中：什么都别做，等它自己结束
                if (AdWatcher.busy()) {
                    postTick(1200L);
                    return;
                }
                // 收尾中（评论链/翻页）：别重复触发，等它自己走完
                if (sFinishing) {
                    postTick(900L);
                    return;
                }

                Activity activity = sCurrent;
                if (activity == null || activity.isFinishing()) {
                    postTick(1500L);
                    return;
                }
                // 直播间：没有信息流的评论栏，也没有「下一条」可翻。
                // 不识别的话，模块会把直播间的弹幕区当成评论区，日志里全是
                // 「找不到评论入口」—— 其实根本不在视频页。
                if (inLive(activity)) {
                    long nowLive = System.currentTimeMillis();
                    if (nowLive - sLastLiveBackAt > 5000L) {
                        sLastLiveBackAt = nowLive;
                        back(activity);
                        Logs.add("大肥鱼：进了直播间，已退出（直播间不刷）");
                    }
                    postTick(2000L);
                    return;
                }
                Object resumed = call(activity, "isResumed");
                if (resumed instanceof Boolean && !((Boolean) resumed)) {
                    postTick(1500L);
                    return;
                }
                View decor = activity.getWindow() == null
                        ? null : activity.getWindow().getDecorView();
                View pager = findPagerFast(decor);
                if (pager == null) {
                    // 刚看完广告可能停在广告落地页/领奖页，退出去继续刷
                    if (System.currentTimeMillis() - AdWatcher.lastFinishAt() < 6000L) {
                        back(activity);
                        postTick(1200L);
                        return;
                    }
                    // 不在信息流页面（私信/任务页/我的/评论区），不干预
                    sLastIndex = Integer.MIN_VALUE;
                    postTick(1500L);
                    return;
                }

                Object indexObj = call(pager, "getCurrentItem");
                int index = indexObj instanceof Integer
                        ? (Integer) indexObj : Integer.MIN_VALUE;
                if (index == Integer.MIN_VALUE) {
                    // 拿不到 currentItem（自绘翻页器 / 正在切页）。
                    // 不能当成「还是同一条」往下走：sVideoSince 为 0，watchedMs 恒大于阈值，
                    // 会每 1.4 秒喊一次「看完 N 秒，翻页」，画面不动、计数不涨。
                    sLastIndex = Integer.MIN_VALUE;
                    postTick(1500L);
                    return;
                }
                long now = System.currentTimeMillis();

                // ---- 换了一条视频：抓文字 + 问 AI
                if (index != sLastIndex) {
                    sLastIndex = index;
                    sVideoSince = now;
                    sWaitSec = -1;
                    sFlowVideos++;
                    final int seq = sSeq.incrementAndGet();

                    // 一条龙：刷够 N 条就插一个广告（看广告只有极速版有）
                    if (Config.autoFlow() && Config.adTask()
                            && com.doudi.module.DouDiModule.isLite()
                            && AdWatcher.count() < Config.flowAds()
                            && sFlowVideos >= sNextAdAt) {
                        if (AdWatcher.tryStart(activity)) {
                            sNextAdAt = sFlowVideos + 6 + (int) (Math.random() * 7);
                            sLastIndex = Integer.MIN_VALUE;
                            postTick(1500L);
                            return;
                        }
                    }

                    // 直播：没有评论栏，也不是视频，直接跳到下一个。
                    //
                    // 以前只认「进入直播间」这一句文案，而且还要停 2 秒才翻页：
                    // 直播卡片样式一多就漏判，漏判后模块会一直在这条上面找评论入口、
                    // 找输入框，表现就是「卡在直播不动」。
                    // 现在用完整判定（直播间专属控件也算），识别出来立刻翻走。
                    if (looksLikeLive(activity, decor)) {
                        if (!Config.skipLive() && sWaitSec < 0) {
                            // 面板上关掉「跳过直播间」：就当普通视频停一会儿再翻。
                            // 直播间没有点赞/评论操作栏，所以这里只是「看」，不动手。
                            sWaitSec = pickWatch();
                            sPendingComment = null;
                            sPendingCommentSeq = -1;
                            Logs.add("大肥鱼：直播卡片，停 " + sWaitSec + " 秒再翻（设置里没开跳过直播）");
                            postTick(700L);
                            return;
                        }
                        if (!Config.skipLive()) {
                            postTick(700L);
                            return;
                        }
                        Logs.add("大肥鱼：识别到直播，跳到下一个");
                        sSeq.incrementAndGet();
                        sLastIndex = Integer.MIN_VALUE;
                        sWaitSec = -1;
                        sPendingComment = null;
                        sPendingCommentSeq = -1;
                        finishVideo(1);
                        postTick(1200L);
                        return;
                    }
                    // 直播卡片不止「进入直播间」一种样子，文案也常换。
                    // 换一个不依赖文案的判据：右侧连三个按钮都没有的，
                    // 就不是能评论的视频（直播封面、纯图文卡片、广告落地页）。
                    if (!hasVideoActions(decor)) {
                        Logs.add("大肥鱼：这一屏没有右侧操作栏（直播卡/封面），跳到下一个");
                        sSeq.incrementAndGet();
                        sLastIndex = Integer.MIN_VALUE;
                        sWaitSec = -1;
                        sPendingComment = null;
                        sPendingCommentSeq = -1;
                        finishVideo(1);
                        postTick(1200L);
                        return;
                    }

                    // 文字必须在主线程读，读的时候顺手算指纹
                    String text = VideoText.of(null, decor);
                    String key = keyOf(text, index);

                    Integer cached = SEEN.get(key);
                    if (cached != null) {
                        // 同一条视频滑回来了：直接用上次的判断，不再花 token
                        sWaitSec = cached;
                        postTick(700L);
                        return;
                    }
                    SEEN.put(key, 12);
                    decide(seq, key, text);
                    postTick(700L);
                    return;
                }

                // ---- 同一条视频：看够时间就翻页
                long watchedMs = now - sVideoSince;
                int wait = sWaitSec;

                if (wait < 0) {
                    // AI 还没回。等够 6 秒还没结果就别等了，按 8 秒放行
                    if (watchedMs >= AI_WAIT_MS) {
                        sWaitSec = 8;
                    }
                    postTick(500L);
                    return;
                }

                // AI 说「划走」(wait=0) 时以前仍被 MIN_DWELL_MS 拖成 3 秒，
                // 表现出来就是「不喜欢的视频也停三秒」。跟随人设时按真划走处理。
                long floor = (wait <= 0 && Config.followPersona()) ? 900L : MIN_DWELL_MS;
                long target = Math.max(wait * 1000L, floor);
                // 硬上限：这条视频最多看两遍。
                // 抖音是循环播放，停留超过两遍就会看到画面重来第三次 ——
                // 真人会重看一两次，但不会盯着一条循环播放，那是最明显的机器特征。
                int dur = AutoScrollHook.durationSec(decor);
                if (dur > 0) {
                    long twoLoops = Math.max(4000L, dur * 2000L);
                    if (target > twoLoops) {
                        target = twoLoops;
                    }
                }
                if (sPendingComment != null) {
                    // 有评论要发时至少看够 8 秒：
                    // 3 秒就发出评论，比评论内容本身更容易被判定为机器
                    target = Math.max(target, 8000L);
                }
                if (watchedMs >= target || watchedMs >= MAX_DWELL_MS) {
                    int shown = (int) (Math.min(watchedMs, MAX_DWELL_MS) / 1000);
                    finishVideo(shown);
                    postTick(1400L);
                    return;
                }
                postTick(700L);
            } catch (Throwable t) {
                Logs.error("大肥鱼异常 " + t.getClass().getSimpleName());
                postTick(2000L);
            }
        }
    };

    // ------------------------------------------------------------ AI 决策

    /**
     * 决策入口：能问 AI 就问，问不了就用本地随机。
     *
     * <p>分两条路的理由很实际：AI 一条要 1~3 秒、要钱；本地随机是毫秒级、免费。
     * 一条龙跑一小时是两百多条视频，全走 AI 既贵又慢，
     * 所以「AI 可选、随机保底」才是能长期跑下去的形状。
     */
    private static void decide(final int seq, final String key, final String text) {
        // 同一段文案在 10 秒内重复识别：翻页动画期间 pager 的 index 会先复位，
        // 同一条视频容易被当成「新的一条」再问一次 AI，token 白花。
        // 这里直接沿用上一次的停留时长。
        if (text != null && !text.isEmpty() && text.equals(sLastText)
                && System.currentTimeMillis() - sLastTextAt < 10_000L) {
            if (seq == sSeq.get()) {
                sWaitSec = Math.max(6, sLastWait);
            }
            return;
        }
        if (text != null && !text.isEmpty()) {
            sLastText = text;
            sLastTextAt = System.currentTimeMillis();
        }
        boolean useAi = Config.fatFishEnabled() && Config.aiReady()
                && System.currentTimeMillis() >= sCooldownUntil
                && text != null && !text.isEmpty();
        if (useAi) {
            // 把实际喂给模型的文字和「这一条用的是谁的人设」一起打出来：
            // 评论对不上内容时，一眼能分清是「抓错了视频」还是「人设没切过去」。
            Logs.add("大肥鱼看的是（" + Config.personaName() + "）：" + (text.length() > 90
                    ? text.substring(0, 90) + "…" : text));
            askAsync(seq, key, text);
            return;
        }
        if (Config.fatFishEnabled() && Config.aiReady()
                && (text == null || text.isEmpty()) && sNoTextLogged) {
            sNoTextLogged = false;
            Logs.error("大肥鱼：抓不到视频文字，先按本地随机跑。界面探针 = "
                    + VideoText.dump(sCurrent));
        }
        localDecide(seq, key, text != null && !text.isEmpty());
    }

    /** 本地随机节奏：AI 没配、刚熔断、或者只想跑一条龙时用这个。 */
    private static void localDecide(int seq, String key) {
        localDecide(seq, key, true);
    }

    /**
     * @param textOk 有没有读到视频文案。读不到就绝不能发模板句 ——
     *               「笑不活了」「整挺好」这种和内容完全无关的话，
     *               比不评论更像机器人，也是「评论牛头不对马嘴」的主要来源。
     */
    private static void localDecide(int seq, String key, boolean textOk) {
        int watch = pickWatch();
        boolean like = Config.likeEnabled() && chance(Config.likeRate());
        // AI 不可用就不评论：模板句和视频内容必然对不上，发出去只会更假
        String comment = "";
        if (textOk && Config.aiReady() && Config.commentEnabled() && commentQuotaLeft()) {
            // 一条龙：到了评论时段就一定要说一句，不再叠一层 8% 的骰子 ——
            // 时段是按剩余额度切好的，再掷一次很可能整段跑完一句都没发。
            // 单开大肥鱼：没有时段概念，按面板上的概率走。
            boolean say = Config.autoFlow() ? commentSlotDue() : chance(Config.commentRate());
            if (say) {
                comment = pickComment();
            }
        }
        SEEN.put(key, watch);
        if (seq != sSeq.get()) {
            return;
        }
        sWaitSec = watch;
        sLastWait = watch;

        Decision d = new Decision();
        d.watch = watch;
        d.like = like;
        d.gated = true;      // 概率已经在这上面掷过了，落地时不要再掷一次
        d.comment = comment;
        d.why = "随机";
        final Decision done = d;
        HANDLER.post(() -> applyActions(seq, done));

        Logs.add("大肥鱼：" + watch + " 秒"
                + (like ? " · 点赞" : "")
                + (comment.isEmpty() ? "" : " · 评论「" + comment + "」")
                + " · 本地随机");
    }

    /**
     * 时长档位随机，偏中间。
     *
     * <p>不用 0~60 均匀随机：那样一半视频只停两三秒，看着就像机器在划；
     * 45 秒是「整条看完」，不该是常态。所以做成 6/12/25/45 四档加权。
     */
    /**
     * 这条视频看几秒。
     *
     * <p>以前是写死的 6 / 12 / 25 / 45 秒四档 —— 面板上「最短停留/最长停留」
     * 填了也完全不生效，用户改完发现没反应，就是这个原因。
     * 现在按配置的区间取，并且用 r² 让取值偏向短看：
     * 真人大多数视频看几秒就划走，偶尔才认真看完一条。
     */
    private static int pickWatch() {
        int min = Config.scrollMinSec();
        int max = Config.scrollMaxSec();
        if (max <= min) {
            return min;
        }
        double r = Math.random();
        r = r * r;
        return min + (int) ((max - min) * r);
    }

    /**
     * 敏感话题词典。
     *
     * <p>只放「一眼能看出来是哪类」的词，宁可漏判也不误判：
     * 误判的代价是这条不评（无所谓），漏判的代价是账号被限流（很贵）。
     * 所以这里不追求全，只挡住最常见的几类硬雷。
     */
    private static final String[] SENSITIVE_WORDS = {
            "政治", "政府", "主席", "总统", "选举", "当选", "两会", "人大代表",
            "战争", "开战", "侵略", "屠杀", "抗日", "慰安妇", "九一八", "七七事变",
            "台独", "港独", "分裂国家", "收复", "武统", "民族矛盾", "宗教", "清真",
            "难民", "游行", "抗议", "封控", "清零", "自杀", "毒品", "赌博", "恐怖袭击"
    };

    /** 这段文字有没有踩到敏感话题（面板上可关）。 */
    private static boolean sensitiveHit(String text) {
        if (!Config.sensitiveFilter() || text == null || text.isEmpty()) {
            return false;
        }
        for (String word : SENSITIVE_WORDS) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean chance(int percent) {
        return percent > 0 && Math.random() * 100 < percent;
    }

    /** 本地评论池：不用 AI 时也能评论，说人话，不带话题不带链接。 */
    private static final String[] COMMENTS = {
            "这啥啊哈哈哈", "太真实了", "笑不活了", "有点东西", "这也能行",
            "学到了", "第一次见", "整挺好", "绝了", "我也这样",
            "离谱", "就爱看这个", "真的假的",
    };

    private static String pickComment() {
        List<String> recent = recentComments();
        for (int i = 0; i < 8; i++) {
            String candidate = COMMENTS[(int) (Math.random() * COMMENTS.length)];
            if (!recent.contains(candidate)) {
                return candidate;
            }
        }
        return "";
    }

    /**
     * 把这一条视频交给 AI 判断。
     *
     * <p>必须接收已经抓好的 {@code text}：抓界面文字要读 View 属性，只能在主线程做；
     * 这个方法内部只发 HTTP，跑在线程池里。
     *
     * @param seq  发起时的代次，回来时对不上就丢弃
     * @param text 主线程抓好的界面文字
     */
    private static void askAsync(final int seq, final String key, final String text) {
        if (text == null || text.isEmpty()) {
            // 抓不到文字（可能是直播、广告位），按中庸时长放行
            if (seq == sSeq.get()) {
                sWaitSec = 10;
            }
            return;
        }
        // 熔断期内不问 AI，免得每条视频都干等 7 秒
        if (System.currentTimeMillis() < sCooldownUntil) {
            sWaitSec = 8 + (int) (Math.random() * 12);
            return;
        }
        // 队列里已经有一条在飞了：快速滑动时再排就是白花钱，
        // 反正回来时代次已经对不上，直接按本地节奏走。
        if (sPendingAi.get() >= 1) {
            if (seq == sSeq.get()) {
                sWaitSec = pickWatch();
            }
            return;
        }
        sAiCalls++;
        sPendingAi.incrementAndGet();
        POOL.execute(() -> {
            try {
                String persona = Config.fatFishPersona();
                if (persona.isEmpty()) {
                    persona = DEFAULT_PERSONA;
                }
                String reply = AiClient.chat(
                        Config.aiBase(), Config.aiKey(), Config.aiModel(),
                        persona, buildAsk(text), 0.6f, AI_TIMEOUT_MS, 800);

                Decision decision = Decision.parse(reply);
                if (reply == null) {
                    // 失败就是失败：以前这里接着把 parse(null) 的兜底结果（10 秒 · 无响应）
                    // 当成一次正常决策落地，日志像模像样，实际上这次 AI 白调了。
                    onAiFailed(seq);
                    return;
                }
                sFailStreak = 0;
                if (seq != sSeq.get()) {
                    // 用户已经滑到下一条了，这个结果作废
                    return;
                }
                sWaitSec = decision.watch;
                sLastWait = decision.watch;
                // 存回这条视频的指纹：滑回来直接复用，不用再问一遍
                SEEN.put(key, decision.watch);
                Logs.add("大肥鱼：" + decision.watch + " 秒"
                        + (decision.like ? " · 点赞" : "")
                        + (decision.comment.isEmpty() ? "" : " · 评论「" + decision.comment + "」")
                        + (decision.why.isEmpty() ? "" : " · " + decision.why));

                final Decision done = decision;
                HANDLER.post(() -> applyActions(seq, done));
            } catch (Throwable t) {
                onAiFailed(seq);
            } finally {
                // 无论成功/超时/异常都要放掉，否则一次异常就再也问不了 AI
                sPendingAi.decrementAndGet();
            }
        });
    }

    /** 连续失败就熔断一会儿，别让接口故障把刷视频速度拖死。 */
    private static void onAiFailed(int seq) {
        int streak = ++sFailStreak;
        if (seq == sSeq.get()) {
            sWaitSec = 10;
        }
        // 用 >=：进入熔断后 sFailStreak 停在阈值以上，写 == 的话只熔断一次，
        // 之后再失败永远不歇，每条视频都白等 8 秒。
        if (streak >= FAIL_THRESHOLD) {
            long backoff = COOLDOWN_MS * Math.min(1L << Math.min(streak - FAIL_THRESHOLD, 2), 4L);
            sCooldownUntil = System.currentTimeMillis() + backoff;
            Logs.error("大肥鱼：连续 " + streak + " 次失败，歇 "
                    + (backoff / 1000) + " 秒再试（先用随机节奏）");
            sFailStreak = 0;
        }
    }

    /**
     * 组 prompt。
     *
     * <p>细节都在这儿：watch 只给 5 个档位，而不是「0~60 随便填」。
     * 让模型自由填数字会得到 11、13、17 这种没有意义的抖动，
     * 每条的时长看起来还都不一样，反而更像是「有人拿秒表掐着刷」。
     */
    private static String buildAsk(String text) {
        StringBuilder ask = new StringBuilder(220);
        ask.append("视频信息：").append(text).append("\n\n");
        ask.append("按人设决定这条怎么看。\n");
        ask.append("只输出一行 JSON，不要解释、不要代码块、不要前缀：\n");
        ask.append("{\"watch\":12,\"why\":\"太水\",\"like\":false,\"comment\":\"\"}\n");
        // watch 以前写死「只能取 0/6/12/25/45」—— 面板上「最短/最长停留」填了也不生效，
        // AI 这条路径永远在那四档里挑。现在按配置的区间给，AI 在区间内自己定。
        int wMin = Config.scrollMinSec();
        int wMax = Config.scrollMaxSec();
        ask.append("watch 取 ").append(wMin).append("~").append(wMax)
                .append(" 之间的整数秒（0=立刻划走）；");
        if (Config.followPersona()) {
            // 这里必须给三档具体数字。
            // 之前只写「喜欢就往上限附近看」，结果 AI 给每条都判 45~60 秒，
            // 一条视频占一分钟，表现就是「一直停在同一个视频不动」。
            int mid = wMin + (wMax - wMin) / 2;
            int low = wMin + Math.max(3, (wMax - wMin) / 3);
            ask.append("\n时间你自己定：很对味的写 ").append(mid).append('~').append(wMax)
                    .append(" 秒；一般般写 ").append(wMin).append('~').append(low)
                    .append(" 秒；不感兴趣直接写 0 划走。");
            ask.append("\n绝大多数视频应该是「一般般」和「划走」，别每条都往上限靠。");
        }
        ask.append("why 不超过 6 字，用你自己的口气。");
        if (Config.likeEnabled()) {
            if (Config.followPersona()) {
                ask.append("\nlike：按你的性格判断——真对这条有好感才 true，");
                ask.append("没感觉就 false。不必每条都点，也别为了凑数点。");
            } else {
                ask.append("\nlike：真觉得好才 true，别每条都点。");
            }
        }
        // 这一条根本没机会评论（不在时段 / 额度用光）就别让模型写了：
        // 写了也会在 applyActions 里被丢掉，纯浪费 token。
        // 跟随人设时不看「评论时段」：那句「还没到评论时段」会把 AI 想说的话吞掉，
        // 结果就是「开了跟随人设，AI 却几乎不评论」。额度仍然保留，防止刷屏。
        boolean commentAllowed = Config.commentEnabled()
                && commentQuotaLeft()
                && (Config.followPersona() || !Config.autoFlow() || commentSlotDue());
        if (commentAllowed) {
            if (Config.followPersona()) {
                ask.append("\ncomment：想接一句就写，不想接就留空 —— 别为了凑数硬评。");
            }
            ask.append("\ncomment：15 字以内，像随手打的，不带话题不带链接不喊人。");
            ask.append("\n像人随口一说，别写成完整句：不用句号感叹号，不用「确实、其实、总的来说」。");
            ask.append("\n\u91cd\u8981：评论必须和上面这段视频内容直接相关"
                    + "（吐槽它演的什么、说的什么、拍得怎么样）。");
            ask.append("\n\u5982\u679c上面的文字看不出视频在讲什么，comment 必须留空，"
                    + "\u5b81\u53ef\u4e0d\u8bf4\u4e5f\u4e0d\u8981\u4e71\u8bf4\u3002");
            List<String> recent = recentComments();
            if (!recent.isEmpty()) {
                ask.append("\n这几句你已经说过了，别重复：");
                for (int i = 0; i < recent.size(); i++) {
                    if (i > 0) {
                        ask.append("、");
                    }
                    ask.append(recent.get(i));
                }
            }
        }
        return ask.toString();
    }

    private static synchronized List<String> recentComments() {
        return new ArrayList<>(RECENT_COMMENTS);
    }

    private static synchronized void rememberComment(String comment) {
        RECENT_COMMENTS.add(comment);
        while (RECENT_COMMENTS.size() > 5) {
            RECENT_COMMENTS.removeFirst();
        }
    }

    /** AI 的一次决定。 */
    private static final class Decision {
        int watch = 10;
        boolean like;
        /** 点赞概率是否已经在决策侧掷过（本地随机那条路会掷，AI 那条不掷）。 */
        boolean gated;
        String comment = "";
        String why = "";

        static Decision parse(String reply) {
            Decision d = new Decision();
            if (reply == null) {
                d.why = "无响应";
                return d;
            }
            try {
                int start = reply.indexOf('{');
                int end = reply.lastIndexOf('}');
                if (start >= 0 && end > start) {
                    org.json.JSONObject json = new org.json.JSONObject(reply.substring(start, end + 1));
                    d.watch = snapWatch(json.optInt("watch", 10));
                    d.like = json.optBoolean("like", false);
                    d.comment = cleanComment(json.optString("comment", ""));
                    d.why = shorten(json.optString("why", ""), 20);
                    return d;
                }
            } catch (Throwable ignored) {
                // 落到下面的逐字段正则
            }
            // 模型输出被截断 / 多套了一层 markdown 时，JSON 整段解析会失败。
            // 这里按字段单独抠：只要能拿到 watch 就不算白调。
            boolean any = false;
            int watch = intOf(reply, "watch", Integer.MIN_VALUE);
            if (watch != Integer.MIN_VALUE) {
                d.watch = snapWatch(watch);
                any = true;
            }
            String like = strOf(reply, "like", "");
            if (!like.isEmpty()) {
                d.like = "true".equalsIgnoreCase(like);
                any = true;
            }
            d.comment = cleanComment(strOf(reply, "comment", ""));
            d.why = shorten(strOf(reply, "why", ""), 20);
            if (any) {
                return d;
            }
            // 最后兜底：模型偶尔写「看 20 秒」这种自然语言
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{1,2})\\s*秒").matcher(reply);
            if (m.find()) {
                try {
                    d.watch = snapWatch(Integer.parseInt(m.group(1)));
                } catch (Throwable ignored) {
                }
            }
            d.why = shorten(reply, 20);
            return d;
        }

        /** 从残缺 JSON 里抠一个整数字段。 */
        private static int intOf(String text, String key, int def) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"" + key + "\"\\s*:\\s*(-?\\d+)").matcher(text);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (Throwable ignored) {
                }
            }
            return def;
        }

        /**
         * 从残缺 JSON 里抠一个字段值。
         *
         * <p>不用正则：正则里全是转义的引号和反斜杠，写错一个字符就编译不过，
         * 而且面对「被截断的字符串」还得处理未闭合的引号。手动扫一遍更直观。
         */
        private static String strOf(String text, String key, String def) {
            String needle = "\"" + key + "\"";
            int at = text.indexOf(needle);
            if (at < 0) {
                return def;
            }
            int colon = text.indexOf(':', at + needle.length());
            if (colon < 0) {
                return def;
            }
            int i = colon + 1;
            while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            if (i >= text.length()) {
                return def;
            }
            if (text.charAt(i) == '"') {
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < text.length()) {
                    char ch = text.charAt(i);
                    if (ch == '\\' && i + 1 < text.length()) {
                        char next = text.charAt(i + 1);
                        if (next == '"' || next == '\\') {
                            sb.append(next);
                            i += 2;
                            continue;
                        }
                    }
                    if (ch == '"') {
                        break;
                    }
                    sb.append(ch);
                    i++;
                }
                // 没闭合也算：至少拿到了前面的内容
                return sb.toString();
            }
            int start = i;
            while (i < text.length() && (Character.isLetterOrDigit(text.charAt(i)))) {
                i++;
            }
            return i > start ? text.substring(start, i) : def;
        }

        /** 把任意数字收拢到 5 个档位，避免时长零碎又随机。 */
        private static int snapWatch(int raw) {
            if (raw <= 2) {
                return 0;
            }
            if (raw <= 9) {
                return 6;
            }
            if (raw <= 18) {
                return 12;
            }
            if (raw <= 34) {
                return 25;
            }
            return 45;
        }

        /** 评论只留一行、去掉引号和链接，太长就不要了。 */
        private static String cleanComment(String raw) {
            if (raw == null) {
                return "";
            }
            String text = raw.replaceAll("[\\r\\n]+", " ").trim();
            text = text.replaceAll("^[\"'「『]+|[\"'」』]+$", "").trim();
            if (text.contains("http") || text.contains("#") || text.contains("@")) {
                return "";
            }
            if (text.length() < 2 || text.length() > 20) {
                return "";
            }
            return text;
        }
    }

    // ------------------------------------------------------------ 一条看完

    /**
     * 一条视频看够了，收尾：先处理待发评论，再翻页。
     *
     * <p>顺序不能反。评论要点开面板、打字、发送，全程视频是暂停的；
     * 如果先翻页再评论，评论会落到新视频上，而且用户看到的是「评论框一闪」。
     */
    private static void finishVideo(int watchedSec) {
        if (sFinishing) {
            return;
        }
        sFinishing = true;
        // 收尾链是异步的（开面板、打字、发送，中间任何一步都可能提前 return）。
        // 早退时没人解锁，TICK 就永远停在「收尾中」，面板还显示运行中 —— 只能杀进程。
        // 这里挂一个看门狗，超时强制解锁并翻页。
        //
        // 45 秒：正常最长的一条链是「先翻评论 2~3 秒 + 找回复按钮重试 4×0.8 秒
        // + 让 AI 写回复 8 秒 + 等输入框 14×0.45 秒 + 打字发送 4 秒」，加起来 24 秒左右。
        // 原来设 25 秒正好压在边界上，会出现「字还没打完，看门狗先翻页」，
        // 后面那半截输入就落到了新视频上。
        final int finishGen = sFinishGen.incrementAndGet();
        HANDLER.postDelayed(() -> {
            if (finishGen == sFinishGen.get() && sFinishing) {
                Logs.error("大肥鱼：评论链超时未收尾，强制解锁翻页");
                sFinishing = false;
                doScroll();
            }
        }, 45000L);
        String comment = sPendingComment;
        int commentSeq = sPendingCommentSeq;
        sPendingComment = null;
        sPendingCommentSeq = -1;

        // 评论必须和视频对得上：AI 是给上一条写的，
        // 这期间如果已经翻页，发出去就是张冠李戴。
        if (comment != null && commentSeq != sSeq.get()) {
            Logs.add("大肥鱼评论：视频已切换，丢弃「" + comment + "」");
            comment = null;
        }

        // 跟随人设时绕过了「评论时段」的判断，所以这里必须自己守一次最小间隔：
        // 否则连着几条都能评，两条评论之间只隔十几秒，是最容易被判成脚本的节奏。
        if (comment != null
                && System.currentTimeMillis() - sLastCommentAt < Config.commentGapSec() * 1000L) {
            Logs.add("大肥鱼评论：离上一条不到 " + Config.commentGapSec()
                    + " 秒，「" + comment + "」这条先不发了");
            comment = null;
        }
        if (comment != null && Config.commentEnabled() && commentQuotaLeft()) {
            if (postComment(comment, commentSeq)) {
                // postComment 内部一路延时，最后自己调 doScroll()
                Logs.add("大肥鱼：看 " + watchedSec + " 秒，去评论再翻");
                return;
            }
        }
        Logs.add("大肥鱼：看完 " + watchedSec + " 秒，翻页");
        doScroll();
    }

    /** 真正执行翻页。任何一步失败都不重试，下一拍 TICK 会重新来。 */
    private static void doScroll() {
        try {
            // 评论链还在走（开面板、找回复、打字、发送）时不许翻页。
            // 不拦的话就是这个现象：评论还停在上一屏，视频已经翻到下一条，
            // 于是字打进了新视频的评论区，或者干脆打在空气里。
            if (sFinishing || sCommentBusy) {
                HANDLER.postDelayed(FatFishHook::doScroll, 800L);
                return;
            }
            Activity activity = sCurrent;
            if (activity == null || activity.getWindow() == null) {
                return;
            }
            View decor = activity.getWindow().getDecorView();
            // 翻页的**硬闸**：评论区还开着就绝不翻。
            //
            // 抖音的评论面板是浮在视频页上面的一层 sheet，pager 在它底下照样能翻。
            // 一旦「面板还开着就 setCurrentItem」，底下的视频换成了下一条，
            // 面板里还是上一条的评论 —— 这就是你看到的
            // 「自动刷把视频刷走了，评论区还是上一个视频的」。
            // 所以：宁可晚一秒翻，也要先把面板收掉。
            if (panelStillOpen(decor)) {
                Logs.add("大肥鱼：评论区还开着，先关掉再翻页");
                back(activity);
                HANDLER.postDelayed(FatFishHook::doScroll, 700L);
                return;
            }
            sVideosSinceComment++;
            tryClaimBonus(decor);
            View pager = findPagerFast(decor);
            if (pager == null) {
                return;
            }
            if (AutoScrollHook.scrollNext(pager)) {
                sScrolled++;
                // 只有真翻动了才让下一拍重新识别。
                // 翻页失败（pager 还没就绪）如果也重置，下一拍会把同一条当成新视频，
                // 结果就是「计数一直涨、画面不动」。
                sLastIndex = Integer.MIN_VALUE;
                sWaitSec = -1;
            }
        } finally {
            // 任何出口都要放开，否则收尾锁一持有，主循环就再也不动了
            sFinishing = false;
            // 一次性强制目标跟着这一条链一起作废：链要是半路放弃了，
            // 这个标志会一直留到下一次正常评论，把它变成"总是回复"。
            sForceTarget = -1;
        }
    }

    // ------------------------------------------------------------ 点赞 / 评论

    /** 每天评论计数（日期 + 条数），存在配置里，跨进程重启也不清零 */
    private static final String K_COMMENT_DATE = "fatfish_comment_date";
    private static final String K_COMMENT_COUNT = "fatfish_comment_count";

    /** AI 结果回来时在主线程落地：点赞立即做，评论压到翻页前。 */
    private static void applyActions(int seq, Decision d) {
        if (seq != sSeq.get()) {
            return;
        }
        Activity activity = sCurrent;
        if (activity == null || activity.getWindow() == null) {
            return;
        }
        View decor = activity.getWindow().getDecorView();
        // 概率门要在落地这一侧：AI 只负责「觉得这条值不值得赞」，
        // 具体赞不赞还得过面板上设的概率，否则填了接口的人设 30% 等于 100%。
        //
        // 但本地随机那条路已经在 localDecide 里掷过一次了（decision.gated），
        // 这里再掷就是把 25% 变成 6% —— 日志里「点赞」刷屏、实际一个没点上，
        // 就是这么来的。所以已经掷过的直接放行，只有 AI 的判断才补一次概率。
        // 跟随人设：AI 已经按性格判断过「这条值不值得赞」，这里再掷一次概率
        // 就等于把「偏爱温柔内容」抹平成「每条 28%」——所以直接放行。
        boolean likeGate = Config.followPersona() || d.gated || chance(Config.likeRate());
        if (d.like && Config.likeEnabled() && likeGate) {
            int cap = Config.likeMaxPerRun();
            long gap = Config.likeGapSec() * 1000L;
            if (cap > 0 && sLiked >= cap) {
                // 到本轮上限就安静跳过，别刷日志
            } else if (System.currentTimeMillis() - sLastLikeAt < gap) {
                Logs.add("大肥鱼点赞：离上次点赞不到 " + Config.likeGapSec() + " 秒，这条跳过");
            } else {
                sLastLikeAt = System.currentTimeMillis();
                tapLike(decor);
            }
        }
        if (Config.commentEnabled()) {
            // 一条龙模式下「要不要说」由随机时段决定（时段内必说），
            // 不再是每条视频掷一次骰子 —— 否则前十分钟就把额度用光。
            boolean flow = Config.autoFlow();
            boolean follow = Config.followPersona();
            boolean due = commentSlotDue();
            String text = d.comment;
            // 跟随人设时不再补模板句：AI 没想说话就不说，
            // 硬塞一句「我也这样」正是「评论像机器人」的来源。
            if (!follow && text.isEmpty() && (flow ? (due && Config.aiReady())
                    : chance(Config.commentRate()))) {
                // AI 这条说「没啥可接」时用本地模板兜一句。
                //
                // 但一条龙里要克制：时段只有两三个，第一句就发「我也这样」
                // 这种放之四海皆准的话，用户看到的就是「评论跟视频没关系」。
                // 所以先让时段多等几条视频（AI 有机会写出贴内容的话），
                // 连着几条都写不出来才用模板 —— 宁可晚一条，也别第一句就露怯。
                if (!flow || ++sSlotMiss >= 3) {
                    text = pickComment();
                } else {
                    Logs.add("大肥鱼评论：这条 AI 没写出贴内容的话，等下一条（"
                            + sSlotMiss + "/3）");
                }
            }
            if (!text.isEmpty()) {
                if (!commentQuotaLeft()) {
                    Logs.add("大肥鱼评论：本次已经评够 "
                            + Config.fatFishCommentMax() + " 条了");
                } else if (!follow && flow && !due) {
                    // 还没到随机到的时段：这句不留，免得评论全挤在开头
                    // （跟随人设时不受时段限制：AI 想说就说，时段只是为了摊均匀）
                    Logs.add("大肥鱼评论：还没到评论时段，这句先不发了");
                } else {
                    // 上一条还没发出去就换了视频：那句话只能扔，
                    // 但至少要留个日志，不然"评论额度用了却没发"查不出原因。
                    if (sPendingComment != null && sPendingCommentSeq != seq) {
                        Logs.add("大肥鱼评论：还没发就换视频了，丢掉「" + sPendingComment + "」");
                    }
                    if (sensitiveHit(text)) {
                        // 时政/民族/灾祸类内容不接。这类评论最容易招限流，
                        // 一句「接得挺好」的代价可能是整个号被压流量。
                        Logs.add("大肥鱼评论：这句涉及敏感话题，不发「" + text + "」");
                        return;
                    }
                    sPendingComment = text;
                    sPendingCommentSeq = seq;
                    sSlotMiss = 0;
                    // 注意：这里不占评论时段。
                    //
                    // 以前排队就 consumeCommentSlot()，结果这条正好滑到直播卡 /
                    // 页面变了发不出去时，这个时段就白扔了 —— 日志里就是
                    // 「排队…」下一行「这条是直播间卡片，跳过」，然后一整个时段消失。
                    // 现在改成「真的发出去了」才占（见 bumpCommentCount），
                    // 发不出去就还留着，下一条视频接着试。
                    Logs.add("大肥鱼评论：排队「" + text + "」，这条看完就发");
                }
            }
        }
    }

    /** 点赞结果：没找到 / 点了且确认 / 本来就赞过 */
    private static final int LIKE_NONE = 0;
    private static final int LIKE_DONE = 1;
    private static final int LIKE_ALREADY = 2;

    /**
     * 点赞：找候选 → 打分 → 派发真实触摸 → 回读确认。
     *
     * <p>为什么不能像以前那样「找到第一个带『赞』字的 View 就点」：
     * <ul>
     *   <li>点赞图标本身没有文字，只有 contentDescription
     *       （实测是「未点赞，喜欢511，按钮」这种），不同版本措辞还在变；</li>
     *   <li>「赞」字在页面上到处都是 —— 「本场点赞」「点赞 15」，
     *       抓到就点，点完看起来"点过了"，其实什么都没发生；</li>
     *   <li>点完不看结果，就分不清「没点中」和「已经赞过」，
     *       统计里点赞数一直涨，实际一个都没点上。</li>
     * </ul>
     *
     * <p>做法：把右半屏所有带「赞/喜欢」描述的控件收上来，按
     * 「写着未点赞 &gt; 在右侧操作栏 &gt; 尺寸像图标」打分；已经写着「已点赞」的直接跳过；
     * 点完 600ms 回读描述，真的变成「已点赞」才计入统计。
     */
    private static int tapLike(View root) {
        if (root == null) {
            return LIKE_NONE;
        }
        List<View> candidates = new ArrayList<>();
        collectLikeCandidates(root, 0, candidates);
        if (candidates.isEmpty()) {
            Logs.add("大肥鱼点赞：页面上没有点赞按钮");
            return LIKE_NONE;
        }
        int screenWidth = root.getResources().getDisplayMetrics().widthPixels;
        View best = null;
        int bestScore = Integer.MIN_VALUE;
        boolean already = false;
        for (View v : candidates) {
            String desc = likeDescOf(v);
            if (desc.contains("已点赞") || desc.contains("取消赞")) {
                already = true;
                continue;
            }
            int[] at = new int[2];
            v.getLocationOnScreen(at);
            int centerX = at[0] + v.getWidth() / 2;
            int score = 0;
            // 明确写着「未点赞」是最硬的证据
            if (desc.contains("未点赞")) {
                score += 8;
            } else if (desc.contains("赞") || desc.contains("喜欢")) {
                score += 3;
            }
            // 抖音操作栏固定在右侧：占屏幕 60% 以右
            if (centerX > screenWidth * 0.6f) {
                score += 4;
            } else {
                score -= 6;
            }
            // 图标不会比 48dp 还大，太大多半是整条容器
            if (v.getWidth() <= dp(root, 96) && v.getHeight() <= dp(root, 96)) {
                score += 2;
            }
            if (score > bestScore) {
                bestScore = score;
                best = v;
            }
        }
        if (best == null) {
            if (already) {
                Logs.add("大肥鱼点赞：这条已经赞过了，跳过");
                return LIKE_ALREADY;
            }
            Logs.add("大肥鱼点赞：候选都不像点赞键，跳过");
            return LIKE_NONE;
        }
        if (bestScore < 5) {
            // 分数不够说明只摸到「本场点赞」这种文案，宁可放过也不要乱点
            Logs.add("大肥鱼点赞：没有把握，跳过（最高分 " + bestScore + "）");
            return LIKE_NONE;
        }
        if (!touch(root, best)) {
            Logs.add("大肥鱼点赞：点击没派发出去");
            return LIKE_NONE;
        }
        // 回读：抖音点完会把描述改成「已点赞，喜欢512」
        HANDLER.postDelayed(() -> {
            Activity activity = sCurrent;
            View now = activity == null || activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            if (now == null) {
                return;
            }
            String desc = likeDescOnPage(now);
            if (desc.contains("已点赞")) {
                sLiked++;
                Logs.add("大肥鱼点赞：已点（回读确认）");
            } else {
                Logs.add("大肥鱼点赞：点了但没生效，下次再试");
            }
        }, 700L);
        return LIKE_DONE;
    }

    /** 收「像点赞按钮」的控件（描述里带赞/喜欢，且尺寸像图标）。 */
    private static void collectLikeCandidates(View node, int depth, List<View> out) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 10 || !onScreenArea(node)) {
            return;
        }
        String desc = likeDescOf(node);
        if (!desc.isEmpty() && (desc.contains("赞") || desc.contains("喜欢"))
                && !desc.contains("评论") && !desc.contains("分享") && !desc.contains("收藏")
                && node.getWidth() >= dp(node, 20) && node.getWidth() <= dp(node, 220)) {
            out.add(node);
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectLikeCandidates(group.getChildAt(i), depth + 1, out);
            }
        }
    }

    /**
     * 控件是不是真的在屏幕里。
     *
     * <p>光看 {@code isShown()} 不够：翻页器会把上一屏/下一屏也摆在树里，
     * 它们的坐标在屏幕外（实测点赞候选的屏幕坐标是 (900,-982)），
     * 点上去就是往屏幕外点 —— 日志里「点击坐标 = (990,-881)」、
     * 「点了但没生效」都是这么来的。
     */
    private static boolean onScreenArea(View node) {
        if (node == null || !node.isShown() || node.getWidth() <= 0 || node.getHeight() <= 0) {
            return false;
        }
        int[] at = new int[2];
        node.getLocationOnScreen(at);
        android.util.DisplayMetrics dm = node.getResources().getDisplayMetrics();
        int cx = at[0] + node.getWidth() / 2;
        int cy = at[1] + node.getHeight() / 2;
        return cx > 0 && cx < dm.widthPixels && cy > 0 && cy < dm.heightPixels;
    }

    /** 控件自己或往上两层的 contentDescription：抖音常把描述挂在父容器上。 */    private static String likeDescOf(View view) {
        View current = view;
        for (int i = 0; i < 3 && current != null; i++) {
            CharSequence cd = current.getContentDescription();
            if (cd != null && cd.length() > 0) {
                String text = cd.toString();
                if (text.contains("赞") || text.contains("喜欢")) {
                    return text;
                }
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return "";
    }

    /** 从整页里找点赞按钮当前的描述（用来判断点没点上）。 */
    private static String likeDescOnPage(View root) {
        List<View> all = new ArrayList<>();
        collectLikeCandidates(root, 0, all);
        for (View v : all) {
            String desc = likeDescOf(v);
            if (desc.contains("点赞") || desc.contains("喜欢")) {
                return desc;
            }
        }
        return "";
    }

    /**
     * 评论：点开入口 → 填字 → 发送 → 关面板 → 翻页。
     *
     * <p>整条链是延时串起来的，任何一步失败都会「关面板 + 翻页」收尾，
     * 绝不停在评论区 —— 停在那里 pager 就找不到了，刷视频会直接卡死。
     *
     * @return 是否成功点开了评论入口（false 表示调用方应该自己翻页）
     */
    private static boolean postComment(final String text, final int seq) {
        Activity activity = sCurrent;
        if (activity == null || activity.getWindow() == null) {
            return false;
        }
        View decor = activity.getWindow().getDecorView();
        if (looksLikeLive(activity, decor)) {
            Logs.add("大肥鱼评论：这条是直播/直播卡片，没有评论区，跳过");
            sCommentBusy = false;
            return false;
        }
        sCommentBusy = true;
        final int gen = ++sCommentGen;
        // 看门狗：评论链任何一步卡死，30 秒后强制放开翻页锁，
        // 否则「禁止翻页」会变成「永远不翻页」——比串屏更糟。
        // 必须带代数：否则上一条的定时器会把下一条的锁放开。
        HANDLER.postDelayed(() -> {
            if (gen == sCommentGen && sCommentBusy) {
                sCommentBusy = false;
                Logs.error("大肥鱼评论：评论链卡住超过 30 秒，已强制放开翻页");
            }
        }, 30_000L);
        View page = currentPage(decor);
        View entry = findCommentEntry(decor);
        Logs.add("大肥鱼评论：入口 = " + describeEntry(entry));
        if (entry == null) {
            Logs.add("大肥鱼评论：找不到评论入口，右侧控件 = " + dumpRight(decor));
            // 这里以前直接 return：sCommentBusy 一直挂着，翻页被卡 30 秒
            // （等看门狗），而且这 30 秒里如果面板被别的原因打开，就会在
            // 面板开着的时候翻页 —— 正是「评论区跟着视频跑」的成因之一。
            sCommentBusy = false;
            return false;
        }
        // 从这里开始全异步，返回 true 只代表「这条评论已经接手了」。
        //
        // 之前是同步阻塞等面板：主线程 sleep 1.2 秒 ×2，而抖音的评论面板
        // 实测要 2.5~4 秒才铺开（广告卡、全屏卡片更慢）。等不到就判「没打开」，
        // 可 0.8 秒后 panelStillOpen 又说「评论区还开着」—— 同一个面板，
        // 两行日志给出相反结论，真实原因就是等得太短。
        // 现在改成每 250ms 查一次、总共给 6 秒，全程不睡主线程。
        openPanelAsync(activity, decor, entry, open -> {
          try {
            if (!open) {
                Logs.add("大肥鱼评论：评论区没打开，这条不评了");
                if (panelStillOpen(decor)) {
                    back(activity);
                }
                sCommentBusy = false;
                return;
            }
            // 打开面板后先像人一样往下滑两下看看别人的评论，再去输入框。
            // 开了面板直奔输入框、一秒钟发一条，是最典型的机器特征。
            int times = Config.browseComments()
                    ? 1 + (int) (Math.random() * Config.browseTimes())
                    : 0;
            browseThenComment(activity, text, times, seq);
          } catch (Throwable t) {
            // 评论链是挂在主线程消息上的，任何未捕获异常都会让抖音闪退。
            // 这一层兜底是硬要求：宁可这条不评，也不能崩。
            Logs.error("大肥鱼评论：打开面板后异常 " + t.getClass().getSimpleName());
            sCommentBusy = false;
            HANDLER.postDelayed(FatFishHook::doScroll, 600L);
          }
        });
        return true;
    }

    /** 面板打开与否的回调。 */
    private interface PanelCb {
        void done(boolean open);
    }

    /**
     * 点开评论面板（异步，不阻塞主线程）。
     *
     * <p>两种派发方式按「实测成功率」排序，每种都单独等足时间：
     * <ol>
     *   <li>屏幕坐标派发（{@link #touch}）：走窗口，和手指同路，是最可靠的；</li>
     *   <li>控件坐标系派发（{@link #tapLocal}）：只在①失败后补一次，
     *       用来兜住「容器有缩放/位移导致坐标偏移」的情况。</li>
     * </ol>
     * 每种只点一次 —— 抖音的评论图标是开关，多点一下就把刚开的面板关掉。
     */
    private static void openPanelAsync(final Activity activity, final View decor,
                                       final View entry, final PanelCb cb) {
        if (commentPanelOpenAny(activity)) {
            cb.done(true);
            return;
        }
        final View hit = measurable(entry);
        if (hit == null) {
            cb.done(false);
            return;
        }
        final int before = textNodeCount(decor, 0);
        Logs.add("大肥鱼评论：点评论入口[屏幕坐标] " + hit.getClass().getSimpleName());
        touch(decor, entry);
        awaitPanel(activity, decor, before, android.os.SystemClock.uptimeMillis() + 6000L, 0,
                open -> {
                    if (open) {
                        logPanelFound(activity);
                        cb.done(true);
                        return;
                    }
                    Logs.add("大肥鱼评论：6 秒没等到面板，改在控件坐标系里再点一次");
                    tapLocal(hit);
                    awaitPanel(activity, decor, before,
                            android.os.SystemClock.uptimeMillis() + 5000L, 0, open2 -> {
                                if (open2) {
                                    logPanelFound(activity);
                                }
                                cb.done(open2);
                            });
                });
    }

    /**
     * 轮询等面板出现。每 250ms 一次，绝不 sleep —— 主线程一睡，抖音就 ANR。
     *
     * @param round 已经查了几轮，用来降低全树计数的频率
     */
    private static void awaitPanel(final Activity activity, final View decor, final int baseline,
                                   final long deadline, final int round, final PanelCb cb) {
        if (commentPanelOpenAny(activity)) {
            cb.done(true);
            return;
        }
        if (android.os.SystemClock.uptimeMillis() >= deadline) {
            cb.done(false);
            return;
        }
        // 全树计数不便宜，每 8 轮（约 2 秒）算一次就够
        if (baseline >= 0 && round > 0 && round % 8 == 0) {
            int now = textNodeCount(decor, 0);
            if (now >= baseline + 6) {
                Logs.add("大肥鱼评论：面板已铺开（文本 " + baseline + " → " + now + "）");
                cb.done(true);
                return;
            }
        }
        final int next = round + 1;
        HANDLER.postDelayed(() -> awaitPanel(activity, decor, baseline, deadline, next, cb), 250L);
    }

    /**
     * 找「评论」按钮。
     *
     * <p>以前用 findByHint 找文字里带「评论」的控件，问题很大：
     * 命中率最高的是整个右侧竖排栏（含点赞/收藏/分享），点它的中心
     * 落在点赞上或者什么都不落 —— 评论区永远打不开，后面自然一个字也发不出。
     * 日志里连点三次都是 LinearLayout，就是它。
     *
     * <p>现在按可靠性排序：资源 id 里带 comment → 右侧竖排第 3 个 → 文字提示。
     */
    private static View findCommentEntry(View decor) {
        // 顺序是实测出来的，别调：
        //   ① 右侧操作栏里带「评论」提示的那个 —— 加位置约束后最可靠；
        //   ② 右侧竖排第 3 个（头像→点赞→评论）；
        //   ③ 按 id 名兜底。
        //
        // 为什么要加位置约束：不带约束的 findByHint 会命中整个屏幕上的任意控件。
        // 实测在图文/直播混排的推荐流里，它抓到的是
        // LiveExtraLandscapeAndCleanScreenGuideView（直播横屏引导层）——
        // 点它当然不会开评论区，日志就是「点 2 次 → 评论区没打开」。
        View byHint = findCommentOnRight(decor);
        if (byHint != null) {
            return byHint;
        }
        View byIndex = findActionByIndex(decor, 2);
        if (byIndex != null) {
            return byIndex;
        }
        return findByIdName(currentPage(decor), "comment", 0);
    }

    /**
     * 容器里的图标（ImageView），没有就返回 null。
     *
     * <p>右侧那一列，每个按钮都是「图标 + 数字」的容器。点容器中心可能
     * 落在数字上、也可能落到整列容器的正中间（那边什么都没有）。
     * 摸到 ImageView 点它的中心，命中率最高。
     */
    private static View iconInside(View node, int depth) {
        if (node == null || depth > 4) {
            return null;
        }
        if (node instanceof android.widget.ImageView && node.isShown()
                && node.getWidth() > 0 && node.getHeight() > 0) {
            return node;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = iconInside(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 入口的类名 / id / 屏幕位置，点了没反应时一眼能看出点歪了没有。 */
    private static String describeEntry(View entry) {
        if (entry == null) {
            return "没找到";
        }
        String where;
        try {
            int[] at = new int[2];
            entry.getLocationOnScreen(at);
            where = " x=" + at[0] + " y=" + at[1]
                    + " w=" + entry.getWidth() + " h=" + entry.getHeight();
        } catch (Throwable t) {
            where = "";
        }
        return entry.getClass().getSimpleName() + " " + entryId(entry) + where;
    }

    /**
     * 只在屏幕右侧、宽度很窄的区域里找「评论」按钮。
     *
     * <p>点赞/评论/收藏/分享是右侧一竖排，宽度只有 50~80dp；
     * 全屏引导层、播放器、文案区都不满足这两个条件。
     */
    private static View findCommentOnRight(View decor) {
        if (decor == null) {
            return null;
        }
        android.graphics.Rect screen = new android.graphics.Rect();
        if (!decor.getGlobalVisibleRect(screen)) {
            return null;
        }
        List<View> found = new ArrayList<>();
        collectCommentOnRight(decor, screen, found, 0);
        if (found.isEmpty()) {
            return null;
        }
        // 取最靠上的那个（右侧只有一个评论按钮，多点命中时取最外层有效坐标）
        return found.get(0);
    }

    private static void collectCommentOnRight(View node, android.graphics.Rect screen,
                                              List<View> out, int depth) {
        if (node == null || depth > 40 || out.size() >= 6 || !node.isShown()) {
            return;
        }
        android.graphics.Rect at = new android.graphics.Rect();
        if (!node.getGlobalVisibleRect(at) || at.width() <= 0 || at.height() <= 0) {
            return;
        }
        boolean rightSide = at.centerX() > screen.width() * 0.72f;
        boolean narrow = at.width() < screen.width() * 0.30f;
        if (rightSide && narrow) {
            CharSequence cd = node.getContentDescription();
            String desc = cd == null ? "" : cd.toString().trim();
            String text = node instanceof TextView
                    ? String.valueOf(((TextView) node).getText()).trim() : "";
            boolean hit = desc.contains("评论") || desc.toLowerCase().contains("comment")
                    || "评论".equals(text) || "comment".equalsIgnoreCase(text);
            if (hit) {
                // 命中的常是「图标 + 数字」的整列容器（如 LinearLayout e4n）。
                // 点容器中心很可能落在数字上、甚至落到隔壁按钮，点了等于没点 ——
                // 日志里「点 2 次，评论区没打开」就是这么来的。
                // 往里摸到图片/图标本身，点它才是真点。
                View icon = iconInside(node, 0);
                out.add(icon != null ? icon : node);
                return;
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectCommentOnRight(group.getChildAt(i), screen, out, depth + 1);
            }
        }
    }

    /** 按资源 id 名找（抖音的 comment_layout 没被混淆）。 */
    private static View findByIdName(View node, String key, int depth) {
        if (node == null || depth > MAX_DEPTH || !onScreen(node)) {
            return null;
        }
        String id = entryId(node);
        if (!id.isEmpty() && id.toLowerCase().contains(key)) {
            // 命中的常是容器（comment_layout），真正响应点击的是里层
            View inside = clickableInside(node, 0);
            return inside != null ? inside : node;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByIdName(group.getChildAt(i), key, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 控件的资源 id 名；取不到就返回空串。 */
    private static String entryId(View view) {
        try {
            int id = view.getId();
            if (id == View.NO_ID) {
                return "";
            }
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 打开评论区，并且**确认真的打开了**。
     *
     * <p>这是「评论发不出去」的根因所在：以前点一下入口就当开好了，
     * 后面直接去打字。实际上那一下经常没生效（点到了外层容器、或者
     * 抖音的评论按钮只有一部分区域响应），于是程序在整个视频页上找输入框，
     * 找到的是页面底部那条「说点什么」的占位栏 —— 字写进去看不见、
     * 也永远没有「发送」按钮。日志里「整棵树里没有发送控件」就是铁证。
     *
     * <p>现在点完要验证：面板打开后一定会出现「N 条评论」这样的标题。
     * 没出现就按坐标再点一次，三次都不行就放弃这条，绝不盲打。
     */
    private static boolean openCommentPanel(Activity activity, View decor, View entry) {
        // 只点一次（不补点）——抖音的评论图标是开关，补点会把刚开的面板关掉。
        // 但「一次」可以有两种派发方式，各自验证，验证不过才换下一种：
        //   ① 控件坐标系内派发：不经过任何屏幕坐标换算，容器有缩放/位移也不会偏；
        //   ② 屏幕坐标派发：走窗口，和手指完全同路，但依赖 getLocationOnScreen 的准头。
        // 实测这两个不是「谁更好」，是互补：①在悬浮/缩放容器里更准，
        // ②在需要经过父级拦截的控件上更准。所以按顺序试，每次只发一对 DOWN/UP。
        if (commentPanelOpenAny(activity)) {
            return true;
        }
        View hit = measurable(entry);
        if (hit == null) {
            return false;
        }
        int before = textNodeCount(decor, 0);

        Logs.add("大肥鱼评论：点评论入口[控件坐标] " + hit.getClass().getSimpleName());
        tapLocal(hit);
        if (waitPanelOpen(activity, decor, 1200L, before)
                || waitPanelOpen(activity, decor, 1200L, before)) {
            logPanelFound(activity);
            return true;
        }
        // 换招之前再确认一次：万一面板其实开了、只是判定慢，就绝不能再点第二下
        if (commentPanelOpenAny(activity)) {
            logPanelFound(activity);
            return true;
        }

        Logs.add("大肥鱼评论：控件坐标没开，改按屏幕坐标派发");
        touch(decor, entry);
        if (waitPanelOpen(activity, decor, 1200L, before)
                || waitPanelOpen(activity, decor, 1200L, before)) {
            logPanelFound(activity);
            return true;
        }
        return commentPanelOpenAny(activity);
    }

    /**
     * 在控件自己的坐标系里派发一次点击。
     *
     * <p>为什么需要这个：{@link #touch} 依赖 getLocationOnScreen 换算屏幕坐标，
     * 只要容器有缩放动画、转场位移、或者 View 被临时挪过位置（抖音的广告卡、
     * 全屏观看卡都会），算出来的落点就偏几十个像素 —— 偏出图标就点不中。
     * adb 手动 tap 能开、模块点不开，差的就是这几十像素。
     *
     * <p>直接在控件坐标系里发 DOWN/UP，落点恒等于控件中心，和坐标换算彻底无关。
     */
    private static boolean tapLocal(View view) {
        if (view == null || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return false;
        }
        float x = view.getWidth() / 2f;
        float y = view.getHeight() / 2f;
        long now = android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent down = android.view.MotionEvent.obtain(
                now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
        android.view.MotionEvent up = android.view.MotionEvent.obtain(
                now, now + 80, android.view.MotionEvent.ACTION_UP, x, y, 0);
        down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        try {
            view.dispatchTouchEvent(down);
            view.dispatchTouchEvent(up);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    /**
     * 面板打开时把「这次是怎么打开的」写进日志和配置。
     *
     * <p>这就是之前缺的一步：跑通的时候没人记下当时的面板长什么样，
     * 下次失效了只能从头猜。现在成功一次就落一份现场（窗口数、输入框类名、
     * hint），存在 fatfish_last_panel 里，下次对比一眼就知道哪里变了。
     */
    private static void logPanelFound(Activity activity) {
        try {
            List<View> roots = allRoots(activity);
            StringBuilder sb = new StringBuilder();
            sb.append("大肥鱼评论：面板已打开（窗口 ").append(roots.size()).append(" 个）");
            for (View root : roots) {
                if (root == null) {
                    continue;
                }
                List<View> edits = new ArrayList<>();
                collectEditTexts(root, 0, edits);
                if (edits.isEmpty()) {
                    continue;
                }
                View et = edits.get(0);
                CharSequence hint = et instanceof android.widget.EditText
                        ? ((android.widget.EditText) et).getHint() : null;
                sb.append(" 输入框=").append(et.getClass().getSimpleName())
                        .append(" hint=").append(hint == null ? "无" : hint);
                break;
            }
            Logs.add(sb.toString());
            com.doudi.module.Config.putStringFor("fatfish_last_panel", sb.toString());
        } catch (Throwable ignored) {
        }
    }

    /** 等评论区出现，最多等 timeout 毫秒。 */
    /**
     * @param baseline 点击前的文本节点数。面板铺开会多出十几段文字，
     *                 用它兜住「标题格式不认识、按钮只有图标」的版本。
     */
    private static boolean waitPanelOpen(Activity activity, View decor, long timeout, int baseline) {
        // 这段跑在主线程上，不能久等。
        // 之前给到 3 秒、还循环两轮，光这里就占掉 5 秒多，
        // 加上输入框那边的等待，抖音直接 ANR 闪退（日志里 MainThread worked timeout）。
        // 现在单次最多 1.2 秒；等不到就交给外层重试，绝不把主线程焊死。
        long end = android.os.SystemClock.uptimeMillis() + Math.min(timeout, 1200L);
        int round = 0;
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (commentPanelOpenAny(activity)) {
                return true;
            }
            // 全树计数不便宜，隔一轮算一次就够
            if (baseline >= 0 && (round++ % 2 == 0)) {
                int now = textNodeCount(decor, 0);
                if (now >= baseline + 6) {
                    Logs.add("大肥鱼评论：面板已铺开（文本 " + baseline + " → " + now + "）");
                    return true;
                }
            }
            android.os.SystemClock.sleep(200L);
        }
        return false;
    }

    /** 屏幕上有多少段看得见的文字。只用于判断「界面是不是铺开了」。 */
    private static int textNodeCount(View view, int depth) {
        if (view == null || depth > 26) {
            return 0;
        }
        int count = 0;
        if (view instanceof TextView) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null && cs.toString().trim().length() > 0 && view.isShown()) {
                return 1;
            }
            return 0;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                count += textNodeCount(group.getChildAt(i), depth + 1);
            }
        }
        return count;
    }

    /**
     * 翻页前用：评论区是不是还盖在视频上。
     *
     * <p>比 {@link #commentPanelOpen} 更严一档 —— 这里要在没有用户在场时
     * 自动按返回键，误判的代价是「把抖音退出去」，所以必须同时满足：
     * 面板特征（回复/条评论/…）**和** 底部真的有输入框。
     * 视频页只有一条「说点什么」的占位栏，没有可编辑的输入框。
     */
    private static boolean panelStillOpen(View decor) {
        // 面板在独立窗口里，只看主窗口会判「已经关了」——
        // 那样就会在面板还盖着视频的时候翻页，正是「评论区跟着视频跑」。
        Activity activity = currentActivity();
        if (activity != null && commentPanelOpenAny(activity)) {
            return true;
        }
        try {
            return decor != null && commentPanelOpen(decor) && findEditText(decor) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 评论区开没开。
     *
     * <p>判据是「面板里才有的东西」，不是标题格式 —— 抖音的标题有好几种写法：
     * 「评论 3121」「3121 条评论」「共 3121 条评论」，只认「条评论」会漏掉第一种，
     * 于是明明已经打开了却被判成没打开，程序又去点一次，正好把它关掉，
     * 最后报「评论区没打开」—— 这就是一直发不出评论的真正原因。
     *
     * <p>面板里一定有「回复」（每条评论下面都有），视频页上没有；
     * 再加上几种标题写法一起认，基本不会错。
     */
    private static boolean commentPanelOpen(View decor) {
        try {
            if (decor == null) {
                return false;
            }
            // 必须「真的看得见」才算。
            // 只按文字找会误判：抖音的评论面板是复用的，关掉之后那个窗口还在
            // 窗口列表里挂着，里面的「回复」「条评论」文字也还在 View 树上，
            // 于是主页面明明没有评论区，代码却认为「评论区还开着」，
            // 结果就是不评论、也不翻页，或者反过来在面板没开时去点输入框。
            View hit = findByTextLoose(decor, new String[]{"全部评论", "暂无评论",
                    "有爱评论", "说点儿好听", "条评论"});
            if (hit != null && visibleOnScreen(hit)) {
                return true;
            }
            // 更硬的锚点：可见的评论输入框（抖音这个类叫 CommentMentionEditText）
            List<View> edits = new ArrayList<>();
            collectEditTexts(decor, 0, edits);
            for (View v : edits) {
                if (v instanceof android.widget.EditText && visibleOnScreen(v)
                        && v.getClass().getName().contains("Comment")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 只靠「看得见的输入框 + 发送按钮」判断评论面板是否打开。
     *
     * <p>为什么需要这一条：抖音极速版的评论面板**没有**「全部评论 / N条评论」这类标题
     * （实测 dump 出来只有评论正文和「发送」），输入框也未必带 Comment 类名。
     * 上面那套判据在极速版上全落空，于是面板明明开着却被判成「没打开」，
     * 代码补点一次 —— 而评论图标是开关，补点正好把刚开的面板关掉。
     *
     * <p>两个条件同时成立才算：屏幕上有一个真正可编辑的输入框，并且有「发送」。
     * 单独一个 EditText 在搜索页、私信列表里也会出现，配上「发送」就基本只可能是评论面板。
     */
    private static boolean commentPanelOpenByStructure(View decor) {
        try {
            if (decor == null || !decor.isAttachedToWindow()) {
                return false;
            }
            int screenH = decor.getResources().getDisplayMetrics().heightPixels;
            // [0]=看到「发送」，[1]=看到下半屏的可编辑输入框
            boolean[] marks = new boolean[2];
            scanPanelMarks(decor, 0, screenH, marks);
            return marks[0] && marks[1];
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 一次遍历同时找「发送」和候选输入框。
     *
     * <p>这个判定每 250ms 跑一次，一次轮询最多要跑二十多遍。
     * 拆成两趟全树遍历（一趟找文字、一趟收 EditText）等于把开销翻倍，
     * 而聊天页本身的结构已经很深，能省一半就省一半。
     */
    private static void scanPanelMarks(View node, int depth, int screenH, boolean[] marks) {
        if (node == null || depth > 30) {
            return;
        }
        if (marks[0] && marks[1]) {
            return;
        }
        if (!node.isShown()) {
            return;
        }
        CharSequence text = null;
        if (node instanceof android.widget.TextView) {
            text = ((android.widget.TextView) node).getText();
        }
        if (text == null) {
            text = node.getContentDescription();
        }
        if (text != null && text.length() <= 12 && text.toString().contains("发送")) {
            marks[0] = true;
        }
        if (node instanceof android.widget.EditText && visibleOnScreen(node)) {
            int[] loc = new int[2];
            node.getLocationOnScreen(loc);
            // 评论输入框一定在下半屏；贴顶的搜索框不算
            if (loc[1] > screenH * 0.35f) {
                marks[1] = true;
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                scanPanelMarks(group.getChildAt(i), depth + 1, screenH, marks);
            }
        }
    }

    /**
     * 这个控件此刻是不是真的显示在屏幕上。
     *
     * <p>为什么要单独一个方法：{@code isShown()} 只能说明「自己和祖先都没被设成 gone」，
     * 被完全遮住、被翻译到屏幕外、宽高为 0 的控件它照样返回 true。
     * 抖音把关闭的评论面板留在窗口列表里，正好是这种情况。
     */
    private static boolean visibleOnScreen(View view) {
        if (view == null || !view.isShown() || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return false;
        }
        try {
            android.graphics.Rect rect = new android.graphics.Rect();
            if (!view.getGlobalVisibleRect(rect) || rect.width() <= 0 || rect.height() <= 0) {
                return false;
            }
            return rect.width() >= 40 && rect.height() >= 12;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 先翻评论，再评论。
     *
     * <p>行为顺序刻意做成「打开 → 滑几下 → 停一会儿 → 输入」，
     * 因为抖音的风控看的是节奏：开面板 200ms 就发出评论的账号，
     * 比评论内容更容易被标记。
     */
    private static void browseThenComment(final Activity activity, final String text,
                                          final int times, final int seq) {
        if (activity.isFinishing()) {
            // 这里必须走 abortComment：直接 return 会把 sFinishing 一直挂着，
            // 主循环从此停在「收尾中」，要等 45 秒看门狗才恢复。
            abortComment(activity, "页面已关闭，放弃这次评论");
            return;
        }
        if (times <= 0) {
            pickCommentTarget(activity, text, seq);
            return;
        }
        View root = panelRoot(activity);
        if (root != null && root.getHeight() > 0) {
            int height = root.getHeight();
            // 只在面板下半部滑：上半部是最前面几条评论，
            // 手指压上去会把它"选中"，之后点输入栏就成了「回复第一条」。
            swipe(root, height * 0.80f, height * 0.58f,
                    300L + (long) (Math.random() * 200));
        }
        // 滑完停一下再看，间隔随机
        // 一段一条评论的节奏：每一步之间都留出「人在看」的时间。
        // 之前整条链不到 2 秒就走完，权限/弹窗还没起来就去点下一屏，
        // 表现是评论区反复开关、偶发闪退。
        HANDLER.postDelayed(() -> browseThenComment(activity, text, times - 1, seq),
                450L + (long) (Math.random() * 550));
    }

    /**
     * 决定这条发到哪：视频的一级评论，还是回复别人的评论。
     *
     * <p>现在由面板里的「评论对象」决定（只评视频 / 只回复评论 / 混合），
     * 混合模式下按「回复占比」随机。真人不会只发一级评论 ——
     * 看到有意思的楼层会接一句，评论区里的分布才像人。
     *
     * <p>回复分支必须能拿到「被回复的那句话」，否则 AI 只能瞎接，
     * 用户看到的正是「牛头不对马嘴」。所以 {@link #quotedTextOf} 会从
     * 回复按钮往上找它所属的评论卡片，把正文抠出来。
     */
    private static void pickCommentTarget(final Activity activity, final String text,
                                          final int seq) {
        pickCommentTarget(activity, text, seq, 0);
    }

    /**
     * 评论链中途放弃：立刻解锁并继续翻页。
     *
     * <p>收尾锁（{@code sFinishing}）只由 {@link #doScroll()} 在 finally 里放开。
     * 以前这些分支直接 return，锁一直悬着，TICK 永远停在「收尾中」。
     * 现在统一走这里，顺带只在「确实在评论区」时才按返回，
     * 免得点歪了把视频页甚至 App 退掉。
     */
    private static void abortComment(Activity activity, String reason) {
        sCommentBusy = false;
        Logs.add("大肥鱼评论：" + reason);
        if (activity != null && !activity.isFinishing()) {
            View root = panelRoot(activity);
            // 认输入框，不认文案：面板开着就一定有这个 EditText
            if (root != null && findEditText(root) != null) {
                back(activity);
            }
        }
        HANDLER.postDelayed(FatFishHook::doScroll, 400L);
    }

    private static void pickCommentTarget(final Activity activity, final String text,
                                          final int seq, final int attempt) {
        if (seq != sSeq.get() || activity.isFinishing()) {
            abortComment(activity, "视频已切换，放弃这次评论");
            return;
        }
        View root = panelRoot(activity);
        if (root == null) {
            abortComment(activity, "读不到界面，放弃这次评论");
            return;
        }
        // 先点一下「N条评论」这一行：它是纯文字，不会选中任何评论，
        // 但能把可能残留的"回复某人"状态清掉。
        View header = findByTextLoose(root, new String[]{"条评论"});
        if (header != null) {
            touch(root, header);
        }

        boolean wantReply = Config.pickReplyTarget();
        Logs.add("大肥鱼评论：本次目标 = " + (wantReply ? "回复别人的评论" : "评论视频")
                + "（面板设置 " + Config.commentTargetName() + "）");
        int forced = sForceTarget;
        sForceTarget = -1;
        if (forced == 1) {
            wantReply = true;
        } else if (forced == 0) {
            wantReply = false;
        }
        // 单向「只回复」模式下不允许降级成一级评论：
        // 用户设完发现还是评视频，会以为设置没生效。
        boolean replyOnly = wantReply
                && ("reply".equals(Config.commentTarget()) || forced == 1);
        if (wantReply) {
            // 跟随人设：让 AI 按性格挑要接哪一条，而不是永远点最上面那个「回复」。
            // 这是「人格驱动」最容易被看穿的地方 —— 真人只接自己看得上的话。
            if (Config.followPersona() && Config.aiReady() && attempt == 0) {
                final List<View> btns = new ArrayList<>();
                final List<String> quotes = new ArrayList<>();
                collectReplyTargets(root, btns, quotes, 6);
                if (quotes.size() >= 2) {
                    Logs.add("大肥鱼评论：按人设挑要接的评论（候选 " + quotes.size() + " 条）");
                    pickReplyByPersona(quotes, picked -> {
                        if (seq != sSeq.get() || activity.isFinishing()) {
                            abortComment(activity, "视频已切换，放弃这次回复");
                            return;
                        }
                        if (picked < 0) {
                            Logs.add("大肥鱼评论：人设这条都不想接，按默认顺序挑一条");
                        } else {
                            // 关键：AI 这一趟要 1~2 秒，期间列表可能已经重排，
                            // 之前手里那个 View 会失效（点了没反应，日志就是「人设没挑中」）。
                            // 所以按「原话文字」重新找一次按钮，而不是复用旧引用。
                            String want = quotes.get(picked);
                            List<View> freshButtons = new ArrayList<>();
                            List<String> freshQuotes = new ArrayList<>();
                            collectReplyTargets(root, freshButtons, freshQuotes, 6);
                            int at = freshQuotes.indexOf(want);
                            if (at < 0 && picked < freshButtons.size()) {
                                at = picked;
                            }
                            if (at >= 0 && touch(root, freshButtons.get(at))) {
                                String quoted = at < freshQuotes.size() ? freshQuotes.get(at) : want;
                                Logs.add("大肥鱼评论：人设挑了第 " + (at + 1) + " 条「"
                                        + shorten(quoted, 16) + "」");
                                replyThenInput(activity, text, quoted, seq);
                                return;
                            }
                            Logs.add("大肥鱼评论：人设挑的那条点不动，按默认顺序重试");
                        }
                        // 5 只是用来跳过上面的「人设挑」分支，后面的逻辑和正常重试一致
                        pickCommentTarget(activity, text, seq, 5);
                    });
                    return;
                }
            }
            View reply = findReplyButton(root);
            if (reply == null && attempt < 4) {
                // 评论区刚打开时列表还是一片空白：实测要 2~3 秒才铺满，
                // 只等一次根本不够，会白丢一次回复机会。
                HANDLER.postDelayed(() -> retryReply(activity, text, seq, attempt + 1, replyOnly),
                        800L);
                return;
            }
            if (reply != null) {
                String quoted = quotedTextOf(root, reply);
                if (sensitiveHit(quoted)) {
                    Logs.add("大肥鱼评论：这条评论涉及敏感话题，换下一条");
                    retryReply(activity, text, seq, Math.max(attempt, 4), replyOnly);
                    return;
                }
                if (touch(root, reply)) {
                    Logs.add("大肥鱼评论：" + (quoted.isEmpty()
                            ? "回复某条评论（没抠到原话，用通用语气）"
                            : "回复「" + shorten(quoted, 16) + "」"));
                    replyThenInput(activity, text, quoted, seq);
                    return;
                }
                Logs.add("大肥鱼评论：点了回复没响应，改用评视频");
            } else {
                Logs.add("大肥鱼评论：这屏没找到可回复的评论"
                        + (replyOnly ? "，这条跳过" : "，改评视频"));
            }
            if (replyOnly) {
                back(activity);
                HANDLER.postDelayed(FatFishHook::doScroll, 600L);
                return;
            }
        }
        Logs.add("大肥鱼评论：评论视频");
        waitForInput(activity, text, 0, seq);
    }

    /**
     * 等评论列表渲染出来后再找一次「回复」。
     *
     * <p>不重新掷概率：这一次已经决定要回复了，哪怕多等一秒也得把回复发出去，
     * 否则混合模式下会出现「明明抽中回复却发了一级评论」。
     */
    private static void retryReply(final Activity activity, final String text,
                                   final int seq, final int attempt, final boolean replyOnly) {
        if (seq != sSeq.get() || activity.isFinishing()) {
            abortComment(activity, "视频已切换，放弃这次回复");
            return;
        }
        View root = panelRoot(activity);
        View reply = root == null ? null : findReplyButton(root);
        if (reply == null && attempt < 5) {
            // 第 4 次还没找到：把评论列表往下滑一屏再找。
            // 首屏可能全是「作者置顶」「长评论」，按钮被挤到下面去了；
            // 只重试不滑动，永远找不到，于是「只回复」模式一条都发不出去。
            if (attempt == 4 && root != null && root.getHeight() > 0) {
                Logs.add("大肥鱼评论：回复模式首屏没找到「回复」，滑一屏再找");
                swipe(root, root.getHeight() * 0.72f,
                        root.getHeight() * 0.50f, 320L);
            }
            HANDLER.postDelayed(() -> retryReply(activity, text, seq, attempt + 1, replyOnly),
                    800L);
            return;
        }
        if (reply != null) {
            String quoted = quotedTextOf(root, reply);
            if (touch(root, reply)) {
                Logs.add("大肥鱼评论：" + (quoted.isEmpty()
                        ? "回复某条评论（没抠到原话，用通用语气）"
                        : "回复「" + shorten(quoted, 16) + "」"));
                replyThenInput(activity, text, quoted, seq);
                return;
            }
        }
        Logs.add("大肥鱼评论：这屏没找到可回复的评论"
                + (replyOnly ? "，这条跳过" : "，改评视频"));
        if (replyOnly) {
            back(activity);
            HANDLER.postDelayed(FatFishHook::doScroll, 600L);
            return;
        }
        Logs.add("大肥鱼评论：评论视频");
        waitForInput(activity, text, 0, seq);
    }

    /**
     * 回复的一条评论：先按需让 AI 针对原话重写，再去输字。
     *
     * <p>为什么不直接用视频评论的文案：那句是冲着视频写的，
     * 挂到别人楼层下面经常驴唇不对马嘴。
     * 所以这里单独问一次 AI，prompt 只带「被回复的那句话」；
     * AI 不通 / 没配 / 抠不到原话时，退回本地短句池 —— 短句虽然空，
     * 但至少不会说错内容。
     */
    private static void replyThenInput(final Activity activity, final String videoComment,
                                       final String quoted, final int seq) {
        boolean useAi = Config.replyAi() && Config.aiReady()
                && quoted != null && !quoted.isEmpty();
        if (!useAi) {
            waitForInput(activity, pickReplyText(quoted), 0, seq);
            return;
        }
        POOL.execute(() -> {
            String generated = null;
            try {
                String persona = Config.fatFishPersona();
                if (persona.isEmpty()) {
                    persona = DEFAULT_PERSONA;
                }
                generated = AiClient.chat(
                        Config.aiBase(), Config.aiKey(), Config.aiModel(),
                        persona, buildReplyAsk(quoted, videoComment), 0.85f, 12000, 500);
            } catch (Throwable ignored) {
            }
            String cleaned = cleanReply(generated);
            if (isFillerReply(cleaned)) {
                // 「哈哈哈确实」这种不如不发这条回复：改用冲着视频写的那句，
                // 至少跟内容有关；连那个都没有才用本地短句。
                if (cleaned != null && !cleaned.isEmpty()) {
                    Logs.add("大肥鱼评论：AI 只给了「" + cleaned + "」，太空了，换一句");
                }
                cleaned = videoComment != null && !videoComment.isEmpty()
                        ? videoComment : cleanReply(pickReplyText(quoted));
            }
            final String ready = cleaned.isEmpty() ? pickReplyText(quoted) : cleaned;
            if (!cleaned.isEmpty()) {
                Logs.add("大肥鱼评论：AI 想好回复「" + cleaned + "」");
            }
            HANDLER.post(() -> {
                if (seq != sSeq.get()) {
                    // 同样不能裸 return：收尾锁不放开，主循环就卡住了
                    abortComment(activity, "视频已切换，放弃这条回复");
                    return;
                }
                waitForInput(activity, ready, 0, seq);
            });
        });
    }

    /** 回复用的 prompt：只给被回复的那句话，避免模型顺着视频文案跑偏。 */
    private static String buildReplyAsk(String quoted, String videoComment) {
        StringBuilder ask = new StringBuilder(220);
        ask.append("有人在抖音视频下面评论了一句：\n「").append(quoted).append("」\n\n");
        if (videoComment != null && !videoComment.isEmpty()) {
            ask.append("（你自己看这条视频时的想法是：").append(videoComment).append("，别照搬）\n\n");
        }
        ask.append("按你的人设接一句回复他。\n");
        ask.append("要求：\n");
        ask.append("1. 15 字以内，口语，像随手打的，可以有情绪或调侃；\n");
        ask.append("2. 只针对他这句话接，不要复述他的话，不要客套，不要反问“在吗”；\n");
        // 「哈哈哈确实」「笑死」这类等于没说：挂在他楼层下面完全没有信息量，
        // 一眼就是机器人/水军。要求必须接住他话里的某个具体点。
        ask.append("3. 必须接住他那句话里的具体内容（他说的什么事、什么态度），"
                + "不许只回「哈哈」「确实」「笑死」「好的」这种没信息量的词；\n");
        ask.append("4. 不加引号、不带话题、不带 @、不带链接、不解释、不换行。\n");
        ask.append("只输出回复本身，不要 JSON、不要前缀、不要括号说明。");
        return ask.toString();
    }

    /**
     * 这句回复是不是「等于没说」。
     *
     * <p>模型很爱写「哈哈哈确实」，字数够、也不是敏感词，但挂到别人楼层下面
     * 一点信息都没有 —— 那正是「评论像机器人」的直接来源。
     * 命中就当没写出来，改用冲着视频写的那句（至少和内容是相关的）。
     */
    private static boolean isFillerReply(String reply) {
        if (reply == null) {
            return true;
        }
        String text = reply.replaceAll("[\\s，。,.!！?？~～、]", "");
        if (text.isEmpty()) {
            return true;
        }
        if (text.length() > 8) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if ("哈确笑死好了嗯对的吧是嘛啊呀哦行可以牛".indexOf(text.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }

    /** 把模型返回的回复收拾成一条能直接发出去的短句。 */
    private static String cleanReply(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.replaceAll("[\\r\\n]+", " ").trim();
        text = text.replaceAll("^[\"'「『]+|[\"'」』]+$", "").trim();
        if (text.startsWith("回复")) {
            text = text.substring(2).replaceFirst("^[\\s:：]+", "");
        }
        if (text.contains("http") || text.contains("#") || text.contains("@")
                || text.contains("JSON") || text.contains("{")) {
            return "";
        }
        if (text.length() > 20) {
            text = text.substring(0, 20);
        }
        // 评论也是「随口一句」：句号、感叹号收尾一眼是作文，
        // 真人打字很少带；emoji 之外的书面标点一并收掉。
        text = text.replace("！", "，").replace("!", "，");
        text = text.replaceAll("[。！!，,、\\s]+$", "");
        text = text.replaceAll("[，,]{2,}", "，");
        return text.length() < 2 ? "" : text;
    }

    /** 本地回复池：AI 不可用时的兜底，短、通用、不指向具体内容。 */
    private static final String[] REPLIES = {
            "哈哈哈确实", "这话没毛病", "同感", "笑死我了", "你说得对",
            "我也这么觉得", "有点道理", "哥们懂行", "太真实了", "绝了",
            "哈哈懂了", "还真让你说着了",
    };

    private static String pickReplyText(String quoted) {
        List<String> recent = recentComments();
        for (int i = 0; i < 8; i++) {
            String candidate = REPLIES[(int) (Math.random() * REPLIES.length)];
            if (!recent.contains(candidate)) {
                return candidate;
            }
        }
        return "哈哈哈确实";
    }

    /**
     * 随机挑一个「回复」按钮。
     *
     * <p>只认文字完全等于「回复」的，避免把正文里带「回复」两个字的评论当成按钮。
     * 三个过滤条件，都是为了「别老回同一条」：
     * <ul>
     *   <li>按 Y 排序，跳过最上面 {@code replySkipTop} 条（置顶 / 热评，老被回反而显眼）；</li>
     *   <li>同一行里重复的实例（外层容器 + 内层文字）只留一个；</li>
     *   <li>必须在屏幕可见区域内，且不在顶部标题栏。</li>
     * </ul>
     */
    /**
     * 收集这一屏「能接的评论」：回复按钮 + 它所属评论的正文。
     *
     * <p>只给 AI 正文，不给用户名 —— 昵称里带情绪/立场的东西太多，
     * 容易把人设带跑，也容易被当成在评价具体的人。
     */
    private static void collectReplyTargets(View root, List<View> outButtons,
                                            List<String> outQuotes, int max) {
        if (root == null) {
            return;
        }
        List<View> all = new ArrayList<>();
        collectReplyCandidates(root, all, 0);
        if (all.isEmpty()) {
            return;
        }
        int[] ys = new int[all.size()];
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            int[] at = new int[2];
            all.get(i).getLocationOnScreen(at);
            ys[i] = at[1];
            order.add(i);
        }
        order.sort((a, b) -> Integer.compare(ys[a], ys[b]));
        int lastY = Integer.MIN_VALUE;
        for (int idx : order) {
            // 同一行里外层容器和内层文字各命中一次，只留一个
            if (lastY != Integer.MIN_VALUE && ys[idx] - lastY < dp(root, 8)) {
                continue;
            }
            lastY = ys[idx];
            View btn = all.get(idx);
            String quoted = quotedTextOf(root, btn);
            if (quoted == null || quoted.isEmpty() || sensitiveHit(quoted)) {
                continue;
            }
            outButtons.add(btn);
            outQuotes.add(quoted);
            if (outQuotes.size() >= max) {
                break;
            }
        }
    }

    /**
     * 让 AI 按人设挑一条要接的评论。
     *
     * @param cb 回调在主线程：选中的下标；-1 = 都不想接
     */
    private static void pickReplyByPersona(final List<String> quotes,
                                           final java.util.function.IntConsumer cb) {
        POOL.execute(() -> {
            int picked = -1;
            try {
                String persona = Config.fatFishPersona();
                if (persona.isEmpty()) {
                    persona = DEFAULT_PERSONA;
                }
                StringBuilder ask = new StringBuilder(280);
                ask.append("这条视频的评论区里有下面几条，按你的性格挑一条你最想接的：\n");
                for (int i = 0; i < quotes.size(); i++) {
                    ask.append(i + 1).append(". ").append(quotes.get(i)).append('\n');
                }
                ask.append("\n只输出一个数字：想接第几条就写几；一条都不想接就写 0。");
                ask.append("不要解释、不要标点、不要多余的字。");
                String reply = AiClient.chat(
                        Config.aiBase(), Config.aiKey(), Config.aiModel(),
                        persona, ask.toString(), 0.85f, 12000, 16);
                if (reply != null) {
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("\\d+").matcher(reply);
                    if (m.find()) {
                        int n = Integer.parseInt(m.group());
                        picked = (n >= 1 && n <= quotes.size()) ? n - 1 : -1;
                    }
                }
            } catch (Throwable ignored) {
            }
            final int result = picked;
            HANDLER.post(() -> cb.accept(result));
        });
    }

    private static View findReplyButton(View root) {
        List<View> buttons = new ArrayList<>();
        collectReplyCandidates(root, buttons, 0);
        if (buttons.isEmpty()) {
            return null;
        }
        int[] rootAt = new int[2];
        root.getLocationOnScreen(rootAt);
        int rootHeight = Math.max(1, root.getHeight());

        // 按 Y 排，并去掉同一行里重复的实例
        List<View> rows = new ArrayList<>();
        int[] ys = new int[buttons.size()];
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < buttons.size(); i++) {
            int[] at = new int[2];
            buttons.get(i).getLocationOnScreen(at);
            ys[i] = at[1];
            order.add(i);
        }
        order.sort((a, b) -> Integer.compare(ys[a], ys[b]));
        int lastY = Integer.MIN_VALUE;
        boolean first = true;
        for (int index : order) {
            // 同一行里外层容器和内层文字会各命中一次，只留一个
            if (!first && ys[index] - lastY < dp(root, 8)) {
                continue;
            }
            first = false;
            lastY = ys[index];
            View item = buttons.get(index);
            int relY = ys[index] - rootAt[1];
            if (relY < rootHeight * 0.10f) {
                // 顶部「N条评论」标题栏里通常没有回复按钮，这里只是兜底
                continue;
            }
            rows.add(item);
        }
        if (rows.isEmpty()) {
            rows.addAll(buttons);
        }

        int skip = Math.min(Config.replySkipTop(), Math.max(0, rows.size() - 1));
        if (rows.size() <= skip) {
            skip = 0;
        }
        int from = skip;
        int index = from + (int) (Math.random() * (rows.size() - from));
        return rows.get(index);
    }

    /**
     * 从「回复」按钮往上找它所属的评论卡片，抠出评论正文。
     *
     * <p>抖音的评论卡片结构是：容器 → [头像, 昵称, 正文, 时间/回复/赞]。
     * 一路往上爬，每层收集 TextView，挑「最宽的那条」——
     * 不能只按字数挑：昵称经常比「哈哈哈」长，文字长度会挑错人。
     * 正文一定是卡片里横向铺得最开的文本，所以这里按控件宽度打分，长度只做平手时比较。
     *
     * <p>爬到容器高度接近半屏就停 —— 再往上就是整个评论列表，会串到别人的评论。
     */
    private static String quotedTextOf(View root, View replyView) {
        if (replyView == null) {
            return "";
        }
        int screenH = root == null ? 0 : root.getHeight();
        TextView best = null;
        int bestWidth = -1;
        int bestLen = 0;
        boolean foundAtLevel = false;
        View node = replyView;
        for (int depth = 0; depth < 6 && node != null; depth++) {
            android.view.ViewParent parent = node.getParent();
            if (!(parent instanceof View)) {
                break;
            }
            View container = (View) parent;
            if (screenH > 0 && container.getHeight() > screenH * 0.35f) {
                break;
            }
            List<View> texts = new ArrayList<>();
            collectPlainText(container, texts, 0);
            boolean levelHit = false;
            for (View v : texts) {
                if (!(v instanceof TextView)) {
                    continue;
                }
                CharSequence cs = ((TextView) v).getText();
                String text = cs == null ? "" : cs.toString().trim();
                if (!looksLikeCommentBody(text)) {
                    continue;
                }
                levelHit = true;
                int width = v.getWidth();
                if (width > bestWidth || (width == bestWidth && text.length() > bestLen)) {
                    bestWidth = width;
                    bestLen = text.length();
                    best = (TextView) v;
                }
            }
            if (levelHit) {
                foundAtLevel = true;
            }
            // 拿到「铺满卡片宽度」的正文就不用再往上爬了；
            // 只有短评（几个字）时才多爬一层，避免把昵称当成正文。
            if (foundAtLevel && best != null && bestWidth >= (screenH > 0 ? root.getWidth() * 0.30f : 300)) {
                break;
            }
            node = container;
        }
        if (best == null) {
            return "";
        }
        CharSequence cs = best.getText();
        String text = cs == null ? "" : cs.toString().trim();
        return shorten(text, 60);
    }

    private static void collectPlainText(View node, List<View> out, int depth) {
        if (node == null || depth > 36 || out.size() >= 24 || !node.isShown()) {
            return;
        }
        if (node instanceof TextView) {
            out.add(node);
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectPlainText(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** 判断一段文字是不是评论正文（排掉按钮、时间、数量、昵称常见形态）。 */
    private static boolean looksLikeCommentBody(String text) {
        if (text == null || text.length() < 2 || text.length() > 120) {
            return false;
        }
        String[] noise = {"回复", "作者", "置顶", "展开", "收起", "分享", "举报",
                "赞", "点赞", "删除", "复制", "翻译", "查看", "更多", "条评论",
                "说点什么", "留下你的", "善语", "刚刚", "分钟前", "小时前",
                "天前", "前", "关注", "已关注", "朋友", "互关"};
        for (String word : noise) {
            if (text.equals(word)) {
                return false;
            }
        }
        // 纯数字/纯符号（点赞数、楼层号、时间）
        if (text.matches("[\\d\\s.,万wW+]+")) {
            return false;
        }
        if (text.startsWith("回复@") || text.startsWith("回复 @")) {
            return false;
        }
        // 昵称常带 @，正文里一般不会以 @ 开头
        if (text.startsWith("@")) {
            return false;
        }
        return true;
    }

    /**
     * 收集「回复」按钮。
     *
     * <p>三个来源都认，因为不同版本的评论卡片写法不一样：
     * 文字正好是「回复」的 TextView、文字很短且带「回复」的（如「回复他」），
     * 以及只有 contentDescription 没有文字的图标按钮。
     * 「回复 @某某」这种不算 —— 那是已经发出去的回复内容，不是按钮。
     */
    private static void collectReplyCandidates(View node, List<View> out, int depth) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 30 || !node.isShown()) {
            return;
        }
        boolean hit = false;
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            String t = cs == null ? "" : cs.toString().trim();
            hit = "回复".equals(t) || (t.length() <= 4 && t.contains("回复"));
        }
        if (!hit) {
            CharSequence cd = node.getContentDescription();
            String d = cd == null ? "" : cd.toString().trim();
            hit = "回复".equals(d) || "回复评论".equals(d);
        }
        if (hit && onScreen(node)) {
            out.add(node);
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectReplyCandidates(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void collectExactText(View node, String word, List<View> out, int depth) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 30 || !node.isShown()) {
            return;
        }
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null && cs.toString().trim().equals(word) && onScreen(node)) {
                out.add(node);
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectExactText(group.getChildAt(i), word, out, depth + 1);
            }
        }
    }

    /**
     * 找评论面板底部那条输入栏。
     *
     * <p>判据：贴着面板底部、横跨大半屏宽、高度像一条输入框。
     * 比写死坐标稳，面板高度一变也不会点歪。
     */
    private static View findBottomBar(View root) {
        if (root == null || root.getWidth() <= 0 || root.getHeight() <= 0) {
            return null;
        }
        int[] rootAt = new int[2];
        root.getLocationOnScreen(rootAt);
        List<View> found = new ArrayList<>();
        collectBottomBar(root, rootAt, root.getWidth(), root.getHeight(), found, 0);
        return found.isEmpty() ? null : found.get(0);
    }

    private static void collectBottomBar(View node, int[] rootAt, int width, int height,
                                         List<View> out, int depth) {
        if (node == null || depth > MAX_DEPTH || !node.isShown()) {
            return;
        }
        int[] at = new int[2];
        node.getLocationOnScreen(at);
        int relY = at[1] - rootAt[1];
        int w = node.getWidth();
        int h = node.getHeight();
        boolean nearBottom = relY > height * 0.80;
        boolean barLike = w > width * 0.55 && h > 30 && h < height * 0.14;
        if (nearBottom && barLike) {
            // 越靠下的越可能是输入栏
            out.add(node);
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                collectBottomBar(group.getChildAt(i), rootAt, width, height, out, depth + 1);
            }
        }
    }

    /** 模拟一次滑动（DOWN → 多次 MOVE → UP）。 */
    private static void swipe(View root, float fromY, float toY, long duration) {
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        float x = root.getWidth() * 0.5f;
        float startY = fromY - at[1];
        float endY = toY - at[1];

        long now = android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent down = android.view.MotionEvent.obtain(
                now, now, android.view.MotionEvent.ACTION_DOWN, x, startY, 0);
        root.dispatchTouchEvent(down);
        down.recycle();

        int steps = 8;
        for (int i = 1; i <= steps; i++) {
            long time = now + duration * i / steps;
            float y = startY + (endY - startY) * i / steps;
            android.view.MotionEvent move = android.view.MotionEvent.obtain(
                    now, time, android.view.MotionEvent.ACTION_MOVE, x, y, 0);
            root.dispatchTouchEvent(move);
            move.recycle();
        }

        android.view.MotionEvent up = android.view.MotionEvent.obtain(
                now, now + duration, android.view.MotionEvent.ACTION_UP, x, endY, 0);
        root.dispatchTouchEvent(up);
        up.recycle();
    }

    private static void waitForInput(final Activity activity, final String text,
                                     final int attempt, final int seq) {
        if (activity.isFinishing()) {
            abortComment(activity, "页面已关闭，放弃这条");
            return;
        }
        if (seq != sSeq.get()) {
            abortComment(activity, "视频已切换，放弃输入");
            return;
        }
        View decor = panelRoot(activity);
        android.widget.EditText input = findEditText(decor);
        if (input == null) {
            // 评论面板底部的「说点什么」是个假输入框（TextView），
            // 得先点它才会拉起真正的 EditText 和键盘。
            // 只试两次，避免在已经激活的情况下反复点导致收起键盘。
            // 底部输入栏是自绘的，View 树里既没有 EditText 也没有提示文字，
            // 只能用位置点：它在评论面板底部，横向偏左。
            if (attempt == 2) {
                View root = panelRoot(activity);
                if (root != null && root.getWidth() > 0) {
                    // 先按控件找输入栏，找不到才退回比例坐标。
                    // 比例坐标绝不能写死成 0.94：带手势条的机器上会点进导航区，
                    // 20:9 长屏上会落到评论列表里（一点就变成"回复某人"），
                    // 折叠屏展开后更是完全对不上。
                    View bar = findBottomBar(root);
                    boolean ok;
                    String how;
                    if (bar != null) {
                        int[] at = new int[2];
                        bar.getLocationOnScreen(at);
                        ok = touchAt(root, root.getWidth() * 0.28f,
                                at[1] + bar.getHeight() / 2f);
                        how = "按输入栏";
                    } else {
                        ok = touchAt(root, root.getWidth() * 0.28f,
                                root.getHeight() * 0.90f);
                        how = "按比例";
                    }
                    Logs.add("大肥鱼评论：点底部输入栏[" + how + "] " + (ok ? "已发" : "失败"));
                }
            }
            if (attempt == 1 || attempt == 3) {
                View hint = findByTextLoose(decor,
                        new String[]{"说点什么", "留下你的", "写评论", "善语", "善语结善缘",
                                "发条评论", "说说你的感受"});
                if (hint != null) {
                    // 和右侧图标同理：这类"假输入框"的点击监听常挂在父容器上，
                    // performClick() 返回 true 但什么都不发生。派发真实触摸才靠得住。
                    boolean tapped = touch(decor, hint);
                    Logs.add("大肥鱼评论：" + (tapped ? "已点开输入框" : "点输入框失败"));
                }
            }
            if (attempt >= 14) {
                Logs.add("大肥鱼评论：没等到输入框，放弃这条（面板结构可能又变了）");
                back(activity);
                HANDLER.postDelayed(FatFishHook::doScroll, 600L);
                return;
            }
            HANDLER.postDelayed(() -> waitForInput(activity, text, attempt + 1, seq), 450L);
            return;
        }
        // 先看这个视频是不是根本不让评论。
        //
        // 截图实证：有的视频输入框是灰的，hint 写着「作者仅允许互相关注的人评论」。
        // 这种情况下字既写不进去、发送键也永远不亮，以前会一直重试到 14 次，
        // 最后「字写不进输入框」，白等十几秒还占着翻页锁。
        // 认出这种就立刻收面板跳过，把时间留给下一条能评的。
        String lock = commentLockedReason(input);
        if (lock != null) {
            Logs.add("大肥鱼评论：这个视频不让评论（" + lock + "），跳过");
            finishCommentPanel(activity);
            return;
        }
        if (inputProbe < 2) {
            inputProbe++;
            Logs.add("大肥鱼评论诊断：输入框候选 " + dumpEditTexts(decor, 0));
        }
        if (seq != sSeq.get()) {
            Logs.add("大肥鱼评论：视频已切换，放弃输入");
            back(activity);
            HANDLER.postDelayed(FatFishHook::doScroll, 600L);
            return;
        }
        if (!enterText(activity, input, text)) {
            // 再试一次：@编辑器换实例时第一次写经常白写
            android.widget.EditText again = findEditText(panelRoot(activity));
            if (again == null || !enterText(activity, again, text)) {
                Logs.add("大肥鱼评论：字写不进输入框，放弃「" + text + "」");
                clearDraft(panelRoot(activity));
                finishCommentPanel(activity);
                return;
            }
        }

        // 打完字就发，别拖。
        //
        // 这里原本等 1.5 秒「像人扫一眼」，但抖音的评论框在键盘弹起、
        // 面板重新布局时会把内容重建一遍 —— 实测字在写进去后不到 1.5 秒
        // 就被清空，于是每次都在这一步判「不是我们的字」然后放弃。
        // 现在只留 250ms（够一帧重绘），发现被清了就再写一次，然后立刻发。
        HANDLER.postDelayed(() -> {
            View root = panelRoot(activity);
            if (!hasOurText(root, text)) {
                android.widget.EditText again = findEditText(panelRoot(activity));
                if (again != null && enterText(activity, again, text)
                        && hasOurText(panelRoot(activity), text)) {
                    Logs.add("大肥鱼评论：字被面板重建清掉了，已重写");
                    attemptSend(activity, text, 0);
                    return;
                }
                Logs.add("大肥鱼评论：输入框里不是我们的字，放弃「" + text + "」");
                clearDraft(root);
                finishCommentPanel(activity);
                return;
            }
            attemptSend(activity, text, 0);
        }, 250L);
    }

    /**
     * 这个输入框是不是「不让评论」。
     *
     * <p>只认明确的限制文案，不要用「仅」「关注」这种单字模糊匹配 ——
     * 正常 hint（有什么想法、说点什么）里不含这些，但别的版本可能会带表情或提示，
     * 宁可漏判，也不能把能评的视频误判成不能评。
     *
     * @return 不能评论的原因；能评论返回 null
     */
    private static String commentLockedReason(android.widget.EditText input) {
        if (input == null) {
            return null;
        }
        try {
            if (!input.isEnabled()) {
                return "输入框被禁用";
            }
            CharSequence cs = input.getHint();
            String hint = cs == null ? "" : cs.toString();
            if (hint.contains("仅允许") || hint.contains("互相关注")
                    || hint.contains("关闭了评论") || hint.contains("不支持评论")
                    || hint.contains("无法评论") || hint.contains("评论已关闭")) {
                return hint;
            }
            // 有些版本不换 hint，而是把发送键藏掉；输入框能写但发不出去
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 把文字写进评论输入框。
     *
     * <p>以前只有一句 {@code input.setText(text)}。抖音这个输入框是自绘的：
     * setText 能改到 getText()，但界面不刷新、发送键也不点亮，
     * 表现就是「评论区打开了、输入框是空的、一个字都没有」。
     *
     * <p>改成像输入法那样写：commitText 走 InputConnection，
     * 会正常触发 TextWatcher 和重绘；不行再退回 setText + 补一次按键事件。
     * 每一步都回读校验，写不进去就直接放弃，绝不发空评论。
     */
    private static boolean enterText(Activity activity, android.widget.EditText input, String text) {
        if (input == null || text == null || text.isEmpty()) {
            return false;
        }
        String head = text.length() > 4 ? text.substring(0, 4) : text;
        // 抖音的评论框是 CommentMentionEditText：面板打开时它已经在屏幕上，
        // 但焦点是 false（真人会点一下它才进入编辑态）。
        // 不点它只调 setText，字进得去 getText()、屏幕上不显示，
        // 「发送」也不亮 —— 一直是「输入框空着、发不出去」。
        if (!input.hasFocus()) {
            View root = panelRoot(activity);
            if (root != null) {
                int[] at = new int[2];
                input.getLocationOnScreen(at);
                touchAt(root, at[0] + input.getWidth() / 2f,
                        at[1] + input.getHeight() / 2f);
            }
            input.requestFocusFromTouch();
            // 点下去之后抖音会把这条「占位输入栏」换成真正的编辑器，
            // 输入框实例会被重建。等它出来、并且真的拿到焦点，再写字；
            // 否则写进的是马上要被销毁的那个实例，屏幕上什么都不剩。
            android.widget.EditText active = null;
            // 4×200ms：换实例一般半秒内就完成，等 2 秒只会把主线程焊住
            for (int i = 0; i < 4; i++) {
                android.os.SystemClock.sleep(200L);
                android.widget.EditText now = findEditText(panelRoot(activity));
                if (now == null) {
                    continue;
                }
                if (now.hasFocus()) {
                    active = now;
                    break;
                }
                active = now;       // 兜底：实在等不到焦点，就用最后这个实例
            }
            if (active != null) {
                input = active;
                active.requestFocusFromTouch();
                active.requestFocus();
            }
            showKeyboard(activity, input);
            // 键盘弹起会让面板重新布局，等它稳下来再写字。
            // 300ms 足够一帧重绘；原来 650ms，和上面的等待叠起来容易触发 ANR。
            android.os.SystemClock.sleep(320L);
        }
        showKeyboard(activity, input);
        // 连写两次：第一次多半只是 @ 编辑器换实例前的那一下，第二次才落到活的上面
        for (int round = 0; round < 2; round++) {
            if (writeOnce(activity, input, text) && hasText(input, head)) {
                // 停一下再看一眼：换实例时字会被清掉，只有停住还在才算真进去了
                android.os.SystemClock.sleep(180L);
                android.widget.EditText now = findEditText(panelRoot(activity));
                if (now == null) {
                    return true;
                }
                if (hasText(now, head)) {
                    return true;
                }
                input = now;
            }
        }
        Logs.add("大肥鱼评论：输入框不接收文字 类=" + input.getClass().getSimpleName()
                + " hint=" + input.getHint() + " 读出=" + safeText(input));
        return false;
    }

    /** 写一次：输入法通道优先，其次 setText，最后逐字 append。 */
    private static boolean writeOnce(Activity activity, android.widget.EditText input, String text) {
        String head = text.length() > 4 ? text.substring(0, 4) : text;
        try {
            android.view.inputmethod.EditorInfo info = new android.view.inputmethod.EditorInfo();
            android.view.inputmethod.InputConnection ic = input.onCreateInputConnection(info);
            if (ic != null) {
                ic.beginBatchEdit();
                ic.commitText(text, 1);
                ic.endBatchEdit();
                if (hasText(input, head)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            input.setText(text);
            input.setSelection(input.getText().length());
            if (hasText(input, head)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            input.setText("");
            for (int i = 0; i < text.length(); i++) {
                input.append(String.valueOf(text.charAt(i)));
            }
            return hasText(input, head);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasText(android.widget.EditText input, String head) {
        try {
            CharSequence now = input.getText();
            return now != null && now.toString().contains(head);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String safeText(android.widget.EditText input) {
        try {
            CharSequence now = input.getText();
            String v = now == null ? "" : now.toString();
            return v.length() > 20 ? v.substring(0, 20) : v;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 输入框候选只打两次，够看清结构就行 */
    private static int inputProbe;

    /** 把所有 EditText 的类名、提示、位置打出来：认错框时一眼能看出来。 */
    private static String dumpEditTexts(View root, int depth) {
        List<View> all = new ArrayList<>();
        collectEditTexts(root, 0, all);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (View v : all) {
            if (n++ >= 6) {
                break;
            }
            android.widget.EditText et = (android.widget.EditText) v;
            int[] at = new int[2];
            v.getLocationOnScreen(at);
            sb.append('[').append(v.getClass().getSimpleName())
              .append(" hint=").append(et.getHint())
              .append(" y=").append(at[1]).append('-').append(at[1] + v.getHeight())
              .append(" 可见=").append(onScreen(v))
              .append(" 焦点=").append(v.hasFocus())
              .append("] ");
        }
        return sb.length() == 0 ? "一个都没有" : sb.toString();
    }

    /** 弹出软键盘（失败也不影响后续，只是发送键可能是灰的）。 */
    private static void showKeyboard(Activity activity, View input) {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) activity
                            .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 点发送，并且**验证**。
     *
     * <p>三步都踩过坑：
     * <ol>
     *   <li>「发送」是个 TextView（id=e1m），clickable=false、点击监听挂在父容器上，
     *       performClick() 永远返回 false —— 必须派发真实触摸；</li>
     *   <li>它还是灰的（enabled=false）：抖音只在软键盘弹出、真正处于输入态时才点亮。
     *       这时改走输入法的「发送」动作，绕过按钮状态；</li>
     *   <li>光看「点了」不算数，点完要回读输入框，字没了才算发出去；
     *       失败要把草稿清掉，否则下一句会跟它拼在一起发出去。</li>
     * </ol>
     */
    private static void attemptSend(final Activity activity, final String text, final int attempt) {
        View root = panelRoot(activity);
        if (root == null || activity.isFinishing()) {
            HANDLER.postDelayed(FatFishHook::doScroll, 400L);
            return;
        }
        if (attempt >= 3) {
            Logs.add("大肥鱼评论：三招都没发出去，放弃「" + text + "」（已清草稿）");
            clearDraft(root);
            finishCommentPanel(activity);
            return;
        }
        boolean acted;
        if (attempt == 0) {
            View send = findSendButton(root);
            if (send == null) {
                acted = false;
                Logs.add("大肥鱼评论：没找到发送键，换输入法动作");
            } else {
                if (!enabledUp(send)) {
                    // 灰的也点亮它：抖音只在键盘输入态才启用这个按钮，
                    // 我们是程序写入，它一直是灰的。启用状态只是它的 UI 门闩，
                    // 真正的点击处理挂在父容器上，点亮之后按下去一样会走发送逻辑。
                    forceEnable(send);
                    Logs.add("大肥鱼评论：发送键是灰的，已强制点亮再点");
                }
                acted = touch(root, send);
            }
        } else if (attempt == 1) {
            acted = imeSend(root);
            Logs.add("大肥鱼评论：第 2 招，走输入法发送动作" + (acted ? "" : "（失败）"));
        } else {
            acted = enterKey(root);
            Logs.add("大肥鱼评论：第 3 招，直接派发回车" + (acted ? "" : "（失败）"));
        }
        if (!acted) {
            final int next = attempt + 1;
            HANDLER.postDelayed(() -> attemptSend(activity, text, next), 500L);
            return;
        }
        // 每一招之后都回读输入框：清空了才算真的发出去
        final int made = attempt;
        HANDLER.postDelayed(() -> {
            View now = panelRoot(activity);
            if (!hasOurText(now, text)) {
                sCommented++;
                bumpCommentCount();
                rememberComment(text);
                Logs.add("大肥鱼评论：已发送「" + text + "」（第 " + (made + 1) + " 招）");
                finishCommentPanel(activity);
                return;
            }
            Logs.add("大肥鱼评论：第 " + (made + 1) + " 招没发出去，换下一招");
            attemptSend(activity, text, made + 1);
        }, 900L);
    }

    /** 把控件连同它上面两层的 enabled 打开（灰按钮点不动的常见原因）。 */
    private static void forceEnable(View view) {
        View current = view;
        for (int i = 0; i < 3 && current != null; i++) {
            try {
                if (!current.isEnabled()) {
                    current.setEnabled(true);
                }
            } catch (Throwable ignored) {
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
    }

    /** 直接给输入框派发回车：配了 actionSend 的输入框收到回车就会发送。 */
    private static boolean enterKey(View root) {
        View box = findEditText(root);
        if (!(box instanceof android.widget.EditText)) {
            return false;
        }
        try {
            android.widget.EditText input = (android.widget.EditText) box;
            long now = android.os.SystemClock.uptimeMillis();
            input.dispatchKeyEvent(new android.view.KeyEvent(now, now,
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0));
            input.dispatchKeyEvent(new android.view.KeyEvent(now, now + 20,
                    android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 走输入法的「发送」动作。
     *
     * <p>抖音的评论输入框配了 actionSend，键盘回车就是发送。
     * 按钮灰着的时候这条能绕过去 —— 相当于用户按了键盘上的发送键。
     */
    private static boolean imeSend(View root) {
        View box = findEditText(root);
        if (!(box instanceof android.widget.EditText)) {
            return false;
        }
        android.widget.EditText input = (android.widget.EditText) box;
        try {
            int action = input.getImeOptions()
                    & android.view.inputmethod.EditorInfo.IME_MASK_ACTION;
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_NONE
                    || action == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED) {
                action = android.view.inputmethod.EditorInfo.IME_ACTION_SEND;
            }
            input.onEditorAction(action);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 找评论面板的「发送」——候选打分，不是「第一个命中」。
     *
     * <p>为什么必须打分：
     * <ul>
     *   <li>「发送」在不同版本里是 TextView / 图标 / 只有描述，写法每次都变；</li>
     *   <li>输入框为空时它是灰的（enabled=false），点下去毫无反应；</li>
     *   <li>页面上还有「发送给朋友」「发布」这类同名字样，抓到就发错了。</li>
     * </ul>
     * 所以把候选全收上来，按「是否可用 / 是否和输入框同一行 / 是否在输入框右边 / 文字是否正好是发送」
     * 打分，取最高分的那一个。分数不够就返回 null，宁可不发也不乱点。
     */
    private static View findSendButton(View root) {
        if (root == null) {
            return null;
        }
        List<View> candidates = new ArrayList<>();
        collectSendCandidates(root, 0, candidates);
        if (candidates.isEmpty()) {
            Logs.add("大肥鱼评论诊断：整棵树里没有「发送/发布」字样的控件");
            return null;
        }
        // 诊断：把所有候选的现场状况打出来（机型/版本差异全靠这几行定位）
        StringBuilder sb = new StringBuilder();
        for (View v : candidates) {
            int[] a = new int[2];
            v.getLocationOnScreen(a);
            sb.append("\n  ").append(v.getClass().getSimpleName())
                    .append(" en=").append(v.isEnabled())
                    .append(" clk=").append(v.isClickable())
                    .append(" ").append(v.getWidth()).append("x").append(v.getHeight())
                    .append(" @").append(a[0]).append(",").append(a[1]);
        }
        Logs.add("大肥鱼评论诊断：发送候选 " + candidates.size() + " 个" + sb);
        // 以输入框为锚：发送键和它在同一行、在它右边
        int boxCenterY = -1;
        int boxLeft = -1;
        int boxHeight = 0;
        View box = findEditText(root);
        if (box != null) {
            int[] at = new int[2];
            box.getLocationOnScreen(at);
            boxCenterY = at[1] + box.getHeight() / 2;
            boxLeft = at[0];
            boxHeight = box.getHeight();
        }
        int rowTolerance = Math.max(boxHeight, dp(root, 60));
        View best = null;
        int bestScore = Integer.MIN_VALUE;
        for (View v : candidates) {
            int[] at = new int[2];
            v.getLocationOnScreen(at);
            int centerY = at[1] + v.getHeight() / 2;
            int score = 0;
            // 可用性权重最高：灰的点不动，点了也没用
            score += enabledUp(v) ? 6 : -4;
            if (boxCenterY >= 0) {
                int dy = Math.abs(centerY - boxCenterY);
                if (dy <= rowTolerance) {
                    score += 5;
                } else if (dy <= dp(root, 180)) {
                    score += 1;
                } else {
                    score -= 3;
                }
                if (boxLeft >= 0 && at[0] >= boxLeft) {
                    score += 2;
                }
            }
            String text = v instanceof TextView ? String.valueOf(((TextView) v).getText()).trim() : "";
            if ("发送".equals(text)) {
                score += 2;
            }
            if (score > bestScore) {
                bestScore = score;
                best = v;
            }
        }
        // 分数 <= 0 说明它们都又远又灰，不猜了
        return bestScore > 0 ? best : null;
    }

    /**
     * 收集「像发送键」的控件。
     *
     * <p>返回控件本身而不是它的可点父容器：父容器往往是一整条输入栏，
     * 点它的中心会落进输入框里，字没发出去还把光标点乱了。
     * 真正的点击由 {@link #touch} 在控件中心派发，会自己冒泡到父容器。
     */
    private static void collectSendCandidates(View node, int depth, List<View> out) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 12 || !node.isShown()) {
            return;
        }
        String text = node instanceof TextView ? String.valueOf(((TextView) node).getText()).trim() : "";
        CharSequence cd = node.getContentDescription();
        String desc = cd == null ? "" : cd.toString().trim();
        boolean named = "发送".equals(text) || "发布".equals(text)
                || "发送".equals(desc) || "发布".equals(desc);
        if (named) {
            out.add(node);
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectSendCandidates(group.getChildAt(i), depth + 1, out);
            }
        }
    }

    /** 自己或往上三层里有一个 enabled 就算可用（抖音常把 enabled 挂在父容器上）。 */
    private static boolean enabledUp(View view) {
        View current = view;
        for (int i = 0; i < 3 && current != null; i++) {
            if (current.isEnabled()) {
                return true;
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /** 输入框里现在是不是我们刚打进去的那句话（防止被表情/联想吞掉）。 */
    private static boolean hasOurText(View root, String text) {
        View box = findEditText(root);
        if (!(box instanceof android.widget.EditText)) {
            return true;    // 找不到输入框就不拦，交给后面的按钮判定
        }
        CharSequence now = ((android.widget.EditText) box).getText();
        return now != null && now.toString().trim().equals(text.trim());
    }

    /** 评论没发出去时把草稿清掉，别让下一句话和它拼在一起。 */
    private static void clearDraft(View root) {
        View box = findEditText(root);
        if (box instanceof android.widget.EditText) {
            try {
                ((android.widget.EditText) box).setText("");
            } catch (Throwable ignored) {
            }
        }
    }

    /** 发完收盘：等面板自己收起，还在就按返回，然后继续翻页。 */
    private static void finishCommentPanel(final Activity activity) {
        // 面板收完再放开翻页锁，否则「按返回 → 立刻翻页」会撞在一起。
        // 同样带代数：这 1.5 秒里要是已经开始下一条，不能被它放开。
        final int gen = sCommentGen;
        HANDLER.postDelayed(() -> {
            if (gen == sCommentGen) {
                sCommentBusy = false;
            }
        }, 1500L);
        closePanelStep(activity, 0);
    }

    /**
     * 收盘一步。
     *
     * <p>原来认「条评论」这句文案来决定要不要按返回 —— 但这句在现版本里是
     * 「评论 6」「共 6 条评论」，换个版本又变一次，永远认不全。
     * 结果就是：评论发出去了，面板却一直挂着，下一条评论直接找不到入口。
     *
     * <p>改成认「底部那个输入框还在不在」——面板开着就一定有它，关了就一定没有。
     * 也不排除第一次返回只收起键盘，所以最多按两次，每次之前都重新确认面板还在。
     */
    private static void closePanelStep(final Activity activity, final int step) {
        HANDLER.postDelayed(() -> {
            if (activity == null || activity.isFinishing()) {
                HANDLER.postDelayed(FatFishHook::doScroll, 300L);
                return;
            }
            boolean panelOpen = commentPanelOpenAny(activity);
            if (panelOpen && step < 2) {
                back(activity);
                Logs.add("大肥鱼评论：输入框还在，按返回收盘（第 " + (step + 1) + " 次）");
                closePanelStep(activity, step + 1);
                return;
            }
            if (panelOpen) {
                // 两次都没关掉就别再按了：继续按会把视频页甚至 App 退掉
                Logs.error("大肥鱼评论：评论区没关掉，先不动，等下一次机会");
            }
            HANDLER.postDelayed(FatFishHook::doScroll, 600L);
        }, step == 0 ? 1200L : 700L);
    }

    /**
     * 按位置取右侧操作栏的第 N 个按钮（0=头像, 1=点赞, 2=评论, 3=收藏, 4=分享）。
     *
     * <p>兜底手段，只在名字全认不出来时用。判据：贴着屏幕右边缘、
     * 尺寸接近正方形、纵向成一列 —— 抖音的操作栏就长这样。
     */
    private static View findActionByIndex(View decor, int index) {
        if (decor == null) {
            return null;
        }
        android.graphics.Rect screen = new android.graphics.Rect();
        if (!decor.getGlobalVisibleRect(screen)) {
            return null;
        }
        int size = dp(decor, 44);
        List<View> items = new ArrayList<>();
        collectActionBar(decor, screen, size, items, 0);
        if (items.size() <= index) {
            return null;
        }
        // 按 Y 从上到下排，跳过头像（第一个通常是头像，比图标大）
        items.sort((a, b) -> {
            android.graphics.Rect ra = new android.graphics.Rect();
            android.graphics.Rect rb = new android.graphics.Rect();
            a.getGlobalVisibleRect(ra);
            b.getGlobalVisibleRect(rb);
            return Integer.compare(ra.top, rb.top);
        });
        // 至少要 4 个才敢按位置认：有的版本没有「分享」，
        // 原来卡 5 个，结果那台机器上永远退不到按位置兜底。
        if (items.size() < 4) {
            return null;
        }
        return items.get(index);
    }

    private static void collectActionBar(View node, android.graphics.Rect screen, int size,
                                         List<View> out, int depth) {
        if (node == null || depth > 48 || !node.isShown() || out.size() >= 12) {
            return;
        }
        android.graphics.Rect at = new android.graphics.Rect();
        if (node.getGlobalVisibleRect(at)) {
            boolean rightSide = at.centerX() > screen.width() * 0.72f;
            // 尺寸窗口放宽到 0.45~2.4 倍：不同 ROM 的图标尺寸差得很多，
            // 折叠屏展开以后更是翻倍。窗口太窄会出现「这台手机永远找不到入口」。
            boolean square = at.width() >= size * 0.45f && at.width() <= size * 2.4f
                    && at.height() >= size * 0.45f && at.height() <= size * 2.4f;
            if (rightSide && square && node.isClickable() && !out.contains(node)) {
                out.add(node);
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectActionBar(group.getChildAt(i), screen, size, out, depth + 1);
            }
        }
    }

    /**
     * 探针：把屏幕右侧竖排操作栏里的控件 dump 出来。
     *
     * <p>只在找不到入口时打一次。真机上看到真实的 id/desc，才知道该按什么认，
     * 比让用户截图快得多。
     */
    private static String dumpRight(View decor) {
        if (decor == null) {
            return "(无界面)";
        }
        android.graphics.Rect screen = new android.graphics.Rect();
        if (!decor.getGlobalVisibleRect(screen)) {
            return "(取不到屏幕区域)";
        }
        List<String> out = new ArrayList<>();
        collectRight(decor, screen, out, 0);
        return out.isEmpty() ? "(右侧没有可识别控件)" : out.toString();
    }

    private static void collectRight(View node, android.graphics.Rect screen,
                                     List<String> out, int depth) {
        if (node == null || out.size() >= 18 || depth > MAX_DEPTH || !node.isShown()) {
            return;
        }
        android.graphics.Rect at = new android.graphics.Rect();
        if (node.getGlobalVisibleRect(at)) {
            boolean rightSide = at.centerX() > screen.width() * 0.72f;
            // 中间区域：排除顶部状态栏区域和底部 tab
            boolean middle = at.centerY() > screen.height() * 0.25f
                    && at.centerY() < screen.height() * 0.88f;
            if (rightSide && middle && at.width() > 0 && at.height() > 0) {
                String res = resNameOf(node);
                String text = "";
                if (node instanceof TextView) {
                    CharSequence cs = ((TextView) node).getText();
                    text = cs == null ? "" : cs.toString().trim();
                }
                out.add(at.width() + "x" + at.height() + " y" + at.top
                        + (node.isClickable() ? "!" : "")
                        + " " + node.getClass().getSimpleName()
                        + (res.isEmpty() ? "" : " #" + res)
                        + (text.isEmpty() ? "" : " ='" + text + "'"));
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectRight(group.getChildAt(i), screen, out, depth + 1);
            }
        }
    }

    private static View decorOf(Activity activity) {
        return activity == null || activity.getWindow() == null
                ? null : activity.getWindow().getDecorView();
    }

    /**
     * 所有窗口的根 View。
     *
     * <p>抖音的评论面板是**独立窗口**（不在 Activity 的 decorView 里）。
     * 之前所有查找都只盯着 Activity 那一棵树，于是：
     * 面板明明开了，我们看不见 → 判「没打开」→ 再点一次 → 把它关掉。
     * 这是「之前跑通、后来又不发」的真正原因 —— 不是输入法，也不是运气。
     */
    private static List<View> allRoots(Activity activity) {
        List<View> roots = new ArrayList<>();
        try {
            Class<?> cls = Class.forName("android.view.WindowManagerGlobal");
            Object inst = cls.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field f = cls.getDeclaredField("mViews");
            f.setAccessible(true);
            Object value = f.get(inst);
            if (value instanceof List) {
                for (Object item : (List<?>) value) {
                    if (item instanceof View) {
                        roots.add((View) item);
                    }
                }
            }
        } catch (Throwable t) {
            if (!rootProbeDone) {
                rootProbeDone = true;
                Logs.add("大肥鱼：取窗口列表失败 " + t.getClass().getSimpleName()
                        + "，只能看主窗口");
            }
        }
        return roots;
    }

    private static boolean rootProbeDone;

    /**
     * 评论面板所在的根：认「评论输入框的类名」这个死锚点。
     *
     * <p>抖音的评论框是 {@code CommentMentionEditText}（日志里实测到），
     * 类名不会因为文案改版而变 —— 比认「回复」「N条评论」稳得多。
     * 找不到就退回 Activity 主窗口，和以前行为一致。
     */
    private static View panelRoot(Activity activity) {
        View fallback = decorOf(activity);
        if (activity == null) {
            return fallback;
        }
        try {
            List<View> roots = allRoots(activity);
            for (int i = roots.size() - 1; i >= 0; i--) {
                View root = roots.get(i);
                if (root == null || root == fallback) {
                    continue;
                }
                if (hasCommentMark(root)) {
                    return root;
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /**
     * 这个窗口里有没有「评论区」的特征。
     *
     * <p>锚点不能只认某个 EditText 类名：这个版本的评论框就是普通 EditText，
     * hint 是「有什么想法，展开说说」。也不能只认「N条评论」—— 标题格式一直在变。
     * 取「输入框 / 回复 / 展开说说 / 有什么想法」四选一：
     * 这几个词同时出现在同一个窗口里，只可能是评论面板。
     */
    private static boolean hasCommentMark(View root) {
        if (root == null) {
            return false;
        }
        try {
            List<View> edits = new ArrayList<>();
            collectEditTexts(root, 0, edits);
            for (View v : edits) {
                if (v instanceof android.widget.EditText && visibleOnScreen(v)) {
                    return true;
                }
            }
            View hit = findByTextLoose(root,
                    new String[]{"展开说说", "条评论", "有什么想法", "说点什么"});
            return hit != null && visibleOnScreen(hit);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 所有窗口里，有没有任何一个像评论区。 */
    private static boolean commentPanelOpenAny(Activity activity) {
        try {
            for (View root : allRoots(activity)) {
                if (root != null && (commentPanelOpen(root) || commentPanelOpenByStructure(root))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        View main = decorOf(activity);
        return commentPanelOpen(main) || commentPanelOpenByStructure(main);
    }

    /** 这个根里有没有评论输入框（类名带 Comment / Mention 的 EditText）。 */
    private static android.widget.EditText findCommentInput(View root) {
        if (root == null) {
            return null;
        }
        List<View> all = new ArrayList<>();
        collectEditTexts(root, 0, all);
        for (View v : all) {
            if (!(v instanceof android.widget.EditText)) {
                continue;
            }
            String cls = v.getClass().getName();
            if (cls.contains("Comment") || cls.contains("Mention")) {
                return (android.widget.EditText) v;
            }
        }
        // 回退：极速版的输入框不带 Comment 类名（dump 出来就是普通 EditText）。
        // 这时按「下半屏可见 + hint 像评论框」认，hint 也变了就退到「下半屏唯一可见的输入框」。
        android.widget.EditText fallback = null;
        int fallbackCount = 0;
        for (View v : all) {
            if (!(v instanceof android.widget.EditText)) {
                continue;
            }
            if (!v.isShown() || !visibleOnScreen(v)) {
                continue;
            }
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            int screenH = v.getResources().getDisplayMetrics().heightPixels;
            if (loc[1] <= screenH * 0.35f) {
                continue;      // 搜索框之类贴顶的，不是评论框
            }
            android.widget.EditText edit = (android.widget.EditText) v;
            CharSequence hint = edit.getHint();
            if (hint != null) {
                String h = hint.toString();
                if (h.contains("说点什么") || h.contains("留下") || h.contains("评论")
                        || h.contains("回复") || h.contains("善意")) {
                    return edit;
                }
            }
            fallback = edit;
            fallbackCount++;
        }
        return fallbackCount == 1 ? fallback : null;
    }

    private static void back(Activity activity) {
        try {
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 金币任务挂钩

    /** 上次尝试领金币浮层的时间，20 秒内不重复找 */
    private static volatile long sLastBonusTry;

    /**
     * 跟极速版金币任务挂钩：刷视频时首页常有「开宝箱 +N」「立即领取」浮层，
     * 翻页前顺手点掉，等于「看视频」和「领金币」一次做完。
     *
     * <p>只认明确文案，且 20 秒内只扫一次 —— 每次扫都是遍历视图树，
     * 太频繁会拖慢翻页。
     */
    private static void tryClaimBonus(View decor) {
        if (!Config.coinTask()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - sLastBonusTry < 20_000L) {
            return;
        }
        sLastBonusTry = now;
        View target = findByText(decor, new String[]{"开宝箱", "立即领取", "领取"});
        if (target == null) {
            return;
        }
        try {
            // 金币浮层也是自绘的，performClick 常常「返回 true 但没反应」
            boolean ok = touch(decor, target);
            Logs.add("大肥鱼顺手领金币：" + (ok ? "已点" : "没响应"));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 视图工具

    /**
     * 找翻页器（带缓存）。
     *
     * <p>整棵树遍历一次在抖音上是几百个节点，每秒做一次纯属浪费。
     * 缓存住上一次找到的实例，只要它还挂在窗口上、还可见，就直接用；
     * 失效了（换了页面、Activity 重建）才重新搜。
     */
    private static View findPagerFast(View decor) {
        if (decor == null) {
            return null;
        }
        View cached = sPagerRef.get();
        if (cached != null && cached.isAttachedToWindow() && cached.isShown()) {
            return cached;
        }
        View found = AutoScrollHook.findPager(decor);
        if (found != null) {
            sPagerRef = new WeakReference<>(found);
        }
        return found;
    }

    /**
     * 找评论输入框——同样是打分，不是「第一个 EditText」。
     *
     * <p>页面上同时存在好几个 EditText 是常态：搜索框、私信输入、被复用的旧实例、
     * 甚至浮层里的隐藏输入框。谁先被遍历到纯看控件顺序，换台手机、换个版本就变了，
     * 表现就是「这台能评论、那台评论打进搜索框」。
     *
     * <p>打分维度：
     * <ul>
     *   <li>位置：在屏幕下半部分（评论框永远在底部）；</li>
     *   <li>提示语：含「评论 / 说点 / 发条 / 善语」；</li>
     *   <li>宽度：评论框横跨大半个屏，搜索框往往也宽，所以权重给中等；</li>
     *   <li>焦点：已经拿到焦点的那个就是用户正在用的。</li>
     * </ul>
     */
    private static android.widget.EditText findEditText(View root) {
        if (root == null) {
            return null;
        }
        List<View> all = new ArrayList<>();
        collectEditTexts(root, 0, all);
        if (all.isEmpty()) {
            return null;
        }
        int screenH = root.getResources().getDisplayMetrics().heightPixels;
        int screenW = root.getResources().getDisplayMetrics().widthPixels;
        android.widget.EditText best = null;
        int bestScore = Integer.MIN_VALUE;
        for (View v : all) {
            if (!(v instanceof android.widget.EditText)) {
                continue;
            }
            // 只认真正显示在屏幕上的。
            // 抖音是 ViewPager，前后几条视频的 View 都挂在树上，
            // 那些页面里也可能带隐藏输入框；写进隐藏的那个，
            // getText() 读得到文字，屏幕上却一个字都不出现 ——
            // 「找到输入框但打不进字」就是这么来的。
            if (!onScreen(v)) {
                continue;
            }
            int[] at = new int[2];
            v.getLocationOnScreen(at);
            int width = v.getWidth();
            int score = 0;
            if (at[1] > screenH * 0.40f) {
                score += 4;     // 评论框在底部区域
            } else {
                score -= 6;     // 顶部基本就是搜索框，重罚
            }
            String hint = String.valueOf(((android.widget.EditText) v).getHint());
            if (hint.contains("评论") || hint.contains("说点") || hint.contains("发条")
                    || hint.contains("善语") || hint.contains("感受")) {
                score += 3;
            }
            if (v.hasFocus()) {
                score += 3;
            }
            score += (int) (8f * width / Math.max(1, screenW));
            if (score > bestScore) {
                bestScore = score;
                best = (android.widget.EditText) v;
            }
        }
        // 分数太低说明页面上根本没有评论输入框（不在评论区）
        return bestScore >= 4 ? best : null;
    }

    private static void collectEditTexts(View node, int depth, List<View> out) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 12 || !node.isShown()) {
            return;
        }
        if (node instanceof android.widget.EditText) {
            out.add(node);
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectEditTexts(group.getChildAt(i), depth + 1, out);
            }
        }
    }

    /**
     * 按 contentDescription / 类名 / 资源 id 名找控件。
     *
     * <p>抖音右侧操作栏的图标是纯 ImageView，没有文字，contentDescription
     * 也经常是空的 —— 光靠这两个维度根本找不到。但**资源 id 的名字是保留的**
     * （{@code id/comment}、{@code id/digg}），比无障碍标签可靠得多。
     */
    private static View findByHint(View node, String[] hints, int depth) {
        // 深度必须够：抖音右侧操作栏在 25 层以下（实测 comment_layout 在 28 层），
        // 卡在 24 会一个都找不到，表现就是「评论永远点不到」。
        if (node == null || depth > MAX_DEPTH || !node.isShown()) {
            return null;
        }
        if (matchesHint(node, hints)) {
            // 命中的常是外层容器（comment_layout），真正处理点击的是里面的 ck7。
            // 直接返回容器会「点了没反应」。
            View inside = clickableInside(node, 0);
            View target = inside != null ? inside : node;
            // 信息流会同时存在好几屏的评论按钮，取屏幕内那一个
            if (onScreen(target)) {
                return target;
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByHint(group.getChildAt(i), hints, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * 宽松版按文字找：允许长一点的文案，只做 contains。
     *
     * <p>用于「说点什么…」这类提示语 —— 它常带省略号和尾巴，
     * 用严格匹配根本对不上。
     */
    /** 当前这一屏（pager 的当前页）。找控件都该在这个范围里找。 */
    private static View currentPage(View decor) {
        try {
            View pager = findPagerFast(decor);
            if (pager instanceof ViewGroup) {
                Object item = call(pager, "getCurrentItem");
                if (item instanceof Integer) {
                    View page = ((ViewGroup) pager).getChildAt((Integer) item);
                    if (page != null && page.getHeight() > 0) {
                        return page;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return decor;
    }

    private static View findByTextLoose(View node, String[] words) {
        if (node == null || !onScreen(node)) {
            return null;
        }
        // 抖音的卡片（直播卡、图文、广告）文字不在 TextView 上，
        // 而是整块节点的 contentDescription —— 「点击进入直播间」就是这种。
        // 只查 getText() 永远找不到，于是直播卡片被当成普通视频，
        // 后面一直去找它根本不存在的评论入口（点两下 → 判定失败 → 跳过）。
        String[] texts = textAndDesc(node);
        for (String text : texts) {
            if (text.length() == 0 || text.length() > 40) {
                continue;
            }
            for (String word : words) {
                if (text.contains(word)) {
                    return node;
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByTextLoose(group.getChildAt(i), words);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 一个节点上的文字：TextView 的正文 + contentDescription。 */
    private static String[] textAndDesc(View node) {
        String text = "";
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null) {
                text = cs.toString().trim();
            }
        }
        String desc = "";
        CharSequence cd = node.getContentDescription();
        if (cd != null) {
            desc = cd.toString().trim();
        }
        return new String[]{text, desc};
    }

    /**
     * 这一屏是不是「真视频」：右侧必须有一竖排操作按钮。
     *
     * <p>普通视频右侧一定有 头像 / 点赞 / 评论 / 收藏 / 分享 这一列；
     * 直播卡片是整块封面 + 「点击进入直播间」，一个按钮都没有。
     * 这条判据不依赖任何文案，比认字可靠得多 ——
     * 也正因为它，才不会再对着直播卡片找评论入口。
     */
    private static boolean hasVideoActions(View decor) {
        try {
            if (decor == null) {
                return false;
            }
            android.graphics.Rect screen = new android.graphics.Rect();
            if (!decor.getGlobalVisibleRect(screen)) {
                return false;
            }
            List<View> items = new ArrayList<>();
            collectActionBar(decor, screen, dp(decor, 44), items, 0);
            // 有些版本没有「分享」，卡 3 个；再低就只能是卡片了
            return items.size() >= 3;
        } catch (Throwable t) {
            return true;    // 判不出来就当视频，宁可多试一次
        }
    }

    /** 按文字找控件（发送按钮、领金币浮层）。只认短文本，避免匹配到正文。 */
    private static View findByText(View node, String[] words) {
        if (node == null || !node.isShown()) {
            return null;
        }
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null) {
                String text = cs.toString().trim();
                if (text.length() > 0 && text.length() <= 6) {
                    for (String word : words) {
                        if (text.equals(word) || text.contains(word)) {
                            View clickable = nearestClickable(node);
                            return clickable != null ? clickable : node;
                        }
                    }
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByText(group.getChildAt(i), words);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 按 contentDescription 找控件（抖音不少按钮只有描述、没有文字）。 */
    private static View findByDesc(View node, String[] words) {
        if (node == null || !node.isShown()) {
            return null;
        }
        CharSequence cd = node.getContentDescription();
        if (cd != null) {
            String desc = cd.toString().trim();
            if (desc.length() > 0 && desc.length() <= 12) {
                for (String word : words) {
                    if (desc.equals(word) || desc.contains(word)) {
                        View clickable = nearestClickable(node);
                        return clickable != null ? clickable : node;
                    }
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByDesc(group.getChildAt(i), words);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean matchesHint(View node, String[] hints) {
        String desc = node.getContentDescription() == null
                ? "" : node.getContentDescription().toString().toLowerCase();
        String cls = node.getClass().getName().toLowerCase();
        String res = resNameOf(node);
        for (String hint : hints) {
            String lower = hint.toLowerCase();
            if (desc.contains(lower) || cls.contains(lower) || res.contains(lower)) {
                return true;
            }
        }
        return false;
    }

    /** 取 View 的资源 id 名（id/comment → comment），拿不到返回空串。 */
    private static String resNameOf(View view) {
        try {
            int id = view.getId();
            if (id == View.NO_ID) {
                return "";
            }
            return view.getResources().getResourceEntryName(id).toLowerCase();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 在控件中心模拟一次真实点击。
     *
     * <p>为什么不用 {@code performClick()}：抖音的右侧图标（点赞/评论）
     * 不是用 OnClickListener 实现的，而是自己处理触摸手势。
     * performClick 会返回 true 但什么都不会发生 —— 实测「已打开评论面板」
     * 但面板根本没弹出来。
     *
     * <p>从 decorView 派发 DOWN/UP 会走正常的触摸分发链，
     * 最后落到真正处理手势的那个 View 上，和手指点一样。
     */
    private static boolean touch(View decor, View target) {
        if (decor == null || target == null) {
            return false;
        }
        // 用「已布局尺寸」判断，不用 getGlobalVisibleRect ——
        // 后者在动画中/被父级裁剪时会返回 false，明明能点的按钮也点不动。
        View hit = measurable(target);
        if (hit == null) {
            return false;
        }
        int[] pos = new int[2];
        hit.getLocationOnScreen(pos);
        float x = pos[0] + hit.getWidth() / 2f;
        float y = pos[1] + hit.getHeight() / 2f;
        // decor 可能不贴屏幕左上角，坐标要减掉它的偏移
        int[] decorAt = new int[2];
        decor.getLocationOnScreen(decorAt);
        x -= decorAt[0];
        y -= decorAt[1];

        Logs.add("调试：点击坐标 = (" + (int) x + "," + (int) y + ") 目标 "
                + hit.getClass().getSimpleName()
                + " 屏幕(" + pos[0] + "," + pos[1] + ") "
                + hit.getWidth() + "x" + hit.getHeight());

        return sendTap(decor, x, y);
    }

    /**
     * 往窗口里派发一次点击。
     *
     * <p>关键：必须走 ViewRootImpl.dispatchPointerEvent，不能直接调
     * {@code DecorView.dispatchTouchEvent}。后者绕过了输入分发的几个阶段，
     * 那些用 GestureDetector / 触摸监听做的按钮（抖音的评论、点赞都是）
     * 收不到成对的 DOWN/UP，表现就是「点了没反应」。
     * 直接派发只对 onClickListener 有效 —— 所以以前有的能点开、有的点不开。
     */
    private static boolean sendTap(View root, float x, float y) {
        long now = android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent down = android.view.MotionEvent.obtain(
                now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
        down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        android.view.MotionEvent up = android.view.MotionEvent.obtain(
                now, now + 80, android.view.MotionEvent.ACTION_UP, x, y, 0);
        up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        try {
            Object vri = viewRootOf(root);
            if (vri != null) {
                try {
                    java.lang.reflect.Method m = vri.getClass()
                            .getMethod("dispatchPointerEvent", android.view.MotionEvent.class);
                    m.setAccessible(true);
                    m.invoke(vri, down);
                    m.invoke(vri, up);
                    return true;
                } catch (Throwable ignored) {
                }
            }
            root.dispatchTouchEvent(down);
            root.dispatchTouchEvent(up);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    /** 这个 View 所属窗口的 ViewRootImpl（拿不到就返回 null）。 */
    private static Object viewRootOf(View view) {
        if (view == null) {
            return null;
        }
        try {
            java.lang.reflect.Field f = View.class.getDeclaredField("mAttachInfo");
            f.setAccessible(true);
            Object info = f.get(view);
            if (info == null) {
                return null;
            }
            java.lang.reflect.Field vr = info.getClass().getDeclaredField("mViewRootImpl");
            vr.setAccessible(true);
            return vr.get(info);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 控件是否真的在屏幕可见范围内（信息流会预加载下一屏，屏幕外也挂着）。 */
    private static boolean onScreen(View view) {
        if (view == null || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return false;
        }
        int[] pos = new int[2];
        view.getLocationOnScreen(pos);
        android.util.DisplayMetrics dm = view.getResources().getDisplayMetrics();
        int bottom = pos[1] + view.getHeight();
        int right = pos[0] + view.getWidth();
        return bottom > 0 && pos[1] < dm.heightPixels && right > 0 && pos[0] < dm.widthPixels;
    }

    /** 在指定屏幕坐标派发一次点击（用于自绘控件，没得选只能按位置）。 */
    private static boolean touchAt(View root, float screenX, float screenY) {
        if (root == null) {
            return false;
        }
        int[] at = new int[2];
        root.getLocationOnScreen(at);
        float x = screenX - at[0];
        float y = screenY - at[1];
        return sendTap(root, x, y);
    }

    /** 向上找一个已经完成布局（宽高都大于 0）的 View。 */
    private static View measurable(View view) {
        View current = view;
        for (int i = 0; i < 4 && current != null; i++) {
            if (current.getWidth() > 0 && current.getHeight() > 0) {
                return current;
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    private static View nearestClickable(View view) {
        View inside = clickableInside(view, 0);
        if (inside != null) {
            return inside;
        }
        View current = view;
        for (int i = 0; i < 4 && current != null; i++) {
            if (current.isClickable()) {
                return current;
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    /**
     * 向下找第一个可点的后代。
     *
     * <p>抖音的 {@code comment_layout} / {@code cmd} 容器自己是不可点的，
     * 点击监听挂在里面的 {@code ck7} / {@code dqk} 上。只往父级找会白点一场。
     */
    private static View clickableInside(View node, int depth) {
        if (node == null || depth > 6 || !node.isShown()) {
            return null;
        }
        if (node.isClickable()) {
            return node;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = clickableInside(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static int dp(View view, int value) {
        return (int) (value * view.getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ 评论配额

    /** 本次运行已经评了几条（不是每天：每天上限已经去掉） */
    private static volatile int sRunComments;

    private static boolean commentQuotaLeft() {
        return sRunComments < Config.fatFishCommentMax();
    }

    private static void bumpCommentCount() {
        sLastCommentAt = System.currentTimeMillis();
        sRunComments++;
        // 真发出去了才占掉一个时段：排队时占的话，遇到直播卡/页面变化发不出去，
        // 这个时段就白白消失了（一条龙里一个时段可能就是半小时）。
        consumeCommentSlot();
        // 日期计数只留作统计，不再当上限用
        String today = today();
        String date = Config.text(K_COMMENT_DATE, "");
        int count = today.equals(date) ? Config.integerFor(K_COMMENT_COUNT, 0) : 0;
        Config.putStringFor(K_COMMENT_DATE, today);
        Config.putIntFor(K_COMMENT_COUNT, count + 1);
    }

    private static String today() {
        return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                .format(new java.util.Date());
    }

    // ------------------------------------------------------------ 杂项

    private static String shorten(String text, int max) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("[\\r\\n]+", " ").trim();
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    /** 视频指纹：文字摘要 + 第几屏。文字变了或翻页了都算换了视频。 */
    private static String keyOf(String text, int index) {
        if (text == null || text.isEmpty()) {
            return "empty#" + index;
        }
        return Integer.toHexString(text.hashCode()) + ":" + text.length() + "#" + index;
    }

    /**
     * 反射调用（带缓存）。
     *
     * <p>不带缓存的话每秒都要沿父类链 {@code getDeclaredMethod} 一次，
     * 抖音的 pager 继承链很长，这部分开销比想象中大。
     */
    private static Object call(Object target, String name) {
        if (target == null) {
            return null;
        }
        String key = target.getClass().getName() + "#" + name;
        Object cached = METHODS.get(key);
        if (cached == MISS) {
            return null;
        }
        if (cached instanceof Method) {
            try {
                return ((Method) cached).invoke(target);
            } catch (Throwable t) {
                return null;
            }
        }
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                METHODS.put(key, method);
                return method.invoke(target);
            } catch (Throwable ignored) {
                // 继续往父类找
            }
        }
        METHODS.put(key, MISS);
        return null;
    }

    /** 从界面抓「像是视频信息」的文字。只在主线程调用。 */
    private static final class VideoText {
        static String of(Activity activity) {
            if (activity == null || activity.getWindow() == null) {
                return "";
            }
            return of(null, activity.getWindow().getDecorView());
        }

        /** 诊断用：把界面上「有文字的节点」按层级 dump 出来。 */
        static String dump(Activity activity) {
            if (activity == null || activity.getWindow() == null) {
                return "(无窗口)";
            }
            List<String> out = new ArrayList<>();
            dumpNode(activity.getWindow().getDecorView(), out, 0);
            return out.isEmpty() ? "(整棵树没有任何文字节点)" : out.toString();
        }

        private static void dumpNode(View node, List<String> out, int depth) {
            if (node == null || out.size() >= 14 || depth > MAX_DEPTH) {
                return;
            }
            String cls = node.getClass().getSimpleName();
            String text = "";
            if (node instanceof TextView) {
                CharSequence cs = ((TextView) node).getText();
                text = cs == null ? "" : cs.toString().trim();
            }
            if (text.isEmpty() && node.getContentDescription() != null) {
                text = "desc:" + node.getContentDescription();
            }
            if (!text.isEmpty()) {
                out.add(depth + ":" + cls + "=" + (text.length() > 24
                        ? text.substring(0, 24) + "…" : text));
            }
            if (node instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) node;
                for (int i = 0; i < group.getChildCount(); i++) {
                    dumpNode(group.getChildAt(i), out, depth + 1);
                }
            }
        }

        static String of(Object ignored, View decor) {
            if (decor == null) {
                return "";
            }
            // 第一遍：只认语义 id —— 抖音的文案是 desc，作者名是 title。
            // 这比"猜哪个 TextView 像文案"准得多：系统通知横幅、按钮、
            // 搜索词都不会挂这两个 id。
            List<String> parts = new ArrayList<>();
            collectSemantic(decor, parts, 0);
            if (parts.isEmpty()) {
                // 兜底：按区域 + 噪音过滤（版本改动导致 id 变了时还能用）
                collect(decor, parts, 0);
            }
            StringBuilder sb = new StringBuilder();
            for (String part : parts) {
                if (sb.length() > 240) {
                    break;
                }
                if (sb.length() > 0) {
                    sb.append(" | ");
                }
                sb.append(part);
            }
            return sb.toString();
        }

        /**
         * 这个控件是不是真的在屏幕里。
         *
         * <p>{@code isShown()} 只说明「没被设成 GONE」，翻页器预加载的下一页同样
         * 算 shown —— 它的坐标在屏幕右侧之外。以前只判 isShown，于是抓文案时
         * 把后面两三条视频的作者和描述一起抓了进来：
         * <pre>@顺势而为 | #交易… | @Linda | 意大利千年古城… | @伐柯28号 | …</pre>
         * AI 拿着三条视频的文案去写一条评论，必然张冠李戴，
         * 表现就是「评论和视频对不上」。
         *
         * <p>这里用「全局可见矩形」当判据：它会被所有祖先的裁剪区域裁过，
         * 屏幕外的页面拿到的是空矩形，直接排除。
         */
        private static boolean onScreen(View node) {
            if (node == null || !node.isShown()) {
                return false;
            }
            android.graphics.Rect rect = new android.graphics.Rect();
            if (!node.getGlobalVisibleRect(rect) || rect.isEmpty()) {
                return false;
            }
            android.util.DisplayMetrics metrics = node.getResources().getDisplayMetrics();
            android.graphics.Rect screen = new android.graphics.Rect(0, 0,
                    metrics.widthPixels, metrics.heightPixels);
            if (!rect.intersect(screen)) {
                return false;
            }
            // 再补一刀「中心点必须在屏幕内」：有些容器的 clipChildren 是关的，
            // 全局可见矩形不会被裁，上一屏/下一屏照样能返回一个正矩形。
            int[] at = new int[2];
            node.getLocationOnScreen(at);
            int cx = at[0] + node.getWidth() / 2;
            int cy = at[1] + node.getHeight() / 2;
            return cx > 0 && cx < metrics.widthPixels && cy > 0 && cy < metrics.heightPixels;
        }

        /** 只取 id 名为 desc / title / content 的文本。 */
        private static void collectSemantic(View node, List<String> out, int depth) {
            if (node == null || out.size() >= 4 || depth > MAX_DEPTH || !onScreen(node)) {
                return;
            }
            if (node instanceof TextView) {
                String res = resNameOf(node);
                if ("desc".equals(res) || "title".equals(res) || "content".equals(res)) {
                    CharSequence cs = ((TextView) node).getText();
                    if (cs != null) {
                        String text = cs.toString().trim();
                        if (text.length() >= 4 && text.length() <= 200) {
                            out.add(text);
                            return;
                        }
                    }
                }
            }
            if (node instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) node;
                for (int i = 0; i < group.getChildCount(); i++) {
                    collectSemantic(group.getChildAt(i), out, depth + 1);
                }
            }
        }

        /**
         * UI 噪音词：这些东西一旦混进 prompt，AI 就会拿「推荐」「商城」
         * 当视频主题，评论自然牛头不对马嘴。
         */
        private static final String[] NOISE = {
                "推荐", "关注", "商城", "赚钱", "搜索", "首页", "朋友", "消息", "我",
                "同城", "团购", "直播", "图文", "全屏观看", "展开", "相关搜索",
                "点击查看更多", "大家都在搜", "条评论", "回复", "分享", "收藏",
                "点赞", "已关注", "拍同款", "广告", "反馈", "预约", "领取", "金币",
        };

        private static boolean isNoise(String text) {
            if (text.length() < 6) {
                // 太短的基本是按钮和角标
                return true;
            }
            for (String word : NOISE) {
                if (text.equals(word)) {
                    return true;
                }
                if (text.length() <= 8 && text.contains(word)) {
                    return true;
                }
            }
            // 无障碍描述里的「图片1，按钮」「视频，按钮」这类，不是内容
            if (text.contains("按钮") || text.equals("展开") || text.equals("收起")) {
                return true;
            }
            // 系统通知横幅（话费券过期、隐私政策修订之类），不是视频内容
            if (text.contains("通知") || text.contains("提醒")
                    || text.contains("隐私政策") || text.contains("版本更新")) {
                return true;
            }
            // 纯数字 / 时间 / 点赞数
            return text.matches("^[\\d\\s:：.万+·\\-]+$");
        }

        private static void collect(View node, List<String> out, int depth) {
            // 深度别设太小：抖音首页的文案在十几层之下，卡在 14 会一条都抓不到，
            // 表现就是「AI 一直不工作、全程本地随机」。用条数上限控成本更靠谱。
            if (node == null || out.size() >= 16 || depth > MAX_DEPTH || !onScreen(node)) {
                return;
            }
            if (node instanceof TextView) {
                CharSequence cs = ((TextView) node).getText();
                if (cs != null) {
                    String text = cs.toString().trim();
                    // 只要正文区：屏幕中下部、左半边（右侧是操作栏，顶部是导航）
                    if (!isNoise(text) && text.length() <= 200 && inContentArea(node)) {
                        out.add(text);
                    }
                }
            }
            // 自绘 / Lynx 控件经常把文字挂在 contentDescription 上，
            // 只认 TextView 会漏掉一大半
            CharSequence desc = node.getContentDescription();
            if (desc != null) {
                String text = desc.toString().trim();
                if (!isNoise(text) && text.length() <= 120 && inContentArea(node)) {
                    out.add(text);
                }
            }
            if (node instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) node;
                for (int i = 0; i < group.getChildCount(); i++) {
                    collect(group.getChildAt(i), out, depth + 1);
                }
            }
        }

        /** 是否落在「视频文案区」：屏幕 20%~88% 高、左侧 78% 宽以内。 */
        private static boolean inContentArea(View node) {
            if (node == null || node.getWidth() <= 0) {
                return false;
            }
            int[] at = new int[2];
            node.getLocationOnScreen(at);
            android.util.DisplayMetrics dm = node.getResources().getDisplayMetrics();
            float centerY = at[1] + node.getHeight() / 2f;
            float centerX = at[0] + node.getWidth() / 2f;
            return centerY > dm.heightPixels * 0.12f
                    && centerY < dm.heightPixels * 0.94f
                    && centerX < dm.widthPixels * 0.86f;
        }
    }
}
