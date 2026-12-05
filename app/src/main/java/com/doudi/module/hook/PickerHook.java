package com.doudi.module.hook;

import android.app.Activity;
import android.content.Intent;
import android.util.Log;

import com.doudi.module.util.Logs;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 系统相册选择的回传通道。
 *
 * <p>面板挂在抖音的 Activity 里，自己没有 onActivityResult，所以拉起系统照片选择器后
 * 拿不到结果。这里 hook 宿主的 {@code Activity#onActivityResult}，按 requestCode 认领
 * 属于我们的那次回调，把 URI 交给 {@link com.doudi.module.ui.PanelBuilder}。
 *
 * <p>为什么不自己扫 MediaStore：扫出来的是「所有图片」，没有相册分组、没有最近项目、
 * 也不会走系统的权限弹窗，和微信/QQ 的体验差得远，而且用户找不到自己想选的那张。
 */
public final class PickerHook {

    private static final String TAG = "DouDi/Picker";
    private static boolean installed;

    private PickerHook() {
    }

    public static void install(XposedModule module, ClassLoader classLoader) {
        if (installed) {
            return;
        }
        installed = true;
        try {
            Class<?> activity = Class.forName("android.app.Activity", false, classLoader);
            int count = 0;
            for (Method method : activity.getDeclaredMethods()) {
                if (!"onActivityResult".equals(method.getName())) {
                    continue;
                }
                Class<?>[] types = method.getParameterTypes();
                if (types.length < 2 || types[0] != int.class || types[1] != int.class) {
                    continue;
                }
                method.setAccessible(true);
                module.hook(method).intercept((XposedInterface.Chain chain) -> {
                    Object[] args = chain.getArgs().toArray();
                    Object result = chain.proceed();
                    try {
                        int requestCode = args.length > 0 && args[0] instanceof Integer
                                ? (Integer) args[0] : -1;
                        int resultCode = args.length > 1 && args[1] instanceof Integer
                                ? (Integer) args[1] : Activity.RESULT_CANCELED;
                        Intent data = null;
                        for (Object arg : args) {
                            if (arg instanceof Intent) {
                                data = (Intent) arg;
                            }
                        }
                        com.doudi.module.ui.PanelBuilder.onActivityResult(
                                requestCode, resultCode, data);
                    } catch (Throwable t) {
                        Logs.error("相册回传处理失败 " + t.getClass().getSimpleName());
                    }
                    return result;
                });
                count++;
            }
            Log.i(TAG, "onActivityResult 已挂 " + count + " 个重载");
        } catch (Throwable t) {
            Logs.error("相册回传挂接失败 " + t.getClass().getSimpleName());
        }
    }
}
