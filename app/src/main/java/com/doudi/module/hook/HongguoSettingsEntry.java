package com.doudi.module.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.doudi.module.util.Logs;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 在红果「设置」页注入「抖牛」入口（带抖牛图标），位置在「清理缓存」上面一行。
 *
 * <p>红果 7.5.x 的设置页是 {@code SettingsActivity}，列表由 {@code y1(adapter)} /
 * {@code x1(adapter)} 构建。每个条目最终展示成通用的 {@code pr6.e} 模型，
 * 标题在字段 {@code e}，点击回调在字段 {@code o}（接口 {@code pr6.a#b(View, item, pos)}）。
 *
 * <p>7.5.x 的条目布局（layout/e00）没有左侧图标位，所以这里在条目绑定时，
 * 直接把模块的抖牛图标插到标题左边，并给标题让出位置；复用到别的条目时会自动清掉。
 * 点击入口弹出和抖音一致的四页签面板（主页 / 功能 / 日志 / 设置）。
 */
public final class HongguoSettingsEntry {

    private static final String TAG = "DouDi/HgEntry";

    private static final String SETTINGS_CLASS =
            "com.dragon.read.component.biz.impl.mine.settings.SettingsActivity";
    private static final String ITEM_CLASS = "pr6.e";
    private static final String CLICK_CLASS = "pr6.a";
    /** 设置页普通条目的 ViewHolder，标题在字段 {@code d}。 */
    private static final String HOLDER_CLASS = "pr6.d";
    private static final String TITLE = "抖牛";
    private static final String ICON_TAG = "doudi_entry_icon";
    /** 记下被我们加过 compound 图标的标题 TextView，回收复用时要清掉。 */
    private static final java.util.Map<View, Boolean> MODIFIED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private HongguoSettingsEntry() {
    }

    public static void install(XposedModule module, ClassLoader loader) {
        Class<?> settings = load(loader, SETTINGS_CLASS);
        Class<?> itemCls = load(loader, ITEM_CLASS);
        Class<?> clickCls = load(loader, CLICK_CLASS);
        if (settings == null) {
            Logs.add("红果入口：未找到 SettingsActivity");
            return;
        }
        if (itemCls == null || clickCls == null || !clickCls.isInterface()) {
            Logs.add("红果入口：条目模型/点击接口不可用（item=" + itemCls
                    + " click=" + clickCls + "）");
            return;
        }
        int hooked = 0;
        for (Method m : settings.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            if (m.getReturnType() != List.class || m.getParameterCount() != 1) {
                continue;
            }
            String name = m.getName();
            if (!"y1".equals(name) && !"x1".equals(name)) {
                continue;
            }
            try {
                m.setAccessible(true);
                module.hook(m).intercept((XposedInterface.Chain chain) -> {
                    Object result = chain.proceed();
                    if (!(result instanceof List)) {
                        return result;
                    }
                    try {
                        List<Object> injected = inject((List<?>) result, itemCls, clickCls,
                                chain.getThisObject());
                        if (injected != null) {
                            return injected;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "注入入口失败: " + t);
                    }
                    return result;
                });
                hooked++;
                Log.i(TAG, "已挂接 SettingsActivity#" + name);
            } catch (Throwable t) {
                Log.w(TAG, "挂接 SettingsActivity#" + name + " 失败: " + t);
            }
        }
        Logs.add("红果入口：设置页挂接 " + hooked + " 处");
        installKmpFallback(module, loader);
        installKmpInject(module, loader, itemCls, clickCls);
        installRowHook(module, loader, itemCls);
    }

    /**
     * 强制设置页走原生 SettingsActivity。
     *
     * <p>7.5.x 的「我的 → 设置」默认会先拉起 KMP 版 {@code KmpRootSettingsActivity}
     * （Compose 列表，条目是文本行、没有左侧图标位）。它的 onCreate 里会调
     * {@code ki4.v.b("settings_root", items)} 校验根节点，校验不过就自动回退到原生
     * SettingsActivity。这里让 "settings_root" 校验失败，稳定落到原生页，
     * 入口和图标就都在这一页上。
     */
    private static void installKmpFallback(XposedModule module, ClassLoader loader) {
        Class<?> v = load(loader, "ki4.v");
        if (v == null) {
            return;
        }
        try {
            Method b = v.getDeclaredMethod("b", String.class, List.class);
            b.setAccessible(true);
            module.hook(b).intercept((XposedInterface.Chain chain) -> {
                Object key = chain.getArg(0);
                if ("settings_root".equals(key)) {
                    // 没全部勾选时不拦 KMP 设置页，让红果保持原样。
                    if (!HostGate.allowEntry()) {
                        return chain.proceed();
                    }
                    Logs.add("红果入口：拦截 KMP 设置页，回退原生 SettingsActivity");
                    return Boolean.FALSE;
                }
                return chain.proceed();
            });
            Log.i(TAG, "已挂接 KMP 设置页回退 ki4.v#b");
        } catch (Throwable t) {
            Log.w(TAG, "挂接 KMP 设置页回退失败: " + t);
        }
    }

    /**
     * 万一还是进了 KMP 设置页，也在它的数据源里插一条「抖牛」。
     *
     * <p>KMP 设置页的列表由 {@code ki4.h.a()} 构建，同样使用 {@code pr6.e} 条目；
     * 它在每个分组上调用 {@code ki4.h.d(LinkedList, ArrayList)} 追加业务条目，
     * 此时分组里已经有「清理缓存」（si4.n）。这里在它前面插入我们的条目。
     */
    private static void installKmpInject(XposedModule module, ClassLoader loader,
                                         Class<?> itemCls, Class<?> clickCls) {
        Class<?> h = load(loader, "ki4.h");
        if (h == null) {
            return;
        }
        try {
            Method d = null;
            for (Method m : h.getDeclaredMethods()) {
                if ("d".equals(m.getName()) && m.getParameterCount() == 2
                        && m.getParameterTypes()[0] == java.util.LinkedList.class
                        && m.getParameterTypes()[1] == ArrayList.class) {
                    d = m;
                    break;
                }
            }
            if (d == null) {
                return;
            }
            d.setAccessible(true);
            final Method target = d;
            module.hook(target).intercept((XposedInterface.Chain chain) -> {
                Object result = chain.proceed();
                try {
                    Object allArg = chain.getArg(0);
                    Object groupArg = chain.getArg(1);
                    if (allArg instanceof List && groupArg instanceof List) {
                        insertKmp((List<Object>) allArg, (List<Object>) groupArg,
                                itemCls, clickCls, chain.getThisObject());
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "KMP 列表注入失败: " + t);
                }
                return result;
            });
            Log.i(TAG, "已挂接 KMP 设置页列表 ki4.h#d");
        } catch (Throwable t) {
            Log.w(TAG, "挂接 KMP 列表失败: " + t);
        }
    }

    private static void insertKmp(List<Object> all, List<Object> group,
                                  Class<?> itemCls, Class<?> clickCls,
                                  Object holder) throws Exception {
        if (!HostGate.allowEntry()) {
            return;
        }
        for (Object o : all) {
            if (TITLE.equals(titleOf(o, itemCls))) {
                return;
            }
        }
        int index = -1;
        for (int i = 0; i < group.size(); i++) {
            String t = titleOf(group.get(i), itemCls);
            if (t != null && t.contains("清理缓存")) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            return;
        }
        Object newItem = newItem(itemCls, clickCls, holder);
        if (newItem == null) {
            return;
        }
        Object anchor = group.get(index);
        int globalIdx = all.indexOf(anchor);
        if (globalIdx >= 0) {
            all.add(globalIdx, newItem);
        } else {
            all.add(0, newItem);
        }
        group.add(index, newItem);
        Logs.add("红果入口：已插入到 KMP 设置页「清理缓存」上方");
    }

    /**
     * 条目绑定：原逻辑跑完后，如果是「抖牛」这一行，就在标题左侧补上抖牛图标；
     * 如果是别的行（holder 被复用），把之前插进去的图标清掉、标题位置还原。
     */
    private static void installRowHook(XposedModule module, ClassLoader loader, Class<?> itemCls) {
        Class<?> holderCls = load(loader, HOLDER_CLASS);
        if (holderCls == null) {
            Logs.add("红果入口：未找到条目 ViewHolder，图标不显示");
            return;
        }
        Method bind = null;
        for (Method m : holderCls.getDeclaredMethods()) {
            if ("J2".equals(m.getName()) && m.getParameterCount() == 2
                    && m.getParameterTypes()[0] == itemCls) {
                bind = m;
                break;
            }
        }
        if (bind == null) {
            Logs.add("红果入口：未找到条目绑定方法，图标不显示");
            return;
        }
        final Method target = bind;
        try {
            target.setAccessible(true);
            module.hook(target).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object item = chain.getArg(0);
                    boolean ours = TITLE.equals(titleOf(item, itemCls));
                    decorateRow(chain.getThisObject(), holderCls, ours);
                } catch (Throwable t) {
                    Log.w(TAG, "处理入口图标失败: " + t);
                }
                return result;
            });
            Log.i(TAG, "已挂接条目图标绑定 " + HOLDER_CLASS + "#J2");
        } catch (Throwable t) {
            Log.w(TAG, "挂接条目图标失败: " + t);
        }
    }

    private static void decorateRow(Object holder, Class<?> holderCls, boolean ours) throws Exception {
        Field titleF = holderCls.getDeclaredField("d");
        titleF.setAccessible(true);
        Object t = titleF.get(holder);
        if (!(t instanceof TextView)) {
            return;
        }
        TextView title = (TextView) t;
        if (!ours) {
            if (Boolean.TRUE.equals(MODIFIED.get(title))) {
                title.setCompoundDrawablesRelative(null, null, null, null);
                MODIFIED.remove(title);
            }
            return;
        }
        float density = title.getResources().getDisplayMetrics().density;
        int size = (int) (26f * density + 0.5f);
        Drawable d = moduleIcon(title.getContext());
        if (d != null) {
            // 把图标栅格化成固定 26dp 的 BitmapDrawable，作为标题的 compound drawable，
            // 这样图标和文字在同一条基线上自动垂直居中，不受父容器类型影响。
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    size, size, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
            d.setBounds(0, 0, size, size);
            d.draw(canvas);
            android.graphics.drawable.BitmapDrawable bd =
                    new android.graphics.drawable.BitmapDrawable(title.getResources(), bmp);
            bd.setBounds(0, 0, size, size);
            title.setCompoundDrawablesRelative(bd, null, null, null);
            title.setCompoundDrawablePadding((int) (8f * density + 0.5f));
            title.setGravity(android.view.Gravity.CENTER_VERTICAL);
            MODIFIED.put(title, Boolean.TRUE);
        }
    }

    /** 与抖音设置页入口同一套取图逻辑：模块包里的牛头图，拿不到就画「抖」字块。 */
    private static Drawable moduleIcon(Context context) {
        Drawable real = com.doudi.module.ui.ModuleArt.fromModule(context, "ic_doudi");
        if (real != null) {
            return real;
        }
        return com.doudi.module.ui.ModuleArt.fallback(context, "ic_doudi");
    }

    private static List<Object> inject(List<?> list, Class<?> itemCls, Class<?> clickCls,
                                       Object activity) throws Exception {
        // 君臣关系：四个宿主没全部勾选时不显示抖牛入口。
        if (!HostGate.allowEntry()) {
            return null;
        }
        int insertAt = -1;
        int fallback = -1;
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            if (item == null) {
                continue;
            }
            String title = titleOf(item, itemCls);
            if (TITLE.equals(title)) {
                return null; // 已经插过
            }
            if (insertAt < 0 && title != null && title.contains("清理缓存")) {
                insertAt = i;
            }
            if (fallback < 0 && title != null && title.contains("账号")) {
                fallback = i;
            }
        }
        if (insertAt < 0) {
            insertAt = fallback >= 0 ? fallback : 0;
        }
        Object item = newItem(itemCls, clickCls, activity);
        if (item == null) {
            return null;
        }
        List<Object> out = new ArrayList<>(list.size() + 1);
        for (int i = 0; i < list.size(); i++) {
            if (i == insertAt) {
                out.add(item);
            }
            out.add(list.get(i));
        }
        if (insertAt >= list.size()) {
            out.add(item);
        }
        Logs.add("红果入口：已插入到设置页第 " + insertAt + " 项（清理缓存上方）");
        return out;
    }

    private static String titleOf(Object item, Class<?> itemCls) {
        if (!itemCls.isInstance(item)) {
            return null;
        }
        try {
            Field f = itemCls.getDeclaredField("e");
            f.setAccessible(true);
            Object v = f.get(item);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object newItem(Class<?> itemCls, Class<?> clickCls, Object activity) {
        try {
            Object click = Proxy.newProxyInstance(clickCls.getClassLoader(),
                    new Class<?>[]{clickCls}, new ClickHandler());
            // 优先用 (CharSequence, pr6.a) 构造器，标题和点击一次配好
            for (Constructor<?> ctor : itemCls.getDeclaredConstructors()) {
                Class<?>[] ps = ctor.getParameterTypes();
                if (ps.length == 2 && ps[0] == CharSequence.class && ps[1] == clickCls) {
                    ctor.setAccessible(true);
                    return ctor.newInstance(TITLE, click);
                }
            }
            Constructor<?> ctor = itemCls.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object item = ctor.newInstance();
            setField(itemCls, item, "e", TITLE);
            setField(itemCls, item, "o", click);
            setField(itemCls, item, "j", Boolean.TRUE);
            return item;
        } catch (Throwable t) {
            Log.w(TAG, "创建入口条目失败: " + t);
            Logs.add("红果入口：创建条目失败 " + t.getClass().getSimpleName());
            return null;
        }
    }

    private static void setField(Class<?> cls, Object target, String name, Object value)
            throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static final class ClickHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                if ("toString".equals(name)) {
                    return "DoudiEntryClick";
                }
                if ("hashCode".equals(name)) {
                    return System.identityHashCode(proxy);
                }
                if ("equals".equals(name)) {
                    return proxy == (args == null ? null : args[0]);
                }
                return null;
            }
            if ("b".equals(name)) {
                View view = null;
                if (args != null) {
                    for (Object a : args) {
                        if (a instanceof View) {
                            view = (View) a;
                            break;
                        }
                    }
                }
                final View anchor = view;
                if (anchor != null) {
                    anchor.post(() -> {
                        Context ctx = anchor.getContext();
                        if (ctx instanceof Activity) {
                            HongguoPanel.show((Activity) ctx);
                        }
                    });
                }
                Logs.add("红果入口：点击抖牛");
            }
            return null;
        }
    }

    private static Class<?> load(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable t) {
            return null;
        }
    }
}
