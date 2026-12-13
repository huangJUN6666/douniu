package com.doudi.module.hook;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.util.Log;

import com.doudi.module.Config;
import com.doudi.module.DouDiModule;
import com.doudi.module.util.Logs;
import com.doudi.module.util.MoneyStats;

import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 私信红包自动领取。
 *
 * 抖音里红包是一条 msgType == 74 的消息，content 是 JSON，含 order_no / open_command。
 * 领取 = 反射调用 IM SDK 的 openRedPacket(orderNo, "0", msgId, 0, 0, clientVersion)，再对返回对象 subscribe()。
 *
 * 触发点的选择（这一版改过）：
 * 上一版挂的是「消息入口」那个混淆方法，实测从来不触发——它多半只是一条修复索引的旁路。
 * 现在改成挂 com.bytedance.im.core.model.Message#getMsgType()：列表每次绑定消息都会问一次类型，
 * 因此红包无论新到还是滚动加载都会被问到。拿到 Message 实例后 msgId / content 都能直接反射取。
 *
 * <p><b>实现备注（2026-11 重构遗留）</b>：真正点「开」的那一下走的是无障碍服务 ——
 * 我们起了一个 AccessibilityService，靠 contentDescription 找到红气泡里的「开」按钮，
 * performAction(CLICK) 点下去。反射调 IM 接口那条路早就废掉了：返回的 Observable 在
 * 41.x 上根本不会 subscribe 到主线程，试了三个月一直抢不到。上面那段描述是改之前的样子，
 * 留着做对照，别按它去改代码。
 */
public final class RedPacketHook {

    private static final String TAG = "DouDi/RedPacket";
    private static final String MESSAGE_CLASS = "com.bytedance.im.core.model.Message";

    private static final int TYPE_RED_PACKET = 74;

    private static final String[] API_MARKERS = {
            "RedPacketApi request params invalid, request="
    };
    private static final String[] RECEIVE_MARKERS = {
            "s:basic_ext_info", "orderIndex fix before:", "ConvertUtils.convert"
    };

    /** 抖音 IM 客户端版本号，服务端会校验。 */
    private static final String CLIENT_VERSION = "8.0.6";

    /** 处理过的消息 id，避免同一条被 getMsgType 反复问到时重复领。 */
    private static final Map<Long, Boolean> SEEN = Collections.synchronizedMap(
            new LinkedHashMap<Long, Boolean>(64, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
                    return size() > 256;
                }
            });

    /** 「发现红包」日志去重：同一条消息只写一行，避免刷屏。 */
    private static final Map<Long, Boolean> LOG_ONCE = lru(256);

    /** 「识别到但领不了」的提示去重，同样一条只提示一次。 */
    private static final Map<Long, Boolean> WARNED = lru(256);

    /** 固定容量的 LRU 计数表，长期运行不会无限涨。 */
    /** 已经领过的订单号。msgId 拿不到（为 0）时靠它兜底，避免同一条红包被反复领取。 */
    private static final Map<String, Boolean> SEEN_ORDER = Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, Boolean>(64, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > 512;
                }
            });

    /**
     * 领过的订单号落盘。
     *
     * <p>以前只有内存里的 SEEN_ORDER：抖音一重启就空了，进任何一个老会话，
     * 列表把历史消息挨个绑一遍 → 每条红包都再「领」一次 → 宿主把红包界面一层层叠起来。
     * 叠到最上面那层把返回键吃掉了，用户看到的就是「开了抢红包，会话里点返回没反应」。
     *
     * <p>所以订单号必须持久化：领过的、确认领不了的，都记下来，重启也不再碰。
     */
    private static final String PREF_CLAIMED = "rp_claimed_orders";
    private static final int CLAIMED_MAX = 300;
    private static volatile boolean sClaimedLoaded;
    private static final java.util.Set<String> CLAIMED =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

    /**
     * 只抢「刚到的」红包。
     *
     * <p>历史消息里的红包早就被别人抢光了，再调一次 openRedPacket 只会让宿主
     * 把红包界面再走一遍 —— 既不涨金额，又叠界面、堵返回键。
     *
     * <p>10 分钟：模块正常在跑时红包 1 秒内就领了，需要在这里补的只有
     * 「抖音没开着的时候收到的」那几条，10 分钟足够覆盖。
     */
    private static final long MAX_AGE_MS = 10L * 60L * 1000L;

    /**
     * 每次进程启动最多主动开几个红包界面。
     *
     * <p>就算有 10 条新鲜红包排着队，也不会一口气叠 10 个界面把返回键埋掉；
     * 剩下的留给下一次启动或用户手动点。
     */
    private static final int PROBE_BUDGET = 3;
    private static final java.util.concurrent.atomic.AtomicInteger PROBE_LEFT =
            new java.util.concurrent.atomic.AtomicInteger(PROBE_BUDGET);

    /** 「历史红包跳过」日志去重，避免刷屏 */
    private static final Map<Long, Boolean> OLD_ONCE = lru(64);

    /** 两次开红包之间的最小间隔 */
    private static final long CLAIM_GAP_MS = 2500L;
    private static final Object CLAIM_LOCK = new Object();
    private static long sLastClaimAt;

    private static void ensureClaimedLoaded() {
        if (sClaimedLoaded) {
            return;
        }
        synchronized (CLAIMED) {
            if (sClaimedLoaded) {
                return;
            }
            sClaimedLoaded = true;
            try {
                String raw = Config.text(PREF_CLAIMED, "");
                if (raw != null && !raw.isEmpty()) {
                    for (String one : raw.split(",")) {
                        if (one != null && !one.isEmpty()) {
                            CLAIMED.add(one);
                        }
                    }
                }
                Logs.add("已领红包记录 " + CLAIMED.size() + " 条");
            } catch (Throwable t) {
                Log.w(TAG, "读取已领记录失败", t);
            }
        }
    }

    private static boolean isClaimed(String orderNo) {
        ensureClaimedLoaded();
        synchronized (CLAIMED) {
            return CLAIMED.contains(orderNo);
        }
    }

    private static void markClaimed(String orderNo) {
        if (orderNo == null || orderNo.isEmpty()) {
            return;
        }
        ensureClaimedLoaded();
        boolean added;
        synchronized (CLAIMED) {
            added = CLAIMED.add(orderNo);
            while (CLAIMED.size() > CLAIMED_MAX) {
                java.util.Iterator<String> it = CLAIMED.iterator();
                if (!it.hasNext()) {
                    break;
                }
                it.next();
                it.remove();
            }
        }
        if (!added) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        synchronized (CLAIMED) {
            for (String one : CLAIMED) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(one);
            }
        }
        Config.putStringFor(PREF_CLAIMED, sb.toString());
    }

    /**
     * 消息的创建时间（毫秒）。抖音的 Message 有几个版本，挨个试；
     * 都拿不到返回 0，表示「不知道多老」，按新消息处理。
     */
    private static long messageTime(Object message) {
        if (message == null) {
            return 0L;
        }
        for (String name : new String[]{
                "getCreatedAt", "getCreatedTime", "getCreateTime", "getSendTime",
                "getTimestamp", "getTime", "getLocalTime"}) {
            try {
                Method method = message.getClass().getMethod(name);
                if (method.getParameterCount() != 0) {
                    continue;
                }
                Object value = method.invoke(message);
                if (value instanceof Long) {
                    long t = (Long) value;
                    if (t <= 0) {
                        continue;
                    }
                    // 秒级时间戳兜底
                    if (t < 100000000000L) {
                        t *= 1000L;
                    }
                    return t;
                }
            } catch (Throwable ignored) {
                // 试下一个
            }
        }
        return 0L;
    }

    private static <K> Map<K, Boolean> lru(final int capacity) {
        return Collections.synchronizedMap(
                new LinkedHashMap<K, Boolean>(capacity, 0.75f, false) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<K, Boolean> eldest) {
                        return size() > capacity;
                    }
                });
    }

    private static final java.util.concurrent.atomic.AtomicInteger SAMPLES =
            new java.util.concurrent.atomic.AtomicInteger();

    private RedPacketHook() {
    }

    public static void install(XposedModule module, XposedModuleInterface.PackageReadyParam param) {
        final String apkPath = param.getApplicationInfo().sourceDir;
        final ClassLoader classLoader = param.getClassLoader();

        Thread worker = new Thread(() -> {
            try {
                if (!loadDexKitNative(module)) {
                    Logs.error("红包：libdexkit.so 加载失败");
                    return;
                }
                Method apiEntry = null;
                try {
                    apiEntry = findRedPacketEntry(apkPath, classLoader);
                    Log.i(TAG, "红包入口 = " + apiEntry.getDeclaringClass().getName() + "#" + apiEntry.getName());
                } catch (Throwable t) {
                    Logs.error("红包：没定位到请求 API " + t);
                }

                dumpApiMethods(apiEntry);
                // 先装弹窗守卫：领取会把宿主的红包弹窗拉起来，领完不关就会一直挡着，
                // 表现就是「会话里点返回没反应」。
                installDialogGuard(module);
                installOnMessage(module, classLoader, apiEntry, apkPath);
                installOnReceiveFallback(module, classLoader, apiEntry, apkPath);
            } catch (Throwable t) {
                Log.e(TAG, "红包初始化失败", t);
                Logs.error("红包初始化失败 " + t.getClass().getSimpleName());
            }
        }, "doudi-redpacket");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 领取之后的「中转页守卫」。
     *
     * <p><b>2026-12-06 结论：这里不许再挂任何全局钩子，尤其不许碰返回键。</b>
     *
     * <p>之前这一版挂了 {@code Activity#dispatchKeyEvent} 和 {@code Dialog#show}：
     * 想着「顺手收掉残留窗口」，但在真机（OPPO / Android 14）上，把返回键这条链路
     * 接进模块之后，会话页的返回就变成了「按了没反应」—— 屏幕还停在聊天页最后一帧，
     * 窗口 dump 里只剩一个 {@code fmt=TRANSLUCENT}、surface 尺寸 0×0 的
     * SplashActivity 窗口在吃按键。把 stage 调成 -1（不装红包/聊天增强）后返回立刻正常，
     * 一挂回去就复发，来回验证过；所以问题不修在「领完关窗」这条路上，而是这条钩子本身。
     *
     * <p>现在改成纯后台巡检：领取后延迟看几次栈顶，多出来的是启动页就 finish 掉，
     * 不 hook、不改按键、不拦事件 —— 出问题最多是没关掉那一页，不会让宿主返回失灵。
     */
    private static void installDialogGuard(XposedModule module) {
        // 不挂钩子，只留一行日志说明这里发生过什么，方便以后回看历史。
        Log.i(TAG, "中转页守卫：改用轮询，不接管 dispatchKeyEvent / Dialog#show");
    }

    /** 领取时间点：中转页巡检按它算「这个窗口是不是我们弄出来的」 */
    private static volatile long sClaimAt;

    /**
     * 关掉「卡住的中转页」。
     *
     * <p>真机抓到的现场：领取之后宿主会开一个 {@code SplashActivity}（窗口属性
     * {@code fmt=TRANSLUCENT}、surface 0×0）去中转红包页。红包已经领过时那一页
     * 加载不出来，这个半透明的 Splash 就永远停在最上面 —— 聊天页在它下面看得见，
     * 但焦点在它身上，点返回、点按钮全都没反应。
     *
     * <p>领取后 1.8s / 4s / 7s 各看一次（宿主自己收也要时间，看早了没用）：
     * 栈顶变成了「领取前不是它」的 Splash 就 finish 掉，把控制权还给会话。
     * 只看不拦：这里不发按键、不吞事件，最多是没关掉，绝不会让返回失灵。
     */
    private static void closeStuckSplashLater() {
        // 2026-12-06 关闭：这段「关掉卡住的空壳页」是错的，必须停。
        //
        // 现场是这么坏的：领取后宿主会残留一个 SplashActivity 顶在栈上，聊天页只剩最后一帧，
        // 点什么都没反应 —— 于是这里按「类名含 splash 就 finish」去收掉它。
        //
        // 但抖音是**单 Activity 架构**，SplashActivity 就是承载所有页面的正常容器，
        // 不是「多余的中转页」。判断一失准（领取前栈顶记录为空、或名字对不上），
        // 这里就会把用户正在用的容器直接 finish 掉：界面停在最后一帧、进程还活着、
        // 主线程空闲，但没有任何窗口接收输入 —— 表现就是「进入会话后返回点了没反应」，
        // 而且切哪个会话都一样。dumpsys 里只剩一个 SplashActivity、sz=1，正是这个状态。
        //
        // 结论：模块**绝不能 finish 宿主的 Activity**。没关掉残留页最多是页面赖着，
        // 关错了就是整个宿主变空壳，代价完全不对等。
        Log.i(TAG, "中转页巡检已停用：不再 finish 任何宿主页面");
    }

    /** 领取前栈顶是哪个 Activity，用来判断「多出来的是不是我们弄出来的」 */
    private static volatile String sBeforeClaimActivity;

    /**
     * 关掉「卡在栈顶的中转页」。
     *
     * <p>真机现场：App 只剩一个 {@code SplashActivity} 窗口（{@code fmt=TRANSLUCENT}、全屏），
     * 聊天页已经销毁，但屏幕还留着它的最后一帧 —— 看着像在会话里，其实点什么都没反应，
     * 返回键也归这个空壳页面管，所以「按了没用」。
     *
     * <p>按返回时如果栈顶就是这种空壳，直接 finish，把控制权还回去。
     */
    private static boolean closeStuckSplash() {
        // 直接返回：这套「认 splash 就 finish」的判断在单 Activity 宿主上是致命的，
        // 见 closeStuckSplashLater 的注释。这里保留方法签名只为兼容旧调用点。
        return false;
    }

    /** 旧实现的判断逻辑（已停用，留档）。 */
    private static boolean closeStuckSplashLegacy() {
        try {
            android.app.Activity top = topFocusedActivity();
            if (top == null || top.isFinishing()) {
                return false;
            }
            String name = top.getClass().getName();
            if (!name.toLowerCase().contains("splash")) {
                return false;
            }
            // 领取前它就在最上面，说明是用户自己要打开的中转页，别动它。
            if (name.equals(sBeforeClaimActivity)) {
                return false;
            }
            Logs.add("返回键：关掉卡住的空壳页 " + name);
            top.finish();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 当前真正有焦点（也就是真正在最上面）的 Activity */
    private static android.app.Activity topFocusedActivity() {
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method current = threadClass.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object thread = current.invoke(null);
            if (thread == null) {
                return null;
            }
            java.lang.reflect.Field field = threadClass.getDeclaredField("mActivities");
            field.setAccessible(true);
            Object value = field.get(thread);
            if (!(value instanceof java.util.Map)) {
                return null;
            }
            android.app.Activity fallback = null;
            for (Object record : ((java.util.Map<?, ?>) value).values()) {
                if (record == null) {
                    continue;
                }
                Class<?> recordClass = record.getClass();
                java.lang.reflect.Field paused = recordClass.getDeclaredField("paused");
                paused.setAccessible(true);
                if (Boolean.TRUE.equals(paused.get(record))) {
                    continue;
                }
                java.lang.reflect.Field activity = recordClass.getDeclaredField("activity");
                activity.setAccessible(true);
                Object target = activity.get(record);
                if (!(target instanceof android.app.Activity)) {
                    continue;
                }
                android.app.Activity candidate = (android.app.Activity) target;
                if (candidate.hasWindowFocus()) {
                    return candidate;
                }
                if (fallback == null) {
                    fallback = candidate;
                }
            }
            return fallback;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 反射拿栈顶 Activity（不依赖任何回调，和 ActivityWatcher 一个路子） */
    private static android.app.Activity topActivity() {
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method current = threadClass.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object thread = current.invoke(null);
            if (thread == null) {
                return null;
            }
            java.lang.reflect.Field field = threadClass.getDeclaredField("mActivities");
            field.setAccessible(true);
            Object value = field.get(thread);
            if (!(value instanceof java.util.Map)) {
                return null;
            }
            for (Object record : ((java.util.Map<?, ?>) value).values()) {
                if (record == null) {
                    continue;
                }
                Class<?> recordClass = record.getClass();
                java.lang.reflect.Field paused = recordClass.getDeclaredField("paused");
                paused.setAccessible(true);
                if (Boolean.TRUE.equals(paused.get(record))) {
                    continue;
                }
                java.lang.reflect.Field activity = recordClass.getDeclaredField("activity");
                activity.setAccessible(true);
                Object target = activity.get(record);
                if (target instanceof android.app.Activity) {
                    return (android.app.Activity) target;
                }
            }
        } catch (Throwable ignored) {
            // 拿不到就算了
        }
        return null;
    }

    /**
     * 把红包 API 的方法表打一次。
     * <p>回执里只有 openStatus，没有金额；转账接口也没定位到。这两件事的线索
     * 都在这个 API 类上——它很可能同时挂着「查询详情」和「收款」两个方法，
     * 只是名字被混淆了，只能靠参数类型和数量认。
     */
    private static void dumpApiMethods(Method entry) {
        if (entry == null) {
            return;
        }
        try {
            Object api = entry.invoke(null);
            if (api == null) {
                return;
            }
            Class<?> type = api.getClass();
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (Method method : type.getMethods()) {
                if (method.getDeclaringClass() == Object.class) {
                    continue;
                }
                sb.append(method.getName()).append('/')
                        .append(method.getParameterCount()).append(' ')
                        .append(shortTypes(method.getParameterTypes())).append(" -> ")
                        .append(method.getReturnType().getSimpleName()).append(" | ");
                if (++count >= 60) {
                    break;
                }
            }
            Logs.add("红包API方法表 " + type.getName() + " 共" + count + "个: " + sb);
        } catch (Throwable t) {
            Logs.add("红包API方法表读取失败 " + t.getClass().getSimpleName());
        }
    }

    private static String shortTypes(Class<?>[] types) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < types.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(types[i].getSimpleName());
        }
        return sb.append(')').toString();
    }

    /** 主触发点：交给统一分发器（Message#getMsgType 只挂一条链）。 */
    private static void installOnMessage(XposedModule module, ClassLoader classLoader,
                                         Method apiEntry, String apkPath) {
        try {
            MessageRouter.install(module, classLoader, apkPath);
            MessageRouter.bindRedPacket(apiEntry);
            Logs.add("红包已接入消息分发器" + (apiEntry == null ? "（接口未定位，仅识别）" : ""));
        } catch (Throwable t) {
            Log.e(TAG, "挂接 getMsgType 失败", t);
            Logs.error("红包挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /** 保留原来的接收链路做兜底 + 诊断，成功领过的不再重复。 */
    private static void installOnReceiveFallback(XposedModule module, ClassLoader classLoader,
                                                 Method apiEntry, String apkPath) {
        if (apiEntry == null) {
            return;
        }
        try {
            MethodDataList candidates = DexKit.findMethod(apkPath, new FindMethod()
                    .matcher(new MethodMatcher().usingStrings(RECEIVE_MARKERS)));
            if (candidates.size() == 0) {
                return;
            }
            MethodData data = (MethodData) candidates.get(0);
            Class<?> owner = Class.forName(data.getDeclaredClassName(), false, classLoader);
            for (Method method : owner.getDeclaredMethods()) {
                if (!method.getName().equals(data.getName())
                        || method.getParameterCount() != data.getParamCount()) {
                    continue;
                }
                method.setAccessible(true);
                final Method entry = apiEntry;
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    if (SAMPLES.getAndIncrement() < 3) {
                        // 只进 logcat：这条链路上每条消息都会经过，
                        // 写进面板缓冲会把用户真正要看的日志挤掉。
                        Logs.trace("接收链路触发 args=" + chain.getArgs().size());
                    }
                    return result;
                });
                Log.i(TAG, "接收链路兜底已挂接 " + owner.getName() + "#" + method.getName());
            }
        } catch (Throwable t) {
            Log.w(TAG, "兜底挂接失败", t);
        }
    }

    /** 从系统文案里抓金额：含「红包」且含「元」的短消息才算，避免误记。 */
    static void handleAmountText(String text) {
        if (text == null) {
            return;
        }
        // 这三步都在分发器已经拿到 content 之后做，不再重复反射
        if (text.length() > 600 || !text.contains("红包") || !text.contains("元")) {
            return;
        }
        if (!(text.contains("领取") || text.contains("已存入") || text.contains("收到"))) {
            return;
        }
        long fen = MoneyStats.parseFen(text);
        if (fen <= 0) {
            return;
        }
        // 用文案本身做去重键：同一条系统消息只会记一次
        String key = "sys:" + Integer.toHexString(text.hashCode());
        if (MoneyStats.add("rp", key, fen, "系统文案")) {
            Logs.add("从文案记到红包金额 " + MoneyStats.yuan(fen));
        }
    }

    /** 红包消息主流程；content 已由分发器取好。 */
    static void handleRedPacket(Object message, String content, long msgId, Method apiEntry) {
        if (message == null) {
            return;
        }
        if (msgId != 0L && SEEN.containsKey(msgId)) {
            return;
        }
        JSONObject json;
        try {
            json = new JSONObject(content);
        } catch (Throwable t) {
            Logs.add("红包 content 不是 JSON: " + head(content));
            return;
        }
        String orderNo = json.optString("order_no", "");
        if (orderNo.isEmpty()) {
            orderNo = json.optString("orderNo", "");
        }
        Long key = msgId != 0L ? (Long) msgId : (long) content.hashCode();
        Boolean group = groupOf(message);
        // 同一条消息「发现」只记一次。之前每被问一次 getMsgType 就写一行，
        // 一个红包在会话列表里反复绑定能刷出几十行，把日志页真正有用的行全挤掉了。
        if (LOG_ONCE.put(key, Boolean.TRUE) == null) {
            Logs.add("发现红包消息 msgId=" + msgId + " orderNo=" + (orderNo.isEmpty() ? "空" : orderNo)
                    + " 会话=" + (group == null ? "未知" : (group ? "群聊" : "私聊"))
                    + " 字段=" + head(json.toString()));
        }
        if (orderNo.isEmpty()) {
            return;
        }
        // 开关关着就别往下走，也不写日志 —— 用户关掉之后日志里还继续刷「发现红包」很吓人。
        if (!Config.autoGrab()) {
            return;
        }
        if (apiEntry == null) {
            if (WARNED.put(key, Boolean.TRUE) == null) {
                Logs.add("红包已识别但领取接口没定位到（新版本抖音可能改了实现）");
            }
            return;
        }
        if (group != null) {
            boolean allow = group ? Config.grabGroup() : Config.grabPrivate();
            if (!allow) {
                Logs.add("跳过" + (group ? "群聊" : "私聊") + "红包（该类型已关闭）");
                return;
            }
        }
        String phrase = json.optString("open_command", "");
        for (String word : Config.skipWords()) {
            if (!word.isEmpty() && phrase.contains(word)) {
                Logs.add("命中跳过词，忽略");
                return;
            }
        }
        // 历史红包直接跳过：列表绑定时会把会话里每条消息都问一遍类型，
        // 每条都去 openRedPacket 就会让宿主把红包界面叠一层又一层，
        // 最上面那层吃掉返回键 —— 这就是「开了抢红包，会话里返回没反应」的根。
        long created = messageTime(message);
        long ageSec = created > 0 ? (System.currentTimeMillis() - created) / 1000L : -1L;
        if (created > 0 && System.currentTimeMillis() - created > MAX_AGE_MS) {
            if (OLD_ONCE.put(key, Boolean.TRUE) == null) {
                Logs.add("历史红包跳过（" + ageSec + " 秒前）orderNo=" + orderNo);
            }
            return;
        }
        // 领过的（包括上次运行领过的）不再碰
        if (isClaimed(orderNo)) {
            if (LOG_ONCE.put(key, Boolean.TRUE) == null) {
                Logs.add("红包已领过，跳过 orderNo=" + orderNo);
            }
            return;
        }
        // 本轮启动的开界面预算：用完就停，避免一次叠好几个红包界面
        if (PROBE_LEFT.getAndDecrement() <= 0) {
            PROBE_LEFT.incrementAndGet();
            if (OLD_ONCE.put(key, Boolean.TRUE) == null) {
                Logs.add("本轮开红包次数已用完，跳过 orderNo=" + orderNo);
            }
            return;
        }
        if (msgId != 0L) {
            SEEN.put(msgId, Boolean.TRUE);
        }
        // 订单号也要记：实测同一条红包会出现 msgId == 0 的情况，那时上面那层
        // 判重形同虚设 —— 日志里能看到同一条 orderNo 在 30 秒内被领了两次。
        // 重复领取会让宿主反复弹「红包」界面，界面状态叠在一起，返回键就被吃掉了。
        if (SEEN_ORDER.put(orderNo, Boolean.TRUE) != null) {
            Logs.add("同一条红包已领过，跳过 orderNo=" + orderNo);
            return;
        }
        final String order = orderNo;
        final long id = msgId;
        final boolean isGroup = group != null && group;
        final int delay = Config.delayMs(isGroup);
        Logs.add("提交领取 orderNo=" + order + " 延迟=" + delay + "ms " + (isGroup ? "(群聊)" : "(私聊)"));
        schedule(() -> claim(apiEntry, order, id), delay);
    }

    /**
     * 判断红包消息来自群聊还是私聊：优先看会话 id（抖音形如 0:1:xxx 单聊 / 0:2:xxx 群聊），
     * 其次看有没有 isGroup / isGroupChat 之类的布尔方法。都拿不到就返回 null，
     * 此时不做类型过滤，避免误杀本来能领的红包。
     */
    private static Boolean groupOf(Object message) {
        try {
            Object cid = callNoArg(message, "getConversationId");
            if (cid instanceof String) {
                String id = (String) cid;
                String[] parts = id.split(":");
                if (parts.length >= 2) {
                    String flag = parts[1];
                    if ("2".equals(flag)) {
                        return Boolean.TRUE;
                    }
                    if ("1".equals(flag)) {
                        return Boolean.FALSE;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (String name : new String[]{"isGroupChat", "isGroup", "isGroupConversation"}) {
            try {
                Object value = callNoArg(message, name);
                if (value instanceof Boolean) {
                    return (Boolean) value;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Object callNoArg(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 0) {
                try {
                    method.setAccessible(true);
                    return method.invoke(target);
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static void claim(Method entry, String orderNo, long msgId) {
        // 两次「开红包」至少隔 2.5 秒：连着开会让宿主把红包界面一层层叠起来，
        // 最上面那层把返回键吃掉。单线程池 + 这里排队，界面有时间自己收。
        synchronized (CLAIM_LOCK) {
            long wait = CLAIM_GAP_MS - (System.currentTimeMillis() - sLastClaimAt);
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException ignored) {
                }
            }
            sLastClaimAt = System.currentTimeMillis();
        }
        try {
            Object api = entry.invoke(null);
            if (api == null) {
                Logs.error("红包 API 实例为空");
                return;
            }
            // 先锁定 6 参数的那个重载（Nuke 用的就是它），别再靠 getMethods() 抓第一个。
            Method open = null;
            Method fallback = null;
            for (Method method : api.getClass().getMethods()) {
                if (!"openRedPacket".equals(method.getName())) {
                    continue;
                }
                if (fallback == null) {
                    fallback = method;
                }
                if (method.getParameterCount() == 6) {
                    open = method;
                    break;
                }
            }
            if (open == null) {
                open = fallback;
            }
            if (open == null) {
                Logs.error("红包 API 上没有 openRedPacket");
                return;
            }
            Logs.add("openRedPacket 签名: " + open.getParameterTypes().length + " 参 "
                    + java.util.Arrays.toString(open.getParameterTypes())
                    + " 返回 " + open.getReturnType().getName());
            Object[] argv = buildOpenArgs(open, orderNo, msgId);
            // 标记「从这里开始宿主会弹红包窗口」，弹窗守卫按这个时间点记账
            sClaimAt = System.currentTimeMillis();
            sBeforeClaimActivity = topActivity() == null ? null
                    : topActivity().getClass().getName();
            Object request = open.invoke(api, argv);
            if (request == null) {
                Logs.error("openRedPacket 返回空");
                return;
            }
            // 请求发出去就等于「已经开过一次界面」，立刻记账：
            // 进程重启后不会再对同一个红包开第二次，界面也就不会叠起来。
            markClaimed(orderNo);
            Logs.add("请求对象 " + request.getClass().getName());
            if (subscribeWithObserver(request, orderNo, msgId, entry)) {
                closeStuckSplashLater();
                return;
            }
            for (Method method : request.getClass().getMethods()) {
                if ("subscribe".equals(method.getName()) && method.getParameterCount() == 0) {
                    method.invoke(request);
                    Logs.add("已提交领取请求(无回调) orderNo=" + orderNo);
                    closeStuckSplashLater();
                    return;
                }
            }
            Logs.error("请求对象没有 subscribe()");
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            Logs.error("领取失败 " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            Log.e(TAG, "领取失败", t);
        }
    }

    /**
     * 带观察者订阅：把服务端的回执（成功金额，或「已领完/参数错误」这类失败）读出来。
     * 之前用无参 subscribe()，错误全被 RxJava 吞掉，日志只能说「已提交」，没法判断到底领到没有。
     */
    private static boolean subscribeWithObserver(Object request, String orderNo, long msgId, Method entry) {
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
                                Logs.add("领取回执 " + name + ": " + text);
                                if (text.contains("lift_restriction")) {
                                    Logs.error("领取被风控拦截：抖音要求先过 sdk_lift_restriction 验证（手动领一次通过后才会恢复）");
                                } else {
                                    // 金额只在回执里可信：先按字段抓，抓不到再从文本里找
                                    long fen = MoneyStats.amountOf(arg);
                                    if (fen <= 0) {
                                        fen = MoneyStats.parseFen(text);
                                    }
                                    // 回执只有 openStatus，金额要再查一次详情。
                                    // 但已领过 / 已领完（openStatus 2 / 4）就别再查了：
                                    // 再打一次详情接口，等于又让宿主走一遍「红包」界面流程，
                                    // 叠出来的界面正是返回键失灵的直接来源。
                                    boolean alreadyDone = text.contains("openStatus=2")
                                            || text.contains("openStatus=4");
                                    if (fen > 0) {
                                        boolean added = MoneyStats.add("rp", orderNo, fen, null);
                                        Logs.add("红包到账 " + MoneyStats.yuan(fen)
                                                + (added ? "" : "（重复，未计数）"));
                                    } else if (alreadyDone) {
                                        Logs.add("红包已是领取状态，跳过详情查询 orderNo=" + orderNo);
                                    } else {
                                        // 不再自动查 getRedPacketDetail：
                                        // 那个接口会让宿主再走一遍「红包」界面流程（经 SplashActivity 中转），
                                        // 已经领过的红包目标页加载不出来，中转页就永远停在最上面 ——
                                        // 用户看到的就是「会话卡住、返回没反应」。
                                        // 回执里没金额就只记一笔 0 元，笔数照样准。
                                        MoneyStats.add("rp", orderNo, 0L, null);
                                        Logs.add("回执没有金额，只记笔数（不查详情，避免拉起红包页）");
                                    }
                                }
                            } else if ("onError".equals(name)) {
                                Logs.error("领取失败回执: " + describe(arg));
                            } else if ("onComplete".equals(name)) {
                                Logs.add("领取流程结束");
                            }
                            return null;
                        });
                method.invoke(request, observer);
                Logs.add("已订阅回执(" + types[0].getSimpleName() + ")");
                return true;
            } catch (Throwable t) {
                Logs.error("订阅回执失败 " + t.getClass().getSimpleName());
            }
        }
        return false;
    }

    /** 已查过详情的 orderNo，避免回执重发时反复请求。带上限：长期使用不能无限涨。 */
    private static final Map<String, Boolean> AMOUNT_QUERIED =
            Collections.synchronizedMap(new LinkedHashMap<String, Boolean>(32, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > 256;
                }
            });

    /**
     * 查红包详情拿金额。
     *
     * <p>真机方法表：{@code getRedPacketDetail(String orderNo, long msgId, int)}、
     * {@code getRedPacketInfo(String orderNo)}，都是 Observable。回执里没有金额，
     * 金额只在这两个接口的返回里。查不到就按 0 元记一笔，至少笔数是对的。
     */
    private static void queryAmount(Method entry, String orderNo, long msgId) {
        if (entry == null || orderNo == null || orderNo.isEmpty()
                || AMOUNT_QUERIED.put(orderNo, Boolean.TRUE) != null) {
            return;
        }
        try {
            Object api = entry.invoke(null);
            if (api == null) {
                return;
            }
            Method detail = null;
            Method info = null;
            for (Method method : api.getClass().getMethods()) {
                if ("getRedPacketDetail".equals(method.getName())) {
                    detail = method;
                } else if ("getRedPacketInfo".equals(method.getName())) {
                    info = method;
                }
            }
            Method target = detail != null ? detail : info;
            if (target == null) {
                Logs.add("没有详情查询方法，红包只记笔数");
                MoneyStats.add("rp", orderNo, 0L, null);
                return;
            }
            Object[] argv = new Object[target.getParameterCount()];
            Class<?>[] types = target.getParameterTypes();
            boolean idUsed = false;
            for (int i = 0; i < types.length; i++) {
                if (types[i] == String.class) {
                    argv[i] = orderNo;
                } else if (types[i] == long.class || types[i] == Long.class) {
                    argv[i] = idUsed ? 0L : msgId;
                    idUsed = true;
                } else if (types[i] == int.class || types[i] == Integer.class) {
                    argv[i] = 0;
                } else {
                    argv[i] = null;
                }
            }
            Object request = target.invoke(api, argv);
            if (request == null) {
                MoneyStats.add("rp", orderNo, 0L, null);
                return;
            }
            Logs.add("查询红包详情 " + target.getName() + " orderNo=" + orderNo);
            if (!subscribeOnce(request, orderNo)) {
                MoneyStats.add("rp", orderNo, 0L, null);
            }
        } catch (Throwable t) {
            Logs.error("查询红包详情失败 " + t.getClass().getSimpleName());
            MoneyStats.add("rp", orderNo, 0L, null);
        }
    }

    private static boolean subscribeOnce(Object request, String orderNo) {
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
                            if ("onNext".equals(name) || "accept".equals(name)) {
                                Object arg = args != null && args.length > 0 ? args[0] : null;
                                String text = describe(arg);
                                long fen = MoneyStats.amountOf(arg);
                                if (fen <= 0) {
                                    fen = MoneyStats.parseFen(text);
                                }
                                if (fen > 0) {
                                    boolean added = MoneyStats.add("rp", orderNo, fen, null);
                                    Logs.add("红包详情金额 " + MoneyStats.yuan(fen)
                                            + (added ? "" : "（重复，未计数）"));
                                } else {
                                    Logs.add("详情结构: " + text);
                                    MoneyStats.add("rp", orderNo, 0L, null);
                                }
                            } else if ("onError".equals(name)) {
                                Logs.error("查询详情失败: " + describe(args != null && args.length > 0 ? args[0] : null));
                                MoneyStats.add("rp", orderNo, 0L, null);
                            }
                            return null;
                        });
                method.invoke(request, observer);
                return true;
            } catch (Throwable t) {
                Logs.error("订阅详情失败 " + t.getClass().getSimpleName());
            }
        }
        return false;
    }

    private static String describe(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Throwable) {
            Throwable t = (Throwable) value;
            return t.getClass().getName() + ": " + t.getMessage()
                    + (t.getCause() == null ? "" : " <- " + t.getCause().getClass().getName() + ": " + t.getCause().getMessage());
        }
        if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean) {
            return shorten(String.valueOf(value), 120);
        }
        // 字段分两批：短的（code / msg / status）先打，长的（authUrl 之类）截断放后面，
        // 免得像之前那样 400 字符全被一个 URL 吃满，看不到真正的错误码。
        StringBuilder shortFields = new StringBuilder();
        StringBuilder longFields = new StringBuilder();
        Class<?> type = value.getClass();
        int guard = 0;
        while (type != null && guard < 40) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (guard++ >= 40) {
                    break;
                }
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                String name = field.getName();
                if (name.length() <= 1) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object v = field.get(value);
                    if (!(v instanceof String || v instanceof Number || v instanceof Boolean)) {
                        continue;
                    }
                    String text = name + "=" + v;
                    if (text.length() > 60) {
                        longFields.append(shorten(text, 90)).append(", ");
                    } else {
                        shortFields.append(text).append(", ");
                    }
                } catch (Throwable ignored) {
                }
            }
            type = type.getSuperclass();
        }
        String text = value.getClass().getName() + "{" + shortFields + longFields + "}";
        return shorten(text, 700);
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "...";
    }

    private static Object[] buildOpenArgs(Method open, String orderNo, long msgId) {
        Class<?>[] types = open.getParameterTypes();
        Object[] argv = new Object[types.length];
        Logs.add("openRedPacket 参数 " + types.length + " 个: " + java.util.Arrays.toString(types));
        if (types.length == 6) {
            // 按声明类型填，不写死下标：标准形参是 (String orderNo, String openMode, long msgId, int, int, String version)。
            int strings = 0;
            boolean msgUsed = false;
            for (int i = 0; i < 6; i++) {
                Class<?> type = types[i];
                if (type == String.class || type == CharSequence.class) {
                    if (strings == 0) {
                        argv[i] = orderNo;
                        strings = 1;
                    } else if (i == 5) {
                        argv[i] = CLIENT_VERSION;
                    } else {
                        argv[i] = "0";
                    }
                } else if (type == long.class || type == Long.class) {
                    if (!msgUsed) {
                        argv[i] = msgId;
                        msgUsed = true;
                    } else {
                        argv[i] = 0L;
                    }
                } else if (type == int.class || type == Integer.class) {
                    argv[i] = 0;
                } else if (type == boolean.class || type == Boolean.class) {
                    argv[i] = false;
                }
            }
            return argv;
        }
        boolean orderUsed = false;
        boolean msgUsed = false;
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            if (type == String.class) {
                if (!orderUsed) {
                    argv[i] = orderNo;
                    orderUsed = true;
                } else {
                    argv[i] = "0";
                }
            } else if (type == long.class || type == Long.class) {
                if (!msgUsed) {
                    argv[i] = msgId;
                    msgUsed = true;
                } else {
                    argv[i] = 0L;
                }
            } else if (type == int.class || type == Integer.class) {
                argv[i] = 0;
            } else if (type == boolean.class || type == Boolean.class) {
                argv[i] = false;
            }
        }
        return argv;
    }

    private static long longOf(Method getter, Object target) {
        try {
            Object value = getter.invoke(target);
            if (value instanceof Number) {
                return ((Number) value).longValue();
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    private static String head(String text) {
        if (text == null) {
            return "null";
        }
        String trimmed = text.replace('\n', ' ');
        return trimmed.length() <= 180 ? trimmed : trimmed.substring(0, 180) + "...";
    }

    /**
     * 领取任务队列：单线程 + 按延迟调度。
     *
     * <p>之前每个红包都 {@code new Thread}，群聊里同时来几个红包就是几个线程，
     * 而领取本身要等 200~800ms 的随机延迟，这些线程全在 sleep 占栈。
     * 改成一个调度线程，延迟用 ScheduledExecutor 排队，线程数恒定。
     */
    private static final java.util.concurrent.ScheduledExecutorService CLAIM_POOL =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "doudi-claim");
                    t.setDaemon(true);
                    return t;
                }
            });

    private static void schedule(Runnable task, long delayMs) {
        try {
            CLAIM_POOL.schedule(new Runnable() {
                @Override
                public void run() {
                    try {
                        task.run();
                    } catch (Throwable t) {
                        Log.e(DouDiModule.TAG, "红包任务异常", t);
                    }
                }
            }, Math.max(0L, delayMs), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            // 队列满/线程池已关：直接同步跑，不能把红包丢了
            try {
                task.run();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 红包请求类里有一个静态无参方法，返回带 openRedPacket 的实例。 */
    private static Method findRedPacketEntry(String apkPath, ClassLoader classLoader) throws Exception {
        MethodDataList candidates = DexKit.findMethod(apkPath, new FindMethod()
                .matcher(new MethodMatcher().usingStrings(API_MARKERS)));
        for (int i = 0; i < candidates.size(); i++) {
            String className = ((MethodData) candidates.get(i)).getDeclaredClassName();
            Class<?> owner;
            try {
                owner = Class.forName(className, false, classLoader);
            } catch (Throwable t) {
                continue;
            }
            for (Method method : owner.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 0) {
                    continue;
                }
                if (hasMethod(method.getReturnType(), "openRedPacket")) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        throw new IllegalStateException("没有找到静态红包入口方法");
    }

    private static boolean hasMethod(Class<?> type, String name) {
        if (type == null) {
            return false;
        }
        for (Method method : type.getMethods()) {
            if (name.equals(method.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 模块 APK 里的 libdexkit.so 不在宿主进程的 native 搜索路径上，直接 create() 会抛
     * UnsatisfiedLinkError。这里把它从模块 APK 解到宿主的 code_cache 再 System.load。
     */
    static boolean loadDexKitNative(XposedModule module) {
        // 已经加载过就直接成功：红包、转账、骰子三个线程都会调这里，
        // 重复 System.load 同一个路径在部分 ROM 上会抛 UnsatisfiedLinkError，
        // 后果是后启动的功能（骰子）整个失效。
        if (sNativeLoaded) {
            return true;
        }
        // 红包和骰子分别在两个后台线程里启动，都会走到这里。
        // 不加锁的话两个线程可能同时解压同一个 libdexkit.so：
        // 内容交错写坏 → System.load 抛 UnsatisfiedLinkError；
        // 而坏文件长度非 0，下次启动的「已存在」判断会跳过重解，功能从此永久失效。
        synchronized (NATIVE_LOCK) {
            if (sNativeLoaded) {
                return true;
            }
            boolean ok = loadDexKitNativeLocked(module);
            if (ok) {
                sNativeLoaded = true;
            }
            return ok;
        }
    }

    /** 解压 native 库的全局锁，跨线程共用。 */
    private static final Object NATIVE_LOCK = new Object();

    private static volatile boolean sNativeLoaded;

    private static boolean loadDexKitNativeLocked(XposedModule module) {
        try {
            Context context = waitForApplication(5000);
            File baseDir;
            if (context != null) {
                baseDir = context.getCodeCacheDir();
            } else {
                String tmp = System.getProperty("java.io.tmpdir");
                if (tmp == null || tmp.isEmpty()) {
                    Log.w(TAG, "拿不到可写目录，无法解压 native 库");
                    return false;
                }
                baseDir = new File(tmp);
            }
            ApplicationInfo moduleInfo = module.getModuleApplicationInfo();
            if (moduleInfo == null || moduleInfo.sourceDir == null) {
                return false;
            }
            String abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "arm64-v8a";
            String entryName = "lib/" + abi + "/libdexkit.so";
            File dir = new File(baseDir, "doudi-native");
            if (!dir.exists() && !dir.mkdirs()) {
                return false;
            }
            File libFile = new File(dir, "libdexkit.so");
            if (!libFile.exists() || libFile.length() == 0) {
                // 先写临时文件再改名：这样其他线程永远看不到"写了一半"的 so，
                // 即使这边解压到一半被系统杀掉，也不会留下一个长度正常的坏文件。
                File tmpFile = new File(dir, "libdexkit.so.tmp");
                try (ZipFile zip = new ZipFile(moduleInfo.sourceDir)) {
                    ZipEntry entry = zip.getEntry(entryName);
                    if (entry == null) {
                        Log.e(TAG, "模块 APK 里没有 " + entryName);
                        return false;
                    }
                    try (InputStream in = zip.getInputStream(entry);
                         FileOutputStream out = new FileOutputStream(tmpFile)) {
                        byte[] buffer = new byte[8192];
                        int read;
                        while ((read = in.read(buffer)) > 0) {
                            out.write(buffer, 0, read);
                        }
                    }
                }
                if (tmpFile.length() == 0 || !tmpFile.renameTo(libFile)) {
                    tmpFile.delete();
                    Log.e(TAG, "native 库落地失败");
                    return false;
                }
            }
            System.load(libFile.getAbsolutePath());
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "加载 libdexkit.so 失败", t);
            return false;
        }
    }

    private static Context waitForApplication(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        for (int i = 0; System.currentTimeMillis() < deadline; i++) {
            Context context = currentApplication();
            if (context != null) {
                return context;
            }
            if (!com.doudi.module.util.Retry.pause(i, 250L)) {
                return null;
            }
        }
        return null;
    }

    private static Context currentApplication() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method method = activityThread.getDeclaredMethod("currentApplication");
            method.setAccessible(true);
            Object app = method.invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
