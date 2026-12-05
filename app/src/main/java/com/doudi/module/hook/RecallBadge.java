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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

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

    private static final Runnable SCAN = new Runnable() {
        @Override
        public void run() {
            scheduled = false;
            scan();
        }
    };

    private static boolean scheduled;
    private static long lastScanAt;
    private static final java.util.Set<String> HOLDER_SEEN = new java.util.HashSet<>();
    private static int logged;
    private static int scanCount;
    private static int textLogged;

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
        if (scheduled || now - lastScanAt < 300L) {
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

    private static void scan() {
        lastScanAt = SystemClock.uptimeMillis();
        try {
            if (!Config.antiRecall()) {
                clearAll();
                return;
            }
            if (!ChatTweaks.hasRecalled()) {
                return;
            }
            Activity activity = BalanceMask.currentActivity();
            if (activity == null || activity.isFinishing()) {
                return;
            }
            View decor = activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            if (decor == null) {
                return;
            }
            List<View> recyclers = new ArrayList<>();
            collectRecyclers(decor, recyclers, 0);
            int rows = 0;
            int hits = 0;
            for (View recycler : recyclers) {
                if (!(recycler instanceof ViewGroup)) {
                    continue;
                }
                ViewGroup group = (ViewGroup) recycler;
                int count = Math.min(group.getChildCount(), MAX_ROWS);
                for (int i = 0; i < count; i++) {
                    View row = group.getChildAt(i);
                    if (row == null) {
                        continue;
                    }
                    Object holder = viewHolder(recycler, row);
                    // 每种 ViewHolder 只打一次：聊天行、会话行、个人主页行各不相同，
                    // 全都记下来才知道消息模型到底挂在哪个字段上。
                    if (holder != null && HOLDER_SEEN.size() < 8
                            && HOLDER_SEEN.add(holder.getClass().getName())) {
                        Logs.trace("撤回角标：holder=" + holder.getClass().getName()
                                + " 字段=" + fieldNames(holder));
                    }
                    Object message = holder == null ? null : messageOf(holder);
                    if (message == null) {
                        continue;
                    }
                    rows++;
                    String id = ChatTweaks.msgIdOf(message);
                    if (ChatTweaks.isRecalledId(id)) {
                        View content = contentOf(row);
                        if (content != null) {
                            mark(bubbleOf(row, content), id);
                            hits++;
                            if (textLogged < 4) {
                                textLogged++;
                                // 抓「撤回后显示英文」的现场：把这一行里所有文字打出来。
                                Logs.trace("撤回角标：行文字=" + rowText(row));
                            }
                        }
                    } else if (!BADGES.isEmpty()) {
                        // 行被复用成别的消息了，旧角标必须撤掉，
                        // 否则会看到「一条正常消息右下角写着用户已撤回」。
                        unmarkWithin(row, 0);
                    }
                }
            }
            scanCount++;
            // 头几次扫描无条件打日志：排查「角标没出现」时，
            // 到底是没找到列表、还是没认出行里的消息，一眼能看出来。
            if (scanCount <= 5 || (hits > 0 && logged < 3)) {
                Logs.trace("撤回角标：列表=" + recyclers.size()
                        + " 消息行=" + rows + " 命中=" + hits);
            }
            if (hits > 0 && logged < 3) {
                logged++;
                Logs.add("防撤回：已在消息右下角标注「" + TEXT + "」");
            }
        } catch (Throwable t) {
            // 扫描是纯附加功能，任何异常都不能往上抛到宿主主线程。
            Logs.trace(TAG + " 扫描异常 " + t);
        }
    }

    /** 这一行里所有可见文字，拼成一行给日志用。 */
    private static String rowText(View row) {
        StringBuilder builder = new StringBuilder();
        collectText(row, builder, 0);
        String text = builder.toString();
        return text.length() <= 160 ? text : text.substring(0, 160) + "...";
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

    private static void collectRecyclers(View view, List<View> out, int depth) {
        if (view == null || depth > 24 || out.size() > 12) {
            return;
        }
        if (view.getClass().getName().contains("RecyclerView")) {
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
                for (Field field : type.getDeclaredFields()) {
                    builder.append(field.getType().getSimpleName()).append(' ');
                }
            }
        } catch (Throwable ignored) {
        }
        return builder.toString();
    }

    private static Object viewHolder(View recycler, View row) {
        try {
            java.lang.reflect.Method method =
                    recycler.getClass().getMethod("getChildViewHolder", View.class);
            method.setAccessible(true);
            return method.invoke(recycler, row);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 从 ViewHolder 里取消息模型。
     *
     * 用「字段类型名包含 Message」判断，而不是比 Class 对象：
     * 消息类由宿主的 classloader 加载，我们这边 Class.forName 未必拿得到同一个。
     */
    private static Object messageOf(Object holder) {
        for (Class<?> type = holder.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                String name = field.getType().getName();
                if (!name.contains("Message") && !name.contains("Msg")) {
                    continue;
                }
                if (name.contains("List") || name.contains("Map")) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(holder);
                    if (value != null) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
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
        if (view == null || depth > 14 || out.size() > 60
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

    private static View parentOf(View view) {
        try {
            android.view.ViewParent parent = view.getParent();
            return parent instanceof View ? (View) parent : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void mark(View host, String key) {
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
                    5f * density, 2f * density);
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

        Badge(String key, String text, float sizePx, float insetX, float insetY) {
            this.key = key;
            this.text = text;
            this.insetX = insetX;
            this.insetY = insetY;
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
            float x = bounds.right - insetX - textWidth;
            float y = bounds.bottom - insetY - descent;
            if (x < bounds.left) {
                x = bounds.left;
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
