package com.doudi.module.hook;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.doudi.module.Config;
import com.doudi.module.DouDiModule;
import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.io.File;
import java.io.FileWriter;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 余额覆盖层。
 *
 * 为什么必须走「自己画」这条路（这是整个功能最关键的一处工程判断）：
 * 抖音钱包页是 Lynx 动态化模板，实测拿到三条硬证据：
 *   1. 整页只有 2 个 TextView，且都在 RiskHintView 里（跟余额无关）；
 *   2. Canvas / BaseCanvas / RecordingCanvas 上的 drawText 全部挂接成功，
 *      但余额那串数字一条都没命中（只能抓到零星的广告文案）——
 *      说明它由 Lynx 的 native 渲染层直接画到 GPU，Java 侧没有可改造的入口；
 *   3. AndroidText 的父类是 AndroidView，**根本不是 TextView**，
 *      所以 TextView#setText 这条路从原理上也通不了。
 *
 * 所以只能用「盖一层自己的数字」这种最朴素、但一定有效的办法。
 *
 * 位置怎么定（这是本类最核心的设计，也是踩坑最多的地方）：
 *   早期版本按截图量出来的固定比例算坐标 —— 换机型、换分辨率、页面小改版就全错，
 *   而且下拉刷新时会和真实数字脱节。这条路不可持续。
 *
 *   现在改成**运行时自动定位**：
 *     1. 用 PixelCopy 把滚动容器当前显示的内容截成一张位图；
 *     2. 在蓝色卡片里扫描「白色、成片、有足够高度」的像素块，找到那串大数字；
 *     3. 得到它在内容坐标系里的精确矩形，缓存下来；
 *     4. 之后每帧都按这个矩形涂掉原数字、写上伪金额。
 *
 *   因为绘制挂在滚动容器自己的 dispatchDraw 里，canvas 原点就是内容原点，
 *   所以页面怎么滚、下拉怎么回弹，数字都天然跟着内容走，不需要手工算 scrollY。
 */
public final class BalanceOverlay {

    private static final String TAG = "DouDi/Overlay";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 当前承载绘制的滚动容器实例。 */
    private static volatile View targetScroll;

    /**
     * 产生当前 anchor 的那个容器。
     *
     * <p>anchor 是「相对某个容器的坐标」，换容器就得重新定位，
     * 否则同一个 anchor 在整页画布上会整体上移一个标题栏高度。
     * 这里单独记一份，绘制时用它算偏移，避免用 targetScroll 猜。
     */
    private static volatile View anchorOwner;

    /** 当前钱包页的 Activity，PixelCopy 需要它的 Window。 */
    private static volatile Activity hostActivity;

    /** 当前页面的 LynxView。 */
    private static volatile View targetLynx;

    /** 已经挂过 dispatchDraw 的类，避免重复 hook 造成叠层。 */
    private static final Set<String> HOOKED = ConcurrentHashMap.newKeySet();

    /** 兜底用的 DecorView 覆盖层（找不到滚动容器时才会用）。 */
    private static volatile FallbackView fallback;

    /** 自动定位出来的数字矩形（内容坐标）。定位失败时为 null。 */
    private static volatile Rect anchor;

    /** 同一串数字的「窗口坐标」版本：整页覆盖层直接用它画，免去偏移换算。 */
    private static volatile Rect anchorWindow;

    /** 定位那一刻的 scrollY：整页层固定在窗口上，滚动时要按差量跟随。 */
    private static volatile int anchorScrollY;

    /** 连续定位失败次数：超过 3 次就按已知布局兜底一个矩形，保证能显示。 */
    private static volatile int locateFails;

    /** 数字的底色（从截图里直接采样，不写死）。 */
    private static volatile int anchorBg = 0xFF4478FD;

    /**
     * 数字正上方 / 正下方的卡片底色。
     *
     * <p>钱包卡片是**竖向渐变**的蓝，用「卡片众数色」这一种颜色去涂，边缘必然对不上，
     * 视觉上就是数字底下多了一块浅色方块（用户原话：多了个灰色的，之前没有）。
     * 采上下两点、涂抹时做竖向渐变，过渡就消失了。
     */
    private static volatile int anchorBgTop = 0xFF4478FD;
    private static volatile int anchorBgBottom = 0xFF4478FD;

    /** 定位是否正在进行，避免并发截图。 */
    private static final AtomicBoolean LOCATING = new AtomicBoolean(false);
    /** 本轮定位开始时间，用于超时解锁（PixelCopy 可能不回调）。 */
    private static volatile long locatingAt;

    /** 主路径（dispatchDraw）最后一次绘制的时间，用来让整页层让路。 */
    private static volatile long lastDrawAt;
    private static volatile long lastScrollLog;

    /** 已经定位成功过，就不必反复扫。 */
    private static volatile boolean located = false;

    /**
     * 上一次定位成功的锚点，跨页面保留。
     *
     * 每次进钱包页都要重新截图定位（几百毫秒），这段时间里 Lynx 画的真实数字是暴露的，
     * 定位完成后才被涂掉 —— 这就是「总资产跳变」。留一份锚点，下次进页面先用它顶上，
     * 首帧就能盖住，不再等截图。截图定位成功后会用新结果覆盖。
     */
    private static volatile Rect cachedAnchor;

    private static volatile int cachedBg = 0xFF4478FD;

    private static volatile int cachedBgTop = 0xFF4478FD;
    private static volatile int cachedBgBottom = 0xFF4478FD;

    /** 首屏遮罩：没有任何可用锚点时先把内容区挡住，等定位完成再淡出。 */
    private static volatile ShieldView shield;

    /** 缓存底色对应的系统明暗模式：true = 深色。切换深浅色后底色不能沿用。 */
    private static volatile boolean cachedNight = false;

    /** 底色重采的并发锁与时间戳（PixelCopy 可能不回调，带超时解锁）。 */
    private static final AtomicBoolean RESAMPLING = new AtomicBoolean(false);
    private static volatile long resamplingAt;
    private static volatile long lastResampleAt;

    private static final AtomicBoolean SAID = new AtomicBoolean(false);

    private BalanceOverlay() {
    }

    public static void attach(Activity activity) {
        if (activity == null) {
            return;
        }
        View decor;
        try {
            if (activity.getWindow() == null) {
                return;
            }
            decor = activity.getWindow().getDecorView();
        } catch (Throwable t) {
            return;
        }
        boolean sameActivity = hostActivity == activity;
        hostActivity = activity;

        // 同一页反复 attach（onResume 后会连打七次）时不要重开一轮定位，
        // 否则并发截图既浪费又容易把锚点挪错。
        if (targetScroll != null && located && sameActivity) {
            // 但底色要按当前画面重采一次：系统切换深浅色后页面底色会变，
            // 一直沿用旧颜色就会在深色卡片上留下一块亮蓝色块。
            scheduleResample();
            invalidateScroll();
            return;
        }

        // 有缓存锚点就立刻用上：Lynx 首帧已经在画真实数字，等截图定位必然露几帧。
        boolean night = isNight(activity);
        if (anchor == null && cachedAnchor != null && sameScreen(activity)) {
            anchor = new Rect(cachedAnchor);
            if (cachedNight == night) {
                anchorBg = cachedBg;
                anchorBgTop = cachedBgTop;
                anchorBgBottom = cachedBgBottom;
            } else {
                // 明暗模式切换过：锚点位置能沿用，但底色不能沿用，
                // 先用当前模式的卡片默认色顶一下，紧接着重采真实底色。
                int fallback = defaultCardColor(night);
                anchorBg = fallback;
                anchorBgTop = fallback;
                anchorBgBottom = fallback;
            }
            located = true;
        }
        // 没有任何锚点可用时，先把整页遮住，别让真实数字先露出来再被改掉。
        if (anchor == null && !shieldUsed) {
            shieldUsed = true;
            showShield(activity);
        }

        View lynx = findLynxView(decor, 0);
        if (lynx == null) {
            // 极速版的钱包页不是 Lynx（整页是原生 View / H5 容器），
            // 找不到 LynxView 就直接放弃 —— 这正是「极速版一直没反应」的原因。
            // 这里退化到原生路径：找页面里的滚动容器当锚，再用整页覆盖层画。
            dbg("attach 未找到 LynxView → 原生兜底");
            attachNative(activity, decor);
            return;
        }
        targetLynx = lynx;

        View scroll = findScrollView(lynx, 0);
        if (scroll != null) {
            targetScroll = scroll;
            hookDispatchDraw(scroll.getClass());
            dbg("attach scroll=" + scroll.getWidth() + "x" + scroll.getHeight()
                    + " lynx=" + lynx.getWidth() + "x" + lynx.getHeight());
            Logs.add("余额覆盖层：挂在 " + simple(scroll.getClass().getName()));
            startTicker();
            scheduleResample();
            return;
        }

        dbg("attach 找不到 ScrollView，用整页兜底");
        targetScroll = null;
        attachFallback(activity);
        Logs.add("余额覆盖层：未找到滚动容器，使用整页画布");
        startTicker();
        scheduleResample();
    }

    /** 系统是否处于深色模式。 */
    private static boolean isNight(Activity activity) {
        try {
            if (activity == null) {
                return false;
            }
            int mode = activity.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 卡片底色的保守默认值（仅在还没来得及重采时顶一帧用）。
     * 浅色模式实测 #4478FD；深色模式实测 #2A60EB，写死浅色那个会在深色卡片上留下一块亮蓝。
     */
    private static int defaultCardColor(boolean night) {
        return night ? 0xFF2A60EB : 0xFF4478FD;
    }

    /** 缓存锚点只在同一块屏幕尺寸上复用，换分辨率就得重新定位。 */
    private static int cachedW = 0;
    private static int cachedH = 0;

    private static boolean sameScreen(Activity activity) {
        try {
            android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            return cachedW > 0 && cachedW == dm.widthPixels && cachedH == dm.heightPixels;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void detach() {
        targetScroll = null;
        targetLynx = null;
        hostActivity = null;
        located = false;
        anchor = null;
        shieldUsed = false;
        hideShield();
        removeFallback();
    }

    /** 摘掉整页覆盖层：后来找到了 ScrollView 就必须摘，否则两套坐标会同时画。 */
    private static void removeFallback() {
        FallbackView view = fallback;
        fallback = null;
        if (view != null) {
            try {
                ViewGroup parent = (ViewGroup) view.getParent();
                if (parent != null) {
                    parent.removeView(view);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static void refresh() {
        SAID.set(false);
        // 重画时优先复用旧锚点，不要先清空 —— 清了就有一帧真实值。
        anchor = cachedAnchor != null ? new Rect(cachedAnchor) : null;
        boolean night = isNight(hostActivity);
        if (cachedNight == night) {
            anchorBg = cachedBg;
            anchorBgTop = cachedBgTop;
            anchorBgBottom = cachedBgBottom;
        } else {
            int fallback = defaultCardColor(night);
            anchorBg = fallback;
            anchorBgTop = fallback;
            anchorBgBottom = fallback;
        }
        located = anchor != null;
        invalidateScroll();
        FallbackView view = fallback;
        if (view != null) {
            view.invalidate();
        }
        startTicker();
        scheduleResample();
    }

    /**
     * Lynx 排版是异步的，头几秒会反复重建视图。
     * 这里定时重绘并重新定位，直到成功定位到数字为止。
     */
    private static void startTicker() {
        for (long delay : new long[]{0, 150, 350, 700, 1200, 2000, 3000, 4500, 6500}) {
            MAIN.postDelayed(BalanceOverlay::resync, delay);
        }
    }

    private static void resync() {
        View lynx = targetLynx;
        if (lynx != null) {
            // 只在还没挂容器时才换：findScrollView 每次返回的实例可能不同，
            // 一换 targetScroll，dispatchDraw 里「this == targetScroll」就不成立，
            // 结果就是定位成功、却一个像素都不画。
            View scroll = findScrollView(lynx, 0);
            if (scroll != null && targetScroll == null) {
                targetScroll = scroll;
                hookDispatchDraw(scroll.getClass());
            }
        }
        // 定位锁超时保护：PixelCopy 在某些窗口上不会回调，
        // 那样 LOCATING 会一直是 true，后面所有 locate() 全被挡住 ——
        // 表现就是「第一次没定到，之后再也不画」。
        if (LOCATING.get() && System.currentTimeMillis() - locatingAt > 3000L) {
            LOCATING.set(false);
            dbg("定位超时，强制解锁重试");
        }
        if (!located && anchor == null) {
            locate();
            // 连试几次都定不到（极速版页面结构特殊、截图偶尔拿不到），
            // 就按钱包卡片的已知比例兜一个矩形：宁可位置差几像素，也不能不显示。
            if (!located && ++locateFails >= 3 && anchor == null) {
                anchor = fallbackRect();
                if (anchor != null) {
                    located = true;
                    View sc = targetScroll;
                    if (sc != null) {
                        try {
                            int[] wl = new int[2];
                            sc.getLocationInWindow(wl);
                            Rect win = new Rect(anchor);
                            win.offset(wl[0], wl[1]);
                            anchorWindow = win;
                            anchorScrollY = sc.getScrollY();
                        } catch (Throwable ignored) {
                        }
                    }
                    dbg("定位兜底：用固定比例 " + anchor.left + "," + anchor.top
                            + " " + anchor.width() + "x" + anchor.height());
                    Logs.add("余额覆盖层：改用固定位置兜底");
                }
            }
        }
        invalidateScroll();
        FallbackView view = fallback;
        if (view != null) {
            view.invalidate();
        }
    }

    private static void invalidateScroll() {
        View view = targetScroll;
        if (view != null) {
            view.invalidate();
        }
    }

    // ---------------- 自动定位：从真实画面里找出那串数字 ----------------

    /**
     * 截取滚动容器当前显示的内容，扫描出余额数字的矩形。
     *
     * 判定条件（三条同时满足才认为是余额）：
     *   1. 像素接近纯白（R/G/B 都 > 230）—— 卡片上的数字是白的；
     *   2. 像素落在蓝色卡片区域里（B 明显大于 R）—— 排除页面其它白色文字；
     *   3. 这一行白点数量够多、且纵向连成一片高度 ≥ 40px —— 排除小号标签文字。
     *
     * 用内容坐标保存结果：向左/上偏移掉滚动容器在屏幕上的位置。
     */
    private static void locate() {
        View scroll = targetScroll;
        Activity activity = hostActivity;
        if (scroll == null || activity == null || !LOCATING.compareAndSet(false, true)) {
            return;
        }
        locatingAt = System.currentTimeMillis();
        Bitmap bitmap = null;
        try {
            int width = scroll.getWidth();
            int height = scroll.getHeight();
            if (width <= 0 || height <= 0) {
                LOCATING.set(false);
                return;
            }
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            final Bitmap target = bitmap;
            // PixelCopy 没有 request(View, ...) 这个重载（只有 SurfaceView / Surface / Window），
            // 所以先用 Window 把整块区域截下来：srcRect 用的就是滚动容器在窗口里的位置。
            final int[] loc = new int[2];
            scroll.getLocationInWindow(loc);
            Rect srcRect = new Rect(loc[0], loc[1], loc[0] + width, loc[1] + height);
            MAIN.postDelayed(() -> {
                try {
                    PixelCopy.request(activity.getWindow(), srcRect, target,
                            new PixelCopy.OnPixelCopyFinishedListener() {
                                @Override
                                public void onPixelCopyFinished(int result) {
                                    try {
                                        if (result == PixelCopy.SUCCESS) {
                                            Rect found = scan(target);
                                            if (found != null) {
                                                // 先采数字上下两侧的底色，后面涂抹要用；
                                                // 这里必须用「视口坐标」的 found，还没 offset。
                                                sampleEdges(target, found);
                                                // 位图坐标是「视口坐标」，draw() 用「内容坐标」，
                                                // 把当前滚动量加回去。
                                                int scrollY = 0;
                                                try {
                                                    scrollY = scroll.getScrollY();
                                                } catch (Throwable ignored) {
                                                }
                                                found.offset(0, scrollY);
                                                Rect old = anchor;
                                                // 画面上可能是我们自己写的伪金额（比真实值宽），
                                                // 位置和字高仍是可靠的，宽度沿用上一次的真实宽度，
                                                // 否则涂抹区会一轮比一轮宽。
                                                if (old != null
                                                        && Math.abs(found.left - old.left) <= 8
                                                        && Math.abs(found.height() - old.height()) <= 8) {
                                                    found.right = found.left + old.width();
                                                }
                                                anchor = found;
                                                anchorOwner = scroll;
                                                try {
                                                    int[] wl = new int[2];
                                                    scroll.getLocationInWindow(wl);
                                                    Rect win = new Rect(found);
                                                    win.offset(wl[0], wl[1]);
                                                    anchorWindow = win;
                                                    anchorScrollY = scroll.getScrollY();
                                                } catch (Throwable ignored) {
                                                }
                                                located = true;
                                                cachedAnchor = new Rect(found);
                                                cachedBg = anchorBg;
                                                cachedBgTop = anchorBgTop;
                                                cachedBgBottom = anchorBgBottom;
                                                cachedNight = isNight(activity);
                                                scheduleResample();
                                                try {
                                                    android.util.DisplayMetrics dm =
                                                            activity.getResources().getDisplayMetrics();
                                                    cachedW = dm.widthPixels;
                                                    cachedH = dm.heightPixels;
                                                } catch (Throwable ignored) {
                                                }
                                                hideShield();
                                                dbg("定位成功 " + found.left + "," + found.top
                                                        + " " + found.width() + "x" + found.height()
                                                        + " bg=" + Integer.toHexString(anchorBg));
                                                Logs.add("余额覆盖层：定位到数字 "
                                                        + found.left + "," + found.top
                                                        + " " + found.width() + "x" + found.height()
                                                        + "（scrollY=" + scrollY + "）");
                                            } else if (anchor == null) {
                                                dbg("扫描未命中（回到 null）");
                                                Logs.add("余额覆盖层：画面里没找到数字，稍后重试");
                                            }
                                        }
                                    } finally {
                                        finishLocating(target);
                                    }
                                }
                            }, MAIN);
                } catch (Throwable t) {
                    finishLocating(target);
                }
            }, 80);
        } catch (Throwable t) {
            finishLocating(bitmap);
        }
    }

    /** 收尾：回收位图、重绘一次。 */
    private static void finishLocating(Bitmap bitmap) {
        recycle(bitmap);
        LOCATING.set(false);
        invalidateScroll();
    }

    private static void recycle(Bitmap bitmap) {
        try {
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 在一张「滚动容器内容」的位图里找出余额数字。
     *
     * 分两步：
     *   1. 先圈出蓝色卡片（总资产卡）的纵向范围；
     *   2. 只在卡片里找白色、成片、高度 45-150px 的像素块。
     *
     * 为什么要先圈卡片：页面顶部、底部都是浅色背景，白色像素满地都是，
     * 全图直接找白字会把「返回」图标之类的误认成余额。
     *
     * 高度阈值 45-150 的依据：余额是卡片里字号最大的那串数字（实测 71px），
     * 而「总资产(元)」标签、「钻石/金币」这些只有 30px 上下，能自然排除。
     */
    private static Rect scan(Bitmap bitmap) {
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        if (w < 100 || h < 100) {
            return null;
        }
        int limitX = Math.round(w * 0.55f);

        // ---- 第一步：找蓝色卡片的纵向范围 ----
        int cardTop = -1;
        int cardBottom = -1;
        int startY = 0;
        for (int y = startY; y < h; y++) {
            int blue = 0;
            for (int x = 0; x < limitX; x += 2) {
                int c = bitmap.getPixel(x, y);
                int r = (c >> 16) & 0xFF;
                int b = c & 0xFF;
                // 浅色卡片 #4478FD 和深色卡片 #2A60EB 都是蓝主导，但深色的亮度低得多；
                // 阈值放宽到 b>110 才能同时认出来，否则深色模式会定位失败退回亮蓝兜底。
                if (b > 110 && b - r > 40) {
                    blue++;
                }
            }
            boolean isBlueRow = blue * 2 > limitX / 2 * 0.6f;
            if (isBlueRow) {
                if (cardTop < 0) {
                    cardTop = y;
                }
                cardBottom = y;
            } else if (cardTop >= 0 && y - cardBottom > 30) {
                break;
            }
        }
        if (cardTop < 0 || cardBottom - cardTop < 60) {
            return null;
        }

        // 卡片底色：在卡片内取出现次数最多的颜色。
        // 原来固定采 (0.78w, 卡片中间) 这一个点，正好撞上「您有现金待领取」的白字时，
        // 涂改区就会变成一块白 —— 众数不受个别文字干扰。
        try {
            java.util.HashMap<Integer, Integer> hist = new java.util.HashMap<>();
            int best = defaultCardColor(isNight(hostActivity));
            int bestCount = 0;
            for (int y = cardTop + 8; y < cardBottom - 8; y += 12) {
                for (int x = 8; x < limitX; x += 12) {
                    int c = bitmap.getPixel(x, y) | 0xFF000000;
                    int key = (((c >> 16) & 0xF8) << 16) | (((c >> 8) & 0xF8) << 8) | (c & 0xF8);
                    Integer n = hist.get(key);
                    int count = n == null ? 1 : n + 1;
                    hist.put(key, count);
                    if (count > bestCount) {
                        bestCount = count;
                        best = c;
                    }
                }
            }
            anchorBg = best;
        } catch (Throwable ignored) {
        }

        // ---- 第二步：先锚定「总资产(元)」标签，再取它正下方的数字 ----
        //
        // 为什么必须这样：这个页面顶部标题栏和卡片是同一块蓝色，标题「**光的钱包」
        // 也是白色大字（实测高 58、宽 183），跟余额（高 72、宽 181）几乎同量级。
        // 只按「蓝底 + 白字 + 高度」找，锚点会一直在标题和余额之间来回跳
        // （日志里 179 → 99 → 98 → 97 就是这么来的），看着就是数字乱跑、不跟随。
        // 加一条「必须在标签下方 4~34px」的硬约束，标题再像也不可能落进去。
        int runTop = -1;
        int runLeft = Integer.MAX_VALUE;
        int runRight = 0;
        int bestHeight = 0;
        int labelBottom = -1;
        for (int y = cardTop; y <= cardBottom; y++) {
            int white = 0;
            int minX = Integer.MAX_VALUE;
            int maxX = 0;
            for (int x = 0; x < limitX; x++) {
                int c = bitmap.getPixel(x, y);
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r > 230 && g > 230 && b > 230) {
                    white++;
                    if (x < minX) {
                        minX = x;
                    }
                    if (x > maxX) {
                        maxX = x;
                    }
                }
            }
            // 一行里白点够多才算「数字笔画」；小号标签每行只有稀稀拉拉几个点。
            if (white >= 6) {
                if (runTop < 0) {
                    runTop = y;
                }
                if (minX < runLeft) {
                    runLeft = minX;
                }
                if (maxX > runRight) {
                    runRight = maxX;
                }
            } else if (runTop >= 0) {
                int runHeight = y - runTop;
                int runWidth = runRight - runLeft;
                if (runHeight > bestHeight) {
                    bestHeight = runHeight;
                }
                // 顶部标题已在起点被排除，这里第一个 45~150 的白块就是余额
                if (runHeight >= 45 && runHeight <= 150 && runRight > runLeft) {
                    dbg("命中余额 " + runLeft + "," + runTop + " "
                            + runWidth + "x" + runHeight);
                    return new Rect(runLeft, runTop, runRight, y);
                }
                runTop = -1;
                runLeft = Integer.MAX_VALUE;
                runRight = 0;
            }
        }
        dbg("scan 未命中：卡片 " + cardTop + "-" + cardBottom
                + "（高 " + (cardBottom - cardTop) + "），最大白块高 " + bestHeight
                + "，位图 " + bitmap.getWidth() + "x" + bitmap.getHeight());
        Logs.add("余额扫描：卡片 " + cardTop + "-" + cardBottom
                + "（高 " + (cardBottom - cardTop) + "），最大白块高 " + bestHeight);
        return null;
    }

    // ---------------- 底色重采：跟随系统深浅色 ----------------

    /**
     * 排一次底色重采（节流 700ms）。
     *
     * <p>卡片底色会随系统深浅色切换（浅色 #4478FD / 深色 #2A60EB），
     * 只靠定位时采一次、再跨页面缓存，切到深色后就会把浅色模式的亮蓝涂到深色卡片上 ——
     * 就是用户看到的那块蓝色方块。所以每次进页面 / 复用缓存锚点都按当前画面重采。
     */
    private static void scheduleResample() {
        if (targetScroll == null) {
            // 滚动容器还没就绪：不占节流时间戳，等下一次 attach 成功后再排
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastResampleAt < 700L) {
            return;
        }
        lastResampleAt = now;
        MAIN.postDelayed(BalanceOverlay::resampleBg, 120);
    }

    private static void resampleBg() {
        if (RESAMPLING.get() && System.currentTimeMillis() - resamplingAt > 2500L) {
            RESAMPLING.set(false);
        }
        View scroll = targetScroll;
        Activity activity = hostActivity;
        Rect box = anchor;
        if (scroll == null || activity == null || box == null || LOCATING.get()) {
            return;
        }
        if (!RESAMPLING.compareAndSet(false, true)) {
            return;
        }
        resamplingAt = System.currentTimeMillis();
        Bitmap bitmap = null;
        try {
            int width = scroll.getWidth();
            int height = scroll.getHeight();
            if (width <= 0 || height <= 0) {
                RESAMPLING.set(false);
                return;
            }
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            final Bitmap target = bitmap;
            final int[] loc = new int[2];
            scroll.getLocationInWindow(loc);
            final Rect viewBox = new Rect(box);
            try {
                viewBox.offset(0, -scroll.getScrollY());
            } catch (Throwable ignored) {
            }
            Rect srcRect = new Rect(loc[0], loc[1], loc[0] + width, loc[1] + height);
            MAIN.postDelayed(() -> {
                try {
                    PixelCopy.request(activity.getWindow(), srcRect, target,
                            new PixelCopy.OnPixelCopyFinishedListener() {
                                @Override
                                public void onPixelCopyFinished(int result) {
                                    try {
                                        if (result == PixelCopy.SUCCESS) {
                                            sampleAround(target, viewBox);
                                        }
                                    } finally {
                                        recycle(target);
                                        RESAMPLING.set(false);
                                        invalidateScroll();
                                    }
                                }
                            }, MAIN);
                } catch (Throwable t) {
                    recycle(target);
                    RESAMPLING.set(false);
                }
            }, 60);
        } catch (Throwable t) {
            recycle(bitmap);
            RESAMPLING.set(false);
        }
    }

    /**
     * 在数字矩形的上/下/左/右各采一圈像素，投票取众数当底色。
     *
     * <p>为什么不只采一个点：数字旁边可能压着小字或图标，单点撞上就是一块白。
     * 多点投票既不怕个别脏点，又能同时得到「上方 / 下方」两个色值。
     */
    private static void sampleAround(Bitmap bitmap, Rect box) {
        if (bitmap == null || box == null || box.width() <= 0 || box.height() <= 0) {
            return;
        }
        java.util.HashMap<Integer, Integer> all = new java.util.HashMap<>();
        java.util.HashMap<Integer, Integer> up = new java.util.HashMap<>();
        java.util.HashMap<Integer, Integer> down = new java.util.HashMap<>();
        java.util.HashMap<Integer, Integer> colorOf = new java.util.HashMap<>();
        int stepX = Math.max(4, box.width() / 10);
        for (int x = box.left; x <= box.right; x += stepX) {
            vote(bitmap, x, box.top - 8, up, all, colorOf);
            vote(bitmap, x, box.top - 14, up, all, colorOf);
            vote(bitmap, x, box.bottom + 8, down, all, colorOf);
            vote(bitmap, x, box.bottom + 14, down, all, colorOf);
        }
        int stepY = Math.max(4, box.height() / 8);
        for (int y = box.top; y <= box.bottom; y += stepY) {
            vote(bitmap, box.left - 10, y, null, all, colorOf);
            vote(bitmap, box.right + 12, y, null, all, colorOf);
            vote(bitmap, box.right + 24, y, null, all, colorOf);
        }
        int best = modeOf(all, colorOf, 0);
        if (best == 0) {
            return;
        }
        int top = modeOf(up, colorOf, best);
        int bottom = modeOf(down, colorOf, best);
        if (!nearColor(top, best)) {
            top = best;
        }
        if (!nearColor(bottom, best)) {
            bottom = best;
        }
        boolean changed = anchorBg != best;
        anchorBg = best;
        anchorBgTop = top;
        anchorBgBottom = bottom;
        cachedBg = best;
        cachedBgTop = top;
        cachedBgBottom = bottom;
        Activity a = hostActivity;
        if (a != null) {
            cachedNight = isNight(a);
        }
        Logs.trace("余额覆盖层：重采底色 #" + Integer.toHexString(best)
                + "（上 #" + Integer.toHexString(top) + " 下 #" + Integer.toHexString(bottom) + "）");
        if (changed) {
            dbg("底色更新 #" + Integer.toHexString(best) + "（night=" + cachedNight + "）");
        }
    }

    private static void vote(Bitmap bitmap, int x, int y,
                             java.util.Map<Integer, Integer> group,
                             java.util.Map<Integer, Integer> all,
                             java.util.Map<Integer, Integer> colorOf) {
        if (x < 0 || y < 0 || x >= bitmap.getWidth() || y >= bitmap.getHeight()) {
            return;
        }
        int c = bitmap.getPixel(x, y);
        if ((c >>> 24) == 0) {
            return;
        }
        int r = (c >> 16) & 0xFF;
        int g = (c >> 8) & 0xFF;
        int b = c & 0xFF;
        if (r > 225 && g > 225 && b > 225) {
            return; // 白字 / 高光不算底色
        }
        int key = (((c >> 16) & 0xF8) << 16) | (((c >> 8) & 0xF8) << 8) | (c & 0xF8);
        if (!colorOf.containsKey(key)) {
            colorOf.put(key, c | 0xFF000000);
        }
        bump(all, key);
        if (group != null) {
            bump(group, key);
        }
    }

    private static void bump(java.util.Map<Integer, Integer> map, int key) {
        Integer n = map.get(key);
        map.put(key, n == null ? 1 : n + 1);
    }

    private static int modeOf(java.util.Map<Integer, Integer> map,
                              java.util.Map<Integer, Integer> colorOf, int fallback) {
        int bestKey = -1;
        int bestCount = 0;
        for (java.util.Map.Entry<Integer, Integer> e : map.entrySet()) {
            if (e.getValue() > bestCount) {
                bestCount = e.getValue();
                bestKey = e.getKey();
            }
        }
        if (bestKey < 0) {
            return fallback;
        }
        Integer c = colorOf.get(bestKey);
        return c == null ? fallback : c;
    }

    /** 两个颜色是否接近（每通道差不超过 40）：用来过滤采到异常色的上/下色。 */
    private static boolean nearColor(int a, int b) {
        return Math.abs(Color.red(a) - Color.red(b)) <= 40
                && Math.abs(Color.green(a) - Color.green(b)) <= 40
                && Math.abs(Color.blue(a) - Color.blue(b)) <= 40;
    }

    // ---------------- 核心：挂滚动容器的 dispatchDraw ----------------

    private static void hookDispatchDraw(Class<?> clazz) {
        String name = clazz.getName();
        if (!HOOKED.add(name)) {
            return;
        }
        try {
            Method method = clazz.getDeclaredMethod("dispatchDraw", Canvas.class);
            method.setAccessible(true);
            DouDiModule.get().hook(method).intercept(chain -> {
                // 先让 Lynx 把内容正常画完，再把伪金额盖上去。
                Object result = chain.proceed();
                try {
                    // 不再要求「就是这个实例」：极速版的钱包页里 Lynx 会重建
                    // AndroidScrollView，targetScroll 指向的实例可能已经不重绘了，
                    // 而真正在画的是新实例 —— 之前的表现就是「定位成功、画面不动」。
                    // 现在凡是挂在 Lynx 滚动容器上的 dispatchDraw 都尝试画一次，
                    // anchor 只会在钱包页产生，别的页面 anchor 为 null 自然不画。
                    View self = (View) chain.getThisObject();
                    if (self == targetScroll) {
                        draw(chain.getArg(0), self);
                    }
                    watchScroll(self);
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("余额覆盖层：已挂 " + simple(name) + "#dispatchDraw");
        } catch (Throwable t) {
            Logs.error("余额覆盖层挂载失败 " + simple(name) + " " + t.getClass().getSimpleName());
        }
    }

    /** 上一次看到的滚动量，用来判断「滚动停下来了」。 */
    private static volatile int lastScrollY = Integer.MIN_VALUE;

    /** 最近一次滚动的时间：滚动中直接不画，避免数字和内容抢帧看着“乱动”。 */
    private static volatile long sLastMoveAt;

    /** 滚动停止多久之后重新定位（ms）。 */
    private static final long RELOCATE_IDLE = 500L;

    private static final Runnable RELOCATE = () -> {
        located = false;
        locate();
        invalidateScroll();
    };

    /**
     * 盯着滚动量：一旦停下来，就重新截图定位。
     *
     * 为什么需要这一步：锚点是「内容坐标」，滚动时不变，所以正常滚动不需要重算。
     * 但下拉刷新会重建内容、切换 Tab 会换整块卡片 —— 这时数字的内容坐标就变了，
     * 必须重新扫一次，否则还会画在旧位置。
     */
    private static void watchScroll(View scrollView) {
        int now = scrollView.getScrollY();
        if (now == lastScrollY) {
            return;
        }
        lastScrollY = now;
        // 滚动不触发任何重扫。锚点是「内容坐标」，总资产数字在内容里的位置
        // 永远不变，滚动/下拉都由画布自己处理。之前每次滚动都排一次重定位，
        // 扫到哪个白块就画到哪 —— 那才是「数字会动」的真正来源。
    }

    // ---------------- 绘制 ----------------

    private static final Paint ERASE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint TEXT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Rect RECT = new Rect();
    /** 量字形边界用：drawText 的 x 是字符原点，不是字形左边缘 */
    private static final Rect GLYPH = new Rect();

    /**
     * 调试日志写文件，不依赖 logcat。
     *
     * <p>ColorOS 的 logcat 缓冲经常几秒就被刷掉，真机上排查「到底定位到哪一步」
     * 全靠抓 logcat 会一直丢证据。这里直接追加到 App 自己的 Android/media 目录，
     * adb 随时能 pull，定位一次就能看到完整链路。
     */
    static void dbg(String msg) {
        try {
            Activity a = hostActivity;
            if (a == null) {
                return;
            }
            File dir = a.getExternalMediaDirs() != null && a.getExternalMediaDirs().length > 0
                    ? a.getExternalMediaDirs()[0] : null;
            if (dir == null) {
                return;
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File f = new File(dir, "balance.log");
            if (f.length() > 256 * 1024) {
                f.delete();
            }
            FileWriter w = new FileWriter(f, true);
            w.write(new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS",
                    java.util.Locale.US).format(new java.util.Date()));
            w.write("  ");
            w.write(msg);
            w.write('\n');
            w.close();
        } catch (Throwable ignored) {
        }
    }

    static {
        ERASE.setStyle(Paint.Style.FILL);
        TEXT.setColor(Color.WHITE);
        TEXT.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
    }

    /**
     * 采数字上下两侧的卡片底色。
     *
     * <p>取**中间 x**：数字左边常压着「总资产(元)」这类小字，采样点打到字上就会被判成白色，
     * 涂抹出来是一块白。上下各留 10px，正好落在数字框外面、卡片里面。
     *
     * <p>还要防一手：万一采到的点确实是白字（页面结构又变了），
     * 就用原来的众数色兜底，宁可轻微色差，也不能涂成白块。
     */
    private static void sampleEdges(Bitmap bitmap, Rect box) {
        if (bitmap == null || box == null || box.width() <= 0) {
            return;
        }
        try {
            int x = Math.min(bitmap.getWidth() - 1, Math.max(0, box.centerX()));
            int top = bitmap.getPixel(x, clampY(bitmap, box.top - 10)) | 0xFF000000;
            int bottom = bitmap.getPixel(x, clampY(bitmap, box.bottom + 10)) | 0xFF000000;
            anchorBgTop = plausible(top) ? top : anchorBg;
            anchorBgBottom = plausible(bottom) ? bottom : anchorBg;
            Logs.trace("余额覆盖层：底色 #" + Integer.toHexString(anchorBgTop)
                    + " → #" + Integer.toHexString(anchorBgBottom));
        } catch (Throwable ignored) {
        }
    }

    /** 采样点是不是「卡片底色」而不是白字。 */
    private static boolean plausible(int color) {
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        boolean nearWhite = r > 225 && g > 225 && b > 225;
        // 卡片底色要么是有色（不接近白），要么本来就接近白（浅色卡片），
        // 区分办法：跟众数色比，亮度差太大就当采到了字。
        int baseLum = (Color.red(anchorBg) + Color.green(anchorBg) + Color.blue(anchorBg)) / 3;
        int thisLum = (r + g + b) / 3;
        if (nearWhite && baseLum < 200) {
            return false;
        }
        return Math.abs(thisLum - baseLum) <= 110;
    }

    private static int clampY(Bitmap bitmap, int y) {
        return Math.min(bitmap.getHeight() - 1, Math.max(0, y));
    }

    /**
     * 给涂抹笔刷上色：上下两色不同就走竖向渐变。
     *
     * <p>单色涂抹在渐变卡片上一定会露边 —— 那就是用户看到的「多出来一块」。
     */
    private static void applyErasePaint() {
        // 统一用众数色（anchorBg）纯色涂抹。
        // 上下两点采样做渐变时，只要有一点采到渐变边缘或白字，
        // 涂抹块就会和卡片底色出现明显色差（用户看到的就是「颜色不对」）。
        ERASE.setShader(null);
        ERASE.setColor(anchorBg);
    }

    private static void draw(Object canvasArg, View scrollView) {
        if (!(canvasArg instanceof Canvas)) {
            return;
        }
        // 只认「有没有 anchor」：attach 本身只在钱包页发生，detach 会清空 anchor。
        // 再叠一层 isWalletPage 判定反而会误伤 —— 极速版页面名拿不到时这里会一直 false，
        // 表现就是「定位成功了但一个像素都不画」。
        if (!Config.balanceMasked()) {
            return;
        }
        String value = Config.balanceMaskedValue();
        Rect box = anchor;
        if (value == null || box == null) {
            return;
        }
        // 不再校验「anchor 的容器 == 当前画布容器」：
        // resync 会把 targetScroll 换成 findScrollView 找到的另一个实例，
        // 校验一旦不通过就整页一个像素都不画（定位成功但画面没变化）。
        // 容器更换时已经在 attach 里清空 anchor，这里只认 anchor 本身。
        Canvas canvas = (Canvas) canvasArg;


        // 关键：dispatchDraw 的画布原点在**视口**左上角，不是内容左上角。
        // 子 View 是由 drawChild 内部做 canvas.translate(-scrollX, -scrollY) 才滚起来的，
        // 所以这里必须自己减掉 scrollY，才能和内容严丝合缝地一起滚。
        //
        // 而且这个减法每帧都做，用的是当下的 scrollY —— 下拉回弹时 scrollY 是负数，
        // 也会被如实反映，不存在「跟随慢半拍」。
        int scrollY = 0;
        int scrollX = 0;
        try {
            scrollY = scrollView.getScrollY();
            scrollX = scrollView.getScrollX();
        } catch (Throwable ignored) {
        }


        // 锚定后锁死：不随 scrollY 变化。
        // 昨天的行为就是这样（数字一旦定位就固定在那儿，滑动时不动），
        // 今天为了“跟随”减了 scrollY，反而每滚一下数字就位移一次。
        int drawTop = box.top;
        int drawLeft = box.left - scrollX;
        int drawBottom = drawTop + box.height();

        // 滚出可视区就别画。
        if (drawBottom < 0 || drawTop > scrollView.getHeight()) {
            return;
        }

        // 第一个要解决的问题：真实余额是 72.00、伪造值是 888.00 时，后者更宽。
        // 涂抹范围如果只按原数字宽度来，右边就会漏出半个真实数字。
        // 这里先量出伪金额的实际宽度，涂抹宽度取「原宽度 / 伪值宽度」的较大者。
        TEXT.setTextSize(box.height() / 0.72f);
        float textWidth = TEXT.measureText(value);
        int eraseWidth = Math.max(box.width(), Math.round(textWidth) + 8);
        // 但不能盖到卡片右边的「您有现金待领取」入口，最多铺到容器宽度的 70%。
        int maxWidth = Math.round(scrollView.getWidth() * 0.70f) - drawLeft;
        if (eraseWidth > maxWidth && maxWidth > 0) {
            eraseWidth = maxWidth;
        }

        // 涂掉原数字：左右各放宽 10px、上下各 5px，盖掉抗锯齿边缘。
        RECT.set(drawLeft - 10, drawTop - 5, drawLeft + eraseWidth + 10, drawBottom + 5);
        applyErasePaint();
        canvas.drawRect(RECT, ERASE);

        // 基线取字形底部（实测原数字字形底边正压在基线上）。
        // 水平方向再补一个字形左侧 bearing：drawText 的 x 是字符原点，
        // 数字 '5' 这类字形左边还有 1~3px 留白，直接画会整体右移一点点。
        // 垂直方向同理：减去字形自己的下降部，让字底正好压在 box.bottom 上。
        // 只补正的、且最多 4px —— 以前位置是对的，这里只做微调，别把锚点带偏。
        TEXT.getTextBounds(value, 0, value.length(), GLYPH);
        int dx = GLYPH.left > 0 ? Math.min(GLYPH.left, 4) : 0;
        int dy = GLYPH.bottom > 0 ? Math.min(GLYPH.bottom, 4) : 0;
        canvas.drawText(value, drawLeft - dx, drawBottom - dy, TEXT);

        lastDrawAt = System.currentTimeMillis();
        if (SAID.compareAndSet(false, true)) {
            dbg("draw " + value + " @(" + drawLeft + "," + drawBottom + ")"
                    + " box=" + box.left + "," + box.top + " " + box.width() + "x" + box.height()
                    + " textSize=" + TEXT.getTextSize()
                    + " color=" + Integer.toHexString(TEXT.getColor())
                    + " erase=" + Integer.toHexString(ERASE.getColor()));
            Logs.add("余额覆盖层：绘制 " + value + " @(" + drawLeft + "," + drawTop + ") "
                    + box.width() + "x" + box.height() + " scrollY=" + scrollY);
        }
    }

    // ---------------- 首屏遮罩 ----------------

    /** 每次进入钱包页只遮一次，避免定位失败时反复闪白。 */
    private static volatile boolean shieldUsed = false;

    private static void showShield(Activity activity) {
        if (shield != null || activity == null) {
            return;
        }
        try {
            if (activity.getWindow() == null) {
                return;
            }
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) {
                return;
            }
            ShieldView view = new ShieldView(activity);
            ((ViewGroup) decor).addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            shield = view;
            // 定位失败也不能一直盖着页面，到点强制撤。
            MAIN.postDelayed(BalanceOverlay::hideShield, 1400);
        } catch (Throwable ignored) {
        }
    }

    private static void hideShield() {
        final ShieldView view = shield;
        if (view == null) {
            return;
        }
        shield = null;
        try {
            view.animate().alpha(0f).setDuration(180).withEndAction(() -> removeShield(view)).start();
        } catch (Throwable t) {
            removeShield(view);
        }
    }

    private static void removeShield(View view) {
        try {
            ViewGroup parent = (ViewGroup) view.getParent();
            if (parent != null) {
                parent.removeView(view);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 定位之前用来挡住真实数字的整页白罩。颜色取钱包页背景，不是纯白，避免刺眼。 */
    private static final class ShieldView extends View {
        private final Paint fill = new Paint();

        ShieldView(Activity activity) {
            super(activity);
            // 深色模式用页面背景色（实测 #171C2F），别闪一整屏白
            fill.setColor(isNight(activity) ? 0xFF171C2F : 0xFFF5F6F8);
            setClickable(false);
            setFocusable(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRect(0, 0, getWidth(), getHeight(), fill);
        }
    }

    // ---------------- 兜底覆盖层 ----------------

    /**
     * 按极速版钱包卡的已知布局兜一个矩形（1080x2400 实测：left 88、top 400、高 72）。
     *
     * <p>只在像素定位连续失败时用。比例是相对滚动容器的，所以换分辨率也能大致对上；
     * 它不追求像素级精确，只保证「数字出现在卡片里正确那一行」。
     */
    private static Rect fallbackRect() {
        View scroll = targetScroll;
        if (scroll == null || scroll.getWidth() <= 0 || scroll.getHeight() <= 0) {
            return null;
        }
        int w = scroll.getWidth();
        int h = scroll.getHeight();
        int left = Math.round(w * 0.0815f);
        // 1080x2400 实测：数字在滚动容器内 top≈117、高≈72（容器高 2117）
        int top = Math.round(h * 0.0779f) + scroll.getScrollY();
        int width = Math.round(w * 0.168f);
        int height = Math.round(h * 0.0340f);
        return new Rect(left, top, left + width, top + height);
    }

    /**
     * 原生页面兜底：极速版的钱包页没有 LynxView。
     *
     * <p>思路：把页面里最外层的滚动容器当锚（没有就用 decor 本身），
     * 定位仍然走同一套像素扫描，绘制交给整页的 {@link FallbackView}。
     * 坐标都按窗口算，FallbackView 也是全屏，两者天然对齐。
     */
    private static void attachNative(Activity activity, View decor) {
        try {
            View scroll = findScrollView(decor, 0);
            if (scroll != null && scroll.getWidth() > 0) {
                // 有滚动容器就走和 Lynx 一样的 dispatchDraw 路径，坐标天然对齐。
                // 关键：必须把之前挂上的整页覆盖层摘掉 —— 它的锚点是「滚动内容坐标」，
                // 而画布是整页坐标，两者差了一个标题栏高度，留着就会在页首多画一个数字。
                if (targetScroll != scroll) {
                    // 换了滚动容器，旧锚点的坐标系就不作数了，必须重新定位
                    located = false;
                    anchor = null;
                    cachedAnchor = null;
                    dbg("原生：容器已更换，清空旧锚点");
                }
                targetScroll = scroll;
                hookDispatchDraw(scroll.getClass());
                // 同时挂一层整页覆盖：dispatchDraw 这条链在极速版上时好时坏
                // （Lynx 会重建容器），整页 View 的 onDraw 一定会被调用，
                // 坐标按 anchorOwner 的窗口偏移补偿，两条路谁通谁画。
                attachFallback(activity);
                dbg("原生 attach scroll=" + scroll.getWidth() + "x" + scroll.getHeight());
                Logs.add("余额覆盖层：原生页面挂在 "
                        + simple(scroll.getClass().getName()));
            } else {
                // 之前已经成功挂在某个 ScrollView 上时，绝不能因为这一次
                // findScrollView 没找到（页面刷新、列表重建）就降级成整页覆盖：
                // anchor 是「滚动内容坐标」，整页画布是「窗口坐标」，
                // 换个容器就会整体上移一个标题栏的高度 —— 表现就是
                // 「刚才还好好的，一刷新数字又跑到顶部去了」。
                View old = targetScroll;
                if (old != null && old != decor && old.isAttachedToWindow()) {
                    dbg("原生：已有 scroll，忽略本次 decor 兜底");
                    return;
                }
                // 连 ScrollView 都没有：记一笔就退出，不再往整页上加覆盖层。
                // 整页层的坐标是窗口坐标，而 anchor 是滚动内容坐标，两者差一个
                // 标题栏高度；两套一起画就会出现「卡片里一个、标题上还有一个」的重影。
                // 没有滚动容器也用整页层：它是唯一的绘制通道，
                // anchor 窗口坐标不依赖容器。
                dbg("原生：没有 ScrollView，只用整页层");
                attachFallback(activity);
            }
            startTicker();
        } catch (Throwable t) {
            dbg("原生兜底失败 " + t);
        }
    }

    private static void attachFallback(Activity activity) {
        if (!DouDiModule.isLite()) {
            // 正式版从来不需要整页层：它的 dispatchDraw 一直可靠，
            // 多盖一层反而会拖慢刷新、和主路径打架。
            return;
        }
        View decor;
        try {
            decor = activity.getWindow().getDecorView();
        } catch (Throwable t) {
            return;
        }
        if (!(decor instanceof ViewGroup)) {
            return;
        }
        ViewGroup root = (ViewGroup) decor;
        FallbackView existing = fallback;
        if (existing != null && existing.getParent() == root) {
            existing.invalidate();
            return;
        }
        FallbackView view = new FallbackView(activity);
        try {
            root.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable t) {
            return;
        }
        fallback = view;
    }

    /** 找不到滚动容器时的整页覆盖层。 */
    private static final class FallbackView extends View {
        FallbackView(Activity activity) {
            super(activity);
            setClickable(false);
            setFocusable(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // 只认「有没有 anchor」：attach 本身只在钱包页发生，detach 会清空 anchor。
        // 再叠一层 isWalletPage 判定反而会误伤 —— 极速版页面名拿不到时这里会一直 false，
        // 表现就是「定位成功了但一个像素都不画」。
        if (!Config.balanceMasked()) {
                return;
            }
            String value = Config.balanceMaskedValue();
            // dispatchDraw 这条主路径刚画过（正式版一直走它，跟随且不卡），
            // 整页层就别再画一遍，否则两套坐标叠出重影、还会拖慢刷新。
            if (System.currentTimeMillis() - lastDrawAt < 400L) {
                return;
            }
            // 统一用「内容坐标」的 anchor，再按容器实时位置换算，
            // 这样静态时贴住原数字、下拉刷新时也能跟着内容走。
            Rect box = anchor != null ? anchor : anchorWindow;
            if (value == null || box == null) {
                return;
            }
            final boolean windowBox = anchor == null;
            TEXT.setTextSize(box.height() / 0.72f);
            // 锚点是「滚动内容坐标」，本 View 却是整页坐标。
            // 两者差一个滚动容器在窗口里的位置 + 当前滚动量，这里补回来，
            // 否则数字会跑到页首（差多少就偏多少）。
            // 每帧按「容器的实时窗口位置 - 当前 scrollY」重算：
            // 下拉刷新时整块内容是被 LynxPullRefreshView 平移的（scrollY 不变），
            // 只缓存 scrollY 差量跟不住，必须用 getLocationInWindow 的实时值。
            // anchorWindow 已经是窗口坐标，绝不能再加一次容器偏移
            // （加了就会整体下移一个标题栏+状态栏的高度，数字跑到“钻石/金币”那行）。
            // 只有退化用内容坐标 anchor 时才需要实时补偿。
            int dy = 0;
            View follow = windowBox ? null
                    : (anchorOwner != null ? anchorOwner : targetScroll);
            if (follow != null && anchor != null) {
                try {
                    int[] loc = new int[2];
                    follow.getLocationInWindow(loc);
                    dy = loc[1] - follow.getScrollY();
                    // 只用「容器实时位置 - scrollY」。
                    // 不要累加祖先的 translationY：Lynx 的视差容器常态就带负值，
                    // 累加后数字会被顶到状态栏上（实测跑到页面最顶部）。
                } catch (Throwable ignored) {
                }
            }
            View scroll = null;
            if (scroll != null) {
                try {
                    int[] s = new int[2];
                    int[] own = new int[2];
                    scroll.getLocationInWindow(s);
                    getLocationInWindow(own);
                    dy = s[1] - own[1] - scroll.getScrollY();
                } catch (Throwable ignored) {
                }
            }
            // 同主路径：水平/垂直都按字形边界回补，字底压在原框底边上
            // 涂抹和文字必须用同一套坐标：之前 RECT 用的是未加 dy 的 box，
            // 结果蓝块盖在标题上、数字却画在卡片里。
            RECT.set(box.left - 10, box.top + dy - 5,
                    box.right + 40, box.bottom + dy + 5);
            applyErasePaint();
            canvas.drawRect(RECT, ERASE);
            TEXT.getTextBounds(value, 0, value.length(), GLYPH);
            int dx = GLYPH.left > 0 ? Math.min(GLYPH.left, 4) : 0;
            int dyText = GLYPH.bottom > 0 ? Math.min(GLYPH.bottom, 4) : 0;
            canvas.drawText(value, box.left - dx, box.bottom + dy - dyText, TEXT);
        }
    }

    // ---------------- 查找 ----------------

    private static View findLynxView(View view, int depth) {
        if (depth > 30 || view == null) {
            return null;
        }
        if ("com.lynx.tasm.LynxView".equals(view.getClass().getName())) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findLynxView(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * 找 Lynx 里承担竖向滚动的 View。
     * 用类名判断而不是 instanceof ScrollView：Lynx 用的是自己的
     * AndroidScrollView，不一定继承系统 ScrollView。
     * 横向的那个（CustomHorizontalScrollView）要排除，它的滚动量跟余额无关。
     */
    private static View findScrollView(View view, int depth) {
        if (depth > 20 || view == null) {
            return null;
        }
        String name = view.getClass().getName();
        if (name.contains("ScrollView") && !name.contains("Horizontal")) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findScrollView(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static String simple(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }
}
