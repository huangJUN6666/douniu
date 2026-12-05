package com.doudi.module.hook;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 点分享面板「保存本地」时，屏幕顶部浮一条红色提示。
 *
 * <p>为什么不用 Toast：Android 11 起 Toast 的样式由系统统一渲染，改不了颜色，
 * 也没法在保存过程中一直挂着；分享面板底部那一行又是 Lynx 自绘的，
 * 没法单独给「保存本地」这几个字上色。所以在自己的窗口里画一条红字，
 * 点下去立刻有反应，存完再变成结果。
 *
 * <p>不拦触摸：卡片上没有任何点击监听，手指按上去会穿透到下面。
 */
public final class SaveHint {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static ViewGroup host;
    private static View card;
    private static TextView label;
    private static Runnable pending;

    private SaveHint() {
    }

    /** 正在处理：一直挂着，直到有结果。 */
    public static void busy(String text) {
        show(text, 0L);
    }

    /** 成功：停一会儿自动消失。 */
    public static void done(String text) {
        show(text, 1800L);
    }

    /** 失败：留久一点，让人看清原因。 */
    public static void fail(String text) {
        show(text, 2800L);
    }

    public static void hide() {
        MAIN.post(SaveHint::fadeOut);
    }

    private static void show(String text, long autoHideMs) {
        MAIN.post(() -> {
            Activity activity = BalanceMask.currentActivity();
            if (activity == null) {
                return;
            }
            ViewGroup decor = decorOf(activity);
            if (decor == null) {
                return;
            }
            if (card == null || host != decor || !card.isAttachedToWindow()) {
                clear();
                build(activity, decor);
            } else {
                card.animate().cancel();
            }
            if (card == null) {
                return;
            }
            if (label != null) {
                label.setText(text);
            }
            card.setAlpha(0f);
            card.setTranslationY(-dp(activity, 8));
            card.animate().alpha(1f).translationY(0f).setDuration(140L).start();
            if (pending != null) {
                MAIN.removeCallbacks(pending);
                pending = null;
            }
            if (autoHideMs > 0) {
                pending = SaveHint::fadeOut;
                MAIN.postDelayed(pending, autoHideMs);
            }
        });
    }

    private static void build(Activity activity, ViewGroup decor) {
        // 整屏透明容器：只用来放卡片，不接收触摸
        FrameLayout layer = new FrameLayout(activity);
        layer.setClickable(false);
        layer.setFocusable(false);
        layer.setClipChildren(false);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(activity, 12);
        int padV = dp(activity, 8);
        box.setPadding(padH, padV, padH, padV);
        box.setClickable(false);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#E61A1214"));
        bg.setCornerRadius(dp(activity, 22));
        bg.setStroke(dp(activity, 1), Color.parseColor("#FF2D55"));
        box.setBackground(bg);

        // 左侧小红点，让它在暗色视频上也够醒目
        View dot = new View(activity);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(Color.parseColor("#FF2D55"));
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(
                dp(activity, 6), dp(activity, 6));
        dotParams.rightMargin = dp(activity, 7);
        box.addView(dot, dotParams);

        TextView text = new TextView(activity);
        text.setText("正在无水印保存…");
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        text.setTextColor(Color.parseColor("#FF3B5C"));
        text.setIncludeFontPadding(false);
        text.setSingleLine(true);
        box.addView(text, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams boxParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        boxParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        // 避开状态栏，压在分享面板上方的空白处
        boxParams.topMargin = statusBarHeight(activity) + dp(activity, 46);
        layer.addView(box, boxParams);

        try {
            decor.addView(layer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            host = decor;
            card = layer;
            label = text;
        } catch (Throwable t) {
            host = null;
            card = null;
            label = null;
        }
    }

    private static void fadeOut() {
        final View view = card;
        if (view == null) {
            clear();
            return;
        }
        view.animate().cancel();
        view.animate().alpha(0f).translationY(-dp(view.getContext(), 6))
                .setDuration(160L)
                .withEndAction(() -> {
                    if (card == view) {
                        clear();
                    }
                })
                .start();
    }

    private static void clear() {
        if (pending != null) {
            MAIN.removeCallbacks(pending);
            pending = null;
        }
        View view = card;
        ViewGroup parent = host;
        card = null;
        label = null;
        host = null;
        if (view != null && parent != null) {
            view.animate().cancel();
            try {
                parent.removeView(view);
            } catch (Throwable ignored) {
            }
        }
    }

    private static ViewGroup decorOf(Activity activity) {
        try {
            View decor = activity.getWindow() == null
                    ? null : activity.getWindow().peekDecorView();
            return decor instanceof ViewGroup ? (ViewGroup) decor : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int statusBarHeight(Activity activity) {
        try {
            int id = activity.getResources().getIdentifier(
                    "status_bar_height", "dimen", "android");
            if (id > 0) {
                return activity.getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        return dp(activity, 24);
    }

    private static int dp(android.content.Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
