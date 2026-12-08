/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.extension.tiktok.zfeed;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * Pure Optical Liquid Glass surface & spring motion helper for Z-Feed TikTok Lite overlays.
 *
 * <p>Modeled on physical optical glass (Kyant0/AndroidLiquidGlass principles): calibrated smoked
 * translucency, directional top-left specular rim lighting, crisp hairline refraction edge,
 * subtle ambient depth shadow, zero neon, and spring-driven micro-interactions.
 */
public final class LiteLiquidGlass {
    private static final OvershootInterpolator SPRING = new OvershootInterpolator(1.35f);

    private LiteLiquidGlass() {
    }

    /** Creates an Optical Liquid Glass capsule or orb drawable with directional specular rim. */
    public static Drawable createGlassDrawable(Context context, float radiusDp, boolean elevated) {
        return new OpticalGlassDrawable(context, radiusDp, elevated);
    }

    /** Applies tactile spring press-down or bounce-back animation to any glass control. */
    public static void animatePress(View view, boolean pressed) {
        if (view == null) return;
        float targetScale = pressed ? 0.92f : 1.0f;
        float targetAlpha = pressed ? 1.0f : 0.92f;
        view.animate()
                .scaleX(targetScale)
                .scaleY(targetScale)
                .alpha(targetAlpha)
                .setDuration(pressed ? 110L : 240L)
                .setInterpolator(pressed ? null : SPRING)
                .start();
    }

    /** Smoothly pops a glass pill into view with spring scale. */
    public static void animateAppear(View view) {
        if (view == null) return;
        if (view.getVisibility() == View.VISIBLE && view.getAlpha() > 0.95f) return;
        view.setVisibility(View.VISIBLE);
        view.setAlpha(0f);
        view.setScaleX(0.88f);
        view.setScaleY(0.88f);
        view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(SPRING)
                .start();
    }

    /** Smoothly fades out a glass pill. */
    public static void animateDisappear(View view) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        view.animate()
                .alpha(0f)
                .scaleX(0.92f)
                .scaleY(0.92f)
                .setDuration(160L)
                .withEndAction(() -> {
                    view.setVisibility(View.GONE);
                    view.setAlpha(1f);
                    view.setScaleX(1f);
                    view.setScaleY(1f);
                })
                .start();
    }

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }

    /**
     * Multi-layer physical optical glass drawable:
     * 1) Calibrated smoked translucent fill (high legibility over bright or dark video frames)
     * 2) Subtle internal vertical ambient sheen (top luminous mist -> deep glass bottom)
     * 3) Directional specular rim highlight (top-left bright catchlight + bottom-right counter-rim)
     */
    private static final class OpticalGlassDrawable extends Drawable {
        private final float radiusPx;
        private final float strokePx;
        private final boolean elevated;
        private final RectF boundsF = new RectF();
        private final RectF innerF = new RectF();

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        OpticalGlassDrawable(Context context, float radiusDp, boolean elevated) {
            this.radiusPx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, radiusDp, context.getResources().getDisplayMetrics());
            this.strokePx = Math.max(1.5f, TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, 1.1f, context.getResources().getDisplayMetrics()));
            this.elevated = elevated;

            // Calibrated smoked optical glass base (neutral obsidian tint, zero purple/neon)
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(elevated ? 0xC812141A : 0x9912141A);

            sheenPaint.setStyle(Paint.Style.FILL);

            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(strokePx);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            float half = strokePx * 0.5f;
            boundsF.set(bounds.left + half, bounds.top + half, bounds.right - half, bounds.bottom - half);
            innerF.set(bounds.left + strokePx, bounds.top + strokePx, bounds.right - strokePx, bounds.bottom - strokePx);

            float w = Math.max(1f, boundsF.width());
            float h = Math.max(1f, boundsF.height());

            // Internal optical sheen: subtle light dispersion from top edge
            sheenPaint.setShader(new LinearGradient(
                    0f, boundsF.top,
                    0f, boundsF.top + h * 0.65f,
                    new int[]{0x28FFFFFF, 0x08FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f},
                    Shader.TileMode.CLAMP
            ));

            // Directional top-left specular rim highlight (Apple / AndroidLiquidGlass rim)
            rimPaint.setShader(new LinearGradient(
                    boundsF.left, boundsF.top,
                    boundsF.left + w, boundsF.top + h,
                    new int[]{
                            elevated ? 0x88FFFFFF : 0x70FFFFFF,
                            0x18FFFFFF,
                            0x0CFFFFFF,
                            elevated ? 0x42FFFFFF : 0x30FFFFFF
                    },
                    new float[]{0f, 0.36f, 0.68f, 1f},
                    Shader.TileMode.CLAMP
            ));
        }

        @Override
        public void draw(Canvas canvas) {
            float r = Math.min(radiusPx, Math.min(boundsF.width(), boundsF.height()) * 0.5f);
            canvas.drawRoundRect(boundsF, r, r, fillPaint);
            canvas.drawRoundRect(innerF, Math.max(0f, r - strokePx), Math.max(0f, r - strokePx), sheenPaint);
            canvas.drawRoundRect(boundsF, r, r, rimPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            sheenPaint.setAlpha(alpha);
            rimPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            sheenPaint.setColorFilter(colorFilter);
            rimPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Optional Android 12+ subtle elevation shadow styling. */
    public static void applyElevation(View view, Context context, float elevationDp) {
        if (view == null) return;
        view.setElevation(dp(context, elevationDp));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.setOutlineAmbientShadowColor(Color.argb(90, 0, 0, 0));
            view.setOutlineSpotShadowColor(Color.argb(140, 0, 0, 0));
        }
    }
}
