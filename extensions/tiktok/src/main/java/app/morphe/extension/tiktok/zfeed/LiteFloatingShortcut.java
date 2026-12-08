/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.extension.tiktok.zfeed;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.tiktok.settings.HushfeedSettingsActivity;

/**
 * In-app Optical Liquid Glass floating shortcut button & Quick Control Sheet for TikTok Lite.
 *
 * <ul>
 *   <li>Single tap: opens Z-Feed Settings immediately from anywhere in TikTok Lite.</li>
 *   <li>Drag: repositions smoothly with spring snap to the left or right edge.</li>
 *   <li>Long press: opens a translucent Optical Liquid Glass quick control card over the video.</li>
 * </ul>
 */
public final class LiteFloatingShortcut {
    private static final String BRAND_NAME = "Z-Feed";
    private static final String BADGE_TEXT = "Z";
    private static final String PREFS_NAME = "zfeed_lite_prefs";
    private static final String KEY_ENABLED = "floating_shortcut_enabled";
    private static final String KEY_Y_FRACTION = "floating_shortcut_y";
    private static final String KEY_ON_RIGHT = "floating_shortcut_right";
    private static final String VIEW_TAG = "zfeed_floating_shortcut_btn";
    private static final String SETTINGS_ACTION = "morphe_settings";

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> currentActivity = new WeakReference<>(null);
    private static volatile boolean clearModeActive;

    /** Called by patch whenever TikTok Lite enters or exits Clear Display. */
    public static void onClearModeState(Object state) {
        boolean open = state != null && "OPEN".equalsIgnoreCase(String.valueOf(state));
        clearModeActive = open;
        LiteSeekbarResume.setClearModeActive(open);
        Activity a = currentActivity.get();
        if (a != null && !a.isFinishing()) {
            MAIN.post(() -> attachOrUpdate(a));
        }
    }

    private LiteFloatingShortcut() {
    }

    /** Called from TikTok Lite's launcher / home MainActivity.onCreate. */
    public static void install(Activity activity) {
        if (activity == null) return;
        currentActivity = new WeakReference<>(activity);
        if (INSTALLED.compareAndSet(false, true)) {
            Application app = activity.getApplication();
            if (app != null) {
                app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                    @Override public void onActivityCreated(Activity a, Bundle state) { }
                    @Override public void onActivityStarted(Activity a) { }
                    @Override public void onActivityResumed(Activity a) {
                        currentActivity = new WeakReference<>(a);
                        MAIN.postDelayed(() -> attachOrUpdate(a), 250);
                    }
                    @Override public void onActivityPaused(Activity a) { }
                    @Override public void onActivityStopped(Activity a) { }
                    @Override public void onActivitySaveInstanceState(Activity a, Bundle out) { }
                    @Override public void onActivityDestroyed(Activity a) { }
                });
            }
        }
        MAIN.postDelayed(() -> attachOrUpdate(activity), 350);
    }

    public static boolean isEnabled(Context context) {
        if (context == null) return true;
        return prefs(context).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context context, boolean enabled) {
        if (context == null) return;
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply();
        Activity a = currentActivity.get();
        if (a != null && !a.isFinishing()) {
            MAIN.post(() -> attachOrUpdate(a));
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static boolean shouldShowOn(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        if (activity instanceof HushfeedSettingsActivity) return false;
        String name = activity.getClass().getName();
        return name.contains("MainActivity") || name.contains("Feed");
    }

    private static void attachOrUpdate(Activity activity) {
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (!(decor instanceof ViewGroup)) return;
            ViewGroup root = (ViewGroup) decor;
            View existing = root.findViewWithTag(VIEW_TAG);

            if (!shouldShowOn(activity) || !isEnabled(activity) || clearModeActive) {
                if (existing != null) root.removeView(existing);
                return;
            }
            if (existing != null) {
                existing.bringToFront();
                return;
            }

            TextView badge = createBadgeView(activity);
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int sizePx = LiteLiquidGlass.dp(activity, 44);
            int marginPx = LiteLiquidGlass.dp(activity, 10);
            SharedPreferences sp = prefs(activity);
            float yFraction = sp.getFloat(KEY_Y_FRACTION, 0.24f);
            boolean onRight = sp.getBoolean(KEY_ON_RIGHT, true);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sizePx, sizePx);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = onRight ? Math.max(marginPx, dm.widthPixels - sizePx - marginPx) : marginPx;
            lp.topMargin = Math.max(LiteLiquidGlass.dp(activity, 64),
                    Math.min(dm.heightPixels - LiteLiquidGlass.dp(activity, 140), (int) (dm.heightPixels * yFraction)));

            attachDragAndTapHandlers(activity, badge, lp, sizePx, marginPx, dm);
            root.addView(badge, lp);
        } catch (Throwable error) {
            Logger.printException(() -> "Z-Feed floating shortcut attach failed", error);
        }
    }

    private static TextView createBadgeView(Activity activity) {
        TextView tv = new TextView(activity);
        tv.setTag(VIEW_TAG);
        tv.setText(BADGE_TEXT);
        tv.setTextColor(Color.WHITE);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setGravity(Gravity.CENTER);
        tv.setAlpha(0.92f);
        tv.setBackground(LiteLiquidGlass.createGlassDrawable(activity, 22f, true));
        LiteLiquidGlass.applyElevation(tv, activity, 10f);
        return tv;
    }

    private static void attachDragAndTapHandlers(
            Activity activity,
            View view,
            FrameLayout.LayoutParams lp,
            int sizePx,
            int marginPx,
            DisplayMetrics dm
    ) {
        final float touchSlop = LiteLiquidGlass.dp(activity, 10);
        final float[] downRaw = new float[2];
        final int[] startMargin = new int[2];
        final boolean[] moved = new boolean[1];
        final boolean[] longPressed = new boolean[1];
        final Runnable longPressTask = () -> {
            if (!moved[0]) {
                longPressed[0] = true;
                LiteLiquidGlass.animatePress(view, false);
                showLiquidGlassQuickSheet(activity);
            }
        };

        view.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRaw[0] = event.getRawX();
                    downRaw[1] = event.getRawY();
                    startMargin[0] = lp.leftMargin;
                    startMargin[1] = lp.topMargin;
                    moved[0] = false;
                    longPressed[0] = false;
                    LiteLiquidGlass.animatePress(v, true);
                    MAIN.postDelayed(longPressTask, 450);
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - downRaw[0];
                    float dy = event.getRawY() - downRaw[1];
                    if (Math.hypot(dx, dy) > touchSlop) {
                        moved[0] = true;
                        MAIN.removeCallbacks(longPressTask);
                    }
                    if (moved[0]) {
                        lp.leftMargin = Math.max(marginPx, Math.min(dm.widthPixels - sizePx - marginPx, (int) (startMargin[0] + dx)));
                        lp.topMargin = Math.max(LiteLiquidGlass.dp(activity, 56),
                                Math.min(dm.heightPixels - LiteLiquidGlass.dp(activity, 120), (int) (startMargin[1] + dy)));
                        v.setLayoutParams(lp);
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    MAIN.removeCallbacks(longPressTask);
                    LiteLiquidGlass.animatePress(v, false);
                    if (moved[0]) {
                        boolean snapRight = (lp.leftMargin + sizePx / 2) >= (dm.widthPixels / 2);
                        int targetX = snapRight ? (dm.widthPixels - sizePx - marginPx) : marginPx;
                        int deltaX = targetX - lp.leftMargin;
                        lp.leftMargin = targetX;
                        v.setLayoutParams(lp);
                        v.setTranslationX(-deltaX);
                        v.animate()
                                .translationX(0f)
                                .setDuration(260L)
                                .setInterpolator(new OvershootInterpolator(1.1f))
                                .start();

                        float yFrac = Math.max(0.08f, Math.min(0.82f, lp.topMargin / (float) Math.max(1, dm.heightPixels)));
                        prefs(activity).edit()
                                .putBoolean(KEY_ON_RIGHT, snapRight)
                                .putFloat(KEY_Y_FRACTION, yFrac)
                                .apply();
                    } else if (!longPressed[0] && event.getActionMasked() == MotionEvent.ACTION_UP) {
                        openFullSettings(activity);
                    }
                    return true;
                default:
                    return false;
            }
        });
    }

    public static void openFullSettings(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, HushfeedSettingsActivity.class)
                    .setAction(SETTINGS_ACTION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable error) {
            Logger.printException(() -> "Could not open " + BRAND_NAME + " settings", error);
        }
    }

    public static void openQuickSheet(Context context) {
        Activity host = (context instanceof Activity) ? (Activity) context : currentActivity.get();
        if (host != null && !host.isFinishing() && !host.isDestroyed()) {
            MAIN.post(() -> showLiquidGlassQuickSheet(host));
        }
    }

    private static void showLiquidGlassQuickSheet(Activity activity) {
        try {
            Dialog dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            if (dialog.getWindow() != null) {
                dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            }

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            int pad = LiteLiquidGlass.dp(activity, 20);
            card.setPadding(pad, LiteLiquidGlass.dp(activity, 18), pad, LiteLiquidGlass.dp(activity, 16));
            card.setBackground(LiteLiquidGlass.createGlassDrawable(activity, 24f, true));
            LiteLiquidGlass.applyElevation(card, activity, 16f);

            TextView title = new TextView(activity);
            title.setText(BRAND_NAME + "  •  تحكم سريع");
            title.setTextColor(Color.WHITE);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            title.setPadding(0, 0, 0, LiteLiquidGlass.dp(activity, 12));
            card.addView(title);

            Switch seekSwitch = makeSwitch(activity, "شريط التقدم السلس (Liquid Glass)", LiteSeekbarResume.isSeekbarEnabled(activity));
            seekSwitch.setOnCheckedChangeListener((b, checked) -> LiteSeekbarResume.setSeekbarEnabled(activity, checked));
            card.addView(seekSwitch);

            Switch hideNativeSwitch = makeSwitch(activity, "إخفاء شريط التقدم الأصلي لتيك توك", LiteSeekbarResume.isHideNativeSeekbarEnabled(activity));
            hideNativeSwitch.setOnCheckedChangeListener((b, checked) -> LiteSeekbarResume.setHideNativeSeekbarEnabled(activity, checked));
            card.addView(hideNativeSwitch);

            Switch resumeSwitch = makeSwitch(activity, "استكمال الفيديو تلقائيًا بعد التمرير", LiteSeekbarResume.isResumeEnabled(activity));
            resumeSwitch.setOnCheckedChangeListener((b, checked) -> LiteSeekbarResume.setResumeEnabled(activity, checked));
            card.addView(resumeSwitch);

            Switch shortcutSwitch = makeSwitch(activity, "إظهار الاختصار العائم", isEnabled(activity));
            shortcutSwitch.setOnCheckedChangeListener((b, checked) -> {
                setEnabled(activity, checked);
                if (!checked) {
                    Toast.makeText(activity, "تقدر تفتح " + BRAND_NAME + " من قائمة البروفايل أو أيقونة التطبيق", Toast.LENGTH_SHORT).show();
                }
            });
            card.addView(shortcutSwitch);

            LinearLayout actions = new LinearLayout(activity);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.END);
            actions.setPadding(0, LiteLiquidGlass.dp(activity, 14), 0, 0);

            TextView closeBtn = makeGlassButton(activity, "إغلاق", false);
            closeBtn.setOnClickListener(v -> dialog.dismiss());

            TextView openBtn = makeGlassButton(activity, "إعدادات " + BRAND_NAME, true);
            openBtn.setOnClickListener(v -> {
                dialog.dismiss();
                openFullSettings(activity);
            });

            actions.addView(closeBtn);
            actions.addView(new View(activity), new LinearLayout.LayoutParams(LiteLiquidGlass.dp(activity, 10), 1));
            actions.addView(openBtn);
            card.addView(actions);

            FrameLayout wrapper = new FrameLayout(activity);
            int margin = LiteLiquidGlass.dp(activity, 18);
            wrapper.setPadding(margin, margin, margin, margin);
            wrapper.addView(card, new FrameLayout.LayoutParams(
                    LiteLiquidGlass.dp(activity, 310), ViewGroup.LayoutParams.WRAP_CONTENT));

            dialog.setContentView(wrapper);
            dialog.show();
            LiteLiquidGlass.animateAppear(card);
        } catch (Throwable error) {
            Logger.printException(() -> "Could not show Liquid Glass quick menu", error);
        }
    }

    private static Switch makeSwitch(Activity activity, String label, boolean checked) {
        Switch sw = new Switch(activity);
        sw.setText(label);
        sw.setTextColor(0xF0FFFFFF);
        sw.setChecked(checked);
        sw.setPadding(0, LiteLiquidGlass.dp(activity, 10), 0, LiteLiquidGlass.dp(activity, 10));
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return sw;
    }

    private static TextView makeGlassButton(Activity activity, String text, boolean primary) {
        TextView btn = new TextView(activity);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setTypeface(primary ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btn.setPadding(LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 8),
                LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 8));
        btn.setBackground(LiteLiquidGlass.createGlassDrawable(activity, 14f, primary));
        return btn;
    }
}
