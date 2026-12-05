package com.doudi.module.hook;

import com.doudi.module.Config;
import com.doudi.module.util.Logs;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 评论区图片保存（无水印）。
 *
 * <p>做法只有一句话：<b>把抖音读「下载地址」的地方，换成「原图地址」</b>。
 *
 * <p>为什么不去自己做保存：抖音的评论区图片长按本来就有「保存图片」，
 * 下载、存储权限、相册写入、进度提示全都做好了。我们要的只是让它拿到的
 * 地址不带水印 —— 一旦自己接管保存，就要重新处理 Android 8/9 的存储权限、
 * Android 10+ 的 MediaStore 待完成记录、失败回滚，等于把抖音已经做对的事
 * 再做一遍，还容易做出「相册里多一份」「权限弹两次」这种毛病。
 *
 * <p>字段怎么认：评论图片模型 {@code CommentImageStruct} 上有五个图片地址，
 * 名字分别是 {@code origin_url} / {@code crop_url} / {@code medium_url} /
 * {@code thumb_url} / {@code download_url}。它们都带 Gson 的
 * {@code @SerializedName}，所以<b>按注解取、不按字段名取</b> ——
 * 抖音的字段名是混淆的，注解值却是接口里的明文，换版本也不会失效。
 *
 * <p>哪个方法在读下载地址：不猜方法名（全是混淆的），改用「返回值是不是
 * 下载字段那一个对象」来认。同一个 {@code UrlModel} 实例被某个无参方法
 * 原样返回，那个方法就是下载地址的 getter，把返回值换成 origin 即可。
 * 这样连 dex 分析都不需要，也不怕抖音改方法名。
 */
public final class CommentImageSave {

    private static final String TAG = "DouDi/CommentImage";

    /** 评论图片模型。41.x 一直是这个全名，类名不混淆。 */
    private static final String[] IMAGE_STRUCTS = {
            "com.ss.android.ugc.aweme.comment.model.CommentImageStruct",
            "com.ss.android.ugc.aweme.comment.model.CommentImage",
            "com.ss.android.ugc.aweme.comment.model.CommentImageModel",
    };

    private static final String SERIALIZED = "com.google.gson.annotations.SerializedName";

    /** 开关缓存：getter 是热路径，不能每次都读 SharedPreferences。 */
    private static volatile boolean cachedOn;
    private static volatile long cachedAt;

    private CommentImageSave() {
    }

    public static void install(XposedModule module, ClassLoader loader) {
        try {
            Class<?> cls = findImageClass(loader);
            if (cls == null) {
                Logs.add("评论图片：没找到 CommentImageStruct，这个版本先不启用");
                return;
            }
            Field download = fieldBySerializedName(cls, "download_url");
            Field origin = fieldBySerializedName(cls, "origin_url");
            // 注解取不到就退一步按字段名认（万一某些版本没打注解）
            if (download == null) {
                download = fieldByLooseName(cls, "download");
            }
            if (origin == null) {
                origin = fieldByLooseName(cls, "origin");
            }
            if (download == null || origin == null) {
                Logs.add("评论图片：" + cls.getSimpleName() + " 上没找到 download_url / origin_url，跳过");
                return;
            }
            download.setAccessible(true);
            origin.setAccessible(true);
            final Field downloadField = download;
            final Field originField = origin;

            int hooked = 0;
            for (Method m : cls.getMethods()) {
                if (m.getParameterCount() != 0 || m.getDeclaringClass() == Object.class) {
                    continue;
                }
                Class<?> rt = m.getReturnType();
                // 只关心「返回对象」的取值方法，基本类型（宽高、id）不用看
                if (rt.isPrimitive() || rt == String.class) {
                    continue;
                }
                m.setAccessible(true);
                final Method target = m;
                try {
                    module.hook(m).intercept((XposedInterface.Chain chain) -> {
                        Object result = chain.proceed();
                        try {
                            if (result == null || !enabled()) {
                                return result;
                            }
                            Object self = chain.getThisObject();
                            if (self == null) {
                                return result;
                            }
                            // 认「这个方法读的是不是下载地址」：返回的就是那个字段实例
                            if (result != downloadField.get(self)) {
                                return result;
                            }
                            Object original = originField.get(self);
                            if (original == null || original == result) {
                                return result;
                            }
                            if (!hasUrl(original)) {
                                // 原图为空：保持原样（宁可存一张带水印的，也别让它保存失败）
                                return result;
                            }
                            Logs.add("评论图片：" + target.getName() + " 已换成原图 → "
                                    + brief(firstUrlOf(original)));
                            return original;
                        } catch (Throwable ignored) {
                            return result;
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {
                }
            }
            Logs.add("评论图片：已挂接 " + hooked + " 个取值方法（" + cls.getSimpleName()
                    + "  download=" + downloadField.getName()
                    + " origin=" + originField.getName() + "）");
        } catch (Throwable t) {
            Logs.error("评论图片挂接失败 " + t.getClass().getSimpleName());
        }
    }

    private static boolean enabled() {
        long now = System.currentTimeMillis();
        if (now - cachedAt < 3000L) {
            return cachedOn;
        }
        boolean on = Config.commentImageSave();
        cachedOn = on;
        cachedAt = now;
        return on;
    }

    private static Class<?> findImageClass(ClassLoader loader) {
        for (String name : IMAGE_STRUCTS) {
            try {
                return Class.forName(name, false, loader);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 按 Gson 的 {@code @SerializedName} 取值找字段 —— 混淆改不掉注解里的明文。 */
    private static Field fieldBySerializedName(Class<?> cls, String value) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                String name = serializedNameOf(f);
                if (value.equals(name)) {
                    return f;
                }
            }
        }
        return null;
    }

    private static String serializedNameOf(Field field) {
        try {
            for (Annotation a : field.getDeclaredAnnotations()) {
                Class<?> type = a.annotationType();
                if (!SERIALIZED.equals(type.getName())) {
                    continue;
                }
                Object v = type.getMethod("value").invoke(a);
                return v == null ? null : String.valueOf(v);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 兜底：字段名里带 origin / download 的那个（类型得是「带 urlList 的模型」）。 */
    private static Field fieldByLooseName(Class<?> cls, String keyword) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                String lower = f.getName().toLowerCase(Locale.ROOT);
                if (lower.contains(keyword) && !f.getType().isPrimitive()
                        && f.getType() != String.class) {
                    return f;
                }
            }
        }
        return null;
    }

    /** 这个 UrlModel 里到底有没有可用地址。 */
    private static boolean hasUrl(Object urlModel) {
        return firstUrlOf(urlModel) != null;
    }

    /** 取模型里的第一个 http 地址（urlList / downUrlList / uri 都可能装）。 */
    private static String firstUrlOf(Object urlModel) {
        try {
            for (Field f : urlModel.getClass().getDeclaredFields()) {
                String name = f.getName().toLowerCase(Locale.ROOT);
                if (!name.contains("url") && !name.equals("uri")) {
                    continue;
                }
                f.setAccessible(true);
                Object v = f.get(urlModel);
                if (v instanceof CharSequence && v.toString().startsWith("http")) {
                    return v.toString();
                }
                if (v instanceof java.util.Collection) {
                    for (Object item : (java.util.Collection<?>) v) {
                        if (item instanceof CharSequence
                                && item.toString().startsWith("http")) {
                            return item.toString();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 日志里只留地址的「文件名」部分，够认出是哪张图，又不刷屏。 */
    private static String brief(String url) {
        if (url == null) {
            return "(空)";
        }
        int q = url.indexOf('?');
        String path = q > 0 ? url.substring(0, q) : url;
        int slash = path.lastIndexOf('/');
        String tail = slash >= 0 ? path.substring(slash + 1) : path;
        return tail.length() > 48 ? tail.substring(0, 48) + "…" : tail;
    }

    /** 调试用：把模型上的字段名列出来（只在需要排查时调用）。 */
    static List<String> fieldNames(Class<?> cls) {
        List<String> names = new ArrayList<>();
        for (Field f : cls.getDeclaredFields()) {
            names.add(f.getName() + ":" + f.getType().getSimpleName());
        }
        return names;
    }
}
