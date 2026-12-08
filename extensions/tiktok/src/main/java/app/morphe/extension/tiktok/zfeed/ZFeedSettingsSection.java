/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.extension.tiktok.zfeed;

import android.content.Context;
import android.preference.PreferenceScreen;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.tiktok.settings.preference.SectionHeadingPreference;
import app.morphe.extension.tiktok.settings.preference.SettingsMenuPreference;

/**
 * Adds a dedicated "مميزات Z-Feed" section right at the top of the Settings master menu using
 * Hushfeed's official public SectionHeadingPreference + SettingsMenuPreference add-on contract.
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

            SectionHeadingPreference heading = new SectionHeadingPreference(context, "مميزات Z-Feed");
            heading.setKey("zfeed_section_heading");
            heading.setOrder(9990);
            screen.addPreference(heading);

            SettingsMenuPreference menu = new SettingsMenuPreference(
                    context,
                    "تحكم Z-Feed",
                    "الاختصار العائم، شريط التقدم السلس، إخفاء الشريط الأصلي، والاستكمال التلقائي",
                    SettingsMenuPreference.Icon.PLAYBACK,
                    preference -> {
                        LiteFloatingShortcut.openQuickSheet(context);
                        return true;
                    }
            );
            menu.setKey("zfeed_section_controls");
            menu.setOrder(9991);
            screen.addPreference(menu);
        } catch (Throwable error) {
            Logger.printException(() -> "Could not add Z-Feed settings section", error);
        }
    }
}
