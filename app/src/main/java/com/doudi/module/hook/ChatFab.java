package com.doudi.module.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

/**
 * 会话页的「大肥鱼」小按钮。
 *
 * <p>为什么要有它：桌宠搬去消息页之后，要给「这个群」开 AI，就得先退回消息页、
 * 点桌宠、找到那一行 —— 用户的原话是「我现在进入会话了，给我一个开当前会话的按钮」。
 *
 * <p>为什么这次不会像上一版那样把返回键拖死：
 * <ul>
 *   <li>不插宿主的 View 树，用独立的 {@link PopupWindow}，并反射关掉 touchModal
 *       （模态窗口会吃掉右边缘手势返回）；</li>
 *   <li>判定「是不是聊天页」3 秒一次，不是每秒一次；</li>
 *   <li>不 hook 任何按键，不碰输入框，不主动按返回。</li>
 * </ul>
 *
 * <p>点它打开的就是现成的「会话大肥鱼」弹窗（当前群的总开关 + 回复频率 + 试一句）。
 */
public final class ChatFab {

    private static final String TAG = "DouDi/ChatFab";
    private static final long TICK_MS = 3000L;
    /** 按钮位置：屏幕右侧、垂直偏下。拖动后会把位置记下来。 */
    private static final String K_X = "chat_fab_x";
    private static final String K_Y = "chat_fab_y";
    private static final String K_ON = "chat_fab";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static PopupWindow popup;
    private static Activity host;
    private static boolean started;

    public static void install() {
        if (started) {
            return;
        }
        started = true;
        MAIN.postDelayed(TICK, 2000L);
        Logs.add("会话大肥鱼按钮：已启动（只在聊天页出现，点一下开当前群）");
    }

    public static void stop() {
        started = false;
        MAIN.removeCallbacks(TICK);
        remove();
    }

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            try {
                step();
            } catch (Throwable t) {
                Log.w(TAG, "step 失败", t);
            }
            if (started) {
                MAIN.postDelayed(this, TICK_MS);
            }
        }
    };

    private static void step() {
        // 巡逻的启动闸交给这里：桌宠已经停用，而巡逻原来只在宿主 onResume
        // 或面板拨开关时才被 sync 一次 —— 启动页卡着不来 onResume 就永远不跑。
        // 这个 tick 是唯一确定在跳的节拍，幂等调用最省事。
        com.doudi.module.hook.SessionPatrol.syncWithConfig();
        if (!Config.bool(K_ON, true)) {
            remove();
            return;
        }
        Activity activity = ActivityTracker.current();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            remove();
            return;
        }
        if (!ChatPage.isChat(activity)) {
            remove();
            return;
        }
        if (popup != null && popup.isShowing() && host == activity) {
            return;
        }
        attach(activity);
    }

    private static void attach(Activity activity) {
        remove();
        try {
            FrameLayout wrap = new FrameLayout(activity);
            TextView dot = new TextView(activity);
            dot.setText("牛");
            dot.setTextSize(2, 15.0f);
            dot.setTextColor(Color.WHITE);
            dot.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0xF2F97362);
            bg.setStroke(dp(activity, 1.5f), 0x66FFFFFF);
            dot.setBackground(bg);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    dp(activity, 46), dp(activity, 46));
            dot.setLayoutParams(lp);
            wrap.addView(dot);

            PopupWindow win = new PopupWindow(wrap, dp(activity, 52), dp(activity, 52), false);
            win.setFocusable(false);        // 不抢焦点，返回键永远归宿主
            win.setTouchable(true);
            win.setOutsideTouchable(false);
            win.setClippingEnabled(true);
            try {
                java.lang.reflect.Field f = PopupWindow.class.getDeclaredField("mTouchModal");
                f.setAccessible(true);
                f.setBoolean(win, false);
            } catch (Throwable ignored) {
            }
            win.setElevation(dp(activity, 8));

            dot.setOnTouchListener(new DragTouch(activity, win, dot));
            int x = Config.integer(K_X, -1);
            int y = Config.integer(K_Y, -1);
            if (x < 0 || y < 0) {
                x = activity.getResources().getDisplayMetrics().widthPixels - dp(activity, 62);
                y = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.62f);
            }
            win.showAtLocation(activity.getWindow().getDecorView(),
                    Gravity.TOP | Gravity.START, x, y);
            popup = win;
            host = activity;
        } catch (Throwable t) {
            Logs.error("会话大肥鱼按钮：挂不上 " + t.getClass().getSimpleName());
        }
    }

    private static void remove() {
        try {
            if (popup != null && popup.isShowing()) {
                popup.dismiss();
            }
        } catch (Throwable ignored) {
        }
        popup = null;
        host = null;
    }

    private static int dp(Context ctx, float value) {
        return (int) (value * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 拖动 + 点击：移动超过阈值算拖动，否则算点击。 */
    private static final class DragTouch implements View.OnTouchListener {
        private final Activity activity;
        private final PopupWindow win;
        private final View view;
        private float downX;
        private float downY;
        private int startX;
        private int startY;
        private boolean moved;
        private long downAt;

        DragTouch(Activity activity, PopupWindow win, View view) {
            this.activity = activity;
            this.win = win;
            this.view = view;
        }

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    downAt = SystemClock.uptimeMillis();
                    startX = Config.integer(K_X, -1);
                    startY = Config.integer(K_Y, -1);
                    if (startX < 0) {
                        startX = activity.getResources().getDisplayMetrics().widthPixels
                                - dp(activity, 62);
                    }
                    if (startY < 0) {
                        startY = (int) (activity.getResources()
                                .getDisplayMetrics().heightPixels * 0.62f);
                    }
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) (event.getRawX() - downX);
                    int dy = (int) (event.getRawY() - downY);
                    if (Math.abs(dx) > dp(activity, 6) || Math.abs(dy) > dp(activity, 6)) {
                        moved = true;
                    }
                    if (moved) {
                        try {
                            win.update(startX + dx, startY + dy, -1, -1);
                        } catch (Throwable ignored) {
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (moved) {
                        Config.putIntFor(K_X, startX + (int) (event.getRawX() - downX));
                        Config.putIntFor(K_Y, startY + (int) (event.getRawY() - downY));
                    } else if (SystemClock.uptimeMillis() - downAt < 900L) {
                        try {
                            com.doudi.module.ui.PanelBuilder.showSessionReplyDialog(activity);
                        } catch (Throwable t) {
                            Logs.error("会话大肥鱼按钮：打开面板失败 "
                                    + t.getClass().getSimpleName());
                        }
                    }
                    return true;
                default:
                    return false;
            }
        }

        private int dp(Context ctx, float value) {
            return ChatFab.dp(ctx, value);
        }
    }

    private ChatFab() {
    }
}
