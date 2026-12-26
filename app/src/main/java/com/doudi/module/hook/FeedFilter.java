package com.doudi.module.hook;

import android.app.Activity;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import com.doudi.module.Config;
import com.doudi.module.diag.SelfCheck;
import com.doudi.module.util.Logs;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 信息流内容过滤：自动跳过广告 / 图文 / 直播。
 *
 * <h3>为什么不能靠「记住最后一次 getter 调用」</h3>
 * 早期版本 hook 了作品的 getAd()/getImages()，谁被调用就把谁记成"当前条目"。
 * 这条路径是错的：抖音会预加载下一条甚至下三条，渲染预加载项时照样会调这些 getter，
 * 结果「当前条目」经常是还没显示出来的那一条 —— 判定的对象和用户看到的画面不是同一个，
 * 表现就是要跳的不跳、正常视频被划走。
 *
 * <h3>现在的取数方式</h3>
 * 顺着播放面板拿：{@code BaseListFragmentPanel.getCurrentAweme()}，
 * 这个方法的语义就是"这一屏正在播的那一条"。面板实例通过构造函数、
 * 该方法本身、以及翻页回调三处收集。面板拿不到时退一步：
 * 在视图树里找当前可见的 {@code VerticalViewPager}，
 * 用 {@code getCurrentItem()} 拿位置，再从 adapter 的 {@code getItem(pos)} 取模型。
 *
 * <h3>判定为什么直接读字段</h3>
 * {@code isAd} / {@code awemeRawAd} / {@code gdAd} 是广告独占标记，普通视频不会带。
 * 反例是 {@code asyncAdInfo}：40.8 之后每条视频都有值，拿它当判据会把整条流跳光。
 * 同理 {@code awemeType} 必须读**字段**，读 {@code getAwemeType()} 方法拿到的是
 * 视图类型（恒为 68），会把所有视频认成图文。
 *
 * <h3>滑动为什么发到 pager</h3>
 * 广告落地页是 WebView / 小程序容器，会把发给 decorView 的手势吞掉，
 * 导致"检测到了但划不动"，然后每隔一秒重复划一次。直接 dispatch 给信息流自己的
 * ViewPager 可以绕开这些覆盖层。
 */
public final class FeedFilter {

    private static final String TAG = "DouDi/FeedFilter";

    /**
     * 是否已经装过。
     *
     * <p>「短剧去广告」要复用这里的取数通道（snapshot / skipCurrent）做信息流兜底，
     * 但用户可能只开了短剧、没开内容过滤 —— 那种情况下本类根本没装，
     * 兜底轮询会一直拿到 null。有这个标记，那边就能提前判断而不是空转。
     */
    private static volatile boolean sInstalled;

    public static boolean isInstalled() {
        return sInstalled;
    }

    /** 轮询间隔。500ms 是体感和开销的平衡点：再快会明显掉帧，再慢会看到半秒广告。 */
    private static final long SCAN_INTERVAL = 500L;

    /** 两次自动上滑的最小间隔。抖音的翻页动画约 300ms，留足余量避免打断。 */
    private static final long SWIPE_COOLDOWN = 1500L;

    /** 连续跳过上限：窗口内跳太多说明判定跑偏了，先停下来别把整条流划完。 */
    private static final int BURST_LIMIT = 10;
    private static final long BURST_WINDOW = 30_000L;
    private static final long BURST_PAUSE = 5_000L;

    /** 同一条内容在这个时间内不重复跳（翻页失败时会反复检测到同一条）。 */
    private static final long SAME_ITEM_GUARD = 8_000L;

    /** 连续多少次没找到信息流就停掉轮询，等下次进页面再启动。 */
    private static final int MAX_MISSES = 30;

    // ---------------- 反射目标 ----------------

    /** 信息流面板，持有"当前作品"和翻页器。 */
    private static Class<?> panelClass;
    private static Method currentAwemeMethod;
    private static Field pagerField;
    /** 翻页器类型；找不到时为空，只能退回按类名在视图树里搜。 */
    private static Class<?> pagerClass;

    /** 收集到的面板实例 → 最后一次活动时间。 */
    private static final Map<Object, Long> PANELS =
            Collections.synchronizedMap(new WeakHashMap<Object, Long>());
    /** 已挂过 onPageSelected 的监听器类型，避免重复 hook。 */
    private static final Set<Class<?>> HOOKED_LISTENERS =
            Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>());
    /** 最近一次收到翻页回调的面板，用来在同屏多个面板里选主。 */
    private static WeakReference<Object> selectedPanel = new WeakReference<Object>(null);

    // ---------------- 运行状态 ----------------

    private static volatile boolean skipAd;
    private static volatile boolean skipImage;
    private static volatile boolean skipLive;
    /** 用户自定义的过滤条件，跟三个"类型开关"分开存。 */
    private static volatile List<String> filterWords = Collections.emptyList();
    private static volatile List<String> filterAuthors = Collections.emptyList();
    private static volatile int minLike;
    private static long settingsAt;

    private static boolean swipeRunning;
    private static long lastSwipeAt;
    private static String lastAid = "";
    private static long lastAidAt;
    private static long burstStart;
    private static long burstPauseUntil;
    private static int burstCount;

    /** 诊断日志条数上限，避免刷屏。 */
    private static int diagCount;
    /** 类型样本：用来识别「awemeType 恒为同一个值」的异常情况。 */
    private static int typeSamples;
    private static int typeRepeats;
    private static int lastType = Integer.MIN_VALUE;
    private static volatile boolean typeReliable = true;

    // ---------------- 反射缓存 ----------------
    //
    // 判定每 500ms 跑一次，同一条内容会被判几十遍。反射查找（getDeclaredField /
    // getDeclaredMethods）本身很贵，不缓存的话主线程会持续掉帧。
    // 字段名和类在进程内是稳定的，可以永久缓存；找不到的也缓存成"缺失"，
    // 避免每次都靠抛异常来发现字段不存在。

    private static final Map<String, Field> FIELDS =
            new java.util.concurrent.ConcurrentHashMap<String, Field>();
    private static final Set<String> MISSING_FIELDS =
            Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static final Map<String, Method> METHODS =
            new java.util.concurrent.ConcurrentHashMap<String, Method>();
    private static final Set<String> MISSING_METHODS =
            Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /** 判定结果缓存：同一个作品实例、同一份开关配置，不重复算。 */
    private static WeakReference<Object> judgedTarget = new WeakReference<Object>(null);
    private static String judgedResult;
    private static long judgedSettings = -1L;

    /** 自检运行回执 id */
    private static final String LIVE_ID = "filter";

    private FeedFilter() {
    }

    /** 只要有任意一条过滤条件开着，就算这个功能在用。 */
    private static boolean anyFilterOn() {
        if (!Features.on(Features.FILTER)) {
            return false;
        }
        return Config.bool(Config.KEY_SKIP_AD, false)
                || Config.bool(Config.KEY_SKIP_IMAGE, false)
                || Config.bool(Config.KEY_SKIP_LIVE, false)
                || !Config.filterWords().isEmpty()
                || !Config.filterAuthors().isEmpty()
                || Config.filterMinLike() > 0;
    }

    public static void install(XposedModule module, ClassLoader classLoader) {
        SelfCheck.watch(LIVE_ID, "内容过滤", "内容过滤", FeedFilter::anyFilterOn, null);
        // 先认翻页器：面板字段是按"类型是不是翻页器"来找的，顺序反了会找不到。
        resolvePager(classLoader);
        resolvePanel(classLoader);
        hookPanelLifecycle(module);
        hookPagerListeners(module);
        hookActivityResume(module);
        sInstalled = true;
        if (panelClass == null && pagerClass == null) {
            Logs.add("内容过滤：未找到信息流容器，本版可能改了类名");
            SelfCheck.issue(LIVE_ID, "未找到信息流容器（面板/翻页器），本版类名可能已变化");
        } else {
            if (pagerClass == null && currentAwemeMethod == null) {
                SelfCheck.issue(LIVE_ID, "找到面板但既没有当前作品方法也没有翻页器，过滤无法判定");
            } else {
                SelfCheck.clearIssue(LIVE_ID);
            }
            Logs.add("内容过滤：就绪 面板=" + (panelClass != null ? "有" : "无")
                    + " 当前作品方法=" + (currentAwemeMethod != null ? currentAwemeMethod.getName() : "无")
                    + " 翻页器=" + (pagerClass != null ? pagerClass.getSimpleName() : "无"));
        }
    }

    // ==================================================================
    // 安装
    // ==================================================================

    /** 找到信息流面板类，以及它取"当前作品"的方法和翻页器字段。 */
    private static void resolvePanel(ClassLoader loader) {
        String[] candidates = {
                "com.ss.android.ugc.aweme.feed.panel.BaseListFragmentPanel",
                "com.ss.android.ugc.aweme.feed.panel.FullFeedFragmentPanel"
        };
        for (String name : candidates) {
            try {
                Class<?> type = Class.forName(name, false, loader);
                Method method = findCurrentAwemeMethod(type);
                if (method == null) {
                    continue;
                }
                panelClass = type;
                currentAwemeMethod = method;
                pagerField = findPagerField(type);
                break;
            } catch (Throwable ignored) {
                // 这个版本没有该类，试下一个。
            }
        }
    }

    /**
     * 找返回作品模型的无参方法。
     *
     * 不写死 getCurrentAweme()：混淆器会给它改名（实测有版本叫 L0），
     * 但返回类型必须是 Aweme，这个约束是稳定的。
     */
    private static Method findCurrentAwemeMethod(Class<?> type) {
        Method fallback = null;
        for (Method method : allMethods(type)) {
            if (method.getParameterCount() != 0
                    || method.isBridge()
                    || Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            if (!method.getReturnType().getName().endsWith(".Aweme")) {
                continue;
            }
            String name = method.getName().toLowerCase();
            if (name.contains("current")) {
                method.setAccessible(true);
                return method;
            }
            if (fallback == null) {
                fallback = method;
            }
        }
        if (fallback != null) {
            fallback.setAccessible(true);
        }
        return fallback;
    }

    /** 面板里指向翻页器的字段。名字随版本变，按类型找。 */
    private static Field findPagerField(Class<?> type) {
        Field best = null;
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                Class<?> fieldType = field.getType();
                if (!View.class.isAssignableFrom(fieldType)) {
                    continue;
                }
                String name = fieldType.getName();
                boolean looksLikePager = name.endsWith("VerticalViewPager")
                        || (pagerClass != null && pagerClass.isAssignableFrom(fieldType));
                if (!looksLikePager) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                } catch (Throwable ignored) {
                    continue;
                }
                String fieldName = field.getName().toLowerCase();
                if (fieldName.contains("pager") || "f".equals(fieldName)) {
                    return field;
                }
                if (best == null) {
                    best = field;
                }
            }
        }
        return best;
    }

    /** 翻页器类：只认 VerticalViewPager，普通横向 ViewPager 不是信息流。 */
    private static void resolvePager(ClassLoader loader) {
        String[] candidates = {
                "com.ss.android.ugc.aweme.common.widget.VerticalViewPager",
                "com.ss.android.ugc.aweme.common.widget.RTViewPager"
        };
        for (String name : candidates) {
            try {
                pagerClass = Class.forName(name, false, loader);
                return;
            } catch (Throwable ignored) {
                // 试下一个。
            }
        }
    }

    private static void hookPanelLifecycle(XposedModule module) {
        Class<?> panel = panelClass;
        if (panel == null) {
            return;
        }
        // 构造函数：面板一创建就登记，之后任何一次取数都能找到它。
        for (Constructor<?> constructor : panel.getDeclaredConstructors()) {
            try {
                module.hook(constructor).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    remember(chain.getThisObject());
                    return result;
                });
            } catch (Throwable ignored) {
                // 个别构造函数不可 hook，不影响其他发现路径。
            }
        }
        // 取数方法本身也登记一次：即使构造函数被 AOT 内联，这里仍能兜住。
        if (currentAwemeMethod != null) {
            try {
                module.hook(currentAwemeMethod).intercept((XposedInterface.Chain chain) -> {
                    remember(chain.getThisObject());
                    Object result = chain.proceed();
                    // 宿主每次换视频都会来取一次当前作品，顺手存下来 ——
                    // 视图树那条路（按面积/可见性打分）在 41.5.0 上会挑不出面板，
                    // 有这个缓存就不至于「面板明明在播，却拿不到作品」。
                    if (result != null) {
                        sLastAweme = result;
                    }
                    return result;
                });
            } catch (Throwable t) {
                Log.w(TAG, "当前作品方法挂接失败 " + t);
            }
        }
        // 翻页状态变化：标记哪个面板是主面板。
        for (Method method : allMethods(panel)) {
            if (!"onPageScrollStateChanged".equals(method.getName())
                    || method.getParameterCount() != 1) {
                continue;
            }
            try {
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    Object self = chain.getThisObject();
                    remember(self);
                    selectedPanel = new WeakReference<Object>(self);
                    return result;
                });
            } catch (Throwable ignored) {
                // 可选发现点。
            }
            break;
        }
    }

    /**
     * 翻页监听：{@code onPageSelected(int)} 是接口方法，名字不会被混淆，
     * 挂住它就能在每次切页时立刻检测，不用等下一轮轮询。
     */
    private static void hookPagerListeners(XposedModule module) {
        Class<?> pager = pagerClass;
        if (pager == null) {
            return;
        }
        for (Method method : allMethods(pager)) {
            if (!"addOnPageChangeListener".equals(method.getName())
                    || method.getParameterCount() != 1) {
                continue;
            }
            try {
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        Object listener = chain.getArgs().get(0);
                        if (listener != null) {
                            hookPageSelected(module, listener.getClass());
                        }
                    } catch (Throwable ignored) {
                        // 拿不到参数不影响翻页本身。
                    }
                    return result;
                });
            } catch (Throwable t) {
                Log.w(TAG, "翻页监听挂接失败 " + t);
            }
            break;
        }
    }

    private static void hookPageSelected(XposedModule module, Class<?> listenerType) {
        synchronized (HOOKED_LISTENERS) {
            if (HOOKED_LISTENERS.contains(listenerType)) {
                return;
            }
            HOOKED_LISTENERS.add(listenerType);
        }
        for (Method method : allMethods(listenerType)) {
            if (!"onPageSelected".equals(method.getName())
                    || method.getParameterCount() != 1) {
                continue;
            }
            if (Modifier.isAbstract(method.getModifiers())) {
                continue;
            }
            try {
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    // 切页后立刻扫一次，不用等 500ms 轮询。
                    Poller.kick();
                    return result;
                });
            } catch (Throwable ignored) {
                // 某些实现类不可 hook。
            }
            return;
        }
    }

    private static void hookActivityResume(XposedModule module) {
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            onResume.setAccessible(true);
            module.hook(onResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof Activity) {
                        Poller.start((Activity) self);
                    }
                } catch (Throwable ignored) {
                    // 启动轮询失败不影响页面本身。
                }
                return result;
            });
        } catch (Throwable t) {
            Log.e(TAG, "页面钩子失败", t);
        }
    }

    // ==================================================================
    // 轮询
    // ==================================================================

    private static final class Poller implements Runnable {

        private static Poller instance;
        private final Activity activity;
        private int misses;
        /** 配置未就绪时连续空转的轮数。 */
        private int idleRounds;

        private Poller(Activity activity) {
            this.activity = activity;
        }

        static void start(Activity activity) {
            if (activity == null) {
                return;
            }
            if (instance != null && instance.activity == activity) {
                return;
            }
            instance = new Poller(activity);
            View decor = decorOf(activity);
            if (decor != null) {
                decor.postDelayed(instance, 600);
            }
        }

        /** 翻页回调里催一次，让新条目马上被检查。 */
        static void kick() {
            Poller current = instance;
            if (current == null) {
                return;
            }
            View decor = decorOf(current.activity);
            if (decor != null) {
                decor.removeCallbacks(current);
                decor.postDelayed(current, 260);
            }
        }

        @Override
        public void run() {
            try {
                if (activity.isFinishing() || activity.isDestroyed()) {
                    instance = null;
                    return;
                }
                if (!enabled()) {
                    // 三个开关全关，或者配置还没加载完。抖音刚启动时 SharedPreferences
                    // 可能尚未打开，这时不能立刻停轮询，否则用户进设置打开开关后也不生效。
                    if (++idleRounds > 60) {
                        instance = null;
                        return;
                    }
                } else {
                    idleRounds = 0;
                    boolean found = scan(activity);
                    misses = found ? 0 : misses + 1;
                    if (misses > MAX_MISSES) {
                        // 这个页面压根不是信息流，停掉，等下次 onResume 再来。
                        instance = null;
                        return;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "检测异常 " + t);
            }
            View decor = decorOf(activity);
            if (decor != null && instance == this) {
                decor.postDelayed(this, SCAN_INTERVAL);
            }
        }
    }

    private static View decorOf(Activity activity) {
        try {
            return activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 当前正在播的作品模型，给「保存当前视频」用。
     *
     * 必须在主线程调用（要走视图树）。拿不到返回 null —— 调用方应当提示用户
     * "回到播放页再试"，而不是拿一个不知道哪来的模型去下载。
     */
    /** 诊断用：把内部几个锚点的状态拼成一行，排查「拿不到当前作品」时看。 */
    public static String debugState() {
        try {
            int panels;
            synchronized (PANELS) {
                panels = PANELS.size();
            }
            return "panelClass=" + (panelClass == null ? "无" : panelClass.getSimpleName())
                    + " getter=" + (currentAwemeMethod == null ? "无" : currentAwemeMethod.getName())
                    + " pagerField=" + (pagerField == null ? "无" : pagerField.getName())
                    + " panels=" + panels;
        } catch (Throwable t) {
            return "debugState 失败";
        }
    }

    /** 宿主最近一次取「当前作品」拿到的对象，视图树挑不出面板时兜底用。 */
    private static volatile Object sLastAweme;

    public static Object currentAwemeModel() {
        try {
            Activity activity = BalanceMask.currentActivity();
            if (activity == null) {
                return null;
            }
            View decor = decorOf(activity);
            if (decor == null) {
                return null;
            }
            Entry entry = current(decor);
            if (entry != null && entry.aweme != null) {
                return entry.aweme;
            }
            return sLastAweme;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 当前这一条的快照：给「广告模式」用。
     *
     * <p>广告模式要反复问「这条是不是广告、文案是什么」，而每次都要走一遍视图树；
     * 这里把三件事一次拿全，避免一轮轮询里扫三遍。
     * 拿不到（不在信息流 / 页面还没铺好）返回 null，调用方直接跳过这一拍。
     */
    public static final class Snapshot {
        public final String desc;
        public final String aid;
        public final boolean ad;
        /** 是不是短剧内容。给「短剧去广告」判断用，普通过滤不看这个字段。 */
        public final boolean drama;

        Snapshot(String desc, String aid, boolean ad, boolean drama) {
            this.desc = desc;
            this.aid = aid;
            this.ad = ad;
            this.drama = drama;
        }
    }

    public static Snapshot snapshot() {
        try {
            Activity activity = BalanceMask.currentActivity();
            if (activity == null) {
                return null;
            }
            View decor = decorOf(activity);
            if (decor == null) {
                return null;
            }
            Entry entry = current(decor);
            if (entry == null || entry.aweme == null) {
                return null;
            }
            Class<?> type = entry.aweme.getClass();
            boolean ad = bool(field(type, entry.aweme, "isAd"))
                    || field(type, entry.aweme, "awemeRawAd") != null
                    || field(type, entry.aweme, "gdAd") != null;
            String desc = text(field(type, entry.aweme, "desc"));
            if (desc == null) {
                desc = text(call(type, entry.aweme, "getDesc"));
            }
            boolean drama = dramaOf(type, entry.aweme, desc);
            return new Snapshot(desc == null ? "" : desc, entry.aid, ad, drama);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 这条是不是短剧内容。
     *
     * <p>短剧在作品模型里的字段名换过几次：seriesInfo / seriesAd / seriesAdInfo /
     * dramaInfo 都出现过，所以按「字段存在且有值」逐个试，不押某一个 —— 押错一个
     * 字段的表现就是功能在某版上完全不出手，日志里还看不出原因。
     *
     * <p>文案兜底要谨慎：「全集」「第N集」这类词普通作品也写，单独拿来判会把正常
     * 视频划走。调用方只在「已经确认是广告」时才用这个结果（ad &amp;&amp; drama），
     * 所以这里的宽松判定不会误伤普通内容。
     */
    private static boolean dramaOf(Class<?> type, Object aweme, String desc) {
        try {
            for (String name : new String[]{"seriesInfo", "seriesAd", "seriesAdInfo", "dramaInfo"}) {
                if (hasField(type, name) && field(type, aweme, name) != null) {
                    return true;
                }
            }
            if (bool(field(type, aweme, "isSeries"))) {
                return true;
            }
            if (desc == null || desc.isEmpty()) {
                return false;
            }
            return desc.contains("短剧") || desc.contains("微短剧")
                    || desc.contains("大结局") || desc.contains("全集合集");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 广告模式用：把当前这页划走（走的是和内容过滤同一条手势通道，带节流）。 */
    public static boolean skipCurrent(String kind) {
        try {
            Activity activity = BalanceMask.currentActivity();
            if (activity == null) {
                return false;
            }
            View decor = decorOf(activity);
            if (decor == null) {
                return false;
            }
            Entry entry = current(decor);
            if (entry == null) {
                return false;
            }
            if (!allow(kind, entry.aid)) {
                return false;
            }
            swipeNext(decor, entry.pager, kind, entry.aid);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** @return 是否找到了信息流（没找到说明这个页面不是信息流，可以放慢/停止）。 */
    private static boolean scan(Activity activity) {
        View decor = decorOf(activity);
        if (decor == null || !decor.isAttachedToWindow()) {
            return false;
        }
        Entry entry = current(decor);
        if (entry == null) {
            return false;
        }
        String kind = verdict(entry.aweme);
        if (kind == null || !allow(kind, entry.aid)) {
            return true;
        }
        swipeNext(decor, entry.pager, kind, entry.aid);
        return true;
    }

    private static boolean enabled() {
        refreshSettings();
        return skipAd || skipImage || skipLive
                || !filterWords.isEmpty() || !filterAuthors.isEmpty() || minLike > 0;
    }

    /** 开关最多 3 秒生效一次，别在 500ms 的循环里反复读 SharedPreferences。 */
    private static void refreshSettings() {
        long now = SystemClock.uptimeMillis();
        if (now - settingsAt < 3_000L) {
            return;
        }
        settingsAt = now;
        try {
            skipAd = Config.boolViaPrefs(Config.KEY_SKIP_AD);
            skipImage = Config.boolViaPrefs(Config.KEY_SKIP_IMAGE);
            skipLive = Config.boolViaPrefs(Config.KEY_SKIP_LIVE);
            filterWords = Config.filterWords();
            filterAuthors = Config.filterAuthors();
            minLike = Config.filterMinLike();
        } catch (Throwable t) {
            skipAd = false;
            skipImage = false;
            skipLive = false;
            filterWords = Collections.emptyList();
            filterAuthors = Collections.emptyList();
            minLike = 0;
        }
    }

    // ==================================================================
    // 取当前条目
    // ==================================================================

    private static final class Entry {
        final Object aweme;
        final View pager;
        final String aid;

        Entry(Object aweme, View pager, String aid) {
            this.aweme = aweme;
            this.pager = pager;
            this.aid = aid == null ? "" : aid;
        }
    }

    /** 当前正在播的那一条；拿不准就返回 null，宁可不跳也不误跳。 */
    private static Entry current(View decor) {
        Entry fromPanel = fromPanel(decor);
        if (fromPanel != null) {
            return fromPanel;
        }
        return fromPager(decor);
    }

    private static Entry fromPanel(View decor) {
        Class<?> expected = panelClass;
        Method getter = currentAwemeMethod;
        Field field = pagerField;
        if (expected == null || getter == null || field == null) {
            return null;
        }
        List<Object> panels;
        synchronized (PANELS) {
            panels = new ArrayList<Object>(PANELS.keySet());
        }
        Object bestPanel = null;
        Object bestAweme = null;
        View bestPager = null;
        long bestScore = Long.MIN_VALUE;
        Rect decorRect = new Rect();
        if (!decor.getGlobalVisibleRect(decorRect)) {
            return null;
        }
        long minArea = (long) decorRect.width() * decorRect.height() / 5L;
        Object selected = selectedPanel.get();
        Rect visible = new Rect();
        for (Object panel : panels) {
            if (panel == null || !expected.isInstance(panel)) {
                continue;
            }
            try {
                Object rawPager = field.get(panel);
                if (!(rawPager instanceof View)) {
                    continue;
                }
                View pager = (View) rawPager;
                if (!pager.isAttachedToWindow()
                        || pager.getRootView() != decor
                        || !effectivelyVisible(pager, decor)
                        || !pager.getGlobalVisibleRect(visible)) {
                    continue;
                }
                if (!visible.contains(decorRect.centerX(), decorRect.centerY())) {
                    continue;
                }
                long area = (long) visible.width() * visible.height();
                if (area < minArea) {
                    continue;
                }
                long score = (panel == selected ? Long.MAX_VALUE / 2 : 0L) + area;
                if (score > bestScore) {
                    Object aweme = getter.invoke(panel);
                    if (aweme == null) {
                        continue;
                    }
                    bestScore = score;
                    bestPanel = panel;
                    bestAweme = aweme;
                    bestPager = pager;
                }
            } catch (Throwable ignored) {
                // 面板可能在遍历中被回收。
            }
        }
        if (bestAweme == null) {
            return null;
        }
        return new Entry(bestAweme, bestPager, aidOf(bestAweme));
    }

    private static Entry fromPager(View decor) {
        View pager = findPager(decor);
        if (pager == null) {
            return null;
        }
        try {
            Object position = invoke(pager, "getCurrentItem");
            Object adapter = invoke(pager, "getAdapter");
            if (!(position instanceof Number) || adapter == null) {
                return null;
            }
            Method getItem = findGetItem(adapter.getClass());
            if (getItem == null) {
                return null;
            }
            Object aweme = getItem.invoke(adapter, ((Number) position).intValue());
            // 信息流的 adapter 通常是 Fragment 适配器，getItem 返回的是 Fragment。
            // 拿到的不是作品模型就不能当判据，否则会读一堆空字段做出错误结论。
            if (aweme == null || !aweme.getClass().getName().endsWith(".Aweme")) {
                return null;
            }
            return new Entry(aweme, pager, aidOf(aweme));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findGetItem(Class<?> adapterType) {
        for (Method method : allMethods(adapterType)) {
            if ("getItem".equals(method.getName())
                    && method.getParameterCount() == 1
                    && method.getParameterTypes()[0] == int.class) {
                try {
                    method.setAccessible(true);
                } catch (Throwable ignored) {
                    continue;
                }
                return method;
            }
        }
        return null;
    }

    /** 在视图树里找占据屏幕中心、面积最大的 VerticalViewPager。 */
    private static View findPager(View decor) {
        Rect decorRect = new Rect();
        if (!decor.getGlobalVisibleRect(decorRect)) {
            return null;
        }
        long minArea = (long) decorRect.width() * decorRect.height() / 5L;
        return searchPager(decor, decor, decorRect.centerX(), decorRect.centerY(), minArea);
    }

    private static View searchPager(View node, View decor, int centerX, int centerY, long minArea) {
        if (node == null || !node.isAttachedToWindow() || !effectivelyVisible(node, decor)) {
            return null;
        }
        View best = null;
        long bestArea = 0L;
        if (isVerticalPager(node.getClass())) {
            Rect visible = new Rect();
            if (node.getGlobalVisibleRect(visible)
                    && visible.contains(centerX, centerY)) {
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
                View child = searchPager(group.getChildAt(i), decor, centerX, centerY, minArea);
                if (child == null) {
                    continue;
                }
                long childArea = (long) child.getWidth() * child.getHeight();
                // 嵌套时取最内层：外层容器往往也是同类型。
                if (best == null || childArea <= bestArea) {
                    best = child;
                    bestArea = childArea;
                }
            }
        }
        return best;
    }

    private static boolean isVerticalPager(Class<?> type) {
        Class<?> expected = pagerClass;
        if (expected != null) {
            return expected.isAssignableFrom(type);
        }
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().endsWith("VerticalViewPager")) {
                return true;
            }
        }
        return false;
    }

    private static boolean effectivelyVisible(View view, View decor) {
        View current = view;
        while (current != null) {
            if (current.getVisibility() != View.VISIBLE || current.getAlpha() <= 0.05f) {
                return false;
            }
            if (current == decor) {
                return true;
            }
            Object parent = current.getParent();
            if (!(parent instanceof View)) {
                return false;
            }
            current = (View) parent;
        }
        return false;
    }

    // ==================================================================
    // 判定
    // ==================================================================

    /**
     * 判定当前条目的类型，返回中文名；不需要跳过时返回 null。
     *
     * 优先级：广告 → 直播 → 图文。直播预约和电商广告同时带直播标记，
     * 先判广告才能把"广告直播"一起划走（用户只开了广告开关时也生效）。
     */
    private static String verdict(Object aweme) {
        if (judgedTarget.get() == aweme && judgedSettings == settingsAt) {
            // 同一条内容、开关没变：直接用上次结论。
            return judgedResult;
        }
        Class<?> type = aweme.getClass();
        boolean isAd = bool(field(type, aweme, "isAd"));
        Object rawAd = field(type, aweme, "awemeRawAd");
        Object gdAd = field(type, aweme, "gdAd");
        // 只用广告独占标记。asyncAdInfo / linkAdData / adAwemeSource 在普通视频上
        // 也有值（40.8 起每条都填），拿它们判定会把整个信息流跳光。
        boolean ad = isAd || rawAd != null || gdAd != null;

        int awemeType = (int) number(field(type, aweme, "awemeType"), -1);
        observeType(awemeType);
        // 用类型号判定同样要过 typeReliable：万一某版本文这个字段恒为 101，
        // 会把整条信息流都当成直播间划走。
        boolean live = bool(call(type, aweme, "isLive"))
                || (typeReliable && awemeType == 101);

        boolean hostImage = bool(call(type, aweme, "isImage"));
        boolean hostMultiImage = bool(call(type, aweme, "isMultiImage"));
        boolean slides = bool(field(type, aweme, "isSlides"));
        Object images = field(type, aweme, "images");
        Object imageInfos = field(type, aweme, "imageInfos");
        int imageCount = sizeOf(images);
        int imageInfoCount = sizeOf(imageInfos);
        boolean hasImageField = hasField(type, "images") || hasField(type, "imageInfos");

        boolean photo = hostImage || hostMultiImage || slides
                || (typeReliable && (awemeType == 2 || awemeType == 0x44 || awemeType == 0xA3))
                || imageCount > 0 || imageInfoCount > 0;
        // 没有视频轨也算图文（长文章走这条）。字段不存在时不能这么判，
        // 否则会变成"整条流都没有视频"。
        boolean noVideo = false;
        if (!photo && hasField(type, "video")) {
            noVideo = field(type, aweme, "video") == null;
        }

        if (diagCount < 20) {
            diagCount++;
            Logs.add("内容过滤：类型=" + awemeType
                    + " 广告=" + ad
                    + " 直播=" + live
                    + " 图文=" + photo
                    + " 无视频=" + noVideo
                    + " 图片=" + imageCount + "/" + imageInfoCount
                    + (hasImageField ? "" : "(字段缺失)"));
        }

        String result = null;
        if (ad) {
            result = skipAd ? "广告" : null;
        } else if (live) {
            result = skipLive ? "直播" : null;
        } else if (photo || noVideo) {
            result = skipImage ? "图文" : null;
            if (result != null && !photo) {
                // 长文章这类没有视频轨的内容并入图文统计，日志里单独标一下便于排查。
                Logs.add("内容过滤：命中无视频轨内容");
            }
        }
        if (result == null) {
            // 类型没命中，再看用户自己配的条件。
            result = customVerdict(type, aweme);
        }
        judgedTarget = new WeakReference<Object>(aweme);
        judgedResult = result;
        judgedSettings = settingsAt;
        return result;
    }

    /**
     * 用户自定义条件：作者、文案关键词、最低点赞。
     *
     * 三条都只在用户填过之后才生效（默认空/0），所以不会莫名其妙改变别人的信息流。
     * 作者支持按 uid、抖音号、昵称三种方式匹配 —— 用户最可能复制的是昵称。
     */
    private static String customVerdict(Class<?> type, Object aweme) {
        List<String> authors = filterAuthors;
        if (!authors.isEmpty()) {
            Object author = field(type, aweme, "author");
            String nickname = null;
            String uid = null;
            String uniqueId = null;
            if (author != null) {
                Class<?> authorType = author.getClass();
                nickname = text(field(authorType, author, "nickname"));
                uid = text(field(authorType, author, "uid"));
                uniqueId = text(field(authorType, author, "uniqueId"));
            }
            for (String rule : authors) {
                if (rule.equalsIgnoreCase(uid)
                        || rule.equalsIgnoreCase(uniqueId)
                        || (nickname != null && nickname.contains(rule))) {
                    return "作者";
                }
            }
        }
        List<String> words = filterWords;
        if (!words.isEmpty()) {
            String desc = text(field(type, aweme, "desc"));
            if (desc == null) {
                desc = text(call(type, aweme, "getDesc"));
            }
            if (desc != null) {
                for (String word : words) {
                    if (desc.contains(word)) {
                        return "关键词";
                    }
                }
            }
        }
        if (minLike > 0) {
            Object statistics = field(type, aweme, "statistics");
            if (statistics != null) {
                long digg = number(field(statistics.getClass(), statistics, "diggCount"), -1L);
                // 读不到点赞数时按"不过滤"处理，别把整条流误杀。
                if (digg >= 0 && digg < minLike) {
                    return "低赞";
                }
            }
        }
        return null;
    }

    private static String text(Object value) {
        return value instanceof CharSequence ? value.toString() : null;
    }

    /**
     * 监控 awemeType 的取值分布。
     *
     * 踩过的坑：某版本文档说 awemeType=68 是图文，实测**每一帧**读出来都是 68
     * （读到的是视图类型）。如果连续 40 个样本里 38 个相同，就认定这个字段不可信，
     * 停止用类型号判图文，只认图片数组和 isImage()。
     */
    private static void observeType(int type) {
        if (type == lastType) {
            typeRepeats++;
        } else {
            lastType = type;
            typeRepeats = 0;
        }
        typeSamples++;
        if (typeReliable && typeSamples >= 40 && typeRepeats >= 38) {
            typeReliable = false;
            Logs.add("内容过滤：类型号恒为 " + type + "，已停用类型判定");
        }
    }

    private static boolean allow(String kind, String aid) {
        long now = SystemClock.uptimeMillis();
        if (swipeRunning || now - lastSwipeAt < SWIPE_COOLDOWN) {
            return false;
        }
        if (!aid.isEmpty() && aid.equals(lastAid) && now - lastAidAt < SAME_ITEM_GUARD) {
            return false;   // 同一条已经试过，滑动没生效时不要死循环
        }
        if (now < burstPauseUntil) {
            return false;
        }
        if (now - burstStart > BURST_WINDOW) {
            burstStart = now;
            burstCount = 0;
        }
        if (burstCount >= BURST_LIMIT) {
            burstPauseUntil = now + BURST_PAUSE;
            burstCount = 0;
            Logs.add("内容过滤：连续跳过过多，暂停 " + (BURST_PAUSE / 1000) + " 秒");
            return false;
        }
        burstCount++;
        lastAid = aid;
        lastAidAt = now;
        return true;
    }

    // ==================================================================
    // 执行
    // ==================================================================

    private static void swipeNext(View decor, View pager, String kind, String aid) {
        View target = pager != null && pager.isAttachedToWindow() ? pager : decor;
        int width = target.getWidth();
        int height = target.getHeight();
        if (width <= 0 || height <= 0) {
            target = decor;
            width = decor.getWidth();
            height = decor.getHeight();
        }
        if (width <= 0 || height <= 0) {
            return;
        }
        swipeRunning = true;
        lastSwipeAt = SystemClock.uptimeMillis();

        final View view = target;
        final float x = width * 0.5f;
        final float fromY = height * 0.72f;
        final float toY = height * 0.26f;
        final long downTime = SystemClock.uptimeMillis();
        final int steps = 8;

        dispatch(view, downTime, downTime, MotionEvent.ACTION_DOWN, x, fromY);
        for (int i = 1; i <= steps; i++) {
            final int step = i;
            decor.postDelayed(() -> {
                if (!swipeRunning) {
                    return;
                }
                float y = fromY + (toY - fromY) * step / (float) steps;
                int action = step == steps ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                dispatch(view, downTime, SystemClock.uptimeMillis(), action, x, y);
                if (step == steps) {
                    decor.postDelayed(() -> {
                        swipeRunning = false;
                        Config.bumpSkip(kind);
                    }, 300);
                }
            }, i * 22L);
        }
        // 看门狗：手势没走完也要把状态放开，否则之后再也不跳了。
        decor.postDelayed(() -> swipeRunning = false, 1_600L);

        SelfCheck.hit(LIVE_ID, "最近跳过" + kind + (aid.isEmpty() ? "" : " " + aid));
        Logs.add("内容过滤：跳过" + kind
                + (aid.isEmpty() ? "" : " " + aid)
                + "（手势发给 " + view.getClass().getSimpleName() + "）");
    }

    private static void dispatch(View target, long downTime, long when, int action, float x, float y) {
        MotionEvent event = null;
        try {
            event = MotionEvent.obtain(downTime, when, action, x, y, 0);
            target.dispatchTouchEvent(event);
        } catch (Throwable t) {
            Log.w(TAG, "手势派发失败 " + t);
        } finally {
            if (event != null) {
                event.recycle();
            }
        }
    }

    // ==================================================================
    // 反射工具
    // ==================================================================

    private static void remember(Object panel) {
        if (panel != null) {
            synchronized (PANELS) {
                PANELS.put(panel, SystemClock.uptimeMillis());
            }
        }
    }

    private static List<Method> allMethods(Class<?> type) {
        List<Method> methods = new ArrayList<Method>();
        Set<String> seen = new java.util.HashSet<String>();
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                String key = method.getName() + "/" + method.getParameterCount();
                if (seen.add(key)) {
                    try {
                        method.setAccessible(true);
                    } catch (Throwable ignored) {
                        // 少数隐藏方法不允许放开访问，跳过即可。
                    }
                    methods.add(method);
                }
            }
        }
        // 接口里的默认方法和抽象声明也补上（onPageSelected 常来自接口）。
        for (Method method : type.getMethods()) {
            String key = method.getName() + "/" + method.getParameterCount();
            if (seen.add(key)) {
                methods.add(method);
            }
        }
        return methods;
    }

    private static Object field(Class<?> type, Object instance, String name) {
        Field found = findField(type, name);
        if (found == null) {
            return null;
        }
        try {
            return found.get(instance);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean hasField(Class<?> type, String name) {
        return findField(type, name) != null;
    }

    /** 字段查找带缓存：命中/缺失都记下来，避免每次判定都做一次异常控制流。 */
    private static Field findField(Class<?> type, String name) {
        String key = type.getName() + '#' + name;
        Field cached = FIELDS.get(key);
        if (cached != null) {
            return cached;
        }
        if (MISSING_FIELDS.contains(key)) {
            return null;
        }
        Field found = null;
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                found = field;
                break;
            } catch (Throwable ignored) {
                // 往父类找。
            }
        }
        if (found == null) {
            try {
                Field field = type.getField(name);
                field.setAccessible(true);
                found = field;
            } catch (Throwable ignored) {
                // 确实没有这个字段。
            }
        }
        if (found == null) {
            MISSING_FIELDS.add(key);
        } else {
            FIELDS.put(key, found);
        }
        return found;
    }

    private static Object call(Class<?> type, Object instance, String name) {
        Method method = findMethod(type, name);
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(instance);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String name) {
        String key = type.getName() + '#' + name;
        Method cached = METHODS.get(key);
        if (cached != null) {
            return cached;
        }
        if (MISSING_METHODS.contains(key)) {
            return null;
        }
        Method found = null;
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!name.equals(method.getName()) || method.getParameterCount() != 0) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                } catch (Throwable ignored) {
                    continue;
                }
                found = method;
                break;
            }
            if (found != null) {
                break;
            }
        }
        if (found == null) {
            MISSING_METHODS.add(key);
        } else {
            METHODS.put(key, found);
        }
        return found;
    }

    private static Object invoke(Object instance, String name) {
        if (instance == null) {
            return null;
        }
        try {
            Method method = instance.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(instance);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String aidOf(Object aweme) {
        Class<?> type = aweme.getClass();
        Object aid = field(type, aweme, "aid");
        if (aid == null) {
            aid = call(type, aweme, "getAid");
        }
        if (aid == null) {
            aid = call(type, aweme, "getAwemeId");
        }
        return aid == null ? "" : String.valueOf(aid);
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return value instanceof Number && ((Number) value).intValue() != 0;
    }

    private static long number(Object value, long fallback) {
        return value instanceof Number ? ((Number) value).longValue() : fallback;
    }

    private static int sizeOf(Object value) {
        if (value instanceof Collection) {
            return ((Collection<?>) value).size();
        }
        if (value != null && value.getClass().isArray()) {
            return java.lang.reflect.Array.getLength(value);
        }
        return 0;
    }
}
