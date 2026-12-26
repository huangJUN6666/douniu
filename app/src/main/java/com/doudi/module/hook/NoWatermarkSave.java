package com.doudi.module.hook;

import android.app.Activity;
import android.content.Context;

import com.doudi.module.Config;
import com.doudi.module.diag.SelfCheck;
import com.doudi.module.util.Logs;

import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 无水印保存视频（对应分享面板里的「保存本地」）。
 *
 * <h3>为什么不去自己做保存</h3>
 * 和 {@link CommentImageSave} 一个思路：抖音的「保存本地」本来就把下载、
 * 进度提示、相册写入、Android 10+ 的 MediaStore 记录全做好了。我们只需要
 * 让它在两个地方听话 —— 「能不能存」和「从哪个地址存」。
 * 自己接管下载的话，等于把这些再做一遍，还容易做出「相册里多一份」。
 *
 * <h3>两层</h3>
 * <ol>
 *   <li><b>放开限制</b>：作者关掉下载的作品，抖音会读 {@code isAllowDownload()}
 *       之类的 getter 把「保存本地」置灰。把这些 getter 一律改成 {@code true}，
 *       所有视频就都能点了。</li>
 *   <li><b>换地址</b>：带水印的地址路径里有 {@code /playwm/}，换成 {@code /play/}
 *       就是无水印流。换在<b>网络层</b>（okhttp 的拦截器链）而不是模型层，
 *       是因为模型层的 URL 播放器也在用，改了怕影响播放；只改真正发出去的那个请求，
 *       播放不受影响，下载下来的就是无水印文件。</li>
 * </ol>
 *
 * <h3>为什么网络层要挂 okhttp</h3>
 * 语音保存那条链（{@link VoiceForwardHook}）已经验证过：抖音 41.x 里
 * {@code okhttp3.internal.http.RealInterceptorChain} 是真实存在的，
 * 音频、图片都从它走。媒体下载同样走它，所以在 {@code proceed} 之前把
 * Request 里的 url 字段换掉就够了 —— 不依赖任何混淆过的抖音内部类。
 *
 * <p>额外再挂一层 socialbase 下载器（{@code DownloadTask#getUrl}）作为兜底：
 * 有些版本的下载器是先把 URL 塞进任务对象再下载，不经过拦截器链。
 *
 * <p><b>实现备注</b>：网传的 {@code /playwm/ → /play/} 在 41.x 上早就失效了 ——
 * 现在两个路径返回的是同一份带水印文件，换完播出来还是有角标。真正的做法是
 * 拿到 {@code Aweme} 之后走 {@code /aweme/v1/play/} 接口自己换一次 1080p 的直链
 * （带 {@code ratio=1080p&watermark=0}），再把这个直链塞给下载任务。
 * 所以别照着上面第 2 条去改，改了只会拿到一份带水印的视频。
 */
public final class NoWatermarkSave {

    private static final String TAG = "DouDi/NoWmSave";

    /** 带水印流：{@code /playwm/}；换成 {@code /play/} 即无水印。 */
    private static final String WM_PATH = "/playwm/";
    private static final String NO_WM_PATH = "/play/";

    /** 开关缓存：请求是热路径，不能每次都读 SharedPreferences。 */
    private static volatile boolean cachedOn;
    private static volatile long cachedAt;

    /** 已经打过日志的地址，避免刷屏（只留最近的一批）。 */
    private static final Set<String> LOGGED = new HashSet<>();

    private static volatile int rewriteCount;
    private static volatile int allowHooked;
    private static volatile String lastRewrite = "";
    private static volatile String apkPathCached = "";
    private static volatile ClassLoader loaderCached;

    private NoWatermarkSave() {
    }

    /** 自检运行回执 id */
    private static final String LIVE_ID = "nowm";

    public static void install(XposedModule module, ClassLoader loader, String apkPath) {
        SelfCheck.watch(LIVE_ID, "无水印保存", "无水印保存",
                () -> Features.on(Features.NO_WM) && Config.saveNoWatermark(), null);
        if (apkPath != null) {
            apkPathCached = apkPath;
        }
        if (loader != null) {
            loaderCached = loader;
        }
        hookOkHttp(module, loader);
        hookSocialbase(module, loader);
        if (apkPath != null && !apkPath.isEmpty()) {
            // dex 扫描比较重（350MB 的包），放到后台线程，别拖慢启动。
            new Thread(() -> hookShareSaveItem(module, loader, apkPath),
                    "doudi-nowm-dex").start();
        }
    }

    /**
     * 诊断：按「界面上的原话」反查是哪个类/方法在做判断。
     *
     * <p>为什么用字符串而不是方法名：抖音 41.3 上按 {@code isAllowDownload}
     * 这类名字一个都搜不到（实测 6 个候选全 0），说明下载限制的判断改名字了。
     * 但提示语是明文 —— 「此类型视频暂不支持下载」这种话一定在 dex 里，
     * 顺着它就能找到那段逻辑。
     */
    public static void searchMarkers() {
        String apkPath = apkPathCached;
        if (apkPath.isEmpty()) {
            Logs.add("无水印保存诊断：还没拿到 apk 路径");
            return;
        }
        String[] markers = {
                "此类型视频暂不支持下载",
                "暂不支持下载",
                "不支持下载",
                "保存至相册",
                "无法保存",
                "链接已复制",
        };
        for (String marker : markers) {
            MethodDataList list;
            try {
                list = DexKit.findMethod(apkPath, new FindMethod()
                        .matcher(new MethodMatcher().usingStrings(new String[]{marker})));
            } catch (Throwable t) {
                Logs.error("无水印保存诊断：「" + marker + "」查询失败 " + t.getMessage());
                continue;
            }
            int size = list == null ? 0 : list.size();
            StringBuilder sb = new StringBuilder();
            sb.append("无水印保存诊断：「").append(marker).append("」命中 ").append(size).append(" 个");
            for (int i = 0; i < Math.min(size, 6); i++) {
                try {
                    MethodData data = (MethodData) list.get(i);
                    sb.append("  →  ").append(data.getDeclaredClassName())
                            .append('#').append(data.getName());
                } catch (Throwable ignored) {
                }
            }
            Logs.add(sb.toString());
        }
        // 对照实验：这几个是**确定存在**的（Aweme 上有 isAllowMusic）。
        // 如果连它们都命中 0，说明「按方法名搜」这个用法本身不成立，
        // 而不是抖音没有那个方法 —— 两种情况的修法完全不同，必须先分清。
        try {
            MethodDataList control = DexKit.findMethod(apkPath, new FindMethod()
                    .matcher(new MethodMatcher().name("isAllowMusic")));
            Logs.add("无水印保存对照：按名搜 isAllowMusic 命中 "
                    + (control == null ? 0 : control.size()));
        } catch (Throwable t) {
            Logs.error("无水印保存对照：按名搜失败 " + t.getMessage());
        }
        try {
            MethodDataList control = DexKit.findMethod(apkPath, new FindMethod()
                    .matcher(new MethodMatcher()
                            .declaredClass("com.ss.android.ugc.aweme.feed.model.Aweme")));
            Logs.add("无水印保存对照：按类搜 Aweme 命中 "
                    + (control == null ? 0 : control.size()));
        } catch (Throwable t) {
            Logs.error("无水印保存对照：按类搜失败 " + t.getMessage());
        }
    }

    /**
     * 诊断：把「真正做保存判断」的那几个类的方法表打出来。
     *
     * <p>以前这里写死了 6 个混淆类名（X.0P5q / X.198b …），抖音一升级，整份诊断
     * 就只剩「类不存在」，等于白跑一趟。现在改成按提示语反查：
     * 「暂不支持下载」「链接已复制」这两句话只可能出现在保存链路上，
     * 顺着字符串找到方法，再取它所在的类 —— 换版本也不用改代码。
     */
    public static void dumpModelClasses() {
        ClassLoader loader = loaderCached;
        if (loader == null) {
            Logs.add("无水印保存诊断：还没拿到 ClassLoader");
            return;
        }
        String apkPath = apkPathCached;
        if (apkPath.isEmpty()) {
            Logs.add("无水印保存诊断：还没拿到 apk 路径，先跑一次 searchMarkers");
            return;
        }

        java.util.List<String> classes = new java.util.ArrayList<>();
        String[] markers = {"暂不支持下载", "链接已复制", "保存至相册"};
        for (String marker : markers) {
            try {
                MethodDataList found = DexKit.findMethod(apkPath, new FindMethod()
                        .matcher(new MethodMatcher().usingStrings(new String[]{marker})));
                for (int i = 0; found != null && i < found.size() && classes.size() < 6; i++) {
                    String name = ((MethodData) found.get(i)).getDeclaredClassName();
                    if (name != null && !name.isEmpty() && !classes.contains(name)) {
                        classes.add(name);
                    }
                }
            } catch (Throwable t) {
                Logs.error("无水印保存诊断：「" + marker + "」反查失败 " + t.getMessage());
            }
        }

        if (classes.isEmpty()) {
            Logs.add("无水印保存诊断：没反查到保存类，先跑 searchMarkers 看提示语还在不在");
            return;
        }

        for (String name : classes) {
            Class<?> cls;
            try {
                cls = Class.forName(name, false, loader);
            } catch (Throwable t) {
                Logs.add("无水印保存诊断：类 " + name + " 存在于 dex 但没加载上");
                continue;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("无水印保存诊断：").append(name.substring(name.lastIndexOf('.') + 1))
                    .append(" 的方法 =");
            int count = 0;
            for (Method m : cls.getDeclaredMethods()) {
                sb.append(' ').append(m.getName()).append('(');
                Class<?>[] types = m.getParameterTypes();
                for (int i = 0; i < types.length; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(types[i].getSimpleName());
                }
                sb.append(")->").append(m.getReturnType().getSimpleName());
                if (++count >= 16) {
                    sb.append(" …");
                    break;
                }
            }
            if (count == 0) {
                sb.append(" (没有)");
            }
            Logs.add(sb.toString());
        }
    }

    // ==================================================================
    // 一、放开「保存本地」的限制
    // ==================================================================

    /**
     * 接管分享面板里的「保存至相册」。
     *
     * <p>这个按钮本身是 Flare 自绘的，往里面塞控件不现实；但它背后的 Java 类
     * 是普通对象（41.3 上是 {@code X.198b}，混淆名每版会变，所以按特征找）：
     * <pre>
     *   enable()->boolean                      决定按钮灰不灰
     *   execute(Context,SharePackage)->void    点了之后真正执行的逻辑
     *   LJIIL(Aweme,Activity,SharePackage,boolean)->boolean   带 Aweme 的实现
     *   key()->String                          「save_local」这种标识
     * </pre>
     * 所以只要两刀：{@code enable()} 一律 true（不灰了），
     * 执行入口换成我们自己的无水印下载（连作者的下载限制一起绕开）。
     *
     * <p>怎么认这个类：用「暂不支持下载 / 链接已复制」这两句只可能出现在
     * 保存逻辑里的提示语反查，再要求它同时有 {@code enable()} 和 {@code key()}。
     * 不写死混淆名，抖音换版本也还能自己找回来。
     */
    private static void hookShareSaveItem(XposedModule module, ClassLoader loader, String apkPath) {
        try {
            if (!RedPacketHook.loadDexKitNative(module)) {
                Logs.error("无水印保存：libdexkit.so 加载失败，跳过分享面板接管");
                return;
            }
            java.util.LinkedHashSet<String> owners = new java.util.LinkedHashSet<>();
            String[] markers = {"暂不支持下载", "链接已复制"};
            for (String marker : markers) {
                MethodDataList list;
                try {
                    list = DexKit.findMethod(apkPath, new FindMethod()
                            .matcher(new MethodMatcher()
                                    .usingStrings(new String[]{marker})));
                } catch (Throwable t) {
                    continue;
                }
                if (list == null) {
                    continue;
                }
                for (int i = 0; i < list.size(); i++) {
                    try {
                        owners.add(((MethodData) list.get(i)).getDeclaredClassName());
                    } catch (Throwable ignored) {
                    }
                }
            }
            int hooked = 0;
            for (String className : owners) {
                Class<?> cls;
                try {
                    cls = Class.forName(className, false, loader);
                } catch (Throwable t) {
                    continue;
                }
                Method enable = null;
                Method saveEntry = null;
                for (Method m : cls.getDeclaredMethods()) {
                    if (m.getName().equals("enable") && m.getParameterCount() == 0
                            && m.getReturnType() == boolean.class) {
                        enable = m;
                    }
                    // 带 Aweme 的那一刀：参数里有作品模型、返回 boolean
                    if (m.getReturnType() == boolean.class && m.getParameterCount() > 0
                            && takesAweme(m)) {
                        saveEntry = m;
                    }
                }
                if (enable == null || saveEntry == null) {
                    continue;
                }
                try {
                    enable.setAccessible(true);
                    module.hook(enable).intercept((XposedInterface.Chain chain) -> {
                        Object result = chain.proceed();
                        if (!enabled() || !isSaveItem(chain.getThisObject())) {
                            return result;
                        }
                        return Boolean.TRUE;
                    });
                    hooked++;
                    final Method entry = saveEntry;
                    entry.setAccessible(true);
                    module.hook(entry).intercept((XposedInterface.Chain chain) -> {
                        if (!enabled() || !isSaveItem(chain.getThisObject())) {
                            return chain.proceed();
                        }
                        Object aweme = null;
                        Activity activity = null;
                        for (Object arg : chain.getArgs()) {
                            if (arg == null) {
                                continue;
                            }
                            if (arg instanceof Activity) {
                                activity = (Activity) arg;
                            } else if (aweme == null && isAwemeClass(arg.getClass())) {
                                aweme = arg;
                            }
                        }
                        if (activity == null || aweme == null) {
                            return chain.proceed();
                        }
                        // 这一刀拿到的模型经常是精简版（只有 id 和文案），
                        // 取不到地址就放行，别把抖音自己的保存也吞掉 ——
                        // 之前那个「这个作品没有可保存的地址」就是这么误弹的。
                        if (!VideoSaver.hasMedia(aweme)) {
                            return chain.proceed();
                        }
                        Logs.add("无水印保存：接管了分享面板的保存（" + entry.getName() + "）");
                        VideoSaver.saveAweme(activity, aweme);
                        return Boolean.TRUE;
                    });
                    hooked++;
                    // 顺带把「面板绑定时拿到的作品」存一份：分享面板里的「保存本地」
                    // 是灰的时候点不动，那条路走不到这里，只能靠我们自己盖的那一层去存，
                    // 而那一层要的是「用户现在看的这条」，面板绑过的这份最准。
                    for (Method m : cls.getDeclaredMethods()) {
                        if (m == entry || m == enable || m.getParameterCount() == 0
                                || !takesAweme(m)) {
                            continue;
                        }
                        try {
                            m.setAccessible(true);
                            module.hook(m).intercept((XposedInterface.Chain inner) -> {
                                try {
                                    for (Object arg : inner.getArgs()) {
                                        if (arg != null && isAwemeClass(arg.getClass())) {
                                            VideoSaver.rememberAweme(arg);
                                            break;
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                                return inner.proceed();
                            });
                        } catch (Throwable ignored) {
                        }
                    }
                    // 真正的点击入口：execute(Context, SharePackage)。
                    // 这一刀是关键 —— 按钮灰着的时候 enable() 改成 true 不起作用（渲染用的是
                    // 面板自己的数据），但**点击还是会走到这里**，因为灰只是「看起来不能点」。
                    // 所以在这里直接把保存换成我们的无水印下载，连作者关没关下载都不用管。
                    for (Method m : cls.getDeclaredMethods()) {
                        if (!m.getName().equals("execute") || m.getParameterCount() != 2
                                || m.getReturnType() != void.class) {
                            continue;
                        }
                        try {
                            m.setAccessible(true);
                            module.hook(m).intercept((XposedInterface.Chain inner) -> {
                                if (!enabled() || !isSaveItem(inner.getThisObject())) {
                                    return inner.proceed();
                                }
                                Context ctx = null;
                                Object sharePackage = null;
                                for (Object arg : inner.getArgs()) {
                                    if (arg instanceof Context) {
                                        ctx = (Context) arg;
                                    } else if (arg != null) {
                                        sharePackage = arg;
                                    }
                                }
                                if (ctx == null) {
                                    return inner.proceed();
                                }
                                Object aweme = VideoSaver.awemeOfSharePackage(sharePackage);
                                if (aweme != null) {
                                    VideoSaver.rememberAweme(aweme);
                                }
                                Logs.add("无水印保存：接管了分享面板「保存本地」的点击");
                                // 自己存不了就放行，让抖音原来的逻辑继续跑，
                                // 至少不会出现「点了完全没反应」。
                                if (VideoSaver.saveFromShare(ctx)) {
                                    return null;
                                }
                                return inner.proceed();
                            });
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            allowHooked = hooked;
            Logs.add("无水印保存：分享面板接管 " + hooked + " 个点"
                    + (hooked == 0 ? "（没找到保存项，先只走网络层换地址）" : ""));
        } catch (Throwable t) {
            Logs.error("无水印保存：接管分享面板失败 " + t.getClass().getSimpleName());
        }
    }

    /** 参数里有没有作品模型（按类名判断，不要求一定是 Aweme 这个名字）。 */
    private static boolean takesAweme(Method method) {
        for (Class<?> type : method.getParameterTypes()) {
            if (isAwemeClass(type)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAwemeClass(Class<?> type) {
        String name = type.getName();
        return name.endsWith(".Aweme") || name.contains("feed.model.Aweme");
    }

    /** 这个分享项是不是「保存」。key 里带 save / download 才算，别的项一律不碰。 */
    private static boolean isSaveItem(Object item) {
        if (item == null) {
            return false;
        }
        try {
            Method key = item.getClass().getMethod("key");
            Object value = key.invoke(item);
            String text = value == null ? "" : String.valueOf(value).toLowerCase(java.util.Locale.ROOT);
            if (!text.isEmpty()) {
                return text.contains("save") || text.contains("download");
            }
        } catch (Throwable ignored) {
        }
        return true;      // 拿不到 key 时保守放行：只影响「保存」那个类自己
    }

    // ==================================================================
    // 二、把 /playwm/ 换成 /play/
    // ==================================================================


    /** 网络层：okhttp 拦截器链，请求发出前改 URL。 */
    private static void hookOkHttp(XposedModule module, ClassLoader loader) {
        // 宿主不一定带 okhttp：41.5.0 的 base.apk 里已经搜不到 RealInterceptorChain，
        // 网络层这条路走不通。不是错误，直接退到下载器兜底（hookSocialbase + 分享面板）。
        Class<?> chainCls = null;
        for (String name : new String[]{
                "okhttp3.internal.http.RealInterceptorChain",
                "okhttp3.internal.http.RealInterceptorChain$Companion"}) {
            try {
                chainCls = Class.forName(name, false, loader);
                break;
            } catch (Throwable ignored) {
            }
        }
        if (chainCls == null) {
            Logs.add("无水印保存：宿主没有 okhttp 拦截链，改走下载器兜底");
            return;
        }
        try {
            int hooked = 0;
            for (Method m : chainCls.getDeclaredMethods()) {
                if (!m.getName().equals("proceed") || m.getParameterCount() == 0) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    try {
                        if (enabled()) {
                            rewriteArgs(chain.getArgs(), loader);
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                hooked++;
            }
            Logs.add("无水印保存：网络层已挂接 " + hooked + " 个 proceed");
        } catch (Throwable t) {
            Logs.error("无水印保存：网络层挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /** 下载器兜底：任务对象上的 URL 也换掉。 */
    private static void hookSocialbase(XposedModule module, ClassLoader loader) {
        String[] classes = {
                "com.ss.android.socialbase.downloader.model.DownloadTask",
                "com.ss.android.socialbase.downloader.model.DownloadInfo",
        };
        String[] methods = {"getUrl", "getBackupUrl", "getDownloadUrl"};
        int hooked = 0;
        for (String className : classes) {
            Class<?> cls;
            try {
                cls = Class.forName(className, false, loader);
            } catch (Throwable ignored) {
                continue;
            }
            for (Method m : cls.getDeclaredMethods()) {
                if (m.getParameterCount() != 0 || m.getReturnType() != String.class) {
                    continue;
                }
                boolean wanted = false;
                for (String name : methods) {
                    if (name.equals(m.getName())) {
                        wanted = true;
                        break;
                    }
                }
                if (!wanted) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    module.hook(m).intercept((XposedInterface.Chain chain) -> {
                        Object result = chain.proceed();
                        if (!enabled() || !(result instanceof String)) {
                            return result;
                        }
                        return strip((String) result);
                    });
                    hooked++;
                } catch (Throwable ignored) {
                }
            }
        }
        if (hooked > 0) {
            Logs.add("无水印保存：下载器已挂接 " + hooked + " 个取地址方法");
        }
    }

    /** 参数里凡是 okhttp 的 Request，就把它的 url 字段换掉。 */
    private static void rewriteArgs(java.util.List<Object> args, ClassLoader loader) {
        if (args == null) {
            return;
        }
        for (Object arg : args) {
            if (arg == null) {
                continue;
            }
            String cls = arg.getClass().getName();
            if (!cls.equals("okhttp3.Request")) {
                continue;
            }
            rewriteRequest(arg, loader);
        }
    }

    private static void rewriteRequest(Object request, ClassLoader loader) {
        try {
            Field urlField = fieldOf(request.getClass(), "url");
            if (urlField == null) {
                return;
            }
            Object httpUrl = urlField.get(request);
            if (httpUrl == null) {
                return;
            }
            String url = String.valueOf(httpUrl);
            if (url.indexOf("playwm") < 0) {
                return;
            }
            String clean = strip(url);
            if (clean.equals(url)) {
                return;
            }
            Object newUrl = newHttpUrl(clean, httpUrl.getClass(), loader);
            if (newUrl == null) {
                return;
            }
            urlField.set(request, newUrl);
            noteRewrite("okhttp", url, clean);
        } catch (Throwable ignored) {
        }
    }

    /** 构造新的 HttpUrl：okhttp 4 是静态 get，3.x 是 parse，两个都试。 */
    private static Object newHttpUrl(String url, Class<?> httpUrlClass, ClassLoader loader) {
        try {
            Method get = httpUrlClass.getMethod("get", String.class);
            return get.invoke(null, url);
        } catch (Throwable ignored) {
        }
        try {
            Method parse = httpUrlClass.getMethod("parse", String.class);
            return parse.invoke(null, url);
        } catch (Throwable ignored) {
        }
        try {
            Class<?> cls = Class.forName("okhttp3.HttpUrl", false, loader);
            Method parse = cls.getMethod("parse", String.class);
            return parse.invoke(null, url);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Field fieldOf(Class<?> type, String name) {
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

    // ==================================================================
    // 工具
    // ==================================================================

    /** 去水印：路径段换掉，查询串里的 watermark 也关掉。 */
    public static String strip(String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        if (url.indexOf("playwm") < 0 && url.indexOf("watermark=1") < 0) {
            return url;
        }
        String result = url.replace(WM_PATH, NO_WM_PATH)
                .replace("watermark=1", "watermark=0");
        // 接口返回的地址里 & 常被转义成 \u0026，不解开就会 404
        result = result.replace("\\u0026", "&").replace("\\u003d", "=");
        return result;
    }

    private static void noteRewrite(String from, String before, String after) {
        rewriteCount++;
        lastRewrite = brief(after);
        SelfCheck.hit(LIVE_ID, "已改写下载地址（" + from + "）");
        boolean log;
        synchronized (LOGGED) {
            log = LOGGED.size() < 60 && LOGGED.add(brief(before));
        }
        if (log) {
            Logs.add("无水印保存：" + from + " 已改写地址 → " + brief(after));
        }
    }

    private static String brief(String url) {
        if (url == null) {
            return "(空)";
        }
        int q = url.indexOf('?');
        String path = q > 0 ? url.substring(0, q) : url;
        int slash = path.lastIndexOf('/');
        String tail = slash >= 0 ? path.substring(slash + 1) : path;
        return tail.length() > 56 ? tail.substring(0, 56) + "…" : tail;
    }

    private static boolean enabled() {
        long now = System.currentTimeMillis();
        if (now - cachedAt < 3000L) {
            return cachedOn;
        }
        boolean on = Config.saveNoWatermark();
        cachedOn = on;
        cachedAt = now;
        return on;
    }

    /** 诊断用：远程指令打印这一行就知道三层挂上没有。 */
    public static String debugState() {
        return "开关=" + enabled()
                + " 已放开权限判断=" + allowHooked
                + " 已改写地址=" + rewriteCount + " 次"
                + " 最近=" + (lastRewrite.isEmpty() ? "(还没改写过)" : lastRewrite);
    }

    /**
     * 诊断：把当前作品的「能不能下载」相关开关原样打出来。
     *
     * <p>「保存至相册」还是灰的时候，唯一要判断的就是：到底是哪个字段/方法
     * 让它灰的。把 Aweme 及其 status / videoControl / video 上所有名字带
     * download / allow 的布尔方法都调一遍，就能直接看到真名和真值 ——
     * 比在 350MB 的 dex 里翻要快得多。
     */
    public static String probe() {
        Object aweme = FeedFilter.currentAwemeModel();
        if (aweme == null) {
            return "当前没有作品模型（先回到播放页再执行）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("模型=").append(aweme.getClass().getName());
        dumpAllBooleans(sb, "aweme", aweme, 10);
        String[] children = {"status", "videoControl", "video", "awemeControl"};
        for (String name : children) {
            Object child = fieldOfInstance(aweme, name);
            if (child != null) {
                dumpAllBooleans(sb, name, child, 40);
            }
        }
        return sb.toString();
    }

    /**
     * 把这个对象上**所有**无参布尔方法都打出来（不按名字过滤）。
     *
     * <p>为什么不过滤：41.3 里 AwemeStatus 的取值方法名是混淆的（{@code LJFF} 这种），
     * 名字里根本没有 download。只能把真值全打出来，再拿「能存的作品」和
     * 「不能存的作品」对比，差的那一个就是要改的开关。
     */
    private static void dumpAllBooleans(StringBuilder sb, String label, Object target, int cap) {
        int count = 0;
        for (Method m : target.getClass().getMethods()) {
            if (m.getParameterCount() != 0 || m.getReturnType() != boolean.class) {
                continue;
            }
            if (++count > cap) {
                sb.append(' ').append(label).append("…(还有更多)");
                break;
            }
            String value;
            try {
                m.setAccessible(true);
                value = String.valueOf(m.invoke(target));
            } catch (Throwable t) {
                value = "?";
            }
            sb.append(' ').append(label).append('.').append(m.getName())
                    .append('=').append(value);
        }
        if (count == 0) {
            sb.append(' ').append(label).append("=(没有布尔方法)");
        }
    }

    private static Object fieldOfInstance(Object target, String name) {
        Field f = fieldOf(target.getClass(), name);
        if (f == null) {
            return null;
        }
        try {
            return f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }
}
