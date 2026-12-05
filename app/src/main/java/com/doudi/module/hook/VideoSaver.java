package com.doudi.module.hook;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import com.doudi.module.util.Logs;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 保存当前播放的视频 / 图集 / 实况照片到相册，自动去掉水印。
 *
 * <h3>取地址为什么这么绕</h3>
 * 作品模型里 {@code video.playAddr} 不是字符串，而是一个 UrlModel 对象：
 * <pre>
 *   UrlModel { uri, urlList=[https://...], width, height, dataSize }
 * </pre>
 * 早期版本直接把这些字段当 CharSequence 读，结果一个地址都取不到 ——
 * 表现就是「点了没反应、日志也只有一行」。现在统一走
 * {@link #collectUrls}：字符串、集合、数组、Map、UrlModel 一律递归拆到字符串为止。
 *
 * <h3>无水印的三条路</h3>
 * <ol>
 *   <li><b>换路径段</b>：{@code /playwm/} → {@code /play/}，并把 {@code watermark=1} 改 0。
 *       老接口（{@code /aweme/v1/playwm/}）走这条。</li>
 *   <li><b>用播放地址</b>：信息流里播放器拿到的 playAddr 本身就是无水印流，
 *       作者关没关下载都不影响，这条命中率最高。</li>
 *   <li><b>重新签发</b>：从 {@code playAddr.uri} / {@code video.vid} 取 video_id，
 *       拼 {@code /aweme/v1/play/?video_id=…&ratio=1080p&watermark=0} 再下一份。
 *       抖音 CDN 直链全带水印时才用这条（参考 douyin-downloader 的做法）。</li>
 * </ol>
 *
 * <h3>为什么先开连接再插 MediaStore</h3>
 * 相册里那条记录要写文件名和 MIME，而图集里给的是 webp、实况是 heic、视频有 mp4/mov，
 * 事先猜容易被拒或者存成打不开的 .jpg。现在先连上、读 Content-Type，再决定扩展名。
 */
public final class VideoSaver {

    /** 抖音 CDN 对 UA 有基本校验，用桌面版会被拒。 */
    private static final String UA = "Mozilla/5.0 (Linux; Android 13; SM-G991B) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    /** 视作「下坏了」的下限：真实的 mp4 / 图片都远大于这个值。 */
    private static final long MIN_VIDEO_BYTES = 32 * 1024L;
    private static final long MIN_IMAGE_BYTES = 1024L;

    /** 一次保存里最多打几条「地址不可用」，避免 6 个候选刷满日志。 */
    private static final int MAX_URL_LOG = 6;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 正在保存：连点四下会同时开四条下载线程，还互相抢同名文件。 */
    private static volatile boolean saving;

    /** 最近一次认出来的作品。面板/翻页器偶尔会短暂拿不到，用它兜一下。 */
    private static volatile Object lastAweme;
    private static volatile long lastAwemeAt;

    /**
     * 分享面板当次的作品。
     *
     * <p>面板打开时抖音会把条目和 Aweme 绑一遍，那一份比从信息流里找更准：
     * 用户在搜索结果里看半屏视频时，翻页器压根不在页面上。
     * 只给「点分享面板里的保存」用，面板关掉就清 —— 否则会存到上一条视频。
     */
    private static volatile Object shareAweme;
    private static volatile long shareAwemeAt;

    private static int urlLogCount;

    /** 成员查找缓存：类名#字段名 → Field / Method / NONE。反射很贵，热路径不能每次都找。 */
    private static final Map<String, Object> MEMBERS = new ConcurrentHashMap<>();
    private static final Object NONE = new Object();

    private VideoSaver() {
    }

    // ==================================================================
    // 入口
    // ==================================================================

    /** 视频页按钮 / 面板里的入口。 */
    public static void saveCurrent(Context context) {
        Activity activity = findActivity(context);
        if (activity == null) {
            Logs.add("无水印保存：找不到当前页面（context 不挂在 Activity 上）");
            toast("找不到当前页面，先回到抖音播放页再试");
            return;
        }
        Object aweme = resolveAweme(activity, false);
        if (aweme == null) {
            // 只在日志里说，不弹 toast：设置页里点一下开关也会走到这里，
            // 弹「没认出作品」会让人以为点坏了。真正存不下来时后面还有相册提示。
            Logs.add("无水印保存：认不出当前作品（面板/翻页器/视图标签都没拿到）");
            return;
        }
        saveAweme(activity, aweme);
    }

    /** 远程指令用：不等界面，直接在当前页存一次。 */
    public static void triggerSave() {
        Activity activity = BalanceMask.currentActivity();
        if (activity == null) {
            Logs.add("无水印保存：远程触发失败，没有当前页面");
            return;
        }
        Object aweme = resolveAweme(activity, false);
        if (aweme == null) {
            Logs.add("无水印保存：远程触发失败，认不出当前作品");
            return;
        }
        saveAweme(activity, aweme);
    }

    /**
     * 分享面板里的「保存本地」被点了（不管是灰的还是亮的）。
     *
     * <p>这条链优先用面板刚绑过的那个 Aweme：面板是用户手动打开的，
     * 那一份一定就是他现在看着的作品，比再回信息流里猜一遍可靠。
     *
     * @return true 表示已经开始保存；false 表示这次没接住（调用方应当放行原逻辑）
     */
    public static boolean saveFromShare(Context context) {
        Activity activity = findActivity(context);
        if (activity == null) {
            Logs.add("无水印保存：分享面板里拿不到当前页面");
            return false;
        }
        SaveHint.busy("正在无水印保存…");
        Object aweme = pickWithMedia(activity);
        if (aweme == null) {
            Logs.add("无水印保存：所有来源都取不到地址，交回抖音自己处理");
            SaveHint.fail("这条取不到地址，划到下一条再点");
            return false;
        }
        saveAweme(activity, aweme);
        return true;
    }

    /**
     * 在几个来源里挑「真的带地址」的那一个。
     *
     * <p>为什么不能只认一个：分享面板拿到的 Aweme 有时是精简版（只有 id 和文案），
     * 信息流那份又可能是预加载的空壳。逐个试，第一个能取到播放地址的才算数。
     */
    private static Object pickWithMedia(Activity activity) {
        List<Object> candidates = new ArrayList<Object>();
        if (fresh(shareAweme, shareAwemeAt, 180_000L) && !contains(candidates, shareAweme)) {
            candidates.add(shareAweme);
        }
        Object feed = null;
        try {
            feed = FeedFilter.currentAwemeModel();
        } catch (Throwable ignored) {
        }
        if (feed != null && !contains(candidates, feed)) {
            candidates.add(feed);
        }
        Object tree = awemeFromTree(activity);
        if (tree != null && !contains(candidates, tree)) {
            candidates.add(tree);
        }
        if (fresh(lastAweme, lastAwemeAt, 120_000L) && !contains(candidates, lastAweme)) {
            candidates.add(lastAweme);
        }
        for (Object candidate : candidates) {
            if (hasMedia(candidate)) {
                cache(candidate);
                return candidate;
            }
            Logs.add("无水印保存：这个来源没有地址 → " + summary(candidate));
        }
        return null;
    }

    private static boolean contains(List<Object> list, Object item) {
        for (Object exist : list) {
            if (exist == item) {
                return true;
            }
        }
        return false;
    }

    /** 这个作品到底有没有能下载的地址。 */
    public static boolean hasMedia(Object aweme) {
        if (aweme == null) {
            return false;
        }
        try {
            return !imageUrls(aweme).isEmpty() || !videoUrls(aweme).isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean fresh(Object value, long at, long ttl) {
        return value != null && System.currentTimeMillis() - at < ttl;
    }

    /**
     * 从分享面板的参数对象里挖出作品。
     *
     * <p>点「保存本地」时抖音会调 {@code execute(Context, SharePackage)}，
     * SharePackage 里带着这一次要分享的作品。字段名各版本不同，常用的几个都试一遍；
     * 拿不到也不要紧，外层还有面板绑定时的缓存和信息流兜底。
     */
    public static Object awemeOfSharePackage(Object pkg) {
        if (pkg == null) {
            return null;
        }
        String[] names = {"aweme", "mAweme", "shareAweme", "awemeModel", "item", "mItem"};
        for (String name : names) {
            Object value = member(pkg, name);
            if (isAweme(value)) {
                return value;
            }
        }
        Object extras = member(pkg, "extras");
        if (extras instanceof android.os.Bundle) {
            android.os.Bundle bundle = (android.os.Bundle) extras;
            for (String name : names) {
                try {
                    Object value = bundle.get(name);
                    if (isAweme(value)) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // 上面按名字都没命中：把对象整个翻一遍（字段最多三层），
        // 各版本把 Aweme 藏在哪个字段里都试过，翻一遍最省事。
        Object deep = deepFindAweme(pkg, 0);
        if (deep == null) {
            Logs.add("无水印保存：分享参数里没找到作品 " + describeFields(pkg));
        }
        return deep;
    }

    private static Object deepFindAweme(Object target, int depth) {
        if (target == null || depth > 3) {
            return null;
        }
        if (isAweme(target)) {
            return target;
        }
        Class<?> type = target.getClass();
        if (type.isPrimitive() || target instanceof CharSequence || target instanceof Number
                || target instanceof Boolean) {
            return null;
        }
        if (target instanceof android.os.Bundle) {
            android.os.Bundle bundle = (android.os.Bundle) target;
            for (String key : bundle.keySet()) {
                try {
                    Object found = deepFindAweme(bundle.get(key), depth + 1);
                    if (found != null) {
                        return found;
                    }
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
        if (target instanceof Collection) {
            for (Object item : (Collection<?>) target) {
                Object found = deepFindAweme(item, depth + 1);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        if (type.getName().startsWith("java.") || type.getName().startsWith("android.")) {
            return null;
        }
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            Field[] fields;
            try {
                fields = current.getDeclaredFields();
            } catch (Throwable t) {
                break;
            }
            for (Field field : fields) {
                try {
                    field.setAccessible(true);
                    Object found = deepFindAweme(field.get(target), depth + 1);
                    if (found != null) {
                        return found;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** 诊断：打印对象的字段名和类型（不打印别人的数据内容）。 */
    private static String describeFields(Object target) {
        if (target == null) {
            return "对象=空";
        }
        StringBuilder sb = new StringBuilder("对象=").append(simple(target.getClass()));
        int count = 0;
        for (Class<?> current = target.getClass();
             current != null && current != Object.class && count < 18;
             current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                sb.append(' ').append(field.getName())
                        .append(':').append(simple(field.getType()));
                if (++count >= 18) {
                    break;
                }
            }
        }
        return sb.toString();
    }

    /** 分享面板绑定条目时把作品记下来（由 {@link NoWatermarkSave} 调用）。 */
    public static void rememberAweme(Object aweme) {
        if (!isAweme(aweme)) {
            return;
        }
        shareAweme = aweme;
        shareAwemeAt = System.currentTimeMillis();
    }

    /** 面板关掉时清掉，避免下一次存错视频。 */
    public static void clearShareAweme() {
        shareAweme = null;
        shareAwemeAt = 0L;
    }

    /**
     * 保存指定作品（无水印）。
     *
     * <p>分享面板里的「保存至相册」被作者限制拦住时，会在那个点击入口上直接拿到
     * Aweme 对象再调这里 —— 面板打开时信息流的视图树可能已经不可见，
     * 靠 {@link FeedFilter#currentAwemeModel()} 不一定还拿得到。
     */
    public static void saveAweme(Activity activity, Object aweme) {
        if (activity == null || aweme == null) {
            return;
        }
        if (saving) {
            Logs.add("无水印保存：上一次还没结束，忽略这次点击");
            SaveHint.busy("上一条还没存完，稍等…");
            return;
        }
        cache(aweme);
        List<String> images = imageUrls(aweme);
        List<String> videos = images.isEmpty() ? videoUrls(aweme) : new ArrayList<String>();
        if (images.isEmpty() && videos.isEmpty()) {
            Logs.add("无水印保存：没取到可用地址 → " + summary(aweme));
            SaveHint.fail("这条没有可保存的地址");
            return;
        }
        String desc = describe(aweme);
        Logs.add("保存内容：" + (images.isEmpty()
                ? "视频 " + videos.size() + " 个地址"
                : "图集 " + images.size() + " 张")
                + (desc.isEmpty() ? "" : "  「" + desc + "」"));
        SaveHint.busy(images.isEmpty() ? "正在无水印保存…"
                : "正在保存 " + images.size() + " 张图片…");

        saving = true;
        urlLogCount = 0;
        final Activity host = activity;
        new Thread(() -> {
            int ok;
            try {
                ok = images.isEmpty() ? saveVideo(host, videos, desc) : saveImages(host, images);
            } finally {
                saving = false;
            }
            final int saved = ok;
            MAIN.post(() -> {
                if (saved > 0) {
                    SaveHint.done("已存到相册 ✓");
                } else {
                    SaveHint.fail("保存失败，换一条试试");
                }
            });
        }, "doudi-video-save").start();
    }

    /** 诊断：把当前作品的模型结构和候选地址全打出来。 */
    public static void dumpCurrent() {
        Activity activity = BalanceMask.currentActivity();
        if (activity == null) {
            Logs.add("无水印保存诊断：没有当前页面");
            return;
        }
        Object aweme = resolveAweme(activity, false);
        if (aweme == null) {
            Logs.add("无水印保存诊断：认不出当前作品");
            return;
        }
        Logs.add("无水印保存诊断：" + summary(aweme));
        List<String> images = imageUrls(aweme);
        Logs.add("无水印保存诊断：图片 " + images.size() + " 张");
        for (int i = 0; i < Math.min(images.size(), 3); i++) {
            Logs.add("  图 " + (i + 1) + " " + brief(images.get(i)));
        }
        List<String> videos = videoUrls(aweme);
        Logs.add("无水印保存诊断：视频地址 " + videos.size() + " 个");
        for (int i = 0; i < Math.min(videos.size(), 6); i++) {
            Logs.add("  候选 " + (i + 1) + " " + brief(videos.get(i)));
        }
    }

    // ==================================================================
    // 认「当前是哪一条」
    // ==================================================================

    private static Object resolveAweme(Activity activity, boolean preferShare) {
        Object aweme = null;
        String from = "";
        if (preferShare) {
            Object shared = shareAweme;
            long age = System.currentTimeMillis() - shareAwemeAt;
            if (shared != null && age < 180_000L) {
                aweme = shared;
                from = "分享面板(" + (age / 1000) + "秒前)";
            }
        }
        if (aweme == null) {
            try {
                aweme = FeedFilter.currentAwemeModel();
                from = "信息流面板";
            } catch (Throwable ignored) {
            }
        }
        if (aweme == null) {
            aweme = awemeFromTree(activity);
            from = "视图标签";
        }
        if (aweme == null) {
            long age = System.currentTimeMillis() - lastAwemeAt;
            if (lastAweme != null && age < 120_000L) {
                aweme = lastAweme;
                from = "最近缓存(" + (age / 1000) + "秒前)";
            }
        }
        if (aweme != null) {
            cache(aweme);
            Logs.add("无水印保存：当前作品取自" + from);
        }
        return aweme;
    }

    private static void cache(Object aweme) {
        lastAweme = aweme;
        lastAwemeAt = System.currentTimeMillis();
    }

    /**
     * 兜底：有的版本面板类改了名，但列表项会把作品对象挂在 View 的 tag 上。
     * 深度优先扫一遍，既认 tag 本身，也认 tag 里包着的 ViewHolder。
     */
    private static Object awemeFromTree(Activity activity) {
        try {
            View decor = activity.getWindow() == null ? null
                    : activity.getWindow().getDecorView();
            if (decor == null) {
                return null;
            }
            ArrayDeque<View> queue = new ArrayDeque<View>();
            queue.add(decor);
            int visited = 0;
            while (!queue.isEmpty() && visited < 3000) {
                View view = queue.poll();
                visited++;
                if (view == null) {
                    continue;
                }
                Object hit = awemeIn(view.getTag());
                if (hit != null) {
                    return hit;
                }
                if (view instanceof ViewGroup) {
                    ViewGroup group = (ViewGroup) view;
                    for (int i = 0; i < group.getChildCount(); i++) {
                        View child = group.getChildAt(i);
                        if (child != null) {
                            queue.add(child);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object awemeIn(Object holder) {
        if (holder == null || holder instanceof String) {
            return null;
        }
        if (isAweme(holder)) {
            return holder;
        }
        Object nested = member(holder, "aweme");
        if (isAweme(nested)) {
            return nested;
        }
        nested = member(holder, "mAweme");
        if (isAweme(nested)) {
            return nested;
        }
        nested = member(holder, "mItem");
        if (isAweme(nested)) {
            return nested;
        }
        return null;
    }

    private static boolean isAweme(Object value) {
        if (value == null) {
            return false;
        }
        String name = value.getClass().getName();
        return name.endsWith(".Aweme") || name.contains("feed.model.Aweme");
    }

    // ==================================================================
    // 取地址
    // ==================================================================

    /**
     * 视频候选地址，按「画质从高到低」排好。
     *
     * <p>顺序：码率列表（高的先）→ playAddr 三兄弟 → downloadAddr → 重新签发接口。
     * 每条都先去掉水印再参与排序，https 优先（Android 9 起明文 HTTP 默认被拦）。
     */
    /**
     * 视频地址：按「无水印可能性」排序，逐个试。
     *
     * <p>之前存的视频带水印，根因就在这个顺序上：抖音的 {@code download_addr}
     * 是**下载版**（左上角烧了「抖音 logo + 抖音号 + 昵称」），
     * 而 {@code play_addr} / {@code bit_rate.play_addr} 是播放原流，画面干净。
     * 字段名被混淆以后我们只能全字段乱扫，扫到哪个先用哪个，
     * 于是经常先用上下载版。
     *
     * <p>现在分三档：播放地址 → 扫描结果 → 下载地址，最后再按 URL 特征打分排序，
     * CDN 原始流（douyinvod / video/tos）排最前，带 {@code playwm} /
     * {@code watermark=1} 的排最后。
     */
    private static List<String> videoUrls(Object aweme) {
        Object video = member(aweme, "video");
        if (video == null) {
            return new ArrayList<String>();
        }

        // 1) 能按名字读到的播放地址（无水印）
        Set<String> play = new LinkedHashSet<String>();
        Object rates = member(video, "bitRate");
        if (rates == null) {
            rates = member(video, "bit_rate");
        }
        List<Object> rateList = asList(rates);
        if (!rateList.isEmpty()) {
            final int[] keys = new int[rateList.size()];
            for (int i = 0; i < rateList.size(); i++) {
                keys[i] = intOf(member(rateList.get(i), "bitRate"), 0);
            }
            List<Integer> order = new ArrayList<Integer>();
            for (int i = 0; i < rateList.size(); i++) {
                order.add(i);
            }
            Collections.sort(order, new Comparator<Integer>() {
                @Override
                public int compare(Integer a, Integer b) {
                    return keys[b] - keys[a];
                }
            });
            for (Integer index : order) {
                Object rate = rateList.get(index);
                collectUrls(play, member(rate, "playAddr"), 0);
                collectUrls(play, member(rate, "playAddrH264"), 0);
                collectUrls(play, member(rate, "playAddrBytevc1"), 0);
            }
        }
        collectUrls(play, member(video, "playAddr"), 0);
        collectUrls(play, member(video, "playAddrH264"), 0);
        collectUrls(play, member(video, "playAddrBytevc1"), 0);
        collectUrls(play, member(video, "playAddr265"), 0);

        // 2) downloadAddr 是抖音的「下载版」，左上角烧死了「抖音 logo + 抖音号 + 昵称」。
        //    用户明确要求停用：宁可这条存不下来，也不往相册里丢带水印的文件。
        //    所以这一档不再收集，注释保留在这里免得以后又被加回来。

        // 3) 字段名被混淆时（41.x 实测 playAddr/downloadAddr/vid 全空），
        //    不认名字把对象扫一遍，再按「像不像视频地址」筛。
        Set<String> scanned = new LinkedHashSet<String>();
        if (play.isEmpty()) {
            collectAll(video, scanned, 0);
            Logs.add("无水印保存：字段名对不上，全字段扫描得到 " + scanned.size() + " 个地址");
            int n = 0;
            for (String u : scanned) {
                if (n++ >= 20) {
                    break;
                }
                Logs.add("扫描" + n + "：" + pathOf(u)
                        + " 像视频=" + looksLikeVideo(u) + " 水印=" + isWatermarked(u));
            }
        }

        List<String> ordered = new ArrayList<String>();
        addClean(ordered, play);
        for (String url : scanned) {
            // 扫描结果里也可能混进下载版（带 watermark=1 / playwm），一律挡掉
            if (looksLikeVideo(url) && !isWatermarked(url)) {
                addClean(ordered, url);
            }
        }

        // 去重后按无水印可能性排序
        List<String> list = new ArrayList<String>(new LinkedHashSet<String>(ordered));
        Collections.sort(list, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return noWatermarkScore(b) - noWatermarkScore(a);
            }
        });

        // 4) 最后兜底：拿 video_id 找抖音重新签一份 watermark=0 的地址
        for (String api : apiUrls(aweme, video)) {
            if (!list.contains(api)) {
                list.add(api);
            }
        }

        // 5) 只留分发接口（/aweme/v1/play/）。
        //    CDN 直链（tos-cn-ve-15、c000-ce 都是）实测烧了「抖音号」水印，
        //    用户明确要求停用带水印的下载 —— 宁可这条存不下来，也不往相册丢带水印的文件。
        List<String> clean = new ArrayList<String>();
        for (String url : list) {
            if (url.contains("/aweme/v1/play")) {
                clean.add(url);
            }
        }
        if (clean.isEmpty()) {
            Logs.add("无水印保存：这条拿不到分发接口地址，按设置不做带水印下载");
        }
        list = clean;

        if (!list.isEmpty()) {
            Logs.add("无水印保存：候选 " + list.size() + " 个，首选 "
                    + hostOf(list.get(0)) + "（" + tag(list.get(0)) + "）");
            // 只打路径不打签名参数：水印版和原流在路径/参数上是有区别的，
            // 对不上时看这几行最快。
            for (int i = 0; i < Math.min(4, list.size()); i++) {
                Logs.add("无水印保存：候选" + i + " " + pathOf(list.get(i)));
            }
        }
        return list;
    }

    private static void addClean(List<String> out, Set<String> urls) {
        for (String url : urls) {
            addClean(out, url);
        }
    }

    private static void addClean(List<String> out, String url) {
        String clean = stripWatermark(url);
        if (clean == null || clean.isEmpty()) {
            return;
        }
        // 分发接口不写 watermark=0 时默认回带水印的那份，这里补上；
        // 顺手把 720p 抬到 1080p（接口按 ratio 出片，抬不动会自己回落）。
        if (clean.contains("/aweme/v1/play")) {
            if (!clean.contains("watermark=")) {
                clean = clean + (clean.contains("?") ? "&" : "?") + "watermark=0";
            }
            if (clean.contains("ratio=720p")) {
                clean = clean.replace("ratio=720p", "ratio=1080p");
            }
        }
        if (!out.contains(clean)) {
            out.add(clean);
        }
    }

    /**
     * 无水印可能性打分。
     *
     * <p>抖音的播放原流走 CDN 直链（{@code douyinvod.com} / {@code /video/tos/}），
     * 画面干净；带 {@code playwm} 路径或 {@code watermark=1} 的是明确的水印版。
     */
    private static int noWatermarkScore(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        int score = 0;
        if (lower.contains("playwm")) {
            score -= 80;
        }
        if (lower.contains("watermark=1")) {
            score -= 60;
        }
        // 实测对比（同一条作品的两份 CDN 流）：
        //   /video/tos/cn/tos-cn-ve-15/xxxx/        → 画面干净，原片
        //   /video/tos/cn/tos-cn-ve-15c000-ce/xxxx/ → 左上角烧了「抖音 logo + 抖音号 + 昵称」
        // 「c000」这一档是抖音转码出来的带水印版本。
        if (lower.contains("tos-cn-ve-15c000") || lower.contains("-ce/")) {
            score -= 70;
        } else if (lower.contains("tos-cn-ve-15/")) {
            score += 30;
        }
        if (lower.contains("douyinvod") || lower.contains("/video/tos/")) {
            score += 40;
        }
        // /aweme/v1/play/ 是抖音自己的分发接口：同一个 video_id，
        // 带 watermark=0 就是无水印原片。CDN 直链（tos-cn-ve-15）看着干净，
        // 实测下来仍然是烧了「抖音号」水印的转码版，所以接口排最前。
        if (lower.contains("/aweme/v1/play")) {
            score += 90;
        }
        if (lower.contains("mime_type=video")) {
            score += 5;
        }
        return score;
    }

    /** 明确带水印的地址：下载版、/playwm/ 路径。 */
    private static boolean isWatermarked(String url) {
        if (url == null) {
            return true;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains("playwm") || lower.contains("watermark=1");
    }

    private static String tag(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("playwm") || lower.contains("watermark=1")) {
            return "水印版，兜底用";
        }
        if (lower.contains("tos-cn-ve-15c000") || lower.contains("-ce/")) {
            return "带水印转码版";
        }
        if (lower.contains("tos-cn-ve-15/")) {
            return "原片（无水印）";
        }
        if (lower.contains("douyinvod") || lower.contains("/video/tos/")) {
            return "CDN 原流";
        }
        if (lower.contains("/aweme/v1/play")) {
            return "播放接口";
        }
        return "未知来源";
    }

    /** 只打「/video/tos 之后」的路径 + 是否带水印参数。 */
    private static String pathOf(String url) {
        try {
            int query = url.indexOf('?');
            String path = query > 0 ? url.substring(0, query) : url;
            int at = path.indexOf("/video/tos");
            if (at > 0) {
                path = path.substring(at);
            }
            if (path.length() > 130) {
                path = path.substring(0, 130) + "…";
            }
            String rest = query > 0 ? url.substring(query).toLowerCase(Locale.ROOT) : "";
            boolean wm = rest.contains("watermark") || rest.contains("&wm=") || rest.contains("?wm=");
            return path + (wm ? "  [带wm]" : "  [无wm]");
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 只打域名，方便对日志，不把签名参数写进去。 */
    private static String hostOf(String url) {
        try {
            int start = url.indexOf("://");
            if (start < 0) {
                return url.length() > 40 ? url.substring(0, 40) : url;
            }
            int slash = url.indexOf('/', start + 3);
            return slash > 0 ? url.substring(0, slash) : url;
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * 用 video_id 重新签发播放地址。
     *
     * <p>{@code /aweme/v1/play/} 是抖音自己的分发接口：只要 video_id 对，
     * 带上 {@code watermark=0} 拿到的就是无水印文件。这条路不依赖作者是否开放下载。
     * 它是兜底而不是首选 —— 新版接口对签名（a_bogus）有要求，可能被拒。
     */
    private static List<String> apiUrls(Object aweme, Object video) {
        List<String> result = new ArrayList<String>();
        String vid = text(member(video, "vid"));
        if (vid.isEmpty()) {
            vid = text(member(member(video, "playAddr"), "uri"));
        }
        if (vid.isEmpty()) {
            vid = text(member(video, "uri"));
        }
        if (vid.isEmpty() || !vid.startsWith("v0")) {
            return result;
        }
        String[] hosts = {"https://aweme.snssdk.com", "https://api.amemv.com"};
        String[] ratios = {"1080p", "720p"};
        for (String host : hosts) {
            for (String ratio : ratios) {
                result.add(host + "/aweme/v1/play/?video_id=" + vid
                        + "&ratio=" + ratio + "&line=0&is_play_url=1"
                        + "&watermark=0&source=PackSourceEnum_PUBLISH");
            }
        }
        return result;
    }

    /**
     * 图集地址：每张取一个「能打开、又不带水印」的。
     *
     * <p>抖音同一张图会同时给出好几种格式，只是 {@code ~tplv-} 末尾的扩展名不同：
     * <pre>
     *   …/xxx~tplv-dy-360p.heic
     *   …/xxx~tplv-dy-360p.jpeg
     *   …/xxx~tplv-dy-resize-walign-adapt-aq:720:q75.webp
     * </pre>
     * 关键点：抖音的 {@code .heic} 不是苹果那种 HEVC，而是 <b>VVC(H.266)</b> 编码
     * （文件头 {@code ftyp vvic}，属性盒 {@code vvcC}），Android 上没有任何解码器。
     * 存进相册的后果就是：相册索引直接跳过它（「相册里没有这张图」），
     * 微信的图片选择器能列出文件却渲染成一片空白 —— 之前那些黑图就是这么来的。
     *
     * <p>所以这里不再「拿到第一个就用」，而是把所有候选放在一起打分：
     * 格式能不能打开（jpeg 最优、heic 直接判死）占大头，再叠「原图 / 无水印」的权重。
     */
    private static List<String> imageUrls(Object aweme) {
        List<String> result = new ArrayList<String>();
        Object images = member(aweme, "images");
        if (!(images instanceof Collection)) {
            return result;
        }
        for (Object image : (Collection<?>) images) {
            if (image == null) {
                continue;
            }
            String picked = pickImage(image);
            if (picked != null) {
                result.add(stripWatermark(picked));
                Logs.add("图集地址：" + pathOf(picked));
            }
        }
        return result;
    }

    /**
     * 把一张图的全部候选地址打分取最优。
     *
     * <p>来源权重：{@code originUrlList} 是原图（最好），{@code downloadUrlList}
     * 和视频的 download_addr 一样是抖音的「下载版」，基本都烧了水印，压最低。
     * 格式权重：jpeg/png 能直接落盘，webp 要转压一次，heic 是 VVC 解码不了干脆不要。
     */
    private static String pickImage(Object image) {
        String[] sources = {"originUrlList", "urlList", "downloadUrlList"};
        int[] bonus = {30, 0, -60};
        String best = null;
        int bestScore = Integer.MIN_VALUE;
        Set<String> seen = new LinkedHashSet<String>();
        for (int i = 0; i < sources.length; i++) {
            Set<String> raw = new LinkedHashSet<String>();
            collectUrls(raw, member(image, sources[i]), 0);
            for (String candidate : raw) {
                if (!seen.add(candidate)) {
                    continue;
                }
                int score = bonus[i] + imageScoreOf(candidate);
                if (score > bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
        }
        return best;
    }

    private static int imageScoreOf(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        int score = imageFormatScore(lower);
        if (lower.contains("watermark")) {
            score -= 200;
        }
        if (!lower.contains("~tplv-")) {
            score += 5;
        }
        return score;
    }

    /** 按扩展名判断这张图落盘后能不能被系统认出来。 */
    private static int imageFormatScore(String lowerUrl) {
        int query = lowerUrl.indexOf('?');
        String path = query < 0 ? lowerUrl : lowerUrl.substring(0, query);
        if (path.endsWith(".jpeg") || path.endsWith(".jpg")) {
            return 50;
        }
        if (path.endsWith(".png")) {
            return 45;
        }
        if (path.endsWith(".webp")) {
            return 5;
        }
        if (path.endsWith(".heic") || path.endsWith(".heif")) {
            // VVC 的 heic：手机上根本解不出来，等于废地址
            return -100;
        }
        return 0;
    }

    /** 实况照片：图 + 一小段视频，视频挂在 image.video 上。 */

    /** 不按名字，把对象的字段和 getter 全扫一遍收集地址（应对混淆字段名）。 */
    private static void collectAll(Object target, Set<String> out, int depth) {
        if (target == null || depth > 2) {
            return;
        }
        Class<?> type = target.getClass();
        String name = type.getName();
        if (name.startsWith("java.") || name.startsWith("android.")) {
            return;
        }
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            Field[] fields;
            try {
                fields = current.getDeclaredFields();
            } catch (Throwable t) {
                break;
            }
            for (Field field : fields) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    collectUrls(out, field.get(target), 1);
                } catch (Throwable ignored) {
                }
            }
        }
        Method[] methods;
        try {
            methods = type.getMethods();
        } catch (Throwable t) {
            return;
        }
        for (Method method : methods) {
            if (method.getParameterCount() != 0 || method.getReturnType() == void.class) {
                continue;
            }
            String methodName = method.getName();
            if (!(methodName.startsWith("get") || methodName.startsWith("is"))) {
                continue;
            }
            Class<?> returns = method.getReturnType();
            if (returns.isPrimitive() || returns == String.class) {
                continue;
            }
            try {
                method.setAccessible(true);
                collectUrls(out, method.invoke(target), 1);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 全字段扫描会把封面图也扫进来，按地址特征挡掉图片。 */
    private static boolean looksLikeVideo(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("douyinpic") || lower.contains("~tplv-")) {
            return false;
        }
        return lower.contains("/video/") || lower.contains("video_id") || lower.contains("/play")
                || lower.contains(".mp4") || lower.contains("mime_type=video");
    }

    /**
     * 把一个字段值拆成所有 http 地址。
     *
     * <p>要处理的情况：String、List&lt;String&gt;、UrlModel{urlList}、
     * 以及「字段压根是 List&lt;UrlModel&gt;」这种套娃（部分版本的 playAddr 是列表）。
     * depth 只用来防自引用，正常结构两三层就到字符串了。
     */
    private static void collectUrls(Set<String> out, Object value, int depth) {
        if (value == null || depth > 5) {
            return;
        }
        if (value instanceof CharSequence) {
            String url = value.toString();
            if (url.startsWith("http")) {
                out.add(url.replace("\\u0026", "&").replace("\\u003d", "="));
            }
            return;
        }
        if (value instanceof Collection) {
            for (Object item : (Collection<?>) value) {
                collectUrls(out, item, depth + 1);
            }
            return;
        }
        if (value instanceof Map) {
            for (Object item : ((Map<?, ?>) value).values()) {
                collectUrls(out, item, depth + 1);
            }
            return;
        }
        if (value.getClass().isArray()) {
            if (value instanceof Object[]) {
                for (Object item : (Object[]) value) {
                    collectUrls(out, item, depth + 1);
                }
            }
            return;
        }
        String[] lists = {"urlList", "mUrlList", "url_list", "urls", "urlListV2"};
        for (String name : lists) {
            Object list = member(value, name);
            if (list != null && list != value) {
                collectUrls(out, list, depth + 1);
                return;
            }
        }
    }

    /**
     * 去水印。
     *
     * <p>三处都要改：路径里的 {@code /playwm/}、少数情况下没有斜杠的
     * {@code /playwm?}，以及查询串里的 {@code watermark=1}。
     * 接口返回的地址里 {@code &} 常被转义成 {@code \u0026}，不解开一定 404。
     */
    private static String stripWatermark(String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        String result = url.replace("\\u0026", "&").replace("\\u003d", "=");
        // /playwm/ 是抖音明确的「带水印播放」路径，换回 /play/ 是安全的（同一个接口）
        result = result.replace("/playwm/", "/play/")
                .replace("/playwm?", "/play?")
                .replace("/playwm&", "/play&");
        // watermark=1 只能改在分发接口上。
        // CDN 直链（douyinvod / video/tos）的参数是签名的一部分，
        // 改了会直接 403 —— 之前日志里那条 403 就是这么来的。
        if (result.contains("/aweme/v1/play")) {
            result = result.replace("watermark=1", "watermark=0");
        }
        return result;
    }

    // ==================================================================
    // 保存
    // ==================================================================

    private static int saveVideo(Activity activity, List<String> urls, String desc) {
        String base = "DouDi_" + stamp();
        for (String url : urls) {
            // 先挑一个能下的，文件名等 Content-Type 出来再定
            if (download(activity, url, base, "video/mp4", MIN_VIDEO_BYTES,
                    Environment.DIRECTORY_MOVIES, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
                Logs.add("视频已保存：Movies/DouDi/" + base
                        + (desc.isEmpty() ? "" : "  「" + desc + "」"));
                return 1;
            }
        }
        return 0;
    }

    private static int saveImages(Activity activity, List<String> urls) {
        int count = 0;
        String base = "DouDi_" + stamp();
        for (int i = 0; i < urls.size() && i < 36; i++) {
            if (saveImage(activity, urls.get(i), base + "_" + (i + 1))) {
                count++;
            }
        }
        if (count > 0) {
            Logs.add("图集已保存 " + count + " 张到 Pictures/DouDi");
        }
        return count;
    }

    /**
     * 保存图集里的一张。
     *
     * <p>落盘前一定确认「这张图系统能打开」，否则宁可跳过也不写：
     * <ul>
     *   <li>JPEG / PNG：原样写，画质不动。</li>
     *   <li>WebP / 动图 / 未知：先解码再压成标准 JPEG。</li>
     *   <li>HEIC（{@code ftyp vvic}，<b>VVC/H.266</b> 编码）：手机上没有任何解码器。
     *       这条只有「作者没开下载」的作品才有 —— 表现就是保存本地按钮是灰的、
     *       存下来的图片相册里看不到、微信里是空白。此时改问 CDN 要同一张的
     *       jpeg 转码版本（{@code ~tplv-…jpeg} 或 {@code x-image-process}），
     *       拿到能解码的才落盘。</li>
     * </ul>
     * 以前这里解不出来还照原样写成 {@code .heic}，等于往相册里丢了张废文件。
     */
    private static boolean saveImage(Activity activity, String url, String baseName) {
        // 候选地址去重：heic 先试 jpeg 变体（原图手机解不出来），webp 先试原图（能本地转码）
        Set<String> tries = new LinkedHashSet<String>();
        boolean heic = endsWithImage(url, ".heic") || endsWithImage(url, ".heif");
        String jpeg = (heic || endsWithImage(url, ".webp")) ? swapImageExt(url, ".jpeg") : null;
        if (heic && jpeg != null) {
            tries.add(jpeg);
        }
        tries.add(url);
        if (jpeg != null) {
            tries.add(jpeg);
        }

        String lastMime = "?";
        for (String candidate : tries) {
            byte[] data = fetch(candidate);
            if (data == null || data.length < MIN_IMAGE_BYTES) {
                continue;
            }
            String mime = detectImageMime(data);
            lastMime = mime;
            if ("image/jpeg".equals(mime) || "image/png".equals(mime)) {
                return writeImage(activity, baseName + extensionOf(mime, "image/jpeg"), mime, data);
            }
            if (writeAsJpeg(activity, baseName, data)) {
                return true;
            }
        }

        // 本地解不开，再让 CDN 现场转一次 jpeg（火山 imagex 的图片处理参数）
        String converted = processToJpegUrl(url);
        if (converted != null) {
            byte[] data = fetch(converted);
            if (data != null && data.length >= MIN_IMAGE_BYTES
                    && "image/jpeg".equals(detectImageMime(data))) {
                return writeImage(activity, baseName + ".jpg", "image/jpeg", data);
            }
        }
        Logs.add("图集跳过：这张图解不开（" + lastMime + "）→ " + pathOf(url));
        return false;
    }

    /** 解码后压成 JPEG 再落盘；解不开返回 false，绝不把原字节写进相册。 */
    private static boolean writeAsJpeg(Activity activity, String baseName, byte[] data) {
        Bitmap bitmap = decodeImage(data);
        if (bitmap == null) {
            return false;
        }
        byte[] payload;
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            payload = bitmap.compress(Bitmap.CompressFormat.JPEG, 95, buffer)
                    ? buffer.toByteArray() : null;
        } catch (Throwable t) {
            payload = null;
        } finally {
            bitmap.recycle();
        }
        return payload != null && payload.length >= MIN_IMAGE_BYTES
                && writeImage(activity, baseName + ".jpg", "image/jpeg", payload);
    }

    /** 图片处理参数：让 CDN 把这张图实时转成 JPEG（与 {@code ~tplv-} 模板是两套机制）。 */
    private static String processToJpegUrl(String url) {
        if (url == null || url.isEmpty() || url.contains("x-image-process")) {
            return null;
        }
        return url + (url.indexOf('?') < 0 ? "?" : "&") + "x-image-process=image/format,jpeg";
    }

    /** 下载一个地址，整段读进内存；连不上/非 200 一律返回 null。 */
    private static byte[] fetch(String url) {
        HttpURLConnection connection = null;
        try {
            connection = open(url);
            if (connection == null) {
                return null;
            }
            return readAll(connection.getInputStream());
        } catch (Throwable t) {
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** 解码成软件位图：先 BitmapFactory，认不出来再让 ImageDecoder 试一次。 */
    private static Bitmap decodeImage(byte[] data) {
        Bitmap bitmap = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
            }
        } catch (Throwable ignored) {
        }
        if (bitmap == null) {
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(ByteBuffer.wrap(data));
                // 硬件位图不能 compress，统一要软件位图
                bitmap = ImageDecoder.decodeBitmap(src, new ImageDecoder.OnHeaderDecodedListener() {
                    @Override
                    public void onHeaderDecoded(ImageDecoder decoder, ImageDecoder.ImageInfo info,
                                                ImageDecoder.Source source) {
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    }
                });
            } catch (Throwable ignored) {
            }
        }
        return bitmap;
    }

    private static boolean endsWithImage(String url, String ext) {
        int query = url.indexOf('?');
        String path = (query < 0 ? url : url.substring(0, query)).toLowerCase(Locale.ROOT);
        return path.endsWith(ext);
    }

    /**
     * 把 {@code ~tplv-…heic} 换成 {@code ~tplv-…jpeg}。
     *
     * <p>抖音图片 CDN 是靠 {@code ~tplv-} 后缀决定返回格式的，同一张图换扩展名就是
     * 另一份转码产物，画质一样、不带水印，只是能解码了。签名串在 {@code ?} 后面，不动。
     */
    private static String swapImageExt(String url, String ext) {
        int query = url.indexOf('?');
        String path = query < 0 ? url : url.substring(0, query);
        String tail = query < 0 ? "" : url.substring(query);
        int dot = path.lastIndexOf('.');
        int slash = path.lastIndexOf('/');
        if (dot <= slash) {
            return null;
        }
        return path.substring(0, dot) + ext + tail;
    }

    /**
     * 在相册里先占一条「待写入」记录。
     *
     * <p>Android 10 起用 {@code RELATIVE_PATH} + {@code IS_PENDING}：写完再清标记，
     * 中途失败就删掉这条，不会留下打不开的 0 字节文件。Android 9 没这两列，
     * 只能退化成普通插入（{@code writeLegacy} 走应用专属目录）。
     */
    private static Uri createEntry(ContentResolver resolver, Uri collection, String name,
                                   String mime, String relativeDir) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        if (Build.VERSION.SDK_INT >= 29) {
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir + "/DouDi");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        }
        return resolver.insert(collection, values);
    }

    /** 写完了，把 {@code IS_PENDING} 清掉，相册才会收录这条。 */
    private static void markReady(ContentResolver resolver, Uri target) {
        if (Build.VERSION.SDK_INT < 29) {
            return;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(target, done, null, null);
    }

    private static boolean writeImage(Activity activity, String name, String mime, byte[] data) {
        ContentResolver resolver = activity.getContentResolver();
        Uri target = null;
        try {
            target = createEntry(resolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    name, mime, Environment.DIRECTORY_PICTURES);
            if (target == null) {
                Logs.add("图集保存：相册拒绝写入（" + name + "）");
                return false;
            }
            OutputStream out = resolver.openOutputStream(target);
            if (out == null) {
                resolver.delete(target, null, null);
                return false;
            }
            try {
                out.write(data);
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            markReady(resolver, target);
            Logs.add("已写入相册：" + name + "  " + (data.length / 1024) + "KB");
            return true;
        } catch (Throwable t) {
            if (target != null) {
                try {
                    resolver.delete(target, null, null);
                } catch (Throwable ignored) {
                }
            }
            Logs.add("图集保存失败：" + name + " " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[16 * 1024];
        int read;
        while ((read = in.read(chunk)) > 0) {
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    /** 只看文件头认类型，不信 Content-Type，也不信扩展名。 */
    private static String detectImageMime(byte[] data) {
        if (data == null || data.length < 12) {
            return "image/jpeg";
        }
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if ((data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
            return "image/png";
        }
        if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F') {
            return "image/gif";
        }
        if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return "image/webp";
        }
        if (data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p') {
            // heic / heix / mif1 / vvic（抖音自己封的 heif 变体）
            return "image/heic";
        }
        return "image/jpeg";
    }

    /**
     * 流式下载到相册。
     *
     * <p>不把整个文件读进内存：4K 视频能到 100MB，堆里放不下会直接把抖音 OOM 掉。
     * 先连上、读 Content-Type 定扩展名，再插 MediaStore 拿 uri，最后把输入流拷进去。
     * 失败一律把那条空记录删掉，不留「打不开的 0 字节文件」。
     */
    private static boolean download(Activity activity, String url, String baseName, String fallbackMime,
                                    long minBytes, String relativeDir, Uri collection) {
        ContentResolver resolver = activity.getContentResolver();
        Uri target = null;
        HttpURLConnection connection = null;
        try {
            connection = open(url);
            if (connection == null) {
                return false;
            }
            String mime = pickMime(connection, url, fallbackMime);
            String name = baseName + extensionOf(mime, fallbackMime);

            if (Build.VERSION.SDK_INT >= 29) {
                target = createEntry(resolver, collection, name, mime, relativeDir);
                if (target == null) {
                    Logs.add("无水印保存：相册拒绝写入（" + name + "）");
                    return false;
                }
                OutputStream out = resolver.openOutputStream(target);
                if (out == null) {
                    resolver.delete(target, null, null);
                    return false;
                }
                long bytes = copy(connection.getInputStream(), out);
                if (bytes < minBytes) {
                    Logs.add("无水印保存：文件只有 " + bytes + " 字节，判定失败 → " + brief(url));
                    resolver.delete(target, null, null);
                    return false;
                }
                markReady(resolver, target);
                Logs.add("已写入相册：" + name + "  " + (bytes / 1024) + "KB");
                return true;
            }
            return writeLegacy(activity, name, relativeDir, connection.getInputStream());
        } catch (Throwable t) {
            Logs.error("保存失败：" + t.getClass().getSimpleName() + " " + t.getMessage());
            if (target != null) {
                try {
                    resolver.delete(target, null, null);
                } catch (Throwable ignored) {
                }
            }
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** Android 9 及以下：写应用专属目录，不需要任何运行时权限。 */
    private static boolean writeLegacy(Activity activity, String name, String relativeDir,
                                       InputStream in) {
        try {
            File dir = new File(activity.getExternalFilesDir(relativeDir), "DouDi");
            if (!dir.exists() && !dir.mkdirs()) {
                return false;
            }
            File out = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(out);
            long bytes = copy(in, fos);
            Logs.add("已保存到 " + out.getAbsolutePath() + "  " + (bytes / 1024) + "KB");
            return bytes > 0;
        } catch (Throwable t) {
            Logs.error("旧系统写文件失败 " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static HttpURLConnection open(String url) {
        try {
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestProperty("User-Agent", UA);
            connection.setRequestProperty("Referer", "https://www.douyin.com/");
            // 让服务端别压缩：压缩后拿不到 Content-Length，也不好判断是不是 HTML 错误页
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(60_000);
            connection.setInstanceFollowRedirects(true);
            int code = connection.getResponseCode();
            if (code != 200) {
                noteBadUrl(code, url);
                connection.disconnect();
                return null;
            }
            return connection;
        } catch (Throwable t) {
            noteBadUrl(-1, url);
            return null;
        }
    }

    private static void noteBadUrl(int code, String url) {
        if (urlLogCount >= MAX_URL_LOG) {
            return;
        }
        urlLogCount++;
        Logs.add("无水印保存：地址不可用" + (code > 0 ? "（HTTP " + code + "）" : "（连不上）")
                + " → " + brief(url));
    }

    /** 决定扩展名：优先信服务端 Content-Type，其次看地址后缀。 */
    private static String pickMime(HttpURLConnection connection, String url, String fallback) {
        try {
            String type = connection.getContentType();
            if (type != null) {
                int semi = type.indexOf(';');
                String clean = (semi > 0 ? type.substring(0, semi) : type).trim().toLowerCase(Locale.ROOT);
                if (clean.startsWith("video/") || clean.startsWith("image/")) {
                    return clean;
                }
            }
        } catch (Throwable ignored) {
        }
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q > 0 ? lower.substring(0, q) : lower;
        if (path.endsWith(".mp4")) {
            return "video/mp4";
        }
        if (path.endsWith(".mov")) {
            return "video/quicktime";
        }
        if (path.endsWith(".webp")) {
            return "image/webp";
        }
        if (path.endsWith(".png")) {
            return "image/png";
        }
        if (path.endsWith(".heic")) {
            return "image/heic";
        }
        if (path.endsWith(".jpg") || path.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return fallback;
    }

    private static String extensionOf(String mime, String fallbackMime) {
        if ("video/mp4".equals(mime)) {
            return ".mp4";
        }
        if ("video/quicktime".equals(mime)) {
            return ".mov";
        }
        if ("image/webp".equals(mime)) {
            return ".webp";
        }
        if ("image/png".equals(mime)) {
            return ".png";
        }
        if ("image/heic".equals(mime) || "image/heif".equals(mime)) {
            return ".heic";
        }
        if ("image/jpeg".equals(mime) || "image/jpg".equals(mime)) {
            return ".jpg";
        }
        return "video/mp4".equals(fallbackMime) ? ".mp4" : ".jpg";
    }

    private static long copy(InputStream in, OutputStream out) throws Exception {
        long total = 0;
        try {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                total += read;
            }
            out.flush();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            try {
                out.close();
            } catch (Throwable ignored) {
            }
        }
        return total;
    }

    // ==================================================================
    // 反射小工具
    // ==================================================================

    /**
     * 读成员：先找同名字段，再找 getXxx() / isXxx()。
     *
     * <p>为什么字段优先：抖音的模型类很多是 Kotlin 写的，字段是 private 的
     * {@code urlList}，getter 是 {@code getUrlList()}；但混淆过的类上 getter
     * 可能被改名而字段名反而稳定。两条都试命中率最高。
     */
    private static Object member(Object target, String name) {
        if (target == null || name == null) {
            return null;
        }
        Class<?> type = target.getClass();
        String key = type.getName() + '#' + name;
        Object cached = MEMBERS.get(key);
        if (cached == null) {
            cached = findMember(type, name);
            MEMBERS.put(key, cached == null ? NONE : cached);
        }
        if (cached == NONE) {
            return null;
        }
        try {
            if (cached instanceof Field) {
                return ((Field) cached).get(target);
            }
            return ((Method) cached).invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object findMember(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (Throwable ignored) {
                // 往父类找
            }
        }
        String cap = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        String[] getters = {"get" + cap, "is" + cap, name};
        for (String getter : getters) {
            for (Class<?> current = type; current != null && current != Object.class;
                 current = current.getSuperclass()) {
                try {
                    Method method = current.getDeclaredMethod(getter);
                    if (method.getParameterCount() != 0) {
                        continue;
                    }
                    method.setAccessible(true);
                    return method;
                } catch (Throwable ignored) {
                    // 继续试
                }
            }
        }
        return null;
    }

    private static List<Object> asList(Object value) {
        List<Object> result = new ArrayList<Object>();
        if (value instanceof Collection) {
            for (Object item : (Collection<?>) value) {
                if (item != null) {
                    result.add(item);
                }
            }
        } else if (value instanceof Object[]) {
            for (Object item : (Object[]) value) {
                if (item != null) {
                    result.add(item);
                }
            }
        }
        return result;
    }

    private static int intOf(Object value, int fallback) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String text(Object value) {
        if (value instanceof CharSequence) {
            return value.toString().trim();
        }
        return "";
    }

    private static String summary(Object aweme) {
        StringBuilder sb = new StringBuilder();
        sb.append("模型=").append(simple(aweme.getClass()));
        Object video = member(aweme, "video");
        if (video == null) {
            sb.append(" video=无");
        } else {
            sb.append(" video=").append(simple(video.getClass()));
            sb.append(" playAddr=").append(typeName(member(video, "playAddr")));
            sb.append(" downloadAddr=").append(typeName(member(video, "downloadAddr")));
            String vid = text(member(video, "vid"));
            sb.append(" vid=").append(vid.isEmpty() ? "空" : brief(vid));
            Object rates = member(video, "bitRate");
            sb.append(" 码率档=").append(rates instanceof Collection ? ((Collection<?>) rates).size() : 0);
            // 字段名每版都可能变，把真实字段打出来才能对上号
            sb.append(" | Video字段=").append(describeFields(video));
        }
        Object images = member(aweme, "images");
        sb.append(" images=").append(images instanceof Collection ? ((Collection<?>) images).size() : 0);
        return sb.toString();
    }

    private static String typeName(Object value) {
        return value == null ? "空" : simple(value.getClass());
    }

    private static String simple(Class<?> type) {
        String name = type.getName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1) : name;
    }

    private static String brief(String url) {
        if (url == null) {
            return "(空)";
        }
        int q = url.indexOf('?');
        String path = q > 0 ? url.substring(0, q) : url;
        int slash = path.lastIndexOf('/');
        String tail = slash >= 0 ? path.substring(slash + 1) : path;
        if (q > 0) {
            tail = tail + url.substring(q, Math.min(url.length(), q + 40));
        }
        return tail.length() > 72 ? tail.substring(0, 72) + "…" : tail;
    }

    private static String stamp() {
        return new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA)
                .format(new java.util.Date());
    }

    /** 作品文案，只用来写日志和提示，不参与文件名（可能带斜杠和表情）。 */
    private static String describe(Object aweme) {
        String text = text(member(aweme, "desc"));
        if (text.isEmpty()) {
            return "";
        }
        String single = text.replace('\n', ' ').trim();
        return single.length() > 24 ? single.substring(0, 24) : single;
    }

    private static Activity findActivity(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) {
                return (Activity) current;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return BalanceMask.currentActivity();
    }

    private static void toast(String message) {
        MAIN.post(() -> {
            try {
                Activity activity = BalanceMask.currentActivity();
                Context context = activity != null ? activity : com.doudi.module.Config.context();
                if (context != null) {
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable ignored) {
            }
        });
    }
}
