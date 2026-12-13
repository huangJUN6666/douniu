package com.doudi.module.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;

import com.doudi.module.Config;
import com.doudi.module.DouDiModule;
import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.util.Random;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 自动刷视频（赚金币）。
 *
 * <h3>为什么不用模拟手势</h3>
 * 模拟 dispatchTouchEvent 上下滑最像真人，但要构造 MotionEvent 序列、还要命中
 * 抖音自己的手势识别器，容易半路被拦（表现为"滑了没反应"）。这里直接调
 * {@code VerticalViewPager.setCurrentItem(pos, true)} —— 走的是同一个翻页入口，
 * 带平滑动画，观感和手动滑一致。
 *
 * <h3>节奏为什么要慢</h3>
 * 极速版的金币按「有效观看时长」结算，滑太快服务端判定无效，不但没有金币，
 * 连续快速翻页还会被记为异常行为。所以默认每个视频停 12 秒，并叠加 ±30% 随机抖动，
 * 避免整点整秒的机械节奏。
 *
 * <h3>什么时候不滑</h3>
 * 只在「屏幕上有一个占主导的垂直信息流翻页器」时才动。评论区、直播、个人主页
 * 都没有这种 pager，自动跳过。切到后台（Activity 不再 resumed）也停。
 *
 * <p><b>实现备注</b>：上面「看播放状态」的说法是早期版本，现在走的是另一条——
 * 不碰 pager，直接在窗口上派发一段构造好的 MotionEvent（按下→移动→抬起），
 * 距离按屏幕高度的 62% 算，交给宿主自己的手势识别。所以这条链里没有 setCurrentItem，
 * 也查不到 pager 字段；滑不动的时候先看 {@code sCurrent} 拿到的 Activity 是不是信息流。
 */
public final class AutoScrollHook {

    private static final String TAG = "DouDi/AutoScroll";

    /** 最近一个 resumed 的 Activity */
    private static volatile Activity sCurrent;
    private static volatile boolean sLooping;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Random RANDOM = new Random();

    /** 本次开启后已翻过的页数，用于日志与上限保护 */
    private static int sScrolled;
    private static final int MAX_PER_RUN = 300;

    /** 当前视频开始观看的时间戳（翻页后重置），刷完模式用它算已看时长 */
    private static long sScrollAt;
    /** 缓存的播放器 View，避免每秒遍历整棵视图树 */
    private static java.lang.ref.WeakReference<View> sPlayerView;
    /** 刷到第几个时插一个广告（每次随机重算） */
    private static int sNextAdAt;

    private AutoScrollHook() {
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
                    ensureLoop();
                }
                return result;
            });
            Logs.add("自动刷视频：已监听页面切换");
        } catch (Throwable t) {
            Logs.error("自动刷视频挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /** 开关打开时启动循环；已在跑就不重复起。 */
    private static void ensureLoop() {
        // 大肥鱼接管节奏时，固定节奏的循环让位，避免两套定时器抢着翻页
        // 大肥鱼 / 一条龙接管节奏时，固定节奏的循环让位。
        // 少判一个都会出现「两个定时器抢着翻页」：一条龙把自动刷视频翻走的
        // 画面当成新视频，重新决策一遍，节奏和计数全乱。
        if (sLooping || !Config.autoScroll()
                || Config.fatFishEnabled() || Config.autoFlow()) {
            return;
        }
        sLooping = true;
        sScrolled = 0;
        sScrollAt = 0L;
        sNextAdAt = 8 + RANDOM.nextInt(7);
        HANDLER.postDelayed(STEP, 1500L);
        Logs.add("自动刷视频已启动：" + (Config.scrollWaitFinish()
                ? "刷完再翻（上限 " + Config.scrollMaxSec() + " 秒）"
                : "随机 " + Config.scrollMinSec() + "~" + Config.scrollMaxSec() + " 秒"));
    }

    private static final Runnable STEP = new Runnable() {
        @Override
        public void run() {
            try {
                if (!Config.autoScroll()
                        || Config.fatFishEnabled() || Config.autoFlow()) {
                    sLooping = false;
                    Logs.add("自动刷视频已停止（开关关闭或已交给大肥鱼/一条龙）");
                    return;
                }
                Activity activity = sCurrent;
                if (activity == null || activity.isFinishing()) {
                    scheduleNext();
                    return;
                }
                if (sScrolled >= MAX_PER_RUN) {
                    sLooping = false;
                    Logs.add("自动刷视频暂停：本次已刷 " + sScrolled + " 个，重新进页面再继续");
                    return;
                }
                // 不在前台就不动，免得在后台空转耗电
                Object resumed = call(activity, "isResumed");
                if (resumed instanceof Boolean && !((Boolean) resumed)) {
                    scheduleNext();
                    return;
                }
                View decor = activity.getWindow() == null
                        ? null : activity.getWindow().getDecorView();
                View pager = decor == null ? null : findPager(decor);
                if (pager == null) {
                    // 当前页面不是信息流（评论区/直播/我的），等下一拍
                    sScrollAt = 0L;
                    scheduleNext();
                    return;
                }
                // 刷完模式：还没看完就先不翻，1 秒后再来问
                if (Config.scrollWaitFinish() && !watchedEnough(decor)) {
                    scheduleNext();
                    return;
                }
                // 到点了就看个广告：广告入口只在信息流里找，找不到就跳过，
                // 不影响正常刷。广告期间 AdWatcher 接管，这里等它结束。
                if (Config.adTask() && com.doudi.module.DouDiModule.isLite()
                        && sScrolled > 0 && sScrolled >= sNextAdAt) {
                    if (AdWatcher.busy()) {
                        scheduleNext();
                        return;
                    }
                    if (AdWatcher.tryStart(activity)) {
                        sNextAdAt = sScrolled + 8 + RANDOM.nextInt(7);
                        scheduleNext();
                        return;
                    }
                }
                if (scrollOnce(pager)) {
                    sScrolled++;
                    sScrollAt = System.currentTimeMillis();
                    if (sScrolled % 10 == 0) {
                        Logs.add("自动刷视频：已刷 " + sScrolled + " 个");
                    }
                }
            } catch (Throwable t) {
                Logs.error("自动刷视频异常 " + t.getClass().getSimpleName());
            }
            scheduleNext();
        }
    };

    private static void scheduleNext() {
        if (!sLooping) {
            return;
        }
        long delay;
        if (Config.scrollWaitFinish()) {
            // 刷完模式：每秒探一次播放进度，播完就翻，上限兜底防卡死
            delay = 1000L;
        } else {
            int min = Config.scrollMinSec();
            int max = Config.scrollMaxSec();
            int span = Math.max(0, max - min);
            int sec = min + (span == 0 ? 0 : RANDOM.nextInt(span + 1));
            long base = sec * 1000L;
            // ±15% 抖动：区间已经随机了，这里只抹掉"整秒"的机械感
            long jitter = (long) (base * (RANDOM.nextDouble() * 0.3 - 0.15));
            delay = Math.max(3000L, base + jitter);
        }
        HANDLER.postDelayed(STEP, delay);
    }

    /**
     * 刷完模式：判断当前视频是否已经播完。
     *
     * <p>判据三条，任意一条成立就翻：
     * <ol>
     *   <li>已经超过设置的上限秒数（兜底，防止直播/长视频卡住）；</li>
     *   <li>播放进度到达结尾 95%；</li>
     *   <li>播放器报告播放完成（拿不到进度时的退路）。</li>
     * </ol>
     */
    private static boolean watchedEnough(View decor) {
        long now = System.currentTimeMillis();
        if (sScrollAt == 0L) {
            sScrollAt = now;
        }
        long limitMs = Config.scrollMaxSec() * 1000L;
        if (now - sScrollAt >= limitMs) {
            return true;
        }
        int[] progress = progressOf(decor);
        if (progress == null) {
            // 拿不到进度就按最短停留放行，不然会一直卡在同一个视频
            return now - sScrollAt >= Config.scrollMinSec() * 1000L;
        }
        int position = progress[0];
        int duration = progress[1];
        if (duration <= 0) {
            return now - sScrollAt >= Config.scrollMinSec() * 1000L;
        }
        // 直播的 duration 通常是 0 或极大值，交给上限逻辑，不在这里判
        return position >= duration * 0.95f;
    }

    /**
     * 读播放进度：{@code [positionMs, durationMs]}，读不到返回 null。
     *
     * <p>抖音的播放器挂在视频 View 上，类名随版本变（TTVideoView / VideoView /
     * PlayerView 都有过），所以按「有没有 getCurrentPosition + getDuration 这两个方法」
     * 来认，而不是认类名。找到后缓存住，避免每秒遍历一次视图树。
     */
    /**
     * 当前这条视频多长（秒）。读不到返回 -1。
     *
     * <p>给「最多看两遍」用：人设再喜欢，也不该在同一条上待三遍 —
     * 真人会循环一两次，但不会盯着一条不动，那是循环播放才有的画面。
     */
    public static int durationSec(View decor) {
        try {
            int[] progress = progressOf(decor);
            if (progress == null || progress[1] <= 0) {
                return -1;
            }
            return Math.max(1, progress[1] / 1000);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int[] progressOf(View decor) {
        View player = sPlayerView == null ? null : sPlayerView.get();
        if (player != null && player.isAttachedToWindow() && hasProgress(player)) {
            int[] value = readProgress(player);
            if (value != null) {
                return value;
            }
        }
        View found = findPlayer(decor);
        if (found == null) {
            return null;
        }
        sPlayerView = new java.lang.ref.WeakReference<>(found);
        return readProgress(found);
    }

    private static View findPlayer(View node) {
        if (node == null || !node.isAttachedToWindow()) {
            return null;
        }
        if (hasProgress(node)) {
            return node;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = findPlayer(group.getChildAt(i));
                if (child != null) {
                    return child;
                }
            }
        }
        return null;
    }

    private static boolean hasProgress(View view) {
        return methodOf(view, "getCurrentPosition") != null
                && methodOf(view, "getDuration") != null;
    }

    private static int[] readProgress(View view) {
        try {
            Method pos = methodOf(view, "getCurrentPosition");
            Method dur = methodOf(view, "getDuration");
            if (pos == null || dur == null) {
                return null;
            }
            Object p = pos.invoke(view);
            Object d = dur.invoke(view);
            if (p instanceof Number && d instanceof Number) {
                return new int[]{((Number) p).intValue(), ((Number) d).intValue()};
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method methodOf(View view, String name) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (Throwable ignored) {
                // 继续往上找
            }
        }
        return null;
    }

    /** 供大肥鱼复用：翻到下一页。 */
    static boolean scrollNext(View pager) {
        return scrollOnce(pager);
    }

    /** 翻到下一页。返回是否真的翻动了。 */
    private static boolean scrollOnce(View pager) {
        Object current = call(pager, "getCurrentItem");
        if (!(current instanceof Integer)) {
            return false;
        }
        int next = (Integer) current + 1;
        // 先试带平滑参数的版本，观感更接近手动滑
        if (invokePager(pager, "setCurrentItem", new Class<?>[]{int.class, boolean.class},
                new Object[]{next, Boolean.TRUE})) {
            return true;
        }
        return invokePager(pager, "setCurrentItem", new Class<?>[]{int.class},
                new Object[]{next});
    }

    private static boolean invokePager(View pager, String name, Class<?>[] types, Object[] args) {
        for (Class<?> type = pager.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name, types);
                method.setAccessible(true);
                method.invoke(pager, args);
                return true;
            } catch (Throwable ignored) {
                // 继续往父类找
            }
        }
        return false;
    }

    private static Object call(Object target, String name) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(target);
            } catch (Throwable ignored) {
                // 继续
            }
        }
        return null;
    }

    /**
     * 找占据屏幕中心、面积够大的垂直翻页器。
     *
     * <p>判据比 FeedFilter 宽松一点：抖音/极速版两个包的 pager 类名都以
     * {@code VerticalViewPager} 结尾，但极速版换了包名（{@code ...ies...}），
     * 所以只按后缀认，不绑定完整类名。
     */
    static View findPager(View decor) {
        android.graphics.Rect rect = new android.graphics.Rect();
        if (!decor.getGlobalVisibleRect(rect)) {
            return null;
        }
        // 信息流的翻页器几乎是满屏的。门槛放到一半面积，
        // 免得把列表里、浮层里那些小的竖向翻页容器也当成信息流。
        long minArea = (long) rect.width() * rect.height() / 2L;
        return search(decor, rect.centerX(), rect.centerY(), minArea);
    }

    private static View search(View node, int centerX, int centerY, long minArea) {
        if (node == null || !node.isAttachedToWindow() || node.getVisibility() != View.VISIBLE) {
            return null;
        }
        // isShown() 才是「真的在屏幕上」：抖音把「首页/消息/我」几个页签
        // 放在同一个 Activity 里，切到消息页时视频页的翻页器还挂在树上，
        // 它自己的 visibility 仍是 VISIBLE —— 只看自己的状态就会把它当成
        // 「当前信息流」，然后在消息页上"翻页"、计数照涨。
        // 加上 isShown（会一路检查父容器）就把它排除了。
        if (!node.isShown()) {
            return null;
        }
        View best = null;
        long bestArea = 0L;
        if (isVerticalPager(node.getClass())) {
            android.graphics.Rect visible = new android.graphics.Rect();
            if (node.getGlobalVisibleRect(visible) && visible.contains(centerX, centerY)) {
                long area = (long) visible.width() * visible.height();
                if (area >= minArea) {
                    best = node;
                    bestArea = area;
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = search(group.getChildAt(i), centerX, centerY, minArea);
                if (child == null) {
                    continue;
                }
                long area = (long) child.getWidth() * child.getHeight();
                // 嵌套时取最内层
                if (best == null || area <= bestArea) {
                    best = child;
                    bestArea = area;
                }
            }
        }
        return best;
    }

    private static boolean isVerticalPager(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().endsWith("VerticalViewPager")) {
                return true;
            }
        }
        return false;
    }

    /** 面板上「立即开始」用：手动踢一脚，不用等页面切换。 */
    public static void kick() {
        ensureLoop();
    }

    public static String describe() {
        return "自动刷视频 " + (Config.autoScroll() ? "开" : "关")
                + " · 间隔 " + Config.scrollSeconds() + " 秒 · 本次已刷 " + sScrolled;
    }
}
