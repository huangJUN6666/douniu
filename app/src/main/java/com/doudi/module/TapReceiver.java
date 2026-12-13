package com.doudi.module;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 「系统级点击」的执行端。
 *
 * <h3>为什么必须有这个类</h3>
 * 2026-12-07 真机实测：抖音评论面板里的「发送」是自绘键盘工具栏上的控件，
 * <b>窗口层和 View 层的触摸注入它一概不认</b> —— 同一个坐标
 * （966,1294）用 {@code adb shell input tap} 一点就发出去，
 * 而进程内八种派发方式（DecorView / 自身 / 父容器 / performClick /
 * 输入法动作 / 回车 / 可点祖先 / 无障碍点击）全部无效。
 *
 * <p>也就是说只有「系统级输入注入」这条路。落在抖音进程里调 {@code su}
 * 等于让 Magisk 给<b>抖音</b>授 root —— 那会带来封号/闪退风险，用户明确拒绝。
 * 所以改成：抖音进程里的钩子发一条广播，由<b>模块 App 自己</b>的进程去执行
 * {@code su -c input tap}。root 只给模块，宿主依旧拿不到。
 *
 * <h3>为什么不做权限校验</h3>
 * 发送方是抖音进程（uid 10314），它没有本 App 的 signature 权限，
 * 加了校验反而会把自己的请求挡在外面。这里只做<b>命令白名单</b>：
 * 只接受以 {@code input } 开头的串，且长度受限，杜绝被当成通用 root 执行器。
 */
public class TapReceiver extends BroadcastReceiver {

    /** 广播 action：抖音进程里的钩子 → 本 App 进程 */
    public static final String ACTION = "com.doudi.module.TAP";

    /** 单条命令长度上限：够放两三个 input tap，防止被塞长脚本 */
    private static final int MAX_CMD = 240;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        final String cmd = intent.getStringExtra("cmd");
        if (cmd == null) {
            return;
        }
        String c = cmd.trim();
        if (c.isEmpty() || c.length() > MAX_CMD || !c.startsWith("input ")) {
            return;
        }
        // 广播接收器的生命周期只有几毫秒，su 起进程要几百毫秒 —— 必须 goAsync 续命
        final PendingResult pending = goAsync();
        new Thread(() -> {
            Process p = null;
            try {
                // 一条 su 里跑完所有点击，比每条起一次 su 快一倍以上
                p = new ProcessBuilder("su", "-c", c)
                        .redirectErrorStream(true)
                        .start();
                int rc = p.waitFor();
                // 这里必须留痕：su 被拒（没授权）、input 不存在、注入被拦，
                // 三种在抖音那边看起来都是「点了没反应」，只有这边能分清。
                android.util.Log.i("DouDi", "TapReceiver：su rc=" + rc + " cmd=" + c
                        + (rc == 0 ? "" : " 输出=" + readOut(p)));
            } catch (Throwable t) {
                android.util.Log.i("DouDi", "TapReceiver：su 起不来 "
                        + t.getClass().getSimpleName() + "（多半是没 root / 用户拒绝授权）");
            } finally {
                if (p != null) {
                    try {
                        p.destroy();
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    pending.finish();
                } catch (Throwable ignored) {
                }
            }
        }, "doudi-tap").start();
    }

    /** 读一小段输出就够定位，别把整段 stderr 灌进日志。 */
    private static String readOut(Process p) {
        try {
            java.io.InputStream in = p.getInputStream();
            byte[] buf = new byte[256];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, "UTF-8").trim();
        } catch (Throwable t) {
            return "";
        }
    }
}
