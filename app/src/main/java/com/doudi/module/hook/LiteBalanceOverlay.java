package com.doudi.module.hook;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.doudi.module.Config;

/**
 * 抖音极速版的余额覆盖层 —— 独立实现，不碰 Lynx 的任何节点，也不 hook 方法。
 *
 * <p>为什么这么做：极速版钱包页的 AndroidScrollView 会被 Lynx 反复重建，
 * dispatchDraw 的 hook 经常挂不上（挂上了也不一定被调用），排查成本极高。
 *
 * <p>所以用最笨但最可靠的办法：往 decorView 加一个全屏透明 View，
 * 按屏幕比例把数字画在固定位置（1080x2400 实测：左上角 88,400、高 72），
 * 每 300ms 重绘一次。位置一旦定下就锁死，滚动、刷新都不会动 —— 和正式版一致。
 */
final class LiteBalanceOverlay {

    /** 极速版余额伪装总开关：当前关闭，避免半成品效果。 */
    private static final boolean DISABLED = true;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Paint TEXT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint ERASE = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static View overlay;
    private static View scrollView;
    /** 首次绘制时容器在窗口里的位置/滚动量：之后只按增量跟随，避免整体漂移。 */
    private static int baseLocY = Integer.MIN_VALUE;
    private static int baseScrollY;
    /** 最近的稳定位置：下拉刷新期间沿用，避免数字跟着上下窜。 */
    private static int stableTop = -1;
    private static int stableLocY = Integer.MIN_VALUE;
    private static Activity host;
    private static boolean ticking;

    static {
        TEXT.setColor(Color.WHITE);
        TEXT.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        ERASE.setStyle(Paint.Style.FILL);
        ERASE.setColor(0xFF4478FD);
    }

    private LiteBalanceOverlay() {
    }

    /**
     * 极速版的余额伪装**暂时关闭**（2026-12-01）。
     *
     * <p>原因：极速版钱包页的金额不走 Java 层的 TemplateData / JSONObject / setText
     * （Lynx 探针实测 0 命中，数据在 native 层就进渲染引擎了），
     * 只能靠像素覆盖；而像素覆盖在极速版上无法同时做到「位置准 + 刷新/滑动完全不动」，
     * 体验不达标。等以后研究 native 层再开。
     *
     * <p>实现保留，改这里 return 即可恢复。
     */
    static void install(Activity activity) {
        if (DISABLED) {
            return;
        }
        if (activity == null || activity.getWindow() == null) {
            return;
        }
        host = activity;
        View decor = activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) {
            return;
        }
        ViewGroup root = (ViewGroup) decor;
        if (overlay != null && overlay.getParent() == root) {
            overlay.invalidate();
            return;
        }
        remove();
        OverlayView view = new OverlayView(activity);
        try {
            root.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable t) {
            return;
        }
        overlay = view;
        scrollView = findScroll(root, 0);
        startTicker();
    }

    static void detach() {
        remove();
        host = null;
        ticking = false;
    }

    private static void remove() {
        View v = overlay;
        overlay = null;
        if (v != null) {
            try {
                ViewGroup p = (ViewGroup) v.getParent();
                if (p != null) {
                    p.removeView(v);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static View findScroll(View view, int depth) {
        if (view == null || depth > 30) {
            return null;
        }
        if (view.getClass().getName().endsWith("AndroidScrollView")) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = findScroll(g.getChildAt(i), depth + 1);
                if (f != null) {
                    return f;
                }
            }
        }
        return null;
    }

    private static void startTicker() {
        if (ticking) {
            return;
        }
        ticking = true;
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (overlay == null) {
                    ticking = false;
                    return;
                }
                if (Config.balanceMasked()) {
                    overlay.invalidate();
                }
                MAIN.postDelayed(this, 300L);
            }
        }, 300L);
    }

    private static final class OverlayView extends View {
        OverlayView(Activity activity) {
            super(activity);
            setClickable(false);
            setFocusable(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!Config.balanceMasked()) {
                return;
            }
            String value = Config.balanceMaskedValue();
            if (value == null) {
                return;
            }
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            // 固定屏幕比例（1080x2400 实测：左上角 88,400、高 72）
            // 这里刻意不叠加容器位置：极速版的容器 loc/scrollY 在刷新时会变，
            // 叠上去反而让位置和字号一起漂。用屏幕尺寸做基准，永远稳定。
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int sw = dm.widthPixels;
            int sh = dm.heightPixels;
            int left = Math.round(sw * 0.0815f);
            int top = Math.round(sh * 0.1667f);
            int width = Math.round(sw * 0.168f);
            int height = Math.round(sh * 0.030f);

            // 基准位置（1080x2400 实测：左上角 88,400、高 72）
            left = Math.round(sw * 0.0815f);
            top = Math.round(sh * 0.1667f);

            // 只减 scrollY，不叠加容器位置：
            //  · 正常滑动 → scrollY 增大，数字跟着卡片往上滚（不会浮在图标上）；
            //  · 下拉刷新 → Lynx 靠平移容器实现，scrollY 基本不变，数字原地不动；
            //  · 刷新回弹结束 → 自然回到原位。
            View scroll = scrollView;
            if (scroll == null || !scroll.isAttachedToWindow()) {
                scroll = findScroll(getRootView(), 0);
                scrollView = scroll;
            }
            if (scroll != null) {
                int sy = scroll.getScrollY();
                if (sy > 0) {
                    top -= sy;
                }
            }

            // 跟着卡片滚出屏幕后就别再画：否则会停在状态栏上（那才叫露馅）
            if (top + height <= 0 || top >= sh) {
                return;
            }

            canvas.drawRect(left - 12, top - 10,
                    left + width + Math.round(width * 1.15f), top + height + 10, ERASE);
            TEXT.setTextSize(height / 0.72f);
            canvas.drawText(value, left, top + height, TEXT);
        }
    }
}
