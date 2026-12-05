package com.doudi.module.util;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 界面诊断：把当前页面上「有文字 / 有 id / 可点击」的控件 dump 成一行。
 *
 * <h3>为什么需要它</h3>
 * 抖音极速版的资源 id 和 contentDescription 大部分被混淆了（实测是
 * {@code n7h}、{@code seh} 这种），只有少数保留了语义名（{@code comment_layout}、
 * {@code cmd}）。光看截图猜不出真实层级，而日志能一次给出：
 * 类名、id 名、文字、是否可点、位置。
 *
 * <p>用法：面板「诊断当前页面」→ 进日志页看这一行，按真实名字改选择器，
 * 不用来回截图。
 */
public final class UiDump {

    private UiDump() {
    }

    /** 单次 dump 最多输出多少条，防止长页面把日志撑爆。 */
    private static final int MAX_ITEMS = 26;

    /**
     * 取「所有窗口」的根 View。
     *
     * <p>关键：抖音的评论面板是独立的 PopupWindow，**不在 Activity 的 decor 里**。
     * 只翻 decor 会得出「面板打开了但一个控件都找不到」这种结论 ——
     * 实际输入框在另一个窗口里，摸都摸不到。
     */
    public static List<View> roots(Activity activity) {
        List<View> roots = new ArrayList<>();
        if (activity != null && activity.getWindow() != null) {
            View main = activity.getWindow().getDecorView();
            if (main != null) {
                roots.add(main);
            }
        }
        try {
            Class<?> clazz = Class.forName("android.view.WindowManagerGlobal");
            Object instance = clazz.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field field = clazz.getDeclaredField("mViews");
            field.setAccessible(true);
            Object views = field.get(instance);
            if (views instanceof List) {
                for (Object item : (List<?>) views) {
                    if (item instanceof View && !roots.contains(item)) {
                        roots.add((View) item);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return roots;
    }

    public static String describe(Activity activity) {
        if (activity == null) {
            return "(没有前台页面)";
        }
        if (activity.getWindow() == null) {
            return "(页面还没窗口)";
        }
        List<String> out = new ArrayList<>();
        collect(activity.getWindow().getDecorView(), out, 0);
        if (out.isEmpty()) {
            return "(整棵树没有可用控件)";
        }
        return activity.getClass().getSimpleName() + " → " + out;
    }

    /**
     * 专找「能输入文字的地方」。
     *
     * <p>评论面板的输入框不一定是 EditText —— 抖音惯用自定义输入组件，
     * 未激活时只是个带「说点什么」的 View。所以三个条件都要查：
     * 是 EditText、类名带 Input/Edit、文字里带提示语。
     */
    public static String findEditable(Activity activity) {
        if (activity == null || activity.getWindow() == null) {
            return "(没有前台页面)";
        }
        List<String> out = new ArrayList<>();
        for (View root : roots(activity)) {
            collectEditable(root, out, 0);
        }
        return out.isEmpty() ? "(没有找到任何输入控件)" : out.toString();
    }

    private static void collectEditable(View node, List<String> out, int depth) {
        if (node == null || depth > 50 || out.size() >= 14 || !node.isShown()) {
            return;
        }
        String cls = node.getClass().getSimpleName();
        String res = "";
        try {
            if (node.getId() != View.NO_ID) {
                res = node.getResources().getResourceEntryName(node.getId());
            }
        } catch (Throwable ignored) {
        }
        String text = "";
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            text = cs == null ? "" : cs.toString().trim();
        }
        String desc = node.getContentDescription() == null
                ? "" : node.getContentDescription().toString().trim();

        boolean isEdit = node instanceof android.widget.EditText
                || cls.toLowerCase().contains("input")
                || cls.toLowerCase().contains("edit")
                || text.contains("说点什么")
                || text.contains("留下你的")
                || text.contains("善语")
                || text.contains("结善缘")
                || desc.contains("说点什么");

        if (isEdit) {
            int[] pos = new int[2];
            node.getLocationOnScreen(pos);
            out.add(cls + (res.isEmpty() ? "" : "#" + res)
                    + (text.isEmpty() ? "" : "='" + text + "'")
                    + (desc.isEmpty() ? "" : "@" + desc)
                    + " y" + pos[1] + " " + node.getWidth() + "x" + node.getHeight()
                    + (node instanceof android.widget.EditText ? " [EditText]" : ""));
        }

        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectEditable(group.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void collect(View node, List<String> out, int depth) {
        if (node == null || out.size() >= MAX_ITEMS || depth > 45 || !node.isShown()) {
            return;
        }
        String text = "";
        if (node instanceof TextView) {
            CharSequence cs = ((TextView) node).getText();
            text = cs == null ? "" : cs.toString().trim();
        }
        String desc = node.getContentDescription() == null
                ? "" : node.getContentDescription().toString().trim();
        String res = "";
        try {
            if (node.getId() != View.NO_ID) {
                res = node.getResources().getResourceEntryName(node.getId());
            }
        } catch (Throwable ignored) {
        }

        // 只记「有信息量」的节点：有文字、有描述、有 id 名、或者可点
        if (!text.isEmpty() || !desc.isEmpty() || (!res.isEmpty() && node.isClickable())) {
            if (text.length() > 20) {
                text = text.substring(0, 20) + "…";
            }
            out.add(node.getClass().getSimpleName()
                    + (res.isEmpty() ? "" : "#" + res)
                    + (desc.isEmpty() ? "" : "@" + desc)
                    + (text.isEmpty() ? "" : "='" + text + "'")
                    + (node.isClickable() ? "!" : ""));
        }

        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                collect(group.getChildAt(i), out, depth + 1);
            }
        }
    }
}
