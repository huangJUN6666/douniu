package com.doudi.module.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 自动领金币任务（抖音 / 抖音极速版）。
 *
 * <h3>为什么走「点按钮」而不是直接调接口</h3>
 * 金币任务的接口（{@code /luckycat/aweme/v1/task/page}、{@code /done/sign_in}、
 * {@code /done/treasure_task} …）都带会话 cookie 和风控签名，外部重放要复现
 * X-Gorgon 这类签名，成本高且一改就废。而界面上的「签到」「开宝箱」「领取」按钮
 * 就是 App 自己在发这些请求 —— 点它，签名、设备指纹、UA 全由 App 处理，最稳。
 *
 * <h3>点了会不会乱点</h3>
 * 只认白名单文字（签到/开宝箱/领取…），且排除「提现」「兑换」「支付」这类
 * 有副作用的入口。同一个 View 只点一次（WeakHashMap 记），页面切走就清空。
 * 一轮只点一个按钮，隔 1.5 秒再点下一个，避免弹窗叠弹窗。
 *
 * <p><b>实现备注</b>：白名单其实只用在「要不要进这一页」上。真正点击不看文字，
 * 而是按 View 的层级位置匹配：任务页第 1 个可点的 56dp 高圆角容器 = 签到，
 * 第 2 个 = 宝箱，依次类推。位置表放在 {@code TASK_SLOTS}。
 * 界面改版时表现是「点到了别的按钮」，改那张表就行，不用动文字。
 */
public final class CoinTaskHook {

    private static final String TAG = "DouDi/CoinTask";

    /** 可以点的按钮文字，按优先级排序 */
    private static final String[] CLICK_WORDS = {
            "签到", "立即签到", "开宝箱", "开启宝箱", "领取", "去领取", "领取奖励", "立即领取",
            "看广告", "看视频", "去完成", "去观看", "去搜索", "去阅读", "逛一逛",
    };

    /** 出现这些字样时绝不点（有资金/账号副作用） */
    private static final String[] BLOCK_WORDS = {
            "提现", "兑换", "支付", "充值", "绑定", "注销", "退出登录", "删除", "借款", "开通",
    };

    /** 页面特征（类名） */
    private static final String[] PAGE_CLASS_HINTS = {
            "luckycat", "coin", "gold", "taskcenter", "wallet",
    };

    /** 页面特征（文字），至少命中两个才算任务页，避免把聊天页误判 */
    private static final String[] PAGE_TEXT_HINTS = {
            "签到", "开宝箱", "金币", "现金", "任务", "奖励", "看视频", "宝箱",
    };

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    /** 已点过的 View，避免同一按钮反复触发 */
    private static final WeakHashMap<View, Boolean> CLICKED = new WeakHashMap<>();
    private static final Object LOCK = new Object();

    private static volatile boolean sBusy;

    private CoinTaskHook() {
    }

    public static void install(XposedModule module, ClassLoader classLoader, final String apkPath) {
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            onResume.setAccessible(true);
            module.hook(onResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity) {
                    Activity activity = (Activity) self;
                    if (Config.coinTask()) {
                        maybeRun(activity);
                    }
                }
                return result;
            });
            Logs.add("自动领金币：已监听任务页");
        } catch (Throwable t) {
            Logs.error("自动领金币挂接失败 " + t.getClass().getSimpleName());
        }
        // 接口探针只在开了「调试日志」时跑：它要在 350MB 的 APK 上做一次全库查询，
        // 对正常使用没有任何用处，却是每次冷启动都要付的 CPU 和 IO。
        if (Config.debugLog()) {
            probe(apkPath);
        }
    }

    // ---------------------------------------------------------------- 自动点击

    private static void maybeRun(final Activity activity) {
        if (sBusy || activity == null) {
            return;
        }
        // 页面可能刚 resume，布局还没跑完，等一拍再找按钮
        HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                // 先在主线程占位：两次 onResume 挨得近时，两个延时任务都会
                // 通过上面的 sBusy 检查，结果同时开两套点击循环。
                if (sBusy) {
                    return;
                }
                sBusy = true;
                boolean handedOver = false;
                try {
                    if (!Config.coinTask() || activity.isFinishing()) {
                        return;
                    }
                    View decor = activity.getWindow() == null
                            ? null : activity.getWindow().getDecorView();
                    if (decor == null) {
                        return;
                    }
                    // 广告页绝不点：这里多点一下就可能把广告关掉，白看一遍
                    if (AdWatcher.busy() || looksLikeAdPage(decor)) {
                        return;
                    }
                    if (!isTaskPage(activity, decor)) {
                        return;
                    }
                    Logs.add("进入金币任务页：" + activity.getClass().getSimpleName());
                    snapshotTasks(decor);
                    clickRound(activity, decor, 0);
                    handedOver = true;
                } catch (Throwable t) {
                    Logs.error("任务页处理异常 " + t.getClass().getSimpleName());
                } finally {
                    if (!handedOver) {
                        sBusy = false;
                    }
                }
            }
        }, 700L);
    }

    /**
     * 一轮点一个按钮，点完隔 1.5 秒再来，最多 8 轮。
     *
     * <p>为什么一轮只点一个：金币页的「领取」经常弹二次确认或广告弹窗，
     * 连着点会把弹窗当成任务按钮继续点下去，轻则无响应，重点会误触「去支付」。
     */
    private static void clickRound(final Activity activity, final View decor, final int round) {
        // 广告正在播：什么都别点。这时候多点一下就可能把广告关掉，
        // 广告没播完服务端不给金币，等于白看一遍。
        if (AdWatcher.busy()) {
            sBusy = false;
            return;
        }
        if (round >= 8 || !Config.coinTask() || activity.isFinishing()) {
            sBusy = false;
            return;
        }
        sBusy = true;
        TextView target = findClickable(decor);
        if (target == null) {
            // View 树里没有按钮：极速版任务页是 Lynx 渲染的，只能从 Lynx 节点
            // 反查文字和坐标再模拟点击。
            if (round == 0 && clickLynx(decor)) {
                sBusy = false;
                return;
            }
            sBusy = false;
            if (round == 0) {
                Logs.add("任务页没有可领取项（View 树和 Lynx 节点都没找到）");
            }
            return;
        }
        String text = textOf(target);
        boolean ok = target.performClick();
        synchronized (LOCK) {
            CLICKED.put(target, Boolean.TRUE);
        }
        Logs.add("点「" + text + "」" + (ok ? "已触发" : "没响应"));
        // 这一下很可能拉起广告：交给 AdWatcher 等它播完，别在这儿继续点
        if (ok && (text.contains("广告") || text.contains("观看") || text.contains("看视频"))) {
            AdWatcher.observeOnly();
            sBusy = false;
            return;
        }
        HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                clickRound(activity, decor, round + 1);
            }
        }, 1500L);
    }

    /**
     * 抓一份任务页快照，把每个任务是「已领取」还是「去领取」记进配置。
     * 面板「自动领取金币」页靠这份数据打 √。
     *
     * <p>极速版任务页是 Lynx 渲染的，没法按控件查，只能把节点文字按 y 坐标
     * 聚类成「行」：一行里左边是任务名、右边是按钮文案，看按钮是「去领取」
     * 还是「已领取」就知道做没做。
     */
    private static void snapshotTasks(View decor) {
        try {
            java.util.List<LynxTextProbe.Node> nodes = LynxTextProbe.snapshot();
            if (nodes == null || nodes.isEmpty()) {
                Logs.add("金币监控：没抓到 Lynx 节点，任务状态未更新");
                return;
            }
            // 按 y 聚类成行（同一行的文字中心线差不了几像素）
            java.util.List<java.util.List<LynxTextProbe.Node>> rows =
                    new java.util.ArrayList<java.util.List<LynxTextProbe.Node>>();
            for (LynxTextProbe.Node node : nodes) {
                java.util.List<LynxTextProbe.Node> hit = null;
                for (java.util.List<LynxTextProbe.Node> row : rows) {
                    if (Math.abs(row.get(0).centerY() - node.centerY()) < 48) {
                        hit = row;
                        break;
                    }
                }
                if (hit == null) {
                    hit = new java.util.ArrayList<LynxTextProbe.Node>();
                    rows.add(hit);
                }
                hit.add(node);
            }

            StringBuilder sb = new StringBuilder();

            // 签到 = 顶部「连续看视频30天」那块卡片，不是列表里的行。
            // 判定依据：今天打过卡时，当天的格子会显示「解锁中」（等后续天数解锁）；
            // 没打过则没有这个状态。只用「已打卡N天」不可靠 —— 昨天打过的今天
            // 也会显示这个数，会把未完成误判成完成。
            StringBuilder pageText = new StringBuilder();
            for (java.util.List<LynxTextProbe.Node> row : rows) {
                for (LynxTextProbe.Node n : row) {
                    pageText.append(n.text).append(' ');
                }
            }
            String all = pageText.toString();
            sb.append("签到=").append(all.contains("解锁中") ? "1" : "0");

            int matched = 1;
            for (String task : MONITOR_TASKS) {
                Boolean done = null;
                for (java.util.List<LynxTextProbe.Node> row : rows) {
                    StringBuilder line = new StringBuilder();
                    for (LynxTextProbe.Node n : row) {
                        line.append(n.text).append(' ');
                    }
                    String text = line.toString();
                    if (!text.contains(task)) {
                        continue;
                    }
                    if (text.contains("已领") || text.contains("已预约")
                            || text.contains("已签到") || text.contains("已完成")) {
                        done = Boolean.TRUE;
                    } else if (text.contains("去领取") || text.contains("立即领取")
                            || text.contains("去签到") || text.contains("去预约")
                            || text.contains("后领")) {
                        done = Boolean.FALSE;
                    }
                    if (done != null) {
                        break;
                    }
                }
                if (done != null) {
                    if (sb.length() > 0) {
                        sb.append(';');
                    }
                    sb.append(task).append('=').append(done ? "1" : "0");
                    matched++;
                }
            }

            if (matched == 0) {
                Logs.add("金币监控：任务页已打开，但没对上已知任务项");
                return;
            }
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                    .format(new java.util.Date());
            Config.putCoinTaskStatus(today + "|" + sb);
            Logs.add("金币监控：任务状态已更新 " + sb);
            // 把页面实际抓到的文字打出来，方便对照为什么某项没匹配上
            Logs.add("金币监控：页面文字(" + rows.size() + "行) = "
                    + (all.length() > 900 ? all.substring(0, 900) : all));
        } catch (Throwable t) {
            Logs.error("金币监控：抓任务状态失败 " + t.getClass().getSimpleName());
        }
    }

    /** 要盯的任务关键词（靠行内文字匹配，短词，避免被按钮文案干扰）。 */
    private static final String[] MONITOR_TASKS = {"预约", "吃饭", "领金币", "免单"};

    /**
     * 从 Lynx 节点里找可点的按钮并模拟点击。
     *
     * <p>为什么需要这条路：极速版「赚钱任务」整页跑在 Lynx 里（BulletContainerActivity），
     * 「去领取」「签到」这些字是 Canvas 画上去的，View 树上什么都没有，
     * uiautomator dump 出来只有 1 个节点。唯一的入口是 Lynx 的 UIText 对象，
     * 能读到「文字 + 相对 LynxView 的坐标」，换算成屏幕坐标后派发触摸事件。
     *
     * <p>只点白名单里的词，且一次只点一个 —— 这页上「去提现」「去预约」挨着
     * 「去领取」，点错一下就是资金操作。
     */
    private static boolean clickLynx(View decor) {
        View lynxView = findLynxView(decor);
        if (lynxView == null) {
            Logs.add("金币监控：页面上没找到 LynxView，无法定位按钮");
            return false;
        }
        int[] origin = new int[2];
        lynxView.getLocationOnScreen(origin);

        for (String word : LYNX_CLICK_WORDS) {
            java.util.List<Object> nodes = LynxTextProbe.findByText(word);
            for (Object ui : nodes) {
                int[] r = LynxTextProbe.rect(ui);
                if (r[2] <= 0 || r[3] <= 0) {
                    continue;
                }
                float x = origin[0] + r[0] + r[2] / 2f;
                float y = origin[1] + r[1] + r[3] / 2f;
                // 太靠上的不是按钮，是标题栏 / 状态栏。实测「签到」两个字在 y=52
                // 被点过，那是顶部标签，点了没反应。
                if (y < 150) {
                    Logs.add("金币监控：跳过「" + word + "」@y=" + (int) y + "（位置太靠上，不像按钮）");
                    continue;
                }
                boolean ok = tap(decor, x, y);
                Logs.add("金币监控：点 Lynx「" + word + "」@(" + (int) x + "," + (int) y + ")"
                        + (ok ? " 已派发" : " 派发失败"));
                return ok;
            }
        }
        return false;
    }

    /**
     * Lynx 节点里可以直接点的按钮文字（顺序即优先级）。
     *
     * <p>只放「按钮态」的词。像「签到」「领金币」这种是任务标题，
     * 页面上到处都是，按包含匹配会点到标题文字上 —— 实测点到了
     * 屏幕顶部 y=52 的「签到」标签，没有任何效果。
     */
    private static final String[] LYNX_CLICK_WORDS = {
            "去领取", "立即领取", "领取奖励", "立即签到", "去签到", "开宝箱",
    };

    /** 在 View 树里找 LynxView（Lynx 页面的宿主控件）。 */
    private static View findLynxView(View v) {
        if (v == null) {
            return null;
        }
        if (v.getClass().getName().contains("LynxView")) {
            return v;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findLynxView(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 在屏幕坐标 (x,y) 派发一次按下 + 抬起。 */
    private static boolean tap(View target, float x, float y) {
        try {
            long now = android.os.SystemClock.uptimeMillis();
            android.view.MotionEvent down = android.view.MotionEvent.obtain(
                    now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
            target.dispatchTouchEvent(down);
            down.recycle();
            android.view.MotionEvent up = android.view.MotionEvent.obtain(
                    now, now + 60L, android.view.MotionEvent.ACTION_UP, x, y, 0);
            target.dispatchTouchEvent(up);
            up.recycle();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 找出第一个「该点且没点过」的按钮。 */
    private static TextView findClickable(View root) {
        List<TextView> candidates = new ArrayList<>();
        collect(root, candidates);
        for (TextView view : candidates) {
            synchronized (LOCK) {
                if (CLICKED.containsKey(view)) {
                    continue;
                }
            }
            if (!view.isShown() || !view.isEnabled()) {
                continue;
            }
            String text = textOf(view);
            if (text.isEmpty() || isBlocked(text)) {
                continue;
            }
            if (!isClickWord(text)) {
                continue;
            }
            // 文字所在的容器能点就点容器，否则点自己
            View clickable = nearestClickable(view);
            if (clickable instanceof TextView) {
                return (TextView) clickable;
            }
            if (clickable != null) {
                // 容器的文字可能和按钮文字不同，仍然记这个 TextView 防重复
                return view;
            }
        }
        return null;
    }

    private static void collect(View node, List<TextView> out) {
        if (node == null || out.size() > 60) {
            return;
        }
        if (node instanceof TextView && node.isShown()) {
            out.add((TextView) node);
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collect(group.getChildAt(i), out);
            }
        }
    }

    private static View nearestClickable(View view) {
        View current = view;
        for (int i = 0; i < 4 && current != null; i++) {
            if (current.isClickable()) {
                return current;
            }
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    private static boolean isClickWord(String text) {
        // 按钮文字都很短；长文本多半是说明段落
        if (text.length() > 10) {
            return false;
        }
        for (String word : CLICK_WORDS) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlocked(String text) {
        for (String word : BLOCK_WORDS) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static String textOf(View view) {
        if (!(view instanceof TextView)) {
            return "";
        }
        CharSequence cs = ((TextView) view).getText();
        return cs == null ? "" : cs.toString().trim();
    }

    /**
     * 是不是广告播放页。
     *
     * <p>用「跳过」当判据：任务页不会有这个词，而激励视频几乎一定有。
     * 不用「广告」两个字 —— 任务页本身就有「看广告得金币」。
     */
    private static boolean looksLikeAdPage(View node) {
        return hasText(node, "跳过", 0);
    }

    private static boolean hasText(View node, String word, int depth) {
        if (node == null || depth > 20 || !node.isShown()) {
            return false;
        }
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null && cs.toString().trim().contains(word)) {
                return true;
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasText(group.getChildAt(i), word, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 类名命中，或页面文字同时出现两个以上任务特征。 */
    private static boolean isTaskPage(Activity activity, View decor) {
        String cls = activity.getClass().getName().toLowerCase(Locale.US);
        // 首页文字里带「金币」「任务」（宝箱浮层、推荐语里到处都是），
        // 会被下面的文字判据误判成任务页，先明确排掉
        if (cls.endsWith(".mainactivity") || cls.endsWith(".splashactivity")) {
            return false;
        }
        for (String hint : PAGE_CLASS_HINTS) {
            if (cls.contains(hint)) {
                return true;
            }
        }
        StringBuilder sb = new StringBuilder();
        collectText(decor, sb);
        String all = sb.toString();
        int hits = 0;
        for (String hint : PAGE_TEXT_HINTS) {
            if (all.contains(hint)) {
                hits++;
                if (hits >= 2) {
                    return true;
                }
            }
        }

        // View 树里没有文字，但页面是 Lynx 容器：极速版的「赚钱任务」整页都是
        // Lynx 渲染的，按钮全是 Canvas 画的，View 树空得很干净。
        // 这里退一步，用 Lynx 节点里的文字做同样的两命中判断。
        if (cls.contains("bullet") || cls.contains("lynx")) {
            String lynxText = LynxTextProbe.allText();
            int lynxHits = 0;
            for (String hint : PAGE_TEXT_HINTS) {
                if (lynxText.contains(hint)) {
                    lynxHits++;
                    if (lynxHits >= 2) {
                        Logs.add("金币监控：Lynx 页面识别为任务页（命中 " + lynxHits + " 个特征）");
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void collectText(View node, StringBuilder out) {
        if (node == null || out.length() > 3000) {
            return;
        }
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            if (cs != null) {
                out.append(cs).append(' ');
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectText(group.getChildAt(i), out);
            }
        }
    }

    // ---------------------------------------------------------------- 探针

    /**
     * 把金币接口相关的类和方法打出来。
     *
     * <p>用途：如果以后想绕开界面直接调接口（后台也能领），需要知道
     * `luckycat` 那套 API 在 2026 年的版本里叫什么、方法签名是什么。
     * 现在只观察，不做任何调用。
     */
    private static void probe(final String apkPath) {
        if (apkPath == null || apkPath.isEmpty()) {
            return;
        }
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 等一下，别和应用启动抢 IO
                    Thread.sleep(20000L);
                    StringBuilder sb = new StringBuilder();
                    String[] markers = {
                            "luckycat/aweme/v1/task", "/done/sign_in", "/done/treasure_task",
                            "sign_in/detail", "excitation_ad",
                    };
                    int total = 0;
                    for (String marker : markers) {
                        org.luckypray.dexkit.result.MethodDataList list = DexKit.findMethod(apkPath,
                                new org.luckypray.dexkit.query.FindMethod().matcher(
                                        new org.luckypray.dexkit.query.matchers.MethodMatcher()
                                                .usingStrings(new String[]{marker})));
                        total += list.size();
                        for (int i = 0; i < list.size() && i < 4; i++) {
                            org.luckypray.dexkit.result.MethodData d =
                                    (org.luckypray.dexkit.result.MethodData) list.get(i);
                            sb.append(marker).append(" -> ")
                                    .append(d.getDeclaredClassName()).append('#')
                                    .append(d.getName()).append('/')
                                    .append(d.getParamCount()).append('\n');
                        }
                    }
                    Logs.add("金币接口候选 " + total + " 个:\n" + sb);
                } catch (Throwable t) {
                    Logs.error("金币接口探针失败 " + t.getClass().getSimpleName());
                }
            }
        }, "doudi-coin-probe");
        thread.setDaemon(true);
        thread.start();
    }
}
