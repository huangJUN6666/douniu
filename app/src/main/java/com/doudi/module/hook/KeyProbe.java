package com.doudi.module.hook;

import android.app.Activity;
import android.view.KeyEvent;

import com.doudi.module.util.Logs;

/**
 * 返回键探针：只记录，**绝不改变任何行为**。
 *
 * <p>要回答的问题只有一个：进群之后按返回，按键到底有没有到达 Activity？
 * <ul>
 *   <li>有日志、宿主返回 true，但页面不动 → 宿主自己消费了却不 pop fragment；</li>
 *   <li>有日志、返回 false → 没人消费，事件该继续往上走却没走；</li>
 *   <li>完全没有日志 → 按键根本没到 Activity，问题在窗口/焦点/输入法那一层。</li>
 * </ul>
 *
 * <p>定位完之后这个类会删掉（或留作诊断开关），不参与业务逻辑。
 */
public final class KeyProbe {

    private static boolean sInstalled;
    private static long sAt;
    private static int sInSec;

    private KeyProbe() {
    }

    public static void install(io.github.libxposed.api.XposedModule module) {
        if (sInstalled) {
            return;
        }
        try {
            java.lang.reflect.Method m = Activity.class
                    .getDeclaredMethod("dispatchKeyEvent", KeyEvent.class);
            m.setAccessible(true);
            module.hook(m).intercept(chain -> {
                Object arg = chain.getArg(0);
                Object result = chain.proceed();
                try {
                    if (arg instanceof KeyEvent) {
                        KeyEvent e = (KeyEvent) arg;
                        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                            report(chain.getThisObject(), e, result);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            sInstalled = true;
            Logs.add("按键探针：已挂 Activity#dispatchKeyEvent（只看 BACK，不改行为）");
        } catch (Throwable t) {
            Logs.add("按键探针：挂接失败 " + t.getClass().getSimpleName());
        }
    }

    private static void report(Object self, KeyEvent e, Object result) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sAt >= 1000L) {
            sAt = now;
            sInSec = 0;
        }
        if (sInSec >= 6) {
            return;             // 防刷屏：一秒最多 6 条
        }
        sInSec++;
        String cls = self == null ? "null" : self.getClass().getSimpleName();
        String focus;
        try {
            focus = String.valueOf(((Activity) self).hasWindowFocus());
        } catch (Throwable t) {
            focus = "?";
        }
        Logs.add("按键探针：BACK action=" + e.getAction()
                + " at=" + cls + " 有焦点=" + focus
                + " 宿主返回=" + result);
    }
}
