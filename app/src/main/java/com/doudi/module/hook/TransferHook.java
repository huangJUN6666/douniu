package com.doudi.module.hook;

import android.util.Log;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;
import com.doudi.module.util.MoneyStats;

import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 私信转账自动收款。
 *
 * <h3>和红包同构，只是接口不同</h3>
 * 红包那条链是 {@code openRedPacket(orderNo, ...)}，转账这边对应的是「确认收款」类接口。
 * 抖音把这两个能力放在同一个 IM 支付模块里，类名混淆、但字符串日志有规律：
 * 红包能靠 {@code RedPacketApi request params invalid} 定位，转账同样有
 * {@code TransferApi request params invalid} 这一类标记。
 *
 * <h3>为什么先探测再动手</h3>
 * 转账的 msgType 没有公开资料，content 也不是固定结构。所以这里做两件事：
 * <ol>
 *   <li>把每个「内容里带 transfer / 转账」的消息的 msgType 记一次，真机自己告诉我们编号；</li>
 *   <li>拿到编号和 order 之后，用 DexKit 定位的接口去收款，读回执里的金额记账。</li>
 * </ol>
 * 接口没定位到时只记录不加动作，不会乱点、不会误触。
 */
public final class TransferHook {

    private static final String TAG = "DouDi/Transfer";
    private static final String MESSAGE_CLASS = "com.bytedance.im.core.model.Message";

    /** 红包消息类型，转账不走这条路 */
    private static final int TYPE_RED_PACKET = 74;

    /** 转账接口的定位标记：先按最具体的猜，找不到再交给 DexKit 的模糊匹配 */
    private static final String[] API_MARKERS = {
            "TransferApi request params invalid, request=",
            "TransferApi request params invalid",
            "transfer request params invalid",
            "receive_transfer",
            "confirm_transfer"
    };

    /** 处理过的 order no，避免同一条消息被 getMsgType 反复问到时重复收款 */
    private static final Map<String, Boolean> SEEN = Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > 128;
                }
            });

    /** 已经打印过的 msgType，探针只打一次 */
    private static final Set<Integer> PROBED = Collections.synchronizedSet(new LinkedHashSet<Integer>());

    private static volatile boolean sNoApiLogged;
    private static volatile boolean sInstalled;

    private TransferHook() {
    }

    public static void install(XposedModule module, XposedModuleInterface.PackageReadyParam param) {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        final String apkPath = param.getApplicationInfo().sourceDir;
        final ClassLoader classLoader = param.getClassLoader();

        Thread worker = new Thread(() -> {
            try {
                if (!RedPacketHook.loadDexKitNative(module)) {
                    Logs.error("转账：libdexkit.so 加载失败");
                    return;
                }
                Method entry = null;
                try {
                    entry = findTransferEntry(apkPath, classLoader);
                    Log.i(TAG, "转账入口 = " + entry.getDeclaringClass().getName() + "#" + entry.getName());
                    Logs.add("转账入口已定位 " + entry.getDeclaringClass().getSimpleName()
                            + "#" + entry.getName());
                } catch (Throwable t) {
                    Logs.add("转账：没定位到收款接口，先只做识别（" + t.getClass().getSimpleName() + "）");
                }
                hookMessage(module, classLoader, entry, apkPath);
            } catch (Throwable t) {
                Log.e(TAG, "转账初始化失败", t);
                Logs.error("转账初始化失败 " + t.getClass().getSimpleName());
            }
        }, "doudi-transfer");
        worker.setDaemon(true);
        worker.start();
    }

    /** 触发点同样选 Message#getMsgType()，但改为接入统一分发器（不单独再挂一条链）。 */
    private static void hookMessage(XposedModule module, ClassLoader classLoader, Method entry,
                                    String apkPath) {
        try {
            MessageRouter.install(module, classLoader, apkPath);
            MessageRouter.bindTransfer(entry);
            Logs.add("转账已接入消息分发器" + (entry == null ? "（收款接口未定位，仅识别）" : ""));
        } catch (Throwable t) {
            Log.e(TAG, "挂接 getMsgType 失败", t);
            Logs.error("转账挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /** content 与 msgId 由分发器取好，这里不再反射。 */
    static void handleTransfer(Object message, int type, String content, long msgId, Method apiEntry) {
        if (message == null || content == null) {
            return;
        }
        // 先做最便宜的判断，避免每条消息都进 JSON 解析
        if (content.length() > 8192) {
            return;
        }
        boolean maybe = hasTransferMark(content);
        if (!maybe) {
            return;
        }

        JSONObject json = null;
        try {
            json = new JSONObject(content);
        } catch (Throwable ignored) {
        }

        String orderNo = json == null ? "" : firstNonEmpty(json,
                "order_no", "orderNo", "transfer_id", "transferId",
                "trade_no", "tradeNo", "biz_id", "bizId");

        // 探针：每种 msgType 只打一次，真机自己告诉我们转账的编号
        if (PROBED.size() < 40 && PROBED.add(type)) {
            Logs.add("转账探测 msgType=" + type + " orderNo=" + (orderNo.isEmpty() ? "空" : orderNo)
                    + " 字段=" + head(content, 220));
        }
        if (orderNo.isEmpty()) {
            return;
        }
        if (SEEN.containsKey(orderNo)) {
            return;
        }

        String title = json == null ? "" : firstNonEmpty(json, "title", "remark", "desc");
        Logs.add("发现转账 msgType=" + type + " orderNo=" + orderNo
                + (title.isEmpty() ? "" : " 备注=" + title));

        if (!Config.transferAuto()) {
            return;
        }
        if (apiEntry == null) {
            if (!sNoApiLogged) {
                sNoApiLogged = true;
                Logs.error("转账收款接口未定位，无法自动收款（消息已识别，编号已记录）");
            }
            return;
        }
        SEEN.put(orderNo, Boolean.TRUE);
        final String order = orderNo;
        final long id = msgId;
        final String note = title;
        int delay = Config.delayMs(false);
        Logs.add("提交收款 orderNo=" + order + " 延迟=" + delay + "ms");
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                () -> receive(apiEntry, order, id, note), delay);
    }

    /** 调收款接口 + 订阅回执。 */
    private static void receive(Method entry, String orderNo, long msgId, String note) {
        try {
            Object api = entry.invoke(null);
            if (api == null) {
                Logs.error("转账 API 实例为空");
                return;
            }
            Method receive = pickReceiveMethod(api.getClass());
            if (receive == null) {
                Logs.error("转账 API 上没有找到收款方法");
                return;
            }
            Logs.add("收款方法 " + receive.getName() + " 参数 "
                    + java.util.Arrays.toString(receive.getParameterTypes()));
            Object request = receive.invoke(api, buildArgs(receive, orderNo, msgId));
            if (request == null) {
                Logs.error("收款请求对象为空");
                return;
            }
            if (subscribeWithObserver(request, orderNo, note)) {
                return;
            }
            for (Method method : request.getClass().getMethods()) {
                if ("subscribe".equals(method.getName()) && method.getParameterCount() == 0) {
                    method.invoke(request);
                    Logs.add("已提交收款请求(无回调) orderNo=" + orderNo);
                    return;
                }
            }
            Logs.error("收款请求没有 subscribe()");
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            Logs.error("收款失败 " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            Log.e(TAG, "收款失败", t);
        }
    }

    /**
     * 在所有方法里挑收款入口。
     *
     * <p>名字里同时带 transfer 和（receive / confirm / accept / open）的最优先；
     * 退一步只认 receive / confirm。都不中返回 null，宁可不动也不乱调。
     */
    private static Method pickReceiveMethod(Class<?> apiClass) {
        Method loose = null;
        for (Method method : apiClass.getMethods()) {
            if (Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            String name = method.getName().toLowerCase();
            boolean transfer = name.contains("transfer");
            boolean action = name.contains("receive") || name.contains("confirm")
                    || name.contains("accept") || name.contains("open");
            if (transfer && action && method.getParameterCount() >= 2) {
                return method;
            }
            if (loose == null && action && method.getParameterCount() >= 2
                    && (name.contains("money") || name.contains("payment"))) {
                loose = method;
            }
        }
        return loose;
    }

    private static Object[] buildArgs(Method method, String orderNo, long msgId) {
        Class<?>[] types = method.getParameterTypes();
        Object[] argv = new Object[types.length];
        boolean orderUsed = false;
        boolean msgUsed = false;
        boolean versionUsed = false;
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            if (type == String.class || type == CharSequence.class) {
                if (!orderUsed) {
                    argv[i] = orderNo;
                    orderUsed = true;
                } else if (!versionUsed) {
                    // 抖音 IM 客户端版本号，服务端会校验
                    argv[i] = "8.0.6";
                    versionUsed = true;
                } else {
                    argv[i] = "0";
                }
            } else if (type == long.class || type == Long.class) {
                argv[i] = msgUsed ? 0L : msgId;
                msgUsed = true;
            } else if (type == int.class || type == Integer.class) {
                argv[i] = 0;
            } else if (type == boolean.class || type == Boolean.class) {
                argv[i] = false;
            } else {
                argv[i] = null;
            }
        }
        return argv;
    }

    private static boolean subscribeWithObserver(Object request, String orderNo, String note) {
        for (Method method : request.getClass().getMethods()) {
            if (!"subscribe".equals(method.getName())) {
                continue;
            }
            Class<?>[] types = method.getParameterTypes();
            if (types.length != 1 || !types[0].isInterface()) {
                continue;
            }
            try {
                Object observer = java.lang.reflect.Proxy.newProxyInstance(
                        types[0].getClassLoader(), new Class<?>[]{types[0]},
                        (proxy, called, args) -> {
                            String name = called.getName();
                            Object arg = args != null && args.length > 0 ? args[0] : null;
                            if ("onNext".equals(name) || "accept".equals(name)) {
                                String text = describe(arg);
                                Logs.add("收款回执 " + name + ": " + text);
                                long fen = MoneyStats.amountOf(arg);
                                if (fen <= 0) {
                                    fen = MoneyStats.parseFen(text);
                                }
                                if (fen > 0) {
                                    boolean added = MoneyStats.add("tf", orderNo, fen, note);
                                    Logs.add("转账到账 " + MoneyStats.yuan(fen)
                                            + (added ? "" : "（重复，未计数）"));
                                } else {
                                    Logs.add("回执里没读到金额，未计入统计");
                                }
                            } else if ("onError".equals(name)) {
                                Logs.error("收款失败回执: " + describe(arg));
                            } else if ("onComplete".equals(name)) {
                                Logs.add("收款流程结束");
                            }
                            return null;
                        });
                method.invoke(request, observer);
                Logs.add("已订阅收款回执(" + types[0].getSimpleName() + ")");
                return true;
            } catch (Throwable t) {
                Logs.error("订阅收款回执失败 " + t.getClass().getSimpleName());
            }
        }
        return false;
    }

    /** 定位收款接口的静态入口：返回对象上有「收款方法」的那个。 */
    private static Method findTransferEntry(String apkPath, ClassLoader classLoader) throws Exception {
        MethodDataList candidates = DexKit.findMethod(apkPath, new FindMethod()
                .matcher(new MethodMatcher().usingStrings(API_MARKERS)));
        if (candidates.size() == 0) {
            throw new IllegalStateException("没有方法命中转账标记");
        }
        for (int i = 0; i < candidates.size(); i++) {
            MethodData data = (MethodData) candidates.get(i);
            Class<?> owner;
            try {
                owner = Class.forName(data.getDeclaredClassName(), false, classLoader);
            } catch (Throwable t) {
                continue;
            }
            for (Method method : owner.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 0) {
                    continue;
                }
                if (pickReceiveMethod(method.getReturnType()) != null) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        throw new IllegalStateException("命中了标记但没有收款入口方法");
    }

    // ---------------------------------------------------------------- 小工具

    private static String firstNonEmpty(JSONObject json, String... keys) {
        for (String key : keys) {
            String value = json.optString(key, "");
            if (!value.isEmpty() && !"null".equals(value)) {
                return value;
            }
        }
        // 有些版本把业务字段塞在 data / payload 里
        for (String wrapper : new String[]{"data", "payload", "extra"}) {
            JSONObject inner = json.optJSONObject(wrapper);
            if (inner != null) {
                for (String key : keys) {
                    String value = inner.optString(key, "");
                    if (!value.isEmpty() && !"null".equals(value)) {
                        return value;
                    }
                }
            }
        }
        return "";
    }

    private static boolean containsIgnoreCase(String text, String needle) {
        return text.toLowerCase(java.util.Locale.US).contains(needle);
    }

    /**
     * 快速判断「这条消息可能和转账有关」。
     *
     * <p>原来的 {@code content.toLowerCase().contains("transfer")} 会给每条消息
     * 复制一整段字符串，聊天滑动时这是纯浪费。改成只比两个大小写变体 + 中文关键词，
     * 一次扫描搞定，不产生临时对象。
     */
    private static boolean hasTransferMark(String content) {
        return content.contains("transfer") || content.contains("Transfer")
                || content.contains("TRANSFER") || content.contains("转账")
                || content.contains("收款");
    }

    private static long longOf(Method getter, Object target) {
        try {
            Object value = getter.invoke(target);
            return value instanceof Number ? ((Number) value).longValue() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static String describe(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean) {
            return shorten(String.valueOf(value), 120);
        }
        if (value instanceof Throwable) {
            Throwable t = (Throwable) value;
            return t.getClass().getName() + ": " + t.getMessage();
        }
        StringBuilder sb = new StringBuilder();
        Class<?> type = value.getClass();
        int guard = 0;
        while (type != null && type != Object.class && guard < 30) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (guard++ >= 30 || Modifier.isStatic(field.getModifiers())) {
                    break;
                }
                if (field.getName().length() <= 1) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object v = field.get(value);
                    if (v instanceof String || v instanceof Number || v instanceof Boolean) {
                        sb.append(field.getName()).append('=').append(v).append(", ");
                    }
                } catch (Throwable ignored) {
                }
            }
            type = type.getSuperclass();
        }
        return shorten(value.getClass().getSimpleName() + "{" + sb + "}", 500);
    }

    private static String head(String text, int max) {
        if (text == null) {
            return "";
        }
        String clean = text.replaceAll("[\\p{Cntrl}]", " ");
        return clean.length() <= max ? clean : clean.substring(0, max) + "...";
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "...";
    }
}
