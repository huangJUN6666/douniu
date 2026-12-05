package com.doudi.module.util;

/**
 * 等待用的退避助手。
 *
 * <p>模块里有多处「等 Application 就绪」的轮询：配置连接、心跳上报、DexKit native 解压。
 * 这些都在独立线程上，不影响界面，但原来一律固定 200/250ms 一次 ——
 * 心跳那个循环足足 600 次，冷启动一台慢机型就是 120 秒、600 次唤醒，
 * 期间还要反射调一次 ActivityThread.currentApplication()，纯属空转。
 *
 * <p>改成退避后：前几次仍然 200ms（Application 正常在几百毫秒内就绪，快路径不受影响），
 * 之后逐步放慢到 2 秒一次。同样等 120 秒，唤醒次数从 600 降到 70 左右。
 */
public final class Retry {

    private Retry() {
    }

    /**
     * 睡一个退避间隔。
     *
     * @param attempt 第几次重试，从 0 开始
     * @return false 表示被中断，调用方应立即退出循环
     */
    public static boolean pause(int attempt) {
        return pause(attempt, 200L);
    }

    /** 同上，可指定首档间隔（毫秒）。 */
    public static boolean pause(int attempt, long firstMs) {
        int shift = Math.min(Math.max(attempt, 0), 4);
        long ms = Math.min(2000L, firstMs << shift);
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
