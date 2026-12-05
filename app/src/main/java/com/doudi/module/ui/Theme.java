package com.doudi.module.ui;

import android.graphics.Color;

/**
 * 主题预设：一套完整的配色，而不是一个主色。
 *
 * <h3>为什么不再只让用户选「主题色」</h3>
 * 之前面板只有 accent 一个变量在变，其余全是白卡片 + 白底，换色只换来几颗小圆点变色，
 * 观感上仍然是「一整片白」。这里改成「预设 = 主色 + 副色 + 背景渐变」三件套：
 * 选中一个预设，页面底色、英雄卡渐变、分区色条、统计块、图标色块一起换，
 * 才有真正换了一套皮的感觉。
 *
 * <p>每个预设给浅色/深色两套背景渐变（各 3 个色标，左上→右下），
 * 深色不是浅色的简单压暗：深色版刻意压低明度、保留一点色相，夜里不刺眼但也不发灰。
 */
public final class Theme {

    /** 一套主题。字段全是只读常量，运行时不可变。 */
    public static final class Preset {
        public final String id;
        public final String name;
        public final String desc;
        /** 主色：按钮、开关、选中态 */
        public final int accent;
        /** 副色：渐变另一端、色条、英雄卡 */
        public final int accent2;
        /** 浅色背景三段渐变 */
        public final int[] lightBg;
        /** 深色背景三段渐变 */
        public final int[] darkBg;

        Preset(String id, String name, String desc, int accent, int accent2,
               int[] lightBg, int[] darkBg) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.accent = accent;
            this.accent2 = accent2;
            this.lightBg = lightBg;
            this.darkBg = darkBg;
        }

        /** 分类色块用：按序取色，保证同一分类每次都同一个颜色。 */
        public int tint(int index) {
            int[] pool = {accent, accent2};
            return pool[Math.abs(index) % pool.length];
        }
    }

    /** 顺序即面板里的展示顺序，第一个是默认值。 */
    public static final Preset[] PRESETS = {
            new Preset("douyin", "抖音红", "官方红 · 默认",
                    0xFFFE2C55, 0xFFFF7A45,
                    new int[]{0xFFFFEFF3, 0xFFFFE2EA, 0xFFFFF7F9},
                    new int[]{0xFF140A0E, 0xFF1F0F15, 0xFF160B10}),

            new Preset("aurora", "极光蓝", "冷静 · 通透",
                    0xFF2F6BFF, 0xFF00C2FF,
                    new int[]{0xFFF0F6FF, 0xFFE3EDFF, 0xFFF6FAFF},
                    new int[]{0xFF07091A, 0xFF0D1426, 0xFF090C1C}),

            new Preset("violet", "星夜紫", "神秘 · 高级",
                    0xFF7A5AF8, 0xFFB56BFF,
                    new int[]{0xFFF5F1FF, 0xFFEAE2FF, 0xFFF9F6FF},
                    new int[]{0xFF0C0918, 0xFF151029, 0xFF0F0B1D}),

            new Preset("sunset", "落日橙", "温暖 · 有活力",
                    0xFFF97316, 0xFFFFB020,
                    new int[]{0xFFFFF4EA, 0xFFFFE7D4, 0xFFFFF9F2},
                    new int[]{0xFF150C06, 0xFF201209, 0xFF170D07}),

            new Preset("jade", "青碧", "清爽 · 干净",
                    0xFF0EA37F, 0xFF35D07F,
                    new int[]{0xFFECFAF6, 0xFFDDF5EE, 0xFFF4FDFA},
                    new int[]{0xFF05130F, 0xFF0A1D18, 0xFF071510}),

            new Preset("sakura", "樱花粉", "柔和 · 少女感",
                    0xFFEC4899, 0xFFFF9BC4,
                    new int[]{0xFFFFF1F7, 0xFFFFE1EE, 0xFFFFF7FA},
                    new int[]{0xFF150A11, 0xFF1F0F19, 0xFF170B13}),

            new Preset("graphite", "石墨灰", "克制 · 商务",
                    0xFF475569, 0xFF94A3B8,
                    new int[]{0xFFF4F6F9, 0xFFE9EDF3, 0xFFF9FAFC},
                    new int[]{0xFF090A0C, 0xFF121519, 0xFF0C0E11}),

            new Preset("candy", "幻彩", "多色渐变 · 最跳",
                    0xFFFF3B6B, 0xFF7A5AF8,
                    new int[]{0xFFFFF0F5, 0xFFF1ECFF, 0xFFF3FAFF},
                    new int[]{0xFF14090F, 0xFF120D26, 0xFF08131C}),
    };

    private Theme() {
    }

    /** 找不到就用第一个（抖音红），不抛异常。 */
    public static Preset byId(String id) {
        if (id != null) {
            for (Preset preset : PRESETS) {
                if (preset.id.equals(id)) {
                    return preset;
                }
            }
        }
        return PRESETS[0];
    }

    public static String[] ids() {
        String[] out = new String[PRESETS.length];
        for (int i = 0; i < PRESETS.length; i++) {
            out[i] = PRESETS[i].id;
        }
        return out;
    }

    /** 名字，面板摘要用。 */
    public static String nameOf(String id) {
        return byId(id).name;
    }

    /**
     * 磨砂玻璃用到的半透明卡片色。
     *
     * <p>卡片平常是纯色，只有「自选背景图」时才需要透出一点底色 ——
     * 深色给 60% 黑、浅色给 66% 白，保证图还能看见但字一定看得清。
     */
    public static int glassCard(boolean dark) {
        return dark ? 0x99141419 : 0xA8FFFFFF;
    }

    /** 把一个颜色调亮/调暗，给色块底、描边这类派生色用。 */
    public static int shift(int color, float amount) {
        int target = amount >= 0 ? 0xFFFFFFFF : 0xFF000000;
        return blend(color, target, Math.abs(amount));
    }

    /** 线性混色：ratio 是 target 的占比。 */
    public static int blend(int color, int target, float ratio) {
        float r = Math.max(0f, Math.min(1f, ratio));
        return Color.rgb(
                (int) (Color.red(color) * (1 - r) + Color.red(target) * r),
                (int) (Color.green(color) * (1 - r) + Color.green(target) * r),
                (int) (Color.blue(color) * (1 - r) + Color.blue(target) * r));
    }
}
