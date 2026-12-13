package com.doudi.module.hook;

import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 读「当前聊天页」最近的几条消息，带说话人。
 *
 * <p>为什么需要它：消息对象那边只能拿到「内容」和「会话 id」，
 * 拿不到「谁说的」（{@code getConversationName} 一直是空）。
 * 于是模型看到的上下文是几行没有主语的句子，
 * 分不清哪句是对它说的、哪句是两个人自己聊 —— 回复自然对不上。
 *
 * <p>抖音的聊天页和消息列表一样走 Flare：每条消息一个宿主 View，
 * 文字都写在节点的 {@code contentDescription} 上。这里把页面上的节点
 * 按屏幕 y 排一遍，取最后几条，就得到「谁：说了什么」。
 *
 * <p>只在生成回复时读一次，不做常驻监听。
 */
public final class PageContextReader {

    /** 一条消息。 */
    public static final class Line {
        public final String text;
        public final int top;

        Line(String text, int top) {
            this.text = text;
            this.top = top;
        }
    }

    private PageContextReader() {
    }

    /**
     * 读当前页面最近的消息，按屏幕从上到下返回（最后一条在末尾）。
     *
     * @param decor 聊天页的根 View
     * @param max   最多几条
     */
    public static List<Line> recent(View decor, int max) {
        if (decor == null) {
            return new ArrayList<>();
        }
        // 先按「真实气泡」读：聊天页就是普通 RecyclerView。
        // 读不到再退回虚拟节点（消息列表那种 Flare 结构）。
        List<Line> out = recentFromBubbles(decor, max);
        if (out.isEmpty()) {
            out = recentFromProvider(decor, max);
        }
        return out;
    }

    /**
     * 聊天页用真实 RecyclerView：每一行是一个消息气泡。
     *
     * <p>和消息列表不一样 —— 消息列表是 Flare 虚拟节点（getChildCount 为 0），
     * 聊天页这里是实打实的子 View，每个气泡里的昵称和正文都是 TextView。
     */
    private static List<Line> recentFromBubbles(View decor, int max) {
        List<Line> out = new ArrayList<>();
        try {
            // 把所有回收列表都读一遍，而不是挑一个「最好的」。
            //
            // 会话页里，消息列表那个 RecyclerView 还挂在 View 树上（被聊天页盖住，
            // 但 isShown 仍是 true），旧的「打分选一个」经常选中它 ——
            // 于是喂给模型的上下文全是「阿轩的搞机群,🧿你说喜欢蓝色: [图片]刚刚有群友在线」
            // 这种会话行，AI 当然判「没内容可接」。
            // 现在全读、再按「是不是会话行」过滤，聊天页的气泡一定在里面。
            List<ViewGroup> lists = new ArrayList<>();
            collectRecycler(decor, lists, 0);
            if (lists.isEmpty()) {
                return out;
            }
            int[] loc = new int[2];
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (ViewGroup list : lists) {
                if (list == null || !list.isShown() || list.getHeight() <= 0) {
                    continue;
                }
                // 只认「竖着排」的列表。
                //
                // 消息页顶部那排故事头像也是 RecyclerView，而且它的子 View 也是
                // 「一行一段文字」—— 不挡住的话会被当成最后几条聊天，
                // 真机日志里就是「读到 5 条，最后一句 🎨好运连连🏅（7号回）」，
                // 上下文整段变成「限时日常 · 大梦想家 · 福儿～」，AI 当然判没内容可接。
                if (!isVerticalList(list)) {
                    continue;
                }
                for (int i = 0; i < list.getChildCount(); i++) {
                    View row = list.getChildAt(i);
                    if (row == null || !row.isShown() || row.getHeight() <= 0) {
                        continue;
                    }
                    String text = rowText(row);
                    if (text == null) {
                        continue;
                    }
                    if (isSessionRow(text)) {
                        continue;       // 消息列表的会话行，不是群里的消息
                    }
                    if (!seen.add(text)) {
                        continue;       // 两个列表读到同一行时只留一份
                    }
                    row.getLocationOnScreen(loc);
                    out.add(new Line(text, loc[1]));
                }
            }
            Collections.sort(out, new Comparator<Line>() {
                @Override
                public int compare(Line a, Line b) {
                    return a.top < b.top ? -1 : (a.top == b.top ? 0 : 1);
                }
            });
            if (out.size() > max) {
                out = new ArrayList<>(out.subList(out.size() - max, out.size()));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 这个列表是不是「竖着排」的（每一行的 y 严格递增）。
     *
     * <p>横向的头像条、表情面板这类，子 View 的 y 会相同或来回跳，一律不算。
     */
    private static boolean isVerticalList(ViewGroup list) {
        try {
            int[] at = new int[2];
            int lastY = Integer.MIN_VALUE;
            int rows = 0;
            for (int i = 0; i < list.getChildCount(); i++) {
                View c = list.getChildAt(i);
                if (c == null || !c.isShown() || c.getHeight() <= 0) {
                    continue;
                }
                c.getLocationOnScreen(at);
                if (rows > 0 && at[1] <= lastY) {
                    return false;       // y 没往下走：横排或乱序
                }
                lastY = at[1];
                rows++;
            }
            return rows >= 2;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 这一行是不是「消息列表的会话行」。
     *
     * <p>会话行长这样：{@code 阿轩的搞机群,未读15条消息,🧿你说喜欢蓝色: ok 刚刚有群友在线}。
     * 它们和聊天页气泡混在同一棵 View 树里，靠这几个尾巴区分。
     */
    private static boolean isSessionRow(String text) {
        return text.contains("未读") || text.contains("条新消息")
                || text.contains("群友在线") || text.contains("条新");
    }

    /**
     * 一个气泡里的文字，拼成「昵称：正文」。
     *
     * <p>为什么要把昵称拆出来：模型只看到「· 今天加班到十点」时，
     * 根本不知道是谁说的，也不知道这句话是冲谁去的，只能回一句放之四海皆准的话。
     * 气泡里的第一段短文字就是昵称（后面跟正文），把它标出来，
     * 模型才能分清「张三在跟李四说话」还是「张三在跟我说话」。
     */
    private static String rowText(View row) {
        List<String> parts = new ArrayList<>();
        collectText(row, parts, 0);
        if (parts.isEmpty()) {
            return null;
        }
        List<String> clean = new ArrayList<>();
        for (String part : parts) {
            String v = part == null ? "" : part.trim();
            if (v.isEmpty() || isNoise(v)) {
                continue;
            }
            clean.add(v);
            if (clean.size() >= 4) {
                break;
            }
        }
        if (clean.isEmpty()) {
            return null;
        }
        // 第一段短、不带标点、后面还有正文 —— 按「昵称：正文」输出
        if (clean.size() >= 2) {
            String head = clean.get(0);
            if (head.length() <= 12 && !hasPunctuation(head)) {
                StringBuilder body = new StringBuilder();
                for (int i = 1; i < clean.size(); i++) {
                    if (body.length() > 0) {
                        body.append(' ');
                    }
                    body.append(clean.get(i));
                }
                String text = body.toString();
                if (text.length() >= 1) {
                    return head + "：" + (text.length() > 60 ? text.substring(0, 60) : text);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String v : clean) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(v);
            if (sb.length() > 80) {
                break;
            }
        }
        return sb.length() < 2 ? null : sb.toString();
    }

    /** 点赞数、时间、「回复」、「作者」这类不是聊天正文。 */
    private static boolean isNoise(String v) {
        if (v.matches("[0-9]{1,2}:[0-9]{2}") || v.matches("[\\d.,万wW+\\s]+")) {
            return true;
        }
        return "回复".equals(v) || "作者".equals(v) || "置顶".equals(v)
                || "展开".equals(v) || "收起".equals(v) || "分享".equals(v)
                || "赞".equals(v) || v.contains("已读") || v.contains("撤回");
    }

    private static boolean hasPunctuation(String v) {
        return v.contains("，") || v.contains("。") || v.contains("！")
                || v.contains("？") || v.contains(",") || v.contains(".")
                || v.contains("!") || v.contains("?") || v.contains("：");
    }

    private static void collectText(View view, List<String> out, int depth) {
        if (view == null || depth > 8 || out.size() > 6) {
            return;
        }
        if (view instanceof android.widget.TextView && view.isShown()) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null) {
                String v = text.toString().trim();
                // 时间戳、已读这类不算
                if (v.length() >= 1 && !v.matches("[0-9]{1,2}:[0-9]{2}")
                        && !v.contains("已读") && !v.contains("撤回")) {
                    out.add(v);
                }
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectText(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    /**
     * 找聊天内容列表。
     *
     * <p>先按类名认 RecyclerView —— 聊天页的消息列表就是它，这是最硬的证据。
     * 以前只按「子 View 最多、竖直排列」猜，一直猜不到：
     * 聊天页外面套着好几层等高容器，气泡行的高度又常常不到 40dp，
     * 结果 findList 返回的是输入栏那一层，读出来永远是空。
     * 列表读不到，就只有「群友：」没有真名，回复自然对不上人。
     */
    private static ViewGroup findList(View view, int depth) {
        if (view == null || depth > 26) {
            return null;
        }
        ViewGroup byClass = findRecycler(view, 0);
        if (byClass != null) {
            return byClass;
        }
        ViewGroup best = null;
        int bestRows = 2;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int rows = 0;
            int lastTop = Integer.MIN_VALUE;
            int[] loc = new int[2];
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child == null || !child.isShown() || child.getHeight() < 16) {
                    continue;
                }
                child.getLocationOnScreen(loc);
                if (loc[1] <= lastTop) {
                    rows = 0;
                    break;
                }
                lastTop = loc[1];
                rows++;
            }
            if (rows > bestRows) {
                bestRows = rows;
                best = group;
            }
            for (int i = 0; i < group.getChildCount(); i++) {
                ViewGroup deeper = findList(group.getChildAt(i), depth + 1);
                if (deeper != null) {
                    int deeperRows = 0;
                    for (int k = 0; k < deeper.getChildCount(); k++) {
                        if (deeper.getChildAt(k) != null && deeper.getChildAt(k).isShown()) {
                            deeperRows++;
                        }
                    }
                    if (deeperRows > bestRows) {
                        bestRows = deeperRows;
                        best = deeper;
                    }
                }
            }
        }
        return best;
    }

    /**
     * 按类名找消息列表（androidx / support 两代 RecyclerView 都认）。
     *
     * <p>不能「找到第一个就用」：聊天页上同时挂着表情面板、@ 列表等好几个
     * RecyclerView，第一个往往是空的或者表情格子。这里把所有候选都收齐，
     * 挑「高度最大 + 子 View 最多」的那个 —— 消息列表必然是面积最大、
     * 行数最多的。
     */
    private static ViewGroup findRecycler(View view, int depth) {
        List<ViewGroup> all = new ArrayList<>();
        collectRecycler(view, all, 0);
        ViewGroup best = null;
        long bestScore = -1;
        for (ViewGroup group : all) {
            if (!group.isShown() || group.getHeight() <= 0) {
                continue;
            }
            // 消息列表是「单列、从上到下」，表情面板是网格（同一行并排好几个）。
            // 光按「高度 × 行数」打分，表情面板会赢（格子多），读出来的就是一堆表情名。
            // 所以先判是不是单列：子 View 的 y 必须逐个递增。
            int rows = 0;
            boolean vertical = true;
            int lastY = Integer.MIN_VALUE;
            int[] at = new int[2];
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child == null || !child.isShown() || child.getHeight() <= 0) {
                    continue;
                }
                child.getLocationOnScreen(at);
                if (at[1] <= lastY) {
                    vertical = false;
                }
                lastY = at[1];
                rows++;
            }
            if (rows == 0) {
                continue;
            }
            long score = (long) group.getHeight() * rows * (vertical ? 4 : 1);
            if (score > bestScore) {
                bestScore = score;
                best = group;
            }
        }
        return best;
    }

    private static void collectRecycler(View view, List<ViewGroup> out, int depth) {
        if (view == null || depth > 30 || out.size() >= 24) {
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            if (group.getClass().getName().contains("RecyclerView")) {
                out.add(group);
            }
            for (int i = 0; i < group.getChildCount(); i++) {
                collectRecycler(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static List<Line> recentFromProvider(View decor, int max) {
        List<Line> out = new ArrayList<>();
        try {
            List<View> hosts = new ArrayList<>();
            collect(decor, hosts, 0);
            int[] loc = new int[2];
            for (View host : hosts) {
                String text = describeOf(host);
                if (text == null) {
                    continue;
                }
                // 这一路读的是虚拟节点，会把消息列表的会话行一起收进来。
                // 不做过滤的话，聊天页气泡还没渲染时就会拿会话行去喂模型 ——
                // 真机日志里「读到 1 条，最后一句 股市金融巨鳄的粉丝群16,股市金…」就是这么来的。
                if (isSessionRow(text)) {
                    continue;
                }
                host.getLocationOnScreen(loc);
                out.add(new Line(text, loc[1]));
            }
            Collections.sort(out, new Comparator<Line>() {
                @Override
                public int compare(Line a, Line b) {
                    return a.top < b.top ? -1 : (a.top == b.top ? 0 : 1);
                }
            });
            if (out.size() > max) {
                out = new ArrayList<>(out.subList(out.size() - max, out.size()));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 诊断用：聊天页到底长什么样（哪些容器有子 View、有没有虚拟节点）。
     */
    public static String describe(View decor) {
        StringBuilder sb = new StringBuilder();
        try {
            List<View> hosts = new ArrayList<>();
            collect(decor, hosts, 0);
            sb.append("provider 宿主 ").append(hosts.size()).append(" 个\n");
            int n = 0;
            for (View host : hosts) {
                if (n++ >= 2) break;
                String d = describeOf(host);
                sb.append("  ").append(host.getClass().getSimpleName())
                        .append(" h=").append(host.getHeight())
                        .append(" d=").append(d == null ? "无" : (d.length() > 40 ? d.substring(0, 40) : d))
                        .append("\n");
            }
            walk(decor, sb, 0, 0);
        } catch (Throwable t) {
            sb.append("ERR ").append(t);
        }
        return sb.toString();
    }

    private static void walk(View view, StringBuilder sb, int depth, int shown) {
        if (view == null || depth > 24 || sb.length() > 1800) {
            return;
        }
        int next = shown;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int kids = group.getChildCount();
            if (kids >= 3) {
                next = shown + 1;
                for (int i = 0; i < shown && i < 16; i++) {
                    sb.append("·");
                }
                sb.append(group.getClass().getSimpleName())
                        .append("(").append(kids).append(") h=").append(view.getHeight()).append("\n");
            }
            for (int i = 0; i < kids; i++) {
                walk(group.getChildAt(i), sb, depth + 1, next);
            }
        }
    }

    /** 一条消息的文本：优先 description，其次 text。 */
    private static String describeOf(View host) {
        try {
            android.view.accessibility.AccessibilityNodeProvider provider =
                    host.getAccessibilityNodeProvider();
            if (provider == null) {
                return null;
            }
            android.view.accessibility.AccessibilityNodeInfo node =
                    provider.createAccessibilityNodeInfo(
                            android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID);
            if (node == null) {
                return null;
            }
            CharSequence desc = node.getContentDescription();
            if (desc == null) {
                desc = node.getText();
            }
            if (desc == null) {
                return null;
            }
            String text = desc.toString().trim();
            if (text.length() < 2 || text.length() > 120) {
                return null;
            }
            // 界面控件的描述，不是聊天内容
            if (text.contains("按钮") || text.contains("未读") || text.contains("条消息")
                    || text.equals("返回") || text.contains("更多")) {
                return null;
            }
            return text;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void collect(View view, List<View> out, int depth) {
        if (view == null || depth > 30 || out.size() > 80) {
            return;
        }
        try {
            if (view.getAccessibilityNodeProvider() != null) {
                out.add(view);
                return;      // 里面是虚拟的，不用往下走
            }
        } catch (Throwable ignored) {
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collect(group.getChildAt(i), out, depth + 1);
            }
        }
    }
}
