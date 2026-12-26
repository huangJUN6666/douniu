package com.doudi.module.hook;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 自动续火花：每天给「有火花、但今天还没互动」的会话发一条私信。
 *
 * <p>火花状态不靠界面猜：抖音把每个会话的火花写在自己的
 * {@code conversation_core.ext} 里（{@code a:consecutive_chat_data}，
 * 内含 expire_time 与按天排好的 flame_infos，state=1 表示当天已互动、
 * state=2 表示当天还没互动、state=3 是断掉后的待重燃期），由
 * {@link ImWcdb#sparks()} 解析出来。
 *
 * <p>发送走宿主自己的 IM 门面 {@link ImSender#send(String, String)}：
 * 不经过输入框、不弹键盘、不切页面，后台直接发。
 *
 * <p>去重有两层：
 * <ol>
 *   <li>读库看到今天已经 state=1 的会话直接跳过（比如你自己已经聊过了）；</li>
 *   <li>本地再记一份「今天已发过的会话 ID」，防止同一会话一天里被重复发。</li>
 * </ol>
 *
 * <p>触发时机：模块注入抖音进程后起一个后台守护线程，每 15~20 秒看一次；
 * 总开关打开且宿主在前台时，把今天还没互动的火花会话补一条。掉后台不轮询，
 * 重新打开抖音会立刻补上。面板里也可以点「立即续火花」手动跑一轮。
 */
public final class AutoSpark {

    private static final String TAG = "DouDi/Spark";

    /** 自动轮询的最小间隔：20 秒一轮，够及时又不会一直打库。 */
    private static final long POLL_GAP_MS = 20_000L;
    private static final long SEND_GAP_MS = 1_300L;
    /** 发完后等这么久再回读库核对火花有没有点亮（宿主收到服务端确认约 0.7 秒） */
    private static final long VERIFY_GAP_MS = 1_600L;

    private static volatile boolean installed;
    private static final Object RUN_LOCK = new Object();
    private static volatile String sLastLine = "";

    private AutoSpark() {
    }

    /** 在抖音宿主进程里装一次：记下宿主 ClassLoader / APK 路径，起后台轮询线程。 */
    public static void install(ClassLoader hostLoader, String apkPath) {
        ImSender.setLoader(hostLoader, apkPath);
        if (installed) {
            return;
        }
        installed = true;
        Thread t = new Thread(AutoSpark::loop, "doudi-spark");
        t.setDaemon(true);
        t.start();
        Logs.add("续火花：已挂接（开关=" + (Config.sparkEnabled() ? "开" : "关") + "）");
    }

    private static void loop() {
        boolean probed = false;
        long lastTry = 0L;
        while (true) {
            try {
                Thread.sleep(15_000L);
                // 会话库是宿主 IM 初始化时才打开的：等它就绪后打一次只读探针，
                // 把「有多少会话有火花、今天哪些还没互动」写进日志，方便排查。
                if (!probed) {
                    if (!ImWcdb.hasDb()) {
                        ImWcdb.awaitDb(3000L);
                    }
                    if (ImWcdb.hasDb()) {
                        probed = true;
                        probe();
                    }
                }
                if (!Config.sparkEnabled()) {
                    continue;
                }
                // 只在前台操作：后台轮询既没意义，也容易在用户不知情时突然发消息。
                if (ActivityTracker.current() == null) {
                    continue;
                }
                long now = System.currentTimeMillis();
                if (now - lastTry < POLL_GAP_MS) {
                    continue;
                }
                lastTry = now;
                runOnce(false);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) {
                Logs.add("续火花：轮询异常 " + t.getClass().getSimpleName());
            }
        }
    }

    /** 只读探针：不发送，只把当前火花会话和今日状态打进日志。 */
    private static void probe() {
        try {
            List<ImWcdb.Spark> all = ImWcdb.sparks();
            int priv = 0;
            int group = 0;
            int todo = 0;
            StringBuilder sb = new StringBuilder();
            for (ImWcdb.Spark s : all) {
                if (s.group) {
                    group++;
                } else {
                    priv++;
                }
                if (!s.doneToday()) {
                    todo++;
                }
                if (sb.length() < 500) {
                    if (sb.length() > 0) {
                        sb.append("；");
                    }
                    sb.append(s.toString());
                }
            }
            Logs.add("续火花探针：带火花会话 " + all.size() + " 个（私聊 " + priv
                    + " / 群聊 " + group + "），今日未互动 " + todo + " 个 → " + sb
                    + " | 字段=" + ImWcdb.sparkKeySummary());
        } catch (Throwable t) {
            Logs.add("续火花探针失败 " + t.getClass().getSimpleName());
        }
    }

    /**
     * 跑一轮续火花。手动点「立即续火花」也会调这里。
     *
     * @param manual 手动触发时即使没有待发会话也写一条日志
     * @return 给界面/日志用的一句话结果
     */
    public static String runOnce(boolean manual) {
        synchronized (RUN_LOCK) {
            try {
                if (!ImWcdb.hasDb()) {
                    ImWcdb.awaitDb(2500L);
                }
                if (!ImWcdb.hasDb()) {
                    String msg = "会话库还没就绪，请进一次消息页后再试";
                    if (manual) {
                        Logs.add("续火花：" + msg);
                    }
                    return msg;
                }
                long nowSec = System.currentTimeMillis() / 1000L;
                String today = dayKey();
                Set<String> sent = loadSent(today);
                boolean includeGroups = Config.sparkIncludeGroups();
                String text = Config.sparkText();

                List<ImWcdb.Spark> all = ImWcdb.sparks();
                List<ImWcdb.Spark> todo = new ArrayList<>();
                int expired = 0;
                int done = 0;
                int groupSkip = 0;
                for (ImWcdb.Spark s : all) {
                    if (s.expireAt > 0L && s.expireAt <= nowSec) {
                        expired++;
                        continue;
                    }
                    if (s.doneToday()) {
                        done++;
                        continue;
                    }
                    if (s.group && !includeGroups) {
                        groupSkip++;
                        continue;
                    }
                    if (sent.contains(s.cid)) {
                        continue;
                    }
                    todo.add(s);
                }

                int ok = 0;
                int unknown = 0;
                int fail = 0;
                Set<String> sentThisRun = new LinkedHashSet<>();
                for (int i = 0; i < todo.size(); i++) {
                    ImWcdb.Spark s = todo.get(i);
                    int r = ImSender.sendDetailed(s.cid, text);
                    if (r != ImSender.SEND_FAIL) {
                        if (r == ImSender.SEND_OK) {
                            ok++;
                        } else {
                            unknown++;
                        }
                        // 提交成功（含待确认）就立刻落盘，进程被杀也不会在同一天重发；
                        // 只有宿主明确报失败才不记，留给下一轮重试。
                        sent.add(s.cid);
                        sentThisRun.add(s.cid);
                        saveSent(today, sent);
                        Logs.add("续火花：" + (r == ImSender.SEND_OK ? "已发送" : "已提交")
                                + " → " + s.name + "（" + s.days + "天，" + stateName(s.todayState) + "）");
                    } else {
                        fail++;
                        Logs.add("续火花：发送失败 → " + s.name);
                    }
                    if (i + 1 < todo.size()) {
                        try {
                            Thread.sleep(SEND_GAP_MS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }

                // 发完隔一会儿回读一次库，确认宿主有没有把火花记成「今日已互动」。
                // 这一步只写日志（不改发送/去重逻辑）：正常 1~2 秒内会从 state=2 变 state=1。
                String verify = "";
                if (!sentThisRun.isEmpty()) {
                    try {
                        Thread.sleep(VERIFY_GAP_MS);
                        List<ImWcdb.Spark> after = ImWcdb.sparks();
                        int lit = 0;
                        int pending = 0;
                        StringBuilder miss = new StringBuilder();
                        for (ImWcdb.Spark s : after) {
                            if (!sentThisRun.contains(s.cid)) {
                                continue;
                            }
                            if (s.doneToday()) {
                                lit++;
                            } else {
                                pending++;
                                if (miss.length() < 120) {
                                    if (miss.length() > 0) {
                                        miss.append('、');
                                    }
                                    miss.append(s.name);
                                }
                            }
                        }
                        verify = "，发后核对 " + lit + "/" + (lit + pending) + " 已点亮"
                                + (pending > 0 ? "（未变：" + miss + "）" : "");
                    } catch (Throwable ignored) {
                    }
                }

                String msg = "带火花会话 " + all.size() + " 个：今日已互动 " + done
                        + "，群聊跳过 " + groupSkip + "，待发 " + todo.size()
                        + "，已发送 " + ok
                        + (unknown > 0 ? "，待确认 " + unknown : "")
                        + (fail > 0 ? "，失败 " + fail : "")
                        + (expired > 0 ? "，已过期 " + expired : "")
                        + verify;
                if (manual || ok > 0 || fail > 0 || !msg.equals(sLastLine)) {
                    sLastLine = msg;
                    Logs.add("续火花：" + msg);
                }
                return msg;
            } catch (Throwable t) {
                Logs.add("续火花：执行失败 " + t.getClass().getSimpleName());
                return "执行失败：" + t.getClass().getSimpleName();
            }
        }
    }

    /** 今天已经由模块发过的会话数量，给面板显示用（不查库，纯读本地记录）。 */
    public static int sentTodayCount() {
        return loadSent(dayKey()).size();
    }

    private static String stateName(int state) {
        switch (state) {
            case 1:
                return "今日已互动";
            case 3:
                return "待重燃";
            case 2:
                return "今日待互动";
            default:
                return "状态" + state;
        }
    }

    private static String dayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
    }

    private static Set<String> loadSent(String today) {
        Set<String> out = new LinkedHashSet<>();
        try {
            String raw = Config.sparkSent();
            if (raw == null || raw.isEmpty()) {
                return out;
            }
            int bar = raw.indexOf('|');
            if (bar <= 0) {
                return out;
            }
            String day = raw.substring(0, bar);
            if (!today.equals(day)) {
                return out;     // 跨天了，昨天的记录作废
            }
            String ids = raw.substring(bar + 1);
            for (String id : ids.split(",")) {
                String v = id.trim();
                if (!v.isEmpty()) {
                    out.add(v);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void saveSent(String today, Set<String> ids) {
        try {
            StringBuilder sb = new StringBuilder(today).append('|');
            int n = 0;
            for (String id : ids) {
                if (n >= 300) {
                    break;
                }
                if (n > 0) {
                    sb.append(',');
                }
                sb.append(id);
                n++;
            }
            Config.putSparkSent(sb.toString());
        } catch (Throwable ignored) {
        }
    }
}
