package com.doudi.module.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

/**
 * 模块自带图标的取用入口，带「拿不到就自己画」的兜底。
 *
 * <p>正常安装时图标从模块自己的包上下文里取。但免 root 版是 LSPatch 把模块塞进宿主 APK 的，
 * 设备上根本没有 com.doudi.module 这个包，{@code createPackageContext} 必然抛异常。
 * 早期没兜底时，宿主机内面板上五个牛头会变成五块空白白板——不崩，但很难看。
 *
 * <p>这里的策略是：能取就取真图，取不到就用「首字 + 品牌色圆角块」现画一张，
 * 尺寸、圆角、居中方式都按真图的规格来，换下来不突兀。二维码这类必须是真的图，返回 null，
 * 由调用方自己显示占位。
 */
public final class ModuleArt {

    private static final String MODULE_PACKAGE = "com.doudi.module";

    private ModuleArt() {
    }

    /** 取图标；真图拿不到时返回手绘的替代品，二维码类拿不到就返回 null。 */
    public static Drawable get(Context ctx, String name) {
        Drawable real = fromModule(ctx, name);
        return real != null ? real : fallback(ctx, name);
    }

    /** 只从模块包里取，不做兜底。 */
    public static Drawable fromModule(Context ctx, String name) {
        try {
            Context moduleContext = ctx.createPackageContext(
                    MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
            int id = moduleContext.getResources().getIdentifier(name, "drawable", MODULE_PACKAGE);
            if (id != 0) {
                Drawable d = moduleContext.getDrawable(id);
                if (d != null) {
                    return d;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            android.content.res.Resources res = ctx.getPackageManager()
                    .getResourcesForApplication(MODULE_PACKAGE);
            int id = res.getIdentifier(name, "drawable", MODULE_PACKAGE);
            if (id != 0) {
                return res.getDrawable(id, null);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 手绘替代图。
     *
     * @return 二维码类资源返回 null（假的二维码比没有更糟），其余返回圆角块。
     */
    public static Drawable fallback(Context ctx, String name) {
        String label = labelOf(name);
        if (label == null) {
            return null;
        }
        return letterTile(ctx, label, colorOf(name), dp(ctx, 64));
    }

    private static String labelOf(String name) {
        if (name == null) {
            return null;
        }
        switch (name) {
            case "ic_doudi":
            case "niu_doudi":
                return "抖";
            case "niu_q":
                return "Q";
            case "niu_b":
                return "B";
            case "niu_w":
                return "W";
            case "niu_wb":
                return "WB";
            case "fatfish_pet":
                return "鱼";
            default:
                // reward_qr / qr_group 等需要真实二维码，不做替代
                return null;
        }
    }

    private static int colorOf(String name) {
        if (name == null) {
            return 0xFF16181C;
        }
        switch (name) {
            case "niu_q":
                return 0xFF2F6BFF;
            case "niu_b":
                return 0xFFFB7299;
            case "niu_w":
                return 0xFF07C160;
            case "niu_wb":
                return 0xFFF5A623;
            case "fatfish_pet":
                return 0xFF157A72;
            default:
                return 0xFF16181C;
        }
    }

    /** 品牌色圆角块 + 白色字，规格和真图标一致（正方形、圆角 28%）。 */
    private static Drawable letterTile(Context ctx, String label, int color, int size) {
        int w = size <= 0 ? 64 : size;
        Bitmap bmp = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);

        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(color);
        float radius = w * 0.28f;
        canvas.drawRoundRect(new RectF(0, 0, w, w), radius, radius, bg);

        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(0xFFFFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextSize(w * (label.length() > 1 ? 0.34f : 0.44f));
        Paint.FontMetrics fm = text.getFontMetrics();
        canvas.drawText(label, w / 2f, w / 2f - (fm.ascent + fm.descent) / 2f, text);

        BitmapDrawable drawable = new BitmapDrawable(ctx.getResources(), bmp);
        drawable.setTargetDensity(ctx.getResources().getDisplayMetrics());
        return drawable;
    }

    private static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }
}
