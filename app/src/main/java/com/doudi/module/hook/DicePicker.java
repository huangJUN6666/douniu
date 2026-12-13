package com.doudi.module.hook;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 长按「摇骰子」表情 → 弹 1-6 选择器 → 选中后直接发出指定点数。
 *
 * 实现思路刻意做得很轻：
 * 1. 抖音表情面板里的骰子是一个普通 View（contentDescription 里带「摇骰子」），
 *    布局出来后给它换掉 OnLongClickListener，长按时弹自己的选择器；
 * 2. 选中点数后把点数记在 PENDING 里，再 performClick() 触发抖音自己的发送流程；
 * 3. 发送步骤的 hook（ChatTweaks#rewriteDice）优先消费 PENDING，把 content 改成目标点数。
 *
 * 这样不用关心抖音怎么构造消息，也不依赖面板里的固定点数配置。
 *
 * <p><b>实现备注（2026-11 重构遗留）</b>：第 3 步现在不碰 content 了。真正的做法是
 * 在发送前 hook 掉宿主自己的随机源（{@code java.util.Random#nextInt}），把那一拍的
 * 返回值钉成目标点数——判定用 ThreadLocal 标记，只有当前会话里这一次点击会命中。
 * {@code ChatTweaks#rewriteDice} 这个名字是历史遗留，方法体里只是转发，别被名字带跑。
 */
public final class DicePicker {

    private static final String TAG = "DouDi/Dice";
    private static final String DICE_MARK = "摇骰子";

    /** 长按选中的下一颗骰子点数；0 表示没有。 */
    private static final AtomicInteger PENDING = new AtomicInteger(0);

    /** 记录选中时刻，配合窗口判断。 */
    private static volatile long PENDING_AT;

    /**
     * 选中点数的有效期。
     *
     * <p>为什么要窗口而不是「读一次就清」：极速版没有「发送步骤」那条链，改写只能
     * 挂在 {@code Message#getContent()} 上，而 getContent 会被调用很多次 ——
     * 刚点完，消息先被插进列表渲染一次（第一次读走点数，显示成目标点数），
     * 等真正上行时再读一次，此时点数已经被读空，于是回落到面板固定值，
     * 表现就是「选 1 发出去永远是 6」。
     *
     * <p>改成窗口内可重复读取：渲染和发送各读一次都拿到同一个点数。
     * 4 秒后自动失效，不会在很久以后误改其他骰子。
     */
    private static final long PENDING_WINDOW_MS = 3000L;

    /** 最近一个恢复的 Activity：扫描完成后要回它的视图树里找骰子。 */
    private static volatile java.lang.ref.WeakReference<Activity> LAST_ACTIVITY;

    /** 已经处理过的聊天 Activity，避免重复挂布局监听。 */
    private static final java.util.WeakHashMap<View, Boolean> WATCHING = new java.util.WeakHashMap<>();

    /** 已经换过长按监听的骰子 View。 */
    private static final java.util.WeakHashMap<View, Boolean> HOOKED = new java.util.WeakHashMap<>();


    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private DicePicker() {
    }

    /**
     * 发送步骤 / 内容兜底调用：取当前选中的点数。
     *
     * <p>名字保留 take，但语义已经改成「读」而不是「取走」—— 一次发送过程中
     * 会有多处调用（列表渲染一次、真正上行一次），取走会让第二处拿不到值。
     */
    public static int takePending() {
        return peekPending();
    }

    /** 窗口内的选中点数；过期或没选时返回 0。 */
    public static int peekPending() {
        int point = PENDING.get();
        if (point < 1) {
            return 0;
        }
        if (System.currentTimeMillis() - PENDING_AT > PENDING_WINDOW_MS) {
            PENDING.set(0);
            return 0;
        }
        return point;
    }

    /** 主动清掉选中点数（面板复位、开关关闭时用）。 */
    public static void clearPending() {
        PENDING.set(0);
        PENDING_AT = 0L;
    }

    /**
     * 改写链成功消费过一次点数（由 ChatTweaks 改写成功后回调）。
     *
     * <p>用来判断「点一下到底发出去没有」：极速版里对骰子 View 调
     * {@code performClick()} 不一定会触发发送（骰子的点击不是普通 OnClickListener），
     * 若没触发就补一次真实触摸。只有改写真的发生过，才认为这次点击有效。
     */
    private static volatile long CONSUMED_AT;

    public static void markConsumed() {
        CONSUMED_AT = System.currentTimeMillis();
    }

    public static void install(XposedModule module, XposedModuleInterface.PackageReadyParam param) {
        try {
            Method callOnResume = android.app.Instrumentation.class
                    .getDeclaredMethod("callActivityOnResume", Activity.class);
            module.hook(callOnResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object arg = chain.getArg(0);
                if (arg instanceof Activity) {
                    // 这是全进程每个 Activity 恢复的必经之路，里面一旦抛异常，
                    // 会把宿主 Activity 的生命周期回调整个打断 —— 直接闪退。
                    // 挂监听失败最多是这个功能不生效，不能影响页面本身。
                    try {
                        watch((Activity) arg);
                    } catch (Throwable ignored) {
                    }
                }
                return result;
            });
            Logs.add("骰子选择器：长按监听已安装");
        } catch (Throwable t) {
            Logs.error("骰子选择器安装失败 " + t.getClass().getSimpleName());
        }
    }

    /** 给 Activity 的根布局挂一个布局监听，表情面板一铺开就能扫到骰子。 */
    private static void watch(Activity activity) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor == null) {
            return;
        }
        LAST_ACTIVITY = new java.lang.ref.WeakReference<>(activity);
        // 聊天页本身就是插件里的 Activity（com.ss.android.ugc.aweme.im.sdk...），
        // 它的 classLoader 正是 DyMiraClassLoader —— 这是最稳的获取途径。
        // 视图树里的 child 大多是系统 View（TextView 之类），classLoader 是
        // BootClassLoader，拿不到插件 loader，所以之前缓存一直是 null。
        try {
            ChatTweaks.noteLoader(activity.getClassLoader());
        } catch (Throwable ignored) {
        }
        synchronized (WATCHING) {
            if (WATCHING.containsKey(decor)) {
                return;
            }
            WATCHING.put(decor, Boolean.TRUE);
        }
        decor.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    private long lastScan;

                    @Override
                    public void onGlobalLayout() {
                        long now = System.currentTimeMillis();
                        if (now - lastScan < 250) {
                            return;
                        }
                        lastScan = now;
                        try {
                            scan(decor, activity);
                        } catch (Throwable t) {
                            Log.w(TAG, "扫描骰子 View 失败 " + t);
                        }
                    }
                });
    }

    private static void scan(View root, Activity activity) {
        scan(root, activity, 0);
    }

    /**
     * 递归找骰子 View。
     *
     * 必须设深度上限：这是从 onGlobalLayout 进来的，聊天页每次布局都会跑一遍，
     * 深层嵌套布局（表情面板、礼物面板）足够把主线程栈撑爆成 StackOverflowError。
     */
    private static void scan(View root, Activity activity, int depth) {
        if (depth > 24 || !(root instanceof ViewGroup)) {
            return;
        }
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            // 顺手记下插件 ClassLoader：聊天页的 View 都来自 IM 插件，
            // 它们的 classLoader 就是 DyMiraClassLoader。
            // 插件 apk 扫描要十几秒，扫描完必须有 loader 才能补挂 ——
            // 只靠「用户点骰子」拿不到，因为那一刻通常不在表情面板里。
            try {
                ChatTweaks.noteLoader(child.getClass().getClassLoader());
            } catch (Throwable ignored) {
            }
            if (child instanceof ViewGroup && !isDice(child)) {
                scan(child, activity, depth + 1);
                continue;
            }
            if (isDice(child)) {
                bindLongPress(child, activity);
            }
        }
    }

    private static boolean isDice(View view) {
        CharSequence desc = view.getContentDescription();
        if (desc != null && desc.toString().contains(DICE_MARK)) {
            return true;
        }
        CharSequence tag = view.getTag() instanceof CharSequence ? (CharSequence) view.getTag() : null;
        return tag != null && tag.toString().contains(DICE_MARK);
    }

    /** 最近一次绑定的骰子 View：DexKit 扫完插件后要回头用它拿插件 ClassLoader。 */
    private static volatile View LAST_ANCHOR;

    /**
     * 扫描完成后由 ChatTweaks 回调：用最近那个骰子 View 的 ClassLoader 再试一次。
     *
     * <p>必须补这一次：DexKit 扫插件 apk 要几十秒，用户第一次点骰子时往往还没扫完，
     * 那时候候选表是空的，直接返回了；不补就永远挂不上。
     *
     * <p>这里用强引用不是偷懒：WeakReference 在表情面板切换后会被回收，
     * 实测 7 秒后就取到 null，补挂直接失效。用完清空，不会长期持有。
     */
    public static void retryInstall() {
        // 视图树只能在主线程碰。
        MAIN.post(DicePicker::retryInstallOnMain);
    }

    private static void retryInstallOnMain() {
        View anchor = LAST_ANCHOR;
        if (anchor == null) {
            // 没点过骰子也别放弃：直接从聊天页的视图树里捞一个出来。
            // （DexKit 扫插件要几十秒，用户很可能一次都还没点。）
            Activity activity = LAST_ACTIVITY == null ? null : LAST_ACTIVITY.get();
            if (activity != null && activity.getWindow() != null) {
                anchor = findDice(activity.getWindow().getDecorView(), 0);
            }
        }
        Logs.add("骰子诊断：retryInstall anchor=" + (anchor != null));
        if (anchor == null) {
            return;
        }
        try {
            ChatTweaks.tryInstallFor(anchor.getClass().getClassLoader());
            if (anchor.getContext() != null) {
                ChatTweaks.tryInstallFor(anchor.getContext().getClassLoader());
            }
        } catch (Throwable ignored) {
        }
    }

    /** 在视图树里找第一个骰子（带深度上限，防止深层布局爆栈）。 */
    private static View findDice(View root, int depth) {
        if (root == null || depth > 24 || !(root instanceof ViewGroup)) {
            return null;
        }
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            CharSequence desc = child.getContentDescription();
            if (desc != null && desc.toString().contains(DICE_MARK)) {
                return child;
            }
            View found = findDice(child, depth + 1);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static void bindLongPress(View view, Activity activity) {
        LAST_ANCHOR = view;
        // 这里拿到的 View 常常来自 IM 插件（聊天界面就是插件的），它的 classLoader
        // 就是插件 loader —— 极速版的发送步骤只有在这个 loader 里才挂得上。
        try {
            if (view.getClass().getClassLoader() != null) {
                ChatTweaks.tryInstallFor(view.getClass().getClassLoader());
            }
            if (view.getContext() != null
                    && view.getContext().getClassLoader() != null) {
                ChatTweaks.tryInstallFor(view.getContext().getClassLoader());
            }
        } catch (Throwable ignored) {
        }
        synchronized (HOOKED) {
            if (HOOKED.containsKey(view)) {
                // 抖音可能在复用 item 时把 listener 换回去，这里补一次（幂等）。
                bindListeners(view, activity);
                return;
            }
            HOOKED.put(view, Boolean.TRUE);
        }
        bindListeners(view, activity);
        Logs.add("骰子点击已接管 desc=" + view.getContentDescription());
    }

    /**
     * 绑点击（主）和长按（备）。
     *
     * <p>为什么不以长按为主：抖音把表情的「长按」当作查看大图，松手就发送 ——
     * 我们的长按监听拦不住它内部 onTouchEvent 的那套，结果就是每次操作都先
     * 冒出一个表情（用户看到的是「自动发表情包」）。点击是干净的：
     * 我们消费掉这次点击，弹自己的选择器，发不发由选点决定。
     */
    private static void bindListeners(View view, Activity activity) {
        // 不改 onClick：点击必须保持抖音原生，改了就发不出去。

        // 长按 = 弹选择器（和正式版一致）
        view.setOnLongClickListener(v -> {
            showPicker(v, activity);
            return true;
        });

        // 关键：长按弹窗之后，手指抬起的那一下必须被吞掉。
        // 抖音的表情是「长按预览 → 松手发送」，发送动作在 ACTION_UP 上；
        // 我们把 UP 消费掉，抖音就收不到，也就不会自己冒出那颗骰子。
        // ACTION_DOWN 返回 false，保证列表滚动、点击都还是原生行为。
        view.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_UP
                    || action == android.view.MotionEvent.ACTION_CANCEL) {
                // 只吞「刚弹窗那一下的抬手」。
                // 以前判断的是 PICKER_OPEN，只要对话框开着就吞 ——
                // 结果选完点数、对话框还没关时再点骰子，抬手被吃掉，
                // 表现就是「点了没反应、发不出去」。
                long age = System.currentTimeMillis() - PICKER_OPEN_AT;
                if (PICKER_OPEN && age < UP_SWALLOW_MS) {
                    Logs.add("骰子：已吞掉松手事件（" + age + "ms，阻止抖音自动发送）");
                    return true;
                }
            }
            return false;
        });
    }

    /** 选择器是否正在显示：一次长按可能同时命中「图标 View」和它的容器，防重复弹窗。 */
    private static volatile boolean PICKER_OPEN;
    /** 选择器打开时刻：Activity 被销毁时 dismiss 回调不一定来，靠它做超时兜底。 */
    private static volatile long PICKER_OPEN_AT;

    /**
     * 选择器刚弹出来时的「防误触」保护期。
     *
     * <p>长按是「按下—保持—抬起」，弹窗在按住期间就出来了，
     * 手指抬起那一下的 UP 事件会落在刚弹出来的对话框上 ——
     * 正好压在某个数字按钮上，就直接选中并发出去了。
     * 用户看到的就是「我还没选，它自己发了个骰子 / 冒了个表情」。
     *
     * <p>保护期内一律忽略点击，抬手动作被彻底吃掉。
     */
    private static final long TAP_GUARD_MS = 450L;

    /** 只在这个时间窗内吞掉抬手：长按弹窗后手指抬起通常就在 1.2 秒内。 */
    private static final long UP_SWALLOW_MS = 1200L;

    private static void showPicker(View anchor, Activity activity) {
        // 同一个骰子可能有多个层级的 View 都带「摇骰子」描述，
        // 长按会挨个回调一次。没有这道闸，就会连弹几个选择器、
        // 每次选完都发一条 —— 表现是「自己冒出好几个表情」。
        // 先试挂插件钩子 —— 必须放在 PICKER_OPEN 闸门之前：
        // 闸门是为了防止重复弹窗，但点击常常发生在对话框还没关的时候，
        // 一旦先 return，补挂就永远轮不到。
        try {
            if (anchor.getClass().getClassLoader() != null) {
                ChatTweaks.tryInstallFor(anchor.getClass().getClassLoader());
            }
            if (anchor.getContext() != null
                    && anchor.getContext().getClassLoader() != null) {
                ChatTweaks.tryInstallFor(anchor.getContext().getClassLoader());
            }
        } catch (Throwable ignored) {
        }
        // 超时兜底：对话框弹出来时如果 Activity 正好被销毁，dismiss 回调不会来，
        // 这个标志会永远为 true —— 之后每次长按都在这里静默返回，
        // 用户看到的就是「点了骰子没反应」。超过 15 秒一律认为它已经没了。
        if (PICKER_OPEN && System.currentTimeMillis() - PICKER_OPEN_AT > 15000L) {
            PICKER_OPEN = false;
        }
        if (PICKER_OPEN) {
            return;
        }
        Activity host = activity != null ? activity : findActivity(anchor.getContext());
        if (host == null || host.isFinishing()) {
            Logs.add("弹选择器失败：找不到可用的 Activity");
            return;
        }
        PICKER_OPEN = true;
        PICKER_OPEN_AT = System.currentTimeMillis();
        try {
            LinearLayout content = new LinearLayout(host);
            content.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(host, 16);
            content.setPadding(pad, pad, pad, dp(host, 4));

            TextView tip = new TextView(host);
            tip.setText("选一个点数，选完直接发送");
            tip.setTextSize(13);
            tip.setTextColor(Color.parseColor("#8A8A8E"));
            tip.setPadding(0, 0, 0, dp(host, 10));
            content.addView(tip);

            AlertDialog dialog = new AlertDialog.Builder(
                    host, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("自定义骰子")
                    .setView(content)
                    .setNegativeButton("取消", null)
                    .create();

            for (int rowIndex = 0; rowIndex < 2; rowIndex++) {
                LinearLayout row = new LinearLayout(host);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int col = 0; col < 3; col++) {
                    final int point = rowIndex * 3 + col + 1;
                    TextView button = new TextView(host);
                    button.setText(String.valueOf(point));
                    button.setTextSize(20);
                    button.setTextColor(Color.parseColor("#1A1A1A"));
                    button.setGravity(android.view.Gravity.CENTER);
                    button.setBackgroundColor(Color.parseColor("#F2F2F7"));
                    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                            0, dp(host, 56), 1f);
                    params.setMargins(dp(host, 4), dp(host, 4), dp(host, 4), dp(host, 4));
                    button.setLayoutParams(params);
                    button.setOnClickListener(v -> {
                        long age = System.currentTimeMillis() - PICKER_OPEN_AT;
                        if (age < TAP_GUARD_MS) {
                            // 抬手误触：不是用户真的想选，直接丢弃。
                            Logs.add("骰子：过滤掉抬手误触（" + age + "ms）");
                            return;
                        }
                        dialog.dismiss();
                        // 等对话框真正关掉再发：焦点还在对话框上时点击会被吞。
                        MAIN.postDelayed(() -> send(anchor, point), 150L);
                    });
                    row.addView(button);
                }
                content.addView(row);
            }

            dialog.setOnDismissListener(d -> {
                PICKER_OPEN = false;
                PICKER_OPEN_AT = 0L;
            });
            dialog.show();
            Logs.add("长按骰子，已弹出点数选择器");
        } catch (Throwable t) {
            // 必须复位：原来这里没复位，一次 BadTokenException 就永久封死弹窗。
            PICKER_OPEN = false;
            Log.e(TAG, "弹选择器失败", t);
            Logs.error("弹选择器失败 " + t.getClass().getSimpleName()
                    + " " + t.getMessage());
        }
    }

    /**
     * 记下点数，**不替用户点发送**。
     *
     * <p>为什么彻底去掉自动发送：极速版表情面板里同一个 contentDescription
     * （「摇骰子」）可能同时挂在外层容器和图标上，performClick 落到容器上时
     * 触发的是**那个位置的表情**，不是骰子 —— 用户看到的就是「自己冒表情包」。
     * 宁可少一步，也不能乱发。
     *
     * <p>现在流程：长按选点 → 提示 → 用户自己点一下骰子 → 发送时按选中点数改写。
     */
    private static void send(View anchor, int point) {
        PENDING.set(point);
        PENDING_AT = System.currentTimeMillis();
        // 窗口要够长：极速版从点击到真正上行中间隔了好几个异步步骤，
        // 窗口太短会在上行那一刻读到 0（就是「选 1 发 6」）。
        MAIN.postDelayed(DicePicker::clearPending, PENDING_WINDOW_MS + 300L);

        // 选完直接发 —— 这才是用户期待的「选完就好」。
        // performClick() 现在调的是抖音**原生**的 onClick（我们没有替换它），
        // 所以这里会真正走抖音的发送流程，点数由 getContent 那一步改写。
        // 之前发不出去，是因为当时把 onClick 换成了自己的，performClick 变成自己调自己。
        try {
            boolean ok = anchor.performClick();
            Logs.add("已选 " + point + " 点，已触发发送 ok=" + ok);
        } catch (Throwable t) {
            Log.w(TAG, "触发发送失败 " + t);
            Logs.add("已选 " + point + " 点，触发发送异常 " + t.getClass().getSimpleName());
        }
    }

    private static Activity findActivity(Context context) {
        Context current = context;
        // 加层数上限：个别 ROM 的 ContextWrapper 会让 getBaseContext() 返回自身，
        // 没有上限就是一个主线程死循环，直接 ANR。
        for (int i = 0; i < 16 && current instanceof ContextWrapper; i++) {
            if (current instanceof Activity) {
                return (Activity) current;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return current instanceof Activity ? (Activity) current : null;
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
