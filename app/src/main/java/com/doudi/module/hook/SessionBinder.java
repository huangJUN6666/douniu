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

    /**
     * 功能总开关（2026-12-06 关闭）。
     *
     * <p>关掉的原因：这条链会**替用户点进一个群、读 id、再自动按返回退出来**。
     * 它按返回的时机完全取决于「聊天页什么时候把会话 id 报上来」，
     * 落点可能是用户自己刚进的那个会话 —— 宿主内部页面栈被多弹一层，
     * 之后真实返回键就找不到该退哪一页了（会话里「返回没反应」）。
     *
     * <p>代价：面板里「全部群」新点开的群，第一次拿不到真实群号，
     * 靠消息自己带过来的 id 慢慢补；绑定的便利没了，但不会再偷偷动导航。
     * 要恢复把这里改成 true 即可，代码都留着。
     */
    private static final boolean ENABLED = false;

    private SessionBinder() {
    }

    /** 用户拨开了某个还没绑定 id 的群：去把它认下来。 */
    public static void learn(Activity activity, String name, int rowTop) {
        if (!ENABLED) {
            return;
        }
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
        if (!ENABLED) {
            return false;
        }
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
                AutoNav.backPressed(activity);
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

    /* ------------------------- 一键锁定当前屏幕的群 ID ------------------------- */

    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());

    private static boolean sLocking;
    private static int sLockDone;
    private static int sLockMiss;

    /**
     * 把消息页当前屏幕上的群逐个「点进去 → 读会话 id → 绑上名字 → 退回来」。
     *
     * <p>为什么要这么土：消息列表那一行只有名字（Flare 画的），会话 id 只在
     * 消息对象上有；两边没有共同字段，靠名字模糊匹配迟早绑错群 —— 绑错就会
     * 把回复发到别人群里，这是最不能接受的错误。点进去读一次，id 是真身。
     *
     * <p>只处理「还没有真 id」的行：已经绑好的不碰，减少对宿主的干扰。
     * 一次性操作，跑完就结束，不会常驻。
     */
    public static void lockScreen(final Activity activity, final java.util.List<String[]> rows) {
        if (sLocking || activity == null || rows == null || rows.isEmpty()) {
            return;
        }
        final java.util.ArrayDeque<String[]> queue = new java.util.ArrayDeque<String[]>();
        for (String[] row : rows) {
            if (row == null || row.length < 3) {
                continue;
            }
            String id = row[1];
            int top;
            try {
                top = Integer.parseInt(row[2]);
            } catch (Throwable t) {
                continue;
            }
            if (top <= 0) {
                continue;   // 不在当前屏幕上的行没有坐标，点不到
            }
            if (id != null && !id.isEmpty() && !id.startsWith("name:")) {
                continue;   // 已经有真 id
            }
            queue.add(new String[]{row[0], String.valueOf(top)});
        }
        if (queue.isEmpty()) {
            Logs.add("批量绑定：当前屏幕的群都已经有会话 id");
            return;
        }
        sLocking = true;
        sLockDone = 0;
        sLockMiss = 0;
        Logs.add("批量绑定：开始，这次要认 " + queue.size() + " 个群（每个约 4 秒）");
        lockStep(activity, queue);
    }

    private static void lockStep(final Activity activity, final java.util.ArrayDeque<String[]> queue) {
        final String[] item = queue.poll();
        if (item == null || activity == null || activity.isFinishing()) {
            sLocking = false;
            Logs.add("批量绑定：结束，成功 " + sLockDone + " 个，没读到 id " + sLockMiss + " 个");
            return;
        }
        try {
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (decor == null) {
                sLocking = false;
                return;
            }
            int top = Integer.parseInt(item[1]);
            GroupAutoReply.tapAt(decor, decor.getWidth() / 2f, top + dp(activity, 40));
        } catch (Throwable t) {
            sLocking = false;
            return;
        }
        MAIN.postDelayed(() -> {
            String id = null;
            try {
                id = GroupAutoReply.currentConversationId();
            } catch (Throwable ignored) {
            }
            if (id != null && !id.isEmpty()) {
                try {
                    Config.rememberSession(id, item[0], true);
                    Config.rebindFatFishSession("name:" + item[0], id);
                } catch (Throwable ignored) {
                }
                sLockDone++;
                Logs.add("批量绑定：" + item[0] + " → " + id);
            } else {
                sLockMiss++;
                Logs.add("批量绑定：" + item[0] + " 没读到会话 id，跳过");
            }
            try {
                if (activity != null && !activity.isFinishing()) {
                    activity.onBackPressed();
                }
            } catch (Throwable ignored) {
            }
            MAIN.postDelayed(() -> lockStep(activity, queue), 1300L);
        }, 2600L);
    }

    private static int dp(Activity activity, int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }
}
