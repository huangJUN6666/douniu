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
    /** 进群后待多久再退。要够「读页面 → 调模型 → 再发」整条链走完，9 秒常常不够。 */
    private static final long DWELL_MS = 16_000L;
    private static final long BASE_GAP_MS = 20_000L;
    private static final int MAX_ROWS = 6;

    private static boolean sOn;
    private static boolean sBusy;

    /** 巡逻是否正在跑自己那一轮（跑着的时候收尾由它负责，别重复按返回）。 */
    public static boolean busy() {
        return sOn && sBusy;
    }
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

    /**
     * 刷视频那条链路（大肥鱼/一条龙）在跑的时候，巡逻一律不启动。
     *
     * <h3>为什么必须互斥</h3>
     * 两边都要「占着前台」：巡逻要先把页面点到「消息」tab、再点某一行会话进群，
     * 刷视频要停在信息流里点右侧栏的赞/评论。同时开着的表现就是：
     * 视频刷着刷着，屏幕突然跳到消息页、然后钻进一个群 —— 用户看到的就是
     * 「为什么会点出群聊」。而且一旦进了群，信息流就不在了，
     * 大肥鱼的翻页/评论整条链路卡死在群聊页，只能等看门狗超时。
     *
     * <p>所以这里不是「优先谁」，而是<b>根本不允许同时存在</b>：
     * 刷视频开着 → 巡逻停；用户想用群回复，把自动刷关掉即可。
     */
    public static void syncWithConfig() {
        boolean patrol = Config.sessionPatrol();
        boolean group = Config.fatFishGroupReply();
        boolean feed = Config.fatFishEnabled() || Config.autoFlow();
        if (feed) {
            // 注意：这里 stop() 之后再 start() 会把「已停止」刷进日志，
            // 用 sExplained 兜一下，否则每次页面切换都来一行。
            if (sOn) {
                stop();
                Logs.add("群巡逻：自动刷视频已开启，巡逻让位（避免跳到消息页/群聊）");
            }
            return;
        }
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
        // 运行期护栏：syncWithConfig() 只在页面切换时调，用户刚在面板上打开
        // 「自动刷视频」不会产生 onResume，这一拍必须自己收手，
        // 否则还会再点一次会话行进群 —— 那就是「刷着刷着跳出群聊」。
        if (Config.fatFishEnabled() || Config.autoFlow()) {
            Logs.add("群巡逻：检测到自动刷视频在跑，立刻让位");
            stop();
            return;
        }
        if (SystemClock.uptimeMillis() < sCooldownUntil) {
            return;
        }
        String target = GroupAutoReply.nextPendingConversation();
        Activity activity = ActivityTracker.current();
        if (activity == null || activity.isFinishing()) {
            return;
        }
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor == null || decor.getHeight() <= 0) {
            return;
        }
        // 类名判据优先（ChatRoomActivity 一定是会话页），控件判据兜底。
        if (ChatPage.isChat(activity) || hasBottomInput(decor)) {
            // 已经停在会话页：如果是名单里的群，就地接一句。
            //
            // 不补这一条的话，只要页面停在任何一个会话里（用户自己点进去、
            // 或巡逻进来说完没退出去、或抖音冷启动恢复上次的会话页），
            // 巡逻每一拍都从这里 return —— 表现就是「开了群，一条都不回」。
            replyInPlace(activity);
            return;
        }
        List<MessageListScanner.Item> rows = MessageListScanner.scanRows(decor, 10);
        if (rows == null || rows.isEmpty()) {
            if (target != null && !target.isEmpty()) {
                Logs.add("群巡逻：消息页上读不到会话行，先放弃这条");
                GroupAutoReply.clearPendingConversation(target);
            }
            return;
        }
        if (target == null || target.isEmpty()) {
            // 没有待回会话时，主动去看一眼「开着 + 有未读」的群。
            //
            // 这是「开了群却一条不回」的兜底：以前只等消息层把它塞进待回队列，
            // 而消息层在 41.5 上收不到后台消息（getMsgType 只有气泡渲染才走），
            // 于是队列永远空、巡逻永远不动。现在只要消息页上有未读红点，
            // 就自己进去一次 —— 进群后页面会重放消息，回复流程自然被触发。
            tryIdleVisit(activity, decor, rows);
            return;
        }
        if (!allowed(target)) {
            // 没勾过的群不打扰：直接丢掉这条，连进都不进。
            GroupAutoReply.clearPendingConversation(target);
            Logs.add("群巡逻：" + shortId(target) + " 不在名单里，跳过");
            return;
        }
        sBusy = true;
        sTarget = target;
        sRows = new ArrayList<>(rows);
        sTry = 0;
        Logs.add("群巡逻：名单里的群来消息了，开始找它（" + shortId(target) + "）");
        MAIN.postDelayed(SessionPatrol::tryNextRow, 300L);
    }

    /* ------------------ 主动巡检：开着 + 有未读 → 进去看一眼 ------------------ */

    private static final long IDLE_GAP_MS = 20_000L;
    private static final long IDLE_SAME_GROUP_MS = 8 * 60_000L;

    /** 每个会话上一次看到的最后消息时间（库驱动，和界面角标无关） */
    private static final java.util.Map<String, Long> LAST_MSG = new java.util.HashMap<String, Long>();
    private static boolean sSeeded;

    /**
     * 库里判定「刚有新消息」的群名集合。
     *
     * <p>为什么要多这一路：抖音消息页的未读角标是自绘的，行描述里带不带
     * 「未读N条消息」完全看它心情 —— 真机同一屏里，「阿轩的搞机群」带了，
     * 紧挨着的「炒股赔100个以上的」没带。只认界面文本就会漏掉一半群。
     *
     * <p>{@code conversation_list.updated_time} 是消息落地时间，新消息一定推大它，
     * 和界面怎么画无关。第一次调用只记基线，不然一启动会把所有群都进一遍。
     */
    private static java.util.Set<String> dbFreshNames() {
        java.util.Set<String> fresh = new java.util.HashSet<String>();
        java.util.Map<String, Long> cur = ImWcdb.lastMessageTimes();
        if (cur.isEmpty()) {
            return fresh;
        }
        boolean first = !sSeeded;
        // 先只比时间，把「刚有新消息」的会话挑出来。
        // 大多数轮次都是空的，这一步能挡掉后面读白名单、解析档案的全部开销。
        java.util.List<String> changed = new java.util.ArrayList<String>();
        for (java.util.Map.Entry<String, Long> en : cur.entrySet()) {
            String id = en.getKey();
            long t = en.getValue() == null ? 0L : en.getValue();
            if (id == null || id.isEmpty() || t <= 0L) {
                continue;
            }
            Long old = LAST_MSG.put(id, t);
            if (first) {
                continue;               // 第一轮只记基线
            }
            if (old == null || t <= old) {
                continue;               // 时间没往前推 = 没有新消息
            }
            changed.add(id);
        }
        if (first) {
            sSeeded = true;
            Logs.add("群巡逻：已记住 " + cur.size() + " 个会话的最后消息时间，等新消息");
        }
        if (changed.isEmpty()) {
            return fresh;
        }
        java.util.Map<String, String> nameOf = new java.util.HashMap<String, String>();
        for (GroupRegistry.Group g : GroupRegistry.all()) {
            if (g != null && g.id != null && !g.id.isEmpty()
                    && g.name != null && !g.name.isEmpty()) {
                nameOf.put(g.id, g.name);
            }
        }
        java.util.Set<String> allow = Config.fatFishSessionAllow();
        boolean all = Config.fatFishReplyAll();
        for (String id : changed) {
            String name = nameOf.get(id);
            if (name == null || name.isEmpty()) {
                Logs.add("群巡逻：" + shortId(id) + " 有新消息，但档案里没名字，跳过");
                continue;               // 没名字没法在消息页上定位这一行
            }
            if (!(all || allow.contains(id) || allow.contains("name:" + name))) {
                continue;               // 这个群没开
            }
            if (Config.sessionDenied(id, name)) {
                continue;
            }
            fresh.add(MessageListScanner.normalize(name));
        }
        return fresh;
    }

    /** 每个群上一次主动进去的时间（按群名记，名字比 id 好拿）。 */
    private static final java.util.Map<String, Long> LAST_VISIT = new java.util.HashMap<String, Long>();

    private static long sIdleNext;
    private static boolean sIdleVisit;
    private static String sIdleName;

    private static void tryIdleVisit(Activity activity, View decor,
                                     List<MessageListScanner.Item> rows) {
        // 库里刚冒出新消息的群：这一路不看界面角标，所以角标没画出来也照样进
        java.util.Set<String> fresh = dbFreshNames();
        boolean freshHit = !fresh.isEmpty();
        if (!freshHit && SystemClock.uptimeMillis() < sIdleNext) {
            return;
        }
        java.util.Set<String> allow = Config.fatFishSessionAllow();
        boolean all = Config.fatFishReplyAll();
        if (allow.isEmpty() && !all) {
            return;     // 一个群都没开
        }
        final long now = System.currentTimeMillis();
        for (MessageListScanner.Item row : rows) {
            if (row == null) {
                continue;
            }
            String name = MessageListScanner.normalize(row.name);
            boolean dbNew = name != null && !name.isEmpty() && fresh.contains(name);
            if (!row.unread && !dbNew) {
                continue;   // 既没有未读角标，库里也没有新消息
            }
            if (!Config.usableSessionName(name)) {
                continue;
            }
            boolean opted = all || allow.contains("name:" + name);
            if (!opted) {
                continue;
            }
            if (Config.sessionDenied(null, name)) {
                continue;
            }
            Long last = LAST_VISIT.get(name);
            // 同一群至少隔这么久再进下一次。
            //
            // 库驱动那一路原来完全跳过这个去重，于是群一活跃（几十条/分钟）就会
            // 反复「进群 → 退回 → 再进群」，屏幕一直被占着 —— 用户看到的就是「卡住」。
            // 现在库驱动也留 3 分钟：够回一句话，又不会把手机搞得没法用。
            long sameGap = dbNew ? 3 * 60_000L : IDLE_SAME_GROUP_MS;
            if (last != null && now - last < sameGap) {
                continue;
            }
            sIdleVisit = true;
            sIdleName = name;
            sBusy = true;
            sTarget = name;
            LAST_VISIT.put(name, now);
            sIdleNext = SystemClock.uptimeMillis() + IDLE_GAP_MS;
            Logs.add("群巡逻：主动进「" + name + "」看一眼（"
                    + (dbNew ? "库里有新消息" : "这一行有未读") + "）");
            GroupAutoReply.beginPatrolVisit();
            GroupAutoReply.tapAt(decor, decor.getWidth() * 0.45f, row.centerY);
            MAIN.postDelayed(SessionPatrol::checkIdleOpened, 2600L);
            return;
        }
    }

    private static void checkIdleOpened() {
        String id = GroupAutoReply.currentPageConversation();
        if (id == null || id.isEmpty()) {
            Logs.add("群巡逻：进「" + sIdleName + "」没读到会话 id，退出");
            finishIdle();
            return;
        }
        if (sIdleName != null && !sIdleName.isEmpty()) {
            // 顺手绑定：名字是消息页上的真名，id 是进来以后读到的真身。
            Config.rememberSession(id, sIdleName, true);
            Config.rebindFatFishSession("name:" + sIdleName, id);
        }
        Logs.add("群巡逻：进到了「" + sIdleName + "」id=" + shortId(id) + "，等它接一句");
        // 界面驱动：钩子在 41.5 的缓存渲染路线上不响，进群后直接看页面回一句
        final String convId = id;
        final String convName = sIdleName;
        MAIN.postDelayed(() -> GroupAutoReply.onUiTurn(convId, convName), 2600L);
        MAIN.postDelayed(SessionPatrol::finishIdle, DWELL_MS);
    }

    /**
     * 已经停在会话页时，就地接一句。
     *
     * <p>只在「名单里的群」里做，而且必须库里确实来了新消息 —— 用户只是翻旧消息
     * 或者页面停在那里没动时，不打扰。
     */
    private static void replyInPlace(Activity activity) {
        if (SystemClock.uptimeMillis() < sIdleNext) {
            return;
        }
        String id = GroupAutoReply.currentPageConversation();
        if (id == null || id.isEmpty()) {
            return;
        }
        if (!allowed(id)) {
            return;
        }
        if (!takeFreshFor(id)) {
            return;                 // 没有新消息，只是停在这一页
        }
        sIdleNext = SystemClock.uptimeMillis() + 45_000L;
        Logs.add("群巡逻：停在名单里的群里，就地接一句（" + shortId(id) + "）");
        GroupAutoReply.onUiTurn(id, "");
    }

    /**
     * 这个会话是否有我还没处理过的新消息。有就顺手把水位抬到最新，
     * 保证同一批消息只触发一次回复（否则每 45 秒就会再试一次，变成水群）。
     */
    private static boolean takeFreshFor(String id) {
        java.util.Map<String, Long> cur = ImWcdb.lastMessageTimes();
        if (cur.isEmpty()) {
            return true;            // 库没抓到就别拦，交给 onUiTurn 自己的 60 秒冷却
        }
        Long now = cur.get(id);
        if (now == null || now <= 0L) {
            return true;
        }
        Long seen = LAST_MSG.put(id, now);
        return seen == null || now > seen;
    }

    private static void finishIdle() {
        GroupAutoReply.endPatrolVisit();
        leaveChat();
        sIdleVisit = false;
        sIdleName = null;
        reset();
    }

    /**
     * 退出会话页。
     *
     * <p>**绝不能用 {@code activity.onBackPressed()}** —— 抖音 41.5 的聊天页是
     * Activity 里的 fragment，直接调 Activity 的 onBackPressed 只会走宿主默认分支，
     * <b>不会 pop fragment</b>；更糟的是它会让宿主的页面栈和界面不同步：
     * 之后再按真实返回键，宿主不知道该退哪一页，表现就是
     * 「进入会话后返回点了没反应，换一个会话还是没反应」。
     * 这正是 AutoNav 被全局关掉（{@code ENABLED=false}）的原因。
     *
     * <p>正确入口是 AndroidX 的 {@code OnBackPressedDispatcher}：它把事件交给
     * 当前 fragment 注册的回调，和用户亲手按返回走的是同一条路，栈不会乱。
     */
    private static void leaveChat() {
        Activity activity = ActivityTracker.current();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        // 1) 首选：OnBackPressedDispatcher（fragment 架构必须走这条）
        try {
            Object dispatcher = activity.getClass()
                    .getMethod("getOnBackPressedDispatcher").invoke(activity);
            if (dispatcher != null) {
                dispatcher.getClass().getMethod("onBackPressed").invoke(dispatcher);
                Logs.add("群巡逻：已退出会话页（返回分发器）");
                return;
            }
        } catch (Throwable ignored) {
        }
        // 2) 兜底：合成按键。比 onBackPressed() 安全 —— 走的是完整按键分发链
        try {
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
            Logs.add("群巡逻：已退出会话页（合成返回键）");
        } catch (Throwable ignored) {
        }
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
        Activity activity = ActivityTracker.current();
        View decor = activity == null || activity.getWindow() == null
                ? null : activity.getWindow().getDecorView();
        MessageListScanner.Item row = sRows.get(sTry);
        sTry++;

        // 硬保护（2026-12-06）：只要这一屏已经是聊天页，就绝不再点任何一行。
        //
        // 上一版唯一的闸门在 step()，而它靠 EditText 判聊天页，在这个版本永远判 false。
        // 结果巡逻把「用户正停着的群聊」当成消息列表，一行接一行点下去 ——
        // 每点一行就叠一层宿主页面，点满 6 行之后返回键已经不知道该退哪一页。
        // 这里在真正下手之前再判一次：宁可这一轮放弃，也不碰用户正在看的会话。
        if (ChatPage.isChat(activity) || (decor != null && ChatPage.isChat(decor))) {
            Logs.add("群巡逻：当前已经在会话页，停止点击（本轮放弃）");
            GroupAutoReply.clearPendingConversation(sTarget);
            reset();
            return;
        }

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
            // 9 秒只是**兜底**：正常情况下 GroupAutoReply 一发出回复就会调
            // onReplied() 立刻返回消息页。这里留着是为了「AI 决定不回 / 发送失败」时
            // 别把人一直困在会话里。
            MAIN.postDelayed(SessionPatrol::finish, DWELL_MS);
            return;
        }
        backToPage();
        // 点开的是「别的会话」：已经进了聊天页，但没有自动返回可用（AutoNav 全局关闭），
        // 继续按行点只会在别人会话里乱翻。这一轮直接收尾，让用户自己按返回。
        try {
            Activity activity = ActivityTracker.current();
            View decor = activity == null || activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            if (ChatPage.isChat(activity) || (decor != null && ChatPage.isChat(decor))) {
                Logs.add("群巡逻：点开的是别的会话，停止本轮（避免继续叠页面）");
                finish();
                return;
            }
        } catch (Throwable ignored) {
        }
        MAIN.postDelayed(SessionPatrol::tryNextRow, 800L);
    }

    /** 收尾：退到消息页，清标记，进入冷却。 */
    private static void finish() {
        // 幂等：AI 发完回复会先调一次 onReplied()，9 秒兜底定时器随后也会来一次。
        // 不收这个口的话，第二次会在用户已经自己回到别的页面时又按一次返回。
        if (!sBusy) {
            return;
        }
        backToPage();
        if (sTarget != null) {
            GroupAutoReply.clearPendingConversation(sTarget);
        }
        long gap = BASE_GAP_MS + (long) (Math.random() * 20_000L);
        sCooldownUntil = SystemClock.uptimeMillis() + gap;
        reset();
    }

    /**
     * AI 已经把回复发出去了 —— 立刻收尾回消息页。
     *
     * <p>用户要的节奏是「进群 → 读 → 回一句 → 马上退出来」，不是「进去坐 9 秒」。
     * 所以正常路径由这个回调触发返回，{@code DWELL_MS} 只在「AI 决定不回 / 发送失败」
     * 时兜底，避免一直占着会话页。
     */
    public static void onReplied(String convId) {
        if (!sOn || !sBusy) {
            return;
        }
        if (sTarget != null && convId != null && !convId.isEmpty()
                && !sTarget.equals(convId)) {
            return;     // 别的会话发的，和这一轮无关
        }
        Logs.add("群巡逻：回复已发出，立即返回消息页");
        finish();
    }

    private static void backToPage() {
        try {
            Activity activity = ActivityTracker.current();
            if (activity == null || activity.isFinishing()) {
                return;
            }
            View decor = activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            if (decor != null && hasBottomInput(decor)) {
                pressBack(activity);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 巡逻收尾时自己按一次返回。
     *
     * <p>不能再用 {@code AutoNav.back}：那个类现在是全局关掉的（{@code ENABLED=false}，
     * 是排查返回键问题时留下的闸），于是巡逻进群之后永远回不到消息列表 ——
     * 每来一条新消息就叠一层会话页，用户按返回只能一层层退，
     * 看到的正是「开了会话大肥鱼就点不了返回」。
     *
     * <p>这里只在**巡逻自己打开的会话**里、且页面确实有输入框时按一次，
     * 不碰用户手动打开的页面（step/tryNextRow 里已有「当前是会话页就绝不动作」的闸）。
     */
    private static void pressBack(Activity activity) {
        if (activity == null) {
            return;
        }
        // 和 leaveChat 同一套：先走返回分发器，绝不直接 onBackPressed
        try {
            Object dispatcher = activity.getClass()
                    .getMethod("getOnBackPressedDispatcher").invoke(activity);
            if (dispatcher != null) {
                dispatcher.getClass().getMethod("onBackPressed").invoke(dispatcher);
                Logs.add("群巡逻：已按返回收起会话（返回分发器）");
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
            Logs.add("群巡逻：已派发返回键收起会话");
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

    /**
     * 屏幕下半部分有没有聊天输入条 —— 有就是在聊天页（消息页顶部的搜索框不算）。
     *
     * <h3>2026-12-06 判据修正（这是「会话里返回按不动」的直接原因）</h3>
     * 这里原来只认 {@code android.widget.EditText}。真机 uiautomator dump 的结果是：
     * 群聊页里 EditText 数量为 <b>0</b> —— 语音模式下底部是
     * {@code id/microphone_btn_new}（TextView，「按住 说话」），文字模式才是输入框。
     *
     * <p>于是 {@link #step()} 里的「在聊天页就不动」这道闸门从来没有关上过：
     * 用户停在群聊里，巡逻却以为还在消息页，每 5 秒按行坐标点一下，
     * 一路点开别的会话、点进别人主页 —— 宿主页面栈被叠乱，
     * 真实返回键和左上角 &lt; 就都退不出去了（真机已复现：连点两次返回、点 &lt; 全部无反应）。
     * 现在统一走 {@link ChatPage}，它同时认语音条、文字输入框和无障碍描述。
     */
    private static boolean hasBottomInput(View root) {
        return ChatPage.isChat(root);
    }
}
