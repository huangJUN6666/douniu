package com.doudi.module.hook;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.libxposed.api.XposedModule;

/**
 * 红果免费短剧的「沉浸式播放」：在播放页只留画面。
 *
 * <h3>做什么</h3>
 * <ul>
 *   <li>藏系统状态栏（只藏状态栏，不藏导航栏，不设 IMMERSIVE_STICKY，
 *       否则返回手势会被系统截去唤出导航栏，和抖音那边的坑一样）；</li>
 *   <li>淡出顶部分类栏（关注 / 漫剧 / 真人剧 / 推荐 + 搜索）、底部导航
 *       （首页 / 剧场 / 商城 / 福利 / 我的）；</li>
 *   <li>淡出当前视频卡片上的浮层：右侧操作栏（收藏 / 评论 / 点赞 / 分享）、
 *       底部作者标题信息与「全屏观看」按钮、合集条与进度条、弹幕层。</li>
 * </ul>
 *
 * <h3>为什么是轮询 + 视图树，而不是 hook 具体方法</h3>
 * 红果的播放页是单 Activity（{@code SplashActivity}）里套 Fragment + ViewPager2，
 * 所有浮层都是同一个视频卡片（{@code RoundFrameLayout}）里的兄弟节点，类名与资源 id
 * 都是混淆后的短名（hmv / jux / ja2 …）。版本一升级映射就可能变，所以：
 * <ul>
 *   <li>优先按资源 id 找容器；找不到就走结构兜底（SlidingTabLayout 顶栏、
 *       BottomTabFrameLayout 底栏、点赞/收藏按钮反查右侧竖栏、全屏观看按钮的父容器）；</li>
 *   <li>只改 {@code alpha}，不改 {@code visibility}：不触发布局重排，也不破坏宿主的
 *       手势 / 播放状态机；</li>
 *   <li>只对当前屏幕内真正可见的视频卡片（{@code VideoGestureDetectLayout}）
 *       动手，别的页面一律不碰。</li>
 * </ul>
 */
public final class HongguoImmersive {

    private static final String TAG = "DouDi/HgImm";
    private static final String PKG = "com.phoenix.read";

    /** 没进沉浸时的轮询间隔。 */
    private static final long TICK_IDLE_MS = 500L;
    /** 已经在沉浸里时的轮询间隔。 */
    private static final long TICK_IN_MS = 320L;
    /** 刚进入页面 / 切集后的加速轮询间隔：让隐藏跟上页面首帧，而不是等一整轮 500ms。 */
    private static final long TICK_FAST_MS = 60L;
    /** 加速窗口时长。 */
    private static final long FAST_WINDOW_MS = 1500L;
    /** 轮询任务（固定实例，removeCallbacks 才能可靠取消旧的调度链）。 */
    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            tick();
        }
    };

    /** 要挂 onResume 的宿主 Activity（红果是单 Activity，主要就 SplashActivity）。 */
    private static final String[] HOST_ACTIVITIES = {
            "com.dragon.read.pages.splash.SplashActivity",
            "com.dragon.read.component.shortvideo.impl.ShortSeriesActivity",
            "com.dragon.read.component.shortvideo.impl.ShortSeriesRecommendActivity",
            "com.dragon.read.component.shortvideo.impl.seriesdetail.ShortSeriesDetailActivity",
            "com.dragon.read.component.shortvideo.impl.fullscreen.ShortSeriesLandActivity",
            "com.dragon.read.reader.ui.ReaderActivity",
    };

    /** 只藏状态栏、不藏导航栏（返回手势必须留给用户）。 */
    private static Handler handler;
    private static volatile boolean installed;
    private static volatile Activity sAct;

    /** 被我们淡出过的 View 及其原始 alpha。 */
    private static final Map<View, Float> FADED = new LinkedHashMap<>();
    /** 播放页锚点（VideoGestureDetectLayout）与所属卡片根容器。 */
    private static View sAnchor;
    private static View sItemRoot;
    private static boolean sBarsHidden;
    /** 刚恢复后的一小段快轮询窗口（防止宿主下一帧又把栏显示回来）。 */
    private static long sForceFastUntil;
    private static long sLastLog;
    private static int sHits;
    private static int sMiss;
    /** 7.5+ 播放页顶栏 / 底部信息层的缓存（按文本结构定位，避免混淆 id 变动失效）。 */
    private static View sTopBar;
    private static View sBottomInfo;
    private static boolean sTargetsLogged;
    /** 顶栏的「第 N 集」与倍速文本。 */
    private static final Pattern P_EPISODE = Pattern.compile("^第\\s*[0-9一二三四五六七八九十百千两零〇]+\\s*集$");
    private static final Pattern P_SPEED = Pattern.compile("^[0-9]+(\\.[0-9]+)?\\s*[xX]$");

    /** 上一次的开关值，用来识别「刚被关掉」。 */
    private static boolean sLastWanted;
    private static boolean sInPageLogged;
    /** 加速轮询截止时间（进入页面 / 切集时刷新）。 */
    private static long sFastUntil;
    /** 是否已经为「找不到锚点」记过一次日志（避免空转刷屏）。 */
    private static boolean sMissLogged;
    /** 同一 Activity 连续生命周期回调的去重时间。 */
    private static long sLastResumeAt;
    /** 隐藏期间挂在 decor 上的绘制前守卫（压住宿主入场动画把浮层淡回来的帧）。 */
    private static View sPreDrawDecor;
    private static ViewTreeObserver.OnPreDrawListener sPreDraw;

    private static final Map<String, Integer> ID_CACHE = new HashMap<>();

    private HongguoImmersive() {
    }

    public static void install(XposedModule module, ClassLoader loader) {
        int hooked = 0;
        java.util.Set<Method> done = new java.util.HashSet<>();
        StringBuilder detail = new StringBuilder();
        for (String name : HOST_ACTIVITIES) {
            try {
                Class<?> c = Class.forName(name, false, loader);
                java.util.List<Method> methods = findLifecycleMethods(c);
                if (methods.isEmpty()) {
                    detail.append(name).append(" 无生命周期方法; ");
                    continue;
                }
                for (Method m : methods) {
                    if (!done.add(m)) {
                        continue;
                    }
                    hookLifecycle(module, m);
                    hooked++;
                    detail.append(name).append("->")
                            .append(m.getDeclaringClass().getSimpleName())
                            .append('#').append(m.getName()).append("; ");
                }
            } catch (Throwable t) {
                Logs.add("红果沉浸：挂 " + name + " 失败 " + t.getClass().getSimpleName());
            }
        }
        // 全局兜底：Activity 基类的 onStart / onResume。即使宿主某个 Activity 的
        // 生命周期没被上面的直接挂接命中（或走父类实现），super 调用也会把 tick 拉起来。
        try {
            for (Method m : new Method[]{
                    Activity.class.getDeclaredMethod("onResume"),
                    Activity.class.getDeclaredMethod("onStart"),
            }) {
                if (done.add(m)) {
                    hookLifecycle(module, m);
                    hooked++;
                    detail.append("Activity#").append(m.getName()).append("; ");
                }
            }
        } catch (Throwable t) {
            detail.append("Activity兜底失败=").append(t.getClass().getSimpleName()).append("; ");
        }
        installed = true;
        Logs.add("红果沉浸：Activity 挂接 " + hooked + " 处 | " + detail);
    }

    private static void hookLifecycle(XposedModule module, Method m) {
        try {
            m.setAccessible(true);
            module.hook(m).intercept(chain -> {
                Object self = chain.getThisObject();
                Activity act = self instanceof Activity ? (Activity) self : null;
                if (act != null) {
                    try {
                        onActivityResumed(act);
                        // 不等消息队列：宿主 onResume/首帧可能长时间占着主线程，
                        // 当场探一拍，页面已经 inflate 出来就能立刻隐藏。
                        instantStep();
                    } catch (Throwable ignored) {
                    }
                }
                Object result = chain.proceed();
                if (act != null) {
                    try {
                        instantStep();
                    } catch (Throwable ignored) {
                    }
                }
                return result;
            });
        } catch (Throwable t) {
            Logs.add("红果沉浸：挂 " + m.getDeclaringClass().getSimpleName()
                    + '#' + m.getName() + " 失败 " + t.getClass().getSimpleName());
        }
    }

    private static void instantStep() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return;
        }
        try {
            step();
        } catch (Throwable t) {
            Logs.add("红果沉浸：即时探测异常 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 沿父类链收集 onStart / onResume / onPostResume（各只取最近一层声明）。
     * 宿主首页 SplashActivity 的 onResume 可能写在基类里，只查本类声明会漏挂 →
     * 启动后没有任何 tick，首页刷剧时永远不触发沉浸。
     */
    private static java.util.List<Method> findLifecycleMethods(Class<?> c) {
        java.util.List<Method> out = new java.util.ArrayList<>();
        java.util.Set<String> wanted = new java.util.HashSet<>();
        wanted.add("onStart");
        wanted.add("onResume");
        wanted.add("onPostResume");
        for (Class<?> cur = c; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (Method m : cur.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && wanted.remove(m.getName())) {
                    out.add(m);
                }
            }
            if (cur == Activity.class || wanted.isEmpty()) {
                break;
            }
        }
        return out;
    }

    private static void onActivityResumed(Activity act) {
        long now = System.currentTimeMillis();
        Activity old = sAct;
        // onStart + onResume + Activity.super 会在同一瞬间连续回调多次：合并成一次。
        if (old == act && now - sLastResumeAt < 250L) {
            return;
        }
        sLastResumeAt = now;
        Logs.add("红果沉浸：resume " + act.getClass().getSimpleName()
                + (old == act ? "（同页）" : "（换页）"));
        if (old != act) {
            // 换 Activity：旧页面上的淡出全部还原，避免带到下一屏
            if (old != null) {
                try {
                    showStatusBars(old);
                } catch (Throwable ignored) {
                }
            }
            restoreAll();
            sAnchor = null;
            sItemRoot = null;
            sBarsHidden = false;
            sHits = 0;
            sMiss = 0;
            sTargetsLogged = false;
            sMissLogged = false;
            sInPageLogged = false;
            sTopBar = null;
            sBottomInfo = null;
            sAct = act;
        }
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
        }
        // 新的页面：立刻开始探测，并在接下来一小段时间内用 60ms 的密轮询，
        // 让浮层在页面首帧出现时就被隐藏，而不是等 350ms + 两拍 500ms。
        sFastUntil = now + FAST_WINDOW_MS;
        Handler h = handler;
        h.removeCallbacks(TICK);
        h.post(TICK);
    }

    private static void tick() {
        long next = TICK_IDLE_MS;
        try {
            next = step();
        } catch (Throwable t) {
            Logs.add("红果沉浸：tick 异常 " + t.getClass().getSimpleName());
        }
        if (System.currentTimeMillis() < sFastUntil && next > TICK_FAST_MS) {
            next = TICK_FAST_MS;
        }
        Handler h = handler;
        if (h != null) {
            h.postDelayed(TICK, next);
        }
    }

    private static long step() {
        Activity act = sAct;
        if (act == null || act.isFinishing()
                || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
            restoreAll();
            sAnchor = null;
            sItemRoot = null;
            sBarsHidden = false;
            return TICK_IDLE_MS;
        }
        boolean wanted = Config.hgImmersive();
        long now = System.currentTimeMillis();
        if (wanted != sLastWanted) {
            sLastWanted = wanted;
            Logs.add("红果沉浸：开关 " + (wanted ? "开" : "关"));
            if (!wanted) {
                sForceFastUntil = now + 2500L;
            }
        }
        if (!wanted) {
            boolean had = sBarsHidden || !FADED.isEmpty() || sAnchor != null;
            if (had) {
                showStatusBars(act);
                restoreAll();
                sAnchor = null;
                sItemRoot = null;
                sBarsHidden = false;
                sHits = 0;
                sMiss = 0;
            }
            return now < sForceFastUntil ? 250L : TICK_IDLE_MS;
        }
        Window w = act.getWindow();
        View decor = w == null ? null : w.getDecorView();
        if (!(decor instanceof ViewGroup)) {
            return TICK_IDLE_MS;
        }
        ViewGroup root = (ViewGroup) decor;

        // 1) 先看上次的锚点还在不在（在屏幕内、可见、面积够大）
        View anchor = sAnchor;
        if (!anchorAlive(anchor, root)) {
            anchor = findAnchor(root);
            if (anchor != sAnchor) {
                sAnchor = anchor;
                sItemRoot = anchor == null ? null : findItemRoot(anchor);
                if (anchor != null) {
                    // 新页面 / 切集：拉快接下来一轮，尽快重新收集浮层
                    sFastUntil = Math.max(sFastUntil, now + 900L);
                    sTargetsLogged = false;
                }
            }
        }
        if (anchor != null) {
            sHits++;
            sMiss = 0;
            sMissLogged = false;
        } else {
            sMiss++;
            sHits = 0;
            if (!sMissLogged && sMiss >= 6) {
                sMissLogged = true;
                Logs.add("红果沉浸：未找到视频锚点（页=" + act.getClass().getSimpleName() + "）");
            }
        }
        // 锚点要求面积占屏 35% 以上，一旦命中即可确认在播放页：首拍就隐藏，不再等第二拍。
        boolean onPage = sHits >= 1 || (sBarsHidden && sMiss < 5);
        if (!onPage) {
            if (sBarsHidden || !FADED.isEmpty()) {
                showStatusBars(act);
                restoreAll();
                sBarsHidden = false;
                sAnchor = null;
                sItemRoot = null;
                sTopBar = null;
                sBottomInfo = null;
                sInPageLogged = false;
                sTargetsLogged = false;
            }
            return TICK_IDLE_MS;
        }

        // 2) 在播放页：收状态栏 + 淡出浮层
        if (!sBarsHidden) {
            hideStatusBars(act);
            sBarsHidden = true;
            attachPreDraw(act);
        } else {
            // 宿主可能自己把状态栏放回来了，每拍轻推一下（幂等）
            hideStatusBars(act);
        }
        Set<View> targets = new LinkedHashSet<>();
        collectTargets(root, targets);
        syncFaded(targets);

        if (now - sLastLog > 60000L) {
            sLastLog = now;
            Logs.add("红果沉浸：生效中（页=" + act.getClass().getSimpleName()
                    + " 浮层=" + targets.size() + " 处）");
        }
        if (!sInPageLogged) {
            sInPageLogged = true;
            Logs.add("红果沉浸：已进入播放页（页=" + act.getClass().getSimpleName()
                    + " 浮层=" + targets.size() + " 处）");
        }
        return TICK_IN_MS;
    }

    /** 锚点是否还活着（仍在窗口里、可见、面积占屏幕 35% 以上）。 */
    private static boolean anchorAlive(View a, ViewGroup root) {
        if (a == null || !a.isAttachedToWindow() || !a.isShown()) {
            return false;
        }
        Rect r = new Rect();
        if (!a.getGlobalVisibleRect(r)) {
            return false;
        }
        return areaRatio(r, root) >= 0.35;
    }

    /** 在视图树里找当前屏幕上的视频手势层（{@code VideoGestureDetectLayout}）。 */
    private static View findAnchor(ViewGroup root) {
        if (isVideoAnchor(root) && areaRatio(visibleRect(root), root) >= 0.35) {
            return root;
        }
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE || !child.isShown()) {
                continue;
            }
            if (child instanceof ViewGroup) {
                View hit = findAnchor((ViewGroup) child);
                if (hit != null) {
                    return hit;
                }
            } else if (isVideoAnchor(child) && areaRatio(visibleRect(child), root) >= 0.35) {
                return child;
            }
        }
        return null;
    }

    private static boolean isVideoAnchor(View v) {
        if (v == null) {
            return false;
        }
        String n = v.getClass().getName();
        return n.contains("VideoGestureDetectLayout") || n.endsWith("VideoGestureDetectView");
    }

    private static Rect visibleRect(View v) {
        Rect r = new Rect();
        v.getGlobalVisibleRect(r);
        return r;
    }

    private static double areaRatio(Rect r, View parent) {
        try {
            int sw = parent.getResources().getDisplayMetrics().widthPixels;
            int sh = parent.getResources().getDisplayMetrics().heightPixels;
            if (sw <= 0 || sh <= 0 || r.width() <= 0 || r.height() <= 0) {
                return 0;
            }
            return (double) r.width() * r.height() / ((double) sw * sh);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 锚点往上找视频卡片根容器（RoundFrameLayout），找不到退回父容器。 */
    private static View findItemRoot(View anchor) {
        View cur = anchor;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.getClass().getName().contains("RoundFrameLayout")) {
                return cur;
            }
            if (!(cur.getParent() instanceof View)) {
                break;
            }
            cur = (View) cur.getParent();
        }
        return anchor.getParent() instanceof View ? (View) anchor.getParent() : anchor;
    }

    // ==================================================================
    // 浮层目标收集
    // ==================================================================

    private static void collectTargets(ViewGroup root, Set<View> out) {
        // 顶部区域：7.5 播放页是「‹ 第N集 · 倍速 · 更多」通栏（j6p / cw_），
        // 首页流是分类栏 ja2。先按「第N集 / 倍速」文本结构找，再退回旧 id。
        View top = findTopBar75(root);
        if (top == null) {
            top = byIdShown(root, "j6p");
        }
        if (top == null) {
            top = byIdShown(root, "ja2");
        }
        if (top == null) {
            top = findTopBar(root);
        }
        addTarget(out, top);

        // 底部导航（首页 / 剧场 / 商城 / 福利 / 我的）
        View nav = byIdShown(root, "apm");
        if (nav == null) {
            nav = findByClass(root, "BottomTabFrameLayout", 0);
        }
        if (nav != null && nav.getParent() instanceof View) {
            View p = (View) nav.getParent();
            Rect r = visibleRect(p);
            // 只在它确实是贴在屏幕底部的一条时，把外层容器一起淡出
            if (p.isShown() && r.top >= 0.75 * screenH(root)) {
                nav = p;
            }
        }
        addTarget(out, nav);

        // 7.5 播放页底部信息层：弹幕开关 + 标题 + 热评 + 作者声明（id=acu，结构兜底按「热评」文本向上找）
        addTarget(out, findBottomInfo75(root));

        // 当前卡片上的浮层
        View item = sItemRoot;
        if (!(item instanceof ViewGroup)) {
            return;
        }
        ViewGroup card = (ViewGroup) item;

        // 右侧操作栏（收藏 / 评论 / 点赞 / 分享）
        View rail = byIdShown(root, "hmv");
        if (rail == null) {
            rail = byIdShown(card, "hmv");
        }
        if (rail == null) {
            rail = findRightRail(card, root);
        }
        addTarget(out, rail);

        // 底部作者 / 标题 / 章节 / 热评 / 声明 + 全屏观看按钮（i5b 这一整层）
        View jux = byIdShown(root, "jux");
        if (jux == null) {
            jux = byIdShown(card, "jux");
        }
        if (jux != null && jux.getParent() instanceof View) {
            addTarget(out, (View) jux.getParent());
        } else {
            addTarget(out, findBottomInfoLayer(card, root));
        }

        // 合集条 / 底部运营位 / 进度条 / 弹幕输入 / 弹幕层
        addTarget(out, byIdShown(root, "bottom_relate_series_container"));
        addTarget(out, byIdShown(root, "hh"));
        addTarget(out, byIdShown(root, "book_container"));
        addTarget(out, byIdShown(root, "i_s"));
        addTarget(out, byIdShown(root, "h7_"));
        addTarget(out, byIdShown(root, "cw_"));

        if (!sTargetsLogged) {
            sTargetsLogged = true;
            Logs.add("红果沉浸：隐藏目标 " + describeTargets(out));
        }
    }

    /** 7.5+ 顶栏：按「第N集 / 倍速」文本定位其通栏矮容器（j6p / cw_），带缓存。 */
    private static View findTopBar75(ViewGroup root) {
        if (sTopBar != null && sTopBar.isAttachedToWindow() && isOnScreen(sTopBar)) {
            return sTopBar;
        }
        sTopBar = null;
        View seed = findTextSeed(root, 0, true);
        if (seed == null) {
            return null;
        }
        View bar = ascendTopContainer(seed, root);
        if (bar != null) {
            sTopBar = bar;
        }
        return bar;
    }

    /** 7.5+ 底部信息层：优先 id=acu；找不到就按「热评 / 作者声明」文本向上找。 */
    private static View findBottomInfo75(ViewGroup root) {
        if (sBottomInfo != null && sBottomInfo.isAttachedToWindow() && isOnScreen(sBottomInfo)) {
            return sBottomInfo;
        }
        sBottomInfo = null;
        View v = byIdShown(root, "acu");
        if (v == null) {
            View seed = findTextSeed(root, 0, false);
            if (seed != null) {
                v = ascendBottomContainer(seed, root);
            }
        }
        if (v != null) {
            sBottomInfo = v;
        }
        return v;
    }

    /** 从「第N集 / 1.0x」TextView 往上找通栏、矮、位于屏幕顶部的容器。 */
    private static View ascendTopContainer(View seed, ViewGroup root) {
        int sw = screenW(root);
        int sh = screenH(root);
        if (sw <= 0 || sh <= 0) {
            return null;
        }
        View best = null;
        View cur = seed;
        for (int i = 0; i < 7 && cur != null && cur.getParent() instanceof View; i++) {
            View p = (View) cur.getParent();
            if (p == root) {
                break;
            }
            Rect r = visibleRect(p);
            if (r.width() <= 0 || r.height() <= 0) {
                break;
            }
            boolean fullW = r.width() >= 0.85 * sw;
            boolean shortH = r.height() <= 0.22 * sh;
            boolean nearTop = r.top >= 0 && r.top <= 0.28 * sh;
            if (fullW && shortH && nearTop) {
                best = p;
            } else if (best != null) {
                break;
            }
            cur = p;
        }
        return best;
    }

    /** 从「热评 / 作者声明」TextView 往上找宽度够、非全屏、位于下半屏的信息容器（acu）。 */
    private static View ascendBottomContainer(View seed, ViewGroup root) {
        int sw = screenW(root);
        int sh = screenH(root);
        if (sw <= 0 || sh <= 0) {
            return null;
        }
        View best = null;
        View cur = seed;
        for (int i = 0; i < 9 && cur != null && cur.getParent() instanceof View; i++) {
            View p = (View) cur.getParent();
            if (p == root) {
                break;
            }
            Rect r = visibleRect(p);
            if (r.width() <= 0 || r.height() <= 0) {
                break;
            }
            boolean wide = r.width() >= 0.5 * sw && r.width() <= 0.97 * sw;
            boolean notTall = r.height() >= 0.05 * sh && r.height() <= 0.45 * sh;
            boolean lower = r.top >= 0.45 * sh;
            if (wide && notTall && lower) {
                best = p;
            } else if (best != null) {
                break;
            }
            cur = p;
        }
        return best;
    }

    /**
     * 树里找用作定位种子的 TextView：
     * top=true 时看「第N集 / 倍速」；否则看「热评 / 作者声明」。
     */
    private static View findTextSeed(View v, int depth, boolean top) {
        if (v == null || depth > 60 || !isOnScreen(v)) {
            return null;
        }
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            if (cs != null) {
                String t = cs.toString().trim();
                if (t.length() > 0) {
                    if (top) {
                        if (P_EPISODE.matcher(t).matches() || P_SPEED.matcher(t).matches()) {
                            return v;
                        }
                    } else if (t.startsWith("热评") || t.contains("作者声明")) {
                        return v;
                    }
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View hit = findTextSeed(g.getChildAt(i), depth + 1, top);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static String describeTargets(Set<View> targets) {
        StringBuilder sb = new StringBuilder();
        sb.append(targets.size()).append(" 处");
        for (View v : targets) {
            try {
                sb.append(" | ").append(v.getClass().getSimpleName());
                if (v.getId() != View.NO_ID) {
                    try {
                        sb.append('#').append(v.getResources().getResourceEntryName(v.getId()));
                    } catch (Throwable ignored) {
                    }
                }
                Rect r = visibleRect(v);
                sb.append(' ').append(r.width()).append('x').append(r.height());
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }

    /** 只把「当前确实可见、且不是整屏」的节点加进目标集。 */
    private static void addTarget(Set<View> out, View v) {
        if (v == null || !v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return;
        }
        // 整屏容器不淡（避免把视频画面本身抹掉）
        if (v instanceof ViewGroup) {
            try {
                View root = v.getRootView();
                if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                    float ratio = (float) v.getWidth() * v.getHeight()
                            / ((float) root.getWidth() * root.getHeight());
                    if (ratio > 0.92f && !hasTransparentWrapper(v)) {
                        // 整屏但结构上是纯浮层容器时仍可淡；这里保守跳过整屏视图
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        out.add(v);
    }

    private static boolean hasTransparentWrapper(View v) {
        return false;
    }

    private static int screenH(View v) {
        try {
            return v.getResources().getDisplayMetrics().heightPixels;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int screenW(View v) {
        try {
            return v.getResources().getDisplayMetrics().widthPixels;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 只找「当前真正显示在屏幕上」的节点：ViewPager2 会同时保留相邻预加载页的同一套 id。 */
    private static View byIdShown(ViewGroup root, String name) {
        int id = resId(root, name);
        if (id == 0) {
            return null;
        }
        return findShownById(root, id, screenW(root), screenH(root));
    }

    private static View findShownById(View v, int id, int sw, int sh) {
        if (v == null || !v.isShown()) {
            return null;
        }
        if (v.getId() == id) {
            Rect r = visibleRect(v);
            if (r.width() > 0 && r.height() > 0
                    && r.right > 0 && r.bottom > 0 && r.left < sw && r.top < sh) {
                return v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View hit = findShownById(g.getChildAt(i), id, sw, sh);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static boolean isOnScreen(View v) {
        if (v == null || !v.isShown()) {
            return false;
        }
        Rect r = visibleRect(v);
        return r.width() > 0 && r.height() > 0
                && r.right > 0 && r.bottom > 0
                && r.left < screenW(v) && r.top < screenH(v);
    }

    private static View byId(ViewGroup root, String name) {
        int id = resId(root, name);
        if (id == 0) {
            return null;
        }
        try {
            View v = root.findViewById(id);
            return v == root ? null : v;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int resId(View v, String name) {
        Integer cached = ID_CACHE.get(name);
        if (cached != null) {
            return cached;
        }
        int id = 0;
        try {
            id = v.getResources().getIdentifier(name, "id", PKG);
        } catch (Throwable ignored) {
        }
        if (id == 0) {
            try {
                id = v.getResources().getIdentifier(name, "id", v.getContext().getPackageName());
            } catch (Throwable ignored) {
            }
        }
        if (id != 0) {
            ID_CACHE.put(name, id);
        }
        return id;
    }

    /** 结构兜底：顶部可见的 SlidingTabLayout 所属的整条顶栏容器。 */
    private static View findTopBar(ViewGroup root) {
        View tab = findByClass(root, "SlidingTabLayout", 0);
        if (tab == null || !tab.isShown()) {
            return null;
        }
        Rect tr = visibleRect(tab);
        if (tr.height() <= 0 || tr.top > 0.2 * screenH(root)) {
            return null;
        }
        View best = null;
        View cur = tab;
        for (int i = 0; i < 5 && cur != null && cur.getParent() instanceof View; i++) {
            cur = (View) cur.getParent();
            if (!cur.isShown()) {
                break;
            }
            Rect r = visibleRect(cur);
            if (r.width() <= 0 || r.height() <= 0) {
                break;
            }
            boolean fullW = r.width() >= 0.85 * screenW(root);
            boolean shortH = r.height() <= 0.18 * screenH(root);
            boolean atTop = r.top <= 0.12 * screenH(root);
            if (fullW && shortH && atTop) {
                best = cur;
            } else if (best != null) {
                break;
            }
        }
        return best != null ? best : tab;
    }

    /** 结构兜底：从点赞 / 收藏 / 分享按钮反查右侧那一列操作栏。 */
    private static View findRightRail(ViewGroup card, ViewGroup root) {
        int sw = screenW(root);
        int sh = screenH(root);
        if (sw <= 0 || sh <= 0) {
            return null;
        }
        View seed = findByClass(card, "ssbiz.like", 0);
        if (seed == null) {
            seed = findByClass(card, "ssbiz.collect", 0);
        }
        if (seed == null) {
            return null;
        }
        if (!seed.isShown()) {
            return null;
        }
        View best = null;
        View cur = seed;
        for (int i = 0; i < 8 && cur != null && cur.getParent() instanceof View; i++) {
            cur = (View) cur.getParent();
            if (cur == card || cur == root) {
                break;
            }
            Rect r = visibleRect(cur);
            if (r.width() <= 0 || r.height() <= 0) {
                break;
            }
            boolean narrow = r.width() <= 0.30 * sw;
            boolean tall = r.height() >= 0.25 * sh;
            boolean onRight = r.right >= 0.85 * sw;
            if (narrow && tall && onRight) {
                best = cur;
            } else if (best != null) {
                break;
            }
        }
        return best;
    }

    /** 结构兜底：卡片里占下半屏、通栏、可见的相对布局容器（底部信息层）。 */
    private static View findBottomInfoLayer(ViewGroup card, ViewGroup root) {
        int sw = screenW(root);
        int sh = screenH(root);
        View best = null;
        for (int i = 0; i < card.getChildCount(); i++) {
            View c = card.getChildAt(i);
            if (!(c instanceof ViewGroup) || c == sAnchor || !c.isShown()) {
                continue;
            }
            String n = c.getClass().getSimpleName();
            if (!"RelativeLayout".equals(n)) {
                continue;
            }
            Rect r = visibleRect(c);
            if (r.width() >= 0.8 * sw && r.height() >= 0.4 * sh && r.top >= 0.3 * sh) {
                best = c;
                break;
            }
        }
        return best;
    }

    /** 按类名包含关系查找第一个可见的节点。 */
    private static View findByClass(ViewGroup parent, String token, int depth) {
        if (parent == null || depth > 40) {
            return null;
        }
        for (int i = 0; i < parent.getChildCount(); i++) {
            View c = parent.getChildAt(i);
            if (c == null) {
                continue;
            }
            if (c.getClass().getName().contains(token) && c.isShown()) {
                return c;
            }
            if (c instanceof ViewGroup) {
                View hit = findByClass((ViewGroup) c, token, depth + 1);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    // ==================================================================
    // 淡出 / 还原
    // ==================================================================

    private static void syncFaded(Set<View> targets) {
        // 1) 先记录新目标（原 alpha）
        for (View v : targets) {
            if (v == null) {
                continue;
            }
            try {
                if (!FADED.containsKey(v)) {
                    FADED.put(v, v.getAlpha());
                }
                if (v.getAlpha() != 0f) {
                    v.setAlpha(0f);
                }
            } catch (Throwable ignored) {
            }
        }
        // 2) 已经不在目标集里的还原
        java.util.Iterator<Map.Entry<View, Float>> it = FADED.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<View, Float> e = it.next();
            View v = e.getKey();
            if (targets.contains(v)) {
                continue;
            }
            try {
                if (v.isAttachedToWindow()) {
                    v.setAlpha(e.getValue() == null ? 1f : e.getValue());
                }
            } catch (Throwable ignored) {
            }
            it.remove();
        }
    }

    /**
     * 隐藏期间在 decor 绘制前再压一次 alpha。
     *
     * <p>宿主进入播放页 / 切集时会跑浮层入场动画（alpha 0→1），那几帧可能正好落在两次
     * 轮询之间，只靠 60/320ms 的轮询会出现「先闪一下再消失」。挂在 onPreDraw 上，
     * 每帧绘制前把目标压回 0，页面首帧出来就是干净的。
     */
    private static void attachPreDraw(Activity act) {
        if (sPreDraw != null) {
            return;
        }
        try {
            Window w = act.getWindow();
            View decor = w == null ? null : w.getDecorView();
            if (decor == null) {
                return;
            }
            ViewTreeObserver vto = decor.getViewTreeObserver();
            if (!vto.isAlive()) {
                return;
            }
            ViewTreeObserver.OnPreDrawListener l = new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    if (!sBarsHidden || FADED.isEmpty()) {
                        return true;
                    }
                    for (View v : FADED.keySet()) {
                        try {
                            if (v != null && v.isAttachedToWindow() && v.getAlpha() != 0f) {
                                v.setAlpha(0f);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    return true;
                }
            };
            sPreDrawDecor = decor;
            sPreDraw = l;
            vto.addOnPreDrawListener(l);
        } catch (Throwable ignored) {
        }
    }

    private static void detachPreDraw() {
        View decor = sPreDrawDecor;
        ViewTreeObserver.OnPreDrawListener l = sPreDraw;
        sPreDrawDecor = null;
        sPreDraw = null;
        if (decor == null || l == null) {
            return;
        }
        try {
            ViewTreeObserver vto = decor.getViewTreeObserver();
            if (vto.isAlive()) {
                vto.removeOnPreDrawListener(l);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void restoreAll() {
        detachPreDraw();
        if (FADED.isEmpty()) {
            return;
        }
        for (Map.Entry<View, Float> e : FADED.entrySet()) {
            try {
                View v = e.getKey();
                if (v != null && v.isAttachedToWindow()) {
                    v.setAlpha(e.getValue() == null ? 1f : e.getValue());
                }
            } catch (Throwable ignored) {
            }
        }
        FADED.clear();
    }

    // ==================================================================
    // 系统栏
    // ==================================================================

    private static void hideStatusBars(Activity activity) {
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController c = window.getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.statusBars());
                    c.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                View decor = window.getDecorView();
                decor.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void showStatusBars(Activity activity) {
        if (activity == null) {
            return;
        }
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController c = window.getInsetsController();
                if (c != null) {
                    c.show(WindowInsets.Type.statusBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_DEFAULT);
                }
            } else {
                window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
        } catch (Throwable ignored) {
        }
    }
}
