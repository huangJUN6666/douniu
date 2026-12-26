/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  android.animation.ValueAnimator
 *  android.app.Activity
 *  android.app.Dialog
 *  android.content.ClipData
 *  android.content.ClipboardManager
 *  android.content.ContentResolver
 *  android.content.Context
 *  android.content.ContextWrapper
 *  android.content.Intent
 *  android.content.SharedPreferences
 *  android.content.res.ColorStateList
 *  android.graphics.Bitmap
 *  android.graphics.Bitmap$Config
 *  android.graphics.BitmapFactory
 *  android.graphics.BitmapFactory$Options
 *  android.graphics.BitmapShader
 *  android.graphics.Canvas
 *  android.graphics.Color
 *  android.graphics.ColorFilter
 *  android.graphics.Paint
 *  android.graphics.Paint$Cap
 *  android.graphics.Paint$Join
 *  android.graphics.Paint$Style
 *  android.graphics.Path
 *  android.graphics.Path$Direction
 *  android.graphics.Rect
 *  android.graphics.RectF
 *  android.graphics.Shader
 *  android.graphics.Shader$TileMode
 *  android.graphics.Typeface
 *  android.graphics.drawable.BitmapDrawable
 *  android.graphics.drawable.ColorDrawable
 *  android.graphics.drawable.Drawable
 *  android.graphics.drawable.GradientDrawable
 *  android.graphics.drawable.GradientDrawable$Orientation
 *  android.graphics.drawable.LayerDrawable
 *  android.graphics.drawable.RippleDrawable
 *  android.media.MediaPlayer
 *  android.net.Uri
 *  android.os.Build
 *  android.os.Build$VERSION
 *  android.os.Handler
 *  android.os.Looper
 *  android.text.Editable
 *  android.text.SpannableString
 *  android.text.TextUtils$TruncateAt
 *  android.text.TextWatcher
 *  android.text.style.StyleSpan
 *  android.util.LruCache
 *  android.view.MotionEvent
 *  android.view.View
 *  android.view.ViewGroup
 *  android.view.ViewGroup$LayoutParams
 *  android.view.Window
 *  android.widget.Button
 *  android.widget.CheckBox
 *  android.widget.EditText
 *  android.widget.FrameLayout
 *  android.widget.FrameLayout$LayoutParams
 *  android.widget.ImageView
 *  android.widget.ImageView$ScaleType
 *  android.widget.LinearLayout
 *  android.widget.LinearLayout$LayoutParams
 *  android.widget.ScrollView
 *  android.widget.SeekBar
 *  android.widget.SeekBar$OnSeekBarChangeListener
 *  android.widget.Switch
 *  android.widget.TextView
 *  android.widget.Toast
 */
package com.doudi.module.ui;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.StyleSpan;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.doudi.module.Config;
import com.doudi.module.hook.MessageListScanner;
import com.doudi.module.hook.SessionBinder;
import com.doudi.module.DouDiModule;
import com.doudi.module.diag.SelfCheck;
import com.doudi.module.vip.VipManager;
import com.doudi.module.hook.AdModeHook;
import com.doudi.module.hook.BalanceMask;
import com.doudi.module.hook.GroupAutoReply;
import com.doudi.module.hook.HostStore;
import com.doudi.module.hook.HostUser;
import com.doudi.module.hook.RecallBadge;
import com.doudi.module.hook.RedPacketWatcher;
import com.doudi.module.hook.VideoSaver;
import com.doudi.module.hook.VoiceForwardHook;
import com.doudi.module.ui.FlowingBadge;
import com.doudi.module.ui.Theme;
import com.doudi.module.util.AiClient;
import com.doudi.module.util.Logs;
import com.doudi.module.util.MoneyStats;
import com.doudi.module.util.PersonaSkill;
import com.doudi.module.util.Personas;
import java.io.File;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class PanelBuilder {
    public static int BG = -723721;
    public static int CARD = -1;
    public static int TEXT = -15329766;
    public static int SUB = -7697776;
    public static int DIVIDER = -986892;
    public static int HINT = -4934468;
    public static int STROKE = -1184270;
    public static int PILL_BG = -1574932;
    public static int PILL_TEXT = -15621290;
    public static int ACCENT = -119723;
    public static int ACCENT2 = -34235;
    public static final int GREEN = -15550614;
    public static final int BLUE = -13669377;
    private static Theme.Preset preset = Theme.PRESETS[0];
    private static boolean darkTheme;
    private static boolean hasCustomBg;
    private static final LruCache<String, Bitmap> BG_CACHE;
    private static final Set<String> BG_LOADING;
    private static final AtomicInteger CONFIG_REVISION;
    private static final String[] TABS;
    private static Typeface mediumFace;
    private static final String[] TAB_HINTS;
    private static final String[] HG_TAB_HINTS;
    private static final String CAT_CHAT = "聊天";
    private static final String CAT_VIDEO = "视频";
    private static final String CAT_PAY = "余额";
    private static final String CAT_COIN_TASK = "自动领取金币";
    private static final String CAT_FATFISH = "大肥鱼";
    private static final String CAT_FILTER = "内容过滤";
    private static final String CAT_OTHER = "其他功能";
    private static final String CAT_THEME = "抖音主题";
    private static Runnable sDetailRefresh;
    private static MediaPlayer voicePlayer;
    private static String voicePlaying;
    private static final int REQ_PICK_BG = 3341;
    /** 模块自己的包名：取图标、判断「当前就是抖牛」都用它（宿主里 getPackageName 拿到的是抖音）。 */
    private static final String MODULE_PACKAGE = "com.doudi.module";
    /** 选人设 skill（.json）用。 */
    private static final int REQ_PICK_PERSONA = 3342;
    private static Runnable sRebuild;
    private static WeakReference<View> sRoot;

    /**
     * 当前面板根视图（面板没开着时返回 null）。
     *
     * <p>给其它钩子识别「这是模块自己的面板」用：面板是个独立 Dialog 窗口，
     * 分享面板接管、文字扫描这些全进程找 View 的逻辑会把它一起扫进去，
     * 结果把面板里的说明文字当成宿主的功能项接管掉（开关点不动）。
     */
    public static View panelRoot() {
        return sRoot == null ? null : sRoot.get();
    }

    private static WeakReference<Store> sStoreRef;
    private static WeakReference<Context> sCtxRef;
    private static final int[] ACCENTS;
    private static final String[][] AI_PROVIDERS;
    private static final int[][] GRAD_LIGHT;
    private static final int[][] GRAD_DARK;

    public static void touchConfig() {
        CONFIG_REVISION.incrementAndGet();
    }

    public static void applyTheme(Context ctx, Store store) {
        String mode;
        String string = mode = store == null ? "" : store.getString("theme_mode", "");
        boolean dark = "dark".equals(mode) ? true : ("light".equals(mode) ? false : ("auto".equals(mode) ? isNight(ctx) : Config.darkMode()));
        String presetId = "";
        if (store != null) {
            try {
                presetId = store.getString("theme_preset", "");
            }
            catch (Throwable throwable) {
                // empty catch block
            }
        }
        preset = Theme.byId(presetId);
        applyTheme(dark);
        int accent = preset.accent;
        if (store != null) {
            try {
                int stored = store.getInt("theme_accent", preset.accent);
                if (stored != 0) {
                    accent = stored;
                }
            }
            catch (Throwable throwable) {
                // empty catch block
            }
        }
        ACCENT = accent;
        ACCENT2 = accent == preset.accent ? preset.accent2 : Theme.shift(accent, 0.3f);
        PILL_BG = blend(accent, dark ? -16119283 : -1, dark ? 0.24f : 0.13f);
        PILL_TEXT = accent;
    }

    private static boolean isNight(Context ctx) {
        try {
            int mode = ctx.getResources().getConfiguration().uiMode & 0x30;
            return mode == 32;
        }
        catch (Throwable t) {
            return false;
        }
    }

    static int blend(int accent, int base, float ratio) {
        try {
            int r = (int)((float)Color.red((int)accent) * ratio + (float)Color.red((int)base) * (1.0f - ratio));
            int g = (int)((float)Color.green((int)accent) * ratio + (float)Color.green((int)base) * (1.0f - ratio));
            int b = (int)((float)Color.blue((int)accent) * ratio + (float)Color.blue((int)base) * (1.0f - ratio));
            return Color.rgb((int)r, (int)g, (int)b);
        }
        catch (Throwable t) {
            return accent;
        }
    }

    public static void applyTheme(boolean dark) {
        int[] bg;
        darkTheme = dark;
        int[] nArray = bg = dark ? preset.darkBg : preset.lightBg;
        if (dark) {
            BG = bg[0];
            CARD = -15329765;
            TEXT = -657929;
            SUB = -6645086;
            DIVIDER = -14277076;
            HINT = -9803150;
            STROKE = -14013903;
            PILL_BG = -15257569;
            PILL_TEXT = -11870592;
        } else {
            BG = bg[0];
            CARD = -1;
            TEXT = -15460838;
            SUB = -9735552;
            DIVIDER = -986636;
            HINT = -6051661;
            STROKE = -1512721;
            PILL_BG = -1574932;
            PILL_TEXT = -15621290;
        }
    }

    private static int iconFor(String title) {
        if (title == null) {
            return -1;
        }
        if (title.contains("模块自检")) {
            return 34;
        }
        if (title.contains("资产伪装")) {
            return 35;
        }
        if (CAT_CHAT.equals(title)) {
            return 21;
        }
        if (CAT_VIDEO.equals(title)) {
            return 13;
        }
        if (CAT_PAY.equals(title)) {
            return 11;
        }
        if (CAT_COIN_TASK.equals(title)) {
            return 15;
        }
        if (CAT_FATFISH.equals(title)) {
            return 5;
        }
        if (CAT_THEME.equals(title)) {
            return 4;
        }
        if (CAT_OTHER.equals(title)) {
            return 33;
        }
        if ("主题配色".equals(title)) {
            return 37;
        }
        if ("底栏换肤".equals(title)) {
            return 38;
        }
        if ("底栏毛玻璃".equals(title)) {
            return 39;
        }
        if ("界面强调色".equals(title)) {
            return 40;
        }
        if (title.contains("防撤回")) {
            return 22;
        }
        if (title.contains("火花")) {
            return 36;
        }
        if (title.contains("沉浸")) {
            return 30;
        }
        if (title.contains("IP 属地") || title.contains("虚拟定位")
                || title.contains("地图选点") || title.contains("定位地址")) {
            return 32;
        }
        if (title.contains("发布时间") || title.contains("发布地")) {
            return 31;
        }
        if (title.contains("抖音版本")) {
            return 13;
        }
        if (title.contains("模块版本")) {
            return 26;
        }
        if (title.contains("Android")) {
            return 25;
        }
        if (title.contains("设备型号")) {
            return 24;
        }
        if (title.contains("系统架构") || title.contains("架构") || title.contains("ABI")) {
            return 29;
        }
        if (title.contains("运行位置")) {
            return 27;
        }
        if (title.contains("骰子")) {
            return 9;
        }
        if (title.contains("语音")) {
            return 10;
        }
        if (title.contains("红包")) {
            return 11;
        }
        if (title.contains("转账")) {
            return 12;
        }
        if (title.contains("金币") || title.contains("领取") || title.contains("宝箱")) {
            return 15;
        }
        if (title.contains("广告")) {
            return 14;
        }
        if (title.contains(CAT_FATFISH)) {
            return 5;
        }
        if (title.contains("无水印") && title.contains("图片")) {
            return 28;
        }
        if (title.contains("保存") || title.contains("图集") || title.contains("下载")) {
            return 17;
        }
        if (title.contains("节奏") || title.contains("刷多久") || title.contains("时长") || title.contains("多久")) {
            return 23;
        }
        if (title.contains("刷") || title.contains(CAT_VIDEO)) {
            return 13;
        }
        if (title.contains("过滤") || title.contains("跳过") || title.contains("关键词") || title.contains("作者") || title.contains("点赞数")) {
            return 16;
        }
        if (title.contains("点赞")) {
            return 20;
        }
        if (title.contains("评论")) {
            return 21;
        }
        if (title.contains("人设")) {
            return 18;
        }
        if ("api".equalsIgnoreCase(title) || title.contains("接口")) {
            return 19;
        }
        if (title.contains("任务") || title.contains("覆盖")) {
            return 15;
        }
        if (title.contains("AI")) {
            return 5;
        }
        if ("主题模式".equals(title)) {
            return 4;
        }
        if (title.contains("抖音主题")) {
            return 4;
        }
        if ("黑白调试".equals(title)) {
            return 6;
        }
        if ("配置自检".equals(title) || "刷新配置缓存".equals(title)) {
            return 2;
        }
        return -1;
    }

    private static View iconView(Context ctx, int index) {
        ImageView image = new ImageView(ctx);
        image.setImageDrawable((Drawable)new IconDrawable(index, onTint(ACCENT)));
        return image;
    }

    private static View iconTile(Context ctx, int index, int color) {
        FrameLayout tile = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float)dp(ctx, 12.0f));
        bg.setColor(blend(color, cardColor(), darkTheme ? 0.26f : 0.14f));
        tile.setBackground((Drawable)bg);
        ImageView image = new ImageView(ctx);
        image.setImageDrawable((Drawable)new IconDrawable(index, color));
        tile.addView((View)image, (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(dp(ctx, 18.0f), dp(ctx, 18.0f), 17));
        return tile;
    }

    private static int categoryColor(String category) {
        if (CAT_CHAT.equals(category)) {
            return ACCENT;
        }
        if (CAT_VIDEO.equals(category)) {
            return ACCENT2;
        }
        if (CAT_PAY.equals(category)) {
            return -15550614;
        }
        if (CAT_COIN_TASK.equals(category)) {
            return -678620;
        }
        if (CAT_FATFISH.equals(category)) {
            return -8758536;
        }
        if (CAT_FILTER.equals(category)) {
            return -15817239;
        }
        if (CAT_OTHER.equals(category)) {
            return -11829718;
        }
        return ACCENT;
    }

    private static Typeface medium() {
        if (mediumFace == null) {
            try {
                mediumFace = Typeface.create((String)"sans-serif-medium", (int)0);
            }
            catch (Throwable t) {
                mediumFace = Typeface.DEFAULT;
            }
        }
        return mediumFace;
    }

    private PanelBuilder() {
    }

    public static View build(Context ctx, Store store, Runnable onClose, boolean inHost, Runnable onReopen) {
        String bgKey;
        applyTheme(ctx, store);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(1);
        root.setBackground(panelBackground(ctx, store));
        String string = bgKey = store == null ? null : store.getString("theme_bg", "");
        if (bgKey != null && bgKey.startsWith("uri:")) {
            attachBackgroundAsync(ctx, store, (View)root, bgKey.substring(4));
        }
        sRoot = new WeakReference<View>(root);
        sStoreRef = new WeakReference<Store>(store);
        sCtxRef = new WeakReference<Context>(ctx);
        sRebuild = onReopen;
        Header header = header(ctx, store, onClose, inHost);
        root.addView(header.view);
        FrameLayout content = new FrameLayout(ctx);
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(-1, 0, 1.0f);
        root.addView((View)content, (ViewGroup.LayoutParams)contentParams);
        PageRenderer[] renderers = DouDiModule.isHongguo()
                ? new PageRenderer[]{
                        () -> hgHomeTab(ctx, store, inHost),
                        () -> hgFeaturesTab(ctx, store, inHost),
                        () -> logTab(ctx),
                        () -> hgSettingsTab(ctx, store, inHost, onReopen)}
                : new PageRenderer[]{() -> homeTab(ctx, store, inHost), () -> featuresTab(ctx, store, inHost), () -> logTab(ctx), () -> settingsTab(ctx, store, inHost, onReopen)};
        FrameLayout[] pages = new FrameLayout[renderers.length];
        for (int i = 0; i < renderers.length; ++i) {
            FrameLayout page = new FrameLayout(ctx);
            content.addView((View)page, (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(-1, -1));
            page.setVisibility(8);
            pages[i] = page;
        }
        render(pages[0], renderers[0]);
        pages[0].setVisibility(0);
        root.addView(tabBar(ctx, pages, renderers, header));
        if (onClose != null) {
            root.setTag(onClose);
        }
        return root;
    }

    private static void render(FrameLayout page, PageRenderer renderer) {
        if (page == null || renderer == null) {
            return;
        }
        page.removeAllViews();
        View view = renderer.render();
        page.addView(view, (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(-1, -1));
        page.setTag(CONFIG_REVISION.get());
    }

    private static Header header(Context ctx, Store store, Runnable onClose, boolean inHost) {
        Header holder = new Header();
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(1);
        header.setPadding(dp(ctx, 20.0f), dp(ctx, 22.0f), dp(ctx, 20.0f), dp(ctx, 6.0f));
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(0);
        titleRow.setGravity(16);
        TextView title = new TextView(ctx);
        title.setText((CharSequence)TABS[0]);
        title.setTextSize(2, 26.0f);
        title.setTextColor(TEXT);
        title.setLetterSpacing(-0.02f);
        title.setTypeface(medium());
        titleRow.addView((View)title, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        if (onClose != null) {
            TextView close = new TextView(ctx);
            close.setText((CharSequence)"关闭");
            close.setTextSize(2, 14.0f);
            close.setTextColor(SUB);
            close.setPadding(dp(ctx, 12.0f), dp(ctx, 6.0f), 0, dp(ctx, 6.0f));
            close.setClickable(true);
            close.setOnTouchListener((v, e) -> {
                if (e.getAction() == 1) {
                    onClose.run();
                }
                return true;
            });
            titleRow.addView((View)close);
        }
        header.addView((View)titleRow);
        TextView subtitle = new TextView(ctx);
        subtitle.setText((CharSequence)TAB_HINTS[0]);
        subtitle.setTextSize(2, 12.0f);
        subtitle.setTextColor(SUB);
        subtitle.setLetterSpacing(0.01f);
        LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(-2, -2);
        subtitleParams.topMargin = dp(ctx, 4.0f);
        header.addView((View)subtitle, (ViewGroup.LayoutParams)subtitleParams);
        holder.view = header;
        holder.title = title;
        holder.subtitle = subtitle;
        return holder;
    }

    private static View homeTab(Context ctx, Store store, boolean inHost) {
        MoneyStats.init(ctx);
        LinearLayout list = column(ctx);
        LinearLayout status = heroCard(ctx);
        LinearLayout statusRow = new LinearLayout(ctx);
        statusRow.setOrientation(0);
        statusRow.setGravity(16);
        FlowingBadge badge = new FlowingBadge(ctx, inHost, -1);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(dp(ctx, 46.0f), dp(ctx, 46.0f));
        badgeParams.rightMargin = dp(ctx, 14.0f);
        statusRow.addView((View)badge, (ViewGroup.LayoutParams)badgeParams);
        LinearLayout statusText = new LinearLayout(ctx);
        statusText.setOrientation(1);
        TextView statusTitle = new TextView(ctx);
        statusTitle.setText((CharSequence)(inHost ? "模块已激活" : "模块已安装"));
        statusTitle.setTextSize(2, 23.0f);
        statusTitle.setTextColor(-1);
        statusTitle.setTypeface(medium());
        statusText.addView((View)statusTitle);
        TextView statusSub = new TextView(ctx);
        statusSub.setText((CharSequence)(inHost ? "钩子在抖音进程内运行中" : "在 Vector 中启用并勾选抖音后生效"));
        statusSub.setTextSize(2, 13.0f);
        statusSub.setTextColor(-637534209);
        statusText.addView((View)statusSub);
        statusRow.addView((View)statusText, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        status.addView((View)statusRow);
        status.addView(hairline(ctx, 0x33FFFFFF));
        LinearLayout metaRow = new LinearLayout(ctx);
        metaRow.setOrientation(0);
        // 版本号下面标一行状态：没有新版写「最新版」，查到新版写「有更新」。
        // 数据来自模块 App 的更新检查（存在 latest_version 里），面板这边只负责显示。
        String latestTag = Config.latestVersion();
        boolean hasUpdate = !latestTag.isEmpty()
                && compareVersion(latestTag, "v" + moduleVersion(ctx)) > 0;
        View verCol = metaColumn(ctx, "版本", "v" + moduleVersion(ctx), -1, -1275068417,
                hasUpdate ? "有更新" : "最新版",
                hasUpdate ? 0xFFFFE08A : 0xE6FFFFFF);
        // 点版本号直接去 GitHub —— 想看看有没有新版、想反馈问题，都从这里走
        verCol.setClickable(true);
        verCol.setOnClickListener(v -> openGithub(ctx));
        metaRow.addView(verCol, (ViewGroup.LayoutParams)weighted(ctx));
        metaRow.addView(metaColumn(ctx, "构建时间", com.doudi.module.BuildConfig.BUILD_TIME, -1, -1275068417), (ViewGroup.LayoutParams)weighted(ctx));
        status.addView((View)metaRow);
        addTo(list, (View)status, dp(ctx, 12.0f));
        LinearLayout stats = new LinearLayout(ctx);
        stats.setOrientation(0);
        int enabled = countEnabled(store);
        stats.addView(statCard(ctx, String.valueOf(enabled), "已启用", -15550614), (ViewGroup.LayoutParams)weighted(ctx));
        stats.addView(statCard(ctx, "3", "全部功能", ACCENT), (ViewGroup.LayoutParams)weighted(ctx));
        stats.addView(statCard(ctx, "3", "分类", ACCENT2), (ViewGroup.LayoutParams)weighted(ctx));
        addTo(list, (View)stats, dp(ctx, 14.0f));
        list.addView(sectionTitle(ctx, "设备信息"));
        LinearLayout infoCard = card(ctx);
        infoCard.addView(infoRow(ctx, "抖音版本", hostVersion(ctx)));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "模块版本", moduleVersion(ctx)));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "Android 版本", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "设备型号", Build.MANUFACTURER + " " + Build.MODEL));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "运行位置", inHost ? "抖音进程内" : "模块 App"));
        addTo(list, (View)infoCard);
        list.addView(sectionTitle(ctx, "关于"));
        addTo(list, githubCard(ctx));
        addTo(list, groupCard(ctx));
        // 交流群 2 紧跟 1 号卡，中间留 8dp，视觉上是一组
        addWithTopGap(list, qqGroupCard(ctx), ctx, 8.0f);
        addTo(list, vipCard(ctx, store));
        return wrapScroll(ctx, (View)list);
    }

    private static int countEnabled(Store store) {
        int dice;
        int count = 0;
        if (store.getBoolean("auto_grab", false)) {
            ++count;
        }
        if (store.getBoolean("anti_recall", false)) {
            ++count;
        }
        if ((dice = store.getInt("dice_value", 0)) >= 1 && dice <= 6) {
            ++count;
        }
        return count;
    }

    private static View featuresTabLegacy(Context ctx, Store store, boolean inHost) {
        LinearLayout list = column(ctx);
        list.addView(sectionTitle(ctx, "红包"));
        LinearLayout redCard = card(ctx);
        Switch redSwitch = new Switch(ctx);
        redSwitch.setText((CharSequence)"自动领取私信红包");
        redSwitch.setTextSize(2, 15.0f);
        redSwitch.setTextColor(TEXT);
        redSwitch.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 8.0f));
        redSwitch.setChecked(store.getBoolean("auto_grab", false));
        redCard.addView((View)redSwitch);
        TextView delayLabel = smallLabel(ctx, "领取延迟（毫秒，0-10000）");
        redCard.addView((View)delayLabel);
        EditText delayInput = new EditText(ctx);
        delayInput.setInputType(2);
        delayInput.setText((CharSequence)String.valueOf(store.getInt("delay_ms", 500)));
        delayInput.setTextSize(2, 14.0f);
        redCard.addView((View)delayInput);
        redCard.addView((View)smallLabel(ctx, "跳过口令关键词（逗号或换行分隔）"));
        EditText skipInput = new EditText(ctx);
        skipInput.setInputType(131073);
        skipInput.setText((CharSequence)store.getString("skip_words", ""));
        skipInput.setHint((CharSequence)"例如：专属、内部");
        skipInput.setTextSize(2, 14.0f);
        redCard.addView((View)skipInput);
        addTo(list, (View)redCard);
        list.addView(sectionTitle(ctx, CAT_CHAT));
        LinearLayout chatCard = card(ctx);
        Switch recallSwitch = new Switch(ctx);
        recallSwitch.setText((CharSequence)"防撤回（保留已撤回的消息）");
        recallSwitch.setTextSize(2, 15.0f);
        recallSwitch.setTextColor(TEXT);
        recallSwitch.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 8.0f));
        recallSwitch.setChecked(store.getBoolean("anti_recall", false));
        chatCard.addView((View)recallSwitch);
        chatCard.addView((View)smallLabel(ctx, "自定义骰子点数（0 关闭，1-6 固定）"));
        EditText diceInput = new EditText(ctx);
        diceInput.setInputType(2);
        diceInput.setText((CharSequence)String.valueOf(store.getInt("dice_value", 0)));
        diceInput.setTextSize(2, 14.0f);
        chatCard.addView((View)diceInput);
        addTo(list, (View)chatCard);
        Button save = new Button(ctx);
        save.setText((CharSequence)"保存设置");
        save.setAllCaps(false);
        save.setOnClickListener(v -> {
            int delay = 500;
            try {
                delay = Integer.parseInt(delayInput.getText().toString().trim());
            }
            catch (Throwable throwable) {
                // empty catch block
            }
            delay = Math.max(0, Math.min(delay, 10000));
            delayInput.setText((CharSequence)String.valueOf(delay));
            int dice = 0;
            try {
                dice = Integer.parseInt(diceInput.getText().toString().trim());
            }
            catch (Throwable throwable) {
                // empty catch block
            }
            dice = Math.max(0, Math.min(dice, 6));
            diceInput.setText((CharSequence)String.valueOf(dice));
            store.putBoolean("auto_grab", redSwitch.isChecked());
            store.putInt("delay_ms", delay);
            store.putString("skip_words", skipInput.getText().toString());
            store.putBoolean("anti_recall", recallSwitch.isChecked());
            store.putInt("dice_value", dice);
            Logs.add("保存配置 红包=" + redSwitch.isChecked() + " 延迟=" + delay + " 防撤回=" + recallSwitch.isChecked() + " 骰子=" + dice);
            Toast.makeText((Context)ctx, (CharSequence)"已保存，立即生效", (int)0).show();
        });
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(-1, -2);
        saveParams.setMargins(dp(ctx, 20.0f), dp(ctx, 18.0f), dp(ctx, 20.0f), dp(ctx, 24.0f));
        list.addView((View)save, (ViewGroup.LayoutParams)saveParams);
        return wrapScroll(ctx, (View)list);
    }

    private static View featuresTab(Context ctx, Store store, boolean inHost) {
        FrameLayout host = new FrameLayout(ctx);
        showCategoryList(ctx, store, host, inHost);
        return host;
    }

    private static void showCategoryList(Context ctx, Store store, FrameLayout host, boolean inHost) {
        host.removeAllViews();
        LinearLayout list = column(ctx);
        list.addView(sectionTitle(ctx, "功能分类"));
        LinearLayout card = card(ctx);
        card.addView(categoryRow(ctx, store, host, inHost, CAT_CHAT, "防撤回、自定义骰子、表情包与语音保存"));
        card.addView(divider(ctx));
        card.addView(categoryRow(ctx, store, host, inHost, CAT_VIDEO, "自动刷视频、去水印保存、内容过滤"));
        card.addView(divider(ctx));
        card.addView(categoryRow(ctx, store, host, inHost, CAT_PAY, "自动抢红包、余额与资产伪装"));
        if (DouDiModule.isLite()) {
            card.addView(divider(ctx));
            card.addView(categoryRow(ctx, store, host, inHost, CAT_COIN_TASK, "自动签到、开宝箱、领取任务奖励"));
        }
        card.addView(divider(ctx));
        card.addView(categoryRow(ctx, store, host, inHost, CAT_FATFISH, "AI 按人设自己刷，代替固定节奏"));
        card.addView(divider(ctx));
        card.addView(categoryRow(ctx, store, host, inHost, CAT_OTHER, "虚拟定位、IP 属地定位等工具"));
        card.addView(divider(ctx));
        card.addView(categoryRow(ctx, store, host, inHost, CAT_THEME, "主题配色、玻璃底栏，抖音界面跟着换肤"));
        addTo(list, (View)card);
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"开关改动 2 秒内同步到抖音进程，无需重启。");
        tip.setTextSize(2, 12.0f);
        tip.setTextColor(SUB);
        tip.setPadding(dp(ctx, 24.0f), dp(ctx, 14.0f), dp(ctx, 24.0f), dp(ctx, 24.0f));
        list.addView((View)tip);
        host.addView(wrapScroll(ctx, (View)list));
    }

    /**
     * 「开发中」的行：视觉和分类行一样，但点击只弹提示，不跳详情页。
     *
     * <p>用灰底「开发中」标签代替「N 开」，让人一眼看出这里还没有可用的开关，
     * 免得点进去以为坏了。
     */
    private static View comingSoonRow(Context ctx, String title, String desc) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));
        row.setOnClickListener(v ->
                toastInfo(ctx, title + "\n\n作者正在开发中，做好会直接出现在这里。"));

        int icon = iconFor(title);
        if (icon >= 0) {
            LinearLayout.LayoutParams iconLp =
                    new LinearLayout.LayoutParams(dp(ctx, 38.0f), dp(ctx, 38.0f));
            iconLp.rightMargin = dp(ctx, 14.0f);
            row.addView(iconTile(ctx, icon, HINT), (ViewGroup.LayoutParams) iconLp);
        }
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(0);
        titleRow.setGravity(16);

        TextView name = new TextView(ctx);
        name.setText((CharSequence) title);
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        titleRow.addView((View) name);

        TextView pill = new TextView(ctx);
        pill.setText((CharSequence) "开发中");
        pill.setTextSize(2, 11.0f);
        pill.setTextColor(HINT);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius((float) dp(ctx, 20.0f));
        pillBg.setColor(blend(HINT, cardColor(), darkTheme ? 0.24f : 0.13f));
        pill.setBackground((Drawable) pillBg);
        pill.setPadding(dp(ctx, 8.0f), dp(ctx, 1.0f), dp(ctx, 8.0f), dp(ctx, 1.0f));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
        pillLp.leftMargin = dp(ctx, 8.0f);
        titleRow.addView((View) pill, (ViewGroup.LayoutParams) pillLp);
        text.addView((View) titleRow);

        TextView sub = new TextView(ctx);
        sub.setText((CharSequence) desc);
        sub.setTextSize(2, 11.0f);
        sub.setTextColor(SUB);
        sub.setPadding(0, dp(ctx, 2.0f), 0, 0);
        text.addView((View) sub);
        row.addView((View) text,
                (ViewGroup.LayoutParams) new LinearLayout.LayoutParams(0, -2, 1.0f));

        TextView arrow = new TextView(ctx);
        arrow.setText((CharSequence) "›");
        arrow.setTextSize(2, 18.0f);
        arrow.setTextColor(HINT);
        arrow.setPadding(dp(ctx, 6.0f), 0, 0, 0);
        row.addView((View) arrow);
        return row;
    }

    private static View categoryRow(Context ctx, Store store, FrameLayout host, boolean inHost, String category, String desc) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));
        row.setOnClickListener(v -> showCategoryDetail(ctx, store, host, inHost, category));
        int icon = iconFor(category);
        if (icon >= 0) {
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 38.0f), dp(ctx, 38.0f));
            iconLp.rightMargin = dp(ctx, 14.0f);
            row.addView(iconTile(ctx, icon, categoryColor(category)), (ViewGroup.LayoutParams)iconLp);
        }
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(0);
        titleRow.setGravity(16);
        TextView title = new TextView(ctx);
        title.setText((CharSequence)category);
        title.setTextSize(2, 16.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        titleRow.addView((View)title);
        int enabledCount = categoryEnabled(store, category);
        TextView pill = new TextView(ctx);
        pill.setText((CharSequence)(enabledCount + " 开"));
        pill.setTextSize(2, 11.0f);
        int pillColor = enabledCount > 0 ? categoryColor(category) : HINT;
        pill.setTextColor(pillColor);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius((float)dp(ctx, 20.0f));
        pillBg.setColor(blend(pillColor, cardColor(), darkTheme ? 0.24f : 0.13f));
        pill.setBackground((Drawable)pillBg);
        pill.setPadding(dp(ctx, 8.0f), dp(ctx, 1.0f), dp(ctx, 8.0f), dp(ctx, 1.0f));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
        pillLp.leftMargin = dp(ctx, 8.0f);
        titleRow.addView((View)pill, (ViewGroup.LayoutParams)pillLp);
        text.addView((View)titleRow);
        TextView sub = new TextView(ctx);
        sub.setText((CharSequence)desc);
        sub.setTextSize(2, 11.0f);
        sub.setTextColor(SUB);
        sub.setPadding(0, dp(ctx, 2.0f), 0, 0);
        text.addView((View)sub);
        row.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView arrow = new TextView(ctx);
        arrow.setText((CharSequence)"›");
        arrow.setTextSize(2, 18.0f);
        arrow.setTextColor(HINT);
        arrow.setPadding(dp(ctx, 6.0f), 0, 0, 0);
        row.addView((View)arrow);
        return row;
    }

    private static int categoryEnabled(Store store, String category) {
        if (CAT_THEME.equals(category)) {
            if (!store.getBoolean(Config.KEY_DY_THEME_ON, false)) {
                return 0;
            }
            int count = 1;
            if (store.getBoolean(Config.KEY_DY_THEME_BAR, true)) {
                ++count;
            }
            if (store.getBoolean(Config.KEY_DY_THEME_GLASS, true)) {
                ++count;
            }
            if (store.getBoolean(Config.KEY_DY_THEME_TINT, true)) {
                ++count;
            }
            return count;
        }
        if (CAT_FILTER.equals(category)) {
            int count = 0;
            if (store.getBoolean("skip_ad", false)) {
                ++count;
            }
            if (store.getBoolean("skip_image", false)) {
                ++count;
            }
            if (store.getBoolean("skip_live", false)) {
                ++count;
            }
            return count;
        }
        if (CAT_CHAT.equals(category)) {
            int count = store.getBoolean("anti_recall", false) ? 1 : 0;
            int dice = store.getInt("dice_value", 0);
            if (dice >= 1 && dice <= 6) {
                ++count;
            }
            // 语音保存也属于聊天分类。之前漏了这两项：开关明明开着，
            // 分类卡片却显示「0 开」，看着像功能被关了，排查时很容易误判。
            if (store.getBoolean("voice_save", false)) {
                ++count;
            }
            if (store.getBoolean("sticker_save", false)) {
                ++count;
            }
            if (store.getBoolean("comment_voice_save", false)) {
                ++count;
            }
            return count;
        }
        if (CAT_VIDEO.equals(category)) {
            int count;
            int n = count = store.getBoolean("auto_scroll", false) ? 1 : 0;
            if (store.getBoolean(Config.KEY_SKIP_DRAMA_AD, false)) {
                ++count;
            }
            if (store.getBoolean("skip_ad", false)) {
                ++count;
            }
            if (store.getBoolean("skip_image", false)) {
                ++count;
            }
            if (store.getBoolean("skip_live", false)) {
                ++count;
            }
            if (!store.getString("filter_words", "").trim().isEmpty()) {
                ++count;
            }
            if (!store.getString("filter_authors", "").trim().isEmpty()) {
                ++count;
            }
            if (store.getInt("filter_min_like", 0) > 0) {
                ++count;
            }
            if (store.getBoolean("immersive", false)) {
                ++count;
            }
            if (store.getBoolean("show_pubinfo", false)) {
                ++count;
            }
            return count;
        }
        if (CAT_COIN_TASK.equals(category)) {
            return store.getBoolean("coin_task", false) ? 1 : 0;
        }
        if (CAT_OTHER.equals(category)) {
            int count = DouDiModule.isHongguo() && store.getBoolean("hg_adblock", true) ? 1 : 0;
            if (store.getBoolean(Config.KEY_FAKE_LOC_ON, false)) {
                ++count;
            }
            return count;
        }
        if (CAT_FATFISH.equals(category)) {
            // 这四个是一体的：只数 auto_flow 会出现「三个都开着，卡片却写 1 已启用」，
            // 看起来像开关没生效。
            int count = 0;
            if (store.getBoolean("auto_flow", false)) {
                ++count;
            }
            if (store.getBoolean("fatfish_like", false)) {
                ++count;
            }
            if (store.getBoolean("fatfish_comment", false)) {
                ++count;
            }
            if (store.getBoolean("fatfish_group_reply", false)) {
                ++count;
            }
            return count;
        }
        if (CAT_PAY.equals(category)) {
            int count;
            int n = count = store.getBoolean("auto_grab", false) ? 1 : 0;
            if (balanceEnabled(store)) {
                ++count;
            }
            if (store.getBoolean("auto_transfer", false)) {
                ++count;
            }
            return count;
        }
        return 0;
    }

    private static void showCategoryDetail(Context ctx, Store store, FrameLayout host, boolean inHost, String category) {
        host.removeAllViews();
        sDetailRefresh = () -> showCategoryDetail(ctx, store, host, inHost, category);
        LinearLayout list = column(ctx);
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(0);
        head.setGravity(16);
        head.setPadding(dp(ctx, 18.0f), dp(ctx, 14.0f), dp(ctx, 20.0f), dp(ctx, 10.0f));
        head.addView(backButton(ctx, () -> showCategoryList(ctx, store, host, inHost)), (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(dp(ctx, 40.0f), dp(ctx, 40.0f)));
        LinearLayout titles = new LinearLayout(ctx);
        titles.setOrientation(1);
        titles.setPadding(dp(ctx, 12.0f), 0, 0, 0);
        TextView title = new TextView(ctx);
        title.setText((CharSequence)category);
        title.setTextSize(2, 21.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        titles.addView((View)title);
        TextView count = new TextView(ctx);
        count.setText((CharSequence)(categoryEnabled(store, category) + " 已启用"));
        count.setTextSize(2, 12.0f);
        count.setTextColor(SUB);
        count.setPadding(0, dp(ctx, 3.0f), 0, 0);
        titles.addView((View)count);
        head.addView((View)titles, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        list.addView((View)head);
        LinearLayout card = card(ctx);
        if (CAT_FILTER.equals(category)) {
            card.addView(toggleRow(ctx, store, "skip_ad", "跳过广告", "刷到广告时自动划走，进入下一条", null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "skip_image", "跳过图文", "刷到图片轮播时自动划走（只保留视频）", null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "skip_live", "跳过直播", "刷到直播间时自动划走", null));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "关键词过滤", describeRules(store.getString("filter_words", ""), "文案含这些词就划过"), () -> textRuleDialog(ctx, store, "filter_words", "关键词过滤", "每行一个，或用逗号分隔。作品文案里出现就自动划过。")));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "作者过滤", describeRules(store.getString("filter_authors", ""), "这些作者的作品划过"), () -> textRuleDialog(ctx, store, "filter_authors", "作者过滤", "填昵称或抖音号，每行一个。匹配到就自动划过。")));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "最低点赞数", store.getInt("filter_min_like", 0) <= 0 ? "未设置，不按点赞过滤" : "低于 " + store.getInt("filter_min_like", 0) + " 赞的作品划过", () -> numberRuleDialog(ctx, store)));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "已累计跳过 " + Config.skipTotal() + " 条", "广告 " + Config.skipCount("广告") + " · 图文 " + Config.skipCount("图文") + " · 直播 " + Config.skipCount("直播") + "　　点一下清零", () -> {
                Config.resetSkipCount();
                showCategoryDetail(ctx, store, host, inHost, category);
            }));
        } else if (CAT_CHAT.equals(category)) {
            card.addView(toggleRow(ctx, store, "anti_recall", "聊天防撤回", "对方撤回后消息仍保留在本地会话里", null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "spark_enabled", "自动续火花",
                    "打开后每天给「有火花、但今天还没互动」的会话自动发一条消息（群火花默认也续，可在设置里关），每会话每天最多一条；点进设置改文案",
                    () -> sparkDialog(ctx, store)));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "立即续火花",
                    "马上检查所有带火花的会话，给今天还没互动的发一条（手动触发，不受开关影响）",
                    () -> runSparkNow(ctx)));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "dice_value", "自定义骰子", "发骰子时固定点数，0 为关闭", () -> diceDialog(ctx, store)));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "sticker_save", "会话表情包保存", "长按聊天里的表情 / 表情包，菜单里出现「保存表情」，可存到相册", null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "voice_save", "会话语音保存", "长按聊天里的语音，可保存为音频文件到 Music/DouDi", null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "comment_voice_save", "评论语音保存", "长按评论区里的语音评论，面板里会出现「保存语音」", null));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "已保存的会话语音", "试听聊天里保存过的语音，并查看存放路径", () -> voiceLibraryDialog(ctx, store, "chat", "已保存的会话语音")));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "已保存的评论语音", "试听评论区保存过的语音，并查看存放路径", () -> voiceLibraryDialog(ctx, store, "comment", "已保存的评论语音")));
        } else if (CAT_COIN_TASK.equals(category)) {
            card.addView(toggleRow(ctx, store, "coin_task", "自动领取金币", "打开金币任务页时，自动点签到 / 开宝箱 / 领取", null));
            card.addView(divider(ctx));
            // 今日任务完成情况。数据来自最近一次进任务页时的快照（CoinTaskHook 采集），
            // 按天失效 —— 昨天的状态摆到今天会误导人。
            // 第一列是采集时的任务关键词（必须和 CoinTaskHook.MONITOR_TASKS 对上），
            // 第二列是面板上显示的名字。顺序按用户要求的排列。
            // 第三列 "1" 表示这项还在开发、采不到状态：整行置灰，点了只提示。
            String[][] tasks = {
                    {"签到", "签到", "1"},
                    {"预约", "预约领金币", "1"},
                    {"吃饭", "吃饭打卡", "1"},
                    {"领金币", "天天领金币", "0"},
                    {"免单", "天天免单", "0"},
            };
            for (int i = 0; i < tasks.length; i++) {
                boolean ready = "1".equals(tasks[i][2]);
                card.addView(coinStatusRow(ctx, tasks[i][1],
                        ready ? Config.coinTaskDone(tasks[i][0]) : null, ready));
                if (i < tasks.length - 1) {
                    card.addView(divider(ctx));
                }
            }
        } else if (CAT_FATFISH.equals(category)) {
            if (Config.groupReplyFixing()) {
                // 维护期间：不给开关，点了就提示，避免有人打开后又被卡住返回
                card.addView(navRow(ctx, "会话大肥鱼", "作者正在修复中 · 暂时停用",
                        () -> fixingTip(ctx)));
            } else {
                card.addView(toggleRow(ctx, store, "fatfish_group_reply", "会话大肥鱼",
                        Config.fatFishGroupReply()
                                ? (Config.fatFishReplyAll() ? "已开启 · 所有群都会接话" : "已开启 · 只在按群开关里勾过的群接话")
                                : "关闭 · 打开后它才会在群里接话",
                        null));
            }
            card.addView(divider(ctx));
            // 2026-12-03 按需求隐藏「全部群都接」和「消息页巡逻（多群）」两行。
            // 功能代码本身保留（Config 里两个键还在，默认值不变），只是面板上不再露出来；
            // 要恢复的话把下面这段注释打开即可。
            //
            // card.addView(toggleRow(ctx, store, "fatfish_all", "全部群都接", ...
            // card.addView(toggleRow(ctx, store, "session_patrol", "消息页巡逻（多群）", ...
            card.addView(toggleRow(ctx, store, "auto_flow", "大肥鱼自动刷", "开启后大肥鱼自动刷视频，自动点赞，自动评论", () -> flowDialog(ctx, store)));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "fatfish_like", "自动点赞", "设置自动点赞参数", () -> likeSettingsDialog(ctx, store)));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "fatfish_comment", "自动评论", "设置自动评论参数", () -> commentSettingsDialog(ctx, store)));
            if (DouDiModule.isLite()) {
                card.addView(divider(ctx));
                card.addView(toggleRow(ctx, store, "ad_task", "自动看广告", "每轮 " + Config.flowAds() + " 个 · 刷视频间隙进「赚钱」页看，播完自动回来", () -> adsDialog(ctx, store)));
            }
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "人设", "点这一行换人设 · 当前 " + Config.personaName(), () -> personaPicker(ctx, store, () -> showCategoryDetail(ctx, store, host, inHost, CAT_FATFISH))));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "api", aiSummary(store) + " · 点此配置", () -> showAiPage(ctx, store, host, () -> showCategoryDetail(ctx, store, host, inHost, CAT_FATFISH))));
        } else if (CAT_PAY.equals(category)) {
            card.addView(balanceRow(ctx, store));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "auto_grab", "自动抢红包", "总开关：会话里出现红包消息就自动拆开", () -> redPacketDialog(ctx, store)));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "grab_private", "私聊红包", "好友私聊里收到的红包自动领取", null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "grab_group", "群聊红包", "群聊里别人发的红包自动领取（自己发的会跳过）", null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "auto_transfer", "自动接收转账", "私信收到转账后自动确认收款，金额计入统计", null));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "红包金额统计", moneySummary(), () -> moneyDialog(ctx)));
        } else if (CAT_VIDEO.equals(category)) {
            card.addView(toggleRow(ctx, store, "auto_scroll", "自动刷视频", "", () -> scrollSecondsDialog(ctx, store)));
            // 「节奏设置」这一行删了：点「自动刷视频」这一行本身就进同一个设置面板，
            // 两个入口通向一个窗口，纯属多一层。
            card.addView(divider(ctx));
            card.addView(navRow(ctx, CAT_FILTER, "跳过广告 / 图文 / 直播，可加关键词、作者、低赞条件", () -> showCategoryDetail(ctx, store, host, inHost, CAT_FILTER)));
            card.addView(divider(ctx));
            // 短剧去广告：和信息流那套「识别到就划走」不是一条路 —— 短剧贴片是播放器里的
            // 广告位，没有条目可划，只能在广告位开关那一层关掉。文案里把这点说清楚，
            // 免得用户以为它和「内容过滤」里的跳过广告是同一个开关。
            card.addView(toggleRow(ctx, store, Config.KEY_SKIP_DRAMA_AD, "短剧去广告",
                    "短剧播放页自动跳过前贴 / 中插广告；「看广告解锁」秒过，奖励照发",
                    null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "immersive", "沉浸播放（隐藏界面）",
                    "播放页自动隐藏顶部分类栏、底部导航和系统状态栏，上滑可临时唤出", null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "show_pubinfo", "发布时间 / 发布地",
                    "播放页左上角浮层显示作品发布时间与 POI 地点", null));
            card.addView(toggleRow(ctx, store, Config.KEY_SAVE_NO_WATERMARK, "无水印保存视频",
                    Config.saveNoWatermark()
                            ? "已开启 · 分享面板点「保存本地」存的就是无水印版"
                            : "开启后，分享面板点「保存本地」存下来就是无水印版",
                    null));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, "comment_image_save", "无水印保存评论区图片", "开着时，评论区长按「保存图片」存下来的是无水印原图", null));
            // 2026-12-06：广告模式 / 0.01 广告记录下线。
            // 这两项依赖服务端竞价，客户端只能「喂信号」，实际收益不可控，
            // 长期挂着还容易被判定异常。入口和 hook 一起停掉，代码留在原处备查。
        } else         if (CAT_THEME.equals(category)) {
            final Runnable refresh = () -> new Handler(Looper.getMainLooper()).postDelayed(
                    () -> showCategoryDetail(ctx, store, host, inHost, CAT_THEME), 200L);
            card.addView(toggleRow(ctx, store, Config.KEY_DY_THEME_ON, "抖音主题",
                    "开启后给抖音界面换肤：底栏圆角玻璃 + 品牌红换主题色；关掉立即恢复原样",
                    null, refresh));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "主题配色", dyThemeSummary(store) + " · 点这一行换一套", () -> dyThemePresetDialog(ctx, store, refresh)));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, Config.KEY_DY_THEME_BAR, "底栏换肤",
                    "底部导航栏换成圆角主题底，选中项的图标和文字用主题色", null, refresh));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, Config.KEY_DY_THEME_GLASS, "底栏毛玻璃",
                    "底栏半透明，隐约透出后面的画面（只调透明度，不做实时模糊、不额外耗电）", null, refresh));
            card.addView(divider(ctx));
            card.addView(toggleRow(ctx, store, Config.KEY_DY_THEME_TINT, "界面强调色",
                    "首页顶部标签等品牌红文字统一换成主题色", null, refresh));
            card.addView(divider(ctx));
            card.addView(dyThemePreview(ctx, store));
            card.addView(divider(ctx));
            TextView themeTip = new TextView(ctx);
            themeTip.setText("生效范围：抖音主界面（底部导航可见的页面）。改动 1 秒内同步，无需重启抖音；关掉总开关按原样恢复。");
            themeTip.setTextSize(2, 11.5f);
            themeTip.setTextColor(SUB);
            themeTip.setLineSpacing(dp(ctx, 2.0f), 1.0f);
            themeTip.setPadding(dp(ctx, 2.0f), dp(ctx, 10.0f), dp(ctx, 2.0f), dp(ctx, 8.0f));
            card.addView(themeTip);
        } else         if (CAT_OTHER.equals(category)) {
            final Runnable refresh = () -> new Handler(Looper.getMainLooper()).postDelayed(
                    () -> showCategoryDetail(ctx, store, host, inHost, CAT_OTHER), 200L);
            // 虚拟定位（位置定位）：改的是宿主定位模块吐出来的坐标与所在城市，
            // 和下面走 VPN 出口 IP 的「IP 属地定位」不是同一条链路。
            boolean fakeOn = store.getBoolean(Config.KEY_FAKE_LOC_ON, false);
            card.addView(toggleRow(ctx, store, Config.KEY_FAKE_LOC_ON, "虚拟定位",
                    (fakeOn ? "已开启 · 当前定位：" : "开启后把抖音定位改到所选地址 · 当前：")
                            + fakeLocSummary(store),
                    null, refresh));
            card.addView(divider(ctx));
            card.addView(navRow(ctx, "地图选点",
                    fakeLocSummary(store) + " · 点这一行打开高德地图，拖动图钉对准位置保存",
                    () -> fakeLocPicker(ctx, store, refresh)));
            card.addView(divider(ctx));
            // IP 属地定位：VPN 授权与 VpnService 都必须由模块 App 自己发起，
            // 这里只做入口，点开跳到模块 App 的 VpnActivity（选省份/节点、连接、出口自检都在那边）。
            boolean ipVip = VipManager.isVip(ctx);
            card.addView(navRow(ctx, "IP 属地定位",
                    ipVip ? "修改抖音 IP 属地（VPN 出口，选省份/节点）" : "捐赠开启全部功能后可用",
                    () -> {
                        if (!VipManager.isVip(ctx)) {
                            Toast.makeText(ctx,
                                    "未捐赠用户不能使用 IP 属地定位，请先捐赠开启全部功能",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        openVpnActivity(ctx);
                    }));
            card.addView(divider(ctx));
            // 红果去广告：抖音系也显示这一项（不显示开关/按钮，点了没反应），只有红果宿主里给开关。
            if (DouDiModule.isHongguo()) {
                card.addView(toggleRow(ctx, store, "hg_adblock", "红果去广告",
                        "关闭红果短剧的中插、暂停、片尾与推荐流广告，并拦掉广告落地页", null));
            } else {
                card.addView(staticFeatureRow(ctx, "红果去广告",
                        "关闭红果短剧的中插、暂停、片尾与推荐流广告（仅红果 App 生效）"));
            }
        }
        addTo(list, (View)card);
        host.addView(wrapScroll(ctx, (View)list));
    }

    /** 打开模块 App 的 IP 属地定位页；宿主包名一并带过去，VPN 只接管这个包。 */
    private static void openVpnActivity(Context ctx) {
        try {
            // 以前直接从宿主进程 startActivity 跳 VpnActivity，抖音会先弹一道
            // 「风险提示 · 您即将前往第三方应用…返回(2s)」倒计时，用户不想要。
            // 改成先构造 PendingIntent 再由系统发送：绕开抖音自己那层跳转拦截，
            // 也不会让模块 App 从后台被拉起（ColorOS 会拦跨应用启动组件）。
            String hostPkg = ctx.getPackageName();
            Intent i = new Intent();
            i.setClassName(MODULE_PACKAGE, "com.doudi.module.ui.VpnActivity");
            i.putExtra("host_pkg", hostPkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    ctx, 1001, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | android.app.PendingIntent.FLAG_IMMUTABLE);
            pi.send();
            Logs.add("IP 属地定位：已发送 PendingIntent 拉起 VpnActivity host=" + hostPkg);
        } catch (Throwable t) {
            Logs.error("IP 属地定位：打不开 VpnActivity " + t);
            try {
                android.widget.Toast.makeText(ctx,
                        "打不开 IP 属地定位页：" + t.getClass().getSimpleName(),
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------
    // 虚拟定位（位置定位）：选择地址 / 手动经纬度
    // ------------------------------------------------------------------

    private static String fakeLocSummary(Store store) {
        double fallbackLat = 39.904200;
        double fallbackLng = 116.407400;
        String latRaw = store.getString(Config.KEY_FAKE_LOC_LAT, null);
        String lngRaw = store.getString(Config.KEY_FAKE_LOC_LNG, null);
        boolean neverSet = trimToEmpty(latRaw).isEmpty() && trimToEmpty(lngRaw).isEmpty();
        String lat = coordText(latRaw, fallbackLat, 90.0);
        String lng = coordText(lngRaw, fallbackLng, 180.0);
        String province = trimToEmpty(store.getString(Config.KEY_FAKE_LOC_PROVINCE, ""));
        String city = trimToEmpty(store.getString(Config.KEY_FAKE_LOC_CITY, ""));
        String district = trimToEmpty(store.getString(Config.KEY_FAKE_LOC_DISTRICT, ""));
        String name = trimToEmpty(store.getString(Config.KEY_FAKE_LOC_NAME, ""));
        if (neverSet && joinPlace(province, city, district).isEmpty() && name.isEmpty()) {
            // 还没配置过：默认北京市，避免显示成一片空白的「手动坐标」
            province = Config.DEFAULT_FAKE_LOC_PROVINCE;
            city = Config.DEFAULT_FAKE_LOC_CITY;
            name = Config.DEFAULT_FAKE_LOC_NAME;
        }
        String addr = joinPlace(province, city, district);
        if (addr.isEmpty()) {
            addr = name;
        }
        if (addr.isEmpty()) {
            addr = "手动坐标";
        }
        return addr + "（" + lat + ", " + lng + "）";
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    /** 省市区拼接去重：北京市 + 北京市 + 东城区 → 北京市东城区。 */
    private static String joinPlace(String province, String city, String district) {
        StringBuilder sb = new StringBuilder();
        appendPlace(sb, province);
        appendPlace(sb, city);
        appendPlace(sb, district);
        return sb.toString();
    }

    private static void appendPlace(StringBuilder sb, String part) {
        if (part == null || part.isEmpty()) {
            return;
        }
        String cur = sb.toString();
        if (cur.isEmpty()) {
            sb.append(part);
        } else if (cur.contains(part) || part.contains(cur)) {
            if (part.length() > cur.length()) {
                sb.setLength(0);
                sb.append(part);
            }
        } else {
            sb.append(part);
        }
    }

    private static String coordText(String raw, double def, double limit) {
        double value = parseCoord(raw, def);
        if (value > limit || value < -limit) {
            value = def;
        }
        return String.format(java.util.Locale.US, "%.6f", value);
    }

    private static double parseCoord(String raw, double def) {
        try {
            double v = Double.parseDouble(raw == null ? "" : raw.trim());
            if (Double.isNaN(v) || Double.isInfinite(v)) {
                return def;
            }
            return v;
        } catch (Throwable t) {
            return def;
        }
    }

    private static double clampCoord(double value, double limit) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 0.0;
        }
        if (value > limit) {
            return limit;
        }
        if (value < -limit) {
            return -limit;
        }
        return value;
    }

    /** WebView 地图 → Java 的中心点回调。 */
    private interface CenterListener {
        void onCenter(double lat, double lng);
    }

    /** 给 WebView 注入的 JS 桥：地图拖动/缩放结束后把新中心点报上来。 */
    private static final class MapBridge {
        private final CenterListener listener;

        MapBridge(CenterListener listener) {
            this.listener = listener;
        }

        @android.webkit.JavascriptInterface
        public void onCenter(double lat, double lng) {
            if (listener != null) {
                try {
                    listener.onCenter(lat, lng);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void fakeLocPicker(Context ctx, Store store, Runnable refresh) {
        final double[] current = {
                parseCoord(store.getString(Config.KEY_FAKE_LOC_LAT, null), 39.904200),
                parseCoord(store.getString(Config.KEY_FAKE_LOC_LNG, null), 116.407400),
        };
        current[0] = clampCoord(current[0], 90.0);
        current[1] = clampCoord(current[1], 180.0);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(1);
        card.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius((float)dp(ctx, 24.0f));
        bg.setStroke(Math.max(1, dp(ctx, 0.5f)), STROKE);
        card.setBackground((Drawable)bg);

        TextView title = new TextView(ctx);
        title.setText((CharSequence)"虚拟定位 · 高德地图选点");
        title.setTextSize(2, 19.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        title.setPadding(dp(ctx, 22.0f), 0, dp(ctx, 22.0f), 0);
        card.addView((View)title);

        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"拖动地图，让图钉尖端对准要定位的位置，点「保存定位」即可生效");
        tip.setTextSize(2, 12.0f);
        tip.setTextColor(SUB);
        tip.setPadding(dp(ctx, 22.0f), dp(ctx, 6.0f), dp(ctx, 22.0f), dp(ctx, 10.0f));
        card.addView((View)tip);

        FrameLayout mapBox = new FrameLayout(ctx);
        int mapHeight = Math.min(dp(ctx, 430.0f),
                (int)(ctx.getResources().getDisplayMetrics().heightPixels * 0.46f));
        LinearLayout.LayoutParams mapLp = new LinearLayout.LayoutParams(-1, mapHeight);
        mapLp.leftMargin = dp(ctx, 12.0f);
        mapLp.rightMargin = dp(ctx, 12.0f);

        final android.webkit.WebView web = new android.webkit.WebView(ctx);
        // 地图底色：瓦片没加载出来时也像一张浅色底图，不会是一块白板
        web.setBackgroundColor(-986897);
        android.webkit.WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setWebViewClient(new android.webkit.WebViewClient());
        mapBox.addView((View)web, new FrameLayout.LayoutParams(-1, -1));
        card.addView((View)mapBox, (ViewGroup.LayoutParams)mapLp);

        final TextView status = new TextView(ctx);
        status.setTextSize(2, 12.0f);
        status.setTextColor(SUB);
        status.setLineSpacing(dp(ctx, 2.0f), 1.0f);
        status.setPadding(dp(ctx, 22.0f), dp(ctx, 10.0f), dp(ctx, 22.0f), 0);
        card.addView((View)status);

        final Handler mainHandler = new Handler(Looper.getMainLooper());
        final Runnable[] updateStatus = new Runnable[1];
        updateStatus[0] = () -> {
            com.doudi.module.util.Places.Near near =
                    com.doudi.module.util.Places.nearest(ctx, current[0], current[1]);
            status.setText((CharSequence)("当前位置：" + com.doudi.module.util.Places.describe(near)
                    + "（" + String.format(java.util.Locale.US, "%.6f, %.6f", current[0], current[1]) + "）"));
        };

        web.addJavascriptInterface(new MapBridge((lat, lng) -> {
            if (lat < -85.0 || lat > 85.0 || lng < -180.0 || lng > 180.0) {
                return;
            }
            mainHandler.post(() -> {
                current[0] = lat;
                current[1] = lng;
                updateStatus[0].run();
            });
        }), "DoudiMap");

        web.loadDataWithBaseURL("https://doudi.local/",
                buildMapHtml(current[0], current[1], 15), "text/html", "utf-8", null);
        updateStatus[0].run();

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(0);
        actions.setPadding(dp(ctx, 17.0f), 0, dp(ctx, 17.0f), 0);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = dp(ctx, 14.0f);
        card.addView((View)actions, (ViewGroup.LayoutParams)actionsLp);

        final Dialog dialog = new Dialog(ctx, 0x1030130);
        TextView cancel = sheetButton(ctx, "取消", false);
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView((View)cancel, (ViewGroup.LayoutParams)sheetButtonParams(ctx));

        TextView save = sheetButton(ctx, "保存定位", true);
        save.setOnClickListener(v -> {
            double lat = current[0];
            double lng = current[1];
            com.doudi.module.util.Places.Near near =
                    com.doudi.module.util.Places.nearest(ctx, lat, lng);
            String province = "";
            String city = "";
            String district = "";
            String name = "";
            if (near != null && near.km <= 120.0) {
                province = near.place.province;
                city = near.place.city;
                district = near.place.district;
                name = near.place.district.isEmpty() ? near.place.name : near.place.district;
            }
            String latStr = String.format(java.util.Locale.US, "%.6f", lat);
            String lngStr = String.format(java.util.Locale.US, "%.6f", lng);
            store.putString(Config.KEY_FAKE_LOC_LAT, latStr);
            store.putString(Config.KEY_FAKE_LOC_LNG, lngStr);
            store.putString(Config.KEY_FAKE_LOC_PROVINCE, province);
            store.putString(Config.KEY_FAKE_LOC_CITY, city);
            store.putString(Config.KEY_FAKE_LOC_DISTRICT, district);
            store.putString(Config.KEY_FAKE_LOC_NAME, name);
            store.putBoolean(Config.KEY_FAKE_LOC_ON, true);
            String addr = com.doudi.module.util.Places.describe(near);
            Logs.add("虚拟定位：地图选点 " + addr + " lat=" + latStr + " lng=" + lngStr + " 开关=开");
            Toast.makeText(ctx, "已保存定位：" + addr + "（" + latStr + ", " + lngStr + "）",
                    Toast.LENGTH_SHORT).show();
            dialog.dismiss();
            if (refresh != null) {
                refresh.run();
            }
        });
        actions.addView((View)save, (ViewGroup.LayoutParams)sheetButtonParams(ctx));

        dialog.setOnDismissListener(d -> {
            try {
                web.removeJavascriptInterface("DoudiMap");
                web.loadUrl("about:blank");
                web.destroy();
            } catch (Throwable ignored) {
            }
        });
        dialog.setContentView((View)card);
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable((Drawable)new ColorDrawable(0));
            window.setLayout((int)((float)ctx.getResources().getDisplayMetrics().widthPixels * 0.92f), -2);
        }
    }

    /** 高德底图选点页（离线 HTML：只用高德瓦片 + 自绘拖动/缩放，不依赖任何在线脚本）。 */
    private static String buildMapHtml(double lat, double lng, int zoom) {
        String html = """
<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<style>
html,body{margin:0;padding:0;height:100%;overflow:hidden;background:#f0ede6;}
#map{position:absolute;left:0;top:0;right:0;bottom:0;overflow:hidden;touch-action:none;cursor:grab;}
.tile{position:absolute;width:256px;height:256px;user-select:none;-webkit-user-drag:none;pointer-events:none;}
#pin{position:absolute;left:50%;top:50%;width:38px;height:50px;margin-left:-19px;margin-top:-50px;pointer-events:none;z-index:5;}
#pin svg{filter:drop-shadow(0 2px 3px rgba(0,0,0,.35));}
#zoom{position:absolute;right:12px;bottom:14px;z-index:6;display:flex;flex-direction:column;}
#zoom button{width:40px;height:40px;margin-top:8px;border:none;border-radius:10px;background:#fff;color:#222;font-size:22px;line-height:40px;padding:0;box-shadow:0 2px 6px rgba(0,0,0,.25);}
#loading{position:absolute;left:50%;top:10px;transform:translateX(-50%);z-index:7;background:rgba(0,0,0,.65);color:#fff;font-size:12px;padding:4px 12px;border-radius:12px;}
</style>
</head>
<body>
<div id="map"><div id="tiles"></div></div>
<div id="pin"><svg viewBox="0 0 38 50" width="38" height="50"><path d="M19 2C10.2 2 3 9.1 3 17.8c0 11.2 14.1 27.2 15.3 28.7.4.5 1 .5 1.4 0C20.9 45 35 29 35 17.8 35 9.1 27.8 2 19 2z" fill="#FE2C55"/><circle cx="19" cy="18" r="6.6" fill="#fff"/></svg></div>
<div id="zoom"><button id="zin">＋</button><button id="zout">－</button></div>
<div id="loading">地图加载中…</div>
<script>
var TILE=256,MINZ=4,MAXZ=18;
var zoom=__ZOOM__;
var center={lat:__LAT__,lng:__LNG__};
var tiles=document.getElementById('tiles');
var mapEl=document.getElementById('map');
var loadingEl=document.getElementById('loading');
var pool={},pointers={},dragging=false,lastX=0,lastY=0,pinchDist=0,notifyTimer=null;
function worldSize(z){return TILE*Math.pow(2,z);}
function lngToX(lng,z){return (lng+180)/360*worldSize(z);}
function latToY(lat,z){var s=Math.sin(lat*Math.PI/180);s=Math.max(-0.9999,Math.min(0.9999,s));return (0.5-Math.log((1+s)/(1-s))/(4*Math.PI))*worldSize(z);}
function xToLng(x,z){return x/worldSize(z)*360-180;}
function yToLat(y,z){var n=Math.PI-2*Math.PI*y/worldSize(z);return 180/Math.PI*Math.atan(0.5*(Math.exp(n)-Math.exp(-n)));}
function centerPx(){return {x:lngToX(center.lng,zoom),y:latToY(center.lat,zoom)};}
function render(){
  var w=mapEl.clientWidth,h=mapEl.clientHeight;
  if(w<10||h<10)return;
  var c=centerPx();
  var left=c.x-w/2,top=c.y-h/2;
  var n=Math.pow(2,zoom);
  var x0=Math.floor(left/TILE),x1=Math.floor((left+w)/TILE);
  var y0=Math.floor(top/TILE),y1=Math.floor((top+h)/TILE);
  var seen={};
  for(var ty=y0;ty<=y1;ty++){
    if(ty<0||ty>=n)continue;
    for(var tx=x0;tx<=x1;tx++){
      var wrap=((tx%n)+n)%n;
      var k=zoom+'_'+wrap+'_'+ty;
      seen[k]=1;
      var img=pool[k];
      if(!img){
        img=document.createElement('img');
        img.className='tile';
        img.draggable=false;
        img.onload=function(){loadingEl.style.display='none';};
        img.onerror=function(){loadingEl.style.display='none';this.style.visibility='hidden';};
        img.src='https://webrd0'+(Math.abs(tx+ty)%4+1)+'.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x='+tx+'&y='+ty+'&z='+zoom;
        pool[k]=img;
        tiles.appendChild(img);
      }
      img.style.left=(tx*TILE-left)+'px';
      img.style.top=(ty*TILE-top)+'px';
    }
  }
  for(var key in pool){
    if(!seen[key]){
      var el=pool[key];
      if(el.parentNode)el.parentNode.removeChild(el);
      delete pool[key];
    }
  }
}
function clampCenter(){
  if(center.lat>85)center.lat=85;
  if(center.lat<-85)center.lat=-85;
  while(center.lng>180)center.lng-=360;
  while(center.lng<-180)center.lng+=360;
}
function panBy(dx,dy){
  var c=centerPx();
  center.lng=xToLng(c.x+dx,zoom);
  center.lat=yToLat(c.y+dy,zoom);
  clampCenter();
  render();
}
function zoomBy(delta){
  var z=Math.max(MINZ,Math.min(MAXZ,zoom+delta));
  if(z===zoom)return;
  zoom=z;
  render();
  notifySoon();
}
function notify(){
  if(window.DoudiMap&&DoudiMap.onCenter){try{DoudiMap.onCenter(center.lat,center.lng);}catch(e){}}
}
function notifySoon(){
  if(notifyTimer)clearTimeout(notifyTimer);
  notifyTimer=setTimeout(notify,120);
}
function pointerList(){var a=[];for(var id in pointers){a.push(pointers[id]);}return a;}
mapEl.addEventListener('pointerdown',function(e){
  pointers[e.pointerId]={x:e.clientX,y:e.clientY};
  if(pointerList().length===1){dragging=true;lastX=e.clientX;lastY=e.clientY;pinchDist=0;}
  try{mapEl.setPointerCapture(e.pointerId);}catch(err){}
  e.preventDefault();
});
mapEl.addEventListener('pointermove',function(e){
  var p=pointers[e.pointerId];
  if(!p)return;
  p.x=e.clientX;p.y=e.clientY;
  var list=pointerList();
  if(list.length>=2){
    dragging=false;
    var dx=list[0].x-list[1].x,dy=list[0].y-list[1].y;
    var d=Math.sqrt(dx*dx+dy*dy);
    if(pinchDist>0){
      if(d>pinchDist*1.22){pinchDist=d;zoomBy(1);}
      else if(d<pinchDist*0.82){pinchDist=d;zoomBy(-1);}
    }else{pinchDist=d;}
    return;
  }
  if(!dragging)return;
  var mx=e.clientX-lastX,my=e.clientY-lastY;
  lastX=e.clientX;lastY=e.clientY;
  if(mx!==0||my!==0){panBy(-mx,-my);notifySoon();}
});
function pointerEnd(e){
  delete pointers[e.pointerId];
  var list=pointerList();
  if(list.length===0){dragging=false;pinchDist=0;notify();}
  else if(list.length===1){dragging=true;lastX=list[0].x;lastY=list[0].y;pinchDist=0;}
}
mapEl.addEventListener('pointerup',pointerEnd);
mapEl.addEventListener('pointercancel',pointerEnd);
mapEl.addEventListener('pointerleave',function(e){if(pointers[e.pointerId]&&e.pointerType==='mouse')pointerEnd(e);});
mapEl.addEventListener('wheel',function(e){
  e.preventDefault();
  zoomBy(e.deltaY<0?1:-1);
},{passive:false});
document.getElementById('zin').addEventListener('click',function(e){e.stopPropagation();zoomBy(1);});
document.getElementById('zout').addEventListener('click',function(e){e.stopPropagation();zoomBy(-1);});
window.addEventListener('resize',function(){render();});
setTimeout(function(){render();notify();},50);
setTimeout(function(){loadingEl.style.display='none';},4000);
</script>
</body>
</html>
""";
        return html.replace("__LAT__", String.format(java.util.Locale.US, "%.6f", lat))
                .replace("__LNG__", String.format(java.util.Locale.US, "%.6f", lng))
                .replace("__ZOOM__", String.valueOf(zoom));
    }

    private static View toggleRow(Context ctx, Store store, String key, String title, String desc, Runnable gearAction) {
        return toggleRow(ctx, store, key, title, desc, gearAction, null);
    }

    /**
     * 带「拨完回调」的开关行。
     *
     * <p>为什么需要：跟随人设一打开，下面那堆概率/时长就没意义了，必须当场隐藏。
     * 光靠重进弹窗刷新太蠢，用户会以为按钮没反应。
     */
    private static View toggleRow(Context ctx, Store store, String key, String title, String desc,
                                  Runnable gearAction, Runnable onToggle) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));
        int icon = iconFor(title);
        if (icon >= 0) {
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 20.0f), dp(ctx, 20.0f));
            iconLp.rightMargin = dp(ctx, 14.0f);
            row.addView(iconView(ctx, icon), (ViewGroup.LayoutParams)iconLp);
        }
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(0);
        titleRow.setGravity(16);
        TextView name = new TextView(ctx);
        name.setText((CharSequence)title);
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        titleRow.addView((View)name);
        if (gearAction != null) {
            TextView gear = new TextView(ctx);
            gear.setText((CharSequence)"⚙");
            gear.setTextSize(2, 18.0f);
            gear.setTextColor(SUB);
            gear.setPadding(dp(ctx, 8.0f), 0, dp(ctx, 4.0f), 0);
            gear.setOnClickListener(v -> gearAction.run());
            titleRow.addView((View)gear);
            row.setClickable(true);
            row.setOnClickListener(v -> gearAction.run());
        }
        text.addView((View)titleRow);
        if (desc != null && !desc.isEmpty()) {
            TextView sub = new TextView(ctx);
            sub.setText((CharSequence)desc);
            sub.setTextSize(2, 12.0f);
            sub.setTextColor(SUB);
            sub.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
            sub.setPadding(0, dp(ctx, 3.0f), 0, 0);
            text.addView((View)sub);
        }
        row.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        boolean defaultOn = key.equals("bg_watch") || key.equals("hg_adblock")
                || key.equals(Config.KEY_DY_THEME_BAR)
                || key.equals(Config.KEY_DY_THEME_GLASS)
                || key.equals(Config.KEY_DY_THEME_TINT);
        boolean checked = key.equals("dice_value") ? store.getInt(key, 0) >= 1
                : store.getBoolean(key, defaultOn);
        SwitchView toggle = new SwitchView(ctx, checked);
        toggle.setOnChange(() -> {
            boolean isChecked = toggle.isChecked();
            if (key.equals("dice_value")) {
                store.putInt(key, isChecked ? 6 : 0);
                Logs.add("功能 " + title + " = " + (isChecked ? "6" : "关闭"));
            } else if (key.equals("debug_log")) {
                store.putBoolean(key, isChecked);
                Logs.setVerbose(isChecked);
                Logs.add("黑白调试 = " + (isChecked ? "开" : "关"));
            } else {
                store.putBoolean(key, isChecked);
                Logs.add("功能 " + title + " = " + (isChecked ? "开" : "关"));
                if (key.equals("auto_flow")) {
                    Runnable refresh;
                    if (isChecked) {
                        store.putBoolean("fatfish_like", true);
                        store.putBoolean("fatfish_comment", true);
                        Logs.add("大肥鱼自动刷：已同时打开自动点赞 / 自动评论");
                        // 面板是悬浮窗，不会触发 Activity.onResume，
                        // 所以必须主动把循环拉起来，否则用户拨了开关什么都不动。
                        com.doudi.module.hook.FatFishHook.kick();
                        if (!Config.aiReady()) {
                            Toast.makeText(ctx, "还没配接口：只会按本地随机节奏刷，不会评论",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                    if ((refresh = sDetailRefresh) != null) {
                        new Handler(Looper.getMainLooper()).postDelayed(refresh, 220L);
                    }
                }
                if (key.equals("anti_recall") && !isChecked) {
                    RecallBadge.clearAll();
                }
                if (key.equals("session_patrol")) {
                    if (isChecked) {
                        // 巡逻要跑起来，总开关也得开着，否则扫到未读也不会回。
                        store.putBoolean("fatfish_group_reply", true);
                        com.doudi.module.hook.SessionPatrol.start();
                        Toast.makeText(ctx, "已开启消息页巡逻：停在消息页就行", Toast.LENGTH_SHORT).show();
                    } else {
                        com.doudi.module.hook.SessionPatrol.stop();
                    }
                }
                if (key.equals("fatfish_group_reply") && isChecked) {
                    // 白名单空的时候**不要**偷偷切成「全部群都接」。
                    // 以前就是这么干的，后果是：用户以为只开了两个群，
                    // 实际所有群都亮着开关、AI 在几十个群里说话；
                    // 他再去点想开的那两个，反而把它们关进了 deny。
                    // 现在只提示，选哪几个群由用户自己在「按群开关」里勾。
                    if (Config.fatFishSessionAllow().isEmpty() && !Config.fatFishReplyAll()) {
                        Toast.makeText(ctx, "还没选群：点下面的「按群开关」勾选要接话的群",
                                Toast.LENGTH_LONG).show();
                    }
                    Runnable refreshGroup = sDetailRefresh;
                    if (refreshGroup != null) {
                        new Handler(Looper.getMainLooper()).postDelayed(refreshGroup, 220L);
                    }
                }
                // 大肥鱼有两种模式，靠「跟随人设」这个开关分：
                //
                //   设置模式（跟随人设关）：按面板设置跑 —— 刷 60 分钟就 60 分钟，
                //       概率、停留时长、评论上限全按你填的来。打开「自动刷」时
                //       自动点赞 / 自动评论一起打开，这是原来那套。
                //   跟随人设模式（跟随人设开）：不看概率、不看时段，全部由 AI 按性格决定。
                //
                // 两个模式互斥：开跟随人设就是把另外三个一起拉起来；一旦去拨
                // 自动刷，就说明想按设置跑，跟随人设自动关掉。
                if (key.equals("follow_persona")) {
                    if (isChecked) {
                        store.putBoolean("auto_flow", true);
                        store.putBoolean("fatfish_like", true);
                        store.putBoolean("fatfish_comment", true);
                        applyFollowPreset(store);
                        com.doudi.module.hook.FatFishHook.kick();
                        Logs.add("跟随人设模式：不看设置，全部由性格决定（自动刷/点赞/评论 已同步打开）");
                        Toast.makeText(ctx, "已切到跟随人设模式：赞不赞、接不接、看多久都由它自己定",
                                Toast.LENGTH_SHORT).show();
                    } else {
                        Logs.add("跟随人设模式：已关，回到按设置跑");
                    }
                    Runnable sync1 = sDetailRefresh;
                    if (sync1 != null) {
                        new Handler(Looper.getMainLooper()).postDelayed(sync1, 220L);
                    }
                } else if (key.equals("auto_flow")) {
                    if (isChecked) {
                        // 设置模式：点赞 / 评论跟着自动刷一起打开
                        store.putBoolean("fatfish_like", true);
                        store.putBoolean("fatfish_comment", true);
                        store.putBoolean("follow_persona", false);
                        com.doudi.module.hook.FatFishHook.kick();
                        Logs.add("设置模式：自动刷已开（点赞 / 评论同步打开，跟随人设已关）");
                    } else {
                        store.putBoolean("follow_persona", false);
                        com.doudi.module.hook.FatFishHook.stop();
                    }
                    Runnable sync2 = sDetailRefresh;
                    if (sync2 != null) {
                        new Handler(Looper.getMainLooper()).postDelayed(sync2, 220L);
                    }
                }
                if (onToggle != null) {
                    onToggle.run();
                }
            }
        });
        row.addView((View)toggle, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(dp(ctx, 46.0f), dp(ctx, 28.0f)));
        return row;
    }

    /**
     * 和开关行长得一样、但右侧没有开关的静态行。
     *
     * <p>用在「红果去广告」：抖音系也能看到这个功能，但它只在红果宿主里生效，
     * 所以不给启动按钮，避免误点开关以为能在抖音里去红果的广告。
     */
    private static View staticFeatureRow(Context ctx, String title, String desc) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));
        int icon = iconFor(title);
        if (icon >= 0) {
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 20.0f), dp(ctx, 20.0f));
            iconLp.rightMargin = dp(ctx, 14.0f);
            row.addView(iconView(ctx, icon), (ViewGroup.LayoutParams)iconLp);
        }
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        TextView name = new TextView(ctx);
        name.setText((CharSequence)title);
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        text.addView((View)name);
        if (desc != null && !desc.isEmpty()) {
            TextView sub = new TextView(ctx);
            sub.setText((CharSequence)desc);
            sub.setTextSize(2, 12.0f);
            sub.setTextColor(SUB);
            sub.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
            sub.setPadding(0, dp(ctx, 3.0f), 0, 0);
            text.addView((View)sub);
        }
        row.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        return row;
    }

    /**
     * 任务状态行：左边任务名，右边打 √。
     *
     * <p>三种状态：
     * <ul>
     *   <li>√ 已完成（今天打开任务页时看到「已领取」）</li>
     *   <li>○ 未完成（看到「去领取」）</li>
     *   <li>— 今天还没打开过任务页，没数据</li>
     * </ul>
     */
    private static View coinStatusRow(Context ctx, String title, Boolean done, boolean ready) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));

        // 还没适配的任务项整行置灰，点了只提示「作者开发中」，
        // 免得用户以为是自己没做任务所以不打勾。
        int nameColor = ready ? TEXT : SUB;

        TextView name = new TextView(ctx);
        name.setText(title);
        name.setTextSize(2, 15.0f);
        name.setTextColor(nameColor);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1.0f));

        TextView mark = new TextView(ctx);
        if (!ready) {
            mark.setText("—");
            mark.setTextColor(SUB);
        } else if (done == null) {
            mark.setText("—");
            mark.setTextColor(SUB);
        } else if (done) {
            mark.setText("√");
            mark.setTextColor(ACCENT);
        } else {
            mark.setText("○");
            mark.setTextColor(SUB);
        }
        mark.setTextSize(2, 17.0f);
        mark.setTypeface(medium());
        row.addView(mark);

        if (!ready) {
            row.setOnClickListener(v -> android.widget.Toast
                    .makeText(ctx, "作者开发中", android.widget.Toast.LENGTH_SHORT).show());
        }
        return row;
    }

    private static View navRow(Context ctx, String title, String desc, Runnable action) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));
        row.setOnClickListener(v -> action.run());
        int icon = iconFor(title);
        if (icon >= 0) {
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 20.0f), dp(ctx, 20.0f));
            iconLp.rightMargin = dp(ctx, 14.0f);
            row.addView(iconView(ctx, icon), (ViewGroup.LayoutParams)iconLp);
        }
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        TextView name = new TextView(ctx);
        name.setText((CharSequence)title);
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        text.addView((View)name);
        TextView sub = new TextView(ctx);
        sub.setText((CharSequence)desc);
        sub.setTextSize(2, 12.5f);
        sub.setTextColor(SUB);
        sub.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        sub.setPadding(0, dp(ctx, 4.0f), 0, 0);
        text.addView((View)sub);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        row.addView((View)text, (ViewGroup.LayoutParams)textLp);
        TextView arrow = new TextView(ctx);
        arrow.setText((CharSequence)"›");
        arrow.setTextSize(2, 20.0f);
        arrow.setTextColor(SUB);
        row.addView((View)arrow);
        return row;
    }

    private static String describeRules(String raw, String emptyHint) {
        int count = countRules(raw);
        if (count == 0) {
            return emptyHint + "（未设置）";
        }
        return "已设 " + count + " 条，点一下修改";
    }

    private static int countRules(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String part : raw.split("[,，;；\\n]")) {
            if (part.trim().isEmpty()) continue;
            ++count;
        }
        return count;
    }

    private static void textRuleDialog(Context ctx, Store store, String key, String title, String hint) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        TextView label = new TextView(ctx);
        label.setText((CharSequence)hint);
        label.setTextSize(2, 12.0f);
        label.setTextColor(SUB);
        label.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
        label.setPadding(0, 0, 0, dp(ctx, 6.0f));
        content.addView((View)label);
        EditText input = new EditText(ctx);
        input.setInputType(131073);
        input.setText((CharSequence)store.getString(key, ""));
        input.setHint((CharSequence)"每行一个");
        input.setTextSize(2, 14.0f);
        input.setMinLines(3);
        content.addView((View)input);
        sheet(ctx, title, (View)content, "清空", () -> {
            store.putString(key, "");
            Logs.add(title + "：已清空");
        }, "保存", () -> {
            String value = input.getText().toString().trim();
            store.putString(key, value);
            Logs.add(title + "：已保存 " + countRules(value) + " 条");
        });
    }

    private static void numberRuleDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        EditText input = numberField(ctx, content, "最低点赞数（0 表示不过滤）", store.getInt("filter_min_like", 0), "低于这个数字的作品会被自动划过。注意：新发布的视频点赞少，门槛别设太高。");
        sheet(ctx, "最低点赞数", (View)content, "取消", null, "确定", () -> {
            int value = Math.max(0, parseInt(input, 0));
            store.putInt("filter_min_like", value);
            Logs.add("最低点赞数 = " + value);
        });
    }

    private static void voiceLibraryDialog(Context ctx, Store store, String source, String title) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 4.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        List<String[]> all = VoiceForwardHook.readIndex(ctx);
        ArrayList<String[]> items = new ArrayList<String[]>();
        for (String[] it : all) {
            String src = it.length >= 4 ? it[3] : "chat";
            if (!source.equals(src)) continue;
            items.add(it);
        }
        if (items.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText((CharSequence)("chat".equals(source) ? "还没有保存过会话语音。\n打开上面的「会话语音保存」后，长按聊天里的语音即可保存到这里。" : "还没有保存过评论语音。\n打开上面的「评论语音保存」后，长按评论区里的语音即可保存到这里。"));
            empty.setTextSize(2, 13.0f);
            empty.setTextColor(SUB);
            empty.setLineSpacing((float)dp(ctx, 4.0f), 1.0f);
            empty.setPadding(0, dp(ctx, 16.0f), 0, dp(ctx, 16.0f));
            content.addView((View)empty);
        } else {
            TextView hint = new TextView(ctx);
            hint.setText((CharSequence)("共 " + items.size() + " 条，点一下试听，再点一次停止"));
            hint.setTextSize(2, 12.0f);
            hint.setTextColor(SUB);
            hint.setPadding(0, dp(ctx, 10.0f), 0, dp(ctx, 6.0f));
            content.addView((View)hint);
            int limit = Math.min(items.size(), 60);
            for (int i = 0; i < limit; ++i) {
                content.addView(voiceRow(ctx, (String[])items.get(i)));
                if (i == limit - 1) continue;
                content.addView(divider(ctx));
            }
        }
        Dialog dialog = sheet(ctx, title, (View)content, null, null, "关闭", null);
        dialog.setOnDismissListener(d -> releaseVoicePlayer());
    }

    private static void releaseVoicePlayer() {
        try {
            if (voicePlayer != null) {
                voicePlayer.stop();
                voicePlayer.release();
            }
        }
        catch (Throwable throwable) {
            // empty catch block
        }
        voicePlayer = null;
        voicePlaying = null;
    }

    private static View voiceRow(Context ctx, String[] item) {
        String playable = item[0];
        String name = item[1];
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 10.0f), 0, dp(ctx, 10.0f));
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        TextView title = new TextView(ctx);
        title.setText((CharSequence)name);
        title.setTextSize(2, 14.0f);
        title.setTextColor(TEXT);
        text.addView((View)title);
        TextView path = new TextView(ctx);
        path.setText((CharSequence)playable);
        path.setTextSize(2, 11.0f);
        path.setTextColor(SUB);
        path.setSingleLine(true);
        path.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        path.setPadding(0, dp(ctx, 3.0f), 0, 0);
        text.addView((View)path);
        row.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView play = new TextView(ctx);
        play.setText((CharSequence)"▶");
        play.setTextSize(2, 18.0f);
        play.setTextColor(-119723);
        play.setPadding(dp(ctx, 10.0f), 0, dp(ctx, 4.0f), 0);
        row.addView((View)play);
        row.setOnClickListener(v -> {
            try {
                if (voicePlayer != null && playable.equals(voicePlaying)) {
                    voicePlayer.stop();
                    voicePlayer.release();
                    voicePlayer = null;
                    voicePlaying = null;
                    play.setText((CharSequence)"▶");
                    return;
                }
                if (voicePlayer != null) {
                    voicePlayer.release();
                    voicePlayer = null;
                }
                voicePlayer = new MediaPlayer();
                if (playable.startsWith("content://")) {
                    voicePlayer.setDataSource(ctx, Uri.parse((String)playable));
                } else {
                    voicePlayer.setDataSource(playable);
                }
                voicePlayer.prepare();
                voicePlayer.start();
                voicePlaying = playable;
                play.setText((CharSequence)"■");
                voicePlayer.setOnCompletionListener(mp -> {
                    play.setText((CharSequence)"▶");
                    voicePlaying = null;
                });
            }
            catch (Throwable t) {
                play.setText((CharSequence)"▶");
                voicePlaying = null;
                Toast.makeText((Context)ctx, (CharSequence)("无法播放：" + t.getClass().getSimpleName()), (int)0).show();
            }
        });
        return row;
    }

    private static View balanceRow(Context ctx, Store store) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));
        row.setOnClickListener(v -> balanceDialog(ctx, store));
        int icon = iconFor("资产伪装");
        if (icon >= 0) {
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 20.0f), dp(ctx, 20.0f));
            iconLp.rightMargin = dp(ctx, 14.0f);
            row.addView(iconView(ctx, icon), (ViewGroup.LayoutParams)iconLp);
        }
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(0);
        titleRow.setGravity(16);
        TextView name = new TextView(ctx);
        name.setText((CharSequence)"资产伪装");
        name.setTextSize(2, 16.0f);
        name.setTypeface(medium());
        name.setTextColor(TEXT);
        titleRow.addView((View)name);
        TextView gear = new TextView(ctx);
        gear.setText((CharSequence)"⚙");
        gear.setTextSize(2, 15.0f);
        gear.setTextColor(SUB);
        gear.setPadding(dp(ctx, 8.0f), 0, 0, 0);
        titleRow.addView((View)gear);
        text.addView((View)titleRow);
        TextView sub = new TextView(ctx);
        sub.setText((CharSequence)"钱包总资产显示成自定义金额");
        sub.setTextSize(2, 11.0f);
        sub.setTextColor(SUB);
        sub.setMaxLines(1);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        text.addView((View)sub);
        row.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView state = new TextView(ctx);
        state.setText((CharSequence)balanceState(store));
        state.setTextSize(2, 12.0f);
        state.setTextColor(balanceEnabled(store) ? ACCENT : SUB);
        state.setSingleLine(true);
        state.setPadding(dp(ctx, 8.0f), 0, 0, 0);
        row.addView((View)state);
        TextView arrow = new TextView(ctx);
        arrow.setText((CharSequence)" ›");
        arrow.setTextSize(2, 18.0f);
        arrow.setTextColor(HINT);
        row.addView((View)arrow);
        return row;
    }

    private static boolean balanceEnabled(Store store) {
        return store.getLong("asset_change", -1L) >= 0L || store.getLong("asset_income", -1L) >= 0L || store.getLong("asset_redpacket", -1L) >= 0L || store.getLong("balance_fixed", -1L) >= 0L || store.getLong("balance_offset", 0L) != 0L;
    }

    private static String balanceState(Store store) {
        long change = store.getLong("asset_change", -1L);
        long income = store.getLong("asset_income", -1L);
        long redPacket = store.getLong("asset_redpacket", -1L);
        if (change >= 0L || income >= 0L || redPacket >= 0L) {
            long sum = Math.max(0L, change) + Math.max(0L, income) + Math.max(0L, redPacket);
            return "总资产 " + money(sum);
        }
        long fixed = store.getLong("balance_fixed", -1L);
        if (fixed >= 0L) {
            return "固定 " + money(fixed);
        }
        long offset = store.getLong("balance_offset", 0L);
        if (offset != 0L) {
            return (offset > 0L ? "+" : "-") + money(Math.abs(offset));
        }
        return "未开启";
    }

    private static String money(long cents) {
        return BigDecimal.valueOf(cents).movePointLeft(2).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static void balanceDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 4.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        long change = store.getLong("asset_change", -1L);
        long income = store.getLong("asset_income", -1L);
        long redPacket = store.getLong("asset_redpacket", -1L);
        long fixed = store.getLong("balance_fixed", -1L);
        long offset = store.getLong("balance_offset", 0L);
        boolean follow = store.getBoolean("balance_follow", true);
        TextView totalLabel = new TextView(ctx);
        totalLabel.setText((CharSequence)"总资产（= 下面三项之和，自动计算）");
        totalLabel.setTextSize(2, 12.0f);
        totalLabel.setTextColor(SUB);
        totalLabel.setPadding(0, dp(ctx, 10.0f), 0, 0);
        content.addView((View)totalLabel);
        final TextView totalView = new TextView(ctx);
        totalView.setTextSize(2, 26.0f);
        totalView.setTextColor(TEXT);
        totalView.setTypeface(medium());
        totalView.setGravity(0x800003);
        totalView.setIncludeFontPadding(false);
        totalView.setPadding(0, dp(ctx, 6.0f), 0, dp(ctx, 6.0f));
        content.addView((View)totalView);
        final EditText changeInput = itemField(ctx, content, "抖音零钱", "例如 5.00", change);
        final EditText incomeInput = itemField(ctx, content, "我的收入", "例如 3.00", income);
        final EditText redPacketInput = itemField(ctx, content, "活动红包", "例如 2.00", redPacket);
        TextWatcher watcher = new TextWatcher(){

            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void afterTextChanged(Editable s) {
                long sum = Math.max(0L, parseCents(changeInput, -1L)) + Math.max(0L, parseCents(incomeInput, -1L)) + Math.max(0L, parseCents(redPacketInput, -1L));
                totalView.setText((CharSequence)money(sum));
            }
        };
        changeInput.addTextChangedListener(watcher);
        incomeInput.addTextChangedListener(watcher);
        redPacketInput.addTextChangedListener(watcher);
        long initSum = Math.max(0L, change) + Math.max(0L, income) + Math.max(0L, redPacket);
        totalView.setText((CharSequence)money(initSum));
        TextView advLabel = new TextView(ctx);
        advLabel.setText((CharSequence)"高级：不填明细时，也可以直接指定总资产或做加减");
        advLabel.setTextSize(2, 12.0f);
        advLabel.setTextColor(SUB);
        advLabel.setPadding(0, dp(ctx, 18.0f), 0, 0);
        content.addView((View)advLabel);
        TextView fixedLabel = new TextView(ctx);
        fixedLabel.setText((CharSequence)"固定总资产（留空 = 不用）");
        fixedLabel.setTextSize(2, 12.0f);
        fixedLabel.setTextColor(SUB);
        fixedLabel.setPadding(0, dp(ctx, 8.0f), 0, 0);
        content.addView((View)fixedLabel);
        EditText fixedInput = new EditText(ctx);
        fixedInput.setInputType(8194);
        fixedInput.setHint((CharSequence)"例如 8888.88");
        fixedInput.setText((CharSequence)(fixed >= 0L ? money(fixed) : ""));
        fixedInput.setTextSize(2, 16.0f);
        fixedInput.setGravity(8388627);
        fixedInput.setPadding(0, fixedInput.getPaddingTop(), 0, fixedInput.getPaddingBottom());
        fixedInput.setIncludeFontPadding(false);
        content.addView((View)fixedInput);
        TextView offsetLabel = new TextView(ctx);
        offsetLabel.setText((CharSequence)"在真实余额上增减（留空 = 不用）");
        offsetLabel.setTextSize(2, 12.0f);
        offsetLabel.setTextColor(SUB);
        offsetLabel.setPadding(0, dp(ctx, 12.0f), 0, 0);
        content.addView((View)offsetLabel);
        EditText offsetInput = new EditText(ctx);
        offsetInput.setInputType(12290);
        offsetInput.setHint((CharSequence)"例如 +5000 或 -200");
        offsetInput.setText((CharSequence)(offset != 0L ? (offset > 0L ? "+" : "-") + money(Math.abs(offset)) : ""));
        offsetInput.setTextSize(2, 16.0f);
        offsetInput.setGravity(8388627);
        offsetInput.setPadding(0, offsetInput.getPaddingTop(), 0, offsetInput.getPaddingBottom());
        offsetInput.setIncludeFontPadding(false);
        content.addView((View)offsetInput);
        LinearLayout followRow = new LinearLayout(ctx);
        followRow.setOrientation(0);
        followRow.setGravity(16);
        followRow.setPadding(0, dp(ctx, 12.0f), 0, 0);
        LinearLayout followText = new LinearLayout(ctx);
        followText.setOrientation(1);
        TextView followTitle = new TextView(ctx);
        followTitle.setText((CharSequence)"跟随真实余额变化");
        followTitle.setTextSize(2, 14.0f);
        followTitle.setTextColor(TEXT);
        followText.addView((View)followTitle);
        TextView followDesc = new TextView(ctx);
        followDesc.setText((CharSequence)"仅对上面的「增减」有效；填了明细时以明细为准");
        followDesc.setTextSize(2, 11.0f);
        followDesc.setTextColor(SUB);
        followText.addView((View)followDesc);
        followRow.addView((View)followText, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        SwitchView followSwitch = new SwitchView(ctx, follow);
        followRow.addView((View)followSwitch);
        content.addView((View)followRow);
        TextView note = new TextView(ctx);
        note.setText((CharSequence)"生效范围：钱包首页的「总资产」，以及总资产详情页的「我的资产」「抖音零钱」「我的收入」「活动红包」。明细填了就以明细为准，总资产自动等于三项之和，页面上永远对得上账。只改显示，不影响真实资产、不能提现。");
        note.setTextSize(2, 11.0f);
        note.setTextColor(SUB);
        note.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
        note.setPadding(0, dp(ctx, 14.0f), 0, 0);
        content.addView((View)note);
        sheet(ctx, "资产伪装", (View)content, "关闭伪装", () -> {
            store.putLong("asset_change", -1L);
            store.putLong("asset_income", -1L);
            store.putLong("asset_redpacket", -1L);
            store.putLong("balance_fixed", -1L);
            store.putLong("balance_offset", 0L);
            Config.resetBalanceBase();
            try {
                BalanceMask.refresh();
            }
            catch (Throwable throwable) {
                // empty catch block
            }
            Logs.add("资产伪装已关闭");
            Toast.makeText((Context)ctx, (CharSequence)"已关闭，刷新钱包页生效", (int)0).show();
        }, "保存", () -> {
            long newChange = parseCents(changeInput, -1L);
            long newIncome = parseCents(incomeInput, -1L);
            long newRedPacket = parseCents(redPacketInput, -1L);
            long newFixed = parseCents(fixedInput, -1L);
            long newOffset = parseCents(offsetInput, 0L);
            store.putLong("asset_change", newChange);
            store.putLong("asset_income", newIncome);
            store.putLong("asset_redpacket", newRedPacket);
            boolean useItems = newChange >= 0L || newIncome >= 0L || newRedPacket >= 0L;
            store.putLong("balance_fixed", useItems ? -1L : newFixed);
            store.putLong("balance_offset", useItems ? 0L : newOffset);
            store.putBoolean("balance_follow", followSwitch.isChecked());
            Config.resetBalanceBase();
            long sum = Math.max(0L, newChange) + Math.max(0L, newIncome) + Math.max(0L, newRedPacket);
            Logs.add("资产伪装：零钱=" + (newChange < 0L ? "不动" : money(newChange)) + " 收入=" + (newIncome < 0L ? "不动" : money(newIncome)) + " 红包=" + (newRedPacket < 0L ? "不动" : money(newRedPacket)) + " → 总资产=" + money(sum));
            try {
                BalanceMask.refresh();
            }
            catch (Throwable throwable) {
                // empty catch block
            }
            Toast.makeText((Context)ctx, (CharSequence)("已保存：总资产 " + money(sum)), (int)0).show();
        });
    }

    private static EditText itemField(Context ctx, LinearLayout parent, String title, String hint, long fen) {
        TextView label = new TextView(ctx);
        label.setText((CharSequence)title);
        label.setTextSize(2, 13.0f);
        label.setTextColor(TEXT);
        label.setPadding(0, dp(ctx, 10.0f), 0, 0);
        parent.addView((View)label);
        EditText input = new EditText(ctx);
        input.setInputType(8194);
        input.setHint((CharSequence)hint);
        input.setText((CharSequence)(fen >= 0L ? money(fen) : ""));
        input.setTextSize(2, 16.0f);
        input.setGravity(8388627);
        input.setPadding(0, input.getPaddingTop(), 0, input.getPaddingBottom());
        input.setIncludeFontPadding(false);
        parent.addView((View)input);
        return input;
    }

    private static long parseCents(EditText input, long def) {
        String text;
        String string = text = input.getText() == null ? "" : input.getText().toString().trim();
        if (text.isEmpty()) {
            return def;
        }
        try {
            return new BigDecimal(text.replace(",", "")).movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
        }
        catch (Throwable t) {
            Logs.error("余额输入不合法: " + text);
            return def;
        }
    }

    private static View metaColumn(Context ctx, String label, String value, int valueColor) {
        return metaColumn(ctx, label, value, valueColor, SUB);
    }

    private static View metaColumn(Context ctx, String label, String value, int valueColor, int labelColor) {
        return metaColumn(ctx, label, value, valueColor, labelColor, null, 0);
    }

    /**
     * 带角标的版本格：值下面多一行小字，比如「最新版」「有更新」。
     * badge 传 null 就不显示那一行。
     */
    private static View metaColumn(Context ctx, String label, String value,
                                   int valueColor, int labelColor, String badge, int badgeColor) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(1);
        col.setPadding(0, dp(ctx, 12.0f), 0, dp(ctx, 2.0f));
        TextView name = new TextView(ctx);
        name.setText((CharSequence)label);
        name.setTextSize(2, 12.0f);
        name.setTextColor(labelColor);
        col.addView((View)name);
        TextView text = new TextView(ctx);
        text.setText((CharSequence)value);
        text.setTextSize(2, 16.0f);
        text.setTextColor(valueColor);
        text.setTypeface(medium());
        text.setPadding(0, dp(ctx, 3.0f), 0, 0);
        col.addView((View)text);
        if (badge != null) {
            TextView tag = new TextView(ctx);
            tag.setText((CharSequence)badge);
            tag.setTextSize(2, 13.5f);
            tag.setTextColor(badgeColor);
            tag.setTypeface(medium());
            tag.setPadding(0, dp(ctx, 4.0f), 0, 0);
            col.addView((View)tag);
        }
        return col;
    }

    private static String moneySummary() {
        long today = MoneyStats.todayFen("rp");
        long total = MoneyStats.totalFen("rp");
        int count = MoneyStats.count("rp");
        if (count == 0) {
            return "还没有记录，领到红包后自动统计";
        }
        return "今日 " + MoneyStats.yuan(today) + " · 累计 " + MoneyStats.yuan(total) + " · " + count + " 笔";
    }

    private static void moneyDialog(Context ctx) {
        MoneyStats.init(ctx);
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        addMoneyBlock(ctx, content, "红包", "rp");
        addMoneyBlock(ctx, content, "转账", "tf");
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"只统计本机领到的金额，数据来自领取回执；换设备或清数据会重新开始。在模块 App 里打开时读不到抖音沙盒，显示为 0。");
        tip.setTextSize(2, 11.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
        tip.setPadding(0, dp(ctx, 10.0f), 0, 0);
        content.addView((View)tip);
        sheet(ctx, "金额统计", (View)content, "关闭", null, "清零", () -> {
            MoneyStats.reset();
            Logs.add("金额统计已清零");
        });
    }

    private static void addMoneyBlock(Context ctx, LinearLayout parent, String label, String kind) {
        long today = MoneyStats.todayFen(kind);
        long total = MoneyStats.totalFen(kind);
        int count = MoneyStats.count(kind);
        String last = MoneyStats.lastLine(kind);
        LinearLayout block = new LinearLayout(ctx);
        block.setOrientation(1);
        block.setPadding(0, dp(ctx, 10.0f), 0, dp(ctx, 10.0f));
        TextView title = new TextView(ctx);
        title.setText((CharSequence)label);
        title.setTextSize(2, 16.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        block.addView((View)title);
        TextView todayView = new TextView(ctx);
        todayView.setText((CharSequence)("今日 " + MoneyStats.yuan(today)));
        todayView.setTextSize(2, 14.0f);
        todayView.setTextColor(ACCENT);
        todayView.setPadding(0, dp(ctx, 6.0f), 0, 0);
        block.addView((View)todayView);
        TextView totalView = new TextView(ctx);
        totalView.setText((CharSequence)("累计 " + MoneyStats.yuan(total) + " · " + count + " 笔"));
        totalView.setTextSize(2, 13.0f);
        totalView.setTextColor(SUB);
        totalView.setPadding(0, dp(ctx, 3.0f), 0, 0);
        block.addView((View)totalView);
        TextView lastView = new TextView(ctx);
        lastView.setText((CharSequence)(last.isEmpty() ? "最近一笔：暂无" : "最近一笔：" + last));
        lastView.setTextSize(2, 12.0f);
        lastView.setTextColor(HINT);
        lastView.setPadding(0, dp(ctx, 3.0f), 0, 0);
        block.addView((View)lastView);
        parent.addView((View)block);
    }

    private static View disabledRow(Context ctx, String title, String desc) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(1);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));
        row.setAlpha(0.5f);
        TextView name = new TextView(ctx);
        name.setText((CharSequence)title);
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        row.addView((View)name);
        TextView sub = new TextView(ctx);
        sub.setText((CharSequence)desc);
        sub.setTextSize(2, 12.0f);
        sub.setTextColor(SUB);
        row.addView((View)sub);
        return row;
    }

    private static void redPacketDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"四个值都能直接改，点「确定」立即生效（100 ~ 10000 毫秒）。"
                + "点输入框会全选原值，直接输新数字即可。");
        tip.setTextSize(2, 11.0f);
        tip.setTextColor(SUB);
        tip.setPadding(0, 0, 0, dp(ctx, 6.0f));
        content.addView((View)tip);
        EditText privateMin = numberField(ctx, content, "私聊最小延迟（毫秒）", store.getInt("delay_min_private", 200), "随机延迟下限，内置最小保护 100ms");
        EditText privateMax = numberField(ctx, content, "私聊最大延迟（毫秒）", store.getInt("delay_max_private", 500), "实际在 [最小, 最大] 区间随机");
        EditText groupMin = numberField(ctx, content, "群聊最小延迟（毫秒）", store.getInt("delay_min_group", 300), "群聊红包的随机下限");
        EditText groupMax = numberField(ctx, content, "群聊最大延迟（毫秒）", store.getInt("delay_max_group", 800), "群聊红包的随机上限");
        sheet(ctx, "自动抢红包", (View)content, "取消", null, "确定", () -> {
            // 保存前统一夹到合法区间：上限小于下限、填 0、填超大值都按就近边界处理，
            // 避免「改了参数反而抢不到」。
            int pm = clampDelay(parseInt(privateMin, 200), 100, 4000);
            int pM = clampDelay(parseInt(privateMax, 500), pm, 10000);
            int gm = clampDelay(parseInt(groupMin, 300), 100, 4000);
            int gM = clampDelay(parseInt(groupMax, 800), gm, 10000);
            store.putInt("delay_min_private", pm);
            store.putInt("delay_max_private", pM);
            store.putInt("delay_min_group", gm);
            store.putInt("delay_max_group", gM);
            Logs.add("保存红包延迟 私聊[" + pm + "," + pM + "] 群聊[" + gm + "," + gM + "] 立即生效");
            try {
                Toast.makeText(ctx, "已保存 · 私聊 " + pm + "~" + pM + "ms · 群聊 "
                        + gm + "~" + gM + "ms", Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        });
    }

    /** 夹到 [min, max]；用于延迟参数，保证上限不会小于下限。 */
    private static int clampDelay(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void adModeDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        EditText hold = numberField(ctx, content, "命中后停留（秒）", store.getInt("ad_hold_seconds", 10), "建议 8~15 秒：太短等于没看，太长纯浪费时间");
        content.addView(toggleRow(ctx, store, "ad_only_cheap", "只盯 0.01 这类低价广告", "关掉则所有广告都停下来看完", null));
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"说明：抖音推哪条广告由服务端竞价决定，客户端没有「强制刷出」的开关。这个模式做的是把停留时间集中在广告上——遇到目标广告完整看完、其它内容快速放过，同类广告后续出现的概率才会变高。同时它会把你刷到的 0.01 广告记进「0.01 广告记录」，方便事后回看。");
        tip.setTextSize(2, 10.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
        tip.setPadding(0, dp(ctx, 12.0f), 0, 0);
        content.addView((View)tip);
        sheet(ctx, "广告模式", (View)content, "取消", null, "保存", () -> {
            int seconds = Math.max(3, Math.min(60, parseInt(hold, 10)));
            store.putInt("ad_hold_seconds", seconds);
            Logs.add("广告模式：停留 " + seconds + " 秒 · 只盯0.01=" + store.getBoolean("ad_only_cheap", true));
        });
    }

    /** 会话大肥鱼停用时的统一提示。 */
    public static void fixingTip(Context ctx) {
        try {
            Toast.makeText(ctx, "会话大肥鱼正在修复中，暂时停用\n作者修好会随新版本一起恢复",
                    Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    public static void showSessionReplyDialog(Context ctx) {
        try {
            if (Config.groupReplyFixing()) {
                fixingTip(ctx);
                return;
            }
            if (ctx instanceof Activity) {
                groupReplyDialog(ctx, new HostStore((Context)((Activity)ctx)));
            }
        }
        catch (Throwable throwable) {
            // empty catch block
        }
    }

    /**
     * 群聊面板入口（2026-12-06 重做为「档案模式」）。
     *
     * <p>旧实现 {@link #showGlobalReplyDialogOld(Context)} 完整保留：它每次打开都现场枚举
     * 会话（服务 + 界面扫描），只扫得到当前屏幕十来个，这就是「只能看 10 个」的来源。
     * 新面板改成读 {@code GroupRegistry} 的存档，一次识别、永久可用。
     */
    public static void showGlobalReplyDialog(Context ctx) {
        try {
            if (Config.groupReplyFixing()) {
                fixingTip(ctx);
                return;
            }
            showGroupArchivePanel(ctx);
        } catch (Throwable t) {
            Logs.error("群聊面板打开失败 " + t.getClass().getSimpleName());
            showGlobalReplyDialogOld(ctx);
        }
    }

    /**
     * 群聊档案面板。
     *
     * <p>排版（按用户要求，回复频率放最上面）：
     * <pre>
     *   标题 / 说明
     *   回复频率  [每条都回] [三到五条回一次] [十几条回一次]
     *   [识别全部群聊]  ← 一键扫全量，带进度条，结果永久存档
     *   已存档 N 个群聊     全部关掉
     *   ── 群列表（可滚动，不设上限）──
     *   底部提示
     * </pre>
     *
     * <p>只列群聊：私聊不参与自动回复，也不该出现在这里。
     */
    public static void showGroupArchivePanel(Context ctx) {
        if (!(ctx instanceof Activity)) {
            return;
        }
        final Activity activity = (Activity) ctx;
        final android.os.Handler ui = new android.os.Handler(
                android.os.Looper.getMainLooper());

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 22.0f), 0, dp(ctx, 22.0f), dp(ctx, 6.0f));

        TextView title = new TextView(ctx);
        title.setText((CharSequence) "大肥鱼 · 群聊");
        title.setTextSize(2, 19.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        content.addView((View) title);

        TextView hint = new TextView(ctx);
        hint.setText((CharSequence) "识别一次就把「会话 ID + 群号 + 群名」一起存档，之后不再重复识别。"
                + "只列群聊，不含私聊。");
        hint.setTextSize(2, 11.0f);
        hint.setTextColor(SUB);
        hint.setPadding(0, dp(ctx, 4.0f), 0, dp(ctx, 10.0f));
        content.addView((View) hint);

        // ---------- 回复频率（最上面） ----------
        TextView rateLabel = new TextView(ctx);
        rateLabel.setText((CharSequence) "回复频率");
        rateLabel.setTextSize(2, 12.0f);
        rateLabel.setTextColor(SUB);
        rateLabel.setPadding(0, dp(ctx, 2.0f), 0, dp(ctx, 8.0f));
        content.addView((View) rateLabel);

        LinearLayout rateRow = new LinearLayout(ctx);
        rateRow.setOrientation(0);
        final String[] rateNames = new String[]{"每条都回", "三到五条回一次", "十几条回一次"};
        final TextView[] chips = new TextView[rateNames.length];
        for (int i = 0; i < rateNames.length; i++) {
            final int value = i;
            TextView chip = new TextView(ctx);
            chip.setText((CharSequence) rateNames[i]);
            chip.setTextSize(2, 12.0f);
            chip.setGravity(17);
            chip.setPadding(dp(ctx, 6.0f), dp(ctx, 11.0f), dp(ctx, 6.0f), dp(ctx, 11.0f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1.0f);
            lp.rightMargin = dp(ctx, 8.0f);
            chip.setLayoutParams((ViewGroup.LayoutParams) lp);
            chips[i] = chip;
            chip.setOnClickListener(v -> {
                Config.putIntFor("fatfish_group_rate", value);
                for (int k = 0; k < chips.length; k++) {
                    styleChip(chips[k], k == value);
                }
                Logs.add("大肥鱼群聊：回复频率改为 " + rateNames[value]);
            });
            rateRow.addView((View) chip);
        }
        for (int k = 0; k < chips.length; k++) {
            styleChip(chips[k], k == Config.fatFishGroupRate());
        }
        content.addView((View) rateRow);
        content.addView(divider(ctx));

        // ---------- 识别（一次性，带进度条） ----------
        LinearLayout scanRow = new LinearLayout(ctx);
        scanRow.setOrientation(0);
        scanRow.setGravity(16);
        scanRow.setPadding(0, dp(ctx, 12.0f), 0, dp(ctx, 6.0f));

        final TextView scanBtn = new TextView(ctx);
        scanBtn.setText((CharSequence) "识别全部群聊");
        scanBtn.setTextSize(2, 13.0f);
        scanBtn.setTextColor(0xFFFFFFFF);
        scanBtn.setGravity(17);
        scanBtn.setPadding(dp(ctx, 14.0f), dp(ctx, 9.0f), dp(ctx, 14.0f), dp(ctx, 9.0f));
        android.graphics.drawable.GradientDrawable btnBg = new android.graphics.drawable.GradientDrawable();
        btnBg.setCornerRadius(dp(ctx, 8.0f));
        btnBg.setColor(ACCENT);
        scanBtn.setBackground(btnBg);
        scanRow.addView((View) scanBtn);

        final TextView scanStatus = new TextView(ctx);
        scanStatus.setTextSize(2, 11.0f);
        scanStatus.setTextColor(SUB);
        scanStatus.setPadding(dp(ctx, 10.0f), 0, 0, 0);
        scanRow.addView((View) scanStatus);
        content.addView((View) scanRow);

        final android.widget.ProgressBar bar = new android.widget.ProgressBar(
                ctx, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(4);
        bar.setProgress(0);
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, dp(ctx, 6.0f));
        barLp.bottomMargin = dp(ctx, 6.0f);
        content.addView((View) bar, (ViewGroup.LayoutParams) barLp);

        // ---------- 计数 + 全部关掉 ----------
        LinearLayout countRow = new LinearLayout(ctx);
        countRow.setOrientation(0);
        countRow.setGravity(16);
        countRow.setPadding(0, dp(ctx, 2.0f), 0, dp(ctx, 4.0f));

        final TextView countLabel = new TextView(ctx);
        countLabel.setTextSize(2, 12.0f);
        countLabel.setTextColor(SUB);
        countRow.addView((View) countLabel,
                (ViewGroup.LayoutParams) new LinearLayout.LayoutParams(0, -2, 1.0f));

        // 「已开启 N 个」：醒目一点，一眼看出这次开了几个群在自动聊
        final TextView onLabel = new TextView(ctx);
        onLabel.setTextSize(2, 12.0f);
        onLabel.setTextColor(ACCENT);
        onLabel.setPadding(0, dp(ctx, 4.0f), dp(ctx, 12.0f), dp(ctx, 4.0f));
        countRow.addView((View) onLabel);

        TextView clearAll = new TextView(ctx);
        clearAll.setText((CharSequence) "全部关掉");
        clearAll.setTextSize(2, 12.0f);
        clearAll.setTextColor(0xFFE05B4A);
        clearAll.setPadding(dp(ctx, 8.0f), dp(ctx, 4.0f), 0, dp(ctx, 4.0f));
        clearAll.setOnClickListener(v -> {
            // 白名单和「明确关掉」两份都清：只清 allow 的话，之前关过的群
            // 还留在 deny 里，重新拨开会被 deny 压住，看起来像「开关不生效」。
            Config.setFatFishSessionAllow(new java.util.LinkedHashSet<String>());
            Config.setFatFishSessionDeny(new java.util.LinkedHashSet<String>());
            Logs.add("大肥鱼按群：已全部关掉");
            countLabel.setText((CharSequence) "已全部关掉");
            onLabel.setText((CharSequence) "已开启 0 个");
        });
        countRow.addView((View) clearAll);
        content.addView((View) countRow);

        // ---------- 群列表 ----------
        // 只有这块滚，上面的标题/回复频率/识别按钮**固定不动**。
        // 以前整块内容都塞进外层 ScrollView，内容一超高它自己滚，
        // 打开就看不到标题，第一行还被切一半。
        final LinearLayout listBox = new LinearLayout(ctx);
        listBox.setOrientation(1);
        final MaxScroll listScroll = new MaxScroll(ctx,
                (int) ((float) ctx.getResources().getDisplayMetrics().heightPixels * 0.42f));
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.addView((View) listBox);
        content.addView((View) listScroll, (ViewGroup.LayoutParams) new LinearLayout.LayoutParams(-1, -2));

        final Runnable[] rebuildRef = new Runnable[1];
        final Runnable rebuild = new Runnable() {
            @Override
            public void run() {
                listBox.removeAllViews();
                // 开着的排前面，其余按最后活跃时间倒序。
                // 之前只按时间排，就会出现「关着的夹在一堆开着的中间」。
                java.util.List<com.doudi.module.hook.GroupRegistry.Group> groups =
                        new java.util.ArrayList<>(com.doudi.module.hook.GroupRegistry.all());
                groups.sort((a, b) -> {
                    if (a == null || b == null) {
                        return 0;
                    }
                    boolean ea = Config.fatFishSessionOn(a.id, a.name);
                    boolean eb = Config.fatFishSessionOn(b.id, b.name);
                    if (ea != eb) {
                        return ea ? -1 : 1;
                    }
                    return Long.compare(b.at, a.at);
                });
                int shown = 0;
                for (com.doudi.module.hook.GroupRegistry.Group g : groups) {
                    if (g == null || !g.group) {
                        continue;   // 只列群聊
                    }
                    String name = g.name == null ? "" : g.name.trim();
                    if (name.isEmpty()) {
                        continue;
                    }
                    shown++;
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(0);
                    row.setGravity(16);
                    row.setPadding(0, dp(ctx, 9.0f), 0, dp(ctx, 9.0f));

                    LinearLayout texts = new LinearLayout(ctx);
                    texts.setOrientation(1);
                    row.addView((View) texts,
                            (ViewGroup.LayoutParams) new LinearLayout.LayoutParams(0, -2, 1.0f));

                    TextView nameView = new TextView(ctx);
                    nameView.setText((CharSequence) name);
                    nameView.setTextSize(2, 14.0f);
                    nameView.setTextColor(TEXT);
                    nameView.setMaxLines(1);
                    nameView.setEllipsize(TextUtils.TruncateAt.END);
                    texts.addView((View) nameView);

                    // 副标题：群号 + 会话 ID 尾号，方便和消息页核对
                    StringBuilder sub = new StringBuilder();
                    if (g.no != null && !g.no.isEmpty()) {
                        sub.append("群号 ").append(g.no);
                    }
                    if (g.id != null && !g.id.isEmpty() && g.id.length() > 6) {
                        if (sub.length() > 0) {
                            sub.append(" · ");
                        }
                        sub.append("ID …").append(tail(g.id));
                    }
                    TextView subView = new TextView(ctx);
                    subView.setText((CharSequence) (sub.length() == 0 ? "未记录群号" : sub.toString()));
                    subView.setTextSize(2, 10.0f);
                    subView.setTextColor(SUB);
                    texts.addView((View) subView);

                    final String fName = name;
                    final String fId = g.id;
                    ToggleSwitch toggle = new ToggleSwitch(ctx);
                    toggle.setChecked(Config.fatFishSessionOn(g.id, name));
                    toggle.setOnChanged(checked -> {
                        if (checked) {
                            Config.enableFatFishSession(g.id, fName);
                        } else {
                            Config.forgetFatFishSession(g.id, fName);
                        }
                        // 开了会话大肥鱼的群，顺手在抖音消息列表里置顶；关掉就取消。
                        // 写库放到后台线程：主线程一次 SQL 都别停。
                        if (fId != null && !fId.isEmpty()) {
                            final boolean pin = checked;
                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    com.doudi.module.hook.ImWcdb.setPinned(fId, pin);
                                }
                            }, "doudi-pin").start();
                        } else {
                            Logs.add("大肥鱼按群：" + fName + " 还没有会话 ID，置顶要等识别到 ID");
                        }
                        Logs.add("大肥鱼按群：" + fName + " → " + (checked ? "开" : "关"));
                        countLabel.setText((CharSequence) ("已存档 " + shownOf() + " 个群聊"));
                        onLabel.setText((CharSequence) ("已开启 " + onCount() + " 个"));
                        // 拨完重排一次：开着的自动升到最上面，关掉的沉下去。
                        // 延迟要够长（900ms）：300ms 时手指还没抬完，重排后新开关
                        // 正好滑到指尖底下，会被 ACTION_UP 再点一次 —— 出现「开又立刻关」。
                        if (rebuildRef[0] != null) {
                            listBox.postDelayed(rebuildRef[0], 900L);
                        }
                    });
                    row.addView((View) toggle,
                            (ViewGroup.LayoutParams) new LinearLayout.LayoutParams(
                                    dp(ctx, 48.0f), dp(ctx, 28.0f)));
                    // 长按删除：OCR 认错的名字（比如「让你们下载快点」）用户自己删一次，
                    // 记进忽略表，以后识别也不会再加回来。
                    row.setOnLongClickListener(v -> {
                        new android.app.AlertDialog.Builder(ctx)
                                .setTitle("从群列表里删掉？")
                                .setMessage(name + "\n\n删掉后不会再出现在这里，识别也不会加回来。")
                                .setPositiveButton("删掉", (d, w) -> {
                                    com.doudi.module.hook.GroupRegistry.ignore(name);
                                    if (rebuildRef[0] != null) {
                                        rebuildRef[0].run();
                                    }
                                })
                                .setNegativeButton("取消", null)
                                .show();
                        return true;
                    });
                    listBox.addView((View) row);
                    listBox.addView(divider(ctx));
                }
                if (shown == 0) {
                    TextView empty = new TextView(ctx);
                    empty.setText((CharSequence) "还没有存档。点上面的「识别全部群聊」，"
                            + "扫一次就会把群全部记下来。");
                    empty.setTextSize(2, 12.0f);
                    empty.setTextColor(SUB);
                    empty.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 10.0f));
                    listBox.addView((View) empty);
                }
                countLabel.setText((CharSequence) ("已存档 " + shown + " 个群聊"));
                onLabel.setText((CharSequence) ("已开启 " + onCount() + " 个"));
            }
        };

        rebuildRef[0] = rebuild;

        TextView tip = new TextView(ctx);
        tip.setText((CharSequence) "存档只读、不改抖音数据。群名/群号有变化时，点一次「识别全部群聊」更新即可。");
        tip.setTextSize(2, 10.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing((float) dp(ctx, 3.0f), 1.0f);
        tip.setPadding(0, dp(ctx, 12.0f), 0, dp(ctx, 4.0f));
        content.addView((View) tip);

        // 打开面板先把「开关」和「白名单」对齐：退群的清掉、缺 ID/群名的补齐
        com.doudi.module.hook.GroupRegistry.reconcileSessions();
        rebuild.run();

        // 识别期间盖一层透明遮罩：面板点不动，只有底部「关闭」还能按（留个逃生口）。
        android.widget.FrameLayout root = new android.widget.FrameLayout(ctx);
        root.addView((View) content, (ViewGroup.LayoutParams) new android.widget.FrameLayout.LayoutParams(-1, -2));
        final View shield = new View(ctx);
        shield.setBackgroundColor(0x33000000);
        shield.setClickable(true);
        shield.setFocusable(true);
        shield.setVisibility(View.GONE);
        root.addView((View) shield, (ViewGroup.LayoutParams) new android.widget.FrameLayout.LayoutParams(-1, -1));

        final Dialog dlg = sheet(ctx, "", (View) root, null, null, "关闭", null, 0.86f);
        final Dialog dialog = dlg;
        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!scanBtn.isEnabled()) {
                    return;
                }
                scanBtn.setEnabled(false);
                scanBtn.setText((CharSequence) "识别中…");
                shield.setVisibility(View.VISIBLE);
                content.setAlpha(0.55f);
                if (dialog != null) {
                    dialog.setCancelable(false);
                    dialog.setCanceledOnTouchOutside(false);
                }
                bar.setVisibility(View.VISIBLE);
                bar.setProgress(0);
                scanStatus.setText((CharSequence) "正在读取会话表…");
                final long t0 = android.os.SystemClock.uptimeMillis();
                final ClassLoader cl = ctx.getClassLoader();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final java.util.List<com.doudi.module.hook.GroupRegistry.Group> found =
                                com.doudi.module.hook.GroupRegistry.discover(cl, activity,
                                        new com.doudi.module.hook.GroupRegistry.Progress() {
                                            @Override
                                            public void onStep(int done, int total, String label) {
                                                final int d = done;
                                                final int t = total;
                                                final String l = label;
                                                ui.post(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        bar.setMax(t);
                                                        bar.setProgress(d);
                                                        scanStatus.setText((CharSequence) l);
                                                    }
                                                });
                                            }
                                        });
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                long used = android.os.SystemClock.uptimeMillis() - t0;
                                // 就算只花了 80ms 也要让人看见进度走过一遍，否则会以为没识别
                                long wait = Math.max(0L, 1100L - used);
                                ui.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        bar.setVisibility(View.GONE);
                                        shield.setVisibility(View.GONE);
                                        content.setAlpha(1.0f);
                                        scanBtn.setEnabled(true);
                                        scanBtn.setText((CharSequence) "重新识别全部群聊");
                                        if (dialog != null) {
                                            dialog.setCancelable(true);
                                            dialog.setCanceledOnTouchOutside(true);
                                        }
                                        int withNo = 0;
                                        for (com.doudi.module.hook.GroupRegistry.Group g : found) {
                                            if (g != null && g.no != null && !g.no.isEmpty()) {
                                                withNo++;
                                            }
                                        }
                                        com.doudi.module.hook.GroupRegistry.reconcileSessions();
                                        scanStatus.setText((CharSequence) ("✓ 识别完成："
                                                + found.size() + " 个群聊，"
                                                + withNo + " 个有群号"));
                                        rebuild.run();
                                    }
                                }, wait);
                            }
                        });
                    }
                }, "doudi-group-scan").start();
            }
        });
    }

    /** 已经打开「会话大肥鱼」的群数量 */
    private static int onCount() {
        int n = 0;
        for (com.doudi.module.hook.GroupRegistry.Group g
                : com.doudi.module.hook.GroupRegistry.all()) {
            if (g == null || !g.group) {
                continue;
            }
            if (Config.fatFishSessionOn(g.id, g.name)) {
                n++;
            }
        }
        return n;
    }

    /** 存档里群聊的数量（面板里拨开关后刷新标题用） */
    private static int shownOf() {        int n = 0;
        for (com.doudi.module.hook.GroupRegistry.Group g
                : com.doudi.module.hook.GroupRegistry.all()) {
            if (g != null && g.group && g.name != null && !g.name.trim().isEmpty()) {
                n++;
            }
        }
        return n;
    }

    private static void showGlobalReplyDialogOld(Context ctx) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 22.0f), 0, dp(ctx, 22.0f), dp(ctx, 6.0f));
        TextView title = new TextView(ctx);
        title.setText((CharSequence)"大肥鱼 · 按群开关");
        title.setTextSize(2, 19.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        content.addView((View)title);
        TextView hint = new TextView(ctx);
        hint.setText((CharSequence)"列的是消息页当前屏幕上的所有群，顺序和消息页完全一致；"
                + "已开启但不在这屏的群会补在下面。\n想看更多：回消息页往下滑一点再点这个按钮。");
        hint.setTextSize(2, 11.0f);
        hint.setTextColor(SUB);
        hint.setPadding(0, dp(ctx, 4.0f), 0, dp(ctx, 8.0f));
        content.addView((View)hint);
        LinkedHashSet<String> allow = new LinkedHashSet<String>(Config.fatFishSessionAllow());
        // 顺序 = 每个群「最后来消息的时间」倒序，也就是消息页的顺序。
        java.util.Map<String, String> seen = new java.util.LinkedHashMap<String, String>();
        for (java.util.Map.Entry<String, String> e : Config.orderedSeenSessions()) {
            seen.put(e.getKey(), e.getValue());
        }
        // 两个入口共用同一份白名单：会话页里拨开的群，这里必须也显示成开着的。
        // 名字还没记下来的（比如刚在群里点开就返回），也补一行，别让它凭空消失。
        for (String allowId : allow) {
            if (!seen.containsKey(allowId)) {
                seen.put(allowId, "");
            }
        }

        // 名字 → 会话 id 的反查表。扫描只拿得到名字，id 还得从历史记录里对。
        java.util.Map<String, String> idByName = new java.util.HashMap<String, String>();
        for (java.util.Map.Entry<String, String> e : seen.entrySet()) {
            String value = e.getValue();
            if (value != null && value.trim().length() > 0) {
                // 两边都归一化再比对：消息页标题带「(34)」，登记的名字不带，
                // 不抹平就会出现「同一个群两行、一开一关」。
                idByName.put(MessageListScanner.normalize(value), e.getKey());
            }
        }

        // 实时读消息页：顺序和名字都照搬，不再靠历史缓存倒推。
        // 以前这里是「按记录下来的先后倒序」，用户看到的就是一堆按随机顺序排、
        // 名字还经常是消息摘要的条目 —— 和消息页对不上，自然没法核对哪个群是哪个。
        ArrayList<String[]> rows = new ArrayList<String[]>();   // {名字, id 或 null}
        HashSet<String> usedIds = new HashSet<String>();
        HashSet<String> filledNames = new HashSet<String>();
        int scannedCount = 0;
        boolean fromService = false;
        // 首选：直接问宿主的会话服务要「所有会话的 id + 名字」。
        //
        // 这才是「精准」的来源：id 是抖音自己的 conversationId，一个会话一条，
        // 不存在 OCR 认错名字、两个群对到同一个 id、摘要被当成群名这些问题。
        // 界面扫描只在服务不可用时兜底（老版本 / 服务被裁剪）。
        if (ctx instanceof Activity) {
            try {
                Activity activity = (Activity) ctx;
                java.util.List<com.doudi.module.hook.ForwardPicker.Conv> convs =
                        com.doudi.module.hook.ForwardPicker
                                .loadFromService(activity.getClassLoader());
                if (convs.size() >= 3) {
                    for (com.doudi.module.hook.ForwardPicker.Conv conv : convs) {
                        String id = conv.id;
                        if (id == null || id.isEmpty() || !usedIds.add(id)) {
                            continue;
                        }
                        String name = MessageListScanner.normalize(conv.name);
                        if (!Config.usableSessionName(name)) {
                            name = MessageListScanner.normalize(Config.sessionNameOf(id));
                        }
                        if (!Config.usableSessionName(name)) {
                            // 名字还没学到：用 id 尾号占位，至少这条会话是真实存在的，
                            // 用户拨开之后进群一次就会把名字补上。
                            name = "会话 " + tail(id);
                        } else {
                            // 2026-12-06：会话服务给的「id + 群名」是权威的，立刻落一份到
                            // 「见过的会话」。
                            //
                            // 不这么做的话：白名单只存 name:群名（id 会变，存 id 重启就失效），
                            // 消息进来时却只拿得到会话 id。两边要闭合，全靠
                            // Config.sessionNameLoose(id) 反查出群名 —— 而这份映射以前
                            // 只有「真的点进过那个群、读到标题」才会有。
                            // 于是在消息页直接拨开的群，一条消息都匹配不上白名单，
                            // 表现就是「消息页开会话大肥鱼，识别不到群聊」。
                            // trusted=true：这是宿主自己的会话名，优先级高于消息里的昵称。
                            Config.rememberSession(id, name, true);
                        }
                        rows.add(new String[]{name, id, "0"});
                    }
                    fromService = !rows.isEmpty();
                    Logs.add("大肥鱼按群：会话服务返回 " + convs.size()
                            + " 个，取到名字 " + rows.size());
                }
            } catch (Throwable ignored) {
            }
        }
        if (!fromService && ctx instanceof Activity) {
            try {
                Activity activity = (Activity) ctx;
                View decor = activity.getWindow() == null ? null
                        : activity.getWindow().getDecorView();
                // 只取前 10：消息页是「谁刚发消息谁排最上面」，
                // 取前 10 就等于「最近在聊的 10 个群」。以前全取，几十个群混在一起，
                // 加上历史缓存里的脏名字，用户根本认不出哪个是哪个。
                java.util.List<MessageListScanner.Item> scanned = MessageListScanner.scan(decor, 0);
                scannedCount = scanned.size();
                StringBuilder probe = new StringBuilder();
                for (MessageListScanner.Item item : scanned) {
                    if (probe.length() > 0) probe.append(" / ");
                    probe.append(item.name);
                }
                Logs.add("大肥鱼按群：消息页读到 " + scannedCount + " 个" 
                        + (probe.length() > 0 ? "：" + probe : "（读不到列表，改用历史记录）"));
                // 结构诊断只在排查时打开，平时别在主线程遍历整棵树
                for (MessageListScanner.Item item : scanned) {
                    // 这个抖音版本（41.3）的会话行是 Flare 虚拟节点，行容器描述只有
                    // 「在线」，真实群名读不到。读不到就别硬塞 —— 硬塞的结果就是
                    // 整列变成「在线」，也就是用户说的「我根本没有叫在线的群」。
                    // 名字统一从「进过这个群时记下来的标题」里取，那个一定准。
                    if ("在线".equals(item.name)) {
                        continue;
                    }
                    String cleanName = MessageListScanner.normalize(item.name);
                    if (!MessageListScanner.plausibleName(cleanName)) {
                        continue;
                    }
                    String id = idByName.get(cleanName);
                    if (id == null) {
                        id = looseMatch(seen, cleanName);
                    }
                    // 同一个会话只留一行：以前同一群会因为名字变了出现两行，
                    // 一行开一行关，看着就是「重复识别」。
                    if (id != null && usedIds.contains(id)) {
                        continue;
                    }
                    // 第三个字段是这一行在屏幕上的 y：还没绑定 id 的时候，
                    // 靠它替用户点一下这一行，进群把 id 认下来。
                    rows.add(new String[]{cleanName, id, String.valueOf(item.top)});
                    if (id != null) {
                        usedIds.add(id);
                        // 顺手把历史里记错的名字改成消息页上的真名。
                        // 「在线」这种假名字就是以前抓错留下的，不清掉它会一直排在最前面，
                        // 用户看到的就是「我根本没有一个叫在线的群」。
                        Config.rememberSession(id, cleanName);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 剩下的按「最后活跃时间」补在后面：没滚动到的群、已经开了但暂时没动静的群，
        // 都要在这里出现，否则「明明开了却看不见」会让人以为设置丢了。
        for (java.util.Map.Entry<String, String> e : seen.entrySet()) {
            String allowId = e.getKey();
            if (usedIds.contains(allowId)) {
                continue;
            }
            final String value = MessageListScanner.normalize(e.getValue());
            if (!Config.usableSessionName(value)
                    || !MessageListScanner.plausibleName(value)) {
                continue;   // 「在线」「3条新消息」「@某某」这类历史脏名字，不再显示
            }
            // 这里只补「已经开了」的群。
            //
            // seen 是「历史上见过一次的会话」，退群、改名、曾经的单聊、扫描误读的
            // 都会留在里面。以前靠「名字像不像」来决定列不列，结果列表里冒出用户
            // 根本不认识的会话（原话：「为什么下面会有一个北海？我会话里没这个」）。
            // 现在只认一条硬标准：**在白名单里开着**。已开但不在这屏的群必须列出来，
            // 否则没法关；没开的群一律不列 —— 想看它，用「锁定群 ID」绑一次就好。
            if (!allow.contains(allowId) && !allow.contains("name:" + value)) {
                continue;
            }
            if (!filledNames.add(value)) {
                continue;   // 同一个群名只留一行，避免「两行一开一关」
            }
            if (rows.size() >= 30) {
                break;      // 只看最近活跃的 10 个群，和消息页顶部对得上
            }
            rows.add(new String[]{value, allowId, "0"});
            usedIds.add(allowId);
        }

        // 白名单里还有、但上面两轮都没覆盖到的条目（手填的群号、还没配上名字的会话 id）
        // 必须照样列出来。
        //
        // 不列会出现什么：标题写「现在开着 2 个群」，列表里只有一个 ——
        // 用户以为是设置丢了。实际上另一个是「群号 813035530927」这种还没绑上
        // 会话 id 的条目，靠消息页扫描永远扫不出来。给它一行，至少能看见、能关掉。
        for (String key : allow) {
            if (key == null || key.isEmpty()) {
                continue;
            }
            boolean isName = key.startsWith("name:");
            String pure = isName ? key.substring(5) : key;
            boolean already = isName
                    ? filledNames.contains(MessageListScanner.normalize(pure))
                    : usedIds.contains(pure);
            if (already) {
                continue;
            }
            if (rows.size() >= 40) {
                break;
            }
            String label = isName ? pure : ("群号 " + pure);
            rows.add(new String[]{label, isName ? null : pure, "0"});
            filledNames.add(MessageListScanner.normalize(pure));
            if (!isName) {
                usedIds.add(pure);
            }
        }

        if (rows.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText((CharSequence)"先回到「消息」页再点这个按钮，就能按消息页的顺序列出所有群。");
            empty.setTextSize(2, 12.0f);
            empty.setTextColor(SUB);
            empty.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
            content.addView((View)empty);
        }
        // 点开关要临时关掉弹窗，才能点到底下的会话行
        final Dialog[] sheetHolder = new Dialog[1];
        // 开着的群一多，逐个拨很容易漏一个，结果「以为关了还在回」。
        // 给一个一次全关的口子。
        // 用数组接住这个 TextView：开关拨完必须立刻改数字，否则用户关掉一个，
        // 标题还写着「开着 2 个群」，看起来就像没关成功。
        final TextView[] clearAllRef = new TextView[1];
        final Runnable refreshCount = () -> {
            TextView view = clearAllRef[0];
            if (view == null) {
                return;
            }
            int count = Config.countActiveGroups(allow);
            if (count <= 0) {
                view.setVisibility(View.GONE);
                return;
            }
            view.setVisibility(View.VISIBLE);
            view.setText((CharSequence) ("全部关掉（现在开着 " + count + " 个群）"));
        };
        if (!allow.isEmpty()) {
            TextView clearAll = new TextView(ctx);
            clearAllRef[0] = clearAll;
            refreshCount.run();
            clearAll.setTextSize(2, 12.0f);
            clearAll.setTextColor(0xFFF87171);
            clearAll.setPadding(0, dp(ctx, 2.0f), 0, dp(ctx, 10.0f));
            clearAll.setOnClickListener(v -> {
                allow.clear();
                Config.setFatFishSessionAllow(allow);
                Config.putBooleanFor(Config.KEY_FATFISH_GROUP_REPLY, false);
                Config.putBooleanFor(Config.KEY_FATFISH_ALL, false);
                Logs.add("大肥鱼按群：已全部关闭，总开关一起关掉");
                if (sheetHolder[0] != null) {
                    sheetHolder[0].dismiss();
                }
                android.widget.Toast.makeText(ctx, (CharSequence)"已全部关闭，不会再自动回复",
                        android.widget.Toast.LENGTH_SHORT).show();
            });
            content.addView((View)clearAll);
        }
        // 手动绑群号：有些群在消息列表里没露过面（被折叠、太久没动静），
        // 面板列不出来，但用户手上有群号。像 QQ 一样直接填号就能绑，
        // 不用先进群，也不用等它来一条消息。
        TextView manualBind = new TextView(ctx);
        manualBind.setText((CharSequence)"手动填群号绑定");
        manualBind.setTextSize(2, 12.0f);
        manualBind.setTextColor(0xFF60A5FA);
        manualBind.setPadding(0, dp(ctx, 2.0f), 0, dp(ctx, 10.0f));
        manualBind.setOnClickListener(v -> showBindByIdDialog(ctx, allow));
        content.addView((View)manualBind);

        // 一键把屏幕上这些群的真实会话 id 认下来（点进去读 id 再退回来）。
        // 有了 id，群就「锁死」了：以后不管它在不在消息页顶部、名字有没有变，
        // 都能按 id 精确找到它，不用每次翻消息页。
        TextView lockAll = new TextView(ctx);
        lockAll.setText((CharSequence)("锁定当前屏幕的群 ID（点一次，约 " + Math.max(1,
                rows.size()) + " 个 × 4 秒）"));
        lockAll.setTextSize(2, 12.0f);
        lockAll.setTextColor(0xFF34D399);
        lockAll.setPadding(0, dp(ctx, 2.0f), 0, dp(ctx, 12.0f));
        lockAll.setOnClickListener(v -> {
            if (sheetHolder[0] != null) {
                sheetHolder[0].dismiss();
            }
            if (ctx instanceof Activity) {
                SessionBinder.lockScreen((Activity) ctx, rows);
                android.widget.Toast.makeText(ctx,
                        (CharSequence)"开始逐个进群认 ID，别操作手机，约 4 秒一个",
                        android.widget.Toast.LENGTH_LONG).show();
            }
        });
        content.addView((View)lockAll);
        HashSet<String> shownNames = new HashSet<String>();
        int rowCount = 0;
        for (String[] entry : rows) {
            if (rowCount >= 40) break;
            final String name = entry[0];
            final String id = entry[1];
            int parsedTop = 0;
            try {
                parsedTop = Integer.parseInt(entry[2]);
            } catch (Throwable ignored) {
            }
            final int rowTop = parsedTop;
            if (!shownNames.add(name)) continue;
            rowCount++;
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(0);
            row.setGravity(16);
            row.setPadding(0, dp(ctx, 9.0f), 0, dp(ctx, 9.0f));
            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(1);
            row.addView((View)texts, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
            TextView nameView = new TextView(ctx);
            nameView.setText((CharSequence)name);
            nameView.setTextSize(2, 14.0f);
            nameView.setTextColor(TEXT);
            nameView.setMaxLines(1);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView((View)nameView);
            if (id == null) {
                // 消息页上有这个群，但还没收到过它的消息，暂时对不上会话 id。
                // 先用名字记着，等它来一条消息就会自动换成真正的 id。
                TextView badge = new TextView(ctx);
                badge.setText((CharSequence)"拨到开：会自动进群认一次");
                badge.setTextSize(2, 10.0f);
                badge.setTextColor(SUB);
                texts.addView((View)badge);
            } else if (Config.fatFishReplyAll()) {
                TextView badge = new TextView(ctx);
                badge.setText((CharSequence)"全部群模式下都在回");
                badge.setTextSize(2, 10.0f);
                badge.setTextColor(SUB);
                texts.addView((View)badge);
            }
            final String key = id != null ? id : ("name:" + name);
            ToggleSwitch toggle = new ToggleSwitch(ctx);
            // 回读状态必须和回复链路同一套判定：allow 里可能是 name:群名，
            // 也可能只有会话 id，只比一个 key 会把「其实开着」显示成关。
            toggle.setChecked(Config.fatFishSessionOn(id, name));
            toggle.setOnChanged(checked -> {
                if (checked) {
                    // 打开：allow 里 id 和 name:群名 都写一份，同时清掉 deny 里
                    // 这个群的所有形态（含上一次关它留下的 name: 条目）。
                    Config.enableFatFishSession(id, name);
                    allow.add(key);
                } else {
                    // 关掉：写 deny 优先级最高，并把 allow 里同群所有形态删净。
                    Config.forgetFatFishSession(id, name);
                    allow.remove(key);
                }
                Logs.add("大肥鱼按群：" + name + " → " + (checked ? "开" : "关")
                        + (checked ? "" : "（明确关闭，全部群模式下也不回）"));
                // 拨完立刻改标题上的数字：不同步的话，用户关掉一个，
                // 标题还写着「开着 N 个群」，看起来就像没关成功。
                refreshCount.run();
                // 还没绑定会话 id：替用户点进这个群一次，把 id 认下来
                if (checked && id == null && rowTop > 0 && ctx instanceof Activity) {
                    Activity activity = (Activity) ctx;
                    if (sheetHolder[0] != null) {
                        sheetHolder[0].dismiss();
                    }
                    SessionBinder.learn(activity, name, rowTop);
                }
            });
            row.addView((View)toggle, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(dp(ctx, 48.0f), dp(ctx, 28.0f)));
            content.addView((View)row);
            content.addView(divider(ctx));
        }
        TextView rateLabel = new TextView(ctx);
        rateLabel.setText((CharSequence)"回复频率");
        rateLabel.setTextSize(2, 12.0f);
        rateLabel.setTextColor(SUB);
        rateLabel.setPadding(0, dp(ctx, 12.0f), 0, dp(ctx, 8.0f));
        content.addView((View)rateLabel);
        LinearLayout linearLayout = new LinearLayout(ctx);
        linearLayout.setOrientation(0);
        String[] names = new String[]{"每条都回", "三到五条回一次", "十几条回一次"};
        TextView[] chips = new TextView[names.length];
        for (int i = 0; i < names.length; ++i) {
            int value = i;
            TextView chip = new TextView(ctx);
            chip.setText((CharSequence)names[i]);
            chip.setTextSize(2, 12.0f);
            chip.setGravity(17);
            chip.setPadding(dp(ctx, 6.0f), dp(ctx, 11.0f), dp(ctx, 6.0f), dp(ctx, 11.0f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1.0f);
            lp.rightMargin = dp(ctx, 8.0f);
            chip.setLayoutParams((ViewGroup.LayoutParams)lp);
            chips[i] = chip;
            chip.setOnClickListener(v -> {
                Config.putIntFor("fatfish_group_rate", value);
                for (int k = 0; k < chips.length; ++k) {
                    styleChip(chips[k], k == value);
                }
            });
            linearLayout.addView((View)chip);
        }
        for (int k = 0; k < chips.length; ++k) {
            styleChip(chips[k], k == Config.fatFishGroupRate());
        }
        content.addView((View)linearLayout);
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"只列出消息页当前显示的群，往下滑一屏再打开能看到更多。自动回复需要停在该群里才能发出去，不会发错会话。");
        tip.setTextSize(2, 10.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
        tip.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 4.0f));
        content.addView((View)tip);
        sheetHolder[0] = sheet(ctx, "", (View)content, null, null, null, null);
    }

    /** 会话大肥鱼（聊天页右下角按钮）：只管当前这个群/私聊，别的会话不受影响。 */
    /**
     * 会话大肥鱼（聊天页右下角按钮弹出的那个）：只针对当前这个群/私聊。
     *
     * <p>和消息页的「全部群」是两套东西：这里改的只是当前会话的白名单，
     * 换到别的群/私聊各管各的，互不影响。
     */
    /**
     * 会话大肥鱼（聊天页右下角按钮弹出的那个）：只针对当前这个群/私聊。
     *
     * <p>排版照旧版走：标题 + 右上角开关、红色状态、在本群开启、回复频率、
     * 底部说明。区别是去掉了「取消 / 保存」——开关和频率都是点了立刻生效。
     */
    private static void groupReplyDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 22.0f), dp(ctx, 2.0f), dp(ctx, 22.0f), dp(ctx, 8.0f));

        // 只认页面上真实打开的那个会话：intent / fragment 参数 / 进群时绑定的 id。
        // 以前这里会退到「最后来消息的群」，于是开关被绑到别的群上 ——
        // 用户看到的正是「我在这个群开了，它却不回」。
        final String currentId = GroupAutoReply.pageConversationForDialog(ctx);
        String resolved = GroupAutoReply.currentSessionLabel(ctx);
        if (resolved == null || resolved.trim().isEmpty()) {
            // 名字读不到时，用「这个会话 id 以前记下来的群名」——
            // 只要进过一次，名字就存在本地，不必每次都重新读标题。
            resolved = Config.sessionNameOf(currentId);
        }
        String name = (resolved == null || resolved.trim().isEmpty())
                ? "这个会话" : resolved.trim();
        final boolean group = GroupAutoReply.currentIsGroupOnPage(ctx);
        // 群聊显示「群名 (183)」：标题里没带人数就从「183名群友在线」补一个；
        // 私聊只显示对方昵称，不加任何后缀。
        if (group && !name.matches(".*[(（]\\d+[)）].*")) {
            String count = GroupAutoReply.memberCountOnPage(ctx);
            if (count != null && !count.isEmpty()) {
                name = name + " (" + count + ")";
            }
        }
        final String label = name;
        final String kind = group ? "群" : "私聊";
        // 这里已经拿到页面上真实的群名/昵称了，顺手记一笔：
        // 消息页的按群列表就靠这份名字，不然只能显示 id 尾号。
        if (currentId != null && !currentId.isEmpty() && Config.usableSessionName(label)) {
            // 只存「群名」，不带「(37)」：人数会变，存进去之后
            // 白名单里 name:群名 的开关就再也对不上了。
            Config.rememberSession(currentId, GroupAutoReply.nameOnly(label));
        }
        final boolean[] enabled = new boolean[]{currentId != null && !currentId.isEmpty()
                && Config.fatFishSessionOn(currentId, GroupAutoReply.nameOnly(label))};

        // 标题行：左边标题，右上角就是那个大开关
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(0);
        head.setGravity(16);
        TextView title = new TextView(ctx);
        title.setText("会话大肥鱼");
        title.setTextSize(2, 19.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        title.setLetterSpacing(-0.01f);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));

        final ToggleSwitch toggle = new ToggleSwitch(ctx);
        toggle.setChecked(enabled[0]);
        head.addView(toggle, new LinearLayout.LayoutParams(dp(ctx, 54.0f), dp(ctx, 32.0f)));
        content.addView(head);

        final TextView state = new TextView(ctx);
        state.setTextSize(2, 13.0f);
        state.setTypeface(medium());
        state.setPadding(0, dp(ctx, 10.0f), 0, dp(ctx, 16.0f));
        content.addView(state);

        final Runnable refresh = () -> {
            state.setText(enabled[0] ? "已开启 · 只回这个" + kind : "未开启 · 不会自动回");
            state.setTextColor(enabled[0] ? ACCENT : SUB);
            toggle.setChecked(enabled[0]);
        };
        refresh.run();

        if (currentId == null || currentId.isEmpty()) {
            toggle.setEnabled(false);
            toggle.setAlpha(0.45f);
            TextView tipOnly = new TextView(ctx);
            tipOnly.setText("还没收到这个" + kind + "的消息，先等一条新消息进来，再回来开启。");
            tipOnly.setTextSize(2, 12.0f);
            tipOnly.setTextColor(SUB);
            tipOnly.setLineSpacing(dp(ctx, 3.0f), 1.0f);
            content.addView(tipOnly);
            sheet(ctx, "", content, null, null, null, null);
            return;
        }

        // 开关、这一行、频率：全都是点了立刻写盘，没有保存按钮
        final Runnable apply = () -> {
            // 一个群只有一个权威状态：
            //   开 = 从 deny 里摘掉 + 在 allow 里（id 和 name: 两种写法都写，换 id 形态也認得）；
            //   关 = 写进 deny + 把 allow 里所有同义写法清干净。
            //
            // 以前关闭只删 allow，而「全部群都接」打开时真正生效的是 deny ——
            // 于是「明明关了它还在这个群回话」，看起来像有残留。
            if (enabled[0]) {
                Config.allowFatFishSession(currentId, label);
            } else {
                Config.forgetFatFishSession(currentId, label);
            }
            // 以盘上的结果为准刷新，不拿本地快照猜。
            enabled[0] = Config.fatFishSessionOn(currentId, GroupAutoReply.nameOnly(label));
            refresh.run();
            Logs.add("会话大肥鱼：" + label + " → " + (enabled[0] ? "开启" : "关闭")
                    + "（id=" + tail(currentId) + "）");
            // 关掉这个开关时，AI 可能刚好把输入框点开了 —— 软键盘还挂在页面上，
            // 用户按返回第一下只会收起输入法，看起来就是「开关关了还是返回不了」。
            if (!enabled[0]) {
                GroupAutoReply.hideIme();
            }
            com.doudi.module.hook.SessionPatrol.syncWithConfig();
        };

        toggle.setOnChanged(checked -> {
            enabled[0] = checked;
            apply.run();
        });

        LinearLayout openRow = new LinearLayout(ctx);
        openRow.setOrientation(0);
        openRow.setGravity(16);
        openRow.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));
        LinearLayout openText = new LinearLayout(ctx);
        openText.setOrientation(1);
        TextView openTitle = new TextView(ctx);
        // 这一行主标题直接放会话名：群聊是「群名 (183)」，私聊是对方昵称
        openTitle.setText(label);
        openTitle.setTextSize(2, 17.0f);
        openTitle.setTextColor(TEXT);
        openTitle.setTypeface(medium());
        openTitle.setMaxLines(1);
        openTitle.setEllipsize(TextUtils.TruncateAt.END);
        openText.addView(openTitle);
        openRow.addView(openText, new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView openArrow = new TextView(ctx);
        openArrow.setText("›");
        openArrow.setTextSize(2, 20.0f);
        openArrow.setTextColor(SUB);
        openRow.addView(openArrow);
        // 这一行以前点一下也会开关（和大开关重复，容易误关）。现在点它的用途是
        // 「给这个会话起个名字」—— 抖音 41.5 的聊天页标题是画在画布上的，
        // 读不到文字，名字只能由用户补一次；补完就永久记住，按群名绑定就够了。
        final TextView openTitleView = openTitle;
        openRow.setOnClickListener(v -> {
            if (currentId == null || currentId.isEmpty()) {
                return;
            }
            if (Config.usableSessionName(label)) {
                android.widget.Toast.makeText(ctx, (CharSequence)"已经记住了群名：" + label,
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            showRenameSessionDialog(ctx, currentId, nameView -> {
                openTitleView.setText(nameView);
                state.setText(enabled[0] ? "已开启 · 只回这个" + kind : "未开启 · 不会自动回");
            });
        });
        content.addView(openRow);

        TextView rateLabel = new TextView(ctx);
        rateLabel.setText("回复频率");
        rateLabel.setTextSize(2, 12.0f);
        rateLabel.setTextColor(SUB);
        rateLabel.setPadding(0, dp(ctx, 10.0f), 0, dp(ctx, 8.0f));
        content.addView(rateLabel);

        LinearLayout chipRow = new LinearLayout(ctx);
        chipRow.setOrientation(0);
        final String[] rateNames = {"每条都回", "三到五条回一次", "十几条回一次"};
        final TextView[] chips = new TextView[rateNames.length];
        for (int i = 0; i < rateNames.length; ++i) {
            final int value = i;
            TextView chip = new TextView(ctx);
            chip.setText(rateNames[i]);
            chip.setTextSize(2, 13.0f);
            chip.setGravity(17);
            chip.setPadding(dp(ctx, 6.0f), dp(ctx, 9.0f), dp(ctx, 6.0f), dp(ctx, 9.0f));
            chip.setMaxLines(2);
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
            if (i > 0) {
                chipLp.leftMargin = dp(ctx, 8.0f);
            }
            chip.setLayoutParams(chipLp);
            chips[i] = chip;
            chip.setOnClickListener(v -> {
                store.putInt(Config.KEY_FATFISH_GROUP_RATE, value);
                for (int k = 0; k < chips.length; ++k) {
                    styleChip(chips[k], k == value);
                }
            });
            chipRow.addView(chip);
        }
        for (int k = 0; k < chips.length; ++k) {
            styleChip(chips[k], k == Config.fatFishGroupRate());
        }
        content.addView(chipRow);

        TextView tip = new TextView(ctx);
        tip.setText("每个" + kind + "单独管：在哪个" + kind + "开，就只回哪个" + kind + "。\n"
                + "触发时会在输入框填一句短话并点「发送」，所以要在" + kind + "里停着。");
        tip.setTextSize(2, 10.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing(dp(ctx, 3.0f), 1.0f);
        tip.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 2.0f));
        content.addView(tip);

        sheet(ctx, "", content, null, null, null, null);
    }

    private static void sessionPicker(Context ctx, Store store) {
        if (Config.groupReplyFixing()) {
            fixingTip(ctx);
            return;
        }
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        Map<String, String> seen = Config.fatFishSeenSessions();
        Set<String> selected = Config.fatFishSessionAllow();
        if (seen.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText((CharSequence)"还没有记录到任何会话。\n先去各群聊/私聊里待一会儿（有新消息进来就会被记下），再回来这里就能勾选。");
            empty.setTextSize(2, 12.0f);
            empty.setTextColor(SUB);
            empty.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
            content.addView((View)empty);
            sheet(ctx, "选择会话", (View)content, "关闭", null, null, null);
            return;
        }
        LinkedHashSet<String> working = new LinkedHashSet<String>(selected);
        String currentId = GroupAutoReply.currentConversationId();
        String currentName = GroupAutoReply.currentConversationName();
        if (currentId != null && !currentId.isEmpty()) {
            boolean checked2 = working.contains(currentId);
            String label = currentName == null || currentName.isEmpty() ? "会话 " + tail(currentId) : currentName;
            content.addView(sessionRow(ctx, "当前会话 · " + label, tail(currentId), checked2, on -> {
                if (on.booleanValue()) {
                    working.add(currentId);
                } else {
                    working.remove(currentId);
                }
                // 点一下立刻写盘：这个弹窗没有保存按钮，退出就是确认
                Config.setFatFishSessionAllow(working);
            }));
            TextView only = new TextView(ctx);
            only.setText((CharSequence)"只回这个会话");
            only.setTextSize(2, 12.0f);
            only.setTextColor(ACCENT);
            only.setPadding(dp(ctx, 6.0f), dp(ctx, 2.0f), dp(ctx, 6.0f), dp(ctx, 8.0f));
            only.setOnClickListener(v -> {
                working.clear();
                working.add(currentId);
                Config.setFatFishSessionAllow(working);
                Toast.makeText((Context)ctx, (CharSequence)("已设为只回「" + label + "」"), (int)0).show();
            });
            content.addView((View)only);
            content.addView(divider(ctx));
        }
        for (Map.Entry<String, String> entry : seen.entrySet()) {
            if (currentId != null && currentId.equals(entry.getKey())) continue;
            String id = entry.getKey();
            String name = entry.getValue();
            String label = name == null || name.isEmpty() ? "会话 " + tail(id) : name;
            content.addView(sessionRow(ctx, label, tail(id), working.contains(id), checked -> {
                if (checked.booleanValue()) {
                    working.add(id);
                } else {
                    working.remove(id);
                }
                Config.setFatFishSessionAllow(working);
                Logs.add("会话自动回复：当前名单 " + working.size() + " 个");
            }));
        }
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"勾上哪些群，大肥鱼就只在那些群回话。\n一个都不勾 = 全部停止，不会再自动回复。");
        tip.setTextSize(2, 10.0f);
        tip.setTextColor(SUB);
        tip.setPadding(0, dp(ctx, 10.0f), 0, 0);
        content.addView((View)tip);
        // 没有保存按钮：每次勾选都已经写盘，点「关闭」就是退出
        sheet(ctx, "选择会话", (View)content, "关闭", null, null, null);
    }

    private static View sessionRow(Context ctx, String title, String sub, boolean checked, Consumer<Boolean> onChange) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(dp(ctx, 4.0f), dp(ctx, 11.0f), dp(ctx, 4.0f), dp(ctx, 11.0f));
        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(1);
        row.addView((View)texts, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView name = new TextView(ctx);
        name.setText((CharSequence)title);
        name.setTextSize(2, 14.0f);
        name.setTextColor(TEXT);
        texts.addView((View)name);
        TextView idView = new TextView(ctx);
        idView.setText((CharSequence)sub);
        idView.setTextSize(2, 10.0f);
        idView.setTextColor(SUB);
        texts.addView((View)idView);
        boolean[] state = new boolean[]{checked};
        TextView mark = new TextView(ctx);
        mark.setText((CharSequence)(checked ? "✓" : ""));
        mark.setTextSize(2, 16.0f);
        mark.setTextColor(ACCENT);
        mark.setMinWidth(dp(ctx, 26.0f));
        mark.setGravity(17);
        row.addView((View)mark);
        row.setOnClickListener(v -> {
            state[0] = !state[0];
            mark.setText((CharSequence)(state[0] ? "✓" : ""));
            onChange.accept(state[0]);
        });
        return row;
    }

    private static String tail(String id) {
        if (id == null) {
            return "";
        }
        return id.length() <= 6 ? id : id.substring(id.length() - 6);
    }

    private static void adRecordsDialog(Context ctx) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 6.0f), dp(ctx, 20.0f), dp(ctx, 6.0f));
        List<String> records = AdModeHook.records();
        if (records.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText((CharSequence)"还没有记录。\n把「广告模式」打开，回信息流刷一会儿，遇到 0.01 类广告会自动记在这里。");
            empty.setTextSize(2, 12.0f);
            empty.setTextColor(SUB);
            empty.setLineSpacing((float)dp(ctx, 4.0f), 1.0f);
            content.addView((View)empty);
        } else {
            for (String line : records) {
                TextView row = new TextView(ctx);
                row.setText((CharSequence)line);
                row.setTextSize(2, 13.0f);
                row.setTextColor(TEXT);
                row.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
                row.setPadding(0, dp(ctx, 9.0f), 0, dp(ctx, 9.0f));
                content.addView((View)row);
                content.addView(divider(ctx));
            }
        }
        sheet(ctx, "0.01 广告记录", (View)content, "关闭", null, "清空", () -> {
            AdModeHook.clearRecords();
            Logs.add("0.01 广告记录已清空");
        });
    }

    private static void commentSettingsDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        View cmtFollowRow = toggleRow(ctx, store, "follow_persona", "跟随人设性格",
                "点赞 / 评论 / 看多久都由它的性格随机决定，不看固定概率", null,
                PanelBuilder::refreshFollowCollapse);
        content.addView(cmtFollowRow);
        String[] modes = new String[]{"video", "reply", "mix"};
        String current = Config.commentTarget();
        int selected = 2;
        for (int i = 0; i < modes.length; ++i) {
            if (!modes[i].equals(current)) continue;
            selected = i;
        }
        TextView today = new TextView(ctx);
        today.setText((CharSequence)("今日已评 " + Config.commentUsedToday() + " 条 · 每次运行的上限见下面 · 当前：" + Config.commentTargetName()));
        today.setTextSize(2, 12.0f);
        today.setTextColor(SUB);
        today.setPadding(0, 0, 0, dp(ctx, 4.0f));
        content.addView((View)today);
        int[] target = choiceRow(ctx, content, "评论发到哪", new String[]{"只评视频", "只回复评论", "混合随机"}, selected);
        TextView targetHint = new TextView(ctx);
        targetHint.setText((CharSequence)"只评视频：全场都看得见的一级评论。\n只回复评论：挂在别人楼层下面，曝光小，更像闲聊；找不到可回复的会跳过。\n混合随机：按下面的占比每次真随机抽一个。");
        targetHint.setTextSize(2, 11.0f);
        targetHint.setTextColor(SUB);
        targetHint.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        targetHint.setPadding(0, dp(ctx, 6.0f), 0, 0);
        content.addView((View)targetHint);
        EditText replyPercent = numberField(ctx, content, "混合时回复占比（%）", store.getInt("reply_percent", 35), "35 表示十条里大约三条半是回复别人；0=全评视频，100=全回复");
        EditText skipTop = numberField(ctx, content, "回复时跳过最上面几条（0-6）", store.getInt("reply_skip_top", 2), "跳过置顶/热评，免得老回复同一个人");
        int[] rateMode = choiceRow(ctx, content, "评论概率怎么取", new String[]{"随机区间", "固定值"}, Config.commentRateRandom() ? 0 : 1);
        EditText rateMin = numberField(ctx, content, "随机下限（%）", store.getInt("comment_min", 5), "每次评论前在这个区间里重新摇一个概率");
        EditText rateMax = numberField(ctx, content, "随机上限（%）", store.getInt("comment_max", 12), "上下限可以按自己的节奏调，比如 3~8 更保守");
        EditText rateFixed = numberField(ctx, content, "固定概率（%）", store.getInt("flow_comment_rate", 8), "只有选「固定值」时才用这一项");
        EditText max = numberField(ctx, content, "每次运行最多评几条（1-30）", store.getInt("fatfish_comment_max", 3), "不是每天上限：刷多久就按这个数摊开，随机落在整段时间里");
        EditText browse = numberField(ctx, content, "评论前先翻几条评论", store.getInt("browse_times", 2), "先往下滑看看别人说什么再评，填 0 就是不翻");
        EditText commentGap = numberField(ctx, content, "两条评论最短间隔（秒）", store.getInt("comment_gap_sec", 20), "太密会被风控当成脚本；一条评论从开面板到发送要十几步，15~30 秒比较稳");
        CheckBox sensitive = new CheckBox(ctx);
        sensitive.setText((CharSequence)"敏感话题不接（涉政 / 民族 / 灾祸类）");
        sensitive.setTextSize(2, 13.0f);
        sensitive.setTextColor(SUB);
        sensitive.setChecked(Config.sensitiveFilter());
        sensitive.setPadding(0, dp(ctx, 10.0f), 0, 0);
        content.addView((View)sensitive);
        TextView sensitiveHint = new TextView(ctx);
        sensitiveHint.setText((CharSequence)"命中就直接换下一条，不发也不回复。这类内容最容易招限流，一句玩笑的代价可能是整个号被压流量。");
        sensitiveHint.setTextSize(2, 11.0f);
        sensitiveHint.setTextColor(HINT);
        sensitiveHint.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        sensitiveHint.setPadding(0, dp(ctx, 4.0f), 0, 0);
        content.addView((View)sensitiveHint);
        CheckBox replyAi = new CheckBox(ctx);
        replyAi.setText((CharSequence)"回复时让 AI 针对原话重写内容");
        replyAi.setTextSize(2, 13.0f);
        replyAi.setTextColor(SUB);
        replyAi.setChecked(Config.replyAi());
        replyAi.setPadding(0, dp(ctx, 12.0f), 0, 0);
        content.addView((View)replyAi);
        TextView aiHint = new TextView(ctx);
        aiHint.setText((CharSequence)"开着：先读被回复的那句话，再问一次 AI 写一句贴合的回复（多一次请求，约 1~3 秒）。关掉：用本地短句兜底，快但内容比较空。");
        aiHint.setTextSize(2, 11.0f);
        aiHint.setTextColor(HINT);
        aiHint.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        aiHint.setPadding(0, dp(ctx, 4.0f), 0, 0);
        content.addView((View)aiHint);
        bindFollowCollapse(content, cmtFollowRow);
        sheet(ctx, "评论设置", (View)content, "取消", null, "保存", () -> {
            int replyValue = Math.max(0, Math.min(100, parseInt(replyPercent, 35)));
            int skipValue = Math.max(0, Math.min(6, parseInt(skipTop, 2)));
            int minValue = Math.max(0, Math.min(100, parseInt(rateMin, 5)));
            int maxRate = Math.max(minValue, Math.min(100, parseInt(rateMax, 12)));
            int fixedValue = Math.max(0, Math.min(100, parseInt(rateFixed, 8)));
            int maxValue = Math.max(1, Math.min(30, parseInt(max, 3)));
            int browseValue = Math.max(0, Math.min(6, parseInt(browse, 2)));
            String mode = modes[Math.max(0, Math.min(modes.length - 1, target[0]))];
            store.putString("comment_target", mode);
            store.putInt("reply_percent", replyValue);
            store.putInt("reply_skip_top", skipValue);
            store.putBoolean("reply_ai", replyAi.isChecked());
            store.putString("comment_mode", rateMode[0] == 0 ? "random" : "fixed");
            store.putInt("comment_min", minValue);
            store.putInt("comment_max", maxRate);
            store.putInt("flow_comment_rate", fixedValue);
            store.putInt("fatfish_comment_max", maxValue);
            store.putInt("browse_times", Math.max(1, browseValue));
            store.putBoolean("browse_comments", browseValue > 0);
            int gapSec = Math.max(5, Math.min(900, parseInt(commentGap, 20)));
            store.putInt("comment_gap_sec", gapSec);
            store.putBoolean("sensitive_filter", sensitive.isChecked());
            Logs.add("评论设置 = " + Config.commentTargetName()
                    + " / " + (rateMode[0] == 0 ? "概率随机 " + minValue + "~" + maxRate + "%"
                    : "概率固定 " + fixedValue + "%")
                    + " / 每次最多 " + maxValue + " 条 / 先翻 " + browseValue + " 条"
                    + " / 间隔 " + gapSec + " 秒"
                    + " / 敏感过滤 " + (sensitive.isChecked() ? "开" : "关")
                    + " / AI重写 " + (replyAi.isChecked() ? "开" : "关"));
        });
    }


    /**
     * 把弹窗里「跟随人设」之外的内容按开关状态收起。
     *
     * <p>开关打开时那些概率、时长、条数全都不参与决策，留着只会让人以为还要填——
     * 收起比灰掉更干净，一眼就知道「现在听性格的，不用管这些」。
     */
    /**
     * 跟随人设时同步的一组「没有规律」参数。
     *
     * <p>不管从哪个开关打开跟随人设都要同步一次 —— 否则从「自动点赞」拨开时，
     * 评论对象还停在「只评视频」、评论概率还是 100%，看着像跟随人设没起作用。
     */
    private static void applyFollowPreset(Store store) {
        store.putString("comment_target", "mix");
        store.putInt("reply_percent", 40);
        store.putString("comment_mode", "random");
        store.putInt("comment_min", 5);
        store.putInt("comment_max", 20);
        store.putString("like_mode", "random");
        store.putInt("like_min", 15);
        store.putInt("like_max", 45);
        store.putInt("like_gap_sec", 8);
        store.putInt("comment_gap_sec", 18);
        store.putBoolean("browse_comments", true);
        store.putInt("browse_times", 2);
        Logs.add("跟随人设：已同步 —— 点赞 15~45% 随机 · 评论 5~20% 随机 · "
                + "评论对象混合 · 赞不赞 / 接不接话由 AI 按性格定");
    }

    private static void bindFollowCollapse(final LinearLayout content, final View followRow) {
        final Runnable apply = () -> {
            boolean on = Config.followPersona();
            for (int i = 0; i < content.getChildCount(); i++) {
                View child = content.getChildAt(i);
                if (child != followRow) {
                    child.setVisibility(on ? View.GONE : View.VISIBLE);
                }
            }
        };
        apply.run();
        // 供开关回调使用：外面用 setOnApplyListener 那样传不进来，这里直接用标记位+监听
        sFollowCollapse = apply;
    }

    private static Runnable sFollowCollapse;

    /** 重新算一次收起状态（开关拨完调用）。 */
    private static void refreshFollowCollapse() {
        Runnable apply = sFollowCollapse;
        if (apply != null) {
            apply.run();
        }
    }

    /**
     * 名字对不上时再宽一点找一次。
     *
     * <p>历史里记的名字常带人数后缀或半个标题（「元气前传 (34)」「元气前传2」），
     * 归一化只抹掉了人数，还是有差。这里做「一个包含另一个」的兜底，
     * 但要求较短的那个至少 4 个字、并且只有一个候选 —— 宁可对不上，
     * 也不能把开关绑到别的群上去。
     */
    private static String looseMatch(java.util.Map<String, String> seen, String name) {
        if (name == null || name.length() < 4) {
            return null;
        }
        String hit = null;
        for (java.util.Map.Entry<String, String> e : seen.entrySet()) {
            String recorded = MessageListScanner.normalize(e.getValue());
            if (recorded.length() < 4) {
                continue;
            }
            if (!recorded.contains(name) && !name.contains(recorded)) {
                continue;
            }
            if (hit != null) {
                return null;    // 多个候选，不敢猜
            }
            hit = e.getKey();
        }
        return hit;
    }

    private static void likeSettingsDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        // 同一个开关在三个弹窗里都有，拨哪个都一样：它管的是「听不听性格」，
        // 不是「点赞开不开」，所以放在这里比藏在自动刷里合理。
        View likeFollowRow = toggleRow(ctx, store, "follow_persona", "跟随人设性格",
                "点赞 / 评论 / 看多久都由它的性格随机决定，不看固定概率", null,
                PanelBuilder::refreshFollowCollapse);
        content.addView(likeFollowRow);
        int[] mode = choiceRow(ctx, content, "点赞概率怎么取", new String[]{"随机区间", "固定值"}, Config.likeRateRandom() ? 0 : 1);
        EditText min = numberField(ctx, content, "随机下限（%）", store.getInt("like_min", 15), "每条视频前在这个区间里重新摇一个概率");
        EditText max = numberField(ctx, content, "随机上限（%）", store.getInt("like_max", 35), "比如 10~30，看起来比固定一个数自然");
        EditText fixed = numberField(ctx, content, "固定概率（%）", store.getInt("flow_like_rate", 25), "只有选「固定值」时才用这一项");
        EditText likeCap = numberField(ctx, content, "本次运行最多点几个（0 = 不限）", store.getInt("like_max_per_run", 0), "防止一轮点太多：填 20 就是赞满 20 个以后不再点");
        EditText likeGap = numberField(ctx, content, "两次点赞最短间隔（秒）", store.getInt("like_gap_sec", 8), "连着点是最像机器的行为之一，建议 6~15 秒");
        TextView hint = new TextView(ctx);
        hint.setText((CharSequence)"点赞还要过 AI 那关：它觉得好才点，这里只是上限概率。\n不想点赞直接把「自动点赞」关掉即可。");
        hint.setTextSize(2, 11.0f);
        hint.setTextColor(HINT);
        hint.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        hint.setPadding(0, dp(ctx, 8.0f), 0, 0);
        content.addView((View)hint);
        bindFollowCollapse(content, likeFollowRow);
        sheet(ctx, "点赞设置", (View)content, "取消", null, "保存", () -> {
            int minValue = Math.max(0, Math.min(100, parseInt(min, 15)));
            int maxValue = Math.max(minValue, Math.min(100, parseInt(max, 35)));
            int fixedValue = Math.max(0, Math.min(100, parseInt(fixed, 25)));
            store.putString("like_mode", mode[0] == 0 ? "random" : "fixed");
            store.putInt("like_min", minValue);
            store.putInt("like_max", maxValue);
            store.putInt("flow_like_rate", fixedValue);
            int capValue = Math.max(0, Math.min(500, parseInt(likeCap, 0)));
            int gapValue = Math.max(0, Math.min(600, parseInt(likeGap, 8)));
            store.putInt("like_max_per_run", capValue);
            store.putInt("like_gap_sec", gapValue);
            Logs.add("点赞设置 = " + (mode[0] == 0 ? "概率随机 " + minValue + "~" + maxValue + "%" : "概率固定 " + fixedValue + "%")
                    + " / 本轮上限 " + (capValue == 0 ? "不限" : capValue + " 个")
                    + " / 间隔 " + gapValue + " 秒");
        });
    }

    private static int[] choiceRow(Context ctx, LinearLayout parent, String label, String[] titles, int selected) {
        int i;
        TextView title = new TextView(ctx);
        title.setText((CharSequence)label);
        title.setTextSize(2, 12.0f);
        title.setTextColor(SUB);
        title.setPadding(0, dp(ctx, 10.0f), 0, 0);
        parent.addView((View)title);
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(0);
        bar.setPadding(0, dp(ctx, 8.0f), 0, 0);
        parent.addView((View)bar);
        int[] state = new int[]{Math.max(0, Math.min(titles.length - 1, selected))};
        ArrayList<TextView> chips = new ArrayList<TextView>();
        for (i = 0; i < titles.length; ++i) {
            int index = i;
            TextView chip = new TextView(ctx);
            chip.setText((CharSequence)titles[i]);
            chip.setTextSize(2, 13.0f);
            chip.setGravity(17);
            chip.setPadding(dp(ctx, 12.0f), dp(ctx, 9.0f), dp(ctx, 12.0f), dp(ctx, 9.0f));
            chip.setOnClickListener(v -> {
                state[0] = index;
                for (int j = 0; j < chips.size(); ++j) {
                    styleChip((TextView)chips.get(j), j == state[0]);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1.0f);
            if (i > 0) {
                lp.leftMargin = dp(ctx, 8.0f);
            }
            bar.addView((View)chip, (ViewGroup.LayoutParams)lp);
            chips.add(chip);
        }
        for (i = 0; i < chips.size(); ++i) {
            styleChip((TextView)chips.get(i), i == state[0]);
        }
        return state;
    }

    /**
     * 给会话起名（只起一次）。
     *
     * <p>抖音 41.5 的聊天页把群名画在画布上，视图树里读不到文字，
     * 而会话 id 是能稳定读到的。名字补一次、和 id 一起存下来，
     * 之后面板、日志、白名单全按群名走，id 只在后台用。
     */
    private static void showRenameSessionDialog(Context ctx, String convId,
                                                java.util.function.Consumer<String> onSaved) {
        try {
            final android.widget.EditText input = new android.widget.EditText(ctx);
            input.setHint((CharSequence)"这个群叫什么名字");
            input.setTextSize(2, 14.0f);
            input.setSingleLine(true);
            String known = Config.sessionNameOf(convId);
            if (Config.usableSessionName(known)) {
                input.setText((CharSequence)known);
            }
            android.widget.FrameLayout box = new android.widget.FrameLayout(ctx);
            int pad = dp(ctx, 18.0f);
            box.setPadding(pad, dp(ctx, 6.0f), pad, 0);
            box.addView((View)input);
            new android.app.AlertDialog.Builder(ctx)
                    .setTitle((CharSequence)"给这个群起个名字")
                    .setView((View)box)
                    .setNegativeButton((CharSequence)"取消", null)
                    .setPositiveButton((CharSequence)"保存", (dialog, which) -> {
                        String value = input.getText() == null ? "" : input.getText().toString().trim();
                        if (!Config.usableSessionName(value)) {
                            android.widget.Toast.makeText(ctx, (CharSequence)"名字太短或像界面文字",
                                    android.widget.Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Config.rememberSession(convId, value);
                        Logs.add("会话命名：" + value + " → " + convId);
                        if (onSaved != null) {
                            onSaved.accept(value);
                        }
                    })
                    .show();
        } catch (Throwable ignored) {
        }
    }

    /** 群号太长，只露后 8 位就够认了（和 QQ 群号的展示习惯一致）。 */
    private static String tailOfId(String id) {
        if (id == null || id.isEmpty()) {
            return "未知";
        }
        String digits = id.replaceAll("[^0-9]", "");
        if (digits.length() <= 8) {
            return digits.isEmpty() ? id : digits;
        }
        return digits.substring(digits.length() - 8);
    }

    /**
     * 手动绑群号。
     *
     * <p>为什么需要它：抖音的群号（会话 id）只在两个地方出现 —— 聊天页里、
     * 以及消息对象上，而这两处都要「先遇到这个群」才拿得到。被折叠的群、
     * 很久没动静的群，可能一辈子都不会出现在面板列表里。给一个填号的口子，
     * 和 QQ 加群一个思路：有号就能绑，不用先进群。
     */
    private static void showBindByIdDialog(Context ctx, java.util.Set<String> allow) {
        try {
            final android.widget.EditText input = new android.widget.EditText(ctx);
            input.setHint((CharSequence)"粘贴群号 / 群链接 / 会话 id");
            input.setTextSize(2, 14.0f);
            input.setSingleLine(true);

            android.widget.FrameLayout box = new android.widget.FrameLayout(ctx);
            int pad = dp(ctx, 18.0f);
            box.setPadding(pad, dp(ctx, 6.0f), pad, 0);
            box.addView((View)input);

            new android.app.AlertDialog.Builder(ctx)
                    .setTitle((CharSequence)"绑定群号")
                    .setView((View)box)
                    .setNegativeButton((CharSequence)"取消", null)
                    .setPositiveButton((CharSequence)"绑定", (dialog, which) -> {
                        String raw = input.getText() == null ? "" : input.getText().toString().trim();
                        String id = extractConversationId(raw);
                        if (id == null) {
                            android.widget.Toast.makeText(ctx,
                                    (CharSequence)"没认出群号：请填纯数字，或直接粘贴群链接",
                                    android.widget.Toast.LENGTH_SHORT).show();
                            return;
                        }
                        // 只加这一条，不整份覆盖；同时会把总开关打开
                        Config.addFatFishSession(id);
                        allow.add(id);
                        com.doudi.module.util.Logs.add("大肥鱼按群：手动绑定群号 " + id);
                        android.widget.Toast.makeText(ctx,
                                (CharSequence)("已绑定群号 " + id),
                                android.widget.Toast.LENGTH_SHORT).show();
                    })
                    .show();
        } catch (Throwable t) {
            android.widget.Toast.makeText(ctx, (CharSequence)"打开输入框失败",
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 从用户粘贴的内容里抠出会话 id。
     *
     * <p>三种输入都要认：
     * <ul>
     *   <li>纯群号：{@code 7707986011703247410}</li>
     *   <li>带冒号的会话 id：{@code 0:1:123456:7654321}</li>
     *   <li>群链接：里面通常带 {@code group_id=...} 或一长串数字</li>
     * </ul>
     */
    private static String extractConversationId(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        // 带冒号的形态要整体保留，拆成数字就变成别的 id 了
        java.util.regex.Matcher colon =
                java.util.regex.Pattern.compile("0:1:[0-9]{4,20}:[0-9]{4,20}").matcher(text);
        if (colon.find()) {
            return colon.group();
        }
        // 纯数字（或只夹了空格、横杠）
        String digits = text.replaceAll("[^0-9]", "");
        if (digits.length() >= 6 && digits.length() <= 24 && text.matches("[0-9\\s\\-]+")) {
            return digits;
        }
        // 链接里挑最长的一段数字：群号一定比时间戳、版本号那些长
        String longest = null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[0-9]{9,24}").matcher(text);
        while (m.find()) {
            if (longest == null || m.group().length() > longest.length()) {
                longest = m.group();
            }
        }
        return longest;
    }

    private static void styleChip(TextView chip, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float)dp(chip.getContext(), 999.0f));
        if (active) {
            bg.setColor(ACCENT);
            chip.setTextColor(-1);
        } else {
            bg.setColor(0);
            bg.setStroke(Math.max(1, dp(chip.getContext(), 0.8f)), STROKE);
            chip.setTextColor(SUB);
        }
        chip.setBackground((Drawable)bg);
    }

    private static void adsDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        EditText count = numberField(ctx, content, "每轮看几个广告（1-100）", store.getInt("flow_ads", 15), "刷视频间隙插着看，看完一个自动回信息流");
        TextView hint = new TextView(ctx);
        hint.setText((CharSequence)"建议 10~20 个。连续看太多容易被判异常，收益也会衰减。\n这个数量和「大肥鱼自动刷」里的目标广告数是同一个值。");
        hint.setTextSize(2, 11.0f);
        hint.setTextColor(HINT);
        hint.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        hint.setPadding(0, dp(ctx, 8.0f), 0, 0);
        content.addView((View)hint);
        sheet(ctx, "自动看广告", (View)content, "取消", null, "保存", () -> {
            int value = Math.max(1, Math.min(100, parseInt(count, 15)));
            store.putInt("flow_ads", value);
            Logs.add("自动看广告 = 每轮 " + value + " 个");
        });
    }

    /**
     * 人设选择：固定四项 + 一个「自定义 / 导入」。
     *
     * <p>以前「自定义」和「导入人设 skill」是两行，功能重叠：
     * 一个让你手写，一个让你导文件，其实都是「不用预设，用我自己的」。
     * 现在合成最后一项，点进去既能手写，也能导入 .json。
     */
    private static void personaPicker(Context ctx, Store store, Runnable refresh) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        String current = store.getString("fatfish_preset", "gugu");
        Dialog[] holder = new Dialog[1];
        boolean found = "custom".equals(current);
        java.util.List<PersonaSkill.Skill> skills = PersonaSkill.all(ctx);
        for (PersonaSkill.Skill skill : skills) {
            if (skill.id.equals(current)) {
                found = true;
            }
        }
        if (!found) {
            // 之前选的人设被删了（老铁/技术宅那批），回落到默认的咕咕神，别让面板显示成「自定义」
            current = "gugu";
            store.putString("fatfish_preset", current);
        }
        // 顺序：咕咕神 → 可爱 → 火爆 → 温柔 →（自己导入/AI 写的）→ AI 写人设 → 自定义人设
        for (PersonaSkill.Skill skill : skills) {
            content.addView(personaOption(ctx, store, skill.id, skill.name, skill.desc,
                    skill.id.equals(current), refresh, holder));
        }
        content.addView(aiPersonaOption(ctx, store, refresh, holder));
        content.addView(customPersonaOption(ctx, store, current, refresh, holder));
        holder[0] = sheet(ctx, "选个人设", (View)content, null, null, "关闭", null);
    }

    /** AI 写人设：一句话描述，调接口生成一份 .json，存进本机人设里。 */
    private static View aiPersonaOption(final Context ctx, final Store store,
                                        final Runnable refresh, final Dialog[] holder) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(dp(ctx, 20.0f), dp(ctx, 13.0f), dp(ctx, 20.0f), dp(ctx, 13.0f));
        View bar = new View(ctx);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(0);
        barBg.setCornerRadius((float) dp(ctx, 2.0f));
        LinearLayout.LayoutParams barLp =
                new LinearLayout.LayoutParams(dp(ctx, 3.0f), dp(ctx, 30.0f));
        barLp.rightMargin = dp(ctx, 13.0f);
        row.addView(bar, (ViewGroup.LayoutParams) barLp);
        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(1);
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView title = new TextView(ctx);
        title.setText("AI 写人设");
        title.setTextSize(2, 15.0f);
        title.setTextColor(TEXT);
        texts.addView(title);
        TextView sub = new TextView(ctx);
        sub.setText(PersonaSkill.canAdd(ctx)
                ? "说一句想要什么样，它写一份 .json 存进来"
                : "已满 " + PersonaSkill.MAX_PERSONAS + " 个，删掉一个才能再写");
        sub.setTextSize(2, 11.5f);
        sub.setTextColor(SUB);
        sub.setPadding(0, dp(ctx, 2.0f), 0, 0);
        texts.addView(sub);
        TextView arrow = new TextView(ctx);
        arrow.setText("›");
        arrow.setTextSize(2, 18.0f);
        arrow.setTextColor(SUB);
        row.addView(arrow);
        row.setClickable(true);
        row.setOnClickListener(v -> {
            if (!PersonaSkill.canAdd(ctx)) {
                Toast.makeText(ctx, personaFullTip(), Toast.LENGTH_SHORT).show();
                return;
            }
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            aiPersonaDialog(ctx, store, refresh);
        });
        return row;
    }

    private static String personaFullTip() {
        return "人设最多 " + PersonaSkill.MAX_PERSONAS + " 个，先删掉一个再加";
    }

    /** 最后一项：自定义，点进去选 .json 文件导入。 */
    private static View customPersonaOption(final Context ctx, final Store store,
                                            String current, final Runnable refresh,
                                            final Dialog[] holder) {
        boolean selected = "custom".equals(current);
        String desc = selected ? "已选中 · 点进去换文件" : "自己写 .json 后导入，也可以用现成文件";
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(dp(ctx, 20.0f), dp(ctx, 13.0f), dp(ctx, 20.0f), dp(ctx, 13.0f));
        View bar = new View(ctx);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(selected ? ACCENT : 0);
        barBg.setCornerRadius((float) dp(ctx, 2.0f));
        LinearLayout.LayoutParams barLp =
                new LinearLayout.LayoutParams(dp(ctx, 3.0f), dp(ctx, 30.0f));
        barLp.rightMargin = dp(ctx, 13.0f);
        row.addView(bar, (ViewGroup.LayoutParams) barLp);
        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(1);
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView title = new TextView(ctx);
        title.setText("自定义人设");
        title.setTextSize(2, 15.0f);
        title.setTextColor(TEXT);
        title.setTypeface(selected ? medium() : null);
        texts.addView(title);
        TextView sub = new TextView(ctx);
        sub.setText(desc);
        sub.setTextSize(2, 11.5f);
        sub.setTextColor(SUB);
        sub.setPadding(0, dp(ctx, 2.0f), 0, 0);
        texts.addView(sub);
        TextView arrow = new TextView(ctx);
        arrow.setText("›");
        arrow.setTextSize(2, 18.0f);
        arrow.setTextColor(SUB);
        row.addView(arrow);
        row.setOnClickListener(v -> {
            if (!PersonaSkill.canAdd(ctx)) {
                Toast.makeText(ctx, personaFullTip(), Toast.LENGTH_SHORT).show();
                return;
            }
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            customPersonaDialog(ctx, store, refresh);
        });
        return row;
    }

    /**
     * 自定义人设：不再提供手写输入框，直接走文件导入。
     *
     * <p>人设 skill 是带结构的 json，手写很容易写成半截、字段对不上；统一从文件导入，
     * 导入那一刻就落库并立刻生效，也就没有「填了没保存」这种中间态了。
     */
    private static void customPersonaDialog(final Context ctx, final Store store,
                                            final Runnable refresh) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 4.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));

        TextView tip = new TextView(ctx);
        tip.setText("直接导入现成的 .json 人设 skill。");
        tip.setTextSize(2, 11.5f);
        tip.setTextColor(SUB);
        tip.setLineSpacing(dp(ctx, 3.0f), 1.0f);
        content.addView(tip);

        sheet(ctx, "自定义人设", (View) content, "取消", null, "从文件导入",
                () -> importPersonaSkillDialog(ctx, refresh));
    }

    /** AI 写人设：一句描述 + 一个按钮，生成后直接落库并启用。 */
    private static void aiPersonaDialog(final Context ctx, final Store store, final Runnable refresh) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 4.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));

        TextView tip = new TextView(ctx);
        tip.setText("说一句想要什么样的人（性格、爱看什么、说话什么味），它按这个写一份 .json 人设，生成完直接启用。\n"
                + "生成要调你配置的接口，会消耗你账户里的 Tokens。");
        tip.setTextSize(2, 11.5f);
        tip.setTextColor(SUB);
        tip.setLineSpacing(dp(ctx, 3.0f), 1.0f);
        content.addView(tip);

        final EditText idea = new EditText(ctx);
        idea.setHint("例：二十出头的球迷，话短，看到广告就划走，看到好球会喊一嗓子");
        idea.setTextSize(2, 13.0f);
        idea.setMinLines(3);
        idea.setMaxLines(6);
        idea.setGravity(Gravity.TOP | Gravity.LEFT);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(darkTheme ? 0xFF1C1C20 : 0xFFF5F5F8);
        bg.setCornerRadius((float) dp(ctx, 12.0f));
        idea.setBackground(bg);
        int pad = dp(ctx, 12.0f);
        idea.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(ctx, 10.0f);
        content.addView(idea, lp);

        sheet(ctx, "AI 写人设", (View) content, "取消", null, "生成",
                () -> generatePersonaByAi(ctx, store, idea.getText().toString(), refresh));
    }

    /** 让模型按人设 skill 的字段写一份 json。字段越死，回来越好解析。 */
    private static final String AI_PERSONA_SYSTEM =
            "你是人设设计师，给一个刷抖音的 AI 账号写人设。"
                    + "根据用户的一句话，只输出一个 JSON 对象，不要解释、不要 markdown 代码块。字段："
                    + "id（英文小写单词，不含空格，2-12 个字符）、name（中文名，2-6 字）、"
                    + "desc（一句话介绍，20 字内）、"
                    + "style{tone（语气描述）,sentence（句子长短）,catchphrase（数组，2-4 个口头禅）,emoji（布尔）}、"
                    + "like（数组，3-6 条爱看的内容）、dislike（数组，3-6 条看了就划走的内容）、"
                    + "comment{maxLen（10-30 的整数）,askQuestion（0 到 1 的小数）,mustBeAboutVideo（true）}、"
                    + "scenes（数组，每项 {when,do}，3-5 条具体场景反应）、"
                    + "rules（数组，4-6 条红线，必须包含：不带脏字、不评价长相家人、不涉政治、不自称 AI）。"
                    + "全部用中文写，id 用英文。";

    private static void generatePersonaByAi(final Context ctx, final Store store,
                                            final String idea, final Runnable refresh) {
        final String text = idea == null ? "" : idea.trim();
        if (text.isEmpty()) {
            Toast.makeText(ctx, "先说一句想要什么样的人", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!Config.aiReady()) {
            Toast.makeText(ctx, "先在「设置 → 接口配置」里填好 API 地址和 Key", Toast.LENGTH_LONG).show();
            return;
        }
        if (!PersonaSkill.canAdd(ctx)) {
            Toast.makeText(ctx, personaFullTip(), Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(ctx, "正在写人设，稍等…", Toast.LENGTH_SHORT).show();
        final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                String name = null;
                String error = null;
                try {
                    String answer = AiClient.chat(Config.aiBase(), Config.aiKey(), Config.aiModel(),
                            AI_PERSONA_SYSTEM, "用户想要的人设：" + text, 0.8f, 60000, 1200);
                    if (answer == null || answer.trim().isEmpty()) {
                        throw new IllegalStateException("接口没返回内容，检查地址/Key/网络");
                    }
                    org.json.JSONObject root = parsePersonaJson(answer);
                    String id = root.optString("id", "").trim().toLowerCase();
                    name = root.optString("name", "").trim();
                    if (name.isEmpty()) {
                        throw new IllegalStateException("返回里没有 name");
                    }
                    id = id.replaceAll("[^a-z0-9_-]", "");
                    if (id.isEmpty()) {
                        id = "ai" + System.currentTimeMillis() % 100000L;
                    }
                    root.put("id", id);
                    if (root.optString("desc", "").trim().isEmpty()) {
                        root.put("desc", text.length() > 20 ? text.substring(0, 20) : text);
                    }
                    boolean exists = false;
                    for (PersonaSkill.Skill skill : PersonaSkill.all(ctx)) {
                        if (skill.id.equals(id)) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists && !PersonaSkill.canAdd(ctx)) {
                        throw new IllegalStateException(personaFullTip());
                    }
                    File dir = PersonaSkill.storeDir(ctx);
                    if (dir == null) {
                        throw new IllegalStateException("建不了目录");
                    }
                    File target = new File(dir, id + ".json");
                    java.io.FileOutputStream out = new java.io.FileOutputStream(target);
                    out.write(root.toString(2).getBytes("UTF-8"));
                    out.close();
                    store.putString("fatfish_preset", id);
                    Logs.add("AI 写人设：" + name + "（" + target.getAbsolutePath() + "）");
                } catch (Throwable t) {
                    error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                    Logs.error("AI 写人设失败 " + error);
                }
                final String doneName = name;
                final String failed = error;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (failed == null) {
                            Toast.makeText(ctx, "已生成并启用：" + doneName, Toast.LENGTH_SHORT).show();
                            if (sRebuild != null) {
                                sRebuild.run();
                            }
                        } else {
                            Toast.makeText(ctx, "生成失败：" + failed, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "doudi-persona-ai").start();
    }

    /** 模型偶尔会包一层 ```json，这里切出第一个 { 到最后一个 } 再解析。 */
    private static org.json.JSONObject parsePersonaJson(String raw) throws Exception {
        String text = raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("返回的不是 JSON");
        }
        return new org.json.JSONObject(text.substring(start, end + 1));
    }

    private static void importPersonaSkillDialog(Context ctx, Runnable refresh) {
        sPendingPersona = null;
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)("人设 skill 是一个 .json 文件，字段：\n  id / name / desc\n  style（tone、sentence、catchphrase、emoji）\n  like / dislike（爱看什么、烦什么）\n  comment（maxLen、askQuestion、mustBeAboutVideo）\n  scenes（什么内容→怎么反应）\n  rules（红线）"));
        tip.setTextSize(2, 11.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
        content.addView((View)tip);
        TextView pick = actionButton(ctx, "选择 .json 文件", true);
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(-1, -2);
        pickLp.topMargin = dp(ctx, 12.0f);
        content.addView(pick, pickLp);
        pick.setOnClickListener(v -> {
            if (!(ctx instanceof Activity)) {
                Toast.makeText(ctx, "请从抖音里打开面板再导入", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                ((Activity) ctx).startActivityForResult(intent, REQ_PICK_PERSONA);
            } catch (Throwable t) {
                Toast.makeText(ctx, "打不开文件选择器：" + t.getClass().getSimpleName(),
                        Toast.LENGTH_SHORT).show();
            }
        });

        sheet(ctx, "导入人设 skill", (View)content, "关闭", () -> refresh.run(), "保存",
                () -> savePendingPersona(ctx));
    }

    /** 用户选中的 .json 先暂存在内存里：[0]=id [1]=name [2]=原文，点「保存」才落库启用。 */
    private static volatile String[] sPendingPersona;

    /** 把暂存的人设写进 files/personas 并立刻启用。 */
    private static void savePendingPersona(Context ctx) {
        String[] pending = sPendingPersona;
        if (pending == null) {
            Toast.makeText(ctx, "先选一个 .json 文件再保存", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean exists = false;
        for (PersonaSkill.Skill skill : PersonaSkill.all(ctx)) {
            if (skill.id.equals(pending[0])) {
                exists = true;
                break;
            }
        }
        if (!exists && !PersonaSkill.canAdd(ctx)) {
            Toast.makeText(ctx, personaFullTip(), Toast.LENGTH_LONG).show();
            return;
        }
        try {
            File dir = PersonaSkill.storeDir(ctx);
            if (dir == null) {
                Toast.makeText(ctx, "建不了目录", Toast.LENGTH_SHORT).show();
                return;
            }
            File target = new File(dir, pending[0] + ".json");
            java.io.FileOutputStream out = new java.io.FileOutputStream(target);
            out.write(pending[2].getBytes("UTF-8"));
            out.close();
            Store store = sStoreRef == null ? null : sStoreRef.get();
            if (store != null) {
                store.putString("fatfish_preset", pending[0]);
            }
            sPendingPersona = null;
            Logs.add("人设已保存：" + pending[1] + "（" + target.getAbsolutePath() + "）");
            Toast.makeText(ctx, "保存成功：" + pending[1], Toast.LENGTH_SHORT).show();
            if (sRebuild != null) {
                sRebuild.run();
            }
        } catch (Throwable t) {
            Logs.error("保存人设失败 " + t.getClass().getSimpleName());
            Toast.makeText(ctx, "保存失败：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private static View personaOption(Context ctx, Store store, String id, String name, String desc, boolean selected, Runnable refresh, Dialog[] holder) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(dp(ctx, 20.0f), dp(ctx, 13.0f), dp(ctx, 20.0f), dp(ctx, 13.0f));
        View bar = new View(ctx);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(selected ? ACCENT : 0);
        barBg.setCornerRadius((float)dp(ctx, 2.0f));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(ctx, 3.0f), dp(ctx, 30.0f));
        barLp.rightMargin = dp(ctx, 13.0f);
        row.addView(bar, (ViewGroup.LayoutParams)barLp);
        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(1);
        row.addView((View)texts, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView title = new TextView(ctx);
        title.setText((CharSequence)name);
        title.setTextSize(2, 15.0f);
        title.setTextColor(TEXT);
        title.setTypeface((Typeface)(selected ? medium() : null));
        texts.addView((View)title);
        TextView sub = new TextView(ctx);
        sub.setText((CharSequence)desc);
        sub.setTextSize(2, 11.5f);
        sub.setTextColor(SUB);
        sub.setPadding(0, dp(ctx, 2.0f), 0, 0);
        texts.addView((View)sub);
        if (selected) {
            TextView check = new TextView(ctx);
            check.setText((CharSequence)"✓");
            check.setTextSize(2, 16.0f);
            check.setTextColor(ACCENT);
            row.addView((View)check);
        }
        // 右上角的 ✕：只有人设能删，「AI 写人设 / 自定义人设」这两个功能入口没有
        TextView del = new TextView(ctx);
        del.setText("✕");
        // 13sp 太小，点起来要瞄；放大到 16sp（别再大，会显得比人名还抢眼），
        // 内边距往外扩一圈当触摸热区
        del.setTextSize(2, 16.0f);
        del.setTextColor(SUB);
        del.setGravity(Gravity.CENTER);
        del.setPadding(dp(ctx, 12.0f), dp(ctx, 8.0f), dp(ctx, 2.0f), dp(ctx, 8.0f));
        del.setOnClickListener(v -> {
            // 咕咕神是默认人设，✕ 留着（跟别的行视觉一致），但不给删，点一下只弹句话
            if ("gugu".equals(id)) {
                Toast.makeText(ctx, "兄弟给我个面子，咕神陪我很久了，请保留", Toast.LENGTH_LONG).show();
                return;
            }
            confirmDeletePersona(ctx, store, id, name, refresh, holder);
        });
        row.addView(del);
        row.setClickable(true);
        row.setOnClickListener(v -> {
            store.putString("fatfish_preset", id);
            Logs.add("大肥鱼人设 → " + name);
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            Toast.makeText(ctx, "已切换到「" + name + "」，下条视频生效", Toast.LENGTH_SHORT).show();
            if (refresh != null) {
                refresh.run();
            }
            if ("custom".equals(id)) {
                fatFishPersonaDialog(ctx, store);
            }
        });
        return row;
    }

    /** 删人设前先问一句：内置的删了不会自己回来。 */
    private static void confirmDeletePersona(final Context ctx, final Store store,
                                             final String id, final String name,
                                             final Runnable refresh, final Dialog[] holder) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 4.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        TextView tip = new TextView(ctx);
        tip.setText("删掉「" + name + "」？删了之后要用，得重新导入或者让 AI 再写一个。");
        tip.setTextSize(2, 12.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing(dp(ctx, 3.0f), 1.0f);
        content.addView(tip);
        sheet(ctx, "删除人设", (View) content, "取消", null, "删除", () -> {
            PersonaSkill.remove(ctx, id);
            String current = store.getString("fatfish_preset", "gugu");
            if (id.equals(current)) {
                java.util.List<PersonaSkill.Skill> rest = PersonaSkill.all(ctx);
                store.putString("fatfish_preset", rest.isEmpty() ? "custom" : rest.get(0).id);
            }
            Logs.add("删除人设：" + name);
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (sRebuild != null) {
                sRebuild.run();
            } else if (refresh != null) {
                refresh.run();
            }
        });
    }

    private static void flowDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        // ---- 跟随人设性格：一个开关，点赞/评论/时长全交给性格决定 ----
        //
        // 为什么不是概率：面板上的概率对每条视频一视同仁，跑出来没有偏好，
        // 谁看都是同一个模式。真人的偏好是有指向的 —— 温柔的人对温柔的内容才停、才赞、才接话。
        View flowFollowRow = toggleRow(ctx, store, "follow_persona", "跟随人设性格",
                "点赞 / 评论 / 看多久都由它的性格随机决定，不看固定概率", null,
                PanelBuilder::refreshFollowCollapse);
        content.addView(flowFollowRow);

        EditText minutes = numberField(ctx, content, "刷多久（分钟，到点自动停）", store.getInt("flow_minutes", 60), "建议不超过 240 分钟，跑太久容易判异常");
        EditText videoTarget = numberField(ctx, content, "刷够多少条就停（0 = 只看时长）", store.getInt("flow_video_target", 0), "填 30 就是刷满 30 条收工，比掐时间更直观；0 表示不限条数");
        EditText watchMin = numberField(ctx, content, "每条最短停留（秒）", store.getInt("scroll_min", 12), "真人多数视频几秒就划走，这里是一半以上视频的停留基准");
        EditText watchMax = numberField(ctx, content, "每条最长停留（秒）", store.getInt("scroll_max", 60), "在最短~最长之间取值，越靠近最长越少（偏向短看）");
        CheckBox skipLive = new CheckBox(ctx);
        skipLive.setText((CharSequence)"遇到直播 / 直播卡片直接跳过");
        skipLive.setTextSize(2, 13.0f);
        skipLive.setTextColor(SUB);
        skipLive.setChecked(Config.skipLive());
        skipLive.setPadding(0, dp(ctx, 12.0f), 0, 0);
        content.addView((View)skipLive);
        TextView liveHint = new TextView(ctx);
        liveHint.setText((CharSequence)"关掉就是「像真的在刷」：直播卡片停几秒再翻，但直播间没有点赞/评论栏，所以只停不动手。");
        liveHint.setTextSize(2, 11.0f);
        liveHint.setTextColor(HINT);
        liveHint.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        liveHint.setPadding(0, dp(ctx, 4.0f), 0, 0);
        content.addView((View)liveHint);
        TextView hint = new TextView(ctx);
        hint.setText((CharSequence)"点赞、评论的细项在上一页各自的开关里（点「自动点赞」「自动评论」整行进入）。\n这里的停留时长是实测生效的：改完下一条视频就按新值走。");
        hint.setTextSize(2, 11.0f);
        hint.setTextColor(HINT);
        hint.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        hint.setPadding(0, dp(ctx, 10.0f), 0, 0);
        content.addView((View)hint);
        bindFollowCollapse(content, flowFollowRow);
        sheet(ctx, "大肥鱼自动刷", (View)content, "取消", null, "保存", () -> {
            int min = Math.max(5, Math.min(240, parseInt(minutes, 60)));
            int target = Math.max(0, Math.min(5000, parseInt(videoTarget, 0)));
            int wMin = Math.max(5, Math.min(600, parseInt(watchMin, 12)));
            int wMax = Math.max(wMin, Math.min(600, parseInt(watchMax, 60)));
            store.putInt("flow_minutes", min);
            store.putInt("flow_video_target", target);
            store.putInt("scroll_min", wMin);
            store.putInt("scroll_max", wMax);
            store.putBoolean("skip_live", skipLive.isChecked());
            Logs.add("大肥鱼自动刷 = " + min + " 分钟 / "
                    + (target > 0 ? target + " 条" : "不限条数")
                    + " / 停留 " + wMin + "~" + wMax + " 秒 / 跳过直播 "
                    + (skipLive.isChecked() ? "开" : "关"));
        });
    }

    private static void fatFishPersonaDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        TextView label = new TextView(ctx);
        label.setText((CharSequence)"人设 / 说话风格（留空用内置）");
        label.setTextSize(2, 12.0f);
        label.setTextColor(SUB);
        content.addView((View)label);
        EditText input = new EditText(ctx);
        input.setInputType(131073);
        input.setMinLines(4);
        input.setTextSize(2, 13.0f);
        input.setText((CharSequence)store.getString("fatfish_persona", ""));
        input.setHint((CharSequence)"留空就用内置的「咕咕神」：嘴碎、爱抬杠、烦营销号……");
        content.addView((View)input);
        TextView hint = new TextView(ctx);
        hint.setText((CharSequence)"这段会作为 system 提示词原样发给模型，决定它挑什么、看多久。");
        hint.setTextSize(2, 11.0f);
        hint.setTextColor(SUB);
        hint.setPadding(0, dp(ctx, 6.0f), 0, 0);
        content.addView((View)hint);
        sheet(ctx, "大肥鱼人设", (View)content, "取消", null, "保存", () -> {
            String value = input.getText().toString().trim();
            store.putString("fatfish_persona", value);
            Logs.add("大肥鱼人设已" + (value.isEmpty() ? "恢复内置" : "保存"));
        });
    }

    private static void scrollSecondsDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        EditText minField = numberField(ctx, content, "最短停留（秒）", store.getInt("scroll_min", 12), "低于 10 秒容易被判无效观看");
        EditText maxField = numberField(ctx, content, "最长停留（秒）", store.getInt("scroll_max", 60), "每次在最短~最长之间随机取一个");
        CheckBox finish = new CheckBox(ctx);
        finish.setText((CharSequence)"刷完当前视频再翻（上限用上面的最长值）");
        finish.setTextSize(2, 13.0f);
        finish.setTextColor(SUB);
        finish.setChecked(store.getString("scroll_mode", "random").equals("finish"));
        finish.setPadding(0, dp(ctx, 12.0f), 0, 0);
        content.addView((View)finish);
        sheet(ctx, "刷视频节奏", (View)content, "取消", null, "确定", () -> {
            int min = Math.max(5, Math.min(600, parseInt(minField, 12)));
            int max = Math.max(min, Math.min(600, parseInt(maxField, 60)));
            store.putInt("scroll_min", min);
            store.putInt("scroll_max", max);
            store.putString("scroll_mode", finish.isChecked() ? "finish" : "random");
            Logs.add("刷视频节奏 = " + (finish.isChecked() ? "刷完再翻（上限 " + max + " 秒）" : "随机 " + min + "~" + max + " 秒"));
        });
    }

    private static void toastInfo(Context ctx, String text) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 12.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        TextView body = new TextView(ctx);
        body.setText((CharSequence)text);
        body.setTextSize(2, 13.0f);
        body.setTextColor(SUB);
        body.setLineSpacing((float)dp(ctx, 4.0f), 1.0f);
        content.addView((View)body);
        sheet(ctx, "说明", (View)content, null, null, "知道了", null);
    }

    /** 自动续火花设置：文案 + 是否连群聊火花一起续。 */
    private static void sparkDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        TextView label = new TextView(ctx);
        label.setText((CharSequence)"续火花文案（每个会话每天最多发这一条）");
        label.setTextSize(2, 12.0f);
        label.setTextColor(SUB);
        content.addView((View)label);
        EditText input = new EditText(ctx);
        input.setSingleLine(true);
        input.setText((CharSequence)store.getString("spark_text", "续火花"));
        input.setHint((CharSequence)"续火花");
        input.setTextSize(2, 15.0f);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        input.setPadding(dp(ctx, 2.0f), dp(ctx, 8.0f), dp(ctx, 2.0f), dp(ctx, 8.0f));
        content.addView((View)input);
        CheckBox groups = new CheckBox(ctx);
        groups.setText((CharSequence)"群聊里的群火花也自动续（默认开；不想在群里自动发言可关掉）");
        groups.setTextSize(2, 12.5f);
        groups.setChecked(store.getBoolean("spark_group", true));
        content.addView((View)groups);
        TextView hint = new TextView(ctx);
        hint.setText((CharSequence)"判断依据是抖音会话数据里的火花状态，只给「有火花且今天还没互动」的会话发，"
                + "已经聊过的、火花已熄灭的都不发；发送走后台直发，不切页面也不弹键盘。");
        hint.setTextSize(2, 11.5f);
        hint.setTextColor(SUB);
        hint.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
        hint.setPadding(0, dp(ctx, 6.0f), 0, 0);
        content.addView((View)hint);
        sheet(ctx, "自动续火花", (View)content, "取消", null, "保存", () -> {
            String text = input.getText().toString().trim();
            store.putString("spark_text", text);
            store.putBoolean("spark_group", groups.isChecked());
            Logs.add("自动续火花文案 = " + (text.isEmpty() ? "（默认）续火花" : text)
                    + "，群聊=" + (groups.isChecked() ? "也续" : "跳过"));
        });
    }

    private static void runSparkNow(Context ctx) {
        Toast.makeText((Context)ctx, (CharSequence)"正在检查火花并补发…", (int)0).show();
        new Thread(() -> {
            String result = com.doudi.module.hook.AutoSpark.runOnce(true);
            new Handler(Looper.getMainLooper()).post(
                    () -> Toast.makeText((Context)ctx, (CharSequence)result, (int)1).show());
        }, "doudi-spark-now").start();
    }

    private static void diceDialog(Context ctx, Store store) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        EditText value = numberField(ctx, content, "骰子点数（1-6，0 关闭）", store.getInt("dice_value", 0), "超出范围会按 0-6 截断");
        sheet(ctx, "自定义骰子", (View)content, "取消", null, "确定", () -> {
            int dice = Math.max(0, Math.min(parseInt(value, 0), 6));
            store.putInt("dice_value", dice);
            Logs.add("自定义骰子 = " + dice);
        });
    }

    private static EditText numberField(Context ctx, LinearLayout parent, String label, int value, String hint) {
        TextView title = new TextView(ctx);
        title.setText((CharSequence)label);
        title.setTextSize(2, 12.0f);
        title.setTextColor(SUB);
        title.setPadding(0, dp(ctx, 10.0f), 0, 0);
        parent.addView((View)title);
        EditText input = new EditText(ctx);
        input.setInputType((int)InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setText((CharSequence)String.valueOf(value));
        input.setTextSize(2, 16.0f);
        // 点进来全选：改 200→300 不用先删三位，直接输入就覆盖。
        input.setSelectAllOnFocus(true);
        input.setImeOptions((int)EditorInfo.IME_ACTION_DONE);
        // 延迟最大 10000ms，5 位够用；顺手挡住粘贴进来的超长内容。
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        input.setPadding(dp(ctx, 2.0f), dp(ctx, 8.0f), dp(ctx, 2.0f), dp(ctx, 8.0f));
        parent.addView((View)input);
        TextView desc = new TextView(ctx);
        desc.setText((CharSequence)hint);
        desc.setTextSize(2, 11.0f);
        desc.setTextColor(SUB);
        parent.addView((View)desc);
        return input;
    }

    private static int parseInt(EditText input, int def) {
        try {
            return Integer.parseInt(input.getText().toString().trim());
        }
        catch (Throwable t) {
            return def;
        }
    }

    private static View logTab(Context ctx) {
        LinearLayout wrapper = column(ctx);
        TextView area = new TextView(ctx);
        area.setText((CharSequence)Logs.dump());
        area.setTextSize(2, 11.0f);
        area.setTextColor(TEXT);
        area.setTypeface(Typeface.MONOSPACE);
        area.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        LinearLayout buttons = new LinearLayout(ctx);
        buttons.setOrientation(0);
        buttons.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        Button refresh = new Button(ctx);
        refresh.setText((CharSequence)"刷新");
        refresh.setAllCaps(false);
        refresh.setOnClickListener(v -> area.setText((CharSequence)Logs.dump()));
        buttons.addView((View)refresh, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        Button clear = new Button(ctx);
        clear.setText((CharSequence)"清空");
        clear.setAllCaps(false);
        clear.setOnClickListener(v -> {
            Logs.clear();
            area.setText((CharSequence)Logs.dump());
        });
        buttons.addView((View)clear, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        wrapper.addView((View)buttons);
        wrapper.addView((View)area);
        return wrapScroll(ctx, (View)wrapper);
    }

    private static View settingsTab(Context ctx, Store store, boolean inHost, Runnable onReopen) {
        FrameLayout host = new FrameLayout(ctx);
        showSettingsMain(ctx, store, inHost, onReopen, host);
        return host;
    }

    private static void showSettingsMain(Context ctx, Store store, boolean inHost, Runnable onReopen, FrameLayout host) {
        host.removeAllViews();
        // 每次进设置页都同步一次 VIP 状态，其他宿主（极速版/火山版/精选/红果）重启后才能拿到
        syncVipToApp(ctx);
        LinearLayout list = column(ctx);
        addTo(list, userCard(ctx), dp(ctx, 0.0f));
        list.addView(sectionTitle(ctx, "捐赠"));
        LinearLayout donateEntry = card(ctx);
        donateEntry.addView(navRow(ctx, "捐赠开启全部功能",
                VipManager.isVip(ctx) ? "已解锁全部功能" : "捐赠解锁全部功能",
                () -> showDonatePage(ctx, store, host, inHost,
                        () -> showSettingsMain(ctx, store, inHost, onReopen, host))));
        addTo(list, (View) donateEntry);
        list.addView(sectionTitle(ctx, "界面"));
        LinearLayout uiCard = card(ctx);
        uiCard.addView(themePresetRow(ctx, store, onReopen));
        uiCard.addView(divider(ctx));
        uiCard.addView(themeModeRow(ctx, store, onReopen));
        uiCard.addView(divider(ctx));
        uiCard.addView(accentRow(ctx, store, onReopen));
        uiCard.addView(divider(ctx));
        uiCard.addView(bgRow(ctx, store, onReopen));
        addTo(list, (View)uiCard);
        list.addView(sectionTitle(ctx, CAT_FATFISH));
        LinearLayout labCard = card(ctx);
        labCard.addView(navRow(ctx, "配置大肥鱼", aiSummary(store), () -> showAiPage(ctx, store, host, () -> showSettingsMain(ctx, store, inHost, onReopen, host))));
        addTo(list, (View)labCard);
        list.addView(sectionTitle(ctx, "调试"));
        LinearLayout debugCard = card(ctx);
        debugCard.addView(toggleRow(ctx, store, "debug_log", "黑白调试", "打开后把采样、探针这类高频日志也写进「日志」页。平时建议关着，否则有效信息会被刷掉；排查问题时再开。", null));
        debugCard.addView(divider(ctx));
        debugCard.addView(navRow(ctx, "模块自检", "模块 · 装载回执 · 锚点 · DEX 适配",
                () -> showSelfCheckPage(ctx, store, host, inHost,
                        () -> showSettingsMain(ctx, store, inHost, onReopen, host))));
        addTo(list, (View)debugCard);
        list.addView(sectionTitle(ctx, "设备信息"));
        LinearLayout infoCard = card(ctx);
        infoCard.addView(infoRow(ctx, "抖音版本", hostVersion(ctx)));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "模块版本", moduleVersion(ctx)));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "Android 版本", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "设备型号", Build.MANUFACTURER + " " + Build.MODEL));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "系统架构", String.join((CharSequence)", ", SUPPORTED_ABIS())));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "运行位置", inHost ? "抖音进程内" : "模块 App"));
        addTo(list, (View)infoCard);
        list.addView(sectionTitle(ctx, "牛系列"));
        addTo(list, niuSeriesCard(ctx));
        View settingsRoot = wrapScroll(ctx, (View) list);
        settingsRoot.setTag("doudi_settings_main");
        host.addView(settingsRoot);
        // 换机恢复：本机还没有绑定记录时，按当前登录的抖音号到后台查一次；
        // 有有效捐赠就自动写回本机并重建设置页（显示「捐赠用户」）。
        VipManager.syncByUid(ctx, () -> {
            syncVipToApp(ctx);
            if (host.getChildCount() > 0
                    && "doudi_settings_main".equals(host.getChildAt(0).getTag())) {
                showSettingsMain(ctx, store, inHost, onReopen, host);
            }
        });
    }

    /** 交流群组 1：Telegram。 */
    private static final String TG_GROUP_URL = "https://t.me/+EkK13WzMKqA2NDE5";

    /** 交流群组 2：QQ 群（qm.qq.com 的加群链接，手机上会唤起 QQ）。 */
    private static final String QQ_GROUP_URL = "https://qm.qq.com/q/X93NhkXwgo";

    /** 项目地址：反馈问题、看更新都从这儿进。 */
    private static final String GITHUB_URL = "https://github.com/huangJUN6666/douniu";

    /**
     * 两张收款二维码里编的收款链接（从 {@code vip_wx_qr.png} / {@code vip_ali_qr.png} 解码得到）。
     * 二维码图换了要同步改这里，否则点链接打开的会是旧收款码。
     */
    private static final String PAY_LINK_WX =
            "wxp://f2f1kgqIfu_4l8Vv3gBk5wdixJLezsQUTJSjk4fgYU3Pupy-8OOorUywUabCkBd_D_dB";
    private static final String PAY_LINK_ALI = "https://qr.alipay.com/fkx11307t9mwypz5goprxb0";

    /**
     * 交流群卡片：放在主页「设备信息」下方。
     *
     * <p>点整行即可加入，右侧显示「加入」并用主题色提示可点。
     */
    /**
     * GitHub 项目入口。
     *
     * <p>放在「关于」最上面：有人想反馈问题、想看有没有新版本，第一眼就能找到，
     * 不用去酷安或者群里问。
     */
    private static View githubCard(Context ctx) {
        LinearLayout card = card(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));

        TextView name = new TextView(ctx);
        name.setText((CharSequence) "GitHub 项目");
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        row.addView((View) name, (ViewGroup.LayoutParams) new LinearLayout.LayoutParams(0, -2, 1.0f));

        TextView desc = new TextView(ctx);
        desc.setText((CharSequence) "huangJUN6666/douniu \u203a");
        desc.setTextSize(2, 13.0f);
        desc.setTextColor(ACCENT);
        row.addView((View) desc);

        row.setClickable(false);
        name.setClickable(false);
        desc.setClickable(false);
        card.setClickable(true);
        card.setOnClickListener(v -> openGithub(ctx));
        card.addView((View) row);
        return card;
    }

    private static void openGithub(Context ctx) {
        Intent web = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(GITHUB_URL));
        web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(web);
        } catch (Throwable t) {
            Logs.error("打开 GitHub 失败 " + t.getClass().getSimpleName());
        }
    }

    private static View groupCard(Context ctx) {
        LinearLayout card = card(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));

        TextView name = new TextView(ctx);
        name.setText((CharSequence)"交流群组 1");
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        row.addView((View)name, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));

        TextView desc = new TextView(ctx);
        desc.setText((CharSequence)"Telegram 加入 \u203a");
        desc.setTextSize(2, 13.0f);
        desc.setTextColor(ACCENT);
        desc.setTypeface(medium());
        row.addView((View)desc);

        // 监听挂在整张卡片上：子 TextView 不设 clickable，
        // 触摸事件才能落到容器上（挂在 row 上会被子控件吞掉，点了没反应）
        row.setClickable(false);
        name.setClickable(false);
        desc.setClickable(false);
        card.setClickable(true);
        card.setOnClickListener(v -> openTelegram(ctx));
        card.addView((View)row);
        return card;
    }

    /** 交流群组 2：QQ 群。样式和 1 号卡片保持一致。 */
    private static View qqGroupCard(Context ctx) {
        LinearLayout card = card(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));

        TextView name = new TextView(ctx);
        name.setText((CharSequence)"交流群组 2");
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        row.addView((View)name, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));

        TextView desc = new TextView(ctx);
        desc.setText((CharSequence)"QQ 加入 \u203a");
        desc.setTextSize(2, 13.0f);
        desc.setTextColor(ACCENT);
        desc.setTypeface(medium());
        row.addView((View)desc);

        // 点击挂整张卡：子控件设成不可点，触摸才会冒泡到容器
        row.setClickable(false);
        name.setClickable(false);
        desc.setClickable(false);
        card.setClickable(true);
        card.setOnClickListener(v -> openQqGroup(ctx));
        card.addView((View)row);
        return card;
    }

    /** 打开 QQ 加群链接：先直接交给系统，失败再走选择器。 */
    // QQ 群链接只交给浏览器打开，不去唤起 QQ —— 唤起会让宿主被杀掉重进，
    // 回来以后面板状态会丢。
    private static void openQqGroup(Context ctx) {
        Logs.add("点开交流群 2 " + QQ_GROUP_URL + " ctx=" + ctx.getClass().getName());
        Intent web = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(QQ_GROUP_URL));
        web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(web);
            Logs.add("交流群 2 已交系统分发");
            return;
        } catch (Throwable first) {
            Logs.add("打开交流群 2 失败(直连)："
                    + first.getClass().getSimpleName() + " " + first.getMessage());
        }
        try {
            Intent chooser = Intent.createChooser(
                    new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(QQ_GROUP_URL)),
                    "打开 QQ 群");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(chooser);
        } catch (Throwable second) {
            Logs.error("打开交流群 2 失败 " + second.getClass().getSimpleName());
        }
    }

    /** 卡片上方的间距，紧跟在牛系列下面时用。 */
    private static void addWithTopGap(LinearLayout list, View child, Context ctx, float gapDp) {
        // 左右边距必须和 addTo() 一样给 16dp。
        // 原来这里只设了 topMargin、左右是 0，于是「交流群组 2」这张卡比同一列里
        // 其它卡片左右各宽 16dp（一共 32dp），看起来就是「没对齐」。
        int side = dp(ctx, 16.0f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(side, dp(ctx, gapDp), side, 0);
        list.addView(child, (ViewGroup.LayoutParams)lp);
    }

    /**
     * 赞赏码卡片：只做入口，点开看大图。
     *
     * <p>缩略图在列表里太小扫不动，所以不在卡片里直接铺二维码。
     */
    /* ------------------------------------------------------------ 捐赠 / VIP */

    /** 支付方式：0 微信、1 支付宝（只记在当前进程里，切页后保持一致）。 */
    private static volatile int sDonatePay = 0;
    /** 提交 / 查询请求进行中，防连点。 */
    private static volatile boolean sDonateBusy = false;

    /**
     * 把当前 VIP 状态同步给模块 App（→ 远程 prefs）。
     * 极速版 / 火山版 / 精选 / 红果四个宿主没有捐赠时不显示抖牛入口，靠的就是这份状态。
     */
    public static void syncVipToApp(Context ctx) {
        try {
            final boolean vip = VipManager.isVip(ctx);
            final String uid = VipManager.boundUid();
            final String order = VipManager.savedOrder();
            final String status = VipManager.savedStatus();
            final long expire = VipManager.expiryAt();
            Intent it = new Intent(com.doudi.module.hook.HostGate.ACTION_VIP_SYNC);
            it.setPackage("com.doudi.module");
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_OK, vip);
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_UID, uid);
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_ORDER, order);
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_STATUS, status);
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_REASON, VipManager.savedReason());
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_NICK, VipManager.boundNickname());
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_EXPIRE, expire);
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_PLAN, VipManager.vipPlan());
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_DAYS, (int) VipManager.vipDays());
            final String tokenStr = VipManager.token();
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_TOKEN, tokenStr);
            // 签名：模块 App 只接受带合法签名的「撤销」广播，防止第三方 App 伪造 vip=false 清掉 VIP
            it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_SIGN,
                    VipManager.syncSignHost(vip, uid, order, status, expire));
            // 开通同步的设备签名：模块 App 要验「令牌绑定这台设备 + 宿主确实持有设备私钥」，
            // 别的设备拿别人的令牌发广播混不进来。
            if (vip && VipManager.isMainHost()) {
                String devPub = VipManager.devicePublic();
                String devSign = devPub.isEmpty() ? "" : VipManager.signWithDevice(
                        VipManager.syncDeviceMessage(true, uid, tokenStr, devPub));
                it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_DEV_PUB, devPub);
                it.putExtra(com.doudi.module.hook.HostGate.EXTRA_VIP_DEV_SIGN, devSign);
            }
            it.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            ctx.sendBroadcast(it);
        } catch (Throwable ignored) {
        }
    }

    /** 首页 / 设置页的「捐赠与 VIP」入口卡片。 */
    private static View vipCard(Context ctx, Store store) {
        syncVipToApp(ctx);
        // 首页卡片也顺手触发一次换机恢复（本机无绑定记录 + 该抖音号后台有有效捐赠时自动生效）
        VipManager.syncByUid(ctx, null);
        LinearLayout card = card(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));

        TextView name = new TextView(ctx);
        name.setText("捐赠开启全部功能");
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1.0f));

        TextView desc = new TextView(ctx);
        desc.setText(VipManager.statusSummary(ctx) + " \u203a");
        desc.setTextSize(2, 13.0f);
        desc.setTextColor(VipManager.isVip(ctx) ? GREEN : ACCENT);
        desc.setTypeface(medium());
        desc.setMaxWidth(dp(ctx, 200.0f));
        row.addView(desc);

        row.setClickable(false);
        name.setClickable(false);
        desc.setClickable(false);
        card.setClickable(true);
        card.setOnClickListener(v -> showDonateDialog(ctx, store));
        card.addView(row);
        return card;
    }

    /** 全屏 Dialog 打开的捐赠页（首页卡片用；面板本身可能就在 Dialog 里，嵌套 Dialog 没问题）。 */
    private static void showDonateDialog(final Context ctx, final Store store) {
        final Dialog dialog = new Dialog(ctx, android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        final FrameLayout container = new FrameLayout(ctx);
        container.setBackgroundColor(BG);
        final Runnable[] refreshRef = new Runnable[1];
        refreshRef[0] = () -> {
            container.removeAllViews();
            ScrollView scroll = new ScrollView(ctx);
            scroll.setFillViewport(true);
            scroll.setBackgroundColor(BG);
            View content = buildDonateContent(ctx, store, () -> refreshRef[0].run(), dialog::dismiss);
            scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));
            container.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        };
        refreshRef[0].run();
        dialog.setContentView(container);

        // 待审核时在页面可见期间每 6 秒查一次；通过 / 拒绝后立刻刷新
        final Handler poll = new Handler(Looper.getMainLooper());
        final Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (!dialog.isShowing()) {
                return;
            }
            if ("pending".equals(VipManager.savedStatus())) {
                VipManager.syncIfPending(ctx, (ok, data, error) -> {
                    if (!dialog.isShowing() || !ok || data == null) {
                        return;
                    }
                    String st = data.optString("status", "");
                    if ("approved".equals(st) || "rejected".equals(st)) {
                        refreshRef[0].run();
                    }
                });
            }
            poll.postDelayed(tick[0], 6000L);
        };
        dialog.setOnDismissListener(d -> poll.removeCallbacks(tick[0]));
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setBackgroundDrawable(new ColorDrawable(BG));
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        poll.postDelayed(tick[0], 4000L);
    }

    /** 设置页里原地切换的捐赠 / VIP 页面。 */
    private static void showDonatePage(final Context ctx, final Store store, final FrameLayout host,
                                       final boolean inHost, final Runnable back) {
        host.removeAllViews();
        final Runnable refresh = () -> showDonatePage(ctx, store, host, inHost, back);
        LinearLayout list = column(ctx);
        TextView backRow = new TextView(ctx);
        backRow.setText("\u2039 设置");
        backRow.setTextSize(2, 14.0f);
        backRow.setTextColor(ACCENT);
        backRow.setPadding(dp(ctx, 20.0f), dp(ctx, 12.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        backRow.setOnClickListener(v -> {
            if (back != null) {
                back.run();
            }
        });
        list.addView(backRow);
        list.addView(buildDonateContent(ctx, store, refresh, null));
        host.addView(wrapScroll(ctx, list));
        // 进入页面时如果还有待审核订单，自动查一次
        if ("pending".equals(VipManager.savedStatus())) {
            VipManager.syncIfPending(ctx, (ok, data, error) -> {
                if (!ok || data == null) {
                    return;
                }
                String st = data.optString("status", "");
                if ("approved".equals(st) || "rejected".equals(st)) {
                    refresh.run();
                }
            });
        }
    }

    /** 带颜色的「标签 - 值」行，值太长会换行，不挤掉标签。 */
    private static View vipInfoRow(Context ctx, String title, String value, int valueColor) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));
        TextView name = new TextView(ctx);
        name.setText(title);
        name.setTextSize(2, 14.0f);
        name.setTextColor(SUB);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView desc = new TextView(ctx);
        desc.setText(value);
        desc.setTextSize(2, 13.0f);
        desc.setTextColor(valueColor);
        desc.setTypeface(medium());
        desc.setMaxWidth(dp(ctx, 230.0f));
        row.addView(desc);
        return row;
    }

    /** 支付方式切换胶囊。 */
    private static TextView payTab(Context ctx, String text, boolean selected, Runnable onClick) {
        TextView tab = new TextView(ctx);
        tab.setText(text);
        tab.setTextSize(2, 14.0f);
        tab.setGravity(17);
        tab.setTypeface(medium());
        stylePayTab(ctx, tab, selected);
        tab.setPadding(dp(ctx, 6.0f), dp(ctx, 10.0f), dp(ctx, 6.0f), dp(ctx, 10.0f));
        tab.setClickable(true);
        tab.setOnClickListener(v -> onClick.run());
        return tab;
    }

    /** 刷新支付方式胶囊的选中样式（切换时原地更新，不重建整页，避免清掉输入框里已填内容）。 */
    private static void stylePayTab(Context ctx, TextView tab, boolean selected) {
        tab.setTextColor(selected ? -1 : TEXT);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float) dp(ctx, 12.0f));
        if (selected) {
            bg.setColor(ACCENT);
        } else {
            bg.setColor(cardColor());
            bg.setStroke(Math.max(1, dp(ctx, 1.0f)), STROKE);
        }
        tab.setBackground(bg);
    }

    /**
     * 捐赠页主体：VIP 状态 → 收款码（微信 / 支付宝）→ 订单号提交 / 查询。
     *
     * @param refresh 重新构建自己（切换支付方式、提交完成、审核状态变化后调用）
     * @param onClose 非空时右上角显示「关闭」（Dialog 模式用）
     */
    private static View buildDonateContent(final Context ctx, final Store store,
                                           final Runnable refresh, final Runnable onClose) {
        LinearLayout list = column(ctx);
        list.setPadding(0, 0, 0, dp(ctx, 24.0f));
        // 换机恢复：本机没有绑定记录时按当前抖音号查一次，查到后刷新本页
        VipManager.syncByUid(ctx, refresh);

        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(0);
        titleRow.setGravity(16);
        titleRow.setPadding(dp(ctx, 20.0f), dp(ctx, 14.0f), dp(ctx, 20.0f), 0);
        TextView title = new TextView(ctx);
        title.setText("捐赠开启全部功能");
        title.setTextSize(2, 22.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1.0f));
        if (onClose != null) {
            TextView close = new TextView(ctx);
            close.setText("关闭");
            close.setTextSize(2, 14.0f);
            close.setTextColor(SUB);
            close.setPadding(dp(ctx, 12.0f), dp(ctx, 6.0f), 0, dp(ctx, 6.0f));
            close.setClickable(true);
            close.setOnClickListener(v -> onClose.run());
            titleRow.addView(close);
        }
        list.addView(titleRow);

        TextView hint = new TextView(ctx);
        hint.setText("捐赠后开启抖牛全部功能，永久绑定抖音号");
        hint.setTextSize(2, 12.0f);
        hint.setTextColor(SUB);
        hint.setLineSpacing((float) dp(ctx, 2.0f), 1.0f);
        hint.setPadding(dp(ctx, 20.0f), dp(ctx, 6.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        list.addView(hint);

        syncVipToApp(ctx);
        // 1) 当前状态
        VipManager.Account account = VipManager.currentAccount(ctx);
        boolean vip = VipManager.isVip(ctx);
        LinearLayout statusCard = card(ctx);
        statusCard.addView(vipInfoRow(ctx, "当前账号",
                account == null ? "未读取到（请在宿主内打开面板）"
                        : account.nickname + "（" + account.uid + "）",
                account == null ? SELFCHECK_BAD : TEXT));
        statusCard.addView(divider(ctx));
        String stateText;
        int stateColor;
        if (vip) {
            boolean extraHost = !com.doudi.module.DouDiModule.PKG_DOUYIN
                    .equals(com.doudi.module.DouDiModule.hostPackage());
            String bound = VipManager.boundUid();
            if (extraHost && !bound.isEmpty()) {
                // 其他 APP（极速版 / 火山版 / 精选 / 红果）：显示绑定的抖音号
                stateText = "已捐赠绑定抖音号：" + bound;
            } else {
                stateText = VipManager.isPermanent() ? "已捐赠（永久）" : "已捐赠";
            }
            stateColor = GREEN;
        } else if (account != null && !VipManager.boundUid().isEmpty()
                && !VipManager.boundUid().equals(account.uid)) {
            // 其他宿主（红果是独立账号体系）：当前应用账号与绑定的抖音号不同，
            // 不写「已绑定其他抖音号」（像报错），按已捐赠展示：已捐赠绑定抖音号：xxx
            stateText = "已捐赠绑定抖音号：" + VipManager.boundUid();
            stateColor = GREEN;
        } else if ("pending".equals(VipManager.savedStatus())) {
            stateText = "订单待审核";
            stateColor = ACCENT;
        } else if ("rejected".equals(VipManager.savedStatus())) {
            String reason = VipManager.savedReason();
            stateText = "上次订单未通过" + (reason.isEmpty() ? "" : "：" + reason);
            stateColor = SELFCHECK_BAD;
        } else {
            stateText = "未开通";
            stateColor = SUB;
        }
        statusCard.addView(vipInfoRow(ctx, "捐赠状态", stateText, stateColor));

        String savedOrder = VipManager.savedOrder();
        // 状态卡始终显示「已填订单号」；已捐赠只是不再把订单号回填到输入框
        if (!savedOrder.isEmpty()) {
            statusCard.addView(divider(ctx));
            statusCard.addView(vipInfoRow(ctx, "已填订单号", savedOrder, TEXT));
        }
        addTo(list, statusCard);

        // 1.5) 全部功能解锁提示：所有宿主都要显示（不再只限抖音主宿主，也不加「其他应用」小标题）。
        //     两层阻断：① 作用域里 5 个应用都由模块固定、用户改不了勾选；
        //     ② 未捐赠时另外 4 个应用里不显示抖牛入口（HostGate 拦掉）。
        {
            LinearLayout unlockCard = card(ctx);
            TextView unlockText = new TextView(ctx);
            unlockText.setTextSize(2, 13.0f);
            unlockText.setLineSpacing((float) dp(ctx, 2.0f), 1.0f);
            unlockText.setTextColor(vip ? GREEN : SUB);
            unlockText.setText((vip
                    ? "已解锁全部功能，极速版、火山版、精选版、红果入口已解锁，重启应用即可看到。"
                    : "极速版、火山版、精选、红果：未捐赠时这些应用里不显示抖牛入口，"
                    + "捐赠开启全部功能后自动解锁。"));
            unlockText.setPadding(dp(ctx, 2.0f), dp(ctx, 12.0f), dp(ctx, 2.0f), dp(ctx, 12.0f));
            unlockCard.addView(unlockText, new LinearLayout.LayoutParams(-1, -2));
            addTo(list, unlockCard, dp(ctx, 20.0f));
        }

        // 2) 收款码
        list.addView(sectionTitle(ctx, "扫码捐赠"));
        LinearLayout payCard = card(ctx);
        // 扫码区和下方「填写订单号」共用同一个支付方式状态 sDonatePay（0 微信 / 1 支付宝，始终有一个选中）。
        // 两处胶囊互相同步：先建好扫码区，订单区的胶囊建完后再把刷新动作填进 syncPayUi。
        final Runnable[] syncPayUi = new Runnable[1];
        LinearLayout tabs = new LinearLayout(ctx);
        tabs.setOrientation(0);
        TextView wxTab = payTab(ctx, "微信支付", sDonatePay == 0, () -> {
            if (sDonatePay != 0) {
                sDonatePay = 0;
                if (syncPayUi[0] != null) {
                    syncPayUi[0].run();
                }
            }
        });
        LinearLayout.LayoutParams wxLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        tabs.addView(wxTab, wxLp);
        TextView aliTab = payTab(ctx, "支付宝", sDonatePay == 1, () -> {
            if (sDonatePay != 1) {
                sDonatePay = 1;
                if (syncPayUi[0] != null) {
                    syncPayUi[0].run();
                }
            }
        });
        LinearLayout.LayoutParams aliLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        aliLp.leftMargin = dp(ctx, 10.0f);
        tabs.addView(aliTab, aliLp);
        LinearLayout.LayoutParams tabsLp = new LinearLayout.LayoutParams(-1, -2);
        tabsLp.topMargin = dp(ctx, 10.0f);
        tabsLp.bottomMargin = dp(ctx, 4.0f);
        payCard.addView(tabs, tabsLp);

        String qrName = sDonatePay == 1 ? "vip_ali_qr" : "vip_wx_qr";
        Drawable qr = moduleDrawable(ctx, qrName);
        final ImageView qrImg;
        final TextView missingQr;
        if (qr != null) {
            ImageView img = new ImageView(ctx);
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            img.setImageDrawable(qr);
            GradientDrawable white = new GradientDrawable();
            white.setColor(0xFFFFFFFF);
            white.setCornerRadius((float) dp(ctx, 14.0f));
            img.setBackground(white);
            img.setPadding(dp(ctx, 10.0f), dp(ctx, 10.0f), dp(ctx, 10.0f), dp(ctx, 10.0f));
            img.setOnClickListener(v -> openPayLink(ctx, sDonatePay == 1));
            LinearLayout.LayoutParams imgLp = new LinearLayout.LayoutParams(dp(ctx, 236.0f), dp(ctx, 236.0f));
            imgLp.gravity = Gravity.CENTER_HORIZONTAL;
            imgLp.topMargin = dp(ctx, 8.0f);
            imgLp.bottomMargin = dp(ctx, 6.0f);
            payCard.addView(img, imgLp);
            qrImg = img;
            missingQr = null;
        } else {
            TextView missing = new TextView(ctx);
            missing.setText("收款码资源没打进包里（" + qrName + "）");
            missing.setTextSize(2, 13.0f);
            missing.setTextColor(SELFCHECK_BAD);
            missing.setGravity(Gravity.CENTER);
            missing.setPadding(0, dp(ctx, 24.0f), 0, dp(ctx, 24.0f));
            payCard.addView(missing);
            qrImg = null;
            missingQr = missing;
        }
        // 二维码下方可点击链接：点一下直接打开对应收款链接（微信 wxp:// / 支付宝 https://qr.alipay.com）
        final TextView payLink = new TextView(ctx);
        payLink.setText(sDonatePay == 1 ? "点此打开支付宝收款链接 ›" : "点此打开微信收款链接 ›");
        payLink.setTextSize(2, 13.0f);
        payLink.setTextColor(ACCENT);
        payLink.setGravity(Gravity.CENTER);
        payLink.setPadding(0, dp(ctx, 2.0f), 0, dp(ctx, 6.0f));
        payLink.getPaint().setFlags(payLink.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        payLink.setOnClickListener(v -> openPayLink(ctx, sDonatePay == 1));
        payCard.addView(payLink);

        TextView payTip = new TextView(ctx);
        payTip.setText(sDonatePay == 1
                ? "支付宝扫一扫 · 付款后复制账单里的订单号 / 交易单号"
                : "微信扫一扫 · 付款后复制账单里的交易单号");
        payTip.setTextSize(2, 12.0f);
        payTip.setTextColor(SUB);
        payTip.setGravity(Gravity.CENTER);
        payTip.setPadding(0, dp(ctx, 4.0f), 0, dp(ctx, 12.0f));
        payCard.addView(payTip);
        addTo(list, payCard);

        // 3) 订单号
        list.addView(sectionTitle(ctx, "填写订单号"));
        LinearLayout form = card(ctx);

        // 付款方式（微信 / 支付宝，默认微信，二选一始终有一项选中）
        TextView payLabel = new TextView(ctx);
        payLabel.setText("付款方式");
        payLabel.setTextSize(2, 12.0f);
        payLabel.setTextColor(SUB);
        payLabel.setPadding(dp(ctx, 4.0f), dp(ctx, 10.0f), dp(ctx, 4.0f), dp(ctx, 6.0f));
        form.addView(payLabel);
        LinearLayout payRow = new LinearLayout(ctx);
        payRow.setOrientation(0);
        final TextView orderWx = payTab(ctx, "微信支付", sDonatePay == 0, () -> {
            if (sDonatePay != 0) {
                sDonatePay = 0;
                if (syncPayUi[0] != null) {
                    syncPayUi[0].run();
                }
            }
        });
        LinearLayout.LayoutParams orderWxLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        payRow.addView(orderWx, orderWxLp);
        final TextView orderAli = payTab(ctx, "支付宝", sDonatePay == 1, () -> {
            if (sDonatePay != 1) {
                sDonatePay = 1;
                if (syncPayUi[0] != null) {
                    syncPayUi[0].run();
                }
            }
        });
        LinearLayout.LayoutParams orderAliLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        orderAliLp.leftMargin = dp(ctx, 10.0f);
        payRow.addView(orderAli, orderAliLp);
        LinearLayout.LayoutParams orderPayLp = new LinearLayout.LayoutParams(-1, -2);
        orderPayLp.bottomMargin = dp(ctx, 4.0f);
        form.addView(payRow, orderPayLp);

        final TextView orderWxRef = orderWx;
        final TextView orderAliRef = orderAli;
        syncPayUi[0] = () -> {
            boolean ali = sDonatePay == 1;
            stylePayTab(ctx, wxTab, !ali);
            stylePayTab(ctx, aliTab, ali);
            stylePayTab(ctx, orderWxRef, !ali);
            stylePayTab(ctx, orderAliRef, ali);
            if (qrImg != null) {
                Drawable d = moduleDrawable(ctx, ali ? "vip_ali_qr" : "vip_wx_qr");
                if (d != null) {
                    qrImg.setImageDrawable(d);
                }
            }
            if (missingQr != null) {
                missingQr.setText("收款码资源没打进包里（" + (ali ? "vip_ali_qr" : "vip_wx_qr") + "）");
            }
            payLink.setText(ali ? "点此打开支付宝收款链接 ›" : "点此打开微信收款链接 ›");
            payTip.setText(ali
                    ? "支付宝扫一扫 · 付款后复制账单里的订单号 / 交易单号"
                    : "微信扫一扫 · 付款后复制账单里的交易单号");
        };

        final EditText input = new EditText(ctx);
        input.setHint("粘贴付款账单里的订单号");
        input.setHintTextColor(HINT);
        input.setTextColor(TEXT);
        input.setTextSize(2, 15.0f);
        input.setSingleLine(true);
        input.setPadding(dp(ctx, 4.0f), dp(ctx, 14.0f), dp(ctx, 4.0f), dp(ctx, 10.0f));
        if (!vip && !savedOrder.isEmpty()) {
            input.setText(savedOrder);
        }
        form.addView(input, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(0);
        btnRow.setPadding(0, dp(ctx, 2.0f), 0, dp(ctx, 8.0f));
        final TextView submit = actionButton(ctx, "提交订单号", true);
        LinearLayout.LayoutParams submitLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        btnRow.addView(submit, submitLp);
        final TextView check = actionButton(ctx, "查询状态", false);
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        checkLp.leftMargin = dp(ctx, 10.0f);
        btnRow.addView(check, checkLp);
        form.addView(btnRow);

        submit.setOnClickListener(v -> {
            // 红果是独立账号体系（红果号 != 抖音号）：在红果里提交会把订单绑到红果号上，
            // 抖音主宿主又不认这个绑定，造成一边通过、一边显示「绑定其他抖音号」的分裂状态。
            if (DouDiModule.isHongguo()) {
                Toast.makeText(ctx, "请到抖音里填写订单号（红果号不能绑定）", Toast.LENGTH_SHORT).show();
                return;
            }
            String raw = input.getText().toString();
            if (VipManager.cleanOrder(raw).isEmpty()) {
                Toast.makeText(ctx, "请先填写付款订单号", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!VipManager.validOrder(VipManager.cleanOrder(raw))) {
                Toast.makeText(ctx, "订单号格式不对（6~64 位字母、数字、下划线或横线）", Toast.LENGTH_SHORT).show();
                return;
            }
            if (sDonateBusy) {
                return;
            }
            sDonateBusy = true;
            submit.setAlpha(0.5f);
            VipManager.apply(ctx, raw, sDonatePay == 1 ? "ali" : "wx", (ok, data, error) -> {
                sDonateBusy = false;
                if (ok) {
                    String st = data == null ? "pending" : data.optString("status", "pending");
                    Toast.makeText(ctx, "approved".equals(st) ? "捐赠已生效（永久）" : "已提交，等待审核",
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(ctx, error == null || error.isEmpty() ? "提交失败" : error,
                            Toast.LENGTH_SHORT).show();
                }
                if (refresh != null) {
                    refresh.run();
                }
            });
        });
        check.setOnClickListener(v -> {
            String raw = input.getText().toString();
            if (VipManager.cleanOrder(raw).isEmpty()) {
                Toast.makeText(ctx, "请先填写付款订单号", Toast.LENGTH_SHORT).show();
                return;
            }
            if (sDonateBusy) {
                return;
            }
            sDonateBusy = true;
            check.setAlpha(0.5f);
            VipManager.queryStatus(ctx, raw, (ok, data, error) -> {
                sDonateBusy = false;
                if (ok && data != null) {
                    String st = data.optString("status", "");
                    String msg;
                    if ("approved".equals(st)) {
                        msg = "捐赠已生效（永久）";
                    } else if ("pending".equals(st)) {
                        msg = "还在审核中，请稍后再查";
                    } else if ("rejected".equals(st)) {
                        String reason = data.optString("rejectReason", "");
                        msg = "审核未通过" + (reason.isEmpty() ? "" : "：" + reason);
                    } else if ("other".equals(st)) {
                        msg = "该订单号已绑定其他抖音号";
                    } else if ("unknown".equals(st)) {
                        msg = "后台没查到这笔订单，请核对订单号";
                    } else {
                        msg = "状态：" + st;
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(ctx, error == null || error.isEmpty() ? "查询失败" : error,
                            Toast.LENGTH_SHORT).show();
                }
                if (refresh != null) {
                    refresh.run();
                }
            });
        });
        addTo(list, form);

        TextView foot = new TextView(ctx);
        foot.setText("说明：提交订单后两小时内核对完毕，审核通过后绑定当前"
                + (DouDiModule.isHongguo() ? "红果号" : "抖音号")
                + "并永久有效。");
        foot.setTextSize(2, 12.0f);
        foot.setTextColor(SUB);
        foot.setLineSpacing((float) dp(ctx, 2.0f), 1.0f);
        foot.setPadding(dp(ctx, 20.0f), dp(ctx, 12.0f), dp(ctx, 20.0f), 0);
        list.addView(foot);
        return list;
    }

    private static View rewardCard(Context ctx) {
        LinearLayout card = card(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));

        TextView name = new TextView(ctx);
        name.setText((CharSequence)"支持作者");
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        row.addView((View)name, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));

        TextView desc = new TextView(ctx);
        desc.setText((CharSequence)"查看赞赏码 \u203a");
        desc.setTextSize(2, 13.0f);
        desc.setTextColor(ACCENT);
        desc.setTypeface(medium());
        row.addView((View)desc);

        row.setClickable(false);
        name.setClickable(false);
        desc.setClickable(false);
        card.setClickable(true);
        card.setOnClickListener(v -> showReward(ctx));
        card.addView((View)row);
        return card;
    }

    /** 赞赏码大图：深色蒙层 + 白底二维码，点空白处关掉。 */
    private static void showReward(Context ctx) {
        Drawable qr = moduleDrawable(ctx, "reward_qr");
        if (qr == null) {
            Toast.makeText((Context)ctx, (CharSequence)"赞赏码资源没打进包里", (int)0).show();
            return;
        }
        Dialog dialog = new Dialog(ctx, android.R.style.Theme_Translucent_NoTitleBar);
        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(0xE6000000);
        root.setOnClickListener(v -> dialog.dismiss());

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(1);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius((float)dp(ctx, 22.0f));
        box.setBackground((Drawable)bg);
        box.setPadding(dp(ctx, 18.0f), dp(ctx, 18.0f), dp(ctx, 18.0f), dp(ctx, 16.0f));

        ImageView img = new ImageView(ctx);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        img.setImageDrawable(qr);
        box.addView((View)img, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(dp(ctx, 268.0f), dp(ctx, 268.0f)));

        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"微信扫码 · 感谢支持");
        tip.setTextSize(2, 13.0f);
        tip.setTextColor(0xFF8A8F99);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(-2, -2);
        tipLp.topMargin = dp(ctx, 8.0f);
        box.addView((View)tip, (ViewGroup.LayoutParams)tipLp);

        // 蒙层本身要吃掉点击，否则点卡片边缘会落到下面看不见的控件上
        box.setClickable(true);
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(-2, -2);
        boxLp.gravity = Gravity.CENTER;
        root.addView((View)box, (ViewGroup.LayoutParams)boxLp);

        dialog.setContentView((View)root);
        dialog.show();
    }

    /**
     * 打开交流群链接。
     *
     * <p>宿主是抖音进程里的悬浮窗，Context 不是 Activity，必须带 NEW_TASK。
     * 先走 https 让系统自己分发（装了 Telegram 会直接进群，没装就落浏览器）；
     * 分发不到任何 App 时退到 {@link Intent#createChooser} 再试一次，
     * 还不行就明确报错——绝不静默失败。
     */
    private static void openTelegram(Context ctx) {
        Logs.add("点开交流群 " + TG_GROUP_URL + " ctx=" + ctx.getClass().getName());
        Intent web = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(TG_GROUP_URL));
        web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(web);
            Logs.add("交流群已交系统分发");
            return;
        } catch (Throwable first) {
            Logs.add("打开交流群失败(直连)："
                    + first.getClass().getSimpleName() + " " + first.getMessage());
        }
        try {
            Intent chooser = Intent.createChooser(
                    new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(TG_GROUP_URL)),
                    "打开交流群");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(chooser);
            return;
        } catch (Throwable second) {
            Logs.add("打开交流群失败(选择器)："
                    + second.getClass().getSimpleName() + " " + second.getMessage());
        }
        Toast.makeText((Context)ctx,
                (CharSequence)("没有可打开链接的应用，请手动访问 " + TG_GROUP_URL),
                (int)1).show();
    }

    /**
     * 打开收款入口。
     *
     * <p>支付宝：https://qr.alipay.com/… 交给系统处理。
     *
     * <p>微信：{@code wxp://} 收款码链接微信不允许第三方 App 直接拉起收银台
     * （官方只给白名单里的厂商扫一扫开放），所以不再指望直接跳付款页，改成：
     * 把收款码存到相册（Pictures/抖牛收款码.png）→ 尝试拉起微信扫一扫
     * {@code weixin://dl/scan}，不行就打开微信首页 → 提示从相册选收款码付款。
     */
    private static void openPayLink(Context ctx, boolean ali) {
        if (!ali) {
            openWechatPay(ctx);
            return;
        }
        final String url = PAY_LINK_ALI;
        Logs.add("点开收款链接 " + url);
        Intent web = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
        web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(web);
            return;
        } catch (Throwable first) {
            Logs.add("打开收款链接失败：" + first.getClass().getSimpleName()
                    + " " + first.getMessage());
        }
        Toast.makeText(ctx, "没有可打开链接的应用，请用支付宝扫一扫上方收款码", Toast.LENGTH_LONG).show();
    }

    /** 微信收款：保存收款码到相册 + 拉起微信扫一扫（或微信首页）。 */
    private static void openWechatPay(Context ctx) {
        Logs.add("打开微信收款：保存收款码到相册并拉起微信");
        final boolean saved = saveQrToAlbum(ctx, "vip_wx_qr", "抖牛收款码");
        boolean launched = false;
        try {
            Intent scan = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("weixin://dl/scan"));
            scan.setPackage("com.tencent.mm");
            scan.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (scan.resolveActivity(ctx.getPackageManager()) != null) {
                ctx.startActivity(scan);
                launched = true;
            }
        } catch (Throwable t) {
            Logs.add("weixin://dl/scan 打不开：" + t.getClass().getSimpleName());
        }
        if (!launched) {
            try {
                Intent wx = ctx.getPackageManager().getLaunchIntentForPackage("com.tencent.mm");
                if (wx != null) {
                    wx.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(wx);
                    launched = true;
                }
            } catch (Throwable ignored) {
            }
        }
        String msg;
        if (!launched) {
            msg = "未安装微信，请用另一部手机扫描上方收款码";
        } else if (saved) {
            msg = "收款码已存到相册：微信「扫一扫」→ 右上角相册 → 选「抖牛收款码」付款";
        } else {
            msg = "请用微信「扫一扫」扫描上方收款码付款";
        }
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
    }

    /** 把收款码图片存到系统相册，返回是否成功。 */
    private static boolean saveQrToAlbum(Context ctx, String resName, String displayName) {
        try {
            Drawable d = moduleDrawable(ctx, resName);
            if (d == null) {
                return false;
            }
            Bitmap bmp;
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                bmp = ((BitmapDrawable) d).getBitmap();
            } else {
                int w = Math.max(1, d.getIntrinsicWidth());
                int h = Math.max(1, d.getIntrinsicHeight());
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                d.setBounds(0, 0, w, h);
                d.draw(c);
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, displayName + ".png");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            if (Build.VERSION.SDK_INT >= 29) {
                v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/抖牛");
                v.put(MediaStore.Images.Media.IS_PENDING, 1);
            }
            ContentResolver cr = ctx.getContentResolver();
            android.net.Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) {
                return false;
            }
            try (java.io.OutputStream os = cr.openOutputStream(uri)) {
                if (os == null || !bmp.compress(Bitmap.CompressFormat.PNG, 100, os)) {
                    return false;
                }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                cr.update(uri, done, null, null);
            }
            return true;
        } catch (Throwable t) {
            Logs.add("保存收款码失败：" + t.getClass().getSimpleName() + " " + t.getMessage());
            return false;
        }
    }

    /** 牛系列五个模块：名称、模块包名、头像资源名。包名为空表示还没上架。 */
    private static final String[][] NIU_SERIES = {
            {"抖牛", "com.doudi.module", "ic_doudi"},
            {"Q牛", "com.qmod.module", "niu_q"},
            {"B牛", "", "niu_b"},
            {"W牛", "io.wx1.mod", "niu_w"},
            {"WB牛", "com.wbn.module", "niu_wb"}
    };

    /**
     * 牛系列展示位：一排五个模块图标。
     *
     * <p>只是展示 + 一键打开，不参与任何功能开关；没装的模块压暗，
     * 点一下提示「本机还没安装」，不会静默无反应。
     */
    private static View niuSeriesCard(Context ctx) {
        LinearLayout card = card(ctx);
        card.setPadding(dp(ctx, 4.0f), dp(ctx, 22.0f), dp(ctx, 4.0f), dp(ctx, 20.0f));
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(Gravity.TOP);
        for (String[] item : NIU_SERIES) {
            row.addView(niuTile(ctx, item[0], item[1], item[2]),
                    (ViewGroup.LayoutParams) new LinearLayout.LayoutParams(0, -2, 1.0f));
        }
        card.addView((View)row);
        return card;
    }

    private static View niuTile(Context ctx, String name, String pkg, String iconName) {
        boolean installed = versionOf(ctx, pkg) != null;
        boolean current = MODULE_PACKAGE.equals(pkg);
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(1);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.setPadding(0, dp(ctx, 2.0f), 0, 0);

        // 统一垫一块圆角底板：五张头像有的白底、有的透明底，
        // 不垫底板就会出现「有的带底、有的不带」的参差感。
        FrameLayout iconWrap = new FrameLayout(ctx);
        GradientDrawable plate = new GradientDrawable();
        plate.setColor(0xFFFFFFFF);
        plate.setCornerRadius((float)dp(ctx, 18.0f));
        plate.setStroke(Math.max(1, dp(ctx, 0.8f)), darkTheme ? 0x24FFFFFF : 0x12000000);
        iconWrap.setBackground((Drawable)plate);

        ImageView icon = new ImageView(ctx);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Drawable art = moduleDrawable(ctx, iconName);
        if (art != null) {
            icon.setImageDrawable(art);
        }
        FrameLayout.LayoutParams iconLp =
                new FrameLayout.LayoutParams(dp(ctx, 48.0f), dp(ctx, 48.0f));
        iconLp.gravity = Gravity.CENTER;
        iconWrap.addView((View)icon, (ViewGroup.LayoutParams)iconLp);
        if (current) {
            // 正在用的这个（抖牛）右上角点一个小圆点，一眼能认出来
            View dot = new View(ctx);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(ACCENT);
            dotBg.setStroke(Math.max(1, dp(ctx, 1.5f)), cardColor());
            dot.setBackground((Drawable)dotBg);
            FrameLayout.LayoutParams dotLp =
                    new FrameLayout.LayoutParams(dp(ctx, 8.0f), dp(ctx, 8.0f));
            dotLp.gravity = Gravity.TOP | Gravity.END;
            dotLp.topMargin = -dp(ctx, 2.0f);
            dotLp.rightMargin = -dp(ctx, 2.0f);
            iconWrap.addView(dot, (ViewGroup.LayoutParams)dotLp);
        }
        LinearLayout.LayoutParams wrapLp =
                new LinearLayout.LayoutParams(dp(ctx, 60.0f), dp(ctx, 60.0f));
        tile.addView((View)iconWrap, (ViewGroup.LayoutParams)wrapLp);

        TextView title = new TextView(ctx);
        title.setText((CharSequence)name);
        title.setTextSize(2, 14.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        title.setSingleLine(true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-1, -2);
        titleLp.topMargin = dp(ctx, 10.0f);
        tile.addView((View)title, (ViewGroup.LayoutParams)titleLp);

        // 没装的压暗，但仍占位——系列是「全景」，不是「只列有的」
        tile.setAlpha(installed ? 1.0f : 0.62f);
        tile.setOnClickListener(v -> openNiu(ctx, name, pkg));
        return tile;
    }

    private static void openNiu(Context ctx, String name, String pkg) {
        if (MODULE_PACKAGE.equals(pkg)) {
            Toast.makeText((Context)ctx,
                    (CharSequence)("当前用的就是" + name + " " + moduleVersion(ctx)), (int)0).show();
            return;
        }
        if (versionOf(ctx, pkg) == null) {
            Toast.makeText((Context)ctx, (CharSequence)(name + " 本机还没安装"), (int)0).show();
            return;
        }
        try {
            Intent intent = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent == null) {
                Toast.makeText((Context)ctx, (CharSequence)(name + " 没有可打开的界面"), (int)0).show();
                return;
            }
            ctx.startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText((Context)ctx, (CharSequence)(name + " 打不开：" + t.getClass().getSimpleName()), (int)0).show();
        }
    }

    private static String versionOf(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        try {
            return ctx.getPackageManager().getPackageInfo(pkg, 0).versionName;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 图标资源在模块自己的包里，必须用模块上下文取，宿主的资源表里没有这张图。
     *
     * <p>免 root 版设备上没装模块 App，取不到真图，这里交给 ModuleArt 现画一个替代，
     * 只有二维码这类没法伪造的资源仍然返回 null。
     */
    private static Drawable moduleDrawable(Context ctx, String name) {
        return ModuleArt.get(ctx, name);
    }

    private static View userCard(Context ctx) {
        HostUser.Info info = null;
        try {
            info = HostUser.get(ctx.getClassLoader());
        }
        catch (Throwable throwable) {
            // empty catch block
        }
        String nickname = info != null && info.nickname != null ? info.nickname : "未读取到账号";
        String account = info != null && info.uniqueId != null ? info.uniqueId : "未读取到账号";
        LinearLayout card = card(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 8.0f));
        row.addView(avatarView(ctx, info == null ? null : info.avatar));
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        text.setPadding(dp(ctx, 12.0f), 0, dp(ctx, 8.0f), 0);
        TextView name = new TextView(ctx);
        name.setText((CharSequence)nickname);
        name.setTextSize(2, 17.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        text.addView((View)name);
        TextView sub = new TextView(ctx);
        sub.setText((CharSequence)account);
        sub.setTextSize(2, 13.0f);
        sub.setTextColor(SUB);
        sub.setPadding(0, dp(ctx, 4.0f), 0, 0);
        text.addView((View)sub);
        row.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        // 账号卡片右上角胶囊：显示用户身份 —— 未捐赠「普通用户」，捐赠后「捐赠用户」。
        // 版本号仍在首页「版本」与关于页里看。
        boolean vipUser = VipManager.isVip(ctx);
        TextView version = new TextView(ctx);
        version.setText((CharSequence) (vipUser ? "捐赠用户" : "普通用户"));
        version.setTypeface(medium());
        GradientDrawable rolePill = new GradientDrawable();
        rolePill.setCornerRadius((float) dp(ctx, 20.0f));
        if (vipUser) {
            version.setTextColor(GREEN);
            rolePill.setColor(blend(GREEN, cardColor(), darkTheme ? 0.24f : 0.12f));
        } else {
            version.setTextColor(SUB);
            rolePill.setColor(PILL_BG);
        }
        version.setBackground((Drawable) rolePill);
        version.setPadding(dp(ctx, 12.0f), dp(ctx, 5.0f), dp(ctx, 12.0f), dp(ctx, 5.0f));
        row.addView((View)version);
        card.addView((View)row);
        return card;
    }

    private static View avatarView(Context ctx, String url) {
        int size = dp(ctx, 52.0f);
        int radius = size / 2;
        FrameLayout holder = new FrameLayout(ctx);
        TextView fallback = new TextView(ctx);
        fallback.setText((CharSequence)"牛");
        fallback.setGravity(17);
        fallback.setTextColor(-1);
        fallback.setTextSize(2, 18.0f);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(1);
        bg.setColor(ACCENT);
        fallback.setBackground((Drawable)bg);
        holder.addView((View)fallback, (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(size, size));
        if (url != null && !url.isEmpty()) {
            ImageView image = new ImageView(ctx);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            holder.addView((View)image, (ViewGroup.LayoutParams)new FrameLayout.LayoutParams(size, size));
            loadAvatar(url, image, size, radius);
        }
        return holder;
    }

    private static void loadAvatar(String url, ImageView target, int size, int radius) {
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection)new URL(url).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(8000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36");
                c.setRequestProperty("Referer", "https://www.douyin.com/");
                int code = c.getResponseCode();
                if (code != 200) {
                    Logs.trace("头像 HTTP " + code + " " + url);
                    return;
                }
                InputStream in = c.getInputStream();
                Bitmap raw = BitmapFactory.decodeStream((InputStream)in);
                in.close();
                if (raw == null) {
                    Logs.trace("头像解码失败");
                    return;
                }
                Bitmap out = rounded(raw, size, radius);
                target.post(() -> {
                    try {
                        target.setImageBitmap(out);
                    }
                    catch (Throwable throwable) {
                        // empty catch block
                    }
                });
            }
            catch (Throwable t) {
                Logs.trace("头像异常 " + t);
            }
        }, "doudi-avatar").start();
    }

    private static Bitmap rounded(Bitmap source, int size, int radius) {
        Bitmap scaled = Bitmap.createScaledBitmap((Bitmap)source, (int)size, (int)size, (boolean)true);
        Bitmap out = Bitmap.createBitmap((int)size, (int)size, (Bitmap.Config)Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(1);
        paint.setShader((Shader)new BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(new RectF(0.0f, 0.0f, (float)size, (float)size), (float)radius, (float)radius, paint);
        return out;
    }

    private static void pickImage(Context ctx) {
        Activity activity = activityOf(ctx);
        if (activity == null) {
            Toast.makeText((Context)ctx, (CharSequence)"请在抖音内打开面板再选图", (int)0).show();
            return;
        }
        Intent intent = null;
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                intent = new Intent("android.provider.action.PICK_IMAGES");
                intent.setType("image/*");
            }
            catch (Throwable ignored) {
                intent = null;
            }
        }
        if (intent == null) {
            intent = new Intent("android.intent.action.OPEN_DOCUMENT");
            intent.addCategory("android.intent.category.OPENABLE");
            intent.setType("image/*");
        }
        intent.addFlags(1);
        try {
            activity.startActivityForResult(intent, 3341);
        }
        catch (Throwable t) {
            Logs.error("拉起相册失败 " + t.getClass().getSimpleName());
            Toast.makeText((Context)ctx, (CharSequence)"打不开相册，换内置渐变试试", (int)0).show();
        }
    }

    private static Activity activityOf(Context ctx) {
        Context current = ctx;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) {
                return (Activity)current;
            }
            current = ((ContextWrapper)current).getBaseContext();
        }
        return current instanceof Activity ? (Activity)current : null;
    }

    /** 读出用户选的 .json，校验后暂存；真正写入在点「保存」时由 savePendingPersona 干。 */
    private static void importPersonaFromUri(Uri uri) {
        Context ctx = sCtxRef == null ? null : sCtxRef.get();
        if (ctx == null) {
            Logs.error("选人设文件回来了，但面板已关闭");
            return;
        }
        try {
            java.io.InputStream in = ctx.getContentResolver().openInputStream(uri);
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = in.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }
            in.close();
            String json = buffer.toString("UTF-8");
            org.json.JSONObject object = new org.json.JSONObject(json);
            final String id = object.optString("id", "").trim();
            final String name = object.optString("name", "").trim();
            if (id.isEmpty() || name.isEmpty()) {
                Toast.makeText(ctx, "这不是人设文件：至少要有 id 和 name",
                        Toast.LENGTH_LONG).show();
                return;
            }
            sPendingPersona = new String[]{id, name, json};
            Toast.makeText(ctx, "已选择 " + name + "，点「保存」写入", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Logs.error("读取人设文件失败 " + t.getClass().getSimpleName());
            Toast.makeText(ctx, "读取失败：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
        }
    }

    public static void onActivityResult(int requestCode, int resultCode, Intent data) {
        View root;
        if (requestCode == REQ_PICK_PERSONA) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                importPersonaFromUri(data.getData());
            }
            return;
        }
        if (requestCode != 3341) {
            return;
        }
        if (resultCode != -1 || data == null || data.getData() == null) {
            return;
        }
        Store store = sStoreRef == null ? null : (Store)sStoreRef.get();
        Context ctx = sCtxRef == null ? null : (Context)sCtxRef.get();
        View view = root = sRoot == null ? null : (View)sRoot.get();
        if (store == null || ctx == null) {
            Logs.error("选图回来了但面板已关闭，下次重开生效");
            return;
        }
        Uri uri = data.getData();
        try {
            ctx.getContentResolver().takePersistableUriPermission(uri, 1);
        }
        catch (Throwable throwable) {
            // empty catch block
        }
        store.putString("theme_bg", "uri:" + uri);
        Logs.add("背景 = 自定义图片 " + uri);
        if (root != null) {
            root.setBackground(panelBackground(ctx, store));
        }
        Toast.makeText((Context)ctx, (CharSequence)"背景已更新", (int)0).show();
        if (sRebuild != null) {
            sRebuild.run();
        }
    }

    private static View backButton(Context ctx, Runnable onClick) {
        TextView button = new TextView(ctx);
        button.setText((CharSequence)"‹");
        button.setTextSize(2, 22.0f);
        button.setTextColor(TEXT);
        button.setGravity(17);
        button.setTypeface(medium());
        button.setPadding(0, 0, dp(ctx, 1.5f), dp(ctx, 2.0f));
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(1);
        circle.setColor(darkTheme ? -14935006 : -1);
        circle.setStroke(Math.max(1, dp(ctx, 1.0f)), STROKE);
        ColorStateList ripple = ColorStateList.valueOf((int)blend(ACCENT, -1, 0.35f));
        button.setBackground((Drawable)new RippleDrawable(ripple, (Drawable)circle, null));
        button.setClickable(true);
        button.setOnClickListener(v -> {
            if (onClick != null) {
                onClick.run();
            }
        });
        return button;
    }

    private static View settingRow(Context ctx, int icon, String title, String value, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));
        row.setClickable(true);
        if (onClick != null) {
            row.setOnClickListener(v -> onClick.run());
        }
        if (icon >= 0) {
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 20.0f), dp(ctx, 20.0f));
            iconLp.rightMargin = dp(ctx, 14.0f);
            row.addView(iconView(ctx, icon), (ViewGroup.LayoutParams)iconLp);
        }
        TextView name = new TextView(ctx);
        name.setText((CharSequence)title);
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        row.addView((View)name, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView valueView = new TextView(ctx);
        valueView.setText((CharSequence)value);
        valueView.setTextSize(2, 12.5f);
        valueView.setTextColor(SUB);
        row.addView((View)valueView);
        TextView arrow = new TextView(ctx);
        arrow.setText((CharSequence)"›");
        arrow.setTextSize(2, 18.0f);
        arrow.setTextColor(HINT);
        arrow.setPadding(dp(ctx, 6.0f), 0, 0, 0);
        row.addView((View)arrow);
        return row;
    }

    private static String themeModeOf(Store store) {
        String mode = store.getString("theme_mode", "");
        if ("dark".equals(mode) || "light".equals(mode) || "auto".equals(mode)) {
            return mode;
        }
        return store.getBoolean("ui_dark", false) ? "dark" : "light";
    }

    private static String themeModeLabel(Store store) {
        String mode = themeModeOf(store);
        if ("dark".equals(mode)) {
            return "深色";
        }
        if ("auto".equals(mode)) {
            return "跟随系统";
        }
        return "浅色";
    }

    private static View themePresetRow(Context ctx, Store store, Runnable onReopen) {
        Theme.Preset preset = Theme.byId(store.getString("theme_preset", ""));
        return settingRow(ctx, 4, "主题风格", preset.name + " · " + preset.desc, () -> themePresetDialog(ctx, store, onReopen));
    }

    private static void themePresetDialog(Context ctx, Store store, Runnable onReopen) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 16.0f), dp(ctx, 4.0f), dp(ctx, 16.0f), dp(ctx, 4.0f));
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"一套主题会同时换主色、副色和背景渐变。选完立刻生效；还想微调可以回上一页改「主题色」。");
        tip.setTextSize(2, 10.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
        tip.setPadding(dp(ctx, 4.0f), 0, dp(ctx, 4.0f), dp(ctx, 10.0f));
        content.addView((View)tip);
        String current = Theme.byId((String)store.getString((String)"theme_preset", (String)"")).id;
        Dialog[] holder = new Dialog[1];
        LinearLayout row = null;
        for (int i = 0; i < Theme.PRESETS.length; ++i) {
            if (i % 2 == 0) {
                row = new LinearLayout(ctx);
                row.setOrientation(0);
                content.addView((View)row);
            }
            Theme.Preset preset = Theme.PRESETS[i];
            boolean active = preset.id.equals(current);
            LinearLayout cell = new LinearLayout(ctx);
            cell.setOrientation(1);
            cell.setPadding(dp(ctx, 4.0f), dp(ctx, 6.0f), dp(ctx, 4.0f), dp(ctx, 8.0f));
            cell.setClickable(true);
            FrameLayout preview = new FrameLayout(ctx);
            GradientDrawable swatch = new GradientDrawable(GradientDrawable.Orientation.TL_BR, preset.lightBg);
            swatch.setCornerRadius((float)dp(ctx, 14.0f));
            if (active) {
                swatch.setStroke(dp(ctx, 2.5f), preset.accent);
            }
            preview.setBackground((Drawable)swatch);
            View mock = new View(ctx);
            GradientDrawable mockBg = new GradientDrawable();
            mockBg.setCornerRadius((float)dp(ctx, 7.0f));
            mockBg.setColor(-419430401);
            mock.setBackground((Drawable)mockBg);
            FrameLayout.LayoutParams mockLp = new FrameLayout.LayoutParams(-1, dp(ctx, 18.0f));
            mockLp.setMargins(dp(ctx, 10.0f), 0, dp(ctx, 10.0f), 0);
            mockLp.gravity = 16;
            preview.addView(mock, (ViewGroup.LayoutParams)mockLp);
            View dot = new View(ctx);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(1);
            dotBg.setColor(preset.accent);
            dot.setBackground((Drawable)dotBg);
            FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dp(ctx, 12.0f), dp(ctx, 12.0f));
            dotLp.gravity = 8388661;
            dotLp.setMargins(0, dp(ctx, 8.0f), dp(ctx, 8.0f), 0);
            preview.addView(dot, (ViewGroup.LayoutParams)dotLp);
            LinearLayout.LayoutParams previewLp = new LinearLayout.LayoutParams(-1, dp(ctx, 58.0f));
            cell.addView((View)preview, (ViewGroup.LayoutParams)previewLp);
            TextView name = new TextView(ctx);
            name.setText((CharSequence)(preset.name + (active ? "  ✓" : "")));
            name.setTextSize(2, 12.5f);
            name.setTextColor(active ? preset.accent : TEXT);
            name.setTypeface(medium());
            name.setPadding(0, dp(ctx, 7.0f), 0, 0);
            cell.addView((View)name);
            TextView desc = new TextView(ctx);
            desc.setText((CharSequence)preset.desc);
            desc.setTextSize(2, 10.5f);
            desc.setTextColor(SUB);
            cell.addView((View)desc);
            cell.setOnClickListener(v -> {
                store.putString("theme_preset", preset.id);
                store.putInt("theme_accent", preset.accent);
                String bg = store.getString("theme_bg", "");
                if (bg != null && bg.startsWith("grad:")) {
                    store.putString("theme_bg", "");
                }
                Logs.add("主题风格 = " + preset.name);
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (onReopen != null) {
                    onReopen.run();
                }
            });
            row.addView((View)cell, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        }
        holder[0] = sheet(ctx, "主题风格", (View)content, "关闭", null, null, null);
    }

    /* ---------------------------------------------------------- 抖音主题（宿主界面换肤） */

    private static String dyHex(int color) {
        return String.format(java.util.Locale.US, "#%06X", color & 0xFFFFFF);
    }

    private static int dyAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private static int dyThemeAccent(Store store) {
        int c = store.getInt(Config.KEY_DY_THEME_ACCENT, 0xFFFE2C55);
        if ((c >>> 24) == 0) {
            c |= 0xFF000000;
        }
        return c;
    }

    private static String dyThemeSummary(Store store) {
        Theme.Preset p = Theme.byId(store.getString(Config.KEY_DY_THEME_PRESET, "douyin"));
        return p.name + " " + dyHex(dyThemeAccent(store));
    }

    private static void dyThemePresetDialog(Context ctx, Store store, Runnable refresh) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 16.0f), dp(ctx, 4.0f), dp(ctx, 16.0f), dp(ctx, 4.0f));
        TextView tip = new TextView(ctx);
        tip.setText("选一套抖音界面主题：主色决定底栏选中项与强调色文字，底栏底色会自动跟主色混一点。");
        tip.setTextSize(2, 10.0f);
        tip.setTextColor(SUB);
        tip.setLineSpacing(dp(ctx, 3.0f), 1.0f);
        tip.setPadding(dp(ctx, 4.0f), 0, dp(ctx, 4.0f), dp(ctx, 10.0f));
        content.addView(tip);
        String current = Theme.byId(store.getString(Config.KEY_DY_THEME_PRESET, "douyin")).id;
        Dialog[] holder = new Dialog[1];
        LinearLayout row = null;
        for (int i = 0; i < Theme.PRESETS.length; i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(ctx);
                row.setOrientation(0);
                content.addView(row);
            }
            final Theme.Preset preset = Theme.PRESETS[i];
            boolean active = preset.id.equals(current);
            LinearLayout cell = new LinearLayout(ctx);
            cell.setOrientation(1);
            cell.setPadding(dp(ctx, 4.0f), dp(ctx, 6.0f), dp(ctx, 4.0f), dp(ctx, 8.0f));
            cell.setClickable(true);
            FrameLayout preview = new FrameLayout(ctx);
            GradientDrawable swatch = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    darkTheme ? preset.darkBg : preset.lightBg);
            swatch.setCornerRadius(dp(ctx, 14.0f));
            if (active) {
                swatch.setStroke(dp(ctx, 2.5f), preset.accent);
            }
            preview.setBackground(swatch);
            View mock = new View(ctx);
            GradientDrawable mockBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{dyAlpha(Theme.blend(darkTheme ? 0xFF111114 : 0xFFF7F7F9, preset.accent,
                            darkTheme ? 0.22f : 0.10f), 0xE0),
                            darkTheme ? 0xF0111114 : 0xF0F7F7F9});
            float rr = dp(ctx, 8.0f);
            mockBg.setCornerRadii(new float[]{rr, rr, rr, rr, 0f, 0f, 0f, 0f});
            mockBg.setStroke(Math.max(1, dp(ctx, 1.0f)), dyAlpha(preset.accent, 0x88));
            mock.setBackground(mockBg);
            FrameLayout.LayoutParams mockLp = new FrameLayout.LayoutParams(-1, dp(ctx, 20.0f));
            mockLp.setMargins(dp(ctx, 10.0f), 0, dp(ctx, 10.0f), 0);
            mockLp.gravity = 80;
            preview.addView(mock, mockLp);
            View dot = new View(ctx);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(1);
            dotBg.setColor(preset.accent);
            dot.setBackground(dotBg);
            FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dp(ctx, 12.0f), dp(ctx, 12.0f));
            dotLp.gravity = 8388661;
            dotLp.setMargins(0, dp(ctx, 8.0f), dp(ctx, 8.0f), 0);
            preview.addView(dot, dotLp);
            cell.addView(preview, new LinearLayout.LayoutParams(-1, dp(ctx, 58.0f)));
            TextView name = new TextView(ctx);
            name.setText(preset.name + (active ? "  ✓" : ""));
            name.setTextSize(2, 12.5f);
            name.setTextColor(active ? preset.accent : TEXT);
            name.setTypeface(medium());
            name.setPadding(0, dp(ctx, 7.0f), 0, 0);
            cell.addView(name);
            TextView desc = new TextView(ctx);
            desc.setText(preset.desc);
            desc.setTextSize(2, 10.5f);
            desc.setTextColor(SUB);
            cell.addView(desc);
            cell.setOnClickListener(v -> {
                store.putString(Config.KEY_DY_THEME_PRESET, preset.id);
                store.putInt(Config.KEY_DY_THEME_ACCENT, preset.accent);
                Logs.add("抖音主题配色 = " + preset.name + " " + dyHex(preset.accent));
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (refresh != null) {
                    refresh.run();
                }
            });
            row.addView(cell, new LinearLayout.LayoutParams(0, -2, 1.0f));
        }
        holder[0] = sheet(ctx, "主题配色", (View) content, "关闭", null, null, null);
    }

    /** 抖音主题的效果预览：一个迷你手机 + 视频占位 + 按当前配置渲染的底栏。 */
    private static View dyThemePreview(Context ctx, Store store) {
        int accent = dyThemeAccent(store);
        boolean glass = store.getBoolean(Config.KEY_DY_THEME_GLASS, true);
        boolean barOn = store.getBoolean(Config.KEY_DY_THEME_BAR, true);
        boolean tintOn = store.getBoolean(Config.KEY_DY_THEME_TINT, true);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(1);
        box.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 4.0f));

        TextView caption = new TextView(ctx);
        caption.setText("实时预览");
        caption.setTextSize(2, 12.0f);
        caption.setTextColor(SUB);
        caption.setPadding(dp(ctx, 2.0f), 0, 0, dp(ctx, 8.0f));
        box.addView(caption);

        FrameLayout phone = new FrameLayout(ctx);
        GradientDrawable phoneBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0C0C10, 0xFF17171E});
        phoneBg.setCornerRadius(dp(ctx, 22.0f));
        phoneBg.setStroke(Math.max(1, dp(ctx, 1.0f)), 0x22FFFFFF);
        phone.setBackground(phoneBg);
        phone.setPadding(dp(ctx, 10.0f), dp(ctx, 12.0f), dp(ctx, 10.0f), dp(ctx, 10.0f));
        box.addView(phone, new LinearLayout.LayoutParams(-1, dp(ctx, 172.0f)));

        View video = new View(ctx);
        GradientDrawable videoBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Theme.blend(0xFF1A1A22, accent, 0.34f), 0xFF101014,
                        Theme.blend(0xFF0E0E12, accent, 0.16f)});
        videoBg.setCornerRadius(dp(ctx, 14.0f));
        video.setBackground(videoBg);
        phone.addView(video, new FrameLayout.LayoutParams(-1, -1));

        // 顶部标签示意：关注（强调色）/ 推荐
        LinearLayout topTabs = new LinearLayout(ctx);
        topTabs.setOrientation(0);
        topTabs.setPadding(dp(ctx, 12.0f), dp(ctx, 8.0f), 0, 0);
        String[] topNames = {"关注", "推荐"};
        for (int i = 0; i < topNames.length; i++) {
            TextView tt = new TextView(ctx);
            boolean sel = i == 0;
            tt.setText(topNames[i]);
            tt.setTextSize(2, 11.0f);
            tt.setTextColor(sel && tintOn ? accent : (sel ? 0xFFFE2C55 : 0xCCFFFFFF));
            tt.setTypeface(sel ? medium() : null);
            if (i > 0) {
                tt.setPadding(dp(ctx, 12.0f), 0, 0, 0);
            }
            topTabs.addView(tt);
        }
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(-2, -2, 48);
        phone.addView(topTabs, topLp);

        // 右侧操作栏示意
        LinearLayout side = new LinearLayout(ctx);
        side.setOrientation(1);
        side.setGravity(17);
        for (int i = 0; i < 3; i++) {
            View s = new View(ctx);
            GradientDrawable sg = new GradientDrawable();
            sg.setShape(1);
            sg.setColor(0x55FFFFFF);
            s.setBackground(sg);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(ctx, 16.0f), dp(ctx, 16.0f));
            slp.bottomMargin = dp(ctx, 10.0f);
            side.addView(s, slp);
        }
        FrameLayout.LayoutParams sideLp = new FrameLayout.LayoutParams(-2, -2, 53);
        sideLp.setMargins(0, dp(ctx, 44.0f), dp(ctx, 12.0f), 0);
        phone.addView(side, sideLp);

        // 底部导航：和宿主里同一套配色规则
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(0);
        bar.setGravity(16);
        bar.setPadding(dp(ctx, 10.0f), dp(ctx, 9.0f), dp(ctx, 10.0f), dp(ctx, 9.0f));
        if (barOn) {
            int surface = 0xFF111114;
            int topBase = Theme.blend(surface, accent, 0.22f);
            int top = glass ? dyAlpha(topBase, 0xD9) : topBase;
            int bottom = glass ? dyAlpha(surface, 0xEB) : surface;
            GradientDrawable barBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{top, bottom});
            float r = dp(ctx, 14.0f);
            barBg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
            barBg.setStroke(Math.max(1, dp(ctx, 1.0f)), dyAlpha(accent, 0x66));
            bar.setBackground(barBg);
        } else {
            GradientDrawable plain = new GradientDrawable();
            plain.setColor(0xF2111114);
            plain.setCornerRadius(dp(ctx, 12.0f));
            bar.setBackground(plain);
        }
        String[] tabs = {"首页", "朋友", "消息", "我"};
        int[] tabIcons = {0, 41, 21, 18};
        for (int i = 0; i < tabs.length; i++) {
            boolean sel = i == 0;
            // 底栏换肤关着时，选中项保持抖音原来的品牌红（强调色只扫页面文字、不碰底栏）。
            int color = !barOn ? (sel ? 0xFFFE2C55 : 0xFF8A8A93) : (sel ? accent : 0xFF8A8A93);
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(1);
            item.setGravity(17);
            ImageView icon = new ImageView(ctx);
            icon.setImageDrawable(new IconDrawable(tabIcons[i], color));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(ctx, 16.0f), dp(ctx, 16.0f));
            ilp.bottomMargin = dp(ctx, 3.0f);
            item.addView(icon, ilp);
            TextView label = new TextView(ctx);
            label.setText(tabs[i]);
            label.setTextSize(2, 9.5f);
            label.setTextColor(color);
            label.setGravity(17);
            item.addView(label);
            bar.addView(item, new LinearLayout.LayoutParams(0, -2, 1.0f));
        }
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(-1, -2, 80);
        phone.addView(bar, barLp);

        TextView foot = new TextView(ctx);
        foot.setText("主题色 " + dyHex(accent) + " · 底栏 " + (barOn ? (glass ? "毛玻璃" : "实色") : "原样")
                + " · 强调色 " + (tintOn ? "已替换" : "原样"));
        foot.setTextSize(2, 11.0f);
        foot.setTextColor(SUB);
        foot.setPadding(dp(ctx, 2.0f), dp(ctx, 8.0f), dp(ctx, 2.0f), 0);
        box.addView(foot);
        return box;
    }

    private static View themeModeRow(Context ctx, Store store, Runnable onReopen) {
        return settingRow(ctx, 4, "主题模式", themeModeLabel(store), () -> themeModeDialog(ctx, store, onReopen));
    }

    private static void themeModeDialog(Context ctx, Store store, Runnable onReopen) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 4.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        String[] keys = new String[]{"auto", "light", "dark"};
        String[] labels = new String[]{"跟随系统", "浅色", "深色"};
        String[] descs = new String[]{"系统切夜间时面板跟着变", "始终浅色（浅蓝渐变）", "始终深色（省电、夜里不刺眼）"};
        String current = themeModeOf(store);
        Dialog[] holder = new Dialog[1];
        for (int i = 0; i < keys.length; ++i) {
            String key = keys[i];
            boolean active = key.equals(current);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(1);
            row.setPadding(0, dp(ctx, 12.0f), 0, dp(ctx, 12.0f));
            row.setClickable(true);
            TextView title = new TextView(ctx);
            title.setText((CharSequence)labels[i]);
            title.setTextSize(2, 15.0f);
            title.setTextColor(active ? ACCENT : TEXT);
            title.setTypeface(medium());
            row.addView((View)title);
            TextView sub = new TextView(ctx);
            sub.setText((CharSequence)descs[i]);
            sub.setTextSize(2, 11.5f);
            sub.setTextColor(SUB);
            sub.setPadding(0, dp(ctx, 3.0f), 0, 0);
            row.addView((View)sub);
            row.setOnClickListener(v -> {
                store.putString("theme_mode", key);
                store.putBoolean("ui_dark", "dark".equals(key));
                Logs.add("主题模式 = " + key);
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (onReopen != null) {
                    onReopen.run();
                }
            });
            content.addView((View)row);
            if (i >= keys.length - 1) continue;
            content.addView(divider(ctx));
        }
        holder[0] = sheet(ctx, "主题模式", (View)content, "关闭", null, null, null);
    }

    private static View accentRow(Context ctx, Store store, Runnable onReopen) {
        int accent = store.getInt("theme_accent", -119723);
        return settingRow(ctx, 4, "主题色", colorName(accent), () -> accentDialog(ctx, store, onReopen));
    }

    private static String colorName(int color) {
        for (int i = 0; i < ACCENTS.length; ++i) {
            if (ACCENTS[i] != color) continue;
            String[] names = new String[]{"抖音红", "天蓝", "薄荷绿", "紫罗兰", "琥珀", "樱花粉", "青绿", "石墨"};
            return names[i];
        }
        return "自定义";
    }

    private static void accentDialog(Context ctx, Store store, Runnable onReopen) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 12.0f), dp(ctx, 20.0f), dp(ctx, 12.0f));
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"选一个主色，按钮、开关、选中态都会跟着变。");
        tip.setTextSize(2, 11.5f);
        tip.setTextColor(SUB);
        tip.setPadding(0, 0, 0, dp(ctx, 10.0f));
        content.addView((View)tip);
        int current = store.getInt("theme_accent", -119723);
        Dialog[] holder = new Dialog[1];
        LinearLayout row = null;
        for (int i = 0; i < ACCENTS.length; ++i) {
            if (i % 4 == 0) {
                row = new LinearLayout(ctx);
                row.setOrientation(0);
                row.setPadding(0, dp(ctx, 6.0f), 0, dp(ctx, 6.0f));
                content.addView((View)row);
            }
            int color = ACCENTS[i];
            LinearLayout cell = new LinearLayout(ctx);
            cell.setOrientation(1);
            cell.setGravity(17);
            cell.setPadding(0, dp(ctx, 4.0f), 0, dp(ctx, 4.0f));
            cell.setClickable(true);
            TextView dot = new TextView(ctx);
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(1);
            shape.setColor(color);
            if (color == current) {
                shape.setStroke(dp(ctx, 2.5f), TEXT);
            }
            dot.setBackground((Drawable)shape);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(ctx, 38.0f), dp(ctx, 38.0f));
            cell.addView((View)dot, (ViewGroup.LayoutParams)dotLp);
            TextView label = new TextView(ctx);
            label.setText((CharSequence)colorName(color));
            label.setTextSize(2, 10.5f);
            label.setTextColor(SUB);
            label.setGravity(17);
            label.setPadding(0, dp(ctx, 5.0f), 0, 0);
            cell.addView((View)label);
            cell.setOnClickListener(v -> {
                store.putInt("theme_accent", color);
                Logs.add("主题色 = " + Integer.toHexString(color));
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (onReopen != null) {
                    onReopen.run();
                }
            });
            row.addView((View)cell, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        }
        holder[0] = sheet(ctx, "主题色", (View)content, "关闭", null, null, null);
    }

    private static View bgRow(Context ctx, Store store, Runnable onReopen) {
        String bg = store.getString("theme_bg", "");
        String value = "默认";
        if (bg != null && bg.startsWith("uri:")) {
            value = "自定义图片";
        } else if (bg != null && bg.startsWith("grad:")) {
            String[] names = new String[]{"雾蓝", "紫雾", "暖沙", "薄荷"};
            try {
                int idx = Integer.parseInt(bg.substring(5));
                value = names[Math.max(0, Math.min(names.length - 1, idx))];
            }
            catch (Throwable throwable) {
                // empty catch block
            }
        }
        return settingRow(ctx, 4, "背景", value, () -> bgDialog(ctx, store, onReopen));
    }

    private static void bgDialog(final Context ctx, final Store store, Runnable onReopen) {
        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(1);
        content.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        Dialog[] holder = new Dialog[1];
        TextView presetLabel = new TextView(ctx);
        presetLabel.setText((CharSequence)"内置渐变");
        presetLabel.setTextSize(2, 12.0f);
        presetLabel.setTextColor(SUB);
        content.addView((View)presetLabel);
        String[] names = new String[]{"雾蓝", "紫雾", "暖沙", "薄荷"};
        int[][] palettes = darkTheme ? GRAD_DARK : GRAD_LIGHT;
        LinearLayout swatchRow = new LinearLayout(ctx);
        swatchRow.setOrientation(0);
        swatchRow.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 12.0f));
        for (int i = 0; i < palettes.length; ++i) {
            int index = i;
            FrameLayout cell = new FrameLayout(ctx);
            GradientDrawable preview = new GradientDrawable(GradientDrawable.Orientation.TL_BR, palettes[i]);
            preview.setCornerRadius((float)dp(ctx, 12.0f));
            preview.setStroke(Math.max(1, dp(ctx, 1.0f)), STROKE);
            cell.setBackground((Drawable)preview);
            cell.setClickable(true);
            cell.setOnClickListener(v -> {
                store.putString("theme_bg", "grad:" + index);
                Logs.add("背景 = " + names[index]);
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (onReopen != null) {
                    onReopen.run();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 56.0f), dp(ctx, 56.0f));
            lp.rightMargin = dp(ctx, 10.0f);
            swatchRow.addView((View)cell, (ViewGroup.LayoutParams)lp);
        }
        content.addView((View)swatchRow);
        View pick = infoRow(ctx, "从相册选择图片", "打开系统照片选择器");
        pick.setOnClickListener(v -> {
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            pickImage(ctx);
        });
        content.addView(pick);
        content.addView(divider(ctx));
        View reset = infoRow(ctx, "恢复默认背景", "回到内置渐变");
        reset.setOnClickListener(v -> {
            store.putString("theme_bg", "");
            Logs.add("背景 = 默认");
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            if (onReopen != null) {
                onReopen.run();
            }
        });
        content.addView(reset);
        final TextView alphaLabel = new TextView(ctx);
        int currentAlpha = store.getInt("theme_bg_alpha", 100);
        alphaLabel.setText((CharSequence)("背景图不透明度 " + currentAlpha + "%"));
        alphaLabel.setTextSize(2, 12.0f);
        alphaLabel.setTextColor(SUB);
        alphaLabel.setPadding(0, dp(ctx, 14.0f), 0, 0);
        content.addView((View)alphaLabel);
        SeekBar bar = new SeekBar(ctx);
        bar.setMax(100);
        bar.setProgress(currentAlpha);
        bar.setPadding(dp(ctx, 0.0f), dp(ctx, 4.0f), dp(ctx, 0.0f), 0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){

            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                alphaLabel.setText((CharSequence)("背景图不透明度 " + progress + "%"));
                if (!fromUser) {
                    return;
                }
                store.putInt("theme_bg_alpha", progress);
                applyBackgroundNow(ctx, store);
            }

            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            public void onStopTrackingTouch(SeekBar seekBar) {
                Logs.add("背景不透明度 = " + seekBar.getProgress() + "%");
                if (sRebuild != null) {
                    sRebuild.run();
                }
            }
        });
        content.addView((View)bar);
        holder[0] = sheet(ctx, "背景", (View)content, "关闭", null, null, null);
    }

    private static void applyBackgroundNow(Context ctx, Store store) {
        View root;
        View view = root = sRoot == null ? null : (View)sRoot.get();
        if (root == null) {
            return;
        }
        try {
            root.setBackground(panelBackground(ctx, store));
        }
        catch (Throwable throwable) {
            // empty catch block
        }
    }

    private static String aiSummary(Store store) {
        if (!store.getBoolean("ai_enabled", false)) {
            return "未配置 · 点此填地址和 Key";
        }
        String model = store.getString("ai_model", "");
        String base = store.getString("ai_base", "");
        if (base == null || base.isEmpty()) {
            return "还没填接口地址";
        }
        return "已可用 · " + (model == null || model.isEmpty() ? "默认模型" : model);
    }

    private static String[] providerOf(String id) {
        for (String[] provider : AI_PROVIDERS) {
            if (!provider[0].equals(id)) continue;
            return provider;
        }
        return AI_PROVIDERS[0];
    }

    private static void showAiPage(Context ctx, Store store, FrameLayout host, Runnable back) {
        showAiPage(ctx, store, host, back, false);
    }

    /**
     * @param editing true = 正在编辑（显示输入框）；false = 已保存（只读 + 编辑按钮）。
     *                四项一直是可编辑输入框时，光标点进去手一滑 Key 就没了，
     *                所以保存后默认锁住。
     */
    private static void showAiPage(Context ctx, Store store, FrameLayout host, Runnable back,
                                   boolean editing) {
        final Runnable[] render = new Runnable[1];
        host.removeAllViews();
        LinearLayout list = column(ctx);
        TextView backRow = new TextView(ctx);
        backRow.setText((CharSequence)"‹ 设置");
        backRow.setTextSize(2, 14.0f);
        backRow.setTextColor(ACCENT);
        backRow.setPadding(dp(ctx, 20.0f), dp(ctx, 12.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        backRow.setOnClickListener(v -> back.run());
        list.addView((View)backRow);
        String[] selected = new String[]{store.getString("ai_provider", "deepseek")};

        String savedBase = store.getString("ai_base", "");
        String savedModel = store.getString("ai_model", "");
        String savedKey = store.getString("ai_key", "");
        if (!savedBase.isEmpty() && !savedKey.isEmpty() && !editing) {
            list.addView(sectionTitle(ctx, "接口配置"));
            LinearLayout ro = card(ctx);
            ro.addView(infoLine(ctx, "API 地址", savedBase));
            ro.addView(infoLine(ctx, "模型", savedModel.isEmpty() ? "未设置" : savedModel));
            ro.addView(infoLine(ctx, "API Key", maskKey(savedKey)));
            TextView note = new TextView(ctx);
            note.setText("已保存并锁定。要改地址/模型/Key 请点「编辑」，免得手滑把 Key 删掉。");
            note.setTextSize(2, 11.0f);
            note.setTextColor(SUB);
            note.setLineSpacing(dp(ctx, 3.0f), 1.0f);
            note.setPadding(0, dp(ctx, 10.0f), 0, dp(ctx, 4.0f));
            ro.addView(note);
            addTo(list, ro);

            LinearLayout act = new LinearLayout(ctx);
            act.setOrientation(0);
            TextView test = actionButton(ctx, "测试连接", false);
            TextView edit = actionButton(ctx, "编辑", true);
            LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -2, 1.0f);
            half.setMargins(dp(ctx, 4.0f), 0, dp(ctx, 4.0f), 0);
            act.addView(test, (ViewGroup.LayoutParams)half);
            act.addView(edit, (ViewGroup.LayoutParams)half);
            addTo(list, act, dp(ctx, 18.0f));
            test.setOnClickListener(v -> testAi(ctx, savedBase, savedKey, savedModel));
            edit.setOnClickListener(v -> showAiPage(ctx, store, host, back, true));
            host.addView(wrapScroll(ctx, list));
            return;
        }
        String[] current = providerOf(selected[0]);
        EditText base = aiInput(ctx, "接口地址", store.getString("ai_base", current[3]));
        EditText model = aiInput(ctx, "模型", store.getString("ai_model", current[4].isEmpty() ? "" : current[4].split(",")[0]));
        EditText key = aiInput(ctx, "sk-…（留空表示不修改）", "");
        key.setInputType(129);
        list.addView(sectionTitle(ctx, "服务商"));
        LinearLayout gridCard = card(ctx);
        LinearLayout grid = new LinearLayout(ctx);
        grid.setOrientation(1);
        gridCard.addView((View)grid);
        TextView hint = new TextView(ctx);
        hint.setTextSize(2, 11.0f);
        hint.setTextColor(SUB);
        hint.setPadding(0, dp(ctx, 8.0f), 0, 0);
        render[0] = () -> {
            grid.removeAllViews();
            LinearLayout row = null;
            for (int i = 0; i < AI_PROVIDERS.length; ++i) {
                if (i % 2 == 0) {
                    row = new LinearLayout(ctx);
                    row.setOrientation(0);
                    grid.addView((View)row);
                }
                String[] provider = AI_PROVIDERS[i];
                View cell = providerCell(ctx, provider, provider[0].equals(selected[0]));
                cell.setOnClickListener(v -> {
                    selected[0] = provider[0];
                    if (!provider[3].isEmpty()) {
                        base.setText((CharSequence)provider[3]);
                    }
                    if (!provider[4].isEmpty()) {
                        model.setText((CharSequence)provider[4].split(",")[0]);
                    }
                    render[0].run();
                });
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1.0f);
                params.setMargins(dp(ctx, 3.0f), dp(ctx, 3.0f), dp(ctx, 3.0f), dp(ctx, 3.0f));
                if (row == null) continue;
                row.addView(cell, (ViewGroup.LayoutParams)params);
            }
            String models = providerOf(selected[0])[4];
            hint.setText((CharSequence)(models.isEmpty() ? "这个服务商没有预设模型，模型名自己填" : "可选模型：" + models.replace(",", " / ")));
        };
        render[0].run();
        gridCard.addView((View)hint);
        addTo(list, (View)gridCard);
        list.addView(sectionTitle(ctx, "接口配置"));
        LinearLayout cfg = card(ctx);
        cfg.addView((View)label(ctx, "API 地址"));
        cfg.addView((View)base);
        cfg.addView((View)label(ctx, "模型"));
        cfg.addView((View)model);
        cfg.addView((View)label(ctx, "API Key"));
        cfg.addView((View)key);
        addTo(list, (View)cfg);
        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(0);
        TextView test = actionButton(ctx, "测试连接", false);
        TextView cancel = actionButton(ctx, "取消", false);
        TextView save = actionButton(ctx, "保存", true);
        LinearLayout.LayoutParams third = new LinearLayout.LayoutParams(0, -2, 1.0f);
        third.setMargins(dp(ctx, 3.0f), 0, dp(ctx, 3.0f), 0);
        actions.addView((View)test, (ViewGroup.LayoutParams)third);
        actions.addView((View)cancel, (ViewGroup.LayoutParams)third);
        actions.addView((View)save, (ViewGroup.LayoutParams)third);
        cancel.setOnClickListener(v -> showAiPage(ctx, store, host, back, false));
        addTo(list, (View)actions, dp(ctx, 18.0f));
        test.setOnClickListener(v -> {
            String secret = key.getText().toString().trim();
            if (secret.isEmpty()) {
                secret = store.getString("ai_key", "");
            }
            testAi(ctx, base.getText().toString(), secret, model.getText().toString());
        });
        save.setOnClickListener(v -> {
            String address = base.getText().toString().trim();
            if (address.isEmpty()) {
                Toast.makeText((Context)ctx, (CharSequence)"先填接口地址", (int)0).show();
                return;
            }
            store.putString("ai_provider", selected[0]);
            store.putString("ai_base", address);
            store.putString("ai_model", model.getText().toString().trim());
            String secret = key.getText().toString().trim();
            if (!secret.isEmpty()) {
                store.putString("ai_key", secret);
            }
            store.putBoolean("ai_enabled", true);
            Logs.add("大肥鱼接口已保存 服务商=" + selected[0]);
            Toast.makeText((Context)ctx, (CharSequence)"已保存，已锁定（要改点「编辑」）", (int)0).show();
            showAiPage(ctx, store, host, back, false);
        });
        host.addView(wrapScroll(ctx, (View)list));
    }

    /** 只读的一行「名称 + 值」。 */
    private static View infoLine(Context ctx, String name, String value) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 9.0f), 0, dp(ctx, 9.0f));
        TextView label = new TextView(ctx);
        label.setText(name);
        label.setTextSize(2, 13.0f);
        label.setTextColor(SUB);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 0.36f));
        TextView text = new TextView(ctx);
        text.setText(value);
        text.setTextSize(2, 13.0f);
        text.setTextColor(TEXT);
        text.setMaxLines(2);
        text.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 0.64f));
        return row;
    }

    /** Key 只露头尾，中间打码。 */
    private static String maskKey(String key) {
        if (key == null || key.isEmpty()) {
            return "未设置";
        }
        if (key.length() <= 10) {
            return key.substring(0, 2) + "••••";
        }
        return key.substring(0, 6) + "••••••" + key.substring(key.length() - 4);
    }

    private static View providerCell(Context ctx, String[] provider, boolean on) {
        TextView cell = new TextView(ctx);
        String title = provider[1];
        String desc = provider[2];
        SpannableString text = new SpannableString((CharSequence)(title + "\n" + desc));
        text.setSpan(new StyleSpan(1), 0, title.length(), 33);
        cell.setText((CharSequence)text);
        cell.setTextSize(2, 12.0f);
        cell.setTextColor(TEXT);
        cell.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float)dp(ctx, 10.0f));
        bg.setColor(on ? 352201813 : (darkTheme ? -14474457 : -526342));
        bg.setStroke(dp(ctx, on ? 2.0f : 1.0f), on ? ACCENT : DIVIDER);
        cell.setBackground((Drawable)bg);
        cell.setPadding(dp(ctx, 10.0f), dp(ctx, 10.0f), dp(ctx, 10.0f), dp(ctx, 12.0f));
        return cell;
    }

    private static TextView actionButton(Context ctx, String text, boolean primary) {
        TextView button = new TextView(ctx);
        button.setText((CharSequence)text);
        button.setGravity(17);
        button.setTextSize(2, 14.0f);
        button.setTextColor(primary ? -1 : ACCENT);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float)dp(ctx, 12.0f));
        if (primary) {
            bg.setColor(ACCENT);
        } else {
            bg.setColor(0);
            bg.setStroke(dp(ctx, 1.0f), ACCENT);
        }
        button.setBackground((Drawable)bg);
        button.setPadding(0, dp(ctx, 12.0f), 0, dp(ctx, 12.0f));
        return button;
    }

    private static TextView label(Context ctx, String text) {
        TextView label = new TextView(ctx);
        label.setText((CharSequence)text);
        label.setTextSize(2, 11.0f);
        label.setTextColor(SUB);
        label.setPadding(0, dp(ctx, 10.0f), 0, 0);
        return label;
    }

    private static EditText aiInput(Context ctx, String hint, String value) {
        EditText edit = new EditText(ctx);
        edit.setHint((CharSequence)hint);
        edit.setText((CharSequence)value);
        edit.setTextSize(2, 14.0f);
        edit.setTextColor(TEXT);
        edit.setHintTextColor(HINT);
        edit.setSingleLine(true);
        edit.setPadding(0, dp(ctx, 6.0f), 0, dp(ctx, 6.0f));
        return edit;
    }

    private static void testAi(Context ctx, String base, String apiKey, String model) {
        Toast.makeText((Context)ctx, (CharSequence)"正在连接…", (int)0).show();
        new Thread(() -> {
            String result = AiClient.test(base, apiKey, model);
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText((Context)ctx, (CharSequence)result, (int)1).show());
        }, "doudi-ai-test").start();
    }

    private static String[] SUPPORTED_ABIS() {
        return Build.SUPPORTED_ABIS;
    }

    /** 比较 "v1.40.0" 这类版本号，a > b 返回正数。 */
    private static int compareVersion(String a, String b) {
        int[] x = parseVer(a);
        int[] y = parseVer(b);
        for (int i = 0; i < 3; i++) {
            if (x[i] != y[i]) {
                return x[i] - y[i];
            }
        }
        return 0;
    }

    private static int[] parseVer(String s) {
        int[] out = new int[]{0, 0, 0};
        if (s == null) {
            return out;
        }
        String[] parts = s.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < 3 && i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static String moduleVersion(Context ctx) {
        // 免 root 版设备上查不到 com.doudi.module（模块被塞进宿主了），直接读编译期常量。
        try {
            return com.doudi.module.BuildConfig.VERSION_NAME;
        } catch (Throwable t) {
            // 兜底：老路径
        }
        try {
            return ctx.getPackageManager().getPackageInfo((String)"com.doudi.module", (int)0).versionName;
        }
        catch (Throwable t) {
            return "未知";
        }
    }

    private static void showDiagnose(Context ctx, Store store) {
        String text;
        try {
            text = store.diagnose();
        }
        catch (Throwable t) {
            text = "自检失败 " + t;
        }
        Logs.add("配置自检\n" + text);
        try {
            TextView dumpView = new TextView(ctx);
            dumpView.setText((CharSequence)text);
            dumpView.setTextSize(2, 12.0f);
            dumpView.setTextColor(SUB);
            dumpView.setTypeface(Typeface.MONOSPACE);
            dumpView.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
            dumpView.setPadding(dp(ctx, 20.0f), 0, dp(ctx, 20.0f), dp(ctx, 4.0f));
            sheet(ctx, "配置自检", (View)dumpView, null, null, "关闭", null);
        }
        catch (Throwable t) {
            Toast.makeText((Context)ctx, (CharSequence)text, (int)1).show();
        }
    }

    // ------------------------------------------------------------------
    // 模块自检页（对照 W牛 / WCX：模块自检 + DEX 适配 + 一键修复）
    // ------------------------------------------------------------------

    private static final int SELFCHECK_BAD = 0xFFE5484D;

    private static View selfCheckPill(Context ctx, String text, int color) {
        TextView pill = new TextView(ctx);
        pill.setText((CharSequence)text);
        pill.setTextSize(2, 11.0f);
        pill.setTextColor(color);
        pill.setTypeface(medium());
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float)dp(ctx, 20.0f));
        bg.setColor(blend(color, cardColor(), darkTheme ? 0.24f : 0.12f));
        pill.setBackground((Drawable)bg);
        pill.setPadding(dp(ctx, 9.0f), dp(ctx, 4.0f), dp(ctx, 9.0f), dp(ctx, 4.0f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(ctx, 6.0f);
        pill.setLayoutParams((ViewGroup.LayoutParams)lp);
        return pill;
    }

    private static View selfCheckStat(Context ctx, String value, String label, int color) {
        LinearLayout cell = new LinearLayout(ctx);
        cell.setOrientation(1);
        cell.setGravity(17);
        TextView v = new TextView(ctx);
        v.setText((CharSequence)value);
        v.setTextSize(2, 19.0f);
        v.setTextColor(color);
        v.setTypeface(medium());
        cell.addView((View)v);
        TextView l = new TextView(ctx);
        l.setText((CharSequence)label);
        l.setTextSize(2, 11.0f);
        l.setTextColor(SUB);
        l.setPadding(0, dp(ctx, 3.0f), 0, 0);
        cell.addView((View)l);
        return cell;
    }

    private static View selfCheckItemRow(Context ctx, SelfCheck.Item it, Runnable onAction) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 11.0f), 0, dp(ctx, 11.0f));
        int color = it.hint ? 0xFFE0A030 : (it.ok ? GREEN : SELFCHECK_BAD);
        TextView badge = new TextView(ctx);
        badge.setText((CharSequence)(it.hint ? "i" : (it.ok ? "\u2713" : "!")));
        badge.setTextSize(2, 12.0f);
        badge.setTextColor(-1);
        badge.setGravity(17);
        badge.setTypeface(medium());
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(1);
        circle.setColor(blend(color, cardColor(), darkTheme ? 0.85f : 0.9f));
        badge.setBackground((Drawable)circle);
        row.addView((View)badge, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(dp(ctx, 22.0f), dp(ctx, 22.0f)));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(1);
        TextView name = new TextView(ctx);
        String label = it.label;
        if (!it.hint && !it.ok && it.fixable) {
            label = label + "  \u00b7 可修复";
        } else if (it.hint) {
            label = label + "  \u00b7 提示";
        }
        name.setText((CharSequence)label);
        name.setTextSize(2, 14.0f);
        name.setTextColor(it.hint ? SUB : TEXT);
        name.setTypeface(medium());
        texts.addView((View)name);
        if (it.detail != null && !it.detail.isEmpty()) {
            TextView detail = new TextView(ctx);
            detail.setText((CharSequence)it.detail);
            detail.setTextSize(2, 12.0f);
            detail.setTextColor(SUB);
            detail.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
            detail.setPadding(0, dp(ctx, 3.0f), 0, 0);
            texts.addView((View)detail);
        }
        if ((!it.ok || it.hint) && it.advice != null && !it.advice.isEmpty()) {
            TextView advice = new TextView(ctx);
            advice.setText((CharSequence)("建议：" + it.advice));
            advice.setTextSize(2, 12.0f);
            advice.setTextColor(it.hint ? SUB : (it.fixable ? ACCENT : 0xFFFF7A45));
            advice.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
            advice.setPadding(0, dp(ctx, 4.0f), 0, 0);
            texts.addView((View)advice);
        }
        row.addView((View)texts, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        if (it.action != null && onAction != null) {
            TextView act = new TextView(ctx);
            act.setText((CharSequence)"重启");
            act.setTextSize(2, 12.0f);
            act.setTextColor(ACCENT);
            act.setTypeface(medium());
            act.setPadding(dp(ctx, 10.0f), dp(ctx, 5.0f), dp(ctx, 10.0f), dp(ctx, 5.0f));
            GradientDrawable ab = new GradientDrawable();
            ab.setCornerRadius(dp(ctx, 14.0f));
            ab.setColor(0);
            ab.setStroke(dp(ctx, 1.0f), ACCENT);
            act.setBackground((Drawable)ab);
            act.setOnClickListener(v -> onAction.run());
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, -2);
            alp.leftMargin = dp(ctx, 6.0f);
            row.addView((View)act, (ViewGroup.LayoutParams)alp);
        }
        return row;
    }

    /** 导出报告到宿主自己的外部 files 目录（无需存储权限），失败返回空串。 */
    private static String exportSelfCheckReport(Context ctx, String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        try {
            String name = "doudi-selfcheck-"
                    + new java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.US)
                    .format(new java.util.Date()) + ".txt";
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) {
                dir = ctx.getFilesDir();
            }
            if (dir == null) {
                return "";
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File f = new File(dir, name);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            try {
                w.write(text);
            } finally {
                w.close();
            }
            return f.getAbsolutePath();
        } catch (Throwable t) {
            return "";
        }
    }

    private static void appendSelfCheckReport(Context ctx, LinearLayout list, SelfCheck.Report r,
                                              boolean inHost, final Runnable afterRun) {
        LinearLayout overview = card(ctx);
        LinearLayout pills = new LinearLayout(ctx);
        pills.setOrientation(0);
        pills.setPadding(0, dp(ctx, 12.0f), 0, 0);
        pills.addView(selfCheckPill(ctx, "模块自检", ACCENT));
        pills.addView(selfCheckPill(ctx, "运行回执", 0xFFE0A030));
        pills.addView(selfCheckPill(ctx, "DEX 适配", GREEN));
        overview.addView((View)pills);

        boolean ok = r.healthy();
        TextView title = new TextView(ctx);
        title.setText((CharSequence)(ok ? "全部通过" : "发现 " + r.failCount() + " 项异常"));
        title.setTextSize(2, 20.0f);
        title.setTextColor(ok ? GREEN : SELFCHECK_BAD);
        title.setTypeface(medium());
        title.setPadding(0, dp(ctx, 10.0f), 0, 0);
        overview.addView((View)title);

        TextView sub = new TextView(ctx);
        sub.setText((CharSequence)("模块 v" + moduleVersion(ctx) + " \u00b7 " + hostVersion(ctx)
                + " \u00b7 " + SelfCheck.fmtTime(r.time)));
        sub.setTextSize(2, 12.0f);
        sub.setTextColor(SUB);
        sub.setPadding(0, dp(ctx, 4.0f), 0, dp(ctx, 6.0f));
        overview.addView((View)sub);
        overview.addView(hairline(ctx, DIVIDER));

        LinearLayout stats = new LinearLayout(ctx);
        stats.setOrientation(0);
        stats.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 8.0f));
        stats.addView(selfCheckStat(ctx, SelfCheck.fmtDuration(r.durationMs), "耗时", ACCENT), (ViewGroup.LayoutParams)weighted(ctx));
        stats.addView(selfCheckStat(ctx, r.passed + "/" + r.total, "通过", GREEN), (ViewGroup.LayoutParams)weighted(ctx));
        stats.addView(selfCheckStat(ctx, String.valueOf(r.fixable), "可修复", r.fixable > 0 ? ACCENT : SUB), (ViewGroup.LayoutParams)weighted(ctx));
        stats.addView(selfCheckStat(ctx, String.valueOf(r.needAdapt), "需适配", r.needAdapt > 0 ? SELFCHECK_BAD : SUB), (ViewGroup.LayoutParams)weighted(ctx));
        overview.addView((View)stats);

        if (r.hints > 0) {
            TextView hintLine = new TextView(ctx);
            hintLine.setText((CharSequence)("另有 " + r.hints + " 条提示（开关未开 / 尚未命中 / 信息类），不计入异常"));
            hintLine.setTextSize(2, 11.5f);
            hintLine.setTextColor(SUB);
            hintLine.setPadding(0, 0, 0, dp(ctx, 6.0f));
            overview.addView((View)hintLine);
        }

        String note = SelfCheck.repairNote();
        if (note != null && !note.isEmpty()) {
            overview.addView(hairline(ctx, DIVIDER));
            TextView n = new TextView(ctx);
            n.setText((CharSequence)("修复记录：" + note));
            n.setTextSize(2, 12.0f);
            n.setTextColor(ACCENT);
            n.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
            n.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 10.0f));
            overview.addView((View)n);
        }
        String savedNote = SelfCheck.savedRepairNote();
        if (savedNote != null && !savedNote.isEmpty()
                && (note == null || !note.equals(savedNote))) {
            TextView sn = new TextView(ctx);
            sn.setText((CharSequence)("上次修复：" + savedNote));
            sn.setTextSize(2, 11.5f);
            sn.setTextColor(SUB);
            sn.setLineSpacing((float)dp(ctx, 2.0f), 1.0f);
            sn.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 10.0f));
            overview.addView((View)sn);
        }
        addTo(list, (View)overview, dp(ctx, 4.0f));

        for (String sec : SelfCheck.SECTIONS) {
            List<SelfCheck.Item> group = new ArrayList<>();
            for (SelfCheck.Item it : r.items) {
                if (sec.equals(it.section)) {
                    group.add(it);
                }
            }
            if (group.isEmpty()) {
                continue;
            }
            list.addView(sectionTitle(ctx, sec));
            LinearLayout box = card(ctx);
            for (int i = 0; i < group.size(); ++i) {
                if (i > 0) {
                    box.addView(divider(ctx));
                }
                final SelfCheck.Item item = group.get(i);
                Runnable onAction = null;
                if (item.action != null) {
                    onAction = () -> {
                        try {
                            item.action.run();
                        } catch (Throwable ignored) {
                        }
                        Toast.makeText(ctx,
                                (CharSequence)("已重启「" + item.label + "」，稍后自动复检…"),
                                Toast.LENGTH_SHORT).show();
                        if (afterRun != null) {
                            Handler h = new Handler(Looper.getMainLooper());
                            h.postDelayed(() -> {
                                if (!SelfCheck.running()) {
                                    SelfCheck.runAsync(ctx, false, afterRun);
                                }
                            }, 2200L);
                        }
                    };
                }
                box.addView(selfCheckItemRow(ctx, item, onAction));
            }
            addTo(list, (View)box, dp(ctx, 0.0f));
        }
    }

    /**
     * 模块自检页：进入即自动在后台跑一轮；顶部「重新检测」「一键修复」，
     * 报告结构 = 总览卡（胶囊/状态/时间/四格统计/修复记录）+ 六个分区的明细卡。
     */
    private static void showSelfCheckPage(final Context ctx, final Store store, final FrameLayout host,
                                          final boolean inHost, final Runnable back) {
        host.removeAllViews();
        final Handler main = new Handler(Looper.getMainLooper());
        final Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> showSelfCheckPage(ctx, store, host, inHost, back);
        final Runnable afterRun = () -> main.post(refresh[0]);

        LinearLayout list = column(ctx);
        TextView backRow = new TextView(ctx);
        backRow.setText((CharSequence)"\u2039 设置");
        backRow.setTextSize(2, 14.0f);
        backRow.setTextColor(ACCENT);
        backRow.setPadding(dp(ctx, 20.0f), dp(ctx, 12.0f), dp(ctx, 20.0f), dp(ctx, 4.0f));
        backRow.setOnClickListener(v -> {
            if (back != null) {
                back.run();
            }
        });
        list.addView((View)backRow);

        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(0);
        titleRow.setGravity(16);
        titleRow.setPadding(dp(ctx, 20.0f), dp(ctx, 8.0f), dp(ctx, 20.0f), 0);
        TextView title = new TextView(ctx);
        title.setText((CharSequence)"模块自检");
        title.setTextSize(2, 22.0f);
        title.setTextColor(TEXT);
        title.setTypeface(medium());
        titleRow.addView((View)title, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        SelfCheck.Report current = SelfCheck.last();
        if (SelfCheck.running()) {
            TextView run = new TextView(ctx);
            run.setText((CharSequence)"检测中…");
            run.setTextSize(2, 12.0f);
            run.setTextColor(ACCENT);
            titleRow.addView((View)run);
        } else if (current != null) {
            TextView state = new TextView(ctx);
            boolean ok = current.healthy();
            state.setText((CharSequence)(ok ? "通过" : current.failCount() + " 项异常"));
            state.setTextSize(2, 12.0f);
            state.setTextColor(ok ? GREEN : SELFCHECK_BAD);
            state.setTypeface(medium());
            titleRow.addView((View)state);
        }
        list.addView((View)titleRow);

        // 首次进入自动跑一轮（放到后面，等按钮挂好再触发也没关系，runAsync 回调会整页重建）
        if (current == null && !SelfCheck.running()) {
            SelfCheck.runAsync(ctx, false, afterRun);
            current = SelfCheck.last();
        }

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(0);
        TextView rescan = actionButton(ctx, "重新检测", false);
        rescan.setOnClickListener(v -> {
            if (SelfCheck.running()) {
                Toast.makeText(ctx, (CharSequence)"正在检测，请稍候", Toast.LENGTH_SHORT).show();
                return;
            }
            SelfCheck.runAsync(ctx, false, afterRun);
            refresh[0].run();
        });
        TextView repair = actionButton(ctx, "一键修复", true);
        final boolean canFix = current != null && current.fixable > 0 && !SelfCheck.running();
        if (!canFix) {
            repair.setAlpha(current == null || SelfCheck.running() ? 0.45f : 0.35f);
        }
        repair.setOnClickListener(v -> {
            if (SelfCheck.running()) {
                Toast.makeText(ctx, (CharSequence)"正在检测，请稍候", Toast.LENGTH_SHORT).show();
                return;
            }
            SelfCheck.Report r = SelfCheck.last();
            if (r == null || r.fixable <= 0) {
                Toast.makeText(ctx, (CharSequence)"没有可原地修复的失败项", Toast.LENGTH_SHORT).show();
                return;
            }
            SelfCheck.runAsync(ctx, true, afterRun);
            refresh[0].run();
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        btnLp.setMargins(dp(ctx, 4.0f), 0, dp(ctx, 4.0f), 0);
        actions.addView((View)rescan, (ViewGroup.LayoutParams)btnLp);
        actions.addView((View)repair, (ViewGroup.LayoutParams)btnLp);
        addTo(list, (View)actions, dp(ctx, 6.0f));

        // 报告复制 / 导出：报告里带 ✅ / ❌ / ⚠️ 前缀，可直接发给开发者
        final SelfCheck.Report shown = current;
        LinearLayout tools = new LinearLayout(ctx);
        tools.setOrientation(0);
        TextView copyBtn = actionButton(ctx, "复制报告", false);
        copyBtn.setOnClickListener(v -> {
            String text = shown != null ? SelfCheck.reportText(shown) : SelfCheck.savedText();
            if (text == null || text.isEmpty()) {
                Toast.makeText(ctx, (CharSequence)"还没有可复制的报告", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) {
                    Toast.makeText(ctx, (CharSequence)"剪贴板不可用", Toast.LENGTH_SHORT).show();
                    return;
                }
                cm.setPrimaryClip(ClipData.newPlainText("抖牛自检报告", text));
                Toast.makeText(ctx, (CharSequence)"自检报告已复制到剪贴板", Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                Toast.makeText(ctx, (CharSequence)("复制失败：" + t.getClass().getSimpleName()),
                        Toast.LENGTH_SHORT).show();
            }
        });
        TextView exportBtn = actionButton(ctx, "导出 TXT", false);
        exportBtn.setOnClickListener(v -> {
            String text = shown != null ? SelfCheck.reportText(shown) : SelfCheck.savedText();
            if (text == null || text.isEmpty()) {
                Toast.makeText(ctx, (CharSequence)"还没有可导出的报告", Toast.LENGTH_SHORT).show();
                return;
            }
            String path = exportSelfCheckReport(ctx, text);
            if (path.isEmpty()) {
                Toast.makeText(ctx, (CharSequence)"导出失败：目录不可写", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(ctx, (CharSequence)("已导出：" + path), Toast.LENGTH_LONG).show();
            }
        });
        LinearLayout.LayoutParams toolLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        toolLp.setMargins(dp(ctx, 4.0f), 0, dp(ctx, 4.0f), 0);
        tools.addView((View)copyBtn, (ViewGroup.LayoutParams)toolLp);
        tools.addView((View)exportBtn, (ViewGroup.LayoutParams)toolLp);
        addTo(list, (View)tools, dp(ctx, 4.0f));

        if (current == null) {
            LinearLayout waitCard = card(ctx);
            TextView wait = new TextView(ctx);
            String waitText = SelfCheck.running() ? "正在检测，请稍候…" : "尚未生成报告";
            String saved = SelfCheck.savedSummary();
            long savedAt = SelfCheck.savedTime();
            if (saved != null && !saved.isEmpty() && savedAt > 0) {
                waitText = waitText + "\n上次自检 " + SelfCheck.fmtTime(savedAt) + "：" + saved;
            }
            wait.setText((CharSequence)waitText);
            wait.setTextSize(2, 13.0f);
            wait.setTextColor(SUB);
            wait.setLineSpacing((float)dp(ctx, 3.0f), 1.0f);
            wait.setPadding(0, dp(ctx, 18.0f), 0, dp(ctx, 18.0f));
            waitCard.addView((View)wait);
            addTo(list, (View)waitCard, dp(ctx, 12.0f));
        } else {
            appendSelfCheckReport(ctx, list, current, inHost, afterRun);
        }
        host.addView(wrapScroll(ctx, (View)list));
    }

    // ------------------------------------------------------------------
    // 红果视图：和抖音共用同一套面板皮肤（主页 / 功能 / 日志 / 设置），
    // 但功能只有红果去广告、沉浸式播放两个，避免把抖音那套入口带进来。
    // ------------------------------------------------------------------

    private static int hgEnabledCount(Store store) {
        int count = 0;
        if (store.getBoolean("hg_adblock", true)) {
            ++count;
        }
        if (store.getBoolean("hg_immersive", false)) {
            ++count;
        }
        return count;
    }

    private static View hgHomeTab(Context ctx, Store store, boolean inHost) {
        LinearLayout list = column(ctx);
        LinearLayout status = heroCard(ctx);
        LinearLayout statusRow = new LinearLayout(ctx);
        statusRow.setOrientation(0);
        statusRow.setGravity(16);
        FlowingBadge badge = new FlowingBadge(ctx, inHost, -1);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(dp(ctx, 46.0f), dp(ctx, 46.0f));
        badgeParams.rightMargin = dp(ctx, 14.0f);
        statusRow.addView((View)badge, (ViewGroup.LayoutParams)badgeParams);
        LinearLayout statusText = new LinearLayout(ctx);
        statusText.setOrientation(1);
        TextView statusTitle = new TextView(ctx);
        statusTitle.setText((CharSequence)(inHost ? "模块已激活" : "模块已安装"));
        statusTitle.setTextSize(2, 23.0f);
        statusTitle.setTextColor(-1);
        statusTitle.setTypeface(medium());
        statusText.addView((View)statusTitle);
        TextView statusSub = new TextView(ctx);
        statusSub.setText((CharSequence)(inHost ? "钩子在红果进程内运行中" : "在 Vector 中启用并勾选红果后生效"));
        statusSub.setTextSize(2, 13.0f);
        statusSub.setTextColor(-637534209);
        statusText.addView((View)statusSub);
        statusRow.addView((View)statusText, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        status.addView((View)statusRow);
        status.addView(hairline(ctx, 0x33FFFFFF));
        LinearLayout metaRow = new LinearLayout(ctx);
        metaRow.setOrientation(0);
        String latestTag = Config.latestVersion();
        boolean hasUpdate = !latestTag.isEmpty()
                && compareVersion(latestTag, "v" + moduleVersion(ctx)) > 0;
        View verCol = metaColumn(ctx, "版本", "v" + moduleVersion(ctx), -1, -1275068417,
                hasUpdate ? "有更新" : "最新版",
                hasUpdate ? 0xFFFFE08A : 0xE6FFFFFF);
        verCol.setClickable(true);
        verCol.setOnClickListener(v -> openGithub(ctx));
        metaRow.addView(verCol, (ViewGroup.LayoutParams)weighted(ctx));
        metaRow.addView(metaColumn(ctx, "构建时间", com.doudi.module.BuildConfig.BUILD_TIME, -1, -1275068417),
                (ViewGroup.LayoutParams)weighted(ctx));
        status.addView((View)metaRow);
        addTo(list, (View)status, dp(ctx, 12.0f));
        LinearLayout stats = new LinearLayout(ctx);
        stats.setOrientation(0);
        int enabled = hgEnabledCount(store);
        stats.addView(statCard(ctx, String.valueOf(enabled), "已启用", -15550614),
                (ViewGroup.LayoutParams)weighted(ctx));
        stats.addView(statCard(ctx, "2", "全部功能", ACCENT), (ViewGroup.LayoutParams)weighted(ctx));
        stats.addView(statCard(ctx, "1", "分类", ACCENT2), (ViewGroup.LayoutParams)weighted(ctx));
        addTo(list, (View)stats, dp(ctx, 14.0f));
        list.addView(sectionTitle(ctx, "设备信息"));
        LinearLayout infoCard = card(ctx);
        infoCard.addView(infoRow(ctx, "红果版本", hostVersion(ctx)));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "模块版本", moduleVersion(ctx)));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "Android 版本", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "设备型号", Build.MANUFACTURER + " " + Build.MODEL));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "运行位置", inHost ? "红果进程内" : "模块 App"));
        addTo(list, (View)infoCard);
        list.addView(sectionTitle(ctx, "关于"));
        addTo(list, githubCard(ctx));
        addTo(list, groupCard(ctx));
        addWithTopGap(list, qqGroupCard(ctx), ctx, 8.0f);
        addTo(list, vipCard(ctx, store));
        return wrapScroll(ctx, (View)list);
    }

    private static View hgFeaturesTab(Context ctx, Store store, boolean inHost) {
        LinearLayout list = column(ctx);
        list.addView(sectionTitle(ctx, "红果增强"));
        LinearLayout card = card(ctx);
        card.addView(toggleRow(ctx, store, "hg_adblock", "红果去广告",
                "关闭短剧中插、暂停、片尾、推荐流里的广告，并拦掉广告落地页", null));
        card.addView(divider(ctx));
        card.addView(toggleRow(ctx, store, "hg_immersive", "沉浸式播放",
                "播放短剧时隐藏状态栏和播放页多余控件，画面铺满全屏", null));
        addTo(list, (View)card);
        TextView tip = new TextView(ctx);
        tip.setText((CharSequence)"开关改动保存后立即生效。去广告默认开启；沉浸式播放默认关闭，按需打开。");
        tip.setTextSize(2, 12.0f);
        tip.setTextColor(SUB);
        tip.setPadding(dp(ctx, 4.0f), dp(ctx, 14.0f), dp(ctx, 4.0f), 0);
        list.addView((View)tip);
        return wrapScroll(ctx, (View)list);
    }

    private static View hgSettingsTab(Context ctx, Store store, boolean inHost, Runnable onReopen) {
        FrameLayout host = new FrameLayout(ctx);
        showHgSettingsMain(ctx, store, inHost, onReopen, host);
        return host;
    }

    private static View hgUserCard(Context ctx) {
        com.doudi.module.hook.HongguoUser.Info info = null;
        try {
            info = com.doudi.module.hook.HongguoUser.get(ctx.getClassLoader());
        } catch (Throwable ignored) {
        }
        String nickname = info != null && info.nickname != null && !info.nickname.isEmpty()
                ? info.nickname : "未读取到账号";
        String account = info != null && info.account != null && !info.account.isEmpty()
                ? "红果号 " + info.account : "未读取到红果号";
        LinearLayout card = card(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 8.0f));
        row.addView(avatarView(ctx, info == null ? null : info.avatar));
        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(1);
        text.setPadding(dp(ctx, 12.0f), 0, dp(ctx, 8.0f), 0);
        TextView name = new TextView(ctx);
        name.setText((CharSequence)nickname);
        name.setTextSize(2, 17.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        text.addView((View)name);
        TextView sub = new TextView(ctx);
        sub.setText((CharSequence)account);
        sub.setTextSize(2, 12.0f);
        sub.setTextColor(SUB);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0, dp(ctx, 4.0f), 0, 0);
        text.addView((View)sub);
        row.addView((View)text, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView version = new TextView(ctx);
        String latest = Config.latestVersion();
        boolean hasUpdate = !latest.isEmpty()
                && compareVersion(latest, "v" + moduleVersion(ctx)) > 0;
        if (hasUpdate) {
            version.setText((CharSequence)(latest + " \u2191"));
            version.setTextColor(0xFFFFFFFF);
            version.setTypeface(medium());
            GradientDrawable pillNew = new GradientDrawable();
            pillNew.setCornerRadius((float)dp(ctx, 20.0f));
            pillNew.setColor(0xFFFF7A45);
            version.setBackground((Drawable)pillNew);
        } else {
            version.setText((CharSequence)("v" + moduleVersion(ctx)));
            version.setTextColor(PILL_TEXT);
            version.setTypeface(medium());
            GradientDrawable pill = new GradientDrawable();
            pill.setCornerRadius((float)dp(ctx, 20.0f));
            pill.setColor(PILL_BG);
            version.setBackground((Drawable)pill);
        }
        version.setTextSize(2, 11.0f);
        version.setSingleLine(true);
        version.setPadding(dp(ctx, 9.0f), dp(ctx, 4.0f), dp(ctx, 9.0f), dp(ctx, 4.0f));
        version.setClickable(true);
        version.setOnClickListener(v -> openGithub(ctx));
        row.addView((View)version);
        card.addView((View)row);
        return card;
    }

    private static void showHgSettingsMain(Context ctx, Store store, boolean inHost,
                                           Runnable onReopen, FrameLayout host) {
        host.removeAllViews();
        LinearLayout list = column(ctx);
        addTo(list, hgUserCard(ctx), dp(ctx, 0.0f));
        list.addView(sectionTitle(ctx, "界面"));
        LinearLayout uiCard = card(ctx);
        uiCard.addView(themePresetRow(ctx, store, onReopen));
        uiCard.addView(divider(ctx));
        uiCard.addView(themeModeRow(ctx, store, onReopen));
        uiCard.addView(divider(ctx));
        uiCard.addView(accentRow(ctx, store, onReopen));
        uiCard.addView(divider(ctx));
        uiCard.addView(bgRow(ctx, store, onReopen));
        addTo(list, (View)uiCard);
        list.addView(sectionTitle(ctx, "调试"));
        LinearLayout debugCard = card(ctx);
        debugCard.addView(toggleRow(ctx, store, "debug_log", "黑白调试",
                "打开后把高频诊断日志也写进「日志」页，排查问题时再开。", null));
        debugCard.addView(divider(ctx));
        debugCard.addView(navRow(ctx, "模块自检", "红果 · 装载回执 · 锚点 · DEX 适配",
                () -> showSelfCheckPage(ctx, store, host, inHost,
                        () -> showHgSettingsMain(ctx, store, inHost, onReopen, host))));
        addTo(list, (View)debugCard);
        list.addView(sectionTitle(ctx, "设备信息"));
        LinearLayout infoCard = card(ctx);
        infoCard.addView(infoRow(ctx, "红果版本", hostVersion(ctx)));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "模块版本", moduleVersion(ctx)));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "Android 版本", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "设备型号", Build.MANUFACTURER + " " + Build.MODEL));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "系统架构", String.join((CharSequence)", ", SUPPORTED_ABIS())));
        infoCard.addView(divider(ctx));
        infoCard.addView(infoRow(ctx, "运行位置", inHost ? "红果进程内" : "模块 App"));
        addTo(list, (View)infoCard);
        list.addView(sectionTitle(ctx, "牛系列"));
        addTo(list, niuSeriesCard(ctx));
        host.addView(wrapScroll(ctx, (View)list));
    }

    private static String hostVersion(Context ctx) {
        String host = DouDiModule.hostPackage();
        String[] candidates = host != null && DouDiModule.isTarget(host) ? new String[]{host, "com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite"} : new String[]{"com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite"};
        for (String pkg : candidates) {
            try {
                return ctx.getPackageManager().getPackageInfo((String)pkg, (int)0).versionName;
            }
            catch (Throwable throwable) {
            }
        }
        return "未安装";
    }

    private static View tabBar(Context ctx, FrameLayout[] pages, PageRenderer[] renderers, Header header) {
        String[] hints = DouDiModule.isHongguo() ? HG_TAB_HINTS : TAB_HINTS;
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(1);
        box.setBackgroundColor(cardColor());
        View hairline = new View(ctx);
        hairline.setBackgroundColor(STROKE);
        box.addView(hairline, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(-1, Math.max(1, dp(ctx, 0.5f))));
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(0);
        bar.setBackgroundColor(cardColor());
        bar.setPadding(0, dp(ctx, 8.0f), 0, dp(ctx, 10.0f));
        LinearLayout[] items = new LinearLayout[TABS.length];
        IconDrawable[] icons = new IconDrawable[TABS.length];
        TextView[] labels = new TextView[TABS.length];
        for (int i = 0; i < TABS.length; ++i) {
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(1);
            item.setGravity(17);
            item.setPadding(0, dp(ctx, 6.0f), 0, dp(ctx, 6.0f));
            item.setBackground(tabPill(ctx, i == 0));
            IconDrawable icon = new IconDrawable(i, i == 0 ? ACCENT : SUB);
            ImageView image = new ImageView(ctx);
            image.setImageDrawable((Drawable)icon);
            item.addView((View)image, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(dp(ctx, 22.0f), dp(ctx, 22.0f)));
            TextView label = new TextView(ctx);
            label.setText((CharSequence)TABS[i]);
            label.setGravity(17);
            label.setTextSize(2, 10.0f);
            label.setTextColor(i == 0 ? ACCENT : SUB);
            label.setPadding(0, dp(ctx, 3.0f), 0, 0);
            item.addView((View)label);
            int index = i;
            item.setOnClickListener(v -> {
                boolean stale;
                Object stamp = pages[index].getTag();
                boolean bl = stale = !(stamp instanceof Integer) || ((Integer)stamp).intValue() != CONFIG_REVISION.get();
                if (stale || index == 2) {
                    render(pages[index], renderers[index]);
                }
                header.title.setText((CharSequence)TABS[index]);
                header.subtitle.setText((CharSequence)hints[index]);
                for (int j = 0; j < pages.length; ++j) {
                    pages[j].setVisibility(j == index ? 0 : 8);
                    icons[j].setColor(j == index ? ACCENT : SUB);
                    labels[j].setTextColor(j == index ? ACCENT : SUB);
                    items[j].setBackground(tabPill(ctx, j == index));
                }
            });
            items[i] = item;
            icons[i] = icon;
            labels[i] = label;
            bar.addView((View)item, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        }
        box.addView((View)bar);
        return box;
    }

    private static Drawable tabPill(Context ctx, boolean selected) {
        if (!selected) {
            return new ColorDrawable(0);
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float)dp(ctx, 16.0f));
        bg.setColor(blend(ACCENT, cardColor(), darkTheme ? 0.22f : 0.1f));
        return bg;
    }

    private static LinearLayout column(Context ctx) {
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(1);
        list.setPadding(0, 0, 0, dp(ctx, 16.0f));
        return list;
    }

    private static View wrapScroll(Context ctx, View content) {
        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));
        return scroll;
    }

    private static Drawable panelBackground(Context ctx, Store store) {
        int[] colors;
        String bg = store == null ? "" : store.getString("theme_bg", "");
        hasCustomBg = false;
        if (bg != null && bg.startsWith("uri:")) {
            int alpha = store == null ? 100 : Math.max(0, Math.min(100, store.getInt("theme_bg_alpha", 100)));
            hasCustomBg = alpha > 4;
            Bitmap bitmap = loadBitmap(ctx, Uri.parse((String)bg.substring(4)));
            if (bitmap != null) {
                return bgDrawable(ctx, bitmap, alpha);
            }
            GradientDrawable placeholder = new GradientDrawable();
            placeholder.setColor(darkTheme ? BG : -1181697);
            return placeholder;
        }
        if (bg != null && bg.startsWith("grad:")) {
            int[][] palettes = darkTheme ? GRAD_DARK : GRAD_LIGHT;
            int index = 0;
            try {
                index = Math.max(0, Math.min(palettes.length - 1, Integer.parseInt(bg.substring(5))));
            }
            catch (Throwable throwable) {
                // empty catch block
            }
            colors = palettes[index];
        } else {
            colors = darkTheme ? preset.darkBg : preset.lightBg;
        }
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        return gradient;
    }

    private static Drawable bgDrawable(Context ctx, Bitmap bitmap, int alpha) {
        GradientDrawable base = new GradientDrawable();
        base.setColor(darkTheme ? BG : -1181697);
        BitmapDrawable image = new BitmapDrawable(ctx.getResources(), bitmap);
        image.setGravity(119);
        image.setAlpha(Math.round((float)alpha * 255.0f / 100.0f));
        ColorDrawable veil = new ColorDrawable(darkTheme ? 0x73000000 : 0x3DFFFFFF);
        return new LayerDrawable(new Drawable[]{base, image, veil});
    }

    private static void attachBackgroundAsync(Context ctx, Store store, View root, final String key) {
        if (root == null || key == null || key.isEmpty()) {
            return;
        }
        if (BG_CACHE.get(key) != null || !BG_LOADING.add(key)) {
            return;
        }
        final WeakReference<View> rootRef = new WeakReference<View>(root);
        final Context appCtx = ctx.getApplicationContext() == null ? ctx : ctx.getApplicationContext();
        final int alpha = store == null ? 100 : Math.max(0, Math.min(100, store.getInt("theme_bg_alpha", 100)));
        Thread loader = new Thread(new Runnable(){

            @Override
            public void run() {
                Bitmap bitmap = null;
                try {
                    bitmap = loadBitmap(appCtx, Uri.parse((String)key));
                }
                catch (Throwable t) {
                    Logs.error("背景图后台加载失败 " + t.getClass().getSimpleName());
                }
                finally {
                    BG_LOADING.remove(key);
                }
                if (bitmap == null) {
                    return;
                }
                final Bitmap ready = bitmap;
                View target = (View)rootRef.get();
                if (target == null) {
                    return;
                }
                target.post(new Runnable(){

                    @Override
                    public void run() {
                        View view = (View)rootRef.get();
                        if (view == null) {
                            return;
                        }
                        view.setBackground(bgDrawable(view.getContext(), ready, alpha));
                    }
                });
            }
        }, "doudi-bg");
        loader.setDaemon(true);
        loader.start();
    }

    private static Bitmap loadBitmap(Context ctx, Uri uri) {
        if (ctx == null || uri == null) {
            return null;
        }
        String key = uri.toString();
        Bitmap cached = (Bitmap)BG_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        try {
            Bitmap raw;
            ContentResolver resolver = ctx.getContentResolver();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = resolver.openInputStream(uri);){
                BitmapFactory.decodeStream((InputStream)in, null, (BitmapFactory.Options)bounds);
            }
            int sample = 1;
            int longest = Math.max(bounds.outWidth, bounds.outHeight);
            while (longest / sample > 1400) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            try (InputStream in = resolver.openInputStream(uri);){
                raw = BitmapFactory.decodeStream((InputStream)in, null, (BitmapFactory.Options)opts);
            }
            if (raw == null) {
                return null;
            }
            Bitmap out = frosted(raw);
            if (out != null && !out.isRecycled()) {
                BG_CACHE.put(key, out);
            }
            return out;
        }
        catch (Throwable t) {
            Logs.error("背景图加载失败 " + t.getClass().getSimpleName());
            return null;
        }
    }

    private static Bitmap frosted(Bitmap src) {
        try {
            int w = 40;
            int h = Math.max(24, Math.round(40.0f * (float)src.getHeight() / (float)Math.max(1, src.getWidth())));
            Bitmap small = Bitmap.createScaledBitmap((Bitmap)src, (int)w, (int)h, (boolean)true);
            int outW = Math.min(1440, Math.max(720, src.getWidth()));
            int outH = Math.round((float)outW * (float)src.getHeight() / (float)Math.max(1, src.getWidth()));
            Bitmap out = Bitmap.createScaledBitmap((Bitmap)small, (int)outW, (int)outH, (boolean)true);
            if (small != out) {
                small.recycle();
            }
            if (src != out) {
                src.recycle();
            }
            return out;
        }
        catch (Throwable t) {
            return src;
        }
    }

    private static LinearLayout card(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(1);
        card.setPadding(dp(ctx, 18.0f), dp(ctx, 4.0f), dp(ctx, 18.0f), dp(ctx, 4.0f));
        GradientDrawable background = new GradientDrawable();
        background.setColor(cardColor());
        background.setCornerRadius((float)dp(ctx, 20.0f));
        int stroke = hasCustomBg ? (darkTheme ? 0x40FFFFFF : -1493172225) : STROKE;
        background.setStroke(Math.max(1, dp(ctx, 0.8f)), stroke);
        card.setElevation((float)dp(ctx, hasCustomBg ? 2.0f : (darkTheme ? 0.0f : 1.5f)));
        card.setBackground((Drawable)background);
        return card;
    }

    private static LinearLayout heroCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(1);
        card.setPadding(dp(ctx, 18.0f), dp(ctx, 18.0f), dp(ctx, 18.0f), dp(ctx, 12.0f));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{ACCENT, ACCENT2});
        bg.setCornerRadius((float)dp(ctx, 22.0f));
        card.setBackground((Drawable)bg);
        card.setElevation((float)dp(ctx, 4.0f));
        return card;
    }

    private static int onTint(int color) {
        double b;
        double g;
        double r = (double)Color.red((int)color) / 255.0;
        double luminance = 0.2126 * r + 0.7152 * (g = (double)Color.green((int)color) / 255.0) + 0.0722 * (b = (double)Color.blue((int)color) / 255.0);
        if (luminance <= 0.58) {
            return color;
        }
        return Theme.blend(color, -15592422, luminance > 0.78 ? 0.45f : 0.3f);
    }

    private static View hairline(Context ctx, int color) {
        View view = new View(ctx);
        view.setBackgroundColor(color);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, Math.max(1, dp(ctx, 0.5f)));
        params.topMargin = dp(ctx, 4.0f);
        params.bottomMargin = dp(ctx, 2.0f);
        view.setLayoutParams((ViewGroup.LayoutParams)params);
        return view;
    }

    private static void addTo(LinearLayout parent, View child) {
        addTo(parent, child, dp(parent.getContext(), 12.0f));
    }

    private static void addTo(LinearLayout parent, View child, int margin) {
        int side = dp(parent.getContext(), 16.0f);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(side, margin, side, 0);
        parent.addView(child, (ViewGroup.LayoutParams)params);
    }

    private static LinearLayout.LayoutParams weighted(Context ctx) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1.0f);
        params.setMargins(dp(ctx, 4.0f), 0, dp(ctx, 4.0f), 0);
        return params;
    }

    private static View sectionTitle(Context ctx, String text) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(0);
        wrap.setGravity(16);
        wrap.setPadding(dp(ctx, 22.0f), dp(ctx, 26.0f), dp(ctx, 20.0f), dp(ctx, 8.0f));
        View bar = new View(ctx);
        GradientDrawable barBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{ACCENT, ACCENT2});
        barBg.setCornerRadius((float)dp(ctx, 2.0f));
        bar.setBackground((Drawable)barBg);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(ctx, 4.0f), dp(ctx, 14.0f));
        barLp.rightMargin = dp(ctx, 8.0f);
        wrap.addView(bar, (ViewGroup.LayoutParams)barLp);
        TextView title = new TextView(ctx);
        title.setText((CharSequence)text);
        title.setTextSize(2, 14.0f);
        title.setTextColor(hasCustomBg ? TEXT : SUB);
        title.setLetterSpacing(0.05f);
        title.setTypeface(medium());
        if (hasCustomBg) {
            title.setShadowLayer((float)dp(ctx, 3.0f), 0.0f, 0.0f, darkTheme ? -872415232 : 0x55FFFFFF);
        }
        wrap.addView((View)title);
        return wrap;
    }

    private static TextView smallLabel(Context ctx, String text) {
        TextView label = new TextView(ctx);
        label.setText((CharSequence)text);
        label.setTextSize(2, 12.0f);
        label.setTextColor(SUB);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(ctx, 10.0f);
        label.setLayoutParams((ViewGroup.LayoutParams)params);
        return label;
    }

    private static View statCard(Context ctx, String value, String label, int color) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(1);
        card.setPadding(dp(ctx, 16.0f), dp(ctx, 14.0f), dp(ctx, 12.0f), dp(ctx, 14.0f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float)dp(ctx, 18.0f));
        bg.setColor(blend(color, cardColor(), darkTheme ? 0.22f : 0.1f));
        bg.setStroke(Math.max(1, dp(ctx, 0.8f)), blend(color, cardColor(), darkTheme ? 0.36f : 0.2f));
        card.setBackground((Drawable)bg);
        TextView number = new TextView(ctx);
        number.setText((CharSequence)value);
        number.setTextSize(2, 26.0f);
        number.setTextColor(darkTheme ? Theme.shift(color, 0.35f) : onTint(color));
        number.setLetterSpacing(-0.02f);
        number.setTypeface(medium());
        card.addView((View)number);
        TextView name = new TextView(ctx);
        name.setText((CharSequence)label);
        name.setTextSize(2, 13.0f);
        name.setTextColor(darkTheme ? blend(color, -1, 0.45f) : blend(color, TEXT, 0.45f));
        name.setPadding(0, dp(ctx, 2.0f), 0, 0);
        card.addView((View)name);
        return card;
    }

    private static View featureLine(Context ctx, String title, String value) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 15.0f), 0, dp(ctx, 15.0f));
        TextView name = new TextView(ctx);
        name.setText((CharSequence)title);
        name.setTextSize(2, 16.0f);
        name.setTextColor(TEXT);
        name.setTypeface(medium());
        row.addView((View)name, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView desc = new TextView(ctx);
        desc.setText((CharSequence)value);
        desc.setTextSize(2, 12.0f);
        desc.setTextColor(SUB);
        row.addView((View)desc);
        return row;
    }

    private static View infoRow(Context ctx, String title, String value) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(0);
        row.setGravity(16);
        row.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));
        int icon = iconFor(title);
        if (icon >= 0) {
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 18.0f), dp(ctx, 18.0f));
            iconLp.rightMargin = dp(ctx, 12.0f);
            row.addView(iconView(ctx, icon), (ViewGroup.LayoutParams)iconLp);
        }
        TextView name = new TextView(ctx);
        name.setText((CharSequence)title);
        name.setTextSize(2, 14.0f);
        name.setTextColor(SUB);
        row.addView((View)name, (ViewGroup.LayoutParams)new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView desc = new TextView(ctx);
        desc.setText((CharSequence)value);
        desc.setTextSize(2, 13.0f);
        desc.setTextColor(TEXT);
        desc.setTypeface(medium());
        row.addView((View)desc);
        return row;
    }

    private static Dialog sheet(Context ctx, String title, View body, String negative, Runnable onNegative, String positive, Runnable onPositive) {
        return sheet(ctx, title, body, negative, onNegative, positive, onPositive, 0.56f);
    }

    /**
     * @param heightRatio 外层滚动区最多占屏幕高度的比例。
     *                    群档案面板要「头部固定 + 列表单独滚」，所以给它 0.85，
     *                    让整块内容能完整装下，外层根本不需要滚。
     */
    private static Dialog sheet(Context ctx, String title, View body, String negative, Runnable onNegative, String positive, Runnable onPositive, float heightRatio) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(1);
        card.setPadding(0, dp(ctx, 14.0f), 0, dp(ctx, 14.0f));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius((float)dp(ctx, 24.0f));
        bg.setStroke(Math.max(1, dp(ctx, 0.5f)), STROKE);
        card.setBackground((Drawable)bg);
        if (title != null && !title.trim().isEmpty()) {
            TextView head = new TextView(ctx);
            head.setText((CharSequence)title);
            head.setTextSize(2, 19.0f);
            head.setTextColor(TEXT);
            head.setTypeface(medium());
            head.setLetterSpacing(-0.01f);
            head.setPadding(dp(ctx, 22.0f), 0, dp(ctx, 22.0f), 0);
            card.addView((View)head);
        }
        tintFields(body);
        MaxScroll scroll = new MaxScroll(ctx, (int)((float)ctx.getResources().getDisplayMetrics().heightPixels * heightRatio));
        scroll.addView(body);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(-1, -2);
        bodyLp.topMargin = dp(ctx, 14.0f);
        card.addView((View)scroll, (ViewGroup.LayoutParams)bodyLp);
        // 列表长了以后，ScrollView 会为了露出「当前选中/获得焦点的那一行」自己往下滚，
        // 结果打开就是半截，标题和「识别全部群聊」全被顶上去（用户原话：打开就给我拉到最顶）。
        // 一次不够：内容还在陆续布局，行高要几帧才定下来，所以分几个时间点各回一次顶。
        final MaxScroll topScroll = scroll;
        final android.os.Handler sh = new android.os.Handler(android.os.Looper.getMainLooper());
        for (long delay : new long[]{0L, 60L, 160L, 320L, 600L, 1000L, 1600L}) {
            sh.postDelayed(() -> {
                // 用户已经点进输入框时什么都不做：clearFocus 会收键盘，
                // scrollTo(0,0) 会把正在编辑的那一栏甩出屏幕。这两个合起来，
                // 表现就是「点开自动抢红包，数字改不动、刚输一位键盘就没了」。
                View focused = topScroll.findFocus();
                if (focused instanceof EditText) {
                    return;
                }
                topScroll.clearFocus();
                topScroll.scrollTo(0, 0);
            }, delay);
        }
        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(0);
        actions.setPadding(dp(ctx, 17.0f), 0, dp(ctx, 17.0f), 0);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = dp(ctx, 18.0f);
        card.addView((View)actions, (ViewGroup.LayoutParams)actionsLp);
        Dialog dialog = new Dialog(ctx, 0x1030130);
        if (negative != null) {
            TextView no = sheetButton(ctx, negative, false);
            no.setOnClickListener(v -> {
                if (onNegative != null) {
                    onNegative.run();
                }
                dialog.dismiss();
            });
            actions.addView((View)no, (ViewGroup.LayoutParams)sheetButtonParams(ctx));
        }
        if (positive != null) {
            TextView yes = sheetButton(ctx, positive, true);
            yes.setOnClickListener(v -> {
                if (onPositive != null) {
                    onPositive.run();
                }
                dialog.dismiss();
            });
            actions.addView((View)yes, (ViewGroup.LayoutParams)sheetButtonParams(ctx));
        }
        if (negative == null && positive != null) {
            actions.setPadding(0, 0, 0, 0);
        }
        dialog.setContentView((View)card);
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable((Drawable)new ColorDrawable(0));
            window.setLayout((int)((float)ctx.getResources().getDisplayMetrics().widthPixels * 0.9f), -2);
            // 键盘弹起时压缩窗口，而不是直接盖住下半屏：
            // 红包延迟这类参数表下半截就是输入框，不压缩的话键盘正好压在字段上。
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return dialog;
    }

    private static void tintFields(View view) {
        if (view instanceof EditText) {
            EditText edit = (EditText)view;
            edit.setTextColor(TEXT);
            edit.setHintTextColor(HINT);
            edit.setBackgroundTintList(ColorStateList.valueOf((int)ACCENT));
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); ++i) {
                tintFields(group.getChildAt(i));
            }
        }
    }

    private static TextView sheetButton(Context ctx, String text, boolean primary) {
        TextView button = new TextView(ctx);
        button.setText((CharSequence)text);
        button.setGravity(17);
        button.setTextSize(2, 15.0f);
        button.setTextColor(primary ? -1 : SUB);
        button.setTypeface(medium());
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float)dp(ctx, 14.0f));
        bg.setColor(primary ? ACCENT : (darkTheme ? -14277076 : -855308));
        button.setBackground((Drawable)bg);
        button.setPadding(0, dp(ctx, 13.0f), 0, dp(ctx, 13.0f));
        return button;
    }

    private static LinearLayout.LayoutParams sheetButtonParams(Context ctx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        lp.setMargins(dp(ctx, 5.0f), 0, dp(ctx, 5.0f), 0);
        return lp;
    }

    private static int cardColor() {
        if (!hasCustomBg) {
            return CARD;
        }
        return darkTheme ? -1726737383 : -1459617793;
    }

    private static View divider(Context ctx) {
        View view = new View(ctx);
        view.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, Math.max(1, dp(ctx, 0.5f)));
        view.setLayoutParams((ViewGroup.LayoutParams)params);
        return view;
    }

    private static int dp(Context ctx, float value) {
        return (int)(value * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    static {
        BG_CACHE = new LruCache<String, Bitmap>(0x1800000){

            protected int sizeOf(String key, Bitmap value) {
                return value == null ? 0 : value.getByteCount();
            }
        };
        BG_LOADING = Collections.synchronizedSet(new HashSet());
        CONFIG_REVISION = new AtomicInteger(1);
        TABS = new String[]{"主页", "功能", "日志", "设置"};
        TAB_HINTS = new String[]{"状态 · 统计 · 设备信息", "聊天 · 视频 · 余额 · 主题", "运行记录 · 排查问题", "账号 · 界面 · 调试"};
        HG_TAB_HINTS = new String[]{"状态 · 统计 · 设备信息", "红果去广告 · 沉浸式播放", "运行记录 · 排查问题", "界面 · 调试 · 设备信息"};
        ACCENTS = new int[]{-119723, -13972993, -13318311, -8758536, -673470, -37990, -16727368, -7434602};
        AI_PROVIDERS = new String[][]{{"deepseek", "DeepSeek", "官方直连，中文稳", "https://api.deepseek.com", "deepseek-chat,deepseek-reasoner"}, {"openai", "OpenAI", "GPT / o 系列", "https://api.openai.com", "gpt-4o-mini,gpt-4o,gpt-4.1,gpt-4.1-mini,o4-mini"}, {"qwen", "通义千问", "阿里云百炼兼容", "https://dashscope.aliyuncs.com/compatible-mode", "qwen-plus,qwen-max,qwen-turbo,qwen3-max"}, {"glm", "智谱 GLM", "open.bigmodel.cn", "https://open.bigmodel.cn/api/paas/v4", "glm-4-plus,glm-4-air,glm-4-flash"}, {"kimi", "Kimi", "Moonshot 长上下文", "https://api.moonshot.cn", "moonshot-v1-8k,moonshot-v1-32k,moonshot-v1-128k"}, {"rh", "RunningHub", "聚合网关，模型自填", "https://llm.runninghub.ai", ""}, {"local", "本地 / 自建", "Ollama · vLLM · one-api", "http://127.0.0.1:11434/v1", "qwen2.5:7b,llama3.1:8b,deepseek-r1:7b"}, {"scnet", "SCNet 临时", "一键填入（预设，不自动生效）", "https://api.scnet.cn/api/llm/v1", "DeepSeek-V4.1-Flash-1017-Event"}, {"custom", "自定义", "手动填地址与模型", "", ""}};
        GRAD_LIGHT = new int[][]{{-1181697, -2233093, -1510659}, {-790273, -1646337, -593153}, {-2836, -6443, -2064}, {-1049869, -2099993, -853002}};
        GRAD_DARK = new int[][]{{-16119283, -15724520, -15987694}, {-16053740, -15462103, -15922410}, {-15594486, -14937328, -15462900}, {-16248563, -15918572, -16116720}};
    }

    public static interface Store {
        public boolean getBoolean(String var1, boolean var2);

        public void putBoolean(String var1, boolean var2);

        public int getInt(String var1, int var2);

        public void putInt(String var1, int var2);

        public long getLong(String var1, long var2);

        public void putLong(String var1, long var2);

        public String getString(String var1, String var2);

        public void putString(String var1, String var2);

        default public String diagnose() {
            return "当前存储不支持自检";
        }
    }

    private static final class IconDrawable
    extends Drawable {
        private final int index;
        private int color;
        private final Paint paint = new Paint(1);

        IconDrawable(int index, int color) {
            this.index = index;
            this.color = color;
        }

        void setColor(int value) {
            this.color = value;
            this.invalidateSelf();
        }

        public void draw(Canvas canvas) {
            Rect bounds = this.getBounds();
            float scale = (float)bounds.width() / 24.0f;
            canvas.save();
            canvas.translate((float)bounds.left, (float)bounds.top);
            canvas.scale(scale, scale);
            this.paint.setColor(this.color);
            this.paint.setStyle(Paint.Style.STROKE);
            this.paint.setStrokeWidth(1.6f);
            this.paint.setStrokeCap(Paint.Cap.ROUND);
            this.paint.setStrokeJoin(Paint.Join.ROUND);
            if (this.index == 0) {
                Path path = new Path();
                path.moveTo(4.0f, 10.5f);
                path.lineTo(12.0f, 4.0f);
                path.lineTo(20.0f, 10.5f);
                path.lineTo(20.0f, 20.0f);
                path.lineTo(14.5f, 20.0f);
                path.lineTo(14.5f, 14.5f);
                path.lineTo(9.5f, 14.5f);
                path.lineTo(9.5f, 20.0f);
                path.lineTo(4.0f, 20.0f);
                path.close();
                canvas.drawPath(path, this.paint);
            } else if (this.index == 1) {
                for (int row = 0; row < 2; ++row) {
                    for (int col = 0; col < 2; ++col) {
                        canvas.drawRoundRect(new RectF((float)(4 + col * 8), (float)(4 + row * 8), (float)(10 + col * 8), (float)(10 + row * 8)), 2.0f, 2.0f, this.paint);
                    }
                }
            } else if (this.index == 2) {
                Path path = new Path();
                path.moveTo(6.0f, 4.0f);
                path.lineTo(14.0f, 4.0f);
                path.lineTo(18.0f, 8.0f);
                path.lineTo(18.0f, 20.0f);
                path.lineTo(6.0f, 20.0f);
                path.close();
                canvas.drawPath(path, this.paint);
                canvas.drawLine(9.0f, 12.0f, 15.0f, 12.0f, this.paint);
                canvas.drawLine(9.0f, 16.0f, 15.0f, 16.0f, this.paint);
            } else if (this.index == 3) {
                canvas.drawCircle(12.0f, 12.0f, 7.4f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12.0f, 12.0f, 2.4f, this.paint);
            } else if (this.index == 4) {
                canvas.drawCircle(12.0f, 12.0f, 8.0f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12.0f, 12.0f, 3.4f, this.paint);
            } else if (this.index == 5) {
                canvas.drawCircle(12.0f, 12.0f, 8.0f, this.paint);
                Path star = new Path();
                star.moveTo(12.0f, 5.4f);
                star.lineTo(13.6f, 10.4f);
                star.lineTo(18.6f, 12.0f);
                star.lineTo(13.6f, 13.6f);
                star.lineTo(12.0f, 18.6f);
                star.lineTo(10.4f, 13.6f);
                star.lineTo(5.4f, 12.0f);
                star.lineTo(10.4f, 10.4f);
                star.close();
                canvas.drawPath(star, this.paint);
            } else if (this.index == 6) {
                canvas.drawRoundRect(new RectF(4.0f, 5.5f, 20.0f, 18.5f), 3.0f, 3.0f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(8.6f, 12.0f, 1.3f, this.paint);
                canvas.drawCircle(12.0f, 12.0f, 1.3f, this.paint);
                canvas.drawCircle(15.4f, 12.0f, 1.3f, this.paint);
            } else if (this.index == 8) {
                canvas.drawArc(new RectF(5.0f, 6.0f, 19.0f, 19.0f), 200.0f, 260.0f, false, this.paint);
                Path tip = new Path();
                tip.moveTo(4.2f, 9.4f);
                tip.lineTo(9.4f, 10.2f);
                tip.lineTo(5.6f, 14.4f);
                tip.close();
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(tip, this.paint);
            } else if (this.index == 9) {
                canvas.drawRoundRect(new RectF(4.0f, 4.0f, 20.0f, 20.0f), 4.0f, 4.0f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(9.0f, 9.0f, 1.5f, this.paint);
                canvas.drawCircle(12.0f, 12.0f, 1.5f, this.paint);
                canvas.drawCircle(15.0f, 15.0f, 1.5f, this.paint);
            } else if (this.index == 10) {
                canvas.drawRoundRect(new RectF(9.0f, 3.0f, 15.0f, 14.0f), 3.0f, 3.0f, this.paint);
                canvas.drawArc(new RectF(6.5f, 8.0f, 17.5f, 17.5f), 0.0f, 180.0f, false, this.paint);
                canvas.drawLine(12.0f, 17.5f, 12.0f, 21.0f, this.paint);
            } else if (this.index == 11) {
                canvas.drawRoundRect(new RectF(4.0f, 5.0f, 20.0f, 20.0f), 3.0f, 3.0f, this.paint);
                canvas.drawLine(4.0f, 10.0f, 20.0f, 10.0f, this.paint);
                canvas.drawCircle(12.0f, 14.5f, 2.6f, this.paint);
            } else if (this.index == 12) {
                canvas.drawLine(4.0f, 9.0f, 18.0f, 9.0f, this.paint);
                canvas.drawLine(15.0f, 6.0f, 18.0f, 9.0f, this.paint);
                canvas.drawLine(15.0f, 12.0f, 18.0f, 9.0f, this.paint);
                canvas.drawLine(6.0f, 16.0f, 20.0f, 16.0f, this.paint);
                canvas.drawLine(6.0f, 13.0f, 6.0f, 16.0f, this.paint);
                canvas.drawLine(9.0f, 13.0f, 6.0f, 16.0f, this.paint);
            } else if (this.index == 13) {
                canvas.drawRoundRect(new RectF(3.5f, 5.0f, 20.5f, 19.0f), 4.0f, 4.0f, this.paint);
                Path play = new Path();
                play.moveTo(10.0f, 9.0f);
                play.lineTo(16.0f, 12.0f);
                play.lineTo(10.0f, 15.0f);
                play.close();
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(play, this.paint);
            } else if (this.index == 14) {
                Path horn = new Path();
                horn.moveTo(4.0f, 10.0f);
                horn.lineTo(8.0f, 10.0f);
                horn.lineTo(13.0f, 5.5f);
                horn.lineTo(13.0f, 18.5f);
                horn.lineTo(8.0f, 14.0f);
                horn.lineTo(4.0f, 14.0f);
                horn.close();
                canvas.drawPath(horn, this.paint);
                canvas.drawArc(new RectF(13.0f, 8.0f, 19.0f, 16.0f), -50.0f, 100.0f, false, this.paint);
            } else if (this.index == 15) {
                canvas.drawCircle(12.0f, 12.0f, 8.0f, this.paint);
                canvas.drawLine(9.2f, 9.0f, 12.0f, 12.0f, this.paint);
                canvas.drawLine(14.8f, 9.0f, 12.0f, 12.0f, this.paint);
                canvas.drawLine(12.0f, 12.0f, 12.0f, 16.0f, this.paint);
                canvas.drawLine(9.5f, 13.4f, 14.5f, 13.4f, this.paint);
            } else if (this.index == 16) {
                Path funnel = new Path();
                funnel.moveTo(4.0f, 5.0f);
                funnel.lineTo(20.0f, 5.0f);
                funnel.lineTo(14.0f, 12.5f);
                funnel.lineTo(14.0f, 19.0f);
                funnel.lineTo(10.0f, 21.0f);
                funnel.lineTo(10.0f, 12.5f);
                funnel.close();
                canvas.drawPath(funnel, this.paint);
            } else if (this.index == 17) {
                canvas.drawLine(12.0f, 4.0f, 12.0f, 15.0f, this.paint);
                canvas.drawLine(8.0f, 11.0f, 12.0f, 15.0f, this.paint);
                canvas.drawLine(16.0f, 11.0f, 12.0f, 15.0f, this.paint);
                canvas.drawLine(5.0f, 19.5f, 19.0f, 19.5f, this.paint);
            } else if (this.index == 18) {
                canvas.drawCircle(12.0f, 9.0f, 4.0f, this.paint);
                canvas.drawArc(new RectF(4.5f, 13.0f, 19.5f, 24.0f), 180.0f, 180.0f, false, this.paint);
            } else if (this.index == 19) {
                canvas.drawRoundRect(new RectF(8.0f, 10.0f, 16.0f, 19.0f), 2.5f, 2.5f, this.paint);
                canvas.drawLine(10.5f, 10.0f, 10.5f, 5.0f, this.paint);
                canvas.drawLine(13.5f, 10.0f, 13.5f, 5.0f, this.paint);
                canvas.drawLine(12.0f, 19.0f, 12.0f, 21.5f, this.paint);
            } else if (this.index == 20) {
                Path heart = new Path();
                heart.moveTo(12.0f, 20.0f);
                heart.cubicTo(2.5f, 14.0f, 4.0f, 6.5f, 8.2f, 6.5f);
                heart.cubicTo(10.4f, 6.5f, 12.0f, 8.3f, 12.0f, 8.3f);
                heart.cubicTo(12.0f, 8.3f, 13.6f, 6.5f, 15.8f, 6.5f);
                heart.cubicTo(20.0f, 6.5f, 21.5f, 14.0f, 12.0f, 20.0f);
                heart.close();
                canvas.drawPath(heart, this.paint);
            } else if (this.index == 21) {
                Path bubble = new Path();
                bubble.addRoundRect(new RectF(3.5f, 5.0f, 20.5f, 16.5f), 4.0f, 4.0f, Path.Direction.CW);
                canvas.drawPath(bubble, this.paint);
                Path tail = new Path();
                tail.moveTo(8.0f, 16.5f);
                tail.lineTo(8.0f, 20.5f);
                tail.lineTo(12.5f, 16.5f);
                canvas.drawPath(tail, this.paint);
            } else if (this.index == 22) {
                Path shield = new Path();
                shield.moveTo(12.0f, 3.5f);
                shield.lineTo(19.5f, 6.5f);
                shield.lineTo(19.5f, 12.0f);
                shield.cubicTo(19.5f, 17.0f, 15.6f, 20.0f, 12.0f, 21.0f);
                shield.cubicTo(8.4f, 20.0f, 4.5f, 17.0f, 4.5f, 12.0f);
                shield.lineTo(4.5f, 6.5f);
                shield.close();
                canvas.drawPath(shield, this.paint);
                canvas.drawLine(9.0f, 12.0f, 11.3f, 14.3f, this.paint);
                canvas.drawLine(11.3f, 14.3f, 15.5f, 9.8f, this.paint);
            } else if (this.index == 23) {
                canvas.drawCircle(12.0f, 12.0f, 8.2f, this.paint);
                canvas.drawLine(12.0f, 7.5f, 12.0f, 12.2f, this.paint);
                canvas.drawLine(12.0f, 12.2f, 15.4f, 14.0f, this.paint);
            } else if (this.index == 24) {
                canvas.drawRoundRect(new RectF(7.0f, 3.0f, 17.0f, 21.0f), 2.5f, 2.5f, this.paint);
                canvas.drawLine(10.5f, 18.6f, 13.5f, 18.6f, this.paint);
                canvas.drawLine(11.2f, 5.6f, 12.8f, 5.6f, this.paint);
            } else if (this.index == 25) {
                canvas.drawRoundRect(new RectF(5.0f, 8.0f, 19.0f, 18.0f), 3.5f, 3.5f, this.paint);
                canvas.drawLine(12.0f, 5.0f, 12.0f, 8.0f, this.paint);
                canvas.drawCircle(12.0f, 4.0f, 1.1f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(9.5f, 12.5f, 1.1f, this.paint);
                canvas.drawCircle(14.5f, 12.5f, 1.1f, this.paint);
            } else if (this.index == 26) {
                Path tag = new Path();
                tag.moveTo(4.0f, 11.0f);
                tag.lineTo(11.0f, 4.0f);
                tag.lineTo(20.0f, 4.0f);
                tag.lineTo(20.0f, 13.0f);
                tag.lineTo(13.0f, 20.0f);
                tag.close();
                canvas.drawPath(tag, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(16.4f, 7.6f, 1.3f, this.paint);
            } else if (this.index == 27) {
                Path pin = new Path();
                pin.moveTo(12.0f, 21.0f);
                pin.cubicTo(6.0f, 15.5f, 5.0f, 12.5f, 5.0f, 10.2f);
                pin.cubicTo(5.0f, 6.4f, 8.1f, 3.5f, 12.0f, 3.5f);
                pin.cubicTo(15.9f, 3.5f, 19.0f, 6.4f, 19.0f, 10.2f);
                pin.cubicTo(19.0f, 12.5f, 18.0f, 15.5f, 12.0f, 21.0f);
                pin.close();
                canvas.drawPath(pin, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12.0f, 10.2f, 1.9f, this.paint);
            } else if (this.index == 28) {
                // 图片：相框 + 远山 + 太阳
                canvas.drawRoundRect(new RectF(3.6f, 4.6f, 20.4f, 19.4f), 2.6f, 2.6f, this.paint);
                canvas.drawCircle(8.4f, 9.4f, 1.6f, this.paint);
                Path hill = new Path();
                hill.moveTo(5.0f, 16.8f);
                hill.lineTo(9.6f, 12.2f);
                hill.lineTo(12.8f, 15.4f);
                hill.lineTo(15.6f, 12.6f);
                hill.lineTo(19.2f, 16.8f);
                canvas.drawPath(hill, this.paint);
            } else if (this.index == 29) {
                // 芯片 / 系统架构：CPU 方块 + 四周引脚
                canvas.drawRoundRect(new RectF(7.0f, 7.0f, 17.0f, 17.0f), 2.4f, 2.4f, this.paint);
                canvas.drawRoundRect(new RectF(10.4f, 10.4f, 13.6f, 13.6f), 1.0f, 1.0f, this.paint);
                canvas.drawLine(9.8f, 3.4f, 9.8f, 7.0f, this.paint);
                canvas.drawLine(14.2f, 3.4f, 14.2f, 7.0f, this.paint);
                canvas.drawLine(9.8f, 17.0f, 9.8f, 20.6f, this.paint);
                canvas.drawLine(14.2f, 17.0f, 14.2f, 20.6f, this.paint);
                canvas.drawLine(3.4f, 9.8f, 7.0f, 9.8f, this.paint);
                canvas.drawLine(3.4f, 14.2f, 7.0f, 14.2f, this.paint);
                canvas.drawLine(17.0f, 9.8f, 20.6f, 9.8f, this.paint);
                canvas.drawLine(17.0f, 14.2f, 20.6f, 14.2f, this.paint);
            } else if (this.index == 30) {
                // 沉浸播放：四角取景框 + 中间一条画面线
                canvas.drawLine(3.8f, 8.6f, 3.8f, 3.8f, this.paint);
                canvas.drawLine(3.8f, 3.8f, 8.6f, 3.8f, this.paint);
                canvas.drawLine(20.2f, 8.6f, 20.2f, 3.8f, this.paint);
                canvas.drawLine(20.2f, 3.8f, 15.4f, 3.8f, this.paint);
                canvas.drawLine(3.8f, 15.4f, 3.8f, 20.2f, this.paint);
                canvas.drawLine(3.8f, 20.2f, 8.6f, 20.2f, this.paint);
                canvas.drawLine(20.2f, 15.4f, 20.2f, 20.2f, this.paint);
                canvas.drawLine(20.2f, 20.2f, 15.4f, 20.2f, this.paint);
                canvas.drawLine(7.4f, 12.0f, 16.6f, 12.0f, this.paint);
            } else if (this.index == 31) {
                // 发布时间 / 地点：表盘 + 指针 + 定位点
                canvas.drawCircle(10.2f, 10.2f, 6.6f, this.paint);
                canvas.drawLine(10.2f, 6.8f, 10.2f, 10.4f, this.paint);
                canvas.drawLine(10.2f, 10.4f, 13.4f, 12.0f, this.paint);
                canvas.drawCircle(17.8f, 17.8f, 2.6f, this.paint);
            } else if (this.index == 32) {
                // 定位图钉（水滴外框 + 内圆点）：虚拟定位 / IP 属地定位共用
                Path pin = new Path();
                pin.moveTo(12.0f, 21.0f);
                pin.cubicTo(12.0f, 21.0f, 5.4f, 14.2f, 5.4f, 9.8f);
                pin.cubicTo(5.4f, 6.0f, 8.2f, 3.2f, 12.0f, 3.2f);
                pin.cubicTo(15.8f, 3.2f, 18.6f, 6.0f, 18.6f, 9.8f);
                pin.cubicTo(18.6f, 14.2f, 12.0f, 21.0f, 12.0f, 21.0f);
                pin.close();
                canvas.drawPath(pin, this.paint);
                canvas.drawCircle(12.0f, 9.8f, 2.4f, this.paint);
            } else if (this.index == 33) {
                // 其他功能：2x2 四宫格
                canvas.drawRoundRect(new RectF(3.8f, 3.8f, 10.6f, 10.6f), 2.2f, 2.2f, this.paint);
                canvas.drawRoundRect(new RectF(13.4f, 3.8f, 20.2f, 10.6f), 2.2f, 2.2f, this.paint);
                canvas.drawRoundRect(new RectF(3.8f, 13.4f, 10.6f, 20.2f), 2.2f, 2.2f, this.paint);
                canvas.drawRoundRect(new RectF(13.4f, 13.4f, 20.2f, 20.2f), 2.2f, 2.2f, this.paint);
            } else if (this.index == 36) {
                // 火花（自动续火花 / 立即续火花）：火苗外轮廓，顶部尖、底部圆
                Path flame = new Path();
                flame.moveTo(12.0f, 2.6f);
                flame.cubicTo(12.8f, 6.2f, 16.4f, 8.2f, 17.0f, 12.1f);
                flame.cubicTo(17.6f, 16.2f, 15.1f, 20.4f, 12.0f, 20.4f);
                flame.cubicTo(8.9f, 20.4f, 6.4f, 16.2f, 7.0f, 12.1f);
                flame.cubicTo(7.4f, 9.9f, 9.0f, 9.0f, 9.9f, 7.2f);
                flame.cubicTo(10.3f, 8.8f, 11.0f, 9.8f, 11.9f, 10.6f);
                flame.cubicTo(11.7f, 8.0f, 11.8f, 5.2f, 12.0f, 2.6f);
                flame.close();
                canvas.drawPath(flame, this.paint);
            } else if (this.index == 34) {
                // 模块自检：放大镜 + 镜内对勾（检测通过）
                canvas.drawCircle(10.4f, 10.4f, 6.4f, this.paint);
                canvas.drawLine(15.2f, 15.2f, 20.2f, 20.2f, this.paint);
                Path check = new Path();
                check.moveTo(7.5f, 10.7f);
                check.lineTo(9.6f, 12.9f);
                check.lineTo(13.6f, 8.2f);
                canvas.drawPath(check, this.paint);
            } else if (this.index == 35) {
                // 资产伪装：硬币 + ¥ 符号
                canvas.drawCircle(12.0f, 12.0f, 8.4f, this.paint);
                canvas.drawLine(9.4f, 7.2f, 12.0f, 10.6f, this.paint);
                canvas.drawLine(14.6f, 7.2f, 12.0f, 10.6f, this.paint);
                canvas.drawLine(12.0f, 10.6f, 12.0f, 17.4f, this.paint);
                canvas.drawLine(9.2f, 12.4f, 14.8f, 12.4f, this.paint);
                canvas.drawLine(9.2f, 15.0f, 14.8f, 15.0f, this.paint);
            } else if (this.index == 37) {
                // 主题配色：三原色圆环交叠
                canvas.drawCircle(9.0f, 9.6f, 4.3f, this.paint);
                canvas.drawCircle(15.0f, 9.6f, 4.3f, this.paint);
                canvas.drawCircle(12.0f, 15.2f, 4.3f, this.paint);
            } else if (this.index == 38) {
                // 底栏换肤：手机外框 + 底部导航条
                canvas.drawRoundRect(new RectF(5.2f, 3.0f, 18.8f, 21.0f), 3.0f, 3.0f, this.paint);
                canvas.drawLine(6.4f, 15.8f, 17.6f, 15.8f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(8.7f, 18.3f, 1.15f, this.paint);
                canvas.drawCircle(12.0f, 18.3f, 1.15f, this.paint);
                canvas.drawCircle(15.3f, 18.3f, 1.15f, this.paint);
            } else if (this.index == 39) {
                // 底栏毛玻璃：玻璃板 + 斜向高光 + 磨砂颗粒
                canvas.drawRoundRect(new RectF(4.4f, 4.4f, 19.6f, 19.6f), 3.2f, 3.2f, this.paint);
                canvas.drawLine(8.2f, 13.6f, 13.6f, 8.2f, this.paint);
                canvas.drawLine(11.6f, 14.8f, 14.8f, 11.6f, this.paint);
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(8.4f, 15.8f, 1.0f, this.paint);
                canvas.drawCircle(12.0f, 16.4f, 1.0f, this.paint);
                canvas.drawCircle(15.6f, 15.6f, 1.0f, this.paint);
            } else if (this.index == 40) {
                // 界面强调色：字母 A + 底部加粗色条
                canvas.drawLine(8.0f, 16.2f, 12.0f, 6.4f, this.paint);
                canvas.drawLine(12.0f, 6.4f, 16.0f, 16.2f, this.paint);
                canvas.drawLine(9.5f, 12.8f, 14.5f, 12.8f, this.paint);
                this.paint.setStrokeWidth(3.0f);
                canvas.drawLine(6.2f, 19.6f, 17.8f, 19.6f, this.paint);
            } else if (this.index == 41) {
                // 双人（预览底栏「朋友」图标用）
                canvas.drawCircle(8.6f, 8.6f, 3.2f, this.paint);
                canvas.drawArc(new RectF(3.0f, 13.4f, 14.2f, 23.8f), 180.0f, 180.0f, false, this.paint);
                canvas.drawCircle(15.8f, 9.4f, 2.7f, this.paint);
                canvas.drawArc(new RectF(12.6f, 14.6f, 21.6f, 23.4f), 205.0f, 155.0f, false, this.paint);
            } else {
                canvas.drawArc(new RectF(4.0f, 4.0f, 20.0f, 20.0f), 40.0f, 280.0f, false, this.paint);
                Path tip = new Path();
                tip.moveTo(16.4f, 4.4f);
                tip.lineTo(20.6f, 6.4f);
                tip.lineTo(17.4f, 9.6f);
                tip.close();
                this.paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(tip, this.paint);
            }
            canvas.restore();
        }

        public void setAlpha(int alpha) {
        }

        public void setColorFilter(ColorFilter filter) {
        }

        public int getOpacity() {
            return -3;
        }
    }

    private static final class Header {
        View view;
        TextView title;
        TextView subtitle;

        private Header() {
        }
    }

    private static interface PageRenderer {
        public View render();
    }

    private static final class SwitchView
    extends View {
        private final Paint paint = new Paint(1);
        private final float density;
        private boolean checked;
        private float pos;
        private Runnable onChange;
        private ValueAnimator animator;

        SwitchView(Context ctx, boolean on) {
            super(ctx);
            this.density = ctx.getResources().getDisplayMetrics().density;
            this.checked = on;
            this.pos = on ? 1.0f : 0.0f;
        }

        boolean isChecked() {
            return this.checked;
        }

        void setChecked(boolean value) {
            this.checked = value;
            this.pos = value ? 1.0f : 0.0f;
            this.invalidate();
        }

        void setOnChange(Runnable action) {
            this.onChange = action;
        }

        protected void onMeasure(int widthSpec, int heightSpec) {
            this.setMeasuredDimension((int)(46.0f * this.density), (int)(28.0f * this.density));
        }

        protected void onDraw(Canvas canvas) {
            float w = this.getWidth();
            float h = this.getHeight();
            float radius = h / 2.0f;
            this.paint.setColor(this.checked ? ACCENT : (darkTheme ? -12961220 : -1842200));
            canvas.drawRoundRect(new RectF(0.0f, 0.0f, w, h), radius, radius, this.paint);
            float thumb = radius - 2.0f * this.density;
            float cx = radius + (w - 2.0f * radius) * this.pos;
            this.paint.setColor(-1);
            canvas.drawCircle(cx, radius, thumb, this.paint);
        }

        public boolean onTouchEvent(MotionEvent event) {
            if (event.getAction() == 1) {
                boolean bl = this.checked = !this.checked;
                if (this.animator != null) {
                    this.animator.cancel();
                }
                this.animator = ValueAnimator.ofFloat((float[])new float[]{this.pos, this.checked ? 1.0f : 0.0f});
                this.animator.setDuration(160L);
                this.animator.addUpdateListener(a -> {
                    this.pos = ((Float)a.getAnimatedValue()).floatValue();
                    this.invalidate();
                });
                this.animator.start();
                if (this.onChange != null) {
                    this.onChange.run();
                }
                this.performClick();
            }
            return true;
        }

        public boolean performClick() {
            super.performClick();
            return true;
        }
    }

    private static final class ToggleSwitch
    extends View {
        private boolean checked;
        private float progress;
        private OnChanged listener;
        private final Paint track = new Paint(1);
        private final Paint knob = new Paint(1);

        ToggleSwitch(Context ctx) {
            super(ctx);
            this.knob.setColor(-1);
            this.knob.setShadowLayer(2.0f, 0.0f, 1.0f, 0x33000000);
        }

        void setOnChanged(OnChanged listener) {
            this.listener = listener;
        }

        void setChecked(boolean value) {
            this.checked = value;
            this.progress = value ? 1.0f : 0.0f;
            this.invalidate();
        }

        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            this.setMeasuredDimension(dp(this.getContext(), 54.0f), dp(this.getContext(), 32.0f));
        }

        protected void onDraw(Canvas canvas) {
            float w = this.getWidth();
            float h = this.getHeight();
            float radius = h / 2.0f;
            this.track.setColor(this.checked ? ACCENT : -1842200);
            canvas.drawRoundRect(0.0f, 0.0f, w, h, radius, radius, this.track);
            float knobRadius = radius - (float)dp(this.getContext(), 3.0f);
            float cx = radius + this.progress * (w - h);
            canvas.drawCircle(cx, radius, knobRadius, this.knob);
        }

        public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == 1) {
                this.checked = !this.checked;
                ValueAnimator anim = ValueAnimator.ofFloat((float[])new float[]{this.progress, this.checked ? 1.0f : 0.0f});
                anim.setDuration(160L);
                anim.addUpdateListener(a -> {
                    this.progress = ((Float)a.getAnimatedValue()).floatValue();
                    this.invalidate();
                });
                anim.start();
                if (this.listener != null) {
                    this.listener.onChanged(this.checked);
                }
            }
            return true;
        }

        static interface OnChanged {
            public void onChanged(boolean var1);
        }
    }

    private static final class MaxScroll
    extends ScrollView {
        private final int maxHeight;

        MaxScroll(Context ctx, int maxHeight) {
            super(ctx);
            this.maxHeight = maxHeight;
            this.setVerticalScrollBarEnabled(false);
        }

        protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            if (this.maxHeight > 0 && this.getMeasuredHeight() > this.maxHeight) {
                this.setMeasuredDimension(this.getMeasuredWidth(), this.maxHeight);
            }
        }

        /**
         * 不要为了「露出获得焦点的子 View」自动滚动。
         *
         * <p>面板一打开就往下偏半行、标题被切掉，就是这套机制干的：
         * 列表里某个开关/可点行拿到焦点，ScrollView 立刻把它滚进可视区，
         * 结果整块内容被顶上去。这里直接吃掉，滚动只由用户手指决定。
         *
         * <p>但输入框是例外：键盘弹起后可视区变矮，如果不让它滚进来，
         * 正在编辑的那一栏会被键盘整个盖住，用户看到的就是「点得开、改不了」。
         */
        @Override
        public void requestChildFocus(android.view.View child, android.view.View focused) {
            if (focused instanceof EditText) {
                super.requestChildFocus(child, focused);
            }
            // 其它控件：故意不调用 super
        }
    }

    public static final class PrefsStore
    implements Store {
        private final SharedPreferences prefs;

        public PrefsStore(SharedPreferences prefs) {
            this.prefs = prefs;
        }

        @Override
        public boolean getBoolean(String key, boolean def) {
            return this.prefs == null ? def : this.prefs.getBoolean(key, def);
        }

        @Override
        public void putBoolean(String key, boolean value) {
            try {
                if (this.prefs != null) {
                    this.prefs.edit().putBoolean(key, value).apply();
                    touchConfig();
                }
            }
            catch (Throwable t) {
                Logs.error("写配置失败 " + key + " " + t.getClass().getSimpleName());
            }
        }

        @Override
        public int getInt(String key, int def) {
            return this.prefs == null ? def : this.prefs.getInt(key, def);
        }

        @Override
        public void putInt(String key, int value) {
            try {
                if (this.prefs != null) {
                    this.prefs.edit().putInt(key, value).apply();
                    touchConfig();
                }
            }
            catch (Throwable t) {
                Logs.error("写配置失败 " + key + " " + t.getClass().getSimpleName());
            }
        }

        @Override
        public String getString(String key, String def) {
            return this.prefs == null ? def : this.prefs.getString(key, def);
        }

        @Override
        public long getLong(String key, long def) {
            if (this.prefs == null) {
                return def;
            }
            try {
                return this.prefs.getLong(key, def);
            }
            catch (Throwable t) {
                try {
                    return this.prefs.getInt(key, (int)def);
                }
                catch (Throwable ignored) {
                    return def;
                }
            }
        }

        @Override
        public void putLong(String key, long value) {
            try {
                if (this.prefs != null) {
                    this.prefs.edit().putLong(key, value).apply();
                    touchConfig();
                }
            }
            catch (Throwable t) {
                Logs.error("写配置失败 " + key + " " + t.getClass().getSimpleName());
            }
        }

        @Override
        public void putString(String key, String value) {
            try {
                if (this.prefs != null) {
                    this.prefs.edit().putString(key, value).apply();
                    touchConfig();
                }
            }
            catch (Throwable t) {
                Logs.error("写配置失败 " + key + " " + t.getClass().getSimpleName());
            }
        }

        @Override
        public String diagnose() {
            if (this.prefs == null) {
                return "配置对象为空（模块 App 未初始化）";
            }
            StringBuilder builder = new StringBuilder("配置来源: 模块 App 本地 prefs\n");
            for (Map.Entry entry : this.prefs.getAll().entrySet()) {
                builder.append((String)entry.getKey()).append(" = ").append(entry.getValue()).append('\n');
            }
            return builder.toString();
        }
    }
}
