package com.doudi.module.hook;

import android.app.Activity;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 分享面板里的「保存本地」——作者关了下载也好、按钮是灰的也好，点它照样无水印存下来。
 *
 * <h3>为什么用「盖一层」而不是改那个按钮</h3>
 * 分享面板底部那一行是横向滚动的 RecyclerView，每一项是个自绘 View，标签放在
 * {@code contentDescription} 里（不是 TextView 的 text）。往那一行里插一项，等于要改它
 * 内部的适配器数据；就算插进去了，用户一横向滚动，我们钉住的按钮就和列表错位了。
 *
 * <p>改成在「保存本地」这一项的矩形上盖一层透明的可点区域：
 * <ul>
 *   <li>按钮是灰的也不影响 —— 灰只说明它自己不响应点击，我们的层在上面照样收得到；</li>
 *   <li>位置是从那一项自己身上量的（{@code getGlobalVisibleRect}），
 *       不同分辨率、不同字号、不同版本的排布都跟着走，不写死坐标；</li>
 *   <li>认的是标签文字（保存本地 / 保存至相册 / 保存视频 / 保存图片），
 *       抖音改顺序、加项都不影响。</li>
 * </ul>
 *
 * <h3>为什么要一直轮询</h3>
 * 面板是随用随建的，没有稳定的生命周期回调可以挂。这里跟着 Activity 的
 * onResume 起一个 500ms 的轻量计时器：先找面板容器（找不到立刻返回），
 * 只有容器在的时候才在它里面找标签，开销可以忽略。
 *
 * <p><b>实现备注</b>：上面「盖一层透明可点区域」是 1.20 之前的做法，现在的路子不一样 ——
 * 直接反射拿到面板 RecyclerView 的 adapter，把它回给宿主的列表里把「保存本地」那一项
 * 的数据对象整个替换成我们自己构造的一项（图标、文案都照抄），点击走我们的 listener。
 * 所以这个类里既没有 addView 也没有 getGlobalVisibleRect，看到这两个词就是旧文档。
 */
public final class ShareSaveBypass {

    private static final String TAG = "DouDi/ShareSave";

    /** 不同版本 / 不同作品类型下这一项的叫法。 */
    private static final String[] LABELS = {
            "保存本地", "保存至相册", "保存视频", "保存图片", "保存到相册"
    };

    private static final String OVERLAY_TAG = "doudi_share_nowm";
    private static final long TICK_MS = 500L;

    /**
     * 连续多少次没命中就停表。
     *
     * <p>以前是 240 次（500ms 一格 = 两分钟），而且每格都要把进程里所有窗口根
     * 整棵树走一遍。会话页那种几千个节点的页面，两分钟不停地在主线程上遍历，
     * 表现就是「点返回没反应」——事件排在后面，要等遍历完才处理。
     *
     * <p>现在：40 格（20 秒）就停，并且下面加了「窗口结构没变就不扫」的短路。
     * 面板本来就是点开分享才出现，20 秒足够覆盖；真没等到，下次 onResume 会重新起表。
     */
    private static final int IDLE_TICKS = 40;

    /** 上一次扫描时的窗口/布局签名。没变就说明面板没开也没关，直接跳过整树遍历。 */
    private static long lastSignature;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static WeakReference<Activity> hosting = new WeakReference<Activity>(null);
    private static View overlay;
    private static View target;
    private static int lastLeft = -1;
    private static int lastTop = -1;
    private static int lastWidth;
    private static int lastHeight;

    private static int idleTicks;
    private static int beat;
    private static boolean ticking;

    private ShareSaveBypass() {
    }

    /**
     * 安装。
     *
     * <p>注意不能用 {@code Activity.onResume}：内容过滤那条链已经 Hook 过它了，
     * 同一个方法在 libxposed 里再挂一次会抛异常，整段安装就断在这里
     * （表现是「什么都不发生、日志也没有一行」）。所以改用 {@code onPostResume}，
     * 它在 onResume 之后、页面真正可见时触发，语义正好。
     */
    public static void install(XposedModule module, ClassLoader loader) {
        android.util.Log.i("DouDiShare", "开始安装 v" + com.doudi.module.BuildConfig.VERSION_CODE);
        hookRecycler(module, loader);
        String used = "onPostResume";
        boolean hooked = hook(module, "onPostResume");
        if (!hooked) {
            used = "onResume";
            hooked = hook(module, "onResume");
        }
        if (!hooked) {
            used = "onWindowFocusChanged";
            hooked = hook(module, "onWindowFocusChanged");
        }
        android.util.Log.i("DouDiShare", hooked ? "已就绪 " + used : "钩子全失败");
    }

    /**
     * 面板底部那行是 RecyclerView，装适配器的那一刻就是「面板刚建好」。
     *
     * <p>比定时轮询准：轮询可能正好错过（面板开着的几秒里轮询没跑到），
     * 而这里每次列表重建都会回调，错不了。回调之后延两拍再量位置，
     * 因为这时候子项还没排版完。
     */
    private static void hookRecycler(XposedModule module, ClassLoader loader) {
        try {
            Class<?> rv = Class.forName("androidx.recyclerview.widget.RecyclerView", false, loader);
            for (java.lang.reflect.Method method : rv.getDeclaredMethods()) {
                if (!method.getName().equals("setAdapter") || method.getParameterCount() != 1) {
                    continue;
                }
                method.setAccessible(true);
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof View) {
                            View view = (View) self;
                            view.postDelayed(() -> arm(view), 220L);
                            view.postDelayed(() -> arm(view), 700L);
                            // 面板是渐显的：底部那一行常常 1 秒后才排版完，
                            // 只补两拍会正好赶在 isShown() 还是 false 的那一瞬间。
                            view.postDelayed(() -> arm(view), 1400L);
                            view.postDelayed(() -> arm(view), 2600L);
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                android.util.Log.i("DouDiShare", "RecyclerView 钩子已挂");
                break;
            }
        } catch (Throwable t) {
            android.util.Log.w("DouDiShare", "RecyclerView 钩子失败 " + t);
        }
    }

    private static void arm(View view) {
        try {
            // 模块自己面板里的 RecyclerView 不用管：整棵树都要跳过
            if (inPanel(view)) {
                return;
            }
            Activity activity = activityOf(view.getContext());
            if (activity != null) {
                // ★ 2026-12-13 极速版实测：面板底部那一行本身就是 RecyclerView，
                // 它的 rootView 就是分享面板所在的那个窗口。直接从自己的 rootView
                // 起扫比反射 WindowManagerGlobal 稳得多（极速版上 mViews 只反射到
                // 1 个 Activity decor，面板窗口根本没进列表，之前一直「没找到保存项」）。
                View root = view.getRootView();
                if (root instanceof ViewGroup && root != view
                        && syncOn(activity, (ViewGroup) root)) {
                    return;
                }
                sync(activity);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 这个 View 是不是在模块自己的面板窗口里（面板根或其子节点）。 */
    private static boolean inPanel(View view) {
        View panel = com.doudi.module.ui.PanelBuilder.panelRoot();
        if (panel == null || view == null) {
            return false;
        }
        View current = view;
        for (int i = 0; i < 64 && current != null; i++) {
            if (current == panel) {
                return true;
            }
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /** 只在指定窗口根里找并接管；找不到返回 false，交给全进程窗口通道。 */
    private static boolean syncOn(Activity activity, ViewGroup root) {
        try {
            if (!Config.saveNoWatermark()) {
                return false;
            }
            if (inPanel(root)) {
                return false;
            }
            View found = findSaveItem(root);
            if (found != null && found.isShown()) {
                return attachTo(activity, root, found);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Activity activityOf(android.content.Context context) {
        android.content.Context current = context;
        while (current instanceof android.content.ContextWrapper) {
            if (current instanceof Activity) {
                return (Activity) current;
            }
            current = ((android.content.ContextWrapper) current).getBaseContext();
        }
        return BalanceMask.currentActivity();
    }

    private static boolean hook(XposedModule module, String name) {
        try {
            java.lang.reflect.Method method;
            if ("onWindowFocusChanged".equals(name)) {
                method = Activity.class.getDeclaredMethod(name, boolean.class);
            } else {
                method = Activity.class.getDeclaredMethod(name);
            }
            method.setAccessible(true);
            module.hook(method).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof Activity) {
                        start((Activity) self);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            return true;
        } catch (Throwable t) {
            android.util.Log.w("DouDiShare", "钩子 " + name + " 失败 " + t);
            return false;
        }
    }

    /** 信息流轮询那边每 500ms 顺手调一次，算是第二条保底通道。 */
    public static void tick(Activity activity) {
        try {
            armShareHint(activity);
            // 和计时器那条一样：结构没变就不做整树遍历，只在开关刚变时才扫。
            long sig = signature(activity);
            if (sig == lastSignature && overlay == null) {
                return;
            }
            lastSignature = sig;
            boolean found = sync(activity);
            long now = System.currentTimeMillis();
            if (now - lastTickLog > 8000L) {
                lastTickLog = now;
                Logs.add("分享面板：轮询通道 容器="
                        + (panelBox(decorOf(activity)) != null ? "有" : "无")
                        + " 命中=" + (found ? "有" : "无"));
            }
        } catch (Throwable ignored) {
        }
    }

    private static long lastTickLog;

    /** 已经挂过触摸监听的分享按钮，避免每秒重复 set。 */
    private static final java.util.WeakHashMap<View, Boolean> ARMED =
            new java.util.WeakHashMap<View, Boolean>();
    private static long lastArmAt;

    /**
     * 给视频页那个「分享」箭头挂一个旁听：按下不算数，抬起时才提示一句。
     *
     * <p>为什么不在面板的「保存本地」上贴东西：那一整行是 Lynx 自绘的，
     * 进程里翻遍了也只有 DecorView 一个根，没有可以覆盖的子 View。
     * 所以改成在用户点分享的这一刻先说清楚：灰的也能点，存的是无水印。
     */
    private static void armShareHint(Activity activity) {
        long now = System.currentTimeMillis();
        if (now - lastArmAt < 1500L) {
            return;
        }
        lastArmAt = now;
        ViewGroup decor = decorOf(activity);
        if (decor == null) {
            return;
        }
        View share = findShareButton(decor, 0);
        if (share == null || ARMED.containsKey(share)) {
            return;
        }
        ARMED.put(share, Boolean.TRUE);
        share.setOnTouchListener((view, event) -> {
            if (event.getAction() == android.view.MotionEvent.ACTION_UP) {
                // 返回 false：不消费事件，分享面板照常弹出
                SaveHint.busy("灰的「保存本地」也能点，存的是无水印");
                view.postDelayed(SaveHint::hide, 5200L);
            }
            return false;
        });
    }

    private static View findShareButton(View view, int depth) {
        if (depth > 40) {
            return null;
        }
        try {
            CharSequence desc = view.getContentDescription();
            if (desc != null && view.isShown() && view.isClickable()) {
                String text = desc.toString();
                if (text.contains("分享") && !text.contains("分享给")) {
                    return view;
                }
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View found = findShareButton(group.getChildAt(i), depth + 1);
                    if (found != null) {
                        return found;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 诊断：把面板这一块的真实视图树打出来。
     *
     * <p>uiautomator 看到的是无障碍树，Lynx 会把节点「虚拟」出来 —— 那上面有
     * 标签文字，但宿主里根本没有对应的 View，盖不上去。所以只能在宿主里自己走一遍。
     */
    public static void probe() {
        Activity activity = BalanceMask.currentActivity();
        if (activity == null) {
            Logs.add("分享面板诊断：没有当前页面");
            return;
        }
        ViewGroup decor = decorOf(activity);
        if (decor == null) {
            Logs.add("分享面板诊断：没有 decor");
            return;
        }
        View box = panelBox(decor);
        Logs.add("分享面板诊断：容器=" + (box == null
                ? "无（按 function_container / kgm 都没找到）"
                : box.getClass().getName() + ' ' + rectOf(box)));
        dumpTree(box != null ? box : decor, 0, 0, box != null ? 80 : 140);
        Logs.add("分享面板诊断：结束");
    }

    private static int dumpTree(View view, int depth, int count, int cap) {
        if (view == null || count >= cap || depth > 24) {
            return count;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) {
            sb.append("·");
        }
        sb.append(view.getClass().getSimpleName());
        try {
            int id = view.getId();
            if (id != View.NO_ID) {
                sb.append('#').append(view.getResources().getResourceEntryName(id));
            }
        } catch (Throwable ignored) {
        }
        CharSequence desc = view.getContentDescription();
        if (desc != null && desc.length() > 0) {
            sb.append(" desc=").append(desc);
        }
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) {
                sb.append(" text=").append(text);
            }
        }
        sb.append(' ').append(rectOf(view)).append(" shown=").append(view.isShown());
        Logs.add(sb.toString());
        count++;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                count = dumpTree(group.getChildAt(i), depth + 1, count, cap);
            }
        }
        return count;
    }

    private static String rectOf(View view) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return "[" + at[0] + ',' + at[1] + " " + view.getWidth() + 'x' + view.getHeight() + ']';
    }

    /**
     * 窗口/布局的轻量指纹：窗口根个数 + decor 子节点数。
     *
     * <p>分享面板不管做成独立窗口还是页内底部弹层，这两项至少有一个会变。
     * 取这两项不需要遍历视图树，代价可以忽略。
     */
    private static long signature(Activity activity) {
        int roots;
        try {
            roots = roots(activity).size();
        } catch (Throwable t) {
            roots = 0;
        }
        ViewGroup decor = decorOf(activity);
        int kids = decor == null ? 0 : decor.getChildCount();
        return ((long) roots << 20) ^ ((long) kids * 31L);
    }

    private static void start(Activity activity) {
        hosting = new WeakReference<Activity>(activity);
        idleTicks = 0;
        if (ticking) {
            return;
        }
        ticking = true;
        MAIN.postDelayed(TICK, TICK_MS);
    }

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            Activity activity = hosting.get();
            if (activity == null) {
                ticking = false;
                remove();
                return;
            }
            if (activity.isFinishing()
                    || (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed())) {
                ticking = false;
                remove();
                return;
            }
            boolean found = false;
            try {
                // 结构没变就不扫：分享面板一开，要么多一个窗口根，要么 decor 的子节点变了。
                // 两者都没变，说明屏幕上根本没出现/消失面板，整树遍历纯属浪费主线程。
                long sig = signature(activity);
                if (sig != lastSignature || overlay != null) {
                    lastSignature = sig;
                    found = sync(activity);
                }
            } catch (Throwable ignored) {
            }
            if (++beat >= 20) {
                beat = 0;
                Logs.add("分享面板：心跳 容器=" + (panelBox(decorOf(activity)) != null ? "有" : "无")
                        + " 命中=" + (found ? "有" : "无"));
            }
            if (found) {
                idleTicks = 0;
            } else if (++idleTicks > IDLE_TICKS) {
                // 四分钟没见到面板：停表，下次 onResume 再起。
                ticking = false;
                remove();
                return;
            }
            MAIN.postDelayed(this, TICK_MS);
        }
    };

    /**
     * 对齐一次。返回 true 表示面板里的保存项在屏上。
     *
     * <p>面板关掉时顺手把「分享面板给的作品」清掉：那个模型只对当前这一次面板有效，
     * 留着会让信息流页上的按钮存错视频。
     */
    private static boolean sync(Activity activity) {
        if (!Config.saveNoWatermark()) {
            remove();
            return false;
        }
        // 分享面板在部分版本上是**独立窗口**（PopupWindow / 自建 WindowManager 视图），
        // 挂在 Activity 的 decor 下根本找不到。所以把进程里所有窗口根都扫一遍。
        for (ViewGroup root : roots(activity)) {
            View found = findSaveItem(root);
            if (found != null && found.isShown()) {
                if (attachTo(activity, root, found)) {
                    return true;
                }
            }
        }
        noteMiss();
        remove();
        VideoSaver.clearShareAweme();
        return false;
    }

    private static boolean attachTo(Activity activity, ViewGroup root, View found) {
        int[] rootAt = new int[2];
        root.getLocationOnScreen(rootAt);
        Rect visible = new Rect();
        if (!found.getGlobalVisibleRect(visible) || visible.width() <= 0 || visible.height() <= 0) {
            return false;
        }
        ViewGroup decor = root;
        int left = visible.left - rootAt[0];
        int top = visible.top - rootAt[1];
        int width = visible.width();
        int height = visible.height();

        if (overlay != null && target == found && overlay.getParent() == decor
                && overlay.isAttachedToWindow()
                && left == lastLeft && top == lastTop
                && width == lastWidth && height == lastHeight) {
            return true;
        }
        remove();
        return attach(activity, decor, found, left, top, width, height);
    }

    private static long lastMissAt;

    /**
     * 面板开着却找不到保存项时，把容器里的东西打出来一次。
     *
     * <p>只在「容器找得到」的时候记 —— 那时面板确实开着，属于真异常；
     * 平时面板没开时容器也没有，不算问题，不刷屏。
     */
    private static void noteMiss() {
        long now = System.currentTimeMillis();
        if (now - lastMissAt < 6000L) {
            return;
        }
        Activity activity = hosting.get();
        if (activity == null) {
            return;
        }
        lastMissAt = now;
        List<ViewGroup> roots = roots(activity);
        StringBuilder sb = new StringBuilder("分享面板：没找到保存项 窗口数=")
                .append(roots.size());
        for (ViewGroup root : roots) {
            sb.append(' ').append(root.getClass().getSimpleName()).append(rectOf(root));
        }
        Logs.add(sb.toString());
    }

    /**
     * 进程里所有窗口根：Activity 的 decor + 各个 PopupWindow / 独立窗口。
     *
     * <p>分享面板不一定长在 Activity 上：不少版本是自建窗口，只从 decor 里找永远找不到。
     * WindowManagerGlobal.mViews 是这些窗口的唯一公共入口。
     */
    private static List<ViewGroup> roots(Activity activity) {
        List<ViewGroup> out = new ArrayList<ViewGroup>();
        ViewGroup decor = decorOf(activity);
        if (decor != null) {
            out.add(decor);
        }
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object instance = wmg.getMethod("getInstance").invoke(null);
            Field field = wmg.getDeclaredField("mViews");
            field.setAccessible(true);
            Object views = field.get(instance);
            if (views instanceof List) {
                List<?> list = (List<?>) views;
                Object[] snapshot;
                synchronized (list) {
                    snapshot = list.toArray();
                }
                for (Object root : snapshot) {
                    // mViews 里存的就是根 View（Android 全版本如此），
                    // 之前一律按 ViewRootImpl 去读 mView 字段，结果每个都读成 null ——
                    // 极速版上窗口数一直显示 1，面板那个窗口等于从没被扫过。
                    Object view = root instanceof View ? root : memberOf(root, "mView");
                    if (view instanceof ViewGroup && !out.contains(view)) {
                        out.add((ViewGroup) view);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 读字段的简化版（只给窗口根用，读不到就算了）。 */
    private static Object memberOf(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field field = c.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean attach(Activity activity, ViewGroup decor, View item,
                                  int left, int top, int width, int height) {
        FrameLayout layer = new FrameLayout(activity);
        layer.setTag(OVERLAY_TAG);
        layer.setClickable(true);
        layer.setOnClickListener(v -> onTap(activity, item));

        // 层本身透明：只接点击，不遮挡面板原来的图标。
        // 顶上用红字盖住那行灰掉的「保存本地」文字 —— 一眼就能看出这里可以无水印存。
        TextView label = new TextView(activity);
        label.setText("无水印");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        label.setTextColor(Color.parseColor("#FF2D55"));
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, 0, 0, dp(activity, 2));
        FrameLayout.LayoutParams labelParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        // 贴着底部：正常这一项是「上面圆形图标 + 下面一行文字」
        labelParams.gravity = Gravity.BOTTOM;
        label.setBackground(null);
        layer.addView(label, labelParams);

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width, height);
        params.leftMargin = left;
        params.topMargin = top;
        try {
            decor.addView(layer, params);
            overlay = layer;
            target = item;
            lastLeft = left;
            lastTop = top;
            lastWidth = width;
            lastHeight = height;
            Logs.add("分享面板：保存项已接管（" + labelOf(item) + "）");
            return true;
        } catch (Throwable t) {
            Logs.add("分享面板：接管失败 " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static void onTap(Activity activity, View item) {
        Logs.add("无水印保存：点了分享面板的「" + labelOf(item) + "」");
        VideoSaver.saveFromShare(activity);
        // 和抖音自己的行为一致：点完把面板收起来。只在面板还在的时候发返回键，
        // 免得连按两下直接把信息流也退了。
        MAIN.postDelayed(() -> {
            try {
                if (item.isAttachedToWindow() && item.isShown()) {
                    AutoNav.back(activity);
                }
            } catch (Throwable ignored) {
            }
        }, 400L);
    }

    public static void remove() {
        View layer = overlay;
        overlay = null;
        target = null;
        lastLeft = -1;
        lastTop = -1;
        lastWidth = 0;
        lastHeight = 0;
        if (layer == null) {
            return;
        }
        try {
            ViewGroup parent = (ViewGroup) layer.getParent();
            if (parent != null) {
                parent.removeView(layer);
            }
        } catch (Throwable ignored) {
        }
    }

    // ==================================================================
    // 找那一项
    // ==================================================================

    /**
     * 在视图树里找标签是「保存本地」的那一项。
     *
     * <p>先找面板容器（`function_container`），找到就只在容器里搜；找不到再退回整棵树的
     * 广度优先。深度上限和节点上限都是防呆：正常一层容器里不超过十个节点。
     */
    private static View findSaveItem(View decor) {
        View box = panelBox(decor);
        View hit = search(box != null ? box : decor, box != null ? 60 : 4000);
        if (hit != null) {
            return clickableAncestor(hit);
        }
        View retry = box != null ? search(decor, 4000) : null;
        return retry == null ? null : clickableAncestor(retry);
    }

    /**
     * 从标签文字往上找真正能吃点击的那一层。
     *
     * <p>抖音这一项的结构是「可点 ViewGroup（圆形图标 + 文字）」里套一个
     * {@code clickable=false} 的 TextView，标签文字在 TextView 上。
     * 盖在 28px 高的文字上根本点不到图标，所以要么找准父层，要么全白搭。
     * 极速版实测父层 bounds = [620,2041][807,2245]，clickable=true。
     */
    private static View clickableAncestor(View label) {
        View current = label;
        for (int i = 0; i < 4 && current != null; i++) {
            if (current.isClickable() && current.isShown()) {
                return current;
            }
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return label;
    }

    /** 面板底部那一行的容器；拿不到返回 null。 */
    private static View panelBox(View decor) {
        try {
            int id = idOf(decor, "function_container");
            if (id != 0) {
                View view = decor.findViewById(id);
                if (view != null && view.isShown()) {
                    return view;
                }
            }
            id = idOf(decor, "kgm");
            if (id != 0) {
                View view = decor.findViewById(id);
                if (view != null && view.isShown()) {
                    return view;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static View search(View root, int cap) {
        if (root == null) {
            return null;
        }
        ArrayDeque<View> queue = new ArrayDeque<View>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && visited < cap) {
            View view = queue.poll();
            visited++;
            if (view == null) {
                continue;
            }
            // 模块自己的面板（独立 Dialog 窗口）里全是说明文字和开关，绝不接管：
            // 之前把「会话表情包保存」那行描述（含「保存」「相册」）当成了分享面板的
            // 保存项，盖上一层透明层，用户点开关实际触发的是「无水印保存」。
            if (view == com.doudi.module.ui.PanelBuilder.panelRoot()) {
                continue;
            }
            if (!OVERLAY_TAG.equals(view.getTag()) && isSaveLabel(view)) {
                return view;
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (child != null) {
                        queue.add(child);
                    }
                }
            }
        }
        return null;
    }

    private static boolean isSaveLabel(View view) {
        String text = labelOf(view);
        if (text.isEmpty()) {
            return false;
        }
        for (String candidate : LABELS) {
            if (candidate.equals(text)) {
                return true;
            }
        }
        // 兜底：新版可能叫「保存到本地」「保存视频到相册」之类。
        //
        // 必须是「短标签 + 以保存开头」：真正的分享面板项就 2~8 个字、都是「保存…」。
        // 以前只看 contains("保存") + 关键词，把面板里的功能说明
        // （「…菜单里出现「保存表情」，可存到相册」）、提示语
        // （「正在保存 1 张图片…」「发布成功后将保存内容至本地」）全当成保存项接管了。
        if (text.length() > 8 || !text.startsWith("保存")) {
            return false;
        }
        if (text.contains("…") || text.contains("...") || text.contains("，")
                || text.contains(",") || text.contains("。") || text.contains("「")
                || text.contains("“") || text.contains("\"")) {
            return false;
        }
        return text.contains("本地") || text.contains("相册") || text.contains("视频")
                || text.contains("图片");
    }

    private static String labelOf(View view) {
        CharSequence desc = view.getContentDescription();
        String text = desc == null ? "" : desc.toString().trim();
        if (!text.isEmpty()) {
            return text;
        }
        if (view instanceof TextView) {
            CharSequence value = ((TextView) view).getText();
            if (value != null) {
                return value.toString().trim();
            }
        }
        return "";
    }

    /**
     * 按名字取 id：模块和宿主不在一个包里，拿不到它的 R，只能查表。
     *
     * <p>包名不能写死 —— 原先写的是 {@code com.ss.android.ugc.aweme}，
     * 火山版（{@code com.ss.android.ugc.live}）和极速版（{@code ...aweme.lite}）
     * 上这个查询永远返回 0，panelBox 一直拿不到容器，全靠后面那圈 4000 节点的
     * 全树兜底扫。现在先从 View 的 Context 取真实包名，取不到再退到「不限定包名」。
     */
    private static int idOf(View host, String name) {
        if (host == null) {
            return 0;
        }
        try {
            Resources resources = host.getResources();
            String pkg = null;
            try {
                android.content.Context ctx = host.getContext();
                if (ctx != null) {
                    pkg = ctx.getPackageName();
                }
            } catch (Throwable ignored) {
            }
            if (pkg != null && !pkg.isEmpty()) {
                int id = resources.getIdentifier(name, "id", pkg);
                if (id != 0) {
                    return id;
                }
            }
            return resources.getIdentifier(name, "id", null);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static ViewGroup decorOf(Activity activity) {
        try {
            View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            return decor instanceof ViewGroup ? (ViewGroup) decor : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int dp(Activity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }
}
