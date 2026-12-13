package com.doudi.module.hook;

import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

/**
 * 「当前这一屏是不是聊天会话页」的统一判据。
 *
 * <h3>为什么必须单独抽出来（2026-12-06 现场取证）</h3>
 * 之前的会话页判据是「页面里有 {@code android.widget.EditText}」。这条判据在抖音 41.x
 * 上<b>根本不成立</b>：真机 uiautomator dump 出来的群聊页里，EditText 数量是 <b>0</b>。
 * 语音模式下底部输入条是一个 TextView（{@code id/microphone_btn_new}，文案「按住 说话」），
 * 文字模式下才是输入框；抖音把输入条换成了自绘控件 + Flare 虚拟节点。
 *
 * <p>判据失效的后果不是「少一个功能」，而是<b>整条链路一起错</b>：
 * <ul>
 *   <li>{@link SessionPatrol} 认为「还停在消息页」，于是在会话页里继续按行坐标点击 ——
 *       点开别的会话、点进别人的主页，宿主的页面栈被一层层叠上去、又和界面不同步。
 *       表现就是：进会话后按返回没反应，<b>连左上角 &lt; 也点不动</b>（已实测）；
 *       日志里另一个旁证是「本会话=xxx」二十秒换一个 id。</li>
 *   <li>{@link VideoTweaks} 的「有输入框就绝不沉浸」这道生命线失效，会话页可能被判成视频页。</li>
 *   <li>{@link GroupAutoReply} 找不到输入框，自动回复直接停摆。</li>
 * </ul>
 *
 * <h3>判据</h3>
 * 只看<b>屏幕下半部</b>有没有「聊天输入条」，命中任意一条即可：
 * <ol>
 *   <li>文本含「按住」且含「说话」（语音模式的麦克风条，真机确认存在）；</li>
 *   <li>{@code contentDescription} 是「发送 / 语音输入 / 按住说话 / 表情」；</li>
 *   <li>可见的 {@link EditText}，且纵坐标在下半屏（消息页顶部的搜索框不算）；</li>
 *   <li>资源 id 名含 {@code microphone} / {@code chat_input} / {@code send_btn}。</li>
 * </ol>
 * 四条都只读宿主已有的 View 状态，不 addView、不改属性，天然无副作用。
 */
public final class ChatPage {

    /** 判定为「下半屏」的比例：输入条一定在底部，搜索框在顶部。 */
    private static final float BOTTOM_RATIO = 0.55f;

    /** 遍历深度上限。抖音的会话页层级很深（Flare/Lynx 套了七八层），给足余量。 */
    private static final int MAX_DEPTH = 80;

    /** 资源 id 名的进程内缓存：getResourceEntryName 走 Resources，反复调不便宜。 */
    private static final java.util.HashMap<Integer, String> ID_NAMES = new java.util.HashMap<>();

    private ChatPage() {
    }

    /**
     * 当前这一屏是不是聊天会话页。
     *
     * @param decor Activity 的 decorView（传整棵树的根，不要传子树）
     */
    public static boolean isChat(View decor) {
        if (decor == null || decor.getHeight() <= 0) {
            return false;
        }
        long now = android.os.SystemClock.uptimeMillis();
        int height = decor.getHeight();
        // 半秒内同一个 decorView 直接复用结论。
        //
        // 为什么可以缓存：这个判定被 VideoTweaks（1.2 秒一拍）、RecallBadge（1.5 秒一拍）、
        // SessionPatrol 分别调用，同一拍里会把整棵 View 树扫两三遍 —— 会话页的树很大，
        // 每遍几百个节点、每个带 id 的节点还要查一次资源名。页面不可能在 500ms 里
        // 从会话变成非会话，缓存不会改变任何行为。
        if (decor == sCachedDecor && height == sCachedHeight && now - sCachedAt < CACHE_MS) {
            return sCachedResult;
        }
        boolean result;
        try {
            result = scan(decor, 0, height);
        } catch (Throwable t) {
            return false;
        }
        sCachedDecor = decor;
        sCachedHeight = height;
        sCachedAt = now;
        sCachedResult = result;
        return result;
    }

    /**
     * 判定结果缓存窗口。
     *
     * <p>从 500ms 提到 1200ms：大肥鱼的 TICK 每 1.5~2 秒一拍，桌宠 3 秒一拍，
     * 原来每拍都要重扫一遍整棵树（会话页几百个节点）。缓存拉长后，同一拍里
     * 多个调用方共用一次结果，主线程压力直接降下来 —— 这是「返回键不灵」的
     * 一个次要来源（主因是大肥鱼 TICK 里的 findPagerFast）。
     * 页面不可能在 1.2 秒内从「会话页」变成别的还要求立刻识别，语义上没有损失。
     */
    private static final long CACHE_MS = 1200L;
    private static View sCachedDecor;
    private static int sCachedHeight;
    private static long sCachedAt;
    private static boolean sCachedResult;

    /**
     * 便利版：直接从 Activity 取 decorView。
     *
     * <h3>2026-12-06 15:00 追加的硬判据</h3>
     * ActivityManager 日志证明这个版本<b>有独立的会话页 Activity</b>：
     * {@code com.ss.android.ugc.aweme/.im.business.chat.root.ChatRoomActivity}
     * （{@code mActivityRecordSum = ChatRoomActivity(1) SplashActivity(1)}）。
     *
     * <p>这条比任何控件判据都硬 —— 类名对得上就一定是会话页，不用扫 View 树。
     * 但它<b>不能单独用</b>：同一条会话也可能被塞进 MainActivity 的 fragment 里打开
     * （从通知、外链、分享进入时就是那样，14:54 的现场日志就是 MainActivity 承载的会话页），
     * 所以这里先认类名，认不出再扫控件。
     */
    public static boolean isChat(android.app.Activity activity) {
        if (activity == null) {
            return false;
        }
        try {
            String cls = activity.getClass().getName();
            if (cls != null) {
                String lower = cls.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("chatroom") || lower.contains(".im.business.chat")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        if (activity.getWindow() == null) {
            return false;
        }
        return isChat(activity.getWindow().getDecorView());
    }

    private static boolean scan(View view, int depth, int pageHeight) {
        if (view == null || depth > MAX_DEPTH) {
            return false;
        }
        if (view.getVisibility() != View.VISIBLE) {
            return false;
        }
        if (view.isShown() && hit(view, pageHeight)) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                if (scan(group.getChildAt(i), depth + 1, pageHeight)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 单个节点是否构成「聊天输入条」的证据。 */
    private static boolean hit(View view, int pageHeight) {
        // ① 语音模式的麦克风条：真机上就是它，文案固定。
        if (view instanceof TextView && !(view instanceof EditText)) {
            CharSequence text = ((TextView) view).getText();
            if (text != null) {
                String s = text.toString();
                if (s.contains("按住") && s.contains("说话")) {
                    return true;
                }
            }
        }
        // ② 无障碍描述：抖音给底部按钮放的文案比 text 稳定。
        CharSequence desc = view.getContentDescription();
        if (desc != null) {
            String s = desc.toString();
            if (s.contains("按住说话") || s.contains("语音输入") || s.contains("发送")
                    || s.contains("发消息")) {
                return true;
            }
        }
        // ③ 文字模式的真实输入框 —— 必须在页面下半部。
        if (view instanceof EditText) {
            int[] loc = new int[2];
            view.getLocationOnScreen(loc);
            if (loc[1] > pageHeight * BOTTOM_RATIO) {
                return true;
            }
        }
        // ④ 资源 id 名（抖音聊天输入条的 id 在真机 dump 里是明文，没被混淆掉）。
        int id = view.getId();
        if (id != 0) {
            String name = idName(view, id);
            if (name != null) {
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("microphone") || lower.contains("chat_input")
                        || lower.contains("send_btn") || lower.contains("input_bar")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String idName(View view, int id) {
        synchronized (ID_NAMES) {
            String cached = ID_NAMES.get(id);
            if (cached != null) {
                return cached.isEmpty() ? null : cached;
            }
        }
        String name = null;
        try {
            name = view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
        }
        synchronized (ID_NAMES) {
            if (ID_NAMES.size() < 4096) {
                ID_NAMES.put(id, name == null ? "" : name);
            }
        }
        return name;
    }
}
