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
    /** 「评论区还开着」这条日志的限流时间戳 */
    private static volatile long sLastPanelLog;
    /** 连续按返回尝试收面板的次数：>2 视为判定误判，放行翻页 */
    private static volatile int sPanelCloseTries;
    /** 本轮「关掉面板重开以清回复态」已经试过几次（最多 1 次） */
    private static volatile int sReplyResetTry;
    /**
     * 「关面板重开清回复态」总闸。
     *
     * <p>41.5 实测（2026-12-07）：回复态不在面板实例上，关掉重开还是「回复 @某某」，
     * 白白多花 1.5 秒还多两次返回。真正能清的只有**把那条回复发出去** ——
     * 发送完成后输入栏立刻变回「发条评论，和大家一起讨论」。
     * 所以默认关掉，逻辑留着给其它版本兜底。
     */
    private static final boolean REPLY_RESET_ON = false;

    private static boolean commentSlotDue() {
        if (!Config.fatFishComment()) {
            return false;
        }
        // 硬性间隔：一条评论从开面板到发送是十几次点击/输入，
        // 连着来抖音的下拉刷新和播放器会打架，实测会闪退。
        //
        // ★ 2026-12-10：概率设 100%（「有视频就评」）时这条间隔是最大的漏评来源 ——
        // 真机统计 9 条视频里 4 条就是因为「距上一条不到 18 秒」被整句丢掉，
        // 用户看到的就是「明明开了 100%，还是一直刷视频不评论」。
        // 100% 时把间隔压到 4 秒：发送链本身要 4 秒左右，8 秒足够面板收干净，
        // 又不至于把刚看完的下一条白白放过。
        //
        // ★ 2026-12-10 二次真机：压到 8 秒还是漏 —— 日志时间戳显示
        // 「16:19:58 已发送」→「16:20:05 还没到评论时段」，正好 7 秒。
        // 原因是评完立刻翻页，下一条的 AI 判断 7 秒就回来了，正好卡在闸上。
        // 现在 4 秒：两条评论实际间隔仍在 10 秒以上（发送链占 4~6 秒），不会连击。
        int rate = Config.commentRate();
        long gapMs = Config.commentGapSec() * 1000L;
        if (rate >= 100) {
            gapMs = Math.min(gapMs, 4000L);
        }
        if (System.currentTimeMillis() - sLastCommentAt < gapMs) {
            return false;
        }
        // 本次跑下来已经评够数了
        if (!commentQuotaLeft()) {
            return false;
        }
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
     *
     * <p><b>2026-12-07 实测 64 不够</b>：抖音 41.5.0 的推荐流把右侧操作栏放到了
     * 60 层上下（uiautomator dump 里「未点赞，喜欢1238，按钮」就在第 60 层），
     * 而真机 View 树每层还多套一层 wrapper —— 遍历到 64 层就 return，
     * 于是「点赞」永远找不到按钮、评论入口也时有时无。日志里的直接证据：
     * {@code 大肥鱼点赞：页面上没有点赞按钮}，而同一时刻 uiautomator 明明能抓到它。
     * 树的最大深度实测 165，放宽到 120，靠各函数自带的「候选数上限」兜住开销。
     */
    private static final int MAX_DEPTH = 120;

    /** 上一轮找「回复」扫过多少节点、最深到第几层 —— 只用来写日志，方便定位「明明有却找不到」。 */
    /** 本轮是否已经为重铺列表重开过一次面板（每条视频只重开一次，避免死循环）。 */
    private static boolean sPanelReopened;

    private static int sScanNodes;
    private static int sScanDepth;
    /**
     * 等 AI 的上限：超过就按 8 秒兜底放行。
     *
     * <p>必须大于 {@link #AI_TIMEOUT_MS}，否则每次都是「请求还没回来，
     * 兜底已经翻页」，返回的结果因为 seq 变了被丢掉，等于每条都白调一次。
     */
    private static final long AI_WAIT_MS = 15000L;
    /** 单条视频最长停留保护：超过 120 秒说明卡住了，强制翻页 */
    private static final long MAX_DWELL_MS = 120_000L;
    /**
     * AI 请求的超时。
     *
     * <p>2026-12-10 真机定案：原来是 6000ms，日志里成片
     * 「AI 调用异常 SocketTimeoutException」—— DeepSeek-V4.1-Flash 要 800 token
     * 的输出，6 秒根本不够。拿不到 decision 就没有评论文案，
     * 于是一连几条视频都只是刷过去，用户看到的就是「一直刷视频，没有评论」。
     * 放宽到 13 秒：仍短于最短停留（12 秒级），但足够接口正常返回。
     */
    private static final int AI_TIMEOUT_MS = 13000;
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
                    // 点击通道自愈：守护进程多副本 / 死掉时，这里会收敛成单个实例。
                    // 不在这个位置做的话，通道一坏，整套评论只剩「点了没反应」。
                    ensureTapDaemon();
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
     * 诊断：面板开着时，把输入框的真实位置/焦点能力打出来，并强行拉起键盘。
     *
     * <p>用来分清「键盘不弹」到底是 (a) 输入框没焦点、(b) 系统不让弹、
     * 还是 (c) 我们点的坐标压根不在输入栏上。
     */
    public static String testIme() {
        Activity activity = sCurrent;
        if (activity == null || activity.getWindow() == null) {
            return "先回到抖音视频页";
        }
        View root = panelRoot(activity);
        android.widget.EditText et = root == null ? null : findEditText(root);
        if (et == null) {
            return "面板里没有输入框（评论区没开？）";
        }
        int[] at = new int[2];
        et.getLocationOnScreen(at);
        Logs.add("IME测试：输入框 屏幕(" + at[0] + "," + at[1] + ") "
                + et.getWidth() + "x" + et.getHeight()
                + " focusable=" + et.isFocusable()
                + " inTouch=" + et.isFocusableInTouchMode()
                + " focused=" + et.isFocused()
                + " shown=" + et.isShown());
        try {
            et.setFocusable(true);
            et.setFocusableInTouchMode(true);
            et.requestFocus();
        } catch (Throwable ignored) {
        }
        android.os.SystemClock.sleep(200L);
        showKeyboard(activity, et);
        android.os.SystemClock.sleep(600L);
        boolean on = imeVisible(activity.getWindow().getDecorView());
        Logs.add("IME测试：requestFocus + showSoftInput 之后 键盘=" + (on ? "已弹" : "没弹")
                + " 焦点=" + et.isFocused());
        return "键盘" + (on ? "已弹起" : "仍然没弹") + "（详细见日志）";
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
    /**
     * 这一轮评论是否已经往下滑过评论区。
     *
     * <p>滑过之后候选就全是「新的一批」，不能再按 {@code reply_skip_top}
     * 往下跳 —— 新屏只有三四行，一跳就整屏空了，等于白滑。
     */
    private static volatile boolean sCommentScrolled = false;
    /** 收盘已经走过几整轮（面板复核还开着时用，防死循环）。 */
    private static volatile int sCloseRounds = 0;
    /** 连续误入非视频页的次数（超过 2 次就慢一拍，防来回死循环）。 */
    private static int sOffFeedBacks = 0;
    /** 上次因误入非视频页按返回的时间，做 5 秒去抖。 */
    private static long sLastOffFeedAt = 0L;
    /** 收盘后是否已做过「延迟复核」，防重复排程。 */
    private static volatile boolean sClosedVerified = false;

    /**
     * 上次检查 root 点击守护进程的时间。
     *
     * <p>2026-12-10 事故：设备重启后守护进程留了 3 个副本互相抢读，
     * 结果 doudi_tap.txt 写进去没人消费 —— 所有「系统级点击」全变成空动作。
     * 每两分钟确认一次：只剩一个干净实例。
     */
    private static volatile long sLastDaemonCheck;

    /** 定期把点击守护进程收敛成单个实例（多副本互相抢 = 谁都读不到命令）。 */
    private static void ensureTapDaemon() {
        long now = System.currentTimeMillis();
        if (now - sLastDaemonCheck < 120_000L) {
            return;
        }
        sLastDaemonCheck = now;
        suExecAsync("pkill -f doudi_tapd.sh; sleep 0.2; "
                + "setsid sh /data/adb/service.d/doudi_tapd.sh >/dev/null 2>&1 </dev/null &");
    }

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
                // 会话页一律不干活 —— 这里是「进群后点返回没反应」的真正原因。
                //
                // 原来这里直接 findPagerFast(decor)：它在会话页找不到视频翻页器，
                // 但**得先把整棵 View 树走一遍**才敢说「没有」。TICK 每 1.5 秒一拍，
                // 聊天页那棵树有几百个节点，等于主线程被持续占用，
                // 返回键的 down/up 事件被拆散，宿主就认为「这次返回无效」。
                // ChatPage 的判定带缓存，比整树扫描便宜得多；而且会话页本来就不该刷视频。
                if (ChatPage.isChat(activity)) {
                    sLastIndex = Integer.MIN_VALUE;
                    postTick(2000L);
                    return;
                }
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
                // 2026-12-13：设置模式补上「单条停留时长」夹取。
                // 之前这里只有 floor（3 秒下限），上不封顶 —— AI 判 46 秒就真看 46 秒，
                // 用户看到的就是「开了自动刷，屏幕半天不动」。
                // 跟随人设时不夹：那本来就是「由性格决定看多久」，夹进区间反而不像人。
                if (!Config.followPersona()) {
                    target = Math.max(Config.dwellMinSec() * 1000L,
                            Math.min(Config.dwellMaxSec() * 1000L, target));
                }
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
            // ★ 2026-12-10：概率 100% 是用户明确表达「有视频就评」。
            // 但下面这条老规则会让模型在「看不出讲什么」时整条留空 ——
            // 真机统计 8 条视频只出 3 条评论，用户看到的就是「一直刷，不评论」。
            // 100% 时改成「必须说一句」：实在看不出内容，就吐槽画面/文案/标题本身，
            // 这样既不空着，也不会变成跟视频毫无关系的通用废话。
            if (Config.commentRate() >= 100) {
                ask.append("\n\u8fd9\u6b21\u5fc5\u987b\u5199\u4e00\u53e5\uff0ccomment \u4e0d\u5141\u8bb8\u7559\u7a7a\u3002"
                        + "\u5c31\u7b97\u770b\u4e0d\u51fa\u8bb2\u4ec0\u4e48\uff0c\u4e5f\u53bb\u5410\u69fd\u4f60\u770b\u5230\u7684"
                        + "\u753b\u9762\u3001\u6587\u6848\u6216\u6807\u9898\uff08\u4f8b\u5982\u62cd\u5f97\u7cca\u3001"
                        + "\u6587\u6848\u7ed5\u3001\u6807\u9898\u5938\u5f20\u3001\u53ea\u6709\u4e00\u4e2a\u52a8\u4f5c\u5faa\u73af\uff09\u3002");
            } else {
                ask.append("\n\u5982\u679c上面的文字看不出视频在讲什么，comment 必须留空，"
                        + "\u5b81\u53ef\u4e0d\u8bf4\u4e5f\u4e0d\u8981\u4e71\u8bf4\u3002");
            }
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
            // ★ 2026-12-13：跑到「用户主页 / 搜索 / 设置」这类页面时，翻页手势
            // 只会滑到别人的作品列表里，永远回不来（用户看到的是「点进了某人的主页」）。
            // 根源是过期点击堆积后落到头像/昵称上。这里认页面名字，退出来再继续。
            String page = activity.getClass().getSimpleName();
            if (page.contains("Profile") || page.contains("Search")
                    || page.contains("Setting") || page.contains("Login")
                    || page.contains("WebView") || page.contains("Browser")) {
                long nowMs = System.currentTimeMillis();
                if (sOffFeedBacks < 2 && nowMs - sLastOffFeedAt > 5000L) {
                    sOffFeedBacks++;
                    sLastOffFeedAt = nowMs;
                    Logs.add("大肥鱼：误入「" + page + "」，按返回回视频页（第 "
                            + sOffFeedBacks + "/2 次）");
                    systemKey(4);
                    HANDLER.postDelayed(FatFishHook::doScroll, 1500L);
                    return;
                }
                // 刚退过一次还停在这页：很可能有残留点击在连环触发，
                // 这时再按返回就是「抖音自己一直返回」。慢下来等它自己稳。
                if (sOffFeedBacks >= 2) {
                    sOffFeedBacks = 0;
                    Logs.add("大肥鱼：还停在「" + page + "」，先等 3 秒再退");
                    HANDLER.postDelayed(FatFishHook::doScroll, 3000L);
                    return;
                }
                Logs.error("大肥鱼：连着误入非视频页（" + page + "），先停一拍");
                sOffFeedBacks = 0;
                HANDLER.postDelayed(FatFishHook::doScroll, 2500L);
                return;
            }
            sOffFeedBacks = 0;
            View decor = activity.getWindow().getDecorView();
            // 翻页前再兜一次键盘：只要面板已经不在了，键盘还挂着就一定是漏收，
            // 不处理它就会跟着翻到下一条视频（用户看到的就是「键盘糊在视频上」）。
            if (!commentPanelOpenAny(activity)) {
                forceHideIme(activity);
            }
            // 翻页的**硬闸**：评论区还开着就绝不翻。
            //
            // 抖音的评论面板是浮在视频页上面的一层 sheet，pager 在它底下照样能翻。
            // 一旦「面板还开着就 setCurrentItem」，底下的视频换成了下一条，
            // 面板里还是上一条的评论 —— 这就是你看到的
            // 「自动刷把视频刷走了，评论区还是上一个视频的」。
            // 所以：宁可晚一秒翻，也要先把面板收掉。
            if (panelStillOpen(decor)) {
                sPanelCloseTries++;
                // 这条日志以前每 700ms 一行，一旦误判就变成一秒几百行、
                // 把所有有用的日志全冲掉。限到 3 秒一行，够看清又不淹现场。
                long now = System.currentTimeMillis();
                if (now - sLastPanelLog > 3000L) {
                    sLastPanelLog = now;
                    Logs.add("大肥鱼：评论区还开着，先关掉再翻页（第 "
                            + sPanelCloseTries + " 次）");
                }
                // 安全阀：真的面板按两次返回一定关掉了（第一次收键盘）。
                // 按到第 3 次还判「开着」，那就是判定误判，不能再让播放卡死 ——
                // 之前的表现就是画面停在这一条，秒数一路涨到 50 秒还在「翻页」。
                if (sPanelCloseTries > 4) {
                    // ★ 安全阀不能再「直接翻页」。
                    //
                    // 面板真开着还翻页 = 上一个视频的评论区被带到下一个视频上
                    // （用户报的「上一个评论区在下一个视频」正是这个）。
                    // 这里改成点面板右上角的 ×，点完重来；还关不掉就**这一拍不翻**，
                    // 宁可慢一拍，也绝不带着旧面板翻页。
                    Logs.error("大肥鱼：返回关不掉面板，改点右上角 × 关闭");
                    boolean tapped = false;
                    try {
                        View panel = panelRoot(activity);
                        View close = panel == null ? null : findPanelClose(panel);
                        if (close != null) {
                            int[] ca = new int[2];
                            close.getLocationOnScreen(ca);
                            tapped = systemTap(ca[0] + close.getWidth() / 2f,
                                    ca[1] + close.getHeight() / 2f);
                            if (tapped) {
                                Logs.add("大肥鱼：已点面板 × 关闭");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    sPanelCloseTries = 0;
                    if (!tapped) {
                        Logs.add("大肥鱼：× 也找不到，这一拍不翻页，等下一拍");
                    }
                    HANDLER.postDelayed(FatFishHook::doScroll, 1200L);
                    return;
                } else {
                    closePanelHard(activity);
                    HANDLER.postDelayed(FatFishHook::doScroll, 700L);
                    return;
                }
            } else {
                sPanelCloseTries = 0;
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
                // 决策结果回来时，这一屏可能正在切换（新视频的 View 还没建好），
                // 这一拍找不到点赞按钮是正常的 —— 900ms 后补一次再放弃。
                // 实测日志里那条「页面上没有点赞按钮」，就出现在切页后的 130ms。
                int first = tapLike(decor);
                if (first == LIKE_NONE) {
                    // 刚切页时右侧那一列还没建好，桌面上确实「没有点赞按钮」。
                    // 一次补点不够：实测日志里连着两次都是「页面上没有点赞按钮」，
                    // 这条视频就白过了。补到三次，每次间隔 800ms。
                    HANDLER.postDelayed(() -> retryTapLike(seq, 1), 900L);
                }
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
                if (!flow || ++sSlotMiss >= 2) {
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
        // 评论面板开着时，整页里混着每一行评论自己的心。
        // 这时候点哪颗都不保险，直接放过这一拍 —— 视频的爱心等面板收起再点。
        if (findEditText(root) != null) {
            Logs.add("大肥鱼点赞：评论区开着，这一拍不点（免得点到评论的爱心）");
            return LIKE_NONE;
        }
        List<View> candidates = new ArrayList<>();
        collectLikeCandidates(root, 0, candidates);
        if (candidates.isEmpty()) {
            Logs.add("大肥鱼点赞：页面上没有点赞按钮 " + likeProbe(root));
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
        // 点到哪个控件上，这一步比「找到按钮」更决定成败。
        //
        // 实测日志：候选是 180x201 的 LinearLayout（图标 + 数字的整列容器），
        // 点它的中心 = 点在数字上。抖音的点赞手势挂在图标那一层，
        // 数字区域只跟着显示 —— 于是「点击派发成功」但描述不变，
        // 日志里就是那句「点了但没生效」。
        // 和评论入口同一个办法：往里摸到 ImageView 本身再点。
        View icon = iconInside(best, 0);
        final View target = icon != null ? icon : best;
        final int seq = sSeq.get();
        int[] at = new int[2];
        target.getLocationOnScreen(at);
        final float cx = at[0] + target.getWidth() / 2f;
        final float cy = at[1] + target.getHeight() / 2f;
        Logs.add("大肥鱼点赞：点 " + describeEntry(target));
        likeAttempt(seq, target, cx, cy, 0);
        return LIKE_DONE;
    }

    /** 找不到点赞按钮时的补点：最多再试 2 次（合计 3 次），换视频就作废。 */
    private static void retryTapLike(final int seq, final int attempt) {
        if (seq != sSeq.get()) {
            return;
        }
        Activity activity = sCurrent;
        View decor = activity == null || activity.getWindow() == null
                ? null : activity.getWindow().getDecorView();
        if (decor == null) {
            return;
        }
        int result = tapLike(decor);
        if (result == LIKE_NONE && attempt < 2) {
            HANDLER.postDelayed(() -> retryTapLike(seq, attempt + 1), 800L);
        }
    }

    /** 最多三种派发方式，每种都回读确认，确认了才计入统计。 */
    private static void likeAttempt(final int seq, final View target,
                                    final float cx, final float cy, final int attempt) {
        if (seq != sSeq.get()) {
            return;     // 已经换视频了，别再往新视频上点
        }
        if (target == null) {
            return;
        }
        // ① 点击监听：抖音点赞的 onClick 挂在容器上，这条路不碰输入通道、不碰 root
        // ② 窗口派发 DOWN/UP：和手指同路，兜住「监听挂在手势层」的情况
        // ③ 控件坐标系派发：兜住容器有缩放/位移导致坐标偏移
        if (attempt == 0) {
            View clickable = nearestClickable(target);
            if (clickable != null) {
                clickable.performClick();
            }
        } else if (attempt == 1) {
            Activity activity = sCurrent;
            View decor = activity == null || activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            Logs.add("大肥鱼点赞：点击监听没生效，改窗口派发");
            touch(decor, target);
        } else if (attempt == 2) {
            Logs.add("大肥鱼点赞：窗口派发也没生效，改控件坐标派发");
            tapLocal(target);
        } else {
            Logs.add("大肥鱼点赞：三种方式都没生效，这条放弃");
            return;
        }
        // 回读：抖音点完会把描述改成「已点赞，喜欢512」
        HANDLER.postDelayed(() -> {
            if (seq != sSeq.get()) {
                return;
            }
            Activity activity = sCurrent;
            View now = activity == null || activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            if (now == null) {
                return;
            }
            String desc = likeDescOnPage(now);
            if (desc.contains("已点赞")) {
                sLiked++;
                Logs.add("大肥鱼点赞：已点（第 " + (attempt + 1) + " 种方式，回读确认）");
                return;
            }
            likeAttempt(seq, target, cx, cy, attempt + 1);
        }, 700L);
    }

    /**
     * 收集失败时的现场：树里到底有几个「赞/喜欢」节点，卡在哪一道过滤上。
     *
     * <p>「页面上没有点赞按钮」这句话以前是黑盒 —— 可能是描述没抓到、
     * 可能是尺寸不对、也可能是节点被判定在屏幕外。分三段计数，
     * 一次就能定位到底哪道判据把这台机器上的按钮挡掉了。
     */
    private static String likeProbe(View root) {
        int[] stat = new int[4];   // 0 描述命中 1 尺寸通过 2 在屏通过 3 全部通过
        probeLike(root, 0, stat);
        return "（树里赞/喜欢节点 " + stat[0] + " 个，尺寸合格 " + stat[1]
                + " 个，在屏 " + stat[2] + " 个，最终 " + stat[3] + " 个）";
    }

    private static void probeLike(View node, int depth, int[] stat) {
        if (node == null || depth > MAX_DEPTH) {
            return;
        }
        String desc = likeDescOf(node);
        if (!desc.isEmpty() && (desc.contains("赞") || desc.contains("喜欢"))) {
            stat[0]++;
            boolean sizeOk = node.getWidth() >= dp(node, 20) && node.getWidth() <= dp(node, 220);
            if (sizeOk) {
                stat[1]++;
                boolean on = onScreenArea(node);
                if (on) {
                    stat[2]++;
                    if (!desc.contains("评论") && !desc.contains("分享") && !desc.contains("收藏")) {
                        stat[3]++;
                    }
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                probeLike(group.getChildAt(i), depth + 1, stat);
            }
        }
    }

    /** 收「像点赞按钮」的控件（描述里带赞/喜欢，且尺寸像图标）。 */
    private static void collectLikeCandidates(View node, int depth, List<View> out) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 10 || !onScreenArea(node)) {
            return;
        }
        // 评论区里每一行都有颗心，类名是 CommentTopActionButtonsImageView，
        // 描述同样是「赞」、尺寸同样像图标 —— 之前被当成视频点赞键收进来，
        // 真机日志里就是「点击坐标 = (1008,2415) 目标 CommentTopActionButtonsImageView」，
        // 用户看到的则是「点赞点错了，我要点的是视频的爱心」。
        // 视频点赞键永远只在右侧操作栏，评论区的心一律不算。
        String cls = node.getClass().getSimpleName();
        if (cls.contains("Comment") || cls.contains("TopAction")) {
            return;
        }
        String desc = likeDescOf(node);
        if (!desc.isEmpty() && (desc.contains("赞") || desc.contains("喜欢"))
                && !desc.contains("评论") && !desc.contains("分享") && !desc.contains("收藏")
                && node.getWidth() >= dp(node, 20) && node.getWidth() <= dp(node, 220)) {
            // 再加一道位置门槛：右侧操作栏实测 x≈900 起（屏宽 1080 的 83%）。
            // 只收 75% 以右的，横向偏中间的一律不是视频爱心。
            int[] at = new int[2];
            node.getLocationOnScreen(at);
            android.util.DisplayMetrics dm = node.getResources().getDisplayMetrics();
            if (at[0] + node.getWidth() / 2 < dm.widthPixels * 0.75f) {
                return;
            }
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
        sReplyResetTry = 0;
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
        openCommentWithRetry(activity, decor, entry, text, seq, 0);
        return true;
    }

    /**
     * 开面板 + 后续链路，带一次整链重试。
     *
     * <p>为什么需要重试：换页那一瞬间派发的点击经常被吞 —— 手里的入口坐标还是
     * 上一条视频的、播放器又在做转场动画，事件落到空处。以前一次没开就整条放弃，
     * 用户看到的就是「有的视频能评、有的不能」，而且日志里只有一句「没打开」。
     * 隔 1.6 秒重新取入口、整条链再走一次，基本都能开。
     */
    private static void openCommentWithRetry(final Activity activity, final View decor,
                                             final View entry, final String text,
                                             final int seq, final int retry) {
        if (activity == null || activity.isFinishing() || seq != sSeq.get()) {
            sCommentBusy = false;
            return;
        }
        // 每一轮开始都先按「一级评论」算：真进了回复态再翻成 true。
        // 反过来的话，上一轮残留的 true 会让这一轮的一级评论又被记成回复。
        if (retry == 0) {
            CommentSender.setKeepReply(false);
        }
        // 开面板之前先确认它真的是关着的。
        //
        // 如果上一条的收盘没生效（面板还挂着），这时候去「点评论入口」，
        // 那一下其实点在了评论列表上 —— 抖音当成「点这条评论的回复」，
        // 输入框直接变「回复 @某人」，发出去自然就成回复了。
        // 用户看到的就是「怎么每条都是回复第一条评论」。
        // ★ 2026-12-08 真机链路：上一轮收盘没关干净 → 面板还开着 →
        // 这时候去点「评论图标」的屏幕坐标，实际落在评论列表上 →
        // 抖音当成「点这条评论的回复」→ 输入框变「回复 @某人」→
        // 列表被压扁、发送键找不到、这条评论发不出去。用户看到的就是
        // 「没看到发送评论，就跳键盘了」。
        // 所以：**必须确认面板真的关掉了才点入口**，关不掉就跳过这条，绝不硬点。
        if (commentPanelOpenAny(activity)) {
            if (retry < 2) {
                Logs.add("大肥鱼评论：面板还开着，先收起再点入口（第 " + (retry + 1) + " 次）");
                closePanelHard(activity);
                HANDLER.postDelayed(
                        () -> openCommentWithRetry(activity, decor, entry, text, seq, retry + 1),
                        800L);
                return;
            }
            Logs.add("大肥鱼评论：面板关不掉，这条跳过（硬点会变成回复某人）");
            sCommentBusy = false;
            HANDLER.postDelayed(FatFishHook::doScroll, 700L);
            return;
        }
        final View freshEntry = retry == 0 ? entry : findCommentEntry(decor);
        if (freshEntry == null) {
            Logs.add("大肥鱼评论：重试时已经找不到评论入口了，这条不评了");
            sCommentBusy = false;
            return;
        }
        openPanelAsync(activity, decor, freshEntry, open -> {
          try {
            if (!open) {
                if (retry < 1) {
                    Logs.add("大肥鱼评论：评论区没打开，0.9 秒后再试一次");
                    HANDLER.postDelayed(() -> openCommentWithRetry(activity, decor, freshEntry,
                            text, seq, retry + 1), 900L);
                    return;
                }
                Logs.add("大肥鱼评论：评论区没打开，这条不评了");
                if (panelStillOpen(decor)) {
                    closePanelHard(activity);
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
        final View icon = iconInside(hit, 0);
        // ★ 2026-12-13 用户报「为什么会点到收藏跟分享」。
        // 根因：评论入口有时抓到的是**整列右侧操作栏**（头像/点赞/评论/收藏/分享），
        // 点它的中心正好是「收藏」那颗星。所以只要摸到评论图标，就只用图标本身，
        // 绝不再拿整列容器去点。
        final View aim = icon != null ? icon : hit;
        final int before = textNodeCount(decor, 0);
        Logs.add("大肥鱼评论：点评论入口 " + describeEntry(hit)
                + (icon == null ? "（没摸到图标）" : " 图标=" + describeEntry(icon)));

        // 两种落点 × 两种派发，一共四步，按「昨天验证过的顺序」排前面。
        // 容器中心：前天跑通的那套（down/up 落在整列容器上，抖音自己也认数字区）；
        // 图标中心：今天验证点赞有效的那套（精确坐标只有落在图标上才算点中）。
        // 每步都单独验证，日志里会写「第 N 步开了」，跑几天就知道该留哪条。
        stepOpenPanel(activity, decor, before, aim, icon, 0,
                new int[]{0}, cb);
    }

    /** 第 step 步：0 容器屏幕 / 1 容器本地 / 2 图标屏幕 / 3 图标本地。 */
    private static void stepOpenPanel(final Activity activity, final View decor,
                                      final int before, final View hit, final View icon,
                                      final int step, final int[] used, final PanelCb cb) {
        // 只保留三步：图标·屏幕坐标 → 容器·屏幕坐标 → 无障碍点击。
        // 「控件坐标系」和「performClick」实测在这台机器上一次都没成功过，
        // 全跑完要 21 秒，翻页被它拖死；砍掉后失败成本降到约 10 秒。
        // ★ 2026-12-10 加了第 4 步：系统级点击（root 通道）。
        // 真机统计：10 条里有 1 条前四步全被吞（进程内派发在这台机器上本来就不稳），
        // 只有 input tap 和手指完全同路。这一步是把它捞回来的最后机会。
        if (step > 4) {
            cb.done(false);
            return;
        }
        // 落点顺序按真机日志重排（2026-12-07 连跑十几次的统计）：
        // 第 0 步容器·屏幕坐标 是唯一真正点开过面板的一步（两次实测都落在这里），
        // 图标·屏幕坐标只当第二手，控件坐标系（tapLocal）在这台机器上一次都没成功过。
        View target = step == 1 && icon != null ? icon : hit;

        if (step == 2) {
            // 第 3 步：直接向控件自己派发触摸（用它自己的内坐标系）。
            //
            // 2026-12-07 真机定位到的硬骨头：屏幕是 1080x2400，右侧评论图标
            // 肉眼在 y≈1960，可 getLocationOnScreen 报的是 y≈1410 —— 差 550px。
            // 按屏幕坐标点，实际点到的是视频画面中部的空白，日志里就是连着几次
            // 「评论区没打开，这条不评了」。控件内坐标不经过这套换算，命中就是命中。
            Logs.add("大肥鱼评论：第 3 步 向控件自身派发");
            boolean ok = touchHost(hit, hit);
            if (!ok && icon != null) {
                ok = touchHost(icon, icon);
            }
            awaitPanel(activity, decor, before, android.os.SystemClock.uptimeMillis() + 1800L, 0,
                    open -> {
                        if (open) {
                            Logs.add("大肥鱼评论：第 3 步点开了评论区");
                            logPanelFound(activity);
                            cb.done(true);
                            return;
                        }
                        stepOpenPanel(activity, decor, before, hit, icon, step + 1, used, cb);
                    });
            return;
        }

        if (step == 3) {
            // 第三条通道：无障碍 ACTION_CLICK。
            // 抖音整套控件都带 content-desc（说明它认真做了无障碍），
            // 这条走的就是它自己给读屏留的点击入口，不经过输入分发。
            Logs.add("大肥鱼评论：第 5 步 无障碍点击");
            boolean ok = false;
            try {
                ok = target.performAccessibilityAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null);
            } catch (Throwable ignored) {
            }
            if (!ok) {
                stepOpenPanel(activity, decor, before, hit, icon, step + 1, used, cb);
                return;
            }
            awaitPanel(activity, decor, before, android.os.SystemClock.uptimeMillis() + 3000L, 0,
                    open -> {
                        if (open) {
                            Logs.add("大肥鱼评论：第 5 步点开了评论区");
                            logPanelFound(activity);
                            cb.done(true);
                            return;
                        }
                        stepOpenPanel(activity, decor, before, hit, icon, step + 1, used, cb);
                    });
            return;
        }
        if (step == 4) {
            // 第 7 步：系统级点击。走 root 文件守护进程 → input tap，
            // 焦点、触摸分发、手势识别全由系统走一遍，和手指同路。
            // 这是唯一不经过模块进程 View 层的一条通道。
            View aim = icon != null ? icon : hit;
            int[] at = new int[2];
            aim.getLocationOnScreen(at);
            float cx = at[0] + aim.getWidth() / 2f;
            float cy = at[1] + aim.getHeight() / 2f;
            android.util.DisplayMetrics dm = decor.getResources().getDisplayMetrics();
            if (cy <= 0 || cy >= dm.heightPixels || cx <= 0 || cx >= dm.widthPixels) {
                // ★ 2026-12-13 用户报「点评论变成点到分享」：右侧操作栏从上到下是
                // 点赞 / 评论 / 收藏 / 分享，按比例猜一个点必然有猜中分享的时候。
                // 坐标离屏就老实失败，宁可这条不评，也绝不盲点右侧那一列。
                Logs.add("大肥鱼评论：第 7 步 入口坐标离屏，放弃（不盲点操作栏）");
                cb.done(false);
                return;
            }
            boolean fired = systemTap(cx, cy);
            Logs.add("大肥鱼评论：第 7 步 系统级点击评论入口 "
                    + (int) cx + "," + (int) cy + (fired ? "" : "（通道不可用）"));
            if (!fired) {
                cb.done(false);
                return;
            }
            awaitPanel(activity, decor, before, android.os.SystemClock.uptimeMillis() + 3500L, 0,
                    open -> {
                        if (open) {
                            Logs.add("大肥鱼评论：第 7 步点开了评论区");
                            logPanelFound(activity);
                        }
                        cb.done(open);
                    });
            return;
        }
        if (step == 5) {
            // 第四条：点击监听（onClick 链），兜住「挂在外层容器上」的情况
            Logs.add("大肥鱼评论：第 6 步 点击监听");
            View clickable = nearestClickable(target);
            boolean ok = clickable != null && clickable.performClick();
            if (!ok) {
                cb.done(false);
                return;
            }
            awaitPanel(activity, decor, before, android.os.SystemClock.uptimeMillis() + 2500L, 0,
                    open -> {
                        if (open) {
                            Logs.add("大肥鱼评论：第 6 步点开了评论区");
                            logPanelFound(activity);
                        }
                        cb.done(open);
                    });
            return;
        }
        // 全部走屏幕坐标：tapLocal 在 ColorOS + 41.5 上一次都没点开过面板。
        //
        // ★ 等 3.2 秒，不是 1.5 秒。面板渲染实测要 2.5~4 秒（记忆里的老约束），
        // 1.5 秒的 deadline 让**第一次点击永远被判成「没打开」**，于是自动往下走
        // 第二步再点一次 —— 第二下落在正在展开的面板上，抖音当成「点这条评论的回复」，
        // 输入框变成「回复 @某人」。用户看到的就是「评论区没有精准评论视频」。
        // 真机日志对得上：19:40:57.523 点入口 → 19:40:59.466 第 1 步 → 19:40:59.843
        // 第 2 步才报打开，中间那次点击就是元凶。
        boolean local = false;
        if (step > 0) {
            Logs.add("大肥鱼评论：第 " + step + " 步 屏幕坐标"
                    + (target == icon ? "·图标" : "·容器"));
        }
        if (local) {
            tapLocal(target);
        } else {
            touch(decor, target);
        }
        awaitPanel(activity, decor, before, android.os.SystemClock.uptimeMillis() + 3200L, 0,
                open -> {
                    if (open) {
                        used[0] = step;
                        Logs.add("大肥鱼评论：第 " + (step + 1) + " 步点开了评论区");
                        logPanelFound(activity);
                        cb.done(true);
                        return;
                    }
                    stepOpenPanel(activity, decor, before, hit, icon, step + 1, used, cb);
                });
    }


    /**
     * 轮询等面板出现。每 250ms 一次，绝不 sleep —— 主线程一睡，抖音就 ANR。
     *
     * @param round 已经查了几轮，用来降低全树计数的频率
     */
    /**
     * 面板「没打开」时的一次性诊断。
     *
     * <p>2026-12-10 真机现场：截图里面板明明开着（底部「有爱评论，说点儿好听的」），
     * 代码判「没打开」→ 再点一次入口 → 那一下落进评论列表 →
     * 抖音当成「点这条评论的回复」→ 输入框变「回复 @某人」→
     * 之后每条都成了回复。也就是说「一直只评第一条评论」的根，
     * 是这条判定失败后多出来的第二下点击。
     *
     * <p>所以失败时必须留下证据：几个窗口、各自可见性、四条子判定谁命中。
     */
    private static void logPanelProbe(Activity activity) {
        try {
            View main = decorOf(activity);
            List<View> roots = allRoots(activity);
            StringBuilder sb = new StringBuilder("大肥鱼评论诊断：判面板失败 窗口=")
                    .append(roots.size()).append(" 个");
            int i = 0;
            for (View r : roots) {
                i++;
                sb.append("\n  #").append(i).append(' ')
                        .append(r.getClass().getSimpleName())
                        .append(" vis=").append(r.getWindowVisibility())
                        .append(" onScreen=").append(onScreen(r))
                        .append(r == main ? " [主窗口]" : "")
                        .append(" 结构=").append(commentPanelOpenByStructure(r))
                        .append(" 提示字=").append(hasCommentPromptText(r, 0))
                        .append(" hint=").append(hasCommentHintInput(r));
            }
            Logs.add(sb.toString());
        } catch (Throwable t) {
            Logs.add("大肥鱼评论诊断：判面板失败，探针也炸了 "
                    + t.getClass().getSimpleName());
        }
    }

    private static void awaitPanel(final Activity activity, final View decor, final int baseline,
                                   final long deadline, final int round, final PanelCb cb) {
        // ★ 2026-12-13：用户报「每条都在回复别人的第一条评论」。
        // 现场证据：日志里出现「第 2 步点开了评论区」，而输入框 hint 直接就是
        // 「回复 @<置顶评论作者>」。
        // 真相是**入口被点了两次**：第一步其实已经把面板点开了，
        // 但 commentPanelOpenAny 靠文案判定，此刻列表还没铺、文字还没有，
        // 判成「没开」→ 第二步再点一下，这一下落在第一条评论的「回复」上
        // → 抖音进入回复态、列表被压扁 → 后面不管怎么挑，回复的都是这一条。
        // 面板只要打开，输入框（CommentMentionEditText）就一定在树上，
        // 这个信号比文案稳得多，所以先认它。
        if (commentPanelOpenAny(activity) || panelInputAlive(activity)) {
            cb.done(true);
            return;
        }
        if (android.os.SystemClock.uptimeMillis() >= deadline) {
            logPanelProbe(activity);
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
        if (node == null || depth > 10) {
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
        if (node == null || depth > MAX_DEPTH || out.size() >= 6 || !node.isShown()) {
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
                // ★ 2026-12-07 排除「顶部操作按钮」：抖音在某些视频页（横屏、图文、
                // 纪录片长视频）会在屏幕上方再放一颗 CommentTopActionButtonsImageView。
                // 它的 desc 同样是「评论」、x 也靠右，以前一直被当成右侧栏入口 ——
                // 日志里「点 (876,889) 目标 CommentTopActionButtonsImageView」点了十几次
                // 都不开面板，然后白等 30 秒看门狗强制解锁。真正的入口是右侧栏的
                // FeedCommentImageView（y 在屏幕下半部、和点赞/收藏/分享站成一列）。
                String cls = node.getClass().getName();
                if (cls.contains("TopAction")) {
                    return;
                }
                // 命中的常是「图标 + 数字」的整列容器（如 LinearLayout e4n / e59）。
                // **真正 clickable 的是这个容器，里面的 ImageView 是 clickable=false**。
                // 2026-12-07 实测 dump：
                //   LinearLayout id=e59  clickable=true   bounds [900,1385][1080,1586]
                //   ImageView   id=e0m  clickable=false  bounds [936,1409][1044,1517]
                // 早先这里用 iconInside() 故意「摸到图片本身去点」，结果把事件派发给一个
                // 根本不接受点击的 ImageView —— 日志「点评论入口 → 评论区没打开」就是这么来的。
                // 现在取 clickable 的那个（容器自己优先），点它才和手指一致。
                View target = clickTarget(node);
                out.add(target != null ? target : node);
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
        if (view == null || depth > MAX_DEPTH) {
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
    /**
     * 按「只可能出现在评论面板里」的文字认面板。
     *
     * <p>版本之间文案一直在换：以前是「N条评论」，41.5 变成「评论 375」，
     * 输入框的类名也从普通 EditText 变成 CommentMentionEditText。
     * 所以这里不锚死一句话，而是收几个特征词，命中任意一个就算：
     * 「评论 + 数字」「全部评论 / 暂无评论 / 有爱评论」「回复」「发送」。
     * 首页/视频页没有这些字（右侧只有图标和数字，没有「回复」），不会误判。
     */
    private static boolean panelTextMarks(View root) {
        if (root == null) {
            return false;
        }
        boolean[] marks = new boolean[1];
        scanPanelText(root, 0, marks);
        return marks[0];
    }

    private static void scanPanelText(View node, int depth, boolean[] marks) {
        if (node == null || depth > MAX_DEPTH || marks[0]) {
            return;
        }
        CharSequence text = null;
        if (node instanceof android.widget.TextView) {
            text = ((android.widget.TextView) node).getText();
        }
        if (text != null && text.length() > 0 && visibleOnScreen(node)) {
            String t = text.toString().trim();
            if (t.length() <= 24 && (t.equals("发送")
                    || t.contains("全部评论") || t.contains("暂无评论")
                    || t.contains("有爱评论") || t.contains("条评论")
                    || (t.startsWith("评论") && t.matches("评论\\s*\\d+.*")))) {
                marks[0] = true;
                return;
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                scanPanelText(group.getChildAt(i), depth + 1, marks);
            }
        }
    }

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
                    "有爱评论", "说点儿好听", "条评论", "条评论，", "发送"});
            if (hit != null && visibleOnScreen(hit)) {
                return true;
            }
            // 现版本（41.5）的面板标题写的是「评论 375」——「条评论」这个说法已经被改掉了。
            // 只按老文案认，就会出现「面板明明开着，代码说没开」，
            // 于是每一步都再点一次，刚好把刚开的面板又关掉，最后报「评论区没打开」。
            // 这里补一组按结构算的锚点：带数字的「评论 N」、以及出现「回复」这种只有
            // 评论列表才有的动作词。
            if (panelTextMarks(decor)) {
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
        if (node == null || depth > MAX_DEPTH) {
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
                closePanelHard(activity);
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
        if (attempt == 0) {
            sPanelReopened = false;     // 每条视频允许重开一次面板
            sCommentScrolled = false;   // 每条视频重新算「滑没滑过」
        }
        // ★ 2026-12-08 真机复现的根因（截图 + 日志双证）：
        // 面板一旦停在「回复 @某人」态，抖音会把评论列表**压成一条** ——
        // 屏幕上只剩「评论 36 / AI 解析」和输入框，一个「回复」都没有，
        // 连右上角 × 都一起消失（日志正好是「找回复 候选=0」＋「面板 × 没找到」）。
        // 这个态会跨视频、跨重启一直留着，所以「自动评论」从某一条起就再也不发。
        // 先把它清回一级评论态（收键盘 → 列表重新铺开），再去找回复按钮。
        View root = panelRoot(activity);
        if (root == null) {
            abortComment(activity, "读不到界面，放弃这次评论");
            return;
        }
        // 进面板第一件事曾经是「把键盘彻底收掉」。2026-12-10 真机反证这个做法是自伤：
        // 抖音打开评论面板时**自己就会弹键盘**（点完评论图标 mInputShown=true 实测），
        // 「发送」按钮只在键盘弹着时有 —— 我们一进面板就收键盘，
        // 等于把唯一能让发送键存在的状态亲手收掉，之后点输入栏再也弹不回来
        // （真机日志：落点 1/5…5/5 全「没弹键盘」）。
        // 现在改成按目标分流：
        //   评视频 → 键盘留着，直接写字 + 点发送；
        //   回复评论 → 键盘占位会把评论列表挤扁、回复按钮渲染不出来，必须先收。
        // 这里先不动键盘，等下面判完 wantReply 再决定。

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
        if (wantReply) {
            // 只有「找回复按钮」才需要把列表铺开：键盘在，列表会被挤成 0 高。
            forceHideIme(activity);
            android.os.SystemClock.sleep(260L);
            // 面板被压扁时列表是不渲染的，先拖回来再找，否则必然是 0 个。
            expandPanelIfCollapsed(activity, root);
        } else {
            Logs.add("大肥鱼评论：保留键盘（" + (imeVisible(activity) ? "已弹着" : "没弹")
                    + "），发送键只在键盘弹起时存在");
        }
        // 这里以前会先「点一下 N条评论标题」，本意是清掉可能残留的回复态。
        // 2026-12-07 真机日志反证：这一下用屏幕坐标派发，落点经常偏到下面的评论行上，
        // 抖音把它当成「点这条评论的回复」—— 于是**自己制造了**「回复 @月光兔」这种状态，
        // 后面再怎么清都是脏的。现在完全不碰它：真要清，交给 clearReplyMention
        // （那里用控件内坐标派发，且会回读 hint 确认）。

        // 单向「只回复」模式下不允许降级成一级评论：
        // 用户设完发现还是评视频，会以为设置没生效。
        boolean replyOnly = wantReply
                && ("reply".equals(Config.commentTarget()) || forced == 1);
        if (wantReply) {
            // ★ 2026-12-08 真机实测的破局点：
            // 面板挂着「回复 @某人」时，抖音会把评论列表压成一条 ——
            // 界面上一个「回复」都没有，代码找多久都是 0 个（日志「候选=0」），
            // 于是每条视频都「跳过」，而且这个状态**不会自己消失**，
            // 整场下来一条评论都发不出去（用户看到的「自动评论不评论了」）。
            // 但真机验证：在这个状态下发一条出去，面板立刻复位
            //（回复按钮回到 3 个、输入框变回「期待你的评论」）。
            // 所以这里不再硬找按钮，直接把这条当成对那个人的回复发出去 ——
            // 既满足「只回复评论」的设置，又顺手把状态清干净。
            String pending = pendingReplyMention(root);
            if (pending != null) {
                Logs.add("大肥鱼评论：面板挂着「" + shorten(pending, 14)
                        + "」，直接接这条（发完会自动复位）");
                // 这是**故意**的回复，保险丝不剪父评论
                CommentSender.setKeepReply(true);
                waitForInput(activity, text, 0, seq);
                return;
            }
            // ★ 2026-12-10 用户反馈「只能评论第一条、不会往下滑筛选」。
            // 旧逻辑是「首屏有回复就不下滑」—— 于是候选永远只有置顶那两三行，
            // picker 再怎么随机也只是在第一条附近打转。现在改成**一定下滑**：
            // 滑 1~2 屏换一批评论，滑完再挑；滑完是空的才回滑兜底。
            // 下滑走系统级 swipe（面板不认进程内手势），只动列表，不动视频。
            if (attempt == 0) {
                int times = 1 + (int) (Math.random() * 2);      // 1~2 屏
                Logs.add("大肥鱼评论：先下滑 " + times + " 屏换一批评论再挑");
                scrollCommentList(activity, times);
                sCommentScrolled = true;
                List<View> after = new ArrayList<>();
                collectReplyCandidates(root, after, 0);
                if (after.isEmpty()) {
                    Logs.add("大肥鱼评论：滑完这屏没有「回复」，回滑一屏找");
                    scrollCommentList(activity, -1);
                } else {
                    Logs.add("大肥鱼评论：下滑后拿到 " + after.size() + " 个「回复」候选");
                }
                // 不刷新 root：滑动只改变列表内容，面板这棵 View 树还是同一棵，
                // 重新取反而可能拿到别的窗口。
            }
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
                            if (at >= 0
                                    && tapReplyThenActive(activity, root, freshButtons.get(at))) {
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
            // ★ 2026-12-09：「找到按钮」不等于「点中了」。
            // 以前这里点一下就往下走，点空 / 点到折叠入口时 hint 根本没变，
            // 后面照样往输入框写字 —— 用户看到的就是「点了一下，没有评论」。
            // 现在改成逐个候选试，每个都要求输入框 hint 变成「回复 @某人」：
            // 宁可这一条不发，也不要把一级评论发到错的地方。
            if (reply != null && replyToSomeComment(activity, root, text, seq)) {
                return;
            }
            if (reply != null) {
                Logs.add("大肥鱼评论：这一屏的「回复」都没点进回复态，改用评视频");
            } else {
                Logs.add("大肥鱼评论：这屏没找到可回复的评论"
                        + (replyOnly ? "，这条跳过" : "，改评视频"));
            }
            if (replyOnly) {
                // ★ 2026-12-13 用户报「还没评论完就刷下一个视频」。
                // 原来这里直接收盘跳过：回复模式找不到可回复的评论就不发，
                // 手机上看就是「面板一关、视频就翻，一句话都没发」。
                // 现在降级成评视频：输入框已经在这儿，写字发出去总比空过一条强。
                Logs.add("大肥鱼评论：这屏确实没有可回复的评论，降级评视频");
            }
        }
        Logs.add("大肥鱼评论：评论视频");
        goForVideoComment(activity, root, text, seq);
    }

    /**
     * 「评视频」最后一步的决策：现在这个输入框是不是一级评论态。
     *
     * <p>抖音的评论面板是复用的，上一轮点了「回复」，下一轮打开面板，
     * 输入框的 hint 还是「回复 @周曔渕」，这时候写字发出去就是一条回复 ——
     * 现象就是「怎么每次都回第一条评论」。
     *
     * <p>真机实测（41.5，2026-12-07）：hint 挂着「回复 @某某」时随便打一段字发出去，
     * 它会成为**那个人楼下的回复**；而**一发完，底部输入栏立刻变回
     * 「发条评论，和大家一起讨论」** —— 也就是说这条回复自己就把状态清掉了。
     * 所以「清不掉就丢弃」是最亏的做法：一条都发不出去，还白等两次重开。
     * 现在改成顺水推舟：这条按回复发出去（内容本来就是通用短评），
     * 下一条视频打开面板就是干净的一级评论态，评视频自然就发生了。
     */
    private static void goForVideoComment(final Activity activity, View root,
                                          final String text, final int seq) {
        // 面板挂着待回复时**不要**再走「点标题 / 收键盘 / 派发返回」那一串试探：
        // 那三招在 41.5 上从来没成功过，只会白等 3 秒、还把键盘反复拉起收起
        // （用户看到的「输入框一直在弹」）。直接发出去，发完状态自己就清了。
        //
        // ★ 2026-12-10 用户报「设成只评视频，却一直在回复第一条评论，永远发不出一级评论」。
        // 原因就在这里：残留的「回复 @X」状态被当成正常态顺势发出去 ——
        // 发出去的每条都是回复，且都回同一个人（就是那个残留对象）。
        // 现在先**真正清一次**：系统级 BACK（adb keyevent 4 实测：收键盘、回复态自清、
        // 面板不关）。清干净就当成一级评论发；确实清不掉才顺水推舟（下一条一定干净）。
        String pending = pendingReplyMention(root);
        if (pending != null) {
            Logs.add("大肥鱼评论：面板挂着「" + shorten(pending, 14) + "」，先清成一级评论态");
            for (int i = 0; i < 2; i++) {
                systemKey(4);
                android.os.SystemClock.sleep(420L);
                Activity now = currentActivity();
                if (now == null || now.isFinishing() || seq != sSeq.get()) {
                    abortComment(activity, "视频已切换，放弃这次评论");
                    return;
                }
                if (!commentPanelOpenAny(now)) {
                    // BACK 连面板一起关掉了：重开一次，重开得到的一定是一级评论态
                    Logs.add("大肥鱼评论：清态时面板被一起关掉，重开一次");
                    finishCommentPanel(now);
                    return;
                }
                View r2 = panelRoot(now);
                if (pendingReplyMention(r2) == null) {
                    Logs.add("大肥鱼评论：回复态已清掉，这条按一级评论发");
                    // 键盘刚被 BACK 收掉 → 发送键也随之消失，先点输入栏重新拉起
                    activateInput(now);
                    waitForInput(now, text, 0, seq);
                    return;
                }
            }
            Logs.add("大肥鱼评论：回复态两次都没清掉，顺势按回复发出去（这条发完就复位）");
            // ★ 2026-12-10 修：这里以前**没有 return**，会继续走下面的 clearReplyMention，
            // 于是刚判定「清不掉」，转头又点标题 / 收键盘 / 发 BACK 重清一遍 ——
            // 真机日志正好是「点标题没清掉 → 系统级返回也没清掉 → 三招都没清掉」
            // 连发三条，之后输入框直接消失（面板被折腾坏了），评论必然发不出去。
            // 清不掉就干脆发出去：发完抖音自己复位，下一条就是干净的一级评论态。
            waitForInput(activity, text, 0, seq);
            return;
        }
        // 没挂待回复：再确认一次输入框是一级评论态（有的版本会残留 @ 片段）
        if (clearReplyMention(activity, root)) {
            waitForInput(activity, text, 0, seq);
            return;
        }
        // 下面这段「关面板重开」曾经是唯一出路，实测在 41.5 完全无效：
        // 重开后面板仍然是「回复 @某某」（回复态不在面板实例上）。
        // 留着以备别的版本真需要，默认关掉。
        if (REPLY_RESET_ON && sReplyResetTry < 1) {
            sReplyResetTry = 1;
            Logs.add("大肥鱼评论：回复态清不掉，关掉面板重开一次");
            back(activity);
            HANDLER.postDelayed(() -> {
                if (seq != sSeq.get()) {
                    sCommentBusy = false;
                    HANDLER.postDelayed(FatFishHook::doScroll, 400L);
                    return;
                }
                Activity now = sCurrent;
                View dec = now == null || now.getWindow() == null
                        ? null : now.getWindow().getDecorView();
                View entry = dec == null ? null : findCommentEntry(dec);
                if (entry == null) {
                    Logs.add("大肥鱼评论：重开时找不到入口，这条不评了");
                    sCommentBusy = false;
                    HANDLER.postDelayed(FatFishHook::doScroll, 400L);
                    return;
                }
                openCommentWithRetry(now, dec, entry, text, seq, 0);
            }, 1000L);
            return;
        }
        Logs.add("大肥鱼评论：输入框仍挂着回复对象，这条顺势按回复发出去（发完状态就清了）");
        waitForInput(activity, text, 0, seq);
    }

    /**
     * 面板顶部那行「评论 N」标题。
     *
     * <p>41.5 里它**没有文字**，只有无障碍描述「评论44，按钮」——
     * 所以按「条评论」「评论 375」这类文案去找永远找不到，
     * 而点这一行正是抖音自己「取消当前选中的回复对象」的动作。
     * 右侧操作栏那个评论图标是同一句描述，但它不在面板窗口里，不会误命中。
     */
    private static View findCommentHeader(View root) {
        if (root == null) {
            return null;
        }
        List<View> hits = new ArrayList<>();
        collectCommentHeader(root, 0, hits);
        if (hits.isEmpty()) {
            return null;
        }
        // 面板里可能同时有「评论N，按钮」的多个副本，取最靠上的那个（标题在列表上面）
        View best = hits.get(0);
        int[] at = new int[2];
        best.getLocationOnScreen(at);
        for (View v : hits) {
            int[] cur = new int[2];
            v.getLocationOnScreen(cur);
            if (cur[1] < at[1]) {
                best = v;
                at = cur;
            }
        }
        return best;
    }

    private static void collectCommentHeader(View node, int depth, List<View> out) {
        // 这里**不能**用 isShown()：面板被压扁时，标题明明在屏幕上（uiautomator 能抓到
        // 「评论 73」），但 View.isShown() 会因为上层容器状态返回 false，
        // 于是「点标题清回复态」这一招从来没真正执行过（日志：面板顶部没找到「N条评论」标题）。
        if (node == null || depth > MAX_DEPTH || out.size() >= 6
                || node.getVisibility() != View.VISIBLE) {
            return;
        }
        CharSequence cd = node.getContentDescription();
        String d = cd == null ? "" : cd.toString().trim();
        if (d.endsWith("按钮") && d.startsWith("评论")
                && d.matches("评论\\s*\\d*.*") && node.getWidth() > 0) {
            out.add(node);
            return;
        }
        // 41.5 的面板顶部**没有** desc，只有一行纯文字「6条评论」「评论 375」。
        // 之前只认上面那条 desc 规则，于是 findCommentHeader 恒为 null，
        // 「点标题清回复态」这一招从来没真正执行过 —— 日志里也就一直是
        // 「点标题没清掉」甚至根本走不到那一步。
        if (node instanceof android.widget.TextView && node.getWidth() > 0) {
            CharSequence tx = ((android.widget.TextView) node).getText();
            String t = tx == null ? "" : tx.toString().trim();
            if (t.length() <= 12 && (t.matches("\\d+\\s*条评论")
                    || t.matches("评论\\s*\\d+") || "条评论".equals(t))) {
                out.add(node);
                return;
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectCommentHeader(group.getChildAt(i), depth + 1, out);
            }
        }
    }

    /**
     * 清掉输入框里残留的「回复 @某人」状态。
     *
     * <p>抖音的评论面板是复用的：上一轮点了「回复」，下一轮打开面板，
     * 输入框 hint 还是「回复 @某某」，此时写入并发送就成了一条回复。
     * 面板里那个 @ 片段的右侧有个「关闭」，点掉它才回到一级评论输入态。
     *
     * @return true 表示已经是一级评论状态（或本来就没有回复状态）
     */
    private static boolean clearReplyMention(Activity activity, View root) {
        android.widget.EditText input = findEditText(root);
        if (input == null) {
            // 传进来的 root 可能是面板重建前的旧引用 —— 只要在评论列表上滑一下，
            // 抖音就会把整个面板 View 重建一遍，旧引用里的 EditText 已经不在树上。
            // 以前这里直接 return false，于是每条评论都被判「回复状态清不掉」丢掉，
            // 日志里就是「评论视频」下一行直接「回复状态清不掉」，中间连 hint 都没有。
            View fresh = panelRoot(activity);
            input = findEditText(fresh);
            if (input == null) {
                // 现在确实还没有输入框：交给 waitForInput 去等它出现，
                // 那里会重新取 root 并处理「回复态」。
                return true;
            }
            root = fresh;
        }
        CharSequence cs = input.getHint();
        String hint = cs == null ? "" : cs.toString();
        if (!hint.startsWith("回复") && !hint.contains("@")) {
            return true;
        }
        Logs.add("大肥鱼评论：输入框还挂着「" + shorten(hint, 12) + "」，先清掉回复状态");

        // 第 1 招：先把输入框点活（让键盘弹起来），再点面板顶部「N条评论」标题。
        //
        // 2026-12-07 手动复现结论：
        //   「回复 @云端上的夏猫」+ 键盘弹起  →  点「6条评论」  →  hint 变回「期待你的评论」，面板不关。
        // 之前这招"点了没清掉"，两个原因：
        //   a) 没先让键盘弹起来，抖音在未聚焦态不认这个手势；
        //   b) 用的是屏幕坐标派发，而这台机器 getLocationOnScreen 的 y 偏了约 550px，
        //      点出去落在别处 —— 现在改向控件自身派发（内坐标系），不再受偏差影响。
        touchHost(input, input);
        android.os.SystemClock.sleep(420L);
        View header = findCommentHeader(root);
        if (header != null) {
            touchHost(header, header);
            if (awaitCleanHint(input, 600L)) {
                Logs.add("大肥鱼评论：点「N条评论」标题后恢复成一级评论输入态");
                return true;
            }
            Logs.add("大肥鱼评论：点标题没清掉，换收键盘");
        } else {
            Logs.add("大肥鱼评论：面板顶部没找到「N条评论」标题，直接收键盘");
        }

        // 第 2 招：收键盘。
        //
        // 这是本轮最关键的发现：抖音的回复态挂在「输入法可见」这个状态上，
        // **键盘一收就复位**。真机上按一次返回键（只收键盘、面板还在）后
        // hint 立刻从「回复 @X」变成「期待你的评论」，这就是证据。
        // 进程内能做的等价动作就是 hideSoftInput。
        hideKeyboard(activity, input);
        if (awaitCleanHint(input, 600L)) {
            Logs.add("大肥鱼评论：收起键盘后恢复成一级评论输入态");
            return true;
        }

        // 第 3 招：走 root 通道发一次**系统级**返回键。
        //
        // 2026-12-07 真机对照结论：同一个回复态，
        //   adb shell input keyevent 4  → hint 立刻变回「期待你的评论」，面板不关（只收键盘）
        //   进程内 hideSoftInput / dispatchKeyEvent(BACK) / 点标题 → 全部无效
        // 差别只在「事件是不是从系统注入的」：收键盘是输入法的事，进程内改不动它。
        // 正好模块 App 已经有 root 通道（TapReceiver），直接请它跑 input keyevent 4。
        // 只在键盘确实弹着的时候按，否则这一下会把面板关掉。
        // 只有确认评论面板还开着才发系统返回：面板已经关了还按，
        // 退掉的就是整个抖音（真机现象：跑着跑着直接回桌面）。
        if (imeVisible(activity) && commentPanelOpenAny(activity)) {
            rootKeyViaApp(4);
            if (awaitCleanHint(input, 1200L)) {
                Logs.add("大肥鱼评论：系统级返回键后恢复成一级评论输入态");
                return true;
            }
            Logs.add("大肥鱼评论：系统级返回键也没清掉，继续试窗口派发");
        }

        // 第 4 招：给窗口派发一次真实 BACK。
        // 注意不是 activity.onBackPressed()——那是直接把面板关掉；
        // BACK 键会先被输入法吃掉（收键盘），回复态顺势复位，面板留在原地。
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor != null && dispatchBack(decor)) {
            if (awaitCleanHint(input, 600L)) {
                Logs.add("大肥鱼评论：派发返回键后恢复成一级评论输入态");
                return true;
            }
        }

        Logs.add("大肥鱼评论：三招都没清掉回复态，交给上层处理");
        return false;
    }

    /** hint 里没有「回复」「@」就算干净的一级评论输入态。 */
    private static boolean isCleanHint(android.widget.EditText input) {
        if (input == null) {
            return true;
        }
        CharSequence cs = input.getHint();
        String h = cs == null ? "" : cs.toString();
        return !h.startsWith("回复") && !h.contains("@");
    }

    /** 轮询等 hint 变干净。最多 600ms，主线程上停得住。 */
    private static boolean awaitCleanHint(android.widget.EditText input, long ms) {
        long end = android.os.SystemClock.uptimeMillis() + ms;
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (isCleanHint(input)) {
                return true;
            }
            android.os.SystemClock.sleep(80L);
        }
        return isCleanHint(input);
    }

    /** 收起软键盘（不改面板）。 */
    private static void hideKeyboard(Activity activity, View input) {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) activity
                            .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null && input != null) {
                imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 输入法现在是不是弹着的。
     *
     * <p>用来决定「要不要按返回」：键盘弹着时按返回只会收键盘，
     * 面板留着；键盘没弹时按返回会把面板关掉。
     * API 30 以下拿不到 ime inset，按"没弹"处理，宁可少按一次。
     */
    private static boolean imeVisible(Activity activity) {
        try {
            View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            if (decor == null || decor.getRootWindowInsets() == null) {
                return false;
            }
            int bottom = decor.getRootWindowInsets()
                    .getInsets(android.view.WindowInsets.Type.ime()).bottom;
            return bottom > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 请模块 App 用 root 发一次系统级按键（{@code input keyevent N}）。
     *
     * <p>和 {@link #rootTapViaApp} 走同一条广播通道，root 只落在模块身上。
     * 收键盘这类事只有系统注入才认，进程内怎么调都不动。
     */
    private static boolean rootKeyViaApp(final int keyCode) {
        // 先走文件通道（root 守护进程），广播在 ColorOS 上会被 proxyed（实测丢）。
        if (systemCmd("key " + keyCode)) {
            Logs.add("调试：已请守护进程发系统级按键 " + keyCode);
            return true;
        }
        Activity activity = sCurrent;
        if (activity == null) {
            return false;
        }
        try {
            android.content.Intent it = new android.content.Intent("com.doudi.module.TAP");
            it.setPackage("com.doudi.module");
            it.putExtra("cmd", "input keyevent " + keyCode);
            activity.sendBroadcast(it);
            Logs.add("调试：已请模块派发系统级按键 " + keyCode);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 往窗口派发一次 BACK：先被输入法吃掉就只收键盘，否则才走页面返回。 */
    private static boolean dispatchBack(View decor) {
        try {
            long t = android.os.SystemClock.uptimeMillis();
            android.view.KeyEvent down = new android.view.KeyEvent(
                    t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK, 0);
            android.view.KeyEvent up = new android.view.KeyEvent(
                    t, t + 40L, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK, 0);
            boolean a = decor.dispatchKeyEvent(down);
            android.os.SystemClock.sleep(40L);
            boolean b = decor.dispatchKeyEvent(up);
            return a || b;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 输入框同一行里、描述像「关闭/取消」的那个小按钮。 */
    private static View findMentionClose(View root, android.widget.EditText input) {
        int[] at = new int[2];
        input.getLocationOnScreen(at);
        int rowTop = at[1] - dp(input, 24);
        int rowBottom = at[1] + input.getHeight() + dp(input, 24);
        List<View> hits = new ArrayList<>();
        collectCloseButtons(root, 0, rowTop, rowBottom, hits);
        return hits.isEmpty() ? null : hits.get(0);
    }

    private static void collectCloseButtons(View node, int depth, int top, int bottom,
                                            List<View> out) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 3 || !node.isShown()) {
            return;
        }
        CharSequence cd = node.getContentDescription();
        if (cd != null) {
            String d = cd.toString();
            if (d.contains("关闭") || d.equals("取消") || d.contains("移除")) {
                int[] at = new int[2];
                node.getLocationOnScreen(at);
                if (at[1] >= top && at[1] <= bottom
                        && node.getWidth() > dp(node, 12) && node.getWidth() < dp(node, 120)) {
                    out.add(node);
                    return;
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectCloseButtons(group.getChildAt(i), depth + 1, top, bottom, out);
            }
        }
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
            if (tapReplyThenActive(activity, root, reply)) {
                Logs.add("大肥鱼评论：" + (quoted.isEmpty()
                        ? "回复某条评论（没抠到原话，用通用语气）"
                        : "回复「" + shorten(quoted, 16) + "」"));
                replyThenInput(activity, text, quoted, seq);
                return;
            }
            Logs.add("大肥鱼评论：点了回复没进回复态，改用评视频");
        }
        Logs.add("大肥鱼评论：这屏没找到可回复的评论"
                + (replyOnly ? "，这条跳过" : "，改评视频"));
        if (replyOnly) {
            finishCommentPanel(activity);
            return;
        }
        Logs.add("大肥鱼评论：评论视频");
        goForVideoComment(activity, root, text, seq);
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
        // 走到这里说明「回复」按钮已经点中、hint 已确认变成「回复 @某人」，
        // 是货真价实的回复，保险丝要放过父评论。
        CommentSender.setKeepReply(true);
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
        View hit = pickReplyButton(root);
        if (hit != null) {
            return hit;
        }
        // 兜底：面板可能被拆到两个窗口里（评论列表一个、输入框一个）。
        // 只扫 panelRoot 会出现「界面上明明有回复，代码一个都找不到」，
        // 所以其余窗口也扫一遍，谁有就用谁。
        Activity activity = currentActivity();
        if (activity != null) {
            try {
                for (View other : allRoots(activity)) {
                    if (other == null || other == root) {
                        continue;
                    }
                    View alt = pickReplyButton(other);
                    if (alt != null) {
                        Logs.add("大肥鱼评论：回复按钮在另一个窗口里（"
                                + other.getClass().getSimpleName() + "）");
                        return alt;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 宽松版「找回复」：只要求 VISIBLE 且有尺寸，不要求 {@code isShown()}。
     *
     * <p>2026-12-08 真机对照：同一块屏幕，系统界面树里明明有「回复」节点
     * （uiautomator dump 能抓到），模块这边「扫描=374 候选=0」。
     * 差别只可能在过滤条件上 —— 面板被压扁时，评论行挂在「不可见父容器」下面，
     * {@code isShown()} 会一路返回 false，但控件本身在屏幕上、点得中。
     * 所以严格版找不到时，用这一版兜底。
     */
    private static void collectReplyCandidatesLoose(View node, List<View> out, int depth) {
        if (node == null || depth > MAX_DEPTH * 2 || out.size() >= 30) {
            return;
        }
        boolean hit = false;
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            String txt = cs == null ? "" : cs.toString();
            hit = isReplyActionText(txt) || isReplyMetaLine(txt);
        }
        if (!hit) {
            CharSequence cd = node.getContentDescription();
            String d = cd == null ? "" : cd.toString().trim();
            // 宽松版对 desc 只排折叠词，不要求精确等于「回复」——它本来就是兜底通道
            hit = d.contains("回复") && !d.contains("展开") && !d.contains("收起")
                    && !d.contains("查看") && !d.contains("条");
        }
        if (hit && node.getVisibility() == View.VISIBLE
                && node.getWidth() > 0 && node.getHeight() > 0 && onScreen(node)) {
            out.add(node);
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectReplyCandidatesLoose(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /**
     * 点完「回复」之后，等抖音真的进到回复态。
     *
     * <p>判据只有一个：输入框 hint 变成「回复 @某人」，且和点击前不一样。
     * 真机实测（41.5）：点中折叠入口、点空、点到赞上，hint 一个字都不变 ——
     * 这时候继续往输入框写字，发出去就是一条一级评论（用户看到「说了回复，
     * 结果评了视频」），或者面板被顶掉、字留在框里（「回复了但没有评论」）。
     *
     * @param beforeHint 点击前 {@link #pendingReplyMention} 的值，可为 null
     */
    private static boolean awaitReplyMode(Activity activity, String beforeHint) {
        for (int i = 0; i < 8; i++) {
            android.os.SystemClock.sleep(120L);
            String now = pendingReplyMention(panelRoot(activity));
            if (now != null && !now.equals(beforeHint)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 点一个「回复」按钮，并且**确认真的进了回复态**。
     *
     * <p>这是「回复了但没有评论」的正面修法：以前点完就直接写字，
     * 到底点没点中全靠运气。现在每一步都回读输入框 hint ——
     * 进程内派发没进态 → 补一次**同坐标**系统级点击（面板对 View 层事件时好时坏）
     * → 还是没进态就返回 false，让调用方换下一个候选，绝不带着脏状态往下走。
     *
     * <p>只在同一坐标补一次，是因为两次点击之间评论列表往往会重排，
     * 第二下会落到下一行去（历史上正是这么点到「展开1条回复」上的）。
     */
    private static boolean tapReplyThenActive(Activity activity, View root, View btn) {
        if (root == null || btn == null || activity == null) {
            return false;
        }
        String before = pendingReplyMention(root);
        // 整行「时间 · 地区　回复」：点行的**右端**才是「回复」，中间是时间/地区。
        // 这种 TextView 自己不可点，进程内派发基本无效，直接走系统级点击。
        String label = textOfView(btn);
        if (isReplyMetaLine(label)) {
            int[] at = new int[2];
            try {
                btn.getLocationOnScreen(at);
            } catch (Throwable t) {
                return false;
            }
            int x = at[0] + Math.max(1, btn.getWidth()) - dp(btn, 26);
            int y = at[1] + Math.max(1, btn.getHeight()) / 2;
            Logs.add("大肥鱼评论：点评论行右端的「回复」(" + x + "," + y + ")");
            if (systemTap(x, y) && awaitReplyMode(activity, before)) {
                return true;
            }
            // 右端没中，再试行的 78% 位置（不同机型留白不同）
            int x2 = at[0] + Math.round(Math.max(1, btn.getWidth()) * 0.78f);
            if (systemTap(x2, y) && awaitReplyMode(activity, before)) {
                return true;
            }
            Logs.add("大肥鱼评论：行内「回复」点不进回复态");
            return false;
        }
        boolean dispatched = panelTap(root, btn);
        if (!dispatched) {
            Logs.add("大肥鱼评论：进程内派发「回复」没成功");
        }
        if (awaitReplyMode(activity, before)) {
            return true;
        }
        int[] at = new int[2];
        try {
            btn.getLocationOnScreen(at);
        } catch (Throwable t) {
            return false;
        }
        int x = at[0] + Math.max(1, btn.getWidth()) / 2;
        int y = at[1] + Math.max(1, btn.getHeight()) / 2;
        Logs.add("大肥鱼评论：点回复没进回复态，系统级补点一次 (" + x + "," + y + ")");
        if (!systemTap(x, y)) {
            return false;
        }
        if (awaitReplyMode(activity, before)) {
            return true;
        }
        Logs.add("大肥鱼评论：这条「回复」点不动（hint 没变成「回复 @…」）");
        return false;
    }

    /**
     * 面板是不是挂着一条「待回复」。
     *
     * <p>抖音把回复目标存在输入框的 hint 上（{@code 回复 @某某}），
     * 并且**跨面板开关、跨视频一直留着**，直到真的发出一条评论才复位。
     * 这个状态下评论列表会被压成一条，所有「回复」按钮都不渲染 ——
     * 这是「自动评论突然一条都不发」的根因。
     *
     * @return 「回复 @某某」原文；没有就返回 null
     */
    private static String pendingReplyMention(View root) {
        if (root == null) {
            return null;
        }
        try {
            android.widget.EditText input = findEditText(root);
            if (input == null) {
                return null;
            }
            CharSequence cs = input.getHint();
            String hint = cs == null ? "" : cs.toString().trim();
            if (hint.startsWith("回复")) {
                return hint;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static View pickReplyButton(View root) {
        sScanNodes = 0;
        sScanDepth = 0;
        List<View> buttons = new ArrayList<>();
        collectReplyCandidates(root, buttons, 0);
        Logs.add("大肥鱼评论：找回复 根="
                + (root == null ? "null" : root.getClass().getSimpleName())
                + " " + (root == null ? 0 : root.getWidth())
                + "x" + (root == null ? 0 : root.getHeight())
                + " 扫描=" + sScanNodes + " 深度=" + sScanDepth + " 候选=" + buttons.size());
        if (buttons.isEmpty()) {
            // 严格版一个都没有：换成宽松版再找一次，并记下两边差多少。
            List<View> loose = new ArrayList<>();
            collectReplyCandidatesLoose(root, loose, 0);
            Logs.add("大肥鱼评论：严格版 0 个，宽松版 " + loose.size() + " 个"
                    + (loose.isEmpty() ? "（这一屏确实没有）" : "（用宽松版继续）"));
            if (loose.isEmpty()) {
                return null;
            }
            buttons = loose;
        }
        int[] rootAt = new int[2];
        root.getLocationOnScreen(rootAt);
        int rootHeight = Math.max(1, root.getHeight());

        List<View> rows = orderReplyRows(root, buttons);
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
     * 把「回复」候选排成一列：按 Y 从上到下，同一行只留一个，顶部标题栏不算。
     *
     * <p>评论卡片里外层容器和内层文字会各命中一次（同一行差几 dp），
     * 不去重会「连着点两次同一行」；顶部「N条评论」区域也不是评论行。
     */
    private static List<View> orderReplyRows(View root, List<View> buttons) {
        List<View> rows = new ArrayList<>();
        if (root == null || buttons == null || buttons.isEmpty()) {
            return rows;
        }
        int[] rootAt = new int[2];
        root.getLocationOnScreen(rootAt);
        int rootHeight = Math.max(1, root.getHeight());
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
        return rows;
    }

    /**
     * 从这一屏里挑一条评论回复：按顺序最多试 3 个候选。
     *
     * <p>以前是「随机挑一个 + 点一下，点不动就降级成评视频」，于是在评论区里
     * 反复出现「点了、没评论」。现在每个候选都要过 {@link #tapReplyThenActive}
     * 的回复态校验（hint 必须变成「回复 @某人」），点不中换下一个，
     * 三个都不成才返回 false 让调用方降级 —— 宁可少发一条，也不发错。
     *
     * @return true 表示已经进入回复态并开始写字（后续由 replyThenInput 接管）
     */
    private static boolean replyToSomeComment(Activity activity, View root,
                                              String text, int seq) {
        if (root == null) {
            return false;
        }
        List<View> raw = new ArrayList<>();
        collectReplyCandidates(root, raw, 0);
        if (raw.isEmpty()) {
            collectReplyCandidatesLoose(root, raw, 0);
        }
        if (raw.isEmpty()) {
            return false;
        }
        List<View> rows = orderReplyRows(root, raw);
        if (rows.isEmpty()) {
            rows.addAll(raw);
        }
        int skip = Math.min(Config.replySkipTop(), Math.max(0, rows.size() - 1));
        if (rows.size() <= skip) {
            skip = 0;
        }
        // ★ 2026-12-10：上面已经先下滑过 1~2 屏，这一屏本身就是新的一批评论，
        // 再按 reply_skip_top 往下跳就会**跳过整屏**（新屏只有 3~4 行，skip=6 → 全跳光），
        // 这是「看起来在滑，实际还是回复第一条」的另一半原因。
        // 现在只滑过之后从这屏里**随机**取，不再往下跳。
        if (sCommentScrolled) {
            skip = 0;
        }
        List<View> pool = new ArrayList<>(rows.subList(skip, rows.size()));
        if (sCommentScrolled && pool.size() > 1) {
            java.util.Collections.shuffle(pool, new java.util.Random());
        }
        int tried = 0;
        for (int i = 0; i < pool.size() && tried < 3; i++) {
            if (seq != sSeq.get() || activity.isFinishing()) {
                return false;
            }
            View btn = pool.get(i);
            String quoted = quotedTextOf(root, btn);
            if (quoted != null && !quoted.isEmpty() && sensitiveHit(quoted)) {
                Logs.add("大肥鱼评论：第 " + (i + 1) + " 条涉及敏感话题，跳过");
                continue;
            }
            tried++;
            if (!tapReplyThenActive(activity, root, btn)) {
                continue;
            }
            Logs.add("大肥鱼评论：" + (quoted == null || quoted.isEmpty()
                    ? "回复某条评论（没抠到原话，用通用语气）"
                    : "回复「" + shorten(quoted, 16) + "」"));
            replyThenInput(activity, text, quoted == null ? "" : quoted, seq);
            return true;
        }
        return false;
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
        if (node == null || depth > MAX_DEPTH || out.size() >= 24 || !node.isShown()) {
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
     * 这段文字是不是「回复」这个**动作按钮**。
     *
     * <p>踩过的坑（2026-12-09 用户原话「点了一个评论折叠」）：
     * 旧判据是「长度 ≤ 4 且含『回复』」，于是「1条回复」「3条回复」
     * 这些**楼中楼折叠入口**全部命中，还被当成回复目标点了下去。
     * 点它只会把楼中楼展开一层 —— 输入框 hint 一个字都不变，
     * 根本没进「回复 @某人」态，后面就是「点了一下，没有评论」。
     *
     * <p>现在按「动作 vs 统计/折叠」两类彻底分开：
     * 认「回复」「回复他」「回复TA」，排掉「展开1条回复」「共3条回复」
     * 「查看全部回复」「回复 @张三」。
     */
    private static boolean isReplyActionText(String raw) {
        if (raw == null) {
            return false;
        }
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 6 || !s.contains("回复")) {
            return false;
        }
        // 折叠 / 展开 / 统计类入口，都不是动作按钮
        if (s.contains("展开") || s.contains("收起") || s.contains("查看")
                || s.contains("更多") || s.contains("全部") || s.contains("条")
                || s.contains("共")) {
            return false;
        }
        // 纯数字开头（「12 回复」这种计数）
        char c = s.charAt(0);
        if (c >= '0' && c <= '9') {
            return false;
        }
        // 去掉「回复」后剩 @ 开头 = 已经发出去的回复内容，不是按钮
        String rest = s.replace("回复", "").trim();
        if (rest.startsWith("@")) {
            return false;
        }
        return rest.length() <= 3;
    }

    /**
     * 评论行底下那行「时间 · 地区　回复」是不是回复入口。
     *
     * <p>★ 2026-12-13 真机截图取证：抖音 41.5 把「12-09 · 重庆　回复」
     * 整行渲染成**一个 TextView**。老的 {@link #isReplyActionText} 有两条规则
     * 正好把它挡掉：长度 > 6、以数字开头（防「12 回复」计数）。
     * 结果就是「扫描 458 个节点 / 候选 0 个」，回复模式每条视频都判
     * 「这屏没找到可回复的评论」→ 直接跳过 → 用户看到「还没评论就刷下一条」。
     *
     * <p>这里单独认这种行：以「回复」结尾、长度合理、不含折叠类字样。
     * 点的时候要按**行的右端**点，中间是时间/地区，点不中。
     */
    private static boolean isReplyMetaLine(String raw) {
        if (raw == null) {
            return false;
        }
        String s = raw.trim().replace('\u00a0', ' ');
        if (!s.endsWith("回复") || s.length() > 30) {
            return false;
        }
        if (s.contains("展开") || s.contains("收起") || s.contains("查看更多")
                || s.contains("条回复") || s.contains("全部回复")) {
            return false;
        }
        return s.contains("回复");
    }

    /**
     * 收集「回复」按钮。
     *
     * <p>三个来源都认，因为不同版本的评论卡片写法不一样：
     * 文字正好是「回复」的 TextView、文字很短且带「回复」的（如「回复他」），
     * 以及只有 contentDescription 没有文字的图标按钮。
     * 判据统一交给 {@link #isReplyActionText}：折叠入口一律不算。
     */
    private static void collectReplyCandidates(View node, List<View> out, int depth) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 30 || !node.isShown()) {
            return;
        }
        sScanNodes++;
        if (depth > sScanDepth) {
            sScanDepth = depth;
        }
        boolean hit = false;
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            hit = isReplyActionText(cs == null ? "" : cs.toString());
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

    /**
     * 找「真正能点的输入栏」。
     *
     * <p>41.5 的 {@code CommentMentionEditText} 常常是个**零尺寸的壳**：
     * 类名、hint 都对，{@code getWidth()/getHeight()} 却是 0 —— 它要等输入连接
     * 建立后才铺开。之前 {@code activateInput} 一见 0 尺寸就退回
     * {@code findBottomBar}，而那个方法命中「底部 + 条状」的父容器就 return，
     * 拿到的是面板最底下那块留白：真机日志 {@code 302,2376} 就是这么来的，
     * 点在导航栏上，键盘当然不弹，接着「整棵树没有发送键」，整条评论丢掉。
     *
     * <p>这里改成沿父链往上找第一个「宽度像一条输入栏、高度不超过面板两成」
     * 的可见祖先 —— 屏幕上那条「有爱评论，说点儿好听的」就是它。
     */
    private static View findInputBar(View root) {
        if (root == null) {
            return null;
        }
        android.widget.EditText et = findEditText(root);
        if (et == null) {
            return findBottomBar(root);
        }
        if (et.getWidth() > 60 && et.getHeight() > 24 && onScreen(et)) {
            return et;
        }
        int rw = Math.max(1, root.getWidth());
        int rh = Math.max(1, root.getHeight());
        View p = et;
        for (int i = 0; i < 7; i++) {
            android.view.ViewParent vp = p.getParent();
            if (!(vp instanceof View)) {
                break;
            }
            p = (View) vp;
            if (p.getWidth() > rw * 0.45 && p.getHeight() > 40
                    && p.getHeight() < rh * 0.22 && onScreen(p)) {
                return p;
            }
        }
        return findBottomBar(root);
    }

    /**
     * 从**无障碍树**里找评论输入栏的屏幕矩形。
     *
     * <p>这是 2026-12-08 找到的唯一真正通用的定位方式：
     * <ul>
     *   <li>{@code getLocationOnScreen()} 在面板窗口里少算窗口偏移（真机差 1280px）；</li>
     *   <li>{@code getGlobalVisibleRect()} 同样受影响，实测返回一样的错值；</li>
     *   <li>按屏高比例是硬编码，换机型/换面板高度就失准。</li>
     * </ul>
     * 而 {@code AccessibilityNodeInfo.getBoundsInScreen()} 和 uiautomator 用的是同一套
     * 坐标（真机：[36,2208][1044,2245]，hint「有什么想法，展开说说」），
     * 跟分辨率、机型、面板高度全都无关 —— 这才是「所有手机通用」的那条路。
     */
    private static android.graphics.Rect findCommentInputRectA11y(Activity activity) {
        try {
            for (View root : allRoots(activity)) {
                if (root == null || !root.isAttachedToWindow()) {
                    continue;
                }
                android.view.accessibility.AccessibilityNodeInfo node =
                        root.createAccessibilityNodeInfo();
                android.graphics.Rect r = searchCommentInputA11y(node, 0);
                if (r != null) {
                    return r;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static android.graphics.Rect searchCommentInputA11y(
            android.view.accessibility.AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 50) {
            return null;
        }
        try {
            CharSequence t = node.getText();
            CharSequence d = node.getContentDescription();
            String s = (t == null ? "" : t.toString()) + (d == null ? "" : d.toString());
            if (s.contains("有什么想法") || s.contains("说点什么") || s.contains("说点儿")
                    || s.contains("发条评论") || s.contains("有爱评论")
                    || s.contains("善语") || s.contains("和大家一起讨论")) {
                android.graphics.Rect r = new android.graphics.Rect();
                node.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0) {
                    return r;
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                android.graphics.Rect r = searchCommentInputA11y(node.getChild(i), depth + 1);
                if (r != null) {
                    return r;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 从无障碍树里找「发送」按钮的屏幕矩形（同样跨机型通用）。
     *
     * <p>★ 2026-12-13：命中后必须再验一次「和输入框同一行」。
     * 只靠字面匹配是不够的 —— 视频页右侧那颗分享按钮，无障碍描述就叫
     * 「发送给朋友」，{@code contains("发送")} 一路放行，返回的矩形正是
     * 动作栏分享键的位置（1080×2400 上约 900,1782-1080,1983）。
     * 几何点发送照着这个矩形一按，就是用户报了很久的「评论完弹分享」。
     *
     * <p>发送键在物理上一定和输入框同排（抖音是输入栏右端那颗「发送」），
     * 差不会超过一个输入框的高度；动作栏按钮比输入框低 250px 以上。
     * 用这条几何关系把它筛掉，比任何字面规则都可靠。
     */
    private static android.graphics.Rect findSendRectA11y(Activity activity) {
        try {
            for (View root : allRoots(activity)) {
                if (root == null || !root.isAttachedToWindow()) {
                    continue;
                }
                android.view.accessibility.AccessibilityNodeInfo node =
                        root.createAccessibilityNodeInfo();
                android.graphics.Rect r = searchSendA11y(activity, node, 0);
                if (r != null && sendRectSameLineAsInput(activity, r)) {
                    return r;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 这个「发送」矩形是不是真的和输入框同一行。
     *
     * @return 同行返回 true；拿不到输入框、或垂直偏差超过一个输入框高度，返回 false。
     */
    private static boolean sendRectSameLineAsInput(Activity activity, android.graphics.Rect r) {
        try {
            View root = panelRoot(activity);
            if (root == null || r == null) {
                return false;
            }
            android.widget.EditText box = editTextOrCached(root);
            if (box == null || box.getHeight() <= 0) {
                // 没有输入框就无从判断「同一行」。宁可不认这个矩形，
                // 让它退回「输入框这一行最右端」的几何兜底 —— 那个点一定是安全的。
                return false;
            }
            int[] ba = realScreenLoc(box, box.getRootView());
            int boxCenterY = ba[1] + box.getHeight() / 2;
            int dy = Math.abs(r.centerY() - boxCenterY);
            int tol = Math.max(box.getHeight(), dp(root, 64));
            if (dy > tol) {
                Logs.add("大肥鱼评论：找到的「发送」与输入框不同行（偏差 " + dy
                        + "px），判定为动作栏按钮，忽略");
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static android.graphics.Rect searchSendA11y(
            Activity activity,
            android.view.accessibility.AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 50) {
            return null;
        }
        try {
            CharSequence t = node.getText();
            CharSequence d = node.getContentDescription();
            String s = (t == null ? "" : t.toString()) + (d == null ? "" : d.toString());
            if ((s.contains("发送") || s.contains("发布")) && !shareSemantic(s)) {
                android.graphics.Rect r = new android.graphics.Rect();
                node.getBoundsInScreen(r);
                // ★ 2026-12-13：命中还得看位置。
                // 之前只认字，于是「分享」那颗按钮（描述里带「发送给朋友」）也被当成发送键，
                // 返回的矩形正是右动作栏的位置 —— 几何点发送就是照着它点的，
                // 结果 1004,1900 一按，分享面板弹出来。
                if (r.width() > 0 && r.height() > 0) {
                    return r;
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                android.graphics.Rect r = searchSendA11y(activity, node.getChild(i), depth + 1);
                if (r != null) {
                    return r;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 控件的**真实屏幕矩形**（跨机型通用，不依赖任何像素表）。
     *
     * <p>2026-12-08 真机定位到的坑：抖音评论面板是独立 Window，
     * 面板里的控件调 {@code getLocationOnScreen()} 会**漏掉窗口自身的 y 偏移** ——
     * uiautomator 量出来输入栏在 [36,2208]，而 CommentMentionEditText 报的是 928，
     * 差 1280 正好是面板窗口的顶部位置。所以之前一直点在面板顶部的空白上，
     * 键盘一次都没弹起来。
     *
     * <p>{@code getGlobalVisibleRect} 在这台机器上也返回同样的错值，只能当兜底。
     */
    private static int[] realScreenLoc(View v, View windowRoot) {
        try {
            android.graphics.Rect r = new android.graphics.Rect();
            if (v.getGlobalVisibleRect(r) && r.width() > 0 && r.height() > 0) {
                return new int[]{r.left, r.top};
            }
        } catch (Throwable ignored) {
        }
        int[] inWin = new int[2];
        v.getLocationInWindow(inWin);
        int[] rootAt = new int[2];
        if (windowRoot != null) {
            windowRoot.getLocationOnScreen(rootAt);
        }
        return new int[]{rootAt[0] + inWin[0], rootAt[1] + inWin[1]};
    }

    /**
     * 输入栏的落点：左侧提示文字区、垂直居中，并夹在安全区内。
     *
     * <p>x 取 22%：右端是图片 / @ / 表情三颗按钮，点中间容易误触。
     * y 夹到「屏幕高 - 56dp」以上：面板底部常留一条手势区，点进去等于没点。
     * 真机踩过 —— 2376 落在导航条上，日志写着「两次都没弹键盘」，
     * 界面上连个水花都没有。
     */
    private static float[] inputTapPoint(View bar, View root) {
        int w = bar.getWidth();
        int h = bar.getHeight();
        if (w <= 0 || h <= 0) {
            return null;
        }
        // 用控件自己所在窗口的根做基准：面板里的控件和 panelRoot 可能不在同一个窗口
        int[] at = realScreenLoc(bar, bar.getRootView());
        android.util.DisplayMetrics dm = root.getResources().getDisplayMetrics();
        float x = at[0] + w * 0.22f;
        float y = at[1] + h * 0.5f;
        float safeY = dm.heightPixels - dm.density * 56f;
        if (y > safeY) {
            y = Math.max(at[1] + h * 0.3f, safeY);
        }
        if (x < dm.density * 8f) {
            x = dm.density * 8f;
        }
        return new float[]{x, y};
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
                    View bar = findInputBar(root);
                    boolean ok;
                    String how;
                    float[] bp = bar == null ? null : inputTapPoint(bar, root);
                    if (bp != null) {
                        ok = touchAt(root, bp[0], bp[1]);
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
                // ★ 必须走 finishCommentPanel：它负责收盘 + 释放翻页锁。
                // 以前这里只 back() 一下就 return —— 而 AutoNav 总闸把返回吞了，
                // 面板没关、sCommentBusy 也没放开，于是要等 30 秒看门狗才恢复。
                // 日志里「评论链卡住超过 30 秒，已强制放开翻页」后面紧跟一串
                // 「排队/丢掉」就是它造成的。
                finishCommentPanel(activity);
                return;
            }
            HANDLER.postDelayed(() -> waitForInput(activity, text, attempt + 1, seq), 300L);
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
            closePanelHard(activity);
            HANDLER.postDelayed(FatFishHook::doScroll, 600L);
            return;
        }
        // 键盘已经弹着（2026-12-10 实测：抖音一打开评论面板就会自己弹键盘），
        // 就不要再点输入栏了 —— 那一下点空会直接把键盘收掉，
        // 之后「发送」按钮随之消失，整条评论链断在这里。
        // 只有键盘确实没起时才去点，点不动也就点不动，别把好的状态弄坏。
        if (imeVisible(activity)) {
            Logs.add("大肥鱼评论：键盘已弹着，跳过点输入栏，直接写字");
        } else if (!activateInput(activity)) {
            Logs.add("大肥鱼评论：输入栏点了两下键盘还是没起（IM 没弹）");
        }
        decor = panelRoot(activity);
        input = findEditText(decor);
        if (input == null) {
            finishCommentPanel(activity);
            Logs.add("大肥鱼评论：输入栏激活后反而没有输入框了，这条不评");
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
            // 字已经在框里了：登记给服务端确认通道，
            // 之后宿主一提交就能被 matchSubmit 认出来，成功回调给盖章。
            com.doudi.module.hook.CommentSender.expect(text);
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
            // 3×150ms：换实例一般半秒内就完成，等久了只会把主线程焊住、
            // 而且这段时间正是「面板看起来卡住」的主要来源。
            for (int i = 0; i < 3; i++) {
                android.os.SystemClock.sleep(150L);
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
            // 200ms 够一帧重绘；原来 650ms、后来 320ms，和上面的等待叠起来
            // 一次就要空转半秒 —— 这是「回复很慢」里最容易被忽略的一块。
            android.os.SystemClock.sleep(200L);
        }
        showKeyboard(activity, input);
        // 键盘没弹起来就没有发送按钮（它是键盘工具栏上的那颗）。
        // 这里补两次「点输入框 + 强制拉起」，实测大部分视频第二次才弹。
        for (int i = 0; i < 2 && !imeVisible(panelRoot(activity)); i++) {
            View pr = panelRoot(activity);
            if (pr != null) {
                touch(pr, input);
            }
            showKeyboard(activity, input);
            android.os.SystemClock.sleep(220L);
        }
        // 连写两次：第一次多半只是 @ 编辑器换实例前的那一下，第二次才落到活的上面
        for (int round = 0; round < 2; round++) {
            if (writeOnce(activity, input, text) && hasText(input, head)) {
                // 停一下再看一眼：换实例时字会被清掉，只有停住还在才算真进去了
                android.os.SystemClock.sleep(120L);
                if (hasText(input, head)) {
                    // ★ 2026-12-10 关键修正：这里原来写成
                    //     `now == null → return true`
                    // 意思是「输入框从树上消失了也算写成功」，于是后面的
                    // imeSend / enterKey / 几何点发送全都 findEditText == null，
                    // 一路报「失败」，最后「三种免按钮方式都没成功」放弃 ——
                    // 真机日志就是这个形状（字明明进去了，评论发不出去）。
                    // 现在不靠「重新找」证明成功：手头这个实例还带着我们写的字就够了，
                    // 同时把它缓存下来，供后续发送动作直接用（它可能已被摘出树）。
                    sLastInput = new WeakReference<>(input);
                    return true;
                }
                android.widget.EditText now = findEditText(panelRoot(activity));
                if (now == null) {
                    break;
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

    /** 当前挂着几个窗口（诊断用，别在日志里抛异常）。 */
    private static int safeRootCount(Activity activity) {
        try {
            return allRoots(activity).size();
        } catch (Throwable t) {
            return -1;
        }
    }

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
                // ★ 2026-12-07：SHOW_IMPLICIT 只对「已经有输入连接」的客户端有效。
                // 我们是程序注入点击，抖音的输入框虽然拿到了焦点，但输入连接还没建立，
                // IMPLICIT 直接被丢掉 —— 键盘不弹、**发送按钮就不存在**
                // （抖音的发送键是键盘上方工具栏里的那颗，没键盘就没有它）。
                // 日志里「整棵树里没有发送/发布的控件」+ 八招发送全失败就是这个原因。
                // 补一次 FORCED，让系统无视「客户端自己会弹」的判断，直接拉起键盘。
                imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_FORCED);
                View root = input.getRootView();
                if (root != null && !imeVisible(root)) {
                    // 再兜一层：toggleSoftInput 是老 API，但它对「客户端不是输入法
                    // 当前活跃焦点」的情况仍然有效，实测是 ColorOS 上唯一能强制弹起
                    // 抖音评论键盘的办法。已经弹起来时绝不能调（会把它收回去）。
                    imm.toggleSoftInput(
                            android.view.inputmethod.InputMethodManager.SHOW_FORCED, 0);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 强收软键盘（主窗口级）。
     *
     * <p>评论面板已经关掉、键盘却还挂着时必须用这个：这时找不到面板里的输入框，
     * hideSoftInputFromWindow 只能拿主窗口的 token 去问输入法，
     * 连着试两条路（窗口 token / 输入法自身的 hide），总有一条能收掉。
     */
    private static void forceHideIme(Activity activity) {
        if (activity == null) {
            return;
        }
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) activity
                            .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm == null) {
                return;
            }
            // 2026-12-08：键盘带到下一条视频的直接原因，是这里只认 Activity 主窗口。
            // 评论面板是**独立窗口**，焦点在面板里的输入框上，光收主窗口的 token
            // 系统不认，键盘就一直挂着。这里把每个窗口都摘焦点、逐个 token 收一遍。
            for (View root : allRoots(activity)) {
                if (root == null) {
                    continue;
                }
                try {
                    View focus = root.findFocus();
                    if (focus != null) {
                        imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
                        focus.clearFocus();
                    }
                    imm.hideSoftInputFromWindow(root.getWindowToken(), 0);
                    imm.hideSoftInputFromWindow(root.getApplicationWindowToken(), 0);
                } catch (Throwable ignored) {
                }
            }
            View decor = decorOf(activity);
            if (decor != null) {
                imm.hideSoftInputFromWindow(decor.getWindowToken(), 0);
                imm.hideSoftInputFromWindow(decor.getApplicationWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 激活评论输入栏：点一下底部那条输入栏，让抖音自己建立输入连接、拉起键盘。
     *
     * <p>这是 1.42 版本里最关键、被我改丢的一步。1.42 的 waitForInput 注释写得很清楚：
     * 「评论面板底部的『说点什么』是个假输入框，得先点它才会拉起真正的 EditText 和键盘」。
     *
     * <p>41.5 虽然在 View 树里能直接找到 {@code CommentMentionEditText}，
     * 但那只是个壳：不点输入栏，输入连接不会建立、键盘不弹、
     * **「发送」按钮根本不会被创建** —— 日志里「键盘没起来」「整棵树里没有发送/发布」
     * 八招全废、最后把字留在框里、键盘挂在屏上带到下一条视频，全是从这里来的。
     *
     * @return 键盘是否真的起来了
     */
    private static boolean activateInput(Activity activity) {
        View root = panelRoot(activity);
        if (root == null) {
            return false;
        }
        if (imeVisible(root)) {
            return true;
        }
        // 诊断：输入框找不到时，把树里 EditText 的数量打出来。
        // 没有这一行，日志只剩「点输入栏 xxx,2366 没弹键盘」，
        // 看不出到底是「树里没有框」还是「框在但被评分丢掉」。
        try {
            if (findEditText(root) == null) {
                List<View> ets = new ArrayList<>();
                collectEditTexts(root, 0, ets);
                Logs.add("大肥鱼评论：输入框没定位到（树里 EditText " + ets.size()
                        + " 个），改用底部条兜底");
            }
        } catch (Throwable ignored) {
        }
        // ★ 2026-12-08 真机卡点：输入框已经拿着焦点、键盘却是隐藏的。
        // 这种「半连接」状态下再点同一个输入框不会重新拉起输入法 ——
        // 日志里候选明明写着「焦点=true」，点两下还是「都没弹键盘」。
        // 先摘掉焦点，让下一次点击变成「第一次点击」，输入连接才会重新建立。
        try {
            android.widget.EditText etFocus = findEditText(root);
            if (etFocus != null && etFocus.hasFocus()) {
                // 真机 dumpsys 抓到的是「mIsInputViewShown=true / mInputShown=false」：
                // 系统以为键盘还开着，实际早没了 —— 输入法僵死态。
                // 这个状态下 showSoftInput / 点击全都会被丢掉，
                // 唯一有效的是 restartInput：强制重建输入连接。
                android.view.inputmethod.InputMethodManager imm0 =
                        (android.view.inputmethod.InputMethodManager) activity
                                .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (imm0 != null) {
                    try {
                        imm0.restartInput(etFocus);
                    } catch (Throwable ignored) {
                    }
                }
                etFocus.clearFocus();
                hideKeyboard(activity, etFocus);
                android.os.SystemClock.sleep(320L);
                Logs.add("大肥鱼评论：输入框有焦点但键盘没弹，已 restartInput + 摘焦点");
            }
        } catch (Throwable ignored) {
        }
        // ★ 顺序：先点，showSoftInput 只做兜底。
        // 之前是反的（先 requestFocus + showSoftInput 再点），真机日志因此出现
        // 「输入栏=CommentMentionEditText 屏幕(36,928) 1002x144」+「点输入栏 256,1000
        // 两次都没弹键盘」：showSoftInput 在没有输入连接时被系统丢掉，却把焦点
        // 留在了框上；紧接着的点击就变成「点一个已经聚焦的框」，输入法不会重建连接。
        // 同一时刻用 adb input tap 点同一坐标却能弹起来，差别全在这里。
        //
        // ★★ 2026-12-08 二次定位：getLocationOnScreen 报的 928 和截图里输入栏的
        // 实际位置（约 2100，屏高 2400）差了 1000 多像素 —— 面板是独立窗口，
        // 这个壳控件的坐标不在屏幕坐标系里。所以点 928 实际点在面板顶部空白上，
        // 键盘当然不弹。改成**多候选落点**依次试，哪个真弹起来就用哪个。
        List<float[]> points = new ArrayList<>();
        android.util.DisplayMetrics dm = root.getResources().getDisplayMetrics();
        // ★ 第一优先：无障碍树里的真实屏幕矩形 —— 跨机型、跨面板高度都成立。
        android.graphics.Rect a11yRect = findCommentInputRectA11y(activity);
        if (a11yRect != null) {
            points.add(new float[]{a11yRect.centerX(), a11yRect.centerY()});
            Logs.add("大肥鱼评论：无障碍定位输入栏 ["
                    + a11yRect.left + "," + a11yRect.top + "]["
                    + a11yRect.right + "," + a11yRect.bottom + "]");
        }
        for (int i = 0; i < 2; i++) {
            android.widget.EditText et = findEditText(root);
            View bar = findInputBar(root);
            float[] pt = bar == null ? null : inputTapPoint(bar, root);
            if (pt != null && i == 0) {
                int[] bat = realScreenLoc(bar, bar.getRootView());
                int[] raw = new int[2];
                bar.getLocationOnScreen(raw);
                Logs.add("大肥鱼评论：输入栏=" + bar.getClass().getSimpleName()
                        + " 真实(" + bat[0] + "," + bat[1] + ")"
                        + " 原始(" + raw[0] + "," + raw[1] + ")"
                        + " " + bar.getWidth() + "x" + bar.getHeight()
                        + (et == null ? " 无EditText"
                        : " et=" + et.getWidth() + "x" + et.getHeight()));
                points.add(pt);
            }
            if (i == 1) {
                // 兜底落点：按「面板窗口可用高度」的比例给候选。
                //
                // ★ 2026-12-08 用无障碍树量出来的真值：底部输入栏 [36,2208][1044,2245]，
                // hint「有什么想法，展开说说」；而这个窗口的 dm.heightPixels 是 **2244**
                // （面板窗口的可用高度，不是物理屏 2400）。所以真实比例是 2226/2244≈0.992，
                // 之前按 0.925 算出来 2076，正好点在输入栏上方 130px 的评论列表上 ——
                // 五个落点全落空、键盘一次没弹，根子在这。
                // 这几个比例和分辨率无关，任何机器都成立。
                float x = dm.widthPixels * 0.26f;
                points.add(new float[]{x, dm.heightPixels * 0.985f});
                points.add(new float[]{x, dm.heightPixels * 0.955f});
                points.add(new float[]{x, dm.heightPixels * 0.90f});
                points.add(new float[]{x, dm.heightPixels * 0.82f});
            }
        }
        if (points.isEmpty()) {
            return false;
        }
        for (int k = 0; k < points.size(); k++) {
            float[] pt = points.get(k);
            float sx = pt[0];
            float sy = pt[1];
            // ① 系统级注入优先：这个面板对 View 层事件基本不认
            boolean sys = systemTap(sx, sy);
            android.os.SystemClock.sleep(sys ? 620L : 0L);
            View after = panelRoot(activity);
            if (after != null && imeVisible(after)) {
                Logs.add("大肥鱼评论：键盘已弹起（落点 " + (k + 1) + "/" + points.size()
                        + "·系统级 " + (int) sx + "," + (int) sy + "）");
                return true;
            }
            // ② 系统级不可用（守护进程没装/没 root）时退回进程内派发
            touchAt(root, sx, sy);
            android.os.SystemClock.sleep(430L);
            View now = panelRoot(activity);
            if (now != null && imeVisible(now)) {
                Logs.add("大肥鱼评论：键盘已弹起（落点 " + (k + 1) + "/" + points.size()
                        + "·进程内）");
                return true;
            }
            Logs.add("大肥鱼评论：落点 " + (k + 1) + "/" + points.size()
                    + " (" + (int) sx + "," + (int) sy + ") 没弹键盘");
            // 每轮之间摘一次焦点：不摘的话下一枪点的还是「已聚焦的框」，一样不弹
            try {
                android.widget.EditText et2 = findEditText(root);
                if (et2 != null && et2.hasFocus()) {
                    et2.clearFocus();
                    hideKeyboard(activity, et2);
                    android.os.SystemClock.sleep(180L);
                }
            } catch (Throwable ignored) {
            }
        }
        // ③ 兜底：请求焦点 + 显式 showSoftInput（本机基本被系统丢掉，聊胜于无）
        try {
            android.widget.EditText et0 = findEditText(root);
            if (et0 != null) {
                et0.requestFocus();
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) activity
                                .getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(et0, 0);
                    android.os.SystemClock.sleep(420L);
                    View nowRoot = panelRoot(activity);
                    if (nowRoot != null && imeVisible(nowRoot)) {
                        Logs.add("大肥鱼评论：键盘已弹起（兜底 requestFocus + showSoftInput）");
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 确保输入框获焦、键盘弹起来，返回是否真的弹了。
     *
     * <p>抖音的「发送」按钮只在键盘弹起时存在（截图实测：键盘没起时输入栏只有
     * 左半边的提示文字，右侧那颗「发送」根本没被创建）。所以自动评论的第一步
     * 必须是把键盘弄起来，否则后面八招全都在找一个不存在的控件。
     *
     * <p>程序直接 showSoftInput 在本机被系统丢掉（没有输入连接），
     * 真正有效的是**模拟手指点一下输入框** —— 焦点和输入连接都由系统自己建。
     */
    private static boolean ensureIme(Activity activity, View root) {
        if (root == null) {
            return false;
        }
        if (imeVisible(root)) {
            return true;
        }
        if (activateInput(activity)) {
            return true;
        }
        android.widget.EditText et = findEditText(root);
        if (et == null) {
            return false;
        }
        for (int i = 0; i < 2; i++) {
            touch(root, et);
            android.os.SystemClock.sleep(450L);
            View now = panelRoot(activity);
            if (now != null && imeVisible(now)) {
                Logs.add("大肥鱼评论：点输入框把键盘拉起来了（第 " + (i + 1) + " 次）");
                return true;
            }
            try {
                et.requestFocus();
            } catch (Throwable ignored) {
            }
            showKeyboard(activity, et);
            android.os.SystemClock.sleep(250L);
            View again = panelRoot(activity);
            if (again != null && imeVisible(again)) {
                Logs.add("大肥鱼评论：showSoftInput 兜底把键盘拉起来了");
                return true;
            }
        }
        return false;
    }

    /**
     * 软键盘现在是不是弹起来的（用可见区域高度判断，比 isActive 可靠）。
     *
     * <p>发送按钮只在键盘弹起时出现，所以「发不出去」的第一件事就该查这个。
     */
    private static boolean imeVisible(View decor) {
        if (decor == null || decor.getHeight() <= 0) {
            return false;
        }
        try {
            android.graphics.Rect r = new android.graphics.Rect();
            decor.getWindowVisibleDisplayFrame(r);
            int screenH = decor.getResources().getDisplayMetrics().heightPixels;
            return (r.bottom - r.top) < screenH * 0.75f;
        } catch (Throwable t) {
            return false;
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
    /**
     * 评论确认成功后的收尾：计数、记账、收盘。
     *
     * <p>2026-12-10 起「成功」的唯一权威依据是服务端回调（cid），
     * UI 状态只当辅助 —— 之前只认「输入框空掉」，而抖音发完不清框，
     * 结果是每条评论都被判失败并重复提交。
     */
    private static void succeedComment(Activity activity, String text, String how) {
        sCommented++;
        bumpCommentCount();
        rememberComment(text);
        com.doudi.module.hook.CommentSender.clearExpect();
        // 抖音发完不清框，草稿会跟着面板一起带到下一个视频 —— 这里主动清掉
        clearDraft(panelRoot(activity));
        Logs.add("大肥鱼评论：已发送「" + text + "」（" + how + "）");
        finishCommentPanel(activity);
    }

    private static void attemptSend(final Activity activity, final String text, final int attempt) {
        View root = panelRoot(activity);
        if (root == null || activity.isFinishing()) {
            HANDLER.postDelayed(FatFishHook::doScroll, 400L);
            return;
        }
        if (attempt >= 8) {
            // 最后一次也别白扔：宿主可能刚好在最后一击提交成功
            if (com.doudi.module.hook.CommentSender.confirmed(text)
                    || com.doudi.module.hook.CommentSender.submitTimes() > 0) {
                succeedComment(activity, text, "服务端确认");
                return;
            }
            Logs.add("大肥鱼评论：八招都没发出去，放弃「" + text + "」（已清草稿）");
            clearDraft(root);
            com.doudi.module.hook.CommentSender.clearExpect();
            finishCommentPanel(activity);
            return;
        }
        View sendBtn = findSendButtonAnywhere(activity, root);
        if (sendBtn == null) {
            // ★ 2026-12-10 真机日志定案（这是「评论发不出去」的最后一环）：
            // 字已经写进输入框（hasOurText=true）、键盘也弹着，
            // 但整棵 View 树里就是没有「发送/发布」控件 ——
            // 41.5 的发送键是输入栏右侧一颗自绘图标，键盘弹起后由宿主直接绘制，
            // 既不进 View 树，也没有文字/描述，findSendButton 永远找不到。
            //
            // 以前这里「等 3 轮 → 放弃」，等于把八招里真正不依赖按钮的三招
            // （输入法发送动作 / 回车 / 几何点位）全跳过：
            // 日志因此稳定复现「AI 写完字、字也进了框，评论没发出去」。
            // 现在：字在框里就直接走这三招，不再等那个根本找不到的按钮。
            if (hasOurText(root, text)) {
                // ★ 第一优先级：服务端已经确认过这条 —— 立刻收工。
                if (com.doudi.module.hook.CommentSender.confirmed(text)) {
                    succeedComment(activity, text, "服务端确认");
                    return;
                }
                // ★ 已经提交过一次就绝不再点。
                // 2026-12-10 真机定案：三招里任意一招其实都提交成功了
                // （日志有「真实提交 … a=就一句口号 糊弄谁呢」＋「宿主回调 成功
                // code=0 cid=…」），但输入框里的字没消失，于是判「没发出去」，
                // 又点了 3 次 —— 同一个视频刷出 3 条一样的评论。
                // 现在只要提交计数 > 0 就只等回调，绝不再点第二次。
                if (com.doudi.module.hook.CommentSender.submitTimes() > 0) {
                    final int waited = attempt;
                    if (waited >= 3) {
                        Logs.add("大肥鱼评论：已提交但没等到确认回调，按成功处理（防重复）");
                        succeedComment(activity, text, "提交已接受");
                        return;
                    }
                    HANDLER.postDelayed(() -> {
                        if (com.doudi.module.hook.CommentSender.confirmed(text)) {
                            succeedComment(activity, text, "服务端确认");
                        } else {
                            attemptSend(activity, text, waited + 1);
                        }
                    }, 900L);
                    return;
                }
                boolean acted;
                String how;
                if (attempt % 3 == 0) {
                    acted = imeSend(root);
                    how = "输入法发送动作";
                } else if (attempt % 3 == 1) {
                    acted = enterKey(root);
                    how = "回车";
                } else {
                    acted = tapSendByGeometry(activity);
                    how = "几何点位";
                }
                final String howDone = how;
                Logs.add("大肥鱼评论：树里没有发送键，改用" + how + (acted ? " 已发" : "（失败）"));
                if (!acted && attempt >= 2) {
                    Logs.add("大肥鱼评论：三种免按钮方式都没成功，这条不发了");
                    clearDraft(root);
                    finishCommentPanel(activity);
                    return;
                }
                final int made = attempt;
                HANDLER.postDelayed(() -> {
                    if (com.doudi.module.hook.CommentSender.confirmed(text)) {
                        succeedComment(activity, text, "服务端确认");
                        return;
                    }
                    View now = panelRoot(activity);
                    if (!hasOurText(now, text)) {
                        succeedComment(activity, text, howDone);
                        return;
                    }
                    if (com.doudi.module.hook.CommentSender.submitTimes() > 0) {
                        // 已提交、字还在：回到 attempt=0 让上面的「等确认」分支接管
                        attemptSend(activity, text, 0);
                        return;
                    }
                    attemptSend(activity, text, made + 1);
                }, 700L);
                return;
            }
            // 字还没写进去：先让键盘起来（发送键只在输入态存在）
            if (ensureIme(activity, root)) {
                root = panelRoot(activity);
            }
            sendBtn = findSendButtonAnywhere(activity, root);
            Logs.add(sendBtn != null
                    ? "大肥鱼评论：拉起键盘后找到了发送键"
                    : "大肥鱼评论：键盘没起来（IM " + (imeVisible(root) ? "已弹" : "没弹")
                            + "），发送键还是找不到");
            if (sendBtn == null) {
                // ★ 2026-12-08 真机截图证据：这时候文字其实**已经打进输入框**了，
                // 面板再等 2~3 秒会自己铺开，「发送」按钮随之出现（右下角红色那颗），
                // 键盘根本不需要。之前这里立刻放弃，于是「字打好了却没发出去」。
                // 所以先等面板稳定，再找一次，最多 3 轮。
                if (attempt < 3) {
                    Logs.add("大肥鱼评论：暂时没找到发送键，等面板铺开后重试（"
                            + (attempt + 1) + "/3）");
                    HANDLER.postDelayed(() -> attemptSend(activity, text, attempt + 1), 1400L);
                    return;
                }
                Logs.add("大肥鱼评论：等了三轮还是没有发送键，这条不发了，直接收盘翻页");
                clearDraft(root);
                finishCommentPanel(activity);
                return;
            }
        }
        boolean acted;
        if (attempt == 0) {
            View send = sendBtn;
            if (send == null) {
                acted = false;
                Logs.add("大肥鱼评论：没找到发送键，换输入法动作");
            } else {
                acted = false;
                if (!enabledUp(send)) {
                    // 灰的也点亮它：抖音只在键盘输入态才启用这个按钮，
                    // 我们是程序写入，它一直是灰的。启用状态只是它的 UI 门闩，
                    // 真正的点击处理挂在父容器上，点亮之后按下去一样会走发送逻辑。
                    forceEnable(send);
                    Logs.add("大肥鱼评论：发送键是灰的，已强制点亮再点");
                }
                // ★ 屏幕坐标系统级点击优先。
                // 发送键可能不在 panelRoot 那个窗口里（实测：输入栏在面板窗口，
                // 发送键在上一层的工具栏窗口），panelTap 按 root 换算会整体偏移；
                // systemTap 走 input tap，和手指完全同路。
                //
                // ★★ 而且这颗按钮同样踩「窗口坐标偏移」的坑：getLocationOnScreen
                // 在面板窗口里会少算 y。报上来明显在屏幕上半部（<50%）就说明偏了，
                // 改用无障碍树量出来的真值比例：
                //   无键盘 0.951（截图：红色发送在 y≈2283 / 屏高 2400）
                //   有键盘 0.542（截图：发送在 y≈1301，键盘把它顶上去了）
                int[] sat = realScreenLoc(send, send.getRootView());
                android.util.DisplayMetrics sdm = root.getResources().getDisplayMetrics();
                float sx = sat[0] + send.getWidth() / 2f;
                float sy = sat[1] + send.getHeight() / 2f;
                // 无障碍树里的发送键矩形最准，优先用
                android.graphics.Rect sr = findSendRectA11y(activity);
                if (sr != null) {
                    sx = sr.centerX();
                    sy = sr.centerY();
                    Logs.add("大肥鱼评论：无障碍定位发送键 ["
                            + sr.left + "," + sr.top + "][" + sr.right + "," + sr.bottom + "]");
                } else if (sy < sdm.heightPixels * 0.5f || sy > sdm.heightPixels * 0.97f) {
                    // ★ 2026-12-10：这里以前会退回「比例 y=0.985 屏高」盲点一下。
                    // 用户实测那一击落到了输入栏下方的「同时发布作品」开关上。
                    // 现在改用**输入框这一行**推：发送键和输入框同排，在它右边。
                    android.widget.EditText box = findEditText(root);
                    if (box != null) {
                        int[] ba = realScreenLoc(box, box.getRootView());
                        sy = ba[1] + box.getHeight() / 2f;
                        Logs.add("大肥鱼评论：发送键坐标不可信，改按输入框同一行定位 y="
                                + (int) sy);
                    } else {
                        Logs.add("大肥鱼评论：发送键坐标不可信且没有输入框，这一招跳过");
                        acted = false;
                        sy = -1;
                    }
                }
                if (sx < sdm.widthPixels * 0.8f) {
                    sx = sdm.widthPixels * 0.965f;
                }
                // ★ 2026-12-13：上面把 x 硬拉到 96.5% 宽，如果 sy 这时恰好是
                // 动作栏那颗按钮的 y（1800~1990），落点就是分享键 —— 真机日志里的
                // 1004,1900 正是这么来的。先验落点，命中动作栏就整招作废。
                if (sendPointUnsafe(activity, sx, sy)) {
                    Logs.add("大肥鱼评论：目标发送点 (" + (int) sx + "," + (int) sy
                            + ") 在动作栏范围内，放弃这一击（改走其他招式）");
                    acted = false;
                    sy = -1;
                }
                if (sy > 0 && systemTap(sx, sy)) {
                    acted = true;
                    Logs.add("大肥鱼评论：屏幕坐标点发送 " + (int) sx + "," + (int) sy
                            + "（" + send.getWidth() + "x" + send.getHeight() + "）");
                } else if (sy > 0) {
                    acted = panelTap(root, send);
                }
            }
        } else if (attempt == 1) {
            // 第 2 招：**系统级点击** —— 请模块 App 用它自己的 uid 跑 su -c input tap。
            // 这是唯一和手指完全同路的方式；抖音这颗自绘发送键对 View 层注入一律不认
            // （2026-12-07 实测：同坐标 adb tap 立刻发出去，进程内八招全废）。
            // root 只授给模块，抖音自己依旧没有 root。
            float[] c = screenCenter(sendBtn);
            // 第 2 招同样是盲坐标，落点也要过动作栏这一关。
            if (c != null && sendPointUnsafe(activity, c[0], c[1])) {
                Logs.add("大肥鱼评论：第 2 招落点 (" + (int) c[0] + "," + (int) c[1]
                        + ") 在动作栏范围内，跳过");
                c = null;
            }
            acted = c != null && rootTapViaApp(activity, c[0], c[1]);
            Logs.add("大肥鱼评论：第 2 招，系统级 input tap"
                    + (acted ? " 已请求" : "（失败）"));
        } else if (attempt == 2) {
            // 第 3 招：自身派发 + 父容器派发（都不依赖系统权限，兜住 root 不可用的情况）
            acted = sendBtn != null && touchHost(sendBtn, sendBtn);
            View host = acted ? null : nearestClickable(sendBtn == null ? root : sendBtn);
            if (!acted) {
                acted = host != null && touchHost(host, sendBtn == null ? root : sendBtn);
            }
            if (!acted && sendBtn != null && sendBtn.getParent() instanceof View) {
                acted = touchHost((View) sendBtn.getParent(), sendBtn);
            }
            Logs.add("大肥鱼评论：第 3 招，向可点祖先派发" + (acted ? "" : "（失败）"));
        } else if (attempt == 3) {
            // 第 4 招：它 clk=false，先标成可点再走 onClick 链（listener 可能还在）
            boolean ok = false;
            if (sendBtn != null) {
                try {
                    sendBtn.setClickable(true);
                } catch (Throwable ignored) {
                }
                ok = sendBtn.performClick();
            }
            acted = ok;
            Logs.add("大肥鱼评论：第 4 招，设为可点再 performClick" + (ok ? "" : "（失败）"));
        } else if (attempt == 4) {
            acted = imeSend(root);
            Logs.add("大肥鱼评论：第 5 招，走输入法发送动作" + (acted ? "" : "（失败）"));
        } else if (attempt == 5) {
            acted = enterKey(root);
            Logs.add("大肥鱼评论：第 6 招，直接派发回车" + (acted ? "" : "（失败）"));
        } else if (attempt == 6) {
            // 第 7 招：走 onClick 链。发送键本身 clk=false（点击处理挂在父容器上），
            // 真机日志里它是 AppCompatTextView en=true clk=false @888,1246 ——
            // 这种情况 performClick 只有戳到最近的可点祖先才真的会发。
            View clickable = nearestClickable(sendBtn == null ? root : sendBtn);
            acted = clickable != null && clickable.performClick();
            Logs.add("大肥鱼评论：第 7 招，点可点祖先 " + (acted ? "" : "（失败）"));
        } else {
            // 第 8 招：无障碍点击 —— 抖音整套控件都认真做了 content-desc，
            // 这条走它给读屏留的入口，不经过触摸分发。
            boolean ok = false;
            if (sendBtn != null) {
                try {
                    ok = sendBtn.performAccessibilityAction(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null);
                } catch (Throwable ignored) {
                }
            }
            acted = ok;
            Logs.add("大肥鱼评论：第 8 招，无障碍点击 " + (ok ? "" : "（失败）"));
        }
        if (!acted) {
            final int next = attempt + 1;
            HANDLER.postDelayed(() -> attemptSend(activity, text, next), 500L);
            return;
        }
        // 每一招之后都回读输入框：清空了才算真的发出去
        final int made = attempt;
        // 第 2 招走系统级点击（广播 → 冷启动模块进程 → su），链路长得多，给它 2 秒；
        // 其它招式都是进程内派发，550ms 就够看清结果。
        final long waitMs = made == 1 ? 2000L : 550L;
        HANDLER.postDelayed(() -> {
            // ★ 服务端已确认 = 真发出去了，别再换招
            if (com.doudi.module.hook.CommentSender.confirmed(text)) {
                succeedComment(activity, text, "服务端确认（第 " + (made + 1) + " 招）");
                return;
            }
            View now = panelRoot(activity);
            if (!hasOurText(now, text)) {
                succeedComment(activity, text, "第 " + (made + 1) + " 招");
                return;
            }
            // ★ 有提交记录但字还在：抖音发完不清框。绝不能再换一招重发，
            // 直接回到 attempt=0 的「等确认」分支（那里不会再点任何发送动作）。
            if (com.doudi.module.hook.CommentSender.submitTimes() > 0) {
                Logs.add("大肥鱼评论：第 " + (made + 1) + " 招已提交，等确认不再重发");
                attemptSend(activity, text, 0);
                return;
            }
            Logs.add("大肥鱼评论：第 " + (made + 1) + " 招没发出去，换下一招");
            attemptSend(activity, text, made + 1);
        }, waitMs);
    }

    /**
     * 用 root 注入一次真实点击。
     *
     * <p>只作为最后兜底：{@code su} 起一个 {@code input} 进程要几百毫秒，
     * 不能拿它当主路径。但它和手指完全同路 —— 焦点、软键盘、按钮 enabled 状态
     * 全都会被抖音自己走一遍，所以那些「必须真的在输入态」的按钮只能靠它。
     *
     * <p>异步执行，绝不占主线程；没有 root 时 exec 抛异常，吞掉即可。
     */
    /**
     * 请模块 App 做一次**系统级点击**（{@code su -c input tap}）。
     *
     * <p>为什么不让抖音进程自己 su：Magisk 的授权是按请求进程的 uid 记的，
     * 抖音调 su 等于给**抖音**授 root，用户明确拒绝（封号 / 闪退风险）。
     * 走广播交给模块 App 自己的进程，root 只落在模块身上，宿主拿不到。
     *
     * <p>延迟代价：广播会冷启动模块进程（约 0.5-1 秒）+ su 起进程（约 0.3 秒），
     * 所以调用之后必须等 2 秒左右再回读输入框，不能按 View 层注入的 550ms 判。
     */
    /**
     * 评论面板内部的点击：**优先系统级注入**，进程内派发只做兜底。
     *
     * <p>2026-12-08 实测：这个面板（独立 Window）对 View 层合成事件基本不认 ——
     * 同一坐标 {@code adb shell input tap} 一按就有反应，进程内 dispatchTouchEvent
     * 面板一概忽略（输入栏点不弹键盘、发送点了不发、× 点了不关）。
     * 所以这里反过来：能走系统级就走系统级，只有守护进程不在时才退回进程内。
     */
    private static boolean panelTap(View root, View target) {
        if (root == null || target == null) {
            return false;
        }
        // 只走进程内派发 —— 这是 12-07 起「回复」一直能成功的那条路。
        // 绝不能再顺手补一次系统级点击：两次点击之间列表会滚，第二下会落到
        // 下一行（实测点到了「展开1条回复」上），这就是「有点击、没评论」的来源。
        // 系统级只在「点了没反应」时由调用方补（见 tapReplyThenActive）。
        return touch(root, target);
    }

    /**
     * 评论列表滚动。
     *
     * <p>{@code times} 正数 = 往下滑（看更旧的评论），负数 = 往上滑（回顶部）。
     * 为了「别每次都回复第一条」，挑之前会先滑 1~2 屏换一批评论。
     * 手势走系统级 swipe（{@code input swipe}），进程内在面板里不生效。
     * 起点取屏幕 72% 高度（评论列表中部），终点 40%，不碰顶部搜索条和底部输入栏。
     */
    /**
     * 找评论面板里那块真正在滚的列表容器。
     *
     * <p>拿到它自己的屏幕矩形，滑动就只在这块区域里发生 ——
     * 用整屏比例发手势会把面板本身往下拽（用户看到的「评论被折叠」）。
     * 不看 {@code isShown()}：弹出层里的子控件经常全报 false。
     */
    private static View findScrollableList(View root) {
        if (root == null) {
            return null;
        }
        List<View> all = new ArrayList<>();
        collectScrollers(root, all, 0);
        View best = null;
        int bestH = 0;
        for (View v : all) {
            if (v.getHeight() > bestH) {
                bestH = v.getHeight();
                best = v;
            }
        }
        return best;
    }

    private static void collectScrollers(View node, List<View> out, int depth) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 12
                || node.getVisibility() != View.VISIBLE
                || node.getWidth() <= 0 || node.getHeight() <= 0) {
            return;
        }
        String cls = node.getClass().getName();
        if (node instanceof ViewGroup
                && (cls.contains("RecyclerView") || cls.contains("ListView")
                || cls.contains("ScrollView") || cls.contains("ViewPager"))) {
            out.add(node);
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectScrollers(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void scrollCommentList(Activity activity, int times) {
        View root = panelRoot(activity);
        if (root == null || root.getWidth() <= 0 || times == 0) {
            return;
        }
        int screenH = root.getResources().getDisplayMetrics().heightPixels;
        int count = Math.abs(times);
        // ★ 2026-12-10 用户实测：滑动之后评论面板被「折叠」成半收态。
        // 根因是手势按**屏幕比例**发的（0.72 → 0.40 屏高，一次拖 768px），
        // 在半屏面板里这一拖等于把整块 sheet 往下拽，抖音当成「收起面板」。
        // 现在改成按**评论列表控件自己的矩形**发，位移只占列表高度的 30%，
        // 并且绝不越过列表上下边界。
        View list = findScrollableList(root);
        int x, y1, y2;
        if (list != null && list.getHeight() > dp(root, 120)) {
            int[] la = new int[2];
            list.getLocationOnScreen(la);
            int top = la[1];
            int h = list.getHeight();
            x = la[0] + list.getWidth() / 2;
            int span = Math.max(dp(root, 100), Math.round(h * 0.30f));
            y1 = top + Math.round(h * 0.68f);
            y2 = y1 - span;
            if (y2 < top + Math.round(h * 0.12f)) {
                y2 = top + Math.round(h * 0.12f);
            }
        } else {
            // 找不到列表容器才退回比例，但位移压到 0.22 屏高，避免把面板拖折叠
            int[] at = new int[2];
            root.getLocationOnScreen(at);
            x = Math.round(at[0] + root.getWidth() / 2f);
            y1 = Math.round(screenH * 0.66f);
            y2 = Math.round(screenH * 0.44f);
        }
        // 负数 = 回滑：手指反向拖动，列表往上走（回到刚打开时那一段）
        int from = times > 0 ? y1 : y2;
        int to = times > 0 ? y2 : y1;
        for (int i = 0; i < count; i++) {
            // ★ 必须走**同步**通道：队列化之后 swipe 要等主线程空下来才发，
            // 而这里紧接着 sleep 完就去收候选 —— 收的是没滑之前那一屏，
            // 于是「一直评第一条」。systemCmdBlocking 写完当场等守护读走。
            boolean ok = systemCmdBlocking("swipe " + x + " " + from + " " + x + " " + to + " 380");
            if (!ok) {
                swipe(root, from, to, 380L);
            }
            android.os.SystemClock.sleep(430L);
        }
        Logs.add("大肥鱼评论：评论列表" + (times > 0 ? "下滑 " : "回滑 ") + count
                + " 屏（列表内 " + from + "→" + to + "，不碰面板边界）");
        // 列表滑完还要一帧才铺好新的行；不睡这一下，紧接着去收集「回复」按钮
        // 抓到的是滑走前那批（甚至空），日志就是「这屏没找到可回复的评论」。
        android.os.SystemClock.sleep(650L);
    }

    /**
     * 系统级点击的投递口。
     *
     * <p>2026-12-08 实测：ColorOS 把发给模块 App 的广播标成
     * {@code should be proxyed}（日志原文），排队甚至直接丢，
     * 于是「请求系统级点击」永远是空动作 —— 发送键、输入栏全都点不动。
     *
     * <p>现在改走**文件**：root 守护进程（/data/adb/service.d/doudi_tapd.sh）
     * 每 0.12 秒读一次这个文件，读到就执行 {@code input tap}。
     * 写文件不经过任何广播/服务限制，实测稳定。广播仍然留着做兜底。
     */
    private static boolean rootTapViaApp(final Activity activity, final float x, final float y) {
        if (systemTap(x, y)) {
            return true;
        }
        if (activity == null) {
            return false;
        }
        try {
            android.content.Intent it = new android.content.Intent("com.doudi.module.TAP");
            it.setPackage("com.doudi.module");
            it.putExtra("cmd", "input tap " + Math.round(x) + " " + Math.round(y));
            activity.sendBroadcast(it);
            Logs.add("调试：已请模块做系统级点击 (" + Math.round(x) + "," + Math.round(y) + ")");
            return true;
        } catch (Throwable t) {
            Logs.add("调试：请求系统级点击失败 " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 守护进程要读的命令文件（广播不通之后的唯一可靠通道）。 */
    private static final String TAP_FILE =
            "/sdcard/Android/media/com.ss.android.ugc.aweme/doudi_tap.txt";

    /** 把一条命令交给 root 守护进程执行（tap / key / swipe）。 */
    private static boolean systemTap(float x, float y) {
        // 每一次系统级点击都留坐标：用户报「评论完会误触分享」，
        // 只有把每条点击和它之后弹出的面板对起来，才能确定是哪一下点歪了。
        Logs.add("调试：点击 " + Math.round(x) + "," + Math.round(y));
        return systemCmd("tap " + Math.round(x) + " " + Math.round(y));
    }

    /**
     * 系统级按键（走 root 守护进程的 {@code input keyevent}）。
     *
     * <p>为什么不用 {@code activity.dispatchKeyEvent}：评论面板是抖音自己的**独立窗口**，
     * Activity 的按键只会送到宿主窗口，面板收不到 —— 这就是「按了返回面板纹丝不动」
     * 却「adb keyevent 4 一按就关」的原因。
     */
    private static boolean systemKey(int code) {
        return systemCmd("key " + code);
    }

    private static boolean systemCmd(String cmd) {
        // ★ 2026-12-13 重写：命令必须**排队、逐条确认被消费**，绝不并发写同一个文件。
        //
        // 之前是「写完 600ms 看一眼，文件还有内容就判定守护失联」：
        //  1) 下一条命令刚好覆盖进来，也会被当成失联 → 平白多一次 su；
        //  2) suExecAsync 每次都 pkill + setsid 起一份，而多条命令几乎同时到达，
        //     互相把对方刚起的杀掉，几小时就堆出 700+ 副本（实测 ps 700 行）；
        //  3) 几百个副本同时 cat 同一个文件，命令被某个副本抢走、其余空转，
        //     表现为「点了没反应」，整机 load 也被拖到 300。
        //
        // 现在：单队列串行 → 写完等它被读走 → 才轮到下一条。
        // 文件里的内容不再是「我这条」就不再管它；真的两次都没人读，才 su 直执行 + 重启守护。
        synchronized (QUEUE) {
            QUEUE.add(new TapCmd(cmd));
        }
        pumpTapQueue();
        return true;
    }

    /**
     * 一条待执行的点击。
     *
     * <p>★ 2026-12-13 用户反馈「评论完就点到分享 / 点到其他地方」。
     * 队列串行化之后，每条命令都要等上一条被消费（最多 2 秒），
     * 而评论一轮会连着发七八个坐标（点评论入口、点输入栏、点发送键…）。
     * 等轮到「点输入栏」时面板早就收起来了，那个坐标就落到视频页右侧 ——
     * 正好是分享按钮。原来文件通道是「后写覆盖前写」，积压会被自然冲掉，
     * 所以以前没这个问题；串行之后必须自己判过期。
     *
     * <p>点击是「当前屏幕此刻」的动作，排队超过 {@link #TAP_TTL_MS} 就没有意义了：
     * 执行它一定点错地方。所以过期的直接丢，宁可少点一下，也不能点歪。
     */
    private static final class TapCmd {
        final String cmd;
        /** 按键（key 4 等）不依赖屏幕坐标，永远不过期。 */
        final boolean isKey;
        final long at = System.currentTimeMillis();

        TapCmd(String cmd) {
            this.cmd = cmd;
            this.isKey = cmd != null && cmd.startsWith("key ");
        }
    }

    /** 点击命令的最长排队时间；超过就作废。按键不受此限。 */
    private static final long TAP_TTL_MS = 900L;

    /**
     * 把还没发出去的点击全部作废。
     *
     * <p>只清队列，不动正在等待消费的那一条（它已经在系统手里了）。
     */
    private static void clearTapQueue(String why) {
        int n;
        synchronized (QUEUE) {
            n = QUEUE.size();
            QUEUE.clear();
        }
        if (n > 0) {
            Logs.add("调试：清掉 " + n + " 条待发点击（" + why + "）");
        }
    }

    /** 待执行的点击/按键命令（systemCmd 可能被多个线程调用）。 */
    private static final java.util.ArrayDeque<TapCmd> QUEUE = new java.util.ArrayDeque<>();
    /** 是否有一条命令已经写进文件、正在等守护消费（同步通道要等它让路）。 */
    private static volatile boolean sInFlight;
    /** 队列泵是否在跑；只在主线程读写，不加锁。 */
    private static boolean sPumping;
    /** 上次重启守护的时间，用于去抖。 */
    private static long sDaemonRestartAt;

    private static void pumpTapQueue() {
        if (sPumping) {
            return;
        }
        sPumping = true;
        HANDLER.post(FatFishHook::nextTapCmd);
    }

    private static void nextTapCmd() {
        TapCmd task;
        synchronized (QUEUE) {
            task = QUEUE.poll();
        }
        if (task == null) {
            sPumping = false;
            return;
        }
        long age = System.currentTimeMillis() - task.at;
        // ★ 2026-12-13 用户报「评论了但评论区没关，带到下一条视频」。
        // 现场日志：`丢弃过期点击 key 4（排队 1227ms）` ——
        // 收盘的返回键被当成过期点击丢了，模块却照写「收盘复核通过」。
        // 按键（BACK）不依赖屏幕坐标，什么时候按都是「返回」，
        // 所以按键永不判过期；只有 tap/swipe 这种带坐标的才会点歪。
        if (!task.isKey && age > TAP_TTL_MS) {
            // 过期的点击一定落在错的界面上（面板已收、已经翻页）——直接丢。
            Logs.add("调试：丢弃过期点击 " + task.cmd + "（排队 " + age + "ms）");
            HANDLER.postDelayed(FatFishHook::nextTapCmd, 40L);
            return;
        }
        if (!writeTapFile(task.cmd)) {
            Logs.add("调试：点击文件写不进去，改走 su");
            suExecAsync(task.cmd);
            sInFlight = false;
            HANDLER.postDelayed(FatFishHook::nextTapCmd, 140L);
            return;
        }
        sInFlight = true;
        awaitConsumed(task.cmd, 0);
    }

    /**
     * 同步执行一条系统命令（**不进队列**，写完当场等它被消费）。
     *
     * <p>★ 2026-12-13 用户报「评论区往下滑了但一直评第一条」。
     *
     * <p>病根是队列化带来的时序错位：{@code systemCmd} 只是把命令塞进队列，
     * 真正写文件要等主线程回到消息循环 —— 而 {@code scrollCommentList}
     * 是在主线程里 {@code sleep(430)} 接着就收集「回复」候选。
     * 于是滑动命令还没发出去，候选已经收集完了：收的还是没滑之前那屏，
     * 挑来挑去都是第一条。旧代码是同步写文件 + sleep，所以以前是好的。
     *
     * <p>这里给滑动这类「必须立刻生效」的动作开一条同步通道：
     * 先等队列空出来（避免互相覆盖），再直接写文件并轮询确认被守护读走。
     * 按键（key）不走这里，仍走队列异步。
     */
    private static boolean systemCmdBlocking(final String cmd) {
        long idle = System.currentTimeMillis() + 600L;
        while (System.currentTimeMillis() < idle) {
            boolean busy;
            synchronized (QUEUE) {
                busy = sInFlight || !QUEUE.isEmpty();
            }
            if (!busy) {
                break;
            }
            android.os.SystemClock.sleep(30L);
        }
        if (!writeTapFile(cmd)) {
            Logs.add("调试：同步命令写不进文件，改走 su 直执行");
            return suExecAsyncDirect(cmd);
        }
        long until = System.currentTimeMillis() + 900L;
        while (System.currentTimeMillis() < until) {
            String left = readTapFile();
            if (left == null || left.isEmpty() || !left.equals(cmd)) {
                return true;
            }
            android.os.SystemClock.sleep(35L);
        }
        Logs.add("调试：同步命令 900ms 没被消费，改走 su 直执行");
        return suExecAsyncDirect(cmd);
    }

    /**
     * 等守护把文件读走。
     *
     * <p>判据是「文件空了 或者 内容已经不是我这条」—— 后者说明下一条命令被谁写进来了，
     * 这条要么已被消费要么已被覆盖，都不该再按失联处理。
     */
    private static void awaitConsumed(final String pending, final int attempt) {
        HANDLER.postDelayed(() -> {
            String left = readTapFile();
            boolean consumed = left == null || left.isEmpty() || !left.equals(pending);
            if (consumed) {
                sInFlight = false;
                // 留一点间隔，让 input tap 真正落下去，避免两条点击糊在一起
                HANDLER.postDelayed(FatFishHook::nextTapCmd, 60L);
                return;
            }
            if (attempt < 4) {
                awaitConsumed(pending, attempt + 1);
                return;
            }
            Logs.add("调试：点击命令 2 秒没被消费，重启守护后继续");
            sInFlight = false;
            restartDaemon();
            suExecAsyncDirect(pending);
            HANDLER.postDelayed(FatFishHook::nextTapCmd, 260L);
        }, attempt == 0 ? 110L : 150L);
    }

    /** 读投递文件内容；读不到返回 null。 */
    private static String readTapFile() {
        java.io.FileInputStream in = null;
        try {
            java.io.File f = new java.io.File(TAP_FILE);
            if (!f.exists() || f.length() <= 0) {
                return "";
            }
            in = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 256)];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, "UTF-8").trim();
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 把守护进程重启成单个干净实例。
     *
     * <p>30 秒去抖：一轮评论里可能连着几次点击，不能每次失败都把守护掀一遍。
     * 脚本本身有 mkdir 原子锁，多起几份也只会留一个活着。
     */
    private static void restartDaemon() {
        long now = System.currentTimeMillis();
        if (now - sDaemonRestartAt < 30_000L) {
            return;
        }
        sDaemonRestartAt = now;
        suExecAsyncDirect("pkill -f doudi_tapd.sh; sleep 0.4; "
                + "rm -rf /sdcard/Android/media/com.ss.android.ugc.aweme/doudi_tapd.lock; "
                + "setsid sh /data/adb/service.d/doudi_tapd.sh </dev/null >/dev/null 2>&1 &");
    }

    /**
     * 只执行一条命令，不再顺手重启守护。
     *
     * <p>原来 suExecAsync 里捆了「pkill + 重新拉起」，于是每一次失联都等于重启一次；
     * 多条命令同时失联就会互相杀对方的守护，这是副本爆炸的直接原因。
     * 现在执行和重启彻底分开，重启只由 {@link #restartDaemon()} 做，还带去抖。
     */
    private static boolean suExecAsyncDirect(final String cmd) {
        try {
            new Thread(() -> {
                try {
                    suExec(cmd);
                } catch (Throwable ignored) {
                }
            }, "doudi-su").start();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 只负责把命令写进投递文件；写不进去返回 false。 */
    private static boolean writeTapFile(String cmd) {
        java.io.FileOutputStream out = null;
        try {
            out = new java.io.FileOutputStream(TAP_FILE, false);
            out.write(cmd.getBytes("UTF-8"));
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 在后台线程用 su 执行一次，主线程不等。
     *
     * <p>su 起一个 {@code input} 进程要 200~400ms，放主线程会把这一拍卡住；
     * 但它是「文件通道死了」时唯一的活路，所以必须有。
     *
     * <p>2026-12-13：这里原来捆了「pkill + setsid 重新拉起守护」，
     * 每次失联都重启一次，多线程同时失联就互相杀对方刚起的守护 → 700+ 副本。
     * 现在执行与重启分开，重启统一走 {@link #restartDaemon()}（30 秒去抖，脚本自带原子锁）。
     */
    private static boolean suExecAsync(final String cmd) {
        restartDaemon();
        return suExecAsyncDirect(cmd);
    }

    /**
     * 用 su 直接跑一条 shell 命令（{@code input tap x y}）。
     *
     * <p>不阻塞调用方：进程在独立线程里回收输出并 waitFor。
     * 主线程只负责把命令扔出去，点击本身由系统在几十毫秒内完成。
     */
    private static boolean suExec(String cmd) {
        try {
            final Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            Thread t = new Thread(() -> {
                try {
                    java.io.InputStream in = p.getInputStream();
                    byte[] buf = new byte[512];
                    // 必须读干净：不读的话子进程可能因为管道写满而卡住
                    while (in.read(buf) >= 0) {
                        // 丢弃
                    }
                    in.close();
                    java.io.InputStream err = p.getErrorStream();
                    while (err.read(buf) >= 0) {
                        // 丢弃
                    }
                    err.close();
                    p.waitFor();
                } catch (Throwable ignored) {
                }
            }, "doudi-su");
            t.setDaemon(true);
            t.start();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 控件中心的屏幕坐标。
     *
     * <p>尺寸先用布局后的 getWidth/Height，拿不到再退到 getMeasuredWidth/Height ——
     * 抖音的发送键是键盘工具栏刚插进来的，查找和点击之间可能还没走完 layout，
     * 这时 getWidth() 是 0。原来这里直接 return null，日志里就只剩一句
     * 「第 2 招，系统级 input tap（失败）」，看起来像 root 不通，
     * 其实是**连坐标都没算出来、广播根本没发出去**。
     */
    private static float[] screenCenter(View v) {
        if (v == null) {
            return null;
        }
        int w = v.getWidth() > 0 ? v.getWidth() : v.getMeasuredWidth();
        int h = v.getHeight() > 0 ? v.getHeight() : v.getMeasuredHeight();
        if (w <= 0 || h <= 0) {
            return null;
        }
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        return new float[]{at[0] + w / 2f, at[1] + h / 2f};
    }

    private static void rootTap(final float x, final float y) {
        try {
            new Thread(() -> {
                Process p = null;
                try {
                    p = Runtime.getRuntime().exec(new String[]{
                            "su", "-c", "input tap "
                            + Math.round(x) + " " + Math.round(y)});
                    int rc = p.waitFor();
                    // 以前这里什么都不记：su 被拒、input 找不到、INJECT_EVENTS 被拦，
                    // 三种情况在日志里长得一模一样 —— 都是「点了没反应」。
                    // 把退出码和 stderr 记下来，一次就知道卡在哪。
                    if (rc != 0) {
                        Logs.add("调试：root tap 失败 rc=" + rc + " " + readAll(p.getErrorStream()));
                    }
                } catch (Throwable t) {
                    Logs.add("调试：root tap 异常 " + t.getClass().getSimpleName()
                            + " " + t.getMessage());
                } finally {
                    if (p != null) {
                        try {
                            p.destroy();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "doudi-roottap").start();
        } catch (Throwable ignored) {
        }
    }

    /** 把一个流读成一行短文本（诊断用，最多 200 字）。 */
    private static String readAll(java.io.InputStream in) {
        if (in == null) {
            return "";
        }
        try {
            byte[] buf = new byte[512];
            int n = in.read(buf);
            if (n <= 0) {
                return "";
            }
            String s = new String(buf, 0, n, "UTF-8").replace('\n', ' ').trim();
            return s.length() > 200 ? s.substring(0, 200) : s;
        } catch (Throwable t) {
            return "";
        }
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
    /**
     * 上次真正写过字的那个输入框实例。
     *
     * <p>2026-12-10 真机：评论面板在输入后会把 {@code CommentMentionEditText}
     * 从 View 树里摘掉重建，{@code findEditText} 之后一路返回 null ——
     * 于是 imeSend / enterKey / 几何点发送 三个「免按钮」方案全部失效，
     * 日志就是「三种免按钮方式都没成功」。这个引用用来兜住那种情况：
     * 只要实例还活着（getWindowToken 非空），就直接拿它发。
     */
    private static volatile WeakReference<android.widget.EditText> sLastInput =
            new WeakReference<>(null);

    /** 找输入框；树里找不到就用上次写字那个实例（可能已被摘出树）。 */
    private static android.widget.EditText editTextOrCached(View root) {
        android.widget.EditText et = findEditText(root);
        if (et != null) {
            sLastInput = new WeakReference<>(et);
            return et;
        }
        android.widget.EditText cached = sLastInput.get();
        if (cached != null) {
            try {
                if (cached.getWindowToken() != null) {
                    return cached;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean enterKey(View root) {
        View box = editTextOrCached(root);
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
        View box = editTextOrCached(root);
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
     * 几何定位发送键：不看文字，只看「输入框这一行的最右端」。
     *
     * <p>41.5 的发送键是输入栏右侧一颗自绘图标 —— View 树里没有它、
     * 无障碍树有时也抓不到，这时候唯一还能用的就是坐标：
     * 它一定和输入框同一行，紧贴输入栏右端（实测截图 1080×2400：
     * 输入框 y=1246 那一行，发送键中心 x≈988）。
     * 所以取「输入框中心 y + 屏宽 93%」，既不会落到下方的「同时发布作品」上，
     * 也不会点到面板右上角的 ×。
     */
    private static boolean tapSendByGeometry(Activity activity) {
        View root = panelRoot(activity);
        if (root == null) {
            return false;
        }
        android.widget.EditText box = editTextOrCached(root);
        if (box == null) {
            return false;
        }
        int[] ba = realScreenLoc(box, box.getRootView());
        android.util.DisplayMetrics dm = root.getResources().getDisplayMetrics();
        android.graphics.Rect r = findSendRectA11y(activity);
        int x;
        int y;
        if (r != null && r.centerY() > dm.heightPixels * 0.3f) {
            x = r.centerX();
            y = r.centerY();
        } else {
            // 无障碍没给到可信矩形时，只认「输入框这一行的最右端」——
            // 发送键和输入框同排，这是唯一稳的几何关系。
            x = Math.round(dm.widthPixels * 0.93f);
            y = ba[1] + box.getHeight() / 2;
        }
        // 最后一关：落点绝不能是视频页动作栏（赞/评论/收藏/分享）。
        // 上面已经用「同输入框同一行」筛掉了假的发送矩形，万一还是算歪了，
        // 这里再兜一次 —— 宁可这条不点、交给回车，也不要弹出分享面板。
        if (sendPointUnsafe(activity, x, y)) {
            Logs.add("大肥鱼评论：几何落点 (" + x + "," + y + ") 在动作栏范围内，放弃这一击");
            return false;
        }
        boolean ok = systemTap(x, y);
        Logs.add("大肥鱼评论：几何点发送 (" + x + "," + y + ")"
                + (ok ? " 已发" : "（通道失败）"));
        return ok;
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
    /**
     * 跨所有窗口找发送键。
     *
     * <p>2026-12-08 真机：uiautomator dump 明明抓到 {@code TextView text="发送"}
     * {@code bounds=[927,2242][1005,2245]}，可 {@link #findSendButton(View)} 在
     * panelRoot 那一个窗口里怎么扫都没有 —— 评论面板的输入栏和发送键**不在同一个
     * Window 里**（输入栏在面板窗口，发送键在它上面那层工具栏窗口）。
     * 只扫一个 root 永远找不到，这条评论就白填了。
     */
    private static View findSendButtonAnywhere(Activity activity, View root) {
        View found = findSendButton(root);
        if (found != null) {
            return found;
        }
        try {
            for (View r : allRoots(activity)) {
                if (r == null || r == root) {
                    continue;
                }
                View s = findSendButton(r);
                if (s != null) {
                    Logs.add("大肥鱼评论：发送键在另一个窗口找到了");
                    return s;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static View findSendButton(View root) {
        if (root == null) {
            return null;
        }
        List<View> candidates = new ArrayList<>();
        collectSendCandidates(root, 0, candidates);
        if (candidates.isEmpty()) {
            // 全树扫不到时，改在**输入框附近**找：抖音的「发送」和输入框一定在同一个
            // 行容器里（真机截图：输入框右边那颗红色按钮）。按祖先往上找两三层，
            // 比全树扫稳得多 —— 面板是 PopupWindow 子窗口，全树扫经常连面板都摸不到。
            View near = findSendNearInput(root);
            if (near != null) {
                Logs.add("大肥鱼评论：全树没扫到发送键，改在输入框附近找到了");
                return near;
            }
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
        // 不用 isShown()：评论面板是 PopupWindow 的子窗口，里面所有控件的 isShown()
        // 都是 false（真机：界面上红色「发送」清清楚楚，这里却报「整棵树里没有发送/发布」）。
        // 判据换成「VISIBLE + 有尺寸」，效果等价，而且能穿过这一层。
        if (node == null || depth > MAX_DEPTH || out.size() >= 12
                || node.getVisibility() != View.VISIBLE
                || node.getWidth() <= 0 || node.getHeight() <= 0) {
            return;
        }
        String text = node instanceof TextView ? String.valueOf(((TextView) node).getText()).trim() : "";
        CharSequence cd = node.getContentDescription();
        String desc = cd == null ? "" : cd.toString().trim();
        // 用 contains 而不是 equals：真机 uiautomator dump 出来的是「发送」带前后空白，
        // 还有版本会写成「发送(1)」「发布 · 公开」。精确匹配漏掉的正是这颗按钮 ——
        // 截图里红色「发送」清清楚楚，代码却报「整棵树里没有发送/发布」。
        //
        // ★ 2026-12-10 用户实测事故：评论时**点到了「同时发布作品」**。
        // 那个开关的文案里带「发布」，被这条 contains 一起收成候选，
        // 又因为它 enabled、还挨着输入栏，打分比真发送键高 —— 于是点歪了。
        // 所以先排掉「发布到别处」这类选项，只留真正提交评论的那一颗。
        if (isSendDistraction(text) || isSendDistraction(desc)) {
            return;
        }
        boolean named = (text.contains("发送") || text.contains("发布")
                || desc.contains("发送") || desc.contains("发布"))
                && (text.length() <= 6 || desc.length() <= 6);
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

    /**
     * 「看着像发送、其实不是发送」的那些控件。
     *
     * <p>2026-12-10 用户实测：评论时点到了输入栏右侧的「同时发布作品」——
     * 那个开关的文案带「发布」两字，跟真正的发送键混在同一个候选池里，
     * 而且它一般是 enabled 的，打分反而更高。
     * 这里把「发布到别处」的选项全部挡掉。
     */
    private static boolean isSendDistraction(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        // ★ 2026-12-13：加 shareSemantic。
        // 真机 dump（1080×2400）量出来视频页右侧动作栏从上到下是：
        //   评论 900,1385-1080,1586 / 收藏 897,1586-1080,1782 / 分享 900,1782-1080,1983
        // 分享那颗按钮在部分视频上的描述是「发送给朋友」—— 带「发送」两字、长度 5，
        // 正好从「发送键」的 contains 规则里混进来，于是「点发送」= 点分享：
        // 日志里的 966,1976 / 1004,1900 两条误触，落点都在分享这一块里面。
        if (shareSemantic(s)) {
            return true;
        }
        return s.contains("同时") || s.contains("作品") || s.contains("日常")
                || s.contains("同步") || s.contains("保存") || s.contains("相册")
                || s.contains("草稿") || s.contains("公开") || s.contains("仅自己")
                || s.contains("好友") || s.contains("设置");
    }

    /**
     * 「分享」这一族的语义。
     *
     * <p>它们和「发送」在字面上太像（发送给朋友 / 分享到微信 / 转发），
     * 但点在评论流程里就是事故：分享面板一弹，用户看到的就是「评论完弹分享」。
     */
    private static boolean shareSemantic(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        return s.contains("分享") || s.contains("转发") || s.contains("发给")
                || s.contains("给朋友") || s.contains("给好友") || s.contains("私信")
                || s.contains("微信") || s.contains("朋友圈") || s.contains("QQ")
                || s.contains("合拍") || s.contains("一起看") || s.contains("复制链接")
                || s.contains("举报") || s.contains("收藏") || s.contains("投抖加");
    }

    /**
     * 视频页右侧动作栏（赞 / 评论 / 收藏 / 分享）的矩形区域。
     *
     * <p>评论流程里的**任何坐标点击都不许落进来**。这块区域在评论区半屏 sheet
     * 打开时被面板压住，面板一关它就露出来 —— 而队列里那些「面板开着时算出来的
     * 坐标」（点输入栏、点发送键）这时候刚好指到它上面，这就是用户报了很久的
     * 「评论完点到收藏 / 点到分享」的真正来源。
     *
     * <p>真机实测（1080×2400，uiautomator dump）：三颗按钮的 bounds 是
     * 评论 900,1385-1080,1586 / 收藏 897,1586-1080,1782 / 分享 900,1782-1080,1983，
     * 换算成比例即 x ≥ 0.83w、y 在 0.577h~0.826h。
     * 键盘弹起时真正的发送键在同一行、y≈1294（0.539h），**落在这条线下界之外**。
     *
     * <p>旧版下界写的是 0.52h（=1248），比发送键还高 —— 于是把真发送键一起拦了，
     * 评论全部发不出去。这里按实测值收到 0.57h，留 70px 余量给机型差异，
     * 既盖住三颗按钮，又碰不到发送键。
     */
    private static boolean inFeedActionBarZone(Activity activity, float x, float y) {
        if (activity == null || activity.getWindow() == null) {
            return false;
        }
        try {
            android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            return x >= dm.widthPixels * 0.82f
                    && y >= dm.heightPixels * 0.57f
                    && y <= dm.heightPixels * 0.85f;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 这个「发送点」是不是危险的（会点到视频页的动作栏）。
     *
     * <p>★ 2026-12-13 修正：判据改成**纯几何**，不再看面板开没开。
     *
     * <p>第一版无条件拦这块区域（下界 0.52h 太低），把键盘弹起时的真发送键
     * 966,1294 一起拦了，评论一条都发不出去。第二版改成「面板收起时才算危险」，
     * 可 commentPanelAlive 在面板收起后经常仍给 true（假阳性），于是漏拦，
     * 分享键照样被点到。
     *
     * <p>现在两条都不用了：区域下界收到 0.57h，真发送键（0.539h）天然在区外，
     * 不需要再拿面板状态做二次判断。只要坐标落进 评论/收藏/分享 三颗按钮，
     * 就一定是错的 —— 发送键不可能在那儿。
     */
    private static boolean sendPointUnsafe(Activity activity, float x, float y) {
        return inFeedActionBarZone(activity, x, y);
    }

    /**
     * 屏幕上是「分享给…」那个分享面板吗（安全网用）。
     *
     * <p>即便前面所有拦截都失效、真有哪一击点到了分享键，
     * 也要在翻下一条之前把它收掉 —— 用户看不到面板弹出来，就不会再报这个 bug。
     */
    private static boolean shareSheetOpen(Activity activity) {
        try {
            View decor = decorOf(activity);
            if (decor == null) {
                return false;
            }
            View a = findByTextLoose(decor, new String[]{"分享给", "复制链接", "保存到相册"});
            View b = findByTextLoose(decor, new String[]{"朋友圈", "微信好友"});
            return a != null && b != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 在输入框所在的容器里找「发送」。
     *
     * <p>输入框一定能找到（CommentMentionEditText 是稳定锚点），
     * 而「发送」按钮永远和它在同一行/同一个容器里，所以顺着祖先往上两三层找，
     * 比从根节点全树扫可靠 —— 面板挂在 PopupWindow 上时，全树扫经常连面板都摸不到。
     */
    private static View findSendNearInput(View root) {
        android.widget.EditText input = findEditText(root);
        if (input == null) {
            return null;
        }
        Object parent = input.getParent();
        for (int up = 0; up < 4 && parent instanceof ViewGroup; up++) {
            ViewGroup group = (ViewGroup) parent;
            View hit = findTextIn(group, "发送");
            if (hit == null) {
                hit = findTextIn(group, "发布");
            }
            if (hit != null && hit.getWidth() > 0 && hit.getHeight() > 0) {
                return hit;
            }
            parent = group.getParent();
        }
        return null;
    }

    /** 在子树里找文字（或描述）等于 word 的控件，不看 isShown。 */
    private static View findTextIn(View node, String word) {
        if (node == null) {
            return null;
        }
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null && word.equals(cs.toString().trim())) {
                return node;
            }
        }
        CharSequence cd = node.getContentDescription();
        if (cd != null && word.equals(cd.toString().trim())) {
            return node;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View hit = findTextIn(group.getChildAt(i), word);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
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
        // ★ 2026-12-13：收盘即清队列。
        // 队列里还排着的坐标全部是「面板还开着」时算出来的（点输入栏、点发送键…）。
        // 面板一收，这些坐标就指向视频页右侧的分享/点赞按钮 ——
        // 用户看到的「评论完就点到分享 / 点到其他地方」就是它们。
        // 条数一般 0~3，但一条点歪就够把分享面板弹出来。
        clearTapQueue("收盘");
        // 锁（sCommentBusy）改到「面板真的收起来」之后再放。
        // 以前这里 1.5 秒就放，最短路径又只要 1.8 秒就收盘 —— 两个计时器错位，
        // 面板还挂在屏幕上，翻页已经开始了：看手机就是「人在评论区里，
        // 视频自己在换、评论还在往外发」。现在收盘结束统一释放。
        // 每轮收盘都重新计数：上一轮留下的计数会让这一轮直接放弃复核。
        sCloseRounds = 0;
        sClosedVerified = false;
        forceCloseAfterSend(activity, 0);
    }

    /**
     * 发完评论后的收盘：**不看检测结果，直接按返回**。
     *
     * <p>★ 2026-12-13 用户报「评论了，但评论区没关，带到下一条视频」。
     *
     * <p>病根是「用结构检测决定要不要按返回」这条路本身不成立：
     * 抖音 41.5 的评论面板大量控件是**自绘**的（「发送」都不在 View 树里，
     * 之前为发送键踩过同一个坑）。面板开着时 commentPanelOpenAny 经常返回 false，
     * 于是 closePanelStep 走进「已关闭」分支 → 一次 BACK 都没按 →
     * 写一句「收盘复核通过」就放锁翻页 → 面板跟着到下一条视频。
     *
     * <p>但发完这一刻，面板**一定是开着的**（我们刚在里面打完字、点了发送），
     * 这是流程本身提供的事实，比任何检测都可靠。所以这里无条件按返回：
     * 面板开着就是关面板；万一已经关了，视频页上按一次返回最多弹个提示，
     * 不会像「漏关」那样把整个评论区带到下一条视频。
     *
     * <p>第 2 步只在「键盘还弹着 或 检测说还开着」时补一次返回，
     * 第 3 步才回到 × 候选兜底（极少走到）。
     */
    private static void forceCloseAfterSend(final Activity activity, final int step) {
        final int gen = sCommentGen;
        HANDLER.postDelayed(() -> closePanelTry(activity, 0, gen), 320L);
    }

    /**
     * 收盘：按候选位置点 ×，**每点一次就回读输入框确认**，真关掉才翻页。
     *
     * <p>★ 2026-12-13 用户确认「能评论成功，但评论区不关、带到下一个视频」。
     *
     * <p>根因是 × 的位置：面板有两种形态 ——
     * <ul>
     *   <li>整屏面板：标题栏在屏幕最顶，× 实测在 (1010, 74)；</li>
     *   <li>半屏 sheet：上面还留着半个视频画面，标题栏被压到 y≈830。</li>
     * </ul>
     * 之前只写死「屏幕右上角」，半屏面板时点的是视频页的搜索图标，
     * 面板当然不动，然后流程照写「收盘完成」翻页 —— 评论区就跟着视频走了。
     *
     * <p>所以这里不猜一次，按两个形态各试一次，每次都用**输入框还在不在**
     * 回读确认（这个信号比文案判面板可靠：面板一关，输入框就 detach）。
     * 两次都没关掉才算失败，交给下一轮/翻页闸继续挡。
     */
    private static void closePanelTry(final Activity activity, final int idx, final int gen) {
        Activity now = currentActivity();
        if (now == null || now.isFinishing()) {
            releaseCommentLock(gen);
            HANDLER.postDelayed(FatFishHook::doScroll, 320L);
            return;
        }
        forceHideIme(now);
        boolean tapped = tapPanelClose(now);
        Logs.add("大肥鱼评论：收盘点 ×（" + (tapped ? "已点" : "没找到") + "）");
        HANDLER.postDelayed(() -> {
            Activity a = currentActivity();
            if (a != null && !a.isFinishing()) {
                String page = a.getClass().getSimpleName();
                if (page.contains("Search") || page.contains("Profile")) {
                    Logs.add("大肥鱼评论：收盘误开了「" + page + "」，按返回退回视频页");
                    systemKey(4);
                }
                // ★ GitHub 上能跑通的 AutoJS 抖音脚本（自动三连 / 仿评论）都是
                // `desc("关闭").findOne().click()` —— 走**无障碍节点**点关闭，
                // 不碰坐标。抖音 41.5 的面板是自绘控件，View 层 contentDesc 为空，
                // 但无障碍节点里「关闭」是有的（uiautomator 实测 [948,829][1068,949]）。
                // 所以 × 坐标没关掉时，用无障碍再补一刀，这是最后一道保险。
                if (panelOpenByA11y(a)) {
                    View pr = panelRoot(a);
                    View dr = a.getWindow() == null ? null : a.getWindow().getDecorView();
                    boolean ok = clickCloseViaAccessibility(pr != null ? pr : dr);
                    Logs.add("大肥鱼评论：收盘复查面板还在，无障碍点关闭" + (ok ? "已执行" : "没找到"));
                    if (!ok) {
                        systemKey(4);
                    }
                } else {
                    Logs.add("大肥鱼评论：收盘复查（无障碍）面板已关");
                }
            }
            finishClose(gen);
        }, 650L);
    }


    /**
     * 通过无障碍节点树找到面板的「关闭」并点击。
     *
     * <p>为什么不用 View.getContentDescription：抖音 41.5 的评论面板大量控件是
     * 自绘的，无障碍信息是手工填进 {@code AccessibilityNodeInfo} 的，
     * View 层的 contentDescription 经常为空 —— 但 uiautomator dump 能看到
     * 「关闭」节点（实测 bounds [948,829][1068,949]）。
     * 我们走的就是这棵树，和系统/读屏看到的一致。
     */
    private static boolean clickCloseViaAccessibility(View root) {
        if (root == null) {
            return false;
        }
        try {
            android.view.accessibility.AccessibilityNodeInfo info =
                    root.createAccessibilityNodeInfo();
            boolean ok = walkClickClose(info, 0);
            if (info != null) {
                info.recycle();
            }
            return ok;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean walkClickClose(android.view.accessibility.AccessibilityNodeInfo node,
                                          int depth) {
        if (node == null || depth > 40) {
            return false;
        }
        CharSequence cd = node.getContentDescription();
        CharSequence tx = node.getText();
        String d = cd == null ? "" : cd.toString();
        String t = tx == null ? "" : tx.toString();
        boolean isClose = d.contains("关闭") || "close".equalsIgnoreCase(d.trim())
                || t.trim().equals("关闭") || t.contains("关闭面板");
        if (isClose) {
            boolean ok = node.performAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
            if (ok) {
                Logs.add("大肥鱼评论：无障碍点中「" + (d.isEmpty() ? t : d) + "」");
            }
            return ok;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            android.view.accessibility.AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                continue;
            }
            boolean ok = walkClickClose(child, depth + 1);
            child.recycle();
            if (ok) {
                return true;
            }
        }
        return false;
    }


    /**
     * 用无障碍节点树判「评论面板还开着」。
     *
     * <p>这是目前**唯一和系统看到一致**的判据：抖音 41.5 的面板控件自绘，
     * View 层文字/描述大量为空，但无障碍节点里「关闭」「评论 N」都在
     *（uiautomator dump 能抓到，实测「关闭」bounds [948,829][1068,949]）。
     */
    private static boolean panelOpenByA11y(final Activity activity) {
        try {
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (decor == null) {
                return false;
            }
            android.view.accessibility.AccessibilityNodeInfo info =
                    decor.createAccessibilityNodeInfo();
            boolean open = a11yHasPanelMark(info, 0);
            if (info != null) {
                info.recycle();
            }
            return open;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean a11yHasPanelMark(android.view.accessibility.AccessibilityNodeInfo node,
                                            int depth) {
        if (node == null || depth > 45) {
            return false;
        }
        CharSequence d = node.getContentDescription();
        CharSequence t = node.getText();
        String ds = d == null ? "" : d.toString();
        String ts = t == null ? "" : t.toString();
        if (ds.contains("关闭") || "close".equalsIgnoreCase(ds.trim())
                || ts.trim().equals("关闭")) {
            return true;
        }
        if (ts.matches("^评论\\s*[0-9].*") || ts.contains("条评论")) {
            return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            android.view.accessibility.AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) {
                continue;
            }
            boolean hit = a11yHasPanelMark(c, depth + 1);
            c.recycle();
            if (hit) {
                return true;
            }
        }
        return false;
    }

    /** 在整棵树里找 contentDescription 含「关闭」的控件（面板 × 的稳定特征）。 */
    private static View findByCloseDesc(View root) {
        try {
            List<View> all = new ArrayList<>();
            collectAllVisible(root, 0, all);
            for (View v : all) {
                CharSequence cd = v.getContentDescription();
                if (cd != null) {
                    String d = cd.toString();
                    if (d.contains("关闭") || "close".equalsIgnoreCase(d.trim())) {
                        return v;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }



    private static void finishClose(final int gen) {
        Activity now = currentActivity();
        if (now != null && !now.isFinishing()) {
            String page = now.getClass().getSimpleName();
            // 点 × 时面板若已不在，这一下会落在视频页右上角（搜索）。
            // 认页面名字退回来，绝不让播放停在搜索/主页上。
            if (page.contains("Search") || page.contains("Profile")) {
                Logs.add("大肥鱼评论：收盘误开了「" + page + "」，按返回退回视频页");
                systemKey(4);
            }
        }
        if (sCloseRounds == 0) {
            sCloseRounds = 1;
            Logs.add("大肥鱼评论：收盘完成（面板与键盘已收）");
        }
        releaseCommentLock(gen);
        HANDLER.postDelayed(FatFishHook::doScroll, 620L);
    }

    /** 取控件文字（TextView 的 text，退而取 contentDescription）。 */
    private static String textOfView(View v) {
        try {
            if (v instanceof android.widget.TextView) {
                CharSequence c = ((android.widget.TextView) v).getText();
                return c == null ? "" : c.toString().trim();
            }
            CharSequence cd = v.getContentDescription();
            return cd == null ? "" : cd.toString().trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 控件中心相对于**面板根 View** 的坐标。
     *
     * <p>为什么不直接用 getLocationOnScreen：抖音的面板窗口会带窗口级偏移，
     * 实测算出来是 (988,-1213) 这种负值 —— 而「时间 · 地区　回复」这种
     * 半屏 sheet 的根 View 自己就在 y≈800，直接加屏幕坐标必然点空。
     * 沿 parent 链累加 left/top 不经过窗口变换，最后再补面板根自己的屏幕位置。
     */
    private static int[] localPointInRoot(View v, View root) {
        if (v == null || root == null) {
            return null;
        }
        float x = v.getWidth() / 2f + v.getTranslationX();
        float y = v.getHeight() / 2f + v.getTranslationY();
        View cur = v;
        int guard = 0;
        while (cur != null && cur != root && guard++ < 60) {
            x += cur.getLeft();
            y += cur.getTop();
            android.view.ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        if (cur != root) {
            return null;
        }
        return new int[]{Math.round(x), Math.round(y)};
    }

    /**
     * 点评论面板右上角的 ×（关闭）。
     *
     * <p>坐标双路：先按控件自身位置算，算出来不在屏幕上方就退到「右上角比例」。
     * 面板窗口的 getLocationOnScreen 经常给出负值 / 偏移 500px 的老毛病，
     * 所以比例兜底必须有：1080 宽面板实测 × 在 (1010, 74)。
     */
    private static boolean tapPanelClose(final Activity activity) {
        // ★ 2026-12-13 用户报「评论完就点到收藏/分享」，而且明确要求评论链路不要动。
        // 病根就是这里之前的两套「盲点」：
        //   ① 在面板右上角按比例猜坐标（半屏面板时猜错，落到视频页右侧操作栏）；
        //   ② 找不到 × 时按「最靠右上」挑控件 —— 那一带全是分享/海报/收藏图标，
        //      正是历史上「评论完弹出分享面板 / 点了收藏」的来源。
        // 现在只认「关闭」这一个语义：View 层的 contentDescription，
        // 找不到就返回 false，由调用方走无障碍节点点击（GitHub 上 AutoJS 脚本的通用做法），
        // 再不行按系统返回。**绝不按坐标盲点。**
        View root = panelRoot(activity);
        if (root == null) {
            return false;
        }
        View close = findByCloseDesc(root);
        if (close == null) {
            View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            if (decor != null && decor != root) {
                close = findByCloseDesc(decor);
                if (close != null) {
                    root = decor;
                }
            }
        }
        if (close == null) {
            return false;
        }
        int[] p = localPointInRoot(close, root);
        if (p == null) {
            return false;
        }
        int[] rl = new int[2];
        try {
            root.getLocationOnScreen(rl);
        } catch (Throwable ignored) {
            rl[0] = 0;
            rl[1] = 0;
        }
        int sx = rl[0] + p[0];
        int sy = rl[1] + p[1];
        android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        if (sx <= 0 || sx >= dm.widthPixels || sy <= 0 || sy >= dm.heightPixels) {
            return false;
        }
        Logs.add("大肥鱼评论：点面板「关闭」(" + sx + "," + sy + ")");
        return systemTap(sx, sy);
    }


    /** 收完面板才放开翻页锁；代数变了说明已经进下一条，不能再动新锁。 */
    private static void releaseCommentLock(final int gen) {
        if (gen == sCommentGen) {
            sCommentBusy = false;
        }
    }

    /**
     * 收盘一步。
     *
     * <p>顺序是实测排出来的，每一步都先确认「输入框还在不在」：
     * <ol>
     *   <li>点面板右上角的 ×：面板自己的控件，最可靠，键盘跟着收；</li>
     *   <li>直接 hideSoftInput 收键盘：**「评论完键盘不收」的直接解药**；</li>
     *   <li>对 Activity 派发返回：面板是独立窗口，经常无效，留作兜底；</li>
     *   <li>往下拖：面板支持手势收起。</li>
     * </ol>
     */
    private static void closePanelStep(final Activity activity, final int step) {
        final int gen = sCommentGen;
        HANDLER.postDelayed(() -> {
            if (activity == null || activity.isFinishing()) {
                releaseCommentLock(gen);
                HANDLER.postDelayed(FatFishHook::doScroll, 300L);
                return;
            }
            boolean panelOpen = commentPanelOpenAny(activity);
            // 键盘无条件先收：面板挂着 / 键盘挂着是两件事，
            // 键盘挂在屏幕上会一路带到下一条视频（用户截图就是这个现场）。
            View decor0 = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            if (imeVisible(decor0)) {
                View root0 = panelRoot(activity);
                android.widget.EditText et0 = root0 == null ? null : findEditText(root0);
                if (et0 != null) {
                    hideKeyboard(activity, et0);
                    if (step == 1) {
                        Logs.add("大肥鱼评论：键盘还弹着，已调 hideSoftInput 收起");
                    }
                }
            }
            if (panelOpen && step < 3) {
                if (step < 2) {
                    // ★ 2026-12-10 真机结论：面板开着时，系统级 BACK 是最可靠的关法。
                    // 日志两轮实测：× 候选全点了一遍「都没关掉」，随即 BACK 一下就关了。
                    // 而点 × 有副作用 —— 上一轮就是把「分享 / 海报 / AI 解析」当成 × 点掉了。
                    // 所以顺序改成「先 BACK（最多两次），再退回点 ×」。
                    boolean sent = systemKey(4);
                    if (!sent) {
                        AutoNav.closeOverlay(activity);
                    }
                    Logs.add("大肥鱼评论：发系统级返回收盘（第 " + (step + 1) + " 次）");
                } else {
                    // BACK 也没关掉才去找 ×：这一步只在面板卡死时才会走到
                    closeByCandidates(activity);
                    Logs.add("大肥鱼评论：返回关不掉，改点 × 候选");
                }
                closePanelStep(activity, step + 1);
                return;
            }
            if (panelOpen) {
                // ★ 2026-12-10 用户报「上一个视频的评论区被带到下一个视频」。
                // 原来这里直接记一条 error 就放锁翻页 —— 面板其实还开着。
                // 现在不放了：再走一整轮（× / 收键盘 / BACK / 下滑），
                // 最多两轮；两轮还关不掉就交给 doScroll 的硬闸继续挡，绝不带着面板翻页。
                if (sCloseRounds < 2) {
                    sCloseRounds++;
                    forceHideIme(activity);
                    Logs.add("大肥鱼评论：面板复核还开着，再收一轮（" + sCloseRounds + "/2）");
                    closePanelStep(activity, 0);
                    return;
                }
                Logs.error("大肥鱼评论：评论区怎么都关不掉，交给翻页闸接着挡");
            }
            // 面板判「已关」也不能立刻就放锁：收起是带动画的，
            // 动画途中 commentPanelOpenAny 会短暂报 false，这时候翻页
            // 就会把「正在关」的面板带到下一条视频（用户报的问题 2）。
            if (!panelOpen && !sClosedVerified) {
                sClosedVerified = true;
                HANDLER.postDelayed(() -> {
                    Activity now = currentActivity();
                    if (now != null && !now.isFinishing() && commentPanelOpenAny(now)) {
                        Logs.add("大肥鱼评论：收盘复核发现面板还在，继续收");
                        sClosedVerified = false;
                        closePanelStep(now, 0);
                        return;
                    }
                    // 面板没了再收一次键盘：漏了这一下就是「键盘跟到下一条视频」
                    forceHideIme(now == null ? activity : now);
                    Logs.add("大肥鱼评论：收盘复核通过（面板与键盘都已收起）");
                    releaseCommentLock(gen);
                    HANDLER.postDelayed(FatFishHook::doScroll, 450L);
                }, 620L);
                return;
            }
            forceHideIme(activity);
            releaseCommentLock(gen);
            HANDLER.postDelayed(FatFishHook::doScroll, 450L);
        }, step == 0 ? 380L : 320L);
    }

    /**
     * 面板右上角那颗「×」。
     *
     * <p>比按返回可靠得多：它是面板自己的控件，点它一定走面板的关闭逻辑，
     * 键盘也会跟着收起来。41.5 这颗是 ImageView，描述可能是「关闭」也可能为空，
     * 所以先认描述，认不出来就按「面板上部、靠右、尺寸像图标」兜底。
     */
    private static View findPanelClose(View root) {
        List<View> list = collectCloseCandidates(root);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 收集所有「可能是面板 ×」的候选，按「最可能是 ×」排序。
     *
     * <p>为什么不再只挑一个：真机日志里那颗 × 被算到 (988,980)，
     * 点下去面板纹丝不动 —— 面板上半部有一堆近方形图标（分享、海报、AI 解析），
     * 单凭位置猜必然有猜错的时候。现在把候选全列出来，一个一个点、点完就回读。
     */
    private static List<View> collectCloseCandidates(View root) {
        List<View> out = new ArrayList<>();
        if (root == null) {
            return out;
        }
        List<View> all = new ArrayList<>();
        collectAllVisible(root, 0, all);
        int w = root.getWidth();
        int h = root.getHeight();
        int[] rootAt = new int[2];
        root.getLocationOnScreen(rootAt);
        int screenH = root.getResources().getDisplayMetrics().heightPixels;
        int screenW = root.getResources().getDisplayMetrics().widthPixels;
        List<View> byDesc = new ArrayList<>();
        List<View> byPos = new ArrayList<>();
        for (View v : all) {
            if (v.getWidth() <= 0 || v.getHeight() <= 0 || !onScreen(v)) {
                continue;
            }
            int[] at = new int[2];
            v.getLocationOnScreen(at);
            // 必须真的在屏幕里：抖音会预建离屏控件，日志出现过「× 系统级 988,-1213」
            if (at[1] < 0 || at[1] >= screenH || at[0] < 0 || at[0] >= screenW) {
                continue;
            }
            CharSequence cd = v.getContentDescription();
            String d = cd == null ? "" : cd.toString();
            if (d.contains("关闭") || d.equalsIgnoreCase("close")) {
                byDesc.add(v);
                continue;
            }
            if (w > 0 && h > 0) {
                int cx = at[0] + v.getWidth() / 2 - rootAt[0];
                int cy = at[1] + v.getHeight() / 2 - rootAt[1];
                // 面板「×」：右侧 20% 内、上部 30% 内、边长 26~72dp 的近方形
                if (cx > w * 0.80f && cy > 0 && cy < h * 0.30f
                        && v.getWidth() >= dp(v, 26) && v.getWidth() <= dp(v, 72)
                        && Math.abs(v.getWidth() - v.getHeight()) <= dp(v, 16)) {
                    byPos.add(v);
                }
            }
        }
        out.addAll(byDesc);
        // 越靠上、越靠右的越可能是 ×
        byPos.sort((a, b) -> {
            int[] aa = new int[2];
            int[] bb = new int[2];
            a.getLocationOnScreen(aa);
            b.getLocationOnScreen(bb);
            if (aa[1] != bb[1]) {
                return Integer.compare(aa[1], bb[1]);
            }
            return Integer.compare(bb[0], aa[0]);
        });
        out.addAll(byPos);
        return out;
    }

    /**
     * 逐个候选点 ×，点一个回读一次。
     *
     * @return true 表示面板真的被关掉了
     */
    private static boolean closeByCandidates(Activity activity) {
        View panel = panelRoot(activity);
        if (panel == null) {
            return !commentPanelOpenAny(activity);
        }
        List<View> cands = collectCloseCandidates(panel);
        if (cands.isEmpty()) {
            return false;
        }
        int tried = 0;
        for (View v : cands) {
            if (tried >= 3) {
                break;
            }
            tried++;
            int[] at = new int[2];
            v.getLocationOnScreen(at);
            float cx = at[0] + v.getWidth() / 2f;
            float cy = at[1] + v.getHeight() / 2f;
            systemTap(cx, cy);
            android.os.SystemClock.sleep(460L);
            if (!commentPanelOpenAny(activity)) {
                Logs.add("大肥鱼评论：点 × (" + (int) cx + "," + (int) cy + ") 面板已关");
                return true;
            }
            Logs.add("大肥鱼评论：× (" + (int) cx + "," + (int) cy + ") 点了没关，换下一个");
        }
        return false;
    }

    /** 收集所有在屏幕上可见、且有尺寸的控件。 */
    private static void collectAllVisible(View node, int depth, List<View> out) {
        if (node == null || depth > MAX_DEPTH || out.size() >= 400) {
            return;
        }
        if (node.getWidth() > 0 && node.getHeight() > 0 && node.getVisibility() == View.VISIBLE) {
            out.add(node);
        }
        if (node instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) node;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectAllVisible(g.getChildAt(i), depth + 1, out);
            }
        }
    }

    /**
     * 面板被压扁时把它拉回来。
     *
     * <p>2026-12-08 真机现场：面板进「回复 @某人」态又碰上键盘，抖音会把评论区
     * 压成一条 —— 屏幕上只剩标题和输入框，评论列表整片不渲染。
     * 这时代码怎么找都是 0 个「回复」（日志「找回复 候选=0」），
     * 而从面板中部往上拖一下，列表就回来了。
     *
     * <p>判据只看输入框的纵向位置：展开时它贴着屏幕底部，压扁时会跑到屏幕上半部。
     */
    /** 面板是不是被压扁了（输入框跑到屏幕上半部 = 列表被挤没了）。 */
    private static boolean isPanelSqueezed(Activity activity, View root) {
        View fresh = panelRoot(activity);
        View use = fresh == null ? root : fresh;
        android.widget.EditText input = findEditText(use);
        if (input == null) {
            return false;
        }
        int[] at = new int[2];
        input.getLocationOnScreen(at);
        int screenH = use.getResources().getDisplayMetrics().heightPixels;
        return at[1] < screenH * 0.60f;
    }

    private static void expandPanelIfCollapsed(Activity activity, View root) {
        if (root == null) {
            return;
        }
        try {
            android.widget.EditText input = findEditText(root);
            if (input == null) {
                return;
            }
            int[] at = new int[2];
            input.getLocationOnScreen(at);
            int screenH = root.getResources().getDisplayMetrics().heightPixels;
            if (at[1] > screenH * 0.60f) {
                return;     // 输入框在底部 = 面板是展开的，别乱拖
            }
            // 第 1 步：摘焦点 + 收键盘。压扁的直接原因是键盘占了下半屏，
            // 键盘一收，列表自己就铺回来（比上拖可靠得多）。
            if (input.hasFocus()) {
                input.clearFocus();
            }
            // 用 forceHideIme 而不是只对输入框 hideSoftInput：
            // 系统把键盘算在了 Activity 窗口上，只给输入框的 token 收不掉，
            // 面板就一直按「键盘还占着下半屏」来排版（输入框停在 y=928）。
            forceHideIme(activity);
            android.os.SystemClock.sleep(420L);
            if (!isPanelSqueezed(activity, root)) {
                Logs.add("大肥鱼评论：面板被压扁（输入框 y=" + at[1] + "），收键盘后已铺开");
                return;
            }
            // 第 2 步：还压扁就整块重开 —— 抖音只在「刚打开且干净」时保证列表展开。
            if (!sPanelReopened) {
                sPanelReopened = true;
                Logs.add("大肥鱼评论：收键盘没铺开，关掉面板重开一次");
                // 只有面板真的开着才按返回：面板已经关了还按，退的就是整个抖音
                // （真机现象：模块跑着跑着直接回到桌面）。
                if (commentPanelOpenAny(activity)) {
                    closePanelHard(activity);
                }
                android.os.SystemClock.sleep(700L);
                openCommentOnly();
                android.os.SystemClock.sleep(1500L);
                return;
            }
            // 第 3 步：实在不行再上拖一把，至少让列表露出几行。
            swipe(root, screenH * 0.55f, screenH * 0.22f, 280L);
            Logs.add("大肥鱼评论：面板被压扁（输入框 y=" + at[1] + "），已上拖展开");
            android.os.SystemClock.sleep(450L);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 用「往下拖」把评论面板收起来。
     *
     * <p>为什么需要这一招：评论面板是抖音自己的**独立 Window**，
     * 对 Activity 派发返回键只会送到宿主窗口，面板根本收不到 ——
     * 日志里「输入框还在，按返回收盘」连着两次、面板却纹丝不动就是这么来的。
     *
     * <p>面板本身支持手势收起（用户随手往下拖就能关），所以直接照着做：
     * 从评论列表里（输入框上方一点）按住往屏幕底部拖。拖不动最多只是列表跟着滚一下，
     * 没有破坏性。
     */
    private static void swipeDownToClose(Activity activity) {
        View root = panelRoot(activity);
        if (root == null || root.getWidth() <= 0) {
            Logs.add("大肥鱼评论：找不到面板窗口，下滑收起跳过");
            return;
        }
        int screenH = root.getResources().getDisplayMetrics().heightPixels;
        float fromY;
        android.widget.EditText input = findEditText(root);
        if (input != null && input.getHeight() > 0) {
            int[] at = new int[2];
            input.getLocationOnScreen(at);
            // 从输入框上方约 60dp 处起手：那是评论列表，属于可拖动区
            fromY = Math.max(at[1] - dp(root, 60), screenH * 0.35f);
        } else {
            fromY = screenH * 0.55f;
        }
        float toY = screenH - dp(root, 10);
        if (toY - fromY < dp(root, 120)) {
            Logs.add("大肥鱼评论：面板可拖距离太短，下滑收起跳过");
            return;
        }
        swipe(root, fromY, toY, 240L);
        Logs.add("大肥鱼评论：面板不吃返回，改为下滑收起（" + (int) fromY + " → " + (int) toY + "）");
        // 拖一下经常只是把面板拖成「半收」，并没有关掉 ——
        // 那正是「评论区被折叠」的来源：下一轮打开面板直接是压扁态，
        // 列表整片不渲染，一个「回复」都找不到。所以拖完必须确认，
        // 还开着就补一次系统级返回，把它彻底关掉。
        android.os.SystemClock.sleep(320L);
        View after = panelRoot(activity);
        if (after != null && findEditText(after) != null) {
            systemCmd("input keyevent 4");
            Logs.add("大肥鱼评论：下滑只把面板拖成半收，已补一次系统返回");
        }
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
        if (node == null || depth > MAX_DEPTH || !node.isShown() || out.size() >= 12) {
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
    /**
     * 评论面板的输入框是否真的在屏幕上（**最硬的打开判据**）。
     *
     * <p>★ 2026-12-13：靠文案判「面板开没开」最大的问题是时序 ——
     * 刚点开那一瞬间列表还是空的，一条文字都没有，判成「没开」，
     * 于是代码再点一次入口；第二下正好落在第一条评论的「回复」上，
     * 抖音就进了回复态（输入框变「回复 @置顶作者」、列表压扁）。
     * 用户看到的「每条都在回复第一条评论」就是这么来的。
     *
     * <p>但输入框（CommentMentionEditText / hint 带评论字样）只要面板开了就在树上，
     * 且一定有可见矩形。这里只认「有尺寸 + 在屏幕上 + 类是评论输入框或 hint 像评论」，
     * 不看列表文字，所以面板刚弹出的第一帧也能认出来，绝不重复点入口。
     */
    private static boolean panelInputAlive(final Activity activity) {
        try {
            for (View root : allRoots(activity)) {
                if (root == null) {
                    continue;
                }
                List<View> ets = new ArrayList<>();
                collectEditTextsLoose(root, 0, ets);
                for (View v : ets) {
                    if (!(v instanceof android.widget.EditText)) {
                        continue;
                    }
                    if (v.getWidth() <= 0 || v.getHeight() <= 0) {
                        continue;
                    }
                    android.graphics.Rect r = new android.graphics.Rect();
                    if (!v.getGlobalVisibleRect(r) || r.height() < dp(v, 18)) {
                        continue;
                    }
                    boolean byClass = v.getClass().getSimpleName().contains("Comment");
                    CharSequence h = ((android.widget.EditText) v).getHint();
                    String s = h == null ? "" : h.toString();
                    if (byClass || s.contains("评论") || s.contains("说点") || s.contains("说点儿")
                            || s.contains("发条") || s.contains("善语") || s.contains("感受")
                            || s.startsWith("回复")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 收集 EditText 的宽松版：不看 isShown（面板动画中父容器常报 false）。 */
    private static void collectEditTextsLoose(View node, int depth, List<View> out) {
        if (node == null || depth > MAX_DEPTH * 2 || out.size() >= 12) {
            return;
        }
        if (node instanceof android.widget.EditText) {
            out.add(node);
            return;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectEditTextsLoose(group.getChildAt(i), depth + 1, out);
            }
        }
    }

    /**
     * 面板「正在弹出」的宽松判据：只要评论输入框已经挂到可见窗口上就算。
     *
     * <p>★ 2026-12-13 手动复现（截图取证）：点一次评论图标 → 输入框是
     * 「期待你的评论」；在 600ms 后再点一次同一位置 → 输入框变成
     * 「回复 @某某」、键盘弹起、列表压扁。所以「每条都在回复第一条评论」
     * 不是挑选算法的问题，是**入口被点了两次**。
     *
     * <p>第一次点开后要 300~700ms 面板才铺开，这段时间输入框高度可能还是 0，
     * {@link #panelInputAlive} 会判不出来，于是流程继续执行下一步、又点一次。
     * 这里不看尺寸，只看「输入框已经挂在可见窗口上」，弹出动画第一帧就能认出来。
     *
     * <p>不用它判「已关闭」：关掉的面板输入框会 detach 或窗口不可见，
     * 这两个条件刚好能排除残留引用。
     */
    private static boolean panelAppearing(final Activity activity) {
        try {
            for (View root : allRoots(activity)) {
                if (root == null) {
                    continue;
                }
                List<View> ets = new ArrayList<>();
                collectEditTextsLoose(root, 0, ets);
                for (View v : ets) {
                    if (!(v instanceof android.widget.EditText) || !v.isAttachedToWindow()
                            || v.getWindowVisibility() != View.VISIBLE) {
                        continue;
                    }
                    if (v.getClass().getSimpleName().contains("Comment")) {
                        return true;
                    }
                    CharSequence h = ((android.widget.EditText) v).getHint();
                    String hs = h == null ? "" : h.toString();
                    if (hs.contains("评论") || hs.contains("说点") || hs.contains("发条")
                            || hs.contains("善语") || hs.contains("感受") || hs.startsWith("回复")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 评论面板此刻是否**真的还开着**（发送链路的硬校验）。
     *
     * <p>为什么必须有：{@link #panelRoot} 找不到面板时会退成 activity 的 decor，
     * 于是「发第 N 招」这类延迟任务会把视频页的树当面板树用，
     * 在视频页上找到一个「发送给朋友」（分享键）就点下去。
     *
     * <p>判据刻意做得「宽」：只有**确定已经收了**才返回 false，
     * 免得因为自绘控件识别不到而把正常的发送拦掉（这条链路不能再丢功能）。
     */
    private static boolean commentPanelAlive(Activity activity, View panelRoot) {
        try {
            View decor = decorOf(activity);
            // 拿到的是独立生命周期的面板窗口 —— 只要它还挂着就是开着
            if (panelRoot != null && decor != null && panelRoot != decor) {
                return panelRoot.isAttachedToWindow() && onScreen(panelRoot);
            }
            // ★ 输入框就是面板本身：视频页上不会出现可编辑的评论框。
            // 这一条是必须的 —— 真机 16:08 实测：面板明明开着、字已经写进
            // CommentMentionEditText（焦点=true），但 visibleOnScreen 对面板里的
            // 控件返回 false，于是这里判「面板已关」，把一次正常的发送拦掉了。
            View box = panelRoot == null ? null : findEditText(panelRoot);
            if (box != null && box.getWidth() > 0 && box.getHeight() > 0) {
                return true;
            }
            if (hasCommentMark(panelRoot)) {
                return true;
            }
            return commentPanelOpenAny(activity);
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean commentPanelOpenAny(Activity activity) {
        View main = decorOf(activity);
        try {
            // 评论面板是**独立窗口**（日志里一直写「窗口 2 个」）。
            // 所以先只看非主窗口：那里出现「评论 375 / 回复 / 发送」基本就一定是面板。
            // 主窗口（视频页）只走严格结构判定，否则视频文案里一个「回复」两字
            // 就能让代码以为评论区开着 —— 翻页会被死循环挡住，日志一秒刷几百行。
            for (View root : allRoots(activity)) {
                if (root == null || root == main) {
                    continue;
                }
                // 抖音的评论面板是**独立的 Window**，收起后它并不立刻从
                // WindowManagerGlobal.mViews 里消失，里面的文字还在树上。
                // 只看 View 树就会把「已经关掉的面板」当成还开着 ——
                // 结果翻页被硬闸挡住，画面停在同一条视频上，日志里
                // 「看完 39 秒，翻页」「评论区还开着」交替刷，视频永远不动。
                // 所以先按窗口本身筛：必须可见、且在屏幕范围内。
                if (root.getWindowVisibility() != View.VISIBLE || !onScreen(root)) {
                    continue;
                }
                if (commentPanelOpen(root) || commentPanelOpenByStructure(root)
                        || hasCommentHintInput(root) || hasCommentPromptText(root, 0)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        // 主窗口里的兜底：只认「类名带 Comment/Mention 的可见输入框」。
        //
        // 2026-12-07 实测补的这一条：有些视频（横屏、图文、纪录片长视频）的评论面板
        // 根本不是独立窗口，就在主窗口里。这时候上面那条「非主窗口」的循环一个都看不到，
        // 而 commentPanelOpenByStructure 又要求屏幕上同时有「发送」——
        // 可「发送」只在**输入框获得焦点**时才出现，面板刚打开是「期待你的评论」，
        // 没有发送。于是面板明明开着（截图评论 45、输入框就在底部），
        // 代码判「没打开」→ 再点一次入口 → 把面板关掉 → 报「评论区没打开，这条不评了」，
        // 面板却留在屏幕上。用户看到的就是「一直卡在评论区、视频还在自己翻」。
        // 这里只认类名，不认任何文案 —— 视频页不会出现 CommentMentionEditText，不会误判。
        if (commentPanelOpenByStructure(main)) {
            return true;
        }
        // ★ 2026-12-13 撤回：把「宽松输入框」并进这里会在视频页误判成面板开着
        // （信息流里也有挂着的 EditText），流程于是不停按返回 ——
        // 用户看到的就是「一打开抖音就自己返回」。这里只保留原来的三条。
        return mainHasCommentInput(main) || hasCommentHintInput(main)
                || hasCommentPromptText(main, 0);
    }

    /**
     * 按「输入栏提示文字」判面板是否开着。
     *
     * <p>2026-12-08 真机截图抓到的反例：面板明明开着（「评论 35 / AI 解析」+ 底部
     * 「发条评论，说说你的感受」），前面四条判定全落空 ——
     * 因为那条输入栏是个 TextView 壳、没有「发送」、类名也不是 CommentMentionEditText。
     * 代码判「没打开」，于是再点一次入口，把开着的面板点关了。
     * 用户看到的就是「评论区明明开着，它却说没打开，然后自己乱点」。
     */
    private static boolean hasCommentPromptText(View node, int depth) {
        if (node == null || depth > 60 || !node.isShown()) {
            return false;
        }
        if (node instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) node).getText();
            if (t != null) {
                String s = t.toString();
                if (s.contains("发条评论") || s.contains("说点什么") || s.contains("说点儿")
                        || s.contains("善语结善缘") || s.contains("和大家一起讨论")
                        || s.contains("期待你的评论") || s.contains("留下你的精彩评论")) {
                    return true;
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasCommentPromptText(group.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 按「输入框的 hint」判面板是否开着 —— 只认文案特征，不认类名、不认发送键。
     *
     * <p>2026-12-08 真机踩到的第三种面板：探店 / 团购视频点「评论」，打开的是
     * **门店评价面板**（截图：「附近 · 添一面屋」「评论 20 | 门店评价 9 | AI 解析」），
     * 底部输入框是「发条评论，说说你的感受」，类名不是 CommentMentionEditText，
     * 没弹键盘时也没有「发送」按钮。上面两条判定全部落空 →
     * 日志写「评论区没打开，这条不评了」，可面板其实正开在屏幕上。
     *
     * <p>视频页不会有带这些 hint 的输入框，所以不会误判。
     */
    private static boolean hasCommentHintInput(View root) {
        if (root == null) {
            return false;
        }
        try {
            List<View> ets = new ArrayList<>();
            collectEditTexts(root, 0, ets);
            for (View v : ets) {
                if (!(v instanceof android.widget.EditText)) {
                    continue;
                }
                CharSequence hint = ((android.widget.EditText) v).getHint();
                if (hint == null) {
                    continue;
                }
                String s = hint.toString();
                if (s.contains("评论") || s.contains("说点") || s.contains("感受")
                        || s.contains("发条") || s.contains("善语")
                        || s.startsWith("回复")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 主窗口里有没有可见的评论输入框（CommentMentionEditText）。只认类名，不认文案。 */
    private static boolean mainHasCommentInput(View main) {
        if (main == null) {
            return false;
        }
        try {
            List<View> all = new ArrayList<>();
            collectEditTexts(main, 0, all);
            for (View v : all) {
                if (!(v instanceof android.widget.EditText)) {
                    continue;
                }
                if (!v.isShown() || !visibleOnScreen(v)) {
                    continue;
                }
                String cls = v.getClass().getName();
                if (cls.contains("Comment") || cls.contains("Mention")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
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
        // AutoNav.back() 走的是「自动返回总闸」，而总闸 2026-12-06 就关成 false 了 ——
        // 于是这里每一次都是空动作，评论面板从来没被真正关掉过。
        //
        // 后果是一整条错链：
        //   面板没关 → 下一条视频打开时，点击落在**还开着的评论列表**上
        //   → 抖音把这一下当成「点某条评论的回复」→ 输入框变成「回复 @某人」
        //   → 这条评论就变成了回复（用户看到的「怎么老是回复第一条评论」）
        //   → 面板继续没关，循环。
        //
        // 评论面板是独立 Window，按返回只会收起面板、不动页面栈，
        // 所以走 closeOverlay 这条专用通道（不走总闸，350ms 限流）。
        if (!AutoNav.closeOverlay(activity)) {
            AutoNav.back(activity);
        }
    }

    /**
     * 关评论面板：**系统级返回**（root 守护进程发 {@code input keyevent 4}）。
     *
     * <p>★ 2026-12-13：评论面板是抖音自己的独立 Window，进程内 dispatchKeyEvent
     * 送不到它 —— 这里是「开下一条视频前面板还开着」的直接原因：
     * 开面板前发现面板还在，调 {@link #back} 却没关掉，接着点评论入口，
     * 一下落在还开着的评论列表上，抖音当成「点这条评论的回复」，
     * 输入框变成「回复 @某人」，于是每条都成了回复别人固定那条。
     * 面板相关的关闭一律走这里。
     */
    private static void closePanelHard(final Activity activity) {
        if (!systemKey(4)) {
            back(activity);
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
            // ★ 位置只做轻微加权，不能再按「上半屏=搜索框」重罚。
            // 41.5 的评论面板在回复态 + 键盘弹起时会被压到屏幕上半部
            // （真机日志：CommentMentionEditText 在 y=928，屏高 2400），
            // 原来这一句 score -= 6 直接把它打成 1 分、判成 null，
            // 于是 findInputBar 退回 findBottomBar，点到面板底部留白
            // —— 日志里的「点输入栏 237,2366 没弹键盘」就是这么来的。
            if (at[1] > screenH * 0.40f) {
                score += 2;     // 在底部区域，略加分
            }
            String hint = String.valueOf(((android.widget.EditText) v).getHint());
            if (hint.contains("评论") || hint.contains("说点") || hint.contains("发条")
                    || hint.contains("善语") || hint.contains("感受")) {
                score += 6;     // 「有爱评论，说点儿好听的」—— 最强特征
            } else if (hint.startsWith("回复") || hint.contains("回复 @")) {
                score += 4;     // 「回复 @某人」也是评论框，只是处于回复态
            }
            if (hint.contains("搜索") || hint.contains("search")) {
                score -= 8;     // 真正的搜索框才该罚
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
        // ★ 2026-12-07 关键修复：派发根必须是**目标自己所在的窗口**。
        //
        // 抖音的评论面板是独立 Window（日志里一直「窗口 2 个」）。以前这里统一拿
        // panelRoot/decor 派发，一旦 panelRoot 回退成主窗口，坐标就被投到主窗口的
        // 视频画面上 —— 表现就是「评论入口点得开、发送键怎么点都不动」，
        // 日志里坐标明明对着发送键（966,1294），抖音那边一点反应都没有。
        // 现在改用 target.getRootView()：控件在哪个窗口，事件就从哪个窗口进。
        View root = hit.getRootView();
        if (root == null) {
            root = decor;
        }
        int[] pos = new int[2];
        hit.getLocationOnScreen(pos);
        float x = pos[0] + hit.getWidth() / 2f;
        float y = pos[1] + hit.getHeight() / 2f;
        // root 可能不贴屏幕左上角，坐标要减掉它的偏移
        int[] rootAt = new int[2];
        root.getLocationOnScreen(rootAt);
        x -= rootAt[0];
        y -= rootAt[1];

        Logs.add("调试：点击坐标 = (" + (int) x + "," + (int) y + ") 目标 "
                + hit.getClass().getSimpleName()
                + " 屏幕(" + pos[0] + "," + pos[1] + ") "
                + hit.getWidth() + "x" + hit.getHeight()
                + (root == decor ? "" : " 窗口根=" + root.getClass().getSimpleName()));

        return sendTap(root, x, y);
    }

    /**
     * 把触摸直接派给「可点的那个祖先」自己。
     *
     * <p>2026-12-07 的关键发现：抖音的评论面板是独立窗口，往它的 DecorView 派发
     * {@code dispatchTouchEvent} **一点反应都没有**（发送键日志坐标明明对得上，
     * 点完回读文字还在）。原因是我们绕过了 ViewRootImpl 的输入管道，
     * 窗口层根本不会把事件当成一次真实触摸。
     *
     * <p>但 {@code ViewGroup.dispatchTouchEvent} 是纯 Java 的分发逻辑：
     * 命中测试 → 子 View → 父容器 onTouchEvent → onClick。从「可点祖先」这一层
     * 直接派发，等于跳过窗口层、只手动画一次点击，实测能真正触发 onClick。
     * 坐标要用该祖先的**本地坐标系**（屏幕坐标 − 祖先屏幕位置 + 它的滚动偏移）。
     */
    private static boolean touchHost(View host, View target) {
        if (host == null || target == null) {
            return false;
        }
        View hit = measurable(target);
        if (hit == null || host.getWidth() <= 0 || host.getHeight() <= 0) {
            return false;
        }
        int[] tp = new int[2];
        hit.getLocationOnScreen(tp);
        int[] hp = new int[2];
        host.getLocationOnScreen(hp);
        float x = tp[0] + hit.getWidth() / 2f - hp[0] + host.getScrollX();
        float y = tp[1] + hit.getHeight() / 2f - hp[1] + host.getScrollY();
        Logs.add("调试：向可点祖先派发 host=" + host.getClass().getSimpleName()
                + " 本地(" + (int) x + "," + (int) y + ")");
        long now = android.os.SystemClock.uptimeMillis();
        try {
            android.view.MotionEvent down = android.view.MotionEvent.obtain(
                    now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
            down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            boolean a = host.dispatchTouchEvent(down);
            // 只发 DOWN+UP 时，抖音那些自绘控件（发送键就是）收不到完整手势：
            // 它们靠 MOVE 才确认「这是一次按压」，实测要 100ms 以上加一次微移。
            android.os.SystemClock.sleep(120L);
            android.view.MotionEvent move = android.view.MotionEvent.obtain(
                    now, now + 120, android.view.MotionEvent.ACTION_MOVE, x + 2, y + 2, 0);
            move.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            host.dispatchTouchEvent(move);
            android.os.SystemClock.sleep(40L);
            android.view.MotionEvent up = android.view.MotionEvent.obtain(
                    now, now + 170, android.view.MotionEvent.ACTION_UP, x + 2, y + 2, 0);
            up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            boolean b = host.dispatchTouchEvent(up);
            down.recycle();
            move.recycle();
            up.recycle();
            return a || b;
        } catch (Throwable t) {
            return false;
        }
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
            // ① 1.42 验证过的那条：ViewRootImpl.dispatchPointerEvent。
            //
            // 走的是窗口的输入分发改道 —— 抖音那些用 GestureDetector / 触摸监听
            // 实现的按钮（评论、点赞），只有成对的 DOWN/UP 经过这里才认。
            // 注意别跟 dispatchInputEvent(InputEvent) 混了：那个是往输入管道里塞，
            // 没有对应的 InputEventReceiver，事件会掉进空管道（昨天试过，点了不动）。
            Object vri = viewRootOf(root);
            if (vri != null) {
                try {
                    java.lang.reflect.Method m = vri.getClass()
                            .getMethod("dispatchPointerEvent", android.view.MotionEvent.class);
                    m.setAccessible(true);
                    m.invoke(vri, down);
                    m.invoke(vri, up);
                    return true;
                } catch (Throwable t) {
                    Logs.add("调试：dispatchPointerEvent 不可用 "
                            + t.getClass().getSimpleName() + " " + t.getMessage());
                }
            } else {
                Logs.add("调试：拿不到 ViewRootImpl，改 DecorView 派发");
            }
            // ② 兜底：直接往 DecorView 派发（纯进程内，不经系统输入通道）
            root.dispatchTouchEvent(down);
            android.os.SystemClock.sleep(50L);
            root.dispatchTouchEvent(up);
            return true;
        } catch (Throwable t) {
            Logs.add("调试：派发触摸失败 " + t.getClass().getSimpleName());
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

    /**
     * 点这个控件时，事件应该派发给谁。
     *
     * <p>顺序：自己 clickable → 内部最外层的 clickable 后代 → 往上最多 3 层。
     * 抖音右侧操作栏的结构是「clickable 的 LinearLayout 包一个 clickable=false 的图标」，
     * 所以「自己」这一条最关键 —— 早先跳过它，直接摸到图片，点了等于没点。
     */
    private static View clickTarget(View node) {
        if (node == null) {
            return null;
        }
        if (node.isClickable() && node.isEnabled()) {
            return node;
        }
        View inside = clickableInside(node, 0);
        if (inside != null) {
            return inside;
        }
        View cur = node;
        for (int i = 0; i < 3 && cur != null; i++) {
            if (cur.isClickable() && cur.isEnabled()) {
                return cur;
            }
            Object p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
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
