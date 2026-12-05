package com.doudi.module;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * 接收抖音进程里的模块心跳。
 *
 * <h3>为什么用广播而不是 ContentProvider</h3>
 * 模块本来是通过 {@link ConfigProvider} 回写的，但 Android 11 起有包可见性限制：
 * 抖音的 manifest 里没有（也不可能有）指向模块的 {@code <queries>}，
 * 于是它调用 {@code content://com.doudi.module.config} 会直接抛
 * {@code Unknown authority}。广播不受这个限制——只要包名对，系统就投递。
 *
 * <p>发送方要带 {@code FLAG_INCLUDE_STOPPED_PACKAGES}：模块 App 装完没点开过时
 * 处于 stopped 状态，普通广播会被丢掉，表现就是「模块明明在跑，这里却显示未激活」。
 */
public final class AliveReceiver extends BroadcastReceiver {

    // 心跳节奏是 30 秒一次，接收端按 90 秒做超时；改这里记得两边一起改，
    // 不然模块 App 会一直显示「未激活」。
    /** 心跳广播的 action，和抖音进程里发的字符串必须一致。 */
    public static final String ACTION_ALIVE = "com.doudi.module.ALIVE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || !ACTION_ALIVE.equals(intent.getAction())) {
            return;
        }
        try {
            SharedPreferences prefs =
                    context.getSharedPreferences(Config.PREFS, Context.MODE_PRIVATE);
            SharedPreferences.Editor editor = prefs.edit();
            editor.putLong(ConfigProvider.KEY_ALIVE_AT, System.currentTimeMillis());

            String host = intent.getStringExtra("host");
            if (host != null) {
                editor.putString(ConfigProvider.KEY_ALIVE_HOST, host);
            }
            String version = intent.getStringExtra("version");
            if (version != null) {
                editor.putString(ConfigProvider.KEY_ALIVE_VERSION, version);
            }
            editor.apply();
        } catch (Throwable ignored) {
        }
    }
}
