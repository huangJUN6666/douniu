package com.doudi.module.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 落在独立 JSON 文件里的配置存储。
 *
 * <h3>为什么不能再用宿主自己的 SharedPreferences</h3>
 * 以前的配置直接写抖音沙盒的 {@code shared_prefs/doudi_config.xml}（{@code Context#getSharedPreferences}）。
 * 抖音是**多进程**应用：每个进程各自把那份 xml 读进内存，形成一份独立副本。
 * 只要任何一个进程做一次 {@code edit().apply()}，它就会把**自己内存里的整份 map** 写回文件 ——
 * 别的进程刚写进去的键，在这一次全量覆盖里直接消失。
 *
 * <p>现场表现就是：面板上拨开关 → 当次会话一切正常（内存里已经是新值）→
 * 重启抖音 → 读回来的还是旧文件 → 「设置全恢复默认」。
 * 会话白名单（{@code doudi_sessions.json}）当初也是这个原因被迫改成独立文件的，
 * 只是主配置一直没跟着改。
 *
 * <h3>这里的做法</h3>
 * <ul>
 *   <li><b>单一数据源</b>：一个 JSON 文件，路径见 {@link #path()}（外部 media 目录优先，
 *       拿不到退回应用私有 files 目录）。</li>
 *   <li><b>先写 .tmp 再 rename</b>：断电/被杀不会留下半截文件；上一份好文件留作 {@code .bak}，
 *       解析失败时回滚。</li>
 *   <li><b>每次写都「重读 → 改一个键 → 原子替换」</b>：不拿本进程的内存副本兜底整份写，
 *       所以别的进程写进来的键不会被抹掉。</li>
 *   <li><b>写完立刻复核</b>：从磁盘读回来核对刚写的键，丢了就重试（最多 3 次），
 *       失败写进 logcat。</li>
 *   <li><b>读有缓存</b>：内存 map + 最多 400ms stat 一次的过期检查，热路径（每条消息都读开关）
 *       不会变成每条一次磁盘 IO。</li>
 * </ul>
 *
 * <p>对外仍然是 {@link SharedPreferences}，所以 {@code Config.prefs()} 的所有调用方
 * （面板、各 hook、{@code HostStore}）一行都不用改。
 */
public final class DurablePrefs implements SharedPreferences {

    private static final String TAG = "DouNiu.Config";

    /** 读路径多久允许 stat 一次文件（毫秒）。跨进程改动最多延后这么久被发现。 */
    private static final long STAT_INTERVAL_MS = 400L;

    /** 写失败后的重试次数。 */
    private static final int WRITE_RETRY = 3;

    /**
     * 进程内的写锁。
     *
     * <p>「重读 → 改键 → 原子替换」这三步必须整体串行：面板在主线程写、seen 落盘在
     * 后台线程写、金币状态在 hook 线程写，两两交错就会互相盖掉对方的键。
     * 跨进程没法加锁，那边靠「写完复核 + 重试」兜（见 {@link #verifyWritten}）。
     */
    private static final Object WRITE_LOCK = new Object();

    private final File file;
    private final File backup;
    private final LinkedHashMap<String, Object> values = new LinkedHashMap<>();
    private final CopyOnWriteArraySet<OnSharedPreferenceChangeListener> listeners =
            new CopyOnWriteArraySet<>();

    private long loadedMtime = -1L;
    private long loadedLength = -1L;
    private long lastStatAt;
    private volatile boolean loaded;

    /** 最近一次写入是否真的落到了磁盘（面板/诊断用它区分「内存生效」和「文件里已经有了」）。 */
    private volatile boolean lastWriteOk = true;

    public boolean lastWriteOk() {
        return lastWriteOk;
    }

    private DurablePrefs(File file) {
        this.file = file;
        this.backup = new File(file.getPath() + ".bak");
    }

    /**
     * 打开（或创建）配置文件。
     *
     * <p>目录按「外部 media → 应用私有 files」依次试写，第一个写得进去的胜出：
     * 外部目录方便用户在文件管理器里核对，也清缓存不会动；个别机型外置存储只读，
     * 那时自动退到私有目录，宁可看不见也不能存不住。
     *
     * @param host     宿主进程的 Context（抖音）
     * @param baseName 文件名主干，不含扩展名
     * @return 永远非 null；没有任何可写目录时抛异常，由调用方退回旧方案
     */
    public static DurablePrefs open(Context host, String baseName) {
        for (File dir : candidateDirs(host)) {
            try {
                if (dir == null) {
                    continue;
                }
                if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
                    continue;
                }
                if (!dir.isDirectory() || !writable(dir)) {
                    continue;
                }
                return new DurablePrefs(new File(dir, baseName + ".json"));
            } catch (Throwable ignored) {
            }
        }
        throw new IllegalStateException("没有可写的配置目录");
    }

    /** 候选目录：外部 media（和 doudi.log 同一个地方）优先，其次应用私有 files。 */
    private static File[] candidateDirs(Context host) {
        File external = null;
        try {
            File[] dirs = host.getExternalMediaDirs();
            if (dirs != null && dirs.length > 0) {
                external = dirs[0];
            }
        } catch (Throwable ignored) {
        }
        File internal = null;
        try {
            internal = host.getFilesDir();
        } catch (Throwable ignored) {
        }
        return new File[]{external, internal};
    }

    /** 真写一个探针文件再删掉：只读挂载 / 权限异常在这里就该暴露，而不是等到用户改设置时。 */
    private static boolean writable(File dir) {
        File probe = new File(dir, ".doudi_probe");
        try {
            try (FileOutputStream out = new FileOutputStream(probe, false)) {
                out.write('1');
                out.flush();
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                probe.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 配置文件绝对路径，面板「存储诊断」里显示用。 */
    public String path() {
        return file == null ? "（不可用）" : file.getAbsolutePath();
    }

    /** 文件是否已经存在（用于判断「首次启用，需要从旧配置迁移」）。 */
    public boolean exists() {
        try {
            return file != null && file.exists() && file.length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /* ------------------------------------------------------------ 首次初始化 */

    /**
     * 首次启用时把旧的配置塞进来（旧 doudi_config.xml、框架只读缓存里的值）。
     *
     * <p>只在文件不存在时生效：已经存在就以文件为准，绝不用旧值盖掉用户后来改的。
     */
    public void seed(Map<String, ?> from) {
        if (from == null || from.isEmpty() || exists()) {
            return;
        }
        LinkedHashMap<String, Object> puts = new LinkedHashMap<>();
        for (Map.Entry<String, ?> entry : from.entrySet()) {
            Object value = entry.getValue();
            if (value != null) {
                puts.put(entry.getKey(), value);
            }
        }
        if (puts.isEmpty()) {
            return;
        }
        write(puts, new LinkedHashSet<String>());
        Log.i(TAG, "配置首次迁移 " + puts.size() + " 项 → " + path());
    }

    /* ---------------------------------------------------------------- 读 */

    private void syncIfStale(boolean force) {
        if (file == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && loaded && now - lastStatAt < STAT_INTERVAL_MS) {
            return;
        }
        lastStatAt = now;
        long mtime = file.lastModified();
        long length = file.length();
        if (loaded && mtime == loadedMtime && length == loadedLength) {
            return;
        }
        reload();
    }

    private synchronized void reload() {
        LinkedHashMap<String, Object> fresh = parse(file);
        if (fresh == null) {
            // 主文件坏了：退回上一份好文件。两份都坏就保留内存，至少本次会话还能用。
            fresh = parse(backup);
            if (fresh != null) {
                Log.w(TAG, "配置主文件解析失败，已回滚到 .bak");
                persist(fresh, false);
            }
        }
        if (fresh == null) {
            Log.w(TAG, "配置读取失败，沿用内存副本 " + path());
            loaded = true;
            loadedMtime = file.lastModified();
            loadedLength = file.length();
            return;
        }
        values.clear();
        values.putAll(fresh);
        loaded = true;
        loadedMtime = file.lastModified();
        loadedLength = file.length();
    }

    private static LinkedHashMap<String, Object> parse(File f) {
        if (f == null || !f.exists() || f.length() == 0) {
            return null;
        }
        try {
            String raw = readAll(f);
            if (raw == null || raw.trim().isEmpty()) {
                return null;
            }
            JSONObject json = new JSONObject(raw);
            LinkedHashMap<String, Object> out = new LinkedHashMap<>();
            java.util.Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = json.opt(key);
                if (value == null || value == JSONObject.NULL) {
                    continue;
                }
                if (value instanceof JSONArray) {
                    out.put(key, toSet((JSONArray) value));
                } else {
                    out.put(key, value);
                }
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readAll(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            String raw = new String(bos.toByteArray(), "UTF-8");
            if (raw.length() > 0 && raw.charAt(0) == '\uFEFF') {
                raw = raw.substring(1);
            }
            return raw;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Set<String> toSet(JSONArray array) {
        Set<String> set = new LinkedHashSet<>();
        if (array == null) {
            return set;
        }
        for (int i = 0; i < array.length(); i++) {
            String item = array.optString(i, "");
            if (!item.isEmpty()) {
                set.add(item);
            }
        }
        return set;
    }

    /* ---------------------------------------------------------------- 写 */

    /**
     * 真正的落盘：重读磁盘 → 应用本次改动 → 原子替换 → 复核。
     *
     * <p>重读是**必需**的，正是它挡住了旧方案里的整份覆盖：
     * 别的进程刚写进去的键在这份 base 里是存在的，不会被我们这次写抹掉。
     */
    private boolean write(Map<String, Object> puts, Set<String> removes) {
        return write(puts, removes, true);
    }

    private boolean write(Map<String, Object> puts, Set<String> removes, boolean verify) {
        if (file == null) {
            return false;
        }
        synchronized (WRITE_LOCK) {
            return writeLocked(puts, removes, verify);
        }
    }

    private boolean writeLocked(Map<String, Object> puts, Set<String> removes, boolean verify) {
        for (int attempt = 0; attempt < WRITE_RETRY; attempt++) {
            LinkedHashMap<String, Object> base = parse(file);
            if (base == null) {
                // 文件还不存在（首次写）或者坏了：以内存为准起一份
                base = new LinkedHashMap<>(values);
            }
            if (removes != null) {
                base.keySet().removeAll(removes);
            }
            if (puts != null) {
                for (Map.Entry<String, Object> entry : puts.entrySet()) {
                    Object value = entry.getValue();
                    if (value == null) {
                        base.remove(entry.getKey());
                    } else {
                        base.put(entry.getKey(), value);
                    }
                }
            }
            if (!persist(base, true)) {
                continue;
            }
            synchronized (this) {
                values.clear();
                values.putAll(base);
                loaded = true;
                loadedMtime = file.lastModified();
                loadedLength = file.length();
                lastStatAt = System.currentTimeMillis();
            }
            if (!verify) {
                lastWriteOk = true;
                notifyChanged(puts, removes);
                return true;
            }
            if (verifyWritten(puts, removes)) {
                lastWriteOk = true;
                notifyChanged(puts, removes);
                return true;
            }
            Log.w(TAG, "配置写入后被覆盖，重试第 " + (attempt + 1) + " 次 → " + path());
        }
        Log.e(TAG, "配置写入失败（已重试 " + WRITE_RETRY + " 次）→ " + path());
        lastWriteOk = false;
        // 内存里至少保持新值，本次会话还能用；下次重启再看文件
        synchronized (this) {
            if (puts != null) {
                values.putAll(puts);
            }
            if (removes != null) {
                values.keySet().removeAll(removes);
            }
        }
        notifyChanged(puts, removes);
        return false;
    }

    /** 从磁盘读回来，确认刚写的这些键还在、值还对。 */
    private boolean verifyWritten(Map<String, Object> puts, Set<String> removes) {
        LinkedHashMap<String, Object> now = parse(file);
        if (now == null) {
            return false;
        }
        if (puts != null) {
            for (Map.Entry<String, Object> entry : puts.entrySet()) {
                if (!sameValue(now.get(entry.getKey()), entry.getValue())) {
                    return false;
                }
            }
        }
        if (removes != null) {
            for (String key : removes) {
                if (now.containsKey(key)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean sameValue(Object a, Object b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a instanceof Set && b instanceof Set) {
            return a.equals(b);
        }
        if (a instanceof Number && b instanceof Number) {
            return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        }
        return a.equals(b);
    }

    /** 落地：先把上一份好文件复制成 .bak，再写 .tmp、fsync、rename 覆盖。 */
    private synchronized boolean persist(LinkedHashMap<String, Object> map, boolean keepBackup) {
        JSONObject json = new JSONObject();
        try {
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                Object value = entry.getValue();
                if (value == null) {
                    continue;
                }
                if (value instanceof Set) {
                    JSONArray array = new JSONArray();
                    for (Object item : (Set<?>) value) {
                        if (item != null) {
                            array.put(String.valueOf(item));
                        }
                    }
                    json.put(entry.getKey(), array);
                } else if (value instanceof Boolean || value instanceof Number
                        || value instanceof String) {
                    json.put(entry.getKey(), value);
                } else {
                    json.put(entry.getKey(), String.valueOf(value));
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "配置序列化失败", t);
            return false;
        }
        byte[] data;
        try {
            data = json.toString().getBytes("UTF-8");
        } catch (Throwable t) {
            return false;
        }
        File tmp = new File(file.getPath() + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp, false);
            out.write(data);
            out.flush();
            try {
                out.getFD().sync();
            } catch (Throwable ignored) {
            }
            out.close();
            out = null;
            if (keepBackup && file.exists() && file.length() > 0) {
                copyFile(file, backup);
            }
            if (!tmp.renameTo(file)) {
                // 个别机型 rename 到已存在文件会失败，退化成直接覆盖
                FileOutputStream direct = new FileOutputStream(file, false);
                direct.write(data);
                direct.flush();
                try {
                    direct.getFD().sync();
                } catch (Throwable ignored) {
                }
                direct.close();
                tmp.delete();
            }
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "配置写盘失败 " + path(), t);
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    private static void copyFile(File from, File to) {
        try (FileInputStream in = new FileInputStream(from)) {
            try (FileOutputStream out = new FileOutputStream(to, false)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                out.flush();
                try {
                    out.getFD().sync();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void notifyChanged(Map<String, Object> puts, Set<String> removes) {
        if (listeners.isEmpty()) {
            return;
        }
        Set<String> keys = new LinkedHashSet<>();
        if (puts != null) {
            keys.addAll(puts.keySet());
        }
        if (removes != null) {
            keys.addAll(removes);
        }
        if (keys.isEmpty()) {
            return;
        }
        final Set<String> changed = keys;
        Runnable dispatch = () -> {
            for (String key : changed) {
                for (OnSharedPreferenceChangeListener listener : listeners) {
                    try {
                        listener.onSharedPreferenceChanged(this, key);
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch.run();
        } else {
            try {
                new Handler(Looper.getMainLooper()).post(dispatch);
            } catch (Throwable t) {
                dispatch.run();
            }
        }
    }

    /* ------------------------------------------------------- SharedPreferences */

    @Override
    public Map<String, ?> getAll() {
        syncIfStale(false);
        synchronized (this) {
            return new LinkedHashMap<>(values);
        }
    }

    @Override
    public String getString(String key, String defValue) {
        Object value = get(key);
        if (value == null) {
            return defValue;
        }
        return value instanceof String ? (String) value : String.valueOf(value);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Set<String> getStringSet(String key, Set<String> defValues) {
        Object value = get(key);
        if (value instanceof Set) {
            return new LinkedHashSet<>((Set<String>) value);
        }
        if (value instanceof String) {
            Set<String> set = new LinkedHashSet<>();
            set.add((String) value);
            return set;
        }
        return defValues;
    }

    @Override
    public int getInt(String key, int defValue) {
        Object value = get(key);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? 1 : 0;
        }
        if (value instanceof String) {
            try {
                return (int) Double.parseDouble((String) value);
            } catch (Throwable ignored) {
            }
        }
        return defValue;
    }

    @Override
    public long getLong(String key, long defValue) {
        Object value = get(key);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return (long) Double.parseDouble((String) value);
            } catch (Throwable ignored) {
            }
        }
        return defValue;
    }

    @Override
    public float getFloat(String key, float defValue) {
        Object value = get(key);
        if (value instanceof Number) {
            return ((Number) value).floatValue();
        }
        if (value instanceof String) {
            try {
                return Float.parseFloat((String) value);
            } catch (Throwable ignored) {
            }
        }
        return defValue;
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        Object value = get(key);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue() != 0;
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            return "true".equalsIgnoreCase(text) || "1".equals(text);
        }
        return defValue;
    }

    @Override
    public boolean contains(String key) {
        syncIfStale(false);
        synchronized (this) {
            return values.containsKey(key);
        }
    }

    private Object get(String key) {
        syncIfStale(false);
        synchronized (this) {
            return key == null ? null : values.get(key);
        }
    }

    @Override
    public Editor edit() {
        return new EditorImpl();
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
        if (l != null) {
            listeners.add(l);
        }
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
        if (l != null) {
            listeners.remove(l);
        }
    }

    /** 编辑器：攒完一次性原子写；apply 与 commit 都是同步落盘（配置很小，宁可慢几毫秒也不能丢）。 */
    private final class EditorImpl implements Editor {

        private final LinkedHashMap<String, Object> puts = new LinkedHashMap<>();
        private final LinkedHashSet<String> removes = new LinkedHashSet<>();
        private boolean clear;

        @Override
        public Editor putString(String key, String value) {
            return put(key, value);
        }

        @Override
        public Editor putStringSet(String key, Set<String> value) {
            return put(key, value == null ? null : new LinkedHashSet<>(value));
        }

        @Override
        public Editor putInt(String key, int value) {
            return put(key, value);
        }

        @Override
        public Editor putLong(String key, long value) {
            return put(key, value);
        }

        @Override
        public Editor putFloat(String key, float value) {
            return put(key, value);
        }

        @Override
        public Editor putBoolean(String key, boolean value) {
            return put(key, value);
        }

        private Editor put(String key, Object value) {
            if (key == null) {
                return this;
            }
            puts.put(key, value);
            removes.remove(key);
            return this;
        }

        @Override
        public Editor remove(String key) {
            if (key != null) {
                puts.remove(key);
                removes.add(key);
            }
            return this;
        }

        @Override
        public Editor clear() {
            clear = true;
            return this;
        }

        @Override
        public boolean commit() {
            return flush();
        }

        @Override
        public void apply() {
            flush();
        }

        private boolean flush() {
            LinkedHashMap<String, Object> pending = new LinkedHashMap<>(puts);
            LinkedHashSet<String> dropped = new LinkedHashSet<>(removes);
            if (clear) {
                synchronized (DurablePrefs.this) {
                    for (String key : values.keySet()) {
                        if (!pending.containsKey(key)) {
                            dropped.add(key);
                        }
                    }
                }
            }
            return write(pending, dropped);
        }
    }
}
