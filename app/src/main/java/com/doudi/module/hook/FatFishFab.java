package com.doudi.module.hook;

import android.app.Activity;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupWindow;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

/**
 * 会话页的「大肥鱼」桌宠：可拖动的小人图标，点一下弹「会话大肥鱼」。
 *
 * <h3>为什么用 PopupWindow，而不是往 decorView 里 addView</h3>
 * 旧版就是往宿主视图树里插了一个 ImageView，结果会话页返回键失灵、消息列表刷不出来：
 * 抖音是单 Activity + 复用 View，插入/移除子 View 会让整个窗口重新 measure+layout，
 * 宿主内部的点击命中与返回分发按旧布局走，状态就错位了。
 * 那次排查的结论写在 VideoTweaks 的注释里（skip=fab 二分，去掉按钮仍坏在页面探测上）。
 *
 * <p>现在两件事一起改：
 * <ol>
 *   <li><b>独立窗口</b>：PopupWindow 是挂在宿主窗口之上的另一个窗口，不参与宿主布局，
 *       也不在它的视图树里，add/remove 不会让任何宿主 View 重新测量；</li>
 *   <li><b>不挂 OnGlobalLayout</b>：旧版每来一条消息就遍历整棵视图树，主线程被持续占住，
 *       返回键的 down/up 跟踪被打断。这里改成 1 秒一次轮询，且 ChatPage.isChat
 *       自带 500ms 缓存，实际几乎不扫树。</li>
 * </ol>
 *
 * <p>{@code setFocusable(false)} 是第三条生命线：不抢焦点，返回键永远归宿主。
 */
public final class FatFishFab {

    private static final String TAG = "DouDi/Fab";
    private static final String OVERLAY_TAG = "doudi_fatfish_fab";

    private static final String K_SHOW = "fatfish_fab_show";
    private static final String K_X = "fatfish_fab_x";
    private static final String K_Y = "fatfish_fab_y";

    private static final long TICK_MS = 2000L;

    private static Handler handler;
    private static volatile boolean installed;

    private static PopupWindow popup;
    private static ImageView fab;
    private static Activity fabHost;
    /** 桌宠图片，只解一次。 */
    private static Drawable petDrawable;
    private static boolean petLoadFailed;

    /** 拖动状态。 */
    private static float downRawX, downRawY;
    private static int downX, downY;
    private static int fabX, fabY;
    private static int fabSize;
    private static boolean dragging;
    /** 会话页绑定节流计数（约 3 秒一次）。 */
    private static int bindTick;

    private FatFishFab() {
    }

    public static void install() {
        if (installed) {
            return;
        }
        installed = true;
        handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(TICK, 1200L);
        Log.i(TAG, "桌宠轮询已启动");
    }

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            try {
                step();
            } catch (Throwable t) {
                Log.w(TAG, "step 失败", t);
            }
            if (handler != null) {
                handler.postDelayed(this, TICK_MS);
            }
        }
    };

    private static void step() {
        boolean show = Config.bool(K_SHOW, true);
        boolean wanted = show && (Config.bool(Config.KEY_FATFISH, false)
                || Config.bool(Config.KEY_FATFISH_GROUP_REPLY, false));
        if (!wanted) {
            remove();
            return;
        }
        // 巡逻的启动开关交给这里兜底。
        //
        // 原来只有 FatFishHook 的 Activity#onResume 和面板拨开关会调 syncWithConfig，
        // 而抖音的启动页（splash）常留一个「有记录、没实例」的僵尸窗口在前台，
        // onResume 迟迟不来 —— 用户把群都勾上了，巡逻却一次都没启动，
        // 表现就是「开了群，一句不回」。桌宠这条循环是确定在跑的，让它每拍确认一次
        // 最省事：syncWithConfig 是幂等的，已经跑起来时只读两个开关就返回。
        com.doudi.module.hook.SessionPatrol.syncWithConfig();
        Activity activity = ActivityTracker.current();
        if (activity == null || activity.getWindow() == null) {
            remove();
            return;
        }
        View decor = activity.getWindow().getDecorView();
        if (decor == null) {
            remove();
            return;
        }
        // 2026-12-06 三次返工后的结论：**会话页一律零介入**。
        //
        // 之前这里还留了一个「只绑定会话 id、不摆 UI」的分支，仍然会踩两条线：
        //   ① ChatPage.isChat(activity) 每秒把会话页那棵上千节点的树走一遍，
        //      每个带 id 的节点还要查一次资源名 —— 主线程被持续占住，
        //      返回键的 down/up 跟踪被打断（旧桌宠栽的就是这个）；
        //   ② bindCurrentPage 即便只读 intent，也会在每次页面变化时触发
        //      bindPageConversation → SessionBinder → 写盘。
        // 现在会话页一次都不判：判定「是不是消息页」失败就直接退出，
        // 既不加 View、也不做树遍历，返回键完全归宿主。
        //
        // 回复的精准性不靠这里：发送前 pageMatches 会用「当前页会话 id + 标题 +
        // 屏幕上那句话」三路证据校验，对不上就排队不发（切回去再补）。
        if (!isMessagePage(activity, decor)) {
            remove();
            return;
        }
        if (popup != null && popup.isShowing() && fabHost == activity) {
            return;
        }
        attach(decor, activity);
    }

    /**
     * 当前是不是「消息列表页」。
     *
     * <p>先看会话行（便宜），**再**用 ChatPage 排除聊天页（贵）。
     * 反过来写的话，会话页每秒都会被整棵扫一遍 —— 那正是返回键被拖死的直接原因。
     * 聊天页里虽然也有 RecyclerView，但会话行有固定的高度与左侧头像位，
     * 扫不出 3 行就直接返回，不会走到 ChatPage。
     */
    private static boolean isMessagePage(Activity activity, View decor) {
        try {
            java.util.List<?> rows = MessageListScanner.scanPositions(decor, 6);
            if (rows == null || rows.size() < 3) {
                return false;
            }
            if (ChatPage.isChat(activity)) {
                return false;
            }
            // 再确认一次「底部导航停在消息 tab」。
            // 只靠会话行不够：朋友页、我页也常有头像列表，扫得出 3 行就误判，
            // 桌宠会跟着飘到那些页面上。底部字是「消息」且位置在屏底，才算真的在消息页。
            return onMessageTab(decor);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 底部导航里「消息」这个 tab 是否可见且贴底。只走一遍轻量遍历，节点数封顶。 */
    private static boolean onMessageTab(View decor) {
        try {
            android.graphics.Rect dr = new android.graphics.Rect();
            if (!decor.getGlobalVisibleRect(dr) || dr.height() <= 0) {
                return false;
            }
            int bottomLine = dr.top + (int) (dr.height() * 0.82f);
            return findTabText(decor, bottomLine, 0, new int[]{0}) > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int findTabText(View v, int bottomLine, int depth, int[] budget) {
        if (v == null || budget[0] > 400 || depth > 40) {
            return 0;
        }
        budget[0]++;
        if (!v.isShown()) {
            return 0;
        }
        if (v instanceof android.widget.TextView) {
            CharSequence text = ((android.widget.TextView) v).getText();
            if (text != null && "消息".equals(text.toString().trim())) {
                android.graphics.Rect r = new android.graphics.Rect();
                if (v.getGlobalVisibleRect(r) && r.centerY() > bottomLine) {
                    return 1;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                if (findTabText(group.getChildAt(i), bottomLine, depth + 1, budget) > 0) {
                    return 1;
                }
            }
        }
        return 0;
    }

    private static void attach(View decor, Activity activity) {
        remove();
        try {
            ImageView view = new ImageView(activity);
            Drawable d = pet(activity);
            view.setImageDrawable(d != null ? d : fallback(activity));
            view.setScaleType(ImageView.ScaleType.FIT_CENTER);
            view.setTag(OVERLAY_TAG);
            view.setAlpha(0.97f);
            view.setClickable(true);
            view.setOnTouchListener(new DragTouch(activity, view));

            int size = dp(activity, 62);
            fabSize = size;
            int screenW = decor.getWidth() > 0 ? decor.getWidth()
                    : activity.getResources().getDisplayMetrics().widthPixels;
            int screenH = decor.getHeight() > 0 ? decor.getHeight()
                    : activity.getResources().getDisplayMetrics().heightPixels;
            // 位置沿用旧版的键：840/953 这类值是像素，老用户拖到哪就还在哪。
            fabX = clamp(Config.integerFor(K_X, screenW - size - dp(activity, 8)),
                    0, Math.max(0, screenW - size));
            fabY = clamp(Config.integerFor(K_Y, screenH / 2),
                    0, Math.max(0, screenH - size));

            PopupWindow win = new PopupWindow(view, size, size, false);
            win.setFocusable(false);        // 不抢焦点：返回键永远归宿主
            win.setTouchable(true);
            win.setOutsideTouchable(false);
            win.setClippingEnabled(true);
            // 关键：必须让窗口「非模态」。
            //
            // 默认 touchModal=true 时，这个 PopupWindow 会把自己当成一个模态窗口，
            // 系统手势导航（左右边缘滑动返回）在它的窗口范围内不触发 —— 实测：
            // 会话页右边缘右滑，页面一动不动，用户看到的就是「点不了返回」。
            // 关掉 touchModal 后，窗口外的触摸事件照常交给下层窗口和系统手势。
            try {
                java.lang.reflect.Method m = PopupWindow.class
                        .getDeclaredMethod("setTouchModal", boolean.class);
                m.setAccessible(true);
                m.invoke(win, false);
            } catch (Throwable ignored) {
            }
            try {
                win.setElevation(dp(activity, 6));
            } catch (Throwable ignored) {
            }
            win.showAtLocation(decor, Gravity.TOP | Gravity.LEFT, fabX, fabY);

            popup = win;
            fab = view;
            fabHost = activity;
            Log.i(TAG, "已挂到会话页 " + activity.getClass().getSimpleName()
                    + " x=" + fabX + " y=" + fabY + " 图=" + (d != null));
            Logs.add("大肥鱼桌宠：会话页已出现");
        } catch (Throwable t) {
            Log.w(TAG, "挂载失败", t);
            Logs.error("桌宠挂载失败 " + t.getClass().getSimpleName());
        }
    }

    private static void remove() {
        PopupWindow win = popup;
        popup = null;
        fab = null;
        fabHost = null;
        if (win == null) {
            return;
        }
        try {
            win.dismiss();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 拖动 + 点击
    // ------------------------------------------------------------------

    private static final class DragTouch implements View.OnTouchListener {

        private final Activity activity;

        DragTouch(Activity activity, ImageView view) {
            this.activity = activity;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    downX = fabX;
                    downY = fabY;
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downRawX;
                    float dy = e.getRawY() - downRawY;
                    if (!dragging && Math.hypot(dx, dy) > dp(activity, 8)) {
                        dragging = true;
                    }
                    if (dragging) {
                        int[] limit = screenLimit(activity);
                        fabX = clamp(downX + (int) dx, 0, Math.max(0, limit[0] - fabSize));
                        fabY = clamp(downY + (int) dy, 0, Math.max(0, limit[1] - fabSize));
                        if (popup != null && popup.isShowing()) {
                            popup.update(fabX, fabY, fabSize, fabSize);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) {
                        // 位置落盘：下次进会话还在原地。旧版也是这么存的。
                        Config.putIntFor(K_X, fabX);
                        Config.putIntFor(K_Y, fabY);
                        Log.i(TAG, "位置已保存 x=" + fabX + " y=" + fabY);
                    } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        try {
                            // 消息页没有「当前会话」，所以点开的是「大肥鱼 · 按群开关」：
                            // 一列群名，每个后面一个开关，直接决定哪些群让 AI 回。
                            com.doudi.module.ui.PanelBuilder.showGlobalReplyDialog(activity);
                        } catch (Throwable t) {
                            Logs.error("桌宠：打开按群开关失败 " + t.getClass().getSimpleName());
                        }
                    }
                    dragging = false;
                    return true;
                default:
                    return false;
            }
        }
    }

    private static int[] screenLimit(Activity activity) {
        try {
            int w = activity.getResources().getDisplayMetrics().widthPixels;
            int h = activity.getResources().getDisplayMetrics().heightPixels;
            return new int[]{w, h};
        } catch (Throwable t) {
            return new int[]{1080, 2400};
        }
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }

    // ------------------------------------------------------------------
    // 形象：优先读模块 APK 里的 fatfish_pet.png
    // ------------------------------------------------------------------

    private static Drawable pet(Activity activity) {
        if (petDrawable != null || petLoadFailed) {
            return petDrawable;
        }
        // 1) 模块包上下文：模块正常安装时这条最省事。
        try {
            petDrawable = com.doudi.module.ui.ModuleArt.fromModule(activity, "fatfish_pet");
        } catch (Throwable ignored) {
        }
        // 2) 模块 ClassLoader 直接读 APK 里的 assets。
        if (petDrawable == null) {
            try {
                java.io.InputStream in = FatFishFab.class.getClassLoader()
                        .getResourceAsStream("assets/fatfish_pet.png");
                if (in != null) {
                    Bitmap bmp = BitmapFactory.decodeStream(in);
                    in.close();
                    if (bmp != null) {
                        petDrawable = new BitmapDrawable(activity.getResources(), bmp);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        String apk = petDrawable == null ? moduleApkPath() : null;
        if (apk != null) {
            try {
                AssetManager am = AssetManager.class.getDeclaredConstructor().newInstance();
                AssetManager.class.getMethod("addAssetPath", String.class).invoke(am, apk);
                @SuppressWarnings("deprecation")
                Resources res = new Resources(am,
                        activity.getResources().getDisplayMetrics(),
                        activity.getResources().getConfiguration());
                int id = res.getIdentifier("fatfish_pet", "drawable", "com.doudi.module");
                if (id != 0) {
                    petDrawable = res.getDrawable(id);
                }
            } catch (Throwable t) {
                Log.w(TAG, "读模块资源失败", t);
            }
            if (petDrawable == null) {
                try {
                    java.util.zip.ZipFile zip = new java.util.zip.ZipFile(apk);
                    java.util.zip.ZipEntry entry = zip.getEntry("assets/fatfish_pet.png");
                    if (entry != null) {
                        Bitmap bmp = BitmapFactory.decodeStream(zip.getInputStream(entry));
                        if (bmp != null) {
                            petDrawable = new BitmapDrawable(activity.getResources(), bmp);
                        }
                    }
                    zip.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (petDrawable == null) {
            petLoadFailed = true;
            Log.w(TAG, "没取到桌宠图片，用兜底形象");
        }
        return petDrawable;
    }

    /** 模块自己的 APK 路径（模块 ClassLoader 的 code source）。 */
    private static String moduleApkPath() {
        try {
            java.security.CodeSource cs = FatFishFab.class.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            java.net.URI uri = cs.getLocation().toURI();
            java.io.File file = new java.io.File(uri);
            return file.exists() ? file.getAbsolutePath() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取不到图时的兜底：蓝色圆底 + 白色「鱼」字，至少看得出入口在哪。 */
    private static Drawable fallback(Activity activity) {
        int size = dp(activity, 62);
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xFF3D5AFE);
        canvas.drawOval(new RectF(0, 0, size, size), paint);
        paint.setColor(Color.WHITE);
        paint.setTextSize(size * 0.44f);
        paint.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = size / 2f - (fm.ascent + fm.descent) / 2f;
        canvas.drawText("鱼", size / 2f, baseline, paint);
        return new BitmapDrawable(activity.getResources(), bmp);
    }

    private static int dp(Activity activity, int value) {
        try {
            return Math.round(value * activity.getResources().getDisplayMetrics().density);
        } catch (Throwable t) {
            return value * 3;
        }
    }
}
