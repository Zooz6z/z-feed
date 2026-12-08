/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.extension.tiktok.zfeed;

import android.content.Context;
import android.preference.Preference;
import android.preference.PreferenceScreen;
import android.preference.SwitchPreference;

import app.morphe.extension.shared.Logger;
import android.preference.PreferenceCategory;

/**
 * Adds a dedicated "مميزات Z-Feed" section right at the top of the Settings screen so all
 * custom Z-Feed TikTok Lite features live in their own clean section.
 */
@SuppressWarnings("deprecation")
public final class ZFeedSettingsSection {
    private ZFeedSettingsSection() {
    }

    /** Hooked at the end of TikTokPreferenceFragment.createMasterMenu(Context, PreferenceScreen). */
    public static void addTo(Context context, PreferenceScreen screen) {
        if (context == null || screen == null) return;
        try {
            if (screen.findPreference("zfeed_section_heading") != null) return;

            PreferenceCategory heading = new PreferenceCategory(context); heading.setTitle("\u0645\u0645\u064A\u0632\u0627\u062A Z-Feed");
            heading.setKey("zfeed_section_heading");
            heading.setOrder(9990);
            screen.addPreference(heading);

            SwitchPreference shortcutPref = new SwitchPreference(context);
            shortcutPref.setKey("zfeed_pref_floating_shortcut");
            shortcutPref.setTitle("إظهار الاختصار العائم (Z)");
            shortcutPref.setSummary("إظهار أو إخفاء زر Z الزجاجي العائم جوه الفيديوهات");
            shortcutPref.setChecked(LiteFloatingShortcut.isEnabled(context));
            shortcutPref.setPersistent(false);
            shortcutPref.setOrder(9991);
            shortcutPref.setOnPreferenceChangeListener((pref, newVal) -> {
                boolean enabled = Boolean.TRUE.equals(newVal);
                LiteFloatingShortcut.setEnabled(context, enabled);
                return true;
            });
            screen.addPreference(shortcutPref);

            SwitchPreference seekbarPref = new SwitchPreference(context);
            seekbarPref.setKey("zfeed_pref_lite_seekbar");
            seekbarPref.setTitle("شريط التقدم السلس (Liquid Glass)");
            seekbarPref.setSummary("شريط تقديم وترجيع زجاجي سلس يظهر على الفيديوهات فقط مع -10s / +10s");
            seekbarPref.setChecked(LiteSeekbarResume.isSeekbarEnabled(context));
            seekbarPref.setPersistent(false);
            seekbarPref.setOrder(9992);
            seekbarPref.setOnPreferenceChangeListener((pref, newVal) -> {
                boolean enabled = Boolean.TRUE.equals(newVal);
                LiteSeekbarResume.setSeekbarEnabled(context, enabled);
                return true;
            });
            screen.addPreference(seekbarPref);

            SwitchPreference hideNativePref = new SwitchPreference(context);
            hideNativePref.setKey("zfeed_pref_hide_native_seekbar");
            hideNativePref.setTitle("إخفاء شريط التقدم الأصلي لتيك توك");
            hideNativePref.setSummary("يخفي شريط TikTok Lite الأصلي عشان ميظهرش تحت شريط Z-Feed");
            hideNativePref.setChecked(LiteSeekbarResume.isHideNativeSeekbarEnabled(context));
            hideNativePref.setPersistent(false);
            hideNativePref.setOrder(9993);
            hideNativePref.setOnPreferenceChangeListener((pref, newVal) -> {
                boolean enabled = Boolean.TRUE.equals(newVal);
                LiteSeekbarResume.setHideNativeSeekbarEnabled(context, enabled);
                return true;
            });
            screen.addPreference(hideNativePref);

            SwitchPreference resumePref = new SwitchPreference(context);
            resumePref.setKey("zfeed_pref_lite_resume");
            resumePref.setTitle("استكمال الفيديو تلقائيًا بعد التمرير");
            resumePref.setSummary("يرجّعك لنفس الثانية اللي وقفت عندها لو قلبت الفيديو بالغلط ورجعتله");
            resumePref.setChecked(LiteSeekbarResume.isResumeEnabled(context));
            resumePref.setPersistent(false);
            resumePref.setOrder(9994);
            resumePref.setOnPreferenceChangeListener((pref, newVal) -> {
                boolean enabled = Boolean.TRUE.equals(newVal);
                LiteSeekbarResume.setResumeEnabled(context, enabled);
                return true;
            });
            screen.addPreference(resumePref);
        } catch (Throwable error) {
            Logger.printException(() -> "Could not add Z-Feed settings section", error);
        }
    }
}
