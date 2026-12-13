package com.doudi.module.guard;

import android.util.Log;

/**
 * 反调试 / 反注入探针。
 *
 * <p><b>真正的检测在 native 层</b>：{@code libdouniu_core.so} 会检查
 * {@code TracerPid}、{@code /proc/self/maps} 里的 frida/xposed 特征、以及
 * {@code Debug.isDebuggerConnected()} 的 native 等价物。Java 这里只是一层便宜的
 * 快速判断，命中后不阻断，只把结果写进日志，供作者在用户反馈里分辨
 * 「功能失效」是环境问题还是代码问题。
 *
 * <p>刻意不抛异常、不退出进程：模块跑在宿主里，任何过激动作都会让抖音闪退，
 * 代价远大于防住一次调试。
 */
public final class AntiTamper {

    private static final String TAG = "DouDi/Guard";

    /** 命中特征时写入的状态，面板只读展示。 */
    private static volatile String sFlag = "";

    private AntiTamper() {
    }

    /** 启动时探测一次；任何异常都吞掉，绝不影响宿主。 */
    public static void probe() {
        try {
            StringBuilder flags = new StringBuilder();
            if (android.os.Debug.isDebuggerConnected()) {
                flags.append("dbg;");
            }
            String maps = readMaps();
            if (maps != null) {
                if (maps.contains("frida")) {
                    flags.append("frida;");
                }
                if (maps.contains("xposed") || maps.contains("lsposed")) {
                    flags.append("xposed;");
                }
            }
            sFlag = flags.toString();
            Log.i(TAG, "anti-tamper probe flags=" + (sFlag.isEmpty() ? "none" : sFlag));
        } catch (Throwable ignored) {
        }
    }

    /** 只读前 64KB，避免在大进程里把 maps 整个读进来。 */
    private static String readMaps() {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream("/proc/self/maps");
            byte[] buf = new byte[64 * 1024];
            int n = in.read(buf);
            return n <= 0 ? null : new String(buf, 0, n, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 探测结果，供面板展示（空串＝干净）。 */
    public static String flag() {
        return sFlag;
    }
}
