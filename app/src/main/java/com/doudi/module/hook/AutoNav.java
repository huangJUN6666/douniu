package com.doudi.module.hook;

import android.app.Activity;
import android.view.KeyEvent;

import com.doudi.module.util.Logs;

/**
 * 自动化导航的唯一出口。
 *
 * <p>为什么要有这个类：模块里有好几处「自动退出当前页面」（大肥鱼发完评论/回完群消息、
 * 按群绑定群号、群巡逻、广告停留结束……）都是直接往某个 Activity 上
 * {@code dispatchKeyEvent(BACK)} 或 {@code onBackPressed()}。真机上踩过两个坑：
 *
 * <ol>
 *   <li>拿到的 Activity 可能是**已经不在前台**的旧实例 —— 对它按返回，
 *       宿主的页面栈会被多弹一层；弹多了之后，用户再按返回就没有反应了
 *       （宿主内部栈已经和界面不同步）。</li>
 *   <li>自动化连着按两三次返回，第二下会落在刚显示出来的上一页上，
 *       等于替用户多点了一次「退出」。</li>
 * </ol>
 *
 * <p>所以现在所有自动返回都从这里走：只有页面**确实持有窗口焦点**（真的在最上面）
 * 才发；两次之间至少隔 700ms；每次都会记一行日志，方便事后核对
 * 「返回失灵」到底有没有自动返回掺和。
 */
public final class AutoNav {

    /**
     * 自动返回总闸（2026-12-06 关闭）。
     *
     * <p>关掉的原因写在 SessionBinder 的注释里，这里再明确一次：模块替宿主按返回，
     * 会让抖音**内部页面栈和界面不同步**。弹乱之后再按真实返回键，宿主已经不知道该退哪一页，
     * 表现就是「进入会话后返回点了没反应」，而且换一个会话还是没反应 —— 因为坏的是全局栈。
     *
     * <p>自动功能（巡逻、大肥鱼回完消息、广告停留结束）本来靠这一下退回列表。
     * 现在不退了，代价是自动化跑完会停在会话页；用户自己按返回永远是有效的。
     * 比起「用户退不出去」，这个代价可以接受。要恢复改成 true。
     */
    private static final boolean ENABLED = false;

    /** 两次自动返回的最小间隔 */
    private static final long GAP_MS = 700L;
    private static long sLastAt;
    private static long sLastLogAt;
    private static int sCount;

    private AutoNav() {
    }

    /** 自动返回（合成按键）。页面不在前台就不发。 */
    public static void back(Activity activity) {
        if (!allow(activity, "back")) {
            return;
        }
        try {
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
        } catch (Throwable ignored) {
        }
    }

    /** 自动返回（直接调 onBackPressed）。同样要求页面在前台。 */
    public static void backPressed(Activity activity) {
        if (!allow(activity, "onBackPressed")) {
            return;
        }
        try {
            activity.onBackPressed();
        } catch (Throwable ignored) {
        }
    }

    /** 覆盖层（评论面板）专用返回的限流时间戳 */
    private static long sLastOverlayAt;

    /**
     * 关「覆盖层」用的返回：抖音的评论面板是**独立的 Window**，
     * 对它按一次返回只会把面板收起来，不会动页面栈 —— 这和 SessionBinder
     * 里那个「替宿主按返回把栈搞乱」的场景不是一回事。
     *
     * <p>2026-12-07 实测踩到的坑：{@link #ENABLED} 关掉之后，连**关评论面板**
     * 的返回也被吞了（日志一行「自动返回已全局关闭：忽略一次 back 请求」），
     * 于是「评论发完了面板一直挂在屏幕上、视频在背后自己翻」。
     * 所以单独开这一条：不走总闸，但仍然只在前台、且 350ms 内只发一次。
     *
     * @return true 表示确实发出去了
     */
    public static boolean closeOverlay(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }
        long now = android.os.SystemClock.uptimeMillis();
        synchronized (AutoNav.class) {
            if (now - sLastOverlayAt < 350L) {
                return false;
            }
            sLastOverlayAt = now;
        }
        try {
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean allow(Activity activity, String how) {
        if (!ENABLED) {
            // 只留一条低频记录：确认「模块确实没碰返回」，排查时一眼能看出来。
            long t = android.os.SystemClock.uptimeMillis();
            synchronized (AutoNav.class) {
                if (t - sLastLogAt > 30_000L) {
                    sLastLogAt = t;
                    Logs.add("自动返回已全局关闭：忽略一次 " + how + " 请求（"
                            + (activity == null ? "null" : activity.getClass().getSimpleName()) + "）");
                }
            }
            return false;
        }
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }
        long now = android.os.SystemClock.uptimeMillis();
        synchronized (AutoNav.class) {
            if (now - sLastAt < GAP_MS) {
                return false;
            }
            sLastAt = now;
        }
        boolean focused;
        try {
            focused = activity.hasWindowFocus();
        } catch (Throwable t) {
            focused = false;
        }
        if (!focused) {
            // 这条日志很关键：如果「卡住」前后出现大量这个，说明自动化正在
            // 对不在前台的旧页面按返回 —— 正是把页面栈搞乱的那种情况。
            if (now - sLastLogAt > 4000L) {
                sLastLogAt = now;
                Logs.add("自动返回已跳过（页面不在前台：" + activity.getClass().getSimpleName() + "）");
            }
            return false;
        }
        if (now - sLastLogAt > 8000L) {
            sLastLogAt = now;
            Logs.add("自动返回 #" + (++sCount) + "（" + how + " "
                    + activity.getClass().getSimpleName() + "）");
        }
        return true;
    }
}
