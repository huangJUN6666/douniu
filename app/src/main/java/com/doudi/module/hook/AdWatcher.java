package com.doudi.module.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.doudi.module.util.Logs;

import java.util.ArrayList;
import java.util.List;

/**
 * 看广告领金币（抖音极速版的激励视频）。
 *
 * <h3>为什么不能「点开→等 20 秒→返回」</h3>
 * 激励视频的奖励是**播放完成后由服务端回调**发放的。中途返回，广告没播完，
 * 服务端不给奖励，还会计一次「无效观看」。所以必须等到广告自己放完、
 * 出现「领取奖励 / 开心收下」再点，这才是有效的。
 *
 * <h3>怎么做</h3>
 * <ol>
 *   <li>在信息流里找广告入口（「看广告」这类文案），点开；</li>
 *   <li>每秒扫一次屏幕：出现领奖按钮就点掉；出现「跳过」且已经播了 25 秒以上才点；</li>
 *   <li>超时（45 秒）就按返回收尾，绝不无限等待；</li>
 *   <li>结束后把当前界面记录下来，交给调用方继续刷视频。</li>
 * </ol>
 *
 * <p>全程只读屏幕文字，不去猜广告 SDK 的类名 —— 那玩意儿每版都换，
 * 而「领取奖励」四个字是产品经理定的，反而稳定。
 */
public final class AdWatcher {

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private static volatile boolean sRunning;
    private static volatile long sStartedAt;
    /** 这次看广告是否已经点到过领奖按钮 */
    private static volatile boolean sRewarded;
    /** 入口探针只打一次，避免刷屏 */
    private static volatile boolean sProbed;

    /** 本次运行累计看了几个广告 */
    private static volatile int sCount;
    /** 上次尝试的时间，防止在一次任务里反复点击 */
    private static volatile long sLastTry;
    /** 上次广告结束的时间戳 */
    private static volatile long sFinishedAt;
    /** 点开广告时所在的 Activity：只有还停在它上面才允许按返回 */
    private static volatile java.lang.ref.WeakReference<Activity> sAdActivity =
            new java.lang.ref.WeakReference<>(null);

    /** 广告最长观察时间：超过就当它卡住了，返回收尾 */
    private static final long MAX_WATCH_MS = 45_000L;
    /** 至少播这么久才允许点「跳过」，太早点等于白看 */
    private static final long MIN_SKIP_MS = 25_000L;

    private static Runnable sOnDone;

    private AdWatcher() {
    }

    public static boolean busy() {
        return sRunning;
    }

    public static int count() {
        return sCount;
    }

    public static void resetCount() {
        sCount = 0;
        sProbed = false;
    }

    /**
     * 找广告并点开。
     *
     * <p>实测（极速版首页截图）广告入口**不在信息流浮层**，而是在右上角
     * 「赚钱」进去的金币任务页里，叫「看广告赚金币」。所以这里分两步：
     * 当前页面就有入口就直接点；没有就先点「赚钱」进任务页，再找。
     *
     * @return true 表示已经进入广告流程，调用方应停止翻页等它结束
     */
    public static boolean tryStart(Activity activity) {
        // 看广告赚金币只有极速版有：正式版没有这块入口，硬找只会点歪。
        if (!com.doudi.module.DouDiModule.isLite()) {
            return false;
        }
        if (sRunning || activity == null || activity.getWindow() == null) {
            return false;
        }
        // 两次尝试至少隔 15 秒，避免在没有广告位的时候疯狂点
        long now = System.currentTimeMillis();
        if (now - sLastTry < 15_000L) {
            return false;
        }
        sLastTry = now;

        View decor = activity.getWindow().getDecorView();

        // 1. 当前页面就有「看广告」：直接点
        View entry = findByText(decor, AD_ENTRY_WORDS);
        if (entry != null) {
            if (click(entry)) {
                begin(activity, PHASE_PLAY, "已点开广告入口");
                return true;
            }
        }

        // 2. 没有就进「赚钱」页找。这里必须精确匹配 ——
        //    视频文案里出现「赚钱」两个字太常见，用 contains 会点歪。
        View nav = findExactText(decor, "赚钱");
        if (nav != null) {
            if (click(nav)) {
                begin(activity, PHASE_NAV, "已进赚钱页找广告");
                return true;
            }
        }

        probe(decor);
        return false;
    }

    /** 广告入口的常见文案。任务页里是「看广告赚金币」，长度 6，别卡太死。 */
    private static final String[] AD_ENTRY_WORDS = {
            "看广告", "看视频赚", "去观看", "立即观看",
    };

    /** 0=空闲 1=已在赚钱页找入口 2=广告播放中 */
    private static final int PHASE_NAV = 1;
    private static final int PHASE_PLAY = 2;
    private static volatile int sPhase;

    private static void begin(Activity activity, int phase, String log) {
        sRunning = true;
        sRewarded = false;
        sPhase = phase;
        sAdActivity = new java.lang.ref.WeakReference<>(activity);
        sStartedAt = System.currentTimeMillis();
        Logs.add("看广告：" + log);
        HANDLER.postDelayed(STEP, 2000L);
    }

    private static boolean click(View view) {
        try {
            return view.performClick();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 只观察，不点击。
     *
     * <p>给「任务页自动领金币」用：它在任务页里点开了「看广告」，
     * 广告已经拉起来了，这里只负责等到播完领奖，别再去点入口。
     */
    public static void observeOnly() {
        if (sRunning) {
            return;
        }
        sRunning = true;
        sRewarded = false;
        sProbed = true;
        sPhase = PHASE_PLAY;
        sAdActivity = new java.lang.ref.WeakReference<>(FatFishHook.currentActivity());
        sStartedAt = System.currentTimeMillis();
        Logs.add("看广告：任务页已拉起广告，开始观察");
        HANDLER.postDelayed(STEP, 2000L);
    }

    /** 观察期：每秒看一次，等领奖按钮或超时。 */
    private static final Runnable STEP = new Runnable() {
        @Override
        public void run() {
            if (!sRunning) {
                return;
            }
            long elapsed = System.currentTimeMillis() - sStartedAt;
            try {
                Activity activity = FatFishHook.currentActivity();
                if (activity == null || activity.getWindow() == null) {
                    finish("页面已关闭");
                    return;
                }
                View decor = activity.getWindow().getDecorView();

                // ---- 阶段一：已在赚钱页，找「看广告赚金币」
                if (sPhase == PHASE_NAV) {
                    View entry = findByText(decor, AD_ENTRY_WORDS);
                    if (entry != null) {
                        if (click(entry)) {
                            sPhase = PHASE_PLAY;
                            sStartedAt = System.currentTimeMillis();
                            Logs.add("看广告：赚钱页已点开广告，等它播完");
                            HANDLER.postDelayed(STEP, 2500L);
                            return;
                        }
                    }
                    // 8 秒还没找到：页面上没有广告任务（今天做完了），退回去
                    if (elapsed > 8000L) {
                        Logs.add("看广告：赚钱页没找到「看广告赚金币」。"
                                + "要么今天任务做完了，要么这个号还没有广告入口"
                                + "（新号前几天不给，先手动用几天）");
                        back(activity);
                        HANDLER.postDelayed(() -> finish("任务页无广告"), 800L);
                        return;
                    }
                    HANDLER.postDelayed(STEP, 1000L);
                    return;
                }

                // ---- 阶段二：广告播放中
                // 1. 领奖按钮最优：点了就说明这次有效
                View reward = findByText(decor,
                        new String[]{"领取奖励", "开心收下", "领取", "知道了"});
                if (reward != null && elapsed > 5000L) {
                    reward.performClick();
                    sRewarded = true;
                    Logs.add("看广告：已点领奖（" + (elapsed / 1000) + " 秒）");
                    // 给它 1.5 秒过渡，然后收尾
                    HANDLER.postDelayed(() -> finish("领奖完成"), 1500L);
                    return;
                }

                // 2. 超时：广告卡住或不是激励视频，返回收尾。
                //    但只有「还停在当初那个 Activity 上」才按返回 ——
                //    广告如果已经自己播完回到信息流，这一下就把抖音退掉了。
                if (elapsed > MAX_WATCH_MS) {
                    Activity origin = sAdActivity.get();
                    if (origin != null && origin == activity) {
                        back(activity);
                        HANDLER.postDelayed(() -> finish("超时返回"), 800L);
                    } else {
                        finish("超时但已离开广告页");
                    }
                    return;
                }

                // 3. 播够时间了才允许跳过（早于 25 秒跳过等于白看）
                View skip = findByText(decor, new String[]{"跳过"});
                if (skip != null && elapsed > MIN_SKIP_MS) {
                    skip.performClick();
                    Logs.add("看广告：倒计时结束，点跳过");
                }
            } catch (Throwable t) {
                Logs.error("看广告异常 " + t.getClass().getSimpleName());
            }
            HANDLER.postDelayed(STEP, 1000L);
        }
    };

    private static void finish(String why) {
        if (!sRunning) {
            return;
        }
        sRunning = false;
        sFinishedAt = System.currentTimeMillis();
        long seconds = (System.currentTimeMillis() - sStartedAt) / 1000;
        if (sRewarded) {
            sCount++;
        }
        Logs.add("看广告结束（" + why + "，" + seconds + " 秒，"
                + (sRewarded ? "已领奖，累计 " + sCount + " 个" : "未领到奖") + "）");
        // 领完奖大概率还停在赚钱页。不退回信息流的话，主循环找不到翻页器，
        // 会一直空转，看起来就像「卡住了」。
        leaveNonFeed(2);

        Runnable done = sOnDone;
        sOnDone = null;
        if (done != null) {
            HANDLER.postDelayed(done, 1500L);
        }
    }

    /**
     * 如果当前页面不是信息流，按返回退回去（最多 {@code attempts} 次）。
     *
     * <p>退到信息流就不再按了 —— 多按一下会把抖音退掉。
     */
    private static void leaveNonFeed(final int attempts) {
        if (attempts <= 0) {
            return;
        }
        HANDLER.postDelayed(() -> {
            try {
                Activity activity = FatFishHook.currentActivity();
                if (activity == null || activity.getWindow() == null) {
                    return;
                }
                if (AutoScrollHook.findPager(activity.getWindow().getDecorView()) != null) {
                    return;
                }
                back(activity);
                Logs.add("看广告：退回信息流");
                leaveNonFeed(attempts - 1);
            } catch (Throwable ignored) {
            }
        }, 700L);
    }

    /** 广告结束后要做的事（通常是继续刷视频）。 */
    public static void setOnDone(Runnable action) {
        sOnDone = action;
    }

    /** 强制收尾（用户关开关时调用）。 */
    public static void stop() {
        sRunning = false;
        sOnDone = null;
    }

    // ------------------------------------------------------------ 视图查找

    /** 按文字找可点控件。只认 6 字以内的短文本，避免匹配到广告正文。 */
    private static View findByText(View node, String[] words) {
        if (node == null || !node.isShown()) {
            return null;
        }
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null) {
                String text = cs.toString().trim();
                if (text.length() > 0 && text.length() <= 12) {
                    for (String word : words) {
                        if (text.contains(word)) {
                            View clickable = clickableOf(node);
                            return clickable != null ? clickable : node;
                        }
                    }
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByText(group.getChildAt(i), words);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 精确匹配文字（右上角「赚钱」这类按钮）。 */
    private static View findExactText(View node, String word) {
        if (node == null || !node.isShown()) {
            return null;
        }
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null && cs.toString().trim().equals(word)) {
                View clickable = clickableOf(node);
                return clickable != null ? clickable : node;
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findExactText(group.getChildAt(i), word);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 面板「立即试一次」用：外面不用关心内部状态。 */
    public static String tryOnce() {
        if (sRunning) {
            return "正在看广告，等它结束";
        }
        Activity activity = FatFishHook.currentActivity();
        if (activity == null) {
            return "先回到抖音首页再试";
        }
        if (tryStart(activity)) {
            return "已开始，去日志看进度";
        }
        return "没找到广告入口，日志里有屏幕候选";
    }

    private static View clickableOf(View view) {
        View current = view;
        for (int i = 0; i < 5 && current != null; i++) {
            if (current.isClickable()) {
                return current;
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    /**
     * 探针：把屏幕上带「广告/金币/领取」的短文本记下来。
     *
     * <p>极速版每次改版都会换文案，靠日志能看到真实入口长什么样，
     * 不用用户截图。
     */
    private static void probe(View node) {
        if (sProbed) {
            return;
        }
        List<String> hits = new ArrayList<>();
        collectHints(node, hits, 0);
        if (!hits.isEmpty()) {
            sProbed = true;
            Logs.add("看广告：没找到入口，屏幕候选 = " + hits);
        }
    }

    /** 广告结束的时间戳，用来判断「现在是不是还停在广告页」。 */
    public static long lastFinishAt() {
        return sFinishedAt;
    }

    private static void collectHints(View node, List<String> out, int depth) {
        if (node == null || out.size() >= 6 || depth > 20 || !node.isShown()) {
            return;
        }
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null) {
                String text = cs.toString().trim();
                if (text.length() > 0 && text.length() <= 10
                        && (text.contains("广告") || text.contains("金币")
                        || text.contains("领取") || text.contains("赚"))) {
                    out.add(text);
                }
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectHints(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void back(Activity activity) {
        try {
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK));
            activity.dispatchKeyEvent(new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK));
        } catch (Throwable ignored) {
        }
    }
}
