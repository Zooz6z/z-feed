/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.patches.tiktok.zfeed

import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.extension.launcherOnCreates
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.tiktok.misc.settings.settingsPatch
import app.morphe.util.addInstruction

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/tiktok/zfeed/LiteFloatingShortcut;"

@Suppress("unused")
val liteFloatingShortcutPatch = bytecodePatch(
    name = "Z-Feed floating shortcut",
    description = "Adds a draggable in-app floating shortcut button inside TikTok Lite to open " +
        "Z-Feed settings with one tap, or long-press for quick seekbar and auto-resume controls.",
    default = true,
) {
    category("App")
    dependsOn(settingsPatch, sharedExtensionPatch)
    compatibleWith(AppCompatibilities.tiktokLite())

    execute {
        launcherOnCreates(AppCompatibilities.TIKTOK_LITE_PACKAGE).forEach { onCreate ->
            onCreate.addInstruction(
                0,
                "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS->install(Landroid/app/Activity;)V",
            )
        }
        println("[Z-Feed] Hooked TikTok Lite launcher activities for floating shortcut.")
    }
}
