package com.doudi.module.hook;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

/**
 * 视频页右上角的「无水印保存」小按钮。
 *
 * <h3>为什么自己做按钮，而不是改抖音的「保存本地」</h3>
 * 抖音的分享面板是 Flare 自绘的（整块画在一块画布上，没有子 View），
 * 「保存至相册」灰不灰是由面板数据里的一个标志决定的，那个标志在 41.3 里
 * 既不叫 allowDownload，也不是某个能简单改掉的 getter —— 按提示语反查出来的
 * 保存项类上，enable() 改成 true 之后按钮仍然是灰的（渲染用的是 JS 侧的数据）。
 *
 * <p>与其继续逆向它每版都会变的面板协议，不如给一个我们自己完全控制的入口：
 * 这个按钮就挂在视频页上，点它 = 直接按作品模型里的地址下载，地址里的
 * {@code /playwm/} 换掉就是无水印；作者关没关下载完全不影响，因为我们
 * 根本不走它那条「能不能存」的判断。
 */
public final class NoWmButton {

    private static final String TAG = "DouDi/NoWmBtn";
    private static final String VIEW_TAG = "doudi_nowm_btn";

    private static View sButton;
    private static Activity sHost;
    private static volatile boolean cachedOn;
    private static volatile long cachedAt;

    private NoWmButton() {
    }

    /** 开关每秒读两次就够，别把 SharedPreferences 当热路径。 */
    private static boolean enabled() {
        long now = System.currentTimeMillis();
        if (now - cachedAt < 2000L) {
            return cachedOn;
        }
        boolean on = Config.saveNoWatermark();
        cachedOn = on;
        cachedAt = now;
        return on;
    }

    /**
     * 信息流轮询每 500ms 调一次。
     *
     * <p>2026-12-03 起视频页不再挂悬浮按钮：用户要求只保留「分享面板里的保存本地」
     * 这一条入口，页面上多出来的按钮反而碍事。这里只负责把已经挂上去的摘掉
     * （旧版本留下的实例），不再新建。
     */
    public static void sync(Activity activity) {
        remove();
        if (true) {
            return;
        }
        try {
            if (activity == null || activity.isFinishing()) {
                return;
            }
            // 顺手把分享面板里那枚「无水印保存」对一次位置：面板是随用随建的，
            // 没有稳定的回调可挂，跟着这个 500ms 的轮询走最省事。
            ShareSaveBypass.tick(activity);
            boolean on = enabled();
            if (!on) {
                remove();
                return;
            }
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) {
                return;
            }
            if (sButton != null && sButton.getParent() == decor
                    && sHost == activity && sButton.isAttachedToWindow()) {
                return;
            }
            remove();
            attach(activity, (ViewGroup) decor);
        } catch (Throwable t) {
            Logs.error("无水印按钮：" + t.getClass().getSimpleName());
        }
    }

    public static void remove() {
        View button = sButton;
        sButton = null;
        sHost = null;
        if (button == null) {
            return;
        }
        try {
            ViewGroup parent = (ViewGroup) button.getParent();
            if (parent != null) {
                parent.removeView(button);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void attach(Activity activity, ViewGroup decor) {
        TextView button = new TextView(activity);
        button.setText("无水印保存");
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        button.setTextColor(Color.WHITE);
        button.setGravity(Gravity.CENTER);
        button.setTag(VIEW_TAG);
        int padH = dp(activity, 12);
        int padV = dp(activity, 7);
        button.setPadding(padH, padV, padH, padV);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#E6202020"));
        bg.setCornerRadius(dp(activity, 16));
        bg.setStroke(dp(activity, 1), Color.parseColor("#40FFFFFF"));
        button.setBackground(bg);
        button.setOnClickListener(v -> {
            Logs.add("无水印保存：点了视频页按钮");
            VideoSaver.saveCurrent(v.getContext());
        });

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        // 右上角，避开顶部 tab 和右侧按钮列
        params.gravity = Gravity.TOP | Gravity.END;
        params.topMargin = dp(activity, 96);
        params.rightMargin = dp(activity, 12);
        try {
            decor.addView(button, params);
            sButton = button;
            sHost = activity;
            Logs.add("无水印保存：视频页按钮已挂上");
        } catch (Throwable t) {
            Logs.error("无水印保存：按钮挂载失败 " + t.getClass().getSimpleName());
        }
    }

    private static int dp(Activity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }
}
