package com.doudi.module.hook;

import android.os.SystemClock;

import com.doudi.module.util.Logs;

import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 后台直接发文本消息（不经过输入框、不弹键盘、不切页面）。
 *
 * <h3>为什么不用 IImMessageService</h3>
 * 41.5 正式版上 {@code com.ss.android.ugc.aweme.im.IMInternalProxy} 已经不存在，
 * 退到 {@code ServiceManager.getService(IImMessageService)} 后虽然能按签名找到
 * 9 参的 {@code LJIIJ(...)}，但调下去什么都不发生：没回调、库里没消息、
 * 界面上也看不到 —— 那条门面是给小程序/开放面板用的，参数语义跟私聊发送不是一回事。
 *
 * <h3>现在走宿主聊天页自己那条链（参考 NukeApp-OSS / SparkFlame 的定位思路）</h3>
 * 宿主聊天的文本发送是三步：
 * <pre>
 *   PlatformBaseContent content = TextContent.LJJJJLL(text)   // 文本内容工厂
 *   sender = C0wHB.LIZJ(map)                                 // 新建内容发送器（内含 MessageTask）
 *   sender.LIZIZ(content)                                    // 放内容
 *   task.LIZIZ = "会话ID"                                    // 放会话（群聊就是这么发的）
 *   sender.LJFF(listener)                                    // 发起发送，listener 收回调
 * </pre>
 * 41.5 的混淆名就是上面这几个（X.0wHB / X.0wHA / X.0w4k / X.0vkE）；
 * 名字不可靠，所以先按名字快速试一次并校验形态，对不上再用 DexKit 按结构特征找
 * （「收 PlatformBaseContent 的设置方法 + 内部调用带 MessageSender_sendMessage 日志的方法」
 * 的类就是发送器；参数为 Map 且返回它的静态方法就是工厂）。
 *
 * <p>整个定位只做一次并缓存；失败会重置，下次发送再试。
 */
public final class ImSender {

    private static final String TAG = "DouDi/ImSend";

    /** 发送结果：宿主明确回调成功 */
    public static final int SEND_OK = 1;
    /** 发送失败（明确报错 / 通道不可用） */
    public static final int SEND_FAIL = 0;
    /** 已提交但没等到明确回执（本地可能已插入，不能确定服务端是否收到） */
    public static final int SEND_UNKNOWN = -1;

    private static final String CONTENT_CLASS =
            "com.bytedance.ies.im.core.api.model.PlatformBaseContent";
    private static final String TEXT_CLASS =
            "com.ss.android.ugc.aweme.im.sdk.chat.model.TextContent";
    private static final String CONVERSATION_CLASS = "com.bytedance.im.core.model.Conversation";
    private static final String MESSAGE_CLASS = "com.bytedance.im.core.model.Message";
    private static final String ERROR_CLASS = "com.bytedance.im.core.model.IMError";
    private static final String SEND_LOG = "MessageSender_sendMessage";

    /** 41.5 的混淆名（发送器内部结构会校验），快速路径用；对不上再落到 DexKit 结构查询 */
    private static final String FAST_HOLDER = "X.0wHB";
    private static final String FAST_SENDER = "X.0wHA";
    private static final String FAST_TASK = "X.0w4k";

    private static volatile ClassLoader sLoader;
    private static volatile String sApk = "";
    private static volatile boolean sProbed;
    private static volatile boolean sReady;

    private static volatile Method sTextFactory;     // static (String) -> PlatformBaseContent
    private static volatile Method sCreateSender;   // static (Map) -> sender
    private static volatile Method sSetContent;     // sender.(PlatformBaseContent)
    private static volatile Method sSetConvMethod;  // sender.(String) 兜底设置会话
    private static volatile Method sSendRich;       // sender.(Listener)
    private static volatile Method sSendFire;       // sender.() 无回调发送
    private static volatile Field sTaskField;       // sender 里的 MessageTask 字段
    private static volatile Field sConvField;       // MessageTask 里的会话 ID 字段
    private static volatile Class<?> sListenerType; // 发送回调接口
    private static volatile Class<?> sSenderClass;

    private ImSender() {
    }

    /** 宿主 ClassLoader 与 APK 路径（DexKit 兜底查询要用）。必须在 onPackageReady 时记下来。 */
    public static void setLoader(ClassLoader loader, String apkPath) {
        if (loader != null) {
            sLoader = loader;
        }
        if (apkPath != null && !apkPath.isEmpty()) {
            sApk = apkPath;
        }
    }

    public static void setLoader(ClassLoader loader) {
        setLoader(loader, null);
    }

    /** 兼容旧调用：能提交成功（含未知）就算 true，明确失败才 false。 */
    public static boolean send(String cid, String text) {
        int r = sendDetailed(cid, text);
        return r != SEND_FAIL;
    }

    /**
     * 后台发一条文本消息，并尽量等宿主的发送回调。
     *
     * @return {@link #SEND_OK} / {@link #SEND_FAIL} / {@link #SEND_UNKNOWN}
     */
    public static int sendDetailed(String cid, String text) {
        if (cid == null || cid.isEmpty() || text == null || text.isEmpty()) {
            return SEND_FAIL;
        }
        try {
            if (!sProbed) {
                synchronized (ImSender.class) {
                    if (!sProbed) {
                        sProbed = true;
                        probe();
                    }
                }
            }
            if (!sReady) {
                return SEND_FAIL;
            }
            Object content = sTextFactory.invoke(null, text);
            if (content == null) {
                Logs.add("大肥鱼发送：文本内容工厂返回空");
                return SEND_FAIL;
            }
            Object sender = sCreateSender.invoke(null, new HashMap<String, String>());
            if (sender == null) {
                Logs.add("大肥鱼发送：内容发送器创建失败");
                return SEND_FAIL;
            }
            sSetContent.invoke(sender, content);
            if (!applyConversation(sender, cid)) {
                return SEND_FAIL;
            }

            if (sSendRich != null && sListenerType != null) {
                SendListener h = new SendListener();
                Object listener = Proxy.newProxyInstance(
                        sListenerType.getClassLoader(),
                        new Class<?>[]{sListenerType}, h);
                sSendRich.invoke(sender, listener);
                return h.await(2_800L);
            }
            if (sSendFire != null) {
                sSendFire.invoke(sender);
                Logs.add("大肥鱼发送：已提交（无回调接口）cid=" + shortId(cid));
                return SEND_UNKNOWN;
            }
            Logs.add("大肥鱼发送：发送方法未定位");
            return SEND_FAIL;
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            Logs.add("大肥鱼发送：直发失败 " + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage());
            // 通道可能随宿主热更新/延迟加载失效：重置，下次重探
            sReady = false;
            sProbed = false;
            return SEND_FAIL;
        }
    }

    private static boolean applyConversation(Object sender, String cid) {
        try {
            if (sTaskField != null && sConvField != null) {
                Object task = sTaskField.get(sender);
                if (task != null) {
                    sConvField.set(task, cid);
                    return true;
                }
            }
            if (sSetConvMethod != null) {
                sSetConvMethod.invoke(sender, cid);
                return true;
            }
        } catch (Throwable t) {
            Logs.add("大肥鱼发送：设会话失败 " + t.getClass().getSimpleName());
        }
        return false;
    }

    // ---------------- 定位 ----------------

    private static void probe() {
        sReady = false;
        sTextFactory = null;
        sCreateSender = null;
        sSetContent = null;
        sSetConvMethod = null;
        sSendRich = null;
        sSendFire = null;
        sTaskField = null;
        sConvField = null;
        sListenerType = null;
        sSenderClass = null;
        ClassLoader loader = sLoader != null ? sLoader : ImSender.class.getClassLoader();
        // 1) 文本内容工厂：41.5 是 TextContent.LJJJJLL(String)
        if (!resolveTextFactory(loader)) {
            Logs.add("大肥鱼发送：找不到 TextContent 文本工厂");
            return;
        }
        // 2) 快速路径：41.5 的混淆名
        String senderName = null;
        Method create = null;
        try {
            Class<?> holder = Class.forName(FAST_HOLDER, false, loader);
            Class<?> senderCls = Class.forName(FAST_SENDER, false, loader);
            for (Method m : holder.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == Map.class
                        && m.getReturnType() == senderCls) {
                    create = m;
                    break;
                }
            }
            if (create != null) {
                senderName = senderCls.getName();
            }
        } catch (Throwable ignored) {
            // 版本变了，落到 DexKit
        }
        // 3) DexKit 结构查询兜底
        if (create == null && !sApk.isEmpty()) {
            try {
                senderName = findSenderClassByDex(senderName);
                if (senderName != null) {
                    MethodDataList list = DexKit.findMethod(sApk, new FindMethod()
                            .matcher(new MethodMatcher()
                                    .modifiers(Modifier.STATIC)
                                    .returnType(senderName)
                                    .paramTypes("java.util.Map")));
                    MethodData md = firstMethod(list);
                    if (md != null) {
                        create = toMethod(loader, md);
                    }
                }
            } catch (Throwable t) {
                Logs.add("大肥鱼发送：DexKit 定位异常 " + t.getClass().getSimpleName());
            }
        }
        if (create == null || senderName == null) {
            Logs.add("大肥鱼发送：找不到内容发送器（快速路径与 DexKit 均未命中）");
            return;
        }
        try {
            create.setAccessible(true);
            Class<?> senderCls = create.getReturnType();
            sCreateSender = create;
            sSenderClass = senderCls;
            bindSenderMembers(loader, senderCls);
            if (sSetContent == null || (sTaskField == null && sSetConvMethod == null)) {
                Logs.add("大肥鱼发送：发送器成员不完整 setContent=" + (sSetContent != null)
                        + " task=" + (sTaskField != null) + " conv=" + (sConvField != null)
                        + " sendRich=" + (sSendRich != null) + " sendFire=" + (sSendFire != null));
                return;
            }
            sReady = true;
            Logs.add("大肥鱼发送：已定位发送器 " + senderCls.getName()
                    + " 内容=" + sSetContent.getName()
                    + " 会话=" + (sTaskField != null ? "字段" : "方法")
                    + " 发送=" + (sSendRich != null ? "带回调" : "无回调")
                    + (sListenerType != null ? " 回调接口=" + sListenerType.getName() : ""));
            dumpSenderShape(senderCls);
        } catch (Throwable t) {
            Logs.add("大肥鱼发送：绑定发送器失败 " + t.getClass().getSimpleName());
        }
    }

    private static boolean resolveTextFactory(ClassLoader loader) {
        try {
            Class<?> tc = Class.forName(TEXT_CLASS, false, loader);
            Class<?> base = Class.forName(CONTENT_CLASS, false, loader);
            for (Method m : tc.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == String.class
                        && base.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    sTextFactory = m;
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        // 类名变了就按结构查：TextContent 的名字是 SDK 的，一般在
        if (!sApk.isEmpty()) {
            try {
                MethodDataList list = DexKit.findMethod(sApk, new FindMethod()
                        .matcher(new MethodMatcher()
                                .declaredClass(TEXT_CLASS)
                                .modifiers(Modifier.STATIC)
                                .paramTypes("java.lang.String")
                                .returnType(TEXT_CLASS)));
                MethodData md = firstMethod(list);
                if (md != null) {
                    Method m = toMethod(loader, md);
                    if (m != null) {
                        m.setAccessible(true);
                        sTextFactory = m;
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /**
     * 按结构找内容发送器类：
     * 有「收 PlatformBaseContent 的实例方法」+「调用带 MessageSender_sendMessage 日志方法的方法」。
     */
    private static String findSenderClassByDex(String ignored) {
        try {
            ClassDataList list = DexKit.findClass(sApk, new FindClass()
                    .matcher(new ClassMatcher()
                            .methods(new MethodsMatcher()
                                    .add(new MethodMatcher()
                                            .paramTypes(CONTENT_CLASS))
                                    .add(new MethodMatcher()
                                            .returnType("void")
                                            .invokeMethods(new MethodsMatcher()
                                                    .add(new MethodMatcher()
                                                            .usingEqStrings(SEND_LOG)))))));
            ClassData cd = firstClass(list);
            if (cd != null) {
                Logs.add("大肥鱼发送：DexKit 命中发送器 " + cd.getName());
                return cd.getName();
            }
        } catch (Throwable t) {
            Logs.add("大肥鱼发送：DexKit 查发送器失败 " + t.getClass().getSimpleName());
        }
        return null;
    }

    private static void bindSenderMembers(ClassLoader loader, Class<?> senderCls) {
        Class<?> contentCls = null;
        try {
            contentCls = Class.forName(CONTENT_CLASS, false, loader);
        } catch (Throwable ignored) {
        }
        Class<?> convCls = null;
        Class<?> msgCls = null;
        Class<?> errCls = null;
        try {
            convCls = Class.forName(CONVERSATION_CLASS, false, loader);
            msgCls = Class.forName(MESSAGE_CLASS, false, loader);
            errCls = Class.forName(ERROR_CLASS, false, loader);
        } catch (Throwable ignored) {
        }
        for (Method m : senderCls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length == 1 && m.getReturnType() == senderCls) {
                if (contentCls != null && ps[0].isAssignableFrom(contentCls)) {
                    sSetContent = m;
                } else if (ps[0] == String.class) {
                    // LJI(String)：宿主自己的设会话方法（内部会做一次会话 ID 规范化）
                    sSetConvMethod = m;
                }
            } else if (ps.length == 1 && ps[0].isInterface()) {
                if (m.getReturnType() == void.class) {
                    if (isRichListener(ps[0], convCls, msgCls, errCls)) {
                        sSendRich = m;
                        sListenerType = ps[0];
                    } else if (sSendFire == null) {
                        // 可能是单参数简单回调（C0vkB），先记着当无回调发送用不了
                    }
                }
            } else if (ps.length == 0 && m.getReturnType() == void.class) {
                sSendFire = m;
            }
        }
        if (sSetContent != null) {
            sSetContent.setAccessible(true);
        }
        if (sSetConvMethod != null) {
            sSetConvMethod.setAccessible(true);
        }
        if (sSendRich != null) {
            sSendRich.setAccessible(true);
        }
        if (sSendFire != null) {
            sSendFire.setAccessible(true);
        }
        // MessageTask：sender 里唯一的非基本类型字段（或按 41.5 的名字）
        Field task = null;
        try {
            Class<?> fastTask = Class.forName(FAST_TASK, false, loader);
            for (Field f : senderCls.getDeclaredFields()) {
                if (f.getType() == fastTask) {
                    task = f;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        if (task == null) {
            for (Field f : senderCls.getDeclaredFields()) {
                if (!f.getType().isPrimitive() && f.getType() != String.class
                        && !Modifier.isStatic(f.getModifiers())) {
                    task = f;
                    break;
                }
            }
        }
        if (task == null) {
            return;
        }
        task.setAccessible(true);
        sTaskField = task;
        // 会话 ID：任务里的第一个 String 实例字段（41.5 是 LIZIZ）
        Field conv = null;
        for (Field f : task.getType().getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                conv = f;
                break;
            }
        }
        if (conv != null) {
            conv.setAccessible(true);
            sConvField = conv;
        }
    }

    /** 回调接口是否有 (Conversation, Message, IMError) 三参方法（富回调）：LIZ/LIZJ/LIZLLL/LJFF。 */
    private static boolean isRichListener(Class<?> iface, Class<?> convCls, Class<?> msgCls,
                                          Class<?> errCls) {
        if (convCls == null || msgCls == null || errCls == null) {
            return false;
        }
        for (Method m : iface.getMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length == 3 && ps[0] == convCls && ps[1] == msgCls && ps[2] == errCls) {
                return true;
            }
        }
        return false;
    }

    private static Method toMethod(ClassLoader loader, MethodData md) {
        try {
            Class<?> owner = Class.forName(md.getDeclaredClassName(), false, loader);
            for (Method m : owner.getDeclaredMethods()) {
                if (m.getName().equals(md.getMethodName())
                        && m.getParameterCount() == md.getParamCount()) {
                    m.setAccessible(true);
                    return m;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ClassData firstClass(ClassDataList list) {
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    private static MethodData firstMethod(MethodDataList list) {
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    private static void dumpSenderShape(Class<?> senderCls) {
        try {
            StringBuilder sb = new StringBuilder();
            for (Method m : senderCls.getDeclaredMethods()) {
                if (sb.length() > 500) {
                    break;
                }
                sb.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
            }
            Logs.add("大肥鱼发送：发送器方法=" + sb);
        } catch (Throwable ignored) {
        }
    }

    private static String shortId(String cid) {
        if (cid == null) {
            return "";
        }
        return cid.length() <= 10 ? cid : cid.substring(0, 6) + "…" + cid.substring(cid.length() - 4);
    }

    // ---------------- 回调 ----------------

    /**
     * 发送回调代理。41.5 的接口（C0vkE）方法：
     * <ul>
     *   <li>(Conversation, Message) ×2：先 onSendStart（本地已插入），后 onSendSuccess（服务端确认）</li>
     *   <li>(Conversation, Message, IMError)：失败</li>
     *   <li>(Conversation, List, Map)：批量结果（Map 有内容即失败）</li>
     * </ul>
     * 这里不依赖混淆名，只按参数形态区分，并把每次回调完整写进日志。
     */
    private static final class SendListener implements InvocationHandler {
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicBoolean success = new AtomicBoolean(false);
        private final AtomicBoolean failed = new AtomicBoolean(false);
        private volatile String failDetail = "";
        private volatile int twoArgCount;
        private final long startAt = SystemClock.elapsedRealtime();

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("toString".equals(name)) {
                return "DouDiSendListener";
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if ("equals".equals(name)) {
                return proxy == (args == null || args.length == 0 ? null : args[0]);
            }
            try {
                Object[] a = args == null ? new Object[0] : args;
                long dt = SystemClock.elapsedRealtime() - startAt;
                if (a.length == 2 && a[1] != null) {
                    // (Conversation, Message)
                    twoArgCount++;
                    String shape = String.valueOf(a[1]);
                    Logs.add("大肥鱼发送：回调 " + name + " +" + dt + "ms msg="
                            + (shape.length() > 150 ? shape.substring(0, 150) : shape));
                    // 第二次两参回调（或带服务端确认标记的）才算成功；第一次多半是 onSendStart
                    if (twoArgCount >= 2) {
                        success.set(true);
                        done.countDown();
                    }
                } else if (a.length == 3) {
                    Object a2 = a[2];
                    if (a2 instanceof Map) {
                        boolean hasErr = !((Map<?, ?>) a2).isEmpty();
                        Logs.add("大肥鱼发送：回调 " + name + " +" + dt + "ms map="
                                + brief(a2, 120) + " list=" + brief(a[1], 80));
                        if (hasErr) {
                            failed.set(true);
                            failDetail = "map=" + brief(a2, 120);
                            done.countDown();
                        } else if (a[1] != null) {
                            success.set(true);
                            done.countDown();
                        }
                    } else if (a2 != null) {
                        failDetail = brief(a2, 160);
                        Logs.add("大肥鱼发送：回调 " + name + " +" + dt + "ms 失败=" + failDetail);
                        failed.set(true);
                        done.countDown();
                    } else if (a[1] != null) {
                        success.set(true);
                        done.countDown();
                    }
                } else {
                    Logs.add("大肥鱼发送：回调 " + name + " +" + dt + "ms 参数=" + a.length);
                }
            } catch (Throwable t) {
                Logs.add("大肥鱼发送：回调处理异常 " + t.getClass().getSimpleName());
            }
            return null;
        }

        int await(long timeoutMs) {
            try {
                done.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (failed.get()) {
                Logs.add("大肥鱼发送：宿主回调失败 " + failDetail);
                return SEND_FAIL;
            }
            if (success.get()) {
                Logs.add("大肥鱼发送：宿主回调成功");
                return SEND_OK;
            }
            Logs.add("大肥鱼发送：已提交，等待回执超时（2 参回调 " + twoArgCount + " 次）");
            return SEND_UNKNOWN;
        }
    }

    private static String brief(Object value, int max) {
        if (value == null) {
            return "空";
        }
        String text = String.valueOf(value);
        return text.length() > max ? text.substring(0, max) + "…" : text;
    }
}
