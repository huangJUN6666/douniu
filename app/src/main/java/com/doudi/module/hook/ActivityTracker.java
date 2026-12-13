package com.doudi.module.hook;

import android.app.Activity;

import com.doudi.module.util.Logs;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 当前前台 Activity 的记录点。
 *
 * <p>原本这个职责挂在 {@code FatFishHook} 的 {@code Activity#onResume} 钩子上，
 * 2026-12-12 把「大肥鱼自动刷视频 / 自动点赞 / 自动评论」整条链路删掉之后，
 * 群回复、群巡逻、红包、远程指令、面板命令都还在用它取宿主 Activity，
 * 所以单独抽成这个类 —— 它现在只做一件事：记住最后 resume 的那个 Activity。
 *
 * <p>为什么必须单独一个类，而不是各处自己去反射 ActivityThread：
 * 会话页/面板页的判定都要求「这一拍拿到的 Activity 和界面是同一个」，
 * 各自反射会有时间差，判定会来回翻。统一在一个 onResume 钩子里更新，
 * 全模块读到的是同一个值。
 */
public final class ActivityTracker {

    private static volatile Activity sCurrent;
    /** 弱引用兜底：Activity 被回收后不能把整棵树吊在模块里。 */
    private static volatile WeakReference<Activity> sWeak = new WeakReference<>(null);

    private static volatile Runnable sOnResumeHook;

    private ActivityTracker() {
    }

    /** 最近一次 onResume 的 Activity；没有就返回 null。 */
    public static Activity current() {
        Activity activity = sCurrent;
        if (activity != null) {
            return activity;
        }
        WeakReference<Activity> ref = sWeak;
        return ref == null ? null : ref.get();
    }

    /** 由监听方自行更新（例如宿主直接回调时）。 */
    public static void set(Activity activity) {
        if (activity == null) {
            return;
        }
        sCurrent = activity;
        sWeak = new WeakReference<>(activity);
    }

    /**
     * 装一次就够了，重复调用无副作用。
     *
     * @param onResumeExtra 每次宿主 resume 时要顺带做的事（远程指令通道、面板通道、
     *                      群巡逻同步）。可以传 null。
     */
    public static synchronized void install(XposedModule module, Runnable onResumeExtra) {
        sOnResumeHook = onResumeExtra;
        if (installed) {
            return;
        }
        installed = true;
        try {
            Method onResume = Activity.class.getDeclaredMethod("onResume");
            onResume.setAccessible(true);
            module.hook(onResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity) {
                    set((Activity) self);
                }
                try {
                    Runnable extra = sOnResumeHook;
                    if (extra != null) {
                        extra.run();
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
            Logs.add("页面切换：已监听（ActivityTracker）");
        } catch (Throwable t) {
            Logs.error("页面切换监听失败 " + t.getClass().getSimpleName());
        }
    }

    private static boolean installed;

    /** 兼容旧调用点：只装监听，不带额外动作。 */
    public static void install(XposedModule module) {
        install(module, null);
    }

    /**
     * 宿主 resume 时的附加动作集中在这里，由 DouDiModule 传入。
     *
     * <p>放在 ActivityTracker 里而不是散在各功能里，是因为这些通道都要「有界面」才可用：
     * 没有 Activity 时打开面板、发远程指令都是空转。
     */
    public static Runnable hostResumeActions() {
        return () -> {
            try {
                Activity activity = current();
                if (activity == null) {
                    return;
                }
                RemoteCmd.install(activity);
                PanelCmd.install(activity);
                SessionPatrol.syncWithConfig();
            } catch (Throwable ignored) {
            }
        };
    }
}
