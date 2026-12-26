package com.doudi.module.hook;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.diag.SelfCheck;
import com.doudi.module.util.Logs;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 抖音主题：给宿主界面换主题色（宿主进程内生效）。
 *
 * <h3>做法</h3>
 * 不 hook 抖音任何业务方法，也不碰数据：只按视图结构找到「主界面底部导航栏」，
 * 在视图层做三件轻量的事：
 * <ul>
 *   <li>底栏换肤：把底栏背景换成圆角主题渐变（可半透明毛玻璃），选中项图标与文字用强调色；</li>
 *   <li>界面强调色：首页顶部标签等品牌红（#FE2C55 一类）文字统一换成主题色；</li>
 *   <li>关掉就按原样恢复：改了哪个控件、原来是什么颜色/背景/滤镜，全都记着。</li>
 * </ul>
 *
 * <h3>为什么按文案找底栏，而不是写死类名 / 资源 id</h3>
 * 抖音每个版本的类名、资源 id 都会改；只有「首页 / 朋友 / 消息 / 我」这几个标签文案
 * 是给用户看的，跨版本稳定。按「屏幕底部、高度一条栏、里面至少 3 个标签」定位，
 * 不依赖任何混淆名。
 *
 * <h3>为什么只做视图层</h3>
 * 改颜色/背景/滤镜不改布局、不改抖音状态机，出问题最坏也只是「没变色」，
 * 不会把宿主弄崩。所有异常都在 tick 里吞掉并记日志。
 */
public final class DouyinTheme {

    private static final String TAG = "DouDi/DyTheme";
    /** 自检运行回执 id */
    private static final String LIVE_ID = "dytheme";
    /** 连续多少拍没找到底栏就在自检里报异常（约 25 × 0.9s ≈ 22 秒） */
    private static final int MISS_ISSUE_STREAK = 25;
    /** 轮询间隔：换主题色、切标签后最迟一拍跟上。 */
    private static final long TICK_MS = 900L;
    /** 没找到底栏时，两次扫描之间至少间隔这么久，避免在非主界面空转扫树。 */
    private static final long FIND_GAP_MS = 1500L;
    /** 已找到底栏时的复检间隔（防底栏被重建）。 */
    private static final long REVALIDATE_MS = 3000L;
    /** 首页文字强调色扫描的节流（每 N 拍扫一次）。 */
    private static final int PAGE_TINT_EVERY = 3;

    /** 底栏标签文案：标准版「首页 / 朋友 / 消息 / 我」，其余是跨版本兜底。 */
    private static final Set<String> TAB_TEXTS = new HashSet<>(Arrays.asList(
            "首页", "朋友", "消息", "我", "商城", "团购", "精选", "同城"));

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean sStarted;

    /** 最近一次绑定的底栏。 */
    private static WeakReference<View> sBoundBar;
    private static WeakReference<Activity> sBarActivity;
    /** 我们换上去的底栏背景，以及它替换掉的原始背景。 */
    private static Drawable sBarBg;
    private static Drawable sBarBgOrig;
    private static String sBarBgSig = "";
    /** 选中项（靠 isSelected 状态或品牌红文字识别，识别不到时沿用上一次）。 */
    private static WeakReference<TextView> sSelectedLabel;
    private static int sUnselectedColor;
    private static boolean sUnselectedKnown;
    private static PorterDuffColorFilter sAccentFilter;
    private static int sFilterAccent;
    /** 上一拍用的强调色：换了主题色时，把已经染过色的页面文字一起改过去。 */
    private static int sAppliedAccent;

    /** 改过的控件 → 原值。WeakHashMap：页面销毁后不吊住视图。 */
    private static final WeakHashMap<TextView, SavedColor> sBarText = new WeakHashMap<>();
    private static final WeakHashMap<ImageView, ColorFilter> sBarIcons = new WeakHashMap<>();
    private static final WeakHashMap<TextView, SavedColor> sPageText = new WeakHashMap<>();

    private static long sLastFindAt;
    private static boolean sApplied;
    private static boolean sIdleLogged;
    private static int sTickCount;
    /** 连续没定位到底栏的拍数（自检异常判定用） */
    private static int sMissStreak;
    /** 最近一次上报给自检的生效签名，避免每拍都刷命中次数 */
    private static String sHitSig = "";

    private DouyinTheme() {
    }

    public static void install() {
        if (sStarted) {
            return;
        }
        sStarted = true;
        // 自检登记：开关开着但一直找不到底栏 / 定位到却未命中，自检页要能看出来
        SelfCheck.watch(LIVE_ID, "抖音主题", "抖音主题",
                () -> Features.on(Features.THEME) && Config.bool(Config.KEY_DY_THEME_ON, false),
                DouyinTheme::restart);
        MAIN.postDelayed(TICK, 1500L);
        Logs.add("抖音主题：引擎已装载（面板里打开「抖音主题」后生效）");
    }

    /**
     * 自检页「重启此功能」：恢复原样并清掉绑定缓存，下一拍重新找底栏、重新套主题。
     * 不新增轮询循环（TICK 一直在跑），避免重复定时器。
     */
    public static void restart() {
        MAIN.post(() -> {
            try {
                restoreAll();
            } catch (Throwable ignored) {
            }
            sBoundBar = null;
            sBarActivity = null;
            sLastFindAt = 0L;
            sMissStreak = 0;
            sIdleLogged = false;
            sHitSig = "";
        });
    }

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            if (!sStarted) {
                return;
            }
            try {
                tick();
            } catch (Throwable t) {
                Log.w(TAG, "tick 失败", t);
            }
            MAIN.postDelayed(this, TICK_MS);
        }
    };

    private static void tick() {
        boolean on = Config.bool(Config.KEY_DY_THEME_ON, false);
        if (!on) {
            if (sApplied || !sBarText.isEmpty() || !sPageText.isEmpty() || sBarBg != null) {
                restoreAll();
                Logs.add("抖音主题：已关闭，抖音界面已恢复原样");
            }
            sIdleLogged = false;
            sMissStreak = 0;
            sHitSig = "";
            SelfCheck.clearIssue(LIVE_ID);
            return;
        }
        Activity a = ActivityTracker.current();
        if (a == null || a.isFinishing() || a.isDestroyed() || a.getWindow() == null) {
            return;
        }
        View decor = a.getWindow().getDecorView();
        if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0) {
            return;
        }
        // 会话页 / 非主界面没有底栏，靠「找不找得到底栏」自然跳过，不再额外扫一遍 ChatPage。
        step(a, decor);
    }

    private static void step(Activity a, View decor) {
        boolean barOn = Config.bool(Config.KEY_DY_THEME_BAR, true);
        boolean glass = Config.bool(Config.KEY_DY_THEME_GLASS, true);
        boolean tintOn = Config.bool(Config.KEY_DY_THEME_TINT, true);
        int accent = Config.integer(Config.KEY_DY_THEME_ACCENT, 0xFFFE2C55);
        if ((accent >>> 24) == 0) {
            accent |= 0xFF000000;
        }
        float density = a.getResources().getDisplayMetrics().density;

        View bar = currentBar(decor, a, density);
        if (bar == null) {
            sMissStreak++;
            if (sMissStreak == MISS_ISSUE_STREAK) {
                SelfCheck.issue(LIVE_ID, "连续 " + sMissStreak + " 拍未定位到底栏（约 "
                        + (sMissStreak * TICK_MS / 1000) + " 秒）；"
                        + "若当时停在抖音首页底部导航，可能这个版本需要适配");
            }
            if (!sIdleLogged) {
                sIdleLogged = true;
                Logs.add("抖音主题：已开启，当前页面未识别到底栏（停在抖音首页底部导航时生效）");
            }
            // 当前不在主界面：不动旧页面的东西，也不硬恢复 —— 回到主页会再次套上。
            return;
        }
        sIdleLogged = false;
        sMissStreak = 0;
        SelfCheck.clearIssue(LIVE_ID);

        if (barOn) {
            applyBarBg(bar, accent, isDarkBar(bar), glass, density);
        } else {
            restoreBarBg();
        }

        applyBarTabs(bar, accent, barOn);

        sTickCount++;
        boolean accentChanged = accent != sAppliedAccent;
        if (tintOn) {
            if (accentChanged || sTickCount % PAGE_TINT_EVERY == 0) {
                applyPageAccent(decor, bar, accent);
            }
        } else if (!sPageText.isEmpty()) {
            restorePageText();
        }
        sAppliedAccent = accent;

        if (!sApplied) {
            sApplied = true;
            Logs.add("抖音主题：已应用到抖音主界面（主题色=#" + hex(accent)
                    + " 底栏=" + (barOn ? "开" : "关")
                    + " 毛玻璃=" + (glass ? "开" : "关")
                    + " 强调色=" + (tintOn ? "开" : "关") + "）");
        }
        // 运行回执：真正在界面上生效才算命中；签名不变时只记第一次，避免每拍刷次数
        String sig = Integer.toHexString(accent) + "|" + barOn + "|" + glass + "|" + tintOn;
        if (!sig.equals(sHitSig)) {
            sHitSig = sig;
            SelfCheck.hit(LIVE_ID, "主题 #" + hex(accent) + (barOn ? " · 底栏" : "")
                    + (glass && barOn ? "+毛玻璃" : "") + (tintOn ? " · 强调色" : ""));
        }
    }

    /* ---------------------------------------------------------- 找底栏 */

    private static View currentBar(View decor, Activity a, float density) {
        long now = SystemClock.uptimeMillis();
        View bar = sBoundBar == null ? null : sBoundBar.get();
        Activity act = sBarActivity == null ? null : sBarActivity.get();
        boolean alive = bar != null && act == a && bar.isAttachedToWindow() && bar.isShown() && bar.getWidth() > 0;
        if (alive) {
            if (now - sLastFindAt < REVALIDATE_MS) {
                return bar;
            }
        } else if (now - sLastFindAt < FIND_GAP_MS) {
            return null;
        }
        sLastFindAt = now;

        int[] loc = new int[2];
        decor.getLocationOnScreen(loc);
        int screenW = decor.getWidth();
        int screenBottom = loc[1] + decor.getHeight();
        if (screenW <= 0 || screenBottom <= 0) {
            return null;
        }
        View found = findBottomBar(decor, screenW, screenBottom, density);
        if (found == null) {
            return null;
        }
        if (bar != found) {
            // 换了新的底栏视图（宿主重建或换了页面）：先恢复旧底栏，再套新的。
            restoreBarOnly();
            sBoundBar = new WeakReference<>(found);
            sBarActivity = new WeakReference<>(a);
            sUnselectedKnown = false;
            sUnselectedColor = 0;
            sSelectedLabel = null;
            sBarBg = null;
            sBarBgOrig = null;
            sBarBgSig = "";
        }
        return found;
    }

    private static View findBottomBar(View decor, int screenW, int screenBottom, float density) {
        Finder finder = new Finder(screenW, screenBottom, density);
        finder.walk(decor, 0);
        return finder.best;
    }

    /** 视图树扫描器：挑「最靠下、够宽、够矮、至少含 3 个底栏标签」的容器。 */
    private static final class Finder {
        final int screenW;
        final int screenBottom;
        final float density;
        View best;
        int bestScore = -1;
        long bestArea = Long.MAX_VALUE;

        Finder(int screenW, int screenBottom, float density) {
            this.screenW = screenW;
            this.screenBottom = screenBottom;
            this.density = density;
        }

        int px(float dp) {
            return Math.round(dp * density);
        }

        void walk(View v, int depth) {
            if (v == null || depth > 64 || !(v instanceof ViewGroup)) {
                return;
            }
            ViewGroup g = (ViewGroup) v;
            // 不可见的子树不用往下找：底栏一定是显示状态。
            if (!g.isShown()) {
                return;
            }
            check(g);
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                walk(g.getChildAt(i), depth + 1);
            }
        }

        void check(ViewGroup g) {
            int w = g.getWidth();
            int h = g.getHeight();
            if (w < screenW * 0.6f || h < px(34f) || h > px(140f)) {
                return;
            }
            Rect r = new Rect();
            if (!g.getGlobalVisibleRect(r)) {
                return;
            }
            // 必须在屏幕底部一条带里：底边离屏幕底不超过 170dp，顶边不低于 300dp。
            if (r.bottom < screenBottom - px(170f)) {
                return;
            }
            if (r.top < screenBottom - px(300f)) {
                return;
            }
            Set<String> seen = new HashSet<>();
            countLabels(g, seen, 0);
            if (seen.size() < 3) {
                return;
            }
            int score = seen.size();
            long area = (long) w * h;
            // 标签越多越好；同样多时取面积最小的（最贴近底栏本身，而不是外层容器）。
            if (score > bestScore || (score == bestScore && area < bestArea)) {
                bestScore = score;
                bestArea = area;
                best = g;
            }
        }

        void countLabels(View v, Set<String> seen, int depth) {
            if (v == null || depth > 8 || seen.size() >= TAB_TEXTS.size()) {
                return;
            }
            if (!v.isShown()) {
                return;
            }
            if (v instanceof TextView) {
                String t = labelOf((TextView) v);
                if (t != null) {
                    seen.add(t);
                }
                return;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                int n = g.getChildCount();
                for (int i = 0; i < n; i++) {
                    countLabels(g.getChildAt(i), seen, depth + 1);
                }
            }
        }
    }

    private static String labelOf(TextView tv) {
        CharSequence cs = tv.getText();
        if (cs == null) {
            return null;
        }
        String s = cs.toString().trim();
        if (s.length() > 3) {
            return null;
        }
        return TAB_TEXTS.contains(s) ? s : null;
    }

    private static TextView findLabel(View item) {
        if (item == null) {
            return null;
        }
        if (item instanceof TextView) {
            return labelOf((TextView) item) != null ? (TextView) item : null;
        }
        if (item instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) item;
            int n = Math.min(g.getChildCount(), 12);
            for (int i = 0; i < n; i++) {
                TextView tv = findLabel(g.getChildAt(i));
                if (tv != null) {
                    return tv;
                }
            }
        }
        return null;
    }

    /** 一个标签项里最大的那个 ImageView 视为图标（避开未读小红点这种小图）。 */
    private static ImageView biggestIcon(View root) {
        List<ImageView> out = new ArrayList<>();
        collectIcons(root, out, 0);
        ImageView best = null;
        long bestArea = 0;
        for (ImageView iv : out) {
            long area = (long) iv.getWidth() * iv.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = iv;
            }
        }
        return best;
    }

    private static void collectIcons(View v, List<ImageView> out, int depth) {
        if (v == null || depth > 6 || out.size() >= 6 || !v.isShown()) {
            return;
        }
        if (v instanceof ImageView) {
            if (((ImageView) v).getDrawable() != null) {
                out.add((ImageView) v);
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                collectIcons(g.getChildAt(i), out, depth + 1);
            }
        }
    }

    /* ---------------------------------------------------------- 底栏背景 */

    private static void applyBarBg(View bar, int accent, boolean dark, boolean glass, float density) {
        String sig = dark + "|" + glass + "|" + accent;
        if (sBarBg != null && bar.getBackground() == sBarBg && sig.equals(sBarBgSig)) {
            return;
        }
        if (bar.getBackground() != sBarBg) {
            // 首次换，或者宿主自己换过背景：记下当前真实背景用于恢复。
            sBarBgOrig = bar.getBackground();
        }
        int pl = bar.getPaddingLeft();
        int pt = bar.getPaddingTop();
        int pr = bar.getPaddingRight();
        int pb = bar.getPaddingBottom();
        Drawable d = buildBarBg(dark, glass, accent, density);
        bar.setBackground(d);
        // setBackground 会用 drawable 的 padding 覆盖控件内边距，这里还原，避免布局跳动。
        if (bar.getPaddingLeft() != pl || bar.getPaddingTop() != pt
                || bar.getPaddingRight() != pr || bar.getPaddingBottom() != pb) {
            bar.setPadding(pl, pt, pr, pb);
        }
        sBarBg = d;
        sBarBgSig = sig;
    }

    private static Drawable buildBarBg(boolean dark, boolean glass, int accent, float density) {
        int surface = dark ? 0xFF111114 : 0xFFF7F7F9;
        int topBase = blend(surface, accent, dark ? 0.22f : 0.10f);
        int top = glass ? withAlpha(topBase, dark ? 0xD9 : 0xE8) : topBase;
        int bottom = glass ? withAlpha(surface, dark ? 0xEB : 0xF5) : surface;
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        float r = 20f * density;
        // 只圆上面两个角：底栏贴屏幕底，上面做成圆角浮起的感觉。
        d.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        d.setStroke(Math.max(1, Math.round(0.7f * density)), withAlpha(accent, 0x66));
        return d;
    }

    private static void restoreBarBg() {
        View bar = sBoundBar == null ? null : sBoundBar.get();
        if (bar != null && sBarBg != null && bar.getBackground() == sBarBg) {
            bar.setBackground(sBarBgOrig);
        }
        sBarBg = null;
        sBarBgOrig = null;
        sBarBgSig = "";
    }

    /* ---------------------------------------------------------- 底栏标签/图标 */

    private static void applyBarTabs(View bar, int accent, boolean barOn) {
        if (!(bar instanceof ViewGroup)) {
            return;
        }
        ViewGroup group = (ViewGroup) bar;
        List<View> items = new ArrayList<>();
        List<TextView> labels = new ArrayList<>();
        int n = group.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = group.getChildAt(i);
            TextView label = findLabel(c);
            if (label != null) {
                items.add(c);
                labels.add(label);
            }
        }
        if (labels.size() < 3) {
            return;
        }
        if (!barOn) {
            restoreBarLabelsAndIcons();
            return;
        }

        // 选中项：优先看 isSelected 状态，其次看品牌红文字；都没有就沿用上一次。
        TextView selected = null;
        for (int i = 0; i < labels.size(); i++) {
            if (stateSelected(items.get(i), labels.get(i))) {
                selected = labels.get(i);
                break;
            }
        }
        if (selected == null) {
            for (TextView label : labels) {
                if (isBrandRed(label.getCurrentTextColor())) {
                    selected = label;
                    break;
                }
            }
        }
        if (selected == null && sSelectedLabel != null) {
            selected = sSelectedLabel.get();
        }
        if (selected != null) {
            sSelectedLabel = new WeakReference<>(selected);
        }

        if (!sUnselectedKnown) {
            sUnselectedColor = sampleUnselected(bar, labels, accent);
            sUnselectedKnown = true;
        }

        boolean accentChanged = sAccentFilter == null || sFilterAccent != accent;
        if (accentChanged) {
            sAccentFilter = new PorterDuffColorFilter(accent, PorterDuff.Mode.SRC_IN);
            sFilterAccent = accent;
        }

        for (int i = 0; i < labels.size(); i++) {
            TextView label = labels.get(i);
            boolean sel = label == selected;
            if (!sBarText.containsKey(label)) {
                sBarText.put(label, new SavedColor(label));
            }
            int target = sel ? accent : sUnselectedColor;
            if (label.getCurrentTextColor() != target) {
                label.setTextColor(target);
            }
            ImageView icon = biggestIcon(items.get(i));
            if (icon == null) {
                continue;
            }
            if (!sBarIcons.containsKey(icon)) {
                sBarIcons.put(icon, icon.getColorFilter());
            }
            if (sel) {
                if (icon.getColorFilter() != sAccentFilter) {
                    icon.setColorFilter(sAccentFilter);
                }
            } else if (icon.getColorFilter() == sAccentFilter || accentChanged) {
                ColorFilter orig = sBarIcons.get(icon);
                if (orig == null) {
                    icon.clearColorFilter();
                } else {
                    icon.setColorFilter(orig);
                }
            }
        }
    }

    /** 未选中项的文字色：从底栏里找一个没被我们改过的非红标签取色，取不到就按深浅色兜底。 */
    private static int sampleUnselected(View bar, List<TextView> labels, int accent) {
        for (TextView label : labels) {
            if (sBarText.containsKey(label)) {
                continue;
            }
            int c = label.getCurrentTextColor();
            if (isBrandRed(c) || c == accent || (c >>> 24) < 32) {
                continue;
            }
            return c;
        }
        return isDarkBar(bar) ? 0x99FFFFFF : 0x99000000;
    }

    private static boolean stateSelected(View item, TextView label) {
        if (item.isSelected() || label.isSelected()) {
            return true;
        }
        int[] states = label.getDrawableState();
        if (states != null) {
            for (int s : states) {
                if (s == android.R.attr.state_selected) {
                    return true;
                }
            }
        }
        if (item instanceof ViewGroup) {
            return anySelected((ViewGroup) item, 0);
        }
        return false;
    }

    private static boolean anySelected(ViewGroup g, int depth) {
        if (depth > 5) {
            return false;
        }
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            if (c.isSelected()) {
                return true;
            }
            if (c instanceof ViewGroup && anySelected((ViewGroup) c, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDarkBar(View bar) {
        // 先从底栏自己的文字亮度判断；文字都是红色/取不到时看系统深浅色。
        boolean found = false;
        int light = 0;
        int total = 0;
        if (bar instanceof ViewGroup) {
            List<TextView> labels = new ArrayList<>();
            collectLabels((ViewGroup) bar, labels, 0);
            for (TextView label : labels) {
                int c = label.getCurrentTextColor();
                if (isBrandRed(c)) {
                    continue;
                }
                if ((c >>> 24) < 32) {
                    continue;
                }
                found = true;
                total++;
                if (luminance(c) > 150) {
                    light++;
                }
            }
        }
        if (found && total > 0) {
            return light * 2 >= total;
        }
        try {
            int mode = bar.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return mode == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void collectLabels(ViewGroup g, List<TextView> out, int depth) {
        if (depth > 6 || out.size() >= 8) {
            return;
        }
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            if (c instanceof TextView) {
                if (labelOf((TextView) c) != null) {
                    out.add((TextView) c);
                }
            } else if (c instanceof ViewGroup) {
                collectLabels((ViewGroup) c, out, depth + 1);
            }
        }
    }

    private static void restoreBarLabelsAndIcons() {
        for (Map.Entry<TextView, SavedColor> e : sBarText.entrySet()) {
            TextView tv = e.getKey();
            SavedColor saved = e.getValue();
            if (tv != null && saved != null) {
                saved.restore(tv);
            }
        }
        sBarText.clear();
        for (Map.Entry<ImageView, ColorFilter> e : sBarIcons.entrySet()) {
            ImageView iv = e.getKey();
            if (iv == null) {
                continue;
            }
            ColorFilter orig = e.getValue();
            if (orig == null) {
                iv.clearColorFilter();
            } else {
                iv.setColorFilter(orig);
            }
        }
        sBarIcons.clear();
        sSelectedLabel = null;
        sUnselectedKnown = false;
    }

    /* ---------------------------------------------------------- 页面强调色（品牌红 → 主题色） */

    private static void applyPageAccent(View decor, View bar, int accent) {
        // 换了主题色：上一套颜色染过的文字先跟着换过来（已经变回别的颜色的不管）。
        int old = sAppliedAccent;
        if (old != 0 && old != accent) {
            for (Map.Entry<TextView, SavedColor> e : sPageText.entrySet()) {
                TextView tv = e.getKey();
                if (tv != null && tv.getCurrentTextColor() == old) {
                    tv.setTextColor(accent);
                }
            }
            for (Map.Entry<TextView, SavedColor> e : sBarText.entrySet()) {
                TextView tv = e.getKey();
                if (tv != null && tv.getCurrentTextColor() == old) {
                    tv.setTextColor(accent);
                }
            }
        }
        List<TextView> reds = new ArrayList<>();
        collectRedText(decor, bar, reds, 0);
        for (TextView tv : reds) {
            if (!sPageText.containsKey(tv)) {
                sPageText.put(tv, new SavedColor(tv));
            }
            if (tv.getCurrentTextColor() != accent) {
                tv.setTextColor(accent);
            }
        }
    }

    private static void collectRedText(View v, View bar, List<TextView> out, int depth) {
        if (v == null || depth > 64 || out.size() >= 60) {
            return;
        }
        if (v == bar) {
            return;
        }
        try {
            if (v == com.doudi.module.ui.PanelBuilder.panelRoot()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        if (!v.isShown()) {
            return;
        }
        if (v instanceof TextView) {
            if (v instanceof EditText) {
                return;
            }
            if (isBrandRed(((TextView) v).getCurrentTextColor())) {
                out.add((TextView) v);
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                collectRedText(g.getChildAt(i), bar, out, depth + 1);
            }
        }
    }

    private static void restorePageText() {
        for (Map.Entry<TextView, SavedColor> e : sPageText.entrySet()) {
            TextView tv = e.getKey();
            SavedColor saved = e.getValue();
            if (tv != null && saved != null) {
                saved.restore(tv);
            }
        }
        sPageText.clear();
    }

    /* ---------------------------------------------------------- 恢复 */

    private static void restoreBarOnly() {
        restoreBarBg();
        restoreBarLabelsAndIcons();
    }

    private static void restoreAll() {
        restorePageText();
        restoreBarOnly();
        sBoundBar = null;
        sBarActivity = null;
        sApplied = false;
        sAppliedAccent = 0;
        sTickCount = 0;
    }

    /* ---------------------------------------------------------- 颜色工具 */

    /** 抖音品牌红一类：色相在红/玫红区间、饱和度和亮度都够高。 */
    private static boolean isBrandRed(int color) {
        if ((color >>> 24) < 32) {
            return false;
        }
        float[] hsv = new float[3];
        Color.colorToHSV(color | 0xFF000000, hsv);
        return hsv[1] >= 0.55f && hsv[2] >= 0.72f
                && (hsv[0] >= 330f || hsv[0] <= 12f);
    }

    private static float luminance(int color) {
        return 0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private static int blend(int color, int target, float ratio) {
        float r = Math.max(0f, Math.min(1f, ratio));
        return Color.rgb(
                (int) (Color.red(color) * (1 - r) + Color.red(target) * r),
                (int) (Color.green(color) * (1 - r) + Color.green(target) * r),
                (int) (Color.blue(color) * (1 - r) + Color.blue(target) * r));
    }

    private static String hex(int color) {
        return String.format(java.util.Locale.US, "%06X", color & 0xFFFFFF);
    }

    /** 被改过的 TextView 的原值：优先存 ColorStateList（能跟着选中态自己恢复）。 */
    private static final class SavedColor {
        final ColorStateList csl;
        final int color;

        SavedColor(TextView tv) {
            this.csl = tv.getTextColors();
            this.color = tv.getCurrentTextColor();
        }

        void restore(TextView tv) {
            if (csl != null) {
                tv.setTextColor(csl);
            } else {
                tv.setTextColor(color);
            }
        }
    }
}
