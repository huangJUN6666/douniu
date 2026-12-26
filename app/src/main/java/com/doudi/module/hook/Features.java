package com.doudi.module.hook;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * 功能总闸：所有钩子装不装，只由这里说了算。
 *
 * <h3>为什么要有它</h3>
 * 以前判断「哪个功能把宿主搞坏」只有两条路：面板里的功能开关（只管干活，钩子照装）
 * 和 {@code hook_stage}/{@code doudi_skip} 两套文件式二分。后者一个按顺序切段、
 * 一个按名字跳过，实现各自七十多行，还得手动重装重启 —— 而且 skip 那套曾经整轮失效
 * （只认一个路径、只在非空时记日志），等于把一整轮二分做成了假结论。
 *
 * <p>现在收敛成一处：<b>默认一个功能都不开</b>，要哪个就在文件里点名，重启宿主生效。
 * 排查时不再需要「改代码 → 编译 → 装机」，只改一个文本文件。
 *
 * <h3>为什么读文件而不是读配置</h3>
 * 这段代码跑在 {@code onPackageReady} 里，那时宿主的 Application 往往还没建好，
 * {@code Config.prefs()} 拿到的是空壳，读出来永远是默认值 —— 开关会「写了等于没写」。
 * 所以这里只读外部文件，和宿主的上下文无关。
 *
 * <h3>文件格式</h3>
 * 路径（依次尝试，先读到先用）：
 * <pre>
 *   /sdcard/Android/media/&lt;宿主包名&gt;/doudi_features.txt
 *   /sdcard/doudi_features.txt
 *   /data/local/tmp/doudi_features.txt
 * </pre>
 * 内容：逗号 / 空格 / 换行分隔的功能 id；写 {@code all} 表示全开。
 * 例：{@code red,transfer,video} 只开这三个；{@code all} 全开。
 *
 * <h3>命名</h3>
 * id 就是下面那些常量，和 {@code DouDiModule} 里的安装顺序一一对应，
 * 故意起得短：手机上敲 adb 命令时少打几个字。
 */
public final class Features {

    // ---------- 功能 id（= adb 里写进文件的那些名字） ----------
    /** 抖音设置页里的「抖牛」入口（面板本身）。关掉不影响从桌面图标打开模块 App。 */
    public static final String ENTRY = "entry";
    /** 自动领取红包 */
    public static final String RED = "red";
    /** 自动转账 */
    public static final String TRANSFER = "transfer";
    /** 相册回传（选图后回传给宿主） */
    public static final String PICKER = "picker";
    /** 聊天增强：防撤回、消息增强等 */
    public static final String CHAT = "chat";
    /** 自动刷视频 / 自动滑动 */
    public static final String AUTOSCROLL = "autoscroll";
    /** 广告模式（只刷广告） */
    public static final String ADMODE = "admode";
    /** 自动领金币（仅极速版） */
    public static final String COIN = "coin";
    /** 大肥鱼 AI（看视频 + 群回复） */
    public static final String FATFISH = "fatfish";
    /** 余额伪装 */
    public static final String BALANCE = "balance";
    /** 自定义骰子 */
    public static final String DICE = "dice";
    /** 视频页增强：沉浸播放、发布时间浮层 */
    public static final String VIDEO = "video";
    /** 内容过滤 */
    public static final String FILTER = "filter";
    /** 语音转发 */
    public static final String VOICE = "voice";
    /** 评论图片保存 */
    public static final String COMMENT_SAVE = "commentsave";
    /** 无水印保存视频 */
    public static final String NO_WM = "nowm";
    /** 分享面板保存 */
    public static final String SHARE = "share";
    /** 广告拦截 */
    public static final String ADBLOCK = "adblock";
    /** 短剧去广告：播放页贴片 + 激励视频，信息流卡片复用内容过滤的取数通道 */
    public static final String DRAMA_AD = "dramaad";
    /** 红果去广告（仅红果宿主） */
    public static final String HG_AD = "hgad";
    /** 红果沉浸式播放（仅红果宿主） */
    public static final String HG_IMM = "hgimm";
    /** 抖音主题：底栏换肤、毛玻璃底、界面强调色替换 */
    public static final String THEME = "dytheme";
    /** 固定清晰度：视频模型层把目标画质排到候选首位 */
    public static final String QUALITY = "quality";
    /** 虚拟定位（位置定位）：替换宿主读到的经纬度与所在城市，可选地址/城市/区县 */
    public static final String LOCATION = "fakeloc";

    /** 所有 id，按安装顺序排列 —— 面板和测试脚本都从这里取，避免两边写不一样。 */
    public static final String[] ALL = {
            ENTRY, RED, TRANSFER, PICKER, CHAT,
            AUTOSCROLL, ADMODE, COIN, FATFISH, BALANCE,
            DICE, VIDEO, FILTER, VOICE,
            COMMENT_SAVE, NO_WM, SHARE, ADBLOCK, DRAMA_AD,
            HG_AD, HG_IMM, THEME, QUALITY, LOCATION,
    };

    // ---------- 诊断减项（只用于排查，不是功能） ----------
    /** 不装 RedPacketWatcher（它挂 Message 构造器 / setContent / setMsgType） */
    public static final String NO_WATCHER = "no_watcher";
    /** 不挂 Message#getContent 文字通道（只影响大肥鱼取文字） */
    public static final String NO_TEXT_CHANNEL = "no_text";
    /** 整个消息分发器都不挂（红包/转账/大肥鱼全部失效），只用于定位返回失灵 */
    public static final String NO_ROUTER = "no_router";
    /** 只装后台监控（RedPacketWatcher），完全不 hook Message#getMsgType */
    public static final String ONLY_WATCHER = "only_watcher";
    /** 空钩子：只 hook Message#getMsgType 并 proceed，不读不写，用于判断「hook 这个类」本身是否有害 */
    public static final String EMPTY_HOOK = "empty_hook";
    /** 只 hook Message#getContent（空体），用于验证这条单独注入点是否安全 */
    public static final String ONLY_CONTENT = "only_content";

    private static final String FILE_NAME = "doudi_features.txt";

    /** 解析结果：sAll=true 时全开，否则只看 sOn。 */
    private static volatile boolean sAll;
    private static volatile java.util.Set<String> sOn;
    /** 给日志用的一句话结论，只算一次。 */
    private static volatile String sReport;

    private Features() {
    }

    /**
     * 这个功能要不要装。
     *
     * <p>没找到文件 = 全开（按首次安装处理）：全新机器上没有这个 txt，
     * 这时候必须把功能装上，否则用户在抖音里看不到任何入口，会以为模块坏了。
     * 文件存在但为空 = 全关；文件存在并点名 = 只开点名的。
     */
    public static boolean on(String id) {
        load();
        if (sAll) {
            // 全开只对真正的功能生效。诊断减项（no_router / empty_hook …）
            // 必须显式写进文件才会开 —— 否则 all 会把「不装分发器」也当成开启，
            // 红包/转账/大肥鱼的消息通道就整条被跳过（现场日志：消息分发器：已整体跳过）。
            return isFeature(id);
        }
        java.util.Set<String> set = sOn;
        return set != null && set.contains(id);
    }

    private static boolean isFeature(String id) {
        for (String feature : ALL) {
            if (feature.equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** 一句话说明当前闸门状态，装功能前写进日志。 */
    public static String report() {
        load();
        return sReport;
    }

    private static void load() {
        if (sReport != null) {
            return;
        }
        synchronized (Features.class) {
            if (sReport != null) {
                return;
            }
            java.util.Set<String> set = new java.util.HashSet<>();
            boolean all = false;
            String used = null;
            StringBuilder diag = new StringBuilder();
            for (File file : candidates()) {
                boolean exists;
                long length = -1L;
                try {
                    exists = file.exists();
                    if (exists) {
                        length = file.length();
                    }
                } catch (Throwable t) {
                    exists = false;
                }
                diag.append(" | ").append(file.getName()).append(" 有=").append(exists);
                if (!exists || length <= 0) {
                    continue;
                }
                try {
                    BufferedReader reader = new BufferedReader(new FileReader(file));
                    try {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            // 允许行内注释，方便在手机上直接写字说明
                            int hash = line.indexOf('#');
                            if (hash >= 0) {
                                line = line.substring(0, hash);
                            }
                            for (String part : line.split("[,\\s]+")) {
                                part = part.trim();
                                if (part.isEmpty()) {
                                    continue;
                                }
                                if ("all".equalsIgnoreCase(part)) {
                                    all = true;
                                } else if ("none".equalsIgnoreCase(part)) {
                                    set.clear();
                                } else {
                                    set.add(part);
                                }
                            }
                        }
                    } finally {
                        reader.close();
                    }
                    used = file.getAbsolutePath();
                    break;
                } catch (Throwable t) {
                    diag.append(" 读失败=").append(t.getClass().getSimpleName());
                }
            }

            sAll = all;
            sOn = set;
            if (used == null) {
                // ★ 2026-12-13：改成「没文件 = 全开」。
                // 原来的默认是「没文件 = 全关」，本意是测试期让宿主保持干净，
                // 但对外发版之后这个默认就是个坑：用户全新装一台手机，
                // 那个 txt 根本不存在，于是模块在宿主里加载了却一个 hook 都不装 ——
                // 表现就是「勾选了作用域，抖音设置里没有抖牛入口，什么都没生效」。
                // 空文件仍然是全关（那是显式意图），只有「找不到文件」才按首次安装全开。
                sAll = true;
                sReport = "功能总闸：未找到 " + FILE_NAME + "，按首次安装处理，全部功能开启" + diag;
            } else if (all) {
                sReport = "功能总闸：全开（" + used + "）";
            } else if (set.isEmpty()) {
                sReport = "功能总闸：文件为空，全部功能停用（" + used + "）";
            } else {
                sReport = "功能总闸：只开 " + set + "（" + used + "）";
            }
        }
    }

    private static File[] candidates() {
        String pkg = com.doudi.module.DouDiModule.hostPackage();
        File root = android.os.Environment.getExternalStorageDirectory();
        return new File[] {
                new File(root, "Android/media/" + pkg + "/" + FILE_NAME),
                new File(root, FILE_NAME),
                new File("/data/local/tmp/" + FILE_NAME),
        };
    }
}
