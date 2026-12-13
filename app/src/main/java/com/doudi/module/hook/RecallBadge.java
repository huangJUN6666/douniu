package com.doudi.module.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 撤回角标：在被撤回的那条消息右下角，叠一行红色小字「用户已撤回」。
 *
 * 为什么不用「往正文里拼文字」那条路：
 *  - 只有文本消息的 content 里有 text 字段，图片、表情、视频的 content 结构完全不同，
 *    根本拼不进去 —— 这就是之前表情撤回看起来"什么都没发生"的原因。
 *  - 拼进去的是纯文本，宿主会把它连同消息一起写进本地库，
 *    颜色和字号也只能在 TextView 渲染时补，换个控件就不生效。
 *
 * 为什么用 ViewOverlay 而不是 addView：
 * 聊天行的布局有 ConstraintLayout / LinearLayout / 自绘好几种，
 * 随便 addView 会把气泡排版挤乱。ViewOverlay 只是在宿主上多画一层，
 * 不参与测量和布局，画错位置也不会把界面搞崩。
 */
public final class RecallBadge {

    private static final String TAG = "DouDi/Recall";

    private static final String TEXT = "用户已撤回";

    /** 抖音红，和面板强调色一致。 */
    private static final int COLOR = 0xFFFE2C55;

    /** 一次扫描最多看多少个聊天行，够覆盖一屏还有余量。 */
    private static final int MAX_ROWS = 40;

    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /** 宿主 → 角标。只在这个类的扫描线程（主线程）里改。 */
    private static final Map<View, Badge> BADGES = new WeakHashMap<>();

    /**
     * 一次分片最多占用主线程多久。
     *
     * <p>2026-12-06 实测：老实现每 1.5 秒在主线程扫一遍，**单次耗时 1.3~2.0 秒**
     * （OPPO 的 Quality 日志：{@code callback=RecallBadge$1 took 1818 ms}），
     * 比间隔还长 —— 等于主线程被角标扫描永久占住，界面自然一直卡。
     * 现在改成「干 6 毫秒就收手，剩下的排到下一帧继续」。
     */
    private static final long SLICE_MS = 6L;

    private static final Runnable SCAN = new Runnable() {
        @Override
        public void run() {
            scheduled = false;
            step();
        }
    };

    private static boolean scheduled;
    private static long lastScanAt;

    /** 可跨帧续跑的扫描任务：字段就是「走到第几个列表、第几行」。 */
    private static final class Job {
        final Activity activity;
        final View decor;
        final List<View> recyclers = new ArrayList<>();
        int ri;
        int ci;
        int rows;
        int holders;
        int hits;

        Job(Activity activity, View decor) {
            this.activity = activity;
            this.decor = decor;
        }
    }

    private static Job sJob;
    private static final java.util.Set<String> HOLDER_SEEN = new java.util.HashSet<>();
    private static int logged;
    private static int scanCount;
    private static int textLogged;
    /** 「取不到消息对象」只记前几条：这类 holder 会反复出现。 */
    private static final java.util.concurrent.atomic.AtomicInteger MESSAGE_DIAG =
            new java.util.concurrent.atomic.AtomicInteger();
    /** Flare 行结构只看前两条，剩下的同类不再重复。 */
    private static final java.util.concurrent.atomic.AtomicInteger FLARE_DIAG =
            new java.util.concurrent.atomic.AtomicInteger();

    private RecallBadge() {
    }

    /**
     * 请求扫一次。
     *
     * 撤回发生后列表会重绑一次，视图不是立刻就位，所以要延迟；
     * 同时又不能让高频调用把扫描无限往后推（getMsgType 在绑定期间调得很密），
     * 于是这里用「400ms 内只排一次」的节流。
     */
    static void requestScan(long delay) {
        long now = SystemClock.uptimeMillis();
        // 刚扫过就别再排：绑定期间这个入口一秒钟会被调几十次。
        // 上一轮还没走完也直接返回 —— 新任务会和旧任务抢同一棵树。
        if (scheduled || sJob != null || now - lastScanAt < 300L) {
            return;
        }
        scheduled = true;
        MAIN.postDelayed(SCAN, delay);
    }

    /** 撤回前后各补几枪：列表重绑、滚动复用的时机不确定，多扫几次最省事。 */
    static void requestBurst() {
        MAIN.postDelayed(SCAN, 120L);
        MAIN.postDelayed(SCAN, 600L);
        MAIN.postDelayed(SCAN, 1500L);
    }

    /** 开关关掉时把已经画上的角标收掉。 */
    public static void clearAll() {
        MAIN.post(() -> {
            for (View host : new ArrayList<>(BADGES.keySet())) {
                unmark(host);
            }
        });
    }

    /** 轮询只启动一次。 */
    private static volatile boolean sTicking;

    /**
     * 会话页轮询：主动去问每一行「这条撤回了吗」。
     *
     * <p>为什么不靠钩子：实测撤回发生之后，宿主并不一定会回头调用
     * {@code Message#isRecalled}（有时只在整屏重新绑定才问）。等它来叫，
     * 结果就是用户撤回了、界面上一条红字都没有。这里自己每 1.2 秒问一遍，
     * 只在会话页跑，不在会话页立刻 return，代价可以忽略。
     */
    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            MAIN.postDelayed(this, 1500L);
            try {
                if (!Config.antiRecall()) {
                    return;
                }
                Activity activity = BalanceMask.currentActivity();
                if (activity == null || activity.isFinishing()) {
                    return;
                }
                View decor = activity.getWindow() == null
                        ? null : activity.getWindow().getDecorView();
                if (decor == null || !ChatPage.isChat(decor)) {
                    return;
                }
                // 以前这里先 probeRows 再 requestScan，同一屏要走两遍、
                // 每行反射两遍。现在探针和标注合并成一趟，由 step() 分片执行。
                requestScan(0L);
            } catch (Throwable ignored) {
                // 轮询是附加功能，任何异常都不能冒到宿主主线程。
            }
        }
    };

    /** 由防撤回安装成功后调用一次。 */
    static void start() {
        if (sTicking) {
            return;
        }
        sTicking = true;
        MAIN.postDelayed(TICK, 1500L);
        Logs.add("撤回角标：会话页轮询已启动（每 1.2 秒主动问一次 isRecalled）");
    }

    /**
     * 扫描一步：没任务就开一个，有任务就接着上次的位置往下走。
     *
     * <p>整段扫描被 {@link #SLICE_MS} 切成片，每片结束就 {@code post} 到下一帧，
     * 所以任何一次主线程回调都在毫秒级返回，界面不会掉帧。
     */
    private static void step() {
        try {
            if (!Config.antiRecall()) {
                sJob = null;
                clearAll();
                return;
            }
            Job job = sJob;
            if (job == null) {
                Activity activity = BalanceMask.currentActivity();
                if (activity == null || activity.isFinishing()) {
                    return;
                }
                View decor = activity.getWindow() == null
                        ? null : activity.getWindow().getDecorView();
                if (decor == null) {
                    return;
                }
                job = new Job(activity, decor);
                collectRecyclersCached(decor, job.recyclers);
                sJob = job;
            }
            if (walk(job)) {
                // 没走完：让出主线程，下一帧接着来。
                scheduled = true;
                MAIN.postDelayed(SCAN, 16L);
                return;
            }
            finish(job);
        } catch (Throwable t) {
            sJob = null;
            // 扫描是纯附加功能，任何异常都不能往上抛到宿主主线程。
            Logs.trace(TAG + " 扫描异常 " + t);
        }
    }

    /** @return true 表示预算用完还没走完，需要下一帧续跑 */
    private static boolean walk(Job job) {
        long sliceEnd = SystemClock.uptimeMillis() + SLICE_MS;
        List<View> recyclers = job.recyclers;
        while (job.ri < recyclers.size()) {
            View recycler = recyclers.get(job.ri);
            if (!(recycler instanceof ViewGroup)) {
                job.ri++;
                job.ci = 0;
                continue;
            }
            ViewGroup group = (ViewGroup) recycler;
            int count = Math.min(group.getChildCount(), MAX_ROWS);
            while (job.ci < count) {
                if (SystemClock.uptimeMillis() >= sliceEnd) {
                    return true;
                }
                View row = group.getChildAt(job.ci);
                job.ci++;
                if (row != null) {
                    handleRow(job, recycler, row);
                }
            }
            job.ri++;
            job.ci = 0;
        }
        return false;
    }

    /** 一行：取 holder → 取消息 → 探一次撤回 → 需要就标角标。 */
    private static void handleRow(Job job, View recycler, View row) {
        Object holder = viewHolder(recycler, row);
        if (holder != null) {
            job.holders++;
            // 每种 ViewHolder 只打一次：聊天行、会话行、个人主页行各不相同，
            // 全都记下来才知道消息模型到底挂在哪个字段上。
            if (HOLDER_SEEN.size() < 8 && HOLDER_SEEN.add(holder.getClass().getName())) {
                Logs.trace("撤回角标：holder=" + holder.getClass().getName()
                        + " 字段=" + fieldNames(holder));
            }
        }
        Object message = holder == null ? null : messageOf(holder);
        if (message == null) {
            return;
        }
        job.rows++;
        // 主动问一次「这条撤回了吗」。宿主不一定回头调 isRecalled，
        // 所以探针必须留着 —— 只是从「单独一遍遍历」并进了这一趟。
        ChatTweaks.probeRecalled(message);
        String id = ChatTweaks.msgIdOf(message);
        if (id == null) {
            return;
        }
        if (ChatTweaks.isRecalledId(id)) {
            // 每行的「气泡宿主 / 右内边距 / 左右方向」只算一次：
            // contentOf + largestBlock + 头像定位全走反射和坐标换算，
            // 每轮对十几行重算一遍是卡顿的主要来源。
            RowStyle style = STYLES.get(row);
            if (style == null || !id.equals(style.id)) {
                View host = bubbleHost(row);
                float extra = host == row ? estimatedRightInset(row) : 0f;
                // 方向定位置：对方发的（气泡在左）红字放右侧；
                // 自己发的（气泡在右）红字放左下角，避开右下角的「已读/时间」。
                float fromLeft = avatarOnRight(row) ? host.getWidth() * 0.34f : -1f;
                style = new RowStyle(id, host, extra, fromLeft);
                STYLES.put(row, style);
            }
            mark(style.host == null ? row : style.host, id, style.extra, style.fromLeft);
            job.hits++;
            if (textLogged < 4) {
                textLogged++;
                // 抓「撤回后显示英文」的现场：把这一行所有文字打出来。
                Logs.trace("撤回角标：行文字=" + rowText(row)
                        + " 右边距=" + (int) style.extra);
            }
        } else if (!BADGES.isEmpty()) {
            // 行被复用成别的消息了，旧角标必须撤掉，
            // 否则会看到「一条正常消息右下角写着用户已撤回」。
            unmarkWithin(row, 0);
        }
    }

    /** 一趟走完之后：文本兜底 + 诊断日志。 */
    private static void finish(Job job) {
        sJob = null;
        lastScanAt = SystemClock.uptimeMillis();
        // 兜底：列表行取不到消息对象时（现场诊断 消息行=0、没有任何 holder 记录），
        // 用「已撤回消息的正文」在屏幕上反查气泡，照样能标上角标。
        int textHits = 0;
        if (ChatTweaks.hasRecalled()) {
            textHits = markByText(job.decor, ChatTweaks.recalledTexts());
        }
        int hits = job.hits + textHits;

        scanCount++;
        // 头几次扫描无条件打日志：排查「角标没出现」时，
        // 到底是没找到列表、还是没认出行里的消息、还是消息对象取不到，一眼能看出来。
        if (scanCount <= 6 || (hits > 0 && logged < 3)) {
            StringBuilder detail = new StringBuilder();
            for (View recycler : job.recyclers) {
                detail.append(recycler.getClass().getSimpleName()).append('(')
                        .append(recycler instanceof ViewGroup
                                ? ((ViewGroup) recycler).getChildCount() : -1)
                        .append(") ");
            }
            Logs.trace("撤回角标：页=" + job.activity.getClass().getSimpleName()
                    + " 列表=" + job.recyclers.size()
                    + " 明细=[" + detail.toString().trim() + "]"
                    + " 行=" + job.rows + " 有holder=" + job.holders
                    + " 文本命中=" + textHits + " 命中=" + hits);
            if (scanCount <= 2) {
                // 撤回后宿主会把气泡换成占位文案；先确认它到底在不在 TextView 里
                // （在的话可以完全不依赖消息对象就把红字标上去）。
                Logs.trace("撤回角标：可见文字=" + rowText(job.decor));
            }
        }
        if (hits > 0 && logged < 3) {
            logged++;
            Logs.add("防撤回：已在消息右下角标注「" + TEXT + "」");
        }
    }

    /**
     * 文本兜底：拿已撤回消息的正文，在屏幕上找到显示这段文字的气泡，标上角标。
     *
     * <p>为什么不只用 ViewHolder：这个版本的列表行里取不到消息对象
     * （诊断日志「消息行=0」且没有任何 holder 记录），id 比对整条路走不通。
     * 而撤回被我们拦下来之后，气泡里显示的还是原来那句话 —— 正文就是唯一可靠的锚点。
     */
    private static int markByText(View decor, String[] texts) {
        if (texts == null || texts.length == 0) {
            return 0;
        }
        List<View> views = new ArrayList<>();
        collectTextViews(decor, views, 0);
        int hits = 0;
        for (View view : views) {
            if (!(view instanceof TextView) || !view.isShown()) {
                continue;
            }
            CharSequence cs = ((TextView) view).getText();
            if (cs == null) {
                continue;
            }
            String shown = cs.toString().trim();
            if (shown.isEmpty() || shown.length() > 300) {
                continue;
            }
            for (String text : texts) {
                if (text == null || text.isEmpty()) {
                    continue;
                }
                String probe = text.length() > 30 ? text.substring(0, 30) : text;
                // 双向包含：气泡里的文字可能被「…」截断，正文也可能是完整长句。
                if (!shown.contains(probe) && !probe.contains(shown)) {
                    continue;
                }
                View row = findRow(decor, view);
                View host = bubbleOf(row, view);
                if (host.getWidth() <= 0 || host.getHeight() <= 0) {
                    host = row;
                }
                mark(host, "t:" + probe, 0f);
                hits++;
                break;
            }
        }
        return hits;
    }

    /** 从某个文字控件往上爬，找到那一整行的容器（宽度接近整屏）。 */
    private static View findRow(View decor, View view) {
        int screenWidth = decor.getWidth();
        View current = view;
        for (int i = 0; i < 14; i++) {
            View parent = parentOf(current);
            if (parent == null || parent == decor) {
                break;
            }
            current = parent;
            int width = current.getWidth();
            if (screenWidth > 0 && width >= screenWidth * 0.78f) {
                return current;
            }
        }
        return view;
    }

    private static void collectTextViews(View view, List<View> out, int depth) {
        if (view == null || depth > 26 || out.size() > 300) {
            return;
        }
        if (view instanceof TextView) {
            out.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                collectTextViews(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** 这一行里所有可见文字，拼成一行给日志用。 */
    private static String rowText(View row) {
        StringBuilder builder = new StringBuilder();
        collectText(row, builder, 0);
        String text = builder.toString();
        return text.length() <= 420 ? text : text.substring(0, 420) + "...";
    }

    private static void collectText(View view, StringBuilder out, int depth) {
        if (view == null || depth > 12 || out.length() > 200) {
            return;
        }
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) {
                out.append('[').append(text).append(']');
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                collectText(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** 行 → 气泡宿主/内边距/方向。行复用换了消息（id 变）才重算。 */
    private static final Map<View, RowStyle> STYLES = new WeakHashMap<>();

    private static final class RowStyle {
        final String id;
        final View host;
        final float extra;
        final float fromLeft;

        RowStyle(String id, View host, float extra, float fromLeft) {
            this.id = id;
            this.host = host;
            this.extra = extra;
            this.fromLeft = fromLeft;
        }
    }

    /** 最近一次找到的列表容器：5 秒内直接复用，避免每次轮询都遍历整棵树。 */
    private static final List<View> RECYCLER_CACHE = new ArrayList<>();
    private static long recyclerCacheAt;

    private static void collectRecyclersCached(View decor, List<View> out) {
        long now = SystemClock.uptimeMillis();
        if (now - recyclerCacheAt < 5000L && recyclerCacheValid()) {
            out.addAll(RECYCLER_CACHE);
            return;
        }
        out.clear();
        collectRecyclers(decor, out, 0);
        RECYCLER_CACHE.clear();
        RECYCLER_CACHE.addAll(out);
        recyclerCacheAt = now;
    }

    private static boolean recyclerCacheValid() {
        if (RECYCLER_CACHE.isEmpty()) {
            return false;
        }
        for (View view : RECYCLER_CACHE) {
            if (view == null || !view.isAttachedToWindow()) {
                return false;
            }
        }
        return true;
    }

    private static void collectRecyclers(View view, List<View> out, int depth) {
        if (view == null || depth > 24 || out.size() > 12) {
            return;
        }
        if (isRecyclerClass(view.getClass())) {
            out.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                collectRecyclers(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /** 一次性诊断：ViewHolder 里到底有哪些字段，用来确认消息模型挂在哪。 */
    private static String fieldNames(Object holder) {
        StringBuilder builder = new StringBuilder();
        try {
            for (Class<?> type = holder.getClass(); type != null && type != Object.class;
                 type = type.getSuperclass()) {
                for (Field field : declaredFields(type)) {
                    builder.append(field.getType().getSimpleName()).append(' ');
                }
            }
        } catch (Throwable ignored) {
        }
        return builder.toString();
    }

    private static Object viewHolder(View recycler, View row) {
        if (recycler == null || row == null) {
            return null;
        }
        Class<?> type = recycler.getClass();
        try {
            Method method = VH_CACHE.get(type);
            if (method == null) {
                method = type.getMethod("getChildViewHolder", View.class);
                method.setAccessible(true);
                VH_CACHE.put(type, method);
            }
            return method.invoke(recycler, row);
        } catch (Throwable t) {
            return null;
        }
    }

    /* ================= 反射元数据缓存 =================
     *
     * <p>这里是整条链路最大的性能坑。{@code getDeclaredFields()} 每次都会复制
     * 一个数组，{@code getMethods()} 更狠 —— 它把整条继承链的 public 方法全部
     * 复制一遍，Flare 的 View / ViewHolder 类动辄几百个方法。
     * 原来 {@link #messageOf} 一行要枚举四五次字段、问好几次方法，一屏十几行
     * 每 1.5 秒来一轮，主线程单次回调实测 1.3~2.0 秒（Quality 的 Blocked msg）。
     * 反射结果只跟 Class 有关，跟实例无关，缓存下来就能把这段降到毫秒级。
     */
    private static final Map<Class<?>, Field[]> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method[]> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> VH_CACHE = new ConcurrentHashMap<>();
    /** 类名 → 是不是 RecyclerView。递归遍历时每个节点都要判一次，别再拼字符串。 */
    private static final Map<Class<?>, Boolean> CLASS_IS_RECYCLER = new ConcurrentHashMap<>();

    /** 本类声明的字段（不跑父类链，调用方自己爬）。 */
    private static Field[] declaredFields(Class<?> type) {
        Field[] cached = FIELD_CACHE.get(type);
        if (cached != null) {
            return cached;
        }
        Field[] fields = type.getDeclaredFields();
        FIELD_CACHE.put(type, fields);
        return fields;
    }

    /** 全部 0 参方法（含继承）。原代码每个循环里都在跳过带参方法，这里一次过滤好。 */
    private static Method[] noArgMethods(Class<?> type) {
        Method[] cached = METHOD_CACHE.get(type);
        if (cached != null) {
            return cached;
        }
        Method[] all = type.getMethods();
        int size = 0;
        for (Method method : all) {
            if (method.getParameterTypes().length == 0) {
                size++;
            }
        }
        Method[] out = new Method[size];
        int index = 0;
        for (Method method : all) {
            if (method.getParameterTypes().length == 0) {
                out[index++] = method;
            }
        }
        METHOD_CACHE.put(type, out);
        return out;
    }

    private static boolean isRecyclerClass(Class<?> type) {
        Boolean cached = CLASS_IS_RECYCLER.get(type);
        if (cached != null) {
            return cached;
        }
        boolean recycler = type.getName().contains("RecyclerView");
        CLASS_IS_RECYCLER.put(type, recycler);
        return recycler;
    }

    /**
     * 从 ViewHolder 里取消息模型。
     *
     * 用「字段类型名包含 Message」判断，而不是比 Class 对象：
     * 消息类由宿主的 classloader 加载，我们这边 Class.forName 未必拿得到同一个。
     */
    private static Object messageOf(Object holder) {
        Object direct = fieldMessage(holder);
        if (direct != null) {
            return direct;
        }
        // 第二层：Flare 的行（FlareCellViewHolder）把消息藏在 CellInteract 这类业务对象里，
        // 字段本身没有 Message。往里再挖一层，只认类型名含 Message/Msg 的字段。
        for (Class<?> type = holder.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            for (Field field : declaredFields(type)) {
                try {
                    field.setAccessible(true);
                    Object value = field.get(holder);
                    if (value == null) {
                        continue;
                    }
                    String name = value.getClass().getName();
                    if (name.startsWith("java.") || name.startsWith("android.")
                            || name.startsWith("kotlin.")) {
                        continue;
                    }
                    Object deeper = fieldMessage(value);
                    if (deeper != null) {
                        return deeper;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // 第三层：问 holder 自己（getMessage / getMsg / getCell 之类）。
        Object viaMethod = methodMessage(holder);
        if (viaMethod != null) {
            return viaMethod;
        }
        // 第四层：问 holder 里的业务对象（Flare 的 CellInteract 就把消息挂在自己身上）。
        for (Class<?> type = holder.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            for (Field field : declaredFields(type)) {
                try {
                    field.setAccessible(true);
                    Object value = field.get(holder);
                    if (value == null || field.getType().isPrimitive()) {
                        continue;
                    }
                    Object found = methodMessage(value);
                    if (found != null) {
                        return found;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        String simple = holder.getClass().getSimpleName();
        // 第五层：Flare 的消息行。它的宿主 View 暴露了 getMessageGetter()，
        // 返回 Kotlin 的 Function0，再 invoke() 一次才是 Message ——
        // 文本消息（也就是最长见的那种）全靠这一条，前面四层都拿不到。
        Object viaGetter = invokeMessageGetter(holder);
        if (viaGetter == null) {
            for (Class<?> type = holder.getClass(); type != null && type != Object.class;
                 type = type.getSuperclass()) {
                for (Field field : declaredFields(type)) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(holder);
                        if (value == null || field.getType().isPrimitive()) {
                            continue;
                        }
                        Object found = invokeMessageGetter(value);
                        if (found != null) {
                            return found;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (viaGetter != null) {
            return viaGetter;
        }
        // Flare 行是文本消息的主路径，它的字段结构必须专门看清楚一次。
        if (simple.contains("Flare") && FLARE_DIAG.getAndIncrement() < 2) {
            Logs.trace("撤回角标：Flare 结构=" + describeFields(holder));
        }
        if (MESSAGE_DIAG.getAndIncrement() < 2) {
            Logs.trace("撤回角标：未取到消息 holder=" + simple
                    + " 候选=" + messageLikeMethods(holder));
        }
        return null;
    }

    /**
     * 找 {@code getMessageGetter()} 这条路。
     *
     * <p>抖音的聊天行由 Flare 渲染，数据不在 ViewHolder 的字段里，而是挂一个
     * 「取消息的函数」：{@code Function0}（Kotlin lambda）。调用它才拿到 Message。
     *
     * @return 拿到的消息对象，没这条路就返回 null
     */
    private static Object invokeMessageGetter(Object host) {
        if (host == null) {
            return null;
        }
        try {
            for (java.lang.reflect.Method method : noArgMethods(host.getClass())) {
                if (method.getParameterTypes().length != 0) {
                    continue;
                }
                String name = method.getName().toLowerCase();
                if (!name.contains("messagegetter") && !name.contains("messageprovider")
                        && !name.equals("getmessage")) {
                    continue;
                }
                Object fn;
                try {
                    fn = method.invoke(host);
                } catch (Throwable ignored) {
                    continue;
                }
                Object message = callFunction(fn);
                if (message != null) {
                    return message;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 把 {@code Function0} / {@code Supplier} / {@code Callable} 叫一声，取它返回的东西。 */
    private static Object callFunction(Object fn) {
        if (fn == null) {
            return null;
        }
        for (String name : CALL_NAMES) {
            try {
                // 每次 getMethod 都会走一遍公开方法匹配，lambda 类每行都不同，
                // 缓存之后同一行复用只付一次代价。
                Method call = callMethodOf(fn.getClass(), name);
                if (call == null) {
                    continue;
                }
                Object value = call.invoke(fn);
                if (value != null && value.getClass().getName().contains("Message")) {
                    return value;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final String[] CALL_NAMES = {"invoke", "get", "call"};
    private static final Map<String, Method> CALL_CACHE = new ConcurrentHashMap<>();

    /** 找不到就返回 null，并且把「这个类没有这个方法」也记下来，避免反复抛异常。 */
    private static Method callMethodOf(Class<?> type, String name) {
        String key = type.getName() + '#' + name;
        Method cached = CALL_CACHE.get(key);
        if (cached != null) {
            return cached == MISSING ? null : cached;
        }
        Method found = null;
        try {
            Method method = type.getMethod(name);
            if (method.getParameterTypes().length == 0) {
                found = method;
            }
        } catch (Throwable ignored) {
        }
        CALL_CACHE.put(key, found == null ? MISSING : found);
        return found;
    }

    /** 占位符：表示「查过了，没有」。 */
    private static final Method MISSING;

    static {
        Method placeholder = null;
        try {
            placeholder = Object.class.getMethod("toString");
        } catch (Throwable ignored) {
        }
        MISSING = placeholder;
    }

    /**
     * 一次性诊断：把 holder 每个字段的名字 / 类型 / 实际对象，以及该对象上
     * 「可能拿到消息」的方法都打出来。
     *
     * <p>Flare 的行把数据藏在 {@code CellInteract} 这类业务对象里，只看字段类型
     * 猜不出该往哪走，必须看到真实对象才能定下取消息的路径。
     */
    private static String describeFields(Object holder) {
        StringBuilder out = new StringBuilder();
        try {
            for (Class<?> type = holder.getClass(); type != null && type != Object.class;
                 type = type.getSuperclass()) {
                for (Field field : declaredFields(type)) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(holder);
                        out.append(field.getName()).append(':')
                                .append(field.getType().getSimpleName());
                        if (value != null && !field.getType().isPrimitive()) {
                            out.append('(').append(value.getClass().getSimpleName()).append(')')
                                    .append('{').append(messageLikeMethods(value)).append('}');
                        }
                        out.append(' ');
                    } catch (Throwable ignored) {
                    }
                    if (out.length() > 900) {
                        return out.toString();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out.toString();
    }

    /** 只从一层字段里找 Message（排除集合）。 */
    private static Object fieldMessage(Object target) {
        if (target == null) {
            return null;
        }
        for (Class<?> type = target.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            for (Field field : declaredFields(type)) {
                String name = field.getType().getName();
                if (!name.contains("Message") && !name.contains("Msg")) {
                    continue;
                }
                if (name.contains("List") || name.contains("Map")) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(target);
                    if (value != null) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** 问对象要消息：getMessage / getMsg / getCell 这类无参方法。 */
    private static Object methodMessage(Object target) {
        try {
            for (java.lang.reflect.Method method : noArgMethods(target.getClass())) {
                if (method.getParameterTypes().length != 0) {
                    continue;
                }
                String name = method.getName().toLowerCase();
                if (!name.contains("message") && !name.contains("msg")
                        && !name.contains("cell")) {
                    continue;
                }
                Object value;
                try {
                    value = method.invoke(target);
                } catch (Throwable ignored) {
                    continue;
                }
                if (value == null) {
                    continue;
                }
                if (value.getClass().getName().contains("Message")) {
                    return value;
                }
                Object deeper = fieldMessage(value);
                if (deeper != null) {
                    return deeper;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 诊断用：这个 holder 上有哪些「可能拿到消息」的方法。 */
    private static String messageLikeMethods(Object holder) {
        StringBuilder out = new StringBuilder();
        try {
            for (java.lang.reflect.Method method : noArgMethods(holder.getClass())) {
                if (method.getParameterTypes().length != 0) {
                    continue;
                }
                String name = method.getName().toLowerCase();
                if (name.contains("message") || name.contains("msg") || name.contains("cell")) {
                    out.append(method.getName()).append('/')
                            .append(method.getReturnType().getSimpleName()).append(' ');
                }
            }
        } catch (Throwable ignored) {
        }
        return out.length() == 0 ? "无" : out.toString().trim();
    }

    /**
     * 找这一行里"真正显示消息内容"的控件。
     *
     * 取面积最大的那个：时间、状态、已读这些小字自然被比下去。
     * 头像要单独排除 —— 短消息（比如一个句号）的气泡比头像还小，
     * 不排除的话角标会跑到头像右下角去。
     */
    private static View contentOf(View row) {
        int rowWidth = row.getWidth();
        List<View> candidates = new ArrayList<>();
        collectContent(row, row, rowWidth, candidates, 0);
        View best = null;
        long bestArea = 0;
        for (View view : candidates) {
            long area = (long) view.getWidth() * view.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = view;
            }
        }
        return best;
    }

    private static void collectContent(View view, View row, int rowWidth,
                                      List<View> out, int depth) {
        if (view == null || depth > 16 || out.size() > 60
                || view.getVisibility() != View.VISIBLE) {
            return;
        }
        if (view.getWidth() <= 0 || view.getHeight() <= 0) {
            return;
        }
        boolean imageLike = view instanceof ImageView;
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) {
                out.add(view);
            }
        } else if (imageLike) {
            if (((ImageView) view).getDrawable() != null && !isAvatar(view, row, rowWidth)) {
                out.add(view);
            }
        } else {
            String name = view.getClass().getName();
            if (name.contains("Video") || name.contains("Player")
                    || name.contains("Emoji") || name.contains("Sticker")) {
                out.add(view);
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                collectContent(group.getChildAt(i), row, rowWidth, out, depth + 1);
            }
        }
    }

    /** 头像判定：接近正方形、比行窄得多，而且贴着行的左/右边缘。 */
    private static boolean isAvatar(View view, View row, int rowWidth) {
        if (rowWidth <= 0) {
            return false;
        }
        int width = view.getWidth();
        int height = view.getHeight();
        if (width <= 0 || height <= 0) {
            return false;
        }
        if (Math.abs(width - height) > width * 0.15f) {
            return false;
        }
        if (width > rowWidth * 0.20f) {
            return false;
        }
        int[] location = new int[2];
        try {
            view.getLocationInWindow(location);
        } catch (Throwable t) {
            return false;
        }
        int[] rowLocation = new int[2];
        try {
            row.getLocationInWindow(rowLocation);
        } catch (Throwable t) {
            return false;
        }
        int left = location[0] - rowLocation[0];
        int right = left + width;
        // 贴左或贴右：头像永远在行的最边上，气泡不会。
        return left < rowWidth * 0.12f || right > rowWidth * 0.88f;
    }

    /**
     * 内容控件往上爬到「气泡容器」。
     *
     * 判据是宽度：气泡是 wrap_content，一定比整行窄；
     * 再往上一层的容器会把头像也包进来，宽度接近整行，到那里就停。
     */
    private static View bubbleOf(View row, View content) {
        int rowWidth = row.getWidth();
        View host = content;
        View parent = parentOf(content);
        int guard = 0;
        while (parent != null && parent != row && guard++ < 8) {
            int width = parent.getWidth();
            if (width <= 0 || (rowWidth > 0 && width > rowWidth * 0.92f)) {
                break;
            }
            host = parent;
            parent = parentOf(parent);
        }
        return host;
    }

    /**
     * 这一行里「该挂角标」的那个控件 —— 也就是气泡本身。
     *
     * <p>Flare 渲染的消息行是自绘的，{@link #contentOf} 认不出「内容控件」，
     * 直接退化成整行的话，红字会跑到屏幕最右边（整行宽），看着像是贴着边框。
     * 所以这里补一条：按面积找行内最大且不满行的子块，当成气泡。
     */
    private static View bubbleHost(View row) {
        if (row == null) {
            return null;
        }
        int rowWidth = row.getWidth();
        View content = contentOf(row);
        if (content != null) {
            View host = bubbleOf(row, content);
            // 爬到整行了说明没找到气泡容器，这时直接把文字控件当宿主：
            // 红字会贴在文字右下角，仍然在气泡内部，比跑到屏幕最右边强得多。
            if (host == null || host == row
                    || (rowWidth > 0 && host.getWidth() >= rowWidth * 0.90f)) {
                if (content != row && content.getWidth() > 0 && content.getHeight() > 0) {
                    host = content;
                }
            }
            if (host != null && host.getWidth() > 0 && host.getHeight() > 0) {
                return host;
            }
        }
        View block = largestBlock(row, 0, rowWidth);
        if (block != null) {
            return block;
        }
        return row;
    }

    /** 行内面积最大、但明显不是「整行容器」的那个子块。 */
    private static View largestBlock(View view, int depth, int rowWidth) {
        if (view == null || depth > 14) {
            return null;
        }
        if (!(view instanceof ViewGroup)) {
            return null;
        }
        ViewGroup group = (ViewGroup) view;
        View best = null;
        long bestArea = 0;
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) {
                continue;
            }
            int width = child.getWidth();
            int height = child.getHeight();
            if (width <= 0 || height <= 0) {
                continue;
            }
            // 铺满整行的容器继续往下找，别把它当气泡。
            if (rowWidth > 0 && width >= rowWidth * 0.90f) {
                View deeper = largestBlock(child, depth + 1, rowWidth);
                if (deeper != null) {
                    return deeper;
                }
                continue;
            }
            long area = (long) width * height;
            if (area > bestArea) {
                bestArea = area;
                best = child;
            }
        }
        return best;
    }

    /**
     * 估算「从行右边缘到气泡右边缘」的距离。
     *
     * <p>Flare 的行走纯 canvas 自绘，行内没有任何子控件能框出气泡，只能借头像判方向：
     * 头像在左 = 对方消息（气泡靠左，宽度通常不到半屏）；头像在右 = 自己消息
     * （气泡右边缘紧贴头像左边）。
     */
    private static float estimatedRightInset(View row) {
        int rowWidth = row.getWidth();
        if (rowWidth <= 0) {
            return 0f;
        }
        View avatar = findAvatar(row, 0);
        int[] loc = new int[2];
        int[] rowLoc = new int[2];
        if (avatar != null) {
            try {
                avatar.getLocationInWindow(loc);
                row.getLocationInWindow(rowLoc);
                int avatarLeft = loc[0] - rowLoc[0];
                if (avatarLeft < rowWidth * 0.20f) {
                    // 头像在左：气泡贴着左边，右边缘大致在 60% 处。
                    return rowWidth * 0.40f;
                }
                // 头像在右：气泡右边缘就在头像左边再留一点空。
                return Math.max(0, rowWidth - avatarLeft + dp(row.getContext(), 6f));
            } catch (Throwable ignored) {
            }
        }
        return rowWidth * 0.06f;
    }

    /** 头像是在右边吗 —— 抖音里自己的消息头像靠右，对方的靠左。 */
    private static boolean avatarOnRight(View row) {
        int rowWidth = row.getWidth();
        if (rowWidth <= 0) {
            return false;
        }
        View avatar = findAvatar(row, 0);
        if (avatar == null) {
            return false;
        }
        try {
            int[] loc = new int[2];
            int[] rowLoc = new int[2];
            avatar.getLocationInWindow(loc);
            row.getLocationInWindow(rowLoc);
            return loc[0] - rowLoc[0] > rowWidth * 0.5f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 行内找头像：接近正方形、明显比行窄、贴左或贴右。 */
    private static View findAvatar(View view, int depth) {
        if (view == null || depth > 12) {
            return null;
        }
        if (!(view instanceof ViewGroup)) {
            return null;
        }
        ViewGroup group = (ViewGroup) view;
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) {
                continue;
            }
            int width = child.getWidth();
            int height = child.getHeight();
            if (width > 0 && height > 0
                    && Math.abs(width - height) <= width * 0.2f
                    && width <= group.getWidth() * 0.22f
                    && width >= dp(child.getContext(), 24f)) {
                return child;
            }
            View deeper = findAvatar(child, depth + 1);
            if (deeper != null) {
                return deeper;
            }
        }
        return null;
    }

    private static float dp(android.content.Context context, float value) {
        try {
            return value * context.getResources().getDisplayMetrics().density;
        } catch (Throwable t) {
            return value * 3f;
        }
    }

    private static View parentOf(View view) {
        try {
            android.view.ViewParent parent = view.getParent();
            return parent instanceof View ? (View) parent : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void mark(View host, String key, float extraRight) {
        mark(host, key, extraRight, -1f);
    }

    /**
     * @param fromLeft 大于等于 0 时，红字从宿主左边缘的这个位置开始画（自己发的消息用）；
     *                 小于 0 时照旧贴右下角（对方发的消息用）。
     */
    private static void mark(View host, String key, float extraRight, float fromLeft) {
        if (host == null || key == null) {
            return;
        }
        Badge old = BADGES.get(host);
        if (old != null && key.equals(old.key)) {
            // 尺寸可能变了（旋转、字号调整），把画布重新对齐一次。
            old.setBounds(0, 0, host.getWidth(), host.getHeight());
            return;
        }
        if (old != null) {
            unmark(host);
        }
        try {
            Context context = host.getContext();
            float density = context.getResources().getDisplayMetrics().density;
            Badge badge = new Badge(key, TEXT,
                    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f,
                            context.getResources().getDisplayMetrics()),
                    5f * density + Math.max(0f, extraRight), 2f * density, fromLeft);
            badge.setBounds(0, 0, host.getWidth(), host.getHeight());
            host.getOverlay().add(badge);
            host.addOnLayoutChangeListener(badge);
            BADGES.put(host, badge);
        } catch (Throwable t) {
            Logs.trace(TAG + " 角标挂载失败 " + t);
        }
    }

    private static void unmark(View host) {
        if (host == null) {
            return;
        }
        Badge badge = BADGES.remove(host);
        if (badge == null) {
            return;
        }
        try {
            host.getOverlay().remove(badge);
        } catch (Throwable ignored) {
        }
        try {
            host.removeOnLayoutChangeListener(badge);
        } catch (Throwable ignored) {
        }
    }

    private static void unmarkWithin(View view, int depth) {
        if (view == null || depth > 10) {
            return;
        }
        if (BADGES.containsKey(view)) {
            unmark(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                unmarkWithin(group.getChildAt(i), depth + 1);
            }
        }
    }

    /**
     * 角标本体：一个只负责画字的 Drawable。
     *
     * 坐标不写死 —— bounds 始终等于宿主大小，画的时候再按右下角算，
     * 这样宿主变宽变高（横竖屏、字号调整）都不用重新挂载。
     */
    private static final class Badge extends Drawable implements View.OnLayoutChangeListener {

        final String key;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String text;
        private final float insetX;
        private final float insetY;
        private final float textWidth;
        private final float descent;
        /** 大于等于 0 时按「距左边缘多远」定位，否则按右下角定位。 */
        private final float fromLeft;

        Badge(String key, String text, float sizePx, float insetX, float insetY,
              float fromLeft) {
            this.key = key;
            this.text = text;
            this.insetX = insetX;
            this.insetY = insetY;
            this.fromLeft = fromLeft;
            paint.setColor(COLOR);
            paint.setTextSize(sizePx);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextAlign(Paint.Align.LEFT);
            // 白色柔光：压在深色图片或黑色视频上也能看清，
            // 白底气泡上这层光看不见，不影响观感。
            paint.setShadowLayer(sizePx * 0.30f, 0f, 0f, 0xE6FFFFFF);
            textWidth = paint.measureText(text);
            descent = paint.getFontMetrics().descent;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) {
                return;
            }
            float x = fromLeft >= 0f ? bounds.left + fromLeft
                    : bounds.right - insetX - textWidth;
            float y = bounds.bottom - insetY - descent;
            if (x < bounds.left) {
                x = bounds.left;
            }
            if (x + textWidth > bounds.right) {
                x = Math.max(bounds.left, bounds.right - textWidth);
            }
            canvas.drawText(text, x, y, paint);
        }

        @Override
        public void onLayoutChange(View view, int left, int top, int right, int bottom,
                                   int oldLeft, int oldTop, int oldRight, int oldBottom) {
            setBounds(0, 0, view.getWidth(), view.getHeight());
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
