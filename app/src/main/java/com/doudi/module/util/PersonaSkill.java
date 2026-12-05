package com.doudi.module.util;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 人设 skill：把「人设」从一段随手写的文字，变成有结构、可导入的脚本。
 *
 * <p>为什么不再用纯文字：纯文字只描述「我是谁」，管不住「看到什么该划走、
 * 评论多长、能不能带表情、哪些话不能说」。这些规则靠模型自己悟，结果就是
 * 每条评论都一个味儿，或者偶尔冒出一句不合适的。
 *
 * <p>skill 格式（JSON，一个文件就是一个 skill）：
 * <pre>
 * {
 *   "id": "gugu", "name": "咕咕神", "desc": "一句话介绍", "version": 1,
 *   "style": {"tone": "...", "sentence": "...", "catchphrase": ["..."], "emoji": false},
 *   "like": ["..."], "dislike": ["..."],
 *   "comment": {"maxLen": 16, "askQuestion": 0.2, "mustBeAboutVideo": true},
 *   "scenes": [{"when": "搞笑", "do": "乐两句"}],
 *   "rules": ["不带脏字"]
 * }
 * </pre>
 *
 * <p>存放位置：内置的在 assets/personas/，用户导入的在 files/personas/。
 * 导入只接受 .json，同名会覆盖（视为升级）。
 */
public final class PersonaSkill {

    /** 一个解析好的人设。 */
    public static final class Skill {
        public final String id;
        public final String name;
        public final String desc;
        /** 组装好的 prompt，直接给人设用。 */
        public final String prompt;
        public final boolean builtin;
        /** 版本号：内置升级后用得到（见 all() 里的覆盖规则）。 */
        public final int version;

        Skill(String id, String name, String desc, String prompt, boolean builtin,
              int version) {
            this.id = id;
            this.name = name;
            this.desc = desc;
            this.prompt = prompt;
            this.builtin = builtin;
            this.version = version;
        }
    }

    private PersonaSkill() {
    }

    /** 人设数量上限：内置的也算在里面，满了就不能再 AI 生成或导入。 */
    public static final int MAX_PERSONAS = 10;

    /** 删掉的内置人设记在这个 key 里（逗号分隔的 id）。 */
    private static final String KEY_HIDDEN = "persona_hidden";

    /** 已经删掉的内置人设 id。 */
    public static java.util.Set<String> hidden(Context ctx) {
        java.util.Set<String> set = new java.util.LinkedHashSet<>();
        String raw = com.doudi.module.Config.text(KEY_HIDDEN, "");
        if (raw.isEmpty()) {
            return set;
        }
        for (String item : raw.split(",")) {
            String id = item.trim();
            if (!id.isEmpty()) {
                set.add(id);
            }
        }
        return set;
    }

    /** 还能不能再加一个。 */
    public static boolean canAdd(Context ctx) {
        return all(ctx).size() < MAX_PERSONAS;
    }

    /**
     * 删掉一个人设。
     *
     * <p>内置的没法从 APK 里删文件，只能记进隐藏列表；导入 / AI 写的是真删文件。
     * 内置的删掉后可以把 app 数据清掉恢复，也可以在面板里重新导一个同 id 的覆盖回来。
     */
    public static void remove(Context ctx, String id) {
        if (ctx == null || id == null || id.isEmpty()) {
            return;
        }
        boolean builtin = false;
        for (Skill skill : all(ctx)) {
            if (skill.id.equals(id)) {
                builtin = skill.builtin;
                break;
            }
        }
        for (File file : importedFiles(ctx)) {
            if (file.getName().equalsIgnoreCase(id + ".json")) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
        if (builtin) {
            java.util.Set<String> set = hidden(ctx);
            set.add(id);
            StringBuilder sb = new StringBuilder();
            for (String item : set) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(item);
            }
            com.doudi.module.Config.putStringFor(KEY_HIDDEN, sb.toString());
        }
        // 删掉的人设不能再留在缓存里，否则面板显示没了、实际还在用
        invalidate();
    }

    /** 内置 + 已导入，同 id 时导入的覆盖内置。 */
    public static List<Skill> all(Context ctx) {
        List<Skill> list = new ArrayList<>();
        if (ctx == null) {
            return list;
        }
        for (String name : assetsOf(ctx)) {
            Skill skill = loadAsset(ctx, name);
            if (skill != null) {
                list.add(skill);
            }
        }
        if (list.isEmpty()) {
            // 面板代码跑在抖音进程里，ctx.getAssets() 拿到的是宿主自己的 assets，
            // 模块 APK 里的 personas/ 读不到 —— 内置人设会整个消失，所以走常量兜底。
            for (String json : BuiltinPersonas.JSON) {
                Skill skill = parse(json, true);
                if (skill != null) {
                    list.add(skill);
                }
            }
        }
        for (File file : importedFiles(ctx)) {
            Skill skill = loadFile(file);
            if (skill == null) {
                continue;
            }
            for (int i = 0; i < list.size(); i++) {
                Skill old = list.get(i);
                if (old.id.equals(skill.id)) {
                    // 导入的是旧版就别盖掉内置的新版：
                    // 内置人设升级后，用户手机里那份很早以前导入的同名文件
                    // 会一直把新版顶掉 —— 面板显示的还是新的，说话还是旧的。
                    // 用户重新导入一次（版本更高）才会真正替换。
                    if (skill.version < old.version) {
                        break;
                    }
                    list.remove(i);
                    list.add(skill);
                    break;
                }
            }
            boolean present = false;
            for (Skill item : list) {
                if (item.id.equals(skill.id)) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                list.add(skill);
            }
        }
        // 删掉的不再出现
        java.util.Set<String> gone = hidden(ctx);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (gone.contains(list.get(i).id)) {
                list.remove(i);
            }
        }
        // 面板里的固定顺序：咕咕神 → 可爱 → 火爆 → 温柔，其余按内置文件名顺序跟在后面
        java.util.Collections.sort(list, (a, b) -> Integer.compare(orderOf(a.id), orderOf(b.id)));
        return list;
    }

    /** 这几个是面板上要排在最前面的，顺序就是数组顺序。 */
    private static final String[] PINNED = {"gugu", "cute", "fierce", "gentle"};

    private static int orderOf(String id) {
        for (int i = 0; i < PINNED.length; i++) {
            if (PINNED[i].equals(id)) {
                return i;
            }
        }
        return PINNED.length;
    }

    public static Skill find(Context ctx, String id) {
        if (id == null) {
            return null;
        }
        for (Skill skill : all(ctx)) {
            if (skill.id.equals(id)) {
                return skill;
            }
        }
        return null;
    }

    /**
     * 人设正文（带缓存）。
     *
     * <p>为什么单开一个入口：{@code Config.fatFishPersona()} 每条视频、每条群消息
     * 都会问一次，而 {@link #all} 要读 assets、扫目录、解 JSON —— 每条都做一遍
     * 等于把主线程按在地上摩擦。这里按 id 缓存，导入/删除时清掉。
     */
    public static String promptOf(Context ctx, String id) {
        if (ctx == null || id == null || id.isEmpty()) {
            return "";
        }
        String cached = PROMPT_CACHE.get(id);
        if (cached != null) {
            return cached;
        }
        Skill skill = find(ctx, id);
        String prompt = skill == null || skill.prompt == null ? "" : skill.prompt;
        PROMPT_CACHE.put(id, prompt);
        return prompt;
    }

    private static final java.util.Map<String, String> PROMPT_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 导入/删除人设后必须清空，否则换了人设还在用旧的一份。 */
    public static void invalidate() {
        PROMPT_CACHE.clear();
    }

    /** 导入一个 .json skill，返回它的名字；失败返回 null。 */
    public static String importFrom(Context ctx, Uri uri) {
        if (ctx == null || uri == null) {
            return null;
        }
        try {
            InputStream in = ctx.getContentResolver().openInputStream(uri);
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = in.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }
            in.close();
            String json = buffer.toString("UTF-8");
            Skill skill = parse(json, false);
            if (skill == null) {
                return null;
            }
            File dir = importDir(ctx);
            if (dir == null) {
                return null;
            }
            if (!dir.exists() && !dir.mkdirs()) {
                return null;
            }
            OutputStream out = new FileOutputStream(new File(dir, skill.id + ".json"));
            out.write(json.getBytes("UTF-8"));
            out.close();
            // 同名升级：不清缓存的话，新导入的人设永远不生效
            invalidate();
            return skill.name;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 解析 ----------------

    private static Skill loadAsset(Context ctx, String name) {
        try {
            InputStream in = ctx.getAssets().open("personas/" + name);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = in.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }
            in.close();
            return parse(buffer.toString("UTF-8"), true);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Skill loadFile(File file) {
        try {
            byte[] data = new byte[(int) file.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n <= 0) {
                    break;
                }
                off += n;
            }
            in.close();
            return parse(new String(data, "UTF-8"), false);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Skill parse(String json, boolean builtin) {
        try {
            JSONObject root = new JSONObject(json);
            String id = root.optString("id", "").trim();
            String name = root.optString("name", "").trim();
            if (id.isEmpty() || name.isEmpty()) {
                return null;
            }
            String desc = root.optString("desc", "");
            return new Skill(id, name, desc, buildPrompt(root), builtin,
                    root.optInt("version", 1));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 把结构化字段拼成一段自然语言 prompt（控制在 300 字内，太多会拖慢每条请求）。 */
    private static String buildPrompt(JSONObject root) {
        StringBuilder sb = new StringBuilder();
        String name = root.optString("name", "你");
        sb.append("你是「").append(name).append("」。");

        JSONObject style = root.optJSONObject("style");
        if (style != null) {
            String tone = style.optString("tone", "");
            String sentence = style.optString("sentence", "");
            if (!tone.isEmpty()) {
                sb.append("语气：").append(tone).append("。");
            }
            if (!sentence.isEmpty()) {
                sb.append("句子：").append(sentence).append("。");
            }
            JSONArray phrases = style.optJSONArray("catchphrase");
            if (phrases != null && phrases.length() > 0) {
                sb.append("口头禅：").append(join(phrases, "、")).append("。");
            }
            sb.append(style.optBoolean("emoji", false) ? "可以用表情。" : "不用表情。");
        }

        // 群聊场景的硬约束（条数、字数）。没有这一段，模型会把
        // 「最多 3 条」的原话搬到群里，一条消息接成三连发。
        JSONObject group = root.optJSONObject("group");
        if (group != null) {
            int lines = group.optInt("maxLines", 1);
            int minLen = group.optInt("minLen", 0);
            int maxLen = group.optInt("maxLen", 30);
            sb.append("群聊里：只回 ").append(lines).append(" 条");
            if (minLen > 0) {
                sb.append("，").append(minLen).append("~").append(maxLen).append(" 字");
            } else {
                sb.append("，不超过 ").append(maxLen).append(" 字");
            }
            String at = group.optString("whenAt", "");
            if (!at.isEmpty()) {
                sb.append("；").append(at);
            }
            String quiet = group.optString("whenNotSure", "");
            if (!quiet.isEmpty()) {
                sb.append("；").append(quiet);
            }
            sb.append("。");
        }

        JSONArray like = root.optJSONArray("like");
        if (like != null && like.length() > 0) {
            sb.append("爱看：").append(join(like, "、")).append("。");
        }
        JSONArray dislike = root.optJSONArray("dislike");
        if (dislike != null && dislike.length() > 0) {
            sb.append("烦：").append(join(dislike, "、")).append("，看到立刻划走。");
        }

        JSONObject comment = root.optJSONObject("comment");
        if (comment != null) {
            int maxLen = comment.optInt("maxLen", 16);
            sb.append("评论不超过 ").append(maxLen).append(" 字");
            double ask = comment.optDouble("askQuestion", 0.0);
            if (ask > 0) {
                sb.append("，偶尔用问句（约 ").append(Math.round(ask * 100)).append("%）");
            }
            if (comment.optBoolean("mustBeAboutVideo", true)) {
                sb.append("，必须针对视频内容说，不能空泛");
            }
            sb.append("。");
        }

        JSONArray scenes = root.optJSONArray("scenes");
        if (scenes != null && scenes.length() > 0) {
            sb.append("场景反应：");
            for (int i = 0; i < scenes.length(); i++) {
                JSONObject scene = scenes.optJSONObject(i);
                if (scene == null) {
                    continue;
                }
                if (i > 0) {
                    sb.append("；");
                }
                sb.append(scene.optString("when", "")).append("→")
                        .append(scene.optString("do", ""));
            }
            sb.append("。");
        }

        JSONArray avoid = root.optJSONArray("avoid");
        if (avoid != null && avoid.length() > 0) {
            sb.append("绝不做：").append(join(avoid, "；")).append("。");
        }

        JSONArray rules = root.optJSONArray("rules");
        if (rules != null && rules.length() > 0) {
            sb.append("红线：").append(join(rules, "；")).append("。");
        }
        return sb.toString();
    }

    private static String join(JSONArray array, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < array.length(); i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(array.optString(i, ""));
        }
        return sb.toString();
    }

    // ---------------- 目录 ----------------

    private static String[] assetsOf(Context ctx) {
        try {
            String[] names = ctx.getAssets().list("personas");
            return names == null ? new String[0] : names;
        } catch (Throwable t) {
            return new String[0];
        }
    }

    private static File[] importedFiles(Context ctx) {
        java.util.List<File> files = new java.util.ArrayList<>();
        // 读的时候两个目录都看：早期版本写的是内部 files/personas，现在是外部 files/personas，
        // 老文件不能因为换了目录就消失。
        File[] dirs = new File[]{importDir(ctx), new File(ctx.getFilesDir(), "personas")};
        for (File dir : dirs) {
            if (dir == null || !dir.exists()) {
                continue;
            }
            File[] list = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".json"));
            if (list == null) {
                continue;
            }
            for (File file : list) {
                boolean seen = false;
                for (File known : files) {
                    if (known.getAbsolutePath().equals(file.getAbsolutePath())) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    files.add(file);
                }
            }
        }
        return files.toArray(new File[0]);
    }

    /** 导入 / AI 生成的人设写这里，保证和 {@link #importedFiles} 读的是同一个目录。 */
    public static File storeDir(Context ctx) {
        File dir = importDir(ctx);
        if (dir == null) {
            return null;
        }
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        return dir;
    }

    private static File importDir(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) {
            base = ctx.getFilesDir();
        }
        return base == null ? null : new File(base, "personas");
    }
}
