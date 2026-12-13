package com.doudi.module.hook;

import android.app.Activity;
import android.app.Dialog;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

import com.doudi.module.Config;
import com.doudi.module.ui.PanelBuilder;

/**
 * 在抖音进程内直接弹一个全屏面板。
 *
 * 之前是 startActivity 到模块自己的配置页（另一个 App），抖音会拦一道「即将前往第三方应用」的风险提示。
 * 改成在宿主 Activity 上挂 Dialog：不跨应用、不跳转，自然没有那个提示，也不用 Instrumentation 换 Activity。
 */
public final class DoudiPanel {

    private static final String TAG = "DouDi/Panel";

    /**
     * 当前正在显示的面板。
     *
     * <p>为什么要留着引用：Dialog 一旦 show 出去又没被正常 dismiss（换主题重建、
     * 宿主 Activity 被回收、构建过程中抛异常），它会变成一个**尺寸 0×0 的隐形窗口**，
     * 而且我们还清了 FLAG_NOT_FOCUSABLE —— 它是可聚焦的。
     * 结果就是它一直压在抖音上面吃按键：用户点返回，第一下只是把这个看不见的
     * Dialog 关掉，页面纹丝不动，看起来就是「返回没反应」。
     * 所以每次要显示新面板前，先把上一个彻底关掉；显示后再校验一次尺寸。
     */
    private static volatile Dialog sShowing;

    /**
     * 上一次关闭面板的时间。
     *
     * <p>有个很烦的穿透：点「关闭」时 Dialog 在 ACTION_DOWN 就 dismiss 了，
     * 紧接着的 ACTION_UP 落到后面设置页的「抖牛」入口上，又把面板打开一次，
     * 表现就是「怎么点都关不掉」。这里关掉后 700ms 内忽略重新打开。
     */
    private static volatile long sLastDismissAt;

    private DoudiPanel() {
    }

    public static void show(Activity host) {
        show(host, false);
    }

    private static void show(Activity host, boolean force) {
        // 关闭按钮现在自己消费触摸事件了，这里只留一个很短的保护窗口，
        // 太长会把用户「关掉后马上又点开」的正常操作也吞掉（点了没反应，
        // 点击还会穿到下面的「我的钱包」卡片上）。
        if (!force && System.currentTimeMillis() - sLastDismissAt < 250L) {
            return;
        }
        try {
            dismissShowing();
            // 弹面板前先把输入法收掉。
            //
            // 这里是「返回键失灵」的真正来源：面板 Dialog 抢了焦点，
            // 而输入法窗口还挂在后面那个 Activity 上（mIsInputViewShown=true、
            // mServedView 指向已经结束的页面）。之后每按一次返回，
            // 输入法都当成「先把我收起来」，事件被吃掉，页面纹丝不动。
            hideIme(host);
            final Dialog dialog = new Dialog(host,
                    android.R.style.Theme_DeviceDefault_Light_NoActionBar);
            sShowing = dialog;
            PanelBuilder.Store store = new HostStore(host);
            // 切换主题后整个面板要重搭：Dialog 是一次性布局，只改颜色变量不会重绘。
            Runnable reopen = () -> new android.os.Handler(android.os.Looper.getMainLooper())
                    .post(() -> {
                        try {
                            dialog.dismiss();
                        } catch (Throwable ignored) {
                        }
                        show(host, true);
                    });
            View content = PanelBuilder.build(host, store, dialog::dismiss, true, reopen);
            dialog.setContentView(content);
            dialog.setOnDismissListener(d -> {
                sLastDismissAt = System.currentTimeMillis();
                if (sShowing == d) {
                    sShowing = null;
                }
            });

            Window window = dialog.getWindow();
            if (window != null) {
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                // 深色模式下窗口底色也得跟着换，否则圆角外会露一圈白。
                window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                        Config.darkMode() ? PanelBuilder.BG : 0xFFFFFFFF));
                window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            }
            dialog.show();
            if (window != null) {
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            }
            // 尺寸校验：内容没测量出来（0×0）时这个 Dialog 是看不见的，
            // 但它可聚焦、会吃掉返回键。宁可关掉重来，也不能留一个隐形窗口在上面。
            content.post(() -> {
                try {
                    if (content.getWidth() <= 0 || content.getHeight() <= 0) {
                        Log.w(TAG, "面板内容尺寸为 0，判定为无效弹窗，主动关闭");
                        dialog.dismiss();
                    }
                } catch (Throwable ignored) {
                }
            });
            Log.i(TAG, "面板已弹出");
        } catch (Throwable t) {
            Log.e(TAG, "弹面板失败", t);
            try {
                android.widget.Toast.makeText(host, "抖牛：面板打开失败 " + t.getClass().getSimpleName(),
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 收掉输入法窗口。
     *
     * <p>为什么这个必须做：面板是个独立 Dialog 窗口，抢了输入焦点；
     * 而输入法（搜狗/百度这几种都中招）会把自己记成「仍然显示中」，
     * mServedView 还指着面板弹出前那个页面。等面板关掉、用户继续在抖音里操作时，
     * 每按一次返回，输入法都先拦下来「收自己」，返回键就这么被吃掉了 ——
     * 表现就是「点了没反应」，跟哪个功能开着没关系。
     */
    static void hideIme(Activity activity) {
        try {
            View decor = activity.getWindow() == null
                    ? null : activity.getWindow().getDecorView();
            if (decor == null || decor.getWindowToken() == null) {
                return;
            }
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) activity.getSystemService(
                            android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(decor.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把可能残留的面板窗口彻底关掉（隐形窗口会吃掉宿主的返回键）。 */
    private static void dismissShowing() {        Dialog dialog = sShowing;
        sShowing = null;
        if (dialog == null) {
            return;
        }
        try {
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (Throwable ignored) {
        }
    }
}
