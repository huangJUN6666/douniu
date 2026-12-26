package hev.sockstun;

/**
 * hev-socks5-tunnel 的 JNI 入口。
 *
 * <p>原生库在 JNI_OnLoad 里按固定类名 {@code hev/sockstun/TProxyService} 注册方法，
 * 所以这个类的包名、类名、方法签名一个都不能改（混淆也必须 keep）。
 * 这里只做一层薄封装，真正的 VpnService 在 com.doudi.module.vpn 里。
 */
public final class TProxyService {

    static {
        System.loadLibrary("hev-socks5-tunnel");
    }

    private TProxyService() {
    }

    /** 触发一次类加载，确保原生库已载入。 */
    public static void load() {
    }

    public static native boolean TProxyStartService(String configPath, int fd);

    public static native boolean TProxyStopService();

    public static native boolean TProxyIsRunning();

    public static native long[] TProxyGetStats();
}
