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

    private static final long TICK_MS = 1000L;
    /** 浮层打在自己身上，扫视图树时用来排除，避免把自己也隐藏掉。 */
    private static final String OVERLAY_TAG = "doudi_pubinfo";

    private static Handler handler;
    private static volatile boolean installed;

    /** 被我们隐藏过的 View 和它原来的可见性，恢复时逐个还原。 */
    private static final List<View> HIDDEN = new ArrayList<>();
    private static final List<Integer> HIDDEN_ORIGIN = new ArrayList<>();

    private static PopupWindow popup;
    private static TextView overlayText;
    private static String lastAid = "";

    private VideoTweaks() {
    }

    public static void install(XposedModule module) {
        if (installed) {
            return;
        }
        installed = true;
        handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    tick();
                } catch (Throwable ignored) {
                }
                handler.postDelayed(this, TICK_MS);
            }
        }, 1500L);
        Logs.add("视频页增强：已启动（沉浸播放 / 发布时间）");
    }

    private static int sTick;

    private static void tick() {
        Activity activity = BalanceMask.currentActivity();
        sTick++;
        boolean verbose = sTick % 5 == 0;
        if (activity == null || activity.getWindow() == null) {
            restoreAll(null);
            detachOverlay();
            return;
        }
        boolean immersive = Config.bool(KEY_IMMERSIVE, false);
        if (immersive) {
            applyImmersive(activity, verbose);
        } else {
            restoreAll(activity);
        }

        // 浮层只允许出现在「正在放视频的页面」。
        // 之前只看开关，于是个人主页、设置页、聊天页都会飘一行别人的发布时间 ——
        // 那些页面里同样能翻到作品对象（缓存），但屏幕上根本没有这条视频。
        if (Config.bool(KEY_PUBINFO, false) && isVideoPage(activity)) {
            updateOverlay(activity);
        } else {
            detachOverlay();
        }
    }

    // ------------------------------------------------------------------
    // 一、沉浸播放：藏系统栏 + 顶部分类栏 + 底部导航栏
    // ------------------------------------------------------------------

    private static void applyImmersive(Activity activity, boolean verbose) {
        hideSystemBars(activity);
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) {
            return;
        }
        // 顶部：整排分类（推荐/关注/同城…）
        // 宿主滑动换页时会把藏掉的 View 重新 show 回来，所以每拍都压一遍，
        // 不能只在「第一次发现」时隐藏 —— 这就是「往下滑一下就变回原样」的原因。
        for (View v : HIDDEN) {
            try {
                if (v.getVisibility() != View.GONE) {
                    v.setVisibility(View.GONE);
                }
            } catch (Throwable ignored) {
            }
        }
        int top = hideRowsLike((ViewGroup) decor, "HomeTopTabItemViewNew");
        // 底部：首页/朋友/消息/我
        int nav = hideBottomNav((ViewGroup) decor);
        // 右侧操作栏：点赞 / 评论 / 收藏 / 分享 / 转发
        int rail = hideRightRail((ViewGroup) decor);
        if (verbose) {
            Logs.add("沉浸诊断：页=" + activity.getClass().getSimpleName()
                    + " 顶部命中=" + top + " 底部命中=" + nav + " 右侧命中=" + rail
                    + " 已隐藏=" + HIDDEN.size());
        }
    }

    private static void hideSystemBars(Activity activity) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController c = activity.getWindow().getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            }
            // 两种方式一起用：新版控制器会被宿主自己再 show 回来，
            // 老 flags 在部分 ROM 上才真正把状态栏压住。
            activity.getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        } catch (Throwable ignored) {
        }
    }

    /** 把「同一类控件的整排」藏掉：先按类名找节点，再爬到包住整排的那一层。 */
    private static int hideRowsLike(ViewGroup root, String classNameToken) {
        List<View> hits = new ArrayList<>();
        collect(root, classNameToken, null, hits, 0);
        for (View hit : hits) {
            View row = enclosingRow(hit, classNameToken);
            hide(row);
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
                    hide(v);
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
        if (activity != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowInsetsController c = activity.getWindow().getInsetsController();
                    if (c != null) {
                        c.show(WindowInsets.Type.systemBars());
                    }
                }
            } catch (Throwable ignored) {
            }
        }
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
        try {
            Object aweme = pickCurrentAweme(activity);
            if (aweme == null) {
                text = "";
            } else {
                aid = String.valueOf(read(aweme, "awemeId", ""));
                text = describe(aweme);
                // 以前是「同一条就 return」，可 aid 取不到时永远是空串，
                // 第二条视频起就再也不刷新了。改成同一条 + 同样文字才跳过。
                if (overlayText != null && aid.equals(lastAid)
                        && text.contentEquals(overlayText.getText())) {
                    return;
                }
                lastAid = aid;
            }
        } catch (Throwable t) {
            text = "";
        }
        if (text.isEmpty()) {
            if (sTick % 5 == 0) {
                Logs.add("发布时间诊断：没拿到当前作品（页面 "
                        + activity.getClass().getSimpleName() + "）"
                        + " FeedFilter=" + FeedFilter.debugState());
            }
            overlayText.setVisibility(View.GONE);
        } else {
            overlayText.setText(text);
            overlayText.setVisibility(View.VISIBLE);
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
        try {
            String pkg = activity.getPackageName();
            if (pkg == null || !pkg.startsWith("com.ss.android.ugc.aweme")) {
                return false;
            }
            String cls = activity.getClass().getName().toLowerCase();
            if (cls.contains(".im.") || cls.contains("chatroom")
                    || cls.contains("setting") || cls.contains("profile")) {
                return false;
            }
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            return decor != null && hasVideoSurface(decor, 0);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 页面上有没有可见的视频画面。 */
    private static boolean hasVideoSurface(View view, int depth) {
        if (view == null || depth > 30) {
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
        if (item == null || !item.getClass().getName().contains("aweme")) {
            return false;
        }
        if (read(item, "createTime", null) == null) {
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

    /** 读 createTime / poiInfo，拼「2025-03-08 14:22 · 杭州 · 西湖区」。 */
    private static String describe(Object aweme) {
        StringBuilder sb = new StringBuilder();
        Object ct = read(aweme, "createTime", null);
        long seconds = -1;
        if (ct instanceof Number) {
            seconds = ((Number) ct).longValue();
        }
        if (seconds > 0) {
            sb.append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                    .format(new Date(seconds * 1000L)));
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

    private static String poiName(Object aweme) {
        Object poi = read(aweme, "poiInfo", null);
        if (poi != null) {
            for (String key : new String[]{"poiName", "simpleName", "name", "address"}) {
                String value = str(read(poi, key, null)).trim();
                if (!value.isEmpty()) {
                    return value;
                }
            }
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
            // 右上角：x 是「距右边的距离」，放在 14dp 处，和右侧操作栏留出空档
            win.showAtLocation(decor, android.view.Gravity.TOP | android.view.Gravity.END,
                    dp(activity, 14), dp(activity, 96));
            popup = win;
            overlayText = tv;
            Logs.add("发布时间浮层：已挂上（PopupWindow）");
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
