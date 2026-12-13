package com.doudi.module.hook;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.doudi.module.util.Logs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 语音转发。
 *
 * 背景（真机实测 + APK 反编译得出的结论）：
 *   抖音 IM 本身**没有消息转发功能** —— 长按语音的菜单只有
 *   回复/转文字/盖楼/多选/撤回/删除/举报/装扮商城，没有「转发」。
 *   所以这不是「把被禁用的菜单项放开」，而是要自己补一条链路。
 *
 * 链路拆成三步，每一步都独立可验证：
 *   1. 捕获：长按语音时认出这是语音消息，并取到 Message 对象；
 *   2. 入口：往抖音自己的长按菜单里插一项「转发」，位置和样式跟原生项一致；
 *   3. 发送：把这条语音的 content 复用，发到目标会话。
 *
 * 捕获为什么挂 PopupWindow 而不是 View#performLongClick：
 *   实测 performLongClick 挂了但一次都不触发 —— 抖音是在自己的触摸处理里
 *   判断长按后直接弹 PopupWindow。所以只能从「菜单弹出来了」反向确认。
 *   选 PopupWindow 是因为它是系统类，名字不随抖音版本变；抖音内部那个
 *   xxxLongClickWindowManager 是混淆类，每版都可能改名。
 *
 * 反查 Message 为什么用 showAtLocation 的 arg0：
 *   实测 PopupWindow.mAnchor 是空的（抖音用的是 token 版重载），
 *   但 showAtLocation(View parent,...) 的 parent 正是消息气泡
 *   （com.ss.android.ugc.aweme.im.business.chat.msgcell.ref.FixWidthFrameLayout）。
 *   从气泡往上找到 RecyclerView，再用 getChildViewHolder 拿 ViewHolder，
 *   最后按**字段类型**扫出 Message —— 字段名是混淆的 a/b/c，只能按类型找。
 */
public final class VoiceForwardHook {

    private static final String TAG = "DouDi/Voice";

    private static final String CLS_MESSAGE = "com.bytedance.im.core.model.Message";
    private static final String CLS_MESSAGE_SERVICE =
            "com.ss.android.ugc.aweme.im.service.service.IImMessageService";
    private static final String CLS_SERVICE_MANAGER =
            "com.ss.android.ugc.aweme.framework.services.ServiceManager";

    /** 当前待转发的语音（content JSON）与其消息类型。 */
    private static volatile String pendingContent;
    private static volatile int pendingType = -1;

    /** 待转发的原始消息对象（用于克隆，保证字段完整）。 */
    private static volatile Object pendingMessage;

    /** 原语音所在的会话 id（当页面拿不到会话 id 时用它兜底）。 */
    private static volatile String pendingConv;

    /** 覆盖在原生菜单上的「转发」按钮所在窗口。 */
    private static volatile android.widget.PopupWindow overlayRef;

    /** 悬浮发送条。 */
    private static volatile TextView chip;

    private static int probeCount = 0;

    private VoiceForwardHook() {
    }

    public static void install(XposedModule module, ClassLoader classLoader) {
        // 发送探针：把「用户自己发一条消息」时的真实调用录下来，
        // 后面要用这套参数做后台发送（QQ 机器人那种，不进会话页也能发）。
        try {
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(() -> hookSendProbe(module, classLoader), 12000L);
        } catch (Throwable ignored) {
        }
        int hooked = 0;
        for (Method m : android.widget.PopupWindow.class.getDeclaredMethods()) {
            String name = m.getName();
            if (!name.equals("showAtLocation") && !name.equals("showAsDropDown")) {
                continue;
            }
            // showAtLocation(View,int,int,int) 由 hookCommentSheet 专门负责（评论面板注入）。
            // 这里再挂一次就是同一个 Method 注册两个拦截器：轻则每次弹窗跑两遍全树遍历，
            // 重则框架抛异常被吞掉、两个功能一起静默失效。
            if (name.equals("showAtLocation")) {
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 4 && params[0] == View.class) {
                    continue;
                }
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof android.widget.PopupWindow) {
                            onPopup((android.widget.PopupWindow) self, chain);
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                hooked++;
            } catch (Throwable ignored) {
            }
        }
        // 只保留菜单注入这一件事。
        //
        // 功能从「转发到会话」改成「保存到本地」之后，下面这些都不再需要：
        //   hookResume        —— 每进一个页面挂发送条（现在没有发送条）
        //   hookRecyclerLayout—— 每次列表滚动/布局都全树扫描找会话（很费）
        //   hookDialogShow    —— 每个弹窗都扫一遍会话
        //   loadConvCache     —— 会话缓存只在转发时用
        //   hookUploadProbe   —— 上传探针，且这个接口是代理，挂不上必抛异常
        //   dumpServiceMethods—— 启动打印一整张方法表，纯调试用
        // 全部下线：少一层拦截、少一次全树遍历，菜单弹出更跟手。
        // 评论区扫描已停止：Cachalot 的数据结构挖不到，播放器也 hook 不到，
        // 而它每次列表布局都要做一次全树遍历，留着只会拖慢宿主。
        hookResume(module);
        hookLongPress(module);
        hookMediaPlayer(module, classLoader);
        hookTtEngine(module, classLoader);
        hookCommentAudio(module, classLoader);
        hookCommentSheet(module);
        hookAudioStruct(module, classLoader);
        hookOkhttp(module, classLoader);
        Logs.add("语音保存：已挂接 " + hooked + " 个菜单入口");
        // 自检要等配置初始化完（宿主 Context 是异步拿到的），
        // 立刻跑会拿到 ctx=null，等于没检。
        new Thread(() -> {
            try {
                Thread.sleep(2500);
            } catch (InterruptedException ignored) {
            }
            selfCheck();
        }, "doudi-selfcheck").start();
    }

    /**
     * 启动自检。
     *
     * 模块最怕的是"看起来装了、其实没生效"：注入点没绑上、目录不可写、
     * 宿主类加载器没拿到……这些都不会报错，只在用户点的时候静默失败。
     * 所以启动时主动把关键前置条件过一遍，结果写进日志，
     * 出问题能一眼定位，不用靠猜。
     */
    private static void selfCheck() {
        StringBuilder sb = new StringBuilder();
        try {
            android.content.Context ctx = com.doudi.module.Config.context();
            sb.append("ctx=").append(ctx != null ? "ok" : "null");
            if (ctx != null) {
                java.io.File dir = new java.io.File(ctx.getExternalFilesDir(
                        android.os.Environment.DIRECTORY_MUSIC), "DouDi");
                boolean ok = dir.exists() || dir.mkdirs();
                sb.append(" 目录=").append(ok && dir.canWrite() ? "可写" : "不可写");
                sb.append(" 存储=").append(ctx.getExternalFilesDir(null) != null ? "ok" : "不可用");
            }
            sb.append(" sdk=").append(android.os.Build.VERSION.SDK_INT);
        } catch (Throwable t) {
            sb.append(" 自检异常 ").append(t.getClass().getSimpleName());
        }
        Logs.add("语音保存 自检：" + sb);
    }

    /** 从「消息」列表缓存到的会话（最近会话，天然按时间倒序）。 */
    static final java.util.List<com.doudi.module.hook.ForwardPicker.Conv> convCache =
            new java.util.ArrayList<>();

    /**
     * 扫描界面上的会话列表，把每个列表项背后的 Conversation 对象抠出来。
     *
     * 为什么不调接口：实测 IMClient 既没有可用实例、也没有返回集合的方法，
     * 而 IImConversationService 的方法名全被混淆（LIZ / LJIIZILJ），签名不稳。
     * 但「消息」页每个列表项的 ViewHolder 里一定躺着 Conversation 对象，
     * 名字和会话 id 都在里面 —— 用和取 Message 完全一样的思路就能拿到，
     * 而且拿到的是当前最新的会话顺序，正好符合"最近 6 个聊天"的需求。
     */
    private static final String KEY_CONV_CACHE = "voice_conv_cache";

    /** 从磁盘恢复会话缓存（App 重启后不会丢）。 */
    static void loadConvCache() {
        try {
            android.content.SharedPreferences prefs = com.doudi.module.Config.prefs();
            if (prefs == null) {
                return;
            }
            String raw = prefs.getString(KEY_CONV_CACHE, "");
            if (raw == null || raw.isEmpty()) {
                return;
            }
            java.util.List<com.doudi.module.hook.ForwardPicker.Conv> parsed =
                    new java.util.ArrayList<>();
            for (String line : raw.split("\n")) {
                int sep = line.indexOf('|');
                if (sep <= 0) {
                    continue;
                }
                String id = line.substring(0, sep);
                String name = line.substring(sep + 1);
                if (!id.matches("^\\d{10,25}$") || !plausibleName(name)) {
                    continue;   // 上次可能把 UNINITIALIZED 之类写进去了，这里顺手清掉
                }
                parsed.add(new com.doudi.module.hook.ForwardPicker.Conv(id, name));
            }
            if (!parsed.isEmpty()) {
                convCache.clear();
                convCache.addAll(parsed);
                Logs.add("会话缓存：从磁盘恢复 " + parsed.size() + " 个");
            }
        } catch (Throwable t) {
            Logs.error("会话缓存读取失败 " + t.getClass().getSimpleName());
        }
    }

    /** 把会话缓存落到磁盘。 */
    static void saveConvCache() {
        try {
            android.content.SharedPreferences prefs = com.doudi.module.Config.prefs();
            if (prefs == null) {
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (com.doudi.module.hook.ForwardPicker.Conv c : convCache) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(c.id).append('|').append(c.name);
            }
            prefs.edit().putString(KEY_CONV_CACHE, sb.toString()).apply();
        } catch (Throwable t) {
            Logs.error("会话缓存写入失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 把「当前所在会话」并入缓存。
     *
     * 为什么需要：缓存默认来自表情转发面板的快照，
     * 用户新加的群不在里面。但只要他进过一次这个会话，
     * 我们就能从消息列表里读到会话 id、从顶栏读到群名，
     * 顺手补进缓存 —— 新群自然就会被记住。
     */
    static void rememberCurrentChat(Activity activity) {
        try {
            if (activity == null) {
                return;
            }
            String conv = convFromChatPage(activity);
            if (conv == null) {
                return;
            }
            for (com.doudi.module.hook.ForwardPicker.Conv c : convCache) {
                if (c.id.equals(conv)) {
                    return;   // 已经有了
                }
            }
            String name = chatTitle(activity);
            if (name == null || name.isEmpty()) {
                return;
            }
            convCache.add(new com.doudi.module.hook.ForwardPicker.Conv(conv, name));
            saveConvCache();
            Logs.add("会话缓存：补录当前会话 " + name);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 读列表行上显示的群名。
     *
     * 优先认 resource-id 里带 title 的那个 TextView（实测原生面板用它显示群名），
     * 认不到就退回"这一行里第一个像名字的文字"。
     */
    private static String rowName(View row) {
        try {
            java.util.List<TextView> texts = new java.util.ArrayList<>();
            collectTextViews(row, texts, 0);
            for (TextView tv : texts) {
                CharSequence t = tv.getText();
                if (t == null) {
                    continue;
                }
                String text = t.toString().trim();
                if (!plausibleName(text)) {
                    continue;
                }
                try {
                    int id = tv.getId();
                    if (id != View.NO_ID) {
                        String entry = row.getResources().getResourceEntryName(id);
                        if (entry != null && entry.toLowerCase().contains("title")) {
                            return text;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            for (TextView tv : texts) {
                CharSequence t = tv.getText();
                if (t == null) {
                    continue;
                }
                String text = t.toString().trim();
                if (plausibleName(text) && hasChinese(text)) {
                    return text;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void collectTextViews(View view, java.util.List<TextView> out, int depth) {
        if (depth > 8 || view == null || out.size() > 12) {
            return;
        }
        if (view instanceof TextView) {
            out.add((TextView) view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectTextViews(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** 从顶栏读会话名：取屏幕上方区域里第一个像标题的文字。 */
    private static String chatTitle(Activity activity) {
        try {
            View decor = activity.getWindow().getDecorView();
            java.util.List<String> found = new java.util.ArrayList<>();
            collectTopTexts(decor, found, 0, decor.getHeight());
            for (String text : found) {
                String t = text.trim();
                if (t.length() < 1 || t.length() > 16) {
                    continue;
                }
                if (t.equals("聊天") || t.equals("公告") || t.equals("置顶")
                        || t.equals("收藏") || t.equals("设置") || t.equals("消息")) {
                    continue;
                }
                return t;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void collectTopTexts(View view, java.util.List<String> out,
                                        int depth, int screenHeight) {
        if (depth > 14 || view == null || out.size() > 24) {
            return;
        }
        if (view instanceof TextView && view.getVisibility() == View.VISIBLE) {
            CharSequence t = ((TextView) view).getText();
            if (t != null && t.length() > 0) {
                int[] pos = new int[2];
                view.getLocationOnScreen(pos);
                // 只看顶部 320px：聊天页上方才是标题区。
                if (pos[1] < 320) {
                    out.add(t.toString());
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectTopTexts(group.getChildAt(i), out, depth + 1, screenHeight);
            }
        }
    }

    static void scanConversations(View decor) {
        try {
            // 不能 Class.forName 加载会话类：抖音按功能分装了多个 classloader，
            // 从 decor 拿到的 loader 看不到它（实测抛 ClassNotFoundException）。
            // 改成按「字段类型名」匹配，完全不依赖我们能否加载这个类。
            java.util.List<View> recyclers = new java.util.ArrayList<>();
            collectRecyclers(decor, recyclers, 0);
            int before = convCache.size();
            if (scanLogCount < 3) {
                Logs.add("会话采集：发现 " + recyclers.size() + " 个列表");
            }
            for (View recycler : recyclers) {
                scanAdapter(recycler);
            }
            for (View recycler : recyclers) {
                int count = ((ViewGroup) recycler).getChildCount();
                for (int i = 0; i < count; i++) {
                    View child = ((ViewGroup) recycler).getChildAt(i);
                    Object holder = viewHolder(recycler, child);
                    if (holder == null) {
                        continue;
                    }
                    // 不预设类型：消息列表的条目模型是混淆类（如 0LXm），
                    // 光按 "Conversation" 匹配会全部落空。
                    // 改成把这个 ViewHolder 的所有对象字段都拿去试，
                    // 按「值长什么样」判断哪条是会话（19 位数字 = id，短文本 = 名字）。
                    java.util.List<Object> candidates = new java.util.ArrayList<>();
                    Class<?> hc = holder.getClass();
                    while (hc != null && hc != Object.class) {
                        for (Field f : hc.getDeclaredFields()) {
                            if (f.getType().isPrimitive() || f.getType() == String.class) {
                                continue;
                            }
                            try {
                                f.setAccessible(true);
                                Object v = f.get(holder);
                                if (v != null && !(v instanceof View)) {
                                    candidates.add(v);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        hc = hc.getSuperclass();
                    }
                    // 名字优先取这一行界面上真实显示的文字：
                    // 那是用户眼睛看到的群名，比按字段猜准得多
                    //（模型里混着 UNINITIALIZED、打招呼 这类无关字符串）。
                    String visibleName = rowName(child);
                    String idBefore = convCache.isEmpty() ? null : convCache.get(convCache.size() - 1).id;
                    int sizeBefore = convCache.size();
                    for (Object obj : candidates) {
                        harvestObject(obj);
                    }
                    if (visibleName != null && convCache.size() > sizeBefore) {
                        com.doudi.module.hook.ForwardPicker.Conv last =
                                convCache.get(convCache.size() - 1);
                        convCache.set(convCache.size() - 1,
                                new com.doudi.module.hook.ForwardPicker.Conv(last.id, visibleName));
                    }
                }
            }
            if (convCache.size() != before) {
                Logs.add("会话缓存：现有 " + convCache.size() + " 个（本次新增 "
                        + (convCache.size() - before) + "）");
                saveConvCache();
            }
        } catch (Throwable t) {
            Logs.error("会话扫描失败 " + t.getClass().getSimpleName());
        }
    }

    private static int scanLogCount = 0;

    /**
     * 从 RecyclerView 的 Adapter 数据源里抠会话。
     *
     * 这是列表真正的数据所在：ViewHolder 里可能只有 UI，但 adapter 一定持有
     * List<会话模型>。抖音的模型字段名是混淆的，所以按「值长什么样」判断：
     * 19 位纯数字当会话 id，纯文本当会话名。
     */
    private static void scanAdapter(View recycler) {
        if (scanLogCount > 6) {
            return;
        }
        try {
            Method getAdapter = recycler.getClass().getMethod("getAdapter");
            getAdapter.setAccessible(true);
            Object adapter = getAdapter.invoke(recycler);
            if (adapter == null) {
                return;
            }
            scanLogCount++;
            StringBuilder sb = new StringBuilder();
            // ListAdapter（DiffListAdapter 属于这类）的数据不在字段里，
            // 而是通过 getCurrentList() 取；先试方法，再退回扫字段。
            for (String getName : new String[]{"getCurrentList", "getItems", "getData", "getList"}) {
                try {
                    Method get = adapter.getClass().getMethod(getName);
                    get.setAccessible(true);
                    Object value = get.invoke(adapter);
                    if (value instanceof java.util.List) {
                        java.util.List<?> items = (java.util.List<?>) value;
                        sb.append(getName).append('=').append(items.size()).append(' ');
                        if (!items.isEmpty()) {
                            if (convCache.size() < 25) {
                                harvest(items, sb);
                            }
                            break;
                        }
                        // 返回空就**不能** break：面板刚弹出时数据往往还没灌进去，
                        // 而数据可能藏在字段里。继续往下扫字段才是正解。
                    }
                } catch (Throwable ignored) {
                }
            }
            Class<?> clazz = adapter.getClass();
            while (clazz != null && clazz != Object.class) {
                for (Field field : clazz.getDeclaredFields()) {
                    if (!java.util.List.class.isAssignableFrom(field.getType())) {
                        continue;
                    }
                    try {
                        field.setAccessible(true);
                        Object value = field.get(adapter);
                        if (!(value instanceof java.util.List)) {
                            continue;
                        }
                        java.util.List<?> items = (java.util.List<?>) value;
                        sb.append(field.getName()).append('=').append(items.size())
                          .append('(').append(items.isEmpty() ? "?" :
                                  items.get(0).getClass().getSimpleName()).append(") ");
                        if (!items.isEmpty() && convCache.size() < 25) {
                            harvest(items, sb);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                clazz = clazz.getSuperclass();
            }
            Logs.add("会话采集：adapter=" + adapter.getClass().getSimpleName() + " " + sb);
        } catch (Throwable t) {
            Logs.error("会话采集失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 从任意对象（含它的对象字段，深度 2）里提取会话 id 和名字。
     *
     * 不依赖类名和字段名 —— 抖音这些模型全是混淆的（0LXm 之类），
     * 只能按值的形状判断：19 位纯数字是会话 id，短文本是名字。
     */
    private static void harvestObject(Object obj) {
        if (obj == null || convCache.size() >= 25) {
            return;
        }
        java.util.List<Object> queue = new java.util.ArrayList<>();
        queue.add(obj);
        String id = null;
        String name = null;
        int depth = 0;
        while (!queue.isEmpty() && depth < 2 && (id == null || name == null)) {
            java.util.List<Object> next = new java.util.ArrayList<>();
            for (Object item : queue) {
                Class<?> clazz = item.getClass();
                while (clazz != null && clazz != Object.class) {
                    for (Field f : clazz.getDeclaredFields()) {
                        try {
                            f.setAccessible(true);
                            Object v = f.get(item);
                            if (v instanceof String) {
                                String text = (String) v;
                                if (text.matches("^\\d{15,25}$")) {
                                    if (id == null) {
                                        id = text;
                                    }
                                } else if (plausibleName(text)) {
                                    if (name == null || (!hasChinese(name) && hasChinese(text))) {
                                        name = text;
                                    }
                                }
                            } else if (v != null && !(v instanceof Number)
                                    && !(v instanceof Boolean)
                                    && !(v instanceof java.util.Collection)
                                    && !(v instanceof View)) {
                                next.add(v);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    clazz = clazz.getSuperclass();
                }
            }
            queue = next;
            depth++;
        }
        if (id != null && name != null) {
            for (com.doudi.module.hook.ForwardPicker.Conv c : convCache) {
                if (c.id.equals(id)) {
                    return;
                }
            }
            convCache.add(new com.doudi.module.hook.ForwardPicker.Conv(id, name));
        }
    }

    /**
     * 判断一个字符串像不像群名。
     *
     * 实测模型里有很多占位符（UNINITIALIZED、NULL 之类）和枚举名，
     * 按"短文本"取名字会拿到它们，面板上就会出现一行 UNINITIALIZED。
     * 这里做几层过滤：全大写 ASCII 的排除，纯数字排除，
     * 优先取含中文的（群名基本都是中文）。
     */
    private static boolean plausibleName(String text) {
        if (text == null || text.isEmpty() || text.length() > 24) {
            return false;
        }
        if (text.matches("^[A-Z0-9_\\-]+$")) {
            return false;   // UNINITIALIZED / NULL / SOME_ENUM
        }
        if (text.matches("^\\d+$")) {
            return false;
        }
        if (text.startsWith("http") || text.contains("/") || text.contains("{")) {
            return false;
        }
        return true;
    }

    private static boolean hasChinese(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) >= 0x4E00 && text.charAt(i) <= 0x9FA5) {
                return true;
            }
        }
        return false;
    }

    private static boolean nameDumped = false;

    /** 把一条会话模型里所有字符串字段打出来，用来确定哪个字段是群名。 */
    private static void dumpNameFields(Object sample) {
        if (nameDumped || sample == null) {
            return;
        }
        nameDumped = true;
        StringBuilder sb = new StringBuilder();
        Class<?> clazz = sample.getClass();
        int guard = 0;
        while (clazz != null && clazz != Object.class && guard < 40) {
            for (Field f : clazz.getDeclaredFields()) {
                if (guard++ > 40) {
                    break;
                }
                if (f.getType() != String.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(sample);
                    if (v != null) {
                        sb.append(f.getName()).append('=').append(v).append("  ");
                    }
                } catch (Throwable ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }
        Logs.add("会话字段：" + sb);
    }

    /** 从一批模型对象里按「值的形状」挑出会话 id 和名字。 */
    private static void harvest(java.util.List<?> items, StringBuilder sb) {
        Object sample = items.get(0);
        if (sample == null) {
            return;
        }
        dumpNameFields(sample);
        if (sb != null) {
            sb.append("首个=").append(sample.getClass().getSimpleName()).append(' ');
        }
        for (Object item : items) {
            if (item == null || convCache.size() >= 25) {
                continue;
            }
            String id = null;
            String name = null;
            Class<?> clazz = item.getClass();
            while (clazz != null && clazz != Object.class && (id == null || name == null)) {
                for (Field field : clazz.getDeclaredFields()) {
                    try {
                        field.setAccessible(true);
                        Object v = field.get(item);
                        if (v instanceof String) {
                            String text = (String) v;
                            if (text.matches("^\\d{15,25}$")) {
                                if (id == null) {
                                    id = text;
                                }
                            } else if (plausibleName(text)) {
                                // 优先含中文的：那才是群名，其它短文本多是枚举或预览。
                                if (name == null || (!hasChinese(name) && hasChinese(text))) {
                                    name = text;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                clazz = clazz.getSuperclass();
            }
            if (id != null && name != null) {
                boolean exists = false;
                for (com.doudi.module.hook.ForwardPicker.Conv c : convCache) {
                    if (c.id.equals(id)) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) {
                    convCache.add(new com.doudi.module.hook.ForwardPicker.Conv(id, name));
                }
            }
        }
    }

    /** 上一次预取的时间与页面，用来给 onResume 反复触发的遍历做个下限。 */
    private static volatile Activity lastPrefetchActivity;
    private static volatile long lastPrefetchAt;

    private static void collectRecyclers(View view, java.util.List<View> out, int depth) {
        if (depth > 24 || view == null) {
            return;
        }
        if (view.getClass().getName().contains("RecyclerView")) {
            out.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectRecyclers(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /**
     * 在 ViewHolder 里找「类型名包含关键字」的字段值。
     *
     * 用类型名而不是 Class 对象：会话类由别的 classloader 加载，
     * 我们这边 Class.forName 拿不到，但反射读到的字段类型名是可靠的。
     */
    private static Object fieldByName(Object holder, String typeKeyword) {
        Class<?> clazz = holder.getClass();
        while (clazz != null && clazz != Object.class) {
            for (Field field : clazz.getDeclaredFields()) {
                String typeName = field.getType().getName();
                if (!typeName.contains(typeKeyword)) {
                    continue;
                }
                if (typeName.contains("List") || typeName.contains("Model")) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(holder);
                    if (value != null) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }
        return null;
    }

    /** 在 ViewHolder（含父类）里找第一个指定类型的字段值。 */
    private static Object fieldOfType(Object holder, Class<?> target) {
        Class<?> clazz = holder.getClass();
        while (clazz != null && clazz != Object.class) {
            for (Field field : clazz.getDeclaredFields()) {
                if (!target.isAssignableFrom(field.getType())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(holder);
                    if (value != null) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }
        return null;
    }

    private static long lastScanAt = 0L;

    /**
     * 挂 RecyclerView 的 onLayout，用来抓「消息」列表。
     *
     * 为什么不能只靠 Activity.onResume：
     * 底部 Tab 之间切换走的是 Fragment，不会触发 Activity 的 onResume，
     * 所以「切到消息页」这个动作我们根本收不到，会话列表永远是空的。
     * 而列表只要显示出来就一定会 onLayout，从这儿入手才抓得到。
     * 加节流是因为 onLayout 触发很频繁，不能每次都全量扫。
     */
    private static void hookRecyclerLayout(XposedModule module, ClassLoader hostLoader) {
        try {
            // 必须用宿主 classloader：模块自己的 loader 看不到抖音的 androidx 类，
            // 实测直接 Class.forName 会抛 ClassNotFoundException。
            Class<?> cls = Class.forName("androidx.recyclerview.widget.RecyclerView",
                    false, hostLoader);
            Method m = cls.getDeclaredMethod("onLayout",
                    boolean.class, int.class, int.class, int.class, int.class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    long now = System.currentTimeMillis();
                    if (now - lastScanAt < 2500L) {
                        return result;
                    }
                    lastScanAt = now;
                    Object self = chain.getThisObject();
                    if (self instanceof View) {
                        View recycler = (View) self;
                        recycler.postDelayed(() -> scanConversations(recycler.getRootView()), 250);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("语音转发：会话列表监听已挂接");
        } catch (Throwable t) {
            Logs.error("会话列表监听失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 监听弹窗弹出，抓「表情转发面板」里的会话数据。
     *
     * 为什么盯弹窗：表情长按→转发打开的那个面板带着完整的会话列表
     * （会话 id + 群名 + 人数），这正是我们缺的数据。
     * 它自己不能接收语音内容，但我们可以把它列出来的会话缓存下来，
     * 之后用自己的面板选人、用语音内容发送 —— 效果就和表情转发一样了。
     */
    private static void hookDialogShow(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> dialogCls = Class.forName("android.app.Dialog", false, hostLoader);
            Method show = dialogCls.getDeclaredMethod("show");
            show.setAccessible(true);
            module.hook(show).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof android.app.Dialog) {
                        android.view.Window w = ((android.app.Dialog) self).getWindow();
                        if (w != null) {
                            View decor = w.getDecorView();
                            // 列表是异步灌进来的，单次扫描常常太早，
                            // 所以隔一段时间连扫几次，命中一次就够。
                            decor.postDelayed(() -> scanConversations(decor), 300);
                            decor.postDelayed(() -> scanConversations(decor), 900);
                            decor.postDelayed(() -> scanConversations(decor), 1800);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("语音转发：弹窗监听已挂接");
        } catch (Throwable t) {
            Logs.error("弹窗监听失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 探针：抓「原生转发」被点击时走了哪个方法。
     *
     * 目的：文字/表情/视频都能转发，说明内部有一条通用转发通道。
     * 我们加的那个「转发」只是长得像，并没有接上去。
     * 用户点一次原生转发，这里把调用栈打出来，就能定位到真正的入口方法，
     * 之后把语音消息喂给同一个方法即可（选人面板也用原生的）。
     */
    private static void hookForwardProbe(XposedModule module) {
        try {
            Method m = View.class.getDeclaredMethod("performClick");
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (!(self instanceof TextView)) {
                        return result;
                    }
                    CharSequence text = ((TextView) self).getText();
                    if (text == null || !text.toString().trim().equals("转发")) {
                        return result;
                    }
                    // 跳过我们自己注入的那个按钮，否则永远只录到自己。
                    Object tag = ((View) self).getTag();
                    if (TAG_OWN_VOICE.equals(tag) || TAG_OWN_STICKER.equals(tag)) {
                        return result;
                    }
                    if (probeLogged > 4) {
                        return result;
                    }
                    probeLogged++;
                    StackTraceElement[] stack = Thread.currentThread().getStackTrace();
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < stack.length && i < 24; i++) {
                        String cls = stack[i].getClassName();
                        if (cls.startsWith("java.") || cls.startsWith("android.os")) {
                            continue;
                        }
                        sb.append(cls).append('#').append(stack[i].getMethodName()).append(" <- ");
                    }
                    Logs.add("转发探针：" + sb);
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("语音转发：原生转发探针已挂接");
        } catch (Throwable t) {
            Logs.error("转发探针失败 " + t.getClass().getSimpleName());
        }
    }

    private static int probeLogged = 0;

    private static int sendProbeCount = 0;

    /**
     * 探针：抓「正常发语音」时 app 调的是哪个重载、传了什么参数。
     *
     * 我们照猜的参数调 sendMessage 时没有报错，但消息没进群，
     * 典型的"参数不对、服务端静默丢弃"。与其继续猜，不如把真实调用录下来。
     */
    private static void hookSendProbe(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> managerCls = Class.forName(
                    "com.ss.android.ugc.aweme.framework.services.ServiceManager",
                    false, hostLoader);
            Object manager = managerCls.getMethod("get").invoke(null);
            Class<?> serviceCls = Class.forName(CLS_MESSAGE_SERVICE, false, hostLoader);
            Object service = manager.getClass()
                    .getMethod("getService", Class.class).invoke(manager, serviceCls);
            if (service == null) {
                Logs.add("发送探针：服务为空，稍后再试");
                return;
            }
            int count = 0;
            for (Method m : service.getClass().getMethods()) {
                if (!m.getName().equals("sendMessage")) {
                    continue;
                }
                m.setAccessible(true);
                final Method target = m;
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        if (sendProbeCount < 4) {
                            sendProbeCount++;
                            StringBuilder sb = new StringBuilder();
                            sb.append(target.getName())
                              .append('/').append(target.getParameterCount()).append(" 参数: ");
                            Class<?>[] types = target.getParameterTypes();
                            java.util.List<Object> argList = chain.getArgs();
                            for (int i = 0; i < argList.size(); i++) {
                                Object arg = argList.get(i);
                                sb.append(i).append(':')
                                  .append(types[i] == null ? "?" : types[i].getSimpleName())
                                  .append('=');
                                if (arg == null) {
                                    sb.append("null");
                                } else {
                                    String v = String.valueOf(arg);
                                    sb.append(v.length() > 60 ? v.substring(0, 60) + "..." : v);
                                }
                                sb.append("  ");
                            }
                            Logs.add("发送探针：" + sb);
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                count++;
            }
            Logs.add("发送探针：已挂接 " + count + " 个 sendMessage 重载");
        } catch (Throwable t) {
            Logs.error("发送探针失败 " + t.getClass().getSimpleName());
        }
    }

    private static int serviceTraceCount = 0;

    /**
     * 广谱探针：把消息服务上所有方法都挂一遍，记录被调到的名字。
     *
     * 起因：表情转发完全不经过 sendMessage（探针一条都没录到），
     * 说明它走的是另一个接口。与其继续猜，不如把整个服务的方法名录下来，
     * 看转发那一刻到底调了谁。
     */
    private static void hookServiceTrace(XposedModule module, ClassLoader hostLoader) {
        // 关键：服务实例是动态代理，挂 Proxy 自己的方法只会录到
        // isProxyClass/newProxyInstance 这些噪音，业务调用一条也录不到。
        // 所有代理调用都必经 InvocationHandler.invoke，从这里看才准。
        try {
            Class<?> handlerCls = Class.forName("java.lang.reflect.InvocationHandler",
                    false, hostLoader);
            Method invoke = handlerCls.getMethod("invoke",
                    Object.class, Method.class, Object[].class);
            invoke.setAccessible(true);
            module.hook(invoke).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object arg1 = chain.getArg(1);
                    if (!(arg1 instanceof Method)) {
                        return result;
                    }
                    Method called = (Method) arg1;
                    String owner = called.getDeclaringClass().getName();
                    // 只看 IM 服务相关接口，其它代理（OkHttp 等）太吵。
                    if (!owner.contains("IIm") && !owner.contains("im.service")) {
                        return result;
                    }
                    if (serviceTraceCount < 80) {
                        serviceTraceCount++;
                        Logs.add("IM调用：" + called.getDeclaringClass().getSimpleName()
                                + "#" + called.getName() + "/" + called.getParameterCount());
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("服务探针：InvocationHandler 已挂接");
            return;
        } catch (Throwable t) {
            Logs.error("代理探针失败 " + t.getClass().getSimpleName());
        }
        try {
            Class<?> managerCls = Class.forName(
                    "com.ss.android.ugc.aweme.framework.services.ServiceManager",
                    false, hostLoader);
            Object manager = managerCls.getMethod("get").invoke(null);
            Class<?> serviceCls = Class.forName(CLS_MESSAGE_SERVICE, false, hostLoader);
            Object service = manager.getClass()
                    .getMethod("getService", Class.class).invoke(manager, serviceCls);
            if (service == null) {
                Logs.add("服务探针：服务为空");
                return;
            }
            int count = 0;
            for (Method m : service.getClass().getMethods()) {
                if (m.getParameterCount() > 5 || m.getDeclaringClass() == Object.class) {
                    continue;
                }
                try {
                    final Method target = m;
                    m.setAccessible(true);
                    module.hook(m).intercept((XposedInterface.Chain chain) -> {
                        Object result = chain.proceed();
                        try {
                            // 动态代理自带的方法会刷屏（newProxyInstance 一次几十条），
                            // 必须滤掉，否则真正的业务调用永远轮不到被记录。
                            String name = target.getName();
                            if (name.equals("newProxyInstance") || name.equals("hashCode")
                                    || name.equals("equals") || name.equals("toString")
                                    || name.equals("getClass")) {
                                return result;
                            }
                            if (serviceTraceCount < 80) {
                                serviceTraceCount++;
                                Logs.add("服务调用：" + name
                                        + "/" + target.getParameterCount());
                            }
                        } catch (Throwable ignored) {
                        }
                        return result;
                    });
                    count++;
                } catch (Throwable ignored) {
                }
            }
            Logs.add("服务探针：已挂接 " + count + " 个方法");
        } catch (Throwable t) {
            Logs.error("服务探针失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 一次性把消息服务的所有方法名打出来。
     *
     * 目的：确认它到底有没有「转发」入口（协议层存在 ForwardMsg/forwardMessage，
     * 但对外接口可能叫别的名字）。方法名全混淆，只能整体 dump 一眼看。
     */
    private static void dumpServiceMethods(ClassLoader hostLoader) {
        try {
            Class<?> serviceCls = Class.forName(CLS_MESSAGE_SERVICE, false, hostLoader);
            StringBuilder sb = new StringBuilder();
            for (Method m : serviceCls.getMethods()) {
                if (m.getDeclaringClass() == Object.class) {
                    continue;
                }
                sb.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
            }
            Logs.add("服务方法表：" + sb);
            // 语音录制/发送服务：如果它有「给文件路径就发语音」的方法，
            // 我们就不必碰上传鉴权，直接把音频喂进去即可。
            for (String name : new String[]{
                    "com.ss.android.ugc.aweme.im.audiorecord.api.IAudioRecordService",
                    "com.ss.android.ugc.aweme.im.audiorecord.api.IAudioRecordProxyService"}) {
                try {
                    Class<?> c = Class.forName(name, false, hostLoader);
                    StringBuilder b = new StringBuilder();
                    for (Method m : c.getMethods()) {
                        if (m.getDeclaringClass() == Object.class) {
                            continue;
                        }
                        b.append(m.getName()).append('(');
                        Class<?>[] ps = m.getParameterTypes();
                        for (int i = 0; i < ps.length; i++) {
                            if (i > 0) {
                                b.append(',');
                            }
                            b.append(ps[i].getSimpleName());
                        }
                        b.append(") ");
                    }
                    Logs.add("录音服务." + c.getSimpleName() + "：" + b);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            Logs.error("方法表 dump 失败 " + t.getClass().getSimpleName());
        }
    }

    private static int uploadProbeCount = 0;

    /**
     * 抓上传调用：抖音发语音时会把文件传上去，我们要拿到
     * 上传地址、鉴权 key 和返回的资源 uri，才能把别人的语音重传一份。
     */
    private static void hookUploadProbe(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> api = Class.forName(
                    "com.ss.android.ugc.aweme.im.sdk.utils.IUploaderApi", false, hostLoader);
            int count = 0;
            for (Method m : api.getMethods()) {
                if (!m.getName().equals("upload")) {
                    continue;
                }
                m.setAccessible(true);
                final Method target = m;
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        if (uploadProbeCount < 6) {
                            uploadProbeCount++;
                            StringBuilder sb = new StringBuilder();
                            for (int i = 0; i < chain.getArgs().size(); i++) {
                                Object arg = chain.getArg(i);
                                String v = arg == null ? "null" : String.valueOf(arg);
                                if (v.length() > 70) {
                                    v = v.substring(0, 70) + "...";
                                }
                                sb.append('[').append(v).append("] ");
                            }
                            Logs.add("上传探针：" + target.getName()
                                    + "/" + target.getParameterCount() + " " + sb);
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                count++;
            }
            Logs.add("上传探针：已挂接 " + count + " 个");
        } catch (Throwable t) {
            Logs.error("上传探针失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 播放时截获的音频字节，按「文件名主体」索引，最多留 6 条。
     *
     * 这是绕开签名过期最彻底的办法：抖音自己在播的时候，
     * 手里一定有一份能用的音频数据，我们顺手拷一份留着，
     * 保存时直接取用，不再发任何网络请求。
     */
    private static final java.util.LinkedHashMap<String, byte[]> capturedAudio =
            new java.util.LinkedHashMap<String, byte[]>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, byte[]> eldest) {
                    // 只说 6 条不够：每条最大 8MB，最坏会吃掉 48MB 常驻内存，
                    // 在低端机上很容易被系统回收。压到 3 条。
                    return size() > 3;
                }
            };

    /** 网络层探针：截获 audio-file 响应体。 */
    private static void hookOkhttp(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> chainCls = Class.forName(
                    "okhttp3.internal.http.RealInterceptorChain", false, hostLoader);
            int hooked = 0;
            for (Method m : chainCls.getDeclaredMethods()) {
                if (!m.getName().equals("proceed") || m.getParameterCount() == 0) {
                    continue;
                }
                m.setAccessible(true);
                final Method target = m;
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        grabAudio(result, chain.getArgs());
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                hooked++;
            }
            Logs.add("语音保存：网络层监听已挂接 " + hooked);
        } catch (Throwable t) {
            Logs.error("网络层监听失败 " + t.getClass().getSimpleName());
        }
    }

    /** 从 Response 里把音频字节抠出来。 */
    private static void grabAudio(Object response, java.util.List<Object> args) {
        if (response == null) {
            return;
        }
        String url = requestUrl(response, args);
        if (url == null || !url.contains("audio-file")) {
            return;
        }
        String key = keyOf(url);
        if (key == null) {
            return;
        }
        // 读也必须进锁：capturedAudio 是 access-order 的 LinkedHashMap，
        // 连 containsKey/get 都可能调整内部链表，和 put 并发时会破坏结构
        // （轻则丢缓存，重则 get 死循环把主线程挂死）。
        synchronized (capturedAudio) {
            if (capturedAudio.containsKey(key)) {
                return;
            }
        }
        try {
            Method peek = response.getClass().getMethod("peekBody", long.class);
            // peekBody 会把网络流同步读进内存。这里只收 2MB 以内的音频，
            // 就没必要按 8MB 去预读 —— 多出来的部分只是白白分配和拷贝。
            Object body = peek.invoke(response, 2L * 1024 * 1024);
            if (body == null) {
                return;
            }
            Method bytes = body.getClass().getMethod("bytes");
            byte[] data = (byte[]) bytes.invoke(body);
            if (data != null && data.length > 200 && data.length < 2 * 1024 * 1024) {
                synchronized (capturedAudio) {
                    capturedAudio.put(key, data);
                }
                Logs.add("网络层：截获音频 " + key + " " + data.length + "B");
            }
        } catch (Throwable t) {
            Logs.error("网络层：截获失败 " + t.getClass().getSimpleName());
        }
    }

    private static String requestUrl(Object response, java.util.List<Object> args) {
        try {
            Method req = response.getClass().getMethod("request");
            Object request = req.invoke(response);
            if (request != null) {
                Object u = request.getClass().getMethod("url").invoke(request);
                if (u != null) {
                    return String.valueOf(u);
                }
            }
        } catch (Throwable ignored) {
        }
        for (Object arg : args) {
            if (arg != null && arg.getClass().getName().contains("Request")) {
                try {
                    Object u = arg.getClass().getMethod("url").invoke(arg);
                    if (u != null) {
                        return String.valueOf(u);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /**
     * 还原 JSON 里的 unicode 转义（反斜杠 u 加四位十六进制）。
     *
     * 这是保存失败的真凶：content 里的 URL 把等号和 & 写成了 JSON 的
     * unicode 转义形式（反斜杠 u003d 之类），直接拿去请求就变成
     * "lk3s(转义)5719f3e1" 这种畸形参数，CDN 校验签名必然 403。
     * 看起来像"链接过期"，其实是从没发对过。
     */
    private static String unescapeJson(String text) {
        if (text == null || !text.contains("\\u")) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 5 < text.length() && text.charAt(i + 1) == 'u') {
                try {
                    int code = Integer.parseInt(text.substring(i + 2, i + 6), 16);
                    sb.append((char) code);
                    i += 5;
                    continue;
                } catch (Throwable ignored) {
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** 从 URL 里取文件名主体（去扩展名、去查询串）。 */
    private static String keyOf(String url) {
        try {
            String path = url;
            int q = path.indexOf('?');
            if (q > 0) {
                path = path.substring(0, q);
            }
            int slash = path.lastIndexOf('/');
            String name = slash >= 0 ? path.substring(slash + 1) : path;
            int dot = name.lastIndexOf('.');
            if (dot > 6) {
                name = name.substring(0, dot);
            }
            return name.length() >= 8 ? name : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 进会话页时，把屏幕上语音的音频提前存到本地。
     *
     * 这是「过期问题」的正解：链接只在短时间内有效，
     * 但消息刚到达时它是新鲜的。此时抓下来存好，
     * 之后无论隔多久点保存，读的都是本地文件。
     * 已经缓存过的直接跳过，不会重复下载。
     */
    static void prefetchVoices(Activity activity) {
        try {
            if (activity == null) {
                return;
            }
            // 开关关着就别扫 —— 这个方法要遍历整棵视图树，跑在调用方的线程上。
            // 以前没有这道闸，只要模块装着，每个页面进来都会白走一遍。
            if (!com.doudi.module.Config.voiceSave()) {
                return;
            }
            // 同一个页面 10 秒内只扫一次：Activity 的 onResume 会因为弹窗、切回前台
            // 反复触发，每次都整树遍历实在没必要。
            long now = System.currentTimeMillis();
            if (activity == lastPrefetchActivity && now - lastPrefetchAt < 10000L) {
                return;
            }
            lastPrefetchActivity = activity;
            lastPrefetchAt = now;
            View decor = activity.getWindow().getDecorView();
            java.util.List<View> recyclers = new java.util.ArrayList<>();
            collectRecyclers(decor, recyclers, 0);
            java.util.List<String[]> jobs = new java.util.ArrayList<>();
            // 目录只取一次：voiceCacheDir 里有 exists/mkdirs 的系统调用，
            // 放在"每条语音"的循环里就是几十次多余的系统调用。
            java.io.File cacheDir = voiceCacheDir(activity);
            for (View recycler : recyclers) {
                if (!(recycler instanceof ViewGroup)) {
                    // collectRecyclers 是按类名包含 "RecyclerView" 收的，
                    // 名字像 RecyclerView 的普通 View 不能直接强转。
                    continue;
                }
                ViewGroup group = (ViewGroup) recycler;
                for (int i = 0; i < group.getChildCount(); i++) {
                    Object holder = viewHolder(recycler, group.getChildAt(i));
                    if (holder == null) {
                        continue;
                    }
                    Object msg = fieldByName(holder, "Message");
                    if (msg == null || readInt(msg, "getMsgType") != 17) {
                        continue;
                    }
                    String content = readString(msg, "getContent");
                    String key = audioKey(content);
                    if (key == null) {
                        continue;
                    }
                    java.io.File f = new java.io.File(cacheDir, key + ".bin");
                    if (f.exists() && f.length() > 200) {
                        continue;
                    }
                    java.util.List<String> urls = audioUrls(content);
                    if (urls.isEmpty()) {
                        continue;
                    }
                    jobs.add(new String[]{key, urls.get(0)});
                }
            }
            if (jobs.isEmpty()) {
                return;
            }
            // 同一时刻只允许一个预取线程：进页面时会排两次（800ms / 2500ms），
            // 不挡住的话第二次会为同一批语音再起一个线程。
            if (!PREFETCHING.compareAndSet(false, true)) {
                return;
            }
            Logs.add("语音预取：待缓存 " + jobs.size() + " 条");
            final java.io.File dir = cacheDir;
            new Thread(() -> {
                try {
                    runPrefetch(jobs, dir);
                } finally {
                    PREFETCHING.set(false);
                }
            }, "doudi-prefetch").start();
        } catch (Throwable t) {
            Logs.error("语音预取失败 " + t.getClass().getSimpleName());
        }
    }

    private static long lastCommentScanAt = 0L;
    private static int commentScanCount = 0;

    /** 预取线程互斥标志：同一时刻只允许一个在跑。 */
    private static final java.util.concurrent.atomic.AtomicBoolean PREFETCHING =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** 在后台线程里真正下载预取队列。 */
    private static void runPrefetch(java.util.List<String[]> jobs, java.io.File dir) {
        for (String[] job : jobs) {
            java.io.File out = new java.io.File(dir, job[0] + ".bin");
            if (out.exists() && out.length() > 200) {
                continue;
            }
            java.io.FileOutputStream fos = null;
            java.net.HttpURLConnection connection = null;
            try {
                connection = (java.net.HttpURLConnection) new java.net.URL(job[1]).openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000);
                connection.setRequestProperty("User-Agent", "okhttp/3.12.13");
                if (connection.getResponseCode() != 200) {
                    Logs.add("语音预取：失败 " + connection.getResponseCode());
                    continue;
                }
                java.io.InputStream in = connection.getInputStream();
                fos = new java.io.FileOutputStream(out);
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = in.read(buf)) > 0 && total < 24 * 1024 * 1024) {
                    fos.write(buf, 0, n);
                    total += n;
                }
                fos.close();
                fos = null;
                in.close();
                Logs.add("语音预取：已缓存 " + job[0] + " " + total + "B");
            } catch (Throwable t) {
                Logs.add("语音预取：异常 " + t.getClass().getSimpleName());
                // 半截文件会让下次误判"已缓存"，直接删掉重来。
                if (out.exists() && out.length() < 200) {
                    out.delete();
                }
            } finally {
                if (fos != null) {
                    try {
                        fos.close();
                    } catch (Throwable ignored) {
                    }
                }
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
    }

    /**
     * 扫评论区，把评论语音的音频找出来并缓存。
     *
     * 评论区语音和聊天语音是两套数据，没有 Message 对象可取，
     * 但列表适配器里一定有评论模型。模型字段全是混淆的，
     * 所以不按字段名找，直接把「长得像音频地址的字符串」全捞出来。
     */
    static void scanCommentVoices(View recycler) {
        long now = System.currentTimeMillis();
        if (now - lastCommentScanAt < 3000L) {
            return;
        }
        lastCommentScanAt = now;
        try {
            Method getAdapter = recycler.getClass().getMethod("getAdapter");
            getAdapter.setAccessible(true);
            Object adapter = getAdapter.invoke(recycler);
            if (adapter == null) {
                return;
            }
            java.util.List<Object> items = adapterItems(adapter);
            if (items.isEmpty()) {
                // Cachalot 那套框架的数据不在 getCurrentList/getData 里，
                // 得顺着字段往下挖才能找到真正的列表。
                items = deepItems(adapter, 0);
            }
            if (commentScanCount < 8) {
                commentScanCount++;
                Logs.add("评论扫描：adapter=" + adapter.getClass().getSimpleName()
                        + " items=" + items.size()
                        + (items.isEmpty() ? "" : " 首个=" + items.get(0).getClass().getSimpleName()));
            }
            if (items.isEmpty()) {
                return;
            }
            java.util.List<String> urls = new java.util.ArrayList<>();
            for (Object item : items) {
                collectAudioUrls(item, urls, 0);
                if (urls.size() > 20) {
                    break;
                }
            }
            if (urls.isEmpty() && !items.isEmpty() && commentDumpCount < 2) {
                commentDumpCount++;
                dumpStrings(items.get(0));
            }
            if (!urls.isEmpty()) {
                Logs.add("评论语音：发现 " + urls.size() + " 条地址（评论 " + items.size() + " 条）");
                cacheUrls(urls);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 顺着对象字段往下找「有内容的集合」。
     *
     * 字节的 Cachalot 列表把数据藏在包装类里（adapter → list → items），
     * 常规取值方法拿到的都是 0，只能按对象图往下走。
     */
    private static java.util.List<Object> deepItems(Object root, int depth) {
        java.util.List<Object> out = new java.util.ArrayList<>();
        if (root == null || depth > 3) {
            return out;
        }
        java.util.List<Object> queue = new java.util.ArrayList<>();
        queue.add(root);
        int level = 0;
        while (!queue.isEmpty() && level < 3) {
            java.util.List<Object> next = new java.util.ArrayList<>();
            for (Object obj : queue) {
                if (obj == null || obj instanceof String || obj instanceof Number) {
                    continue;
                }
                if (obj instanceof java.util.Collection) {
                    java.util.Collection<?> c = (java.util.Collection<?>) obj;
                    if (!c.isEmpty()) {
                        out.addAll(c);
                        return out;
                    }
                    continue;
                }
                String cn = obj.getClass().getName();
                if (cn.startsWith("android.") || cn.startsWith("java.")
                        || cn.startsWith("kotlin.")) {
                    continue;
                }
                Class<?> clazz = obj.getClass();
                int guard = 0;
                while (clazz != null && clazz != Object.class && guard++ < 40) {
                    for (Field f : clazz.getDeclaredFields()) {
                        if (f.getType().isPrimitive()) {
                            continue;
                        }
                        try {
                            f.setAccessible(true);
                            Object v = f.get(obj);
                            if (v != null && !(v instanceof android.view.View)) {
                                next.add(v);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    clazz = clazz.getSuperclass();
                }
            }
            queue = next;
            level++;
        }
        return out;
    }

    private static int commentDumpCount = 0;

    /** 把对象图里的字符串全打出来，用来认清评论模型的结构。 */
    private static void dumpStrings(Object root) {
        java.util.List<String> found = new java.util.ArrayList<>();
        collectStrings(root, found, 0);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < found.size() && i < 30; i++) {
            String v = found.get(i);
            sb.append('[').append(v.length() > 60 ? v.substring(0, 60) + "..." : v).append(']');
        }
        Logs.add("评论字段：" + root.getClass().getSimpleName() + " " + sb);
    }

    private static void collectStrings(Object obj, java.util.List<String> out, int depth) {
        if (obj == null || depth > 3 || out.size() > 40) {
            return;
        }
        if (obj instanceof String) {
            String text = (String) obj;
            if (!text.isEmpty()) {
                out.add(text);
            }
            return;
        }
        if (obj instanceof java.util.Collection) {
            for (Object o : (java.util.Collection<?>) obj) {
                collectStrings(o, out, depth + 1);
            }
            return;
        }
        String cn = obj.getClass().getName();
        if (cn.startsWith("android.") || cn.startsWith("java.") || cn.startsWith("kotlin.")) {
            return;
        }
        Class<?> clazz = obj.getClass();
        int guard = 0;
        while (clazz != null && clazz != Object.class && guard++ < 30) {
            for (Field f : clazz.getDeclaredFields()) {
                if (f.getType().isPrimitive()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    collectStrings(f.get(obj), out, depth + 1);
                } catch (Throwable ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }
    }

    /** 从适配器里取出数据列表（兼容 getCurrentList / getData / 字段三种）。 */
    private static java.util.List<Object> adapterItems(Object adapter) {
        java.util.List<Object> out = new java.util.ArrayList<>();
        for (String name : new String[]{"getCurrentList", "getData", "getItems", "getList"}) {
            try {
                Method m = adapter.getClass().getMethod(name);
                m.setAccessible(true);
                Object v = m.invoke(adapter);
                if (v instanceof java.util.List && !((java.util.List<?>) v).isEmpty()) {
                    out.addAll((java.util.List<?>) v);
                    return out;
                }
            } catch (Throwable ignored) {
            }
        }
        Class<?> clazz = adapter.getClass();
        while (clazz != null && clazz != Object.class) {
            for (Field f : clazz.getDeclaredFields()) {
                if (!java.util.List.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(adapter);
                    if (v instanceof java.util.List && !((java.util.List<?>) v).isEmpty()) {
                        out.addAll((java.util.List<?>) v);
                        return out;
                    }
                } catch (Throwable ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }
        return out;
    }

    /** 递归找对象图里的音频地址。 */
    private static void collectAudioUrls(Object obj, java.util.List<String> out, int depth) {
        if (obj == null || depth > 3 || out.size() > 20) {
            return;
        }
        if (obj instanceof String) {
            String text = (String) obj;
            if (text.contains("audio-file") && text.startsWith("http")) {
                String clean = unescapeJson(text).replace("\\/", "/");
                if (!out.contains(clean)) {
                    out.add(clean);
                }
            }
            return;
        }
        if (obj instanceof java.util.Collection) {
            for (Object o : (java.util.Collection<?>) obj) {
                collectAudioUrls(o, out, depth + 1);
            }
            return;
        }
        Class<?> clazz = obj.getClass();
        if (clazz.getName().startsWith("android.") || clazz.getName().startsWith("java.")) {
            return;
        }
        while (clazz != null && clazz != Object.class) {
            for (Field f : clazz.getDeclaredFields()) {
                if (f.getType().isPrimitive()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    collectAudioUrls(f.get(obj), out, depth + 1);
                } catch (Throwable ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }
    }

    /** 把一批地址缓存到本地（已存在则跳过）。 */
    private static void cacheUrls(java.util.List<String> urls) {
        android.content.Context ctx = com.doudi.module.Config.context();
        if (ctx == null) {
            return;
        }
        final java.io.File dir = voiceCacheDir(ctx);
        new Thread(() -> {
            int ok = 0;
            for (String url : urls) {
                String key = keyOf(url);
                if (key == null) {
                    continue;
                }
                java.io.File out = new java.io.File(dir, key + ".bin");
                if (out.exists() && out.length() > 200) {
                    continue;
                }
                try {
                    java.net.HttpURLConnection c =
                            (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(15000);
                    c.setRequestProperty("User-Agent", "okhttp/3.12.13");
                    if (c.getResponseCode() != 200) {
                        continue;
                    }
                    java.io.InputStream in = c.getInputStream();
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) > 0 && total < 24 * 1024 * 1024) {
                        fos.write(buf, 0, n);
                        total += n;
                    }
                    fos.close();
                    in.close();
                    ok++;
                } catch (Throwable ignored) {
                }
            }
            Logs.add("评论语音：已缓存 " + ok + "/" + urls.size());
        }, "doudi-comment-cache").start();
    }

    /** 我们自己的语音缓存目录。 */
    private static java.io.File voiceCacheDir(android.content.Context ctx) {
        java.io.File dir = new java.io.File(ctx.getFilesDir(), "voice_cache");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        pruneCache(dir);
        return dir;
    }

    private static long lastPruneAt = 0L;

    /**
     * 清理预取缓存。
     *
     * 之前是无上限的：每进一次会话、每刷新一次评论都可能落文件，
     * 长期用下来会把用户存储吃满，而且没有人会去手动清。
     * 策略：超过 7 天的删掉，数量超过 80 个按时间删最旧的。
     */
    private static void pruneCache(java.io.File dir) {
        long now = System.currentTimeMillis();
        if (now - lastPruneAt < 60 * 60 * 1000L) {
            return;   // 一小时最多清一次，避免每次都遍历
        }
        lastPruneAt = now;
        try {
            java.io.File[] files = dir.listFiles();
            if (files == null || files.length == 0) {
                return;
            }
            java.util.Arrays.sort(files, (a, b) ->
                    Long.compare(a.lastModified(), b.lastModified()));
            int removed = 0;
            for (int i = 0; i < files.length; i++) {
                boolean tooOld = now - files[i].lastModified() > 7L * 24 * 3600 * 1000;
                boolean tooMany = files.length - removed > 80 && i < files.length - 80;
                if (tooOld || tooMany) {
                    if (files[i].delete()) {
                        removed++;
                    }
                }
            }
            if (removed > 0) {
                Logs.add("语音缓存：清理 " + removed + " 个旧文件");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读我们自己缓存下来的音频。 */
    private static byte[] readOwnCache(android.content.Context ctx, String key) {
        if (key == null) {
            return null;
        }
        java.io.File f = new java.io.File(voiceCacheDir(ctx), key + ".bin");
        if (!f.exists() || f.length() < 200) {
            return null;
        }
        try {
            byte[] data = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n <= 0) {
                    break;
                }
                off += n;
            }
            in.close();
            Logs.add("语音保存：命中预取缓存 " + f.getName() + " " + data.length + "B");
            return data;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 最近一次播放语音时拿到的地址或本地缓存路径。 */
    private static int playerLogCount = 0;
    private static volatile String lastVoiceUrl;
    private static volatile String lastVoicePath;

    /** 最近一次拿到的评论语音地址。 */
    private static volatile String lastCommentAudio;
    private static volatile long lastCommentAudioAt;
    private static int commentAudioLog = 0;

    /**
     * 挂住评论模型里「取语音数据」的方法。
     *
     * 评论区语音的数据结构是 CommentAudioStruct，挂在 Comment 上。
     * 渲染评论时一定会调用对应的 getter，我们从返回值里把地址抠出来。
     * 不写死方法名（混淆的），只按名字里有没有 Audio/Voice 判断。
     */
    private static void hookCommentAudio(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> cls = Class.forName("com.ss.android.ugc.aweme.comment.model.Comment",
                    false, hostLoader);
            int hooked = 0;
            for (Method m : cls.getMethods()) {
                String name = m.getName();
                if (m.getParameterCount() != 0) {
                    continue;
                }
                String lower = name.toLowerCase();
                if (!lower.contains("audio") && !lower.contains("voice")) {
                    continue;
                }
                m.setAccessible(true);
                final Method target = m;
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        if (result != null) {
                            captureCommentAudio(result, target.getName());
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                hooked++;
            }
            Logs.add("评论区语音：评论模型已挂接 " + hooked + " 个取值方法");
            if (hooked == 0) {
                StringBuilder sb = new StringBuilder();
                for (Method m : cls.getMethods()) {
                    if (m.getDeclaringClass() == Object.class) {
                        continue;
                    }
                    sb.append(m.getName()).append(' ');
                    if (sb.length() > 400) {
                        break;
                    }
                }
                Logs.add("评论模型方法：" + sb);
            }
        } catch (Throwable t) {
            Logs.error("评论模型挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 直接挂 CommentAudioStruct 的方法。
     *
     * 不管 Comment 用什么名字暴露语音，只要这个结构体被用到
     * （取值、toString、绑定 UI），就一定会调到它自己的方法，
     * 我们借这次调用拿到实例本身。
     */
    private static void hookAudioStruct(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> cls = Class.forName(
                    "com.ss.android.ugc.aweme.comment.model.CommentAudioStruct",
                    false, hostLoader);
            int hooked = 0;
            for (Method m : cls.getMethods()) {
                if (m.getDeclaringClass() == Object.class || m.getParameterCount() != 0) {
                    continue;
                }
                if (m.getName().equals("toString") || m.getName().equals("hashCode")) {
                    continue;
                }
                m.setAccessible(true);
                final Method target = m;
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self != null) {
                            captureCommentAudio(self, "结构体#" + target.getName());
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                hooked++;
            }
            Logs.add("评论区语音：语音结构体已挂接 " + hooked);
        } catch (Throwable t) {
            Logs.error("语音结构体挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /** 从 CommentAudioStruct 里把地址捞出来。 */
    private static void captureCommentAudio(Object result, String from) {
        java.util.List<String> strings = new java.util.ArrayList<>();
        collectStrings(result, strings, 0);
        String url = null;
        for (String v : strings) {
            // 地址有两种形态：直接就是 URL，或者被包在一段接口 JSON 里
            // （实测是后者：CommentAudioStruct 存的是 {"status":10,...} 这种响应体）。
            // 所以两种都要能解析出来。
            if (v.startsWith("http") && (v.contains("audio") || v.contains("voice")
                    || v.contains(".mpeg") || v.contains(".mp3"))) {
                url = v;
                break;
            }
            // 评论语音的地址在接口 JSON 的 video_list[0].main_url 里，
            // 而且路径是 video/tos/... 不带音频后缀，所以不能按后缀匹配。
            java.util.regex.Matcher mu = java.util.regex.Pattern
                    .compile("\"main_url\"\\s*:\\s*\"([^\"]+)\"")
                    .matcher(v);
            if (mu.find()) {
                url = unescapeJson(mu.group(1)).replace("\\/", "/");
                break;
            }
            // 兜底：整段里任何 http 地址（stream_type=audio 的那种）
            java.util.regex.Matcher any = java.util.regex.Pattern
                    .compile("\"(https?://[^\"]+stream_type=audio[^\"]*)\"")
                    .matcher(v);
            if (any.find()) {
                url = unescapeJson(any.group(1));
                break;
            }
        }
        if (url != null) {
            lastCommentAudio = unescapeJson(url).replace("\\/", "/");
            lastCommentAudioAt = System.currentTimeMillis();
            if (commentAudioLog < 6) {
                commentAudioLog++;
                Logs.add("评论区语音：抓到 " + from + " → "
                        + lastCommentAudio.substring(0, Math.min(110, lastCommentAudio.length())));
            }
            return;
        }
        if (commentAudioLog < 4) {
            commentAudioLog++;
            String longest = "";
            for (String v : strings) {
                if (v.length() > longest.length()) {
                    longest = v;
                }
            }
            // 把最长那条（接口 JSON）完整打一次，
            // 才能看出地址藏在哪个键下面。
            Logs.add("评论区语音：JSON原文=" + (longest.length() > 900
                    ? longest.substring(0, 900) + "..."
                    : longest));
        }
    }

    /**
     * 在评论长按面板里加一项「保存语音」。
     *
     * 那个面板是「分享评论给 + 收藏 / 举报」，没有对外开放的插槽，
     * 所以照着「收藏」那一项的尺寸和排版复制一个出来，
     * 插在它前面，视觉上和原生项一致。
     */
    private static void injectCommentSave(View root) {
        try {
            if (!com.doudi.module.Config.commentVoiceSave()) {
                return;   // 评论开关关着不注入
            }
            TextView fav = findTextByContent(root, "收藏");
            if (fav == null) {
                return;
            }
            // 结构是：收藏卡片(白底圆角) → 里面的「图标+文字」行。
            // 之前把新项塞进收藏那一行里，结果两个挤在同一张卡片、还变成上下排版。
            // 正确做法是新建一张同样式的卡片，整行插入到收藏卡片下面。
            View favRow = fav.getParent() instanceof View ? (View) fav.getParent() : fav;
            View favCard = favRow.getParent() instanceof View ? (View) favRow.getParent() : favRow;
            ViewGroup cardHost = (ViewGroup) favCard.getParent();
            if (cardHost == null || cardHost.findViewWithTag("doudi_comment_save") != null) {
                return;
            }
            android.content.Context ctx = favCard.getContext();

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setTag("doudi_comment_save");
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFFFFFFFF);
            bg.setCornerRadius(dp(ctx, 12));
            card.setBackground(bg);

            // 行：图标在左、文字在右，和「收藏」一致
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            int padH = dp(ctx, 16);
            int padV = dp(ctx, 14);
            row.setPadding(padH, padV, padH, padV);

            android.widget.ImageView icon = new android.widget.ImageView(ctx);
            int size = dp(ctx, 22);
            Drawable save = new SaveIconDrawable(0xFF333333);
            save.setBounds(0, 0, size, size);
            icon.setImageDrawable(save);
            row.addView(icon, new LinearLayout.LayoutParams(size, size));

            TextView label = new TextView(ctx);
            label.setText("保存语音");
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
            label.setTextColor(0xFF161823);
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            labelLp.leftMargin = dp(ctx, 10);
            row.addView(label, labelLp);

            row.setOnClickListener(v -> {
                Activity act = activityOf(v);
                if (act != null) {
                    saveLastCommentAudio(act);
                }
            });
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            ViewGroup.LayoutParams src = favCard.getLayoutParams();
            int index = cardHost.indexOfChild(favCard) + 1;
            if (src != null) {
                ViewGroup.MarginLayoutParams lp = new ViewGroup.MarginLayoutParams(src);
                cardHost.addView(card, index, lp);
            } else {
                cardHost.addView(card, index);
            }
            Logs.add("评论区语音：已注入保存入口");
        } catch (Throwable t) {
            Logs.error("评论面板注入失败 " + t.getClass().getSimpleName());
        }
    }

    private static TextView findTextByContent(View view, String text) {
        if (view == null) {
            return null;
        }
        if (view instanceof TextView
                && text.contentEquals(((TextView) view).getText())) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView hit = findTextByContent(g.getChildAt(i), text);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static android.widget.ImageView findImage(View view) {
        if (view instanceof android.widget.ImageView) {
            return (android.widget.ImageView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.ImageView hit = findImage(g.getChildAt(i));
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    /** 保存最近抓到的评论语音。 */
    private static void saveLastCommentAudio(Activity activity) {
        String url = lastCommentAudio;
        if (url == null || System.currentTimeMillis() - lastCommentAudioAt > 30 * 60 * 1000L) {
            Toast.makeText(activity, "请先在评论区点一下那条语音，再长按保存",
                    Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(activity, "正在保存评论语音…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            byte[] data = null;
            try {
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                c.setConnectTimeout(12000);
                c.setReadTimeout(20000);
                c.setRequestProperty("User-Agent", "okhttp/3.12.13");
                if (c.getResponseCode() == 200) {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    java.io.InputStream in = c.getInputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0 && bos.size() < 60 * 1024 * 1024) {
                        bos.write(buf, 0, n);
                    }
                    in.close();
                    data = bos.toByteArray();
                }
            } catch (Throwable t) {
                Logs.error("评论语音保存：下载失败 " + t.getClass().getSimpleName());
            }
            final byte[] bytes = data;
            activity.runOnUiThread(() -> {
                if (bytes == null || bytes.length < 200) {
                    Toast.makeText(activity, "下载失败", Toast.LENGTH_LONG).show();
                    return;
                }
                String ext = sniffExt(bytes);
                String name = "评论语音_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                        java.util.Locale.US).format(new java.util.Date()) + "." + ext;
                String path = writeToMusic(activity, name, bytes, ext, "comment");
                Toast.makeText(activity, path != null ? "已保存：" + path : "保存失败",
                        Toast.LENGTH_LONG).show();
                Logs.add("评论语音保存：" + path + " " + bytes.length + "B");
            });
        }, "doudi-comment-save").start();
    }

    /** 最近一次由播放引擎设置过的音源地址。 */
    private static volatile String lastEngineUrl;
    private static volatile long lastEngineAt;
    private static int engineLogCount = 0;

    /**
     * 监听 TTVideoEngine 的 URL 设置。
     *
     * 实测评论区语音不走 MediaPlayer（连一条日志都没有），
     * 走的是字节自家播放引擎。它设置音源就三个入口：
     * setLocalURL / setDirectURL / setUrl，全挂上即可。
     */
    private static void hookTtEngine(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> cls = Class.forName("com.ss.ttvideoengine.TTVideoEngine", false, hostLoader);
            int hooked = 0;
            for (Method m : cls.getMethods()) {
                String name = m.getName();
                if (!(name.equals("setLocalURL") || name.equals("setDirectURL")
                        || name.equals("setUrl"))) {
                    continue;
                }
                if (m.getParameterCount() != 1 || m.getParameterTypes()[0] != String.class) {
                    continue;
                }
                m.setAccessible(true);
                final Method target = m;
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        Object arg = chain.getArg(0);
                        if (arg instanceof String) {
                            String url = (String) arg;
                            if (url.startsWith("http")) {
                                lastEngineUrl = url;
                                lastEngineAt = System.currentTimeMillis();
                                if (engineLogCount < 12) {
                                    engineLogCount++;
                                    Logs.add("播放引擎：" + name + " " + url.substring(0,
                                            Math.min(110, url.length())));
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
                hooked++;
            }
            Logs.add("评论区语音：播放引擎已挂接 " + hooked);
        } catch (Throwable t) {
            Logs.error("播放引擎监听失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 监听播放器，截获语音的真实地址 / 本地缓存文件。
     *
     * 为什么必须这么做：消息里的 CDN 链接带签名，几分钟后就 403，
     * 而且播放并不会把新链接写回消息对象（实测点播放后再保存依然 403）。
     * 但播放的那一刻，播放器手里一定有一个能用的地址，
     * 或者干脆已经落到了本地缓存 —— 从这儿拿，永远是最新的。
     */
    private static void hookMediaPlayer(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> mp = Class.forName("android.media.MediaPlayer", false, hostLoader);
            Method setStr = mp.getMethod("setDataSource", String.class);
            setStr.setAccessible(true);
            module.hook(setStr).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object arg = chain.getArg(0);
                    if (arg instanceof String) {
                        String path = (String) arg;
                        // 先不筛：评论语音可能走本地缓存或别的域名，
                        // 全记下来才能看清它到底从哪儿取音频。
                        lastVoiceUrl = path;
                        if (playerLogCount < 10) {
                            playerLogCount++;
                            Logs.add("播放器：" + path.substring(0,
                                    Math.min(120, path.length())));
                        }
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("语音保存：播放器监听已挂接");
        } catch (Throwable t) {
            Logs.error("播放器监听失败 " + t.getClass().getSimpleName());
        }
        // 有些播放器走 ExoPlayer，它的 setMediaItem/ setUri 也一并看住。
        try {
            Class<?> exo = Class.forName(
                    "com.google.android.exoplayer2.source.ProgressiveMediaSource", false, hostLoader);
            Logs.add("语音保存：存在 ExoPlayer " + exo.getSimpleName());
        } catch (Throwable ignored) {
        }
    }

    /** 监听评论列表布局，发现新的评论语音就缓存。 */
    private static void hookCommentScanner(XposedModule module, ClassLoader hostLoader) {
        try {
            Class<?> cls = Class.forName("androidx.recyclerview.widget.RecyclerView",
                    false, hostLoader);
            Method m = cls.getDeclaredMethod("onLayout",
                    boolean.class, int.class, int.class, int.class, int.class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof View) {
                        View recycler = (View) self;
                        recycler.postDelayed(() -> scanCommentVoices(recycler), 300);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("评论语音：列表监听已挂接");
        } catch (Throwable t) {
            Logs.error("评论语音监听失败 " + t.getClass().getSimpleName());
        }
    }

    /** 监听评论长按面板（弹窗）出现，往里面加「保存语音」。 */
    private static void hookCommentSheet(XposedModule module) {
        try {
            Method show = android.widget.PopupWindow.class.getMethod("showAtLocation",
                    View.class, int.class, int.class, int.class);
            show.setAccessible(true);
            module.hook(show).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof android.widget.PopupWindow) {
                        View content = ((android.widget.PopupWindow) self).getContentView();
                        if (content != null) {
                            content.postDelayed(() -> injectCommentSave(content), 150);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            // 那个面板有时是 Dialog 实现的，两种入口都要看住。
            try {
                Method dialogShow = android.app.Dialog.class.getDeclaredMethod("show");
                dialogShow.setAccessible(true);
                module.hook(dialogShow).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof android.app.Dialog) {
                            android.view.Window w = ((android.app.Dialog) self).getWindow();
                            if (w != null) {
                                View decor = w.getDecorView();
                                decor.postDelayed(() -> injectCommentSave(decor), 150);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                });
            } catch (Throwable ignored) {
            }
            Logs.add("评论区语音：面板监听已挂接");
        } catch (Throwable t) {
            Logs.error("面板监听失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 清掉「输入法以为自己在显示」的残留状态。
     *
     * <p>这是「返回键点了没反应」的根因：输入法窗口还挂着上一页的 token
     * （系统里 mIsInputViewShown=true、mServedView 指向已经关掉的页面），
     * 于是每一次返回键都被它先拦下来「收自己」，页面一点反应都没有 ——
     * 实测把输入法进程杀掉，同一个返回操作立刻恢复正常。
     *
     * <p>这里只在「当前页面没有输入框持有焦点」时才收，聊天页正常打字不受影响。
     * 一次收不掉也没关系，下次 onResume 还会再来一次。
     */
    private static void clearStaleIme(Activity activity, View decor) {
        try {
            if (activity == null || decor == null || decor.getWindowToken() == null) {
                return;
            }
            View focused = activity.getCurrentFocus();
            if (focused instanceof android.widget.EditText) {
                return;     // 用户正在打字，别动
            }
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) activity.getSystemService(
                            android.content.Context.INPUT_METHOD_SERVICE);
            if (imm == null || !imm.isActive()) {
                return;
            }
            imm.hideSoftInputFromWindow(decor.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    private static void hookResume(XposedModule module) {
        try {
            Method m = Instrumentation.class.getDeclaredMethod(
                    "callActivityOnResume", Activity.class);
            m.setAccessible(true);
            module.hook(m).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object arg = chain.getArg(0);
                    if (arg instanceof Activity) {
                        Activity activity = (Activity) arg;
                        View decor = activity.getWindow().getDecorView();
                        clearStaleIme(activity, decor);
                        // 进会话页就把屏幕上能看到的语音先缓存下来。
                        // 这是解决"链接过期"的根本办法：链接新鲜时抓，
                        // 之后保存直接读本地，不再依赖会过期的 URL。
                        //
                        // 只排一次：以前 800ms / 2500ms 各排一次，等于每进一个页面
                        // 就把整棵视图树走两遍。这个方法跑在主线程上，页面一多就是
                        // 明显的卡顿 —— 用户看到的现象是「点了没反应」（返回键滞后再响应）。
                        decor.postDelayed(() -> prefetchVoices(activity), 900);
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 1. 捕获 + 菜单注入 ----------------

    private static void onPopup(android.widget.PopupWindow popup, XposedInterface.Chain chain) {
        View content = popup.getContentView();
        if (content == null) {
            return;
        }
        String text = collectText(content, 0, new StringBuilder());
        if (!looksLikeMessageMenu(text)) {
            return;
        }
        // 取长按的那条消息。
        //
        // 以前只看 chain.getArg(0) 是不是 View —— 只有当弹窗用
        // showAsDropDown(View anchor, …) 弹出来时才成立。41.5 的菜单走的是
        // showAtLocation(IBinder token, …) 这个重载，arg0 是 Binder，
        // 于是代码在这里静默 return：菜单认出来了、日志里有「菜单候选」，
        // 但既没有「已插入」也没有任何报错 —— 正是现在的现象。
        View anchorView = firstViewArg(chain);
        Object message = anchorView == null ? null : messageFromView(anchorView);
        if (message == null) {
            // 拿不到锚点（showAtLocation(IBinder…)）或锚点取不到消息时，退一步找「刚被长按的那一个」。
            message = messageFromPressed(content);
            if (message != null) {
                Logs.add("语音保存：锚点取不到，改用长按捕获的气泡取到消息");
            }
        }
        if (message == null) {
            // 41.5 的长按菜单是 showAtLocation(IBinder token, …) 弹出的：参数里没有 View，
            // 长按也不走 View#performLongClick（实测「长按=无」）。最后一条路是按菜单位置反推：
            // 菜单永远紧贴在被长按的那条消息旁边。
            message = messageFromMenuGeometry(popup);
            if (message != null) {
                Logs.add("语音保存：按菜单位置反推到消息");
            }
        }
        if (message == null) {
            // 菜单刚 show 出来时 contentView 还没上屏（getLocationOnScreen 返回 0），
            // 位置反推这时必然失败，等一帧再看。菜单这时是活的，往里面插项完全来得及。
            final android.widget.PopupWindow target = popup;
            content.postDelayed(() -> retryByGeometry(target), 90L);
            return;
        }
        // 三分支，别再用「是不是表情」这种窄判据：
        //   语音（msgType=17 / content 带 audio）→ 存音频；
        //   带图片地址的消息（表情包、图片、贴纸）→ 存图片；
        //   纯文字 / 其它 → 菜单保持原样，一项都不插。
        // 之前只认 aweType=507，图片消息被判进语音分支，菜单里冒出语音的「保存」——
        // 点下去自然按音频去解析，这就是「图片却保存成语音」的 bug。
        boolean voice = isVoiceMessage(message);
        boolean image = !voice && hasSaveableImage(message);
        if (!voice && !image) {
            return;
        }
        if (probeCount++ < 3) {
            Logs.add((image ? "表情保存：捕获 " : "语音保存：捕获 ") + describe(message));
        }
        View anchorForChip = anchorView != null ? anchorView : content;
        if (image) {
            // 表情 / 图片没有可用的浮动兜底按钮（现有 chip 是语音转发专用的），
            // 插不进菜单就静默放弃，绝不弹多余东西打扰用户。
            injectStickerItem(popup, message, anchorForChip);
            return;
        }
        boolean injected = injectItem(popup, message, anchorForChip);
        if (!injected) {
            // 插进原生菜单失败时，退回浮动按钮，保证功能可用。
            showActionChip(anchorForChip, message);
        }
    }

    /** 从拦截参数里挑第一个 View：不同 show 重载的锚点位置不一样。 */
    private static View firstViewArg(XposedInterface.Chain chain) {        try {
            java.util.List<Object> args = chain.getArgs();
            for (int i = 0; i < args.size(); i++) {
                Object arg = args.get(i);
                if (arg instanceof View) {
                    return (View) arg;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 诊断用：把 showAtLocation / showAsDropDown 的实参类型打出来。 */
    private static String argTypes(XposedInterface.Chain chain) {
        StringBuilder out = new StringBuilder();
        try {
            java.util.List<Object> args = chain.getArgs();
            for (Object arg : args) {
                out.append(arg == null ? "null" : arg.getClass().getSimpleName()).append(' ');
            }
        } catch (Throwable ignored) {
        }
        return out.toString().trim();
    }

    /** 菜单上屏之后再做一次位置反推，成功了就注入。 */
    private static void retryByGeometry(android.widget.PopupWindow popup) {
        try {
            if (popup == null || !popup.isShowing()) {
                return;
            }
            View content = popup.getContentView();
            if (content == null || content.findViewWithTag(TAG_OWN_VOICE) != null
                    || content.findViewWithTag(TAG_OWN_STICKER) != null) {
                return;   // 菜单已经关了，或已经插过
            }
            Object message = messageFromMenuGeometry(popup);
            if (message == null) {
                Logs.add("语音保存：菜单上屏后仍没反推到消息");
                return;
            }
            Logs.add("语音保存：按菜单位置反推到消息");
            boolean voice = isVoiceMessage(message);
            boolean image = !voice && hasSaveableImage(message);
            if (!voice && !image) {
                return;
            }
            if (probeCount++ < 3) {
                Logs.add((image ? "表情保存：捕获 " : "语音保存：捕获 ") + describe(message));
            }
            if (image) {
                injectStickerItem(popup, message, content);
                return;
            }
            if (!injectItem(popup, message, content)) {
                showActionChip(content, message);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 按菜单位置反推被长按的那一行。
     *
     * <p>41.5 的长按菜单由 {@code showAtLocation(IBinder token, int gravity, int x, int y)} 弹出：
     * 实参是 {@code [ColorW Integer Integer Integer]}，里面没有 View；
     * 长按也不经过 {@code View#performLongClick}（诊断日志「长按=无」）。
     * 既然两条锚点路都断了，就用几何关系：菜单永远紧贴目标气泡，
     * 取「离菜单上/下边缘最近的那一行」，再走通用的取消息逻辑。
     */
    private static Object messageFromMenuGeometry(android.widget.PopupWindow popup) {
        try {
            View content = popup.getContentView();
            if (content == null) {
                return null;
            }
            Activity activity = activityOf(content);
            if (activity == null || activity.getWindow() == null) {
                return null;
            }
            View decor = activity.getWindow().peekDecorView();
            if (decor == null) {
                return null;
            }
            int[] loc = new int[2];
            content.getLocationOnScreen(loc);
            int menuTop = loc[1];
            int menuBottom = menuTop + content.getHeight();
            if (menuBottom <= 0 || menuTop < 0) {
                return null;   // 还没上屏，位置拿不到
            }
            // 收集所有候选行，按「离菜单多远」排序后**逐个**试。
            //
            // 只取最近的那一个会踩空：图片消息的菜单覆盖在气泡上，
            // 紧贴菜单的往往是时间分隔行 / 系统提示行，它们没有消息对象，
            // 于是整条链就断了 —— 日志正是「命中=ConstraintLayout 间距=0」却取不到消息。
            List<View> rows = new ArrayList<>();
            List<Integer> gaps = new ArrayList<>();
            for (View recycler : findRecyclers(decor, new ArrayList<>(), 0)) {
                if (!(recycler instanceof ViewGroup)) {
                    continue;
                }
                ViewGroup group = (ViewGroup) recycler;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View row = group.getChildAt(i);
                    if (row == null || !row.isShown() || row.getHeight() <= 0) {
                        continue;
                    }
                    int[] rowLoc = new int[2];
                    row.getLocationOnScreen(rowLoc);
                    int top = rowLoc[1];
                    int bottom = top + row.getHeight();
                    int gap;
                    if (bottom <= menuTop) {
                        gap = menuTop - bottom;              // 行在菜单上方
                    } else if (top >= menuBottom) {
                        gap = top - menuBottom;              // 行在菜单下方
                    } else {
                        gap = 0;                             // 菜单压在行上
                    }
                    rows.add(row);
                    gaps.add(gap);
                }
            }
            if (rows.isEmpty()) {
                Logs.trace("语音保存：菜单几何 没找到任何候选行");
                return null;
            }
            final List<Integer> gapList = gaps;
            Integer[] order = new Integer[rows.size()];
            for (int i = 0; i < order.length; i++) {
                order[i] = i;
            }
            // 稳定排序：间距小的先试，同间距保持列表顺序。
            java.util.Arrays.sort(order, (a, b) -> Integer.compare(gapList.get(a), gapList.get(b)));
            int tried = 0;
            for (int idx : order) {
                if (tried++ >= 12) {
                    break;
                }
                View row = rows.get(idx);
                Object message = messageFromView(row);
                if (message == null && row.getParent() instanceof View) {
                    // 行本身是包装层时，父层才是真正的列表项。
                    message = messageFromView((View) row.getParent());
                }
                if (message != null) {
                    Logs.trace("语音保存：菜单几何 命中=" + row.getClass().getSimpleName()
                            + " 间距=" + gapList.get(idx) + " 第" + tried + "个候选");
                    return message;
                }
            }
            Logs.trace("语音保存：菜单几何 候选=" + rows.size()
                    + " 个全部取不到消息（最近间距=" + gapList.get(order[0]) + "）");
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 屏幕上所有 RecyclerView（最多 8 个），用于按坐标反推行。 */
    private static List<View> findRecyclers(View view, List<View> out, int depth) {
        if (view == null || depth > 24 || out.size() > 8) {
            return out;
        }
        if (view.getClass().getName().contains("RecyclerView")) {
            out.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                findRecyclers(group.getChildAt(i), out, depth + 1);
            }
        }
        return out;
    }

    /** 屏幕上处于按下态的那个 View（长按菜单弹出时就是被长按的那条消息气泡）。 */
    private static Object messageFromPressed(View content) {
        // ① 最可靠的一条：长按那一刻被按住的 View 是我们自己记下来的（见 hookLongPress）。
        //    菜单走 showAtLocation(IBinder, …) 时拦截参数里根本没有锚点 View，
        //    而 Flare 行是 canvas 自绘、isPressed() 也不成立 —— 两条老路都拿不到，
        //    现象就是「锚点=无」，保存按钮一直不出现。
        View pressed = sLongPressed;
        if (pressed != null
                && android.os.SystemClock.uptimeMillis() - sLongPressedAt < 4000L) {
            Object message = messageFromView(pressed);
            if (message != null) {
                return message;
            }
        }
        try {
            Activity activity = activityOf(content);
            if (activity == null) {
                return null;
            }
            View decor = activity.getWindow() == null
                    ? null : activity.getWindow().peekDecorView();
            pressed = findPressed(decor, 0);
            if (pressed != null) {
                Object message = messageFromView(pressed);
                if (message != null) {
                    return message;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 最近一次长按的 View：{@code performLongClick} 的 this 就是被长按的那一行。 */
    private static volatile View sLongPressed;
    private static volatile long sLongPressedAt;

    /**
     * 记下「长按的是哪个 View」。
     *
     * <p>为什么不从弹窗参数里取：41.5 的长按菜单用 {@code showAtLocation(IBinder token, …)}
     * 弹出，arg0 是 Binder，拿不到气泡；而 Flare 自绘行 {@code isPressed()} 也永远 false。
     * 长按本身只会经过 {@code View.performLongClick()}，这里拦一次就等于拿到准确锚点。
     */
    private static void hookLongPress(XposedModule module) {
        int hooked = 0;
        for (Method m : View.class.getDeclaredMethods()) {
            if (!m.getName().equals("performLongClick")) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof View) {
                            sLongPressed = (View) self;
                            sLongPressedAt = android.os.SystemClock.uptimeMillis();
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                hooked++;
            } catch (Throwable ignored) {
            }
        }
        Logs.add("语音保存：长按锚点已挂接 " + hooked + " 个重载");
    }

    private static View findPressed(View view, int depth) {
        if (view == null || depth > 30) {
            return null;
        }
        if (view.isPressed()) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View hit = findPressed(group.getChildAt(i), depth + 1);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    /**
     * 判断一个 PopupWindow 是不是「长按消息」的菜单。
     *
     * <p>以前这里写死 {@code text.contains("转文字")}。41.5 之后这条不成立了：
     * 长按语音的菜单里可能没有「转文字」（被折叠进二级菜单），于是一次都不会命中，
     * 表现就是「开了语音保存，长按却没有保存键」。日志里连一条「捕获」都没有，
     * 就是被这个条件卡掉的。
     *
     * <p>现在改成按「菜单词命中数」判断：命中 2 个以上就当菜单。
     * 宁可多认几个弹窗（后面还有取 Message 那道校验），也不能因为文案改了就整个失效。
     */
    private static final String[] MENU_WORDS = {
            "转文字", "撤回", "多选", "盖楼", "举报", "删除",
            "复制", "收藏", "装扮商城", "转发", "回复", "保存",
    };

    private static boolean looksLikeMessageMenu(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int hits = 0;
        StringBuilder seen = null;
        for (String word : MENU_WORDS) {
            if (text.contains(word)) {
                hits++;
                if (seen == null) {
                    seen = new StringBuilder();
                }
                seen.append(word).append(' ');
            }
        }
        if (hits >= 2) {
            if (menuLogCount++ < 5) {
                Logs.add("语音保存：菜单候选 " + hits + " 词 [" + seen.toString().trim() + "]");
            }
            return true;
        }
        return false;
    }

    /** 「菜单候选」这行只记前 5 次，避免长按频繁时刷屏。 */
    private static int menuLogCount;

    /**
     * 把「保存」插进抖音自己的长按菜单，位置紧挨在「装扮商城」左边。
     *
     * 为什么定位「装扮商城」而不是「多选」：
     * 菜单是两行 —— 第一行 6 个（回复/转文字/盖楼/多选/撤回/删除），
     * 第二行只有 2 个（举报/装扮商城）。第一行是排满的，往里加会被挤掉；
     * 第二行还有空位，插在「装扮商城」前面正好是用户要的位置，也不会挤乱第一行。
     *
     * 做法是拿到「装扮商城」这个项的父容器（= 整个第二行），
     * 在它所在的下标处插入我们自己的项，这样天然就排在它左边。
     */
    /** 语音「保存」项的判重 tag。 */
    private static final String TAG_OWN_VOICE = "doudi_own";
    /** 表情「保存表情」项的判重 tag：两个开关同时开时互不影响。 */
    private static final String TAG_OWN_STICKER = "doudi_own_sticker";

    private static boolean injectItem(android.widget.PopupWindow popup, Object message, View anchor) {
        // 开关关闭时直接不插，菜单保持原样。
        if (!com.doudi.module.Config.voiceSave()) {
            return false;
        }
        return injectMenuEntry(popup, message, TAG_OWN_VOICE, "保存", false);
    }

    /** 表情包保存：同一套注入逻辑，只换文案、图标和点击行为。 */
    private static boolean injectStickerItem(android.widget.PopupWindow popup, Object message,
                                             View anchor) {
        if (!com.doudi.module.Config.stickerSave()) {
            return false;
        }
        return injectMenuEntry(popup, message, TAG_OWN_STICKER, "保存表情", true);
    }

    private static boolean injectMenuEntry(android.widget.PopupWindow popup, Object message,
                                           String tag, String label, boolean sticker) {
        View content = popup.getContentView();
        if (content == null) {
            return false;
        }
        // 判重必须靠自己打的 tag，不能靠找「转发」两个字：
        // 早期版本找的是"转发"，而插进去的按钮写的是"保存"，这个条件永远不成立，
        // 结果是每长按一次就多插一个「保存」，同一个菜单越点越长。
        if (content.findViewWithTag(tag) != null) {
            return true;   // 已经插过
        }
        // 这里必须区分两个角色，否则会插错行：
        //   style  = 「回复」—— 只用来抄图标和字号（它的箭头、粗细正合适）
        //   anchor = 「装扮商城」—— 只用来定位（我们要插在它右边）
        // 之前把「回复」同时当定位点，结果插到了第一行「回复」右边。
        TextView style = findText(content, "回复", 0);
        // 定位点按「最不可能被改版删掉」的顺序退：装扮商城 → 举报 → 撤回 → 多选 → 回复。
        // 41.5 上第二行只剩「举报」的情况已经出现过，只认「装扮商城」会直接插不进去。
        TextView anchorLabel = findText(content, "装扮商城", 0);
        if (anchorLabel == null) {
            anchorLabel = findText(content, "举报", 0);
        }
        if (anchorLabel == null) {
            anchorLabel = findText(content, "撤回", 0);
        }
        if (anchorLabel == null) {
            anchorLabel = findText(content, "多选", 0);
        }
        if (anchorLabel == null) {
            anchorLabel = style;
        }
        if (anchorLabel == null) {
            Logs.add("语音保存：菜单里找不到定位点");
            return false;
        }
        TextView locator = anchorLabel;
        View itemRoot = locator.getParent() instanceof View
                ? (View) locator.getParent() : locator;
        ViewGroup row = itemRoot.getParent() instanceof ViewGroup
                ? (ViewGroup) itemRoot.getParent() : null;
        if (row == null) {
            return false;
        }
        try {
            Context ctx = locator.getContext();
            // 直接复刻一个 TextView，而不是自己拼 LinearLayout：
            // 原生这一项其实是「一个 TextView + 上方向量图标（compound drawable）」，
            // 没有独立 ImageView，所以之前按 ImageView 找图标必然拿到空，
            // 最后退化成细箭头文字，看起来就"没变化"。
            // 必须用 Button，不能用 TextView。
            // uiautomator 抓到的原生项是 android.widget.Button（有 resource-id），
            // Button 自带最小高度、内边距和绘制方式；用 TextView 拼出来
            // 实测宽度只有 66（原生 143），还整体高了 29px，怎么调都对不齐。
            android.widget.Button item = new android.widget.Button(ctx);
            item.setAllCaps(false);
            item.setText(label);
            item.setTextSize(TypedValue.COMPLEX_UNIT_PX, locator.getTextSize());
            item.setTextColor(locator.getCurrentTextColor());
            item.setTypeface(locator.getTypeface());
            item.setGravity(Gravity.CENTER);
            item.setIncludeFontPadding(false);
            item.setPadding(locator.getPaddingLeft(), locator.getPaddingTop(),
                    locator.getPaddingRight(), locator.getPaddingBottom());
            item.setCompoundDrawablePadding(locator.getCompoundDrawablePadding());
            // 背景、最小尺寸都抄原生的，避免 Button 默认主题样式掺进来。
            try {
                android.graphics.drawable.Drawable bg = locator.getBackground();
                item.setBackground(bg == null ? null : bg.getConstantState().newDrawable());
            } catch (Throwable ignored) {
            }
            item.setMinWidth(locator.getMinWidth());
            item.setMinHeight(locator.getMinHeight());

            // 取出原生项的上方向量图标，横向镜像后挂到我们这一项上。
            Drawable icon = null;
            if (style != null) {
                Drawable[] ds = style.getCompoundDrawables();
                if (ds[1] != null) {
                    icon = ds[1];
                } else if (ds[0] != null) {
                    icon = ds[0];
                } else if (ds[2] != null) {
                    icon = ds[2];
                }
            }
            if (icon != null) {
                Drawable mirrored = new MirrorDrawable(icon.mutate());
                // 优先用原生已经排好的实际尺寸（getBounds），
                // 固有尺寸（getIntrinsic*）常常只有 22px，比显示小一大截。
                // 尺寸取同一行（装扮商城）图标的实际大小，
                // 而不是「回复」的 —— 两行图标尺寸可能不同，混用就会一大一小。
                android.graphics.Rect b = null;
                Drawable[] anchorDs = locator.getCompoundDrawables();
                for (Drawable d : anchorDs) {
                    if (d != null && d.getBounds().width() > 0) {
                        b = d.getBounds();
                        break;
                    }
                }
                if (b == null) {
                    b = icon.getBounds();
                }
                int w = b.width() > 0 ? b.width() : icon.getIntrinsicWidth();
                int h = b.height() > 0 ? b.height() : icon.getIntrinsicHeight();
                if (w <= 0 || h <= 0) {
                    // 有些矢量图没给固有尺寸，用标签行高兜底，避免画成 0 大小。
                    w = h = Math.round(locator.getTextSize() * 1.6f);
                }
                // 保存用「下载」图标，不再镜像那个转发箭头。
                // 自绘而不是找系统图标：系统图标大小和线条粗细都和这里对不上。
                // 语音用「下载」图标，表情用「图片」图标，一眼能分清存的是什么。
                Drawable save = sticker
                        ? new StickerIconDrawable(locator.getCurrentTextColor())
                        : new SaveIconDrawable(locator.getCurrentTextColor());
                save.setBounds(0, 0, w, h);
                item.setCompoundDrawables(null, save, null, null);
                Logs.add((sticker ? "表情保存：" : "语音转发：") + "图标 " + w + "x" + h);
            } else {
                Logs.add((sticker ? "表情保存：" : "语音转发：") + "原生项没有取到图标，只显示文字");
            }

            View.OnClickListener click = v -> {
                String raw = readString(message, "getContent");
                try {
                    popup.dismiss();
                } catch (Throwable ignored) {
                }
                Activity act = activityOf(v);
                if (act == null) {
                    Toast.makeText(ctx, "拿不到当前页面", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (sticker) {
                    // 表情包存成图片文件（保留原始的 gif / webp 动图），
                    // 落 Pictures/DouDi，相册里能直接找到再发出去。
                    saveSticker(act, raw);
                } else {
                    // 抖音没有语音转发能力（转发管线里没有 audio 分片），
                    // 所以这里做"保存到本地"：音频能带走，随时能再发。
                    saveVoice(act, raw);
                }
            };
            item.setTag(tag);
            item.setOnClickListener(click);

            // 直接插进原生菜单的第二行（紧挨「装扮商城」右边）。
            // 早先用覆盖层是因为担心容器均分宽度会把大家压窄，
            // 但实测插进去后尺寸是正常的（截图已确认），
            // 覆盖层反而因为 token 失效报 BadTokenException，所以回到插入方式。
            // 必须等布局完成再插入：showAtLocation 刚返回时弹窗还没测量，
            // 这时 itemRoot.getWidth() 是 0，尺寸锁不上，
            // Button 会按自身内容撑成 243x132（原生是 143x121），
            // 连带着整体上移 29px —— 这就是"上下左右间距都不对"的真正来源。
            final ViewGroup rowF = row;
            final View itemRootF = itemRoot;
            final TextView locatorF = locator;
            final int indexF = row.indexOfChild(itemRoot);
            row.postDelayed(() -> {
                try {
                    // 判重做在延迟回调里再做一次：真正的 addView 发生在 60ms 后，
                    // 这中间弹窗若被 show 两次，两次都能通过上面的检查，各插一个。
                    if (rowF.findViewWithTag(tag) != null) {
                        return;
                    }
                    // itemRoot 是「外层单元格」(150x180)，里面的按钮才是 143x121。
                    // 所以不能直接把按钮塞进 row，否则高度对不上、上下都会偏；
                    // 要造一个同样的「单元格 + 居中按钮」结构。
                    int cellW = itemRootF.getWidth();
                    int cellH = itemRootF.getHeight();
                    int btnW = locatorF.getWidth();
                    int btnH = locatorF.getHeight();
                    if (cellW <= 0 || cellH <= 0) {
                        Logs.add((sticker ? "表情保存：" : "语音转发：") + "布局未就绪，跳过本次插入");
                        return;
                    }
                    int insertAt = indexF < 0 ? rowF.getChildCount() : indexF + 1;
                    ViewGroup.LayoutParams lp = paramsFor(rowF, itemRootF);
                    if (lp == null || lp.getClass() == ViewGroup.LayoutParams.class) {
                        Logs.add((sticker ? "表情保存：" : "语音转发：") + "容器没能生成专属参数，放弃插入");
                        return;
                    }
                    lp.width = cellW;
                    lp.height = cellH;

                    FrameLayout cell = new FrameLayout(item.getContext());
                    cell.setLayoutParams(lp);
                    FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                            btnW > 0 ? btnW : cellW, btnH > 0 ? btnH : cellH);
                    blp.gravity = Gravity.CENTER;
                    cell.addView(item, blp);

                    rowF.addView(cell, insertAt);
                    Logs.add((sticker ? "表情保存：" : "语音转发：") + "已插入 单元格="
                            + cellW + "x" + cellH + " 按钮=" + btnW + "x" + btnH);
                } catch (Throwable t) {
                    Logs.error((sticker ? "表情保存：" : "语音转发：") + "插入失败 "
                            + t.getClass().getSimpleName());
                }
            }, 60);
            return true;
        } catch (Throwable t) {
            Logs.error((sticker ? "表情保存：" : "语音转发：") + "插入菜单失败 "
                    + t.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 自绘的「保存/下载」图标。
     *
     * 为什么不直接用系统 ic_menu_save：那是彩色位图，尺寸和线条粗细
     * 跟原生这套细线图标完全对不上，插在菜单里一眼就看出来不是一家的。
     */
    private static final class SaveIconDrawable extends Drawable {
        private final android.graphics.Paint paint;

        SaveIconDrawable(int color) {
            paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setColor(color);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            paint.setStrokeWidth(Math.max(2f, w * 0.085f));
            float cx = b.exactCenterX();
            float top = b.top + h * 0.14f;
            float arrowY = b.top + h * 0.60f;
            // 竖线 + 箭头
            canvas.drawLine(cx, top, cx, arrowY, paint);
            canvas.drawLine(cx - w * 0.22f, arrowY - h * 0.18f, cx, arrowY, paint);
            canvas.drawLine(cx + w * 0.22f, arrowY - h * 0.18f, cx, arrowY, paint);
            // 底部托盘
            float baseY = b.top + h * 0.84f;
            canvas.drawLine(b.left + w * 0.18f, baseY, b.right - w * 0.18f, baseY, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
            paint.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * 把一张 Drawable 横向镜像。
     *
     * 为什么不给 ImageView 设 setScaleX(-1)：原生项根本没有 ImageView，
     * 图标是 TextView 的 compound drawable，只能包一层自己画。
     */
    private static final class MirrorDrawable extends Drawable {
        private final Drawable inner;

        MirrorDrawable(Drawable inner) {
            this.inner = inner;
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            canvas.save();
            // 以自身中心为轴水平翻转，箭头就从朝左变成朝右。
            canvas.scale(-1f, 1f, b.exactCenterX(), b.exactCenterY());
            inner.draw(canvas);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            inner.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
            inner.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return inner.getOpacity();
        }

        @Override
        protected void onBoundsChange(android.graphics.Rect bounds) {
            inner.setBounds(bounds);
        }

        @Override
        public int getIntrinsicWidth() {
            return inner.getIntrinsicWidth();
        }

        @Override
        public int getIntrinsicHeight() {
            return inner.getIntrinsicHeight();
        }
    }

    /**
     * 让父容器生成一份合法的 LayoutParams。
     *
     * 不能用 new LinearLayout.LayoutParams(...)：抖音这个菜单是自定义容器，
     * 只认自己的 LayoutParams 子类，类型不对会在 onMeasure 里抛异常。
     * 正确做法是把原生项的参数交给容器，让它转成自己的类型。
     */
    private static ViewGroup.LayoutParams paramsFor(ViewGroup parent, View like) {
        // generateLayoutParams / generateDefaultLayoutParams 在 ViewGroup 里
        // 一个是 protected、一个签名对不上，只能反射调。
        try {
            ViewGroup.LayoutParams src = like.getLayoutParams();
            if (src != null) {
                Method m = ViewGroup.class.getMethod(
                        "generateLayoutParams", ViewGroup.LayoutParams.class);
                m.setAccessible(true);
                Object lp = m.invoke(parent, src);
                if (lp instanceof ViewGroup.LayoutParams) {
                    return (ViewGroup.LayoutParams) lp;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Method m = ViewGroup.class.getDeclaredMethod("generateDefaultLayoutParams");
            m.setAccessible(true);
            Object lp = m.invoke(parent);
            if (lp instanceof ViewGroup.LayoutParams) {
                return (ViewGroup.LayoutParams) lp;
            }
        } catch (Throwable ignored) {
        }
        return new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static ViewGroup.LayoutParams copyParams(ViewGroup.LayoutParams lp) {
        if (lp instanceof LinearLayout.LayoutParams) {
            return new LinearLayout.LayoutParams((LinearLayout.LayoutParams) lp);
        }
        if (lp instanceof FrameLayout.LayoutParams) {
            return new FrameLayout.LayoutParams((FrameLayout.LayoutParams) lp);
        }
        return new ViewGroup.LayoutParams(
                lp == null ? ViewGroup.LayoutParams.WRAP_CONTENT : lp.width,
                lp == null ? ViewGroup.LayoutParams.WRAP_CONTENT : lp.height);
    }

    /** 找原生项里的图标（用来量尺寸）。 */
    private static android.widget.ImageView findIcon(View view, int depth) {
        if (depth > 5 || view == null) {
            return null;
        }
        if (view instanceof android.widget.ImageView) {
            return (android.widget.ImageView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.ImageView found = findIcon(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 找原生项里的文字（用来量字号和间距）。 */
    private static TextView findLabel(View view, int depth) {
        if (depth > 5 || view == null) {
            return null;
        }
        if (view instanceof TextView) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findLabel(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static TextView findText(View view, String text, int depth) {        if (depth > 8 || view == null) {
            return null;
        }
        if (view instanceof TextView) {
            CharSequence t = ((TextView) view).getText();
            if (t != null && t.toString().trim().equals(text)) {
                return (TextView) view;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), text, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * 长按菜单出现时，在顶部浮一个「转发语音」按钮。
     *
     * 为什么不用抖音菜单本身：它的容器是按固定格数算高度的，
     * addView 之后新项会被裁掉（日志显示加成功，界面上没有）。
     * 自己浮一层不依赖它的布局，也不会被它 dismiss 时带走。
     */
    private static void showActionChip(View anchor, Object message) {
        Activity activity = activityOf(anchor);
        if (activity == null || activity.isFinishing()) {
            return;
        }
        String content = readString(message, "getContent");
        int type = readInt(message, "getMsgType");
        if (content == null) {
            return;
        }
        try {
            View decor = activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) {
                return;
            }
            removeChip();
            TextView view = new TextView(activity);
            view.setText("转发这条语音");
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            view.setTextColor(Color.WHITE);
            view.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFFFE2C55);
            bg.setCornerRadius(999f);
            view.setBackground(bg);
            view.setPadding(dp(activity, 26), dp(activity, 12),
                    dp(activity, 26), dp(activity, 12));
            // 放底部输入框上方：之前放 topMargin=88dp，被聊天页顶栏压住看不见，
            // 用户反馈"没看到发送"就是这个原因。
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.bottomMargin = dp(activity, 120);
            view.setElevation(dp(activity, 8));
            view.setOnClickListener(v -> {
                pendingContent = content;
                pendingType = type;
                Logs.add("语音转发：已选定语音，等待目标会话");
                Toast.makeText(activity, "已选定，进入要转发到的会话，点顶部条发送",
                        Toast.LENGTH_LONG).show();
                removeChip();
            });
            ((ViewGroup) decor).addView(view, lp);
            chip = view;
            Logs.add("语音转发：已显示转发按钮");
            // 6 秒后自动收起。用主线程 Handler 而不是 decor.postDelayed：
            // View 的 postDelayed 会随窗口销毁一起作废，Activity 在 6 秒内被销毁时
            // 这个清理就永远不会执行，静态字段会一直攥着整个 Activity 不放。
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                if (chip == view) {
                    removeChip();
                }
            }, 6000);
        } catch (Throwable t) {
            Logs.error("语音转发：显示按钮失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 切到「消息」标签页。
     *
     * 做法是在底栏里按文字找「消息」这个 tab 并触发点击，
     * 而不是用 Intent 跳转 —— 抖音的 tab 切换是 Fragment 内部状态，
     * Intent 上找不到可靠的入口参数。
     */
    static void goToMessageList(Activity activity) {
        try {
            // 这里**不能**用 activity.finish() 强制退出聊天页。
            // 实测体验上就是"点转发抖音闪退"——页面被强行关掉，
            // 用户看到的就是这个效果。所以只做提示，不打断用户操作。
            String name = activity.getClass().getName();
            if (name.contains(".main.MainActivity")) {
                View decor = activity.getWindow().getDecorView();
                View tab = findTabByText(decor, "消息", 0);
                if (tab != null) {
                    tab.performClick();
                    Logs.add("语音转发：已切到消息列表");
                    return;
                }
            }
            Logs.add("语音转发：请在当前页返回后进入目标会话");
        } catch (Throwable t) {
            Logs.error("语音转发：切 tab 失败 " + t.getClass().getSimpleName());
        }
    }

    private static View findTabByText(View view, String text, int depth) {
        if (depth > 18 || view == null) {
            return null;
        }
        if (view instanceof TextView) {
            CharSequence t = ((TextView) view).getText();
            if (t != null && t.toString().trim().equals(text)) {
                // 文字本身常常不可点，真正响应点击的是它的父容器。
                View parent = view.getParent() instanceof View
                        ? (View) view.getParent() : null;
                if (parent != null && parent.isClickable()) {
                    return parent;
                }
                if (view.isClickable()) {
                    return view;
                }
                return parent != null ? parent : view;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findTabByText(group.getChildAt(i), text, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * 从聊天页的消息列表里读出当前会话 id。
     *
     * 为什么要这么绕：聊天页的 Intent 里根本没有会话 id（实测取不到），
     * 但列表里任意一条消息都带 conversationId。
     * 所以拿第一个可见行的 ViewHolder，反射出 Message，读它的会话 id 就行。
     * 这样无论用户进入哪个会话，都能准确定位当前会话。
     */
    static String convFromChatPage(Activity activity) {
        try {
            if (activity == null || activity.getWindow() == null) {
                return null;
            }
            View decor = activity.getWindow().getDecorView();
            java.util.List<View> recyclers = new java.util.ArrayList<>();
            collectRecyclers(decor, recyclers, 0);
            for (View recycler : recyclers) {
                ViewGroup group = (ViewGroup) recycler;
                for (int i = 0; i < group.getChildCount(); i++) {
                    Object holder = viewHolder(recycler, group.getChildAt(i));
                    if (holder == null) {
                        continue;
                    }
                    Object msg = fieldByName(holder, "Message");
                    if (msg == null) {
                        continue;
                    }
                    String conv = readString(msg, "getConversationId");
                    if (conv != null && conv.matches("^\\d{10,25}$")) {
                        return conv;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 从 View 的 Context 里取出宿主 Activity。 */
    private static Activity activityOf(View view) {
        if (view == null) {
            return null;
        }
        Context ctx = view.getContext();
        while (ctx instanceof android.content.ContextWrapper) {
            if (ctx instanceof Activity) {
                return (Activity) ctx;
            }
            ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
        }
        return ctx instanceof Activity ? (Activity) ctx : null;
    }

    private static String collectText(View view, int depth, StringBuilder sb) {
        if (depth > 6 || view == null || sb.length() > 200) {
            return sb.toString();
        }
        if (view instanceof TextView) {
            CharSequence t = ((TextView) view).getText();
            if (t != null) {
                sb.append(t).append('|');
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectText(group.getChildAt(i), depth + 1, sb);
            }
        }
        return sb.toString();
    }

    // ---------------- 2. 悬浮发送条 ----------------

    private static void attachChip(Activity activity) {
        String content = pendingContent;
        if (content == null || activity == null || activity.isFinishing()) {
            return;
        }
        try {
            if (activity.getWindow() == null) {
                return;
            }
            // 会话 id 优先从页面 Intent 取；取不到就退回「原语音所在的会话」。
            // 实测聊天页的 Intent 里没有会话 id，之前因此直接 return，
            // 表现就是点了转发什么都不出现、看不到发送入口。
            String convId = conversationIdOf(activity);
            if (convId == null) {
                convId = convFromChatPage(activity);
            }
            if (convId == null) {
                convId = pendingConv;
            }
            if (convId == null) {
                Logs.add("语音转发：拿不到会话 id，无法挂发送条");
                return;
            }
            Logs.add("语音转发：准备挂发送条 conv=" + convId);
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) {
                return;
            }
            if (chip != null && chip.getParent() == decor) {
                return;
            }
            removeChip();
            TextView view = new TextView(activity);
            view.setText("转发语音到当前会话");
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            view.setTextColor(Color.WHITE);
            view.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFFFE2C55);
            bg.setCornerRadius(999f);
            view.setBackground(bg);
            view.setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 10));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(activity, 96);
            view.setOnClickListener(v -> sendTo(activity, v));
            ((ViewGroup) decor).addView(view, lp);
            chip = view;
        } catch (Throwable t) {
            Logs.error("语音转发：挂发送条失败 " + t.getClass().getSimpleName());
        }
    }

    private static void removeChip() {
        TextView view = chip;
        chip = null;
        if (view == null) {
            return;
        }
        try {
            ViewGroup parent = view.getParent() instanceof ViewGroup
                    ? (ViewGroup) view.getParent() : null;
            if (parent != null) {
                parent.removeView(view);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    // ---------------- 3. 发送 ----------------

    private static void sendTo(Activity activity, View from) {
        String conversationId = conversationIdOf(activity);
        if (conversationId == null) {
            conversationId = convFromChatPage(activity);
        }
        if (conversationId == null) {
            conversationId = pendingConv;
        }
        if (conversationId == null) {
            Toast.makeText(activity, "没认出当前会话，换个会话再试", Toast.LENGTH_SHORT).show();
            return;
        }
        sendToConversation(activity, conversationId);
    }

    /**
     * 把当前暂存的语音发到指定会话。
     *
     * 供选择器直接调用：选完就发，不用再走"进会话点顶部条"那一步。
     */
    static boolean sendToConversation(Activity activity, String conversationId) {
        String content = pendingContent;
        int type = pendingType;
        if (content == null) {
            Toast.makeText(activity, "没有待转发的语音", Toast.LENGTH_SHORT).show();
            return false;
        }
        if (conversationId == null) {
            Toast.makeText(activity, "会话 id 为空", Toast.LENGTH_SHORT).show();
            return false;
        }
        try {
            ClassLoader cl = activity.getClassLoader();
            Class<?> serviceCls = Class.forName(CLS_MESSAGE_SERVICE, false, cl);
            Class<?> managerCls = Class.forName(CLS_SERVICE_MANAGER, false, cl);
            Object manager = managerCls.getMethod("get").invoke(null);
            Object service = manager.getClass()
                    .getMethod("getService", Class.class).invoke(manager, serviceCls);
            if (service == null) {
                Toast.makeText(activity, "拿不到发送服务", Toast.LENGTH_SHORT).show();
                return false;
            }
            // 优先走「按内容直接发」的重载：
            // 原消息不是 Parcelable（实测），克隆不了；新建空 Message 字段不全，
            // 服务端多半静默拒收。而按内容发只需要 (类型, 会话, 内容 JSON)，
            // 内容就是原语音那段 content，音频资源可直接复用。
            boolean sent = sendByContent(service, type, conversationId, content);
            if (!sent) {
                Object message = buildMessage(cl, type, conversationId, content);
                if (message == null) {
                    Toast.makeText(activity, "构造消息失败", Toast.LENGTH_SHORT).show();
                    return false;
                }
                Method send = serviceCls.getMethod("sendMessage",
                        Class.forName(CLS_MESSAGE, false, cl));
                send.setAccessible(true);
                send.invoke(service, message);
            }
            Logs.add("语音转发：已发送到 " + conversationId);
            pendingContent = null;
            pendingType = -1;
            removeChip();
            Toast.makeText(activity, "已发送", Toast.LENGTH_SHORT).show();
            return true;
        } catch (Throwable t) {
            Logs.error("语音转发：发送失败 " + t);
            Toast.makeText(activity, "发送失败：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /**
     * 调「按内容发消息」的那个重载。
     *
     * IImMessageService 里有多个同名重载，参数顺序不可见，
     * 所以不写死签名：按「7 个参数 + 第 1 个是 int + 第 2 个是 String」挑出来，
     * 再按参数类型逐个填值，填不了就放弃并记日志。
     */
    /**
     * 保存语音到本地。
     *
     * 抖音的语音资源是 mpeg 容器，但里面可能是 mp3，也可能是 opus/aac。
     * 直接改后缀成 .mp3 只会得到一个放不出来的假文件，
     * 所以下载完先读文件头判断真实编码，再决定后缀。
     */
    /** 后台线程里弹提示：Toast 必须在有 Looper 的线程上，统一从这里走。 */
    private static void toastOn(Activity activity, String message) {
        if (activity == null) {
            return;
        }
        activity.runOnUiThread(() -> {
            try {
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        });
    }

    static void saveVoice(Activity activity, String content) {
        // 取数要做三件重活：读自己的缓存、递归扫抖音的 cache/files 目录找最近写入的音频、
        // 再把结果写进相册。早期这些全跑在点击回调里（主线程），
        // 抖音缓存目录动辄几十万文件，深度递归 + 排序足够把输入事件拖到 ANR。
        // 现在整段丢到后台线程，主线程只负责弹提示。
        final Activity host = activity;
        final String body = content;
        new Thread(() -> {
            try {
                saveVoiceTask(host, body);
            } catch (Throwable t) {
                Logs.error("语音保存异常 " + t.getClass().getSimpleName());
                toastOn(host, "保存失败：" + t.getClass().getSimpleName());
            }
        }, "doudi-save-voice").start();
    }

    private static void saveVoiceTask(Activity activity, String content) {
        java.util.List<String> urls = audioUrls(content);
        if (urls.isEmpty()) {
            toastOn(activity, "没能解析出音频地址");
            return;
        }
        String first = urls.get(0);
        Logs.add("语音保存：候选 " + urls.size() + " 个，首个长度=" + first.length()
                + " 带签名=" + (first.contains("x-expires") || first.contains("signature")
                || first.contains("X-Amz") || first.contains("?")));
        Logs.add("语音保存：URL=" + (first.length() > 260
                ? first.substring(0, 260) + "..."
                : first));
        // 第一优先：播放时截获的那份字节（一定是最新的，且不用再请求）。
        String wantKey = audioKey(content);
        if (wantKey != null) {
            byte[] own = readOwnCache(activity, wantKey);
            if (own != null && own.length > 200) {
                String ext0 = sniffExt(own);
                String name0 = "语音_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                        java.util.Locale.US).format(new java.util.Date()) + "." + ext0;
                String path0 = writeToMusic(activity, name0, own, ext0);
                toastOn(activity, path0 != null ? "已保存：" + path0 : "保存失败");
                return;
            }
            byte[] hit;
            synchronized (capturedAudio) {
                hit = capturedAudio.get(wantKey);
            }
            if (hit != null && hit.length > 200) {
                String ext = sniffExt(hit);
                String name = "语音_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                        java.util.Locale.US).format(new java.util.Date()) + "." + ext;
                String path = writeToMusic(activity, name, hit, ext);
                if (path != null) {
                    toastOn(activity, "已保存：" + path);
                    Logs.add("语音保存：来自截获 " + path + " " + hit.length + "B");
                } else {
                    toastOn(activity, "保存失败：写文件被拒");
                }
                return;
            }
        }
        // 其次：从抖音缓存里找现成文件，同样不走网络。
        byte[] cached = readFromAppCache(activity, content);
        if (cached == null) {
            // 按名字没找到（缓存多为哈希名），改按时间找最近写入的音频
            cached = newestAudioBytes(activity);
        }
        if (cached != null && cached.length > 200) {
            String cext = sniffExt(cached);
            String cname = "语音_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                    java.util.Locale.US).format(new java.util.Date()) + "." + cext;
            String cpath = writeToMusic(activity, cname, cached, cext);
            if (cpath != null) {
                toastOn(activity, "已保存：" + cpath);
                Logs.add("语音保存：来自缓存 " + cpath + " " + cached.length + "B");
            } else {
                toastOn(activity, "保存失败：写文件被拒");
            }
            return;
        }
        toastOn(activity, "正在保存…");
        new Thread(() -> {
            byte[] data = null;
            int lastCode = -1;
            // 探针结论：6 种请求头组合全部 403，说明签名绑定的是 App 内部的
            // 会话凭据，跟 UA/Referer 无关。这里不再重复试探，省掉 6 次无用请求。
            String[] good = null;
            // 逐个试：CDN 给多个备用地址，其中一个过期不代表全过期。
            for (String url : urls) {
                try {
                    java.net.HttpURLConnection conn =
                            (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(20000);
                    // 用探针命中的组合；没命中就退回 chrome
                    String ua = good != null && good[1] != null
                            ? good[1] : "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36";
                    conn.setRequestProperty("User-Agent", ua);
                    if (good != null && good[2] != null) {
                        conn.setRequestProperty("Referer", good[2]);
                    } else if (good == null) {
                        conn.setRequestProperty("Referer", "https://www.douyin.com/");
                    }
                    conn.setInstanceFollowRedirects(true);
                    int code = conn.getResponseCode();
                    lastCode = code;
                    Logs.add("语音保存：HTTP " + code + " " + url.substring(0,
                            Math.min(60, url.length())));
                    if (code != 200) {
                        continue;
                    }
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    java.io.InputStream in = conn.getInputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                        if (bos.size() > 24 * 1024 * 1024) {
                            break;
                        }
                    }
                    in.close();
                    data = bos.toByteArray();
                    if (data.length > 200) {
                        break;
                    }
                } catch (Throwable t) {
                    Logs.error("语音保存：下载异常 " + t.getClass().getSimpleName());
                }
            }
            if (data == null || data.length < 200) {
                final int code = lastCode;
                activity.runOnUiThread(() -> {
                    // 403 基本都是签名过期。不要只说"失败"，
                    // 直接告诉用户怎么办：先播放一下，让抖音重新签名。
                    // 403 = 这条语音的下载链接已经过期。
                    // 抖音的语音链接是短期有效的，过期后无法再取到（签发接口不对外），
                    // 所以提示要说清楚"新语音可以"，别让用户以为功能坏了。
                    String msg = code == 403
                            ? "这条语音的链接已过期，无法保存（新收到的语音可以正常保存）"
                            : "下载失败（HTTP " + code + "）";
                    toastOn(activity, msg);
                    Logs.add("语音保存：失败 HTTP=" + code);
                });
                return;
            }
            String ext = sniffExt(data);
            String name = "语音_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                    java.util.Locale.US).format(new java.util.Date()) + "." + ext;
            String saved = writeToMusic(activity, name, data, ext);
            final String path = saved;
            final int size = data.length;
            activity.runOnUiThread(() -> {
                if (path == null) {
                    toastOn(activity, "保存失败");
                } else {
                    toastOn(activity, "已保存：" + path + "（" + (size / 1024) + "KB）");
                    Logs.add("语音保存：成功 " + path + " " + size + "B ext=" + ext);
                }
            });
        }, "doudi-save-voice").start();
    }

    // ==================== 会话表情包保存 ====================

    /**
     * 这条消息是不是语音。
     *
     * <p>实测语音消息 {@code getMsgType()==17}，content 里带着
     * {@code douyin-user-audio-file/...}。两个判据任一命中就算语音 ——
     * 只看 content 的 "audio" 字样不够，有的版本 content 被裁剪过。
     */
    private static boolean isVoiceMessage(Object message) {
        if (readInt(message, "getMsgType") == 17) {
            return true;
        }
        String content = readString(message, "getContent");
        return content != null && (content.contains("douyin-user-audio")
                || content.contains("\"audio\""));
    }

    /**
     * 这条消息里有没有可以存下来的图片（表情包 / 贴纸 / 普通图片）。
     *
     * <p>为什么不能只认 {@code aweType=507}：抖音的表情、表情包、图片
     * 是三套完全不同的 content 结构，507 只覆盖其中一部分；
     * 图片消息被漏掉后会掉进语音分支 —— 用户看到的就是「明明是图片，
     * 点保存却按语音处理」。这里先按「图片/表情类型或图片专用字段」确认身份，
     * 再确认真的能挖出图片地址，两个条件都成立才给入口。
     */
    private static boolean hasSaveableImage(Object message) {
        String content = readString(message, "getContent");
        if (content == null || content.length() < 12) {
            return false;
        }
        int type = readInt(message, "getMsgType");
        boolean imageType = type == 5 || type == 7 || type == 507;
        try {
            org.json.JSONObject root = new org.json.JSONObject(content);
            if (root.optLong("aweType", 0L) == 507L
                    || root.has("sticker_type") || root.has("sticker_id")
                    || root.has("emoji_type") || root.has("static_url_list")
                    || root.has("url_list")) {
                imageType = true;
            }
        } catch (Throwable ignored) {
            // 解析不了就只靠类型判据，下面还会再确认有没有图片地址。
        }
        // 字段名兜底：版本升级后结构可能变，只要出现表情相关关键字就认。
        if (!imageType && (content.contains("\"sticker") || content.contains("\"emoji"))) {
            imageType = true;
        }
        return imageType && !stickerUrls(content).isEmpty();
    }

    /**
     * 把表情存成图片：保留原始格式（gif / webp 动图不转码，转了就不动了），
     * 落 {@code Pictures/DouDi}，走 MediaStore 让相册立即可见、能直接再发出去。
     */
    private static void saveSticker(Activity activity, String content) {
        List<String> urls = stickerUrls(content);
        if (urls.isEmpty()) {
            toastOn(activity, "这条表情取不到图片地址（内置小表情无法保存）");
            String raw = content == null ? "null" : content;
            Logs.add("表情保存：没有可用地址 len=" + raw.length()
                    + " content=" + (raw.length() > 300 ? raw.substring(0, 300) + "…" : raw));
            return;
        }
        Logs.add("表情保存：候选 " + urls.size() + " 个，首个="
                + (urls.get(0).length() > 180 ? urls.get(0).substring(0, 180) + "…" : urls.get(0)));
        toastOn(activity, "正在保存表情…");
        new Thread(() -> {
            byte[] data = null;
            String hitUrl = null;
            int lastCode = -1;
            for (String url : urls) {
                try {
                    java.net.HttpURLConnection conn =
                            (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(20000);
                    conn.setRequestProperty("User-Agent",
                            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36");
                    conn.setRequestProperty("Referer", "https://www.douyin.com/");
                    conn.setInstanceFollowRedirects(true);
                    int code = conn.getResponseCode();
                    lastCode = code;
                    if (code != 200) {
                        continue;
                    }
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    java.io.InputStream in = conn.getInputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                        if (bos.size() > 16 * 1024 * 1024) {
                            break;
                        }
                    }
                    in.close();
                    data = bos.toByteArray();
                    if (data.length > 100) {
                        hitUrl = url;
                        break;
                    }
                } catch (Throwable t) {
                    Logs.error("表情保存：下载异常 " + t.getClass().getSimpleName());
                }
            }
            if (data == null || data.length < 100) {
                final int code = lastCode;
                activity.runOnUiThread(() -> {
                    toastOn(activity, code == 403
                            ? "这条表情的链接已过期（新发的表情可以正常保存）"
                            : "表情下载失败（HTTP " + code + "）");
                    Logs.add("表情保存：失败 HTTP=" + code);
                });
                return;
            }
            final String ext = sniffImageExt(data, hitUrl);
            final String name = "表情_"
                    + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                    .format(new java.util.Date()) + "." + ext;
            final byte[] bytes = data;
            final String path = writeImage(activity, name, bytes, ext);
            final int size = bytes.length;
            activity.runOnUiThread(() -> {
                if (path == null) {
                    toastOn(activity, "保存失败：写文件被拒");
                } else {
                    toastOn(activity, "已保存到相册：" + path + "（" + (size / 1024) + "KB）");
                    Logs.add("表情保存：成功 " + path + " " + size + "B ext=" + ext);
                }
            });
        }, "doudi-save-sticker").start();
    }

    /**
     * 从表情 content 里挖出图片地址。
     *
     * <p>不写死字段名：抖音的表情有几套结构（普通贴纸 / 表情包 / 收藏表情），
     * 字段名还随版本变。这里递归扫所有 key 名含 {@code url} 的字符串，
     * 再按「动图优先」排序 —— 同一份 content 里通常既有静态 png 又有动态 webp，
     * 用户要的是会动的那个。
     */
    private static List<String> stickerUrls(String content) {
        List<String> found = new ArrayList<>();
        if (content == null) {
            return found;
        }
        try {
            collectUrls(new org.json.JSONObject(content), found, 0);
        } catch (Throwable ignored) {
        }
        if (found.isEmpty()) {
            // content 不是合法 JSON 时，直接把里面所有图片地址捞出来。
            try {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("https?://[^\"\\\\s]+").matcher(content);
                while (m.find()) {
                    String url = m.group().replace("\\/", "/");
                    if (looksLikeImageUrl(url)) {
                        found.add(url);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (found.size() > 1) {
            // 稳定排序：gif > webp > png/jpg，同分保持原顺序（Collections.sort 是稳定排序）。
            // 不用 List#sort：它是 Java 8 的接口默认方法，低版本系统上不一定有。
            java.util.Collections.sort(found, (a, b) ->
                    Integer.compare(animScore(b), animScore(a)));
        }
        // 去重但保持顺序
        List<String> out = new ArrayList<>();
        for (String url : found) {
            if (!out.contains(url)) {
                out.add(url);
            }
        }
        return out;
    }

    private static void collectUrls(Object node, List<String> out, int depth) {
        if (node == null || depth > 8) {
            return;
        }
        if (node instanceof String) {
            // 数组元素（url_list / static_url_list）在这里命中。
            String text = (String) node;
            if (looksLikeImageUrl(text)) {
                out.add(text.replace("\\/", "/"));
            }
            return;
        }
        if (node instanceof org.json.JSONObject) {
            org.json.JSONObject obj = (org.json.JSONObject) node;
            java.util.Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = obj.opt(key);
                if (value instanceof String) {
                    String text = (String) value;
                    if (looksLikeImageUrl(text) && key.toLowerCase(java.util.Locale.US)
                            .contains("url")) {
                        out.add(text.replace("\\/", "/"));
                    }
                } else {
                    collectUrls(value, out, depth + 1);
                }
            }
        } else if (node instanceof org.json.JSONArray) {
            org.json.JSONArray arr = (org.json.JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                collectUrls(arr.opt(i), out, depth + 1);
            }
        }
    }

    private static boolean looksLikeImageUrl(String url) {
        if (url == null || url.length() < 16) {
            return false;
        }
        if (!url.startsWith("http")) {
            return false;
        }
        String low = url.toLowerCase(java.util.Locale.US);
        return low.contains(".gif") || low.contains(".webp") || low.contains(".png")
                || low.contains(".jpg") || low.contains(".jpeg") || low.contains("image")
                || low.contains("~tplv-");
    }

    /** 会动的排前面。 */
    private static int animScore(String url) {
        String low = url == null ? "" : url.toLowerCase(java.util.Locale.US);
        if (low.contains(".gif")) {
            return 3;
        }
        if (low.contains("webp")) {
            return 2;
        }
        return 1;
    }

    /** 图片格式按文件头判断，其次看 URL 后缀。 */
    private static String sniffImageExt(byte[] b, String url) {
        if (b.length > 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            return "gif";
        }
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "webp";
        }
        // HEIF / HEIC：抖音的表情动图就是这套（ftyp + heic/mif1/msf1 品牌）。
        // 不认它就会被兜底成 webp，存出来的文件扩展名和内容不符，
        // 相册、微信都打不开 —— 这是实测踩到的坑。
        if (b.length > 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
            String brand = new String(b, 8, 4, java.nio.charset.StandardCharsets.US_ASCII)
                    .toLowerCase(java.util.Locale.US);
            if (brand.startsWith("heic") || brand.startsWith("heix")
                    || brand.startsWith("mif1") || brand.startsWith("msf1")
                    || brand.startsWith("hevc")) {
                return "heic";
            }
            if (brand.startsWith("avif")) {
                return "avif";
            }
        }
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "png";
        }
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "jpg";
        }
        String low = url == null ? "" : url.toLowerCase(java.util.Locale.US);
        for (String ext : new String[] {"heic", "heif", "avif", "gif", "webp", "png", "jpg", "jpeg"}) {
            if (low.contains("." + ext) || low.contains("-" + ext + ":")) {
                return "heif".equals(ext) || "heic".equals(ext) ? "heic"
                        : ("jpeg".equals(ext) ? "jpg" : ext);
            }
        }
        return "webp";
    }

    /** 写入系统相册目录（Android 10+ 走 MediaStore，无需任何权限）。 */
    private static String writeImage(Activity activity, String name, byte[] data, String ext) {
        String mime = "gif".equals(ext) ? "image/gif"
                : ("webp".equals(ext) ? "image/webp"
                : ("png".equals(ext) ? "image/png"
                : ("heic".equals(ext) ? "image/heic"
                : ("avif".equals(ext) ? "image/avif" : "image/jpeg"))));
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime);
                v.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_PICTURES + "/DouDi");
                android.net.Uri uri = activity.getContentResolver().insert(
                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    java.io.OutputStream os = activity.getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        os.write(data);
                        os.close();
                        return "Pictures/DouDi/" + name;
                    }
                }
            }
        } catch (Throwable t) {
            Logs.error("表情保存：MediaStore 失败 " + t.getClass().getSimpleName());
        }
        // 兜底：应用专属目录，不需要权限；路径会一起返回给用户。
        try {
            java.io.File dir = new java.io.File(activity.getExternalFilesDir(
                    android.os.Environment.DIRECTORY_PICTURES), "DouDi");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            java.io.File out = new java.io.File(dir, name);
            java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
            fos.write(data);
            fos.close();
            return out.getAbsolutePath();
        } catch (Throwable t) {
            Logs.error("表情保存：写文件失败 " + t.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 表情用的「图片」图标：圆角相框 + 右下角下载箭头。
     *
     * <p>和语音的 {@link SaveIconDrawable} 区分开，不然菜单里两项图标一模一样，
     * 用户分不清点哪个。
     */
    private static final class StickerIconDrawable extends Drawable {
        private final android.graphics.Paint paint;

        StickerIconDrawable(int color) {
            paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setColor(color);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            paint.setStrokeWidth(Math.max(2f, w * 0.085f));
            // 相框
            android.graphics.RectF frame = new android.graphics.RectF(
                    b.left + w * 0.10f, b.top + h * 0.14f,
                    b.right - w * 0.10f, b.bottom - h * 0.14f);
            canvas.drawRoundRect(frame, w * 0.16f, w * 0.16f, paint);
            // 里面的山（图片标志）
            float baseY = frame.bottom - h * 0.10f;
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(frame.left + w * 0.10f, baseY);
            path.lineTo(frame.left + w * 0.34f, baseY - h * 0.22f);
            path.lineTo(frame.left + w * 0.52f, baseY - h * 0.06f);
            path.lineTo(frame.right - w * 0.10f, baseY);
            canvas.drawPath(path, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
            paint.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * 在抖音自己的缓存目录里找这条语音的音频文件。
     *
     * 思路：消息内容里有 "uri":"douyin-user-audio-file/AUE....mpeg"，
     * 抖音播放/预加载时会把音频存成同名（或含同一串 id）的本地文件。
     * 顺着这个 id 去缓存里捞，捞到就直接复制 ——
     * 完全绕开 CDN 签名，也就没有 403。
     */
    private static byte[] readFromAppCache(android.content.Context ctx, String content) {
        String key = audioKey(content);
        if (key == null) {
            Logs.add("语音保存：内容里没有 uri，跳过缓存查找");
            return null;
        }
        java.util.List<java.io.File> roots = new java.util.ArrayList<>();
        try {
            roots.add(ctx.getCacheDir());
            roots.add(ctx.getFilesDir());
            if (ctx.getExternalCacheDir() != null) {
                roots.add(ctx.getExternalCacheDir());
            }
        } catch (Throwable ignored) {
        }
        int[] visited = new int[1];
        for (java.io.File root : roots) {
            java.io.File hit = findFile(root, key, 0, visited);
            if (hit != null && hit.length() > 200) {
                try {
                    byte[] data = new byte[(int) hit.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(hit);
                    int off = 0;
                    while (off < data.length) {
                        int n = in.read(data, off, data.length - off);
                        if (n <= 0) {
                            break;
                        }
                        off += n;
                    }
                    in.close();
                    Logs.add("语音保存：命中缓存 " + hit.getName() + " " + hit.length() + "B"
                            + "（扫描 " + visited[0] + " 个文件）");
                    return data;
                } catch (Throwable t) {
                    Logs.error("语音保存：读缓存失败 " + t.getClass().getSimpleName());
                }
            }
        }
        Logs.add("语音保存：缓存里没找到（扫描 " + visited[0] + " 个文件）");
        return null;
    }

    /**
     * 找「最近几分钟内写入的音频文件」。
     *
     * 覆盖面：抖音缓存音频时用的是哈希名，按 uri 匹配不到；
     * 但你刚播放过，缓存文件一定是刚写进去的。
     * 所以用「修改时间 + 音频后缀」筛，比按名字猜靠谱得多。
     */
    private static byte[] newestAudioBytes(android.content.Context ctx) {
        long since = System.currentTimeMillis() - 20 * 60 * 1000L;   // 20 分钟内
        java.util.List<java.io.File> roots = new java.util.ArrayList<>();
        try {
            roots.add(ctx.getCacheDir());
            if (ctx.getExternalCacheDir() != null) {
                roots.add(ctx.getExternalCacheDir());
            }
        } catch (Throwable ignored) {
        }
        java.io.File best = null;
        int[] visited = new int[1];
        for (java.io.File root : roots) {
            java.io.File hit = scanNewest(root, since, 0, visited, best);
            if (hit != null) {
                best = hit;
            }
        }
        if (best == null || best.length() < 200) {
            Logs.add("语音保存：没有近期的音频缓存（扫描 " + visited[0] + "）");
            return null;
        }
        try {
            byte[] data = new byte[(int) best.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(best);
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n <= 0) {
                    break;
                }
                off += n;
            }
            in.close();
            Logs.add("语音保存：取最近缓存 " + best.getName() + " " + best.length()
                    + "B 距今" + ((System.currentTimeMillis() - best.lastModified()) / 1000) + "s");
            return data;
        } catch (Throwable t) {
            return null;
        }
    }

    private static java.io.File scanNewest(java.io.File dir, long since, int depth,
                                            int[] visited, java.io.File best) {
        if (dir == null || depth > 6 || visited[0] > 30000) {
            return best;
        }
        java.io.File[] children = dir.listFiles();
        if (children == null) {
            return best;
        }
        for (java.io.File f : children) {
            if (visited[0] > 30000) {
                return best;
            }
            if (f.isDirectory()) {
                best = scanNewest(f, since, depth + 1, visited, best);
                continue;
            }
            visited[0]++;
            String name = f.getName().toLowerCase();
            boolean audio = name.endsWith(".mpeg") || name.endsWith(".mp3")
                    || name.endsWith(".aac") || name.endsWith(".ogg")
                    || name.endsWith(".m4a") || name.endsWith(".opus");
            if (!audio || f.length() < 200) {
                continue;
            }
            if (f.lastModified() < since) {
                continue;
            }
            if (best == null || f.lastModified() > best.lastModified()) {
                best = f;
            }
        }
        return best;
    }

    /** 从 content 的 uri 里取出用于匹配缓存的文件名主体。 */
    private static String audioKey(String content) {
        if (content == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"uri\"\\s*:\\s*\"([^\"]+)\"")
                .matcher(content);
        if (!m.find()) {
            return null;
        }
        String uri = m.group(1);
        int slash = uri.lastIndexOf('/');
        String name = slash >= 0 ? uri.substring(slash + 1) : uri;
        int dot = name.lastIndexOf('.');
        if (dot > 6) {
            name = name.substring(0, dot);
        }
        // 太短的关键字会误命中一堆文件。
        return name.length() >= 8 ? name : null;
    }

    /** 深度受限的目录搜索，避免把整个缓存翻一遍。 */
    private static java.io.File findFile(java.io.File dir, String key, int depth, int[] visited) {
        if (dir == null || depth > 6 || visited[0] > 20000) {
            return null;
        }
        java.io.File[] children = dir.listFiles();
        if (children == null) {
            return null;
        }
        for (java.io.File child : children) {
            if (visited[0] > 20000) {
                return null;
            }
            if (child.isDirectory()) {
                java.io.File hit = findFile(child, key, depth + 1, visited);
                if (hit != null) {
                    return hit;
                }
            } else {
                visited[0]++;
                if (child.getName().contains(key)) {
                    return child;
                }
            }
        }
        return null;
    }

    /**
     * 试不同的请求头组合，找出 CDN 接受的那一种。
     *
     * 现象：URL 参数正确、签名没过期，但一律 403。
     * 这类 CDN 常做防盗链，会挑 Referer / UA / Accept 的组合，
     * 某一项不对就直接 403，而且不告诉你为什么。
     * 与其猜，不如把常见组合挨个打一遍，把状态码记下来。
     */
    static String[] probeHeaders(String url) {
        String[][] cases = new String[][]{
                {"okhttp", "okhttp/3.12.13", null},
                {"app-ua", "com.ss.android.ugc.aweme/300000 (Linux; U; Android 14; zh_CN)", null},
                {"app-ua-ref", "com.ss.android.ugc.aweme/300000 (Linux; U; Android 14; zh_CN)",
                        "https://www.douyin.com/"},
                {"chrome", "Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36",
                        "https://www.douyin.com/"},
                {"none", null, null},
                {"lavf", "Lavf/58.29.100", null},
        };
        for (String[] c : cases) {
            try {
                java.net.HttpURLConnection conn =
                        (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                if (c[1] != null) {
                    conn.setRequestProperty("User-Agent", c[1]);
                }
                if (c[2] != null) {
                    conn.setRequestProperty("Referer", c[2]);
                }
                conn.setInstanceFollowRedirects(true);
                int code = conn.getResponseCode();
                Logs.add("请求头测试：" + c[0] + " → " + code);
                if (code == 200 || code == 206) {
                    Logs.add("请求头测试：命中 " + c[0]);
                    conn.disconnect();
                    return c;
                }
                conn.disconnect();
            } catch (Throwable t) {
                Logs.add("请求头测试：" + c[0] + " → " + t.getClass().getSimpleName());
            }
        }
        return null;
    }

    private static final String INDEX_FILE = "voice_index.txt";

    /** 记录一条保存结果，供面板里的「已保存语音」试听。 */
    static void appendIndex(android.content.Context ctx, String playable, String name,
                            String source) {
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), INDEX_FILE);
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            // 第 4 列是来源：chat / comment。两套功能各看各的列表。
            w.write(playable + "|" + name + "|" + System.currentTimeMillis()
                    + "|" + source + "\n");
            w.close();
        } catch (Throwable t) {
            Logs.error("语音索引写入失败 " + t.getClass().getSimpleName());
        }
    }

    /** 读索引，返回 [可播放地址, 文件名, 时间]，最近的在前。 */
    public static java.util.List<String[]> readIndex(android.content.Context ctx) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), INDEX_FILE);
            if (!f.exists()) {
                return out;
            }
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.FileReader(f));
            String line;
            while ((line = r.readLine()) != null) {
                String[] parts = line.split("\\|");
                if (parts.length >= 3) {
                    String source = parts.length >= 4 ? parts[3] : "chat";
                    out.add(0, new String[]{parts[0], parts[1], parts[2], source});
                }
            }
            r.close();
        } catch (Throwable t) {
            Logs.error("语音索引读取失败 " + t.getClass().getSimpleName());
        }
        return out;
    }

    /** 从 content JSON 里取出所有音频地址（CDN 一般给多个备用域名）。 */
    private static java.util.List<String> audioUrls(String content) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (content == null) {
            return out;
        }
        // 注意：CDN 地址后面带 ?x-expires=&x-signature= 这类查询串，
        // 正则必须把它一起吃掉，否则整条 URL 匹配不上，
        // 结果只从 url_list 兜底拿到 1 个（还可能是过期的那个）。
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"(https?://[^\"]+?\\.(?:mp3|mpeg|m4a|aac|ogg|opus)(?:\\?[^\"]*)?)\"")
                .matcher(content);
        while (m.find()) {
            String url = unescapeJson(m.group(1)).replace("\\/", "/");
            if (!out.contains(url)) {
                out.add(url);
            }
        }
        if (out.isEmpty()) {
            m = java.util.regex.Pattern
                    .compile("\"url_list\"\\s*:\\s*\\[\\s*\"([^\"]+)\"")
                    .matcher(content);
            if (m.find()) {
                out.add(unescapeJson(m.group(1)).replace("\\/", "/"));
            }
        }
        return out;
    }

    /** 从 content JSON 里取第一条音频地址。 */
    private static String firstAudioUrl(String content) {
        if (content == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"url_list\"\\s*:\\s*\\[\\s*\"([^\"]+)\"")
                .matcher(content);
        if (m.find()) {
            return m.group(1).replace("\\/", "/");
        }
        m = java.util.regex.Pattern.compile("\"(https?://[^\"]+?\\.(?:mp3|mpeg|m4a|aac|ogg|opus))\"")
                .matcher(content);
        if (m.find()) {
            return m.group(1).replace("\\/", "/");
        }
        return null;
    }

    /** 按文件头判断真实格式，给对应后缀。 */
    private static String sniffExt(byte[] b) {
        if (b.length > 3 && b[0] == 'I' && b[1] == 'D' && b[2] == '3') {
            return "mp3";
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0) {
            return "mp3";           // MPEG 帧同步字，就是 mp3
        }
        if (b.length > 4 && b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S') {
            return "ogg";
        }
        if (b.length > 8 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') {
            return "m4a";
        }
        return "mp3";               // 兜底：多数第三方播放器按内容识别
    }

    /** 写入系统音乐目录（Android 10+ 走 MediaStore，无需权限）。 */
    private static String writeToMusic(Activity activity, String name, byte[] data, String ext) {
        return writeToMusic(activity, name, data, ext, "chat");
    }

    private static String writeToMusic(Activity activity, String name, byte[] data, String ext,
                                       String source) {
        String mime = "mp3".equals(ext) ? "audio/mpeg"
                : ("ogg".equals(ext) ? "audio/ogg" : "audio/mp4");
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, name);
                v.put(android.provider.MediaStore.Audio.Media.MIME_TYPE, mime);
                v.put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_MUSIC + "/DouDi");
                android.net.Uri uri = activity.getContentResolver().insert(
                        android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    java.io.OutputStream os = activity.getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        os.write(data);
                        os.close();
                        // 索引里存 content:// 地址：面板里的试听直接用它播放。
                        appendIndex(activity, uri.toString(), name, source);
                        return "Music/DouDi/" + name;
                    }
                }
            }
        } catch (Throwable t) {
            Logs.error("语音保存：MediaStore 失败 " + t.getClass().getSimpleName());
        }
        // 兜底：应用专属目录，不需要任何权限，路径会一起返回给用户。
        try {
            java.io.File dir = new java.io.File(activity.getExternalFilesDir(
                    android.os.Environment.DIRECTORY_MUSIC), "DouDi");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            java.io.File out = new java.io.File(dir, name);
            java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
            fos.write(data);
            fos.close();
            appendIndex(activity, out.getAbsolutePath(), name, source);
            return out.getAbsolutePath();
        } catch (Throwable t) {
            Logs.error("语音保存：写文件失败 " + t.getClass().getSimpleName());
            return null;
        }
    }

    private static boolean sendByContent(Object service, int type, String conv, String content) {
        for (Method m : service.getClass().getMethods()) {
            if (!m.getName().equals("sendMessage") || m.getParameterCount() != 7) {
                continue;
            }
            Class<?>[] types = m.getParameterTypes();
            if (types[0] != int.class || types[1] != String.class || types[2] != String.class) {
                continue;
            }
            Object[] args = new Object[7];
            args[0] = type;
            args[1] = conv;
            args[2] = content;
            boolean ok = true;
            for (int i = 3; i < 7; i++) {
                Class<?> t = types[i];
                if (t == int.class) {
                    args[i] = 0;
                } else if (t == long.class) {
                    args[i] = 0L;
                } else if (t == boolean.class) {
                    args[i] = false;
                } else if (!t.isPrimitive()) {
                    args[i] = null;
                } else {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                continue;
            }
            try {
                m.setAccessible(true);
                m.invoke(service, args);
                Logs.add("语音转发：已按内容发送 type=" + type + " conv=" + conv);
                return true;
            } catch (Throwable t) {
                Logs.add("语音转发：按内容发送失败 " + t.getClass().getSimpleName());
            }
        }
        return false;
    }

    /**
     * 克隆原消息，改成发往目标会话。
     *
     * 为什么优先克隆而不是新建：
     *   抖音的 Message 有很多必填字段（类型、内容版本、扩展、幂等键等），
     *   自己 new 一个再填几个字段，服务端很可能直接拒收。
     *   先用 Parcel 做一次深拷贝，字段就全了，只改「会话」和「消息标识」。
     */
    private static Object cloneAsNew(Object source, String conversationId) {
        if (source == null) {
            return null;
        }
        // 先确认它真的是 Parcelable。
        // 实测这个版本的 Message 并不是 Parcelable，直接强转会抛
        // ClassCastException，然后只能退回"新建空消息"，那样字段大量缺失，
        // 服务端很可能静默拒收 —— 所以这里必须显式判断，而不是硬转。
        if (!(source instanceof Parcelable)) {
            Logs.add("语音转发：Message 不是 Parcelable，无法克隆");
            return null;
        }
        try {
            Parcel parcel = Parcel.obtain();
            ((Parcelable) source).writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            Field creatorField = source.getClass().getField("CREATOR");
            Object creator = creatorField.get(null);
            Method create = creator.getClass().getMethod("createFromParcel", Parcel.class);
            Object copy = create.invoke(creator, parcel);
            parcel.recycle();
            if (copy == null) {
                return null;
            }
            // 换成目标会话，并把消息标识清掉，让服务端当成一条新消息。
            setIfExists(copy.getClass(), copy, "setConversationId", String.class, conversationId);
            setIfExists(copy.getClass(), copy, "setMsgId", long.class, 0L);
            setIfExists(copy.getClass(), copy, "setServerId", long.class, 0L);
            setIfExists(copy.getClass(), copy, "setUuid", String.class,
                    java.util.UUID.randomUUID().toString());
            Logs.add("语音转发：已克隆原消息");
            return copy;
        } catch (Throwable t) {
            Logs.add("语音转发：克隆失败 " + t.getClass().getSimpleName() + "，改用新建");
            return null;
        }
    }

    /**
     * 构造一条新的语音消息。
     *
     * 思路是「复制原消息，再改会话」：
     *   原消息是 Parcelable，用 Parcel 走一遍就等于深拷贝，
     *   然后把 conversationId 换成目标会话，并清掉 msgId/uuid 让服务端当成新消息。
     * 这样 content（音频资源）原样复用，不需要重新上传语音文件。
     */
    private static Object buildMessage(ClassLoader cl, int type, String conv, String content) {
        try {
            Class<?> cls = Class.forName(CLS_MESSAGE, false, cl);
            Object message = cls.getDeclaredConstructor().newInstance();
            setIfExists(cls, message, "setConversationId", String.class, conv);
            setIfExists(cls, message, "setMsgType", int.class, type);
            setIfExists(cls, message, "setContent", String.class, content);
            setIfExists(cls, message, "setMsgId", long.class, 0L);
            setIfExists(cls, message, "setUuid", String.class,
                    java.util.UUID.randomUUID().toString());
            return message;
        } catch (Throwable t) {
            Logs.error("语音转发：构造消息异常 " + t);
            return null;
        }
    }

    private static void setIfExists(Class<?> cls, Object target, String name,
                                    Class<?> param, Object value) {
        try {
            Method m = cls.getMethod(name, param);
            m.setAccessible(true);
            m.invoke(target, value);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 从当前聊天页 Intent 里取 conversationId。
     *
     * 抖音打开会话时会把会话 id 放进启动参数，键名随版本变，
     * 所以不写死键名：找键名带 conv/session 的字符串值，
     * 或者任何长度像会话 id（15-25 位纯数字）的值。
     */
    private static String conversationIdOf(Activity activity) {
        try {
            Bundle extras = activity.getIntent() == null
                    ? null : activity.getIntent().getExtras();
            if (extras == null) {
                return null;
            }
            String fallback = null;
            for (String key : extras.keySet()) {
                Object value = extras.get(key);
                if (!(value instanceof String)) {
                    continue;
                }
                String s = (String) value;
                if (!s.matches("^\\d{15,25}$")) {
                    continue;
                }
                String lower = key.toLowerCase();
                if (lower.contains("conv") || lower.contains("session")) {
                    return s;
                }
                if (fallback == null) {
                    fallback = s;
                }
            }
            return fallback;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 反射小工具 ----------------

    private static Object messageFromView(View view) {
        // ① Flare 行：这个版本的聊天行是 canvas 自绘的，消息**不在 ViewHolder 的字段里**，
        //    而是挂了一个 Kotlin 的 Function0（getMessageGetter）。长按拿到的气泡 View
        //    自己就挂着它，直接问最快 —— 之前只扫字段，所以永远是「锚点=无」。
        Object viaGetter = messageViaGetter(view, 0);
        if (viaGetter != null) {
            return viaGetter;
        }
        View recycler = findRecycler(view);
        if (recycler == null) {
            return null;
        }
        View item = containingItem(recycler, view);
        if (item == null) {
            item = view;
        }
        Object holder = viewHolder(recycler, item);
        if (holder == null) {
            return null;
        }
        Class<?> target;
        try {
            target = Class.forName(CLS_MESSAGE, false, holder.getClass().getClassLoader());
        } catch (Throwable t) {
            return null;
        }
        Class<?> clazz = holder.getClass();
        while (clazz != null && clazz != Object.class) {
            for (Field field : clazz.getDeclaredFields()) {
                if (!target.isAssignableFrom(field.getType())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(holder);
                    if (value != null) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
            clazz = clazz.getSuperclass();
        }
        // ② 字段里没有，就从 holder 上再问一次「取消息的函数」。
        return messageViaGetter(holder, 0);
    }

    /**
     * 问「取消息的函数」：{@code getMessageGetter()} / {@code getMessageProvider()} / {@code getMessage()}。
     *
     * <p>Flare 的行把 Message 藏在业务对象里，只扫字段永远拿不到 —— 这就是
     * 「识别到长按菜单、但没取到 Message、保存按钮不出现」的根因。
     * 拿到的是 Kotlin 的 {@code Function0}，再 {@code invoke()} 一次才是 Message。
     *
     * @param target View / ViewHolder / 业务对象都行
     */
    private static Object messageViaGetter(Object target, int depth) {
        if (target == null || depth > 2) {
            return null;
        }
        try {
            for (Method m : noArgMethods(target.getClass())) {
                String name = m.getName().toLowerCase(java.util.Locale.ROOT);
                if (!name.contains("messagegetter") && !name.contains("messageprovider")
                        && !name.equals("getmessage")) {
                    continue;
                }
                Object fn;
                try {
                    fn = m.invoke(target);
                } catch (Throwable ignored) {
                    continue;
                }
                Object message = callFunction(fn);
                if (message != null) {
                    return message;
                }
            }
        } catch (Throwable ignored) {
        }
        // 再往业务对象里挖一层：Flare 的 CellInteract 把消息挂在自己身上。
        for (Class<?> type = target.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            for (Field field : declaredFields(type)) {
                if (field.getType().isPrimitive()) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(target);
                    if (value == null) {
                        continue;
                    }
                    String name = value.getClass().getName();
                    if (name.startsWith("java.") || name.startsWith("android.")
                            || name.startsWith("kotlin.")) {
                        continue;
                    }
                    Object found = messageViaGetter(value, depth + 1);
                    if (found != null) {
                        return found;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** 把 {@code Function0} / {@code Supplier} / {@code Callable} 叫一声，取它返回的 Message。 */
    private static Object callFunction(Object fn) {
        if (fn == null) {
            return null;
        }
        for (String name : CALL_NAMES) {
            try {
                Method call = fn.getClass().getMethod(name);
                if (call.getParameterTypes().length != 0) {
                    continue;
                }
                Object value = call.invoke(fn);
                if (value != null && value.getClass().getName().contains("Message")) {
                    return value;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final String[] CALL_NAMES = {"invoke", "get", "call"};

    /** 反射元数据缓存：长按时要对整行对象枚举字段/方法，不缓存的话每次都要复制数组。 */
    private static final java.util.Map<Class<?>, Method[]> GETTERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<Class<?>, Field[]> FIELDS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static Method[] noArgMethods(Class<?> type) {
        Method[] cached = GETTERS.get(type);
        if (cached != null) {
            return cached;
        }
        Method[] all = type.getMethods();
        int size = 0;
        for (Method m : all) {
            if (m.getParameterTypes().length == 0) {
                size++;
            }
        }
        Method[] out = new Method[size];
        int index = 0;
        for (Method m : all) {
            if (m.getParameterTypes().length == 0) {
                out[index++] = m;
            }
        }
        GETTERS.put(type, out);
        return out;
    }

    private static Field[] declaredFields(Class<?> type) {
        Field[] cached = FIELDS.get(type);
        if (cached != null) {
            return cached;
        }
        Field[] out = type.getDeclaredFields();
        FIELDS.put(type, out);
        return out;
    }

    private static View findRecycler(View view) {
        View cur = view;
        for (int i = 0; i < 20 && cur != null; i++) {
            if (cur.getClass().getName().contains("RecyclerView")) {
                return cur;
            }
            ViewGroup parent = cur.getParent() instanceof ViewGroup
                    ? (ViewGroup) cur.getParent() : null;
            if (parent == null) {
                return null;
            }
            cur = parent;
        }
        return null;
    }

    private static View containingItem(View recycler, View child) {
        try {
            Method m = recycler.getClass().getMethod("findContainingItemView", View.class);
            m.setAccessible(true);
            Object r = m.invoke(recycler, child);
            return r instanceof View ? (View) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object viewHolder(View recycler, View item) {
        try {
            Method m = recycler.getClass().getMethod("getChildViewHolder", View.class);
            m.setAccessible(true);
            return m.invoke(recycler, item);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readString(Object target, String methodName) {
        Object v = read(target, methodName);
        return v instanceof String ? (String) v : null;
    }

    private static int readInt(Object target, String methodName) {
        Object v = read(target, methodName);
        return v instanceof Integer ? (Integer) v : -1;
    }

    private static Object read(Object target, String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String describe(Object message) {
        String content = String.valueOf(read(message, "getContent"));
        if (content.length() > 120) {
            content = content.substring(0, 120) + "...";
        }
        return "type=" + read(message, "getMsgType")
                + " conv=" + read(message, "getConversationId")
                + " content=" + content;
    }
}
