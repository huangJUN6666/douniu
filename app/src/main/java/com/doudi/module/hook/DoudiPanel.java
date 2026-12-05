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
            final Dialog dialog = new Dialog(host,
                    android.R.style.Theme_DeviceDefault_Light_NoActionBar);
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
            dialog.setOnDismissListener(d -> sLastDismissAt = System.currentTimeMillis());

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
}
