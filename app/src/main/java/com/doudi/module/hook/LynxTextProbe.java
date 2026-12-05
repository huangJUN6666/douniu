package com.doudi.module.hook;

import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Lynx 文本节点探针。
 *
 * 为什么需要它：钱包页的「总资产 0.00」既不经过 TextView#setText，
 * 也不经过 Canvas#drawText / RecordingCanvas#drawText
 * （实测 4/4 挂接成功、0 命中、0 采样），说明这串数字是 Lynx 的 native
 * 渲染层（Textra）直接画到 GPU 上的，Java 绘制链路完全够不着。
 *
 * 唯一还能拿到手的，是 Lynx 在 Java 侧留下的 UI 对象：
 *   UIText#updateExtraData(Object)   ← 每次文本布局完成都会走这里
 * 从这个对象可以反射读到：
 *   getOriginText()    文字内容（"0.00"）
 *   getOriginLeft/Top  相对 LynxView 的位置
 *   getWidth/Height    尺寸
 * 拿到「文字 + 位置」两样东西，就能在页面上盖一层自绘的伪金额。
 *
 * 本探针只负责验证这条链路通不通，并把节点缓存下来给 overlay 用。
 */
public final class LynxTextProbe {

    private static final String TAG = "DouDi/LynxText";

    /** 抖音里 Lynx 文本节点的类名（实测存在，见签名 dump）。 */
    private static final String UITEXT_CLASS = "com.lynx.tasm.behavior.ui.text.UIText";

    /** 文本节点里承载文字的 View 的实现类（Lynx 内部用它做 textra 渲染）。 */
    private static final String ANDROID_TEXT_CLASS = "com.lynx.tasm.behavior.ui.text.AndroidText";

    /**
     * 缓存「文字像金额」的节点，供 overlay 每帧读实时坐标。
     * 用弱引用，避免把整棵 Lynx 树钉死在内存里。
     */
    private static final List<WeakReference<Object>> MONEY_NODES = new CopyOnWriteArrayList<>();

    /** 已经打过日志的「节点签名 + 文字」，避免同一节点刷屏。 */
    private static final Set<String> SEEN = Collections.newSetFromMap(new ConcurrentHashMap<>());

    /**
     * 所有页面上的 Lynx 文本节点（按 sign 去重）。
     *
     * <p>钱包页的金额节点只是其中一小部分用途。极速版的「赚钱任务」页整页都是
     * Lynx 渲染的，View 树里一个 TextView 都没有，按钮点不到 —— 只能从这里的
     * 节点反查「文字 + 坐标」再模拟点击。
     */
    private static final java.util.Map<String, WeakReference<Object>> NODES =
            new ConcurrentHashMap<>();

    /** 节点上限，防止长时间运行把整棵树钉在内存里。 */
    private static final int NODE_LIMIT = 400;

    private static volatile boolean installed = false;

    private LynxTextProbe() {
    }

    public static List<WeakReference<Object>> moneyNodes() {
        return MONEY_NODES;
    }

    /**
     * 按文字找 Lynx 节点（包含匹配）。
     *
     * <p>返回值是 Lynx 的 UIText 对象，坐标靠 {@link #rect(Object)} 读。
     * 只查当前还活着的节点，被回收的自动跳过。
     */
    public static java.util.List<Object> findByText(String keyword) {
        java.util.List<Object> out = new java.util.ArrayList<Object>();
        if (keyword == null || keyword.isEmpty()) {
            return out;
        }
        for (java.util.Map.Entry<String, WeakReference<Object>> e : NODES.entrySet()) {
            Object ui = e.getValue().get();
            if (ui == null) {
                NODES.remove(e.getKey());
                continue;
            }
            Object text = call(ui, "getOriginText");
            if (text instanceof CharSequence && text.toString().contains(keyword)) {
                out.add(ui);
            }
        }
        return out;
    }

    /** 读节点在 LynxView 内的矩形：left, top, width, height。 */
    public static int[] rect(Object ui) {
        return new int[]{
                toInt(call(ui, "getOriginLeft")),
                toInt(call(ui, "getOriginTop")),
                toInt(call(ui, "getWidth")),
                toInt(call(ui, "getHeight")),
        };
    }

    /** 当前缓存里所有节点的文字，用 | 连起来（给页面识别做判据）。 */
    public static String allText() {
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, WeakReference<Object>> e : NODES.entrySet()) {
            Object ui = e.getValue().get();
            if (ui == null) {
                continue;
            }
            Object text = call(ui, "getOriginText");
            if (text instanceof CharSequence) {
                sb.append(text).append('|');
            }
            if (sb.length() > 2000) {
                break;
            }
        }
        return sb.toString();
    }

    /** 一个文本节点的快照：文字 + 相对 LynxView 的矩形。 */
    public static final class Node {
        public final String text;
        public final int left, top, width, height;

        Node(String text, int left, int top, int width, int height) {
            this.text = text;
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
        }

        /** 行中心距，用来判断两个节点是不是同一行。 */
        int centerY() {
            return top + height / 2;
        }
    }

    /**
     * 取一份当前页面所有节点的快照（文字 + 坐标）。
     *
     * <p>金币任务页要靠这个把「任务标题」和右边的「去领取 / 已领取」对上号：
     * 同一行里左边是任务名，右边是按钮文案，按 y 聚类就能还原出一行。
     */
    public static java.util.List<Node> snapshot() {
        java.util.List<Node> out = new java.util.ArrayList<Node>();
        for (java.util.Map.Entry<String, WeakReference<Object>> e : NODES.entrySet()) {
            Object ui = e.getValue().get();
            if (ui == null) {
                continue;
            }
            Object text = call(ui, "getOriginText");
            if (!(text instanceof CharSequence)) {
                continue;
            }
            String value = text.toString().trim();
            if (value.isEmpty()) {
                continue;
            }
            int[] r = rect(ui);
            if (r[2] <= 0 || r[3] <= 0) {
                continue;
            }
            out.add(new Node(value, r[0], r[1], r[2], r[3]));
        }
        return out;
    }

    /** 沿继承链读一个无参方法（给 overlay 复用）。 */
    public static Object call(Object target, String name) {
        if (target == null) {
            return null;
        }
        Class<?> clazz = target.getClass();
        while (clazz != null && clazz != Object.class) {
            try {
                Method method = clazz.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(target);
            } catch (Throwable ignored) {
            }
            clazz = clazz.getSuperclass();
        }
        return null;
    }

    public static void install(XposedModule module, ClassLoader classLoader) {
        if (installed) {
            return;
        }
        installed = true;
        try {
            dumpLynxViewMethods(classLoader);
        } catch (Throwable t) {
            Log.w(TAG, "dump LynxView 方法失败", t);
        }
        try {
            hookUIText(module, classLoader);
        } catch (Throwable t) {
            Log.w(TAG, "hook UIText 失败", t);
        }
        try {
            hookAndroidText(module, classLoader);
        } catch (Throwable t) {
            Log.w(TAG, "hook AndroidText 失败", t);
        }
    }

    // ---------------- 1. 把 LynxView 的方法名全打出来 ----------------

    /**
     * 钱包数据到底走哪个方法进来，之前一直没确定。
     * updateData 三个重载都挂了却没命中，说明走的可能是
     * renderTemplateWithBaseUrl(byte[], TemplateData, String) 这种多参入口 ——
     * 之前只挂单参重载，正好漏掉。这里一次把签名全看清。
     */
    private static void dumpLynxViewMethods(ClassLoader classLoader) {
        Class<?> clazz;
        try {
            clazz = Class.forName("com.lynx.tasm.LynxView", false, classLoader);
        } catch (Throwable t) {
            Log.i("LynxText", "缺类 LynxView");
            return;
        }
        StringBuilder out = new StringBuilder();
        for (Method method : clazz.getDeclaredMethods()) {
            out.append(method.getName()).append('/').append(method.getParameterTypes().length).append(' ');
        }
        String all = out.toString();
        int chunk = 1500;
        for (int i = 0; i < all.length(); i += chunk) {
            Log.i("LynxText", "LynxView 方法[" + (i / chunk) + "] "
                    + all.substring(i, Math.min(all.length(), i + chunk)));
        }
    }

    // ---------------- 2. 挂 UIText ----------------

    private static void hookUIText(XposedModule module, ClassLoader classLoader) {
        Class<?> clazz;
        try {
            clazz = Class.forName(UITEXT_CLASS, false, classLoader);
        } catch (Throwable t) {
            Log.i("LynxText", "缺类 UIText");
            return;
        }
        Method updateExtra = null;
        for (Method method : clazz.getDeclaredMethods()) {
            if (method.getName().equals("updateExtraData")
                    && method.getParameterTypes().length == 1) {
                updateExtra = method;
                break;
            }
        }
        if (updateExtra == null) {
            Log.i("LynxText", "UIText 没有 updateExtraData");
            return;
        }
        try {
            updateExtra.setAccessible(true);
            module.hook(updateExtra).intercept((XposedInterface.Chain chain) -> {
                try {
                    inspect(chain.getThisObject(), chain.getArg(0));
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            });
            Log.i(TAG, "已挂接 UIText#updateExtraData");
        } catch (Throwable t) {
            Log.w(TAG, "挂 UIText#updateExtraData 失败", t);
        }
    }

    /** 处理一次文本布局：读文字 + 读坐标，所有节点都收，金额节点另外存。 */
    private static void inspect(Object ui, Object extra) {
        CharSequence text = (CharSequence) call(ui, "getOriginText");
        String value = text == null ? null : text.toString().trim();
        if (value == null || value.isEmpty() || value.length() > 60) {
            return;
        }
        int left = toInt(call(ui, "getOriginLeft"));
        int top = toInt(call(ui, "getOriginTop"));
        int width = toInt(call(ui, "getWidth"));
        int height = toInt(call(ui, "getHeight"));
        Object sign = call(ui, "getSign");
        String key = String.valueOf(sign);

        // 所有页面的节点都收：极速版任务页整页都是 Lynx，View 树空的，
        // 只能从这里反查按钮。按 sign 去重，同一节点只留一份。
        if (sign != null && NODES.size() < NODE_LIMIT) {
            NODES.put(key, new WeakReference<>(ui));
        }

        String sigKey = key + "|" + value + "|" + left + "," + top + "," + width + "," + height;
        if (!SEEN.add(sigKey)) {
            return;
        }
        Log.i("LynxText", "节点 sign=" + sign + " text=\"" + value + "\""
                + " rect=" + left + "," + top + "," + width + "," + height);

        // 金额节点只为钱包页的资产伪装服务，其它页面不用存
        String page = BalanceMask.currentPage();
        if (BalanceMask.isWalletPage(page) && BalanceMask.looksLikeMoney(value)) {
            MONEY_NODES.add(new WeakReference<>(ui));
            Log.i("LynxText", "★ 金额节点已缓存：\"" + value + "\" @"
                    + left + "," + top + " " + width + "x" + height);
        }
    }

    // ---------------- 3. 挂 AndroidText（备用） ----------------

    /**
     * AndroidText 是 UIText 真正拿来放文字的 View。
     * 如果它其实是个 TextView，那 setText 那条路早就该命中了；没命中说明
     * 它走的是 setTextBundle(TextUpdateBundle) 这类专用入口。
     * 挂一下确认它的真实身份，顺便看能不能直接读到文字。
     */
    private static void hookAndroidText(XposedModule module, ClassLoader classLoader) {
        Class<?> clazz;
        try {
            clazz = Class.forName(ANDROID_TEXT_CLASS, false, classLoader);
        } catch (Throwable t) {
            Log.i("LynxText", "缺类 AndroidText");
            return;
        }
        Log.i("LynxText", "AndroidText 父类=" + clazz.getSuperclass().getName());
        for (Method method : clazz.getDeclaredMethods()) {
            String name = method.getName();
            if (!name.equals("setTextBundle") && !name.equals("setText")) {
                continue;
            }
            final String label = "AndroidText#" + name;
            try {
                method.setAccessible(true);
                final int argCount = method.getParameterTypes().length;
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    if (argCount > 0 && BalanceMask.isWalletPage(BalanceMask.currentPage())) {
                        Object arg = chain.getArg(0);
                        Log.i("LynxText", label + " arg="
                                + (arg == null ? "null" : arg.getClass().getSimpleName()));
                    }
                    return chain.proceed();
                });
                Log.i(TAG, "已挂接 " + label);
            } catch (Throwable t) {
                Log.w(TAG, "挂 " + label + " 失败", t);
            }
        }
    }

    /** 读字段（沿继承链）。 */
    static Object field(Object target, String name) {
        if (target == null) {
            return null;
        }
        Class<?> clazz = target.getClass();
        while (clazz != null && clazz != Object.class) {
            try {
                Field f = clazz.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
            }
            clazz = clazz.getSuperclass();
        }
        return null;
    }

    private static int toInt(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }
}
