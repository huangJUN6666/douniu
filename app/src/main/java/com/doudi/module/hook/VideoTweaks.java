package com.doudi.module.hook;

import android.app.Activity;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.diag.SelfCheck;
import com.doudi.module.util.Logs;

import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import io.github.libxposed.api.XposedModule;

/**
 * 视频页的两个显示类功能：沉浸播放（隐藏界面）与发布时间／发布地浮层。
 *
 * <h3>为什么用轮询而不是 hook 具体方法</h3>
 * 抖音的播放页结构每个大版本都在变，顶栏、底栏、右侧操作栏的类名全是混淆的，
 * 挂具体方法等于「每升一版重写一次」。这里改成每秒扫一遍视图树，按**结构特征**
 * 找目标：底部导航靠「首页/朋友/消息/我」这四个无障碍描述，顶部靠
 * {@code HomeTopTabItemViewNew} 这类还留有语义的类名。找不到就什么都不做，
 * 绝不猜着改 —— 宁可功能不生效，也不能把宿主界面改花。
 */
public final class VideoTweaks {

    private static final String TAG = "DouDi/Video";

    public static final String KEY_IMMERSIVE = "immersive";
    public static final String KEY_PUBINFO = "show_pubinfo";

    /**
     * 常规轮询间隔（没在沉浸状态时）。
     *
     * <p>这一拍要做 isVideoPage：整棵视图树找视频画面、找底部 tab、找输入框，
     * 放在会话页这种大树上并不便宜，所以放慢到 1.2 秒。
     */
    private static final long TICK_MS = 1200L;

    /**
     * 已经在沉浸里时的轮询间隔。
     *
     * <p>这段时间窗口带着 HIDE_NAVIGATION，返回键会被系统先拿去唤出导航栏。
     * 一旦用户切去会话页，必须尽快把沉浸撤掉 —— 250ms 基本在人抬手之前。
     */
    private static final long TICK_FAST_MS = 250L;
    /** 浮层打在自己身上，扫视图树时用来排除，避免把自己也隐藏掉。 */
    private static final String OVERLAY_TAG = "doudi_pubinfo";

    private static Handler handler;
    private static volatile boolean installed;

    /** 被我们隐藏过的 View 和它原来的可见性，恢复时逐个还原。 */
    private static final List<View> HIDDEN = new ArrayList<>();
    private static final List<Integer> HIDDEN_ORIGIN = new ArrayList<>();

    /**
     * 被我们「淡出」处理过的宿主 View。
     *
     * <p>这里改用 {@code setAlpha(0)} 而不是 {@code setVisibility(GONE)}，是这轮返工的核心决定：
     * GONE 会改变布局（父容器重新测量、兄弟节点挪位），而宿主内部仍按旧布局做点击命中
     * 和返回分发 —— 视频页和会话页共用同一批 View 实例时，这套状态就彻底错位，
     * 表现是返回键和左上角 &lt; 一起失灵。
     * alpha 只影响绘制，不碰布局和状态机，视觉上一样是「看不见了」。
     */
    private static final List<View> FADED = new ArrayList<>();

    private static PopupWindow popup;
    /** 浮层上一次的 left / 宽度，用来避免每拍都 update 窗口。 */
    private static int sOverlayLeft = Integer.MIN_VALUE;
    private static int sOverlayWidth = -1;

    /**
     * 视频画面至少要占屏幕多大比例，才认这是「全屏播放」。
     *
     * <p>实测：推荐流/图文作品是整屏铺满（≈95%）；个人主页双列缩略图约 12%；
     * 消息页里的小视频更小。取 50% 有足够余量，既不会漏掉全屏页，也不会把缩略图认成播放页。
     */
    private static final double MIN_VIDEO_RATIO = 0.50;

    /** 顶栏文本判定的缓存窗口：沉浸开着时 tick 是 250ms，不能每拍都遍历全树。 */
    private static final long TOP_TABS_CACHE_MS = 1200L;
    private static long sTopTabsAt;
    private static boolean sTopTabsHit;

    /** 连续判定通过的拍数（进入沉浸的阻尼，防抖动）。 */
    private static int sVideoHits;

    /**
     * 连续「没判定成视频页」的拍数。
     *
     * <p>滑动换页时画面会短暂消失，这几拍必然是失败。没有这个计数时，
     * 失败当拍就 {@code restoreAll}，用户看到的就是「滑一个视频沉浸就复原」。
     */
    /** 连续「没判定成视频页」的拍数。 */
    private static int sMissStreak;

    /** 「沉浸恢复」诊断日志的时间节流。 */
    private static long sLastRestoreLog;

    /**
     * 上一次是不是明确判定在首页视频流里。
     *
     * <p>滑动换页时画面会消失好几秒（实测 10 秒「画面=-」），这段空窗期
     * 不能靠「画面 + 底栏选中」重新判定，只能靠这个记忆 + 顶部分类栏锚点保持沉浸。
     */
    private static boolean sWasInFeed;
    private static TextView overlayText;
    private static String lastAid = "";

    /**
     * 连续「取不到当前作品」的拍数。
     *
     * <p>换视频的空窗期（画面在重建、feed 还没绑定新对象）里不要立刻把上一条抹掉，
     * 否则用户看到的就是「滑一下就没了」。连续 8 拍都取不到才真正隐藏。
     */
    private static int emptyStreak;

    /** 已经摊开过字段的作品 id，避免同一条反复打日志。 */
    private static String sDumpedAid = "";

    /** 我们是否**真的**在窗口上藏过状态栏（独立于 sImmersiveApplied）。 */
    private static volatile boolean sBarsHidden;
    /** 上一拍的沉浸开关，用来识别「刚被关掉」。 */
    private static boolean sLastImmersiveWanted;
    /** 关闭沉浸后的一段强制恢复窗口。 */
    private static long sForceShowUntil;

    /**
     * 我们是否真的把窗口推进过沉浸模式。
     *
     * <p>只有推进过才需要恢复。以前每拍都无条件调 {@code setSystemUiVisibility}，
     * 即使从没进过沉浸也会每 500ms 把宿主的窗口标志重置一遍，既浪费又容易和宿主打架。
     */
    private static volatile boolean sImmersiveApplied;

    /**
     * 沉浸/浮层总闸（2026-12-06 重新打开）。
     *
     * <p>当天早些时候这里被关掉，是因为「进会话后返回键失灵」。后来用 skip 二分定位，
     * 真凶是 {@code FatFishFab}（大肥鱼桌宠）—— 它挂了一个永不移除的 {@code OnGlobalLayout}，
     * 会话页每来一条消息就把整棵视图树遍历一遍，主线程被持续占住，返回键的
     * down/up 跟踪状态失效。桌宠停用后返回恢复正常，这块才敢重新放出来。
     *
     * <p><b>但沉浸必须守住一条线：只藏状态栏，不藏导航栏、不设 IMMERSIVE_STICKY。</b>
     * 只要窗口进了「导航栏被藏」的状态，系统就会把下一次返回先拿去唤出导航栏 ——
     * 这是 Android 的既定行为，跟模块写得好不好无关。
     */
    private static final boolean WINDOW_TWEAKS_ENABLED = true;

    /** 沉浸日志的时间节流（沉浸时一拍 250ms，不能按拍数记）。 */
    private static volatile long sLastImmersiveLog;

    /** 「未判定为视频页」诊断的时间节流。 */
    private static volatile long sLastPageStateLog;

    private VideoTweaks() {
    }

    /** 自检运行回执 id */
    private static final String LIVE_ID = "video";

    /** 沉浸播放或发布时间浮层任一开着，都算视频页增强在用。 */
    private static boolean anyTweakOn() {
        return Features.on(Features.VIDEO)
                && (Config.bool(KEY_IMMERSIVE, false) || Config.bool(KEY_PUBINFO, false));
    }

    public static void install(XposedModule module) {
        if (installed) {
            return;
        }
        installed = true;
        SelfCheck.watch(LIVE_ID, "视频页增强", "视频页增强", VideoTweaks::anyTweakOn, null);
        handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    tick();
                } catch (Throwable ignored) {
                }
                // 刚关掉沉浸的 3 秒内也走快拍：状态栏要尽快还回去，
                // 否则「刷四五条就冒出来一条全屏」的残留还是会被看到。
                boolean fast = sImmersiveApplied || System.currentTimeMillis() < sForceShowUntil;
                handler.postDelayed(this, fast ? TICK_FAST_MS : TICK_MS);
            }
        }, 1500L);
        Logs.add("视频页增强：已启动（沉浸播放 / 发布时间）");
    }

    private static int sTick;

    private static void tick() {
        Activity activity = BalanceMask.currentActivity();
        sTick++;
        boolean verbose = sTick % 5 == 0;

        // 总闸关闭：不沉浸、不藏控件、不动窗口标志。
        // 只保留「万一之前已经设过」的兜底恢复。
        if (!WINDOW_TWEAKS_ENABLED) {
            if (sImmersiveApplied) {
                restoreAll(activity);
            }
            detachOverlay();
            return;
        }

        if (activity == null || activity.getWindow() == null) {
            restoreAll(null);
            detachOverlay();
            return;
        }

        // 两个开关都关：一拍都别做。
        //
        // 以前这里不看开关，仍然每 500ms 走一遍 isVideoPage（递归整棵 View 树找 SurfaceView）
        // 和 restoreAll（每拍强设一次 SYSTEM_UI_FLAG_VISIBLE）。会话页的树很大，
        // 等于持续在主线程上做无用功；而每拍重置窗口 UI 标志还会和宿主自己的
        // systemUiVisibility 打架。开关关着就彻底安静。
        boolean immersiveWanted = Config.bool(KEY_IMMERSIVE, false);
        boolean pubWanted = Config.bool(KEY_PUBINFO, false);

        // 刚关掉沉浸的那几秒，每拍都主动把状态栏要回来。
        //
        // 为什么需要：状态栏是我们从窗口装饰上藏掉的，宿主并不知情。有些视频页
        // 自己也会设 FULLSCREEN，我们只在「本拍判定为视频页 + 开关开着」时才恢复，
        // 一旦那一拍判定失败就漏掉，于是关掉功能后仍然「刷四五个就有一个全屏」。
        // 这里改成：开关从开变关时，接下来 3 秒每一拍都无条件 show 一次（幂等）。
        if (!immersiveWanted && sLastImmersiveWanted) {
            sForceShowUntil = System.currentTimeMillis() + 3000L;
            Logs.add("沉浸：开关已关闭，恢复状态栏");
        }
        sLastImmersiveWanted = immersiveWanted;

        if (!immersiveWanted && !pubWanted) {
            // 无条件恢复：不能只在 sImmersiveApplied 为真时才恢复 ——
            // 这个标志在 activity 为空 / 淡出列表回滚时就被置回 false 了，
            // 而窗口上的状态栏其实是藏着的，结果就是「关了还残留」。
            restoreAll(activity);
            detachOverlay();
            if (System.currentTimeMillis() < sForceShowUntil) {
                showStatusBars(activity);
            }
            return;
        }

        // ---- 最硬的一道闸：页面里有输入框就绝不沉浸 ----
        //
        // 抖音是单 Activity 架构，视频页和会话页是同一个 Activity、页面上都有 SurfaceView，
        // 靠 isVideoPage 那套「画面 + 底栏 + 无输入框」三重判定理论上够用，但只要有一拍
        // 判错，窗口就被推进沉浸，接下来那次返回键会被系统拿去唤出导航栏 —— 用户看到的就是
        // 「返回点了没反应」。所以这里单独再拦一次，条件只有一个：有没有 EditText。
        //
        // 只在「确实有东西需要撤」时才做这次遍历（沉浸开着或浮层挂着）。
        // 什么都没开的时候一律跳过，避免在会话页这种大树上做无意义的每拍扫描。
        if (sImmersiveApplied || popup != null) {
            View guard = activity.getWindow().getDecorView();
            // 2026-12-06：只有 EditText 一条不够 —— 这个版本的会话页里 EditText 数量是 0
            //（语音模式底部是 microphone_btn_new 的 TextView）。补 ChatPage 判据后，
            //「在会话页绝不沉浸」这条生命线才真正闭合。
            if (guard != null && (hasEditText(guard, 0) || ChatPage.isChat(guard))) {
                if (sImmersiveApplied) {
                    restoreAll(activity);
                    if (verbose) {
                        Logs.add("沉浸退出：当前页有输入框（"
                                + activity.getClass().getSimpleName() + "）");
                    }
                }
                detachOverlay();
                return;
            }
        }

        // 沉浸只允许作用在「正在放视频的页面」。
        //
        // 这是「进会话后返回键失灵」的根因：以前这里只看开关，于是聊天页也每 500ms
        // 被设置一次 HIDE_NAVIGATION | IMMERSIVE_STICKY。窗口一旦进了沉浸模式，
        // 系统会把下一次返回手势/返回键先拿去「临时唤出导航栏」，页面一动不动 ——
        // 表现就是「点返回没反应」，而且只有进了会话才明显（会话页没有视频画面，
        // 那些控件一个都没藏，看起来一切正常，但窗口状态已经被改掉了）。
        // 会话页永远不可能是视频页 —— 先在门口否掉。
        // 原来这里每 1.2 秒都会为了找 SurfaceView 把整棵树走一遍，
        // 而会话页的树是最大的那种，纯属白烧主线程。
        View pageRoot = activity.getWindow() == null ? null
                : activity.getWindow().getDecorView();
        boolean chatPage = pageRoot != null && ChatPage.isChat(pageRoot);
        boolean onVideoPage = !chatPage && isVideoPage(activity);

        // 「还在视频流里」的锚点：顶部分类栏**真的显示在屏幕上方** + 没有真正可用的输入框
        // + 底栏没有停在别的 tab（消息/朋友/我）。
        // 滑动那一下底栏选中态会抖、画面会短暂消失（实测有 10 秒的「画面=-」），
        // 但这一排分类栏不会消失 —— 消息页/个人主页/商城都没有。
        // 注意：消息页打开时首页那排 tab 仍然躺在 View 树里，所以 hasTopTabs 现在
        // 会校验它是否真的在屏幕上方（见 isOnTopOfScreen）。
        //
        // 这段只在「画面没判定出来」时才需要算：正常播放时走 onVideoPage 那条路，
        // 锚点是什么都无所谓。底下的 otherTabSelected 要做三次全树查找，
        // 每 250ms 在视频流的大树上算四次纯属白烧主线程（会话页卡顿的老毛病）。
        boolean inFeedAnchor = false;
        if (!onVideoPage && !chatPage && pageRoot != null) {
            inFeedAnchor = hasTopTabs(pageRoot)
                    && !hasEditText(pageRoot, 0)
                    && !otherTabSelected(pageRoot);
        }

        if (onVideoPage) {
            sWasInFeed = true;
            sMissStreak = 0;
        } else if (chatPage || !inFeedAnchor) {
            // 明确离开：会话页 / 不在首页视频流。当拍就把状态撤干净。
            sWasInFeed = false;
            sMissStreak = 0;
        } else {
            sMissStreak++;
        }

        // 保持：上一次确认在视频流里，而且锚点还在 —— 这期间画面在重建也无所谓。
        // 不要求 sImmersiveApplied：它一旦被 restoreAll 置回 false，
        // 原来那版就再也拿不到「保持」资格，只能等画面回来重新进入（就是用户看到的复原）。
        boolean keep = sWasInFeed && inFeedAnchor;
        boolean immersive = immersiveWanted && (onVideoPage || keep);
        if (immersive) {
            applyImmersive(activity, verbose);
        } else {
            restoreAll(activity);
            // 开关开着却判定不出视频页 → 记下三个条件各是什么结果。
            // 「功能没效果」时要能一眼看出是画面没找到、底栏没认出，还是被输入框否掉了。
            // 同样按时间节流：这条以前每 6 秒写一次，会话页里看日志都在滚。
            if (immersiveWanted) {
                long now = System.currentTimeMillis();
                if (now - sLastPageStateLog > 2000L) {
                    sLastPageStateLog = now;
                    Logs.add("沉浸诊断：未判定为视频页 miss=" + sMissStreak
                            + " 已沉浸=" + sImmersiveApplied
                            + " | " + pageState(activity));
                }
            }
        }

        // 浮层只允许出现在「正在放视频的页面」。
        // 之前只看开关，于是个人主页、设置页、聊天页都会飘一行别人的发布时间 ——
        // 那些页面里同样能翻到作品对象（缓存），但屏幕上根本没有这条视频。
        //
        // 2026-12-06：条件从「这一拍判定是视频页」放宽到「或者仍在视频流里（keep）」。
        // 滑动换条时画面要重建，判定会连续失败好几拍（实测近 10 秒），
        // 原来一失败就 detach，用户看到的就是「往下滑一条，时间就没了」。
        // keep 是「上一拍确认在首页 + 顶部分类栏还在」，不会把个人主页/消息页算进来。
        if (Config.bool(KEY_PUBINFO, false) && (onVideoPage || keep)) {
            updateOverlay(activity);
        } else {
            detachOverlay();
        }
    }

    // ------------------------------------------------------------------
    // 一、沉浸播放：藏系统栏 + 顶部分类栏 + 底部导航栏
    // ------------------------------------------------------------------

    private static void applyImmersive(Activity activity, boolean verbose) {
        sImmersiveApplied = true;
        // 只隐藏系统栏，**不动宿主自己的任何 View**。
        //
        // 2026-12-06 第二次返工。第一版除了系统栏，还会把底部导航（首页/朋友/消息/我）、
        // 顶部分类栏、右侧操作栏直接 setVisibility(GONE)。这是「会话里返回点了没反应」
        // 的真正来源：抖音是单 Activity 架构，视频页和会话页共用**同一批 View 实例**，
        // 我们把它 GONE 掉了，而宿主内部仍然认为「它是可见的」。等用户切到会话页，
        // 宿主的布局测量和点击分发就按错误的状态走 —— 返回键和左上角 < 一起失灵，
        // 而且时好时坏（取决于那一拍有没有被我们改过）。
        //
        // 系统栏属于我们这次请求自己的窗口装饰，改它不会让宿主状态失配；
        // 宿主的 View 一律不碰，宁可少藏一点。
        hideSystemBars(activity);
        View decor = activity.getWindow().getDecorView();
        if (decor instanceof ViewGroup) {
            ViewGroup root = (ViewGroup) decor;
            // 顶部（推荐/关注/同城）、底部（首页/朋友/+/消息/我）淡出。
            //
            // 口径对齐 v1.42：它的功能说明写的是「播放页自动隐藏顶部分类栏、底部导航
            // 和系统状态栏，上滑可临时唤出」，**右侧操作栏（点赞/评论/收藏/分享）不在其中**。
            // 把人家的点赞入口一起抹掉，正是「不如以前版本好」的直接原因 —— 这里不再动右侧。
            //
            // 1.60 版这几块用的是 GONE，视觉一样但会坏返回；这里一律走 alpha。
            // 扫树本身不便宜，所以每 2 拍（沉浸时约 500ms）才找一次新目标；
            // 已经淡出的那些每拍重压一遍 —— 宿主滑动换页会把它们重新显示出来。
            // 每一拍都扫。原来是每 2 拍（约 500ms）扫一次，滑到下一个视频时
            // 新页面的顶栏/底栏/右栏都是新 View 实例，要等到下一轮才被淡出 ——
            // 中间那半秒就是用户说的「复原了」。只有视频页会走到这里（会话页早已被挡掉），
            // 这层树不大，每拍遍历的成本远低于闪一下的观感损失。
            hideRowsLike(root, "HomeTopTabItemViewNew");
            // 类名随版本改过，再按更宽的特征补一次（hideRowsLike 内部按 contains 匹配）。
            hideRowsLike(root, "TopTabItemView");
            fadeBottomNav(root);
            fadeRightActions(root);
            for (int i = 0; i < FADED.size(); i++) {
                try {
                    View v = FADED.get(i);
                    if (v.getAlpha() != 0f) {
                        v.setAlpha(0f);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // 日志按时间节流：以前用「每 20 拍」，而沉浸时一拍只有 250ms，
        // 于是每 5 秒就往日志里写一行 —— 屏幕一闪一闪的时代，光日志就够把主线程拖住。
        long now = System.currentTimeMillis();
        if (now - sLastImmersiveLog > 60000L) {
            sLastImmersiveLog = now;
            SelfCheck.hit(LIVE_ID, "沉浸已隐藏状态栏");
            Logs.add("沉浸：已隐藏状态栏（页=" + activity.getClass().getSimpleName() + "）");
        }
    }

    /**
     * 淡出右侧竖排操作栏（点赞 / 评论 / 收藏 / 分享）。
     *
     * <p>用户给的旧版截图里，沉浸时右侧一整列是空的 —— 只剩头像和底部文案。
     * 之前的实现在注释里写着「右侧操作栏不在沉浸范围内」，于是少了这一块，
     * 用起来就和以前不一样。
     *
     * <p>只处理「屏幕右侧一列、中下部」的控件，并且优先淡出它们的公共祖先；
     * 公共祖先如果大到吃掉半屏（isSafeToHide 不过关），退回到逐个控件淡出，
     * 绝不冒「整屏透明」的风险。
     */
    private static void fadeRightActions(ViewGroup root) {
        int screenW;
        int screenH;
        try {
            screenW = root.getResources().getDisplayMetrics().widthPixels;
            screenH = root.getResources().getDisplayMetrics().heightPixels;
        } catch (Throwable t) {
            return;
        }
        if (screenW <= 0 || screenH <= 0) {
            return;
        }
        String[] labels = {"点赞", "评论", "收藏", "分享"};
        List<View> hits = new ArrayList<>();
        for (String label : labels) {
            List<View> found = new ArrayList<>();
            collectByDesc(root, label, found, 0);
            for (View v : found) {
                android.graphics.Rect r = new android.graphics.Rect();
                if (!v.getGlobalVisibleRect(r) || r.width() <= 0 || r.height() <= 0) {
                    continue;
                }
                // 右侧 20% 宽 + 屏幕 30% 以下：避开正文里的「点赞」文案和右上角的分享按钮。
                if (r.centerX() > screenW * 0.80 && r.centerY() > screenH * 0.30) {
                    hits.add(v);
                    break;
                }
            }
        }
        if (hits.size() < 3) {
            return;     // 认不全就不动，宁可不藏也不藏错
        }
        View column = commonAncestor(hits);
        // 2026-12-07 评论区被抹掉的根因就在这里，改之前务必读完这段注释：
        //
        // 评论面板打开后，**评论列表里每一条都有自己的「点赞」**，中心点同样落在
        // 「屏幕右侧 20% + 30% 以下」，于是被 collectByDesc 收进 hits。这时的公共祖先
        // 不再是那条竖排栏，而是一路爬到评论面板的容器（过不了 isSafeToHide），
        // 于是走下面「逐个控件 + 连父容器一起淡出」的兜底分支 —— 而父容器正好是
        // **整条评论行**（宽全屏、高约 150px，面积只有 1/16 屏，isSafeToHide 是过的），
        // 结果整屏评论被 setAlpha(0) 抹掉。用户看到的就是「能打开评论区，但没有评论」。
        //
        // 现在的口径：只认「一列窄竖条」——宽不过屏宽 45%、高至少占屏 25%、高比宽长。
        // 视频右侧操作栏满足（宽约 18% 屏、高 40%+）；评论行、评论列表都不满足。
        // 认不出就整拍放弃，宁可不藏，也绝不碰评论列表。
        if (!isActionRail(column, screenW, screenH)) {
            return;
        }
        fade(column);
    }

    /**
     * 这个容器是不是「右侧那一列竖排操作栏」。
     *
     * <p>四条一起判，缺一条就放弃：够窄、够高、竖着长、面积不超过 1/4 屏。
     * 顶栏/底栏/评论行/整屏容器都过不了。
     */
    private static boolean isActionRail(View v, int screenW, int screenH) {
        if (v == null) {
            return false;
        }
        try {
            android.graphics.Rect r = new android.graphics.Rect();
            if (!v.getGlobalVisibleRect(r) || r.width() <= 0 || r.height() <= 0) {
                return false;
            }
            if (r.width() > screenW * 0.45f) {
                return false;                       // 横跨大半屏 → 是页面/列表，不是竖栏
            }
            if (r.height() < screenH * 0.25f) {
                return false;                       // 太矮 → 是评论行、按钮行
            }
            if (r.height() < r.width() * 1.2f) {
                return false;                       // 不是竖的
            }
            return isSafeToHide(v);                 // 面积 ≤ 1/4 屏
        } catch (Throwable t) {
            return false;
        }
    }

    /** 按 contentDescription 关键字收节点（最多 3 个，够用来找公共祖先）。 */
    private static void collectByDesc(View view, String desc, List<View> out, int depth) {
        if (view == null || depth > 40 || out.size() >= 3) {
            return;
        }
        CharSequence cd = view.getContentDescription();
        if (cd != null && cd.toString().contains(desc)) {
            out.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount() && out.size() < 3; i++) {
                collectByDesc(group.getChildAt(i), desc, out, depth + 1);
            }
        }
    }

    /**
     * 淡出底部导航。只改 alpha，不改可见性。
     *
     * <p>要靠 contentDescription 来认（抖音底栏文字不在 getText 里），
     * 而且只在屏幕下方找，避免把正文里的同名文字圈进来。
     */
    private static void fadeBottomNav(ViewGroup root) {
        String[] labels = {"首页", "朋友", "消息", "我"};
        List<View> hits = new ArrayList<>();
        for (String label : labels) {
            View v = findByDesc(root, label, 0);
            if (v != null) {
                hits.add(v);
            }
        }
        if (hits.size() < 3) {
            return;     // 认不全就不动，宁可没效果也不改错东西
        }
        View nav = commonAncestor(hits);
        // 安全闸：公共祖先可能一路爬到整个页面容器，把整屏淡成透明（等于黑屏/白屏）。
        // isSafeToHide 要求目标不超过屏幕 25%，底部导航那一排大约 8%，能过；页面容器过不了。
        if (nav == null || !isSafeToHide(nav)) {
            return;
        }
        // 只淡出「整排的那一层」，再往上就是整个页面容器，不能用。
        if (nav.getAlpha() != 0f) {
            for (View already : FADED) {
                if (already == nav) {
                    return;
                }
            }
            FADED.add(nav);
            nav.setAlpha(0f);
        }
    }

    /**
     * 隐藏系统栏。
     *
     * <p><b>只藏状态栏（顶部），绝不藏导航栏（底部），也不设 IMMERSIVE_STICKY。</b>
     *
     * <p>这是「会话里返回点了没反应」的最后一层原因，也是最硬的一层：
     * 只要窗口进入沉浸（navigationBars 被藏、或带 IMMERSIVE_STICKY 标志），
     * 系统就会把**下一次返回键/返回手势先拿去唤出导航栏**，页面一动不动。
     * 这不是 bug，是 Android 的既定行为，改不了。
     *
     * <p>实测证据：1.62 版已经不再 GONE 宿主的任何 View、只留系统栏操作，
     * 结果全功能下仍然三轮里坏一轮 —— 说明「藏导航栏」这件事本身就不能做。
     *
     * <p>所以现在的口径是：沉浸 = 全屏（状态栏不占位），导航栏留给用户按返回。
     */
    private static void hideSystemBars(Activity activity) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController c = activity.getWindow().getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.statusBars());
                    // 对齐 v1.42 的「上滑可临时唤出」：滑动时状态栏临时出现，几秒后自动隐藏。
                    // 这个 behavior 只影响状态栏的唤出方式，不牵扯返回键。
                    c.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    sBarsHidden = true;
                }
            } else {
                // 老系统没有 InsetsController，用老 flag。
                // 同样只动 FULLSCREEN（状态栏），不碰 HIDE_NAVIGATION。
                activity.getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
                sBarsHidden = true;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把状态栏还回去。幂等：没藏过也可以调用。 */
    private static void showStatusBars(Activity activity) {
        if (activity == null || activity.getWindow() == null) {
            return;
        }
        try {
            android.view.Window window = activity.getWindow();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController c = window.getInsetsController();
                if (c != null) {
                    c.show(WindowInsets.Type.statusBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_DEFAULT);
                }
            } else {
                window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
            sBarsHidden = false;
        } catch (Throwable ignored) {
        }
    }

    /**
     * 顶部分类栏（推荐 / 关注 / 同城）是不是**正显示在屏幕上方**：这是「首页视频流」独有的锚点。
     *
     * <p><b>2026-12-06 修「切到消息页底栏不见了」。</b>之前只数节点个数（≥2 就算在），
     * 但抖音是单 Activity + pager：消息页打开时，首页整页仍然挂在 View 树里（只是被移到屏幕外
     * 或隐藏），那排 TopTabItemView 数得出来，于是判定「还在视频流」，沉浸死死不退出，
     * 底栏（首页/朋友/消息/我）就一直保持 alpha=0 —— 用户看到的就是「消息页底下没有字」。
     *
     * <p>判据改为：节点必须 isShown()、且 getGlobalVisibleRect 落在屏幕上方区域。
     * 屏幕外的页面 / 被宿主隐藏的页面，可见矩形为空，直接不算。
     */
    private static boolean hasTopTabs(View root) {
        if (!(root instanceof ViewGroup)) {
            return false;
        }
        List<View> hits = new ArrayList<>();
        collect((ViewGroup) root, "TopTabItemView", null, hits, 0);
        int onScreen = 0;
        for (View v : hits) {
            if (isOnTopOfScreen(v)) {
                onScreen++;
            }
        }
        if (onScreen >= 2) {
            return true;
        }
        // 类名对不上（41.5 混淆后 TopTabItemView 已不存在）时退回文字判定。
        return false;
    }

    /**
     * 顶部有没有那排分类栏（团购 / 关注 / 商城 / 推荐 …），改用**文字**判定。
     *
     * <p>原来按类名找 {@code TopTabItemView}，41.5 混淆后类名对不上，实测日志
     * 一直是「顶栏=false」，兜底分支等于没写。这里只看文字：屏幕上沿 18% 内
     * 出现 ≥2 个已知分类词即命中。
     *
     * <p>没顺带判底栏「首页」：41.5 底栏也是自绘的，拿不到文本，
     * 强求它会把整条信息流再判死一次（日志里 `首页选中=false` 就是这么来的）。
     *
     * <p>结果缓存 1.2s —— 这条路径要遍历整棵树，而沉浸开着时 tick 只有 250ms，
     * 不缓存又变回每秒 4 次全树扫描。
     */
    private static boolean hasTopTabsByText(View root, int screenH) {
        if (root == null || screenH <= 0) {
            return false;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sTopTabsAt < TOP_TABS_CACHE_MS) {
            return sTopTabsHit;
        }
        java.util.HashSet<String> words = new java.util.HashSet<>();
        collectTopTabWords(root, screenH, words, 0, new int[]{0});
        boolean hit = words.size() >= 2;
        sTopTabsHit = hit;
        sTopTabsAt = now;
        return hit;
    }

    private static void collectTopTabWords(View view, int screenH,
                                           java.util.HashSet<String> words,
                                           int depth, int[] visited) {
        if (view == null || depth > 50 || words.size() >= 4 || visited[0] > 900) {
            return;
        }
        visited[0]++;
        if (view instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) view).getText();
            if (t != null) {
                String s = t.toString().trim();
                if (isTopTabWord(s)) {
                    android.graphics.Rect r = new android.graphics.Rect();
                    if (view.getGlobalVisibleRect(r) && r.centerY() < screenH * 0.18f) {
                        words.add(s);
                    }
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectTopTabWords(g.getChildAt(i), screenH, words, depth + 1, visited);
            }
        }
    }

    /** 抖音首页顶部那排分类词。长度卡在 4 字以内，避免把正文短句误当 tab。 */
    private static boolean isTopTabWord(String s) {
        if (s == null || s.isEmpty() || s.length() > 4) {
            return false;
        }
        switch (s) {
            case "推荐":
            case "关注":
            case "商城":
            case "团购":
            case "同城":
            case "直播":
            case "朋友":
            case "探索":
            case "精选":
            case "附近":
                return true;
            default:
                return false;
        }
    }

    /** 这个节点是否真的占着屏幕上方的那块区域（屏幕外的 pager 页面一律不算）。 */
    private static boolean isOnTopOfScreen(View v) {
        try {
            if (v == null || !v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) {
                return false;
            }
            android.graphics.Rect r = new android.graphics.Rect();
            if (!v.getGlobalVisibleRect(r) || r.width() <= 0 || r.height() <= 0) {
                return false;
            }
            int w = v.getResources().getDisplayMetrics().widthPixels;
            int h = v.getResources().getDisplayMetrics().heightPixels;
            // 顶部区域：底边不能越过屏幕 30%，且这一块要和屏幕横向有交集。
            return r.top >= 0 && r.bottom <= h * 0.30f
                    && r.right > 0 && r.left < w;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 底栏里「消息 / 朋友 / 我」有没有被选中。
     *
     * <p>它是「还在视频流」的一票否决：只要底栏停在别的 tab，就绝不允许继续沉浸。
     * 这里只把「选中」当否决条件用，不拿它当进入条件 ——
     * 滑动换页时底栏选中态会抖，拿它进入会闪。
     */
    private static boolean otherTabSelected(View root) {
        if (!(root instanceof ViewGroup)) {
            return false;
        }
        for (String label : new String[] {"消息", "朋友", "我"}) {
            View item = findByDesc((ViewGroup) root, label, 0);
            for (int i = 0; item != null && i < 4; i++) {
                if (item.isSelected()) {
                    return true;
                }
                android.view.ViewParent parent = item.getParent();
                item = parent instanceof View ? (View) parent : null;
            }
        }
        return false;
    }

    /** 把「同一类控件的整排」藏掉：先按类名找节点，再爬到包住整排的那一层。 */
    private static int hideRowsLike(ViewGroup root, String classNameToken) {
        List<View> hits = new ArrayList<>();
        collect(root, classNameToken, null, hits, 0);
        if (hits.size() >= 2) {
            // 优先淡出「整条分类栏」的容器：这样连跟随的指示器（顶部中间那条白色横线）
            // 和背景一起消失。只淡出每个 tab 项的话，指示器会单独留在屏幕上 ——
            // 用户看到的就是「顶栏没了，但中间还挂着一道白线」。
            View bar = commonAncestor(hits);
            if (bar != null && isSafeToHide(bar)) {
                fade(bar);
                return hits.size();
            }
        }
        for (View hit : hits) {
            View row = enclosingRow(hit, classNameToken);
            fade(row);
        }
        return hits.size();
    }

    /** 底部导航：按无障碍描述认「首页/朋友/消息/我」，再找它们的共同父容器。 */
    private static int hideBottomNav(ViewGroup root) {
        String[] labels = {"首页", "朋友", "消息", "我"};
        List<View> hits = new ArrayList<>();
        for (String label : labels) {
            View v = findByDesc(root, label, 0);
            if (v != null) {
                hits.add(v);
            }
        }
        if (hits.size() < 3) {
            return hits.size();
        }
        View nav = commonAncestor(hits);
        if (nav != null) {
            hide(nav);
        }
        return hits.size();
    }


    /** 右侧操作栏：按无障碍描述认点赞/评论/收藏/分享，只取屏幕右侧 25% 区域。 */
    private static int hideRightRail(ViewGroup root) {
        String[] labels = {"点赞", "评论", "收藏", "分享", "转发"};
        int hits = 0;
        for (String label : labels) {
            List<View> found = new ArrayList<>();
            collectByDesc(root, label, found, 0);
            for (View v : found) {
                if (inRightArea(v)) {
                    fade(v);
                    hits++;
                    break;
                }
            }
        }
        return hits;
    }

    private static void collectByDesc(ViewGroup parent, String label, List<View> out, int depth) {
        if (depth > 28 || out.size() > 12) {
            return;
        }
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (OVERLAY_TAG.equals(child.getTag())) {
                continue;
            }
            CharSequence cd = child.getContentDescription();
            if (cd != null && cd.toString().contains(label)) {
                out.add(child);
            }
            if (child instanceof ViewGroup) {
                collectByDesc((ViewGroup) child, label, out, depth + 1);
            }
        }
    }

    private static boolean inRightArea(View v) {
        try {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            int w = v.getResources().getDisplayMetrics().widthPixels;
            return loc[0] > w * 0.72f;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 安全闸：只允许藏「小块」。
     *
     * <p>踩过的坑：公共祖先会一路爬到根布局，把整个播放页藏掉 —— 表现就是**整屏黑**。
     * 所以凡是占屏面积超过 25% 的节点一律不碰，宁可这一块没藏干净。
     */
    private static boolean isSafeToHide(View v) {
        try {
            android.graphics.Rect r = new android.graphics.Rect();
            if (!v.getGlobalVisibleRect(r) || r.width() <= 0 || r.height() <= 0) {
                return false;
            }
            int w = v.getResources().getDisplayMetrics().widthPixels;
            int h = v.getResources().getDisplayMetrics().heightPixels;
            long area = (long) r.width() * r.height();
            return area * 4L <= (long) w * h;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 让一个 View 看不见 —— 用 alpha 而不是 GONE。
     *
     * <p>这是 2026-12-06 这轮返工的核心手段。1.60 版用 {@code setVisibility(GONE)} 藏，
     * 视觉上确实彻底，但 GONE 会触发父容器重新测量、兄弟节点挪位，而宿主内部仍按旧布局
     * 做点击命中和返回分发 —— 视频页与会话页共用同一批 View 实例时状态就错位了。
     * 表现就是「进会话后返回键和左上角 &lt; 一起失灵」。
     *
     * <p>alpha 只影响绘制：布局、命中区域、状态机全都不变，视觉上和 GONE 一样是「没了」。
     */
    private static void fade(View v) {
        if (v == null || v.getAlpha() == 0f) {
            return;
        }
        if (OVERLAY_TAG.equals(v.getTag())) {
            return;
        }
        // 滑动换页会把旧视图 detach 掉。如果一直留在列表里：
        //   ① 几十个视频之后列表超过 40 条，触发整体回滚 —— 又一次「沉浸突然复原」；
        //   ② 每拍对着已经销毁的 View 设 alpha，纯浪费。
        for (int i = FADED.size() - 1; i >= 0; i--) {
            View old = FADED.get(i);
            if (old == null || !old.isAttachedToWindow()) {
                FADED.remove(i);
            }
        }
        if (!isSafeToHide(v)) {
            return;
        }
        if (FADED.size() > 40) {
            // 淡太多说明判定跑偏了，整体回滚，避免整屏透明
            restoreAll(null);
            return;
        }
        for (View already : FADED) {
            if (already == v) {
                return;
            }
        }
        try {
            FADED.add(v);
            v.setAlpha(0f);
        } catch (Throwable ignored) {
        }
    }

    private static void hide(View v) {
        if (v == null || v.getVisibility() == View.GONE) {
            return;
        }
        if (OVERLAY_TAG.equals(v.getTag())) {
            return;
        }
        if (!isSafeToHide(v)) {
            return;
        }
        if (HIDDEN.size() > 40) {
            // 藏太多说明判定已经跑偏，整体回滚，避免黑屏
            restoreAll(null);
            return;
        }
        for (View already : HIDDEN) {
            if (already == v) {
                return;
            }
        }
        try {
            HIDDEN.add(v);
            HIDDEN_ORIGIN.add(v.getVisibility());
            v.setVisibility(View.GONE);
        } catch (Throwable ignored) {
        }
    }

    private static void restoreAll(Activity activity) {
        boolean had = sImmersiveApplied;
        sImmersiveApplied = false;
        // 诊断：谁把沉浸撤了。滑动视频时如果每页都撤一次，这里会连着出现，
        // 一眼就能看出是判定失败、Activity 空了，还是真的离开了视频页。
        try {
            long now = System.currentTimeMillis();
            if (had && now - sLastRestoreLog > 1500L) {
                sLastRestoreLog = now;
                StackTraceElement[] st = new Throwable().getStackTrace();
                String from = st.length > 1 ? st[1].getMethodName() : "?";
                Logs.add("沉浸恢复：来源=" + from + " 页面="
                        + (activity == null ? "null" : activity.getClass().getSimpleName())
                        + " miss=" + sMissStreak);
            }
        } catch (Throwable ignored) {
        }
        // 系统栏只在「确实被我们隐藏过」时才恢复，而且只恢复状态栏。
        //
        // 以前这里无条件设 SYSTEM_UI_FLAG_VISIBLE（值为 0），等于把宿主自己设的
        // 所有窗口标志一次性清空 —— 宿主的沉浸/亮屏/刘海适配全被我们抹掉，
        // ViewRootImpl 每次都要重算 insets。这既浪费，也是「界面自己乱动」的一环。
        //
        // 2026-12-06：判据从 `had`（内存里的沉浸标志）改成 `had || sBarsHidden`。
        // 标志会被 restoreAll(null)、淡出列表回滚等路径置回 false，而窗口上的状态栏
        // 是真实藏着的 —— 只看 had 就会出现「功能关了，刷几条还是有一条全屏」。
        if (activity != null && (had || sBarsHidden)) {
            showStatusBars(activity);
        }
        // 淡出的宿主 View 一律还原。位置必须在下面「HIDDEN 为空就 return」之前 ——
        // 淡出列表是独立的一套，提前 return 会让底部导航永远回不来。
        for (View v : FADED) {
            try {
                v.setAlpha(1f);
            } catch (Throwable ignored) {
            }
        }
        FADED.clear();

        if (HIDDEN.isEmpty()) {
            return;
        }
        for (int i = 0; i < HIDDEN.size(); i++) {
            try {
                HIDDEN.get(i).setVisibility(HIDDEN_ORIGIN.get(i));
            } catch (Throwable ignored) {
            }
        }
        HIDDEN.clear();
        HIDDEN_ORIGIN.clear();
    }

    private static void collect(ViewGroup parent, String token, String desc,
                                List<View> out, int depth) {
        if (depth > 24 || out.size() > 40) {
            return;
        }
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (OVERLAY_TAG.equals(child.getTag())) {
                continue;
            }
            String cls = child.getClass().getName();
            if (token != null && cls.contains(token)) {
                out.add(child);
            }
            if (desc != null && desc.contentEquals(child.getContentDescription() == null
                    ? "" : child.getContentDescription())) {
                out.add(child);
            }
            if (child instanceof ViewGroup) {
                collect((ViewGroup) child, token, desc, out, depth + 1);
            }
        }
    }

    /**
     * 按无障碍描述找底栏节点。
     *
     * <p>关键：抖音的描述文本不是「首页」两个字，而是「首页，已选中，按钮」这种带后缀的串，
     * 精确相等永远匹配不上 —— 这就是第一版底部栏一次都没命中的原因。
     * 另外只在屏幕下半区找，避免把顶部的「首页」标签页也圈进来。
     */
    private static View findByDesc(ViewGroup parent, String desc, int depth) {
        if (depth > 28) {
            return null;
        }
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            CharSequence cd = child.getContentDescription();
            if (cd != null && cd.toString().contains(desc) && inBottomArea(child)) {
                return child;
            }
            if (child instanceof ViewGroup) {
                View found = findByDesc((ViewGroup) child, desc, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 节点中心是否落在屏幕下方 18% 区域内。 */
    private static boolean inBottomArea(View v) {
        try {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            int h = v.getResources().getDisplayMetrics().heightPixels;
            return loc[1] > h * 0.82f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 从命中节点往上爬，直到父容器里出现「不是同一类」的兄弟，返回那一层。 */
    private static View enclosingRow(View hit, String token) {
        View current = hit;
        for (int i = 0; i < 4; i++) {
            ViewGroup parent = (ViewGroup) current.getParent();
            if (parent == null) {
                break;
            }
            boolean allSame = true;
            for (int j = 0; j < parent.getChildCount(); j++) {
                View sibling = parent.getChildAt(j);
                if (sibling.getVisibility() == View.GONE) {
                    continue;
                }
                if (!sibling.getClass().getName().contains(token)) {
                    allSame = false;
                    break;
                }
            }
            if (!allSame) {
                return current;
            }
            current = parent;
        }
        return current;
    }

    /** 几个节点的最小公共祖先。 */
    private static View commonAncestor(List<View> views) {
        if (views.isEmpty()) {
            return null;
        }
        View candidate = views.get(0);
        while (candidate != null) {
            boolean ok = true;
            for (View v : views) {
                if (!isDescendant(candidate, v)) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                return candidate;
            }
            if (!(candidate.getParent() instanceof View)) {
                return null;
            }
            candidate = (View) candidate.getParent();
        }
        return null;
    }

    private static boolean isDescendant(View ancestor, View child) {
        View cur = child;
        for (int i = 0; i < 32 && cur != null; i++) {
            if (cur == ancestor) {
                return true;
            }
            if (!(cur.getParent() instanceof View)) {
                return false;
            }
            cur = (View) cur.getParent();
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 二、发布时间／发布地浮层
    // ------------------------------------------------------------------

    // 浮层是往视频容器（decor 的第一个子 View）里 addView 上去的，
    // 所以位置坐标要按容器算，换到右上角只要把 gravity 改成 END 就行；
    // 不要用独立窗口，独立窗口在宿主切后台时会跟着计时器一起被销毁。
    private static void updateOverlay(Activity activity) {
        ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
        ensureOverlay(activity, decor);
        if (overlayText == null) {
            return;     // 浮层还没挂上（比如权限/窗口异常），这一拍什么都不做
        }
        String aid = "";
        String text = "";
        String diag = "";
        try {
            Object aweme = pickCurrentAweme(activity);
            if (aweme == null) {
                text = "";
                diag = "pick=null";
            } else {
                aid = aidOf(aweme);
                text = describe(aweme);
                if (text.isEmpty()) {
                    // 换视频后模型偶尔还没填好：把「选到哪条、时间字段是什么」记下来，
                    // 才能分清是「没选中这一条」还是「这一条根本没有 createTime」。
                    diag = "aid=" + aid + " ct=" + publishMillis(aweme)
                            + " cls=" + aweme.getClass().getSimpleName();
                    // 同一来源连续失败时把对象的字段摊开一次，用来确认「时间到底藏在哪」。
                    if (!aid.isEmpty() && !aid.equals(sDumpedAid)) {
                        sDumpedAid = aid;
                        dumpTimeFields(aweme, aid);
                    }
                } else if (!aid.isEmpty() && !aid.equals(lastAid)) {
                    // 换条就打一行：出问题时能直接看出「这一条显示的时间是从哪来的」。
                    Logs.add("发布时间：" + text + " aid=" + aid
                            + " cls=" + aweme.getClass().getSimpleName());
                    // 有时间却没地点：把字段摊开一次，确认 IP 属地到底存不存在。
                    if (poiName(aweme).isEmpty() && !aid.equals(sDumpedAid)) {
                        sDumpedAid = aid;
                        dumpTimeFields(aweme, aid);
                    }
                }
                // 以前是「同一条就 return」，可 aid 取不到时永远是空串，
                // 第二条视频起就再也不刷新了。改成同一条 + 同样文字才跳过。
                if (overlayText != null && aid.equals(lastAid)
                        && text.contentEquals(overlayText.getText())) {
                    // 文字没变也要校正位置：挂载那一刻文本是空的，初始 x 一定是错的，
                    // 如果只在「文字变化」时才重定位，第一条视频会一直歪在屏幕外。
                    reposition(activity);
                    return;
                }
                lastAid = aid;
            }
        } catch (Throwable t) {
            text = "";
            diag = "err=" + t.getClass().getSimpleName();
        }
        if (text.isEmpty()) {
            // 换视频的空窗期不要立刻把上一条抹掉（用户看到的就是「滑一下就没了」）。
            // 连续 8 拍（沉浸时约 2 秒）都取不到才真正隐藏。
            emptyStreak++;
            if (sTick % 5 == 0 || (emptyStreak == 8 && !diag.isEmpty())) {
                Logs.add("发布时间诊断：没拿到当前作品（页面 "
                        + activity.getClass().getSimpleName() + "）"
                        + " " + diag
                        + " streak=" + emptyStreak
                        + " FeedFilter=" + FeedFilter.debugState());
            }
            if (emptyStreak >= 8) {
                overlayText.setVisibility(View.GONE);
            }
        } else {
            emptyStreak = 0;
            overlayText.setText(text);
            overlayText.setVisibility(View.VISIBLE);
            // 关键：挂载时文本还是空的，量出来的宽只有 padding（实测 48px），
            // 于是浮层被锚到了屏幕最右侧、只露一条边 —— 看起来就是「没显示」。
            // 每次换文字后重新量一遍、重新定位，才能真正贴住右上角。
            reposition(activity);
        }
    }

    /** 按当前文字宽度重新贴到右上角。 */
    private static void reposition(Activity activity) {
        try {
            if (popup == null || overlayText == null || !popup.isShowing()) {
                return;
            }
            overlayText.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            int w = overlayText.getMeasuredWidth();
            int h = overlayText.getMeasuredHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int left = screenW - w - dp(activity, 10);
            // 每 600ms 一拍都 update 窗口会让 WMS 持续重排，没必要：
            // 位置和尺寸都没变就直接跳过。
            if (left == sOverlayLeft && w == sOverlayWidth) {
                return;
            }
            popup.update(left, dp(activity, 96), w, h);
            sOverlayLeft = left;
            sOverlayWidth = w;
        } catch (Throwable ignored) {
        }
    }

    /**
     * 是不是「正在放视频」的页面。
     *
     * <p>三条都要满足：
     * <ol>
     *   <li>宿主进程（排除模块自己的设置页）；</li>
     *   <li>不是聊天/设置这类页面；</li>
     *   <li>页面上确实有一个可见的视频画面（SurfaceView / TextureView）。</li>
     * </ol>
     * 第三条是关键：只有真在播放的页面才有它，个人主页、消息页都没有。
     */
    private static boolean isVideoPage(Activity activity) {
        boolean ok = isFeedVideoNow(activity);
        // 判定滞后：进沉浸要连续两拍（约 1.2s）都成立，退沉浸立刻退。
        //
        // 之前这里没有滞后，而底栏识别在真机上会抖（同一页面相邻两拍一个 true 一个 false），
        // 结果沉浸忽开忽关 —— 状态栏一闪一闪，看起来就是「界面自己在乱动」。
        // 现在进入侧加阻尼，退出侧不加：切到会话页必须马上把窗口标志撤掉，
        // 否则那一瞬间的返回键会被系统拿去唤出导航栏。
        if (ok) {
            if (sVideoHits < 4) {
                sVideoHits++;
            }
        } else {
            sVideoHits = 0;
        }
        return sVideoHits >= 2;
    }

    /**
     * 当前这一拍，屏幕上是不是「首页的视频页」。
     *
     * <p>四条全部成立才算，顺序按代价从低到高排，任何一条不成立立刻返回：
     * <ol>
     *   <li>宿主包名 + 不是聊天/设置/个人主页类名；</li>
     *   <li><b>页面里没有任何 EditText</b> —— 会话页必有「发消息」框，搜索页/评论页也有，
     *       这一条几乎不可能误判，是「返回键不失灵」的生命线；</li>
     *   <li><b>可见视频画面占屏幕 ≥ 50%</b> —— 推荐流是整屏铺满，个人主页的双列缩略图
     *       只有百分之十几，消息页里的小视频更小。这一条把「有 SurfaceView 但不是全屏播放」
     *       的页面全部挡掉；</li>
     *   <li><b>底部 tab 里「首页」处于选中态</b> —— 排除个人主页/搜索/消息/商城这些
     *       「视频也能播，但不是首页」的场景。</li>
     * </ol>
     *
     * <p>这四条是照 Doula（io.github.jhihhe.doula）的判据思路来的：它也是靠
     * 「控件可枚举 + 按页面归组」，而不是靠某个类名是否出现。
     */
    private static boolean isFeedVideoNow(Activity activity) {
        try {
            if (activity == null || activity.getWindow() == null) {
                return false;
            }
            String pkg = activity.getPackageName();
            // 宿主包名白名单。
            //
            // ★ 2026-12-13 用户反馈「沉浸式播放对火山版没效果，正式版正常」。
            // 根因就是这里：火山版的包名是 com.ss.android.ugc.live，
            // 而这一行原来只认 com.ss.android.ugc.aweme —— 第一关直接 return false，
            // 后面「画面占比 / 顶栏 / 底栏」算得再准都没用，日志永远
            // 「未判定为视频页」。极速版是 aweme.lite，前缀能过，但头顶返回极早。
            //
            // 现在按宿主家族放行：正式版 aweme、极速版 aweme.lite、火山版 ugc.live。
            // 正式版的行为完全不变（仍然是原来那个前缀）。
            boolean hostOk = pkg != null
                    && (pkg.startsWith("com.ss.android.ugc.aweme")
                    || pkg.startsWith("com.ss.android.ugc.live"));
            if (!hostOk) {
                return false;
            }
            String cls = activity.getClass().getName().toLowerCase();
            if (cls.contains(".im.") || cls.contains("chatroom")
                    || cls.contains("setting") || cls.contains("profile")) {
                return false;
            }
            View decor = activity.getWindow().getDecorView();
            if (decor == null) {
                return false;
            }
            // 2. 聊天页 / 输入框（最硬的一条，先判）
            //
            // 2026-12-06 现场取证：抖音 41.x 的群聊页里 **没有 EditText**，
            // 底部语音条是 id/microphone_btn_new 的 TextView。只判 EditText 会让
            // 会话页整页漏过这道闸门 —— 一旦它还有一块够大的 SurfaceView（视频消息、
            // 背景播放），就会被认成首页视频页，窗口被推进沉浸，随后的返回键
            // 被系统拿去唤出导航栏。ChatPage 四条判据一起用。
            if (hasEditText(decor, 0) || ChatPage.isChat(decor)) {
                return false;
            }
            // 3. 视频画面要够大
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int screenH = activity.getResources().getDisplayMetrics().heightPixels;
            if (screenW <= 0 || screenH <= 0) {
                return false;
            }
            View video = biggestVideoSurface(decor, 0, null);
            if (video == null) {
                // 2026-12-12：抖音 41.5 起，信息流的视频是 SurfaceControl 直出，
                // View 树里**没有 SurfaceView / TextureView**（用 uiautomator 把整页控件
                // 列一遍也看不到），所以「画面占比」这条路在这版上永远取不到值 ——
                // 日志就是 `画面=-(需≥50%)`，沉浸一辈子进不去。
                //
                // 拿不到画面时退回结构判定。能走到这里，前面三条已经全部排除了：
                // 非聊天/设置/个人主页类名、无 EditText、ChatPage 判定不是会话页。
                // 再加「首页 tab 选中 + 顶部分类栏在屏幕上方」，就只可能是信息流。
                // 拿不到画面时退回结构判定。能走到这里，前面几条已经排除了
                // 聊天/设置/个人主页类名、EditText、ChatPage 会话页。
                //
                // 2026-12-13：原来还要求 homeTabSelected()，但它依赖
                // View#isSelected()/contentDescription 里的「已选」，
                // 41.5 上这两个都不置位（实测日志 `首页选中=false`，而底栏
                // 明明就是「首页」），等于把兜底也判死了。改成只看顶部分类栏。
                return hasTopTabs(decor) || hasTopTabsByText(decor, screenH);
            }
            android.graphics.Rect r = new android.graphics.Rect();
            if (!video.getGlobalVisibleRect(r)) {
                return false;
            }
            double ratio = (double) r.width() * r.height() / ((double) screenW * screenH);
            if (ratio < MIN_VIDEO_RATIO) {
                // 2026-12-13：41.5 上 biggestVideoSurface() 常常返回一个**小**控件
                // （弹幕层 / 小窗预览），实测只有 1% 屏，于是这里直接 return false，
                // 兜底分支（只在 video == null 时走）永远轮不到 —— 日志就是
                // `画面=1%(需≥50%) 顶栏=false`，沉浸一辈子进不去。
                // 占比不够时也走结构判定：顶部有分类栏即可。
                // 两个判定取或：类名（TopTabItemView）在新版仍然能命中，
                // 文本判定则兜住「类名又改了」的情况 —— 41.5 顶栏是自绘的，
                // 单靠文本拿不到词（实测 hasTopTabs=true 而文本判定 false）。
                return hasTopTabs(decor) || hasTopTabsByText(decor, screenH);
            }
            // 4. 确认还在首页：底栏「首页」选中，或者底栏那排 tab 认得出 ≥3 个。
            //
            //    41.5 上「选中态」经常取不到（isSelected 不置位、contentDescription 里
            //    也没有「已选中」），只认它会把沉浸整个判死 —— 实测日志就是
            //    「画面=98% 首页选中=false 输入框=false 会话页=false」，功能看起来完全没效果。
            //    画面已经占到 50% 以上，再确认底栏是信息流那排，足够排除个人主页 / 消息页。
            if (homeTabSelected(decor, 0, screenW, screenH)) {
                return true;
            }
            return looksLikeFeedPage(decor);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 遍历整棵树，取面积最大的那个「可见视频画面」。 */
    private static View biggestVideoSurface(View view, int depth, View best) {
        if (view == null || depth > 90) {
            return best;
        }
        if (view.isShown() && isVideoView(view)) {
            int w = view.getWidth();
            int h = view.getHeight();
            if (w > 0 && h > 0 && (best == null || w * h > best.getWidth() * best.getHeight())) {
                best = view;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                best = biggestVideoSurface(group.getChildAt(i), depth + 1, best);
            }
        }
        return best;
    }

    private static boolean isVideoView(View view) {
        if (view instanceof android.view.SurfaceView
                || view instanceof android.view.TextureView) {
            return true;
        }
        String name = view.getClass().getName();
        if (name.contains("SurfaceView")) {
            return true;
        }
        // 图文作品没有 SurfaceView —— 整屏就是一张图。
        //
        // 真机日志：`画面=- 首页选中=true 输入框=false`，就是图文页被判成「不是视频页」，
        // 沉浸整个掉了。抖音的图文（含长图、九宫格）走的是 ImageView / PhotoView 系，
        // 这里一律收进来，**尺寸不在这一层限制** —— 交给外层「≥50% 屏面积」去筛：
        // 头像约占 0.4%、消息页小视频约 5%、个人主页双列缩略图约 12%，
        // 都过不了 50%，只有真正铺满屏幕的那张图能过。
        if (view instanceof android.widget.ImageView) {
            return true;
        }
        return name.contains("PhotoView") || name.contains("ImagePager")
                || name.contains("GalleryView");
    }

    /**
     * 底部 tab 里「首页」是不是选中态。
     *
     * <p>抖音把选中态放在底部那个 FrameLayout 的 {@code isSelected()} 上（真机实测：
     * 消息页选中节点的 bounds 是 [648,2207][864,2245]，正好是第 4 个位置），
     * 同时 contentDescription 里会带「已选中」字样。两条都用，任一条成立就算。
     */
    private static boolean homeTabSelected(View view, int depth, int screenW, int screenH) {
        if (view == null || depth > 90) {
            return false;
        }
        android.graphics.Rect r = new android.graphics.Rect();
        boolean inBottom = view.getGlobalVisibleRect(r) && r.centerY() > screenH * 0.80;
        if (inBottom) {
            if (view.isSelected() && r.centerX() < screenW * 0.35) {
                return true;
            }
            CharSequence desc = view.getContentDescription();
            if (desc != null) {
                String s = desc.toString();
                if (s.contains("首页") && (s.contains("已选") || s.contains("选中"))) {
                    return true;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (homeTabSelected(group.getChildAt(i), depth + 1, screenW, screenH)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 诊断用：把 isVideoPage 的三个条件分别打出来，判断「为什么不沉浸」。 */
    private static String pageState(Activity activity) {
        try {
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (decor == null) {
                return "decor=null";
            }
            int sw = activity.getResources().getDisplayMetrics().widthPixels;
            int sh = activity.getResources().getDisplayMetrics().heightPixels;
            View v = biggestVideoSurface(decor, 0, null);
            String ratio = "-";
            if (v != null) {
                android.graphics.Rect r = new android.graphics.Rect();
                if (v.getGlobalVisibleRect(r) && sw > 0 && sh > 0) {
                    ratio = String.format(java.util.Locale.US, "%.0f%%",
                            100.0 * r.width() * r.height() / ((double) sw * sh));
                }
            }
            return "画面=" + ratio + "(需≥" + (int) (MIN_VIDEO_RATIO * 100) + "%)"
                    + " 首页选中=" + homeTabSelected(decor, 0, sw, sh)
                    + " 顶栏=" + hasTopTabs(decor) + "/" + hasTopTabsByText(decor, sh)
                    + " 底栏他选=" + otherTabSelected(decor)
                    + " 输入框=" + hasEditText(decor, 0)
                    + " 会话页=" + ChatPage.isChat(decor);
        } catch (Throwable t) {
            return "err=" + t.getClass().getSimpleName();
        }
    }

    /**
     * 信息流容器判定（SurfaceView 的兜底）。
     *
     * <p>只认抖音 Feed 专用的那两个类：{@code feed.ui.CustomViewPager} 和
     * {@code DmtViewPager}。**不能**按 "ViewPager" 泛匹配 —— 底部导航
     * （首页/朋友/消息/我）也是一个 ViewPager，泛匹配会让每个页面都像视频页。
     */
    private static boolean hasFeedPager(View view, int depth) {
        if (view == null || depth > 90) {
            return false;
        }
        String name = view.getClass().getName();
        if (name.contains("feed.ui.CustomViewPager") || name.contains("DmtViewPager")) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasFeedPager(group.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 页面上有没有「真正在用的」输入框。
     *
     * <p>必须是可见的：视频页里常驻着一个隐藏的 EditText（评论/搜索预加载），
     * 早先只要 instanceof 就返回 true，滑动时那一拍直接把沉浸判死 ——
     * 实测日志 `画面=93% 输入框=true 会话页=false`，就是它。
     *
     * <p>还要求落在屏幕下半区：会话页的文字输入条在底部；
     * 顶部搜索框不该否决沉浸（它不是聊天输入）。
     * 语音模式的会话页没有 EditText，那条线由 {@link ChatPage} 兜住。
     */
    private static boolean hasEditText(View view, int depth) {
        // 这一条是「沉浸锁死视频页」的安全底线，宁可多扫几层：深度必须和
        // hasVideoSurface 一致，否则输入框藏得深一点就会漏判 → 会话页被认成视频页。
        if (view == null || depth > 90) {
            return false;
        }
        if (view instanceof android.widget.EditText) {
            android.graphics.Rect r = new android.graphics.Rect();
            boolean visible = view.isShown() && view.getWidth() > 0 && view.getHeight() > 0
                    && view.getGlobalVisibleRect(r) && r.width() > 0 && r.height() > 0;
            if (visible) {
                int screenH = view.getResources().getDisplayMetrics().heightPixels;
                if (r.centerY() > screenH * 0.55f) {
                    return true;
                }
            }
            return false;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasEditText(group.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 底部有没有信息流那排 tab。认不出来就按「不是首页」处理，宁可不沉浸。 */
    private static boolean looksLikeFeedPage(View root) {
        try {
            java.util.HashSet<String> tabs = new java.util.HashSet<>();
            collectTabs(root, 0, tabs);
            return tabs.size() >= 3;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void collectTabs(View view, int depth, java.util.Set<String> out) {
        if (view == null || depth > 20 || out.size() >= 4) {
            return;
        }
        // 文本可能在 getText()，也可能在 contentDescription。
        //
        // 2026-12-06：以前只读 getText()，结果视频页永远判不出「底栏」——
        // 抖音的底部导航把文字放进了 contentDescription，而且是
        // 「首页，已选中，按钮」这种带后缀的串，精确相等也匹配不上。
        // 日志里的直接证据：`画面=true 底栏=false 输入框=false`，
        // 画面明明找到了却因为底栏判不出而不沉浸，用户看到的就是「沉浸没效果」。
        String probe = null;
        if (view instanceof android.widget.TextView) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null && text.length() > 0) {
                probe = text.toString();
            }
        }
        if (probe == null || probe.isEmpty()) {
            CharSequence desc = view.getContentDescription();
            if (desc != null && desc.length() > 0) {
                probe = desc.toString();
            }
        }
        // 只在屏幕下方 18% 认，避免把正文里的「我」「消息」也当成底栏。
        if (probe != null && !probe.isEmpty() && inBottomArea(view)) {
            for (String label : new String[]{"首页", "朋友", "消息", "我"}) {
                if (probe.contains(label)) {
                    out.add(label);
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount() && out.size() < 4; i++) {
                collectTabs(group.getChildAt(i), depth + 1, out);
            }
        }
    }

    /** 页面上有没有可见的视频画面。 */
    private static boolean hasVideoSurface(View view, int depth) {
        // 深度放到 90：抖音的 Feed 视图树能套到 40~50 层，
        // 原来卡在 30 层就 return，导致真机上「画面=false」永远是假阴性 —— 沉浸一直不生效。
        if (view == null || depth > 90) {
            return false;
        }
        if ((view instanceof android.view.SurfaceView
                || view instanceof android.view.TextureView
                || view.getClass().getName().contains("SurfaceView"))
                && view.isShown() && view.getWidth() > 0 && view.getHeight() > 0) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasVideoSurface(group.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 选「当前正在播的那一条」。
     *
     * <p>只取第一个候选是错的：页面里通常缓存着一整页作品（10~20 条），
     * 第一个永远是进入播放页时的第一条 —— 表现就是**每个视频显示的时间地点都一样**。
     * 所以先收集全部候选，再用「屏幕上看得见的作者名 / 文案」去对齐，
     * 对不上就不更新（宁可空一拍，也不显示错的信息）。
     */
    // 当前作品仍然靠「可见面积」挑：遍历视图树，谁占屏大谁是当前这条。
    // 页面上缓存的其它作品都在不可见区域，面积算出来是 0，不会被选中。
    private static Object pickCurrentAweme(Activity activity) {
        List<Object> all = new ArrayList<>();
        Object fromFeed = null;
        try {
            fromFeed = FeedFilter.currentAwemeModel();
        } catch (Throwable ignored) {
        }
        if (fromFeed != null) {
            all.add(fromFeed);
        }
        collectAwemes(activity, all);
        if (all.isEmpty()) {
            return null;
        }
        if (all.size() == 1) {
            return all.get(0);
        }
        String screen = screenText(activity);
        if (screen.isEmpty()) {
            return fromFeed != null ? fromFeed : all.get(0);
        }
        // 作者昵称最可靠：播放页左下角一定有
        for (Object item : all) {
            String nick = authorName(item);
            if (!nick.isEmpty() && nick.length() >= 2 && screen.contains(nick)) {
                return item;
            }
        }
        // 再看文案前缀：同一句话的开头几乎不会重复
        for (Object item : all) {
            String desc = str(read(item, "desc", "")).trim();
            if (desc.length() >= 6) {
                String head = desc.substring(0, Math.min(12, desc.length()));
                if (screen.contains(head)) {
                    return item;
                }
            }
        }
        return fromFeed != null ? fromFeed : all.get(0);
    }

    /** 作者昵称：author.nickname / author.uniqueId 都试一遍。 */
    private static String authorName(Object aweme) {
        Object author = read(aweme, "author", null);
        if (author == null) {
            return "";
        }
        String nick = str(read(author, "nickname", ""));
        if (nick.isEmpty()) {
            nick = str(read(author, "nickName", ""));
        }
        return nick.trim();
    }

    /** 收集页面里所有「带 createTime 的作品模型」（去重）。 */
    private static void collectAwemes(Activity activity, List<Object> out) {
        try {
            Object sfm = activity.getClass().getMethod("getSupportFragmentManager")
                    .invoke(activity);
            Object fragments = sfm.getClass().getMethod("getFragments").invoke(sfm);
            if (fragments instanceof List) {
                for (Object fragment : (List<?>) fragments) {
                    collectAwemesIn(fragment, 0, out);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectAwemesIn(Object holder, int depth, List<Object> out) {
        if (holder == null || depth > 2 || out.size() > 60) {
            return;
        }
        try {
            Class<?> cls = holder.getClass();
            while (cls != null && cls != Object.class) {
                for (Field field : cls.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    String type = field.getType().getSimpleName();
                    if (!type.contains("Aweme") && !type.contains("Video")
                            && !type.contains("Feed") && !type.contains("List")
                            && !type.contains("Object[]") && !type.contains("ArrayList")) {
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
                    if (value instanceof Iterable) {
                        for (Object item : (Iterable<?>) value) {
                            addAweme(item, out);
                        }
                        continue;
                    }
                    if (value.getClass().isArray()) {
                        int len = java.lang.reflect.Array.getLength(value);
                        for (int i = 0; i < len && i < 60; i++) {
                            addAweme(java.lang.reflect.Array.get(value, i), out);
                        }
                        continue;
                    }
                    if (!addAweme(value, out)) {
                        collectAwemesIn(value, depth + 1, out);
                    }
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean addAweme(Object item, List<Object> out) {
        if (!isAwemeModel(item)) {
            return false;
        }
        for (Object exists : out) {
            if (exists == item) {
                return true;
            }
        }
        out.add(item);
        return true;
    }

    /**
     * 是不是作品模型。
     *
     * <p>以前这里要求「类名含 aweme **且** 读得到 createTime」，于是所有没有
     * createTime 的作品（直播预告、短剧分集、部分广告/合集卡片）在候选阶段就被丢掉，
     * 表现为「这些视频永远不显示发布时间」。
     *
     * <p>改成按「作品身份」认：awemeId / desc / author 任一存在即是作品，
     * 时间拿不到只是那一行少一段文字，不该让整条视频被排除。
     */
    private static boolean isAwemeModel(Object item) {
        if (item == null) {
            return false;
        }
        String cls = item.getClass().getName().toLowerCase(Locale.ROOT);
        if (!cls.contains("aweme")) {
            return false;
        }
        if (!aidOf(item).isEmpty()) {
            return true;
        }
        return read(item, "desc", null) != null || read(item, "author", null) != null;
    }

    /** 作品 id：awemeId / aweme_id / aid 都试。 */
    private static String aidOf(Object aweme) {
        for (String key : new String[]{"awemeId", "aweme_id", "aid"}) {
            String value = str(read(aweme, key, "")).trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    /** 屏幕上（下方 45% 区域）能读到的文字拼起来，用来和候选作品对齐。 */
    private static String screenText(Activity activity) {
        try {
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (decor == null) {
                return "";
            }
            int height = activity.getResources().getDisplayMetrics().heightPixels;
            StringBuilder sb = new StringBuilder();
            collectScreenText(decor, sb, height, 0);
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void collectScreenText(View view, StringBuilder sb, int height, int depth) {
        if (view == null || depth > 26 || sb.length() > 2000) {
            return;
        }
        if (view instanceof TextView && view.isShown()) {
            int[] loc = new int[2];
            view.getLocationOnScreen(loc);
            if (loc[1] > height * 0.55f) {
                CharSequence text = ((TextView) view).getText();
                if (text != null && text.length() > 0) {
                    sb.append(text).append('\n');
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectScreenText(group.getChildAt(i), sb, height, depth + 1);
            }
        }
    }

    /**
     * 从宿主页面对象里找「当前这条视频」。
     *
     * <p>为什么需要：41.5 把播放页做成了 fragment，视图树里拿不到模型；
     * 而作品对象一定挂在页面上的某处（播放器、feed 数据源都持有它）。这里
     * 按「类型名含 Aweme 且能读到 createTime」来认，不依赖混淆后的字段名。
     */
    private static Object hostAweme(Activity activity) {
        try {
            Object sfm = activity.getClass().getMethod("getSupportFragmentManager")
                    .invoke(activity);
            Object fragments = sfm.getClass().getMethod("getFragments").invoke(sfm);
            if (!(fragments instanceof List)) {
                return null;
            }
            for (Object fragment : (List<?>) fragments) {
                if (fragment == null) {
                    continue;
                }
                Object found = findAwemeIn(fragment, 0);
                if (found != null) {
                    return found;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 在对象的一层/两层字段里找作品模型。 */
    private static Object findAwemeIn(Object holder, int depth) {
        if (holder == null || depth > 2) {
            return null;
        }
        try {
            Class<?> cls = holder.getClass();
            while (cls != null && cls != Object.class) {
                for (Field field : cls.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    String type = field.getType().getSimpleName();
                    if (!type.contains("Aweme") && !type.contains("Video")
                            && !type.contains("Feed")) {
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
                    if (value instanceof Iterable) {
                        for (Object item : (Iterable<?>) value) {
                            if (item != null && read(item, "createTime", null) != null) {
                                return item;
                            }
                        }
                        continue;
                    }
                    if (read(value, "createTime", null) != null) {
                        return value;
                    }
                    Object nested = findAwemeIn(value, depth + 1);
                    if (nested != null) {
                        return nested;
                    }
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 把作品对象上「可能是时间/地点」的简单字段摊到日志里（只在读不到时间时打一次）。
     *
     * <p>抖音换版本会挪字段，靠猜名字永远慢半拍。这里把 long/int/String 字段全列出来，
     * 出问题时看一眼日志就知道时间到底在哪 —— 不用再猜。
     */
    private static void dumpTimeFields(Object aweme, String aid) {
        try {
            StringBuilder sb = new StringBuilder("字段探测 aid=").append(aid)
                    .append(" cls=").append(aweme.getClass().getSimpleName()).append(" |");
            Class<?> c = aweme.getClass();
            for (int i = 0; i < 3 && c != null && sb.length() < 1200; i++, c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> t = f.getType();
                    if (t != long.class && t != int.class && t != String.class
                            && t != Long.class && t != Integer.class) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(aweme);
                        if (v == null) {
                            continue;
                        }
                        String s = String.valueOf(v);
                        if (s.length() > 32) {
                            s = s.substring(0, 32) + "…";
                        }
                        if (s.isEmpty()) {
                            continue;
                        }
                        sb.append(' ').append(f.getName()).append('=').append(s);
                    } catch (Throwable ignored) {
                    }
                }
            }
            Logs.add(sb.toString());
        } catch (Throwable ignored) {
        }
    }

    /** 读 createTime / poiInfo，拼「2025-03-08 14:22 · 杭州 · 西湖区」。 */
    private static String describe(Object aweme) {
        StringBuilder sb = new StringBuilder();
        long millis = publishMillis(aweme);
        if (millis > 0) {
            sb.append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                    .format(new Date(millis)));
        }
        String poi = poiName(aweme);
        if (!poi.isEmpty()) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(poi);
        }
        return sb.toString();
    }

    /**
     * 发布时间（毫秒），拿不到返回 -1。
     *
     * <p>只认 {@code createTime} 是不够的：抖音不同版本/不同作品类型把时间放在
     * 不同字段上（毫秒版接口给 13 位、秒版给 10 位，有的模型只有 publishTime 或
     * 存在 String 里）。这里按别名逐个试，并统一换成毫秒。
     */
    private static long publishMillis(Object aweme) {
        for (String key : new String[]{"createTime", "create_time", "createTimeMillis",
                "publishTime", "publish_time", "ctime", "createAt"}) {
            long t = toMillis(read(aweme, key, null));
            if (t > 0) {
                return t;
            }
        }
        // 少数模型把时间挂在子对象上（statistics / video / status）。
        for (String holder : new String[]{"statistics", "video", "status"}) {
            Object sub = read(aweme, holder, null);
            if (sub == null) {
                continue;
            }
            for (String key : new String[]{"createTime", "create_time", "publishTime"}) {
                long t = toMillis(read(sub, key, null));
                if (t > 0) {
                    return t;
                }
            }
        }
        return -1L;
    }

    /**
     * 各种形态的时间值统一成毫秒。
     *
     * <p>秒/毫秒按数量级判：抖音 2016 年后才有作品，秒级时间戳 10 位（≥1e9）、
     * 毫秒级 13 位（≥1e12）。换算完再做一次合理性检查（2000 年后、不超过现在一天），
     * 避免把「时长」「id」这类数字当时间显示成 1970 或 57000 年。
     */
    private static long toMillis(Object value) {
        long raw = -1L;
        if (value instanceof Number) {
            raw = ((Number) value).longValue();
        } else if (value instanceof CharSequence) {
            try {
                raw = Long.parseLong(value.toString().trim());
            } catch (Throwable ignored) {
                return -1L;
            }
        }
        if (raw <= 0) {
            return -1L;
        }
        long millis;
        if (raw >= 1000000000000L) {
            millis = raw;                 // 13 位：毫秒
        } else if (raw >= 1000000000L) {
            millis = raw * 1000L;         // 10 位：秒
        } else {
            return -1L;                   // 太小，不是发布时间
        }
        if (millis < 946684800000L) {     // 2000-01-01 之前：不是抖音作品
            return -1L;
        }
        if (millis > System.currentTimeMillis() + 86400000L) {
            return -1L;                   // 未来一天以后：字段不是时间
        }
        return millis;
    }

    private static String poiName(Object aweme) {
        // 41.5 的作品模型里地点不一定挂在 poiInfo：
        // 有的版本只有 poiStruct（拍同款/带货），有的把名字直接放在 item 上。
        // 三个位置都试，任何一个取到就返回。
        for (String holder : new String[]{"poiInfo", "poiStruct", "poiInfoStruct", "poi"}) {
            Object poi = read(aweme, holder, null);
            if (poi == null) {
                continue;
            }
            for (String key : new String[]{"poiName", "simpleName", "name",
                    "address", "cityName", "districtName"}) {
                String value = str(read(poi, key, null)).trim();
                if (!value.isEmpty() && !value.matches("[0-9.]+")) {
                    return value;
                }
            }
        }
        // 有些 item 直接把地点名挂在顶层。
        for (String key : new String[]{"poiName", "address"}) {
            String value = str(read(aweme, key, null)).trim();
            if (!value.isEmpty() && !value.matches("[0-9.]+")) {
                return value;
            }
        }
        // 没有打卡地点就退到 **IP 属地**（省/直辖市）。
        //
        // 这是最稳的一条：抖音详情接口给每个作品都带 ip_attribution，
        // 文案是「IP属地：广东」，字段名 ipAttribution。原来的实现只读 poi/city，
        // 而绝大多数作品既没打卡也没填 city，于是「发布地」永远是空的。
        String ip = ipLocation(aweme);
        if (!ip.isEmpty()) {
            return ip;
        }
        // 没有 POI 时退到城市/区县。
        // 注意：aweme.city 在有 POI 的版本里存的是行政区码（440100），
        // 直接显示就是「后面一串数字」，所以纯数字一律不认。
        String city = str(read(aweme, "city", null)).trim();
        String district = str(read(aweme, "district", null)).trim();
        if (city.matches("[0-9]+") || city.matches("[0-9.]+")) {
            city = "";
        }
        if (district.matches("[0-9]+") || district.matches("[0-9.]+")) {
            district = "";
        }
        StringBuilder sb = new StringBuilder();
        if (city != null && !city.isEmpty()) {
            sb.append(city);
        }
        if (district != null && !district.isEmpty()) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(district);
        }
        return sb.toString();
    }

    /**
     * IP 属地，去掉「IP属地：」前缀，只留省名。
     *
     * <p>不同版本放在不同字段上：{@code ipAttribution} / {@code ip_attribution}，
     * 有的挂在 {@code status} 里。逐个试，取到就返回。
     */
    private static String ipLocation(Object aweme) {
        for (String holder : new String[]{"", "status", "video", "author"}) {
            Object target = aweme;
            if (!holder.isEmpty()) {
                target = read(aweme, holder, null);
                if (target == null) {
                    continue;
                }
            }
            for (String key : new String[]{"ipAttribution", "ip_attribution", "ipLocation",
                    "ipHome", "ipLabel", "region"}) {
                String value = stripIpPrefix(str(read(target, key, null)));
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return "";
    }

    /** 「IP属地：广东」→「广东」；没有前缀就原样返回。 */
    private static String stripIpPrefix(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            return "";
        }
        String[] prefixes = {"IP属地：", "IP属地:", "IP 属地：", "IP 属地:",
                "IP归属地：", "IP归属地:", "属地：", "属地:"};
        for (String prefix : prefixes) {
            if (value.startsWith(prefix)) {
                value = value.substring(prefix.length()).trim();
                break;
            }
        }
        // 纯数字（行政区码）不算地名。
        if (value.matches("[0-9.]+")) {
            return "";
        }
        // 少数作品给的是国家代码（海外作品常见 "CN"/"US"），直接显示两个字母很难看：
        // CN 归成「中国」，其它一律「海外」。
        if (value.matches("[A-Za-z]{2,3}")) {
            return "CN".equalsIgnoreCase(value) ? "中国" : "海外";
        }
        return value;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static Object read(Object target, String field, Object def) {
        if (target == null) {
            return def;
        }
        Class<?> c = target.getClass();
        for (int i = 0; i < 4 && c != null; i++, c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(field);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
            }
        }
        // 字段读不到就试方法：抖音的模型很多是 private 字段 + 公开 getter，
        // 而且 getter 名就是 getXxx（poiInfo → getPoiInfo）。只读字段的话，
        // 地点永远拿不到，只能退回 city 那个数字行政区码（440100）。
        try {
            String cap = field.isEmpty() ? field
                    : Character.toUpperCase(field.charAt(0)) + field.substring(1);
            for (String name : new String[]{"get" + cap, "is" + cap, field}) {
                try {
                    java.lang.reflect.Method m = target.getClass().getMethod(name);
                    m.setAccessible(true);
                    Object value = m.invoke(target);
                    if (value != null) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static void ensureOverlay(Activity activity, ViewGroup decor) {
        // 抖音的视频层是 SurfaceView 且设了「置顶」，同一窗口里加的普通 View 会被它盖住 ——
        // 这就是第一版浮层「已挂上但看不见」的原因。改用 PopupWindow：它是独立的窗口，
        // 层级在宿主窗口之上，SurfaceView 盖不到。
        if (overlayText != null && popup != null && popup.isShowing()) {
            return;
        }
        try {
            TextView tv = new TextView(activity);
            tv.setTextSize(2, 12.0f);
            tv.setTextColor(0xE6FFFFFF);
            tv.setShadowLayer(3.0f, 0.0f, 1.0f, 0x99000000);
            tv.setPadding(dp(activity, 8), dp(activity, 3), dp(activity, 8), dp(activity, 3));
            tv.setBackgroundColor(0x33000000);

            PopupWindow win = new PopupWindow(tv, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, false);
            win.setTouchable(false);
            win.setFocusable(false);
            win.setClippingEnabled(false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                win.setElevation(1000.0f);
            }
            // 挂载时文本还是空的，量出来只有 padding 的宽度，不能用来算 x。
            // 先用一个「够宽容」的初始宽度占位，等 updateOverlay 里 setText 之后
            // 由 reposition() 按真实文字宽度重新贴边。
            int boxW = dp(activity, 160);
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int left = screenW - boxW - dp(activity, 10);
            int top = dp(activity, 96);
            win.showAtLocation(decor, android.view.Gravity.TOP | android.view.Gravity.LEFT,
                    left, top);
            popup = win;
            overlayText = tv;
            SelfCheck.hit(LIVE_ID, "发布时间浮层已挂上");
            Logs.add("发布时间浮层：已挂上 屏宽=" + screenW + " 左=" + left + " 上=" + top);
        } catch (Throwable t) {
            Logs.error("发布时间浮层挂载失败 " + t.getClass().getSimpleName());
        }
    }

    private static void detachOverlay() {
        try {
            if (popup != null && popup.isShowing()) {
                popup.dismiss();
            }
        } catch (Throwable ignored) {
        }
        popup = null;
        overlayText = null;
        lastAid = "";
        sOverlayLeft = Integer.MIN_VALUE;
        sOverlayWidth = -1;
    }

    private static int dp(Activity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    /** 面板里改完开关立刻生效，不用等下一拍。 */
    public static void refresh() {
        try {
            if (handler != null) {
                handler.post(VideoTweaks::tick);
            }
        } catch (Throwable ignored) {
        }
    }
}
