package com.doudi.module.hook;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 红果免费短剧（com.phoenix.read）去广告。
 *
 * <p>红果的广告开关不在 {@code isSupportAd} 那套抖音接口里，而是走 AB 配置模型
 * （{@code com.dragon.read.base.ssconfig.model.*}）：开屏、阅读页信息流、短剧中插、
 * 暂停广告、片尾广告、评论区广告各自一个总开关字段，宿主读配置后决定要不要请求广告。
 *
 * <h3>三层做法</h3>
 * <ol>
 *   <li><b>配置模型改写</b>：hook Gson 反序列化与 {@code AdAbSettingsHelper} 的配置 getter，
 *       拿到广告配置对象后把总开关字段改成 false（参考 Peeler 的 Gson 后处理思路）。</li>
 *   <li><b>广告落地页拦截</b>：{@code AdLandingActivity} / {@code NewAdLandingActivity} /
 *       {@code NormalAdLandingActivity} 先走完原 onCreate 再 finish，避免点开广告页。</li>
 *   <li><b>开关</b>：{@link Config#hgAdBlock()}，红果面板里可关。</li>
 * </ol>
 */
public final class HongguoAdBlock {

    private static final String TAG = "DouDi/HgAd";

    /** 广告配置模型所在的包（含番茄 onestop 同名模型）。 */
    private static final String[] MODEL_PREFIXES = {
            "com.dragon.read.base.ssconfig.model.",
            "com.bytedance.tomato.onestop.config.model.",
    };

    /**
     * 广告总开关字段名。命中即置 false。
     *
     * <p>只列「总开关」：那些 enable*Optimize / enable*Monitor 是优化项，关掉没意义还
     * 可能让宿主走进没测过的分支；真正决定「出不出广告」的是下面这些。
     */
    private static final String[] FALSE_FIELDS = {
            "shortVideoAdEnable",          // 短剧视频中插
            "landscapeInsertAdEnable",     // 横屏中插
            "enableMultiSeriesFlowAd",     // 多集连播信息流广告
            "enableShortStoryAd",          // 短故事广告
            "enablePauseAd",               // 暂停广告
            "enableCoinBox",               // 暂停页金币宝箱
            "enableRecommendFlowAd",       // 推荐流广告
            "enableSeriesCommentAd",       // 评论区广告
            "enableStoryAd",               // 剧情广告
            "enableBackPatchAd",           // 回补贴片
            "enableCepAdStrategy",         // 券类广告策略
    };

    /** 广告落地页 / 开屏广告页：走完原 onCreate 后立即关闭。 */
    private static final String[] AD_ACTIVITIES = {
            "com.dragon.read.ad.dark.ui.AdLandingActivity",
            "com.dragon.read.ad.dark.ui.NewAdLandingActivity",
            "com.dragon.read.pages.splash.ad.NormalAdLandingActivity",
    };

    private static final String HELPER =
            "com.dragon.read.component.biz.impl.absettings.AdAbSettingsHelper";

    private static final java.util.concurrent.atomic.AtomicInteger PATCHED =
            new java.util.concurrent.atomic.AtomicInteger();

    private static final java.util.concurrent.atomic.AtomicBoolean LOGGED_FIRST =
            new java.util.concurrent.atomic.AtomicBoolean();

    private HongguoAdBlock() {
    }

    public static void install(XposedModule module, ClassLoader loader) {
        int gson = hookGson(module, loader);
        int helper = hookHelper(module, loader);
        int acts = hookAdActivities(module, loader);
        Logs.add("红果去广告：Gson " + gson + " 处 · 配置入口 " + helper
                + " 处 · 广告页拦截 " + acts + " 个");
    }

    // ==================================================================
    // 第一层：配置模型改写
    // ==================================================================

    /** hook Gson 的所有 fromJson 重载，反序列化结果如果是广告配置就改写总开关。 */
    private static int hookGson(XposedModule module, ClassLoader loader) {
        Class<?> gson;
        try {
            gson = Class.forName("com.google.gson.Gson", false, loader);
        } catch (Throwable t) {
            Logs.add("红果去广告：找不到 Gson，跳过反序列化补丁");
            return 0;
        }
        int count = 0;
        for (Method m : gson.getDeclaredMethods()) {
            if (!"fromJson".equals(m.getName())) {
                continue;
            }
            if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() < 1) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    if (result != null && Config.hgAdBlock()) {
                        patch(result, 0);
                    }
                    return result;
                });
                count++;
            } catch (Throwable t) {
                Log.w(TAG, "挂 Gson#" + m.getName() + " 失败: " + t);
            }
        }
        return count;
    }

    /**
     * hook 广告配置助手的所有「返回配置模型」的 getter。
     *
     * <p>方法名被混淆成单个字母（A/B/C…），所以按「无参 + 返回类型在 ssconfig.model 包下」识别。
     * 拿到返回值后原地改写字段，宿主后续读到的就是改过的对象。
     */
    private static int hookHelper(XposedModule module, ClassLoader loader) {
        Class<?> helper;
        try {
            helper = Class.forName(HELPER, false, loader);
        } catch (Throwable t) {
            Logs.add("红果去广告：未找到 AdAbSettingsHelper");
            return 0;
        }
        int count = 0;
        for (Method m : helper.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) {
                continue;
            }
            String ret = m.getReturnType().getName();
            if (!isModelName(ret)) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    if (result != null && Config.hgAdBlock()) {
                        patch(result, 0);
                    }
                    return result;
                });
                count++;
            } catch (Throwable t) {
                Log.w(TAG, "挂 AdAbSettingsHelper#" + m.getName() + " 失败: " + t);
            }
        }
        return count;
    }

    private static boolean isModelName(String name) {
        if (name == null) {
            return false;
        }
        for (String p : MODEL_PREFIXES) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** 递归改写广告配置对象里的总开关。 */
    private static void patch(Object obj, int depth) {
        if (obj == null || depth > 3) {
            return;
        }
        if (obj instanceof Map) {
            for (Object v : ((Map<?, ?>) obj).values()) {
                patch(v, depth + 1);
            }
            return;
        }
        if (obj instanceof Collection) {
            for (Object v : (Collection<?>) obj) {
                patch(v, depth + 1);
            }
            return;
        }
        Class<?> c = obj.getClass();
        String name = c.getName();
        if (!isModelName(name)) {
            return;
        }
        String simple = c.getSimpleName();
        boolean available = simple.endsWith("AdAvailableConfig");
        boolean configModel = simple.equals("AdConfigModel");
        boolean patchAd = simple.equals("SeriesPatchAdConfig");
        for (Field f : c.getDeclaredFields()) {
            try {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> t = f.getType();
                if (t == boolean.class) {
                    String fn = f.getName();
                    boolean off = available
                            || (configModel && "isGlobalAdAvailable".equals(fn))
                            || (patchAd && ("enable".equals(fn)
                                    || "verticalScreenRequestEnable".equals(fn)));
                    if (!off) {
                        for (String ff : FALSE_FIELDS) {
                            if (ff.equals(fn)) {
                                off = true;
                                break;
                            }
                        }
                    }
                    if (off) {
                        f.setAccessible(true);
                        if (f.getBoolean(obj)) {
                            f.setBoolean(obj, false);
                            int n = PATCHED.incrementAndGet();
                            if (n == 1 && LOGGED_FIRST.compareAndSet(false, true)) {
                                Logs.add("红果去广告：已关闭 " + simple + "." + fn);
                            }
                        }
                    }
                } else if (Map.class.isAssignableFrom(t)
                        || Collection.class.isAssignableFrom(t)
                        || isModelName(t.getName())) {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v != null) {
                        patch(v, depth + 1);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ==================================================================
    // 第二层：广告落地页拦截
    // ==================================================================

    private static int hookAdActivities(XposedModule module, ClassLoader loader) {
        int count = 0;
        for (String name : AD_ACTIVITIES) {
            Class<?> cls;
            try {
                cls = Class.forName(name, false, loader);
            } catch (Throwable t) {
                continue;
            }
            for (String method : new String[]{"onCreate", "onResume"}) {
                try {
                    Method m = "onCreate".equals(method)
                            ? cls.getDeclaredMethod("onCreate", Bundle.class)
                            : cls.getDeclaredMethod("onResume");
                    m.setAccessible(true);
                    final boolean create = "onCreate".equals(method);
                    module.hook(m).intercept((XposedInterface.Chain chain) -> {
                        Object result = chain.proceed();
                        if (Config.hgAdBlock() && chain.getThisObject() instanceof Activity) {
                            try {
                                ((Activity) chain.getThisObject()).finish();
                                if (create) {
                                    Logs.add("红果去广告：关闭广告页 " + cls.getSimpleName());
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        return result;
                    });
                    count++;
                } catch (Throwable ignored) {
                }
            }
        }
        return count;
    }
}
