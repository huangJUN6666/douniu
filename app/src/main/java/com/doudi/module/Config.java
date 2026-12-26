package com.doudi.module;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedModule;

/**
 * 配置读写。
 *
 * <p>配置落在**独立 JSON 文件**里，见 {@code util/DurablePrefs}（默认
 * {@code /sdcard/Android/media/<宿主包名>/doudi_config.json}）。
 * 面板（宿主进程内）和各个 hook 读写的是同一个文件，改完立刻生效，不需要重启。
 *
 * <p><b>为什么不放宿主自己的 SharedPreferences</b>：抖音是多进程应用，每个进程各自
 * 缓存一份 {@code shared_prefs/doudi_config.xml}；任何一个进程 {@code apply()}
 * 都会把它那份旧快照整份写回，别的进程刚写的键当场消失 —— 重启后就是「设置全恢复默认」。
 * 会话白名单（{@code doudi_sessions.json}）早已因此改成独立文件，主配置 1.53 跟进。
 *
 * <p>宿主 prefs（{@code doudi_config.xml}）现在只当两件事用：首次启用的迁移数据源，
 * 以及外部目录不可用时的兜底。
 */
public final class Config {

    /** 存在抖音沙盒里的文件名（不是模块 App 的 prefs）。 */
    public static final String PREFS = "doudi_config";

    /** 旧版本写在模块 App 里的文件名，用于首次迁移。 */
    private static final String LEGACY_PREFS = "doudi";

    public static final String KEY_ENABLED = "auto_grab";

    /**
     * 后台监控：不靠界面也能发现红包。
     *
     * <p>默认开。旧版靠消息列表渲染时才被调用，抖音在后台列表不渲染，
     * 于是「红包到了但没人问类型」——必须切回前台才领得到。
     * 这个开关控制的是不依赖 UI 的那条通道。
     */
    public static final String KEY_BG_WATCH = "bg_watch";

    public static final String KEY_DELAY = "delay_ms";
    public static final String KEY_SKIP = "skip_words";
    public static final String KEY_ANTI_RECALL = "anti_recall";
    /** 会话语音保存开关。 */
    public static final String KEY_VOICE_SAVE = "voice_save";
    /** 会话表情包保存开关：长按聊天里的表情 / 表情包，菜单里出现「保存表情」。 */
    public static final String KEY_STICKER_SAVE = "sticker_save";
    /** 评论区语音保存开关（和会话语音分开，互不影响）。 */
    public static final String KEY_COMMENT_VOICE_SAVE = "comment_voice_save";
    /** 评论区图片保存：开了之后，评论区保存的图片走无水印原图。 */
    public static final String KEY_COMMENT_IMAGE_SAVE = "comment_image_save";
    /** 无水印保存视频：开了之后，分享面板的「保存本地」存的是无水印版，且不受作者下载限制。 */
    public static final String KEY_SAVE_NO_WATERMARK = "save_no_watermark";
    public static final String KEY_DICE = "dice_value";

    /** 自动续火花总开关：开启后，每天给有火花但今天还没互动的会话自动发一条。 */
    public static final String KEY_SPARK_ENABLED = "spark_enabled";
    /** 续火花文案（每条会话每天最多发一条）。 */
    public static final String KEY_SPARK_TEXT = "spark_text";
    /** 群聊火花是否也自动续（默认关，避免在群里自动发言）。 */
    public static final String KEY_SPARK_GROUP = "spark_group";
    /** 续火花发送记录：{日期}|{会话ID},{会话ID}，防止同一天重复发送。 */
    public static final String KEY_SPARK_SENT = "spark_sent";

    /** 面板深色模式。 */
    public static final String KEY_DARK = "ui_dark";

    /** 主题：auto / light / dark */
    public static final String KEY_THEME_MODE = "theme_mode";

    /**
     * 主题风格预设（见 {@code ui/Theme}）：douyin / aurora / violet / sunset / jade / sakura / graphite / candy。
     *
     * <p>一个预设同时决定主色、副色和背景渐变。选预设会顺手把「主题色」键改成该预设的主色，
     * 否则那一行会显示成上一套的颜色，看着像没生效。
     */
    public static final String KEY_THEME_PRESET = "theme_preset";
    /** 主题色（ARGB），默认抖音红 */
    public static final String KEY_THEME_ACCENT = "theme_accent";
    /** 背景：空=内置渐变；grad:N=预设渐变；uri:xxx=自选图片 */
    public static final String KEY_THEME_BG = "theme_bg";
    /** 背景图不透明度 0-100（0 等于关掉图，100 最清晰） */
    public static final String KEY_THEME_BG_ALPHA = "theme_bg_alpha";

    /* ---------------------------------------------------------- 抖音主题（宿主界面） */

    /** 抖音主题总开关：关掉后宿主界面恢复原样。默认关，用户在面板里自己打开。 */
    public static final String KEY_DY_THEME_ON = "dy_theme_on";
    /** 抖音主题配色预设 id（与面板主题同一套 Theme.PRESETS，默认 douyin）。 */
    public static final String KEY_DY_THEME_PRESET = "dy_theme_preset";
    /** 抖音主题强调色（ARGB），默认抖音红 #FE2C55。 */
    public static final String KEY_DY_THEME_ACCENT = "dy_theme_accent";
    /** 底栏换肤：圆角主题底 + 选中项图标/文字用强调色。默认开。 */
    public static final String KEY_DY_THEME_BAR = "dy_theme_bar";
    /** 底栏毛玻璃：半透明底，隐约透出画面（无实时模糊）。默认开。 */
    public static final String KEY_DY_THEME_GLASS = "dy_theme_glass";
    /** 界面强调色：首页顶部标签等品牌红文字替换成强调色。默认开。 */
    public static final String KEY_DY_THEME_TINT = "dy_theme_tint";
    /** 主题包样式：classic 经典 / liquid 液态玻璃 / bubble 气泡主题。默认 classic。 */
    public static final String KEY_DY_THEME_STYLE = "dy_theme_style";

    /* ---------------------------------------------------------- 虚拟定位（位置 / 坐标） */

    /**
     * 虚拟定位总开关：开启后把宿主读到的经纬度与所在城市替换成面板里选的地址。
     *
     * <p>和「IP 属地定位」不是一回事：这个改的是定位模块（GPS / 高德 / BDLocation）吐出来的
     * 位置坐标与城市，属于位置定位；IP 属地改的是 VPN 出口 IP，属于网络出口定位。
     */
    public static final String KEY_FAKE_LOC_ON = "fake_loc_on";
    /** 目标纬度（GCJ-02，十进制度，字符串存避免 double 精度/格式问题）。 */
    public static final String KEY_FAKE_LOC_LAT = "fake_loc_lat";
    /** 目标经度（GCJ-02）。 */
    public static final String KEY_FAKE_LOC_LNG = "fake_loc_lng";
    public static final String KEY_FAKE_LOC_PROVINCE = "fake_loc_province";
    public static final String KEY_FAKE_LOC_CITY = "fake_loc_city";
    public static final String KEY_FAKE_LOC_DISTRICT = "fake_loc_district";
    /** 选中的地点名（用于面板展示，如「东城区」「杭州市」）。 */
    public static final String KEY_FAKE_LOC_NAME = "fake_loc_name";

    /** 默认坐标：北京市（天安门附近，GCJ-02）。 */
    public static final String DEFAULT_FAKE_LOC_LAT = "39.904200";
    public static final String DEFAULT_FAKE_LOC_LNG = "116.407400";
    public static final String DEFAULT_FAKE_LOC_NAME = "北京市";
    public static final String DEFAULT_FAKE_LOC_PROVINCE = "北京市";
    public static final String DEFAULT_FAKE_LOC_CITY = "北京市";

    /**
     * 固定清晰度：auto 不锁定 / 360p / 480p / 540p / 720p / 1080p / 2k / 4k / origin。
     * 在视频模型层把目标档位排到候选首位，预加载和起播读的是同一份列表。
     */
    public static final String KEY_VIDEO_QUALITY = "video_quality";

    /** 平板/大屏适配：面板与弹窗限宽居中。默认开，只在平板/大屏设备上生效。 */
    public static final String KEY_PAD_ADAPT = "pad_adapt";

    /**
     * 临时接口预设（SCNet Token Plan，OpenAI 兼容）。
     *
     * <p>只是「一键填入」用的模板，不自动生效：用户点一下才会写进配置。
     * 面板里可以随时改成自己的地址和 key。
     */
    public static final String DEFAULT_AI_BASE = "https://api.scnet.cn/api/llm/v1";
    public static final String DEFAULT_AI_KEY =
            "sk-tp-ODgzLTExNzE1ODM1NDQ2LTE3OTU5MzE3MzEzOTY=";
    public static final String DEFAULT_AI_MODEL = "DeepSeek-V4.1-Flash-1017-Event";

    /** AI 助手：接口地址、密钥、模型、总开关。 */
    public static final String KEY_AI_ENABLED = "ai_enabled";
    public static final String KEY_AI_PROVIDER = "ai_provider";
    public static final String KEY_AI_BASE = "ai_base";
    public static final String KEY_AI_KEY = "ai_key";
    public static final String KEY_AI_MODEL = "ai_model";

    /** 转账：收到私信转账后自动确认收款（默认关，风控自负）。 */
    public static final String KEY_TRANSFER = "auto_transfer";

    /** 自动刷视频赚金币：定时翻到下一个视频。 */
    public static final String KEY_AUTO_SCROLL = "auto_scroll";
    /** 每个视频停留秒数（含随机抖动），太短会被判无效观看。 */
    public static final String KEY_SCROLL_SECONDS = "scroll_seconds";
    /** 随机区间下限 / 上限（秒）：每次在两个值之间取一个随机停留时长。 */
    public static final String KEY_SCROLL_MIN = "scroll_min";
    public static final String KEY_SCROLL_MAX = "scroll_max";
    /** 节奏模式：random=区间随机；finish=刷完当前视频再翻；ai=交给大肥鱼决定。 */
    public static final String KEY_SCROLL_MODE = "scroll_mode";
    /** 大肥鱼：用 AI 按人设决定每个视频看多久。 */
    public static final String KEY_FATFISH = "fatfish_enabled";
    /** 大肥鱼人设/规则，空则用内置默认。 */
    public static final String KEY_FATFISH_PERSONA = "fatfish_persona";
    /** 大肥鱼点赞（默认关，风控自负）。 */
    public static final String KEY_FATFISH_LIKE = "fatfish_like";
    /** 大肥鱼评论（默认关，风险最高，建议只在自己的号上试）。 */
    public static final String KEY_FATFISH_COMMENT = "fatfish_comment";

    /** 群聊自动回复总开关（大肥鱼·会话）。 */
    public static final String KEY_FATFISH_GROUP_REPLY = "fatfish_group_reply";

    /** 回复频率：0=每条都回 1=三到五条回一次 2=十几条回一次。 */
    public static final String KEY_FATFISH_GROUP_RATE = "fatfish_group_rate";

    /** 允许自动回复的会话 id 列表（JSON 数组）。空 = 全部会话。 */
    public static final String KEY_FATFISH_SESSIONS = "fatfish_sessions";

    /** 最近见过的会话：[{"id":"...","name":"..."}]，给选择列表用。 */
    public static final String KEY_FATFISH_SEEN = "fatfish_seen";

    /** 回所有群（消息列表页那个总开关）。 */
    public static final String KEY_FATFISH_ALL = "fatfish_all";
    /** 主动接话：关着时只有消息里出现触发词才回（默认关，避免在互赞群里瞎接） */
    public static final String KEY_FATFISH_ACTIVE = "fatfish_active_chat";
    /** 触发词：消息里出现它就当是在叫大肥鱼 */
    public static final String KEY_FATFISH_TRIGGER = "fatfish_trigger";
    /** 评论每天上限，默认 3 条。 */
    // 注：KEY_FATFISH_COMMENT 的默认值在 fatFishComment() / commentEnabled() 里 */

    public static final String KEY_FATFISH_COMMENT_MAX = "fatfish_comment_max";

    /** 人设预设 id（gugu/laotie/tech/aunt/youth/custom）。 */
    public static final String KEY_FATFISH_PRESET = "fatfish_preset";

    /** 一条龙：开着它，刷视频 / 点赞 / 评论 / 看广告全自动随机跑。 */
    public static final String KEY_AUTO_FLOW = "auto_flow";
    /** 一条龙目标时长（分钟），默认 60。 */
    public static final String KEY_FLOW_MINUTES = "flow_minutes";
    /** 一条龙目标广告条数，默认 15。 */
    public static final String KEY_FLOW_ADS = "flow_ads";
    /** 点赞概率（百分比），固定模式下直接用这个值。 */
    public static final String KEY_FLOW_LIKE_RATE = "flow_like_rate";
    /** 评论概率（百分比），固定模式下直接用这个值。 */
    public static final String KEY_FLOW_COMMENT_RATE = "flow_comment_rate";

    /**
     * 点赞 / 评论概率的取法：
     * {@code random}=每次在 [最小, 最大] 里重新摇一个（真随机，不像固定值那样每条一模一样）；
     * {@code fixed}=固定用设置的那个百分比。
     */
    public static final String KEY_LIKE_MODE = "like_mode";
    public static final String KEY_LIKE_MIN = "like_min";
    public static final String KEY_LIKE_MAX = "like_max";
    public static final String KEY_COMMENT_MODE = "comment_mode";
    public static final String KEY_COMMENT_MIN = "comment_min";
    public static final String KEY_COMMENT_MAX = "comment_max";

    /** 评论前先往下翻几条别人的评论（像真人一样先看看）。 */
    public static final String KEY_BROWSE_COMMENTS = "browse_comments";
    /** 最多翻几次，1~6。 */
    public static final String KEY_BROWSE_TIMES = "browse_times";

    /**
     * 评论发到哪儿：{@code video}=只发视频一级评论；{@code reply}=只回复别人的评论；
     * {@code mix}=按 {@link #KEY_REPLY_PERCENT} 的比例随机。
     *
     * <p>为什么要能选：一级评论在视频下面，所有人都看得见，风险高；
     * 回复别人是挂在某个楼层里的，曝光小、更像真人闲聊。
     * 但只回复别人又会让自己的主页评论列表很怪，所以默认混合。
     */
    public static final String KEY_COMMENT_TARGET = "comment_target";
    /** 混合模式下「回复别人」的占比（%），默认 35。 */
    public static final String KEY_REPLY_PERCENT = "reply_percent";
    /** 回复时跳过最上面几条（置顶/热评），默认 2，避免老是回同一个人。 */
    public static final String KEY_REPLY_SKIP_TOP = "reply_skip_top";
    /** 回复内容是否让 AI 针对「被回复的那条评论」重写，默认开。 */
    public static final String KEY_REPLY_AI = "reply_ai";

    /** 单独开关：刷视频时顺手把「看广告得金币」也做了。 */
    public static final String KEY_AD_TASK = "ad_task";

    /**
     * 广告模式：只刷广告，遇到 0.01 类超低价商品广告就停下来看完并记录。
     *
     * <p>注意这不是「强制刷出 0.01 广告」——出哪条广告是服务端竞价决定的。
     * 这个模式做的是「喂信号」：把时间留给广告、看到就完播，
     * 同类广告的曝光概率才会上去。
     */
    public static final String KEY_AD_MODE = "ad_mode";
    /** 命中目标广告后停留多少秒（默认 10）。 */
    public static final String KEY_AD_HOLD = "ad_hold_seconds";
    /** 是否只把 0.01 这类超低价广告当目标（关掉则所有广告都停）。 */
    public static final String KEY_AD_ONLY_CHEAP = "ad_only_cheap";
    /** 0.01 广告记录（一行一条，最新在前）。 */
    public static final String KEY_AD_RECORDS = "ad_records";
    /** 自动领金币任务：进任务页自动点签到/开宝箱/领取。 */
    public static final String KEY_COIN_TASK = "coin_task";

    /** 私聊 / 群聊各自的开关。 */
    public static final String KEY_GRAB_PRIVATE = "grab_private";
    public static final String KEY_GRAB_GROUP = "grab_group";

    /** 红包延迟区间：私聊 / 群聊各自的最小、最大值（毫秒）。 */
    public static final String KEY_DELAY_MIN_PRIVATE = "delay_min_private";
    public static final String KEY_DELAY_MAX_PRIVATE = "delay_max_private";
    public static final String KEY_DELAY_MIN_GROUP = "delay_min_group";
    public static final String KEY_DELAY_MAX_GROUP = "delay_max_group";

    /**
     * 内容过滤：自动跳过指定类型的信息流。
     *
     * 三个开关各自独立，因为用户诉求差别很大：
     * 有人只烦广告，有人不想看图文（图片轮播），有人看到直播就划走。
     */
    public static final String KEY_SKIP_AD = "skip_ad";
    public static final String KEY_SKIP_IMAGE = "skip_image";
    public static final String KEY_SKIP_LIVE = "skip_live";

    /**
     * 短剧去广告：短剧播放页的贴片广告 + 推荐流里的短剧广告卡片。
     *
     * <p>和信息流广告不是一条路。信息流广告是一条 Aweme，带 isAd 标记，
     * 靠「识别到就划走」处理；短剧贴片是播放器里的广告位
     * （APP_VIDEO_PATCH_AD_PRE / POST），它不占信息流的位置，划走那套对它无效，
     * 只能在广告位开关那一层直接关掉。
     *
     * <p>默认关：短剧广告位同时被「看广告解锁下一集」复用，
     * 打开后解锁流程会变成秒过 —— 对想拿奖励的用户是好事，但属于行为改变，
     * 不默认替用户做主。
     */
    public static final String KEY_SKIP_DRAMA_AD = "skip_drama_ad";

    public static boolean skipDramaAd() {
        return bool(KEY_SKIP_DRAMA_AD, false);
    }

    /**
     * 内容过滤的进阶条件：文案关键词、作者、最低点赞。
     *
     * 默认全部为空/0，也就是不生效 —— 这类条件比"跳过广告"主观得多，
     * 没配过就不该动用户的信息流。
     */
    public static final String KEY_FILTER_WORDS = "filter_words";
    public static final String KEY_FILTER_AUTHORS = "filter_authors";
    public static final String KEY_FILTER_MIN_LIKE = "filter_min_like";

    /**
     * 黑白调试：打开后把采样/探针这类高频诊断日志也写进面板的「日志」页。
     *
     * 为什么默认关：这些日志一次几百字符，几十条就能把 200 行缓冲冲干净，
     * 排查其他功能时反而看不到关键信息。需要时再打开。
     */
    public static final String KEY_DEBUG_LOG = "debug_log";

    public static boolean debugLog() {
        return bool(KEY_DEBUG_LOG, false);
    }

    /* -------------------------------------------------------- 桌面图标可见性 */

    /** 自动隐藏桌面图标：模块在抖音里跑起来之后，桌面那个入口就没必要留着了。 */
    public static final String KEY_AUTO_HIDE_LAUNCHER = "auto_hide_launcher";

    public static boolean autoHideLauncher() {
        return bool(KEY_AUTO_HIDE_LAUNCHER, true);
    }

    /* ------------------------------------------------------------ 版本检查 */

    /** 最近一次从 GitHub 查到的最新 tag（带 v，如 v1.40.0）。空表示还没查过或查询失败。 */
    public static final String KEY_LATEST_VERSION = "latest_version";

    public static String latestVersion() {
        return text(KEY_LATEST_VERSION, "");
    }

    public static void putLatestVersion(String tag) {
        putStringFor(KEY_LATEST_VERSION, tag == null ? "" : tag);
    }

    public static final int DEFAULT_DELAY = 500;

    /** 余额伪装：固定余额（分），-1 表示不改。 */
    public static final String KEY_BALANCE_FIXED = "balance_fixed";
    /** 余额伪装：在真实余额上的偏移（分），可为负。 */
    public static final String KEY_BALANCE_OFFSET = "balance_offset";
    /** 余额伪装：真实余额变化时是否同步跟着变。 */
    public static final String KEY_BALANCE_FOLLOW = "balance_follow";

    /**
     * 余额伪装临时静音：开着它伪装不生效，但填好的三项明细都留着。
     *
     * <p>为什么需要：排查「数字位置偏了 / 涂改块看得见」这类问题时，
     * 得能一键看到原页面长什么样；如果只能靠清空明细来关，一关一开就要重填一遍。
     */
    public static final String KEY_BALANCE_MUTE = "balance_mute";

    public static boolean balanceMuted() {
        return bool(KEY_BALANCE_MUTE, false);
    }

    /** 红果去广告开关（红果宿主自己的配置键，默认开）。 */
    public static final String KEY_HG_ADBLOCK = "hg_adblock";

    public static boolean hgAdBlock() {
        return bool(KEY_HG_ADBLOCK, true);
    }

    /** 红果沉浸式播放开关（默认关，和抖音的 immersive 互不影响）。 */
    public static final String KEY_HG_IMMERSIVE = "hg_immersive";

    public static boolean hgImmersive() {
        return bool(KEY_HG_IMMERSIVE, false);
    }

    /**
     * 资产伪装：明细分项（分）。
     *
     * 为什么改成「填明细、总资产自动求和」：
     * 总资产 = 抖音零钱 + 我的收入 + 活动红包，这三项在页面上是并列展示的。
     * 如果只填一个总资产、明细随便编，用户自己一加就露馅。
     * 现在让用户只填三项明细，总资产由三者相加得出，页面上永远自洽。
     */
    public static final String KEY_ASSET_CHANGE = "asset_change";       // 抖音零钱
    public static final String KEY_ASSET_INCOME = "asset_income";       // 我的收入
    public static final String KEY_ASSET_REDPACKET = "asset_redpacket"; // 活动红包

    /** 分项：抖音零钱（分），-1 表示不动这一项。 */
    public static long assetChange() {
        return assetLng(KEY_ASSET_CHANGE, -1L);
    }

    /** 分项：我的收入（分），-1 表示不动这一项。 */
    public static long assetIncome() {
        return assetLng(KEY_ASSET_INCOME, -1L);
    }

    /** 分项：活动红包（分），-1 表示不动这一项。 */
    public static long assetRedPacket() {
        return assetLng(KEY_ASSET_REDPACKET, -1L);
    }

    /** 是否配了任意一项明细。 */
    public static boolean hasAssetItems() {
        return assetChange() >= 0 || assetIncome() >= 0 || assetRedPacket() >= 0;
    }

    /** 总资产 = 三项明细之和（未配置的按 0 计）。 */
    public static long assetTotal() {
        return Math.max(0, assetChange())
                + Math.max(0, assetIncome())
                + Math.max(0, assetRedPacket());
    }

    /**
     * 真正的配置存储：独立 JSON 文件（见 {@code util/DurablePrefs}）。
     *
     * <p>为什么不再用宿主沙盒的 {@code doudi_config.xml}：抖音是多进程应用，
     * 每个进程各持一份那份 xml 的内存副本，任何一个进程 {@code apply()} 一次，
     * 就会用它那份旧快照整份覆盖文件 —— 面板刚拨的开关在这一次覆盖里消失，
     * 重启后读回来就是默认值。会话白名单当初因为同一个原因改成了独立文件，
     * 主配置这一版跟上。
     */
    private static volatile com.doudi.module.util.DurablePrefs filePrefs;

    /** 旧方案用的宿主 prefs，现在只当「首次迁移的数据源」和文件不可用时的兜底。 */
    private static volatile SharedPreferences hostPrefs;
    private static volatile SharedPreferences legacyPrefs;
    private static volatile Context hostContext;
    private static volatile boolean seeded;

    private Config() {
    }

    static void attach(XposedModule module) {
        try {
            legacyPrefs = module.getRemotePreferences(LEGACY_PREFS);
        } catch (Throwable t) {
            Log.w(DouDiModule.TAG, "旧配置不可读: " + t);
        }
        // onPackageReady 阶段 Application 往往还没创建，currentApplication() 返回 null。
        // 这里不能因为拿不到就永久降级成只读缓存，否则面板写的宿主沙盒和 hook 读的不是同一个文件，
        // 表现就是「开关点了但完全没生效」。
        hostContext = currentApplication();
        if (hostContext == null) {
            scheduleContextRetry();
        }
        Log.i(DouDiModule.TAG, "配置已连接, 存储=" + (filePrefs != null ? "文件" : "待初始化")
                + " auto_grab=" + autoGrab());
    }

    /** 等 Application 就位后再把宿主 prefs 真正打开。 */
    private static void scheduleContextRetry() {
        new Thread(() -> {
            // 总时长仍是 20 秒，只是间隔从固定 200ms 改成逐步放慢：
            // Application 通常几百毫秒内就绪，快路径不受影响；慢机型也不会空转 100 次。
            long deadline = System.currentTimeMillis() + 20_000L;
            for (int i = 0; System.currentTimeMillis() < deadline; i++) {
                if (!com.doudi.module.util.Retry.pause(i)) {
                    return;
                }
                Context context = currentApplication();
                if (context == null) {
                    continue;
                }
                hostContext = context;
                SharedPreferences p = prefs();
                // 配置真正可读之后同步一次「黑白调试」开关：
                // attach 阶段 Application 往往还没创建，那时读到的永远是默认值。
                try {
                    com.doudi.module.util.Logs.setVerbose(debugLog());
                } catch (Throwable ignored) {
                }
                Log.i(DouDiModule.TAG, "配置延迟初始化完成 存储="
                        + (p instanceof com.doudi.module.util.DurablePrefs
                        ? ((com.doudi.module.util.DurablePrefs) p).path() : "只读缓存")
                        + " auto_grab=" + autoGrab());
                return;
            }
            Log.w(DouDiModule.TAG, "配置延迟初始化超时，仍使用只读缓存");
        }, "doudi-config-init").start();
    }

    /** 配置存储：优先独立 JSON 文件；文件拿不到才退回宿主 prefs，最后是框架给的只读缓存。 */
    public static SharedPreferences prefs() {
        com.doudi.module.util.DurablePrefs ready = filePrefs;
        if (ready != null) {
            return ready;
        }
        Context context = context();
        if (context == null) {
            // Application 还没创建。这时**必须**还返回点东西：几百处 hook 直接读开关，
            // 返回 null 只会让它们静默走默认值。contextRetry 就绪后会换成文件存储。
            return hostPrefs != null ? hostPrefs : legacyPrefs;
        }
        synchronized (Config.class) {
            if (filePrefs != null) {
                return filePrefs;
            }
            try {
                com.doudi.module.util.DurablePrefs created =
                        com.doudi.module.util.DurablePrefs.open(context, PREFS);
                seedFirstRun(context, created);
                filePrefs = created;
                Log.i(DouDiModule.TAG, "配置存储=文件 " + created.path());
                return created;
            } catch (Throwable t) {
                Log.e(DouDiModule.TAG, "配置文件存储不可用，退回宿主 prefs", t);
            }
            try {
                SharedPreferences p = hostPrefs;
                if (p == null) {
                    p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                    hostPrefs = p;
                    seedFromLegacy(p);
                }
                return p;
            } catch (Throwable t) {
                Log.e(DouDiModule.TAG, "宿主配置也不可用", t);
                return legacyPrefs;
            }
        }
    }

    /**
     * 首次启用（配置文件还不存在）时把旧数据搬过来，避免升级后全变默认值。
     *
     * <p>优先级：宿主 prefs（1.52 及以前写在 {@code doudi_config.xml} 里的）
     * 高于框架只读缓存里的更老开关。文件一旦存在就一步都不动 ——
     * 用户后来改的值永远以文件为准。
     */
    private static void seedFirstRun(Context context, com.doudi.module.util.DurablePrefs target) {
        if (seeded) {
            return;
        }
        seeded = true;
        try {
            if (target.exists()) {
                return;
            }
            java.util.LinkedHashMap<String, Object> merged = new java.util.LinkedHashMap<>();
            SharedPreferences old = hostPrefs;
            if (old == null) {
                try {
                    old = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                    hostPrefs = old;
                } catch (Throwable ignored) {
                }
            }
            if (old != null) {
                try {
                    for (Map.Entry<String, ?> entry : old.getAll().entrySet()) {
                        if (entry.getValue() != null) {
                            merged.put(entry.getKey(), entry.getValue());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (legacyPrefs != null) {
                try {
                    for (Map.Entry<String, ?> entry : legacyPrefs.getAll().entrySet()) {
                        if (entry.getValue() != null && !merged.containsKey(entry.getKey())) {
                            merged.put(entry.getKey(), entry.getValue());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!merged.isEmpty()) {
                target.seed(merged);
                Log.i(DouDiModule.TAG, "配置已迁移到文件 " + merged.size() + " 项");
            }
        } catch (Throwable t) {
            Log.w(DouDiModule.TAG, "配置迁移失败 " + t);
        }
    }

    /** 首次启用时把旧版写在模块 App 里的开关迁过来，避免升级后要重新点一遍。 */
    private static void seedFromLegacy(SharedPreferences target) {
        if (seeded) {
            return;
        }
        seeded = true;
        try {
            if (target.contains(KEY_ENABLED)) {
                return;
            }
            SharedPreferences source = legacyPrefs;
            if (source == null) {
                return;
            }
            Map<String, ?> all = source.getAll();
            if (all.isEmpty()) {
                return;
            }
            SharedPreferences.Editor editor = target.edit();
            for (Map.Entry<String, ?> entry : all.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Boolean) {
                    editor.putBoolean(entry.getKey(), (Boolean) value);
                } else if (value instanceof Integer) {
                    editor.putInt(entry.getKey(), (Integer) value);
                } else if (value instanceof String) {
                    editor.putString(entry.getKey(), (String) value);
                }
            }
            editor.apply();
            Log.i(DouDiModule.TAG, "已从旧配置迁移 " + all.size() + " 项");
        } catch (Throwable t) {
            Log.w(DouDiModule.TAG, "迁移旧配置失败 " + t);
        }
    }

    public static Context context() {
        Context context = hostContext;
        if (context != null) {
            return context;
        }
        context = currentApplication();
        hostContext = context;
        return context;
    }

    private static Context currentApplication() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method method = activityThread.getDeclaredMethod("currentApplication");
            method.setAccessible(true);
            Object app = method.invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean bool(String key, boolean def) {
        SharedPreferences p = prefs();
        if (p == null) {
            return def;
        }
        try {
            return p.getBoolean(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 读一个布尔开关（默认 false），供高频轮询路径使用。 */
    public static boolean boolViaPrefs(String key) {
        return bool(key, false);
    }

    /** 给功能模块用的整数读写（大肥鱼评论计数这类内部状态）。 */
    public static int integerFor(String key, int def) {
        return integer(key, def);
    }

    public static void putIntFor(String key, int value) {
        SharedPreferences p = prefs();
        if (p == null) {
            return;
        }
        try {
            p.edit().putInt(key, value).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void putLongFor(String key, long value) {
        SharedPreferences p = prefs();
        if (p == null) {
            return;
        }
        try {
            p.edit().putLong(key, value).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void putBooleanFor(String key, boolean value) {
        SharedPreferences p = prefs();
        if (p == null) {
            return;
        }
        try {
            p.edit().putBoolean(key, value).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void putStringFor(String key, String value) {
        SharedPreferences p = prefs();
        if (p == null) {
            return;
        }
        try {
            p.edit().putString(key, value).apply();
        } catch (Throwable ignored) {
        }
    }

    /* ---------------------------------------------------------- 金币任务状态 */

    /** 任务完成状态的缓存键（按天存，格式见 {@link #coinTaskStatus()}）。 */
    public static final String KEY_COIN_STATUS = "coin_status";

    /**
     * 最近一次在金币任务页看到的任务状态。
     *
     * <p>格式：{@code 2026-12-04|签到=1;领金币=0;吃饭=0;预约=1}
     * 前半截是采集日期，后面是「任务名=是否完成」。
     * 日期不是今天的就当没数据 —— 昨天的签到状态摆到今天会误导人。
     */
    public static String coinTaskStatus() {
        return text(KEY_COIN_STATUS, "");
    }

    public static void putCoinTaskStatus(String value) {
        putStringFor(KEY_COIN_STATUS, value);
    }

    /** 从缓存里取某个任务今天是否完成；没有记录返回 null（显示成「—」）。 */
    public static Boolean coinTaskDone(String task) {
        String raw = coinTaskStatus();
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        int bar = raw.indexOf('|');
        if (bar <= 0) {
            return null;
        }
        String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
        if (!today.equals(raw.substring(0, bar))) {
            return null;
        }
        for (String item : raw.substring(bar + 1).split(";")) {
            int eq = item.indexOf('=');
            if (eq > 0 && item.substring(0, eq).equals(task)) {
                return "1".equals(item.substring(eq + 1));
            }
        }
        return null;
    }

    public static int integer(String key, int def) {
        SharedPreferences p = prefs();
        if (p == null) {
            return def;
        }
        try {
            return p.getInt(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 面板是否深色。 */
    public static boolean darkMode() {
        return bool(KEY_DARK, false);
    }

    /** 读字符串配置，空值用默认值兜底（AI 接口这类要默认值的场景）。 */
    public static String text(String key, String def) {
        String value = rawText(key);
        return value == null || value.isEmpty() ? def : value;
    }

    public static boolean autoGrab() {
        return bool(KEY_ENABLED, false);
    }

    /** 后台监控，默认开（关掉等于退回旧行为：只在会话说在前台时领）。 */
    public static boolean bgWatch() {
        return bool(KEY_BG_WATCH, true);
    }

    /** 私聊红包，默认开（总开关打开时才看这个）。 */
    public static boolean grabPrivate() {
        return bool(KEY_GRAB_PRIVATE, true);
    }

    /** 群聊红包，默认开。 */
    public static boolean grabGroup() {
        return bool(KEY_GRAB_GROUP, true);
    }

    /** 自动接收转账，默认关。 */
    public static boolean transferAuto() {
        return bool(KEY_TRANSFER, false);
    }

    /** 自动刷视频，默认关（会持续占用前台）。 */
    public static boolean autoScroll() {
        return bool(KEY_AUTO_SCROLL, false);
    }

    /** 每个视频停留秒数，默认 12 秒；夹在 5~120 之间防呆。 */
    public static int scrollSeconds() {
        int sec = integer(KEY_SCROLL_SECONDS, 12);
        return Math.max(5, Math.min(120, sec));
    }

    /** 随机区间下限（秒），默认 12；夹在 5~600。 */
    public static int scrollMinSec() {
        int sec = integer(KEY_SCROLL_MIN, 12);
        return Math.max(5, Math.min(600, sec));
    }

    /** 随机区间上限（秒），默认 60；不会小于下限。 */
    public static int scrollMaxSec() {
        int sec = integer(KEY_SCROLL_MAX, 60);
        sec = Math.max(5, Math.min(600, sec));
        return Math.max(scrollMinSec(), sec);
    }

    // ---- 点赞节奏（面板可调，hook 里必须读，否则等于没设） ----

    public static final String KEY_LIKE_MAX_PER_RUN = "like_max_per_run";
    public static final String KEY_LIKE_GAP = "like_gap_sec";
    public static final String KEY_COMMENT_GAP = "comment_gap_sec";
    public static final String KEY_SENSITIVE_FILTER = "sensitive_filter";
    public static final String KEY_FLOW_VIDEO_TARGET = "flow_video_target";
    public static final String KEY_FOLLOW_PERSONA = "follow_persona";

    /**
     * 点赞 / 评论 / 看多久是否完全交给 AI 人设决定。
     *
     * <p>开着的时候：不再按面板上的概率掷骰子，AI 说「这条值得赞」就赞、
     * 说「想接一句」就评、说「多看一会儿」就多停 —— 全部按人设的性格来。
     * 这样行为才不是「每条 28%」，而是「温柔的人偏爱温柔的内容」。
     */
    public static boolean followPersona() {
        return bool(KEY_FOLLOW_PERSONA, false);
    }

    public static final String KEY_SESSION_PATROL = "session_patrol";

    /**
     * 消息页巡逻：不开任何一个群，也能在消息页监控。
     *
     * <p>大肥鱼原来只在「已经打开的那个会话」里工作 —— 因为它是挂在消息列表绑定上的，
     * 不点进群就收不到消息。打开这个开关以后，它会自己在消息页盯着：
     * 哪个群冒出未读，就点进去回一条，然后退回消息页，接着盯下一个。
     * 这样才谈得上「多群同时看着」。
     */
    public static boolean sessionPatrol() {
        return bool(KEY_SESSION_PATROL, false);
    }

    /** 本次运行刷到多少条就停；0 = 不限，只看时长。 */
    public static int flowVideoTarget() {
        int v = integer(KEY_FLOW_VIDEO_TARGET, 0);
        return Math.max(0, Math.min(5000, v));
    }

    /** 遇到直播卡片/直播间是否直接跳过。关掉就按普通视频停一会儿再翻（不点赞不评论）。 */
    public static boolean skipLive() {
        return bool(KEY_SKIP_LIVE, true);
    }

    /** 本次运行最多点赞几个；0 = 不限。默认 0，靠概率控制就够了。 */
    public static int likeMaxPerRun() {
        int v = integer(KEY_LIKE_MAX_PER_RUN, 0);
        return Math.max(0, Math.min(500, v));
    }

    /** 两次点赞之间至少隔几秒。连着点是最像机器的行为之一，默认 8 秒。 */
    public static int likeGapSec() {
        int v = integer(KEY_LIKE_GAP, 8);
        return Math.max(0, Math.min(600, v));
    }

    /** 两条评论之间至少隔几秒。默认 20，比原来的硬编码 12 秒更稳。 */
    public static int commentGapSec() {
        int v = integer(KEY_COMMENT_GAP, 20);
        return Math.max(5, Math.min(900, v));
    }

    /** 敏感话题过滤：命中时政/民族/灾祸类内容就不评，避免账号被限流。默认开。 */
    public static boolean sensitiveFilter() {
        return bool(KEY_SENSITIVE_FILTER, true);
    }

    /** true = 刷完当前视频再翻（受上限保护）；false = 区间随机。 */
    public static boolean scrollWaitFinish() {
        return "finish".equals(text(KEY_SCROLL_MODE, "random"));
    }

    /**
     * 大肥鱼总开关。
     *
     * <p>面板上「大肥鱼自动刷」就是它（{@link #autoFlow()}）：
     * 开了它就是让 AI 按人设决定看什么、看多久，不再有单独的「用 AI 决策」开关。
     * 老用户之前勾过的 {@code KEY_FATFISH} 仍然算数，两个任一为真即可。
     */
    public static boolean fatFishEnabled() {
        return bool(KEY_FATFISH, false) || autoFlow();
    }

    /**
     * 当前人设正文。
     *
     * <p>优先级：选中的预设 &gt; 自定义文本 &gt; 空（由调用方回落默认）。
     * 这样「点一下换个性格」和「自己写一段」能共存，
     * 用户切回预设时也不用把自定义那段删掉。
     */
    public static String fatFishPersona() {
        String preset = text(KEY_FATFISH_PRESET, com.doudi.module.util.Personas.DEFAULT_ID);
        if (!com.doudi.module.util.Personas.CUSTOM.equals(preset)) {
            // ① 先取 skill 版人设（面板上选的那份：说话方式、场景、红线都在里面）。
            //
            // 以前这里只有 Personas.textOf(preset) —— 那是代码里写死的 120 字精简版，
            // 面板上明明选了「咕咕神」，实际用的却是这段「挑视频用」的缩写：
            // 名字换了，脾气没换，群里说话还是那副味道。用户说的
            // 「人设切换不是真正的人设」就是这么来的。
            String fromSkill = com.doudi.module.util.PersonaSkill.promptOf(context(), preset);
            if (!fromSkill.isEmpty()) {
                return fromSkill;
            }
            // ② 再退到内置精简版（skill 读不到时至少还有个性格）
            String presetText = com.doudi.module.util.Personas.textOf(preset);
            if (!presetText.isEmpty()) {
                return presetText;
            }
        }
        return text(KEY_FATFISH_PERSONA, "");
    }

    /** 当前人设 id。 */
    public static String fatFishPreset() {
        return text(KEY_FATFISH_PRESET, com.doudi.module.util.Personas.DEFAULT_ID);
    }

    /** 自定义人设文本（只在 preset=custom 时生效）。 */
    public static String fatFishCustomPersona() {
        return text(KEY_FATFISH_PERSONA, "");
    }

    /** 今天已经评论了几条（跨天自动归零）。 */
    public static int commentUsedToday() {
        String today = new java.text.SimpleDateFormat("yyyyMMdd",
                java.util.Locale.US).format(new java.util.Date());
        if (!today.equals(text("fatfish_comment_date", ""))) {
            return 0;
        }
        return integer("fatfish_comment_count", 0);
    }

    /**
     * 是否自动评论。
     *
     * <p>打开「大肥鱼自动刷」会把它默认置为开，但**不在这里硬绑**：
     * 用户手动关掉后就得保持关，否则面板上明明关着、实际还在评，
     * 那是比少评几条严重得多的问题。
     */
    public static boolean commentEnabled() {
        return bool(KEY_FATFISH_COMMENT, true);
    }

    /**
     * 是否自动点赞。
     *
     * <p>没单独设过时跟随总开关（打开总开关就等于默认点赞）；
     * 一旦用户在面板上点过这个开关，就以用户的选择为准。
     */
    public static boolean likeEnabled() {
        return bool(KEY_FATFISH_LIKE, autoFlow());
    }

    /** 当前人设的显示名，面板和日志用。 */
    public static String personaName() {
        String preset = fatFishPreset();
        if (com.doudi.module.util.Personas.CUSTOM.equals(preset)) {
            return "自定义";
        }
        return com.doudi.module.util.Personas.nameOf(preset);
    }

    /** 一条龙总开关。 */
    public static boolean autoFlow() {
        return bool(KEY_AUTO_FLOW, false);
    }

    /**
     * 一条龙目标时长（分钟），默认 60，上限 4 小时。
     *
     * <p>上限不放到更长是故意的：社区经验是「连续刷广告超过四小时容易被判异常」，
     * 收益也随时间衰减，跑太久反而亏。
     */
    public static int flowMinutes() {
        return Math.max(5, Math.min(240, integer(KEY_FLOW_MINUTES, 60)));
    }

    /** 一条龙目标广告条数，默认 15，夹在 1~100。 */
    public static int flowAds() {
        return Math.max(1, Math.min(100, integer(KEY_FLOW_ADS, 15)));
    }

    /** 点赞概率（%），固定值，默认 25。 */
    public static int flowLikeRate() {
        return Math.max(0, Math.min(100, integer(KEY_FLOW_LIKE_RATE, 25)));
    }

    /** 评论概率（%），固定值，默认 8。 */
    public static int flowCommentRate() {
        return Math.max(0, Math.min(100, integer(KEY_FLOW_COMMENT_RATE, 8)));
    }

    /** 点赞概率取法：默认随机区间，真人不会每条都同一个概率。 */
    public static boolean likeRateRandom() {
        return !"fixed".equals(text(KEY_LIKE_MODE, "random"));
    }

    /** 本次点赞用的概率：随机模式下每次重新摇。 */
    public static int likeRate() {
        if (!likeRateRandom()) {
            return flowLikeRate();
        }
        int min = Math.max(0, Math.min(100, integer(KEY_LIKE_MIN, 15)));
        int max = Math.max(min, Math.min(100, integer(KEY_LIKE_MAX, 35)));
        return min + (int) (Math.random() * (max - min + 1));
    }

    /**
     * 设置模式下单条视频至少看几秒。
     *
     * <p>面板上「每条最短停留 / 最长停留」（scroll_min / scroll_max）从 1.4x 起就一直
     * 存在，但 {@code FatFishHook} **从来没有读过它们** —— 停留时长完全由决策结果决定，
     * AI 说看 46 秒就真看 46 秒。表现就是「开了自动刷，屏幕半天不动」，
     * 用户改了停留时间也毫无变化。这里把它接回后端。
     */
    public static int dwellMinSec() {
        return Math.max(1, Math.min(600, integer(KEY_SCROLL_MIN, 12)));
    }

    /** 设置模式下单条视频最多看几秒（不会低于最小值）。 */
    public static int dwellMaxSec() {
        int min = dwellMinSec();
        return Math.max(min, Math.min(600, integer(KEY_SCROLL_MAX, 60)));
    }

    /** 评论概率取法：默认随机区间。 */
    public static boolean commentRateRandom() {
        return !"fixed".equals(text(KEY_COMMENT_MODE, "random"));
    }    /** 本次评论用的概率：随机模式下每次重新摇。 */
    public static int commentRate() {
        if (!commentRateRandom()) {
            return flowCommentRate();
        }
        int min = Math.max(0, Math.min(100, integer(KEY_COMMENT_MIN, 5)));
        int max = Math.max(min, Math.min(100, integer(KEY_COMMENT_MAX, 12)));
        return min + (int) (Math.random() * (max - min + 1));
    }

    /** 点赞概率的显示文案（面板摘要用）。 */
    public static String likeRateSummary() {
        return likeRateRandom()
                ? "随机 " + integer(KEY_LIKE_MIN, 15) + "~" + integer(KEY_LIKE_MAX, 35) + "%"
                : "固定 " + flowLikeRate() + "%";
    }

    /** 评论概率的显示文案。 */
    public static String commentRateSummary() {
        return commentRateRandom()
                ? "随机 " + integer(KEY_COMMENT_MIN, 5) + "~" + integer(KEY_COMMENT_MAX, 12) + "%"
                : "固定 " + flowCommentRate() + "%";
    }

    /** 评论前是否先翻评论，默认开。 */
    public static boolean browseComments() {
        return bool(KEY_BROWSE_COMMENTS, true);
    }

    /** 最多翻几次评论，默认 2，夹在 1~6。 */
    public static int browseTimes() {
        return Math.max(1, Math.min(6, integer(KEY_BROWSE_TIMES, 2)));
    }

    /** 评论对象：video / reply / mix，非法值一律按 mix。 */
    public static String commentTarget() {
        String value = text(KEY_COMMENT_TARGET, "mix");
        if ("video".equals(value) || "reply".equals(value)) {
            return value;
        }
        return "mix";
    }

    /** 本次评论是不是要回复别人（纯随机判定，结果每次都变）。 */
    public static boolean pickReplyTarget() {
        String mode = commentTarget();
        if ("reply".equals(mode)) {
            return true;
        }
        if ("video".equals(mode)) {
            return false;
        }
        return Math.random() * 100 < replyPercent();
    }

    /** 混合模式下回复别人评论的占比，默认 35，夹在 0~100。 */
    public static int replyPercent() {
        return Math.max(0, Math.min(100, integer(KEY_REPLY_PERCENT, 35)));
    }

    /** 回复时跳过最上面几条，默认 2，夹在 0~6。 */
    public static int replySkipTop() {
        return Math.max(0, Math.min(6, integer(KEY_REPLY_SKIP_TOP, 2)));
    }

    /** 回复时是否让 AI 针对被回复的那条评论重写内容。 */
    public static boolean replyAi() {
        return bool(KEY_REPLY_AI, true);
    }

    /** 评论对象的显示名（面板摘要用）。 */
    public static String commentTargetName() {
        String mode = commentTarget();
        if ("video".equals(mode)) {
            return "只评视频";
        }
        if ("reply".equals(mode)) {
            return "只回复评论";
        }
        return "视频 " + (100 - replyPercent()) + " : 回复 " + replyPercent();
    }

    /** 看广告开关。 */
    public static boolean adTask() {
        return bool(KEY_AD_TASK, false);
    }

    /** 大肥鱼是否自动点赞。 */
    public static boolean fatFishLike() {
        return bool(KEY_FATFISH_LIKE, false);
    }

    /**
     * 会话大肥鱼维护开关。
     *
     * <p>2026-12-07：群聊接话这条路必须把字填进宿主的输入框，
     * 填字会把抖音自己的快捷表情面板带出来；面板不收掉，返回键就被一直吃掉。
     * 现有实现还没稳，按作者要求整体停用，并在界面提示「作者正在修复中」。
     * 功能代码一行没删，改回 false 即恢复。
     */
    public static final boolean GROUP_REPLY_FIXING = true;

    /** 是否处于「作者正在修复中」的维护状态。 */
    public static boolean groupReplyFixing() {
        return GROUP_REPLY_FIXING;
    }

    /** 大肥鱼是否在群聊里自动回复。维护期间一律 false。 */
    public static boolean fatFishGroupReply() {
        return !GROUP_REPLY_FIXING && bool(KEY_FATFISH_GROUP_REPLY, false);
    }

    /** 群聊回复频率：0=每条 1=三到五条 2=十几条。 */
    public static int fatFishGroupRate() {
        int value = integer(KEY_FATFISH_GROUP_RATE, 1);
        return (value < 0 || value > 2) ? 1 : value;
    }

    /** 允许自动回复的会话；空集合表示所有会话都回（结果缓存 10 秒）。 */
    public static java.util.Set<String> fatFishSessionAllow() {
        java.util.Set<String> cached = allowCache;
        // 缓存只留 1.5 秒：面板里刚拨的开关必须马上生效。
        // 之前是 10 秒，用户在会话页关掉的群，10 秒内来的消息照样回 ——
        // 这就是「我明明关了，它还在说话」最直接的原因。
        if (cached != null && System.currentTimeMillis() - allowCacheAt < 1500L) {
            return cached;
        }
        java.util.Set<String> set = new java.util.LinkedHashSet<>(readSessionsRaw());
        allowCache = set;
        allowCacheAt = System.currentTimeMillis();
        return set;
    }

    public static final String KEY_FATFISH_GROUPNO = "fatfish_group_no";

    /**
     * 群号（群资料页上那个 12 位数字）→ 会话 id 的映射。
     *
     * <p>为什么要这张表：会话 id 会随入口变形态（纯数字 / 0:1:uid:uid），
     * 而群号是用户能看见、能记住、也不会变的。用户报「群号 710502591319」时，
     * 我们拿这张表就能找到对应的会话 id，白名单直接按群号也能对上。
     *
     * <p>采集时机：打开群资料页时，页面上明写着「群号：xxxx」，顺手记一笔。
     */
    public static synchronized void rememberGroupNo(String convId, String groupNo) {
        if (convId == null || convId.isEmpty() || groupNo == null || groupNo.isEmpty()) {
            return;
        }
        try {
            org.json.JSONObject map = new org.json.JSONObject(text(KEY_FATFISH_GROUPNO, "{}"));
            if (groupNo.equals(map.optString(convId, ""))) {
                return;
            }
            map.put(convId, groupNo);
            putStringFor(KEY_FATFISH_GROUPNO, map.toString());
            com.doudi.module.util.Logs.add("群号：已记下 群号=" + groupNo + " 会话=" + convId);
        } catch (Throwable ignored) {
        }
    }

    /** 会话 id 对应的群号；没记过就返回空串。 */
    public static synchronized String groupNoOf(String convId) {
        if (convId == null || convId.isEmpty()) {
            return "";
        }
        try {
            org.json.JSONObject map = new org.json.JSONObject(text(KEY_FATFISH_GROUPNO, "{}"));
            return map.optString(convId, "");
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 群号对应的会话 id；没记过就返回空串。 */
    public static synchronized String convIdByGroupNo(String groupNo) {
        if (groupNo == null || groupNo.isEmpty()) {
            return "";
        }
        try {
            org.json.JSONObject map = new org.json.JSONObject(text(KEY_FATFISH_GROUPNO, "{}"));
            java.util.Iterator<String> it = map.keys();
            while (it.hasNext()) {
                String convId = it.next();
                if (groupNo.equals(map.optString(convId, ""))) {
                    return convId;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static final String KEY_FATFISH_DENY = "fatfish_sessions_deny";

    private static java.util.Set<String> denyCache;
    private static long denyCacheAt;

    /**
     * 明确「关掉」的会话。
     *
     * <p>为什么单独存一份：以前关一个群就是从白名单里删掉，可「全部群都接」开着时
     * 删不删都一样 —— 它照样回。用户看到的就是「我明明关了它还在说话」。
     * 现在关掉的群记在这里，优先级高于「全部群都接」，关了就真的不响。
     */
    public static java.util.Set<String> fatFishSessionDeny() {
        java.util.Set<String> cached = denyCache;
        if (cached != null && System.currentTimeMillis() - denyCacheAt < 1500L) {
            return cached;
        }
        java.util.Set<String> set = new java.util.LinkedHashSet<>(readDenyRaw());
        denyCache = set;
        denyCacheAt = System.currentTimeMillis();
        return set;
    }

    public static void setFatFishSessionDeny(java.util.Collection<String> ids) {
        writeDenyRaw(new java.util.LinkedHashSet<>(ids == null
                ? java.util.Collections.<String>emptySet() : ids));
    }

    /** 这个会话是不是被用户明确关掉了。 */
    public static boolean sessionDenied(String conversation, String name) {
        java.util.Set<String> deny = fatFishSessionDeny();
        if (deny.isEmpty()) {
            return false;
        }
        if (conversation != null && deny.contains(conversation)) {
            return true;
        }
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() && conversation != null) {
            clean = sessionNameLoose(conversation);
        }
        if (clean.isEmpty()) {
            return false;
        }
        if (deny.contains("name:" + clean)) {
            return true;
        }
        String bare = bareName(clean);
        if (bare.length() > 0 && deny.contains("name:" + bare)) {
            return true;
        }
        // 和 allow 一样，把 id 形态的条目按名字反查一遍。
        // 抖音同一个群有两套 id（纯数字 / 0:1:uid:uid），只比字符串永远对不上，
        // 结果就是「用户已经明确关掉，它还在这个群回话」。
        if (bare.isEmpty()) {
            return false;
        }
        for (String key : deny) {
            if (key == null || key.isEmpty() || key.startsWith("name:")) {
                continue;
            }
            String stored = sessionNameLoose(key);
            if (stored == null || stored.isEmpty()) {
                continue;
            }
            if (bareName(stored).equals(bare)) {
                return true;
            }
        }
        return false;
    }

    /** 抹平群名的次要差异：「某某群 (183)」与「某某群」视为同一个。 */
    public static String bareName(String name) {
        if (name == null) {
            return "";
        }
        return name.replaceAll("\\s*[(（]\\d+[)）]\\s*$", "").trim();
    }

    /**
     * 「用户明确要清空白名单」的放行开关。
     *
     * <p>只有面板上的「全部关掉」会把它置 true。其余任何整份覆盖写，
     * 想把一个非空名单写成空，一律拒绝 —— 这就是「我开了几个群，过一会儿
     * 它们自己全关了 / 一条都不回」的根源：别的界面拿的是打开那一刻的快照，
     * 整份写回时把新加的群抹掉了。
     */
    public static volatile boolean allowClearSessions = false;

    public static void setFatFishSessionAllow(java.util.Collection<String> ids) {
        java.util.Set<String> fresh = new java.util.LinkedHashSet<>(ids == null
                ? java.util.Collections.<String>emptySet() : ids);
        if (fresh.isEmpty() && !allowClearSessions) {
            java.util.Set<String> now = readSessionsRaw();
            if (!now.isEmpty()) {
                com.doudi.module.util.Logs.add("大肥鱼按群：拦下一次「把非空白名单写成空」"
                        + "（当前 " + now.size() + " 条保留）");
                return;
            }
        }
        writeSessionsRaw(fresh);
        // 以前这里会把总开关跟着名单一起改：名单一空就把「群聊自动回复」关掉。
        // 后果是用户刚在群里打开，别处一次「整份覆盖写」把名单写空，开关就被
        // 系统自己关掉了 —— 用户看到的是「它自己关了两次」。
        // 名单空 = 不回（回复链路里本来就有这条判断），不需要偷偷改用户设置。
    }

    /**
     * 只加一条白名单，不整份覆盖。
     *
     * <p>为什么不能用「读出来 → 改 → 整份写回」：面板里的名单是打开那一刻的快照，
     * 两个进程（模块 App / 抖音）又各有一份，整份写回会把别人刚加的群抹掉。
     * 抹空之后旧逻辑还会顺手关总开关 —— 这就是「开了又被关」的根源。
     */
    // 白名单里存的是「群名」，不是会话 id —— 群名人对得上，id 每次进群都可能变，
    // 存 id 反而会让开关在重启后失效。所以这里的 key 一律按 name:xxx 传。
    public static synchronized void addFatFishSession(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        java.util.Set<String> fresh = readSessionsRaw();
        boolean added = fresh.add(key);
        if (added) {
            writeSessionsRaw(fresh);
        }
        // 加了一个群就说明用户是要回的：总开关跟着开，省得再拨一次。
        if (!fatFishReplyAll() && !bool(KEY_FATFISH_GROUP_REPLY, false)) {
            putBooleanFor(KEY_FATFISH_GROUP_REPLY, true);
            com.doudi.module.util.Logs.add("大肥鱼按群：新增群 → 总开关自动打开");
        }
    }

    /** 只删一条白名单；**不动总开关**，名单空了就是不回。 */
    public static synchronized void removeFatFishSession(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        java.util.Set<String> fresh = readSessionsRaw();
        if (fresh.remove(key)) {
            writeSessionsRaw(fresh);
        }
    }

    /**
     * 白名单里到底开着几个**群**（不是几条记录）。
     *
     * <p>同一个群可能同时有 {@code name:群名} 和会话 id 两条记录，
     * 直接 {@code size()} 会把一个群数成两个 —— 面板上就会出现
     * 「我明明只开了一个群，标题写着 2 个」。
     */
    public static int countActiveGroups(java.util.Collection<String> allow) {
        if (allow == null || allow.isEmpty()) {
            return 0;
        }
        java.util.Set<String> groups = new java.util.HashSet<>();
        for (String key : allow) {
            if (key == null || key.isEmpty()) {
                continue;
            }
            if (key.startsWith("name:")) {
                groups.add("n:" + bareName(key.substring(5)));
                continue;
            }
            String name = sessionNameOf(key);
            if (name != null && !name.trim().isEmpty()) {
                groups.add("n:" + bareName(name));
            } else {
                groups.add("i:" + key);
            }
        }
        return groups.size();
    }

    /**
     * 打开一个群：allow 里把 id 和 name:群名 都写全，**并把 deny 里同群的所有形态清掉**。
     *
     * <p>这是「开了却不回」最常见的一种：上次关这个群时 deny 里留了一条
     * {@code name:某某群}，这次面板拿到的 key 是会话 id，只往 allow 里加 id
     * 是清不掉那条 name 的 —— {@link #sessionDenied} 按名字反查，照样判「已关」，
     * 于是用户看着开关是开的，AI 一句都不回。
     */
    public static synchronized void enableFatFishSession(String id, String name) {
        allowFatFishSession(id, name);
        com.doudi.module.util.Logs.add("大肥鱼按群：打开「" + (bareName(name).isEmpty() ? id : bareName(name))
                + "」 allow=" + readSessionsRaw().size() + " deny=" + readDenyRaw().size());
    }

    /**
     * 面板回读开关状态：判定规则和回复链路完全一致。
     *
     * <p>以前面板只看 {@code allow.contains(key)}，而 allow 里存的可能是
     * {@code name:群名}、也可能是会话 id，两边一错位就显示成「关」，
     * 用户再点一下反而把开关拨到关 —— 这就是「我明明开了两个群」却一个都没生效。
     */
    public static boolean fatFishSessionOn(String id, String name) {
        if (GROUP_REPLY_FIXING) {
            return false;   // 维护期间：任何群都不接话
        }
        if (sessionDenied(id, name)) {
            return false;
        }
        if (fatFishReplyAll()) {
            return true;
        }
        java.util.Set<String> allow = fatFishSessionAllow();
        if (id != null && !id.isEmpty() && allow.contains(id)) {
            return true;
        }
        String bare = bareName(name);
        if (bare.isEmpty()) {
            return false;
        }
        if (allow.contains("name:" + bare)) {
            return true;
        }
        // 名单里存的是 id，面板这边只有名字：按名字反查一次。
        for (String key : allow) {
            if (key == null || key.isEmpty() || key.startsWith("name:")) {
                continue;
            }
            String stored = sessionNameLoose(key);
            if (stored != null && !stored.isEmpty()
                    && sameGroupName(bareName(stored), bare)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 彻底关掉一个群：写进 deny，并把它从 allow 里所有形态删干净。
     *
     * <p>为什么必须两边都动：
     * <ul>
     *   <li>只删 allow，在「全部群都接」打开时等于没关 —— 它照样回；</li>
     *   <li>同一个群在名单里可能有三种写法（真实 id、0:1:uid:uid、name:群名），
     *       漏掉任何一种都会让它继续匹配上，用户看到的就是「关了还有残留」。</li>
     * </ul>
     * deny 的优先级最高（{@code sessionDenied}），所以写进去就是真的关。
     */
    public static synchronized void forgetFatFishSession(String id, String name) {
        String bare = bareName(name);
        java.util.Set<String> deny = readDenyRaw();
        boolean denyChanged = false;
        if (id != null && !id.isEmpty()) {
            denyChanged |= deny.add(id);
        }
        if (!bare.isEmpty()) {
            denyChanged |= deny.add("name:" + bare);
        }
        if (denyChanged) {
            setFatFishSessionDeny(deny);
        }

        java.util.Set<String> allow = readSessionsRaw();
        boolean changed = false;
        if (id != null && !id.isEmpty()) {
            changed |= allow.remove(id);
        }
        for (String key : new java.util.ArrayList<>(allow)) {
            if (key == null || key.isEmpty()) {
                continue;
            }
            if (key.startsWith("name:")) {
                // 只删**这个群**的名字条目。
                // 以前这里无条件 allow.remove(key)，等于关一个群把所有 name: 全清了 ——
                // 表现就是「我只关了一个群，其他开着的群也一条不回了」。
                if (!bare.isEmpty() && sameGroupName(bareName(key.substring(5)), bare)) {
                    changed |= allow.remove(key);
                }
            } else if (!bare.isEmpty()) {
                String stored = sessionNameLoose(key);
                if (stored != null && sameGroupName(bareName(stored), bare)) {
                    changed |= allow.remove(key);
                }
            }
        }
        if (changed) {
            writeSessionsRaw(allow);
        }
    }

    /**
     * 明确打开一个群：从 deny 里摘掉，同时保证 allow 里只有一条干净记录。
     *
     * <p>先摘 deny 再写 allow，顺序不能反：deny 优先级更高，先加 allow 也没用。
     */
    public static synchronized void allowFatFishSession(String id, String name) {
        String bare = bareName(name);
        java.util.Set<String> deny = readDenyRaw();
        boolean changed = false;
        if (id != null && !id.isEmpty()) {
            changed |= deny.remove(id);
        }
        if (!bare.isEmpty()) {
            changed |= deny.remove("name:" + bare);
            for (String key : new java.util.ArrayList<>(deny)) {
                if (key == null || key.isEmpty() || key.startsWith("name:")) {
                    continue;
                }
                String stored = sessionNameLoose(key);
                if (stored != null && sameGroupName(bareName(stored), bare)) {
                    changed |= deny.remove(key);      // 另一种 id 形态也一并解封
                }
            }
        }
        if (changed) {
            setFatFishSessionDeny(deny);
        }

        java.util.Set<String> allow = readSessionsRaw();
        boolean allowChanged = false;
        if (id != null && !id.isEmpty()) {
            allowChanged |= allow.add(id);
        }
        if (!bare.isEmpty()) {
            allowChanged |= allow.add("name:" + bare);
        }
        if (allowChanged) {
            writeSessionsRaw(allow);
        }
        if (!fatFishReplyAll() && !bool(KEY_FATFISH_GROUP_REPLY, false)) {
            putBooleanFor(KEY_FATFISH_GROUP_REPLY, true);
            com.doudi.module.util.Logs.add("大肥鱼按群：新增群 → 总开关自动打开");
        }
    }

    /* ================= 会话名单的落盘：独立 JSON 文件 =================
     *
     * 为什么不放 SharedPreferences：
     * 这份名单是「用户在面板里拨了开关」的结果，必须落得住。实测过两次
     * 「点了开、日志也写了 → 回到文件里却没有」：抖音自己的 prefs 在多个进程里
     * 各有一份内存副本，谁后 apply 谁把整份文件覆盖回去，我们刚写的那条就没了。
     * 名单一空，回复链路就判定「这个群没开」，表现就是「开了两个群，一句不回」。
     *
     * 所以名单单独存一个 JSON 文件（与日志同目录，先写 .tmp 再 rename 原子替换），
     * 读写都直接走磁盘，只有一个写者，不会再被别人的旧副本盖掉。
     * prefs 里那份只当旧版本的一次性迁移源。
     */

    private static volatile java.io.File sessDocFile;

    private static java.io.File sessDoc() {
        java.io.File cached = sessDocFile;
        if (cached != null) {
            return cached;
        }
        try {
            android.content.Context app = context();
            if (app == null) {
                return null;
            }
            java.io.File[] dirs = app.getExternalMediaDirs();
            if (dirs == null || dirs.length == 0 || dirs[0] == null) {
                return null;
            }
            java.io.File dir = dirs[0];
            if (!dir.exists()) {
                dir.mkdirs();
            }
            java.io.File file = new java.io.File(dir, "doudi_sessions.json");
            sessDocFile = file;
            return file;
        } catch (Throwable t) {
            return null;
        }
    }

    private static synchronized org.json.JSONObject readSessDoc() {
        java.io.File file = sessDoc();
        if (file != null && file.exists()) {
            String raw = readAll(file);
            if (raw != null && !raw.trim().isEmpty()) {
                try {
                    return new org.json.JSONObject(raw);
                } catch (Throwable ignored) {
                }
            }
        }
        // 文件还没有（或坏了）：把 prefs 里的旧名单迁一次，之后就以文件为准。
        org.json.JSONObject doc = new org.json.JSONObject();
        try {
            doc.put("allow", new org.json.JSONArray(text(KEY_FATFISH_SESSIONS, "[]")));
        } catch (Throwable ignored) {
        }
        try {
            doc.put("deny", new org.json.JSONArray(text(KEY_FATFISH_DENY, "[]")));
        } catch (Throwable ignored) {
        }
        writeSessDoc(doc);
        return doc;
    }

    private static synchronized void writeSessDoc(org.json.JSONObject doc) {
        java.io.File file = sessDoc();
        if (file == null) {
            return;
        }
        byte[] data;
        try {
            data = doc.toString().getBytes("UTF-8");
        } catch (Throwable t) {
            return;
        }
        java.io.File tmp = new java.io.File(file.getPath() + ".tmp");
        java.io.FileOutputStream out = null;
        try {
            out = new java.io.FileOutputStream(tmp, false);
            out.write(data);
            out.flush();
            try {
                out.getFD().sync();
            } catch (Throwable ignored) {
            }
            out.close();
            out = null;
            if (!tmp.renameTo(file)) {
                // 有些机型 rename 到已存在的文件会失败，退化成直接覆盖。
                java.io.FileOutputStream direct = new java.io.FileOutputStream(file, false);
                direct.write(data);
                direct.close();
                tmp.delete();
            }
        } catch (Throwable ignored) {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored2) {
            }
        }
    }

    private static String readAll(java.io.File file) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static org.json.JSONArray toArray(java.util.Collection<String> ids) {
        org.json.JSONArray array = new org.json.JSONArray();
        if (ids != null) {
            for (String id : ids) {
                if (id != null && !id.isEmpty()) {
                    array.put(id);
                }
            }
        }
        return array;
    }

    private static java.util.Set<String> toSet(org.json.JSONArray array) {
        java.util.Set<String> set = new java.util.LinkedHashSet<>();
        if (array == null) {
            return set;
        }
        for (int i = 0; i < array.length(); i++) {
            String id = array.optString(i, "");
            if (!id.isEmpty()) {
                set.add(id);
            }
        }
        return set;
    }

    /** 写之前直读 deny，缓存里的可能是 1.5 秒前的旧快照。 */
    private static java.util.Set<String> readDenyRaw() {
        return toSet(readSessDoc().optJSONArray("deny"));
    }

    private static void writeDenyRaw(java.util.Set<String> set) {
        synchronized (Config.class) {
            org.json.JSONObject doc = readSessDoc();
            try {
                doc.put("deny", toArray(set));
            } catch (Throwable ignored) {
            }
            writeSessDoc(doc);
        }
        denyCache = null;
        denyCacheAt = 0L;
    }

    /** 两个群名是不是同一个（OCR 误差、改名、带不带后缀都算）。 */
    private static boolean sameGroupName(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String x = a.trim();
        String y = b.trim();
        if (x.isEmpty() || y.isEmpty()) {
            return false;
        }
        return x.equals(y) || x.contains(y) || y.contains(x);
    }

    /**
     * 把「name:群名」这种临时条目换成真实群号，其余条目一条不动。
     *
     * <p>这是「抓取群号」的落地动作：只要用户进过一次这个群，名字条目就升级成
     * 数字群号，之后消息里的 id 能直接对上，不再靠名字反查。
     */
    public static synchronized void rebindFatFishSession(String oldKey, String newKey) {
        if (newKey == null || newKey.isEmpty()) {
            return;
        }
        java.util.Set<String> fresh = readSessionsRaw();
        boolean changed = false;
        if (oldKey != null && !oldKey.isEmpty() && fresh.remove(oldKey)) {
            changed = true;
        }
        changed |= fresh.add(newKey);
        if (changed) {
            writeSessionsRaw(fresh);
        }
    }

    /** 绕过缓存直读名单文件：写之前必须拿最新的，缓存里的可能是 1.5 秒前的旧快照。 */
    private static java.util.Set<String> readSessionsRaw() {
        return toSet(readSessDoc().optJSONArray("allow"));
    }

    private static void writeSessionsRaw(java.util.Set<String> set) {
        synchronized (Config.class) {
            org.json.JSONObject doc = readSessDoc();
            try {
                doc.put("allow", toArray(set));
            } catch (Throwable ignored) {
            }
            writeSessDoc(doc);
        }
        allowCache = null;
        allowCacheAt = 0L;
    }

    /**
     * 见过的会话。
     *
     * <p>名字有两个来源，可信度差很多，必须分开记：
     * <ul>
     *   <li><b>聊天页标题</b>（{@link #fromTitle}）—— 打开群的那一刻读顶部标题，
     *       那就是群名，最准；</li>
     *   <li><b>消息对象</b> —— {@code getConversationName/getName}，实测多数时候给的是
     *       「发言人昵称」甚至「最后一条消息」，一个群能有好几个名字。
     *       以前就是这个来源把缓存写满的（「大梦想家」占了 6 条）。</li>
     * </ul>
     * 所以现在：只有标题来源才允许写名字，消息来源只更新时间。
     *
     * <p>{@code time} 是「这个群最后来消息的时间」。抖音的消息页就是按它倒序排的，
     * 所以按它排 = 和消息页顺序一致 —— 这比去读界面可靠得多（消息页是自绘列表，
     * 进程里读不到文字）。
     */
    private static final class Seen {
        String name = "";
        long time;
        boolean fromTitle;
    }

    private static final java.util.LinkedHashMap<String, Seen> SEEN_CACHE =
            new java.util.LinkedHashMap<>();
    private static volatile boolean seenLoaded;
    /** touchSession 的调用计数，用来攒批做清理 */
    private static int touchTicks;
    private static volatile long lastSeenPersist;

    /** 白名单缓存：避免每条消息都去解析一次 JSON。 */
    private static volatile java.util.Set<String> allowCache;
    private static volatile long allowCacheAt;

    /** 见过的会话：id -> 名称（名称可能为空字符串）。 */
    public static synchronized java.util.Map<String, String> fatFishSeenSessions() {
        loadSeenIfNeeded();
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, Seen> entry : SEEN_CACHE.entrySet()) {
            if (usableSessionName(entry.getValue().name)) {
                out.put(entry.getKey(), entry.getValue().name);
            }
        }
        return out;
    }

    /**
     * 这个会话 id 已经学到的名字（只认聊天页标题来源），没有就返回空串。
     *
     * <p>存在的意义：{@code Message#getConversationName} 实测一直是空，
     * 于是「按群名打开」的白名单（{@code name:群名}）在消息进来时永远匹配不上 ——
     * 表现就是「群里明明开了，它一句都不回」。有了这个反查，
     * 只要这个群被打开过一次、标题被记下来，开关就能生效。
     */
    /**
     * 会话名（不要求「一定是标题学来的」）。
     *
     * <p>后台消息的会话名多数是消息里带的昵称/摘要，不是标题，所以
     * {@link #sessionNameOf} 会返回空。但白名单里存的常常是「name:群名」，
     * 拿不到名字就永远比不中 —— 表现就是「群里开了、也在名单里，就是不回」。
     * 这里放宽到「只要记下过名字就给」，专门用来和 name: 形式的开关比对。
     */
    public static synchronized String sessionNameLoose(String id) {
        if (id == null || id.isEmpty()) {
            return "";
        }
        loadSeenIfNeeded();
        Seen seen = SEEN_CACHE.get(id);
        if (seen == null) {
            return "";
        }
        return usableSessionName(seen.name) ? seen.name : "";
    }

    public static synchronized String sessionNameOf(String id) {
        if (id == null || id.isEmpty()) {
            return "";
        }
        loadSeenIfNeeded();
        Seen seen = SEEN_CACHE.get(id);
        if (seen == null || !seen.fromTitle) {
            return "";
        }
        return usableSessionName(seen.name) ? seen.name : "";
    }

    /**
     * 见过的会话，按「最后来消息的时间」倒序 —— 就是消息页从上到下的顺序。
     *
     * <p>同名的只留最新的那条：抖音的会话 id 会变（同一个群换了个 id 就成新会话），
     * 历史上攒下的重复项会在列表里显示成一模一样的好几行。
     */
    public static synchronized java.util.List<java.util.Map.Entry<String, String>> orderedSeenSessions() {
        loadSeenIfNeeded();
        java.util.List<java.util.Map.Entry<String, Seen>> sorted =
                new java.util.ArrayList<>(SEEN_CACHE.entrySet());
        java.util.Collections.sort(sorted, (a, b) -> {
            long x = a.getValue().time;
            long y = b.getValue().time;
            return x < y ? 1 : (x == y ? 0 : -1);      // 新的在前
        });
        java.util.List<java.util.Map.Entry<String, String>> out = new java.util.ArrayList<>();
        java.util.HashSet<String> shown = new java.util.HashSet<>();
        for (java.util.Map.Entry<String, Seen> entry : sorted) {
            String name = entry.getValue().name;
            if (!usableSessionName(name) || !shown.add(name)) {
                continue;
            }
            out.add(new java.util.AbstractMap.SimpleEntry<>(entry.getKey(), name));
        }
        return out;
    }

    /**
     * 这段字像不像真的会话名。
     *
     * <p>挡三类：
     * <ul>
     *   <li>占位符：「会话 755941」「25」「(236)」；</li>
     *   <li>消息摘要：以「@」开头、带「某某: 说了什么」的冒号、纯口语句子；</li>
     *   <li>状态词：「23名群友在线」「群公告」。</li>
     * </ul>
     * 被挡掉只是不显示，id 还留着 —— 进这个群一次就会用标题把名字补正。
     */
    public static boolean usableSessionName(String name) {
        if (name == null) {
            return false;
        }
        String text = name.trim();
        if (text.length() < 2 || text.length() > 40) {
            return false;
        }
        if (text.matches("[0-9]+") || text.matches("[(（][0-9]+[)）]")) {
            return false;      // 纯数字，或者只是「(236)」这种人数片段
        }
        // 「会话 114341」「会话482105」是早期把 id 尾巴当名字存下来的脏数据。
        // 这种名字显示在面板上毫无意义，还会盖掉真正的群名，直接判为不可用。
        if (text.matches("^会话[\\s]*[0-9]{4,}$")) {
            return false;
        }
        if (text.contains("在线") || text.contains("群友") || text.contains("公告")
                || text.contains("简介") || text.contains("高收益")) {
            return false;
        }
        // 「这个会话」「这个群」是弹窗读不到标题时的占位文案。
        // 一旦被当成群名存进 seen，按群列表里就会出现一条叫「这个会话」的假条目。
        if (text.equals("这个会话") || text.equals("这个群") || text.equals("该会话")) {
            return false;
        }
        // 消息摘要：谁邀请了谁、谁赞了你、谁发来多少条 —— 这些都不是群名。
        if (text.contains("邀请了") || text.contains("加入了群聊") || text.contains("赞了你的")
                || text.contains("发来") || text.contains("拍了拍")) {
            return false;
        }
        // 「@俗 悯 回」「@情 打他」—— 群里喊人的口令，不是群名
        if (text.startsWith("@")) {
            return false;
        }
        // 「阿狗: [表情]」「邹么么：转发…」—— 消息摘要的固定格式
        int colon = -1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ':' || c == '：') {
                colon = i;
                break;
            }
        }
        if (colon > 0 && colon < text.length() - 1) {
            return false;
        }
        // 长句子：真群名很少带逗号句号，带的多半是把群公告/聊天内容抓上来了
        if (text.length() > 14 && (text.contains("，") || text.contains(",") || text.contains("。"))) {
            return false;
        }
        return true;
    }

    private static void loadSeenIfNeeded() {
        if (seenLoaded) {
            return;
        }
        seenLoaded = true;
        try {
            org.json.JSONArray array = new org.json.JSONArray(text(KEY_FATFISH_SEEN, "[]"));
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String id = item.optString("id", "");
                if (id.isEmpty()) {
                    continue;
                }
                Seen seen = new Seen();
                seen.name = item.optString("name", "");
                seen.time = item.optLong("t", 0L);
                seen.fromTitle = item.optInt("s", 0) == 1;
                SEEN_CACHE.put(id, seen);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 这个群刚来了一条消息：只更新时间，不动名字。
     *
     * <p>时间就是消息页的排序依据，所以哪怕名字还没学到，条目也要建起来，
     * 这样面板里至少能看到「有个群在活跃」，进一次就能认出名字。
     *
     * <p>每条消息都会调，所以只改内存，30 秒最多落盘一次。
     */
    public static synchronized void touchSession(String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        loadSeenIfNeeded();
        Seen seen = SEEN_CACHE.get(id);
        if (seen == null) {
            seen = new Seen();
            SEEN_CACHE.put(id, seen);
        }
        seen.time = System.currentTimeMillis();
        // 一条消息一个时间戳，不必每次都整理；攒够 20 次再收一次，
        // 主线程开销接近于零（IM 线程每卡一下，用户看到的就是「消息列表不刷新」）。
        if (++touchTicks % 20 == 0) {
            trimSeen();
        }
        persistSeenThrottled();
    }

    /**
     * 记一个见过的会话（名字来源：聊天页标题）。
     *
     * <p>同名不同 id 的老条目会被清掉：抖音会重建会话 id，同一个群在缓存里
     * 攒成好几条一模一样的行，用户看着就是「怎么列了三遍」。
     */
    public static synchronized void rememberSession(String id, String name) {
        rememberSession(id, name, true);
    }

    public static synchronized void rememberSession(String id, String name, boolean trusted) {
        if (id == null || id.isEmpty()) {
            return;
        }
        loadSeenIfNeeded();
        String value = name == null ? "" : name.trim();
        if (!usableSessionName(value)) {
            return;
        }
        Seen seen = SEEN_CACHE.get(id);
        if (seen == null) {
            seen = new Seen();
            SEEN_CACHE.put(id, seen);
        }
        // 已经学到过标题名的，不要再被消息里的昵称盖掉
        if (seen.fromTitle && !trusted) {
            return;
        }
        if (seen.name.equals(value) && (seen.fromTitle || !trusted)) {
            return;
        }
        seen.name = value;
        if (trusted) {
            seen.fromTitle = true;
        }
        if (seen.time <= 0L) {
            seen.time = System.currentTimeMillis();
        }
        // 同名不同 id：只留刚学到的这个，其余的删掉
        java.util.Iterator<java.util.Map.Entry<String, Seen>> it = SEEN_CACHE.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, Seen> e = it.next();
            if (!e.getKey().equals(id) && value.equals(e.getValue().name)) {
                it.remove();
            }
        }
        trimSeen();
        persistSeenThrottled();
    }

    /** 超过上限就丢最久没动静的那个。 */
    private static void trimSeen() {
        while (SEEN_CACHE.size() > 60) {
            String oldestKey = null;
            long oldest = Long.MAX_VALUE;
            for (java.util.Map.Entry<String, Seen> e : SEEN_CACHE.entrySet()) {
                if (e.getValue().time < oldest) {
                    oldest = e.getValue().time;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey == null) {
                break;
            }
            SEEN_CACHE.remove(oldestKey);
        }
    }

    /** 最多 30 秒写一次盘，且放到后台线程。 */
    private static void persistSeenThrottled() {
        long now = System.currentTimeMillis();
        if (now - lastSeenPersist < 30000L) {
            return;
        }
        lastSeenPersist = now;
        final String json;
        synchronized (Config.class) {
            org.json.JSONArray array = new org.json.JSONArray();
            for (java.util.Map.Entry<String, Seen> e : SEEN_CACHE.entrySet()) {
                try {
                    org.json.JSONObject item = new org.json.JSONObject();
                    item.put("id", e.getKey());
                    item.put("name", e.getValue().name);
                    item.put("t", e.getValue().time);
                    item.put("s", e.getValue().fromTitle ? 1 : 0);
                    array.put(item);
                } catch (Throwable ignored) {
                }
            }
            json = array.toString();
        }
        new Thread(() -> {
            try {
                putStringFor(KEY_FATFISH_SEEN, json);
            } catch (Throwable ignored) {
            }
        }, "doudi-seen").start();
    }

    /** 是否回所有群（不看白名单）。 */
    /**
     * 是否允许主动接话（不叫它也插一句）。
     *
     * <p>默认开：用户既然把这个群的开关拨开了，就是希望它在群里说话。
     * 之前默认关，结果「开了却不回」——只有消息里出现「大肥鱼」三个字才理人，
     * 使用者自然以为坏了。
     */
    public static boolean fatFishActiveChat() {
        return bool(KEY_FATFISH_ACTIVE, true);
    }

    /** 触发词，默认「大肥鱼」。 */
    public static String fatFishTrigger() {
        String value = text(KEY_FATFISH_TRIGGER, "大肥鱼");
        return value == null ? "" : value.trim();
    }

    public static boolean fatFishReplyAll() {
        return !GROUP_REPLY_FIXING && bool(KEY_FATFISH_ALL, false);
    }

    /** 频率的中文说明，面板摘要用。 */    /** 频率的中文说明，面板摘要用。 */
    public static String fatFishGroupRateName() {
        switch (fatFishGroupRate()) {
            case 0:
                return "每条都回";
            case 2:
                return "十几条回一次";
            default:
                return "三到五条回一次";
        }
    }

    /** 大肥鱼是否自动评论。 */
    public static boolean fatFishComment() {
        return bool(KEY_FATFISH_COMMENT, true);
    }

    /**
     * 本次自动刷期间最多评论几条（不是每天上限）。
     *
     * <p>怎么分布由刷多久决定：剩余条数按总时长切成几段，每段里随机取一个时间点。
     */
    public static int fatFishCommentMax() {
        int value = integer(KEY_FATFISH_COMMENT_MAX, 3);
        return Math.max(1, Math.min(30, value));
    }

    /** 接口地址（只读 store，空就是空；临时预设见 DEFAULT_AI_BASE）。 */
    public static String aiBase() {
        return text(KEY_AI_BASE, "");
    }

    /** API Key。 */
    public static String aiKey() {
        return text(KEY_AI_KEY, "");
    }

    /** 模型名。 */
    public static String aiModel() {
        return text(KEY_AI_MODEL, "");
    }

    /**
     * 接口是否可用。
     *
     * <p>临时接口只是「预设」，不自动生效 —— 必须用户在面板里点一下填入并保存，
     * 才会写进配置。这样换设备、换账号时不会莫名其妙用着别人的额度。
     */
    public static boolean aiReady() {
        // 地址和 Key 都填了就是想用，不再额外要求 KEY_AI_ENABLED：
        // 多一道开关只会让人觉得「明明填了却不生效」。
        return !aiBase().isEmpty() && !aiKey().isEmpty();
    }

    /** 自动领金币任务，默认关。 */
    public static boolean coinTask() {
        return bool(KEY_COIN_TASK, false);
    }

    /** 广告模式，默认关（开着会一直替你划屏幕）。 */
    public static boolean adMode() {
        return bool(KEY_AD_MODE, false);
    }

    /** 命中目标广告后停留几秒，夹在 3~60。 */
    public static int adHoldSeconds() {
        return Math.max(3, Math.min(60, integer(KEY_AD_HOLD, 10)));
    }

    /** 只把 0.01 这类超低价广告当目标，默认开。 */
    public static boolean adOnlyCheap() {
        return bool(KEY_AD_ONLY_CHEAP, true);
    }

    public static boolean antiRecall() {
        return bool(KEY_ANTI_RECALL, false);
    }

    /** 会话语音保存：关掉时长按语音菜单里不出现「保存」。 */
    public static boolean voiceSave() {
        return bool(KEY_VOICE_SAVE, false);
    }

    /** 会话表情包保存：关掉时表情的长按菜单保持原样，不插任何项。 */
    public static boolean stickerSave() {
        return bool(KEY_STICKER_SAVE, false);
    }

    /** 评论语音保存：关掉时评论长按面板里不出现「保存语音」。 */
    public static boolean commentVoiceSave() {
        return bool(KEY_COMMENT_VOICE_SAVE, false);
    }

    /**
     * 评论区图片保存（无水印）。
     *
     * <p>开着的时候，抖音在评论区「保存图片」读到的下载地址会被换成
     * {@code CommentImageStruct.origin_url}（原图，不带水印），
     * 下载、权限、相册写入仍然全部走抖音自己的流程 —— 我们只换地址，
     * 不接管保存，所以不会出现「权限弹了两次」「相册里多一份」这类问题。
     */
    public static boolean commentImageSave() {
        return bool(KEY_COMMENT_IMAGE_SAVE, false);
    }

    /**
     * 无水印保存视频（分享面板里那个「保存本地」）。
     *
     * <p>开着的时候做两件事：
     * <ol>
     *   <li>作者关掉了下载（按钮灰）的作品，也让它能点 —— 抖音读
     *       {@code isAllowDownload} 的那几个 getter 一律返回 true；</li>
     *   <li>真正下的时候把地址里的 {@code /playwm/} 换成 {@code /play/}，
     *       存下来的就是无水印版。</li>
     * </ol>
     * 下载、进度、相册写入仍然全部走抖音自己的流程 —— 只换「地址」和「权限判断」，
     * 不接管保存，避免相册多一份、权限弹两次。
     */
    public static boolean saveNoWatermark() {
        return bool(KEY_SAVE_NO_WATERMARK, false);
    }

    /** 0 表示不干预，1-6 表示指定点数。 */
    public static int diceValue() {
        int dice = integer(KEY_DICE, 0);
        return dice < 0 || dice > 6 ? 0 : dice;
    }

    /** 自动续火花开关。 */
    public static boolean sparkEnabled() {
        return bool(KEY_SPARK_ENABLED, false);
    }

    /** 续火花文案；留空时使用默认的一句。 */
    public static String sparkText() {
        String value = text(KEY_SPARK_TEXT, "");
        value = value == null ? "" : value.trim();
        return value.isEmpty() ? "续火花" : value;
    }

    /** 群聊里的群火花是否也自动续（默认开：不少账号的火花本来就在群聊里）。 */
    public static boolean sparkIncludeGroups() {
        return bool(KEY_SPARK_GROUP, true);
    }

    /** 续火花今日已发送记录（原始字符串，调用方按日期解析）。 */
    public static String sparkSent() {
        return text(KEY_SPARK_SENT, "");
    }

    public static void putSparkSent(String value) {
        putStringFor(KEY_SPARK_SENT, value == null ? "" : value);
    }

    // ---------------- 内容过滤统计 ----------------

    /**
     * 跳过计数按类型分开存。
     *
     * 键名用英文：SharedPreferences 的键会写进 XML 文件名和属性值，
     * 中文键在某些机型的 XML 转义上出过问题，这里不冒这个险。
     */
    private static String skipCountKey(String kind) {
        if ("广告".equals(kind)) {
            return "skip_count_ad";
        }
        if ("直播".equals(kind)) {
            return "skip_count_live";
        }
        if ("图文".equals(kind)) {
            return "skip_count_image";
        }
        if ("关键词".equals(kind)) {
            return "skip_count_word";
        }
        if ("作者".equals(kind)) {
            return "skip_count_author";
        }
        if ("低赞".equals(kind)) {
            return "skip_count_lowlike";
        }
        if ("短剧广告".equals(kind)) {
            return "skip_count_drama";
        }
        return "skip_count_other";
    }

    /** 跳过一条就加一，面板上能看到累计效果。 */
    public static void bumpSkip(String kind) {
        if (kind == null) {
            return;
        }
        SharedPreferences p = prefs();
        if (p == null) {
            return;
        }
        try {
            String key = skipCountKey(kind);
            p.edit().putInt(key, p.getInt(key, 0) + 1).apply();
        } catch (Throwable ignored) {
            // 统计失败不影响过滤本身。
        }
    }

    public static int skipCount(String kind) {
        return integer(skipCountKey(kind), 0);
    }

    /** 所有分类合计，用于面板摘要。 */
    public static int skipTotal() {
        return skipCount("广告") + skipCount("直播") + skipCount("图文")
                + skipCount("关键词") + skipCount("作者") + skipCount("低赞")
                + skipCount("短剧广告");
    }

    /** 清空统计。 */
    public static void resetSkipCount() {
        SharedPreferences p = prefs();
        if (p == null) {
            return;
        }
        try {
            p.edit()
                    .remove(skipCountKey("广告"))
                    .remove(skipCountKey("直播"))
                    .remove(skipCountKey("图文"))
                    .remove(skipCountKey("关键词"))
                    .remove(skipCountKey("作者"))
                    .remove(skipCountKey("低赞"))
                    .remove(skipCountKey("短剧广告"))
                    .remove(skipCountKey("非视频"))
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private static long lng(String key, long def) {
        SharedPreferences p = prefs();
        if (p == null) {
            return def;
        }
        try {
            return p.getLong(key, def);
        } catch (Throwable t) {
            // 之前可能存成 int，取一次做兼容。
            try {
                return p.getInt(key, (int) def);
            } catch (Throwable ignored) {
                return def;
            }
        }
    }

    /** 供面板 / VIP 这类需要读毫秒时间戳的调用方使用。 */
    public static long longValue(String key, long def) {
        return lng(key, def);
    }

    /** 固定余额（分），-1 表示不覆盖真实余额。 */
    public static long balanceFixed() {
        return assetLng(KEY_BALANCE_FIXED, -1L);
    }

    /** 在真实余额上加减的偏移（分）。 */
    public static long balanceOffset() {
        return assetLng(KEY_BALANCE_OFFSET, 0L);
    }

    /** 真实余额变化后，伪造值是否跟着同步变化。 */
    public static boolean balanceFollow() {
        return bool(KEY_BALANCE_FOLLOW, true);
    }

    /** 资产伪装是否生效（明细任一项、固定值、偏移，三者之一在用即可；静音时一律不生效）。 */
    public static boolean balanceMasked() {
        if (balanceMuted()) {
            return false;
        }
        return hasAssetItems() || balanceFixed() >= 0 || balanceOffset() != 0;
    }

    /** 把真实余额换算成要显示给用户的伪造余额（分）。 */
    public static long maskBalance(long real) {
        long fixed = balanceFixed();
        if (fixed >= 0) {
            return fixed;
        }
        long offset = balanceOffset();
        if (offset == 0) {
            return real;
        }
        if (balanceFollow()) {
            return Math.max(0, real + offset);
        }
        // 不跟随：以第一次看到的真实余额为基准，之后真实余额怎么变都不再影响显示值。
        return Math.max(0, baseReal() + offset);
    }

    /**
     * 要显示在「总资产」上的伪造金额文本（如 "888.00"）。
     *
     * 优先级：明细求和 > 固定值 > 偏移。
     * 明细求和放在最前面，是因为那是页面上唯一自洽的算法
     * （总资产 = 零钱 + 收入 + 红包）；用户一旦填了明细，就该以明细为准。
     */
    public static String balanceMaskedValue() {
        if (hasAssetItems()) {
            return formatFen(assetTotal());
        }
        long fixed = balanceFixed();
        if (fixed >= 0) {
            return formatFen(fixed);
        }
        long offset = balanceOffset();
        if (offset == 0) {
            return null;
        }
        long base = baseReal() >= 0 ? baseReal() : 0L;
        return formatFen(Math.max(0, base + offset));
    }

    /** 分 → "888.00"。 */
    private static String formatFen(long fen) {
        return java.math.BigDecimal.valueOf(fen)
                .movePointLeft(2)
                .setScale(2, java.math.RoundingMode.HALF_UP)
                .toPlainString();
    }

    // ------------------------------------------------ 资产配置：跨宿主桥

    /**
     * 资产配额的共享区前缀。
     *
     * <p>抖音和极速版是两套沙盒，{@link #prefs()} 各读各的，所以在正式版设好的金额
     * 极速版看不到 —— 这是设计使然，不是 bug。但用户会想「一键搬过去」，
     * 于是把每次保存的值再写一份到模块的 remote prefs（两个宿主都能读），
     * 需要时由面板里的「从正式版复制」取回来。
     *
     * <p>key 带宿主包名，避免两边互相覆盖：{@code asset_<pkg>_asset_change}。
     */
    private static final String SHARED_ASSET = "asset_";
    private static final String[] ASSET_KEYS = {
            KEY_ASSET_CHANGE, KEY_ASSET_INCOME, KEY_ASSET_REDPACKET,
            KEY_BALANCE_FIXED, KEY_BALANCE_OFFSET,
    };

    /** 把当前宿主的资产配置发布到共享区（保存资产伪装时调用）。 */
    public static void publishAssetShared() {
        SharedPreferences shared = legacyPrefs;
        if (shared == null) {
            return;
        }
        String pkg = DouDiModule.hostPackage();
        try {
            SharedPreferences.Editor editor = shared.edit();
            editor.putLong(SHARED_ASSET + pkg + "_" + KEY_ASSET_CHANGE, assetChange());
            editor.putLong(SHARED_ASSET + pkg + "_" + KEY_ASSET_INCOME, assetIncome());
            editor.putLong(SHARED_ASSET + pkg + "_" + KEY_ASSET_REDPACKET, assetRedPacket());
            editor.putLong(SHARED_ASSET + pkg + "_" + KEY_BALANCE_FIXED, balanceFixed());
            editor.putLong(SHARED_ASSET + pkg + "_" + KEY_BALANCE_OFFSET, balanceOffset());
            editor.apply();
        } catch (Throwable t) {
            Log.w(DouDiModule.TAG, "资产配置发布失败: " + t);
        }
    }

    /**
     * 资产类配置的读取：先看本宿主，没设过再看共享区里另一个宿主的。
     *
     * <p>这样「能通用的就通用」——正式版填了 5626.10，极速版第一次进钱包
     * 就能直接显示同一个数，不用再去面板里重填一遍。
     * 而一旦用户在某个宿主里主动改过（哪怕是关掉伪装，存成 -1），
     * 就以他自己那份为准，不会被子宿主的设置反向覆盖。
     */
    private static long assetLng(String key, long def) {
        SharedPreferences host = prefs();
        if (host != null) {
            try {
                if (host.contains(key)) {
                    return host.getLong(key, def);
                }
            } catch (Throwable ignored) {
            }
        }
        SharedPreferences shared = legacyPrefs;
        if (shared != null) {
            String other = DouDiModule.isLite()
                    ? DouDiModule.PKG_DOUYIN : DouDiModule.PKG_LITE;
            String sharedKey = SHARED_ASSET + other + "_" + key;
            try {
                if (shared.contains(sharedKey)) {
                    return shared.getLong(sharedKey, def);
                }
            } catch (Throwable ignored) {
            }
        }
        return def;
    }

    /** 共享区里有没有某个宿主的资产配置。 */
    public static boolean hasSharedAsset(String pkg) {
        SharedPreferences shared = legacyPrefs;
        return shared != null && shared.contains(SHARED_ASSET + pkg + "_" + KEY_ASSET_CHANGE);
    }

    /**
     * 把另一个宿主的资产配置复制到本宿主。
     *
     * @return true = 复制成功（调用方需要 resetBalanceBase + 刷新覆盖层）
     */
    public static boolean copyAssetFrom(String srcPkg) {
        SharedPreferences shared = legacyPrefs;
        SharedPreferences target = prefs();
        if (shared == null || target == null
                || !shared.contains(SHARED_ASSET + srcPkg + "_" + KEY_ASSET_CHANGE)) {
            return false;
        }
        try {
            SharedPreferences.Editor editor = target.edit();
            for (String key : ASSET_KEYS) {
                editor.putLong(key, shared.getLong(SHARED_ASSET + srcPkg + "_" + key, -1L));
            }
            editor.apply();
            resetBalanceBase();
            return true;
        } catch (Throwable t) {
            Log.w(DouDiModule.TAG, "资产配置复制失败: " + t);
            return false;
        }
    }

    /**
     * 「总资产」卡片的底色。
     *
     * 覆盖层要把原来的数字涂掉再重画，涂色必须和卡片背景一致，
     * 否则会留下一个明显的色块。
     * 实测（1080x2400）：数字所在高度 y≈400 处的底色是 RGB(68,120,253)。
     * 注意卡片是竖向渐变，越往下越深，这里取的是数字所在行的颜色。
     */
    public static int balanceCardColor() {
        return 0xFF4478FD;
    }

    private static volatile long baseReal = -1L;

    /** 记住首次看到的真实余额，作为「不跟随」模式的锚点。 */
    public static void rememberReal(long real) {
        if (baseReal < 0 && real >= 0) {
            baseReal = real;
        }
    }

    private static long baseReal() {
        return baseReal < 0 ? 0 : baseReal;
    }

    /** 余额伪装改动后清掉锚点，下次重新取值。 */
    public static void resetBalanceBase() {
        baseReal = -1L;
    }

    public static int delayMs() {
        return delayMs(false);
    }

    public static int delayMs(boolean group) {
        int min = integer(group ? KEY_DELAY_MIN_GROUP : KEY_DELAY_MIN_PRIVATE, group ? 300 : 200);
        int max = integer(group ? KEY_DELAY_MAX_GROUP : KEY_DELAY_MAX_PRIVATE, group ? 800 : 500);
        return randomBetween(min, max);
    }

    private static int randomBetween(int min, int max) {
        int low = Math.max(0, Math.min(min, max));
        int high = Math.max(low, Math.max(min, max));
        high = Math.min(high, 10000);
        if (high <= low) {
            return low;
        }
        return low + (int) (Math.random() * (high - low + 1));
    }

    public static List<String> skipWords() {
        return parseList(KEY_SKIP);
    }

    /**
     * 解析用户填的过滤列表。
     *
     * 中英文逗号、分号、换行都当分隔符 —— 手机输入法经常在中英文标点之间跳，
     * 只认一种会让用户觉得「填了没反应」。
     */
    private static List<String> parseList(String key) {
        SharedPreferences p = prefs();
        if (p == null) {
            return Collections.emptyList();
        }
        String raw;
        try {
            raw = p.getString(key, "");
        } catch (Throwable t) {
            return Collections.emptyList();
        }
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> items = new ArrayList<>();
        for (String part : raw.split("[,，;；\\n]")) {
            String item = part.trim();
            if (!item.isEmpty()) {
                items.add(item);
            }
        }
        return items;
    }

    /** 文案关键词：下拉说明里命中就跳过。 */
    public static List<String> filterWords() {
        return parseList(KEY_FILTER_WORDS);
    }

    /** 作者昵称或抖音号，命中就跳过。 */
    public static List<String> filterAuthors() {
        return parseList(KEY_FILTER_AUTHORS);
    }

    /** 最低点赞数，低于它的作品跳过；0 表示不按点赞过滤。 */
    public static int filterMinLike() {
        int value = integer(KEY_FILTER_MIN_LIKE, 0);
        return value < 0 ? 0 : value;
    }

    /** 原始文本，给设置页回填输入框用。 */
    public static String rawText(String key) {
        SharedPreferences p = prefs();
        if (p == null) {
            return "";
        }
        try {
            String value = p.getString(key, "");
            return value == null ? "" : value;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 已开启的功能数，用于主页统计。 */
    public static int enabledCount() {
        int count = 0;
        if (autoGrab()) {
            count++;
        }
        if (antiRecall()) {
            count++;
        }
        if (diceValue() >= 1) {
            count++;
        }
        return count;
    }
}
