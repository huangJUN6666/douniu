package com.doudi.module.diag;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.doudi.module.BuildConfig;
import com.doudi.module.Config;
import com.doudi.module.DouDiModule;
import com.doudi.module.hook.DexKit;
import com.doudi.module.hook.Features;
import com.doudi.module.hook.MessageClass;
import com.doudi.module.hook.VersionGate;
import com.doudi.module.util.DurablePrefs;
import com.doudi.module.util.Logs;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 抖牛 模块自检引擎。
 *
 * <p>照着 W牛 / WCX 的「模块自检 + 一键修复」做的，只是把检查对象换成抖牛自己的东西：
 * <ul>
 *   <li><b>模块与框架</b>：版本、构建时间、libxposed 接口、注入的宿主/进程；</li>
 *   <li><b>宿主与版本适配</b>：{@link VersionGate} 是否放行、支持列表、功能总闸
 *       {@link Features} 的状态、宿主 APK 是否可读；</li>
 *   <li><b>功能装载回执</b>：{@link DouDiModule} 每次 {@code install(label, body)} 的执行结果，
 *       抛异常的那条点「一键修复」可以原地重放；</li>
 *   <li><b>锚点探测（运行时）</b>：按宿主（抖音系 / 红果）列出功能依赖的关键类，
 *       用宿主 ClassLoader 逐个 Class.forName 验证还在不在；</li>
 *   <li><b>DEX 适配</b>：宿主 APK 的 {@code classes*.dex} 分包数量/体积、{@link DexKit}
 *       共享 bridge 的状态与查询统计（查询次数/失败/耗时/命中）；</li>
 *   <li><b>运行环境与存储</b>：系统/ABI、配置存储（独立 JSON / 兜底 prefs）、日志缓冲。</li>
 * </ul>
 *
 * <p>约定：只读检查，不改任何开关、不写配置；所有异常都吞掉变成一条失败项。
 * 耗时都在后台线程（{@code doudi-selfcheck}）里跑，UI 线程只读 {@link #last()}。
 */
public final class SelfCheck {

    private static final String TAG = "DouDi/SelfCheck";

    public static final String SEC_MODULE = "模块与框架";
    public static final String SEC_VERSION = "宿主与版本适配";
    public static final String SEC_FEATURE = "功能装载回执";
    public static final String SEC_RUNTIME = "功能运行状态";
    public static final String SEC_ALIVE = "退出原因与卡顿取证";
    public static final String SEC_ANCHOR = "锚点探测（运行时）";
    public static final String SEC_DEX = "DEX 适配";
    public static final String SEC_ENV = "运行环境与存储";

    /** 分区展示顺序。 */
    public static final String[] SECTIONS = {
            SEC_MODULE, SEC_VERSION, SEC_FEATURE, SEC_RUNTIME, SEC_ALIVE,
            SEC_ANCHOR, SEC_DEX, SEC_ENV,
    };

    /** 一条体检结论。 */
    public static final class Item {
        public final String section;
        public final String label;
        public final boolean ok;
        public final String detail;
        public final String advice;
        /** 端上能否尝试自动修复（装载抛异常的功能可重放 install） */
        public final boolean fixable;
        /** 汇总行：只展示，不计入通过/异常统计（避免同一根因被重复计两次） */
        public final boolean aggregate;
        /** 提示项（开关未开 / 尚未命中 / 低优先级信息）：展示但不计异常 */
        public final boolean hint;
        /** 端上可执行的动作（例如轮询型引擎的「重启此功能」），null 表示没有 */
        public final Runnable action;

        public Item(String section, String label, boolean ok, String detail,
                    String advice, boolean fixable) {
            this(section, label, ok, detail, advice, fixable, false, false, null);
        }

        public Item(String section, String label, boolean ok, String detail,
                    String advice, boolean fixable, boolean aggregate) {
            this(section, label, ok, detail, advice, fixable, aggregate, false, null);
        }

        public Item(String section, String label, boolean ok, String detail,
                    String advice, boolean fixable, boolean aggregate,
                    boolean hint, Runnable action) {
            this.section = section;
            this.label = label;
            this.ok = ok;
            this.detail = detail == null ? "" : detail;
            this.advice = advice == null ? "" : advice;
            this.fixable = fixable;
            this.aggregate = aggregate;
            this.hint = hint;
            this.action = action;
        }
    }

    /** 一次自检的完整结果。 */
    public static final class Report {
        public final List<Item> items;
        public final int passed;
        public final int total;
        /** 失败但可原地修复的项数 */
        public final int fixable;
        /** 失败且需要改代码适配的项数（锚点缺失、DEX 不可读等） */
        public final int needAdapt;
        /** 提示项条数（开关未开 / 尚未命中 / 信息类，不计入通过或异常） */
        public final int hints;
        public final long time;
        public final long durationMs;

        Report(List<Item> items, long time, long durationMs) {
            this.items = items;
            this.time = time;
            this.durationMs = durationMs;
            int p = 0, t = 0, f = 0, a = 0, h = 0;
            for (Item it : items) {
                if (it.aggregate) {
                    continue;
                }
                if (it.hint) {
                    h++;
                    continue;
                }
                t++;
                if (it.ok) {
                    p++;
                } else if (it.fixable) {
                    f++;
                } else {
                    a++;
                }
            }
            this.passed = p;
            this.total = t;
            this.fixable = f;
            this.needAdapt = a;
            this.hints = h;
        }

        public boolean healthy() {
            return failCount() == 0;
        }

        public int failCount() {
            int n = 0;
            for (Item it : items) {
                if (!it.aggregate && !it.ok) {
                    n++;
                }
            }
            return n;
        }
    }

    private SelfCheck() {
    }

    // ------------------------------------------------------------------
    // 运行环境（由 DouDiModule 在 onModuleLoaded / onPackageReady 里喂进来）
    // ------------------------------------------------------------------

    private static volatile int sApi;
    private static volatile String sFwName = "";
    private static volatile String sFwVer = "";
    private static volatile String sProcess = "";

    private static volatile boolean sHostAttached;
    private static volatile String sPkg = "";
    private static volatile String sVersionName = "";
    private static volatile long sVersionCode = -1L;
    private static volatile boolean sGateKnown;
    private static volatile ClassLoader sLoader;
    private static volatile String sApkPath = "";

    public static void attachFramework(int api, String fwName, String fwVer, String process) {
        sApi = api;
        sFwName = fwName == null ? "" : fwName;
        sFwVer = fwVer == null ? "" : fwVer;
        sProcess = process == null ? "" : process;
    }

    public static void attachHost(String pkg, String versionName, long versionCode,
                                  boolean versionKnown, ClassLoader loader, String apkPath) {
        sPkg = pkg == null ? "" : pkg;
        sVersionName = versionName == null ? "" : versionName;
        sVersionCode = versionCode;
        sGateKnown = versionKnown;
        sLoader = loader;
        sApkPath = apkPath == null ? "" : apkPath;
        sHostAttached = true;
    }

    // ------------------------------------------------------------------
    // 功能装载回执
    // ------------------------------------------------------------------

    private static final class Rec {
        String label;
        Runnable body;
        /** RUNNING / OK / FAIL */
        String status = "RUNNING";
        String detail = "";
        long ms;

        Rec(String label, Runnable body) {
            this.label = label;
            this.body = body;
        }
    }

    private static final Object REC_LOCK = new Object();
    private static final List<Rec> RECS = new ArrayList<>();

    private static Rec register(String label, Runnable body) {
        synchronized (REC_LOCK) {
            for (Rec r : RECS) {
                if (r.label.equals(label)) {
                    r.body = body;
                    return r;
                }
            }
            Rec r = new Rec(label, body);
            RECS.add(r);
            return r;
        }
    }

    /**
     * 包住一次功能安装：记录耗时与异常，返回同一个 Throwable 给调用方照常打日志。
     * 返回 null 表示安装过程没有抛异常。
     */
    public static Throwable runInstall(String label, Runnable body) {
        Rec r = register(label, body);
        long t0 = SystemClock.elapsedRealtime();
        Throwable err = null;
        try {
            if (body != null) {
                body.run();
            }
        } catch (Throwable t) {
            err = t;
        }
        long ms = SystemClock.elapsedRealtime() - t0;
        synchronized (REC_LOCK) {
            r.ms = ms;
            if (err == null) {
                r.status = "OK";
                r.detail = "";
            } else {
                r.status = "FAIL";
                String msg = err.getMessage();
                r.detail = err.getClass().getSimpleName()
                        + (msg == null || msg.isEmpty() ? "" : ": " + msg);
            }
        }
        return err;
    }

    /** 已经记录到的装载回执（label → status），给面板或排查脚本看。 */
    public static Map<String, String> receipts() {
        Map<String, String> out = new LinkedHashMap<>();
        synchronized (REC_LOCK) {
            for (Rec r : RECS) {
                out.put(r.label, r.status + " " + r.ms + "ms" + (r.detail.isEmpty() ? "" : " " + r.detail));
            }
        }
        return out;
    }

    /** 重放所有失败的功能安装（不带开关判断，失败项一定已通过总闸）。 */
    private static String doRepair() {
        List<Rec> targets = new ArrayList<>();
        synchronized (REC_LOCK) {
            for (Rec r : RECS) {
                if ("FAIL".equals(r.status) && r.body != null) {
                    targets.add(r);
                }
            }
        }
        if (targets.isEmpty()) {
            return "没有可重放的失败回执";
        }
        int fixed = 0, remain = 0;
        StringBuilder still = new StringBuilder();
        for (Rec r : targets) {
            Throwable t = runInstall(r.label, r.body);
            if (t == null) {
                fixed++;
            } else {
                remain++;
                if (still.length() > 0) {
                    still.append("；");
                }
                still.append(r.label).append('：').append(r.detail);
            }
        }
        return "重放 " + targets.size() + " 项：修复 " + fixed + " 项"
                + (remain > 0 ? "，仍失败 " + remain + " 项（" + still + "）" : "");
    }

    private static String composeRepairNote(Report before, Report after, String repairResult) {
        int b = before.failCount();
        int a = after.failCount();
        return (repairResult == null ? "" : repairResult)
                + "（修复前异常 " + b + " 项 → 修复后 " + a + " 项）";
    }

    // ------------------------------------------------------------------
    // 功能运行回执（运行期事实）：装载成功 + 开关开着 ≠ 真生效
    // ------------------------------------------------------------------

    /** 判断某个功能此刻在用户侧是否「应该在工作」：功能总闸 + 面板开关。 */
    public interface Enabled {
        boolean get();
    }

    private static final class Live {
        final String id;
        volatile String label;
        volatile String installLabel;
        volatile Enabled enabled;
        volatile Runnable restart;
        /** 本进程最近一次命中（SystemClock），0 表示本进程从未命中 */
        volatile long hitAtUptime;
        volatile long hitAtWall;
        volatile int hits;
        volatile String hitDetail = "";
        /** 运行期自报异常（如连续找不到底栏）；空串 = 正常 */
        volatile String issue = "";
        volatile long issueAtWall;
        /** 上一个进程最近一次命中（从 prefs 读回，只用于展示「上次命中」） */
        volatile long prevHitWall;
        volatile String prevHitDetail = "";
        /** 首次登记时是否尝试读过上次命中 */
        volatile boolean prevLoaded;

        Live(String id) {
            this.id = id;
            this.label = id;
        }
    }

    private static final Object LIVE_LOCK = new Object();
    private static final Map<String, Live> LIVES = new LinkedHashMap<>();

    /** 已登记的功能运行回执（id → 简短状态），给面板/排查脚本看。 */
    public static Map<String, String> liveReceipts() {
        Map<String, String> out = new LinkedHashMap<>();
        List<Live> list;
        synchronized (LIVE_LOCK) {
            list = new ArrayList<>(LIVES.values());
        }
        for (Live l : list) {
            String st;
            if (!l.issue.isEmpty()) {
                st = "ISSUE " + l.issue;
            } else if (l.hits > 0) {
                st = "HIT " + l.hits + " @" + fmtTime(l.hitAtWall);
            } else {
                st = "PENDING";
            }
            out.put(l.id, st);
        }
        return out;
    }

    /**
     * 登记一个需要追踪「是否真的生效」的功能。由引擎在 install 开头调用。
     *
     * @param id           短 id（和 Features 的功能 id 对齐，方便对照）
     * @param label        面板展示名（和装载回执的 label 对应）
     * @param installLabel 装载回执 label 前缀（如 "视频页增强" 可匹配 "视频页增强（极速版）"）
     * @param enabled      此刻开关是否开着（总闸 + 面板开关）；null 表示只看总闸
     * @param restart      端上「重启此功能」动作（轮询型引擎可重新 kick）；可为 null
     */
    public static void watch(String id, String label, String installLabel,
                             Enabled enabled, Runnable restart) {
        if (id == null || id.isEmpty()) {
            return;
        }
        synchronized (LIVE_LOCK) {
            Live l = LIVES.get(id);
            if (l == null) {
                l = new Live(id);
                LIVES.put(id, l);
            }
            if (label != null && !label.isEmpty()) {
                l.label = label;
            }
            if (installLabel != null && !installLabel.isEmpty()) {
                l.installLabel = installLabel;
            }
            l.enabled = enabled;
            if (restart != null) {
                l.restart = restart;
            }
            if (!l.prevLoaded) {
                l.prevLoaded = true;
                String[] prev = loadLivePref(l.id);
                l.prevHitWall = parseLong(prev[0]);
                l.prevHitDetail = prev[1];
            }
        }
    }

    /** 运行期命中了一次：功能确实作用到了宿主界面上。 */
    public static void hit(String id, String detail) {
        if (id == null || id.isEmpty()) {
            return;
        }
        Live l;
        synchronized (LIVE_LOCK) {
            l = LIVES.get(id);
            if (l == null) {
                l = new Live(id);
                LIVES.put(id, l);
            }
        }
        long nowUp = SystemClock.elapsedRealtime();
        long nowWall = System.currentTimeMillis();
        boolean first = l.hits == 0;
        l.hits++;
        l.hitAtUptime = nowUp;
        l.hitAtWall = nowWall;
        if (detail != null && !detail.isEmpty()) {
            l.hitDetail = detail;
        }
        boolean hadIssue = !l.issue.isEmpty();
        if (hadIssue) {
            l.issue = "";
        }
        // 只在本进程第一次命中（或刚清掉异常）时落盘，避免高频路径写存储
        if (first || hadIssue) {
            saveLivePref(l);
        }
    }

    /** 运行期自报异常：开关开着，但功能没按预期工作。 */
    public static void issue(String id, String reason) {
        if (id == null || id.isEmpty()) {
            return;
        }
        String r = reason == null ? "" : reason;
        if (r.isEmpty()) {
            clearIssue(id);
            return;
        }
        Live l;
        boolean changed;
        synchronized (LIVE_LOCK) {
            l = LIVES.get(id);
            if (l == null) {
                l = new Live(id);
                LIVES.put(id, l);
            }
            changed = !r.equals(l.issue);
            if (changed) {
                l.issue = r;
                l.issueAtWall = System.currentTimeMillis();
            }
        }
        if (changed) {
            saveLivePref(l);
        }
    }

    public static void clearIssue(String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        Live l;
        boolean changed = false;
        synchronized (LIVE_LOCK) {
            l = LIVES.get(id);
            if (l != null && !l.issue.isEmpty()) {
                l.issue = "";
                changed = true;
            }
        }
        if (changed) {
            saveLivePref(l);
        }
    }

    /* ------------------------ 运行回执落盘 ------------------------ */

    private static final String PREF_LIVE_PREFIX = "selfcheck_live_";
    private static final String PREF_REPORT_TIME = "selfcheck_report_time";
    private static final String PREF_REPORT_SUMMARY = "selfcheck_report_summary";
    private static final String PREF_REPORT_TEXT = "selfcheck_report_text";
    private static final String PREF_REPAIR_NOTE = "selfcheck_repair_note";
    /** 报告文本最多保留字符数，避免把配置 JSON 撑得太大 */
    private static final int REPORT_TEXT_MAX = 9000;

    /** 运行回执落盘线程：hook 热路径（主线程）只做内存更新，写存储统一丢到这里。 */
    private static final java.util.concurrent.ExecutorService WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "doudi-selfcheck-write");
                t.setDaemon(true);
                return t;
            });

    private static void saveLivePref(final Live l) {
        final String id = l.id;
        final long wall = l.hitAtWall > 0 ? l.hitAtWall : l.prevHitWall;
        final String detail = l.hitDetail != null && !l.hitDetail.isEmpty()
                ? l.hitDetail : l.prevHitDetail;
        try {
            WRITER.execute(() -> {
                try {
                    SharedPreferences p = prefsOrNull();
                    if (p == null) {
                        return;
                    }
                    String val = wall + "|"
                            + (detail == null ? "" : detail.replace('\n', ' '));
                    p.edit().putString(PREF_LIVE_PREFIX + id, val).apply();
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static String[] loadLivePref(String id) {
        String[] out = new String[]{"", ""};
        try {
            SharedPreferences p = prefsOrNull();
            if (p == null) {
                return out;
            }
            String v = p.getString(PREF_LIVE_PREFIX + id, "");
            if (v == null || v.isEmpty()) {
                return out;
            }
            int bar = v.indexOf('|');
            if (bar < 0) {
                out[0] = v;
            } else {
                out[0] = v.substring(0, bar);
                out[1] = v.substring(bar + 1);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static SharedPreferences prefsOrNull() {
        try {
            return Config.prefs();
        } catch (Throwable t) {
            return null;
        }
    }

    private static long parseLong(String s) {
        if (s == null || s.isEmpty()) {
            return 0L;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 把一次报告、修复记录写到配置存储：进程重启后仍然能看到上次结论。 */
    private static void persistReport(Report r, String repairNote) {
        try {
            SharedPreferences p = prefsOrNull();
            if (p == null) {
                return;
            }
            String text = reportText(r);
            if (text.length() > REPORT_TEXT_MAX) {
                text = text.substring(0, REPORT_TEXT_MAX) + "\n…（已截断）";
            }
            SharedPreferences.Editor e = p.edit()
                    .putLong(PREF_REPORT_TIME, r.time)
                    .putString(PREF_REPORT_SUMMARY, summaryLine(r))
                    .putString(PREF_REPORT_TEXT, text);
            if (repairNote != null && !repairNote.isEmpty()) {
                e.putString(PREF_REPAIR_NOTE, repairNote + " @ " + fmtTime(System.currentTimeMillis()));
            }
            e.apply();
        } catch (Throwable ignored) {
        }
    }

    private static String summaryLine(Report r) {
        return "通过 " + r.passed + "/" + r.total
                + (r.failCount() > 0 ? " · 异常 " + r.failCount() : "")
                + "（可修复 " + r.fixable + " / 需适配 " + r.needAdapt + "）"
                + (r.hints > 0 ? " · 提示 " + r.hints : "");
    }

    /** 上次自检时间（进程重启后仍可读），0 表示还没存过。 */
    public static long savedTime() {
        try {
            SharedPreferences p = prefsOrNull();
            return p == null ? 0L : p.getLong(PREF_REPORT_TIME, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 上次自检摘要，没有则空串。 */
    public static String savedSummary() {
        try {
            SharedPreferences p = prefsOrNull();
            String s = p == null ? "" : p.getString(PREF_REPORT_SUMMARY, "");
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 上次自检完整文本报告（用于复制/查看），没有则空串。 */
    public static String savedText() {
        try {
            SharedPreferences p = prefsOrNull();
            String s = p == null ? "" : p.getString(PREF_REPORT_TEXT, "");
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 最近一次修复记录（落盘），没有则空串。 */
    public static String savedRepairNote() {
        try {
            SharedPreferences p = prefsOrNull();
            String s = p == null ? "" : p.getString(PREF_REPAIR_NOTE, "");
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 纯文本报告（带 ✅ / ❌ / ⚠️ 前缀，可直接复制发给开发者）。 */
    public static String reportText(Report r) {
        if (r == null) {
            return "抖牛模块还没生成过自检报告";
        }
        StringBuilder sb = new StringBuilder(2048);
        sb.append("抖牛模块自检报告\n");
        sb.append("模块 v").append(BuildConfig.VERSION_NAME)
                .append("（").append(BuildConfig.VERSION_CODE).append("）\n");
        if (!sPkg.isEmpty()) {
            sb.append("宿主 ").append(sPkg).append(" ").append(hostLabel(sPkg))
                    .append(" v").append(sVersionName.isEmpty() ? "?" : sVersionName)
                    .append("（").append(sVersionCode).append("）\n");
        }
        sb.append("时间 ").append(fmtTime(r.time))
                .append(" · 耗时 ").append(r.durationMs).append("ms\n");
        sb.append("结论 ").append(summaryLine(r)).append("\n");
        String note = sRepairNote;
        if ((note == null || note.isEmpty())) {
            note = savedRepairNote();
        }
        if (note != null && !note.isEmpty()) {
            sb.append("修复 ").append(note).append("\n");
        }
        for (String sec : SECTIONS) {
            boolean head = false;
            for (Item it : r.items) {
                if (!sec.equals(it.section)) {
                    continue;
                }
                if (!head) {
                    head = true;
                    sb.append("\n【").append(sec).append("】\n");
                }
                String mark;
                if (it.hint) {
                    mark = "⚠️";
                } else if (it.ok) {
                    mark = "✅";
                } else {
                    mark = "❌";
                }
                sb.append(mark).append(" ").append(it.label);
                if (!it.ok && !it.hint && it.fixable) {
                    sb.append("（可修复）");
                }
                if (!it.detail.isEmpty()) {
                    sb.append("：").append(it.detail);
                }
                sb.append('\n');
                if ((!it.ok || it.hint) && !it.advice.isEmpty()) {
                    sb.append("   建议：").append(it.advice).append('\n');
                }
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // 异步执行
    // ------------------------------------------------------------------

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static volatile Report sLast;
    private static volatile String sRepairNote = "";
    private static volatile int sGeneration;

    public static Report last() {
        return sLast;
    }

    public static boolean running() {
        return RUNNING.get();
    }

    public static int generation() {
        return sGeneration;
    }

    public static String repairNote() {
        return sRepairNote;
    }

    /**
     * 后台跑一次自检（repair=true 时先重放失败安装，再检测一遍）。
     * 已经在跑就忽略；结果在主线程回调 onDone（可传 null）。
     */
    public static void runAsync(final Context ctx, final boolean repair, final Runnable onDone) {
        if (!RUNNING.compareAndSet(false, true)) {
            return;
        }
        sGeneration++;
        sLast = null;
        sRepairNote = "";
        Thread t = new Thread(() -> {
            try {
                Report r;
                String repairNote = null;
                if (repair) {
                    Report before = build();
                    String result = doRepair();
                    r = build();
                    repairNote = composeRepairNote(before, r, result);
                    sRepairNote = repairNote;
                    Logs.add("模块自检·修复 " + repairNote);
                } else {
                    r = build();
                }
                sLast = r;
                persistReport(r, repairNote);
                Logs.add("模块自检 " + (repair ? "修复后 " : "") + "通过 " + r.passed + "/" + r.total
                        + " · 耗时 " + r.durationMs + "ms"
                        + (r.failCount() > 0 ? " · 异常 " + r.failCount() : "")
                        + (r.hints > 0 ? " · 提示 " + r.hints : ""));
            } catch (Throwable t2) {
                Log.e(TAG, "自检执行异常", t2);
                List<Item> fallback = new ArrayList<>();
                fallback.add(new Item(SEC_MODULE, "自检执行", false,
                        "自检过程异常：" + t2, "把这条日志反馈给开发者", false));
                sLast = new Report(fallback, System.currentTimeMillis(), 0L);
            } finally {
                RUNNING.set(false);
                sGeneration++;
                if (onDone != null) {
                    MAIN.post(onDone);
                }
            }
        }, "doudi-selfcheck");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------
    // 检查主流程
    // ------------------------------------------------------------------

    private static Report build() {
        long t0 = SystemClock.elapsedRealtime();
        List<Item> items = new ArrayList<>();
        moduleItems(items);
        versionItems(items);
        featureItems(items);
        runtimeItems(items);
        aliveItems(items);
        anchorItems(items);
        dexItems(items);
        envItems(items);
        return new Report(items, System.currentTimeMillis(), SystemClock.elapsedRealtime() - t0);
    }

    private static void moduleItems(List<Item> out) {
        out.add(new Item(SEC_MODULE, "模块版本", true,
                "v" + BuildConfig.VERSION_NAME + "（versionCode " + BuildConfig.VERSION_CODE
                        + "）· 构建 " + BuildConfig.BUILD_TIME,
                "", false));
        if (sApi > 0) {
            out.add(new Item(SEC_MODULE, "Xposed 接口", true,
                    "libxposed API " + sApi
                            + (sFwName.isEmpty() ? "" : " · " + sFwName
                            + (sFwVer.isEmpty() ? "" : " " + sFwVer)),
                    "", false));
        } else {
            out.add(new Item(SEC_MODULE, "Xposed 接口", false,
                    "没有读到框架信息（模块可能没有注入到宿主进程）",
                    "在框架管理器里确认模块已启用、作用域已勾选宿主，然后重启宿主", false));
        }
        String pkg = sPkg.isEmpty() ? DouDiModule.hostPackage() : sPkg;
        boolean known = !pkg.isEmpty() && DouDiModule.isTarget(pkg);
        out.add(new Item(SEC_MODULE, "注入宿主", known,
                (pkg.isEmpty() ? "未知" : pkg) + "（" + hostLabel(pkg) + "）",
                known ? "" : "当前包名不在模块支持列表内", false));
        out.add(new Item(SEC_MODULE, "注入进程", true,
                (sProcess.isEmpty() ? "未知" : sProcess)
                        + (sProcess.contains(":") ? "（子进程）" : "（主进程）"),
                "", false));
    }

    private static void versionItems(List<Item> out) {
        if (!sHostAttached || sPkg == null || sPkg.isEmpty()) {
            out.add(new Item(SEC_VERSION, "宿主信息", false,
                    "还没有拿到宿主版本信息（模块未注入，或宿主仍在启动流程中）",
                    "重启宿主后从宿主内打开面板，再点「重新检测」", false));
            return;
        }
        boolean allowed = !sGateKnown || VersionGate.allowed(sPkg, sVersionCode);
        boolean probed = sGateKnown && VersionGate.probed(sPkg, sVersionCode);
        String gate;
        if (!sGateKnown) {
            gate = "未读到版本号（版本闸门按放行处理）";
        } else if (probed) {
            gate = "实测版本，完全放行";
        } else if (allowed) {
            gate = DouDiModule.isHongguo() ? "7.x 兼容放行（未实测小版本）" : "41.x 兼容放行（未实测小版本）";
        } else {
            gate = "拒绝注入：不在支持范围";
        }
        out.add(new Item(SEC_VERSION, "宿主版本", allowed,
                (sVersionName.isEmpty() ? "?" : sVersionName) + "（" + sVersionCode + "）· " + gate,
                allowed ? "" : "当前版本不在实测/兼容区间：等模块更新，或先用实测版本", false));
        out.add(new Item(SEC_VERSION, "支持列表", true, VersionGate.expected(sPkg), "", false));
        out.add(new Item(SEC_VERSION, "功能总闸", true, Features.report(), "", false));

        File apk = sApkPath == null || sApkPath.isEmpty() ? null : new File(sApkPath);
        boolean apkOk = apk != null && apk.isFile() && apk.canRead() && apk.length() > 0;
        out.add(new Item(SEC_VERSION, "宿主 APK", apkOk,
                apkOk ? sApkPath + " · " + fmtBytes(apk.length())
                        : (sApkPath.isEmpty() ? "拿不到宿主 APK 路径" : sApkPath + " 不可读"),
                apkOk ? "" : "拿不到可读的宿主 APK 时，依赖 DexKit / 反射的功能会失效", false));
    }

    private static void featureItems(List<Item> out) {
        List<Rec> snapshot;
        synchronized (REC_LOCK) {
            snapshot = new ArrayList<>(RECS);
        }
        if (snapshot.isEmpty()) {
            out.add(new Item(SEC_FEATURE, "装载回执", false,
                    "本进程还没有任何功能装载记录（模块可能没走到安装流程，或功能总闸把功能全关了）",
                    "确认模块已注入并在宿主里重启一次；改过 doudi_features.txt 的话检查里面写了什么", false));
            return;
        }
        int ok = 0, fail = 0;
        for (Rec r : snapshot) {
            boolean bad = "FAIL".equals(r.status);
            if (bad) {
                fail++;
            } else {
                ok++;
            }
            String detail;
            if (bad) {
                detail = "[" + r.detail + "] 安装抛异常 · " + r.ms + "ms";
            } else if ("RUNNING".equals(r.status)) {
                detail = "安装中…";
            } else {
                detail = "已安装 · " + r.ms + "ms";
            }
            out.add(new Item(SEC_FEATURE, r.label, !bad, detail,
                    bad ? "点「一键修复」原地重放安装；仍失败看下方锚点探测" : "",
                    bad && r.body != null));
        }
        out.add(new Item(SEC_FEATURE, "装载汇总", fail == 0,
                "已尝试安装 " + snapshot.size() + " 项：成功 " + ok + " 项"
                        + (fail > 0 ? " · 失败 " + fail + " 项" : ""),
                fail > 0 ? "可尝试「一键修复」；重放后仍失败说明锚点或类名漂移" : "",
                fail > 0, true));
    }

    // ------------------------------------------------------------------
    // 功能运行状态：开关 × 装载回执 × 运行命中 三方交叉校验
    // ------------------------------------------------------------------

    private static Rec findRec(Map<String, Rec> recs, String installLabel, String label) {
        if (installLabel != null && !installLabel.isEmpty()) {
            Rec exact = recs.get(installLabel);
            if (exact != null) {
                return exact;
            }
            for (Rec r : recs.values()) {
                if (r.label != null && r.label.startsWith(installLabel)) {
                    return r;
                }
            }
        }
        return label == null ? null : recs.get(label);
    }

    private static void restartLive(Live l) {
        String label = l.label;
        l.issue = "";
        l.hits = 0;
        l.hitAtUptime = 0L;
        l.hitDetail = "";
        try {
            if (l.restart != null) {
                l.restart.run();
            }
            Logs.add("模块自检：已重启功能「" + label + "」");
        } catch (Throwable t) {
            String msg = t.getClass().getSimpleName()
                    + (t.getMessage() == null || t.getMessage().isEmpty() ? "" : ": " + t.getMessage());
            l.issue = "重启失败：" + msg;
            Logs.add("模块自检：重启「" + label + "」失败 " + msg);
        }
    }

    private static void runtimeItems(List<Item> out) {
        List<Live> lives;
        synchronized (LIVE_LOCK) {
            lives = new ArrayList<>(LIVES.values());
        }
        if (lives.isEmpty()) {
            out.add(new Item(SEC_RUNTIME, "运行回执", true,
                    "本进程没有登记需要追踪运行状态的功能（功能总闸可能把功能都关了）",
                    "", false, false, true, null));
            return;
        }
        Map<String, Rec> recs = new LinkedHashMap<>();
        synchronized (REC_LOCK) {
            for (Rec r : RECS) {
                recs.put(r.label, r);
            }
        }
        int live = 0, wait = 0, bad = 0, off = 0;
        for (Live l : lives) {
            boolean switchOn;
            try {
                switchOn = l.enabled == null || l.enabled.get();
            } catch (Throwable t) {
                switchOn = false;
            }
            Rec rec = findRec(recs, l.installLabel, l.label);
            boolean installFail = rec != null && "FAIL".equals(rec.status);
            boolean installRunning = rec != null && "RUNNING".equals(rec.status);
            Runnable restartAct = l.restart == null ? null : () -> restartLive(l);
            String lastHit;
            if (l.hits > 0) {
                lastHit = "本进程命中 " + l.hits + " 次 · 最近 " + fmtTime(l.hitAtWall)
                        + (l.hitDetail.isEmpty() ? "" : "（" + l.hitDetail + "）");
            } else if (l.prevHitWall > 0) {
                lastHit = "本进程尚未命中 · 上次命中 " + fmtTime(l.prevHitWall)
                        + (l.prevHitDetail.isEmpty() ? "" : "（" + l.prevHitDetail + "）");
            } else {
                lastHit = "本进程尚未命中";
            }
            if (installFail) {
                bad++;
                out.add(new Item(SEC_RUNTIME, l.label, false,
                        "装载失败：" + rec.detail + " · 开关已开但功能没装上",
                        "点「一键修复」重放安装；仍失败对照下方锚点探测",
                        rec.body != null));
            } else if (!switchOn) {
                off++;
                out.add(new Item(SEC_RUNTIME, l.label, true,
                        "未启用（开关关着）", "", false, false, true, null));
            } else if (!l.issue.isEmpty()) {
                bad++;
                out.add(new Item(SEC_RUNTIME, l.label, false,
                        "运行异常：" + l.issue + " · " + lastHit,
                        restartAct != null
                                ? "点右侧「重启」重新触发该功能；仍异常看日志与下方锚点探测"
                                : "看日志与下方锚点探测；仍异常说明这个版本需要适配",
                        restartAct != null, false, false, restartAct));
            } else if (l.hits > 0) {
                live++;
                out.add(new Item(SEC_RUNTIME, l.label, true,
                        "已生效 · " + lastHit, "", false));
            } else if (installRunning) {
                wait++;
                out.add(new Item(SEC_RUNTIME, l.label, true,
                        "正在安装…", "", false, false, true, restartAct));
            } else {
                wait++;
                out.add(new Item(SEC_RUNTIME, l.label, true,
                        "开关已开，但" + lastHit
                                + "。没用过对应页面属正常；若已在用对应功能仍一直未命中，可能需适配",
                        "进一次对应页面（抖音主界面底栏 / 视频播放页 / 保存一次视频）后再检测；"
                                + (restartAct != null ? "也可点右侧「重启」重新触发" : "一直不命中查下方锚点探测"),
                        false, false, true, restartAct));
            }
        }
        out.add(new Item(SEC_RUNTIME, "功能运行汇总", bad == 0,
                "生效 " + live + " · 待命中 " + wait + " · 未启用 " + off
                        + (bad > 0 ? " · 异常 " + bad : ""),
                bad > 0 ? "先处理上面的运行异常项：可重启的先重启，仍不行对照日志和锚点" : "",
                false, true));
    }

    // ------------------------------------------------------------------
    // 退出原因与主线程卡顿取证
    // ------------------------------------------------------------------

    private static void aliveItems(List<Item> out) {
        String exitLog = ExitReasonRecorder.logText();
        if (exitLog.isEmpty()) {
            out.add(new Item(SEC_ALIVE, "上次退出原因", true,
                    ExitReasonRecorder.unavailableReason(),
                    "", false, false, true, null));
        } else {
            boolean severe = ExitReasonRecorder.recentSevere();
            out.add(new Item(SEC_ALIVE, "上次退出原因", !severe, exitLog,
                    severe ? "宿主近 24 小时内有异常退出（崩溃/ANR/低内存）：先看是不是刚开的功能导致，"
                            + "关掉后复测；仍复现把日志发给开发者" : "",
                    false));
        }
        boolean wdOn = MainThreadWatchdog.isInstalled();
        boolean slow = MainThreadWatchdog.recentSlow();
        out.add(new Item(SEC_ALIVE, "主线程看门狗", !slow,
                MainThreadWatchdog.summaryText(),
                slow ? "近 24 小时出现过 ≥8 秒主线程卡顿：上面是抓到的堆栈，"
                        + "先排查是否某个功能在轮询/扫整棵树"
                        : "",
                false, false, !wdOn, null));
    }

    // ------------------------------------------------------------------
    // 锚点探测（运行时）
    // ------------------------------------------------------------------

    private static final class Probe {
        final String label;
        final List<String> classes;
        final String advice;

        Probe(String label, String advice, String... classes) {
            this.label = label;
            this.advice = advice;
            this.classes = Arrays.asList(classes);
        }
    }

    private static List<Probe> probes() {
        List<Probe> p = new ArrayList<>();
        String generic = "该锚点对应功能会失效：先在宿主里打开相关页面（聊天/评论/播放/设置）再重新检测；仍缺失说明宿主改了类名，需要适配";
        if (DouDiModule.isHongguo()) {
            p.add(new Probe("账号依赖 NsCommonDepend", generic,
                    "com.dragon.read.NsCommonDepend"));
            p.add(new Probe("账号管理 AcctManager", generic,
                    "com.dragon.read.user.AcctManager"));
            p.add(new Probe("Gson", generic, "com.google.gson.Gson"));
            p.add(new Probe("广告配置入口 AdAbSettingsHelper", generic,
                    "com.dragon.read.component.biz.impl.absettings.AdAbSettingsHelper"));
            p.add(new Probe("会员 PrivilegeManager", generic,
                    "com.dragon.read.component.biz.impl.privilege.PrivilegeManager"));
            p.add(new Probe("会员 NsVipImpl", generic,
                    "com.dragon.read.component.biz.impl.NsVipImpl"));
            p.add(new Probe("设置页 SettingsActivity", generic,
                    "com.dragon.read.component.biz.impl.mine.settings.SettingsActivity"));
            p.add(new Probe("设置条目模型 pr6.e", generic, "pr6.e"));
            p.add(new Probe("设置点击接口 pr6.a", generic, "pr6.a"));
            p.add(new Probe("设置行 ViewHolder pr6.d", generic, "pr6.d"));
            p.add(new Probe("KMP 设置回退 ki4.v", generic, "ki4.v"));
            p.add(new Probe("KMP 设置列表 ki4.h", generic, "ki4.h"));
            return p;
        }
        // 抖音 / 极速版 / 火山版 / 抖音精选
        p.add(new Probe("IM 消息模型 Message", generic, MessageClass.candidates()));
        p.add(new Probe("IM 消息服务 IImMessageService", generic,
                "com.ss.android.ugc.aweme.im.service.service.IImMessageService"));
        p.add(new Probe("IM 客户端 IMClient", generic,
                "com.bytedance.im.core.client.IMClient"));
        p.add(new Probe("OkHttp", generic, "okhttp3.HttpUrl"));
        p.add(new Probe("RecyclerView", generic,
                "androidx.recyclerview.widget.RecyclerView"));
        if (!DouDiModule.isCoreHost()) {
            p.add(new Probe("评论模型 Comment", generic,
                    "com.ss.android.ugc.aweme.comment.model.Comment"));
            p.add(new Probe("视频播放引擎 TTVideoEngine", generic,
                    "com.ss.ttvideoengine.TTVideoEngine"));
        }
        if (DouDiModule.isLite()) {
            p.add(new Probe("Lynx 引擎 LynxView", generic, "com.lynx.tasm.LynxView"));
        }
        return p;
    }

    private static void anchorItems(List<Item> out) {
        if (sLoader == null) {
            out.add(new Item(SEC_ANCHOR, "锚点探测", false,
                    "当前进程拿不到宿主 ClassLoader，无法做运行时探测",
                    "从宿主内打开模块面板后再检测", false));
            return;
        }
        List<Probe> ps = probes();
        int ok = 0, missing = 0;
        List<String> miss = new ArrayList<>();
        for (Probe p : ps) {
            String hit = null;
            for (String name : p.classes) {
                try {
                    Class.forName(name, false, sLoader);
                    hit = name;
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (hit != null) {
                ok++;
                // 命中只打勾，不展示具体类名（失败时才展开细节与建议）
                out.add(new Item(SEC_ANCHOR, p.label, true, "", "", false));
            } else {
                missing++;
                miss.add(p.label);
                out.add(new Item(SEC_ANCHOR, p.label, false,
                        "未找到（候选 " + p.classes.size() + " 个：" + join(p.classes, " / ") + "）",
                        p.advice, false));
            }
        }
        out.add(new Item(SEC_ANCHOR, "探测汇总", missing == 0,
                "可解析 " + ok + " 条 · 缺失 " + missing + " 条 / 共 " + ps.size() + " 条"
                        + (miss.isEmpty() ? "" : "；缺失：" + join(miss, "、")),
                missing == 0 ? "" : "缺失项对应功能会失效：打开相关页面后再测；一直缺失说明需要适配新版本",
                false, true));
    }

    // ------------------------------------------------------------------
    // DEX 适配
    // ------------------------------------------------------------------

    private static void dexItems(List<Item> out) {
        String dkPath = DexKit.path();
        String apkPath = dkPath != null && !dkPath.isEmpty() ? dkPath : sApkPath;
        File apkFile = apkPath == null || apkPath.isEmpty() ? null : new File(apkPath);
        boolean apkReadable = apkFile != null && apkFile.isFile() && apkFile.canRead();

        if (DexKit.ready()) {
            boolean same = sApkPath == null || sApkPath.isEmpty() || sApkPath.equals(dkPath);
            out.add(new Item(SEC_DEX, "DexKit 引擎", same,
                    "已创建共享 bridge · " + dkPath + " · 创建耗时 " + DexKit.createMs() + "ms",
                    same ? "" : "DexKit 绑定的 APK 与宿主不一致，重启宿主可恢复", false));
        } else {
            out.add(new Item(SEC_DEX, "DexKit 引擎", apkReadable,
                    "按需初始化：尚未创建（首次用到 DexKit 的功能时才建）"
                            + (apkReadable ? " · 宿主 APK 可读" : " · 宿主 APK 不可读"),
                    apkReadable ? "" : "拿不到可读的宿主 APK，依赖 DexKit 的功能会失效", false));
        }

        // 宿主 APK 的 classes*.dex 分包体检（只读 zip 目录，不解压 dex 内容）
        if (!apkReadable) {
            out.add(new Item(SEC_DEX, "宿主 DEX 分包", false,
                    "没有可读的宿主 APK 路径", "重启宿主后重新检测", false));
        } else {
            int dexCount = 0;
            long dexBytes = 0;
            String err = null;
            try (ZipFile zip = new ZipFile(apkFile)) {
                Enumeration<? extends ZipEntry> en = zip.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    String n = e.getName();
                    if (n.startsWith("classes") && n.endsWith(".dex") && n.indexOf('/') < 0) {
                        dexCount++;
                        dexBytes += Math.max(0L, e.getSize());
                    }
                }
            } catch (Throwable t) {
                err = t.getClass().getSimpleName();
            }
            boolean ok = err == null && dexCount > 0;
            out.add(new Item(SEC_DEX, "宿主 DEX 分包", ok,
                    err != null ? "读取 APK 失败：" + err
                            : "classes*.dex " + dexCount + " 个 · 共 " + fmtBytes(dexBytes)
                            + " · APK " + fmtBytes(apkFile.length()),
                    ok ? "" : "APK 不可读或没有 dex 条目：确认宿主 APK 路径有效、未被加固拆包", false));
        }

        // DexKit 查询统计
        boolean noFail = DexKit.fails() == 0;
        long q = DexKit.queries();
        StringBuilder stat = new StringBuilder();
        stat.append("查询 ").append(q).append(" 次");
        if (DexKit.fails() > 0) {
            stat.append("（失败 ").append(DexKit.fails()).append(" 次）");
        }
        if (q > 0) {
            stat.append(" · 最近 ").append(DexKit.lastQueryMs()).append("ms / 命中 ")
                    .append(DexKit.lastHits() < 0 ? "?" : String.valueOf(DexKit.lastHits()))
                    .append(" 个 · 累计 ").append(DexKit.totalQueryMs()).append("ms");
        } else {
            stat.append(" · 尚未查询");
        }
        out.add(new Item(SEC_DEX, "DexKit 查询统计", noFail, stat.toString(),
                noFail ? "" : "DexKit native 查询抛错：多为宿主 APK 不可读或升级后锚点变化；重启宿主再试，仍失败看锚点探测",
                false));

        out.add(new Item(SEC_DEX, "索引与缓存策略", true,
                "全进程共享单个 DexKit bridge，索引只建一次；查询加全局锁串行执行，"
                        + "避免并发访问 native 结构崩溃；结果随进程存活。",
                "", false));
    }

    // ------------------------------------------------------------------
    // 运行环境与存储
    // ------------------------------------------------------------------

    private static void envItems(List<Item> out) {
        String abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?";
        out.add(new Item(SEC_ENV, "设备与系统", true,
                Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE
                        + " (API " + Build.VERSION.SDK_INT + ") · " + abi,
                "", false));
        SharedPreferences prefs = null;
        try {
            prefs = Config.prefs();
        } catch (Throwable ignored) {
        }
        if (prefs instanceof DurablePrefs) {
            DurablePrefs d = (DurablePrefs) prefs;
            File f = new File(d.path());
            out.add(new Item(SEC_ENV, "配置存储", true,
                    "独立 JSON 文件 · " + d.path()
                            + (f.exists() ? " · " + fmtBytes(f.length()) : " · 尚未创建"),
                    "", false));
        } else {
            out.add(new Item(SEC_ENV, "配置存储", prefs != null,
                    prefs != null ? "宿主 SharedPreferences（外部目录不可用时的兜底）"
                            : "配置存储不可用（prefs 为 null）",
                    prefs != null ? "兜底模式下多进程可能不同步，重启宿主后建议复查" 
                            : "确认宿主已拿到存储权限 / 外部媒体目录可写", false));
        }
        int lines = 0;
        try {
            String dump = Logs.dump();
            if (dump != null) {
                lines = dump.split("\n").length;
            }
        } catch (Throwable ignored) {
        }
        out.add(new Item(SEC_ENV, "日志缓冲", true,
                "内存日志 " + lines + " 行（「日志」页可看；钱相关/群回复另存 doudi_money.txt）",
                "", false));
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    public static String hostLabel(String pkg) {
        if (DouDiModule.PKG_LITE.equals(pkg)) {
            return "抖音极速版";
        }
        if (DouDiModule.PKG_HUOSHAN.equals(pkg)) {
            return "抖音火山版";
        }
        if (DouDiModule.PKG_YUMME.equals(pkg)) {
            return "抖音精选版";
        }
        if (DouDiModule.PKG_HONGGUO.equals(pkg)) {
            return "红果免费短剧";
        }
        if (DouDiModule.PKG_DOUYIN.equals(pkg)) {
            return "抖音";
        }
        return "未知宿主";
    }

    public static String fmtBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + "B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1fKB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0));
    }

    public static String fmtTime(long millis) {
        try {
            return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
                    .format(new Date(millis));
        } catch (Throwable t) {
            return "?";
        }
    }

    public static String fmtDuration(long ms) {
        if (ms < 1000L) {
            return ms + "ms";
        }
        return String.format(Locale.US, "%.1fs", ms / 1000.0);
    }

    private static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) {
                sb.append(sep);
            }
            sb.append(s);
        }
        return sb.toString();
    }
}
