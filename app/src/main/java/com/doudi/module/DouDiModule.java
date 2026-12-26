package com.doudi.module;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * 抖牛 - 抖音增强模块入口（libxposed API 102）。
 *
 * <p>支持两个宿主：抖音（com.ss.android.ugc.aweme）和抖音极速版
 * （com.ss.android.ugc.aweme.lite）。两者是同一套代码裁剪出来的包，
 * 类名结构基本一致，但极速版功能少 —— 所以这里按宿主分级安装：
 * 极速版只装核心（面板 / 红包 / 转账 / 相册 / 骰子），跳过依赖正式版特有类的重模块。
 *
 * <p><b>关于混淆</b>：入口类名可以随便改。框架是扫 dex 里所有 XposedModule 子类来定位入口的，
 * java_init.list 只是给旧版 Vector 兜底，改不改都不影响加载。
 *
 * <h3>2026-12-06 结构清理</h3>
 * 原来这里有三套并存的开关：面板功能开关（只管干活）、{@code hook_stage}（按顺序切段）、
 * {@code doudi_skip}（按名字跳过）。后两套各自七十多行、五个提前 return 点，
 * 把安装顺序切得七零八落，排查「哪个钩子把宿主搞坏」还得改代码重装。
 * 现在统一收敛到 {@link com.doudi.module.hook.Features}：默认全关，要点名打开，
 * 这里只剩一条顺序清晰的安装清单。
 */
public final class DouDiModule extends XposedModule {

    public static final String TAG = "DouDi";

    /** 抖音 */
    public static final String PKG_DOUYIN = "com.ss.android.ugc.aweme";
    /** 抖音极速版 */
    public static final String PKG_LITE = "com.ss.android.ugc.aweme.lite";
    /** 抖音火山版 */
    public static final String PKG_HUOSHAN = "com.ss.android.ugc.live";
    /** 抖音精选版 */
    public static final String PKG_YUMME = "com.ss.android.yumme.video";
    /** 红果免费短剧 */
    public static final String PKG_HONGGUO = "com.phoenix.read";

    /** 当前注入的宿主包名；面板、日志目录、版本号都要用真实值，不能写死。 */
    private static volatile String sPackage = PKG_DOUYIN;

    /** 当前进程名（onModuleLoaded 从框架拿）。用于把其他宿主的注入限定在主进程。 */
    private static volatile String sProcessName = "";

    /** 是否主进程：进程名 == 包名；框架没给进程名时按主进程放行（不误伤）。 */
    private static boolean isMainProcess(String pkg) {
        String p = sProcessName;
        return p == null || p.isEmpty() || p.equals(pkg);
    }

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

    /** 是否抖音极速版。 */
    public static boolean isLite() {
        return PKG_LITE.equals(sPackage);
    }

    /** 是否抖音火山版。 */
    public static boolean isHuoshan() {
        return PKG_HUOSHAN.equals(sPackage);
    }

    /** 是否抖音精选版。 */
    public static boolean isYumme() {
        return PKG_YUMME.equals(sPackage);
    }

    /** 是否红果免费短剧。 */
    public static boolean isHongguo() {
        return PKG_HONGGUO.equals(sPackage);
    }

    /**
     * 是否「裁剪版宿主」：极速版和火山版都是从正式版裁出来的，
     * 两者都缺正式版特有的一些类（内容过滤 / 语音转发 / 保存类）。
     *
     * <p>区别只在少数功能：刷金币任务页、看广告只有极速版有，火山版没有，
     * 所以那些地方仍然用 {@link #isLite()} 单独判断。
     */
    public static boolean isCoreHost() {
        return isLite() || isHuoshan();
    }

    /** 是否本模块支持的宿主。 */
    public static boolean isTarget(String packageName) {
        return PKG_DOUYIN.equals(packageName) || PKG_LITE.equals(packageName)
                || PKG_HUOSHAN.equals(packageName) || PKG_YUMME.equals(packageName)
                || PKG_HONGGUO.equals(packageName);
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
        try {
            if (param.getProcessName() != null) {
                sProcessName = param.getProcessName();
            }
        } catch (Throwable ignored) {
        }
        // 自检引擎要的框架信息：API 版本 / 框架名与版本 / 进程名
        try {
            com.doudi.module.diag.SelfCheck.attachFramework(
                    getApiVersion(), getFrameworkName(), getFrameworkVersion(),
                    param.getProcessName());
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "模块已加载 process=" + param.getProcessName()
                + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!isTarget(param.getPackageName())) {
            return;
        }
        if (!param.isFirstPackage()) {
            // 之前这两件事写在一个 if 里，被挡掉时一行日志都没有，
            // 现场排查「模块明明勾了却没反应」根本看不出是这里 return 的。
            Log.i(TAG, "非首次就绪，跳过 pkg=" + param.getPackageName());
            return;
        }

        // 轻量模式（v2.14）：非抖音宿主只在主进程注入。
        // 极速版 / 火山版 / 精选 / 红果 都有 :push、:sandboxed_process 等子进程；
        // 每个进程都装整套钩子（DexKit 扫 APK、若干常驻线程、主线程定时扫描）会让
        // 这些应用启动和切换明显发卡。子进程既没有界面也用不到面板，直接跳过。
        if (!PKG_DOUYIN.equals(param.getPackageName())
                && !isMainProcess(param.getPackageName())) {
            Log.i(TAG, "非抖音宿主仅主进程注入，跳过进程 " + sProcessName);
            return;
        }

        // 先接上配置：下面无论走哪条路都要写文件日志，
        // 而 Logs 要靠 Config 拿到宿主上下文，attach 之前写不进沙盒。
        Config.attach(this);

        // 授权校验核心：把模块 APK 路径登记给 native 加载器（宿主进程的 native 搜索路径
        // 里没有模块自己的 lib 目录，需要时从模块 APK 里解出 libdouniu_core.so）。
        try {
            android.content.pm.ApplicationInfo mai = getModuleApplicationInfo();
            com.doudi.module.guard.LicenseGuard.prepare(Config.context(),
                    mai == null ? null : mai.sourceDir);
        } catch (Throwable t) {
            Log.w(TAG, "授权核心登记失败", t);
        }

        // 君臣关系（勾选校验）：接上模块实例，入口判定时要靠它读远程 prefs
        // （模块 App 读框架作用域后写进去的勾选结果）。
        // 放在版本闸门之前：版本对不上只说明宿主升级了，不代表用户没勾选这个宿主。
        try {
            com.doudi.module.hook.HostGate.attach(this);
        } catch (Throwable t) {
            Log.w(TAG, "勾选校验接入失败", t);
        }

        // 解锁门控：非抖音宿主必须是已同步的 VIP 才允许注入。
        // scope.list 只固定了抖音；另外 4 个应用即使被手动勾进 LSPosed 作用域，
        // 未捐赠（vipSynced=false）时这里直接返回，一个 hook 都不装，等于完全不生效。
        if (!PKG_DOUYIN.equals(param.getPackageName())
                && !com.doudi.module.hook.HostGate.vipSynced()) {
            Log.i(TAG, "未捐赠，已禁止在 " + param.getPackageName() + " 生效");
            try {
                com.doudi.module.util.Logs.add("未捐赠：已禁止在 "
                        + param.getPackageName() + " 生效（捐赠开启全部功能后重启生效）");
            } catch (Throwable ignored) {
            }
            return;
        }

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
        } else if (codeKnown && GATE_LOGGED.compareAndSet(false, true)) {
            // 成功路径也留一行：换机后排查第一眼看的就是「模块到底认没认出这个版本」。
            com.doudi.module.util.Logs.add("宿主版本：v" + versionNameOf(param)
                    + " (" + hostCode + ")"
                    + (com.doudi.module.hook.VersionGate.probed(
                            param.getPackageName(), hostCode)
                            ? " 实测支持" : " 41.x 兼容放行"));
        }

        if (!INSTALLED.compareAndSet(false, true)) {
            Log.i(TAG, "功能已安装过，跳过重复安装 classLoader=" + param.getClassLoader());
            return;
        }
        sPackage = param.getPackageName();
        boolean lite = isLite();
        boolean coreOnly = isCoreHost();
        // DEX 自检要的宿主信息：包名 / 版本 / ClassLoader / APK 路径。
        // 必须在下面任何 install 之前登记，否则自检页一开始拿不到锚点上下文。
        try {
            com.doudi.module.diag.SelfCheck.attachHost(
                    sPackage, versionNameOf(param), hostCode, codeKnown,
                    param.getClassLoader(), sourceDir(param));
        } catch (Throwable ignored) {
        }
        // 自检取证：历史退出原因（后台读） + 主线程看门狗（抓卡顿堆栈），都不能影响宿主启动
        try {
            com.doudi.module.diag.ExitReasonRecorder.record();
        } catch (Throwable ignored) {
        }
        try {
            com.doudi.module.diag.MainThreadWatchdog.install();
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "命中宿主 " + sPackage
                + (lite ? "（极速版）" : (isHuoshan() ? "（火山版）"
                : (isYumme() ? "（抖音精选）" : (isHongguo() ? "（红果免费短剧）" : ""))))
                + "，开始安装功能");

        // 抖音主宿主：启动几秒后自动校验/刷新一次 VIP 令牌（后台签名令牌过期、旧版令牌、
        // 或是换机恢复，不必等用户打开面板就能生效）。
        if (PKG_DOUYIN.equals(param.getPackageName())) {
            scheduleVipRefresh();
        }

        // ---------- 红果免费短剧：只装红果自己的功能，不碰抖音那套 IM/金币钩子 ----------
        if (isHongguo()) {
            reportAlive(param.getPackageName());
            if (on(com.doudi.module.hook.Features.HG_AD)) {
                install("红果去广告", () -> com.doudi.module.hook.HongguoAdBlock.install(
                        this, param.getClassLoader()));
            }
            // 红果沉浸式播放：播放页只留画面（藏状态栏 + 淡出顶栏/底栏/右侧栏/底部信息）。
            if (on(com.doudi.module.hook.Features.HG_IMM)) {
                install("红果沉浸播放", () -> com.doudi.module.hook.HongguoImmersive.install(
                        this, param.getClassLoader()));
            }
            // 红果会员：自动生效，不走功能开关（用户要求：勾选红果即自带会员，功能只留去广告）。
            install("红果会员", () -> com.doudi.module.hook.HongguoVip.install(
                    this, param.getClassLoader()));
            if (on(com.doudi.module.hook.Features.ENTRY)) {
                install("红果设置入口", () -> com.doudi.module.hook.HongguoSettingsEntry.install(
                        this, param.getClassLoader()));
            }
            reportAlive(param.getPackageName());
            return;
        }

        // 会话大肥鱼维护中：把两个开关在地层上直接关掉，
        // 这样老安装（配置里还是「开」）也不会在后台继续接话。
        if (Config.groupReplyFixing()) {
            try {
                Config.putBooleanFor(Config.KEY_FATFISH_GROUP_REPLY, false);
                Config.putBooleanFor(Config.KEY_SESSION_PATROL, false);
                com.doudi.module.hook.SessionPatrol.stop();
            } catch (Throwable t) {
                Log.w(TAG, "停用会话大肥鱼失败", t);
            }
        }

        // 返回键探针：只打日志，不改行为。诊断用，只在抖音主宿主安装。
        if (PKG_DOUYIN.equals(param.getPackageName())) {
            try {
                installBackProbe(param.getClassLoader());
            } catch (Throwable t) {
                Log.w(TAG, "返回探针安装失败", t);
            }
        }

        // 授权探针：只记录状态，不拦任何功能。
        // native 实现缺失时 LicenseGuard 自动降级为「已通过」，不会影响宿主。
        try {
            com.doudi.module.guard.LicenseGuard.touch();
            com.doudi.module.guard.AntiTamper.probe();
        } catch (Throwable t) {
            Log.w(TAG, "guard 初始化失败", t);
        }

        // 上报「已激活」心跳：模块 App 首页靠这个时间戳判断模块是否真的跑起来了。
        reportAlive(param.getPackageName());

        // 功能总闸：默认全开；文件存在时以文件为准（可写 none 或只列几个 id 收窄）。
        // 换机/新装设备上没有这个文件是常态，不能再按「全关」处理，否则连入口都不出现。
        com.doudi.module.util.Logs.add(com.doudi.module.hook.Features.report());

        // IM 库结构探针（一次性，只读）：纯诊断，只在抖音主宿主安装。
        // 它会 hook SQLiteDatabase 的 rawQuery/query/openDatabase 并 dump 表结构，
        // 放在极速版 / 火山版等宿主里只会平白增加启动开销，对功能没有任何帮助。
        if (PKG_DOUYIN.equals(param.getPackageName())) {
            try {
                com.doudi.module.hook.ImSchemaProbe.install(this);
            } catch (Throwable t) {
                Log.w(TAG, "IM探针安装失败", t);
            }
        }

        // 消息落库监听：**无条件挂**，不受功能闸门影响。
        // 它是「群来消息了没有」最稳的识别点（界面那条 getMsgType/setContent 在 41.5
        // 上实测拿不到后台消息）；挂在功能闸门里一旦闸门判定不如预期，
        // 表现就是「开了群一条不回，日志里连一行都没有」，极难查。
        install("消息库监听", () -> com.doudi.module.hook.ImDbWatcher.install(this));

        // 当前 Activity 追踪：群回复、群巡逻、红包、远程指令、面板命令都要用它。
        // 原来这份职责在 FatFishHook 的 onResume 钩子里，自动刷链路删掉后单独抽了出来。
        install("页面切换追踪", () -> com.doudi.module.hook.ActivityTracker.install(
                this, com.doudi.module.hook.ActivityTracker.hostResumeActions()));

        // WCDB 那条路：抖音 IM 用的是 com.tencent.wcdb.compat.SQLiteDatabase，
        // 和系统 SQLiteDatabase 没有继承关系，上面那个监听一条 im_conversation 都读不到。
        // 会话 ID / 群名只能从这里拿。
        install("WCDB 会话库", () -> com.doudi.module.hook.ImWcdb.install(this, param.getClassLoader()));

        // ---------- 两个宿主都装 ----------
        if (on(com.doudi.module.hook.Features.ENTRY)) {
            install("设置页入口", () -> {
                com.doudi.module.hook.SettingsEntryHook.install(this, param.getClassLoader());
            });
        }

        if (on(com.doudi.module.hook.Features.RED)) {
            install("红包", () -> com.doudi.module.hook.RedPacketHook.install(this, param));
        }

        if (on(com.doudi.module.hook.Features.TRANSFER)) {
            install("转账", () -> com.doudi.module.hook.TransferHook.install(this, param));
        }

        if (on(com.doudi.module.hook.Features.PICKER)) {
            install("相册回传", () -> {
                com.doudi.module.hook.PickerHook.install(this, param.getClassLoader());
            });
        }

        // 聊天增强：防撤回挂在 Message#isRecalled 上，两个包模型类同名，通用。
        // 内部每个子功能都单独 try/catch，极速版缺的类会自动跳过。
        if (on(com.doudi.module.hook.Features.CHAT)) {
            install("聊天增强", () -> com.doudi.module.hook.ChatTweaks.install(this, param));
            // 自动续火花：只读宿主会话库里的火花字段，再用宿主 IM 门面后台发一条；
            // 不需要新 hook 点，所以放在聊天增强旁边单独装（内部自己轮询、受配置开关控制）。
            install("自动续火花", () -> com.doudi.module.hook.AutoSpark.install(
                    param.getClassLoader(), param.getApplicationInfo().sourceDir));
        }

        // ---------- 刷金币：两个宿主都装 ----------
        if (on(com.doudi.module.hook.Features.AUTOSCROLL)) {
            install("自动刷视频", () -> {
                com.doudi.module.hook.AutoScrollHook.install(this, param.getClassLoader());
            });
        }

        // 广告模式已下线（2026-12-06）：面板入口和「0.01 广告记录」一起去掉，
        // hook 也不再安装。AdModeHook 的代码保留，方便以后需要时接回来。
        // if (on(com.doudi.module.hook.Features.ADMODE)) {
        //     install("广告模式", () -> com.doudi.module.hook.AdModeHook.install(this));
        // }

        // 自动领金币只有极速版有这套任务页。正式版装了也不激活，
        // 免得在正式版上乱点任务入口。
        if (lite && on(com.doudi.module.hook.Features.COIN)) {
            install("自动领金币", () -> {
                com.doudi.module.hook.CoinTaskHook.install(this, param.getClassLoader(), sourceDir(param));
            });
        }

        // 后台直发评论：解析 CommentPublishRequest 并挂上成功/失败回调探针。
        // 提交返回 true 只代表「请求被接受」，真结果在 LJIJI/LJIJ 回调里 ——
        // 不挂这两个，日志看着全绿，评论可能一条都没上墙。
        install("直发评论", () -> {
            final ClassLoader cl = param.getClassLoader();
            if (!com.doudi.module.hook.CommentSender.init(cl,
                    param.getApplicationInfo().sourceDir)) {
                return;
            }
            java.lang.reflect.Method ok = com.doudi.module.hook.CommentSender.successCallback();
            java.lang.reflect.Method bad = com.doudi.module.hook.CommentSender.failureCallback();
            // 真实提交观察：抖音自己发评论时把完整模型打出来。
            // 服务器只回 error_code=5 不说是哪个参数，靠这一行对比才能定位。
            java.lang.reflect.Method submit = com.doudi.module.hook.CommentSender.submitMethod();
            if (submit != null) {
                hook(submit).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                    com.doudi.module.util.Logs.add("直发评论：真实提交 "
                            + com.doudi.module.hook.CommentSender.dumpModel(chain.getArg(0)));
                    boolean mine = false;
                    try {
                        mine = com.doudi.module.hook.CommentSender.matchSubmit(chain.getArg(0));
                    } catch (Throwable ignored) {
                    }
                    // 一级评论保险丝：这条是我方登记的、且本轮不是「故意回复」，
                    // 就把模型里的父评论抹掉 —— 抖音照样发得出去，但服务端记成一级评论。
                    if (mine && !com.doudi.module.hook.CommentSender.keepReply()) {
                        try {
                            String cut = com.doudi.module.hook.CommentSender
                                    .stripReplyTarget(chain.getArg(0));
                            com.doudi.module.util.Logs.add(cut.isEmpty()
                                    ? "一级评论保险丝：模型里本来就没有父评论"
                                    : "一级评论保险丝：已抹掉父评论字段 " + cut);
                        } catch (Throwable t) {
                            com.doudi.module.util.Logs.add("一级评论保险丝：抹除失败 "
                                    + t.getClass().getSimpleName());
                        }
                    }
                    return chain.proceed();
                });
            }
            if (ok != null) {
                hook(ok).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                    Object resp = chain.getArg(0);
                    String detail = "";
                    try {
                        if (resp != null) {
                            Object code = resp.getClass().getField("status_code").get(resp);
                            Object comment = resp.getClass().getField("comment").get(resp);
                            Object cid = comment == null ? null
                                    : comment.getClass().getField("cid").get(comment);
                            detail = " code=" + code + " cid=" + cid;
                        }
                    } catch (Throwable ignored) {
                    }
                    com.doudi.module.util.Logs.add("直发评论：宿主回调 成功" + detail);
                    try {
                        com.doudi.module.hook.CommentSender.noteOk();
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
            }
            if (bad != null) {
                hook(bad).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                    Object err = chain.getArg(0);
                    StringBuilder sb = new StringBuilder("直发评论：宿主回调 失败 ");
                    if (err == null) {
                        sb.append("（异常为 null）");
                    } else {
                        sb.append(err.getClass().getSimpleName());
                        String[] getters = {"getErrorCode", "getErrorMsg", "getPrompt", "getMessage"};
                        for (String g : getters) {
                            try {
                                Object v = err.getClass().getMethod(g).invoke(err);
                                if (v != null && !"".equals(String.valueOf(v))) {
                                    sb.append(" ").append(g.replace("get", "")).append("=").append(v);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    com.doudi.module.util.Logs.add(sb.toString());
                    try {
                        com.doudi.module.hook.CommentSender.noteFail();
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
            }
        });

        // 大肥鱼：2026-12-12 按需求下线「自动刷视频 / 自动点赞 / 自动评论」整条链路
        // （FatFishHook 已删除，面板上的三个开关一起移除）。
        // 会话大肥鱼（群回复）不受影响，仍然由 FATFISH 总闸控制桌宠和巡逻。
        if (on(com.doudi.module.hook.Features.FATFISH)) {
            // 大肥鱼主体：自动刷视频 / 自动点赞 / 自动评论（2026-12-13 恢复）。
            //
            // 2026-12-12 曾按「抖音卡」的理由把这段整条删掉，但当时定位到的真正热点
            // 不是这里，而是判定链在主线程反复扫整棵 View 树（评论面板判定每 250ms
            // 四遍全树，换视频时还有 5~6 遍）。现在画面/顶栏判定加了缓存与结构兜底，
            // 所以恢复它不会把老问题带回来。
            install("大肥鱼", () -> com.doudi.module.hook.FatFishHook.install(
                    this, param.getClassLoader()));

            // 消息页卡通桌宠：恢复（2026-12-06 21:54，用户要求）。
            //
            // 现在的实现是重写过的安全版，和当年拖死返回键那版不是同一份代码：
            //   • 用 PopupWindow，不往 decorView 里 addView；
            //   • setFocusable(false) + 反射关掉 mTouchModal —— 不抢焦点、不拦手势返回；
            //   • **不挂 OnGlobalLayout**（旧版就是它每来一条消息遍历整棵树，主线程被占住）；
            //   • 只在消息列表页出现，会话页一次都不判、不加任何 View。
            install("大肥鱼桌宠", () -> com.doudi.module.hook.FatFishFab.install());

            // 返回键探针：只记录 BACK 有没有到 Activity、宿主返回了什么。
            // 用来定性「进群后返回失灵」到底是窗口层、分发层还是 fragment 栈的问题。
            install("返回键探针", () -> com.doudi.module.hook.KeyProbe.install(this));

            // 聊天页悬浮按钮已删除（2026-12-06 21:52，用户要求）。
            //
            // 它每隔 3 秒判定一次「是不是聊天页」，是就在右侧挂一个「牛」字
            // PopupWindow。用户不需要这个入口 —— 会话大肥鱼统一在
            // 「消息界面 → 面板 → 会话大肥鱼 → 全部群」里按群设置。
            //
            // 巡逻不受影响：{@code SessionPatrol.syncWithConfig()} 的启动入口还有
            // FatFishHook 的页面切换监听和面板拨开关两处，不依赖这个 tick。
            // 这里调一次 stop()，保证已经有旧进程跑起来的话立刻把窗口摘掉。
            try {
                com.doudi.module.hook.ChatFab.stop();
            } catch (Throwable ignored) {
            }
            // install("会话大肥鱼按钮", () -> com.doudi.module.hook.ChatFab.install());
        }

        // 余额伪装两个宿主都装：极速版的钱包页也是 Lynx 模板，
        // 走的是同一套 Canvas#drawText + 覆盖层，没有依赖正式版特有的类。
        if (on(com.doudi.module.hook.Features.BALANCE)) {
            install("余额伪装", () -> com.doudi.module.hook.BalanceMask.install(this, param));
        }

        // 骰子选择器两版都装。骰子气泡的识别靠 contentDescription，
        // 极速版若文案不同会自然失效，但不会影响聊天本身。
        if (on(com.doudi.module.hook.Features.DICE)) {
            install("骰子选择器", () -> com.doudi.module.hook.DicePicker.install(this, param));
        }

        // Lynx 文本探针：给「赚钱任务」页和钱包页找按钮用（那一页整页是 Lynx 渲染的，
        // View 树是空的）。它不是独立功能，只在需要它的功能开启时才装。
        if (lite && on(com.doudi.module.hook.Features.COIN)) {
            install("Lynx 文本探针", () -> {
                com.doudi.module.hook.LynxTextProbe.install(this, param.getClassLoader());
            });
        }

        // ---------- 火山版 / 极速版：公共能力到此为止，下面都依赖正式版特有类 ----------
        //
        // ★ 2026-12-13 用户反馈：「沉浸式播放对火山版没效果，正式版正常」。
        // 根因就在下面这个 return —— 火山版和极速版走 coreOnly 分支，
        // 连「视频页增强」都不装，所以沉浸播放和发布时间浮层在那里等于不存在。
        // 但 VideoTweaks 只用 Android 原生 API + View 树（没有 Class.forName、
        // 不碰 Aweme / Comment 等正式版专有模型），换宿主照样能用，没理由不装。
        // 所以先把它单独放行，再走各自的精简收尾。
        // 只在精简宿主里放行；正式版继续走下面原来那条（别装两遍）。
        if (coreOnly && on(com.doudi.module.hook.Features.VIDEO)) {
            install("视频页增强（" + (lite ? "极速版" : "火山版") + "）",
                    () -> com.doudi.module.hook.VideoTweaks.install(this));
        }
        // ★ 2026-12-13 用户反馈：「极速版的视频保存功能没生效，只有正式版的生效」。
        // 和上面沉浸播放是同一个病根 —— 这个 return 把保存类也一起挡了。
        // 复核过依赖：NoWatermarkSave 全靠 DexKit 字符串反查 + Class.forName 动态定位
        // （没有写死 Aweme/Comment 等正式版专有类），ShareSaveBypass 纯 View 层，
        // VideoSaver 纯反射 + 网络请求，三者换宿主都能跑，没理由不装。
        // 只放行这三项；内容过滤 / 语音转发仍留在下面（它们真的依赖正式版 IM 模型）。
        // 抖音主题：纯视图层（按文案找底栏 + 换背景/文字色），不依赖宿主混淆类，
        // 正式版 / 极速版 / 火山版都能装；红果走上面的独立分支不会到这儿。
        if (on(com.doudi.module.hook.Features.THEME)) {
            install("抖音主题", () -> com.doudi.module.hook.DouyinTheme.install());
        }
        // 虚拟定位（位置定位）：全按类名反射接管定位取值出口，不依赖正式版专有混淆类，
        // 极速版 / 火山版也能装，所以放在 coreOnly 分流之前。
        if (on(com.doudi.module.hook.Features.LOCATION)) {
            install("虚拟定位", () -> com.doudi.module.hook.FakeLocation.install(
                    this, param.getClassLoader()));
        }
        if (coreOnly) {
            String tag = lite ? "极速版" : "火山版";
            if (on(com.doudi.module.hook.Features.NO_WM)) {
                install("无水印保存（" + tag + "）", () -> {
                    com.doudi.module.hook.NoWatermarkSave.install(
                            this, param.getClassLoader(), sourceDir(param));
                });
            }
            if (on(com.doudi.module.hook.Features.SHARE)) {
                install("分享面板保存（" + tag + "）", () -> {
                    com.doudi.module.hook.ShareSaveBypass.install(this, param.getClassLoader());
                });
            }
            if (on(com.doudi.module.hook.Features.COMMENT_SAVE)) {
                install("评论图片保存（" + tag + "）", () -> {
                    com.doudi.module.hook.CommentImageSave.install(this, param.getClassLoader());
                });
            }
            Log.i(TAG, tag + "：跳过内容过滤 / 语音转发");
            reportAlive(param.getPackageName());
            return;
        }

        // 视频页显示类功能：沉浸播放、发布时间／发布地浮层。
        if (on(com.doudi.module.hook.Features.VIDEO)) {
            install("视频页增强", () -> com.doudi.module.hook.VideoTweaks.install(this));
        }

        boolean filterOn = on(com.doudi.module.hook.Features.FILTER);
        if (filterOn) {
            install("内容过滤", () -> {
                com.doudi.module.hook.FeedFilter.install(this, param.getClassLoader());
            });
        }

        if (on(com.doudi.module.hook.Features.VOICE)) {
            install("语音转发", () -> {
                com.doudi.module.hook.VoiceForwardHook.install(this, param.getClassLoader());
            });
        }

        // 评论区图片保存（无水印）：只换「下载地址」的取值，不改评论数据。
        if (on(com.doudi.module.hook.Features.COMMENT_SAVE)) {
            install("评论图片保存", () -> {
                com.doudi.module.hook.CommentImageSave.install(this, param.getClassLoader());
            });
        }

        // 无水印保存视频：放开作者的下载限制 + 把下载地址里的 /playwm/ 换成 /play/。
        // 下载和写相册还是抖音自己做，我们只动「能不能存」和「从哪存」。
        if (on(com.doudi.module.hook.Features.NO_WM)) {
            install("无水印保存", () -> {
                com.doudi.module.hook.NoWatermarkSave.install(this, param.getClassLoader(), sourceDir(param));
            });
        }

        // 分享面板保存：在那一项上盖一层自己的可点区域，不动抖音的面板数据。
        if (on(com.doudi.module.hook.Features.SHARE)) {
            install("分享面板保存", () -> {
                com.doudi.module.hook.ShareSaveBypass.install(this, param.getClassLoader());
            });
        }

        // 广告拦截：在信息流响应回调里把广告剔出去，广告根本不进列表。
        if (on(com.doudi.module.hook.Features.ADBLOCK)) {
            install("广告拦截", () -> {
                com.doudi.module.hook.FeedAdBlock.install(this, param.getClassLoader(), sourceDir(param));
            });
        }

        // 短剧去广告：播放页贴片广告位 + 激励视频倒计时，信息流里的短剧广告卡片复用
        // 内容过滤的取数/滑动通道。用户可能只开了短剧、没开内容过滤 —— 那种情况下
        // FeedFilter 根本没装，snapshot() 永远拿不到当前作品，信息流那半截就是哑的。
        // 这里补装一次：所有开关都关时它自己的轮询会空转 60 拍后停，开销可忽略。
        if (on(com.doudi.module.hook.Features.DRAMA_AD)) {
            if (!filterOn) {
                install("短剧取数通道", () -> {
                    com.doudi.module.hook.FeedFilter.install(this, param.getClassLoader());
                });
            }
            install("短剧去广告", () -> {
                com.doudi.module.hook.DramaAdBlock.install(
                        this, param.getClassLoader(), sourceDir(param));
            });
        }

        // hook 全部装完时 Application 一定已经起来了，这里补发一次心跳。
        // 开头那次发在 onPackageReady 最前面，冷启动慢的机型经常 30 秒都拿不到
        // Context，超时后就再也不发了，模块 App 于是一直显示「未激活」。
        reportAlive(param.getPackageName());
    }

    /**
     * 功能总闸判定 + 日志。名字写进日志，方便对照 doudi_features.txt。
     *
     * <p><b>临时脚手架</b>：这套总闸只在「逐个功能回归测试」期间用。
     * 测试和修复做完之后，把这个方法体改成 {@code return true;} 再删掉
     * {@link com.doudi.module.hook.Features}，所有功能就回到各自面板开关控制 ——
     * 改动只有这一行，安装顺序和异常隔离都不用动。
     */
    private boolean on(String id) {
        boolean enabled = com.doudi.module.hook.Features.on(id);
        if (enabled) {
            Log.i(TAG, "启用功能：" + id);
        }
        return enabled;
    }

    /** 统一的安装包装：任何异常都只影响自己，绝不打断后面的功能。 */
    private void install(String label, Runnable body) {
        // 包给自检引擎：记录耗时与异常，失败项可由「一键修复」原地重放。
        Throwable t = com.doudi.module.diag.SelfCheck.runInstall(label, body);
        if (t != null) {
            Log.e(TAG, label + "安装失败", t);
            // 必须写文件日志：Logs.error 只打 logcat，很容易被刷掉，
            // 之前就是因此一直看不出「安装其实失败了」。
            com.doudi.module.util.Logs.add(label + "安装失败 "
                    + t.getClass().getSimpleName() + ' ' + t.getMessage());
        }
    }

    /** 宿主的 apk 路径；拿不到返回 null（部分功能要拿它读自己的资源）。 */
    private static String sourceDir(PackageReadyParam param) {
        try {
            android.content.pm.ApplicationInfo info = param.getApplicationInfo();
            return info == null ? null : info.sourceDir;
        } catch (Throwable t) {
            return null;
        }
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
    /**
     * 返回键探针：hook 住 Activity#dispatchKeyEvent，把 BACK 的到达与处理结果写进日志。
     * 只记录、不改返回值。日志里有「按下/抬起」＝按键到了宿主；
     * 宿主消费=false ＝宿主自己不吃，问题在宿主的返回拦截，不在系统或输入法。
     */
    private void installBackProbe(ClassLoader loader) {
        try {
            Class<?> activity = Class.forName("android.app.Activity", false, loader);
            java.lang.reflect.Method dispatch = activity.getDeclaredMethod(
                    "dispatchKeyEvent", android.view.KeyEvent.class);
            hook(dispatch).intercept((io.github.libxposed.api.XposedInterface.Chain chain) -> {
                Object arg = chain.getArg(0);
                if (arg instanceof android.view.KeyEvent
                        && ((android.view.KeyEvent) arg).getKeyCode()
                            == android.view.KeyEvent.KEYCODE_BACK) {
                    android.view.KeyEvent key = (android.view.KeyEvent) arg;
                    Object result = chain.proceed();
                    try {
                        com.doudi.module.util.Logs.add("返回探针：BACK "
                                + (key.getAction() == android.view.KeyEvent.ACTION_DOWN ? "按下" : "抬起")
                                + " 页面=" + chain.getThisObject().getClass().getSimpleName()
                                + " 宿主消费=" + result);
                    } catch (Throwable ignored) {
                    }
                    return result;
                }
                return chain.proceed();
            });
            Log.i(TAG, "返回探针已安装");
        } catch (Throwable t) {
            Log.w(TAG, "返回探针安装失败", t);
        }
    }

    /**
     * 抖音主宿主启动后补一次 VIP 校验/刷新：既用于旧令牌换新签名令牌，
     * 也用于换手机后不用打开面板就能恢复捐赠状态（后台按抖音号查）。
     */
    private static void scheduleVipRefresh() {
        try {
            final android.os.Handler h =
                    new android.os.Handler(android.os.Looper.getMainLooper());
            h.postDelayed(new Runnable() {
                private int attempts = 0;

                @Override
                public void run() {
                    try {
                        android.content.Context c = Config.context();
                        if (c == null) {
                            if (attempts++ < 3) {
                                h.postDelayed(this, 6000L);
                            }
                            return;
                        }
                        final android.content.Context host = c;
                        com.doudi.module.vip.VipManager.syncByUid(host, () ->
                                com.doudi.module.ui.PanelBuilder.syncVipToApp(host));
                    } catch (Throwable ignored) {
                    }
                }
            }, 8000L);
        } catch (Throwable ignored) {
        }
    }

    private static void reportAlive(String packageName) {
        new Thread(() -> {
            // 原来是 600 次 × 200ms 的固定轮询，等于空转两分钟。
            // 现在总时长不变（120 秒），间隔逐步放宽到 2 秒，唤醒次数降到七十次左右。
            long deadline = System.currentTimeMillis() + 120_000L;
            for (int i = 0; System.currentTimeMillis() < deadline; i++) {
                android.content.Context context = Config.context();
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
