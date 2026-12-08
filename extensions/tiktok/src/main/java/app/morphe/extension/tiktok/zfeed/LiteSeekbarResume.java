/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.extension.tiktok.zfeed;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.tiktok.settings.HushfeedSettingsActivity;

/**
 * Smooth interactive seekbar overlay + automatic playback resume after scrolling for TikTok Lite.
 *
 * <p>Hooks into TikTok Lite's feed player interface (discovered structurally at patch time) and
 * {@code OnUIPlayListener} progress/playing/completed callbacks.
 */
public final class LiteSeekbarResume {
    private static final String PREFS_NAME = "zfeed_lite_prefs";
    private static final String KEY_SEEKBAR = "lite_seekbar_enabled";
    private static final String KEY_RESUME = "lite_resume_enabled";
    private static final String OVERLAY_TAG = "zfeed_lite_seekbar_overlay";

    private static final int MAX_SAVED_VIDEOS = 250;
    private static final long MIN_SAVE_DURATION_MS = 5_000L;
    private static final long MIN_RESUME_POSITION_MS = 2_500L;
    private static final long END_MARGIN_MS = 2_000L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);

    /** LRU cache mapping video sourceId -> last watched position in ms. */
    private static final Map<String, Long> SAVED_POSITIONS = Collections.synchronizedMap(
            new LinkedHashMap<String, Long>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_SAVED_VIDEOS;
                }
            }
    );

    private static volatile WeakReference<Object> activePlayer = new WeakReference<>(null);
    private static volatile WeakReference<Activity> currentActivity = new WeakReference<>(null);
    private static volatile String currentVideoId;
    private static volatile long currentPositionMs;
    private static volatile long currentDurationMs;
    private static volatile String lastResumedVideoId;
    private static volatile long ignoreProgressUntilMs;
    private static volatile boolean userDragging;

    private static WeakReference<SeekBar> seekBarRef = new WeakReference<>(null);
    private static WeakReference<TextView> timePillRef = new WeakReference<>(null);
    private static WeakReference<View> overlayRootRef = new WeakReference<>(null);
    private static WeakReference<View> quickButtonsRef = new WeakReference<>(null);

    private static final Runnable HIDE_PILL_TASK = () -> {
        TextView pill = timePillRef.get();
        if (pill != null && !userDragging) pill.setVisibility(View.GONE);
        View quick = quickButtonsRef.get();
        if (quick != null && !userDragging) quick.setVisibility(View.GONE);
    };

    private LiteSeekbarResume() {
    }

    /** Rewritten at patch time by LiteSeekbarResumePatch to invoke Lite's player seek(float pct). */
    public static void seekPlayer(Object player, float percentage) {
        // Replaced by bytecode bridge: check-cast + invoke-interface player->seek(F)V
    }

    /** Called by patch whenever Lite's FeedFragment calls resume/pause/setLoop on its player. */
    public static void capturePlayer(Object player) {
        if (player != null) {
            activePlayer = new WeakReference<>(player);
        }
    }

    /** Called from TikTok Lite's MainActivity.onCreate. */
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
                        MAIN.postDelayed(() -> attachOverlay(a), 300);
                    }
                    @Override public void onActivityPaused(Activity a) { }
                    @Override public void onActivityStopped(Activity a) { }
                    @Override public void onActivitySaveInstanceState(Activity a, Bundle out) { }
                    @Override public void onActivityDestroyed(Activity a) { }
                });
            }
        }
        MAIN.postDelayed(() -> attachOverlay(activity), 350);
    }

    public static boolean isSeekbarEnabled(Context context) {
        if (context == null) return true;
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_SEEKBAR, true);
    }

    public static void setSeekbarEnabled(Context context, boolean enabled) {
        if (context == null) return;
        context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SEEKBAR, enabled).apply();
        Activity a = currentActivity.get();
        if (a != null) MAIN.post(() -> attachOverlay(a));
    }

    public static boolean isResumeEnabled(Context context) {
        if (context == null) return true;
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_RESUME, true);
    }

    public static void setResumeEnabled(Context context, boolean enabled) {
        if (context == null) return;
        context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_RESUME, enabled).apply();
    }

    /** Hooked into OnUIPlayListener.onPlaying(String sourceId). */
    public static void onPlaying(String sourceId) {
        if (sourceId == null || sourceId.isEmpty()) return;
        if (!sourceId.equals(currentVideoId)) {
            currentVideoId = sourceId;
            lastResumedVideoId = null;
        }
    }

    /** Hooked into OnUIPlayListener.onPlayCompleted(String sourceId). */
    public static void onCompleted(String sourceId) {
        if (sourceId == null || sourceId.isEmpty()) return;
        SAVED_POSITIONS.remove(sourceId);
        if (sourceId.equals(lastResumedVideoId)) {
            lastResumedVideoId = null;
        }
    }

    /** Hooked into OnUIPlayListener.onPlayProgressChange(String sourceId, long posMs, long durMs). */
    public static void onProgress(String sourceId, long positionMs, long durationMs) {
        if (sourceId == null || sourceId.isEmpty() || durationMs <= 0) return;

        boolean videoChanged = !sourceId.equals(currentVideoId);
        if (videoChanged) {
            currentVideoId = sourceId;
            lastResumedVideoId = null;
        }

        currentDurationMs = durationMs;

        // Auto-resume if returning to a previously watched video near its start
        Activity act = currentActivity.get();
        if (isResumeEnabled(act) && !userDragging && durationMs >= MIN_SAVE_DURATION_MS) {
            Long saved = SAVED_POSITIONS.get(sourceId);
            if (saved != null
                    && saved >= MIN_RESUME_POSITION_MS
                    && saved < durationMs - END_MARGIN_MS
                    && positionMs < 2_500L
                    && !sourceId.equals(lastResumedVideoId)) {
                Object player = activePlayer.get();
                if (player != null) {
                    lastResumedVideoId = sourceId;
                    float pct = clampPct((saved * 100f) / durationMs);
                    ignoreProgressUntilMs = System.currentTimeMillis() + 900L;
                    currentPositionMs = saved;
                    MAIN.post(() -> {
                        try {
                            seekPlayer(player, pct);
                            showTransientPill("تم الاستكمال من " + formatTime(saved), 2000);
                            updateSeekBarUi(saved, durationMs);
                        } catch (Throwable error) {
                            Logger.printException(() -> "Lite auto-resume seek failed", error);
                        }
                    });
                    return;
                }
            }
        }

        if (System.currentTimeMillis() < ignoreProgressUntilMs) {
            return;
        }

        currentPositionMs = positionMs;

        // Save progress for future auto-resume
        if (durationMs >= MIN_SAVE_DURATION_MS) {
            if (positionMs >= MIN_RESUME_POSITION_MS && positionMs < durationMs - END_MARGIN_MS) {
                SAVED_POSITIONS.put(sourceId, positionMs);
            } else if (positionMs >= durationMs - END_MARGIN_MS) {
                SAVED_POSITIONS.remove(sourceId);
            }
        }

        if (!userDragging) {
            MAIN.post(() -> updateSeekBarUi(positionMs, durationMs));
        }
    }

    private static void updateSeekBarUi(long positionMs, long durationMs) {
        View root = overlayRootRef.get();
        SeekBar bar = seekBarRef.get();
        if (root == null || bar == null) return;
        Activity act = currentActivity.get();
        if (!isSeekbarEnabled(act) || durationMs <= 0) {
            root.setVisibility(View.GONE);
            return;
        }
        if (root.getVisibility() != View.VISIBLE) {
            root.setVisibility(View.VISIBLE);
        }
        int progress = (int) Math.max(0, Math.min(1000, (positionMs * 1000L) / durationMs));
        bar.setProgress(progress);
    }

    private static void seekByDelta(long deltaMs) {
        Object player = activePlayer.get();
        long dur = currentDurationMs;
        if (player == null || dur <= 0) return;
        long target = Math.max(0L, Math.min(dur - 500L, currentPositionMs + deltaMs));
        float pct = clampPct((target * 100f) / dur);
        currentPositionMs = target;
        ignoreProgressUntilMs = System.currentTimeMillis() + 700L;
        try {
            seekPlayer(player, pct);
            updateSeekBarUi(target, dur);
            showTransientPill(formatTime(target) + " / " + formatTime(dur), 1600);
        } catch (Throwable error) {
            Logger.printException(() -> "Lite quick seek failed", error);
        }
    }

    private static void showTransientPill(String text, long durationMs) {
        TextView pill = timePillRef.get();
        if (pill == null) return;
        pill.setText(text);
        pill.setVisibility(View.VISIBLE);
        MAIN.removeCallbacks(HIDE_PILL_TASK);
        MAIN.postDelayed(HIDE_PILL_TASK, durationMs);
    }

    private static boolean shouldShowOn(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        if (activity instanceof HushfeedSettingsActivity) return false;
        String name = activity.getClass().getName();
        return name.contains("MainActivity") || name.contains("Feed");
    }

    private static void attachOverlay(Activity activity) {
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (!(decor instanceof ViewGroup)) return;
            ViewGroup root = (ViewGroup) decor;
            View existing = root.findViewWithTag(OVERLAY_TAG);

            if (!shouldShowOn(activity) || !isSeekbarEnabled(activity)) {
                if (existing != null) root.removeView(existing);
                return;
            }
            if (existing != null) {
                existing.bringToFront();
                return;
            }

            LinearLayout container = new LinearLayout(activity);
            container.setTag(OVERLAY_TAG);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setGravity(Gravity.CENTER_HORIZONTAL);
            container.setVisibility(currentDurationMs > 0 ? View.VISIBLE : View.GONE);

            // Floating time preview pill + quick -10s / +10s row
            LinearLayout topRow = new LinearLayout(activity);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER);
            topRow.setPadding(0, 0, 0, dp(activity, 4));

            TextView back10 = makeQuickChip(activity, "-10s");
            back10.setOnClickListener(v -> seekByDelta(-10_000L));

            TextView timePill = new TextView(activity);
            timePill.setTextColor(Color.WHITE);
            timePill.setTypeface(Typeface.DEFAULT_BOLD);
            timePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            timePill.setPadding(dp(activity, 12), dp(activity, 5), dp(activity, 12), dp(activity, 5));
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setCornerRadius(dp(activity, 16));
            pillBg.setColor(0xCC14161D);
            pillBg.setStroke(dp(activity, 1), 0x44FFFFFF);
            timePill.setBackground(pillBg);
            timePill.setVisibility(View.GONE);

            TextView fwd10 = makeQuickChip(activity, "+10s");
            fwd10.setOnClickListener(v -> seekByDelta(10_000L));

            LinearLayout quickGroup = new LinearLayout(activity);
            quickGroup.setOrientation(LinearLayout.HORIZONTAL);
            quickGroup.setGravity(Gravity.CENTER);
            quickGroup.setVisibility(View.GONE);
            quickGroup.addView(back10);
            LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(dp(activity, 10), 1);
            quickGroup.addView(new View(activity), spacer);
            quickGroup.addView(fwd10);

            topRow.addView(timePill);
            container.addView(topRow);
            container.addView(quickGroup);

            // Smooth, easy-to-grab SeekBar (generous 32dp vertical touch zone)
            SeekBar seekBar = new SeekBar(activity);
            seekBar.setMax(1000);
            seekBar.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 10));
            seekBar.getProgressDrawable().setColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN);

            GradientDrawable thumb = new GradientDrawable();
            thumb.setShape(GradientDrawable.OVAL);
            thumb.setSize(dp(activity, 14), dp(activity, 14));
            thumb.setColor(Color.WHITE);
            thumb.setStroke(dp(activity, 2), 0xAA000000);
            seekBar.setThumb(thumb);
            seekBar.setThumbOffset(dp(activity, 7));

            seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onStartTrackingTouch(SeekBar bar) {
                    userDragging = true;
                    MAIN.removeCallbacks(HIDE_PILL_TASK);
                    timePill.setVisibility(View.VISIBLE);
                    quickGroup.setVisibility(View.VISIBLE);
                    long target = (bar.getProgress() * currentDurationMs) / 1000L;
                    timePill.setText(formatTime(target) + " / " + formatTime(currentDurationMs));
                }

                @Override
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (!fromUser || currentDurationMs <= 0) return;
                    long target = (progress * currentDurationMs) / 1000L;
                    timePill.setText(formatTime(target) + " / " + formatTime(currentDurationMs));
                }

                @Override
                public void onStopTrackingTouch(SeekBar bar) {
                    userDragging = false;
                    Object player = activePlayer.get();
                    long dur = currentDurationMs;
                    if (player != null && dur > 0) {
                        float pct = clampPct(bar.getProgress() / 10f);
                        long target = (bar.getProgress() * dur) / 1000L;
                        currentPositionMs = target;
                        ignoreProgressUntilMs = System.currentTimeMillis() + 800L;
                        if (currentVideoId != null && dur >= MIN_SAVE_DURATION_MS) {
                            SAVED_POSITIONS.put(currentVideoId, target);
                        }
                        try {
                            seekPlayer(player, pct);
                        } catch (Throwable error) {
                            Logger.printException(() -> "Lite seekbar seek failed", error);
                        }
                    }
                    MAIN.removeCallbacks(HIDE_PILL_TASK);
                    MAIN.postDelayed(HIDE_PILL_TASK, 2200);
                }
            });

            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 34));
            container.addView(seekBar, barLp);

            FrameLayout.LayoutParams rootLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rootLp.gravity = Gravity.BOTTOM;
            // Sits cleanly right above TikTok Lite's bottom navigation bar
            rootLp.bottomMargin = dp(activity, 54);
            root.addView(container, rootLp);

            overlayRootRef = new WeakReference<>(container);
            seekBarRef = new WeakReference<>(seekBar);
            timePillRef = new WeakReference<>(timePill);
            quickButtonsRef = new WeakReference<>(quickGroup);
        } catch (Throwable error) {
            Logger.printException(() -> "Z-Feed Lite seekbar overlay attach failed", error);
        }
    }

    private static TextView makeQuickChip(Activity activity, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(dp(activity, 12), dp(activity, 4), dp(activity, 12), dp(activity, 4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(activity, 12));
        bg.setColor(0xB814161D);
        bg.setStroke(dp(activity, 1), 0x44FFFFFF);
        tv.setBackground(bg);
        return tv;
    }

    private static float clampPct(float pct) {
        if (pct < 0f) return 0f;
        if (pct > 99.5f) return 99.5f;
        return pct;
    }

    private static String formatTime(long ms) {
        if (ms < 0) ms = 0;
        long totalSec = ms / 1000L;
        long mins = totalSec / 60L;
        long secs = totalSec % 60L;
        return String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
