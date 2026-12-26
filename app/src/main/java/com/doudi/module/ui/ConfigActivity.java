package com.doudi.module.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 模块 App 的入口页（桌面图标点进来）。
 *
 * 配置不再存在这里：抖牛的配置写在抖音自己的沙盒里，面板和 hook 在同一个进程内读写，
 * 模块 App 看不到那份数据。所以这个页面只做指引，避免出现「这里改了没用」的困惑。
 *
 * <p>视觉是独立的深色皮肤：模块 App 进程里没有抖音的主题配置，用 PanelBuilder 那套
 * 动态配色会拿到浅色值，所以这里自己定一套常量，不跟着宿主主题走。
 */
public final class ConfigActivity extends Activity {

    private static final String HOST = "com.ss.android.ugc.aweme";
    private static final String HOST_LITE = "com.ss.android.ugc.aweme.lite";

    /** 设置页 Activity：抖音改过好几代名字，按从新到旧排列，命中即用。 */
    private static final String[] SETTINGS_ACTIVITIES = {
            "com.ss.android.ugc.aweme.setting.ui.DouYinSettingNewVersionActivity",
            "com.ss.android.ugc.aweme.setting.ui.SettingNewVersionActivity",
            "com.ss.android.ugc.aweme.setting.ui.SettingActivity"
    };

    /** 与宿主进程里 PanelCmd 约定的动作：让它把面板弹出来。 */
    private static final String PANEL_ACTION = "com.doudi.module.OPEN_PANEL";
    private static final android.os.Handler PANEL_HANDLER =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /* 深色配色：背景比卡片暗一档，卡片靠圆角和描边分层，不用阴影 */
    private static final int BG = 0xFF0B0E12;
    private static final int CARD = 0xFF13181F;
    private static final int CARD_SOFT = 0xFF1B212B;
    private static final int LINE = 0xFF232B36;
    private static final int TXT = 0xFFF3F6FA;
    private static final int SUB = 0xFF7B8798;
    private static final int ACCENT = 0xFF35C6F0;
    private static final int ACCENT_BG = 0xFF10323D;
    private static final int YELLOW = 0xFFFFC53D;
    private static final int YELLOW_BG = 0xFF33290F;
    /* 抖音红：第一张卡是「启动抖音」，用宿主自己的品牌色最直观 */
    private static final int RED = 0xFFFE2C55;
    private static final int RED_BG = 0xFF3A1522;
    private static final int BLUE = 0xFF5AA2FF;
    private static final int BLUE_BG = 0xFF13293F;

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    /**
     * 状态卡上的两个控件，留引用是为了 onResume 时刷新。
     *
     * <p>之前每次进页面都只靠 onCreate 取一次心跳值，用户从抖音切回来时
     * Activity 被系统复用、onCreate 不重跑，界面就一直停在「未激活」。
     */
    private TextView statusText;
    private TextView statusPill;
    private TextView beatInfo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 授权核心登记：模块 App 进程里用自己的 APK 路径即可加载 libdouniu_core.so
        try {
            com.doudi.module.guard.LicenseGuard.prepare(this, getApplicationInfo().sourceDir);
        } catch (Throwable ignored) {
        }
        paintSystemBars();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(20), statusBarHeight() + dp(12), dp(20), dp(30));

        root.addView(buildHeader(), lp(MP, WC));
        root.addView(buildStatusCard(), top(MP, WC, 18));
        root.addView(buildGateCard(), top(MP, WC, 12));
        root.addView(buildQuickRow(), top(MP, WC, 12));
        root.addView(sectionTitle("牛系列"), top(MP, WC, 26));
        root.addView(buildNiuSeries(), top(MP, WC, 10));
        root.addView(sectionTitle("设置"), top(MP, WC, 26));
        root.addView(linkRow("桌面图标",
                        launcherHidden() ? "已隐藏 \u203a" : "显示中 \u203a",
                        v -> toggleLauncher()),
                top(MP, WC, 10));
        root.addView(sectionTitle("关于"), top(MP, WC, 26));
        root.addView(linkRow("GitHub 项目", "huangJUN6666/douniu \u203a",
                v -> openUrl("https://github.com/huangJUN6666/douniu")), top(MP, WC, 10));
        root.addView(linkRow("交流群组 1", "Telegram 加入 \u203a", v -> openGroup()), top(MP, WC, 10));
        root.addView(linkRow("交流群组 2", "QQ 加入 \u203a", v -> openQqGroup()), top(MP, WC, 10));
        root.addView(linkRow("支持作者", "查看赞赏码 \u203a", v -> showReward()), top(MP, WC, 10));

        scroll.addView(root, new ViewGroup.LayoutParams(MP, WC));
        setContentView(scroll);
        // 初始状态统一走 applyStatus，避免「首屏按心跳显示已激活、回来后才发现版本不支持」
        applyStatus();
        applyGate();
        // 接上框架服务（拿作用域勾选列表的通道），再读一遍最新勾选状态
        com.doudi.module.ScopeReader.init(this);
        refreshGate();
        // 更新检查走后台线程，连不上网就保持占位值，不打扰用户
        checkUpdate();
    }

    /* ---------------------------------------------------------------- 顶部 */

    private View buildHeader() {
        LinearLayout head = row();
        head.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text("抖牛", 27f, TXT, true));
        titles.addView(text(hostInstalled() ? "适配抖音 " + hostVersion()
                        : "适配抖音 · 未检测到宿主",
                12f, SUB, false), top(MP, WC, 5));
        head.addView(titles, new LinearLayout.LayoutParams(0, WC, 1f));
        return head;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 抖音那边可能刚发过心跳，回来时把状态刷一遍
        applyStatus();
        applyGate();
        refreshGate();
        // 模块一旦在抖音里跑起来，桌面那个入口就没必要留着了
        maybeHideLauncher();
    }

    /* ---------------------------------------------------------- 桌面图标 */

    /** 桌面图标（activity-alias）是否已被隐藏。 */
    private boolean launcherHidden() {
        try {
            return getPackageManager().getComponentEnabledSetting(
                    new android.content.ComponentName(this, LAUNCHER_ALIAS))
                    == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 模块已经生效就自动隐藏桌面图标。
     *
     * <p>为什么敢自动隐藏：禁用 launcher 只是摘掉桌面入口，Activity 本身
     * 仍然可以被显式启动，抖音「我 → 设置 → 抖牛」那个入口照常能用。
     * 另外界面里留了「桌面图标」一行，随时能点回来。
     *
     * <p>条件卡得比较死：必须真的收到过宿主心跳（模块在抖音里跑起来了），
     * 且用户没关掉自动隐藏。只是装上但没启用的，图标照常留着。
     */
    private void maybeHideLauncher() {
        try {
            if (!com.doudi.module.Config.autoHideLauncher()) {
                return;
            }
            if (!moduleActive()) {
                return;
            }
            if (launcherHidden()) {
                return;
            }
            getPackageManager().setComponentEnabledSetting(
                    new android.content.ComponentName(this, LAUNCHER_ALIAS),
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP);
            com.doudi.module.util.Logs.add("桌面图标已隐藏（模块已激活）");
            Toast.makeText(this, "配置已生效，桌面图标已隐藏\n以后从抖音「我 → 设置 → 抖牛」进入",
                    Toast.LENGTH_LONG).show();
            // 重画一遍，让「设置 → 桌面图标」那行立刻变成「已隐藏」，
            // 否则这一页还是打开时的旧文案，看着像没生效
            recreate();
        } catch (Throwable t) {
            com.doudi.module.util.Logs.error("隐藏桌面图标失败 " + t.getClass().getSimpleName());
        }
    }

    /** 手动切换桌面图标可见性。 */
    private void toggleLauncher() {
        try {
            boolean hidden = launcherHidden();
            getPackageManager().setComponentEnabledSetting(
                    new android.content.ComponentName(this, LAUNCHER_ALIAS),
                    hidden ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                           : android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP);
            Toast.makeText(this, hidden ? "桌面图标已恢复" : "桌面图标已隐藏，可从抖音设置进入",
                    Toast.LENGTH_SHORT).show();
            recreate();
        } catch (Throwable t) {
            Toast.makeText(this, "切换失败：" + t.getClass().getSimpleName(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 按最新心跳值刷新「已激活 / 未激活」和右上角胶囊。 */
    private void applyStatus() {
        if (statusText == null) {
            return;
        }
        boolean active = moduleActive();
        // 心跳只能说明「模块在宿主里跑过」，说明不了「这个宿主版本还支持」。
        // 抖音升级后版本闸门会拦掉注入，但心跳照发，光看心跳会显示成「已激活」，
        // 用户看到功能全没了却被告知已激活，是最容易懵的状态。
        if (active && !hostVersionSupported()) {
            statusText.setText("版本不匹配");
            statusText.setTextColor(YELLOW);
            if (beatInfo != null) {
                beatInfo.setText("抖音 " + hostVersion() + " 暂不支持，请更新模块");
            }
            return;
        }
        statusText.setText(active ? "已激活" : "未激活");
        statusText.setTextColor(active ? TXT : 0xFF8B97A8);
        if (statusPill != null) {
            statusPill.setText(hostInstalled() ? "已安装" : "未安装");
        }
        if (beatInfo != null) {
            beatInfo.setText(lastBeatText());
        }
    }

    /**
     * 心跳来源的那个宿主，版本还在模块支持列表里吗。
     *
     * <p>必须按「心跳里记的包名」去校验，不能把两个宿主都遍历一遍：
     * 手机上同时装了正式版和极速版时，只要其中一个版本受支持就会返回 true，
     * 于是正式版被版本闸门拦掉、界面却还显示「已激活」。
     */
    private boolean hostVersionSupported() {
        String host = null;
        try {
            android.content.SharedPreferences p =
                    getSharedPreferences(com.doudi.module.Config.PREFS, Context.MODE_PRIVATE);
            host = p.getString(com.doudi.module.ConfigProvider.KEY_ALIVE_HOST, null);
        } catch (Throwable ignored) {
        }
        if (host == null || host.isEmpty()) {
            // 没有心跳记录，判断留给 moduleActive()，这里不要误报
            return true;
        }
        try {
            Object info = getPackageManager().getPackageInfo(host, 0);
            long code = reflectLong(info, "longVersionCode");
            if (code <= 0) {
                code = reflectLong(info, "versionCode");
            }
            return code > 0 && com.doudi.module.hook.VersionGate.allowed(host, code);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 编译用的 android stub 里没有这些字段，只能运行时反射。 */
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

    /* ------------------------------------------------------------ 状态卡 */

    private View buildStatusCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, 20));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));

        // 「状态」+ 右侧胶囊
        LinearLayout statusRow = row();
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.addView(text("状态", 12.5f, SUB, false),
                new LinearLayout.LayoutParams(0, WC, 1f));
        TextView pill = text(hostInstalled() ? "已安装" : "未安装", 11.5f, ACCENT, false);
        pill.setBackground(round(ACCENT_BG, 100));
        pill.setPadding(dp(11), dp(5), dp(11), dp(5));
        statusPill = pill;
        statusRow.addView(pill);
        card.addView(statusRow, lp(MP, WC));

        // 主标题 + 右侧圆形按钮
        LinearLayout main = row();
        main.setGravity(Gravity.CENTER_VERTICAL);

        // 左边是「跳动」的电平条：比原来那个扩散圆点更像「正在跑」，也没有律动过头的廉价感。
        main.addView(new StatusOrb(this, ACCENT, ACCENT_BG, 20),
                lp(dp(44), dp(44)));

        final boolean active = moduleActive();
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, dp(8), 0);
        TextView state = text(active ? "已激活" : "未激活", 19f,
                active ? TXT : 0xFF8B97A8, true);
        statusText = state;
        texts.addView(state);
        TextView beat = text(lastBeatText(), 12f, SUB, false);
        beatInfo = beat;
        texts.addView(beat, top(MP, WC, 4));
        main.addView(texts, new LinearLayout.LayoutParams(0, WC, 1f));

        card.addView(main, top(MP, WC, 14));
        card.addView(divider(), top(MP, dp(1), 16));

        LinearLayout cols = row();
        cols.addView(column("模块版本", "v" + moduleVersion(), TXT), weightLp());
        // 「最新版本」这一格显示的是本模块在 GitHub 上的最新发布，不是抖音版本。
        // 初始先占位，checkUpdate() 从 GitHub 拿到 tag 后回填。
        latestValue = text(hostInstalled() ? hostVersion() : "—", 16f, ACCENT, true);
        latestValue.setOnClickListener(v -> openUrl(RELEASES_URL));
        LinearLayout latestCol = new LinearLayout(this);
        latestCol.setOrientation(LinearLayout.VERTICAL);
        latestCol.addView(text("最新版本", 12f, SUB, false));
        latestCol.addView(latestValue, top(MP, WC, 2));
        cols.addView(latestCol, weightLp());
        card.addView(cols, top(MP, WC, 14));
        return card;
    }

    private View column(String label, String value, int valueColor) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(label, 12f, SUB, false));
        col.addView(text(value, 16f, valueColor, true), top(MP, WC, 5));
        return col;
    }

    /* ------------------------------------------------- 勾选校验（君臣关系） */

    /** 勾选校验卡片上的四个宿主格子、右上角胶囊、说明文字。 */
    private LinearLayout[] gateTiles;
    private GateBadge[] gateBadges;
    private TextView[] gateLabels;
    private GradientDrawable[] gateTileBg;
    private TextView gatePill;
    private TextView gateHint;

    /** 已勾选格子的底色 / 描边；未勾选用琥珀色提醒。 */
    private static final int TILE_OK_BG = 0xFF0F2731;
    private static final int TILE_OK_LINE = 0xFF1C4B5B;
    private static final int TILE_MISS_BG = 0xFF2A2214;
    private static final int TILE_MISS_LINE = 0xFF4A3B1C;
    private static final int TILE_MISS_TXT = 0xFFD8DEE8;

    /**
     * 「勾选校验」卡片：抖音 / 抖音极速版 / 抖音精选版 / 红果 四个宿主必须全部勾选，
     * 抖牛入口才会出现。勾选状态由 {@link com.doudi.module.ScopeReader} 从框架的
     * 作用域数据库里读出来。
     */
    private View buildGateCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, 20));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));

        LinearLayout titleRow = row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(text("勾选校验", 13f, SUB, false),
                new LinearLayout.LayoutParams(0, WC, 1f));
        gatePill = text("未读取", 11.5f, YELLOW, false);
        gatePill.setBackground(round(YELLOW_BG, 100));
        gatePill.setPadding(dp(11), dp(5), dp(11), dp(5));
        titleRow.addView(gatePill);
        card.addView(titleRow, lp(MP, WC));

        // 两行两列：每个宿主一个圆角格子，左边圆形勾选徽标、右边宿主名。
        // 一行四个太窄会折行，排成 2×2 每格都放得下全名。
        int n = com.doudi.module.hook.HostGate.REQUIRED.length;
        gateTiles = new LinearLayout[n];
        gateBadges = new GateBadge[n];
        gateLabels = new TextView[n];
        gateTileBg = new GradientDrawable[n];
        LinearLayout hostCol = new LinearLayout(this);
        hostCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout hosts = null;
        for (int i = 0; i < n; i++) {
            if (i % 2 == 0) {
                if (i > 0) {
                    hostCol.addView(gap(dp(8)));
                }
                hosts = row();
                hostCol.addView(hosts, lp(MP, WC));
            }
            LinearLayout tile = row();
            tile.setGravity(Gravity.CENTER_VERTICAL);
            tile.setPadding(dp(10), dp(9), dp(10), dp(9));
            gateTileBg[i] = tileBg(CARD_SOFT, LINE);
            tile.setBackground(gateTileBg[i]);

            GateBadge badge = new GateBadge(this);
            gateBadges[i] = badge;
            tile.addView(badge, new LinearLayout.LayoutParams(dp(20), dp(20)));
            tile.addView(gap(dp(8)));

            TextView label = text(com.doudi.module.hook.HostGate.LABELS[i], 12.5f, SUB, false);
            label.setSingleLine(true);
            gateLabels[i] = label;
            tile.addView(label, new LinearLayout.LayoutParams(0, WC, 1f));

            gateTiles[i] = tile;
            hosts.addView(tile, weightLp());
            if (i % 2 == 0 && i + 1 < n) {
                hosts.addView(gap(dp(8)));
            }
        }
        card.addView(hostCol, top(MP, WC, 12));

        gateHint = text("", 11.5f, SUB, false);
        gateHint.setLineSpacing(dp(3), 1f);
        card.addView(gateHint, top(MP, WC, 12));

        TextView recheck = text("重新检测", 12.5f, ACCENT, true);
        recheck.setGravity(Gravity.CENTER);
        recheck.setBackground(tileBg(0xFF12242D, 0xFF1E4350));
        recheck.setPadding(dp(14), dp(9), dp(14), dp(9));
        recheck.setOnClickListener(v -> {
            Toast.makeText(this, "正在读取勾选状态…", Toast.LENGTH_SHORT).show();
            com.doudi.module.ScopeReader.refreshAsync(this, (ok, detail) ->
                    runOnUiThread(() -> {
                        applyGate();
                        Toast.makeText(this,
                                ok ? "勾选状态已更新" : "读取失败：" + detail,
                                Toast.LENGTH_SHORT).show();
                    }));
        });
        card.addView(recheck, top(MP, WC, 12));
        return card;
    }

    private GradientDrawable tileBg(int fill, int stroke) {
        GradientDrawable d = round(fill, 12);
        d.setStroke(dp(1), stroke);
        return d;
    }

    /** 把最新的勾选状态刷到卡片上。 */
    private void applyGate() {
        if (gateLabels == null || gatePill == null || gateHint == null) {
            return;
        }
        long at = com.doudi.module.hook.HostGate.scopeAt(this);
        int total = com.doudi.module.hook.HostGate.REQUIRED.length;
        int pass = 0;
        boolean douyinOk = false;
        boolean allOk = true;
        for (int i = 0; i < gateLabels.length; i++) {
            String pkg = com.doudi.module.hook.HostGate.REQUIRED[i];
            boolean ok = at > 0 && com.doudi.module.hook.HostGate.checked(this, pkg);
            boolean isDouyin = com.doudi.module.DouDiModule.PKG_DOUYIN.equals(pkg);
            if (ok) {
                pass++;
                if (isDouyin) {
                    douyinOk = true;
                }
            } else {
                allOk = false;
            }
            if (at <= 0) {
                gateBadges[i].setState(GateBadge.UNREAD);
                gateTileBg[i].setColor(CARD_SOFT);
                gateTileBg[i].setStroke(dp(1), LINE);
                gateLabels[i].setTextColor(SUB);
            } else if (ok) {
                gateBadges[i].setState(GateBadge.OK);
                gateTileBg[i].setColor(TILE_OK_BG);
                gateTileBg[i].setStroke(dp(1), TILE_OK_LINE);
                gateLabels[i].setTextColor(TXT);
            } else if (isDouyin) {
                // 抖音是 APK 里固定的唯一作用域，没勾上说明模块还没在框架里启用 / 刚装未重启
                gateBadges[i].setState(GateBadge.MISS);
                gateTileBg[i].setColor(TILE_MISS_BG);
                gateTileBg[i].setStroke(dp(1), TILE_MISS_LINE);
                gateLabels[i].setTextColor(TILE_MISS_TXT);
            } else {
                // 其余 4 个：未捐赠时本来就不显示，用中性样式表示「待解锁」
                gateBadges[i].setState(GateBadge.UNREAD);
                gateTileBg[i].setColor(CARD_SOFT);
                gateTileBg[i].setStroke(dp(1), LINE);
                gateLabels[i].setTextColor(SUB);
            }
        }
        if (at <= 0) {
            gatePill.setText("未读取");
            gatePill.setTextColor(YELLOW);
            gatePill.setBackground(round(YELLOW_BG, 100));
            gateHint.setText("还没读到勾选状态：点下面「重新检测」。"
                    + "勾选状态由框架服务提供，抖牛模块在框架里启用并勾选宿主后即可读取。");
        } else if (allOk) {
            gatePill.setText("已解锁 " + pass + "/" + total);
            gatePill.setTextColor(ACCENT);
            gatePill.setBackground(round(ACCENT_BG, 100));
            gateHint.setText("5 个应用都已由模块固定勾选（用户改不了）。未捐赠时只在抖音显示入口；"
                    + "捐赠开启全部功能后，其余 4 个应用才会显示抖牛入口。");
        } else if (douyinOk) {
            gatePill.setText("已勾选 " + pass + "/" + total);
            gatePill.setTextColor(ACCENT);
            gatePill.setBackground(round(ACCENT_BG, 100));
            gateHint.setText("抖音已启用；其余 4 个应用正常安装后会由模块固定勾选。"
                    + "未捐赠时其他应用不显示入口，捐赠开启全部功能后才开放。");
        } else {
            gatePill.setText("抖音未勾选");
            gatePill.setTextColor(YELLOW);
            gatePill.setBackground(round(YELLOW_BG, 100));
            gateHint.setText("抖音还没进作用域：在 LSPosed 里启用抖牛模块并勾选抖音，"
                    + "然后重启抖音再回到这里点「重新检测」。");
        }
    }

    /** 后台读一遍作用域，读完刷新卡片。 */
    private void refreshGate() {
        com.doudi.module.ScopeReader.refreshAsync(this,
                (ok, detail) -> runOnUiThread(this::applyGate));
    }

    /* ------------------------------------------------------------ 快捷两卡 */

    private View buildQuickRow() {
        LinearLayout row = row();
        row.addView(quickCard(Glyph.NOTE, RED, RED_BG, "打开抖音", "一键启动抖音",
                v -> launchHost()), weightLp());
        row.addView(gap(dp(10)));
        row.addView(quickCard(Glyph.TUNE, BLUE, BLUE_BG, "打开模块设置",
                "打开抖音内的模块设置", v -> openModulePanel()), weightLp());
        return row;
    }

    private View quickCard(int glyph, int color, int glyphBg,
                           String title, String sub, View.OnClickListener click) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(CARD, 16));
        box.setPadding(dp(13), dp(14), dp(13), dp(14));
        box.addView(new GlyphBox(this, glyph, color, glyphBg, 11), lp(dp(30), dp(30)));
        box.addView(text(title, 14f, TXT, true), top(MP, WC, 11));
        box.addView(text(sub, 11f, SUB, false), top(MP, WC, 3));
        box.setOnClickListener(click);
        return box;
    }

    private View sectionTitle(String s) {
        TextView t = text(s, 15f, TXT, true);
        t.setPadding(dp(4), 0, 0, 0);
        return t;
    }

    /* ------------------------------------------------------------ 插件入口卡 */

    /**
     * 「抖音插件入口」：卡片本身就是一张抖音设置页的截图，点一下直达
     * 设置 → 插件 → 抖牛，省掉「我 → 设置 → 往下翻」这一段。
     *
     * <p>截图按比例裁掉上下多余的空白（只留「插件」那一行附近的区域），
     * 裁剪在运行时做，换图只要保持同样的版式比例，不用重新量坐标。
     */
    private View buildEntryCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = round(CARD, 16);
        bg.setStroke(dp(1), LINE);
        box.setBackground(bg);
        box.setClipToOutline(true);

        ImageView pic = new ImageView(this);
        android.graphics.Bitmap shot = cropEntryShot();
        if (shot != null) {
            pic.setImageBitmap(shot);
        } else {
            pic.setBackgroundColor(CARD_SOFT);
        }
        pic.setScaleType(ImageView.ScaleType.FIT_XY);
        box.addView(pic, lp(MP, dp(92)));

        LinearLayout bar = row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(11), dp(14), dp(13));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text("抖音插件入口", 14f, TXT, true));
        texts.addView(text("点开直达 设置 → 插件 → 抖牛", 11f, SUB, false),
                top(MP, WC, 3));
        bar.addView(texts, new LinearLayout.LayoutParams(0, WC, 1f));
        bar.addView(text("\u203a", 18f, SUB, false));
        box.addView(bar);

        box.setOnClickListener(v -> openHostSettings());
        return box;
    }

    /** 从整张设置页截图里裁出「插件」那一行所在的横条。 */
    private android.graphics.Bitmap cropEntryShot() {
        try {
            int id = getResources().getIdentifier("entry_settings", "drawable", getPackageName());
            if (id == 0) {
                return null;
            }
            android.graphics.Bitmap src =
                    android.graphics.BitmapFactory.decodeResource(getResources(), id);
            if (src == null) {
                return null;
            }
            int y = (int) (src.getHeight() * 0.095f);
            int h = (int) (src.getHeight() * 0.145f);
            if (y + h > src.getHeight()) {
                h = src.getHeight() - y;
            }
            return android.graphics.Bitmap.createBitmap(src, 0, y, src.getWidth(), h);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 直接拉起抖音的设置页。
     *
     * <p>设置页的类名随版本改过好几次，这里按版本从新到旧依次试；
     * 全部落空就退化成「只拉起抖音」，让用户自己点进去 —— 不弹报错，
     * 因为对用户来说「打开了抖音」也是能接受的下一步。
     */
    private void openHostSettings() {
        for (String pkg : new String[]{HOST, HOST_LITE}) {
            for (String cls : SETTINGS_ACTIVITIES) {
                try {
                    Intent intent = new Intent();
                    intent.setComponent(new android.content.ComponentName(pkg, cls));
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                    return;
                } catch (Throwable ignored) {
                }
            }
        }
        launchHost();
        Toast.makeText(this, "抖音已打开，去 我 → 设置 → 插件 里点抖牛", Toast.LENGTH_LONG).show();
    }

    /* ------------------------------------------------------------ 牛系列 */

    /** 牛系列五个模块：名称、模块包名、头像资源名。包名为空表示还没上架。 */
    private static final String[][] NIU_SERIES = {
            {"抖牛", "com.doudi.module", "ic_doudi"},
            {"Q牛", "com.qmod.module", "niu_q"},
            {"B牛", "", "niu_b"},
            {"W牛", "io.wx1.mod", "niu_w"},
            {"WB牛", "com.wbn.module", "niu_wb"}
    };

    /**
     * 一排五个模块，用来展示整个系列。
     *
     * <p>这是模块 App 自己的进程，头像直接用本地资源表取（不像宿主里要跨包取），
     * 所以这里不需要 createPackageContext。
     */
    private View buildNiuSeries() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBackground(round(CARD, 20));
        card.setPadding(dp(4), dp(22), dp(4), dp(20));
        for (String[] item : NIU_SERIES) {
            card.addView(niuTile(item[0], item[1], item[2]), weightLp());
        }
        return card;
    }

    private View niuTile(String name, String pkg, String iconName) {
        boolean current = !pkg.isEmpty() && pkg.equals(getPackageName());
        boolean installed = current || (!pkg.isEmpty() && packageInstalled(pkg));

        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);

        // 头像有的白底、有的透明底，统一垫一块白色圆角底板才不会深浅不一
        FrameLayout plate = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(18));
        bg.setStroke(Math.max(1, dp(0.8f)), 0x1FFFFFFF);
        plate.setBackground(bg);

        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int id = getResources().getIdentifier(iconName, "drawable", getPackageName());
        if (id != 0) {
            icon.setImageResource(id);
        }
        // 没装的只压暗图标本身，底板仍保持纯白，五个才一样干净
        icon.setAlpha(installed ? 1.0f : 0.72f);
        plate.addView(icon, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));

        if (current) {
            View dot = new View(this);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(ACCENT);
            dot.setBackground(dotBg);
            FrameLayout.LayoutParams dotLp =
                    new FrameLayout.LayoutParams(dp(9), dp(9));
            dotLp.gravity = Gravity.TOP | Gravity.END;
            dotLp.topMargin = dp(3);
            dotLp.rightMargin = dp(3);
            plate.addView(dot, dotLp);
        }

        tile.addView(plate, lp(dp(60), dp(60)));

        TextView label = text(name, 14f, installed ? TXT : 0xFF8B97A8, current);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        tile.addView(label, top(MP, WC, 10));

        tile.setOnClickListener(v -> openNiu(name, pkg, current, installed));
        return tile;
    }

    private void openNiu(String name, String pkg, boolean current, boolean installed) {
        if (current) {
            Toast.makeText(this, "当前用的就是抖牛 v" + moduleVersion(),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (!installed) {
            Toast.makeText(this, name + " 本机还没安装", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent == null) {
                Toast.makeText(this, "打不开 " + name, Toast.LENGTH_SHORT).show();
                return;
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开 " + name, Toast.LENGTH_SHORT).show();
        }
    }

    private boolean packageInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /* -------------------------------------------------------------- 动作 */

    /**
     * 「打开模块设置」：直接落到宿主里的模块面板。
     *
     * <p>只拉起抖音是不够的 —— 用户还得自己 我 → 设置 → 插件 → 抖牛，等于没定位到模块。
     * 所以先把抖音拉到前台，再发一条只有本模块能发的广播，宿主进程里挂着的
     * {@code PanelCmd} 收到后把面板弹出来。
     */
    private void openModulePanel() {
        if (!hostInstalled()) {
            Toast.makeText(this, "没找到抖音，先装一个", Toast.LENGTH_SHORT).show();
            return;
        }
        launchHost();
        // 抖音冷启动要好几秒，进程没起来时广播会直接丢掉（接收器还没注册），
        // 所以这里持续发一阵子，宿主那边收到第一条就弹，重复的会被它自己去重。
        PANEL_HANDLER.postDelayed(new Runnable() {
            int sent = 0;

            @Override
            public void run() {
                for (String pkg : new String[]{HOST, HOST_LITE}) {
                    try {
                        Intent intent = new Intent(PANEL_ACTION);
                        intent.setPackage(pkg);
                        sendBroadcast(intent);
                    } catch (Throwable ignored) {
                    }
                }
                if (++sent < 8) {
                    PANEL_HANDLER.postDelayed(this, 900L);
                }
            }
        }, 600L);
    }

    private void launchHost() {
        for (String pkg : new String[]{HOST, HOST_LITE}) {
            Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                return;
            }
        }
        Toast.makeText(this, "没找到抖音，先装一个", Toast.LENGTH_SHORT).show();
    }

    /* -------------------------------------------------------------- 数据 */

    /**
     * 模块是否可用。
     *
     * <p>模块 App 读不到 LSPosed 里的勾选状态（那是 LSPosed 自己的数据，不对外暴露），
     * 唯一可靠的信号是「模块在抖音进程里跑过」——抖音进程加载模块时会写一笔心跳时间戳。
     *
     * <p>早期版本按「12 分钟内有过心跳」判定，结果误报很严重：模块 App 被系统冻结时
     * 收不到那次广播，用户明明勾选着、功能也正常，首页却一直显示「未激活」。
     * 心跳本身只代表「跑过」，不代表「现在还在跑」，所以现在只要求跑过至少一次，
     * 并且抖音还装着。真正失效（抖音卸载/模块没装）会由 hostInstalled 兜住。
     */
    private boolean moduleActive() {
        try {
            android.content.SharedPreferences p =
                    getSharedPreferences(com.doudi.module.Config.PREFS, Context.MODE_PRIVATE);
            long at = p.getLong(com.doudi.module.ConfigProvider.KEY_ALIVE_AT, 0L);
            return at > 0 && hostInstalled();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 上次心跳距今的时间，用来把状态说得更明白（不是判定条件）。 */
    /* -------------------------------------------------------------- 更新 */

    /**
     * 从 GitHub Releases 取最新 tag，回填到「最新版本」那一格。
     *
     * <p>为什么不用第三方更新库：只需要一个 GET 请求和一次版本号比较，
     * 引一个库进来反而多几百 KB 混淆后的体积。这里用 HttpURLConnection 直连。
     *
     * <p>失败一律静默：模块的更新检查连不上网是常态（很多人不给抖音联网权限），
     * 不能因为这个弹一堆报错。
     */
    private void checkUpdate() {
        if (latestValue == null) {
            return;
        }
        Thread thread = new Thread(() -> {
            String tag = null;
            java.net.HttpURLConnection conn = null;
            try {
                conn = (java.net.HttpURLConnection) new java.net.URL(API_LATEST).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                // GitHub API 要求带 User-Agent，否则直接 403
                conn.setRequestProperty("User-Agent", "DouNiu-Module/" + moduleVersion());
                if (conn.getResponseCode() == 200) {
                    java.io.BufferedReader reader = new java.io.BufferedReader(
                            new java.io.InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                    reader.close();
                    org.json.JSONObject json = new org.json.JSONObject(sb.toString());
                    tag = json.optString("tag_name", null);
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
            final String result = tag;
            if (result == null || result.isEmpty()) {
                return;
            }
            runOnUiThread(() -> applyUpdate(result));
        }, "douniu-update");
        thread.setDaemon(true);
        thread.start();
    }

    private void applyUpdate(String tag) {
        // 存一份给抖音里的面板用：面板右上角那个版本胶囊也靠它决定要不要变黄
        com.doudi.module.Config.putLatestVersion(tag);
        if (latestValue == null) {
            return;
        }
        latestValue.setText(tag);
        boolean newer = compareVersion(tag, "v" + moduleVersion()) > 0;
        latestValue.setTextColor(newer ? YELLOW : ACCENT);
        if (newer) {
            Toast.makeText(this, "有新版本 " + tag + "，点「最新版本」去下载", Toast.LENGTH_LONG).show();
            if (beatInfo != null) {
                beatInfo.setText("发现新版本 " + tag + "，点上方下载");
            }
        }
    }

    /** 比较 "v1.39.1" 这种版本号，a>b 返回正数。 */
    private static int compareVersion(String a, String b) {
        int[] x = parseVersion(a);
        int[] y = parseVersion(b);
        for (int i = 0; i < 3; i++) {
            if (x[i] != y[i]) {
                return x[i] - y[i];
            }
        }
        return 0;
    }

    private static int[] parseVersion(String s) {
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

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (Throwable ignored) {
        }
    }

    private String lastBeatText() {
        return "v" + moduleVersion() + " (" + moduleCode() + ")";
    }

    /**
     * 更新检查的仓库地址。换仓库只改这一行。
     *
     * <p>模块会请求 {@code api.github.com/repos/{REPO}/releases/latest} 取 tag_name，
     * 和本地 versionName 比较后回填到「最新版本」那一格。
     */
    private static final String REPO = "huangJUN6666/douniu";
    private static final String RELEASES_URL = "https://github.com/" + REPO + "/releases";
    private static final String API_LATEST =
            "https://api.github.com/repos/" + REPO + "/releases/latest";

    /** 「最新版本」那一格的值，检查完成后回填。 */
    private TextView latestValue;

    /**
     * 桌面入口的 activity-alias 全名。
     *
     * <p>桌面图标挂在这个 alias 上，不是挂在 ConfigActivity 上。
     * 禁用它只影响桌面图标，Activity 仍可被显式启动（抖音里的入口照常用）。
     */
    private static final String LAUNCHER_ALIAS = "com.doudi.module.Launcher";

    private String moduleVersion() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private String moduleCode() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return String.valueOf(pi.getLongVersionCode());
        } catch (Throwable t) {
            return "?";
        }
    }

    private boolean hostInstalled() {
        try {
            getPackageManager().getPackageInfo(HOST, 0);
            return true;
        } catch (Throwable t) {
            try {
                getPackageManager().getPackageInfo(HOST_LITE, 0);
                return true;
            } catch (Throwable t2) {
                return false;
            }
        }
    }

    private String hostVersion() {
        for (String pkg : new String[]{HOST, HOST_LITE}) {
            try {
                PackageInfo pi = getPackageManager().getPackageInfo(pkg, 0);
                if (pi.versionName != null) {
                    return pi.versionName;
                }
            } catch (Throwable ignored) {
            }
        }
        return "—";
    }

    /* ------------------------------------------------------------ 基础件 */

    private void paintSystemBars() {
        try {
            getWindow().setStatusBarColor(BG);
            getWindow().setNavigationBarColor(BG);
            // 主题是 Light，默认会画深色状态栏图标；深色底上要改回浅色图标
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } catch (Throwable ignored) {
        }
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(28);
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        return v;
    }

    private View gap(int widthPx) {
        View v = new View(this);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(widthPx, 1);
        v.setLayoutParams(p);
        return v;
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout.LayoutParams top(int w, int h, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(topDp);
        return p;
    }

    private LinearLayout.LayoutParams weightLp() {
        return new LinearLayout.LayoutParams(0, WC, 1f);
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    /* -------------------------------------------------------------- 关于 */

    /** 官方交流群（Telegram 邀请链接）。 */
    private static final String TG_GROUP_URL = "https://t.me/+EkK13WzMKqA2NDE5";

    /** 二群（QQ 群，qm.qq.com 的加群链接，手机上会唤起 QQ）。 */
    private static final String QQ_GROUP_URL = "https://qm.qq.com/q/X93NhkXwgo";

    /**
     * 「关于」里的一行卡片：左边标题，右边蓝色动作文字。
     *
     * <p>监听挂在整张卡上，子控件不设 clickable —— 否则触摸会被 TextView 吃掉。
     */
    private View linkRow(String title, String action, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, 20));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));

        LinearLayout r = row();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(text(title, 15f, TXT, true), new LinearLayout.LayoutParams(0, WC, 1f));
        r.addView(text(action, 12.5f, ACCENT, false));
        card.addView(r, lp(MP, WC));

        card.setClickable(true);
        card.setOnClickListener(click);
        return card;
    }

    private void openGroup() {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse(TG_GROUP_URL));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable t) {
            // 一个能处理 https 的 App 都没有时，至少把链接摆出来让人手动复制
            Toast.makeText(this, "打不开链接：" + TG_GROUP_URL, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 打开 QQ 加群链接。
     *
     * <p>先直接交给系统分发：装了 QQ 会唤起 QQ，没装就落浏览器。
     * 系统一个都接不住时再走选择器，最后才提示链接。
     */
    private void openQqGroup() {
        Intent base = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(QQ_GROUP_URL));
        base.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(base);
            return;
        } catch (Throwable first) {
            Toast.makeText(this, "直接打开失败，尝试选择器", Toast.LENGTH_SHORT).show();
        }
        try {
            Intent chooser = Intent.createChooser(base, "打开 QQ 群");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(chooser);
        } catch (Throwable second) {
            Toast.makeText(this, "打不开链接：" + QQ_GROUP_URL, Toast.LENGTH_LONG).show();
        }
    }

    /** 赞赏码大图：二维码小图扫不动，点开铺到 268dp 才够扫。 */
    private void showReward() {
        int id = getResources().getIdentifier("reward_qr", "drawable", getPackageName());
        if (id == 0) {
            Toast.makeText(this, "赞赏码资源缺失", Toast.LENGTH_SHORT).show();
            return;
        }
        final android.app.Dialog dialog =
                new android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);

        FrameLayout mask = new FrameLayout(this);
        mask.setBackgroundColor(0xE6000000);
        mask.setOnClickListener(v -> dialog.dismiss());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setBackground(round(0xFFFFFFFF, 22));
        box.setPadding(dp(18), dp(18), dp(18), dp(16));

        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        img.setImageResource(id);
        box.addView(img, lp(dp(268), dp(268)));

        TextView tip = text("微信扫码 · 感谢支持", 13f, 0xFF8A8F99, false);
        box.addView(tip, top(MP, WC, 8));

        // 白卡自己吃掉点击，避免点到码上把弹窗关了
        box.setClickable(true);
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(WC, WC);
        boxLp.gravity = Gravity.CENTER;
        mask.addView(box, boxLp);

        dialog.setContentView(mask);
        dialog.show();
    }

    /* -------------------------------------------------------------- 图标 */

    /**
     * 圆角方块 + 居中图标。用代码画，省掉一堆 drawable 资源，
     * 也不会因为系统主题（浅色/深色）改色。
     */
    private static final class GlyphBox extends View {

        private final int glyph;
        private final int color;
        private final int bgColor;
        private final float radiusDp;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private float density;

        GlyphBox(Context ctx, int glyph, int color, int bgColor, float radiusDp) {
            super(ctx);
            this.glyph = glyph;
            this.color = color;
            this.bgColor = bgColor;
            this.radiusDp = radiusDp;
            this.density = ctx.getResources().getDisplayMetrics().density;
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(color);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            // 底：圆角方块
            fill.setColor(bgColor);
            canvas.drawRoundRect(0, 0, w, h, radiusDp * density, radiusDp * density, fill);
            fill.setColor(color);

            // 图标按 24 网格画，缩放到当前尺寸的 62%
            float s = Math.min(w, h) * 0.62f / 24f;
            canvas.save();
            canvas.translate((w - 24 * s) / 2f, (h - 24 * s) / 2f);
            canvas.scale(s, s);
            drawGlyph(canvas);
            canvas.restore();
        }

        private void drawGlyph(Canvas c) {
            path.reset();
            switch (glyph) {
                case Glyph.CHECK:
                    stroke.setStrokeWidth(2.6f);
                    path.moveTo(5f, 12.5f);
                    path.lineTo(10f, 17.5f);
                    path.lineTo(19f, 6.5f);
                    c.drawPath(path, stroke);
                    break;
                case Glyph.OUT:
                    stroke.setStrokeWidth(2.3f);
                    path.moveTo(9f, 15f);
                    path.lineTo(19f, 5f);
                    path.moveTo(13.5f, 5f);
                    path.lineTo(19f, 5f);
                    path.lineTo(19f, 10.5f);
                    c.drawPath(path, stroke);
                    break;
                case Glyph.BOLT:
                    path.moveTo(13.5f, 2.5f);
                    path.lineTo(6f, 13.5f);
                    path.lineTo(11f, 13.5f);
                    path.lineTo(10f, 21.5f);
                    path.lineTo(18f, 10.5f);
                    path.lineTo(13f, 10.5f);
                    path.close();
                    c.drawPath(path, fill);
                    break;
                case Glyph.GRID:
                    c.drawRoundRect(4f, 4f, 10.5f, 10.5f, 1.6f, 1.6f, fill);
                    c.drawRoundRect(13.5f, 4f, 20f, 10.5f, 1.6f, 1.6f, fill);
                    c.drawRoundRect(4f, 13.5f, 10.5f, 20f, 1.6f, 1.6f, fill);
                    c.drawRoundRect(13.5f, 13.5f, 20f, 20f, 1.6f, 1.6f, fill);
                    break;
                case Glyph.NOTE: {
                    // 音符：抖音的视觉锚点，用来表达「启动抖音」比闪电贴题
                    stroke.setStrokeWidth(2.1f);
                    c.drawCircle(9f, 17.5f, 3.4f, fill);
                    c.drawLine(12.4f, 17.5f, 12.4f, 5.6f, stroke);
                    path.reset();
                    path.moveTo(12.4f, 5.6f);
                    path.quadTo(16.6f, 4.4f, 19f, 7.8f);
                    c.drawPath(path, stroke);
                    break;
                }
                case Glyph.TUNE: {
                    // 三条轨道 + 错位的滑块：比九宫格更像「设置」，也不会和系统图标撞脸
                    stroke.setStrokeWidth(1.9f);
                    float[] ys = {7f, 12f, 17f};
                    float[] ks = {15.5f, 8.5f, 17.5f};
                    for (int i = 0; i < 3; i++) {
                        float y = ys[i];
                        float kx = ks[i];
                        path.reset();
                        path.moveTo(4f, y);
                        path.lineTo(kx - 3.4f, y);
                        path.moveTo(kx + 3.4f, y);
                        path.lineTo(20f, y);
                        c.drawPath(path, stroke);
                        c.drawCircle(kx, y, 2.1f, fill);
                    }
                    break;
                }
                case Glyph.DIAMOND:
                    stroke.setStrokeWidth(2.2f);
                    path.moveTo(12f, 3f);
                    path.lineTo(21f, 12f);
                    path.lineTo(12f, 21f);
                    path.lineTo(3f, 12f);
                    path.close();
                    c.drawPath(path, stroke);
                    break;
                case Glyph.INFO:
                default:
                    stroke.setStrokeWidth(2f);
                    c.drawCircle(12f, 12f, 8.5f, stroke);
                    c.drawCircle(12f, 8f, 1.4f, fill);
                    stroke.setStrokeWidth(2.2f);
                    c.drawLine(12f, 11.5f, 12f, 17f, stroke);
                    break;
            }
        }
    }

    /**
     * 状态图标：圆角方块底 + 四根跳动的电平条。
     *
     * <p>最早是静态对勾（「做完了」的语义），后来换成中心呼吸点加扩散环 ——
     * 但在这一堆深色卡片里，那个点看着像「加载中」，扩散环动起来也偏廉价。
     * 现在改成电平条：每根柱子按自己的相位上下浮动，读起来就是「模块在宿主里跑着」，
     * 静态截图也好看。
     */
    private static final class StatusOrb extends View {

        private final int barColor;
        private final int bgColor;
        private final float radiusDp;
        private final float density;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.animation.ValueAnimator animator;
        private float phase;

        StatusOrb(Context ctx, int barColor, int bgColor, float radiusDp) {
            super(ctx);
            this.barColor = barColor;
            this.bgColor = bgColor;
            this.radiusDp = radiusDp;
            this.density = ctx.getResources().getDisplayMetrics().density;

            animator = android.animation.ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(1600);
            animator.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            animator.setInterpolator(new android.view.animation.LinearInterpolator());
            animator.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                invalidate();
            });
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (!animator.isStarted()) {
                animator.start();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            // 页面退到后台就别再跑了，省电
            animator.cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(bgColor);
            paint.setAlpha(255);
            canvas.drawRoundRect(0, 0, w, h, radiusDp * density, radiusDp * density, paint);

            float s = Math.min(w, h) * 0.62f / 24f;
            canvas.save();
            canvas.translate((w - 24 * s) / 2f, (h - 24 * s) / 2f);
            canvas.scale(s, s);

            // 底光：很浅的一团，让方块不至于死板
            paint.setColor(barColor);
            paint.setAlpha(24);
            canvas.drawCircle(12f, 12f, 9.6f, paint);

            // 四根电平条：中间两根幅度大，外侧两根收着，看起来有层次
            paint.setColor(barColor);
            paint.setAlpha(255);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.6f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float[] xs = {5.4f, 9.8f, 14.2f, 18.6f};
            float[] amps = {3.2f, 5.4f, 5.4f, 3.2f};
            for (int i = 0; i < 4; i++) {
                float wave = (float) Math.sin((phase + i * 0.18f) * Math.PI * 2);
                float half = 2.6f + amps[i] * (0.5f + 0.5f * wave);
                canvas.drawLine(xs[i], 12f - half, xs[i], 12f + half, paint);
            }

            canvas.restore();
        }
    }

    /**
     * 勾选徽标：圆形底 + 对勾。三种状态 —— 未读取（灰圈）、已勾选（青底对勾）、
     * 未勾选（琥珀圈叉）。按 24 网格画，缩放到 View 尺寸。
     */
    private static final class GateBadge extends View {

        static final int UNREAD = 0;
        static final int OK = 1;
        static final int MISS = 2;

        private int state = UNREAD;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        GateBadge(Context ctx) {
            super(ctx);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
        }

        void setState(int s) {
            if (state != s) {
                state = s;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float s = Math.min(w, h) / 24f;
            c.save();
            c.translate((w - 24 * s) / 2f, (h - 24 * s) / 2f);
            c.scale(s, s);
            if (state == OK) {
                fill.setColor(ACCENT);
                c.drawCircle(12f, 12f, 11f, fill);
                stroke.setColor(BG);
                stroke.setStrokeWidth(2.8f);
                path.reset();
                path.moveTo(6.8f, 12.4f);
                path.lineTo(10.6f, 16.2f);
                path.lineTo(17.2f, 8.6f);
                c.drawPath(path, stroke);
            } else if (state == MISS) {
                fill.setColor(YELLOW_BG);
                c.drawCircle(12f, 12f, 10.2f, fill);
                stroke.setColor(YELLOW);
                stroke.setStrokeWidth(2.2f);
                path.reset();
                path.moveTo(8.6f, 8.6f);
                path.lineTo(15.4f, 15.4f);
                path.moveTo(15.4f, 8.6f);
                path.lineTo(8.6f, 15.4f);
                c.drawPath(path, stroke);
            } else {
                stroke.setColor(0xFF39434F);
                stroke.setStrokeWidth(2f);
                c.drawCircle(12f, 12f, 10.2f, stroke);
                fill.setColor(0xFF39434F);
                c.drawCircle(12f, 12f, 3f, fill);
            }
            c.restore();
        }
    }

    /** 图标类型。 */
    private static final class Glyph {
        static final int CHECK = 1;
        static final int OUT = 2;
        static final int BOLT = 3;
        static final int GRID = 4;
        static final int DIAMOND = 5;
        static final int INFO = 6;
        static final int TUNE = 7;
        static final int NOTE = 8;

        private Glyph() {
        }
    }
}
