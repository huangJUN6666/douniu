package com.doudi.module.hook;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 转发目标选择器。
 *
 * 要说清楚为什么自己画界面，而不是用抖音的「分享面板」：
 * 抖音的转发选人页（ForwardSharePickerLaunch）要的是 SharePackage，
 * 那是给「分享视频链接」用的数据包，喂不进一条 IM 语音消息。
 * 而它内部的会话列表接口（IImConversationService）方法名全被混淆成
 * LIZ / LJIIZILJ 这种，签名不稳，硬调风险高。
 *
 * 所以这里用「反射尽量读、读不到就退」的策略：
 *   1. 先试从 IMClient / ConversationListModel 拿会话集合；
 *   2. 拿到就列出来，带搜索框；
 *   3. 拿不到就明确提示，并保留「进会话后点顶部条发送」的兜底路径。
 *
 * 这样即使抖音改版，功能会降级但不会崩，也不会假装能用。
 */
public final class ForwardPicker {

    private static final String TAG = "DouDi/Picker";

    private ForwardPicker() {
    }

    /** 一条候选会话。 */
    public static final class Conv {
        public final String id;
        public final String name;

        Conv(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    static void show(Activity activity, String voiceLabel) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        List<Conv> conversations = load(activity.getClassLoader());
        Logs.add("转发选择器：读到 " + conversations.size() + " 个会话");

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);
        int pad = dp(activity, 16);
        root.setPadding(pad, pad, pad, dp(activity, 8));

        TextView title = new TextView(activity);
        title.setText("转发语音到");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTextColor(0xFF111111);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(activity);
        sub.setText(conversations.isEmpty()
                ? "会话还没同步：先长按任意表情 → 点「转发」→ 关掉，再回来点语音转发即可"
                : voiceLabel);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setTextColor(0xFF8A8A8E);
        LinearLayout.LayoutParams subParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subParams.topMargin = dp(activity, 4);
        root.addView(sub, subParams);

        // 搜索框：会话多了靠翻很烦，直接过滤。
        EditText search = new EditText(activity);
        search.setHint("搜索会话");
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        search.setSingleLine(true);
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 44));
        searchParams.topMargin = dp(activity, 10);
        root.addView(search, searchParams);

        LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(listBox);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 320));
        scrollParams.topMargin = dp(activity, 6);
        root.addView(scroll, scrollParams);

        for (Conv conv : conversations) {
            listBox.addView(row(activity, conv, dialog));
        }

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                String key = s == null ? "" : s.toString().trim();
                listBox.removeAllViews();
                for (Conv conv : conversations) {
                    if (key.isEmpty() || conv.name.contains(key)) {
                        listBox.addView(row(activity, conv, dialog));
                    }
                }
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private static View row(Activity activity, Conv conv, Dialog dialog) {
        TextView view = new TextView(activity);
        view.setText(conv.name);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        view.setTextColor(0xFF111111);
        view.setPadding(dp(activity, 4), dp(activity, 13), dp(activity, 4), dp(activity, 13));
        GradientDrawable line = new GradientDrawable();
        line.setColor(Color.WHITE);
        view.setBackground(line);
        view.setOnClickListener(v -> {
            boolean ok = VoiceForwardHook.sendToConversation(activity, conv.id);
            if (ok) {
                dialog.dismiss();
            }
        });
        view.setOnLongClickListener(null);
        return view;
    }

    private static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    /**
     * 反射读取会话列表。
     *
     * 抖音把接口名混淆了，所以这里不写死某一个方法，而是按
     * 「类 → 实例 → 找返回集合的方法」的顺序逐个试，
     * 每次尝试都记日志，失败不抛异常，只是少几条数据。
     */
    static List<Conv> load(ClassLoader cl) {
        // 优先用界面扫描到的缓存：那是「消息」列表里真实显示的顺序
        // （最新的在最前），也就是用户说的"最近 6 个聊天"。
        List<Conv> cached = new ArrayList<>();
        // 全部列出：缓存顺序就是面板里的顺序（最近的在前）。
        for (int i = 0; i < VoiceForwardHook.convCache.size(); i++) {
            cached.add(VoiceForwardHook.convCache.get(i));
        }
        if (!cached.isEmpty()) {
            Logs.add("转发选择器：使用缓存的最近 " + cached.size() + " 个会话");
            return cached;
        }
        List<Conv> result = new ArrayList<>();
        // 方案二：从抖音的会话服务里取。
        // IImConversationService 的方法名被混淆（LIZ / LJIIZILJ），
        // 所以不写死方法名，而是遍历「无参 + 返回集合」的方法逐个试，
        // 每个都记日志，跑一次就知道该用哪个。
        if (tryConversationService(cl, result)) {
            Logs.add("转发选择器：会话服务返回 " + result.size() + " 个");
            if (!result.isEmpty()) {
                return result;
            }
        }
        Object client = null;
        try {
            Class<?> imClient = Class.forName("com.bytedance.im.core.client.IMClient", false, cl);
            dumpOnce(imClient);
            client = instanceOf(imClient);
        } catch (Throwable t) {
            Logs.add("转发选择器：找不到 IMClient " + t.getClass().getSimpleName());
            return result;
        }
        if (client == null) {
            Logs.add("转发选择器：IMClient 没有可用实例");
            return result;
        }
        // 在实例上找任何返回集合、且名字像会话的方法。
        for (Method m : client.getClass().getMethods()) {
            if (m.getParameterCount() != 0) {
                continue;
            }
            String name = m.getName().toLowerCase();
            if (!name.contains("conv")) {
                continue;
            }
            Class<?> ret = m.getReturnType();
            if (!Collection.class.isAssignableFrom(ret)) {
                continue;
            }
            try {
                m.setAccessible(true);
                Object value = m.invoke(client);
                if (value instanceof Collection) {
                    collect((Collection<?>) value, result);
                    Logs.add("转发选择器：用 " + m.getName() + " 读到 " + result.size());
                    if (!result.isEmpty()) {
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    /**
     * 直接从抖音的会话服务枚举所有会话（id + 名字），**不读界面、不读缓存**。
     *
     * <p>这是「按群开关」要的精准数据源：id 是宿主自己的 conversationId，
     * 一个会话一条，不存在 OCR 认错名字、两个群对到同一个 id 的问题。
     * 读不到就返回空，调用方退回界面扫描。
     */
    public static List<Conv> loadFromService(ClassLoader cl) {
        List<Conv> out = new ArrayList<>();
        if (cl == null) {
            return out;
        }
        try {
            tryConversationService(cl, out);
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 试从 IImConversationService 取会话。
     *
     * 只碰「无参 + 返回集合」的方法：这类方法通常是纯读取，
     * 调用它们不会触发副作用（发消息、改状态那种一般都有参数）。
     */
    private static boolean tryConversationService(ClassLoader cl, List<Conv> out) {
        try {
            Class<?> managerCls = Class.forName(
                    "com.ss.android.ugc.aweme.framework.services.ServiceManager", false, cl);
            Object manager = managerCls.getMethod("get").invoke(null);
            Class<?> serviceCls = Class.forName(
                    "com.ss.android.ugc.aweme.im.service.service.IImConversationService",
                    false, cl);
            Object service = manager.getClass()
                    .getMethod("getService", Class.class).invoke(manager, serviceCls);
            if (service == null) {
                Logs.add("转发选择器：会话服务为空");
                return false;
            }
            StringBuilder tried = new StringBuilder();
            for (Method m : service.getClass().getMethods()) {
                if (m.getParameterCount() != 0) {
                    continue;
                }
                if (!Collection.class.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    Object value = m.invoke(service);
                    int size = value instanceof Collection ? ((Collection<?>) value).size() : -1;
                    tried.append(m.getName()).append('=').append(size).append(' ');
                    if (value instanceof Collection && size > 0) {
                        collect((Collection<?>) value, out);
                        if (!out.isEmpty()) {
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            Logs.add("转发选择器：会话服务方法 = " + tried);
            return true;
        } catch (Throwable t) {
            Logs.add("转发选择器：会话服务不可用 " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static int dumped = 0;

    /** 把 IMClient 暴露的方法名打一次，方便下次直接写准。 */
    private static void dumpOnce(Class<?> cls) {
        if (dumped > 0) {
            return;
        }
        dumped++;
        StringBuilder sb = new StringBuilder();
        for (Method m : cls.getMethods()) {
            if (m.getDeclaringClass() == Object.class) {
                continue;
            }
            if (!Collection.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            sb.append(m.getName()).append(' ');
        }
        Logs.add("转发选择器：IMClient 返回集合的方法 = " + sb);
    }

    private static Object instanceOf(Class<?> cls) {
        for (Method m : cls.getMethods()) {
            if (m.getParameterCount() != 0 || !cls.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            try {
                m.setAccessible(true);
                Object v = m.invoke(null);
                if (v != null) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void collect(Collection<?> items, List<Conv> out) {
        for (Object item : items) {
            if (item == null) {
                continue;
            }
            String id = readString(item, "getConversationId");
            String name = readString(item, "getConversationName");
            if (name == null) {
                name = readString(item, "getName");
            }
            if (name == null) {
                name = readString(item, "getNickName");
            }
            if (id != null && !id.isEmpty()) {
                out.add(new Conv(id, name == null ? "" : name));
            }
        }
    }

    private static String readString(Object target, String method) {
        try {
            Method m = target.getClass().getMethod(method);
            m.setAccessible(true);
            Object v = m.invoke(target);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
