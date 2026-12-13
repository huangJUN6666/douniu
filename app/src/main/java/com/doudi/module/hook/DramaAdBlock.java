package com.doudi.module.hook;

import android.os.Handler;
import android.os.Looper;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 短剧去广告。
 *
 * <h3>为什么不能直接复用「内容过滤」</h3>
 * 信息流广告是一条 {@code Aweme}，带 {@code isAd} 标记，处理方式是「识别到就划走」。
 * 短剧播放页的广告不是一条 Aweme —— 它是播放器里的贴片广告位，不占信息流的位置，
 * 划走那套对它完全无效：既没有条目可划，划了也是把正在看的这一集划掉。
 *
 * <h3>三层拦截，从「真的没有广告」到「兜底」</h3>
 * <ol>
 *   <li><b>广告位开关</b>：宿主广告依赖服务有个 {@code isSupportAd(String adType)} 总开关，
 *       对贴片类型返回 {@code false} 之后，广告位不报价、不下载、不渲染 —— 这是唯一
 *       「广告根本不存在」的层，也是本功能的主力。</li>
 *   <li><b>激励视频</b>：短剧「看广告解锁下一集」走 {@code AbsRewardLynxFragment}，
 *       把倒计时参数归零让它瞬间判定「已看完」（奖励照发，不骗平台）；
 *       拿不到倒计时就退化成 {@code ExcitingVideoAd} 创建后 800ms 关 Fragment。</li>
 *   <li><b>信息流兜底</b>：短剧在推荐流里也会以广告卡片出现，这条复用
 *       {@link FeedFilter} 的取数与滑动通道，只在内容过滤已经装好时启动。</li>
 * </ol>
 *
 * <h3>参考来源（均为公开仓库，仅取实现思路，未拷贝代码）</h3>
 * <ul>
 *   <li>{@code sleep1234/DouyinNoAd}：{@code isSupportAd} 开关 + 广告类型串清单，
 *       以及 {@code AbsRewardLynxFragment} 倒计时归零的做法；</li>
 *   <li>{@code 1zzzzzlll/douyim}（抖仙人）：确认 40.8 之后电商/团购/小程序类广告
 *       只带 {@code adAwemeSource} / {@code linkAdData} 这类新标记，老字段会漏；</li>
 *   <li>{@code hsien926/FreedomPlus}：广告从响应源列表剔除的思路（本项目
 *       {@link FeedAdBlock} 已独立实现）。</li>
 * </ul>
 *
 * <h3>边界</h3>
 * 贴片广告类型是短剧和长视频共用的，这里按类型拦，不区分页面 —— 开了就是把这两类
 * 贴片一起关掉。想只关短剧、保留长视频，需要先能稳定识别短剧页，目前没有可靠判据，
 * 与其瞎猜不如把边界说清楚。
 */
public final class DramaAdBlock {

    private static final String TAG = "DouDi/DramaAd";

    /**
     * 贴片广告的类型串。
     *
     * <p>这几个是宿主广告位开关的入参，未混淆、跨版本稳定。只认贴片：开屏、信息流、
     * Banner 不在这里拦 —— 那些是别的功能的边界，混进来会让用户分不清
     * 「短剧去广告」到底关了什么。
     */
    private static final String[] PATCH_AD_TYPES = {
            "APP_VIDEO_PATCH_AD_PRE",
            "APP_VIDEO_PATCH_AD_POST",
            "APP_VIDEO_PATCH_AD_MID",
    };

    /**
     * 已知的广告位开关类。前两个是小程序/小游戏宿主（DouyinNoAd 在 40.2~40.5 上验证过），
     * 主 App 的开关类名每个大版本都可能变，交给下面的 DexKit 在后台补。
     */
    private static final String[] AD_SWITCH_CLASSES = {
            "com.tt.miniapphost.ad.AbsBdpAdDependService",
            "com.minigame.merge.miniapphost.ad.AbsBdpAdDependService",
    };

    /** 激励视频倒计时判定：短剧「看广告解锁」走这里。 */
    private static final String REWARD_FRAGMENT =
            "com.bytedance.android.ad.reward.dynamicad.AbsRewardLynxFragment";

    /** 激励视频创建入口，倒计时那条挂不上时的退路。 */
    private static final String EXCITING_VIDEO = "com.ss.android.excitingvideo.ExcitingVideoAd";

    /** 信息流兜底的轮询间隔。和内容过滤的 500ms 错开，两条一起跑时不至于同一拍抢滑动。 */
    private static final long FEED_INTERVAL = 900L;

    /** 秒关激励视频的延迟：太早 Fragment 还没 attach，closeFragment 会空指针。 */
    private static final long CLOSE_DELAY = 800L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 已经挂过的类名，DexKit 补挂时跳过，避免同一方法被 hook 两层。 */
    private static final Set<String> HOOKED_CLASSES =
            Collections.synchronizedSet(new HashSet<String>());

    /** 已经记过日志的广告类型。isSupportAd 是高频调用，每次都写会把日志页冲爆。 */
    private static final Set<String> LOGGED_TYPES =
            Collections.synchronizedSet(new HashSet<String>());

    private static volatile boolean sFeedRunning;

    private DramaAdBlock() {
    }

    /**
     * @param apkPath 宿主 APK 路径，DexKit 补挂用；拿不到就只装已知类名那几个。
     */
    public static void install(XposedModule module, ClassLoader loader, String apkPath) {
        int switches = 0;
        for (String name : AD_SWITCH_CLASSES) {
            Class<?> cls = load(loader, name);
            if (cls == null) {
                continue;
            }
            switches += hookAdSwitch(module, cls, shortName(name));
        }

        boolean reward = hookRewardCountdown(module, loader);
        boolean exciting = hookExcitingVideo(module, loader);

        Logs.add("短剧去广告：广告位开关 " + switches + " 处"
                + " · 激励视频" + (reward ? "倒计时已接管" : (exciting ? "秒关已接管" : "未找到"))
                + (apkPath == null ? " · 无 APK 路径，跳过 DexKit 补挂" : ""));

        if (apkPath != null) {
            // 主 App 的广告位开关类名不固定，扫全库要几十秒（350MB APK），
            // 放 onPackageReady 的调用线程会把抖音启动卡住，必须挪到后台。
            Thread t = new Thread(() -> hookByDexKit(module, loader, apkPath), "doudi-drama-ad");
            t.setDaemon(true);
            t.start();
        }

        startFeedWatch();
    }

    // ==================================================================
    // 第一层：广告位开关
    // ==================================================================

    /**
     * 把 {@code isSupportAd(adType)} 对贴片类型钉成 false。
     *
     * <p>用「返回 false」而不是 proceed 之后改结果：广告位开关的语义就是
     * 「这个位置能不能出广告」，提前返回 false 等于告诉宿主「不支持」，
     * 后面的报价和素材下载整条链路都不会开始 —— 比等它加载完再隐藏省电，也不会闪一下。
     */
    private static int hookAdSwitch(XposedModule module, Class<?> cls, String label) {
        int count = 0;
        for (Method m : methodsNamed(cls, "isSupportAd")) {
            if (m.getReturnType() != boolean.class || m.getParameterCount() != 1
                    || m.getParameterTypes()[0] != String.class) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    if (!Config.skipDramaAd()) {
                        return chain.proceed();
                    }
                    Object arg = chain.getArg(0);
                    if (arg instanceof String && isPatchAd((String) arg)) {
                        if (LOGGED_TYPES.add(label + '/' + arg)) {
                            Logs.add("短剧去广告：关闭广告位 " + arg + "（" + label + "）");
                        }
                        return false;
                    }
                    return chain.proceed();
                });
                count++;
            } catch (Throwable t) {
                Logs.add("短剧去广告：挂 " + label + "#isSupportAd 失败 "
                        + t.getClass().getSimpleName());
            }
        }
        if (count > 0) {
            HOOKED_CLASSES.add(cls.getName());
        }
        return count;
    }

    /**
     * 主 App 的广告位开关类靠 DexKit 按「有 isSupportAd 方法」找。
     *
     * <p>不按类名找：混淆器会把包名压成 a.b.c，按名字猜一次错一次。
     * 方法名 {@code isSupportAd} 是宿主广告依赖服务的接口约定，未混淆。
     */
    private static void hookByDexKit(XposedModule module, ClassLoader loader, String apkPath) {
        try {
            ClassDataList list = DexKit.findClass(apkPath, new FindClass()
                    .matcher(new ClassMatcher()
                            .methods(new MethodsMatcher().add(
                                    new MethodMatcher().name("isSupportAd")))));
            if (list == null || list.size() == 0) {
                Logs.add("短剧去广告：DexKit 没找到 isSupportAd，只保留已知类名");
                return;
            }
            int hooked = 0;
            for (int i = 0; i < list.size(); i++) {
                String name = ((ClassData) list.get(i)).getName();
                if (HOOKED_CLASSES.contains(name)) {
                    continue;
                }
                Class<?> cls = load(loader, name);
                if (cls == null) {
                    continue;
                }
                hooked += hookAdSwitch(module, cls, shortName(name));
            }
            Logs.add("短剧去广告：DexKit 补挂 " + hooked + " 处广告位开关");
        } catch (Throwable t) {
            Logs.add("短剧去广告：DexKit 定位失败 " + t.getClass().getSimpleName()
                    + ' ' + t.getMessage());
        }
    }

    // ==================================================================
    // 第二层：激励视频
    // ==================================================================

    /**
     * 短剧「看广告解锁下一集」：把倒计时参数归零。
     *
     * <p>方法名是混淆的（40.2 叫 Os0，40.5 叫 CM），所以按签名找：
     * void + 三个 int。第二个参数是剩余秒数，归零后宿主立刻判定「已看完」并回调奖励。
     *
     * <p>为什么不用「直接不显示」：那会让解锁流程永远停在「广告加载中」，
     * 用户反而拿不到下一集。归零是让流程正常走完，只是不等那 30 秒。
     */
    private static boolean hookRewardCountdown(XposedModule module, ClassLoader loader) {
        Class<?> cls = load(loader, REWARD_FRAGMENT);
        if (cls == null) {
            return false;
        }
        for (Method m : cls.getDeclaredMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (m.getReturnType() != void.class || ps.length != 3
                    || ps[0] != int.class || ps[1] != int.class || ps[2] != int.class) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    if (!Config.skipDramaAd()) {
                        return chain.proceed();
                    }
                    Object sec = chain.getArg(1);
                    if (sec instanceof Integer && (Integer) sec > 0) {
                        Object[] args = chain.getArgs().toArray(new Object[0]);
                        args[1] = 0;
                        if (LOGGED_TYPES.add("reward/" + sec)) {
                            Logs.add("短剧去广告：激励视频倒计时 " + sec + " 秒 → 0");
                        }
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                });
                return true;
            } catch (Throwable t) {
                Logs.add("短剧去广告：挂激励视频倒计时失败 " + t.getClass().getSimpleName());
            }
        }
        return false;
    }

    /**
     * 退路：{@code createRewardVideoAdFragment} 创建完之后 800ms 关掉。
     *
     * <p>倒计时那条挂不上时才靠这个。延迟是必须的 —— Fragment 刚 new 出来还没 attach，
     * 立刻调 closeFragment 会空指针。奖励由宿主在 close 回调里发，所以不能直接
     * 不创建 Fragment：那样奖励也就没了。
     */
    private static boolean hookExcitingVideo(XposedModule module, ClassLoader loader) {
        Class<?> cls = load(loader, EXCITING_VIDEO);
        if (cls == null) {
            return false;
        }
        for (Method m : cls.getDeclaredMethods()) {
            if (!"createRewardVideoAdFragment".equals(m.getName())
                    || !Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    if (Config.skipDramaAd() && result != null) {
                        final Object fragment = result;
                        MAIN.postDelayed(() -> closeQuietly(fragment), CLOSE_DELAY);
                    }
                    return result;
                });
                return true;
            } catch (Throwable t) {
                Logs.add("短剧去广告：挂激励视频秒关失败 " + t.getClass().getSimpleName());
            }
        }
        return false;
    }

    /** 反射调 closeFragment；找不到就只记一条，不抛。 */
    private static void closeQuietly(Object fragment) {
        try {
            for (Class<?> c = fragment.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Method m = c.getDeclaredMethod("closeFragment");
                    m.setAccessible(true);
                    m.invoke(fragment);
                    Logs.add("短剧去广告：激励视频 " + CLOSE_DELAY + "ms 秒关");
                    return;
                } catch (NoSuchMethodException ignored) {
                    // 往上找父类
                }
            }
            Logs.add("短剧去广告：没找到 closeFragment，本版秒关跳过");
        } catch (Throwable t) {
            Logs.add("短剧去广告：秒关失败 " + t.getClass().getSimpleName());
        }
    }

    // ==================================================================
    // 第三层：信息流兜底
    // ==================================================================

    /**
     * 推荐流里的短剧广告卡片。
     *
     * <p>只在 {@link FeedFilter} 已经装好时才启动：用户可能只开了短剧、没开内容过滤，
     * 那种情况下取数通道根本不存在，轮询只会一直拿到 null，白耗电。
     * 判定用「是广告 且 是短剧」，两个条件都来自 {@link FeedFilter#snapshot()}，
     * 取数和滑动也全走它那条带节流的通道，不另起一套手势。
     */
    private static void startFeedWatch() {
        if (sFeedRunning || !FeedFilter.isInstalled()) {
            return;
        }
        sFeedRunning = true;
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (Config.skipDramaAd()) {
                        FeedFilter.Snapshot s = FeedFilter.snapshot();
                        if (s != null && s.ad && s.drama
                                && FeedFilter.skipCurrent("短剧广告")) {
                            Logs.add("短剧去广告：划走短剧广告卡片 " + s.desc);
                        }
                    }
                } catch (Throwable ignored) {
                    // 轮询里任何异常都不能打断下一拍
                }
                MAIN.postDelayed(this, FEED_INTERVAL);
            }
        }, FEED_INTERVAL);
    }

    // ==================================================================
    // 小工具
    // ==================================================================

    private static boolean isPatchAd(String adType) {
        for (String type : PATCH_AD_TYPES) {
            if (type.equals(adType)) {
                return true;
            }
        }
        return false;
    }

    /** 连父类一起找：开关方法常在父类里，只看 declaredMethods 会漏。 */
    private static List<Method> methodsNamed(Class<?> cls, String name) {
        List<Method> out = new ArrayList<>();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (name.equals(m.getName())) {
                    out.add(m);
                }
            }
        }
        return out;
    }

    private static Class<?> load(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String shortName(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }
}
