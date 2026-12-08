/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.extension.tiktok.zfeed;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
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
 * In-app draggable floating shortcut button for TikTok Lite.
 *
 * <ul>
 *   <li>Single tap: opens Z-Feed Settings immediately from anywhere in TikTok Lite.</li>
 *   <li>Drag: repositions vertically and snaps to the left or right edge.</li>
 *   <li>Long press: opens a quick control dialog for Lite Seekbar, Auto-Resume, and shortcut visibility.</li>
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

            if (!shouldShowOn(activity) || !isEnabled(activity)) {
                if (existing != null) root.removeView(existing);
                return;
            }
            if (existing != null) {
                existing.bringToFront();
                return;
            }

            TextView badge = createBadgeView(activity);
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            int sizePx = dp(activity, 42);
            int marginPx = dp(activity, 8);
            SharedPreferences sp = prefs(activity);
            float yFraction = sp.getFloat(KEY_Y_FRACTION, 0.24f);
            boolean onRight = sp.getBoolean(KEY_ON_RIGHT, true);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sizePx, sizePx);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = onRight ? Math.max(marginPx, dm.widthPixels - sizePx - marginPx) : marginPx;
            lp.topMargin = Math.max(dp(activity, 64), Math.min(dm.heightPixels - dp(activity, 140), (int) (dm.heightPixels * yFraction)));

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
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setGravity(Gravity.CENTER);
        tv.setAlpha(0.86f);
        tv.setElevation(dp(activity, 8));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xB814161D);
        bg.setStroke(dp(activity, 1), 0x66FFFFFF);
        tv.setBackground(bg);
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
        final float touchSlop = dp(activity, 10);
        final float[] downRaw = new float[2];
        final int[] startMargin = new int[2];
        final boolean[] moved = new boolean[1];
        final boolean[] longPressed = new boolean[1];
        final Runnable longPressTask = () -> {
            if (!moved[0]) {
                longPressed[0] = true;
                showQuickMenu(activity);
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
                    v.setAlpha(1.0f);
                    MAIN.postDelayed(longPressTask, 480);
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
                        lp.topMargin = Math.max(dp(activity, 56), Math.min(dm.heightPixels - dp(activity, 120), (int) (startMargin[1] + dy)));
                        v.setLayoutParams(lp);
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    MAIN.removeCallbacks(longPressTask);
                    v.setAlpha(0.86f);
                    if (moved[0]) {
                        boolean snapRight = (lp.leftMargin + sizePx / 2) >= (dm.widthPixels / 2);
                        lp.leftMargin = snapRight ? (dm.widthPixels - sizePx - marginPx) : marginPx;
                        v.setLayoutParams(lp);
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

    private static void showQuickMenu(Activity activity) {
        try {
            LinearLayout container = new LinearLayout(activity);
            container.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(activity, 20);
            container.setPadding(pad, dp(activity, 12), pad, dp(activity, 8));

            Switch seekSwitch = makeSwitch(activity, "شريط التقدم السلس (Seekbar)", LiteSeekbarResume.isSeekbarEnabled(activity));
            seekSwitch.setOnCheckedChangeListener((b, checked) -> LiteSeekbarResume.setSeekbarEnabled(activity, checked));
            container.addView(seekSwitch);

            Switch resumeSwitch = makeSwitch(activity, "استكمال الفيديو بعد التمرير (Auto-Resume)", LiteSeekbarResume.isResumeEnabled(activity));
            resumeSwitch.setOnCheckedChangeListener((b, checked) -> LiteSeekbarResume.setResumeEnabled(activity, checked));
            container.addView(resumeSwitch);

            Switch shortcutSwitch = makeSwitch(activity, "إظهار الاختصار العائم", isEnabled(activity));
            shortcutSwitch.setOnCheckedChangeListener((b, checked) -> {
                setEnabled(activity, checked);
                if (!checked) {
                    Toast.makeText(activity, "تقدر تفتح " + BRAND_NAME + " من قائمة البروفايل أو أيقونة التطبيق", Toast.LENGTH_SHORT).show();
                }
            });
            container.addView(shortcutSwitch);

            new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(BRAND_NAME + " — تحكم سريع")
                    .setView(container)
                    .setPositiveButton("إعدادات " + BRAND_NAME + " الكاملة", (d, w) -> openFullSettings(activity))
                    .setNegativeButton("إغلاق", null)
                    .show();
        } catch (Throwable error) {
            Logger.printException(() -> "Could not show quick menu", error);
        }
    }

    private static Switch makeSwitch(Activity activity, String label, boolean checked) {
        Switch sw = new Switch(activity);
        sw.setText(label);
        sw.setChecked(checked);
        sw.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return sw;
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
