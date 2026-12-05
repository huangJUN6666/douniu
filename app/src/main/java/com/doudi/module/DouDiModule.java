package com.doudi.module;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * 抖牛 - 抖音增强模块入口（libxposed API 102）。
 *
 * 支持两个宿主：抖音（com.ss.android.ugc.aweme）和抖音极速版
 * （com.ss.android.ugc.aweme.lite）。两者是同一套代码裁剪出来的包，
 * 类名结构基本一致，但极速版功能少 —— 所以这里按宿主分级安装：
 * 极速版只装核心（面板 / 红包 / 转账 / 相册），跳过依赖正式版特有类的重模块。
 *
 * <p><b>关于混淆</b>：入口类名可以随便改。框架是扫 dex 里所有 XposedModule 子类来定位入口的，
 * java_init.list 只是给旧版 Vector 兜底，改不改都不影响加载。
 */
public final class DouDiModule extends XposedModule {

    public static final String TAG = "DouDi";

    /** 抖音 */
    public static final String PKG_DOUYIN = "com.ss.android.ugc.aweme";
    /** 抖音极速版 */
    public static final String PKG_LITE = "com.ss.android.ugc.aweme.lite";
    /** 兼容旧引用 */
    public static final String TARGET_PACKAGE = PKG_DOUYIN;

    /** 当前注入的宿主包名；面板、日志目录、版本号都要用真实值，不能写死。 */
    private static volatile String sPackage = PKG_DOUYIN;

    private static volatile DouDiModule instance;
    /** Vector 会对同一个包触发多次 onPackageReady，功能只能装一遍，否则 hook 会叠层。 */
    private static final java.util.concurrent.atomic.AtomicBoolean INSTALLED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    public static DouDiModule get() {
        return instance;
    }

    /** 当前宿主包名。 */
    public static String hostPackage() {
        return sPackage;
    }

    // 极速版和正式版走两套独立的 hook 表，由下面的 LITE_ONLY 白名单决定；
    // 这里的包名比较只用于日志前缀，别拿它当功能开关。
    /** 是否抖音极速版。 */
    public static boolean isLite() {
        return PKG_LITE.equals(sPackage);
    }

    /** 是否本模块支持的宿主。 */
    public static boolean isTarget(String packageName) {
        return PKG_DOUYIN.equals(packageName) || PKG_LITE.equals(packageName);
    }

    /** 版本闸门的「只记一次」标记：每个进程第一次对不上时写一条就够。 */
    private static final java.util.concurrent.atomic.AtomicBoolean GATE_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** 宿主的 versionCode；拿不到返回 -1（-1 一定不在支持列表里，等于拒绝注入）。 */
    private static long versionCodeOf(PackageReadyParam param, String pkg) {
        try {
            long code = reflectLong(param.getApplicationInfo(), "longVersionCode");
            if (code > 0) {
                return code;
            }
            code = reflectLong(param.getApplicationInfo(), "versionCode");
            if (code > 0) {
                return code;
            }
        } catch (Throwable ignored) {
        }
        // 退路：走 PackageManager 再问一次
        try {
            android.content.Context ctx = Config.context();
            if (ctx != null) {
                Object info = ctx.getPackageManager().getPackageInfo(pkg, 0);
                long code = reflectLong(info, "longVersionCode");
                if (code > 0) {
                    return code;
                }
                return reflectLong(info, "versionCode");
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private static String versionNameOf(PackageReadyParam param) {
        try {
            Object info = param.getApplicationInfo();
            java.lang.reflect.Field f = info.getClass().getField("versionName");
            Object v = f.get(info);
            return v == null ? "?" : String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 反射读一个数字字段。编译用的 android.jar 是精简 stub，这些字段只能运行时读。 */
    private static long reflectLong(Object target, String name) {
        if (target == null) {
            return -1L;
        }
        try {
            java.lang.reflect.Field f = target.getClass().getField(name);
            Object v = f.get(target);
            return v instanceof Number ? ((Number) v).longValue() : -1L;
        } catch (Throwable t) {
            return -1L;
        }
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        instance = this;
        Log.i(TAG, "模块已加载 process=" + param.getProcessName()
                + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!isTarget(param.getPackageName()) || !param.isFirstPackage()) {
            return;
        }

        // 先接上配置：下面无论走哪条路都要写文件日志，
        // 而 Logs 要靠 Config 拿到宿主上下文，attach 之前写不进沙盒。
        Config.attach(this);

        // 版本闸门：只在实测过的宿主版本上注入。
        // 抖音一升级，混淆映射整体变化，继续注入只会产生「功能静默失效」或者「把宿主改崩」，
        // 这两种都比「直接不生效」难排查得多。对不上就一个 hook 都不装，等模块更新。
        long hostCode = versionCodeOf(param, param.getPackageName());
        // 读不到版本号时放行：这是「拿不到信息」而不是「版本不对」。
        // 两者混在一起的话，一旦某个机型/时序下 ApplicationInfo 是空的，
        // 模块会在本来支持的版本上整个失效，用户看到的就是「装了什么都没有」。
        boolean codeKnown = hostCode > 0;
        if (codeKnown && !com.doudi.module.hook.VersionGate.allowed(
                param.getPackageName(), hostCode)) {
            if (GATE_LOGGED.compareAndSet(false, true)) {
                String hostName = versionNameOf(param);
                Log.w(TAG, "宿主版本不支持，跳过注入 v" + hostName + " (" + hostCode + ")");
                com.doudi.module.util.Logs.add("宿主版本不支持：v" + hostName + " (" + hostCode
                        + ")  支持列表=" + com.doudi.module.hook.VersionGate.expected(
                                param.getPackageName())
                        + "  请更新模块");
            }
            // 心跳照发：模块 App 要能看到「模块是活的，只是版本对不上」，
            // 而不是显示成「未激活」让人以为没勾选作用域。
            reportAlive(param.getPackageName());
            return;
        }
        if (!codeKnown && GATE_LOGGED.compareAndSet(false, true)) {
            com.doudi.module.util.Logs.add("读不到宿主版本号，按放行处理（版本闸门未生效）");
        }

        if (!INSTALLED.compareAndSet(false, true)) {
            Log.i(TAG, "功能已安装过，跳过重复安装 classLoader=" + param.getClassLoader());
            return;
        }
        sPackage = param.getPackageName();
        boolean lite = isLite();
        Log.i(TAG, "命中宿主 " + sPackage + (lite ? "（极速版）" : "") + "，开始安装功能");

        // 上报「已激活」心跳：模块 App 首页靠这个时间戳判断模块是否真的跑起来了。
        // 模块 App 读不到抖音进程，只能让这边主动写一笔回来。
        reportAlive(param.getPackageName());

        // ---------- 两个宿主都装：面板入口、红包、转账、相册回传 ----------
        try {
            com.doudi.module.hook.SettingsEntryHook.install(this, param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "设置页入口安装失败", t);
        }

        try {
            com.doudi.module.hook.RedPacketHook.install(this, param);
        } catch (Throwable t) {
            Log.e(TAG, "红包功能安装失败", t);
        }

        try {
            com.doudi.module.hook.TransferHook.install(this, param);
        } catch (Throwable t) {
            Log.e(TAG, "转账功能安装失败", t);
        }

        try {
            com.doudi.module.hook.PickerHook.install(this, param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "相册回传安装失败", t);
        }

        // 聊天增强：防撤回挂在 Message#isRecalled 上，两个包模型类同名，通用。
        // 内部每个子功能都单独 try/catch，极速版缺的类会自动跳过。
        try {
            com.doudi.module.hook.ChatTweaks.install(this, param);
        } catch (Throwable t) {
            Log.e(TAG, "聊天增强安装失败", t);
        }

        // ---------- 刷金币：两个宿主都装 ----------
        try {
            com.doudi.module.hook.AutoScrollHook.install(this, param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "自动刷视频安装失败", t);
        }

        // 广告模式：信息流里只刷广告，命中 0.01 就停住看完并记录。
        // 只挂轮询不 hook 方法，两个宿主都能用。
        try {
            com.doudi.module.hook.AdModeHook.install(this);
        } catch (Throwable t) {
            Log.e(TAG, "广告模式安装失败", t);
        }

        // 自动领金币 / 看广告赚金币只有极速版有这套任务页。
        // 正式版装了也不激活，免得在正式版上乱点任务入口。
        if (lite) {
            try {
                com.doudi.module.hook.CoinTaskHook.install(this, param.getClassLoader(),
                        param.getApplicationInfo() == null ? null : param.getApplicationInfo().sourceDir);
            } catch (Throwable t) {
                Log.e(TAG, "自动领金币安装失败", t);
            }
        } else {
            Log.i(TAG, "正式版：跳过自动领金币 / 看广告（仅极速版）");
        }

        // 大肥鱼：AI 按人设决定每个视频看多久，和上面两个刷金币功能互斥
        try {
            com.doudi.module.hook.FatFishHook.install(this, param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "大肥鱼安装失败", t);
        }

        // 余额伪装两个宿主都装：
        // 极速版的钱包页也是 Lynx 模板（caijing_lynx_wallet_home_v4），
        // 走的是同一套 Canvas#drawText + 覆盖层，没有依赖正式版特有的类。
        // 之前跟着「极速版到此为止」一起被 return 掉了，表现就是「极速版伪装没效果」。
        try {
            com.doudi.module.hook.BalanceMask.install(this, param);
        } catch (Throwable t) {
            Log.e(TAG, "余额伪装安装失败", t);
        }

        // 一次性清掉被污染过的会话名缓存（之前把页面标题写成了会话名，
        // 导致列表里一堆同名）。清完让用户重新积累。
        try {
            if (!com.doudi.module.Config.bool("seen_cleared_1201", false)) {
                com.doudi.module.Config.putStringFor(
                        com.doudi.module.Config.KEY_FATFISH_SEEN, "[]");
                com.doudi.module.Config.putBooleanFor("seen_cleared_1201", true);
            }
        } catch (Throwable ignored) {
        }

        // 清掉测试期残留的群名单。
        //
        // 注意时机：onPackageReady 阶段 Application 往往还没建好，
        // Config.prefs() 这时拿到的是框架的只读缓存，写进去等于没写
        // （上一次就是这么「清了但没清掉」的）。所以延后到配置真正可用再动手，
        // 并且走 setFatFishSessionAllow —— 它会连带把总开关一起关掉。
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try {
                // 一次性迁移已经全部撤掉：它们会在 prefs 被重写后重新触发，
                // 把用户辛苦选好的群名单和开关又清空一次 —— 表现就是
                // 「自动回复又失效了」。这种偷偷改用户设置的东西一律不留。
                // ② 每次启动都校验这条不变式：名单为空 = 一个群都不回，总开关必须是 false。
                // 不校验的话会被 legacy 缓存回灌成 true（seedFromLegacy），
                // 表现就是「明明清空了，它又开始在群里说话」。
                if (!com.doudi.module.Config.fatFishReplyAll()
                        && com.doudi.module.Config.fatFishSessionAllow().isEmpty()
                        && com.doudi.module.Config.fatFishGroupReply()) {
                    // 以前这里会把总开关直接关掉，用户看到的是「我刚打开大肥鱼，过几秒它自己关了」。
                    // 现在「名单为空」本身就已经保证一个群都不回（回复链路里有这个判断），
                    // 再偷偷改用户设置纯属添乱 —— 只记一条日志。
                    com.doudi.module.util.Logs.add(
                            "大肥鱼：群名单为空，当前不会在任何群回复（总开关保持用户设置）");
                }
            } catch (Throwable ignored) {
            }
        }, 4000L);

        // 大肥鱼桌宠：WindowManager 独立窗口 + 零扫描 + 常驻。
        // 之前卡顿的根因是日志同步写盘（已改异步），跟悬浮窗无关，所以重新启用。
        // 现在它不碰抖音的视图树、不做任何页面检测，后台开销为零；
        // 长按 0.7 秒可隐藏，点击进「会话大肥鱼」设置。
        try {
            com.doudi.module.hook.FatFishFab.install(this);
        } catch (Throwable t) {
            Log.e(TAG, "大肥鱼桌宠安装失败", t);
        }

        // 数据层探针两个宿主都要装：只读不改，用来确认金额字段是从哪个
        // 数据通道（LynxView#updateData / TemplateData / 钱包接口）进渲染引擎的。
        // 一旦确认，就可以在数据层直接改值，彻底不用像素覆盖。
        try {
            com.doudi.module.hook.LynxDataProbe.install(this, param.getClassLoader());
        } catch (Throwable t) {
            com.doudi.module.util.Logs.add("Lynx 探针安装失败 " + t);
        }

        // ---------- 极速版到此为止：下面都依赖正式版特有类 ----------
        // 骰子选择器两版都装。
        // 之前它被放在下面的 lite 分支里一刀切跳过，表现就是「极速版长按骰子没反应」——
        // 不是适配不上，是压根没安装。骰子气泡的识别靠 contentDescription，
        // 极速版若文案不同会自然失效，但不会影响聊天本身。
        try {
            com.doudi.module.hook.DicePicker.install(this, param);
        } catch (Throwable t) {
            Log.e(TAG, "骰子选择器安装失败", t);
        }

        // Lynx 文本探针：正式版给钱包页的资产伪装用，极速版给「赚钱任务」页用
        // ——那一页整页是 Lynx 渲染的，View 树是空的，找按钮只能靠它。
        // 所以必须在极速版的 return 之前装，否则极速版的金币任务永远点不到。
        try {
            com.doudi.module.hook.LynxTextProbe.install(this, param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "Lynx 文本探针安装失败", t);
        }

        if (lite) {
            Log.i(TAG, "极速版：跳过内容过滤 / 语音转发");
            return;
        }

        try {
            // 视频页显示类功能：沉浸播放、发布时间／发布地浮层。
            com.doudi.module.hook.VideoTweaks.install(this);
        } catch (Throwable t) {
            Log.e(TAG, "视频页增强安装失败", t);
        }

        try {
            com.doudi.module.hook.FeedFilter.install(this, param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "内容过滤安装失败", t);
        }

        try {
            com.doudi.module.hook.VoiceForwardHook.install(this, param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "语音转发安装失败", t);
        }

        try {
            // 评论区图片保存（无水印）：只换「下载地址」的取值，不改评论数据。
            com.doudi.module.hook.CommentImageSave.install(this, param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "评论图片保存安装失败", t);
        }

        try {
            // 无水印保存视频：放开作者的下载限制 + 把下载地址里的 /playwm/ 换成 /play/。
            // 下载和写相册还是抖音自己做，我们只动「能不能存」和「从哪存」。
            com.doudi.module.hook.NoWatermarkSave.install(this, param.getClassLoader(),
                    param.getApplicationInfo().sourceDir);
        } catch (Throwable t) {
            Log.e(TAG, "无水印保存视频安装失败", t);
        }

        com.doudi.module.util.Logs.add("分享面板保存：准备安装 v"                + com.doudi.module.BuildConfig.VERSION_CODE);
        try {
            // 做法是在那一项上盖一层自己的可点区域，不动抖音的面板数据。
            com.doudi.module.hook.ShareSaveBypass.install(this, param.getClassLoader());
        } catch (Throwable t) {
            // 这里必须写进文件日志：Logs.error 只打 logcat，很容易被刷掉，
            // 之前就是因此一直看不出「安装其实失败了」。
            com.doudi.module.util.Logs.add("分享面板保存：安装异常 "
                    + t.getClass().getSimpleName() + ' ' + t.getMessage());
        }

        try {
            // 广告拦截：在信息流响应回调里把广告剔出去，广告根本不进列表。
            // 原来那套「渲染出来后划走」还留着，作为响应层没接管时的兜底。
            com.doudi.module.hook.FeedAdBlock.install(this, param.getClassLoader(),
                    param.getApplicationInfo().sourceDir);
        } catch (Throwable t) {
            com.doudi.module.util.Logs.add("广告拦截安装失败 "
                    + t.getClass().getSimpleName() + ' ' + t.getMessage());
        }

        // hook 全部装完时 Application 一定已经起来了，这里补发一次心跳。
        // 开头那次发在 onPackageReady 最前面，冷启动慢的机型经常 30 秒都拿不到
        // Context，超时后就再也不发了，模块 App 于是一直显示「未激活」。
        reportAlive(param.getPackageName());
    }

    /**
     * 把「模块已经在宿主里跑起来了」这件事告诉模块 App。
     *
     * <p>用显式广播而不是 ConfigProvider：Android 11 的包可见性让抖音进程
     * 看不到 {@code com.doudi.module.config} 这个 authority（调用会抛 Unknown authority），
     * 而广播只要包名正确就能送达。
     *
     * <p>onPackageReady 阶段 Application 往往还没创建，{@code Config.context()} 会是 null，
     * 所以起一个短命后台线程轮询，拿到 Context 立刻发一次就退出。
     */
    private static void reportAlive(String packageName) {
        new Thread(() -> {
            // 原来是 600 次 × 200ms 的固定轮询，等于空转两分钟。
            // 现在总时长不变（120 秒），间隔逐步放宽到 2 秒，唤醒次数降到七十次左右。
            long deadline = System.currentTimeMillis() + 120_000L;
            for (int i = 0; System.currentTimeMillis() < deadline; i++) {
                android.content.Context context = com.doudi.module.Config.context();
                if (context != null) {
                    String version = "";
                    try {
                        version = context.getPackageManager()
                                .getPackageInfo(packageName, 0).versionName;
                    } catch (Throwable ignored) {
                    }
                    try {
                        android.content.Intent intent =
                                new android.content.Intent("com.doudi.module.ALIVE");
                        intent.setPackage("com.doudi.module");
                        intent.putExtra("host", packageName);
                        if (version != null) {
                            intent.putExtra("version", version);
                        }
                        // 模块 App 装完没点开过时是 stopped 状态，不加这个 flag 收不到
                        intent.addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                        context.sendBroadcast(intent);
                        Log.i(TAG, "已上报激活心跳 host=" + packageName + " v" + version);
                    } catch (Throwable t) {
                        Log.w(TAG, "上报激活心跳失败: " + t);
                    }
                    return;
                }
                if (!com.doudi.module.util.Retry.pause(i)) {
                    return;
                }
            }
            Log.w(TAG, "上报激活心跳超时：一直拿不到 Context");
        }, "doudi-alive").start();
    }
}
