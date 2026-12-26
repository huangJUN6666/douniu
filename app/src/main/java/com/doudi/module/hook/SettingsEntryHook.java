package com.doudi.module.hook;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 在抖音「设置」页注入「抖牛」入口。
 *
 * 做法：挂抖音设置页 Activity 的 onCreate，结束后在设置列表（NestedScrollView 里的竖排 LinearLayout）
 * 的第 1 个子项位置插入一行。优先复用抖音原生的 CommonItemView，视觉上和「账号与安全」等行完全一致；
 * 拿不到就退化成自绘的一行。
 */
public final class SettingsEntryHook {

    private static final String TAG = "DouDi/Settings";
    private static final String TAG_MARK = "doudi:settings-entry";
    private static final String MODULE_PACKAGE = "com.doudi.module";
    private static final String CONFIG_ACTIVITY = "com.doudi.module.ui.ConfigActivity";
    private static final String COMMON_ITEM = "com.bytedance.ies.dmt.ui.common.views.CommonItemView";

    /** 分组标题。 */
    private static final String SECTION_TITLE = "插件";

    /** 已知的设置页 Activity，新版本改名时在这里补。 */
    private static final String[] SETTINGS_ACTIVITIES = {
            "com.ss.android.ugc.aweme.setting.ui.DouYinSettingNewVersionActivity",
            "com.ss.android.ugc.aweme.setting.ui.SettingNewVersionActivity",
            "com.ss.android.ugc.aweme.setting.ui.SettingActivity",
            "com.ss.android.ugc.aweme.setting.ui.SettingsActivity",
            "com.ss.android.ugc.aweme.setting.SettingActivity",
            "com.ss.android.ugc.aweme.setting.SettingsActivity",
    };

    /**
     * 判断一个 Activity 是不是「设置页」。
     *
     * <p>不再只比对写死的类名：抖音 41.x 各小版本改过几次设置页类名，
     * 名单一旦漏一个，用户看到的就是「模块装了但设置里没有抖牛」。
     * 设置页始终在 {@code setting} 包下、类名必带 {@code Setting}，
     * 所以按「类名包含 setting」兜底，比精确名单稳。
     */
    private static boolean isSettingsPageName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("configactivity")) {
            return false;
        }
        return lower.contains("setting");
    }

    /** 已经挂过布局监听的列表，避免重复注册。 */
    private static final java.util.WeakHashMap<View, Boolean> WATCHED = new java.util.WeakHashMap<>();

    private SettingsEntryHook() {
    }

    public static void install(XposedModule module, ClassLoader classLoader) {
        Class<?> itemType = null;
        try {
            itemType = Class.forName(COMMON_ITEM, false, classLoader);
        } catch (Throwable t) {
            Log.w(TAG, "找不到 CommonItemView，入口将使用自绘行");
        }

        int hooked = 0;
        for (String name : SETTINGS_ACTIVITIES) {
            Class<?> activityType;
            try {
                activityType = Class.forName(name, false, classLoader);
            } catch (Throwable t) {
                continue;
            }
            final Class<?> item = itemType;
            Method onCreate = null;
            try {
                onCreate = activityType.getDeclaredMethod("onCreate", Bundle.class);
            } catch (Throwable t) {
                Log.w(TAG, name + " 没有 onCreate(Bundle)");
            }
            if (onCreate != null) {
                try {
                    module.hook(onCreate).intercept((XposedInterface.Chain chain) -> {
                        Object result = chain.proceed();
                        Object self = chain.getThisObject();
                        if (self instanceof Activity) {
                            Activity host = (Activity) self;
                            Log.i(TAG, "设置页 onCreate 命中 " + host.getClass().getName());
                            postInject(host, item);
                        }
                        return result;
                    });
                    hooked++;
                    Log.i(TAG, "已挂接 onCreate " + name);
                } catch (Throwable t) {
                    Log.e(TAG, "挂接 onCreate 失败 " + name, t);
                }
            }
            // 有些版本设置页只创建一次，之后复用，onCreate 不会再触发，onResume 兜底。
            Method onResume = null;
            try {
                onResume = activityType.getDeclaredMethod("onResume");
            } catch (Throwable ignored) {
            }
            if (onResume != null) {
                try {
                    module.hook(onResume).intercept((XposedInterface.Chain chain) -> {
                        Object result = chain.proceed();
                        Object self = chain.getThisObject();
                        if (self instanceof Activity) {
                            postInject((Activity) self, item);
                        }
                        return result;
                    });
                    hooked++;
                    Log.i(TAG, "已挂接 onResume " + name);
                } catch (Throwable t) {
                    Log.w(TAG, "挂接 onResume 失败 " + name + " " + t);
                }
            }
        }
        if (hooked == 0) {
            Log.w(TAG, "没有命中任何已知设置页 Activity，入口不会出现");
        }
        // 抖音启动时会把上次停留的设置页直接恢复出来，那一刻本模块的 hook 可能还没装上，
        // onCreate 永远不会再触发，所以这里主动去当前 Activity 栈里找一次。
        scheduleTopActivityInject(itemType);
        hookInstrumentation(module, itemType);
        // 全局兜底：任何 Activity 创建后只要类名像设置页就尝试注入。
        // 这条不依赖 SETTINGS_ACTIVITIES 名单，41.5 之后设置页再改名也不会丢入口。
        hookAllActivityCreate(module, itemType);
    }

    /**
     * 兜底：hook {@link Activity#onCreate}，覆盖所有 Activity。
     *
     * <p>为什么需要它：{@link #SETTINGS_ACTIVITIES} 是精确类名匹配，抖音只要把设置页
     * 换个类名（41.x 已经改过几代），名单就全落空，而「设置里没有抖牛」在用户看来
     * 就是「模块没生效」。这里改为按包名/类名特征识别，改名不影响。
     */
    private static void hookAllActivityCreate(XposedModule module, Class<?> itemType) {
        try {
            Method onCreate = Activity.class.getDeclaredMethod("onCreate", Bundle.class);
            module.hook(onCreate).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity) {
                    Activity activity = (Activity) self;
                    String name = activity.getClass().getName();
                    if (isSettingsPageName(name)) {
                        Log.i(TAG, "全局 onCreate 命中设置页 " + name);
                        postInject(activity, itemType);
                    }
                }
                return result;
            });
            Log.i(TAG, "已挂接 Activity.onCreate 全局兜底");
        } catch (Throwable t) {
            Log.w(TAG, "全局 onCreate 兜底安装失败 " + t);
        }
    }

    /**
     * 兜底中的兜底：任何 Activity 恢复都会经过 Instrumentation.callActivityOnResume，
     * 包括启动时被系统恢复出来的设置页。这条链路不依赖 onCreate 的先后顺序。
     */
    private static void hookInstrumentation(XposedModule module, Class<?> itemType) {
        try {
            Method callOnResume = android.app.Instrumentation.class
                    .getDeclaredMethod("callActivityOnResume", Activity.class);
            module.hook(callOnResume).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                Object arg = chain.getArg(0);
                if (arg instanceof Activity) {
                    Activity activity = (Activity) arg;
                    String name = activity.getClass().getName();
                    if (isSettingsPageName(name)) {
                        Log.i(TAG, "Instrumentation 捕获设置页 resume " + name);
                        postInject(activity, itemType);
                    }
                }
                return result;
            });
            Log.i(TAG, "已挂接 Instrumentation.callActivityOnResume");
        } catch (Throwable t) {
            Log.w(TAG, "挂接 Instrumentation 失败 " + t);
        }
    }

    private static void scheduleTopActivityInject(Class<?> itemType) {
        Handler handler = new Handler(Looper.getMainLooper());
        for (long delay : new long[]{600, 1500, 3000, 5000, 8000}) {
            handler.postDelayed(() -> {
                Activity activity = findSettingsActivity();
                if (activity != null) {
                    Log.i(TAG, "从 Activity 栈补注入 " + activity.getClass().getName());
                    postInject(activity, itemType);
                }
            }, delay);
        }
    }

    /** 反射 ActivityThread.mActivities 找当前存活的设置页实例。 */
    private static Activity findSettingsActivity() {
        try {
            Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
            Method current = activityThreadClass.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object thread = current.invoke(null);
            if (thread == null) {
                return null;
            }
            Field activitiesField = activityThreadClass.getDeclaredField("mActivities");
            activitiesField.setAccessible(true);
            Object value = activitiesField.get(thread);
            if (!(value instanceof Map)) {
                return null;
            }
            for (Object record : ((Map<?, ?>) value).values()) {
                Field activityField = record.getClass().getDeclaredField("activity");
                activityField.setAccessible(true);
                Object activity = activityField.get(record);
                if (!(activity instanceof Activity)) {
                    continue;
                }
                String name = activity.getClass().getName();
                if (isSettingsPageName(name)) {
                    return (Activity) activity;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "遍历 Activity 栈失败 " + t);
        }
        return null;
    }

    private static void postInject(Activity host, Class<?> itemType) {
        if (host.getWindow() == null) {
            return;
        }
        View decor = host.getWindow().getDecorView();
        // 抖音会在数据回来之后把设置列表整个重新铺一遍，插进去的 view 会被冲掉，
        // 所以这里持续守望 8 秒：缺了就补，已经在就什么都不做。
        for (int i = 0; i < 20; i++) {
            final int attempt = i;
            decor.postDelayed(() -> tryInject(host, itemType, attempt), i * 400L);
        }
    }

    private static void tryInject(Activity host, Class<?> itemType) {
        tryInject(host, itemType, 0);
    }

    private static void tryInject(Activity host, Class<?> itemType, int attempt) {
        try {
            if (host.isFinishing() || host.isDestroyed()) {
                return;
            }
            ViewGroup content = host.findViewById(android.R.id.content);
            if (content == null) {
                return;
            }
            LinearLayout list = findListByFields(host);
            if (list == null) {
                list = findSettingsList(content, itemType);
            }
            if (list == null) {
                Log.w(TAG, "没找到设置列表容器 " + host.getClass().getName() + " " + describeTree(content));
                return;
            }
            watch(host, list, itemType);
            if (list.findViewWithTag(TAG_MARK) != null) {
                return;
            }
            injectRow(host, list, itemType, attempt);
        } catch (Throwable t) {
            Log.e(TAG, "注入入口失败", t);
        }
    }

    private static void injectRow(Activity host, LinearLayout list, Class<?> itemType, int attempt) {
        // 君臣关系：四个宿主（抖音 / 极速版 / 精选版 / 红果）没全部勾选时不显示抖牛入口。
        if (!HostGate.allowEntry()) {
            return;
        }
        View row = buildRow(host, itemType);
        LinearLayout group = new LinearLayout(host);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setTag(TAG_MARK);
        // 左右留白直接加在这一行上：挂在 group 上会被抖音的列表布局丢掉，
        // 结果白卡贴到屏幕边缘，和下面原生卡片（16dp 内缩）对不齐。
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int side = dp(host, 16);
        rowParams.setMargins(side, 0, side, dp(host, 8));
        group.addView(row, rowParams);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(host, 10), 0, 0);

        // 和微信「插件 / WCX 设置」一样：先一个分组标题，再一行入口，放在设置页最上面。
        list.addView(buildSectionHeader(host), Math.min(1, list.getChildCount()));
        list.addView(group, Math.min(2, list.getChildCount()));
        Log.i(TAG, "入口已注入 " + host.getClass().getName()
                + " 列表子项=" + list.getChildCount() + " attempt=" + attempt);
    }

    /**
     * 抖音在配置/网络数据回来之后会把设置列表整体重建一次，我们插进去的 view 会被一起清掉。
     * 所以给这个列表挂一个布局监听：每次布局后发现行没了就立刻补回去。
     */
    private static void watch(Activity host, LinearLayout list, Class<?> itemType) {
        synchronized (WATCHED) {
            if (WATCHED.containsKey(list)) {
                return;
            }
            WATCHED.put(list, Boolean.TRUE);
        }
        list.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (host.isFinishing() || host.isDestroyed()) {
                return;
            }
            if (list.findViewWithTag(TAG_MARK) != null) {
                return;
            }
            list.post(() -> {
                if (host.isFinishing() || host.isDestroyed()) {
                    return;
                }
                if (list.findViewWithTag(TAG_MARK) == null) {
                    try {
                        injectRow(host, list, itemType, -1);
                    } catch (Throwable t) {
                        Log.w(TAG, "补注入失败 " + t);
                    }
                }
            });
        });
    }

    /** 仿抖音设置页的分组标题：小号灰字，左边距和卡片内文字对齐。 */
    private static View buildSectionHeader(Activity host) {
        TextView header = new TextView(host);
        header.setText(SECTION_TITLE);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        header.setTextColor(Color.parseColor("#8A8A8E"));
        header.setPadding(dp(host, 32), dp(host, 14), dp(host, 32), dp(host, 6));
        return header;
    }

    /** 找不到容器时把视图树打出来，方便按版本补规则。 */
    private static String describeTree(View root) {
        StringBuilder builder = new StringBuilder("viewTree=");
        List<LinearLayout> layouts = new ArrayList<>();
        collectVerticalLayouts(root, layouts);
        for (LinearLayout layout : layouts) {
            builder.append('[').append(layout.getChildCount()).append('|');
            if (layout.getChildCount() > 0) {
                builder.append(layout.getChildAt(0).getClass().getSimpleName());
            }
            builder.append(']');
            if (builder.length() > 400) {
                break;
            }
        }
        return builder.toString();
    }

    /**
     * 抖音的设置列表结构是 NestedScrollView -> 竖排 LinearLayout，
     * 直接从 Activity 的字段里拿这个 ScrollView 最准，不会误判到搜索框之类的容器。
     */
    private static LinearLayout findListByFields(Activity host) {
        Class<?> type = host.getClass();
        while (type != null && !type.getName().startsWith("android.")) {
            for (Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (!ViewGroup.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                Object value;
                try {
                    field.setAccessible(true);
                    value = field.get(host);
                } catch (Throwable t) {
                    continue;
                }
                if (!(value instanceof ViewGroup)) {
                    continue;
                }
                ViewGroup group = (ViewGroup) value;
                String className = group.getClass().getName();
                if (!className.endsWith("ScrollView")) {
                    continue;
                }
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (child instanceof LinearLayout) {
                        return (LinearLayout) child;
                    }
                }
            }
            type = type.getSuperclass();
        }
        return null;
    }

    private static LinearLayout findSettingsList(View root, Class<?> itemType) {
        List<LinearLayout> candidates = new ArrayList<>();
        collectVerticalLayouts(root, candidates);
        LinearLayout best = null;
        int bestScore = 0;
        for (LinearLayout layout : candidates) {
            int score = 0;
            for (int i = 0; i < layout.getChildCount(); i++) {
                View child = layout.getChildAt(i);
                if (itemType != null ? itemType.isInstance(child) : looksLikeRow(child)) {
                    score++;
                }
            }
            if (score > bestScore) {
                bestScore = score;
                best = layout;
            }
        }
        return bestScore >= 1 ? best : null;
    }

    private static void collectVerticalLayouts(View view, List<LinearLayout> out) {
        if (view instanceof LinearLayout && ((LinearLayout) view).getOrientation() == LinearLayout.VERTICAL) {
            out.add((LinearLayout) view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectVerticalLayouts(group.getChildAt(i), out);
            }
        }
    }

    private static boolean looksLikeRow(View view) {
        return view instanceof ViewGroup && ((ViewGroup) view).getChildCount() >= 2;
    }

    private static View buildRow(Activity host, Class<?> itemType) {
        // 抖音的 CommonItemView 在这一版上既没有可用的标题样式，也没有设置左侧图标的入口
        // （setLeftIcon 系列方法不存在），复用出来只有「抖牛 + 右侧小字」，图标根本显示不出来。
        // 所以这一行统一自绘：左边牛头图标，右边「抖牛」两个字，最右侧一个箭头，其余什么都不加。
        return buildFallbackRow(host);
    }

    private static void setRowText(Object item, String text) throws Exception {
        Class<?> type = item.getClass();
        while (type != null) {
            for (Method method : type.getDeclaredMethods()) {
                if (!"setLeftText".equals(method.getName())) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 1 && params[0].isAssignableFrom(String.class)) {
                    method.setAccessible(true);
                    method.invoke(item, text);
                    return;
                }
            }
            type = type.getSuperclass();
        }
        throw new NoSuchMethodException("setLeftText(CharSequence)");
    }

    private static void setRowIcon(Activity host, Object item) {
        Drawable icon = moduleIcon(host);
        if (icon == null) {
            return;
        }
        try {
            Class<?> type = item.getClass();
            while (type != null) {
                for (Method method : type.getDeclaredMethods()) {
                    if (!method.getName().startsWith("setLeftIcon")) {
                        continue;
                    }
                    Class<?>[] params = method.getParameterTypes();
                    if (params.length == 1 && Drawable.class.isAssignableFrom(params[0])) {
                        method.setAccessible(true);
                        method.invoke(item, icon);
                        return;
                    }
                }
                type = type.getSuperclass();
            }
        } catch (Throwable t) {
            Log.w(TAG, "设置图标失败（不影响使用）", t);
        }
    }

    /**
     * 牛头图标必须从模块自己的包上下文里取。
     * 直接用宿主的 context 去 getDrawable(com.doudi.module.R.drawable.x) 是解析不到的——
     * 资源 id 是按宿主包的表编的，结果只会静默回退成桌面图标（白底、图形缩到 66%），
     * 在设置页里就表现为「图标偏小偏淡」。
     */
    private static Drawable moduleIcon(Context context) {
        Drawable real = com.doudi.module.ui.ModuleArt.fromModule(context, "ic_doudi");
        if (real != null) {
            return real;
        }
        // 免 root 版：设备上没有模块 App，改用现画的「抖」字块，免得这一行左边空一块。
        Drawable drawn = com.doudi.module.ui.ModuleArt.fallback(context, "ic_doudi");
        if (drawn != null) {
            return drawn;
        }
        try {
            return context.getPackageManager().getApplicationIcon(MODULE_PACKAGE);
        } catch (Throwable t) {
            return null;
        }
    }

    private static View buildFallbackRow(Activity host) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // 和抖音原生行对齐：卡片 16dp 内缩、行内左边距 14dp、图标 24dp、图标与文字间距 10dp。
        row.setPadding(dp(host, 14), dp(host, 15), dp(host, 14), dp(host, 15));
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE);
        background.setCornerRadius(dp(host, 12));
        row.setBackground(background);

        Drawable icon = moduleIcon(host);
        if (icon != null) {
            android.widget.ImageView image = new android.widget.ImageView(host);
            image.setImageDrawable(icon);
            image.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams iconParams =
                    new LinearLayout.LayoutParams(dp(host, 22), dp(host, 22));
            iconParams.setMarginEnd(dp(host, 12));
            row.addView(image, iconParams);
        }

        LinearLayout texts = new LinearLayout(host);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(host);
        title.setText("抖牛");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTextColor(Color.parseColor("#1A1A1A"));
        title.setIncludeFontPadding(false);
        texts.addView(title);

        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(host);
        arrow.setText("›");
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        arrow.setTextColor(Color.parseColor("#C4C4C6"));
        arrow.setIncludeFontPadding(false);
        row.addView(arrow);

        row.setOnClickListener(v -> openConfig(host));
        return row;
    }

    private static void openConfig(Activity host) {
        // 直接在宿主进程里弹面板：不跨应用跳转，就不会触发抖音的「即将前往第三方应用」风险提示。
        try {
            DoudiPanel.show(host);
            Log.i(TAG, "打开抖牛面板");
        } catch (Throwable t) {
            Log.e(TAG, "打开面板失败", t);
            try {
                Toast.makeText(host, "抖牛：面板打不开", Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
