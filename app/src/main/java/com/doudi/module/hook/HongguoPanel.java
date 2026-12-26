package com.doudi.module.hook;

import android.app.Activity;

/**
 * 红果里的「抖牛」面板入口。
 *
 * <p>和抖音设置页里的入口用同一套面板（主页 / 功能 / 日志 / 设置四个 Tab），
 * 只是功能页只列红果自己的两个功能：红果去广告、沉浸式播放。
 * {@code PanelBuilder} 会根据当前宿主包名自动切到红果视图。
 */
public final class HongguoPanel {

    private HongguoPanel() {
    }

    public static void show(Activity host) {
        DoudiPanel.show(host);
    }
}
