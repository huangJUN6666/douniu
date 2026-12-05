package com.doudi.module.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * 激活状态指示器：一圈流动的绿色光弧 + 中心实心点。
 *
 * <p>替换掉原来那个静态的绿勾。TextView 只能换颜色和字，做不出「在跑」的感觉；
 * 这里用 SweepGradient 加旋转矩阵，画一条 280° 的渐变弧，让它匀速转，
 * 视觉上就是光在环上流。
 *
 * <p>没激活时降级成灰色静止环 —— 动效本身是「正在运行」的语义，别乱给。
 */
public final class FlowingBadge extends View {

    private static final int GREEN = 0xFF12B76A;

    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final RectF oval = new RectF();
    private final float stroke;

    private SweepGradient gradient;
    private ValueAnimator animator;
    private float angle;

    private final boolean active;

    /** 光环主色：默认绿。放在渐变英雄卡上时传白色，否则绿环压在红底上很脏。 */
    private final int color;

    public FlowingBadge(Context context, boolean active) {
        this(context, active, GREEN);
    }

    public FlowingBadge(Context context, boolean active, int color) {
        super(context);
        this.active = active;
        this.color = color;
        float density = getResources().getDisplayMetrics().density;
        stroke = 3f * density;

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(stroke);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(stroke);
        trackPaint.setColor(active ? withAlpha(color, 0x33) : 0x22FFFFFF);

        corePaint.setStyle(Paint.Style.FILL);
        corePaint.setColor(active ? color : 0xFF5A6470);

        if (active) {
            start();
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private void start() {
        animator = ValueAnimator.ofFloat(0f, 360f);
        animator.setDuration(1600L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                angle = (float) animation.getAnimatedValue();
                invalidate();
            }
        });
        animator.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = Math.min(cx, cy) - stroke;
        oval.set(cx - r, cy - r, cx + r, cy + r);

        // 底环：让「没转到的地方」也有个轮廓，不然看着像缺一块
        canvas.drawArc(oval, 0f, 360f, false, trackPaint);

        if (active) {
            if (gradient == null) {
                gradient = new SweepGradient(cx, cy,
                        new int[]{withAlpha(color, 0), color, withAlpha(color, 0),
                                color, withAlpha(color, 0)},
                        new float[]{0f, 0.18f, 0.36f, 0.54f, 0.72f});
            }
            matrix.setRotate(angle, cx, cy);
            gradient.setLocalMatrix(matrix);
            arcPaint.setShader(gradient);
            canvas.drawArc(oval, 0f, 280f, false, arcPaint);
        }

        // 中心点：激活时稍微呼吸一下
        float coreRadius = r * 0.30f;
        if (active) {
            double rad = Math.toRadians(angle);
            coreRadius += (float) (Math.sin(rad) * r * 0.06f);
        }
        canvas.drawCircle(cx, cy, coreRadius, corePaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        // 面板关掉就停，别让动画在后台转
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }
}
