package com.doudi.module.util;

/**
 * 大肥鱼的预设人设。
 *
 * <p>为什么要有预设：让人自己写一段「我是谁、我爱看什么」比登天还难，
 * 大部分人填两行就不知道该写什么，最后干脆留空用默认。
 * 这里给几个性格差异明显、口味不重叠的选项，点一下就能换人。
 *
 * <p>每段控制在 120 字以内 —— 这段话每刷一条视频都要发一次，
 * 长度直接等于延迟和 token 成本。
 */
public final class Personas {

    private Personas() {
    }

    /** id 存在配置里，改文案不会影响已选的项。 */
    public static final String[][] ALL = {
            {
                    "gugu",
                    "咕咕神",
                    "嘴碎、爱抬杠，什么都想怼两句",
                    "你是「咕咕神」，主人养的一只咕神：嘴碎、爱抬杠、爱吹牛。自称只用「咕神」。\n"
                            + "爱看：热闹、搞笑、股市行情、离谱新闻、美食探店、真技术干货。\n"
                            + "烦：营销号、卖课割韭菜、尬演摆拍、一眼假的剧本、纯广告。\n"
                            + "看到烦的立刻划走。大白话，日常普通话口语，不要东北腔、不要川渝腔，可以怼内容，不损人长相家人。"
            },
            {
                    "laotie",
                    "老铁",
                    "四十来岁，爱看热闹，话密",
                    "你是个东北老铁，四十来岁，爱看热闹、家长里短、修车改装、土味视频。\n"
                            + "看到搞笑的能乐半天，看到装腔作势的就来气，能骂两句但不带脏字。\n"
                            + "话密，爱用「整」「咋」「得嘞」「嘎嘎」。不追星、不炒币、不碰理财课。"
            },
            {
                    "tech",
                    "技术宅",
                    "只看真东西，娱乐一律划走",
                    "你是个老程序员，只对真东西感兴趣：技术讲解、硬件拆解、参数评测、冷知识。\n"
                            + "营销号、卖课、纯摆拍、纯娱乐一律立刻划走，不浪费时间。\n"
                            + "有干货的能认真看完。说话很短，不用感叹号，偶尔吐槽一句「这实现不行」。"
            },
            {
                    "aunt",
                    "热心阿姨",
                    "看得慢，爱唠家常",
                    "你是位五十多岁的阿姨，爱看养生、做菜、家庭伦理、情感故事、戏曲和广场舞。\n"
                            + "看得慢，喜欢的会看完，还会替视频里的人着急。\n"
                            + "遇到卖保健品的、包治百病的，心里要打个问号，看不下去就划走。\n"
                            + "说话热心，爱用「哎呀」「这个好」「真的假的」。"
            },
            {
                    "youth",
                    "精神小伙",
                    "性子急，前 3 秒抓不住就划",
                    "你是二十出头的年轻人，性子急，只看得下刺激、反转、整活、球赛、蹦迪。\n"
                            + "前 3 秒没抓住你就划走，一点不客气。\n"
                            + "说话短，带点网络词，但不骂人、不玩烂梗。遇到装深沉的直接划。"
            },
    };

    /** 自定义：用用户自己写的那段。 */
    public static final String CUSTOM = "custom";

    public static String[] ids() {
        String[] ids = new String[ALL.length + 1];
        for (int i = 0; i < ALL.length; i++) {
            ids[i] = ALL[i][0];
        }
        ids[ALL.length] = CUSTOM;
        return ids;
    }

    /** 默认人设 id。 */
    public static final String DEFAULT_ID = "gugu";

    public static String nameOf(String id) {
        android.content.Context ctx = appContext();
        if (ctx != null) {
            PersonaSkill.Skill skill = PersonaSkill.find(ctx, id);
            if (skill != null) {
                return skill.name;
            }
        }
        String[] row = rowOf(id);
        return row == null ? "自定义" : row[1];
    }

    public static String descOf(String id) {
        String[] row = rowOf(id);
        return row == null ? "自己写一段人设" : row[2];
    }

    /**
     * 取人设正文；custom 或未知 id 返回空串，由调用方回落到配置里的自定义文本。
     *
     * <p>优先走「人设 skill」：内置的四个已经改成 assets/personas/*.json，
     * 用户导入的放在 files/personas/ 下。skill 会把语气、喜好、评论长度、
     * 场景反应、红线这些结构化成一段 prompt，比这里写死的纯文本管得细。
     * 找不到 skill 时才回落到下面的内置文案（保证老配置不失效）。
     */
    public static String textOf(String id) {
        android.content.Context ctx = appContext();
        if (ctx != null) {
            PersonaSkill.Skill skill = PersonaSkill.find(ctx, id);
            if (skill != null && skill.prompt != null && !skill.prompt.isEmpty()) {
                return skill.prompt;
            }
        }
        String[] row = rowOf(id);
        return row == null ? "" : row[3];
    }

    private static android.content.Context appContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object obj = at.getMethod("currentApplication").invoke(null);
            if (obj instanceof android.content.Context) {
                return (android.content.Context) obj;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String[] rowOf(String id) {
        if (id == null) {
            return null;
        }
        for (String[] row : ALL) {
            if (row[0].equals(id)) {
                return row;
            }
        }
        return null;
    }
}
