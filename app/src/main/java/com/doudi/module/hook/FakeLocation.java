package com.doudi.module.hook;

import android.os.SystemClock;

import com.doudi.module.Config;
import com.doudi.module.diag.SelfCheck;
import com.doudi.module.util.Logs;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 虚拟定位（位置定位）：把宿主从定位 SDK 读到的坐标和所在城市，替换成用户在面板里选的地址。
 *
 * <h3>和「IP 属地定位」的区别</h3>
 * 面板「其他功能」里现在是两个并列入口：
 * <ul>
 *   <li><b>虚拟定位</b>（本类）：改的是位置——纬度/经度、省/市/区、详细地址。
 *       宿主里的高德定位（AMapLocation）、字节定位（BDLocation）、
 *       抖音定位结果（LocationResult）以及系统 Location 都在这里被接管。</li>
 *   <li><b>IP 属地定位</b>：走 VPN 换出口 IP，归 VpnService 那条链路管。</li>
 * </ul>
 *
 * <h3>做法</h3>
 * 不伪造模拟定位标记，而是直接在取值出口改结果：
 * <ol>
 *   <li>坐标读取方法 {@code getLatitude/getLongitude} 直接返回设定值，
 *       模拟标记 {@code isMock/isFromMockProvider} 一律回 false；</li>
 *   <li>地址读取方法 {@code getProvince/getCity/getDistrict/getAddress}
 *       返回所选地址的省市区，免得坐标在杭州、城市却还写着原来的地方；</li>
 *   <li>BDLocation 的构造器执行完后顺手把内部字段也改成设定值，
 *       防止某些链路绕过 getter 直接读字段；</li>
 *   <li>AMapLocationClient#getLastKnownLocation 拿到对象后同步改写，
 *       缓存里的那一份也是新位置。</li>
 * </ol>
 *
 * <h3>边界</h3>
 * 所有类都是按名字反射找的（高德 / 字节定位 / 抖音定位结果），
 * 极速版、火山版里缺哪个类就跳过哪个，不会影响别的钩子。
 * 开关关闭或配置读取失败时一律原样放行，不改变宿主任何行为。
 */
public final class FakeLocation {

    private static final String TAG = "DouDi/FakeLocation";
    /** 自检运行回执 id，与 Features.LOCATION 对齐 */
    private static final String LIVE_ID = "fakeloc";

    private static volatile boolean sInstalled;

    /* ---------------- 配置快照：定位回调可能很频繁，500ms 内复用同一份 ---------------- */
    private static final long CFG_TTL_MS = 500L;
    private static volatile long sCfgAt;
    private static volatile boolean sOn;
    private static volatile double sLat = 39.904200;
    private static volatile double sLng = 116.407400;
    private static volatile String sProvince = "";
    private static volatile String sCity = "";
    private static volatile String sDistrict = "";
    private static volatile String sAddress = "";

    /** 命中日志/回执节流：定位方法每几秒就会被调用很多次，不必每次都写。 */
    private static final long HIT_LOG_GAP_MS = 5000L;
    private static volatile long sLastHitAt;
    private static volatile String sLastHitWhy = "";

    private FakeLocation() {
    }

    public static void install(XposedModule module, ClassLoader loader) {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        SelfCheck.watch(LIVE_ID, "虚拟定位", "虚拟定位",
                () -> Features.on(Features.LOCATION)
                        && Config.bool(Config.KEY_FAKE_LOC_ON, false),
                null);

        int hooked = 0;
        int classes = 0;

        // 系统定位对象：LocationManager 回调 / getLastKnownLocation 拿到的都是它
        hooked += hookClass(module, loader, "android.location.Location");

        // 高德定位：抖音主链路（AMapLocation extends android.location.Location）
        String[] amapClasses = {
                "com.amap.api.location.AMapLocation",
        };
        for (String name : amapClasses) {
            int n = hookClass(module, loader, name);
            if (n > 0) {
                classes++;
            }
            hooked += n;
        }

        // 字节定位：BDLocation（新版本定位基础库）
        hooked += hookClass(module, loader, "com.bytedance.bdlocation.BDLocation");

        // 抖音自己的定位结果封装
        hooked += hookClass(module, loader, "com.ss.android.ugc.aweme.location.LocationResult");

        // 额外两个入口：高德缓存结果同步改写 + BDLocation 字段级同步
        hooked += hookAmapLastKnown(module, loader);
        hooked += hookBdLocationCtors(module, loader);

        if (hooked > 0) {
            SelfCheck.clearIssue(LIVE_ID);
            Logs.add("虚拟定位：已挂接 " + hooked + " 个定位出口");
        } else {
            SelfCheck.issue(LIVE_ID, "本版本没找到可挂接的定位类，虚拟定位未生效");
            Logs.add("虚拟定位：没有找到任何定位类，功能未生效");
        }
    }

    // ------------------------------------------------------------------
    // 配置读取
    // ------------------------------------------------------------------

    private static void refresh() {
        long now = SystemClock.elapsedRealtime();
        if (sCfgAt != 0 && now - sCfgAt < CFG_TTL_MS) {
            return;
        }
        synchronized (FakeLocation.class) {
            if (sCfgAt != 0 && SystemClock.elapsedRealtime() - sCfgAt < CFG_TTL_MS) {
                return;
            }
            boolean on = false;
            try {
                on = Config.bool(Config.KEY_FAKE_LOC_ON, false);
            } catch (Throwable ignored) {
            }
            String latRaw = rawPref(Config.KEY_FAKE_LOC_LAT);
            String lngRaw = rawPref(Config.KEY_FAKE_LOC_LNG);
            boolean neverSet = (latRaw == null || latRaw.trim().isEmpty())
                    && (lngRaw == null || lngRaw.trim().isEmpty());
            double lat = parseCoord(latRaw == null ? Config.DEFAULT_FAKE_LOC_LAT : latRaw,
                    39.904200, 90.0);
            double lng = parseCoord(lngRaw == null ? Config.DEFAULT_FAKE_LOC_LNG : lngRaw,
                    116.407400, 180.0);
            String province = safe(rawPref(Config.KEY_FAKE_LOC_PROVINCE));
            String city = safe(rawPref(Config.KEY_FAKE_LOC_CITY));
            String district = safe(rawPref(Config.KEY_FAKE_LOC_DISTRICT));
            String name = safe(rawPref(Config.KEY_FAKE_LOC_NAME));
            if (neverSet && province.isEmpty() && city.isEmpty()
                    && district.isEmpty() && name.isEmpty()) {
                // 从未配置过地址但打开了开关：按默认北京市处理
                province = Config.DEFAULT_FAKE_LOC_PROVINCE;
                city = Config.DEFAULT_FAKE_LOC_CITY;
                name = Config.DEFAULT_FAKE_LOC_NAME;
            }
            String address = joinAddress(province, city, district);
            if (address.isEmpty()) {
                address = name;
            }
            sOn = on;
            sLat = lat;
            sLng = lng;
            sProvince = province;
            sCity = city;
            sDistrict = district;
            sAddress = address;
            sCfgAt = SystemClock.elapsedRealtime();
        }
    }

    private static boolean active() {
        refresh();
        return sOn;
    }

    /** 原始字符串配置：null 表示从没写过这个键，空串表示用户明确清空（如手动坐标模式）。 */
    private static String rawPref(String key) {
        try {
            android.content.SharedPreferences p = Config.prefs();
            return p == null ? null : p.getString(key, null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private static double parseCoord(String raw, double def, double limit) {
        try {
            double v = Double.parseDouble(raw == null ? "" : raw.trim());
            if (Double.isNaN(v) || Double.isInfinite(v)) {
                return def;
            }
            if (v > limit || v < -limit) {
                return def;
            }
            return v;
        } catch (Throwable t) {
            return def;
        }
    }

    /** 省市区拼成展示地址，去掉重复的直辖市（北京市 北京市 → 北京市）。 */
    private static String joinAddress(String province, String city, String district) {
        StringBuilder sb = new StringBuilder();
        appendOnce(sb, province);
        appendOnce(sb, city);
        appendOnce(sb, district);
        return sb.toString();
    }

    private static void appendOnce(StringBuilder sb, String part) {
        if (part == null || part.isEmpty()) {
            return;
        }
        if (sb.indexOf(part) >= 0) {
            return;
        }
        String current = sb.toString();
        // 直辖市 / 省直辖：如果已有以 part 开头的更完整串（如「北京市」含「北京」），不重复拼
        if (!current.isEmpty() && (current.startsWith(part) || part.startsWith(current))) {
            if (part.length() > current.length()) {
                sb.setLength(0);
                sb.append(part);
            }
            return;
        }
        sb.append(part);
    }

    // ------------------------------------------------------------------
    // 通用 getter 接管
    // ------------------------------------------------------------------

    private static int hookClass(XposedModule module, ClassLoader loader, String className) {
        Class<?> cls;
        try {
            cls = Class.forName(className, false, loader);
        } catch (Throwable t) {
            return 0;
        }
        int hooked = 0;
        Method[] methods;
        try {
            methods = cls.getDeclaredMethods();
        } catch (Throwable t) {
            return 0;
        }
        for (Method m : methods) {
            try {
                String kind = kindOf(m);
                if (kind == null) {
                    continue;
                }
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                        || java.lang.reflect.Modifier.isAbstract(m.getModifiers())) {
                    continue;
                }
                m.setAccessible(true);
                module.hook(m).intercept(chain -> handle(chain, kind));
                hooked++;
            } catch (Throwable ignored) {
                // 单个方法挂不上不影响其他入口
            }
        }
        return hooked;
    }

    /** 判断这个方法是不是我们要接管的那几种取值出口。 */
    private static String kindOf(Method m) {
        String name = m.getName();
        Class<?> ret = m.getReturnType();
        if (m.getParameterCount() != 0) {
            return null;
        }
        if ("getLatitude".equals(name) && (ret == double.class || ret == Double.class)) {
            return "lat";
        }
        if ("getLongitude".equals(name) && (ret == double.class || ret == Double.class)) {
            return "lng";
        }
        if (("isMock".equals(name) || "isFromMockProvider".equals(name))
                && (ret == boolean.class || ret == Boolean.class)) {
            return "mock";
        }
        if (ret == String.class || CharSequence.class.isAssignableFrom(ret)) {
            if ("getProvince".equals(name)) {
                return "province";
            }
            if ("getAdministrativeArea".equals(name)) {
                return "province";
            }
            if ("getCity".equals(name)) {
                return "city";
            }
            if ("getDistrict".equals(name)) {
                return "district";
            }
            if ("getAddress".equals(name)) {
                return "address";
            }
        }
        return null;
    }

    private static Object handle(XposedInterface.Chain chain, String kind) throws Throwable {
        boolean on;
        try {
            on = active();
        } catch (Throwable t) {
            on = false;
        }
        if (on) {
            switch (kind) {
                case "lat":
                    noteHit();
                    return sLat;
                case "lng":
                    noteHit();
                    return sLng;
                case "mock":
                    return Boolean.FALSE;
                case "province":
                    if (!sProvince.isEmpty()) {
                        return sProvince;
                    }
                    break;
                case "city":
                    if (!sCity.isEmpty()) {
                        return sCity;
                    }
                    break;
                case "district":
                    if (!sDistrict.isEmpty()) {
                        return sDistrict;
                    }
                    break;
                case "address":
                    if (!sAddress.isEmpty()) {
                        return sAddress;
                    }
                    break;
                default:
                    break;
            }
        }
        return chain.proceed();
    }

    private static void noteHit() {
        long now = SystemClock.elapsedRealtime();
        String why = String.format(Locale.US, "%.6f,%.6f %s", sLat, sLng, sAddress);
        if (now - sLastHitAt < HIT_LOG_GAP_MS && why.equals(sLastHitWhy)) {
            return;
        }
        sLastHitAt = now;
        sLastHitWhy = why;
        try {
            SelfCheck.hit(LIVE_ID, "已替换为 " + why);
            Logs.add("虚拟定位：生效 " + why);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 高德：缓存结果对象同步改写
    // ------------------------------------------------------------------

    private static int hookAmapLastKnown(XposedModule module, ClassLoader loader) {
        try {
            Class<?> cls = Class.forName("com.amap.api.location.AMapLocationClient", false, loader);
            Method m = cls.getDeclaredMethod("getLastKnownLocation");
            m.setAccessible(true);
            module.hook(m).intercept(chain -> {
                Object result = chain.proceed();
                if (result != null) {
                    try {
                        if (active()) {
                            patchAmap(result);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return result;
            });
            return 1;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void patchAmap(Object loc) {
        invokeSetter(loc, "setLatitude", double.class, sLat);
        invokeSetter(loc, "setLongitude", double.class, sLng);
        invokeSetter(loc, "setMock", boolean.class, Boolean.FALSE);
        if (!sProvince.isEmpty()) {
            invokeSetter(loc, "setProvince", String.class, sProvince);
        }
        if (!sCity.isEmpty()) {
            invokeSetter(loc, "setCity", String.class, sCity);
        }
        if (!sDistrict.isEmpty()) {
            invokeSetter(loc, "setDistrict", String.class, sDistrict);
        }
        if (!sAddress.isEmpty()) {
            invokeSetter(loc, "setAddress", String.class, sAddress);
        }
    }

    private static void invokeSetter(Object target, String name, Class<?> type, Object value) {
        try {
            Method m = target.getClass().getMethod(name, type);
            m.setAccessible(true);
            m.invoke(target, value);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 字节定位：构造完成即改写内部字段（防绕过 getter 直接读字段的链路）
    // ------------------------------------------------------------------

    private static int hookBdLocationCtors(XposedModule module, ClassLoader loader) {
        Class<?> cls;
        try {
            cls = Class.forName("com.bytedance.bdlocation.BDLocation", false, loader);
        } catch (Throwable t) {
            return 0;
        }
        int hooked = 0;
        try {
            for (Constructor<?> ctor : cls.getDeclaredConstructors()) {
                try {
                    ctor.setAccessible(true);
                    module.hook(ctor).intercept(chain -> {
                        Object result = chain.proceed();
                        Object self = chain.getThisObject();
                        if (self != null) {
                            try {
                                if (active()) {
                                    patchBdFields(self);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        return result;
                    });
                    hooked++;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return hooked;
    }

    private static void patchBdFields(Object bd) {
        setField(bd, "mLatitude", Double.valueOf(sLat));
        setField(bd, "mLongitude", Double.valueOf(sLng));
        setField(bd, "mIsMock", Boolean.FALSE);
        if (!sProvince.isEmpty()) {
            setField(bd, "mAdministrativeArea", sProvince);
        }
        if (!sCity.isEmpty()) {
            setField(bd, "mCity", sCity);
        }
        if (!sDistrict.isEmpty()) {
            setField(bd, "mDistrict", sDistrict);
        }
        if (!sAddress.isEmpty()) {
            setField(bd, "mAddress", sAddress);
        }
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {
        }
    }
}
