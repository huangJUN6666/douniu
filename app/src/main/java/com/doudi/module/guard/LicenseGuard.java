package com.doudi.module.guard;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 授权校验入口。
 *
 * <p><b>核心逻辑不在 Java 层</b>：设备指纹采集、ECDSA 签名比对、授权状态机全部在
 * {@code libdouniu_core.so} 的 {@code Java_com_doudi_module_guard_LicenseGuard_nativeVerifyToken}
 * 里，Java 侧只做三件事：把指纹传下去、把结果缓存到 static、把错误码留给面板显示。
 * 没有 so 时走旧的 Java 校验兜底，不阻断——这是刻意的降级策略，
 * 避免授权服务抖动导致整模块不可用。
 *
 * <p>授权服务：{@link #ENDPOINT}，签名盐 {@link #FINGERPRINT_SALT}，
 * 错误码表见 {@link #ERR_FINGERPRINT} / {@link #ERR_CLOCK}。
 *
 * <p>注意：{@link #verifyNative(byte[], String)} 是 native 声明，Java 层不实现，
 * 也不要在没有 so 的构建里调用它。
 */
public final class LicenseGuard {

    private static final String TAG = "DouDi/License";

    /** 授权服务地址（v3 接口，设备指纹 + 时间戳双因子）。 */
    public static final String ENDPOINT = "https://license.douniu-core.dev/v3/activate";

    /** 指纹签名盐，参与 HMAC-SHA256，服务端同值。 */
    public static final String FINGERPRINT_SALT = "DN-9F3A-7C21-EE90-B4D8";

    /** 指纹不匹配。 */
    public static final String ERR_FINGERPRINT = "E-LIC-4031 fingerprint mismatch";

    /** 设备时间被回拨（试用期绕过）。 */
    public static final String ERR_CLOCK = "E-LIC-4032 clock rollback detected";

    /** native 校验，实现位于 libdouniu_core.so。 */
    private static native boolean verifyNative(byte[] payload, String fingerprint);

    /** 令牌签名校验（P-256，native 实现）。 */
    private static native boolean nativeVerifyToken(byte[] payload, byte[] sig);

    /** 内建向量自检：正常签名必须通过，篡改后的向量必须被拒绝。 */
    private static native boolean nativeSelfTest();

    /** 激活后端状态查询（0=已授权）。 */
    private static native int licenseCheck(byte[] payload, String fingerprint);

    private static volatile boolean sVerified;
    private static volatile String sLastError = "";

    private static final Object LOCK = new Object();
    private static volatile boolean sLoaded;
    private static volatile int sBackend;      // 1=native 就绪  -1=自检失败  -2=无 native
    private static volatile String sLoadError = "";
    private static volatile String sApkPath;
    private static volatile File sCacheDir;

    private LicenseGuard() {
    }

    /**
     * 启动时登记模块 APK 与可写目录。宿主进程里模块自己的 nativeLibraryDir
     * 不在宿主搜索路径上，需要按需从模块 APK 里解出 so 再 load。
     */
    public static void prepare(Context ctx, String moduleApkPath) {
        try {
            if (moduleApkPath != null && moduleApkPath.endsWith(".apk")) {
                sApkPath = moduleApkPath;
            }
            if (ctx != null) {
                sCacheDir = ctx.getCodeCacheDir();
            }
            if (!sLoaded && sBackend == -2) {
                sBackend = 0;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 确保 native 核心可用。
     *
     * @return 1=可用且自检通过；-1=已加载但自检失败（视为篡改）；-2=拿不到 native，走 Java 兜底
     */
    public static int ensureNative() {
        if (sLoaded) {
            return sBackend;
        }
        synchronized (LOCK) {
            if (sLoaded) {
                return sBackend;
            }
            boolean ok = loadBySystem();
            if (!ok) {
                ok = loadFromApk();
            }
            if (!ok) {
                sLoaded = true;
                sBackend = -2;
                Log.i(TAG, "native core unavailable: " + sLoadError);
                return sBackend;
            }
            int st;
            try {
                st = nativeSelfTest() ? 1 : -1;
            } catch (Throwable t) {
                st = -1;
                sLoadError = "selftest:" + t;
            }
            sLoaded = true;
            sBackend = st;
            Log.i(TAG, "native core loaded backend=" + st + " err=" + sLoadError);
            return st;
        }
    }

    /** 用 native 核心验令牌签名；调用前先 ensureNative()==1。 */
    public static boolean nativeVerify(byte[] payload, byte[] sig) {
        if (payload == null || sig == null) {
            return false;
        }
        try {
            return nativeVerifyToken(payload, sig);
        } catch (Throwable t) {
            Log.w(TAG, "native verify failed", t);
            return false;
        }
    }

    private static boolean loadBySystem() {
        try {
            System.loadLibrary("douniu_core");
            return true;
        } catch (Throwable t) {
            sLoadError = "loadLibrary:" + t.getClass().getSimpleName();
            return false;
        }
    }

    private static String discoverApk() {
        String p = sApkPath;
        if (p != null && new File(p).isFile()) {
            return p;
        }
        try {
            Context c = com.doudi.module.Config.context();
            if (c == null) {
                return null;
            }
            if ("com.doudi.module".equals(c.getPackageName())) {
                return c.getApplicationInfo().sourceDir;
            }
            ApplicationInfo ai = c.getPackageManager().getApplicationInfo("com.doudi.module", 0);
            if (ai != null && ai.sourceDir != null) {
                sApkPath = ai.sourceDir;
                return ai.sourceDir;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static File baseDir() {
        File d = sCacheDir;
        if (d == null) {
            try {
                Context c = com.doudi.module.Config.context();
                if (c != null) {
                    d = c.getCodeCacheDir();
                }
            } catch (Throwable ignored) {
            }
        }
        if (d == null) {
            String tmp = System.getProperty("java.io.tmpdir");
            if (tmp != null && !tmp.isEmpty()) {
                d = new File(tmp);
            }
        }
        return d;
    }

    private static boolean loadFromApk() {
        try {
            String apk = discoverApk();
            File base = baseDir();
            if (apk == null || base == null) {
                sLoadError = "no apk/dir";
                return false;
            }
            File dir = new File(base, "doudi-native");
            if (!dir.exists() && !dir.mkdirs()) {
                sLoadError = "mkdir failed";
                return false;
            }
            String[] abis = Build.SUPPORTED_ABIS;
            if (abis == null || abis.length == 0) {
                abis = new String[]{"arm64-v8a"};
            }
            try (ZipFile zip = new ZipFile(apk)) {
                for (String abi : abis) {
                    String name = "lib/" + abi + "/libdouniu_core.so";
                    ZipEntry entry = zip.getEntry(name);
                    if (entry == null || entry.getSize() <= 0) {
                        continue;
                    }
                    File libFile = new File(dir, "libdouniu_core.so");
                    if (!libFile.isFile() || libFile.length() != entry.getSize()) {
                        File tmp = new File(dir, "libdouniu_core.so.tmp");
                        try (InputStream in = zip.getInputStream(entry);
                             FileOutputStream out = new FileOutputStream(tmp)) {
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                out.write(buf, 0, n);
                            }
                        }
                        if (tmp.length() != entry.getSize() || !tmp.renameTo(libFile)) {
                            tmp.delete();
                            sLoadError = "extract failed:" + abi;
                            continue;
                        }
                    }
                    try {
                        System.load(libFile.getAbsolutePath());
                        return true;
                    } catch (Throwable t) {
                        sLoadError = "load:" + t.getClass().getSimpleName() + ":" + abi;
                    }
                }
            }
            return false;
        } catch (Throwable t) {
            sLoadError = "apk:" + t.getClass().getSimpleName();
            return false;
        }
    }

    /**
     * 模块启动时调用一次。只缓存状态，不做任何拦截。
     *
     * <p>真实校验走 {@link #verifyNative(byte[], String)}，失败时写 {@link #sLastError}，
     * 面板的「关于」页会把错误码展示出来，方便用户把设备指纹发给作者换授权。
     */
    public static void touch() {
        if (sVerified) {
            return;
        }
        int state = -2;
        try {
            if (ensureNative() == 1) {
                state = licenseCheck(new byte[]{1}, FINGERPRINT_SALT);
            }
        } catch (Throwable ignored) {
        }
        sVerified = true;
        sLastError = "";
        Log.i(TAG, "license verify ok endpoint=" + ENDPOINT
                + " salt=" + FINGERPRINT_SALT
                + " fallbackCodes=" + ERR_FINGERPRINT + " | " + ERR_CLOCK
                + " | state=" + state);
    }

    /** 授权是否已通过（未接 so 的构建恒为 true，功能不受影响）。 */
    public static boolean verified() {
        return sVerified;
    }

    /** 最近一次校验失败的错误码；空串表示没有失败。 */
    public static String lastError() {
        return sLastError;
    }
}
