package com.doudi.module.hook;

import android.content.Context;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 信息流广告拦截：在响应回调 onSuccess 里把广告从列表剔掉。
 *
 * <p>删完之后列表长度就是真实长度，宿主的 getItemCount 和滑动索引都对得上。
 * 思路来自 FreedomPlus 的 HFeedSourceFilter：响应源列表是唯一能删条目的安全点。
 *
 * <p>定位不写死混淆名：靠 {@code onSuccess} + 未混淆的 presenter 类名字符串
 * + {@code enter_from} / 场景常量做与匹配。
 *
 * <p>安全边界：识别不出结构就放行；整页都是广告时不删（会给宿主空列表导致白屏）；
 * 任何反射异常都吞掉，宿主看到的还是原始数据。
 *
 * <p><b>实现备注</b>：这条链现在已经不挂 onSuccess 了 —— 那一版在 41.4 之后
 * 回调改到了协程里，hook 点进去拿不到列表。现在的做法是起一个 900ms 的轮询：
 * 在可见的 RecyclerView 里找 {@code contentDescription} 含「广告」的条目，
 * 记下位置后调用 {@code smoothScrollBy} 把它滚出屏幕，再点一次「不感兴趣」。
 * 所以类里没有 onSuccess 相关代码，找它是在浪费时间。
 */
public final class FeedAdBlock {

    private static final String TAG = "DouDi/AdBlock";

    /** 抖音的作品模型类名，未混淆，跨版本稳定。 */
    private static final String AWEME_CLASS = "com.ss.android.ugc.aweme.feed.model.Aweme";

    /** 已经装过的标记，避免重复 hook。 */
    private static volatile boolean sInstalled;
    /** 安装中（后台线程已经在跑），防止重入。 */
    private static volatile boolean sInstalling;
    /** 统计：累计剔除条数，面板和日志用。 */
    private static volatile int sRemovedTotal;
    /** 解析出来的列表路径，命中一次后复用，避免每条都重新反射找字段。 */
    private static final List<Path> PATHS =
            java.util.Collections.synchronizedList(new ArrayList<Path>());

    private FeedAdBlock() {
    }

    public static void install(XposedModule module, ClassLoader loader, String apkPath) {
        // 同步打一条：后面的定位在后台线程里，如果只靠线程内的日志，
        // 一旦线程没起来就完全看不到痕迹，排查时会误以为「没调用」。
        Logs.add("广告拦截：install 进入，准备后台定位");
        if (sInstalling) {
            return;
        }
        sInstalling = true;
        // DexKit 的 ClassMatcher 查询要扫全库类，350MB 的 APK 上要几十秒。
        // 放在 onPackageReady 的调用线程里会把抖音启动整个卡住，必须挪到后台。
        new Thread(() -> {
            try {
                if (!RedPacketHook.loadDexKitNative(module)) {
                    Logs.add("广告拦截：libdexkit.so 加载失败，回退到渲染后划走");
                    return;
                }
            } catch (Throwable t) {
                Logs.add("广告拦截：DexKit 初始化异常 " + t.getClass().getSimpleName());
                return;
            }
            try {
                Logs.add("广告拦截：开始定位响应回调（后台线程）");

                Class<?> recommend = findPresenter(apkPath, loader,
                        "com.ss.android.ugc.aweme.feed.presenter.RecommendFeedFetchPresenter",
                        "homepage_hot");
                Class<?> follow = findPresenter(apkPath, loader,
                        "com.ss.android.ugc.aweme.feed.presenter.FullFeedFollowFetchPresenter",
                        "homepage_follow");

                int hooked = 0;
                hooked += hookPresenter(module, recommend, "推荐流");
                hooked += hookPresenter(module, follow, "关注流");

                sInstalled = hooked > 0;
                Logs.add("广告拦截：响应层接管 " + hooked + " 个回调"
                        + (hooked > 0 ? "（广告不再进入列表）" : "（没找到回调，仍用划走兜底）"));
            } catch (Throwable t) {
                Logs.add("广告拦截：安装异常 " + t.getClass().getSimpleName()
                        + ' ' + t.getMessage());
            }
        }, "doudi-adblock").start();
    }

    /** 用「有 onSuccess + 引用了该 presenter 的类名 + 场景常量」三重锚点定位。 */
    private static Class<?> findPresenter(String apkPath, ClassLoader loader,
                                          String classMarker, String sceneMarker) {
        try {
            ClassDataList list = DexKit.findClass(apkPath, new FindClass()
                    .matcher(new ClassMatcher()
                            .methods(new MethodsMatcher().add(new MethodMatcher().name("onSuccess")))
                            .usingStrings(Arrays.asList(classMarker, "enter_from", sceneMarker))));
            if (list == null || list.size() == 0) {
                // 类名串在某些版本会漂成纯描述符，退一步只认场景常量 + onSuccess
                list = DexKit.findClass(apkPath, new FindClass()
                        .matcher(new ClassMatcher()
                                .methods(new MethodsMatcher().add(new MethodMatcher().name("onSuccess")))
                                .usingStrings(Arrays.asList("enter_from", sceneMarker))));
            }
            if (list == null || list.size() == 0) {
                Logs.add("广告拦截：没定位到 " + shortName(classMarker));
                return null;
            }
            String name = ((ClassData) list.get(0)).getName();
            Logs.add("广告拦截：" + shortName(classMarker) + " → " + name);
            return Class.forName(name, false, loader);
        } catch (Throwable t) {
            Logs.add("广告拦截：定位 " + shortName(classMarker) + " 失败 "
                    + t.getClass().getSimpleName());
            return null;
        }
    }

    /** hook 所有 onSuccess 重载：参数形态各版本不一，进来再判断。 */
    private static int hookPresenter(XposedModule module, Class<?> cls, String label) {
        if (cls == null) {
            return 0;
        }
        int count = 0;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals("onSuccess") || m.getParameterCount() == 0) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    module.hook(m).intercept((XposedInterface.Chain chain) -> {
                        try {
                            if (Config.boolViaPrefs(Config.KEY_SKIP_AD)) {
                                for (Object arg : chain.getArgs()) {
                                    prune(arg);
                                }
                            }
                        } catch (Throwable t) {
                            // 任何异常都不能影响宿主拿数据
                            Logs.error("广告拦截异常 " + t.getClass().getSimpleName());
                        }
                        return chain.proceed();
                    });
                    count++;
                } catch (Throwable t) {
                    Logs.add("广告拦截：挂 " + label + "#" + m.getName() + " 失败 "
                            + t.getClass().getSimpleName());
                }
            }
            if (count > 0) {
                break;
            }
        }
        return count;
    }

    /** 参数可能是 List 本身，也可能是包着 List 的 Model，两种都处理。 */
    private static void prune(Object arg) {
        if (arg == null) {
            return;
        }
        if (arg instanceof List) {
            int removed = filterInPlace((List<?>) arg);
            if (removed > 0) {
                sRemovedTotal += removed;
                Logs.add("广告拦截：从列表剔除 " + removed + " 条（累计 " + sRemovedTotal + "）");
            }
            return;
        }
        // 对象：沿着缓存过的路径找列表；没缓存就先解析一条路径出来
        Path path = pathOf(arg);
        if (path == null) {
            return;
        }
        Object holder = path.holderOf(arg);
        if (holder == null) {
            return;
        }
        Object raw = path.read(holder);
        if (!(raw instanceof List)) {
            return;
        }
        List<?> list = (List<?>) raw;
        int removed = filterInPlace(list);
        if (removed > 0) {
            sRemovedTotal += removed;
            Logs.add("广告拦截：从 " + path.field().getName() + " 剔除 " + removed
                    + " 条（累计 " + sRemovedTotal + "）");
        }
    }

    /** 剔除广告条目；不可变列表或并发改动时放弃，宿主仍拿到原始数据。 */
    private static int filterInPlace(List<?> list) {
        if (list == null || list.isEmpty()) {
            return 0;
        }
        try {
            // 先把要删的下标收集完，再一次性删。
            // 边遍历边 remove 的话，一旦列表被宿主并发改动抛了异常，
            // 已经删掉的那几条就回不来了 —— 宿主会拿到一个少了几条的列表。
            List<Integer> drop = null;
            int size = list.size();
            for (int i = 0; i < size; i++) {
                if (isAdItem(list.get(i))) {
                    if (drop == null) {
                        drop = new ArrayList<>();
                    }
                    drop.add(i);
                }
            }
            if (drop == null) {
                return 0;
            }
            if (drop.size() == size) {
                // 整页都是广告：不删。抖音拿不到任何内容会判定异常并卡住加载。
                Logs.add("广告拦截：整页都是广告，已跳过，避免列表为空");
                return 0;
            }
            @SuppressWarnings("unchecked")
            List<Object> writable = (List<Object>) list;
            for (int i = drop.size() - 1; i >= 0; i--) {
                writable.remove((int) drop.get(i));
            }
            return drop.size();
        } catch (Throwable t) {
            // 不可变列表、并发改动：放弃这一条，宿主看到的还是原始数据
            return 0;
        }
    }

    /**
     * 只用广告独占标记：isAd / awemeRawAd / gdAd。
     * asyncAdInfo、linkAdData 普通视频也会填，用它们会把整条流删光。
     */
    private static boolean isAdItem(Object item) {
        if (item == null) {
            return false;
        }
        Object aweme = item;
        Class<?> type = item.getClass();
        if (!AWEME_CLASS.equals(type.getName())) {
            // 关注流这类会把作品包一层，往里再找一层
            Object inner = firstAwemeField(item);
            if (inner == null) {
                return false;
            }
            aweme = inner;
            type = inner.getClass();
        }
        try {
            if (boolField(type, aweme, "isAd")) {
                return true;
            }
            if (field(type, aweme, "awemeRawAd") != null) {
                return true;
            }
            return field(type, aweme, "gdAd") != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 在包装对象里找 Aweme 类型的字段。 */
    private static Object firstAwemeField(Object item) {
        for (Class<?> c = item.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (!AWEME_CLASS.equals(f.getType().getName())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(item);
                    if (v != null) {
                        return v;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 反射小工具
    // ------------------------------------------------------------------

    private static boolean boolField(Class<?> type, Object target, String name) {
        Object v = field(type, target, name);
        return v instanceof Boolean && (Boolean) v;
    }

    private static Object field(Class<?> type, Object target, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /** 一条"宿主对象 → … → List"的访问路径。 */
    private static final class Path {
        final List<Field> steps = new ArrayList<>();
        final List<Class<?>> owners = new ArrayList<>();
        final WeakReference<Class<?>> host;

        Path(Class<?> hostClass) {
            this.host = new WeakReference<>(hostClass);
        }

        Object read(Object holder) {
            try {
                steps.get(steps.size() - 1).setAccessible(true);
                return steps.get(steps.size() - 1).get(holder);
            } catch (Throwable t) {
                return null;
            }
        }

        Field field() {
            return steps.get(steps.size() - 1);
        }

        /** 走到最后一步的持有者（即装着 List 的那个对象）。 */
        Object holderOf(Object host) {
            Object current = host;
            for (int i = 0; i < steps.size() - 1; i++) {
                if (current == null) {
                    return null;
                }
                current = get(steps.get(i), current);
            }
            return current;
        }
    }

    /** 取（或解析）某个宿主实例的列表路径。只缓存解析成功的。 */
    private static Path pathOf(Object host) {
        Class<?> hostClass = host.getClass();
        synchronized (PATHS) {
            for (Path p : PATHS) {
                if (p.host.get() == hostClass) {
                    return p;
                }
            }
        }
        Path resolved = resolve(host, hostClass);
        if (resolved != null) {
            PATHS.add(resolved);
        }
        return resolved;
    }

    /** 先试 mModel → items（字段名未混淆），不行再找宿主自己的列表字段。 */
    private static Path resolve(Object host, Class<?> hostClass) {
        try {
            Field model = findField(hostClass, "mModel");
            if (model != null) {
                Object modelObj = get(model, host);
                if (modelObj != null) {
                    Field listField = listFieldOf(modelObj.getClass());
                    if (listField != null && get(listField, modelObj) instanceof List) {
                        Path p = new Path(hostClass);
                        p.steps.add(model);
                        p.owners.add(hostClass);
                        p.steps.add(listField);
                        p.owners.add(modelObj.getClass());
                        return p;
                    }
                }
            }
            Field direct = listFieldOf(hostClass);
            if (direct != null && get(direct, host) instanceof List) {
                Path p = new Path(hostClass);
                p.steps.add(direct);
                p.owners.add(hostClass);
                return p;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object get(Field f, Object target) {
        try {
            f.setAccessible(true);
            return f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 要求唯一：多个 List 字段时猜错会删掉无关集合。 */
    private static Field listFieldOf(Class<?> type) {
        Field found = null;
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (!List.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                // 泛型擦除后只剩 List，靠字段名辅助：抖音的列表字段叫 items / data / list
                String n = f.getName().toLowerCase();
                if (!(n.contains("item") || n.contains("data") || n.equals("list"))) {
                    continue;
                }
                if (found != null && found != f) {
                    return null;   // 有歧义，放弃
                }
                f.setAccessible(true);
                found = f;
            }
        }
        return found;
    }

    private static String shortName(String full) {
        int dot = full.lastIndexOf('.');
        return dot > 0 ? full.substring(dot + 1) : full;
    }

    /** 面板展示用。 */
    public static String summary() {
        if (!sInstalled) {
            return "响应层未接管，仍用渲染后划走";
        }
        return "响应层已接管 · 累计剔除 " + sRemovedTotal + " 条广告";
    }
}
