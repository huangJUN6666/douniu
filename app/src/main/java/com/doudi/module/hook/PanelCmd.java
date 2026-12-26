package com.doudi.module.hook;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.doudi.module.util.Logs;

/**
 * 让模块 App 能「直达」宿主里的面板。
 *
 * <p>配置页那张「打开模块设置」的卡，如果只是拉起抖音，用户还得自己 我 → 设置 → 插件 → 抖牛，
 * 等于没定位到模块。这里在宿主进程里挂一个广播接收器：模块 App 先把抖音拉到前台，
 * 再发一条 {@link #ACTION} 广播，这边等到 Activity 就绪就把面板弹出来。
 *
 * <h3>为什么不是文件轮询</h3>
 * {@link RemoteCmd} 那套读 {@code /sdcard/Android/media/<宿主>/} 的文件只适合 adb 调试：
 * 模块 App 写不进别的 App 的 media 目录（分区存储），普通用户也用不了。
 * 广播没有这个限制，代价是要处理 Android 13+ 的动态注册导出标志。
 *
 * <h3>权限</h3>
 * 接收器用 {@code com.doudi.module.permission.OPEN_PANEL}（signature 级）保护：
 * 只有装了同一个签名的模块 App 发的广播才会被收下，别的 App 发了也进不来。
 */
public final class PanelCmd {

    /** 模块 App → 宿主进程：把面板弹出来。 */
    public static final String ACTION = "com.doudi.module.OPEN_PANEL";

    /** signature 级权限，只有同签名的模块 App 持有。 */
    private static final String PERMISSION = "com.doudi.module.permission.OPEN_PANEL";

    /** 冷启动时 Activity 还没起来，最多重试这么多次（400ms 一次，约 8 秒）。 */
    private static final int MAX_ATTEMPTS = 20;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    private static volatile boolean sInstalled;

    /** 上一次真的把面板弹出来的时刻：模块 App 会连发几条广播，靠这个去重，免得叠出好几个 Dialog。 */
    private static long sOpenedAt;

    private PanelCmd() {
    }

    /**
     * 挂在已经拿到手的 Activity 上注册接收器。
     *
     * <p>宿主进程里拿不到 Application 的稳定引用，但任意 Activity 的 onResume 一定先于
     * 用户点按钮发生，借它的 applicationContext 注册一次就够。
     */
    static void install(Activity activity) {
        if (sInstalled || activity == null) {
            return;
        }
        sInstalled = true;
        try {
            Context ctx = activity.getApplicationContext();
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !ACTION.equals(intent.getAction())) {
                        return;
                    }
                    // 君臣关系：四个宿主没全部勾选时不弹面板。
                    if (!HostGate.allowEntry()) {
                        Logs.add("面板直达：勾选未齐（缺 " + HostGate.missingLabels() + "），已拦截");
                        return;
                    }
                    // 模块 App 在宿主冷启动期间会连发几条，这里只认第一条
                    if (System.currentTimeMillis() - sOpenedAt < 6000L) {
                        return;
                    }
                    openWhenReady(0);
                }
            };
            IntentFilter filter = new IntentFilter(ACTION);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(receiver, filter, PERMISSION, null,
                        Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter, PERMISSION, null);
            }
            Logs.add("面板直达通道已就绪");
        } catch (Throwable t) {
            sInstalled = false;
            Logs.error("面板直达通道注册失败 " + t.getClass().getSimpleName());
        }
    }

    private static void openWhenReady(final int attempt) {
        HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                Activity host = ActivityTracker.current();
                if (host == null || host.isFinishing()) {
                    if (attempt < MAX_ATTEMPTS) {
                        openWhenReady(attempt + 1);
                    } else {
                        Logs.error("面板直达：宿主一直没就绪，放弃");
                    }
                    return;
                }
                try {
                    DoudiPanel.show(host);
                    sOpenedAt = System.currentTimeMillis();
                    Logs.add("面板已由模块 App 唤起");
                } catch (Throwable t) {
                    Logs.error("面板直达失败 " + t.getClass().getSimpleName());
                }
            }
        }, 400L);
    }
}
