package com.doudi.module.hook;

import android.app.Activity;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import com.doudi.module.util.Logs;
import com.doudi.module.util.UiDump;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;

/**
 * 调试用的远程指令通道：读一个文本文件，执行对应动作。
 *
 * <h3>为什么用文件而不是广播</h3>
 * 广播在 Android 13+ 要求动态注册时显式声明导出标志，还要处理包名可见性，
 * 一条命令折腾半天。文件最简单：adb 往里写一行，模块轮询到就执行、删掉。
 * 只用于调试，正式功能不依赖它。
 *
 * <p>路径：{@code /sdcard/Android/media/<宿主包名>/doudi_cmd.txt}
 * <pre>
 * adb shell "echo comment > /sdcard/Android/media/com.ss.android.ugc.aweme.lite/doudi_cmd.txt"
 * adb shell "echo dump    > /sdcard/Android/media/com.ss.android.ugc.aweme.lite/doudi_cmd.txt"
 * adb shell "echo like    > /sdcard/Android/media/com.ss.android.ugc.aweme.lite/doudi_cmd.txt"
 * </pre>
 */
final class RemoteCmd {

    private static volatile boolean sInstalled;

    private RemoteCmd() {
    }

    static void install(final Activity activity) {
        if (sInstalled || activity == null) {
            return;
        }
        sInstalled = true;
        final Handler handler = new Handler(Looper.getMainLooper());
        final File dir = new File(Environment.getExternalStorageDirectory(),
                "Android/media/" + activity.getPackageName());
        final File cmdFile = new File(dir, "doudi_cmd.txt");

        // 轮询必须放后台线程。
        //
        // 原来这段是 handler.postDelayed(this, 1500) —— 在**主线程**每 1.5 秒做一次
        // cmdFile.exists()。而 /sdcard 是 FUSE，每次 stat 都要跨进程；这个目录里
        // 同时还有 doudi.log / doudi_money.txt 在持续写，元数据竞争会让这次调用
        // 偶尔阻塞几十到几百毫秒。主线程一卡，按键事件就排在队列里处理不掉 ——
        // 真机表现就是「进入会话后返回点了没反应」，且只有装了 FatFishHook 才出现，
        // 用 stage 二分能一路定位到这里。现在 IO 全在后台线程，命中指令才切回主线程。
        Thread watcher = new Thread(() -> {
            try {
                Thread.sleep(2500L);
            } catch (InterruptedException e) {
                return;
            }
            while (true) {
                String cmd = null;
                try {
                    if (cmdFile.exists()) {
                        cmd = read(cmdFile).trim();
                        //noinspection ResultOfMethodCallIgnored
                        cmdFile.delete();
                    }
                } catch (Throwable ignored) {
                }
                if (cmd != null && !cmd.isEmpty()) {
                    final String command = cmd;
                    // 指令最终会碰 Activity / 配置，回主线程执行。
                    handler.post(() -> {
                        try {
                            handle(command);
                        } catch (Throwable ignored) {
                        }
                    });
                }
                try {
                    Thread.sleep(1500L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "doudi-cmd");
        watcher.setDaemon(true);
        watcher.start();
    }

    private static void handle(String cmd) {
        String lower = cmd.toLowerCase();
        try {
            if (lower.startsWith("resetc")) {
                com.doudi.module.Config.putStringFor("fatfish_comment_date", "");
                com.doudi.module.Config.putIntFor("fatfish_comment_count", 0);
                Logs.add("远程指令：评论计数已清零");
            } else if (lower.startsWith("resume")) {
                // 2026-12-12：自动刷视频 / 自动评论链路已下线，pause / resume 两个指令
                // 现在只回一句提示，避免旧脚本静默失败。
                Logs.add("远程指令：大肥鱼自动刷已下线，该指令无效");
            } else if (lower.startsWith("direct")) {
                // 调试专用：后台直发一条一级评论（完全不碰输入框/键盘/发送按钮）。
                // 用法：echo "direct 正文" > doudi_cmd.txt
                String text = cmd.length() > 6 ? cmd.substring(6).trim() : "";
                if (text.isEmpty()) {
                    text = "后台直发测试";
                }
                Activity host = ActivityTracker.current();
                ClassLoader loader = host == null
                        ? RemoteCmd.class.getClassLoader() : host.getClassLoader();
                String apk = null;
                try {
                    apk = host == null ? null : host.getApplicationInfo().sourceDir;
                } catch (Throwable ignored) {
                }
                boolean ok = CommentSender.init(loader, apk);
                Logs.add("直发评论：init=" + ok + "（" + CommentSender.why() + "）");
                if (ok) {
                    Logs.add("直发评论：模型字段\n" + CommentSender.describeModel());
                    Logs.add("直发评论：结果「" + text + "」→ "
                            + CommentSender.send(text));
                }
            } else if (lower.startsWith("say ")) {
                // 调试专用：把指定文字走一遍真实的群聊发送链路。
                // 只验证「填字 → 点发送 → 校验」这一段，不调 AI。
                String text = cmd.substring(4).trim();
                GroupAutoReply.sendForTest(text);
                Logs.add("远程指令：试发群消息「" + text + "」");
            } else if (lower.startsWith("groups")) {
                // 只读诊断：把「消息页从上往下前 10 个群」原样打出来。
                // 用来核对识别准不准、有没有重复 —— 不点任何群，不改任何设置。
                try {
                    Activity activity = ActivityTracker.current();
                    android.view.View decor = activity == null || activity.getWindow() == null
                            ? null : activity.getWindow().getDecorView();
                    MessageListScanner.setDebug(true);
                    java.util.List<MessageListScanner.Item> rows =
                            MessageListScanner.scan(decor, 10);
                    MessageListScanner.setDebug(false);
                    Logs.add("群识别：读到 " + rows.size() + " 行");
                    for (int i = 0; i < rows.size(); i++) {
                        MessageListScanner.Item item = rows.get(i);
                        Logs.add("群识别 " + (i + 1) + ". " + item.name
                                + (item.unread ? " [未读]" : " [无未读]")
                                + " y=" + item.top);
                    }
                } catch (Throwable t) {
                    Logs.error("群识别：失败 " + t.getClass().getSimpleName());
                }
            } else if (lower.startsWith("set ")) {
                // 调试专用：set 键 值，直接写进配置（和面板保存走同一个 SharedPreferences）。
                // 用来验证「这个参数到底有没有被引擎读」——面板点一遍太慢，键盘一弹坐标全变。
                String rest = cmd.substring(4).trim();
                int sp = rest.indexOf(' ');
                if (sp <= 0) {
                    Logs.add("调试：格式是 set 键 值");
                } else {
                    String key = rest.substring(0, sp).trim();
                    String value = rest.substring(sp + 1).trim();
                    if (value.matches("-?\\d+")) {
                        com.doudi.module.Config.putIntFor(key, Integer.parseInt(value));
                    } else if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
                        com.doudi.module.Config.putBooleanFor(key, Boolean.parseBoolean(value));
                    } else {
                        com.doudi.module.Config.putStringFor(key, value);
                    }
                    Logs.add("调试：已写入 " + key + " = " + value);
                    if ("session_patrol".equals(key)) {
                        // 写完立刻按新值启停，否则要等下次进抖音才生效，测起来太慢。
                        SessionPatrol.syncWithConfig();
                    }
                }
            } else if (lower.startsWith("likeall")) {
                // 调试专用：把点赞概率拉到 100%，用来验证「每一条都点」
                // 这条链到底通不通。测完一定要 likeauto 还原，别留在机器上。
                com.doudi.module.Config.putBooleanFor(
                        com.doudi.module.Config.KEY_FATFISH_LIKE, true);
                com.doudi.module.Config.putStringFor(
                        com.doudi.module.Config.KEY_LIKE_MODE, "random");
                com.doudi.module.Config.putIntFor(com.doudi.module.Config.KEY_LIKE_MIN, 100);
                com.doudi.module.Config.putIntFor(com.doudi.module.Config.KEY_LIKE_MAX, 100);
                Logs.add("调试：点赞已设为每条必点（概率 "
                        + com.doudi.module.Config.likeRate() + "%）");
            } else if (lower.startsWith("likeauto")) {
                com.doudi.module.Config.putStringFor(
                        com.doudi.module.Config.KEY_LIKE_MODE, "random");
                com.doudi.module.Config.putIntFor(com.doudi.module.Config.KEY_LIKE_MIN, 15);
                com.doudi.module.Config.putIntFor(com.doudi.module.Config.KEY_LIKE_MAX, 35);
                Logs.add("调试：点赞概率已还原为 " + com.doudi.module.Config.likeRateSummary());
            } else if (lower.startsWith("cfg")) {
                // 只读诊断：把和点赞/评论有关的配置原样打出来。
                // 「点赞一个都没点上」有两种完全不同的原因 —— 开关关了，或者概率是 0，
                // 光看行为日志分不清，必须看实际生效的值。
                Logs.add("配置：自动刷=" + com.doudi.module.Config.autoFlow()
                        + " 大肥鱼=" + com.doudi.module.Config.fatFishEnabled()
                        + " 点赞开关=" + com.doudi.module.Config.likeEnabled()
                        + " 点赞概率=" + com.doudi.module.Config.likeRate() + "%"
                        + " 点赞模式=" + com.doudi.module.Config.likeRateSummary()
                        + " | 评论开关=" + com.doudi.module.Config.commentEnabled()
                        + " 评论概率=" + com.doudi.module.Config.commentRate() + "%"
                        + " 评论对象=" + com.doudi.module.Config.commentTarget()
                        + " 每日上限=" + com.doudi.module.Config.fatFishCommentMax()
                        + " 今日已评=" + com.doudi.module.Config.commentUsedToday()
                        + " | 停留=" + com.doudi.module.Config.scrollMinSec() + "~"
                        + com.doudi.module.Config.scrollMaxSec() + "秒"
                        + " 目标条数=" + com.doudi.module.Config.flowVideoTarget()
                        + " 点赞上限=" + com.doudi.module.Config.likeMaxPerRun()
                        + " 点赞间隔=" + com.doudi.module.Config.likeGapSec() + "秒"
                        + " 评论间隔=" + com.doudi.module.Config.commentGapSec() + "秒"
                        + " 敏感过滤=" + com.doudi.module.Config.sensitiveFilter()
                        + " 跳过直播=" + com.doudi.module.Config.skipLive()
                        + " | 群聊开关=" + com.doudi.module.Config.fatFishGroupReply()
                        + " 巡逻=" + com.doudi.module.Config.sessionPatrol()
                        + " 全部群=" + com.doudi.module.Config.fatFishReplyAll()
                        + " 白名单=" + com.doudi.module.Config.fatFishSessionAllow().size() + "个"
                        + " 待回=" + GroupAutoReply.pendingCount());
            } else if (lower.startsWith("input")) {
                Logs.add("远程指令：输入控件 = "
                        + UiDump.findEditable(ActivityTracker.current()));
            } else if (lower.startsWith("dump")) {
                Logs.add("远程指令：界面结构 = "
                        + UiDump.describe(ActivityTracker.current()));
            } else if (lower.startsWith("panel")) {
                // 调界面用：不用在手机上点「我 → 设置 → 抖牛」，adb 写一条就能弹面板截图
                Activity host = ActivityTracker.current();
                if (host == null) {
                    Logs.add("远程指令：当前没有 Activity，先把抖音切到前台");
                } else {
                    DoudiPanel.show(host);
                    Logs.add("远程指令：已弹出面板");
                }
            } else if (lower.startsWith("mask")) {
                // 排查余额伪装用：mask off 一键关掉（等于把三项明细清成未配置），
                // 用来对比「页面上一块浅色方块」到底是抖印自己画的还是模块涂的。
                // 注意：关掉后原来的数值不会自己回来，要再填一遍。
                boolean off = lower.contains("off");
                // 只静音，不清数据：填过的明细要留着，否则一关一开就得重新填一遍
                com.doudi.module.Config.putBooleanFor(
                        com.doudi.module.Config.KEY_BALANCE_MUTE, off);
                Logs.add("远程指令：资产伪装 " + (off ? "已静音（数据保留）" : "已恢复"));
                com.doudi.module.hook.BalanceOverlay.refresh();
            } else if (lower.startsWith("mode")) {
                // 调界面用：mode dark / mode light / mode auto
                String mode = cmd.length() > 4 ? cmd.substring(4).trim() : "auto";
                com.doudi.module.Config.putStringFor(
                        com.doudi.module.Config.KEY_THEME_MODE, mode);
                com.doudi.module.Config.putBooleanFor(
                        com.doudi.module.Config.KEY_DARK, "dark".equals(mode));
                Logs.add("远程指令：主题模式 = " + mode);
            } else if (lower.startsWith("theme")) {
                // 调界面用：theme aurora / theme violet 直接切主题，省得在弹窗里点
                String id = cmd.length() > 5 ? cmd.substring(5).trim() : "";
                com.doudi.module.ui.Theme.Preset preset = com.doudi.module.ui.Theme.byId(id);
                com.doudi.module.Config.putStringFor(
                        com.doudi.module.Config.KEY_THEME_PRESET, preset.id);
                com.doudi.module.Config.putIntFor(
                        com.doudi.module.Config.KEY_THEME_ACCENT, preset.accent);
                Logs.add("远程指令：主题 = " + preset.name);
            } else if (lower.startsWith("cfg")) {
                // 调大肥鱼参数用：几个开关和接入点状态一次看清，
                // 不用在手机上翻三层设置才知道是"没开"还是"没配接口"。
                Logs.add("远程指令：配置 = 自动刷=" + com.doudi.module.Config.fatFishEnabled()
                        + " 一条龙=" + com.doudi.module.Config.autoFlow()
                        + " AI可用=" + com.doudi.module.Config.aiReady()
                        + " 模型=" + com.doudi.module.Config.aiModel()
                        + " 点赞=" + com.doudi.module.Config.likeEnabled()
                        + " 评论=" + com.doudi.module.Config.commentEnabled()
                        + " 评论上限=" + com.doudi.module.Config.fatFishCommentMax()
                        + " 人设=" + com.doudi.module.Config.personaName());
            } else if (lower.startsWith("greply")) {
                // 只验「往群聊输入框里塞字并发送」这一条链，不碰 AI、不看白名单。
                // 群回复不通时第一步就查它：这条都发不出去，说明是界面定位的问题。
                GroupAutoReply.testReply();
                Logs.add("远程指令：群聊试发一条");
            } else if (lower.startsWith("nowmp")) {
                // 诊断：把分享面板那一块的真实视图树打出来（看是不是 Lynx 虚拟节点）
                ShareSaveBypass.probe();
            } else if (lower.startsWith("nowmx")) {
                // 诊断：当前作品的模型结构 + 全部候选地址（无水印存不下来时先看这条）
                VideoSaver.dumpCurrent();
                Logs.add("远程指令：已打印当前作品的保存信息");
            } else if (lower.startsWith("nowmgo")) {
                // 直接按当前作品存一次，不用点界面
                Logs.add("远程指令：开始保存当前作品");
                VideoSaver.triggerSave();
            } else if (lower.startsWith("nowms")) {
                // 诊断：按界面原话反查是哪个类/方法在管「能不能保存」
                Logs.add("远程指令：开始按提示语反查（几秒后看下一行）");
                new Thread(NoWatermarkSave::searchMarkers, "doudi-nowm-search").start();
            } else if (lower.startsWith("nowmc")) {
                Logs.add("远程指令：开始打印模型类");
                NoWatermarkSave.dumpModelClasses();
            } else if (lower.startsWith("nowmv")) {
                // 只做诊断：把当前作品上所有和「能不能下载」有关的布尔值打出来
                Logs.add("远程指令：作品下载开关 = " + NoWatermarkSave.probe());
            } else if (lower.startsWith("nowm")) {
                // 无水印保存诊断：看三层挂上没有、有没有真的改写地址。
                // 出问题时先看这一行，再看 doudi.log 里的「无水印保存：」。
                if (lower.contains("on") && !lower.contains("off")) {
                    com.doudi.module.Config.putBooleanFor(
                            com.doudi.module.Config.KEY_SAVE_NO_WATERMARK, true);
                    Logs.add("远程指令：无水印保存已开");
                } else if (lower.contains("off")) {
                    com.doudi.module.Config.putBooleanFor(
                            com.doudi.module.Config.KEY_SAVE_NO_WATERMARK, false);
                    Logs.add("远程指令：无水印保存已关");
                }
                Logs.add("远程指令：无水印保存 = " + NoWatermarkSave.debugState());
            } else if (lower.startsWith("grp")) {
                // 群聊身份诊断：把「这个页面被认成哪个群」的三条证据全打出来。
                // 出现发错群/不回时，看这一行就知道是 id 错了还是标题错了。
                // 加 on/off 是为了不点面板也能开关总闸（调试用）。
                if (lower.contains("off")) {
                    com.doudi.module.Config.putBooleanFor(
                            com.doudi.module.Config.KEY_FATFISH_GROUP_REPLY, false);
                    Logs.add("远程指令：群回复已关");
                } else if (lower.contains("on")) {
                    com.doudi.module.Config.putBooleanFor(
                            com.doudi.module.Config.KEY_FATFISH_GROUP_REPLY, true);
                    Logs.add("远程指令：群回复已开");
                }
                Logs.add("远程指令：群聊状态 = " + GroupAutoReply.debugState());
            } else {
                Logs.add("远程指令：不认识「" + cmd + "」");
            }
        } catch (Throwable t) {
            Logs.error("远程指令失败 " + t.getClass().getSimpleName());
        }
    }

    private static String read(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[512];
            int len;
            while ((len = in.read(buffer)) > 0 && out.size() < 4096) {
                out.write(buffer, 0, len);
            }
            return out.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }
}
