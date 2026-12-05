package com.doudi.module.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 会话页的大肥鱼桌宠。
 *
 * <p><b>关键改动</b>：不再把 View 塞进抖音的 decorView，改用 WindowManager
 * 单独开一个悬浮窗（TYPE_APPLICATION_OVERLAY）。
 *
 * <p>为什么必须这么改 —— 这就是之前「会话列表卡没」的根因：
 * 加进 decorView 等于往抖音的视图树里插一个子 View，每次 add/remove 都会让
 * 整个窗口重新 measure + layout；再加上待机动画每帧 invalidate，等于每帧让
 * 整个窗口重绘一次。消息列表是 RecyclerView，跟着被反复重排重绘，数据一多
 * 就完全刷不出来，看起来就是「会话没了」。
 *
 * <p>独立窗口不参与抖音的布局，也不和它的重绘绑定，从原理上就不可能拖累列表。
 * 代价是要给抖音开「显示在其他应用上层」权限；没权限时这里**什么都不做**，
 * 绝不会影响抖音本身。
 */
public final class FatFishFab {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 直径（dp），固定值。 */
    private static final int SIZE_DP = 62;

    private static final String KEY_X = "fatfish_fab_x";
    private static final String KEY_Y = "fatfish_fab_y";
    private static final String KEY_X_ALL = "fatfish_fab_x_all";
    private static final String KEY_Y_ALL = "fatfish_fab_y_all";
    private static final String KEY_SHOW = "fatfish_fab_show";

    private static WeakReference<Activity> hostRef = new WeakReference<>(null);
    private static WindowManager windowManager;
    private static View fab;
    private static View button;
    /** 当前按钮代表的是哪种页面：true=消息页「全部群」，false=聊天页「大肥鱼」。 */
    private static boolean buttonListPage;
    /** 上一次的页面判定，用来给日志去重。 */
    private static boolean lastChat;
    private static boolean lastList;
    private static WindowManager.LayoutParams params;
    private static boolean installed;

    private static float downRawX;
    private static float downRawY;
    private static int startX;
    private static int startY;
    private static boolean dragging;
    private static long downAt;

    private FatFishFab() {
    }

    public static void install(XposedModule module) {
        if (installed) {
            return;
        }
        installed = true;
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            onResume.setAccessible(true);
            module.hook(onResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof Activity) {
                        Activity activity = (Activity) self;
                        hostRef = new WeakReference<>(activity);
                        MAIN.post(() -> watch(activity));
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("大肥鱼桌宠：已挂 onResume（独立悬浮窗）");
        } catch (Throwable t) {
            Logs.error("大肥鱼桌宠：安装失败 " + t.getClass().getSimpleName());
        }
    }

    /*
     * 这里曾经有一个「3 秒扫一次整棵视图树」的探测，用来判断当前是不是聊天页。
     * 实测这是卡顿的主因：聊天页每条消息都是 TextView，一次扫描要读上千个
     * getText()/getHint() 并逐个 toString()，在主线程上制造大量临时字符串，
     * GC 一抖就是明显掉帧；3 秒一次等于持续抖。
     *
     * 现在改成「常驻 + 手动隐藏」：桌宠只创建一次，不判断页面、不扫描任何东西，
     * 后台开销为零。不想要了就在长按菜单里隐藏。
     */

    // ---------------- 会话内嵌 ----------------

    /** 已经挂过监听的 decorView，避免重复添加。 */
    private static final java.util.WeakHashMap<View, Boolean> WATCHED =
            new java.util.WeakHashMap<>();

    /** 给这个页面的 decorView 装一个「布局变化」监听：只在页面结构变化时判断一次。 */
    private static void watch(Activity activity) {
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor == null || WATCHED.containsKey(decor)) {
            return;
        }
        WATCHED.put(decor, Boolean.TRUE);
        // 先立刻判一次：页面可能是缓存好的，进来不会再触发布局变化，
        // 只靠 OnGlobalLayout 会一直等不到回调（消息列表页就是这么没出来的）。
        MAIN.postDelayed(() -> evaluate(activity, decor), 260L);
        try {
            decor.getViewTreeObserver().addOnGlobalLayoutListener(
                    () -> evaluate(activity, decor));
        } catch (Throwable ignored) {
        }
    }

    /** 判一次当前页面是不是聊天页 / 消息列表页，决定按钮挂不挂。 */
    private static void evaluate(Activity activity, View decor) {
        try {
            if (decor == null || !decor.isAttachedToWindow()) {
                return;
            }
            boolean chat = isChatPage(decor);
            if (chat) {
                // 先按 intent 把「当前页面」绑到真正的会话 id 上，再抓顶部标题记名字。
                // 顺序不能反：反了的话名字会记到上一个群头上。
                String pageId = GroupAutoReply.conversationIdFromActivity(activity);
                if (pageId == null) {
                    // 抖音的聊天页大多挂在 MainActivity 的 fragment 里，
                    // intent 上根本没有会话参数 —— 于是「当前是哪个群」永远是 null。
                    //
                    // 这里以前回落到 currentConversationId()，而它内部会退到
                    // 「上一个群」的缓存 id：进新群的那一刻，页面就被绑到了旧群上，
                    // 之后所有「是不是这个群」的判断全错（回复发错群 / 永远排队）。
                    // 现在改成按顶部标题反查 —— 标题就是群名，认不出来就宁可不绑。
                    pageId = GroupAutoReply.resolvePageConversation(
                            GroupAutoReply.titleFromUi(activity));
                }
                if (pageId != null) {
                    GroupAutoReply.bindPageConversation(pageId);
                } else {
                    // 认不出来就别留着上一个群的绑定：那是串群的直接原因
                    GroupAutoReply.markPageUnknown();
                    // 顺手探一次：这个页面的会话 id 到底藏在哪
                    GroupAutoReply.probeChatActivity(activity);
                }
                GroupAutoReply.rememberTitleFromView(decor);
                // 名字还没记过的群：挖一次业务对象，看看群名藏在哪（每个类只挖一次）
                if (pageId != null && !pageId.isEmpty()
                        && !Config.usableSessionName(Config.sessionNameOf(pageId))) {
                    GroupAutoReply.probeNames(activity);
                }
            }
            if (!chat) {
                // 不在聊天页了：清掉「当前会话」，让还在生成中的回复自动作废，
                // 不然它们会被发到下一个打开的群里。
                GroupAutoReply.clearPageConversation();
            }
            // 群资料页：顺手抓群号（「群号：710502591319」就写在这页上）
            if (!chat && titleAtTop(decor, "聊天信息")) {
                GroupAutoReply.captureGroupInfoPage(activity, decor);
            }
            boolean list = !chat && isMessageListPage(activity, decor);
            // 只在页面类型变化时记一条：以前每次布局变化都写，滑动一下能写几十行，
            // 日志线程一直在转，界面跟着一顿一顿的。
            if (chat != lastChat || list != lastList) {
                lastChat = chat;
                lastList = list;
                Logs.add("大肥鱼评估：页面=" + activity.getClass().getSimpleName()
                        + " chat=" + chat + " list=" + list
                        + " 总开关=" + Config.fatFishGroupReply()
                        + " 按钮=" + (button == null ? "无" : "有"));
            }
            if ((chat || list) && Config.fatFishGroupReply()) {
                show(activity, decor, list);
            } else {
                hide();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 消息列表页：页面顶部有「消息」大标题。
     *
     * <p>以前还要求 Activity 类名含 {@code MainActivity}，这条在抖音极速版上是硬伤 ——
     * 极速版主页的 Activity 叫别名字，判定永远为 false，悬浮窗于是被 hide()，
     * 表现就是「开关打开了但卡通不出来」。主页类名属于实现细节且两版不同，
     * 不该作为判据；「顶部正好有个『消息』大标题」才是这个页面的结构特征。
     *
     * <p>标题还要满足 y 坐标在前 320px、字号大于 15dp，能排掉正文里出现的「消息」二字。
     */
    private static boolean isMessageListPage(Activity activity, View decor) {
        return titleAtTop(decor, "消息");
    }

    private static boolean titleAtTop(View view, String title) {
        if (view == null) {
            return false;
        }
        int[] loc = new int[2];
        return scanTitle(view, title, loc, 0);
    }

    private static boolean scanTitle(View view, String title, int[] loc, int depth) {
        if (view == null || depth > 30) {
            return false;
        }
        if (view instanceof android.widget.TextView && view.isShown()) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null && text.toString().trim().equals(title)) {
                view.getLocationOnScreen(loc);
                if (loc[1] >= 0 && loc[1] < 320
                        && ((android.widget.TextView) view).getTextSize() > dp(view.getContext(), 15)) {
                    return true;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (scanTitle(group.getChildAt(i), title, loc, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean findText(View view, String key, int depth) {
        if (view == null || depth > 16) {
            return false;
        }
        if (view instanceof android.widget.TextView) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null && text.toString().contains(key)) {
                return true;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (findText(group.getChildAt(i), key, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 会话页特征：页面里有「发消息 / 按住说话」。 */
    /**
     * 是不是真的在聊天页。
     *
     * <p>判据只有一个：屏幕下半部分有一个能输入文字的行内输入框。
     * 消息列表页没有输入框，聊天页一定有 —— 这是两者最本质的差别。
     *
     * <p>以前靠「发消息/群聊AI/比心」这些文字判断，在消息页也会命中：
     * 抖音把聊天页和消息页放在同一个 ViewPager 里，聊天页的 View 一直挂在树上，
     * 只是不可见（isShown 有时也是 true）。于是消息页被判成聊天页，
     * 顶部标题抓到的是列表里的会话名，页面绑定的会话 id 跟着错，
     * 后面「该不该发、发到哪」全都错位 —— 这才是串群的源头。
     */
    private static boolean isChatPage(View root) {
        try {
            int height = root.getResources().getDisplayMetrics().heightPixels;
            // 光看「底部有输入框」不够：视频的评论面板、直播间的弹幕框
            // 也是底部一个输入框，会被判成聊天页。那样一来：
            // 页面被绑到一个根本不存在的会话、标题抓到「收藏」「13」这种界面词，
            // 群回复的「当前是不是这个群」全部失真 —— 回复要么发错群、要么永远排队。
            if (looksLikeNonChatPanel(root, 0)) {
                return false;
            }
            return findBottomInput(root, 0, height);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 这些是「也带底部输入框、但不是聊天页」的界面。
     *
     * <p>评论区有「N条评论」「善语结善缘」「大家都在搜」，
     * 直播间有「发弹幕」「在线观众」。命中任意一个就不当聊天页。
     */
    private static boolean looksLikeNonChatPanel(View view, int depth) {
        if (view == null || depth > 24) {
            return false;
        }
        CharSequence text = null;
        if (view instanceof android.widget.TextView) {
            text = ((android.widget.TextView) view).getText();
        }
        CharSequence desc = view.getContentDescription();
        for (int i = 0; i < NON_CHAT_MARKS.length; i++) {
            if ((text != null && text.toString().contains(NON_CHAT_MARKS[i]))
                    || (desc != null && desc.toString().contains(NON_CHAT_MARKS[i]))) {
                return true;
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (looksLikeNonChatPanel(group.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 这些字样只出现在「不是聊天页」的面板上，聊天正文里不会有人这么说。
     *
     * <p>刻意只收「界面专用词」：像「条评论」「在线观众」这种，
     * 群友聊天时完全可能打出来，拿来当判据会把真的聊天页判掉，
     * 结果就是「明明在群里，它却不回」。
     */
    private static final String[] NON_CHAT_MARKS = {
            "善语", "发弹幕", "全屏观看", "大家都在搜", "本场点赞",
    };

    private static boolean findBottomInput(View view, int depth, int screenHeight) {
        if (view == null || depth > 22) {
            return false;
        }
        int[] loc = new int[2];
        if (view instanceof android.widget.EditText && view.isShown()
                && view.getHeight() > 0 && view.getWidth() > 0) {
            view.getLocationOnScreen(loc);
            // 0.7 太严了：这个版本的聊天输入框有时被上方的表情/工具栏顶到 0.65 附近，
            // 判不出来就整页认成「不是聊天页」，宠物直接不出现。
            if (loc[1] > screenHeight * 0.55f) {
                return true;
            }
        }
        // 语音模式：点过麦克风之后输入框换成「按住 说话」，EditText 可能被移除，
        // 只按 EditText 判就会整页认成「不是聊天页」—— 宠物消失、群回复也停摆。
        // 底部这条「按住说话」本身就是聊天页的铁证（消息页没有它）。
        if (view instanceof android.widget.TextView && view.isShown()
                && view.getHeight() > 0) {
            CharSequence text = ((android.widget.TextView) view).getText();
            String value = text == null ? "" : text.toString().replace(" ", "");
            if (value.contains("按住说话") || value.contains("松手发送")) {
                view.getLocationOnScreen(loc);
                if (loc[1] > screenHeight * 0.55f) {
                    return true;
                }
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (findBottomInput(group.getChildAt(i), depth + 1, screenHeight)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean findMark(View view, int depth) {
        if (view == null || depth > 18) {
            return false;
        }
        // 必须真的在屏幕上。
        //
        // 抖音把消息页和聊天页放在同一个 ViewPager 里，两边的 View 都留在
        // decorView 树上 —— 在消息页时，那个「群聊AI/比心」工具栏其实还在，
        // 只是不可见。不加这道判断，消息页会被判成聊天页：
        // 顶部标题抓到的是列表里的会话名，页面和会话的绑定跟着全错，
        // 后面「这条回复该不该发」的判断也就跟着错，最后表现为串群/不回。
        if (!view.isShown() || view.getHeight() <= 0) {
            return false;
        }
        CharSequence text = null;
        CharSequence hint = null;
        if (view instanceof android.widget.TextView) {
            text = ((android.widget.TextView) view).getText();
            hint = ((android.widget.TextView) view).getHint();
        }
        CharSequence desc = view.getContentDescription();
        if (match(text) || match(hint) || match(desc)) {
            return true;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (findMark(group.getChildAt(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 不创建字符串：直接用 CharSequence 搜索，避免每条消息气泡都 toString。 */
    private static boolean match(CharSequence value) {
        if (value == null) {
            return false;
        }
        // 「发消息/按住说话」是空输入框的 hint，一旦有草稿就消失；
        // 底部工具栏的「打招呼/群聊AI/比心」一直都在，判断更稳。
        return android.text.TextUtils.indexOf(value, "发消息") >= 0
                || android.text.TextUtils.indexOf(value, "按住说话") >= 0
                || android.text.TextUtils.indexOf(value, "打招呼") >= 0
                || android.text.TextUtils.indexOf(value, "群聊AI") >= 0
                || android.text.TextUtils.indexOf(value, "比心") >= 0;
    }

    /**
     * 会话页右下角的桌宠按钮。
     *
     * <p>聊天页只显示形象本身（透明底，不带文字），消息页保留胶囊 + 「全部群」，
     * 用来区分「只管当前会话」和「批量管所有群」。一次性 addView，没有动画、
     * 没有任何轮询，挂上去之后就不动了（拖动时才 updateLayoutParams）。
     */
    private static void show(Activity activity, View decor, final boolean listPage) {
        if (!Config.bool(KEY_SHOW, true)) {
            return;
        }
        // 消息页的「全部群」气泡先关掉。
        // 它盖在会话列表右侧，正好压住未读数和「更多」按钮，点开关时经常误触；
        // 群相关的开关在面板（功能 → 大肥鱼 → 会话大肥鱼）里都有，不差这一个入口。
        // 聊天页的小形象保留 —— 那是目前唯一能随手开关当前群的地方。
        if (listPage) {
            hide();
            return;
        }
        // 按钮引用可能还留着（上一个页面的 decorView 已经销毁，parent 为 null），
        // 这时必须当它不存在，否则切到新页面永远加不上按钮。
        //
        // 还有一种更常见的情况：抖音的「消息」和「聊天」常常是同一个 Activity
        // 里换页，decorView 根本没变。以前这里只要发现按钮还挂在树上就直接
        // return —— 于是从消息页点进某个群之后，右下角仍然是「全部群」，
        // 点开也还是那个批量弹窗。页面类型变了就必须摘掉重建。
        if (button != null) {
            if (button.getParent() == decor && listPage == buttonListPage) {
                return;
            }
            hide();
        }
        // 这里原来有一条「会话大肥鱼关着就不显示形象」。
        // 实际用起来很别扭：那个开关是「要不要自动回话」，不是「要不要这只宠物」，
        // 关掉自动回复的人往往还想留着它。现在形象只跟页面有关，不看这个开关。
        // （消息页的胶囊在方法开头已经 return 掉了，这里只会走到聊天页。）
        if (!(decor instanceof android.view.ViewGroup)) {
            return;
        }
        android.view.ViewGroup root = (android.view.ViewGroup) decor;
        Context context = activity;

        // 聊天页：只放形象本身，不带底色也不带字；
        // 消息页：还是要留「全部群」三个字，否则两个入口分不清。
        android.graphics.drawable.Drawable pet = petDrawable(context);
        final View pill;
        if (listPage) {
            android.widget.LinearLayout row = new android.widget.LinearLayout(context);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{0xFF12B7A6, 0xFF2F9BFF});
            bg.setCornerRadius(dp(context, 24));
            row.setBackground(bg);
            row.setPadding(dp(context, 8), dp(context, 6), dp(context, 14), dp(context, 6));
            row.setElevation(dp(context, 4));

            android.widget.ImageView icon = new android.widget.ImageView(context);
            icon.setImageDrawable(pet);
            icon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            android.widget.LinearLayout.LayoutParams iconLp =
                    new android.widget.LinearLayout.LayoutParams(dp(context, 26), dp(context, 26));
            row.addView(icon, iconLp);

            android.widget.TextView label = new android.widget.TextView(context);
            label.setText("全部群");
            label.setTextColor(0xFFFFFFFF);
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
            label.setTypeface(label.getTypeface(), android.graphics.Typeface.BOLD);
            android.widget.LinearLayout.LayoutParams labelLp =
                    new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            labelLp.leftMargin = dp(context, 6);
            row.addView(label, labelLp);
            pill = row;
        } else {
            android.widget.ImageView petView = new android.widget.ImageView(context);
            petView.setImageDrawable(pet);
            petView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            // 形象贴边会显得闷，四周留一点透明边距
            petView.setPadding(dp(context, 2), dp(context, 2), dp(context, 2), dp(context, 2));
            pill = petView;
        }

        pill.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        final int pillW = listPage
                ? (pill.getMeasuredWidth() > 0 ? pill.getMeasuredWidth() : dp(context, 96))
                : dp(context, 68);
        final int pillH = listPage
                ? (pill.getMeasuredHeight() > 0 ? pill.getMeasuredHeight() : dp(context, 38))
                : dp(context, 68);

        final android.widget.FrameLayout.LayoutParams lp =
                new android.widget.FrameLayout.LayoutParams(pillW, pillH);
        lp.gravity = Gravity.TOP | Gravity.START;
        int screenW = context.getResources().getDisplayMetrics().widthPixels;
        int screenH = context.getResources().getDisplayMetrics().heightPixels;
        // 两个页面各存各的坐标：在群里把「大肥鱼」拖到顺手的位置，
        // 不该连带把消息页的「全部群」也一起拖走。
        final String posX = listPage ? KEY_X_ALL : KEY_X;
        final String posY = listPage ? KEY_Y_ALL : KEY_Y;
        int defX = screenW - pillW - dp(context, 14);
        int defY = screenH - pillH - dp(context, 250);
        lp.leftMargin = Math.max(0, Math.min(screenW - pillW, Config.integer(posX, defX)));
        lp.topMargin = Math.max(0, Math.min(screenH - pillH, Config.integer(posY, defY)));

        pill.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        startX = lp.leftMargin;
                        startY = lp.topMargin;
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (!dragging && (Math.abs(dx) > dp(v.getContext(), 6)
                                || Math.abs(dy) > dp(v.getContext(), 6))) {
                            dragging = true;
                        }
                        if (dragging) {
                            lp.leftMargin = startX + (int) dx;
                            lp.topMargin = startY + (int) dy;
                            v.setLayoutParams(lp);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (dragging) {
                            Config.putIntFor(posX, lp.leftMargin);
                            Config.putIntFor(posY, lp.topMargin);
                        } else {
                            // 不按建按钮时记住的类型走，而是现判一次当前页面：
                            // 万一换页的那一帧没来得及重建按钮，点开也不会弹错窗。
                            boolean nowChat = isChatPage(decor);
                            if (nowChat) {
                                com.doudi.module.ui.PanelBuilder
                                        .showSessionReplyDialog(v.getContext());
                            } else {
                                com.doudi.module.ui.PanelBuilder
                                        .showGlobalReplyDialog(v.getContext());
                            }
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        try {
            root.addView(pill, lp);
            button = pill;
            buttonListPage = listPage;
            Logs.add("大肥鱼按钮：已加到" + (listPage ? "消息页（全部群）" : "聊天页（本会话）"));
        } catch (Throwable t) {
            Logs.error("大肥鱼按钮：添加失败 " + t.getClass().getSimpleName());
        }
    }

    /** 找「打招呼 / 比心 / 群聊AI」那一排的父容器。 */
    private static View findToolbar(View view, int depth) {
        if (view == null || depth > 22) {
            return null;
        }
        if (view instanceof android.widget.TextView) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null) {
                String s = text.toString();
                if ("打招呼".equals(s) || "群聊AI".equals(s) || "比心".equals(s)) {
                    android.view.ViewParent parent = view.getParent();
                    if (parent instanceof android.view.ViewGroup) {
                        return (View) parent;
                    }
                }
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findToolbar(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void hide() {
        View view = button;
        button = null;
        if (view != null) {
            try {
                android.view.ViewGroup parent = (android.view.ViewGroup) view.getParent();
                if (parent != null) {
                    parent.removeView(view);
                }
            } catch (Throwable ignored) {
            }
        }
        // 兼容旧字段
        fab = null;
    }

    /**
     * 形象图必须从模块自己的包上下文里取。
     * 直接用宿主的 context 解析 R.drawable 会拿到宿主的资源表，结果就是空白。
     */
    private static android.graphics.drawable.Drawable petDrawable(Context context) {
        // 免 root 版取不到模块包里的形象图，ModuleArt 会给一个「鱼」字块顶上，
        // 至少悬浮球不会变成一个白圆。
        return com.doudi.module.ui.ModuleArt.get(context, "fatfish_pet");
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
