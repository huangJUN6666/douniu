package com.doudi.module.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.doudi.module.BuildConfig;
import com.doudi.module.vpn.DouDiVpnService;
import com.doudi.module.vpn.EgressChecker;
import com.doudi.module.vpn.NodeImporter;
import com.doudi.module.vpn.NodeLatencyTester;
import com.doudi.module.vpn.VpnNode;
import com.doudi.module.vpn.VpnProfile;
import com.doudi.module.vpn.VpnState;
import com.doudi.module.vpn.VpnStore;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 「IP 属地定位」设置页（跑在模块 App 进程）。
 *
 * <p>面板里点这一项会跳到这里，因为 VPN 授权弹窗和 VpnService 都必须由模块 App 自己发起。
 * 流程：选目标省份 → 选/添加该省节点 → 连接 → 出口自检显示当前 IP 与归属地 → 去发一条新视频/评论。
 */
public final class VpnActivity extends Activity {

    private static final int REQ_VPN = 1001;
    private static final int REQ_NOTIF = 1002;
    private static final int REQ_SCAN = 1003;
    private static final int REQ_FILE = 1004;
    private static final int REQ_CAM_SCAN = 1005;

    private static final int BG = 0xFF0B0E12;
    private static final int CARD = 0xFF13181F;
    private static final int CARD_SOFT = 0xFF1B212B;
    private static final int LINE = 0xFF232B36;
    private static final int TXT = 0xFFF3F6FA;
    private static final int SUB = 0xFF7B8798;
    private static final int ACCENT = 0xFF35C6F0;
    private static final int ACCENT_BG = 0xFF10323D;
    private static final int GREEN = 0xFF3DDC84;
    private static final int RED = 0xFFFF5A5F;
    private static final int YELLOW = 0xFFFFC53D;

    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout content;
    private TextView statusText;
    private TextView egressText;
    private TextView errorText;
    private TextView connectBtn;
    private TextView nodeSummary;
    private boolean latencyRunning;
    private int latencyDone;
    private int latencyTotal;
    private TextView speedBtn;
    /** 当前打开的配置 id；null 表示停在「配置」列表页，非 null 表示在节点页。 */
    private String openProfileId;
    private TextView titleText;
    private TextView floatBtn;
    private final Map<String, String> testResult = new HashMap<>();
    private final Map<String, Boolean> testPass = new HashMap<>();
    /** 每个节点的测速结果（毫秒）：>=0 延迟，NodeLatencyTester.FAILED 超时，TESTING 测速中；进程存活期间保留。 */
    private static final Map<String, Integer> LATENCY = new ConcurrentHashMap<>();
    /** 当前界面上每行的延迟标签，测速完成时就地刷新，不用整页重建。 */
    private final Map<String, TextView> latencyBadges = new HashMap<>();
    /** 未捐赠拦截：只显示说明页，不构建节点列表，也不允许连接。 */
    private boolean gated;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshDynamic();
            main.postDelayed(this, 700L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getIntent() != null) {
            String hp = getIntent().getStringExtra("host_pkg");
            if (hp != null && !hp.isEmpty()) {
                VpnStore.setHostPkg(this, hp);
            }
        }
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(buildRoot());
        if (!com.doudi.module.vip.VipManager.isVipInApp(this)) {
            gated = true;
            showDonateGate();
            return;
        }
        rebuild();
        askNotificationPermission();
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (gated || !com.doudi.module.vip.VipManager.isVipInApp(this)) {
            if (!gated) {
                gated = true;
                try {
                    Intent stop = new Intent(this, DouDiVpnService.class)
                            .setAction(DouDiVpnService.ACTION_DISCONNECT);
                    startService(stop);
                } catch (Throwable ignored) {
                }
                showDonateGate();
            }
            main.removeCallbacks(ticker);
            return;
        }
        main.post(ticker);
        refreshDynamic();
    }

    /** 未捐赠（不是已捐赠状态）时的拦截页：只能看到提示，没有节点与连接入口。 */
    private void showDonateGate() {
        if (content == null) {
            return;
        }
        content.removeAllViews();
        if (titleText != null) {
            titleText.setText("IP 属地定位");
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(24), dp(70), dp(24), dp(24));
        TextView icon = new TextView(this);
        icon.setText("\uD83D\uDD12");
        icon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        box.addView(icon);
        TextView title = new TextView(this);
        title.setText("IP 属地定位");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTextColor(TXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(12), 0, dp(8));
        box.addView(title);
        TextView desc = new TextView(this);
        desc.setText("未捐赠用户不能使用 IP 属地定位。\n请到抖音「抖牛」面板完成捐赠，开启全部功能后再使用。");
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        desc.setTextColor(SUB);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(dp(4), 1f);
        box.addView(desc);
        TextView back = new TextView(this);
        back.setText("返回");
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        back.setTextColor(0xFF0B0E12);
        back.setTypeface(Typeface.DEFAULT_BOLD);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(36), dp(12), dp(36), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ACCENT);
        bg.setCornerRadius(dp(22));
        back.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(28);
        back.setLayoutParams(lp);
        back.setOnClickListener(v -> finish());
        box.addView(back);
        content.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    @Override
    protected void onPause() {
        super.onPause();
        main.removeCallbacks(ticker);
    }

    // ---------------- 页面骨架 ----------------

    private View buildRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(12), dp(14), dp(16), dp(10));
        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        back.setTextColor(TXT);
        back.setPadding(dp(8), 0, dp(8), 0);
        back.setOnClickListener(v -> onBackPressed());
        top.addView(back);
        titleText = new TextView(this);
        titleText.setText("配置");
        titleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        titleText.setTextColor(TXT);
        titleText.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(titleText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView refresh = new TextView(this);
        refresh.setText("刷新");
        refresh.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        refresh.setTextColor(ACCENT);
        refresh.setPadding(dp(10), dp(6), dp(4), dp(6));
        refresh.setOnClickListener(v -> {
            rebuild();
            toast("已刷新");
        });
        top.addView(refresh);
        root.addView(top);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(2), dp(14), dp(96));
        sv.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 参考 FlClash 代理页排版：外层 FrameLayout，右下角悬浮「延迟测速」胶囊按钮
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(BG);
        wrap.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        floatBtn = new TextView(this);
        floatBtn.setText("延迟测速");
        floatBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        floatBtn.setTypeface(Typeface.DEFAULT_BOLD);
        floatBtn.setTextColor(0xFF2B1B22);
        floatBtn.setGravity(Gravity.CENTER);
        floatBtn.setPadding(dp(20), dp(12), dp(20), dp(12));
        GradientDrawable fbg = new GradientDrawable();
        fbg.setColor(0xFFF3D3E0);
        fbg.setCornerRadius(dp(24));
        floatBtn.setBackground(fbg);
        floatBtn.setElevation(dp(6));
        floatBtn.setOnClickListener(v -> {
            if (!latencyRunning) {
                measureAll(currentShownNodes());
            }
        });
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        flp.rightMargin = dp(16);
        flp.bottomMargin = dp(20);
        wrap.addView(floatBtn, flp);
        speedBtn = floatBtn;
        return wrap;
    }

    private void rebuild() {
        if (content == null) {
            return;
        }
        content.removeAllViews();
        latencyBadges.clear();
        statusText = null;
        egressText = null;
        errorText = null;
        connectBtn = null;
        nodeSummary = null;

        if (openProfileId == null) {
            buildConfigPage();
            return;
        }
        buildNodePage();
    }

    private void buildNodePage() {
        VpnProfile profile = VpnStore.findProfile(this, openProfileId);
        if (profile == null) {
            openProfileId = null;
            buildConfigPage();
            return;
        }
        if (titleText != null) {
            titleText.setText(profile.name == null || profile.name.isEmpty() ? "节点" : profile.name);
        }
        if (floatBtn != null) {
            floatBtn.setText(latencyRunning ? ("延迟测速 " + latencyDone + "/" + latencyTotal) : "延迟测速");
            floatBtn.setAlpha(latencyRunning ? 0.6f : 1f);
            floatBtn.setOnClickListener(v -> {
                if (!latencyRunning) {
                    measureAll(currentShownNodes());
                }
            });
        }
        if (BuildConfig.HOST_ONLY) {
            addInfoCard();
        }
        addNodeCard();
        addConnectCard();
        addFooter();
        refreshDynamic();
    }

    @Override
    public void onBackPressed() {
        if (openProfileId != null) {
            openProfileId = null;
            rebuild();
            return;
        }
        super.onBackPressed();
    }

    // ---------------- 配置页（多订阅配置） ----------------

    private void buildConfigPage() {
        if (titleText != null) {
            titleText.setText("配置");
        }
        if (floatBtn != null) {
            floatBtn.setText("+ 添加配置");
            floatBtn.setAlpha(1f);
            floatBtn.setOnClickListener(v -> showAddProfileDialog());
        }
        List<VpnProfile> profiles = VpnStore.profiles(this);
        String activeId = VpnStore.activeProfileId(this);
        for (final VpnProfile p : profiles) {
            content.addView(profileCard(p, p.id.equals(activeId)));
        }
        if (profiles.isEmpty()) {
            TextView empty = text("还没有配置，点右下角「+ 添加配置」添加订阅链接。", 13f, SUB);
            empty.setPadding(0, dp(14), 0, 0);
            content.addView(empty);
        }
    }

    /** 配置卡片（参考 FlClash 配置页）：名称 / 节点数与更新时间 / 订阅链接，右侧 ⋮ 菜单，点击进入节点页。 */
    private View profileCard(final VpnProfile p, boolean active) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(16), dp(14), dp(8), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? 0xFF2A2228 : CARD);
        bg.setCornerRadius(dp(14));
        bg.setStroke(Math.max(1, dp(active ? 1.4f : 0.8f)), active ? 0xFFE8C9D6 : LINE);
        card.setBackground(bg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);
        card.setLayoutParams(clp);
        card.setOnClickListener(v -> openProfile(p.id));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(p.name == null || p.name.isEmpty() ? "未命名配置" : p.name, 16f, TXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        String sub = p.nodes.size() + " 个节点 · " + relativeTime(p.updatedAt);
        TextView subTv = text(sub, 12f, SUB);
        subTv.setPadding(0, dp(5), 0, 0);
        col.addView(subTv);
        if (p.url != null && !p.url.isEmpty()) {
            TextView urlTv = text(p.url, 11f, 0xFF4E5866);
            urlTv.setMaxLines(1);
            urlTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            urlTv.setPadding(0, dp(3), 0, 0);
            col.addView(urlTv);
        }
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView more = text("⋮", 22f, SUB);
        more.setPadding(dp(12), dp(6), dp(12), dp(6));
        more.setOnClickListener(v -> showProfileMenu(p));
        card.addView(more);
        return card;
    }

    private void openProfile(String id) {
        VpnStore.setActiveProfile(this, id);
        openProfileId = id;
        rebuild();
    }

    private void showProfileMenu(final VpnProfile p) {
        final String[] items;
        if (p.url != null && !p.url.isEmpty()) {
            items = new String[]{"重命名", "更新订阅", "删除配置"};
        } else {
            items = new String[]{"重命名", "删除配置"};
        }
        new AlertDialog.Builder(this)
                .setTitle(p.name == null || p.name.isEmpty() ? "配置" : p.name)
                .setItems(items, (d, which) -> {
                    String label = items[which];
                    if ("重命名".equals(label)) {
                        showRenameProfileDialog(p);
                    } else if ("更新订阅".equals(label)) {
                        refreshProfileSubscription(p);
                    } else if ("删除配置".equals(label)) {
                        confirmDeleteProfile(p);
                    }
                }).show();
    }

    private void showRenameProfileDialog(final VpnProfile p) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(CARD, 1));
        box.setPadding(dp(18), dp(16), dp(18), dp(14));
        TextView title = text("重命名配置", 17f, TXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        box.addView(label("配置名称"));
        final EditText input = field("如：阿伟云", p.name);
        box.addView(input);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(14), 0, 0);
        TextView cancel = smallButton("取消", SUB, CARD_SOFT);
        cancel.setOnClickListener(v -> d.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ok = smallButton("保存", 0xFF04222B, ACCENT);
        ok.setOnClickListener(v -> {
            String n = input.getText().toString().trim();
            if (n.isEmpty()) {
                toast("名称不能为空");
                return;
            }
            VpnStore.renameProfile(this, p.id, n);
            d.dismiss();
            rebuild();
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        olp.leftMargin = dp(8);
        actions.addView(ok, olp);
        box.addView(actions);
        d.setContentView(box);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        if (d.getWindow() != null) {
            d.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void confirmDeleteProfile(final VpnProfile p) {
        new AlertDialog.Builder(this)
                .setTitle("删除配置")
                .setMessage("确定删除「" + (p.name == null || p.name.isEmpty() ? "未命名配置" : p.name) + "」？该配置下的 " + p.nodes.size() + " 个节点会一起删除。")
                .setPositiveButton("删除", (d, w) -> {
                    if (openProfileId != null && openProfileId.equals(p.id)) {
                        openProfileId = null;
                    }
                    VpnStore.deleteProfile(this, p.id);
                    rebuild();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void refreshProfileSubscription(final VpnProfile p) {
        if (p.url == null || p.url.isEmpty()) {
            return;
        }
        toast("正在更新订阅…");
        NodeImporter.parseFromUrl(this, p.url, (nodes, message) -> {
            if (isFinishing()) {
                return;
            }
            if (nodes == null || nodes.isEmpty()) {
                toast(message == null || message.isEmpty() ? "更新失败" : message);
                return;
            }
            VpnStore.updateProfileNodes(this, p.id, nodes);
            toast("已更新：" + nodes.size() + " 个节点");
            rebuild();
        });
    }

    private void showAddProfileDialog() {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(CARD, 1));
        box.setPadding(dp(18), dp(16), dp(18), dp(14));

        TextView title = text("添加配置", 17f, TXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        TextView sub = text("填订阅链接（支持 Clash YAML / Base64 / 节点链接列表），也可以直接粘贴节点文本。", 12f, SUB);
        sub.setPadding(0, dp(4), 0, dp(10));
        box.addView(sub);

        box.addView(label("配置名称（留空用订阅域名）"));
        final EditText name = field("如：阿伟云", "");
        box.addView(name);

        box.addView(label("订阅链接 / 节点文本"));
        final EditText input = field("https://example.com/subscribe?token=...", "");
        input.setSingleLine(false);
        input.setMinLines(2);
        input.setMaxLines(4);
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                String c = cs == null ? "" : cs.toString().trim();
                if (c.startsWith("http://") || c.startsWith("https://")) {
                    input.setText(c);
                }
            }
        } catch (Throwable ignored) {
        }
        box.addView(input);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(14), 0, 0);
        TextView cancel = smallButton("取消", SUB, CARD_SOFT);
        cancel.setOnClickListener(v -> d.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ok = smallButton("添加", 0xFF04222B, ACCENT);
        ok.setOnClickListener(v -> {
            String txt = input.getText().toString().trim();
            if (txt.isEmpty()) {
                toast("请填写订阅链接或节点文本");
                return;
            }
            String nm = name.getText().toString().trim();
            if (nm.isEmpty()) {
                nm = defaultProfileName(txt);
            }
            d.dismiss();
            addProfileFromText(nm, txt);
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        olp.leftMargin = dp(8);
        actions.addView(ok, olp);
        box.addView(actions);

        d.setContentView(box);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        if (d.getWindow() != null) {
            d.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private static String defaultProfileName(String txt) {
        String t = txt.trim();
        if (t.startsWith("http://") || t.startsWith("https://")) {
            try {
                java.net.URI u = java.net.URI.create(t);
                String h = u.getHost();
                if (h != null && !h.isEmpty()) {
                    return h.startsWith("www.") ? h.substring(4) : h;
                }
            } catch (Throwable ignored) {
            }
            return "订阅配置";
        }
        return "节点配置";
    }

    private void addProfileFromText(final String name, final String txt) {
        final boolean isUrl = txt.startsWith("http://") || txt.startsWith("https://");
        toast(isUrl ? "正在下载订阅…" : "正在解析配置…");
        NodeImporter.ParseCallback cb = (nodes, message) -> {
            if (isFinishing()) {
                return;
            }
            if (nodes == null || nodes.isEmpty()) {
                toast(message == null || message.isEmpty() ? "解析失败" : message);
                return;
            }
            VpnProfile p = VpnStore.createProfile(this, name, isUrl ? txt : "", nodes);
            openProfileId = p.id;
            toast("已添加配置：" + p.name + "（" + nodes.size() + " 个节点）");
            rebuild();
        };
        if (isUrl) {
            NodeImporter.parseFromUrl(this, txt, cb);
        } else {
            NodeImporter.parseFromText(this, txt, cb);
        }
    }

    private static String relativeTime(long ts) {
        if (ts <= 0) {
            return "未知时间";
        }
        long diff = System.currentTimeMillis() - ts;
        if (diff < 0) {
            diff = 0;
        }
        long min = diff / 60000L;
        if (min < 1) {
            return "刚刚";
        }
        if (min < 60) {
            return min + " 分钟前";
        }
        long hour = min / 60;
        if (hour < 24) {
            return hour + " 小时前";
        }
        long day = hour / 24;
        if (day < 30) {
            return day + " 天前";
        }
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA);
        return f.format(new java.util.Date(ts));
    }

    private void addInfoCard() {
        LinearLayout c = card();
        TextView warn = text("当前是免 root 内嵌版（宿主内运行），系统不允许它单独建 VPN，请使用独立安装的模块 App 版本。", 13f, YELLOW);
        c.addView(warn);
        content.addView(c);
    }

    private void addProvinceCard() {
        LinearLayout c = card();
        c.addView(sectionTitle("目标省份"));
        String cur = VpnStore.province(this);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(chip("全部", cur.isEmpty(), v -> {
            VpnStore.setProvince(this, "");
            rebuild();
        }));
        // 境外节点单独一个分类：预置的国外免费节点 province 统一写「境外」，
        // 这样选具体省份时只看到国内节点，选「境外」时只看到国外节点。
        row.addView(chip("境外", "境外".equals(cur), v -> {
            VpnStore.setProvince(this, "境外");
            rebuild();
        }));
        for (String p : VpnStore.PROVINCES) {
            row.addView(chip(p, p.equals(cur), v -> {
                VpnStore.setProvince(this, p);
                rebuild();
            }));
        }
        hs.addView(row);
        c.addView(hs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(c);
    }

    private List<VpnNode> currentShownNodes() {
        return new ArrayList<>(VpnStore.nodes(this));
    }

    private void addNodeCard() {
        LinearLayout c = card();
        String province = "";
        List<VpnNode> shown = currentShownNodes();
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(sectionTitle("节点列表"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        nodeSummary = text("", 12f, SUB);
        titleRow.addView(nodeSummary);
        c.addView(titleRow);
        nodeSummary.setText((province.isEmpty() ? "全部" : province) + " · " + shown.size() + " 个");

        if (shown.isEmpty()) {
            TextView empty = text(province.isEmpty()
                    ? "还没有节点，点下面「+ 添加节点」手动添加。"
                    : "「" + province + "」还没有节点。\n可以添加一个出口在该省的 SOCKS5 / HTTP / AnyTLS 节点（自建云服务器、机场订阅或住宅代理），也可以点「全部」看境外机场节点。", 12.5f, SUB);
            empty.setPadding(0, dp(10), 0, dp(6));
            c.addView(empty);
        }

        // 参考 FlClash 代理页：两列卡片网格，每张卡片 = 名称 / 协议类型 / 延迟数字
        String selectedId = VpnStore.selectedId(this);
        LinearLayout row = null;
        for (int i = 0; i < shown.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = dp(9);
                c.addView(row, rlp);
            }
            final VpnNode n = shown.get(i);
            View cardView = nodeCard(n, n.id.equals(selectedId));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i % 2 == 0) {
                clp.rightMargin = dp(5);
            } else {
                clp.leftMargin = dp(5);
            }
            row.addView(cardView, clp);
            if (i % 2 == 1) {
                row = null;
            }
        }
        if (row != null) {
            // 奇数个：补一个占位，最后一张卡片保持半宽
            View ph = new View(this);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(5);
            row.addView(ph, clp);
        }

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(12), 0, dp(2));
        TextView add = smallButton("+ 添加节点", ACCENT, ACCENT_BG);
        add.setOnClickListener(v -> showAddMenu(province));
        btns.addView(add, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c.addView(btns);
        content.addView(c);
        if (speedBtn != null) {
            speedBtn.setText(latencyRunning ? ("延迟测速 " + latencyDone + "/" + latencyTotal) : "延迟测速");
            speedBtn.setAlpha(latencyRunning ? 0.6f : 1f);
        }
    }

    /** 单个节点卡片（FlClash 代理页风格）：名称、协议类型、延迟数字；点击卡片选择节点，点延迟数字单测该节点。 */
    private View nodeCard(final VpnNode n, boolean selected) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(11), dp(12), dp(11));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? 0xFF1D2A35 : CARD);
        bg.setCornerRadius(dp(13));
        bg.setStroke(Math.max(1, dp(selected ? 1.4f : 0.8f)), selected ? ACCENT : LINE);
        card.setBackground(bg);
        card.setOnClickListener(v -> {
            VpnStore.setSelectedId(this, n.id);
            rebuild();
        });

        String name = n.name == null || n.name.isEmpty() ? "未命名节点" : n.name;
        TextView nameTv = text(name, 15f, TXT);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setMaxLines(2);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        nameTv.setMinHeight(dp(42));
        card.addView(nameTv);

        View spacer = new View(this);
        card.addView(spacer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));

        String tag = n.host == null || n.host.trim().isEmpty() ? n.protoLabel() + " · 未填地址" : n.protoLabel();
        card.addView(text(tag, 12f, SUB));

        TextView latency = new TextView(this);
        latency.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        latency.setTypeface(Typeface.DEFAULT_BOLD);
        latency.setPadding(0, dp(3), 0, 0);
        latency.setOnClickListener(v -> measureOne(n));
        latencyBadges.put(n.id, latency);
        applyLatency(latency, LATENCY.get(n.id));
        card.addView(latency);

        String tr = testResult.get(n.id);
        if (tr != null) {
            TextView tv = text(tr, 11f, Boolean.TRUE.equals(testPass.get(n.id)) ? GREEN : RED);
            tv.setMaxLines(3);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(0, dp(3), 0, 0);
            card.addView(tv);
        }
        return card;
    }


    private void addConnectCard() {
        LinearLayout c = card();
        c.addView(sectionTitle("连接"));
        final boolean global = VpnStore.globalMode(this);
        LinearLayout scopeRow = new LinearLayout(this);
        scopeRow.setOrientation(LinearLayout.HORIZONTAL);
        scopeRow.addView(chip("仅抖音（默认）", !global, v -> switchScope(false)));
        scopeRow.addView(chip("全局（所有 App）", global, v -> switchScope(true)));
        c.addView(scopeRow);
        TextView scopeHint = text(global
                ? "全局：手机里所有 App 都走节点出口（已排除本模块自身），浏览器查 IP 也会变成节点 IP。"
                : "仅抖音：只有抖音的流量走节点出口，浏览器/其他 App 查到的仍是真实 IP（属正常）。",
                11.5f, SUB);
        scopeHint.setPadding(0, dp(6), 0, 0);
        c.addView(scopeHint);
        statusText = text("", 14f, TXT);
        c.addView(statusText);
        egressText = text("", 13f, SUB);
        egressText.setPadding(0, dp(6), 0, 0);
        egressText.setLineSpacing(dp(2), 1f);
        c.addView(egressText);
        errorText = text("", 12.5f, YELLOW);
        errorText.setPadding(0, dp(6), 0, 0);
        c.addView(errorText);

        connectBtn = new TextView(this);
        connectBtn.setGravity(Gravity.CENTER);
        connectBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        connectBtn.setTypeface(Typeface.DEFAULT_BOLD);
        connectBtn.setPadding(0, dp(13), 0, dp(13));
        connectBtn.setOnClickListener(v -> onConnectClick());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        c.addView(connectBtn, lp);

        content.addView(c);
    }

    private void addFooter() {
        TextView f = text("隧道：hev-socks5-tunnel（MIT）· 仅接管抖音 · 点卡片里的延迟数字可单测该节点，右下角「延迟测速」一键测当前列表全部节点（毫秒越小越快，Timeout 即不可用）", 11f, 0xFF4E5866);
        f.setPadding(dp(6), dp(10), dp(6), 0);
        content.addView(f);
    }

    // ---------------- 动态刷新 ----------------

    private void refreshDynamic() {
        boolean on = VpnState.connected;
        if (statusText != null) {
            String st = VpnState.status == null || VpnState.status.isEmpty() ? "未连接" : VpnState.status;
            String nm = VpnState.nodeName == null || VpnState.nodeName.isEmpty() ? "" : " · " + VpnState.nodeName;
            statusText.setText("状态：" + st + nm);
            statusText.setTextColor(on ? GREEN : TXT);
        }
        if (egressText != null) {
            if (on) {
                String ip = VpnState.egressIp == null || VpnState.egressIp.isEmpty() ? "检测中…" : VpnState.egressIp;
                String rg = VpnState.egressRegion == null || VpnState.egressRegion.isEmpty() ? "检测中…" : VpnState.egressRegion;
                String isp = VpnState.egressIsp == null || VpnState.egressIsp.isEmpty() ? "" : " · " + VpnState.egressIsp;
                egressText.setText("当前出口 IP：" + ip + "\n出口归属地：" + rg + isp);
                egressText.setTextColor(TXT);
            } else {
                egressText.setText("未连接，没有出口检测结果。");
                egressText.setTextColor(SUB);
            }
        }
        if (errorText != null) {
            String err = VpnState.lastError == null ? "" : VpnState.lastError;
            errorText.setText(err);
            errorText.setVisibility(err.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (connectBtn != null) {
            if (on) {
                connectBtn.setText("断开连接");
                connectBtn.setTextColor(0xFFFFFFFF);
                connectBtn.setBackground(roundBg(RED, 0));
            } else {
                connectBtn.setText("连接 VPN");
                connectBtn.setTextColor(0xFF04222B);
                connectBtn.setBackground(roundBg(ACCENT, 0));
            }
            connectBtn.setEnabled(!BuildConfig.HOST_ONLY || on);
            connectBtn.setAlpha(BuildConfig.HOST_ONLY && !on ? 0.45f : 1f);
        }
    }

    // ---------------- 连接流程 ----------------

    /** 切换代理范围：仅抖音 / 全局。连接中不允许切换，避免和已建立的 TUN 配置不一致。 */
    private void switchScope(boolean global) {
        if (VpnStore.globalMode(this) == global) {
            return;
        }
        if (VpnState.connected) {
            toast("已连接中，请先断开 VPN 再切换代理范围");
            return;
        }
        VpnStore.setGlobalMode(this, global);
        rebuild();
        toast(global ? "已切换：全局（所有 App 走隧道）" : "已切换：仅抖音（只有抖音走隧道）");
    }

    private void onConnectClick() {
        if (VpnState.connected) {
            Intent stop = new Intent(this, DouDiVpnService.class).setAction(DouDiVpnService.ACTION_DISCONNECT);
            startService(stop);
            VpnState.reset("正在断开…");
            main.postDelayed(this::rebuild, 500);
            return;
        }
        if (BuildConfig.HOST_ONLY) {
            toast("免 root 内嵌版不支持 VPN 隧道，请使用独立安装的模块 App");
            return;
        }
        VpnNode node = selectedNode();
        if (node == null) {
            toast("请先选择一个节点");
            return;
        }
        if (node.host == null || node.host.trim().isEmpty()) {
            toast("节点还没填服务器地址");
            return;
        }
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            try {
                startActivityForResult(prepare, REQ_VPN);
                return;
            } catch (Throwable t) {
                toast("拉起 VPN 授权失败: " + t.getClass().getSimpleName());
                return;
            }
        }
        startVpn(node);
    }

    private VpnNode selectedNode() {
        List<VpnNode> all = VpnStore.nodes(this);
        VpnNode n = VpnStore.findById(all, VpnStore.selectedId(this));
        if (n != null) {
            return n;
        }
        return all.isEmpty() ? null : all.get(0);
    }

    private void startVpn(VpnNode node) {
        try {
            VpnStore.setSelectedId(this, node.id);
            VpnState.reset("正在启动…");
            Intent i = new Intent(this, DouDiVpnService.class);
            i.setAction(DouDiVpnService.ACTION_CONNECT);
            i.putExtra(DouDiVpnService.EXTRA_NODE, node.toJson().toString());
            i.putExtra(DouDiVpnService.EXTRA_HOST_PKG, VpnStore.hostPkg(this));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i);
            } else {
                startService(i);
            }
            main.postDelayed(this::rebuild, 700);
        } catch (Throwable t) {
            toast("启动失败: " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                VpnNode n = selectedNode();
                if (n != null) {
                    startVpn(n);
                }
            } else {
                toast("没有授权 VPN，无法连接");
            }
        } else if (requestCode == REQ_SCAN) {
            if (resultCode == RESULT_OK && data != null) {
                String text = data.getStringExtra(ScanActivity.EXTRA_TEXT);
                if (text != null && !text.trim().isEmpty()) {
                    String t = text.trim();
                    if (t.startsWith("http://") || t.startsWith("https://")) {
                        importFromUrl(t);
                    } else {
                        importFromText(t);
                    }
                }
            }
        } else if (requestCode == REQ_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                final Uri uri = data.getData();
                toast("正在读取配置文件…");
                new Thread(() -> {
                    try {
                        String txt = readUriText(uri);
                        NodeImporter.importFromText(this, txt, this::onImportDone);
                    } catch (Throwable t) {
                        runOnUiThread(() -> toast("读取文件失败：" + t.getMessage()));
                    }
                }, "doudi-file-import").start();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAM_SCAN) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                try {
                    startActivityForResult(new Intent(this, ScanActivity.class), REQ_SCAN);
                } catch (Throwable t) {
                    toast("无法打开扫码页: " + t.getClass().getSimpleName());
                }
            } else {
                toast("没有相机权限，无法扫码");
            }
        }
    }

    // ---------------- 节点操作 ----------------

    private void runTest(final VpnNode node) {
        testResult.put(node.id, "测试中…");
        testPass.put(node.id, true);
        rebuild();
        new Thread(() -> {
            final EgressChecker.Result r = EgressChecker.check(node, 8000);
            main.post(() -> {
                if (r.ok) {
                    String region = r.region.isEmpty() ? "未知归属地" : r.region;
                    String isp = r.isp.isEmpty() ? "" : " · " + r.isp;
                    // 像 Clash 节点卡片一样把延迟数字直接带出来
                    testResult.put(node.id, "● " + r.ms + "ms · 出口 " + r.ip + " · " + region + isp);
                    testPass.put(node.id, true);
                    setLatency(node.id, r.ms);
                    // 顺手把省份标签补上（用户没填或填错时）
                    String matched = matchProvince(r.region);
                    if (!matched.isEmpty() && (node.province == null || node.province.isEmpty())) {
                        node.province = matched;
                        saveNode(node);
                    }
                } else {
                    String e = r.error == null || r.error.isEmpty() ? "未知错误" : r.error.replace('\n', ' ');
                    if (e.length() > 72) {
                        e = e.substring(0, 72) + "…";
                    }
                    testResult.put(node.id, "不通：" + e);
                    testPass.put(node.id, false);
                    setLatency(node.id, NodeLatencyTester.FAILED);
                }
                rebuild();
            });
        }, "doudi-node-test").start();
    }

    // ---------------- 节点测速（Clash 风格延迟数字） ----------------

    /** 单独测一个节点的延迟，结果就地刷新到该行右侧。 */
    private void measureOne(final VpnNode node) {
        Integer cur = LATENCY.get(node.id);
        if (cur != null && cur == NodeLatencyTester.TESTING) {
            return;
        }
        final VpnNode copy = node.copy();
        setLatency(copy.id, NodeLatencyTester.TESTING);
        new Thread(() -> {
            final int ms = NodeLatencyTester.measure(copy, 4500);
            main.post(() -> setLatency(copy.id, ms));
        }, "doudi-latency-one").start();
    }

    /** 并发测当前列表里所有节点，逐个把延迟刷新到行右侧。 */
    private void measureAll(List<VpnNode> shown) {
        if (latencyRunning || shown == null || shown.isEmpty()) {
            if (shown != null && shown.isEmpty()) {
                toast("当前列表没有节点");
            }
            return;
        }
        latencyRunning = true;
        final List<VpnNode> list = new ArrayList<>();
        for (VpnNode n : shown) {
            list.add(n.copy());
            LATENCY.put(n.id, NodeLatencyTester.TESTING);
        }
        latencyDone = 0;
        latencyTotal = list.size();
        rebuild();
        final ExecutorService pool = Executors.newFixedThreadPool(12);
        for (final VpnNode n : list) {
            pool.execute(() -> {
                final int ms = NodeLatencyTester.measure(n, 4500);
                main.post(() -> {
                    latencyDone++;
                    setLatency(n.id, ms);
                    if (speedBtn != null) {
                        speedBtn.setText("延迟测速 " + latencyDone + "/" + latencyTotal);
                    }
                });
            });
        }
        pool.shutdown();
        new Thread(() -> {
            try {
                pool.awaitTermination(10, TimeUnit.MINUTES);
            } catch (InterruptedException ignored) {
            }
            main.post(() -> {
                latencyRunning = false;
                int ok = 0;
                int fail = 0;
                for (VpnNode n : list) {
                    Integer v = LATENCY.get(n.id);
                    if (v != null && v >= 0) {
                        ok++;
                    } else if (v != null && v == NodeLatencyTester.FAILED) {
                        fail++;
                    }
                }
                rebuild();
                toast("延迟测速完成：" + ok + " 个可用，" + fail + " 个超时");
            });
        }, "doudi-latency-wait").start();
    }

    /** 更新延迟缓存并同步界面上的标签（在 UI 线程调用）。 */
    private void setLatency(String id, int ms) {
        LATENCY.put(id, ms);
        TextView tv = latencyBadges.get(id);
        if (tv != null) {
            applyLatency(tv, ms);
        }
    }

    private void applyLatency(TextView tv, Integer ms) {
        if (ms == null) {
            tv.setText("—");
            tv.setTextColor(0xFF4E5866);
            return;
        }
        if (ms == NodeLatencyTester.TESTING) {
            tv.setText("测延迟…");
            tv.setTextColor(SUB);
            return;
        }
        if (ms == NodeLatencyTester.FAILED) {
            tv.setText("Timeout");
            tv.setTextColor(RED);
            return;
        }
        tv.setText(ms + " ms");
        // AnyTLS 延迟包含 TLS 会话建立，整体比纯 RTT 偏大，阈值按实测放宽
        if (ms <= 500) {
            tv.setTextColor(GREEN);
        } else if (ms <= 1200) {
            tv.setTextColor(YELLOW);
        } else {
            tv.setTextColor(RED);
        }
    }

    private static String matchProvince(String region) {
        if (region == null) {
            return "";
        }
        String r = region.replace("省", "").replace("市", "").replace("自治区", "").replace("特别行政区", "");
        for (String p : VpnStore.PROVINCES) {
            if (r.contains(p)) {
                return p;
            }
        }
        return "";
    }

    private void saveNode(VpnNode node) {
        List<VpnNode> list = VpnStore.nodes(this);
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(node.id)) {
                list.set(i, node);
                found = true;
                break;
            }
        }
        if (!found) {
            list.add(node);
        }
        VpnStore.saveNodes(this, list);
    }

    private void confirmDelete(final VpnNode node) {
        new AlertDialog.Builder(this)
                .setTitle("删除节点")
                .setMessage("确定删除「" + (node.name == null || node.name.isEmpty() ? node.endpoint() : node.name) + "」？")
                .setPositiveButton("删除", (d, w) -> {
                    List<VpnNode> list = VpnStore.nodes(this);
                    for (int i = list.size() - 1; i >= 0; i--) {
                        if (list.get(i).id.equals(node.id)) {
                            list.remove(i);
                        }
                    }
                    VpnStore.saveNodes(this, list);
                    if (node.id.equals(VpnStore.selectedId(this))) {
                        VpnStore.setSelectedId(this, "");
                    }
                    rebuild();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static String protoDesc(String t) {
        if ("http".equals(t)) {
            return "HTTP（仅 TCP，不支持 UDP）";
        }
        if ("anytls".equals(t)) {
            return "AnyTLS（TLS 隧道，机场订阅协议，仅 TCP）";
        }
        return "SOCKS5（支持 TCP + UDP）";
    }

    // ---------------- 添加节点（手动 / 二维码 / 文件 / URL） ----------------

    /** 参考 FlClash「添加配置」页：先选导入方式，再进对应流程。 */
    private void showAddMenu(final String province) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(CARD, 1));
        box.setPadding(dp(18), dp(16), dp(18), dp(12));

        TextView title = text("添加节点", 17f, TXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        TextView sub = text("支持 AnyTLS / SOCKS5 / HTTP，其它协议导入时自动跳过。", 12f, SUB);
        sub.setPadding(0, dp(4), 0, dp(8));
        box.addView(sub);

        addMenuItem(box, "✎", "手动填写", "手动输入协议、地址、端口、密码", v -> {
            d.dismiss();
            showNodeEditor(null, province);
        });
        addMenuItem(box, "▦", "二维码", "扫描二维码获取配置", v -> {
            d.dismiss();
            startQrScan();
        });
        addMenuItem(box, "▤", "文件", "直接选择配置文件（txt / yaml / 订阅文件）", v -> {
            d.dismiss();
            pickConfigFile();
        });
        addMenuItem(box, "☁", "URL", "通过订阅链接获取配置", v -> {
            d.dismiss();
            showUrlDialog();
        });

        TextView cancel = smallButton("取消", SUB, CARD_SOFT);
        cancel.setOnClickListener(v -> d.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);
        box.addView(cancel, clp);

        d.setContentView(box);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        if (d.getWindow() != null) {
            d.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void addMenuItem(LinearLayout parent, String icon, String title, String sub, View.OnClickListener l) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(0, dp(13), 0, dp(13));
        item.setOnClickListener(l);
        TextView ic = text(icon, 20f, TXT);
        ic.setWidth(dp(38));
        ic.setGravity(Gravity.CENTER);
        item.addView(ic);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(title, 16f, TXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t);
        TextView s = text(sub, 12f, SUB);
        s.setPadding(0, dp(2), 0, 0);
        col.addView(s);
        item.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(item, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(divider());
    }

    private void startQrScan() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM_SCAN);
            return;
        }
        try {
            startActivityForResult(new Intent(this, ScanActivity.class), REQ_SCAN);
        } catch (Throwable t) {
            toast("无法打开扫码页: " + t.getClass().getSimpleName());
        }
    }

    private void pickConfigFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "text/*", "application/json", "application/x-yaml", "application/yaml", "application/octet-stream"
            });
            startActivityForResult(i, REQ_FILE);
        } catch (Throwable t) {
            toast("无法打开文件选择器: " + t.getClass().getSimpleName());
        }
    }

    private String readUriText(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new Exception("无法读取该文件");
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 5 * 1024 * 1024) {
                    throw new Exception("文件过大（>5MB）");
                }
            }
            return new String(bos.toByteArray(), "UTF-8");
        }
    }

    private void showUrlDialog() {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(CARD, 1));
        box.setPadding(dp(18), dp(16), dp(18), dp(14));

        TextView title = text("从 URL 导入订阅", 17f, TXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        TextView sub = text("粘贴机场订阅链接，支持 Clash YAML、Base64 订阅和节点链接列表。", 12f, SUB);
        sub.setPadding(0, dp(4), 0, dp(10));
        box.addView(sub);

        final EditText input = field("https://example.com/subscribe?token=...", "");
        input.setSingleLine(false);
        input.setMinLines(2);
        input.setMaxLines(4);
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                String c = cs == null ? "" : cs.toString().trim();
                if (c.startsWith("http://") || c.startsWith("https://")) {
                    input.setText(c);
                }
            }
        } catch (Throwable ignored) {
        }
        box.addView(input);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(14), 0, 0);
        TextView cancel = smallButton("取消", SUB, CARD_SOFT);
        cancel.setOnClickListener(v -> d.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ok = smallButton("导入", 0xFF04222B, ACCENT);
        ok.setOnClickListener(v -> {
            String url = input.getText().toString().trim();
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                toast("请输入 http:// 或 https:// 开头的链接");
                return;
            }
            d.dismiss();
            importFromUrl(url);
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        olp.leftMargin = dp(8);
        actions.addView(ok, olp);
        box.addView(actions);

        d.setContentView(box);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        if (d.getWindow() != null) {
            d.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void importFromUrl(String url) {
        toast("正在下载订阅…");
        NodeImporter.importFromUrl(this, url, this::onImportDone);
    }

    private void importFromText(String text) {
        toast("正在解析配置…");
        NodeImporter.importFromText(this, text, this::onImportDone);
    }

    private void onImportDone(int added, String message) {
        if (isFinishing()) {
            return;
        }
        toast(message);
        rebuild();
    }

    // ---------------- 节点编辑弹窗 ----------------

    private void showNodeEditor(final VpnNode existing, String presetProvince) {
        final VpnNode n = existing != null ? existing.copy()
                : VpnNode.of("", presetProvince == null ? "" : presetProvince, "socks5", "", 1080, "", "", false);
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(CARD, 1));
        box.setPadding(dp(18), dp(16), dp(18), dp(14));

        TextView title = text(existing == null ? "添加节点" : "编辑节点", 17f, TXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        TextView sub = text("节点出口在哪个省，就把省份选成哪个；选广东 → 发布属地就是广东。", 12f, SUB);
        sub.setPadding(0, dp(4), 0, dp(10));
        box.addView(sub);

        final EditText name = field("名称（如：广州自建）", n.name);
        box.addView(label("名称"));
        box.addView(name);

        box.addView(label("省份"));
        final String[] prov = {n.province == null ? "" : n.province};
        final TextView provBtn = new TextView(this);
        provBtn.setText(prov[0].isEmpty() ? "未指定（点这里选择）" : prov[0]);
        provBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        provBtn.setTextColor(TXT);
        provBtn.setBackground(roundBg(CARD_SOFT, 0));
        provBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        provBtn.setOnClickListener(v -> {
            final String[] items = new String[VpnStore.PROVINCES.length + 2];
            items[0] = "未指定";
            items[1] = "境外";
            System.arraycopy(VpnStore.PROVINCES, 0, items, 2, VpnStore.PROVINCES.length);
            int checked = 0;
            for (int i = 0; i < items.length; i++) {
                if (items[i].equals(prov[0])) {
                    checked = i;
                }
            }
            new AlertDialog.Builder(this).setTitle("节点出口省份")
                    .setSingleChoiceItems(items, checked, (dd, which) -> {
                        prov[0] = which == 0 ? "" : items[which];
                        provBtn.setText(prov[0].isEmpty() ? "未指定（点这里选择）" : prov[0]);
                        dd.dismiss();
                    }).show();
        });
        box.addView(provBtn);

        box.addView(label("协议"));
        final String[] type = {n.isAnyTls() ? "anytls" : (n.isHttp() ? "http" : "socks5")};
        final TextView typeBtn = new TextView(this);
        typeBtn.setText(protoDesc(type[0]));
        typeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        typeBtn.setTextColor(TXT);
        typeBtn.setBackground(roundBg(CARD_SOFT, 0));
        typeBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        typeBtn.setOnClickListener(v -> {
            type[0] = "socks5".equals(type[0]) ? "http" : ("http".equals(type[0]) ? "anytls" : "socks5");
            typeBtn.setText(protoDesc(type[0]));
        });
        box.addView(typeBtn);

        box.addView(label("服务器地址（IP 或域名）"));
        final EditText host = field("如 1.2.3.4 或 proxy.example.com", n.host);
        box.addView(host);

        box.addView(label("端口"));
        final EditText port = field("1080", n.port <= 0 ? "" : String.valueOf(n.port));
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(port);

        box.addView(label("用户名（没有可不填）"));
        final EditText user = field("可选", n.user);
        box.addView(user);

        box.addView(label("密码（没有可不填；AnyTLS 填订阅里的 password）"));
        final EditText pass = field("可选", n.pass);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(pass);

        box.addView(label("SNI（仅 AnyTLS 用：TLS 握手的域名，留空 = 服务器地址）"));
        final EditText sni = field("可选，如 aw-hk1.dns-node003.com", n.sni);
        box.addView(sni);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(14), 0, 0);
        TextView cancel = smallButton("取消", SUB, CARD_SOFT);
        cancel.setOnClickListener(v -> d.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView save = smallButton("保存", 0xFF04222B, ACCENT);
        save.setOnClickListener(v -> {
            String h = host.getText().toString().trim();
            if (h.isEmpty()) {
                toast("服务器地址不能为空");
                return;
            }
            int p;
            try {
                p = Integer.parseInt(port.getText().toString().trim());
            } catch (Throwable t) {
                toast("端口格式不对");
                return;
            }
            if (p <= 0 || p > 65535) {
                toast("端口范围 1~65535");
                return;
            }
            n.name = name.getText().toString().trim();
            if (n.name.isEmpty()) {
                n.name = (prov[0].isEmpty() ? "" : prov[0] + "·") + h;
            }
            n.province = prov[0];
            n.type = type[0];
            n.host = h;
            n.port = p;
            n.user = user.getText().toString().trim();
            n.pass = pass.getText().toString();
            n.sni = sni.getText().toString().trim();
            n.builtin = false;
            saveNode(n);
            VpnStore.setSelectedId(this, n.id);
            d.dismiss();
            rebuild();
            toast("已保存节点");
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = dp(8);
        actions.addView(save, slp);
        box.addView(actions);

        d.setContentView(box);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        if (d.getWindow() != null) {
            d.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    // ---------------- 小控件 ----------------

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setBackground(roundBg(CARD, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView sectionTitle(String s) {
        TextView t = text(s, 15f, TXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(8));
        return t;
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private TextView chip(String label, boolean selected, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTextColor(selected ? 0xFF04222B : TXT);
        t.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(7), dp(12), dp(7));
        t.setBackground(roundBg(selected ? ACCENT : CARD_SOFT, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(7);
        t.setLayoutParams(lp);
        t.setOnClickListener(l);
        return t;
    }

    private TextView smallButton(String s, int fg, int bg) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        t.setTextColor(fg);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(8), dp(10), dp(8), dp(10));
        t.setBackground(roundBg(bg, 1));
        return t;
    }

    private TextView tinyAction(String s, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        t.setTextColor(color);
        t.setPadding(dp(7), dp(6), dp(7), dp(6));
        return t;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.6f)));
        v.setLayoutParams(lp);
        return v;
    }

    private TextView label(String s) {
        TextView t = text(s, 12f, SUB);
        t.setPadding(0, dp(9), 0, dp(4));
        return t;
    }

    private EditText field(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0xFF5A6572);
        e.setText(value == null ? "" : value);
        e.setTextColor(TXT);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        e.setSingleLine(true);
        e.setBackground(roundBg(CARD_SOFT, 0));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        return e;
    }

    private GradientDrawable roundBg(int color, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(11));
        if (stroke != 0) {
            g.setStroke(Math.max(1, dp(0.7f)), LINE);
        }
        return g;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
