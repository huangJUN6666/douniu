package com.doudi.module.hook;

import android.app.Activity;
import android.view.View;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

/**
 * 把「消息页上看到的群名」和「真实的会话 id」绑在一起。
 *
 * <p>为什么要这么做：消息列表是 Flare 框架画的，行里只有名字没有 id；
 * 而消息对象那边 {@code getConversationName} 永远是空字符串（实测 id 有、name 没有）。
 * 两边各缺一半，所以「全部群」里点开一个没来过的群，是不知道它 id 的。
 *
 * <p>办法很土但很准：用户拨开这个群的开关时，替他去点一下这一行，进群，
 * 从聊天页的 intent 里读真正的会话 id（这一步一定拿得到），绑上名字，
 * 然后自动退回来。整个过程两秒，只做一次，以后都有 id 了。
 */
public final class SessionBinder {

    /** 正在等哪一行被点开 */
    private static String sPendingName;
    /** 点下去的行中心 y（屏幕坐标） */
    private static int sPendingY;
    private static Activity sActivity;
    private static long sDeadline;

    private SessionBinder() {
    }

    /** 用户拨开了某个还没绑定 id 的群：去把它认下来。 */
    public static void learn(Activity activity, String name, int rowTop) {
        if (activity == null || name == null || name.isEmpty()) {
            return;
        }
        try {
            View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            if (decor == null) {
                return;
            }
            sPendingName = name;
            sPendingY = rowTop;
            sActivity = activity;
            sDeadline = System.currentTimeMillis() + 8000L;
            // 点这一行的中间：rowTop 是行容器的顶边，行高约 100dp
            float x = decor.getWidth() / 2f;
            float y = rowTop + dp(activity, 40);
            GroupAutoReply.tapAt(decor, x, y);
            Logs.add("大肥鱼按群：" + name + " 还没绑定，正在进群认一下");
        } catch (Throwable t) {
            Logs.add("大肥鱼按群：进群识别失败 " + t);
        }
    }

    /**
     * 页面切到某个会话时调用（由聊天页的绑定逻辑触发）。
     *
     * @return true 表示刚完成一次绑定
     */
    public static boolean onConversation(String conversationId) {
        if (sPendingName == null) {
            return false;
        }
        if (System.currentTimeMillis() > sDeadline) {
            sPendingName = null;
            sActivity = null;
            return false;
        }
        if (conversationId == null || conversationId.isEmpty()) {
            return false;
        }
        String name = sPendingName;
        sPendingName = null;
        try {
            // 名字以聊天页为准（这里拿到的就是真的群名），可信
            Config.rememberSession(conversationId, name, true);
            // 白名单里原本记的是 name:xxx，换成真群号。
            // 用「只改这一条」的原子操作：整份写回会抹掉别人刚加的群。
            Config.rebindFatFishSession("name:" + name, conversationId);
            Logs.add("大肥鱼按群：" + name + " 已绑定群号 " + conversationId);
        } catch (Throwable t) {
            Logs.add("大肥鱼按群：绑定异常 " + t);
        }
        // 退回去，别把用户留在群里
        try {
            Activity activity = sActivity;
            sActivity = null;
            if (activity != null) {
                activity.onBackPressed();
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    /** 用户中途自己退出去了：清掉待绑定状态 */
    public static void cancel() {
        sPendingName = null;
        sActivity = null;
    }

    public static boolean busy() {
        return sPendingName != null;
    }

    private static int dp(Activity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }
}
