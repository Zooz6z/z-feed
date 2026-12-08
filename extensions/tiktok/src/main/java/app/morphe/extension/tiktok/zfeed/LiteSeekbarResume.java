/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.extension.tiktok.zfeed;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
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
 * Optical Liquid Glass interactive seekbar overlay + automatic playback resume after scrolling for TikTok Lite.
 *
 * <ul>
 *   <li>Only visible on the video feed; hides completely in Clear Display for pure screenshots.</li>
 *   <li>Swipe down on the seekbar to hide it smoothly; swipe up from the bottom edge to bring it back.</li>
 *   <li>Hides TikTok Lite's native SeekBar leaf underneath without touching VideoSeekBarMaskView.</li>
 * </ul>
 */
public final class LiteSeekbarResume {
    private static final String PREFS_NAME = "zfeed_lite_prefs";
    private static final String KEY_SEEKBAR = "lite_seekbar_enabled";
    private static final String KEY_HIDE_NATIVE = "lite_hide_native_seekbar";
    private static final String KEY_RESUME = "lite_resume_enabled";
    private static final String OVERLAY_TAG = "zfeed_lite_seekbar_overlay";
    private static final String PULL_ZONE_TAG = "zfeed_lite_seekbar_pull_zone";

    private static final int MAX_SAVED_VIDEOS = 250;
    private static final long MIN_SAVE_DURATION_MS = 5_000L;
    private static final long MIN_RESUME_POSITION_MS = 2_500L;
    private static final long END_MARGIN_MS = 2_000L;
    private static final long POLL_INTERVAL_MS = 250L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final OvershootInterpolator SPRING = new OvershootInterpolator(1.15f);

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
    private static volatile long lastPlaybackActiveMs;
    private static volatile boolean playbackPausedOrStopped;
    private static volatile boolean clearModeActive;
    private static volatile boolean collapsedByUser;
    private static volatile boolean userDragging;

    private static WeakReference<SeekBar> seekBarRef = new WeakReference<>(null);
    private static WeakReference<TextView> timePillRef = new WeakReference<>(null);
    private static WeakReference<View> overlayRootRef = new WeakReference<>(null);
    private static WeakReference<View> pullZoneRef = new WeakReference<>(null);
    private static WeakReference<View> quickButtonsRef = new WeakReference<>(null);
    private static WeakReference<View> barCapsuleRef = new WeakReference<>(null);

    private static final Runnable HIDE_PILL_TASK = () -> {
        TextView pill = timePillRef.get();
        if (pill != null && !userDragging) LiteLiquidGlass.animateDisappear(pill);
        View quick = quickButtonsRef.get();
        if (quick != null && !userDragging) LiteLiquidGlass.animateDisappear(quick);
        View capsule = barCapsuleRef.get();
        if (capsule != null && !userDragging) capsule.animate().alpha(0.72f).setDuration(220L).start();
    };

    private static final Runnable SYNC_TICK = new Runnable() {
        @Override
        public void run() {
            try {
                syncUiState();
            } catch (Throwable ignored) {
            }
            Activity act = currentActivity.get();
            if (act != null && !act.isFinishing() && !act.isDestroyed() && shouldShowOn(act)) {
                MAIN.postDelayed(this, POLL_INTERVAL_MS);
            }
        }
    };

    private LiteSeekbarResume() {
    }

    /** Rewritten at patch time by LiteSeekbarResumePatch to invoke Lite's player seek(float pct). */
    public static void seekPlayer(Object player, float percentage) {
        // Replaced by bytecode bridge
    }

    /** Rewritten at patch time to invoke player->infoProvider()->getCurrentPosition()J. */
    public static long getPositionMs(Object player) {
        long fallback = player == null ? 0L : -1L;
        return fallback < 0L ? 0L : fallback;
    }

    /** Rewritten at patch time to invoke player->infoProvider()->getDuration()J. */
    public static long getDurationMs(Object player) {
        long fallback = player == null ? 0L : -1L;
        return fallback < 0L ? 0L : fallback;
    }

    public static void capturePlayer(Object player) {
        if (player != null) {
            activePlayer = new WeakReference<>(player);
        }
    }

    /** Called by LiteFloatingShortcut when TikTok Lite enters or exits Clear Display. */
    public static void setClearModeActive(boolean active) {
        clearModeActive = active;
        MAIN.post(LiteSeekbarResume::syncUiState);
    }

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
                        MAIN.postDelayed(() -> {
                            attachOverlay(a);
                            restartSyncLoop();
                        }, 250);
                    }
                    @Override public void onActivityPaused(Activity a) {
                        MAIN.removeCallbacks(SYNC_TICK);
                    }
                    @Override public void onActivityStopped(Activity a) { }
                    @Override public void onActivitySaveInstanceState(Activity a, Bundle out) { }
                    @Override public void onActivityDestroyed(Activity a) { }
                });
            }
        }
        MAIN.postDelayed(() -> {
            attachOverlay(activity);
            restartSyncLoop();
        }, 350);
    }

    private static void restartSyncLoop() {
        MAIN.removeCallbacks(SYNC_TICK);
        MAIN.postDelayed(SYNC_TICK, POLL_INTERVAL_MS);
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
        if (enabled) collapsedByUser = false;
        Activity a = currentActivity.get();
        if (a != null) MAIN.post(() -> {
            attachOverlay(a);
            syncUiState();
        });
    }

    public static boolean isHideNativeSeekbarEnabled(Context context) {
        if (context == null) return true;
        return context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_HIDE_NATIVE, true);
    }

    public static void setHideNativeSeekbarEnabled(Context context, boolean enabled) {
        if (context == null) return;
        context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_HIDE_NATIVE, enabled).apply();
        MAIN.post(LiteSeekbarResume::syncUiState);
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

    public static void onPlaying(String sourceId) {
        playbackPausedOrStopped = false;
        lastPlaybackActiveMs = System.currentTimeMillis();
        if (sourceId == null || sourceId.isEmpty()) return;
        if (!sourceId.equals(currentVideoId)) {
            currentVideoId = sourceId;
            lastResumedVideoId = null;
        }
    }

    public static void onPausedOrStopped(String sourceId) {
        playbackPausedOrStopped = true;
    }

    public static void onCompleted(String sourceId) {
        if (sourceId == null || sourceId.isEmpty()) return;
        SAVED_POSITIONS.remove(sourceId);
        if (sourceId.equals(lastResumedVideoId)) {
            lastResumedVideoId = null;
        }
    }

    public static void onProgress(String sourceId, long positionMs, long durationMs) {
        if (sourceId == null || sourceId.isEmpty() || durationMs <= 0) return;

        playbackPausedOrStopped = false;
        lastPlaybackActiveMs = System.currentTimeMillis();

        if (!sourceId.equals(currentVideoId)) {
            currentVideoId = sourceId;
            lastResumedVideoId = null;
        }

        currentDurationMs = durationMs;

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
                            if (!clearModeActive && !collapsedByUser) {
                                showTransientPill("تم الاستكمال من " + formatTime(saved), 2100);
                            }
                            updateSeekBarProgress(saved, durationMs);
                        } catch (Throwable error) {
                            Logger.printException(() -> "Lite auto-resume seek failed", error);
                        }
                    });
                    return;
                }
            }
        }

        if (System.currentTimeMillis() < ignoreProgressUntilMs) return;

        currentPositionMs = positionMs;
        if (durationMs >= MIN_SAVE_DURATION_MS) {
            if (positionMs >= MIN_RESUME_POSITION_MS && positionMs < durationMs - END_MARGIN_MS) {
                SAVED_POSITIONS.put(sourceId, positionMs);
            } else if (positionMs >= durationMs - END_MARGIN_MS) {
                SAVED_POSITIONS.remove(sourceId);
            }
        }

        if (!userDragging) {
            MAIN.post(() -> updateSeekBarProgress(positionMs, durationMs));
        }
    }

    private static void collapseSeekbar(Activity activity) {
        collapsedByUser = true;
        userDragging = false;
        View overlay = overlayRootRef.get();
        View pullZone = pullZoneRef.get();
        if (overlay != null && overlay.getVisibility() == View.VISIBLE) {
            overlay.animate()
                    .translationY(LiteLiquidGlass.dp(activity, 70))
                    .alpha(0f)
                    .setDuration(200L)
                    .withEndAction(() -> {
                        overlay.setVisibility(View.GONE);
                        overlay.setTranslationY(0f);
                        overlay.setAlpha(1f);
                    })
                    .start();
        }
        if (pullZone != null && !clearModeActive) {
            pullZone.setVisibility(View.VISIBLE);
        }
    }

    private static void expandSeekbar(Activity activity) {
        collapsedByUser = false;
        View overlay = overlayRootRef.get();
        View pullZone = pullZoneRef.get();
        if (pullZone != null) pullZone.setVisibility(View.GONE);
        if (overlay != null && !clearModeActive && currentDurationMs > 0) {
            overlay.setVisibility(View.VISIBLE);
            overlay.setTranslationY(LiteLiquidGlass.dp(activity, 48));
            overlay.setAlpha(0f);
            overlay.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(260L)
                    .setInterpolator(SPRING)
                    .start();
            updateSeekBarProgress(currentPositionMs, currentDurationMs);
        }
    }

    private static void syncUiState() {
        Activity act = currentActivity.get();
        View overlay = overlayRootRef.get();
        View pullZone = pullZoneRef.get();
        if (act == null || act.isFinishing() || act.isDestroyed()) return;

        View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
        if (!(decor instanceof ViewGroup)) return;

        boolean seekEnabled = isSeekbarEnabled(act);
        boolean hideNative = seekEnabled && isHideNativeSeekbarEnabled(act);

        boolean[] feedVisibleResult = new boolean[]{false, false};
        scanNativeSeekbars((ViewGroup) decor, hideNative, feedVisibleResult);

        if (overlay == null) return;

        // Pure screenshot mode in Clear Display: hide everything completely
        if (clearModeActive || !seekEnabled || !shouldShowOn(act)) {
            overlay.setVisibility(View.GONE);
            if (pullZone != null) pullZone.setVisibility(View.GONE);
            return;
        }

        boolean foundNative = feedVisibleResult[0];
        boolean nativeShown = feedVisibleResult[1];
        long now = System.currentTimeMillis();
        boolean recentlyActive = !playbackPausedOrStopped && (now - lastPlaybackActiveMs < 1_800L);
        boolean onVideoFeed = foundNative ? nativeShown : recentlyActive;

        if (onVideoFeed && !userDragging && now >= ignoreProgressUntilMs) {
            Object player = activePlayer.get();
            if (player != null) {
                try {
                    long dur = getDurationMs(player);
                    long pos = getPositionMs(player);
                    if (dur > 0) {
                        currentDurationMs = dur;
                        if (pos >= 0 && pos <= dur) {
                            currentPositionMs = pos;
                            if (currentVideoId != null && dur >= MIN_SAVE_DURATION_MS) {
                                if (pos >= MIN_RESUME_POSITION_MS && pos < dur - END_MARGIN_MS) {
                                    SAVED_POSITIONS.put(currentVideoId, pos);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        if (onVideoFeed && currentDurationMs > 0) {
            if (collapsedByUser) {
                overlay.setVisibility(View.GONE);
                if (pullZone != null) pullZone.setVisibility(View.VISIBLE);
            } else {
                if (pullZone != null) pullZone.setVisibility(View.GONE);
                if (overlay.getVisibility() != View.VISIBLE) {
                    overlay.setVisibility(View.VISIBLE);
                }
                if (!userDragging) {
                    updateSeekBarProgress(currentPositionMs, currentDurationMs);
                }
            }
        } else if (!userDragging) {
            overlay.setVisibility(View.GONE);
            if (pullZone != null) pullZone.setVisibility(View.GONE);
        }
    }

    private static void scanNativeSeekbars(ViewGroup group, boolean hideNative, boolean[] outFeedState) {
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child == null || OVERLAY_TAG.equals(child.getTag()) || PULL_ZONE_TAG.equals(child.getTag())) {
                continue;
            }

            String clsName = child.getClass().getName();
            boolean isNativeMask = clsName.contains("VideoSeekBarMaskView") || clsName.contains("SeekBarMask");
            boolean isNativeSeek = child instanceof SeekBar;

            if (isNativeMask || isNativeSeek) {
                outFeedState[0] = true;
                if (child.isShown()) {
                    outFeedState[1] = true;
                }
            }
            // ONLY ever hide a leaf SeekBar (never a ViewGroup like VideoSeekBarMaskView!)
            if (isNativeSeek && !(child instanceof ViewGroup)) {
                int maxBarH = LiteLiquidGlass.dp(child.getContext(), 64);
                if (child.getHeight() <= maxBarH) {
                    if (hideNative) {
                        if (child.getAlpha() != 0f) child.setAlpha(0f);
                        child.setClickable(false);
                        child.setFocusable(false);
                    } else if (child.getAlpha() == 0f) {
                        child.setAlpha(1f);
                    }
                }
            }

            if (child instanceof ViewGroup) {
                scanNativeSeekbars((ViewGroup) child, hideNative, outFeedState);
            }
        }
    }

    private static void updateSeekBarProgress(long positionMs, long durationMs) {
        SeekBar bar = seekBarRef.get();
        if (bar == null || durationMs <= 0) return;
        int progress = (int) Math.max(0, Math.min(1000, (positionMs * 1000L) / durationMs));
        bar.setProgress(progress);
    }

    private static void seekByDelta(View chip, long deltaMs) {
        LiteLiquidGlass.animatePress(chip, true);
        MAIN.postDelayed(() -> LiteLiquidGlass.animatePress(chip, false), 110L);

        Object player = activePlayer.get();
        long dur = currentDurationMs;
        if (player == null || dur <= 0) return;
        long target = Math.max(0L, Math.min(dur - 500L, currentPositionMs + deltaMs));
        float pct = clampPct((target * 100f) / dur);
        currentPositionMs = target;
        ignoreProgressUntilMs = System.currentTimeMillis() + 700L;
        if (currentVideoId != null && dur >= MIN_SAVE_DURATION_MS) {
            SAVED_POSITIONS.put(currentVideoId, target);
        }
        try {
            seekPlayer(player, pct);
            updateSeekBarProgress(target, dur);
            showTransientPill(formatTime(target) + " / " + formatTime(dur), 1800);
        } catch (Throwable error) {
            Logger.printException(() -> "Lite quick seek failed", error);
        }
    }

    private static void showTransientPill(String text, long durationMs) {
        TextView pill = timePillRef.get();
        if (pill == null) return;
        pill.setText(text);
        LiteLiquidGlass.animateAppear(pill);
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
            View existingPull = root.findViewWithTag(PULL_ZONE_TAG);

            if (!shouldShowOn(activity) || !isSeekbarEnabled(activity)) {
                if (existing != null) root.removeView(existing);
                if (existingPull != null) root.removeView(existingPull);
                return;
            }
            if (existing != null) {
                existing.bringToFront();
                if (existingPull != null) existingPull.bringToFront();
                return;
            }

            // 1. Invisible bottom swipe-up pull zone (active ONLY when seekbar is swiped down / hidden)
            View pullZone = new View(activity);
            pullZone.setTag(PULL_ZONE_TAG);
            pullZone.setBackgroundColor(Color.TRANSPARENT);
            pullZone.setVisibility(View.GONE);
            final float swipeThreshold = LiteLiquidGlass.dp(activity, 22);
            final float[] pullDownY = new float[1];
            pullZone.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    pullDownY[0] = event.getRawY();
                    return true;
                } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE || event.getActionMasked() == MotionEvent.ACTION_UP) {
                    float dy = pullDownY[0] - event.getRawY();
                    if (dy > swipeThreshold) {
                        expandSeekbar(activity);
                        return true;
                    }
                }
                return false;
            });
            FrameLayout.LayoutParams pullLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, LiteLiquidGlass.dp(activity, 28));
            pullLp.gravity = Gravity.BOTTOM;
            pullLp.bottomMargin = LiteLiquidGlass.dp(activity, 54);
            root.addView(pullZone, pullLp);

            // 2. Main Liquid Glass Seekbar overlay container
            LinearLayout container = new LinearLayout(activity);
            container.setTag(OVERLAY_TAG);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setGravity(Gravity.CENTER_HORIZONTAL);
            container.setVisibility(View.GONE);

            TextView timePill = new TextView(activity);
            timePill.setTextColor(Color.WHITE);
            timePill.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            timePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            timePill.setPadding(LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 6),
                    LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 6));
            timePill.setBackground(LiteLiquidGlass.createGlassDrawable(activity, 18f, true));
            LiteLiquidGlass.applyElevation(timePill, activity, 8f);
            timePill.setVisibility(View.GONE);

            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pillLp.bottomMargin = LiteLiquidGlass.dp(activity, 6);
            container.addView(timePill, pillLp);

            LinearLayout quickGroup = new LinearLayout(activity);
            quickGroup.setOrientation(LinearLayout.HORIZONTAL);
            quickGroup.setGravity(Gravity.CENTER);
            quickGroup.setVisibility(View.GONE);

            TextView back10 = makeQuickChip(activity, "↺ -10s");
            back10.setOnClickListener(v -> seekByDelta(v, -10_000L));
            TextView fwd10 = makeQuickChip(activity, "+10s ↻");
            fwd10.setOnClickListener(v -> seekByDelta(v, 10_000L));

            quickGroup.addView(back10);
            quickGroup.addView(new View(activity), new LinearLayout.LayoutParams(LiteLiquidGlass.dp(activity, 12), 1));
            quickGroup.addView(fwd10);

            LinearLayout.LayoutParams quickLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            quickLp.bottomMargin = LiteLiquidGlass.dp(activity, 6);
            container.addView(quickGroup, quickLp);

            FrameLayout barCapsule = new FrameLayout(activity);
            barCapsule.setBackground(LiteLiquidGlass.createGlassDrawable(activity, 16f, false));
            barCapsule.setAlpha(0.72f);
            LiteLiquidGlass.applyElevation(barCapsule, activity, 6f);

            SeekBar seekBar = new SeekBar(activity);
            seekBar.setMax(1000);
            seekBar.setPadding(LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 8),
                    LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 8));
            seekBar.getProgressDrawable().setColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN);

            GradientDrawable thumb = new GradientDrawable();
            thumb.setShape(GradientDrawable.OVAL);
            thumb.setSize(LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 14));
            thumb.setColor(Color.WHITE);
            thumb.setStroke(LiteLiquidGlass.dp(activity, 1.5f), 0x80FFFFFF);
            seekBar.setThumb(thumb);
            seekBar.setThumbOffset(LiteLiquidGlass.dp(activity, 7));

            // Detect downward swipe on the SeekBar to smoothly hide it
            final float[] downXY = new float[2];
            final boolean[] swipedDown = new boolean[1];
            seekBar.setOnTouchListener((v, event) -> {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downXY[0] = event.getRawX();
                        downXY[1] = event.getRawY();
                        swipedDown[0] = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        float dx = Math.abs(event.getRawX() - downXY[0]);
                        float dy = event.getRawY() - downXY[1];
                        if (dy > swipeThreshold && dy > dx * 1.25f) {
                            swipedDown[0] = true;
                            collapseSeekbar(activity);
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        return swipedDown[0];
                    default:
                        return false;
                }
            });

            seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onStartTrackingTouch(SeekBar bar) {
                    if (swipedDown[0]) return;
                    userDragging = true;
                    MAIN.removeCallbacks(HIDE_PILL_TASK);
                    barCapsule.animate().alpha(1f).setDuration(150L).start();
                    long target = (bar.getProgress() * currentDurationMs) / 1000L;
                    timePill.setText(formatTime(target) + " / " + formatTime(currentDurationMs));
                    LiteLiquidGlass.animateAppear(timePill);
                    LiteLiquidGlass.animateAppear(quickGroup);
                }

                @Override
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (!fromUser || swipedDown[0] || currentDurationMs <= 0) return;
                    long target = (progress * currentDurationMs) / 1000L;
                    timePill.setText(formatTime(target) + " / " + formatTime(currentDurationMs));
                }

                @Override
                public void onStopTrackingTouch(SeekBar bar) {
                    userDragging = false;
                    if (swipedDown[0]) return;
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
                    MAIN.postDelayed(HIDE_PILL_TASK, 2400);
                }
            });

            barCapsule.addView(seekBar, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, LiteLiquidGlass.dp(activity, 32)));

            LinearLayout.LayoutParams capsuleLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            capsuleLp.leftMargin = LiteLiquidGlass.dp(activity, 14);
            capsuleLp.rightMargin = LiteLiquidGlass.dp(activity, 14);
            container.addView(barCapsule, capsuleLp);

            FrameLayout.LayoutParams rootLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rootLp.gravity = Gravity.BOTTOM;
            rootLp.bottomMargin = LiteLiquidGlass.dp(activity, 56);
            root.addView(container, rootLp);

            overlayRootRef = new WeakReference<>(container);
            pullZoneRef = new WeakReference<>(pullZone);
            seekBarRef = new WeakReference<>(seekBar);
            timePillRef = new WeakReference<>(timePill);
            quickButtonsRef = new WeakReference<>(quickGroup);
            barCapsuleRef = new WeakReference<>(barCapsule);
        } catch (Throwable error) {
            Logger.printException(() -> "Z-Feed Lite seekbar overlay attach failed", error);
        }
    }

    private static TextView makeQuickChip(Activity activity, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 5),
                LiteLiquidGlass.dp(activity, 14), LiteLiquidGlass.dp(activity, 5));
        tv.setBackground(LiteLiquidGlass.createGlassDrawable(activity, 14f, true));
        LiteLiquidGlass.applyElevation(tv, activity, 6f);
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
}
