package com.doudi.module.hook;

import android.app.Activity;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.DouDiModule;
import com.doudi.module.util.Logs;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 钱包余额伪装。
 *
 * 思路和微 X 那套「零钱伪装」一样，但抖音这边的数字不是从某个 getBalance() 直接读的，
 * 钱包页是 Lynx/H5 渲染的，最终一定落在若干 TextView 上。所以这里不去逆向整条数据链，
 * 而是挂在「文本设置」这一层：
 *
 *  真实值 12.34  →  TextUtils / TextView.setText("12.34")  →  改写成 888.88  →  上屏
 *
 * 只有满足全部条件才改写：
 *   1. 当前前台 Activity 是钱包/资产相关页面；
 *   2. 文本整体就是一个金额（允许前置 ￥ / ¥，允许千分位，最多两位小数）；
 *   3. 这个金额和刚才「读到的真实值」对得上（浮动模式下按比例容错）。
 *
 * 第 3 条是关键：钱包页上同时有「总资产 0.00」「钻石 0」「可提现 0.00」「账单 ¥25.00」，
 * 只按数值改会把账单、优惠券一起改掉，一眼就假。所以先记下真实余额，再只替换它。
 */
public final class BalanceMask {

    private static final String TAG = "DouDi/Balance";

    /** 调试开关：打开后会把钱包页上带数字的 TextView 全部打到日志里，用来核对真实余额落在哪个控件。 */
    /**
     * 诊断开关：只在自己调试钱包页采样时打开。
     *
     * 打开后每次 wallet 文本绘制都会做字符串采样并写日志，绘制路径是每帧上千次调用，
     * 开着会让钱包页明显掉帧，所以发布版必须是 false。
     */
    private static final boolean DEBUG = false;

    /** 钱包类页面的 Activity 名关键字（小写匹配）。 */
    private static final String[] WALLET_ACTIVITY_KEYS = {
            "wallet", "pay", "balance", "asset", "cash", "withdraw",
            // 「总资产」详情页实测就是 com.ss.android.ugc.aweme/.bullet.ui.BulletContainerActivity，
            // 类名里完全没有 wallet/asset，只能单独认。
            "bullet", "totalasset", "assetdetail", "property", "capital", "finance",
            // 抖音的通用 Lynx 容器。钱包里的二级页（生活缴费、总资产详情等）
            // 都跑在 AnnieXHostActivity 里，类名同样没有 wallet 字样。
            "anniex",
    };

    /**
     * 金额文本：可带货币符号/正负号，可带千分位，1-2 位小数或无小数。
     * Canvas 路径上 Lynx 可能把「¥0.00」或「0.00元」当成单个字符串画出来，两种都要认。
     */
    private static final Pattern MONEY = Pattern.compile(
            "^\\s*([￥¥+\\-]?)\\s*(\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)\\s*(万|元)?\\s*$");

    private static final Pattern HEAD = Pattern.compile("^\\s*([￥¥+\\-]?)\\s*");
    private static final Pattern TAIL = Pattern.compile("\\s*(万|元)?\\s*$");

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 已知的真实余额（分）。-1 表示还没采到。 */
    private static volatile long realCents = -1L;

    /** 最近一次改写的时间，用来避免日志刷屏。 */
    private static volatile long lastLogAt = 0L;

    private static volatile String foreground = "";

    /** 上一次我们自己写上去的伪造值（分）。页面重绘时原样传回来，不能当成真实余额再算一遍。 */
    private static volatile long lastMaskedCents = -1L;

    /** Canvas 改写开关的缓存：只在页面切换 / 配置变更时重算，绘制路径上只读它。 */
    private static volatile boolean canvasMaskOn = false;

    private static final java.util.concurrent.atomic.AtomicInteger MISSES =
            new java.util.concurrent.atomic.AtomicInteger();

    private BalanceMask() {
    }

    public static void install(XposedModule module, XposedModuleInterface.PackageReadyParam param) {
        try {
            installSetText(module);
            installCanvasText(module);
            installTracker(module, param.getClassLoader());
            // 这里的「开启/关闭」只代表安装瞬间读到的状态：
            // onPackageReady 阶段 Application 还没建出来，Config 还拿不到宿主沙盒，
            // 所以这一行显示「关闭」是正常的，真正是否生效看进钱包页之后的状态。
            Logs.add("余额伪装已挂接（安装时配置=" + (Config.balanceMasked() ? "开启" : "待读取") + "）");
        } catch (Throwable t) {
            Log.e(TAG, "余额伪装安装失败", t);
            Logs.error("余额伪装安装失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 抖音钱包页是 Lynx 动态化模板（caijing_lynx_wallet_home_v4），
     * 整页只有一个 LynxView，文字由引擎直接画在 Canvas 上，**没有任何 TextView**，
     * 所以只挂 TextView#setText 永远不会命中（这正是「面板开了但总资产不变」的真正原因）。
     *
     * 这里补上 Canvas 的文字绘制入口：Lynx 的文本最终一定落到下面四个方法之一。
     * 命中后把「等于真实余额」的那串数字换掉，再按原坐标画出去。
     */
    private static void installCanvasText(XposedModule module) {
        int hooked = 0;
        // drawText(String text, float x, float y, Paint paint)
        hooked += hookCanvas(module, "drawText",
                new Class<?>[]{String.class, float.class, float.class, Paint.class},
                new TextReader() {
                    @Override
                    public String read(Object[] args) {
                        Object value = args[0];
                        if (!(value instanceof String)) {
                            return null;
                        }
                        String text = (String) value;
                        // 整串就是一个金额才值得往下走，避免每帧都对所有文字做正则。
                        return MONEY.matcher(text).matches() ? text : null;
                    }

                    @Override
                    public String readRaw(Object[] args) {
                        Object value = args[0];
                        return value instanceof String ? (String) value : null;
                    }
                },
                (args, masked) -> new Object[]{masked, args[1], args[2], args[3]});

        // drawText(CharSequence text, int start, int end, float x, float y, Paint paint)
        hooked += hookCanvas(module, "drawText",
                new Class<?>[]{CharSequence.class, int.class, int.class, float.class, float.class, Paint.class},
                new TextReader() {
                    @Override
                    public String read(Object[] args) {
                        String slice = readRaw(args);
                        return slice != null && MONEY.matcher(slice).matches() ? slice : null;
                    }

                    @Override
                    public String readRaw(Object[] args) {
                        Object value = args[0];
                        if (!(value instanceof CharSequence)) {
                            return null;
                        }
                        int start = (Integer) args[1];
                        int end = (Integer) args[2];
                        String all = value.toString();
                        if (start < 0 || end > all.length() || start >= end) {
                            return null;
                        }
                        return all.substring(start, end);
                    }
                },
                (args, masked) -> new Object[]{masked, 0, masked.length(),
                        args[3], args[4], args[5]});

        // drawText(char[] text, int index, int count, float x, float y, Paint paint)
        hooked += hookCanvas(module, "drawText",
                new Class<?>[]{char[].class, int.class, int.class, float.class, float.class, Paint.class},
                new TextReader() {
                    @Override
                    public String read(Object[] args) {
                        String slice = readRaw(args);
                        return slice != null && MONEY.matcher(slice).matches() ? slice : null;
                    }

                    @Override
                    public String readRaw(Object[] args) {
                        Object value = args[0];
                        if (!(value instanceof char[])) {
                            return null;
                        }
                        int index = (Integer) args[1];
                        int count = (Integer) args[2];
                        char[] chars = (char[]) value;
                        if (index < 0 || count <= 0 || index + count > chars.length) {
                            return null;
                        }
                        return new String(chars, index, count);
                    }
                },
                (args, masked) -> new Object[]{masked.toCharArray(), 0, masked.length(),
                        args[3], args[4], args[5]});

        // drawTextRun(char[] text, int index, int count, int contextIndex, int contextCount, float x, float y, boolean isRtl, Paint paint)
        //
        // 注意：Lynx 的文字是走 StaticLayout 分段绘制的，index 往往不是 0，
        // 之前要求 index==0 && count==全长，等于把绝大多数调用直接放过了。
        // 这里改成「取出 index..index+count 这一段，看它自己是不是一个完整金额」。
        hooked += hookCanvas(module, "drawTextRun",
                new Class<?>[]{char[].class, int.class, int.class, int.class, int.class,
                        float.class, float.class, boolean.class, Paint.class},
                new TextReader() {
                    @Override
                    public String read(Object[] args) {
                        String slice = readRaw(args);
                        return slice != null && MONEY.matcher(slice).matches() ? slice : null;
                    }

                    @Override
                    public String readRaw(Object[] args) {
                        Object value = args[0];
                        if (!(value instanceof char[])) {
                            return null;
                        }
                        int index = (Integer) args[1];
                        int count = (Integer) args[2];
                        char[] chars = (char[]) value;
                        if (index < 0 || count <= 0 || index + count > chars.length) {
                            return null;
                        }
                        return new String(chars, index, count);
                    }
                },
                (args, masked) -> new Object[]{masked.toCharArray(), 0, masked.length(),
                        0, masked.length(), args[5], args[6], args[7], args[8]});

        Logs.add("余额伪装：文字绘制入口挂接 " + hooked + " 处（Canvas + RecordingCanvas）");
    }

    /**
     * 从 hook 参数里取出这次要画的文字。
     * read() 只返回「整段就是一个金额」的那些；readRaw() 无条件返回原始切片，仅供诊断采样。
     */
    private interface TextReader {
        String read(Object[] args);

        /** 无条件取出原始文本切片（不做金额判定），用于诊断。 */
        default String readRaw(Object[] args) {
            return null;
        }
    }

    private interface ArgBuilder {
        Object[] build(Object[] args, String masked);
    }

    private static int hookCanvas(XposedModule module, String name, Class<?>[] types,
                                  TextReader reader, ArgBuilder builder) {
        // 要挂的不止 android.graphics.Canvas。
        //
        // 硬件加速下 Lynx 实际用的是 RecordingCanvas，而 drawText 这一族方法
        // 并不是在 RecordingCanvas 自己身上声明的 —— 它在 BaseCanvas 里。
        // 继承链是：RecordingCanvas -> BaseRecordingCanvas -> BaseCanvas。
        // 之前只挂 Canvas 和 RecordingCanvas，两头都落空（各 0 命中），
        // 真正需要挂的是 BaseCanvas：软绘的 Canvas 和硬绘的 RecordingCanvas
        // 最终都落到它身上。
        Class<?>[] classes = {
                android.graphics.Canvas.class,
                android.graphics.RecordingCanvas.class,
                resolve("android.graphics.BaseCanvas"),
                resolve("android.graphics.BaseRecordingCanvas"),
        };
        int hooked = 0;
        for (Class<?> owner : classes) {
            if (owner != null) {
                hooked += hookCanvasOn(module, owner, name, types, reader, builder);
            }
        }
        return hooked;
    }

    /** BaseCanvas 是 @hide 类，按名字取，取不到就跳过（不影响其它入口）。 */
    private static Class<?> resolve(String name) {
        try {
            return Class.forName(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int hookCanvasOn(XposedModule module, Class<?> owner, String name, Class<?>[] types,
                                    TextReader reader, ArgBuilder builder) {
        try {
            Method method = owner.getDeclaredMethod(name, types);
            method.setAccessible(true);
            String label = owner.getSimpleName() + "#" + name + "/" + types.length;
            module.hook(method).intercept((XposedInterface.Chain chain) -> {
                if (DEBUG) {
                    sample(chain, types, reader);
                }
                if (!maskActive()) {
                    return chain.proceed();
                }
                Object[] args = new Object[types.length];
                for (int i = 0; i < types.length; i++) {
                    args[i] = chain.getArg(i);
                }
                String text;
                try {
                    text = reader.read(args);
                } catch (Throwable t) {
                    return chain.proceed();
                }
                if (text == null) {
                    return chain.proceed();
                }
                String masked;
                try {
                    masked = maskText(null, text);
                } catch (Throwable t) {
                    return chain.proceed();
                }
                if (masked == null) {
                    return chain.proceed();
                }
                HITS.incrementAndGet();
                if (DEBUG) {
                    // 绘制路径每帧都会走到这里，日志本身出错绝不能让它带着宿主一起崩。
                    try {
                        Logs.add("余额伪装命中 " + label + "：" + text.trim() + " → " + masked.trim());
                    } catch (Throwable ignored) {
                    }
                }
                Object[] built;
                try {
                    built = builder.build(args, masked);
                } catch (Throwable t) {
                    return chain.proceed();
                }
                // proceed 只调一次。早期写法在 catch 里又 proceed 了一遍：
                // 一是同一帧把原方法执行两次（画面出现重影），二是第二次异常
                // 完全没人接，直接掀掉宿主。异常该原样上抛就让它上抛。
                return chain.proceed(built);
            });
            Logs.add("余额伪装：挂上 " + label);
            return 1;
        } catch (Throwable t) {
            // 每台机器 ROM 版本不同，缺方法很正常，不算错误。
            return 0;
        }
    }

    /** 已经成功改写过的绘制次数，用于判断「挂上了但没命中」。 */
    private static final java.util.concurrent.atomic.AtomicInteger HITS =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 诊断用的采样集合：记录钱包页上被画出来的短字符串。 */
    private static final java.util.Set<String> SAMPLES =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private static final java.util.concurrent.atomic.AtomicInteger CALLS =
            new java.util.concurrent.atomic.AtomicInteger();

    private static volatile long lastSampleLog = 0L;

    /**
     * 采样 Lynx 实际绘制出来的文字。
     *
     * 之所以需要这一步：钱包页是 Lynx 自绘，TextView 一个都没有，我们完全看不到文本内容。
     * 只有把「引擎真正拿去画的字符串」打出来，才能判断「总资产 0.00」是单独一段，
     * 还是和标签拼在同一行里（若是后者，MONEY 正则永远匹配不上，必须改成子串替换）。
     */
    private static void sample(XposedInterface.Chain chain, Class<?>[] types, TextReader reader) {
        int n = CALLS.incrementAndGet();
        // 先节流再判页面：isWalletName 有字符串分配，放在前面等于每次绘制都跑一遍。
        if ((n & 0xFF) != 0) {
            return;
        }
        if (!isWalletForeground()) {
            return;
        }
        String text;
        try {
            Object[] args = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                args[i] = chain.getArg(i);
            }
            text = reader.readRaw(args);
        } catch (Throwable t) {
            return;
        }
        if (text == null) {
            return;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.length() > 24) {
            return;
        }
        boolean worthy = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= '0' && c <= '9') {
                worthy = true;
                break;
            }
        }
        if (!worthy) {
            return;
        }
        boolean added = SAMPLES.add(trimmed);
        long now = System.currentTimeMillis();
        if (added && now - lastSampleLog > 800) {
            lastSampleLog = now;
            Log.i("BalDiag", "画出的文字: " + trimmed);
        }
    }

    /** 高频调用路径上的快速判断：只读缓存，不做任何字符串处理或分配。 */
    private static boolean maskActive() {
        return canvasMaskOn;
    }

    /**
     * 刷新「当前是否该改写绘制文本」的缓存。
     * Canvas#drawText 每帧会被调用上千次，不能在里面做 toLowerCase / prefs 读取，
     * 所以把判定结果缓存下来，只在页面切换、配置变更时重算。
     */
    private static void refreshActive() {
        boolean on = false;
        try {
            on = Config.balanceMasked() && isWalletName(foreground);
        } catch (Throwable ignored) {
        }
        canvasMaskOn = on;
        if (DEBUG) {
            Log.i("BalDiag", "refreshActive on=" + on + " masked=" + Config.balanceMasked()
                    + " fg=" + foreground + " fixed=" + Config.balanceFixed()
                    + " offset=" + Config.balanceOffset());
        }
    }

    /**
     * 配置刚改完 / 页面刚切换时，把当前状态打出来，方便定位「到底卡在哪一步」。
     */
    public static void report(String reason) {
        try {
            Logs.add("余额伪装状态(" + reason + ")："
                    + (Config.balanceMasked() ? "已配置" : "未配置")
                    + " 固定=" + (Config.balanceFixed() < 0 ? "无" : formatCents(Config.balanceFixed()))
                    + " 偏移=" + formatCents(Config.balanceOffset())
                    + " 页面=" + (foreground.isEmpty() ? "未知" : foreground)
                    + " 改写生效=" + (canvasMaskOn ? "是" : "否")
                    + " 命中次数=" + HITS.get());
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 文本改写 ----------------

    private static void installSetText(XposedModule module) {
        // TextView.setText(CharSequence, BufferType) 是三个 setText 重载最终都会走到的那个，
        // 只挂这一个既能全覆盖，又不会重复改写。
        try {
            Method setText = TextView.class.getDeclaredMethod(
                    "setText", CharSequence.class, TextView.BufferType.class);
            setText.setAccessible(true);
            module.hook(setText).intercept((XposedInterface.Chain chain) -> {
                Object raw = chain.getThisObject();
                if (!(raw instanceof TextView)) {
                    return chain.proceed();
                }
                Object arg = chain.getArg(0);
                if (!(arg instanceof CharSequence)) {
                    return chain.proceed();
                }
                String masked;
                try {
                    masked = maskText((TextView) raw, arg.toString());
                } catch (Throwable t) {
                    return chain.proceed();
                }
                if (masked == null) {
                    return chain.proceed();
                }
                // 直接带改过的参数继续走原方法：setText(CharSequence, BufferType) 只有两个参数。
                return chain.proceed(new Object[]{masked, chain.getArg(1)});
            });
            Logs.add("余额伪装：已挂接 TextView#setText");
        } catch (Throwable t) {
            Log.e(TAG, "挂接 setText 失败", t);
            Logs.error("余额伪装：setText 挂接失败 " + t.getClass().getSimpleName());
        }
    }

    /** 返回改写后的文本，null 表示不动。 */
    private static String maskText(TextView view, String text) {
        if (!Config.balanceMasked() || text == null || text.isEmpty()) {
            return null;
        }
        if (text.length() > 20) {
            return null;
        }
        if (!isWalletForeground()) {
            return null;
        }
        Matcher matcher = MONEY.matcher(text);
        if (!matcher.matches()) {
            return null;
        }
        String digits = matcher.group(2);
        boolean hasDecimal = digits.indexOf('.') >= 0;
        BigDecimal value;
        long cents;
        try {
            value = new BigDecimal(digits.replace(",", ""));
            cents = value.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
        } catch (Throwable t) {
            return null;
        }
        String unit = matcher.group(3);
        if (unit != null && !unit.isEmpty()) {
            // 「万 / 元」这种带单位的通常不是余额本体，放过。
            return null;
        }

        // 只有整数（比如「2」「0」这种卡片数、钻石数）大概率不是余额，除非它正好等于真实余额。
        if (!hasDecimal && cents != realCents) {
            return null;
        }
        // 带小数的金额也要和真实余额对得上才改，否则会把「账单 ¥25.00」「优惠券 10.00」一起改掉。
        // 真实值还没采到（realCents<0）时不拦，交给下面的采样逻辑处理。
        if (hasDecimal && realCents >= 0 && cents != realCents) {
            return null;
        }
        // Lynx 自绘路径采不到真实余额（没有 TextView 可扫），此时只能相信面板里的固定值 /
        // 偏移值，否则用户设了 8888 却永远不生效。
        if (hasDecimal && realCents < 0 && Config.balanceFixed() < 0 && Config.balanceOffset() == 0) {
            return null;
        }
        if (hasDecimal && looksLikeTimestampOrVersion(digits, view)) {
            return null;
        }

        // 归集真实的「当前余额」：第一次见到的、带两位小数的金额先当作真实余额候选，
        // 但如果面板里设了固定值，就不需要真实值，直接用。
        if (realCents < 0 && hasDecimal) {
            Config.rememberReal(cents);
            realCents = cents;
            Logs.add("余额伪装：真实余额采样 " + value.toPlainString());
        }

        long target = Config.maskBalance(realCents < 0 ? cents : realCents);
        if (target == cents) {
            return null;
        }
        // 这个文本就是我们上一次写上去的伪造值，页面重绘原样传回来，直接放过，
        // 不然「显示值 → 真实值」会被反复换算，数字会跳。
        if (cents == lastMaskedCents) {
            return null;
        }
        String body = formatCents(target);
        lastMaskedCents = target;
        Matcher lead = HEAD.matcher(text);
        String head = lead.find() ? lead.group() : "";
        Matcher trail = TAIL.matcher(text);
        String tail = trail.find() ? trail.group() : "";
        String out = head + body + tail;

        long now = System.currentTimeMillis();
        if (now - lastLogAt > 1500) {
            lastLogAt = now;
            Logs.add("余额伪装：" + text.trim() + " → " + body);
        }
        return out;
    }

    private static boolean looksLikeTimestampOrVersion(String digits, TextView view) {
        String plain = digits.replace(",", "");
        // 20xx.x / 版本号式的一长串
        if (plain.startsWith("20") && plain.indexOf('.') == 4) {
            return true;
        }
        // 输入框里的内容不动（Canvas 路径没有 view，跳过这项判定）
        if (view == null) {
            return false;
        }
        try {
            if (view.isFocusable() && view.isFocusableInTouchMode() && view.hasFocus()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 金额格式化。抖音的余额一般给两位小数；上千万才用「万」，
     * 免得一长串数字把布局撑破（也免得看着像假的）。
     */
    private static String formatCents(long cents) {
        if (cents >= 100_000_000_00L) {
            BigDecimal wan = BigDecimal.valueOf(cents)
                    .divide(BigDecimal.valueOf(100_0000L), 1, java.math.RoundingMode.DOWN);
            return wan.stripTrailingZeros().toPlainString() + "万";
        }
        return BigDecimal.valueOf(cents)
                .movePointLeft(2)
                .setScale(2, java.math.RoundingMode.HALF_UP)
                .toPlainString();
    }

    // ---------------- 前台页面跟踪 ----------------

    /**
     * 页面跟踪。
     *
     * 这里**不能**用 Application.registerActivityLifecycleCallbacks：
     * 本模块是在 onPackageReady 阶段安装的，那一刻 Application 实例还没创建出来
     * （Config.context() 返回 null），注册会静默失败，foreground 永远是空串，
     * 于是 isWalletForeground() 恒为 false、setText 里的改写每次都提前 return ——
     * 表现就是「面板里开了，余额一点没变」。
     *
     * 改成挂 Instrumentation.callActivityOnResume：它是所有 Activity 恢复的唯一入口，
     * 不受子类 override 影响，也不需要任何 Context。
     */
    private static void installTracker(XposedModule module, ClassLoader classLoader) {
        try {
            Method callOnResume = android.app.Instrumentation.class
                    .getDeclaredMethod("callActivityOnResume", Activity.class);
            callOnResume.setAccessible(true);
            module.hook(callOnResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object arg = chain.getArg(0);
                if (arg instanceof Activity) {
                    onPageResumed((Activity) arg);
                }
                return result;
            });
            // Instrumentation 在「冷启动直接恢复到钱包页」这类场景不一定被调到
            // （极速版就是这样：进程重启后 Activity 直接重建，只有 onResume），
            // 所以再挂一个 Activity#onResume 兜底，两条路都走同一个处理函数。
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            onResume.setAccessible(true);
            module.hook(onResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity) {
                    onPageResumed((Activity) self);
                }
                return result;
            });
            Method callOnCreate = Activity.class.getDeclaredMethod("onCreate",
                    android.os.Bundle.class);
            callOnCreate.setAccessible(true);
            module.hook(callOnCreate).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity
                        && isWalletName(self.getClass().getName())) {
                    WebBalanceMask.apply((Activity) self);
                }
                return result;
            });
            Logs.add("余额伪装：已监听页面切换（Instrumentation + onResume）");
        } catch (Throwable t) {
            Log.w(TAG, "挂接生命周期失败，改用轮询 " + t);
            pollForeground();
        }
    }

    /**
     * 页面切到前台后的统一处理：更新当前页名、按需挂覆盖层 / H5 注入。
     *
     * <p>幂等：重复调用只会重复 attach（内部有 HOOKED 去重），不会叠加覆盖层。
     */
    private static void onPageResumed(Activity activity) {
        String name = activity.getClass().getName();
        boolean changed = !name.equals(foreground);
        foreground = name;
        refreshActive();
        if (isWalletName(name)) {
            // 每次进钱包页都记一条：配置开没开、值是多少。
            // 之前只在「页面变了」时打，页面复用时永远看不到状态，排查很费劲。
            Logs.add("余额伪装：页面 " + name + "（配置="
                    + (Config.balanceMasked() ? "开 " + Config.balanceMaskedValue() : "关") + "）");
            BalanceOverlay.dbg("进入 " + name + " 配置="
                    + (Config.balanceMasked() ? Config.balanceMaskedValue() : "关"));
            rescan(activity);
            // 总资产详情页是 H5（SSWebView），走脚本注入；
            // 钱包首页是 Lynx，走像素覆盖。两套并行，谁适用谁上。
            WebBalanceMask.apply(activity);
            // Lynx 页面没有可改写的文本，只能盖一层自己画的数字。
            // 极速版的钱包页要 2~3 秒才把 ScrollView 布局出来（attach 太早会拿到
            // 0x0 的容器，之后又没有新的 onResume，就永远不重试），
            // 所以这里把重试窗口拉到 3.4 秒。
            for (long delay : new long[]{0, 60, 140, 260, 420, 700, 1100, 1600, 2200, 2800, 3400}) {
                MAIN.postDelayed(() -> {
                    if (!Config.balanceMasked()) {
                        return;
                    }
                    // 两个宿主的钱包页结构不同，实现彻底分开：
                    // 正式版继续用原来的 BalanceOverlay（Lynx + dispatchDraw，刷新天然跟随）；
                    // 极速版走 LiteBalanceOverlay（独立整页层 + 固定比例），
                    // 这样改极速版永远不会波及正式版。
                    if (DouDiModule.isLite()) {
                        LiteBalanceOverlay.install(activity);
                    } else {
                        BalanceOverlay.attach(activity);
                    }
                }, delay);
            }
        } else {
            BalanceOverlay.detach();
            WebBalanceMask.reset();
        }
    }

    /** 拿不到生命周期回调时的兜底：定时问一下顶层 Activity。 */
    private static void pollForeground() {
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    String name = topActivity();
                    if (name != null) {
                        if (!name.equals(foreground)) {
                            foreground = name;
                            if (isWalletName(name)) {
                                Logs.add("余额伪装：进入 " + name);
                            }
                        }
                        if (isWalletName(name)) {
                            rescan(null);
                        }
                    }
                } catch (Throwable ignored) {
                }
                MAIN.postDelayed(this, 2000);
            }
        }, 2000);
    }

    private static String topActivity() {
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Method current = thread.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object instance = current.invoke(null);
            Method top = thread.getDeclaredMethod("currentActivityName");
            top.setAccessible(true);
            Object name = top.invoke(instance);
            return name instanceof String ? (String) name : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 反射取当前顶层 Activity 实例（没有就不强求）。 */
    private static Activity topActivityInstance() {
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Method current = threadClass.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object thread = current.invoke(null);
            if (thread == null) {
                return null;
            }
            java.lang.reflect.Field field = threadClass.getDeclaredField("mActivities");
            field.setAccessible(true);
            Object value = field.get(thread);
            if (!(value instanceof java.util.Map)) {
                return null;
            }
            Activity fallback = null;
            for (Object record : ((java.util.Map<?, ?>) value).values()) {
                if (record == null) {
                    continue;
                }
                java.lang.reflect.Field resumed = null;
                try {
                    resumed = record.getClass().getDeclaredField("resumed");
                    resumed.setAccessible(true);
                    if (!Boolean.TRUE.equals(resumed.get(record))) {
                        continue;
                    }
                } catch (Throwable ignored) {
                }
                java.lang.reflect.Field activityField = record.getClass().getDeclaredField("activity");
                activityField.setAccessible(true);
                Object activity = activityField.get(record);
                if (activity instanceof Activity) {
                    return (Activity) activity;
                }
                if (fallback == null) {
                    fallback = (Activity) activity;
                }
            }
            return fallback;
        } catch (Throwable t) {
            return null;
        }
    }

    private static View topDecorView() {
        Activity activity = topActivityInstance();
        if (activity == null || activity.getWindow() == null) {
            return null;
        }
        try {
            return activity.getWindow().getDecorView();
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isWalletName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        for (String key : WALLET_ACTIVITY_KEYS) {
            if (lower.contains(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 当前页面是不是钱包/资产页。
     *
     * 结果按页面名缓存：这个判定要做 toLowerCase 加十几次子串查找，
     * 而它被 setText / drawText 这些每帧上千次的路径调用，不能每次真算。
     */
    private static boolean isWalletForeground() {
        String page = foreground;
        if (!page.equals(walletPage)) {
            walletPage = page;
            walletOn = isWalletName(page);
        }
        return walletOn;
    }

    private static volatile String walletPage = "\u0000";
    private static volatile boolean walletOn;

    /** 当前前台 Activity 全名，给 Lynx 探针判断「这条文本是不是钱包页的」用。 */
    public static String currentPage() {
        return foreground;
    }

    /** 当前前台 Activity 实例，给覆盖层算坐标用。 */
    public static Activity currentActivity() {
        return topActivityInstance();
    }

    /** 页面名是否属于钱包 / 资产类页面（对外暴露，供探针复用同一套判定）。 */
    public static boolean isWalletPage(String name) {
        return isWalletName(name);
    }

    /** 这串文字整体是不是一个金额（对外暴露，供探针筛选节点）。 */
    public static boolean looksLikeMoney(String text) {
        if (text == null) {
            return false;
        }
        Matcher matcher = MONEY.matcher(text);
        return matcher.matches() && matcher.group(2).indexOf('.') >= 0;
    }

    /**
     * 有些页面不是 Activity（Lynx 卡片、Fragment 直接换内容），setText 之外没有别的入口，
     * 所以进页面后如果一直没命中真实余额，就把当前可见的 TextView 扫一遍，
     * 用「带两位小数、且不在按钮/输入框里」的那一个当真实余额，同时把已经被渲染成真实值的数字重新写一遍。
     */
    public static void rescan(Activity activity) {
        View root = null;
        try {
            if (activity != null && activity.getWindow() != null) {
                root = activity.getWindow().getDecorView();
            }
        } catch (Throwable ignored) {
        }
        // 面板里改完配置时没有 Activity 传进来，退回当前顶层 Activity 的 decorView，
        // 否则 refresh() 会因为 root==null 直接返回，改完永远看不到变化。
        if (root == null) {
            root = topDecorView();
        }
        if (root == null) {
            return;
        }
        final View decor = root;
        for (long delay : new long[]{200, 600, 1200, 2200, 3500, 6000}) {
            MAIN.postDelayed(() -> {
                try {
                    List<TextView> texts = new ArrayList<>();
                    collect(decor, texts, 0);
                    if (DEBUG) {
                        StringBuilder txt = new StringBuilder("BalDiag textView=").append(texts.size())
                                .append(" tree=").append(describeTree(decor));
                        Log.i("BalDiag", txt.toString());
                        StringBuilder shown = new StringBuilder("BalDiag texts:");
                        int count = 0;
                        for (TextView view : texts) {
                            CharSequence cs = view.getText();
                            if (cs == null || cs.length() == 0) {
                                continue;
                            }
                            String text = cs.toString().trim();
                            if (text.isEmpty() || text.length() > 20) {
                                continue;
                            }
                            shown.append('[').append(view.getClass().getSimpleName())
                                    .append(':').append(text).append(']');
                            if (++count >= 12) {
                                break;
                            }
                        }
                        Log.i("BalDiag", shown.toString());
                    }
                    // 先只认「带两位小数」的金额当真实余额：钱包页上还有「钻石 0」「金币 0」「银行卡 2」
                    // 这种纯整数卡片，拿它们当余额会让后面把卡片数字一起改掉。
                    for (TextView view : texts) {
                        CharSequence cs = view.getText();
                        if (cs == null) {
                            continue;
                        }
                        String text = cs.toString();
                        Matcher m = MONEY.matcher(text);
                        if (!m.matches()) {
                            continue;
                        }
                        String digits = m.group(2);
                        if (digits.indexOf('.') < 0) {
                            continue;
                        }
                        if (realCents < 0) {
                            try {
                                realCents = new BigDecimal(digits.replace(",", ""))
                                        .movePointRight(2).longValueExact();
                                Config.rememberReal(realCents);
                                Logs.add("余额伪装：扫描到真实余额 " + digits);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    for (TextView view : texts) {
                        CharSequence cs = view.getText();
                        if (cs == null) {
                            continue;
                        }
                        String text = cs.toString();
                        if (!MONEY.matcher(text).matches()) {
                            continue;
                        }
                        // 触发一次改写（走 setText 的 hook）
                        view.setText(text);
                    }
                    if (realCents < 0 && MISSES.incrementAndGet() % 6 == 0) {
                        Logs.add("余额伪装：当前页面没找到金额文本");
                    }
                } catch (Throwable ignored) {
                }
            }, delay);
        }
    }

    /** 把视图树里各节点的类名打出来，用来判断页面是原生控件还是 Lynx/Flutter 自绘。 */
    private static String describeTree(View view) {
        StringBuilder builder = new StringBuilder();
        collectClasses(view, builder, 0);
        String text = builder.toString();
        return text.length() > 700 ? text.substring(0, 700) + "..." : text;
    }

    private static void collectClasses(View view, StringBuilder out, int depth) {
        if (depth > 14 || out.length() > 700) {
            return;
        }
        String name = view.getClass().getName();
        int dot = name.lastIndexOf('.');
        out.append(depth).append(':').append(dot >= 0 ? name.substring(dot + 1) : name).append(' ');
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount() && i < 6; i++) {
                collectClasses(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void collect(View view, List<TextView> out, int depth) {        if (depth > 30 || out.size() > 400) {
            return;
        }
        if (view instanceof TextView) {
            out.add((TextView) view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collect(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** 面板里改完余额后调用：清掉采样值，重新采一次。 */
    public static void refresh() {
        realCents = -1L;
        lastMaskedCents = -1L;
        Config.resetBalanceBase();
        refreshActive();
        rescan(null);
        // 面板改完立刻重画覆盖层，不用退出去再进来。
        BalanceOverlay.refresh();
    }
}