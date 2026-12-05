package com.doudi.module.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.util.ArrayList;
import java.util.List;

/**
 * 消息页巡逻：人停在「消息」页，它替你去有消息的会话回一句再退回来。
 *
 * <p>触发不是「按顺序把群逛一遍」，而是**消息驱动**：
 * 消息层（{@link GroupAutoReply#onMessage}）收到不属于当前会话的新消息时，
 * 把会话 id 记进待回队列；巡逻只处理队列里的会话，处理完删掉。
 * 没有新消息就什么都不做，不空转、不瞎点。
 *
 * <p>难点：这个抖音版本（41.3）的会话行读不出群名（Flare 虚拟节点，
 * 行描述只有「在线」），没法「按名字找到那一行」。做法是逐行试：
 * 点开第 1 行 → 读当前会话 id → 不是目标就退回、点第 2 行……
 * 命中后停几秒让回复流程跑完，再退回消息页。
 *
 * <p>白名单：只进「按群开关」里勾过的群；一个都没勾时按「全部群都接」的开关走。
 * 不在名单里的会话直接跳过，连进去都不进。
 *
 * <p>刻意不做的事：你在聊天页时完全不动；两个会话之间随机隔 20~40 秒。
 */
public final class SessionPatrol {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final long INTERVAL_MS = 5000L;
    private static final long DWELL_MS = 9000L;
    private static final long BASE_GAP_MS = 20_000L;
    private static final int MAX_ROWS = 6;

    private static boolean sOn;
    private static boolean sBusy;
    private static long sCooldownUntil;

    private static String sTarget;
    private static List<MessageListScanner.Item> sRows;
    private static int sTry;

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            try {
                step();
            } catch (Throwable t) {
                Logs.error("群巡逻：出错 " + t.getClass().getSimpleName());
                reset();
            }
            if (sOn) {
                MAIN.postDelayed(this, INTERVAL_MS);
            }
        }
    };

    private SessionPatrol() {
    }

    public static void start() {
        if (sOn) {
            return;
        }
        sOn = true;
        Logs.add("群巡逻：已启动 —— 停在消息页就行，名单里的群来消息就进去回一句再退回来");
        MAIN.postDelayed(TICK, 2500L);
    }

    public static void stop() {
        if (!sOn) {
            return;
        }
        sOn = false;
        MAIN.removeCallbacks(TICK);
        reset();
        Logs.add("群巡逻：已停止");
    }

    /** 只在第一次说明「为什么没启动」，避免每次切页面都刷日志。 */
    private static boolean sExplained;

    public static void syncWithConfig() {
        boolean patrol = Config.sessionPatrol();
        boolean group = Config.fatFishGroupReply();
        if (patrol && group) {
            start();
            return;
        }
        stop();
        if (!sExplained) {
            sExplained = true;
            Logs.add("群巡逻：未启动（巡逻开关=" + patrol + " 会话大肥鱼=" + group
                    + "）—— 两个都要开才会跑");
        }
    }

    private static void reset() {
        sBusy = false;
        sTarget = null;
        sRows = null;
        sTry = 0;
    }

    private static void step() {
        if (!sOn || sBusy) {
            return;
        }
        if (!Config.sessionPatrol() || !Config.fatFishGroupReply()) {
            return;
        }
        if (SystemClock.uptimeMillis() < sCooldownUntil) {
            return;
        }
        String target = GroupAutoReply.nextPendingConversation();
        if (target == null || target.isEmpty()) {
            return;     // 没有新消息就老实待着
        }
        if (!allowed(target)) {
            // 没勾过的群不打扰：直接丢掉这条，连进都不进。
            GroupAutoReply.clearPendingConversation(target);
            Logs.add("群巡逻：" + shortId(target) + " 不在名单里，跳过");
            return;
        }
        Activity activity = FatFishHook.currentActivity();
        if (activity == null || activity.isFinishing()) {
            return;
        }
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor == null || decor.getHeight() <= 0) {
            return;
        }
        if (hasBottomInput(decor)) {
            return;     // 在聊天页，让原来的回复流程干活
        }
        List<MessageListScanner.Item> rows = MessageListScanner.scanPositions(decor, 10);
        if (rows == null || rows.isEmpty()) {
            Logs.add("群巡逻：消息页上读不到会话行，先放弃这条");
            GroupAutoReply.clearPendingConversation(target);
            return;
        }
        sBusy = true;
        sTarget = target;
        sRows = new ArrayList<>(rows);
        sTry = 0;
        Logs.add("群巡逻：名单里的群来消息了，开始找它（" + shortId(target) + "）");
        MAIN.postDelayed(SessionPatrol::tryNextRow, 300L);
    }

    /** 逐行试：点开 → 对一下会话 id → 不对就退回来试下一行。 */
    private static void tryNextRow() {
        if (sTarget == null || sRows == null) {
            reset();
            return;
        }
        if (sTry >= sRows.size() || sTry >= MAX_ROWS) {
            Logs.add("群巡逻：这几行都没对上，先放弃（可能被别的会话挤下去了）");
            GroupAutoReply.clearPendingConversation(sTarget);
            finish();
            return;
        }
        Activity activity = FatFishHook.currentActivity();
        View decor = activity == null || activity.getWindow() == null
                ? null : activity.getWindow().getDecorView();
        MessageListScanner.Item row = sRows.get(sTry);
        sTry++;
        if (decor == null || row == null || row.centerY <= 0) {
            finish();
            return;
        }
        GroupAutoReply.tapAt(decor, decor.getWidth() * 0.45f, row.centerY);
        MAIN.postDelayed(SessionPatrol::checkOpened, 1500L);
    }

    private static void checkOpened() {
        String current = GroupAutoReply.currentPageConversation();
        if (sTarget != null && sTarget.equals(current)) {
            String title = GroupAutoReply.currentPageTitle();
            Logs.add("群巡逻：进到了「" + (title == null || title.isEmpty()
                    ? shortId(sTarget) : title) + "」，等它回复");
            MAIN.postDelayed(SessionPatrol::finish, DWELL_MS);
            return;
        }
        backToPage();
        MAIN.postDelayed(SessionPatrol::tryNextRow, 800L);
    }

    /** 收尾：退到消息页，清标记，进入冷却。 */
    private static void finish() {
        backToPage();
        if (sTarget != null) {
            GroupAutoReply.clearPendingConversation(sTarget);
        }
        long gap = BASE_GAP_MS + (long) (Math.random() * 20_000L);
        sCooldownUntil = SystemClock.uptimeMillis() + gap;
        reset();
    }

    private static void backToPage() {
        try {
            Activity activity = FatFishHook.currentActivity();
            if (activity == null || activity.isFinishing()) {
                return;
            }
            View decor = activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            if (decor != null && hasBottomInput(decor)) {
                activity.dispatchKeyEvent(new android.view.KeyEvent(
                        android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
                activity.dispatchKeyEvent(new android.view.KeyEvent(
                        android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 这个会话在不在「要回」的名单里。名单空时按「全部群都接」开关走。 */
    private static boolean allowed(String id) {
        try {
            // 明确关掉的群，巡逻也不进 —— 开关关了就必须真的停。
            if (Config.sessionDenied(id, null)) {
                return false;
            }
            java.util.Set<String> allow = new java.util.HashSet<>(Config.fatFishSessionAllow());
            if (allow.isEmpty()) {
                return Config.fatFishReplyAll();
            }
            if (allow.contains(id)) {
                return true;
            }
            // 名单里可能是「name:群名」形式（还没绑定 id 的群）。
            // 这里用宽松取名：后台消息的会话名多半不是标题学来的，
            // 用严格的名字取法会得到空串，名单就永远比不中 —— 看起来就是「开了不回」。
            String name = Config.sessionNameLoose(id);
            return !name.isEmpty() && allow.contains("name:" + name);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String shortId(String id) {
        if (id == null) {
            return "";
        }
        return id.length() <= 6 ? id : id.substring(0, 6) + "…";
    }

    /** 屏幕下半部分有没有输入框 —— 有就是在聊天页（消息页顶部的搜索框不算）。 */
    private static boolean hasBottomInput(View root) {
        if (root == null || root.getHeight() <= 0) {
            return false;
        }
        List<View> all = new ArrayList<>();
        collectEditTexts(root, all, 0);
        int[] loc = new int[2];
        for (View v : all) {
            if (!(v instanceof android.widget.EditText) || !v.isShown()
                    || v.getWidth() <= 0 || v.getHeight() <= 0) {
                continue;
            }
            v.getLocationOnScreen(loc);
            if (loc[1] > root.getHeight() * 0.6f) {
                return true;
            }
        }
        return false;
    }

    private static void collectEditTexts(View view, List<View> out, int depth) {
        if (view == null || depth > 40) {
            return;
        }
        if (view instanceof android.widget.EditText) {
            out.add(view);
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectEditTexts(group.getChildAt(i), out, depth + 1);
            }
        }
    }
}
