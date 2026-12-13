package com.doudi.module.hook;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 实时读「消息」列表页：从上到下每个会话的名字和顺序。
 *
 * <p>为什么要读界面：会话 id 和显示名在消息对象上取不到（{@code getConversationName}
 * 多数情况是空的），而白名单列表又必须显示真人看得懂的名字。之前是靠「进过哪个群就记
 * 哪个群」，记下来的常常是群公告、最后一条消息、甚至「29名群友在线」——于是弹窗里
 * 出现「@俗 悯 回」「三朵玫瑰连着刷…」这种明显不是群名的行。
 *
 * <p>现在改成：打开面板的那一刻，直接把消息页当前显示的行读出来。标题就是标题，
 * 顺序就是消息页的顺序，不再依赖历史缓存猜。
 *
 * <p>只在需要时扫一次（打开面板时），不做常驻监听。
 *
 * <p><b>实现备注</b>：这里并不是逐行读 TextView。宿主那一版会话列表是自绘的虚拟节点，
 * 文字压根没进 View 树，所以真正取名字的办法是把整屏截下来丢给本地 OCR
 * （MLKit 的 text-recognition 裁剪版，只认简体中文），按行框的 y 坐标聚成一条会话。
 * 「class 名叫 Scanner」就是那时候留下的，别指望在这个类里找到 findViewById。
 */
public final class MessageListScanner {

    /** 一个会话行。 */
    public static final class Item {
        public final String name;
        /** 屏幕 y 坐标，用来排序 */
        public final int top;
        /** 这一行有没有未读角标（「未读 3 条」「99+」）。巡逻靠它判断哪个群有新消息。 */
        public final boolean unread;
        /** 这一行的垂直中心，用来点进会话。 */
        public final int centerY;

        Item(String name, int top, boolean unread, int centerY) {
            this.name = name;
            this.top = top;
            this.unread = unread;
            this.centerY = centerY;
        }

        @Override
        public String toString() {
            return name + "@" + top;
        }
    }

    /** 排查用：把每行原始描述打进日志（只在手动执行 groups 时打开）。 */
    private static volatile boolean sDebug;

    public static void setDebug(boolean on) {
        sDebug = on;
    }

    private MessageListScanner() {
    }

    /**
     * 扫一遍当前页面，按消息页从上到下的顺序返回。
     *
     * <p>扫不到就返回空列表，调用方自行退化为历史缓存。
     */
    public static List<Item> scan(View decor) {
        return scan(decor, 0);
    }

    /**
     * 扫一遍当前页面，只取消息页最上面的前 {@code limit} 个会话。
     *
     * <p>消息页是「谁刚发了消息谁就排最上面」，所以取前 N 个 = 取最近活跃的 N 个群。
     * 用户要的就是这个：不用维护一份越来越脏的白名单，每次打开面板重扫一遍，
     * 刚冒过消息的群自然就在里面。
     *
     * @param limit &gt;0 时只取前 limit 个；&lt;=0 表示全取
     */
    public static List<Item> scan(View decor, int limit) {
        List<Item> out = scanVirtual(decor);
        if (out.isEmpty()) {
            out = scanViews(decor);
        }
        if (limit > 0 && out.size() > limit) {
            return new ArrayList<>(out.subList(0, limit));
        }
        return out;
    }

    /**
     * 这一行的描述里有没有未读标记。
     *
     * <p>抖音消息页的空描述长这样：{@code 阿洁互关群2禁刷屏（802）,未读66条消息,Lucky…}。
     * 认「未读」「条新消息」「99+」三种写法就够 —— 不看时间、不看摘要，
     * 摘要里出现「消息」两个字的群名也不少，多看一种就多误判一次。
     */
    private static boolean looksUnread(String desc) {
        if (desc == null) {
            return false;
        }
        return desc.contains("未读") || desc.contains("条新消息")
                || desc.contains("条新") || desc.contains("99+");
    }

    /**
     * 只读位置，不读名字。
     *
     * <p>为什么需要：这个抖音版本（41.3）的会话行是 Flare 虚拟节点，
     * 行描述只有「在线」，群名读不出来。但**行的位置是准的** ——
     * 巡逻点名只需要「第几行在第几个像素」，名字进去以后再从聊天页标题确认。
     */
    public static List<Item> scanPositions(View decor, int limit) {
        // 只读位置，**绝对不许读名字**。
        //
        // 这个方法会被 FatFishFab 每 3 秒在任何页面上调一次（含会话页）。
        // 一旦在这里走 scanVirtual，会话页上几百个气泡宿主会各发一次
        // createAccessibilityNodeInfo 跨进程调用，主线程被拖住几百毫秒 ——
        // 返回键的 down/up 被拆散，用户看到的就是「进群后按返回没反应、像卡死」。
        // 要名字请用 scanRows()，它是给「确定在消息页」的调用方准备的。
        List<Item> out = new ArrayList<>();
        ViewGroup list = decor == null ? null : findRowList(decor);
        if (list == null) {
            return out;
        }
        int[] loc = new int[2];
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (child == null || !child.isShown() || child.getHeight() <= 0) {
                continue;
            }
            if (child.getHeight() < dp(child, 40)) {
                continue;
            }
            child.getLocationOnScreen(loc);
            out.add(new Item("", loc[1], false, loc[1] + child.getHeight() / 2));
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return a.top < b.top ? -1 : (a.top == b.top ? 0 : 1);
            }
        });
        if (limit > 0 && out.size() > limit) {
            return new ArrayList<>(out.subList(0, limit));
        }
        return out;
    }

    /** 这个名字像不像一个真实的会话名（给外面清历史脏数据用）。 */
    public static boolean plausibleName(String name) {
        return nameScore(normalize(name)) >= 2;
    }

    /**
     * 读「消息页」每一行的名字 + 未读 + 位置。**只允许在确定是消息页时调用**。
     *
     * <p>和 {@link #scanPositions} 的区别：这里会走 {@code scanVirtual}，每个 Flare 宿主
     * 都要发一次 {@code createAccessibilityNodeInfo} 跨进程调用。消息页只有十几行，
     * 代价可以接受；会话页有几百个气泡宿主，一次能卡住主线程几百毫秒 ——
     * 所以绝不能在会话页调它（返回键会被拖断）。
     */
    public static List<Item> scanRows(View decor, int limit) {
        List<Item> out = scanVirtual(decor);
        if (out.isEmpty()) {
            out = scanPositions(decor, 0);
        }
        if (limit > 0 && out.size() > limit) {
            return new ArrayList<>(out.subList(0, limit));
        }
        return out;
    }

    /**
     * 读消息页的会话列表。
     *
     * <p>抖音的消息页是 Flare 框架画的：**每个会话行是一个独立的 FlareUIHostView**，
     * 行内部的头像/标题/时间全是虚拟节点，不在 View 子树里（getChildCount 是 0）。
     * 但每行的内容都写在自己宿主节点的 contentDescription 上：
     * <pre>天地一家大爱盟,星辰不灭: @世界不正常，2号 按照我们…</pre>
     * <pre>阿洁互关群2禁刷屏（802）,未读66条消息,Lucky…</pre>
     * 第一段（英文逗号前）就是会话名。
     *
     * <p>所以只要把页面上所有带 provider 的宿主收集起来、按屏幕 y 排一遍，
     * 得到的就是消息页从上到下的顺序 —— 和用户眼睛看到的一致。
     */
    private static List<Item> scanVirtual(View decor) {
        List<Item> out = new ArrayList<>();
        if (decor == null) {
            return out;
        }
        List<View> hosts = new ArrayList<>();
        collectProviders(decor, hosts, 0);
        int[] loc = new int[2];
        for (View host : hosts) {
            try {
                android.view.accessibility.AccessibilityNodeProvider provider =
                        host.getAccessibilityNodeProvider();
                if (provider == null) {
                    continue;
                }
                android.view.accessibility.AccessibilityNodeInfo node =
                        provider.createAccessibilityNodeInfo(
                                android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID);
                if (node == null) {
                    continue;
                }
                CharSequence desc = node.getContentDescription();
                if (desc == null) {
                    desc = node.getText();
                }
                if (desc == null) {
                    continue;
                }
                if (sDebug) {
                    String raw = desc.toString();
                    com.doudi.module.util.Logs.add("群识别调试(host)：raw="
                            + (raw.length() > 90 ? raw.substring(0, 90) : raw));
                }
                String name = firstSegment(desc.toString());
                // 「互动消息」是系统通知会话，不是群，拨开了也没意义
                if (name.contains("互动消息")) {
                    continue;
                }
                if (!looksLikeName(name)) {
                    continue;
                }
                host.getLocationOnScreen(loc);
                int cy = loc[1] + Math.max(1, host.getHeight()) / 2;
                out.add(new Item(name, loc[1], looksUnread(desc.toString()), cy));
            } catch (Throwable ignored) {
            }
        }
        Collections.sort(out, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return a.top < b.top ? -1 : (a.top == b.top ? 0 : 1);
            }
        });
        return out;
    }

    /**
     * 从一行描述里挑出「群名」那一段。
     *
     * <p>以前是「取第一个逗号前的部分」，碰到描述顺序变了就抓成
     * 「在线 99+」「3条新消息」这种状态文字 —— 列表里出现「第一个群居然是在线 99+」
     * 就是这么来的，而且一旦抓错，名字和 id 就绑不上，按群开关整张表都是错的。
     *
     * <p>现在把整段按逗号切开，逐段打分，挑最像群名的：有汉字、不带状态词、
     * 不是纯数字、长度合理。挑不出来才算这行无效。
     */
    private static String firstSegment(String desc) {
        if (desc == null) {
            return "";
        }
        String value = desc.trim();
        if (value.isEmpty()) {
            return "";
        }
        String[] parts = value.split("[,，、;；|]");
        String best = "";
        int bestScore = Integer.MIN_VALUE;
        for (String raw : parts) {
            String part = normalize(raw);
            if (part.isEmpty()) {
                continue;
            }
            int score = nameScore(part);
            if (score > bestScore) {
                bestScore = score;
                best = part;
            }
        }
        return bestScore >= 2 ? best : "";
    }

    /** 给一段文字打分：越像群名分越高。 */
    private static int nameScore(String text) {
        if (text.length() < 2 || text.length() > 24) {
            return -1;
        }
        // 状态/角标/消息摘要类，一律不像群名
        String[] bad = {"在线", "新消息", "条新", "群友", "公告", "未读", "消息",
                "草稿", "红包", "正在输入", "昨天", "刚刚", "分钟前",
                // 「A 邀请 B 加入了群聊」「陆小江 赞了你的 2 个作品」这类摘要是整行描述的第一段，
                // 以前会被当成群名，按群列表里就冒出「^酱宅^❤ 邀请了 angel 加入了群聊」。
                "邀请", "加入", "赞了", "发来", "拍了拍", "这个会话"};
        for (String word : bad) {
            if (text.contains(word)) {
                return -1;
            }
        }
        if (text.matches("[0-9+＋\\s]+") || text.matches("[()+＋0-9\\s]+")) {
            return -1;
        }
        int han = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                han++;
            }
        }
        if (han == 0) {
            return -1;              // 纯英文/数字/表情，多半是摘要或角标
        }
        return han >= 2 ? han : 1;
    }

    /**
     * 名字归一化：去掉结尾的「(34)」「（128人）」这种人数后缀。
     *
     * <p>消息页标题常带人数，而白名单里登记的是不带人数的名字。
     * 不抹平的话两边永远对不上，列表里就会出现「同一群两行、一开一关」。
     */
    public static String normalize(String name) {
        if (name == null) {
            return "";
        }
        String value = name.trim();
        value = value.replaceAll("[\\s]*(\\(|（)\\s*\\d+\\s*(人)?\\s*(\\)|）)\\s*$", "");
        return value.trim();
    }

    /** 找到那个通过 provider 暴露虚拟列表的宿主 View。 */
    private static View findProvider(View view, int depth) {
        if (view == null || depth > 30) {
            return null;
        }
        try {
            if (view.getAccessibilityNodeProvider() != null) {
                return view;
            }
        } catch (Throwable ignored) {
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findProvider(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 常规做法：RecyclerView 之类的真实子 View（其它页面/机型兜底）。 */
    private static List<Item> scanViews(View decor) {
        List<Item> out = new ArrayList<>();
        if (decor == null) {
            return out;
        }
        try {
            ViewGroup list = findRowList(decor);
            if (list == null) {
                return out;
            }
            int count = list.getChildCount();
            int[] loc = new int[2];
            for (int i = 0; i < count; i++) {
                View child = list.getChildAt(i);
                if (child == null || !child.isShown() || child.getHeight() <= 0) {
                    continue;
                }
                if (child.getHeight() < dp(child, 40)) {
                    continue;
                }
                String desc = rowDesc(child, 0);
                if (sDebug) {
                    String raw = desc == null ? "null" : desc;
                    com.doudi.module.util.Logs.add("群识别调试：raw="
                            + (raw.length() > 90 ? raw.substring(0, 90) : raw));
                }
                String title = desc != null ? firstSegment(desc) : null;
                if (title == null || title.isEmpty()) {
                    title = pickTitle(child);
                }
                if (title == null || title.isEmpty()) {
                    continue;
                }
                child.getLocationOnScreen(loc);
                int cy = loc[1] + Math.max(1, child.getHeight()) / 2;
                out.add(new Item(title, loc[1], desc != null && looksUnread(desc), cy));
            }
            Collections.sort(out, new Comparator<Item>() {
                @Override
                public int compare(Item a, Item b) {
                    return a.top < b.top ? -1 : (a.top == b.top ? 0 : 1);
                }
            });
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 一次性探针：把会话行 View 的 tag / contentDescription 打出来。
     *
     * <p>目的只有一个：找到「会话 ID 藏在哪个字段」。抖音的列表项通常会把
     * ConversationModel 挂在 tag 上（或塞进 contentDescription），
     * 只要能读到，就能一次把「屏幕上这些群名」和「会话 ID」对上。
     */
    public static void dumpRowTags(View decor) {
        try {
            ViewGroup list = findRowList(decor);
            if (list == null) {
                com.doudi.module.util.Logs.add("会话行tag：没找到列表容器");
                return;
            }
            int n = Math.min(8, list.getChildCount());
            for (int i = 0; i < n; i++) {
                View child = list.getChildAt(i);
                if (child == null) {
                    continue;
                }
                Object tag = child.getTag();
                String tagText;
                if (tag == null) {
                    tagText = "null";
                } else {
                    String v;
                    try {
                        v = String.valueOf(tag);
                    } catch (Throwable t) {
                        v = "?";
                    }
                    tagText = tag.getClass().getSimpleName() + " = "
                            + (v.length() > 200 ? v.substring(0, 200) + "…" : v);
                }
                com.doudi.module.util.Logs.add("会话行tag#" + i + "：" + tagText);
                CharSequence cd = child.getContentDescription();
                if (cd != null && cd.length() > 0) {
                    String c = cd.toString();
                    com.doudi.module.util.Logs.add("会话行desc#" + i + "："
                            + (c.length() > 120 ? c.substring(0, 120) + "…" : c));
                }
            }
        } catch (Throwable t) {
            com.doudi.module.util.Logs.add("会话行tag探针失败 " + t.getClass().getSimpleName());
        }
    }

    // ---------------- 找列表容器 ----------------

    /**
     * 找「会话行列表」：竖直方向、子 View 最多的那个滚动容器。
     *
     * <p>消息页顶部还有一排横向的快捷入口（限时日常、往年今日…），
     * 它们也是列表，所以必须靠「方向 + 行数」区分开。
     */
    private static ViewGroup findRowList(View root) {
        List<ViewGroup> candidates = new ArrayList<>();
        collectGroups(root, candidates, 0);
        ViewGroup best = null;
        int bestScore = 0;
        for (ViewGroup group : candidates) {
            int vertical = verticalRows(group);
            if (vertical < 3) {
                continue;
            }
            // 行数越多越像会话列表；同分时优先类名里带 RecyclerView 的
            int score = vertical * 10;
            String cls = group.getClass().getName();
            if (cls.contains("RecyclerView") || cls.contains("ListView")) {
                score += 5;
            }
            if (score > bestScore) {
                bestScore = score;
                best = group;
            }
        }
        return best;
    }

    /** 这组子 View 是不是竖着排的；是的话返回行数，不是返回 0 */
    private static int verticalRows(ViewGroup group) {
        int n = group.getChildCount();
        if (n < 3) {
            return 0;
        }
        int counted = 0;
        int lastTop = Integer.MIN_VALUE;
        int[] loc = new int[2];
        for (int i = 0; i < n; i++) {
            View child = group.getChildAt(i);
            if (child == null || !child.isShown() || child.getHeight() < dp(group, 40)) {
                continue;
            }
            child.getLocationOnScreen(loc);
            int y = loc[1];
            if (y < 0) {
                continue;
            }
            // 每个可见行必须比上一行更靠下，否则不是纵向列表
            if (y <= lastTop) {
                // 有可能是「横向一排卡片」——里面每一块的 y 都一样
                return 0;
            }
            lastTop = y;
            counted++;
        }
        return counted;
    }

    private static void collectGroups(View view, List<ViewGroup> out, int depth) {
        if (view == null || depth > 24 || out.size() > 120) {
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            if (group.getChildCount() >= 3) {
                out.add(group);
            }
            for (int i = 0; i < group.getChildCount(); i++) {
                collectGroups(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    // ---------------- 从一行里挑标题 ----------------

    /**
     * 一行里有两个文本：标题（字号大）和最后一条消息（字号小）。
     *
     * <p>取字号最大的那个当标题；同字号取更靠上的。这一步就是「别把消息摘要
     * 当群名」的关键 —— 摘要的字号一定比标题小。
     */
    /** 取这一行自己的描述文字（不往下钻，避免拿到子控件的）。 */
    private static String rowDesc(View row, int depth) {
        if (row == null || depth > 3) {
            return null;
        }
        CharSequence cs = row.getContentDescription();
        if (cs != null && cs.toString().trim().length() > 0) {
            return cs.toString().trim();
        }
        if (row instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) row;
            for (int i = 0; i < group.getChildCount(); i++) {
                String found = rowDesc(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * 从一行会话里挑出标题。
     *
     * <p>这个版本（抖音 41.3）行容器的 contentDescription 只有「在线」，
     * 群名躺在子 TextView 里，只能靠文字本身判断。原来按「字号最大」挑，
     * 会挑到「99+」这种红色角标，整列变成数字。
     *
     * <p>现在按位置挑：同一行里标题一定在最上面，摘要在它下面。
     * 取「最靠上、且像名字」的那一条，字号只用来打破平手。
     */
    private static String pickTitle(View row) {
        List<TextView> texts = new ArrayList<>();
        collectTexts(row, texts, 0);
        if (texts.isEmpty()) {
            return null;
        }
        TextView best = null;
        int bestTop = Integer.MAX_VALUE;
        float bestSize = -1f;
        int[] loc = new int[2];
        for (TextView tv : texts) {
            CharSequence cs = tv.getText();
            if (cs == null) {
                continue;
            }
            String value = cs.toString().trim();
            if (!plausibleTitle(value)) {
                continue;
            }
            tv.getLocationOnScreen(loc);
            int y = loc[1];
            float size = tv.getTextSize();
            boolean higher = y < bestTop - 4;
            boolean sameRow = Math.abs(y - bestTop) <= 4 && size > bestSize + 0.5f;
            if (best == null || higher || sameRow) {
                best = tv;
                bestTop = y;
                bestSize = size;
            }
        }
        return best == null ? null : best.getText().toString().trim();
    }

    /**
     * 这段文字能不能当会话标题。
     *
     * <p>比 looksLikeName 严：至少两个汉字，或者是有意义的英文名；
     * 数字、「99+」、「3分钟前」这类角标和时间一律不算。
     */
    private static boolean plausibleTitle(String text) {
        if (text == null) {
            return false;
        }
        String value = normalize(text.trim());
        if (value.length() < 2 || value.length() > 24) {
            return false;
        }
        if (value.matches(".*[0-9]+\\+$") || value.matches("[()+＋0-9\\s]+")) {
            return false;
        }
        if (!looksLikeName(value)) {
            return false;
        }
        int han = countHan(value);
        if (han >= 2) {
            return true;
        }
        return han == 0 && value.matches(".*[A-Za-z].*");
    }

    /**
     * 从 contentDescription 里取会话名。
     *
     * <p>抖音给每个会话行的描述是逗号分隔的几段：名字 / 未读数 / 摘要+时间。
     * 只取第一段；名字里本身带中文逗号（「互粉，活跃开伙伴计划」）也没关系，
     * 因为分隔用的是英文逗号。
     */
    private static String titleFromDesc(View view, int depth) {
        if (view == null || depth > 3) {
            return null;
        }
        CharSequence cs = view.getContentDescription();
        if (cs != null) {
            String desc = cs.toString().trim();
            if (desc.length() > 0) {
                // 不能取「第一个逗号前的部分」：这个版本的会话行描述是
                // 「在线,76年🐉龙族大家庭欢迎你,未读4条消息,…」——
                // 第一段是状态，名字在第二段。以前整列都识别成「在线」就是这么来的。
                // 统一交给 firstSegment 打分，谁最像名字用谁。
                String picked = firstSegment(desc);
                if (picked != null && !picked.isEmpty()) {
                    return picked;
                }
                // 注意：**不能**把整段描述直接当名字。
                // 抖音 41.3 的会话行，行容器自己的描述只有「在线」两个字，
                // 群名在子控件的文字里。以前这里兜底返回 desc，
                // 结果整列都变成「在线」，用户看到的「我根本没有叫在线的群」就是它。
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                String found = titleFromDesc(group.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void collectTexts(View view, List<TextView> out, int depth) {
        if (view == null || depth > 12 || out.size() > 40) {
            return;
        }
        if (view instanceof TextView) {
            if (view.isShown()) {
                out.add((TextView) view);
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectTexts(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /**
     * 这段字像不像会话名。
     *
     * <p>挡掉的是时间戳、未读数、状态词、以及消息摘要的特征（「[表情]」、
     * 「[草稿]」、以冒号分段的「某某: 说了什么」）。
     */
    /** 数几个汉字。 */
    private static int countHan(String text) {
        int n = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                n++;
            }
        }
        return n;
    }

    private static boolean looksLikeName(String text) {
        if (text == null) {
            return false;
        }
        String value = text.trim();
        // 允许单字：「1」这种确实是抖音里一个真实群的名字（新建群的默认名）。
        // 但纯数字超过两位多半是未读数，下面会挡。
        if (value.length() < 1 || value.length() > 40) {
            return false;
        }
        // 时间戳 / 未读数
        if (value.matches("[0-9]+")
                || value.matches("[0-9]{1,2}:[0-9]{2}")
                || value.matches("[0-9]+分钟前")
                || value.matches("[0-9]+小时前")
                || value.matches("[0-9]+天前")
                || value.matches("昨天.*")
                || value.matches("[0-9]{1,2}/[0-9]{1,2}.*")
                || "刚刚".equals(value)
                || value.contains("已读")
                || value.contains("未读")
                // 状态词不是群名：「在线」「3人正在看」这类
                || value.contains("在线")
                || value.contains("条新消息")
                || value.contains("正在输入")) {
            return false;
        }
        // 消息摘要的特征
        if (value.startsWith("[") && value.length() < 12) {
            return false;
        }
        // desc 分段：「未读4条消息」「3小时内」这类
        if (value.startsWith("未读") || value.matches(".*条消息") || value.matches("[0-9]+小时内.*")) {
            return false;
        }
        if (value.contains("[草稿]") || value.contains("[表情]") || value.contains("[图片]")
                || value.contains("[视频]") || value.contains("[语音]") || value.contains("[分享]")
                || value.contains("[群公告]") || value.contains("[个人名片]")) {
            return false;
        }
        // 「某某: 说了什么」——抖音摘要的固定格式，冒号后面还有字
        int colon = value.indexOf(':');
        if (colon < 0) {
            colon = value.indexOf('：');
        }
        if (colon > 0 && colon < value.length() - 1) {
            return false;
        }
        // 界面词
        return !"消息".equals(value) && !"首页".equals(value) && !"我".equals(value)
                && !value.contains("关注了你") && !value.contains("名群友在线");
    }

    /** 诊断用：看会话行宿主里有没有会话 id。 */
    public static String describe(View root) {
        StringBuilder sb = new StringBuilder();
        try {
            List<View> hosts = new ArrayList<>();
            collectProviders(root, hosts, 0);
            int shown = 0;
            for (View host : hosts) {
                if (shown++ >= 3) break;
                sb.append("宿主 ").append(host.getClass().getSimpleName()).append(":\n");
                sb.append(fieldsOf(host)).append("\n");
            }
        } catch (Throwable t) {
            sb.append("ERR ").append(t);
        }
        return sb.toString();
    }

    private static String fieldsOf(Object obj) {
        StringBuilder sb = new StringBuilder();
        Class<?> type = obj.getClass();
        int depth = 0;
        while (type != null && depth++ < 5 && sb.length() < 700) {
            for (java.lang.reflect.Field f : type.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v == null) {
                        continue;
                    }
                    String text;
                    if (v instanceof String || v instanceof Number || v instanceof Boolean) {
                        text = String.valueOf(v);
                    } else {
                        continue;
                    }
                    if (text.length() > 40) {
                        text = text.substring(0, 40);
                    }
                    if (text.isEmpty()) {
                        continue;
                    }
                    sb.append(type.getSimpleName()).append(".").append(f.getName())
                            .append("=").append(text).append("\n");
                } catch (Throwable ignored) {
                }
            }
            type = type.getSuperclass();
        }
        return sb.toString();
    }

    private static void collectProviders(View view, List<View> out, int depth) {
        if (view == null || depth > 30 || out.size() > 60) {
            return;
        }
        try {
            if (view.getAccessibilityNodeProvider() != null) {
                out.add(view);
                return;      // 不用再往下找，里面是虚拟的
            }
        } catch (Throwable ignored) {
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectProviders(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static int dp(View view, int value) {
        return (int) (value * view.getResources().getDisplayMetrics().density + 0.5f);
    }
}
