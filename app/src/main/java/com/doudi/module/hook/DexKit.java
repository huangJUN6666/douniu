package com.doudi.module.hook;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.result.MethodDataList;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.FindClass;

/**
 * DexKit 单例。
 *
 * <p>为什么需要它：红包、转账、自定义骰子各自在独立后台线程里
 * {@code DexKitBridge.create(apkPath)}。抖音的 APK 有 350MB+，
 * 每创建一个 bridge 都要 mmap 一遍 dex 并建方法索引，三个并行做，
 * 启动那几秒 IO 和 CPU 直接打满 —— 表现就是「刚进抖音划不动」。
 *
 * <p>现在整个进程只建一次，所有查询共用。DexKit 内部有 native 状态，
 * 这里再套一把全局锁，保证同一时刻只有一个查询在跑（查询本身是毫秒级的，
 * 串行不影响体验，但能杜绝并发访问 native 结构的崩溃）。
 *
 * <p>bridge 不主动 close：它跟着宿主进程活，进程结束系统会回收。
 * 之前的「用完就 close」在共享之后会让后来者拿到已关闭的句柄。
 */
public final class DexKit {

    // 扫描结果会序列化到 files/dex_cache.json，下次启动直接读缓存，
    // 只有抖音升级（versionCode 变化）时才重新扫。
    /** 一次查询。DexKit 的返回类型不统一，用泛型包一层。 */
    public interface Query<T> {
        T run(DexKitBridge bridge);
    }

    private static final Object LOCK = new Object();
    private static volatile DexKitBridge sBridge;
    private static volatile String sPath;

    // ---------- DEX 自检统计（只给自检页看，不影响查询逻辑） ----------
    /** 创建 bridge 的耗时（ms）；尚未创建为 -1 */
    private static volatile long sCreateMs = -1L;
    /** 查询总次数 / 失败次数 */
    private static volatile long sQueries;
    private static volatile long sFails;
    /** 所有查询累计耗时 / 最近一次查询耗时（ms） */
    private static volatile long sTotalQueryMs;
    private static volatile long sLastQueryMs = -1L;
    /** 最近一次查询命中的条数；-1 表示返回类型不是集合 */
    private static volatile int sLastHits = -1;

    private DexKit() {
    }

    /** 拿到（必要时创建）共享 bridge；失败返回 null，不抛。 */
    public static DexKitBridge bridge(String apkPath) {
        DexKitBridge local = sBridge;
        if (local != null) {
            return local;
        }
        synchronized (LOCK) {
            if (sBridge == null) {
                long t0 = android.os.SystemClock.elapsedRealtime();
                try {
                    sBridge = DexKitBridge.Companion.create(apkPath);
                    sPath = apkPath;
                    sCreateMs = android.os.SystemClock.elapsedRealtime() - t0;
                } catch (Throwable t) {
                    android.util.Log.e("DouDi", "DexKit create 失败", t);
                    return null;
                }
            }
            return sBridge;
        }
    }

    /** 在全局锁内执行一次查询；bridge 不可用或查询抛异常都返回 null。 */
    public static <T> T query(String apkPath, Query<T> query) {
        if (query == null) {
            return null;
        }
        DexKitBridge b = bridge(apkPath);
        if (b == null) {
            return null;
        }
        synchronized (LOCK) {
            long t0 = android.os.SystemClock.elapsedRealtime();
            try {
                T result = query.run(b);
                long ms = android.os.SystemClock.elapsedRealtime() - t0;
                sQueries++;
                sLastQueryMs = ms;
                sTotalQueryMs += ms;
                if (result instanceof java.util.Collection) {
                    sLastHits = ((java.util.Collection<?>) result).size();
                } else {
                    sLastHits = -1;
                }
                return result;
            } catch (Throwable t) {
                long ms = android.os.SystemClock.elapsedRealtime() - t0;
                sQueries++;
                sFails++;
                sLastQueryMs = ms;
                sTotalQueryMs += ms;
                sLastHits = -1;
                android.util.Log.e("DouDi", "DexKit 查询失败", t);
                return null;
            }
        }
    }

    /** 按字符串特征找方法，找不到返回空列表（不返回 null，调用方少判空）。 */
    public static MethodDataList findMethod(String apkPath, final FindMethod find) {
        MethodDataList list = query(apkPath, new Query<MethodDataList>() {
            @Override
            public MethodDataList run(DexKitBridge bridge) {
                return bridge.findMethod(find);
            }
        });
        return list == null ? new MethodDataList() : list;
    }

    /** 按字符串特征找类。 */
    public static ClassDataList findClass(String apkPath, final FindClass find) {
        ClassDataList list = query(apkPath, new Query<ClassDataList>() {
            @Override
            public ClassDataList run(DexKitBridge bridge) {
                return bridge.findClass(find);
            }
        });
        return list == null ? new ClassDataList() : list;
    }

    /** 当前是否已经建好（诊断用）。 */
    public static boolean ready() {
        return sBridge != null;
    }

    public static String path() {
        return sPath;
    }

    // ---------- 统计读取（供 diag.SelfCheck 的 DEX 适配分区用） ----------

    public static long createMs() {
        return sCreateMs;
    }

    public static long queries() {
        return sQueries;
    }

    public static long fails() {
        return sFails;
    }

    public static long totalQueryMs() {
        return sTotalQueryMs;
    }

    public static long lastQueryMs() {
        return sLastQueryMs;
    }

    public static int lastHits() {
        return sLastHits;
    }
}
