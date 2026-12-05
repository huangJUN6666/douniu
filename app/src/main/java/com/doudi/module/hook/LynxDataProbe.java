package com.doudi.module.hook;

import android.util.Log;

import com.doudi.module.util.Logs;

import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Lynx 数据 / 文本探针。
 *
 * 实测结论（这是整个功能之前一直不生效的真正原因）：
 * 钱包页是 Lynx 页面，文字由**硬件加速的 RecordingCanvas** 绘制。
 * RecordingCanvas 继承 BaseRecordingCanvas -> BaseCanvas，drawText / drawTextRun 在
 * BaseCanvas 里是 native 方法，与 android.graphics.Canvas 的同名 Java 方法不是同一条调用链。
 * 所以挂 Canvas#drawText（哪怕 4/4 全部成功）也一条都命中不到 —— 实测 0 命中、0 采样。
 *
 * 既然绘制层拦不住，就往上找「数字是从哪来的」：
 *   A. Lynx 文本节点的 props（LynxText）
 *   B. Lynx 模板数据（TemplateData / updateData / setExtraData）
 *   C. 网络/JSON 层（钱包接口返回的余额字段）
 *
 * 本探针把三条路都挂上，谁先打到就记谁，用来确定最终的拦截点。
 */
public final class LynxDataProbe {

    private static final String TAG = "DouDi/Lynx";

    /** 涉及余额的关键字，用来从海量 JSON 里筛出钱包响应。 */
    private static final String[] MONEY_KEYS = {
            "wallet", "balance", "total", "asset", "amount", "income", "withdraw",
            "零钱", "资产", "收入", "红包",
    };

    /** Lynx 文本节点类（不同版本包名略有差异）。 */
    private static final String[] TEXT_CLASSES = {
            "com.lynx.tasm.behavior.ui.text.LynxText",
            "com.lynx.tasm.behavior.ui.text.UIText",
    };

    /** Lynx 数据入口。 */
    private static final String[] DATA_CLASSES = {
            "com.lynx.tasm.behavior.LynxTemplateData",
            "com.lynx.tasm.TemplateData",
    };

    private static final Set<String> SEEN = new HashSet<>();

    private LynxDataProbe() {
    }

    public static void install(XposedModule module, ClassLoader classLoader) {
        Logs.add("Lynx 探针：install 开始");
        // 先把相关类的方法签名打出来，确定该挂哪个重载。
        // 盲试的代价太高（每次都要重编译 + 装机 + 手点页面），一次看清楚更省事。
        dumpSignatures(classLoader);

        int total = 0;
        for (String name : TEXT_CLASSES) {
            total += hookText(module, classLoader, name);
        }
        for (String name : DATA_CLASSES) {
            total += hookData(module, classLoader, name);
        }
        total += hookLynxView(module, classLoader);
        total += hookJson(module);
        Logs.add("Lynx 探针：共挂接 " + total + " 处");
    }

    /** 把 LynxView / TemplateData / UIText 的「和文字、数据有关」的方法签名全部打出来。 */
    private static void dumpSignatures(ClassLoader classLoader) {
        String[] targets = {
                "com.lynx.tasm.LynxView",
                "com.lynx.tasm.TemplateData",
                "com.lynx.tasm.behavior.LynxTemplateData",
                "com.lynx.tasm.behavior.ui.text.UIText",
                "com.lynx.tasm.behavior.ui.text.LynxText",
        };
        for (String name : targets) {
            Class<?> clazz;
            try {
                clazz = Class.forName(name, false, classLoader);
            } catch (Throwable t) {
                Log.i("LynxDiag", "缺类 " + kill(name));
                continue;
            }
            int dot = name.lastIndexOf('.');
            String simple = dot >= 0 ? name.substring(dot + 1) : name;
            StringBuilder out = new StringBuilder("签名 ").append(simple).append(": ");
            int count = 0;
            for (Method method : clazz.getDeclaredMethods()) {
                String lower = method.getName().toLowerCase(java.util.Locale.ROOT);
                if (!lower.contains("data") && !lower.contains("render")
                        && !lower.contains("text") && !lower.contains("template")
                        && !lower.contains("prop")) {
                    continue;
                }
                out.append(method.getName()).append('(');
                Class<?>[] types = method.getParameterTypes();
                for (int i = 0; i < types.length; i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    out.append(shortType(types[i]));
                }
                out.append(") ");
                if (++count >= 40) {
                    break;
                }
            }
            Log.i("LynxDiag", out.toString());
        }
    }

    private static String shortType(Class<?> type) {
        String name = type.getSimpleName();
        return name.isEmpty() ? type.getName() : name;
    }

    // ---------------- A. Lynx 文本节点 ----------------

    /**
     * LynxText 是 Lynx 里承载文字的 UI 对象，文字内容最终以 props 的形式喂进来。
     * 把 setText / updateProps 这类方法挂上，就能看到「总资产」那串字符的真实内容。
     */
    private static int hookText(XposedModule module, ClassLoader classLoader, String className) {
        Class<?> clazz;
        try {
            clazz = Class.forName(className, false, classLoader);
        } catch (Throwable t) {
            return 0;
        }
        int hooked = 0;
        for (Method method : clazz.getDeclaredMethods()) {
            String name = method.getName();
            if (!name.startsWith("setText") && !name.startsWith("setContent")
                    && !name.startsWith("updateProps")) {
                continue;
            }
            Class<?>[] types = method.getParameterTypes();
            if (types.length != 1 || types[0] != String.class) {
                continue;
            }
            try {
                method.setAccessible(true);
                final String label = clazz.getSimpleName() + "#" + name;
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    Object arg = chain.getArg(0);
                    if (arg instanceof String) {
                        reportText(label, (String) arg);
                    }
                    return chain.proceed();
                });
                hooked++;
                Logs.add("Lynx 探针：挂上 " + label);
            } catch (Throwable t) {
                Log.w(TAG, "挂 " + kill(className) + "#" + name + " 失败 " + t);
            }
        }
        return hooked;
    }

    // ---------------- B. Lynx 模板数据 ----------------

    private static int hookData(XposedModule module, ClassLoader classLoader, String className) {
        Class<?> clazz;
        try {
            clazz = Class.forName(className, false, classLoader);
        } catch (Throwable t) {
            return 0;
        }
        int hooked = 0;
        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            Class<?>[] types = ctor.getParameterTypes();
            boolean relevant = types.length > 0
                    && (types[0] == String.class || types[0] == JSONObject.class
                    || types[0] == java.util.Map.class);
            if (!relevant) {
                continue;
            }
            try {
                ctor.setAccessible(true);
                final String label = clazz.getSimpleName() + "<init>";
                module.hook(ctor).intercept((XposedInterface.Chain chain) -> {
                    Object arg = chain.getArg(0);
                    reportJson(label, arg instanceof String ? (String) arg
                            : arg == null ? null : arg.toString());
                    return chain.proceed();
                });
                hooked++;
                Logs.add("Lynx 探针：挂上 " + label);
            } catch (Throwable t) {
                Log.w(TAG, "挂 " + kill(className) + " 构造失败 " + t);
            }
        }
        return hooked;
    }

    // ---------------- C. LynxView 入口 ----------------

    private static int hookLynxView(XposedModule module, ClassLoader classLoader) {
        Class<?> clazz;
        try {
            clazz = Class.forName("com.lynx.tasm.LynxView", false, classLoader);
        } catch (Throwable t) {
            return 0;
        }
        int hooked = 0;
        for (Method method : clazz.getDeclaredMethods()) {
            String name = method.getName();
            if (!name.equals("updateData") && !name.equals("setExtraData")
                    && !name.equals("renderTemplate") && !name.equals("renderTemplateUrl")
                    && !name.equals("processRender") && !name.equals("updateGlobalProps")) {
                continue;
            }
            Class<?>[] types = method.getParameterTypes();
            // 关键修正：updateData(TemplateData) 才是钱包数据进模板的主通道，
            // 之前只认 String/JSONObject/Map/byte[]，把这个重载漏掉了。
            if (types.length != 1) {
                continue;
            }
            try {
                method.setAccessible(true);
                final String label = "LynxView#" + name + "/" + shortType(types[0]);
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    Object arg = chain.getArg(0);
                    try {
                        if (arg instanceof String) {
                            reportJson(label, (String) arg);
                        } else if (arg instanceof byte[]) {
                            reportJson(label, new String((byte[]) arg, "UTF-8"));
                        } else if (arg != null) {
                            // TemplateData / Map：toString 或反射取内部 json 字段
                            String text = unwrapData(arg);
                            if (text != null) {
                                reportJson(label, text);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                hooked++;
                Logs.add("Lynx 探针：挂上 " + label);
            } catch (Throwable t) {
                Log.w(TAG, "挂 LynxView#" + name + " 失败 " + t);
            }
        }
        return hooked;
    }

    /** 从 TemplateData / Map 这类对象里把 JSON 文本掏出来。 */
    private static String unwrapData(Object data) {
        if (data == null) {
            return null;
        }
        if (data instanceof java.util.Map) {
            return data.toString();
        }
        // TemplateData 一般有 toJsonString / toJSONObject / 内部 mData
        for (String methodName : new String[]{"toJsonString", "toJSONString", "toJson"}) {
            try {
                Method m = data.getClass().getDeclaredMethod(methodName);
                m.setAccessible(true);
                Object value = m.invoke(data);
                if (value instanceof String) {
                    return (String) value;
                }
            } catch (Throwable ignored) {
            }
        }
        for (String fieldName : new String[]{"mData", "mJson", "mMap", "json"}) {
            try {
                java.lang.reflect.Field f = data.getClass().getDeclaredField(fieldName);
                f.setAccessible(true);
                Object value = f.get(data);
                if (value != null) {
                    return value.toString();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ---------------- D. JSON 层 ----------------

    /**
     * 钱包数字最终来自接口返回的 JSON。挂 JSONObject 的字符串构造，
     * 用余额关键字筛一遍，就能看到字段名（比如 total_balance / total_money）。
     */
    private static int hookJson(XposedModule module) {
        try {
            Constructor<JSONObject> ctor = JSONObject.class.getDeclaredConstructor(String.class);
            ctor.setAccessible(true);
            module.hook(ctor).intercept((XposedInterface.Chain chain) -> {
                Object arg = chain.getArg(0);
                if (arg instanceof String) {
                    reportJson("JSONObject", (String) arg);
                }
                return chain.proceed();
            });
            Logs.add("Lynx 探针：挂上 JSONObject");
            return 1;
        } catch (Throwable t) {
            Log.w(TAG, "挂 JSONObject 失败 " + t);
            return 0;
        }
    }

    // ---------------- 输出 ----------------

    private static void reportText(String label, String text) {
        if (text == null) {
            return;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.length() > 40) {
            return;
        }
        boolean hasDigit = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
                break;
            }
        }
        if (!hasDigit) {
            return;
        }
        String line = "Lynx文本[" + label + "] " + trimmed;
        if (note("t", line)) {
            Log.i("LynxDiag", line);
        }
    }

    /** 只处理「像钱包数据」的 JSON，避免被正常业务数据淹没。 */
    private static void reportJson(String label, String json) {
        if (json == null || json.length() < 20 || json.length() > 400_000) {
            return;
        }
        String lower = json.toLowerCase(java.util.Locale.ROOT);
        boolean hit = false;
        for (String key : MONEY_KEYS) {
            if (lower.contains(key)) {
                hit = true;
                break;
            }
        }
        if (!hit) {
            return;
        }
        // 抓「键: 数字」对，字段名和值一起打出来。
        StringBuilder found = new StringBuilder();
        int index = 0;
        int count = 0;
        while (count < 40) {
            int colon = json.indexOf('"', index);
            if (colon < 0) {
                break;
            }
            int endKey = json.indexOf('"', colon + 1);
            if (endKey < 0) {
                break;
            }
            String key = json.substring(colon + 1, endKey);
            int colon2 = json.indexOf(':', endKey);
            if (colon2 < 0) {
                break;
            }
            int start = colon2 + 1;
            while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
                start++;
            }
            boolean quote = start < json.length() && json.charAt(start) == '"';
            int valueStart = quote ? start + 1 : start;
            int valueEnd = valueStart;
            while (valueEnd < json.length()
                    && (Character.isDigit(json.charAt(valueEnd))
                    || json.charAt(valueEnd) == '.')) {
                valueEnd++;
            }
            if (valueEnd > valueStart) {
                String value = json.substring(valueStart, valueEnd);
                if (value.contains(".") || key.toLowerCase(java.util.Locale.ROOT).contains("total")) {
                    found.append(key).append('=').append(value).append(' ');
                    count++;
                }
            }
            index = endKey + 1;
        }
        if (count == 0) {
            return;
        }
        String line = "Lynx数据[" + label + "] → " + found;
        if (note("j", line)) {
            Log.i("LynxDiag", line);
        }
    }

    private static boolean note(String kind, String line) {
        synchronized (SEEN) {
            if (!SEEN.add(kind + line)) {
                return false;
            }
            if (SEEN.size() > 400) {
                SEEN.clear();
            }
        }
        return true;
    }

    private static String kill(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }
}
