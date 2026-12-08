/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.patches.tiktok.zfeed

import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.misc.extension.launcherOnCreates
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.tiktok.misc.settings.settingsPatch
import app.morphe.util.addInstruction
import app.morphe.util.addInstructionsAtControlFlowLabel
import app.morphe.util.findInstructionIndicesReversedOrThrow
import com.android.tools.smali.dexlib2.Opcode

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/tiktok/zfeed/LiteFloatingShortcut;"
private const val SETTINGS_SECTION_CLASS =
    "Lapp/morphe/extension/tiktok/zfeed/ZFeedSettingsSection;"
private const val PREFERENCE_FRAGMENT_CLASS =
    "Lapp/morphe/extension/tiktok/settings/preference/TikTokPreferenceFragment;"

@Suppress("unused")
val liteFloatingShortcutPatch = bytecodePatch(
    name = "Z-Feed floating shortcut",
    description = "Adds a dedicated Z-Feed section in Settings and a toggleable Liquid Glass " +
        "floating shortcut inside TikTok Lite.",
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

        // Inject dedicated "مميزات Z-Feed" section at the top of TikTokPreferenceFragment.createMasterMenu
        val fragmentClass = mutableClassDefBy(PREFERENCE_FRAGMENT_CLASS)
        val createMasterMenu = fragmentClass.methods.firstOrNull { m ->
            m.name == "createMasterMenu" &&
                m.returnType == "V" &&
                m.parameterTypes.map(CharSequence::toString) == listOf(
                    "Landroid/content/Context;",
                    "Landroid/preference/PreferenceScreen;",
                )
        }
        if (createMasterMenu != null) {
            createMasterMenu.findInstructionIndicesReversedOrThrow { it.opcode == Opcode.RETURN_VOID }.forEach { index ->
                createMasterMenu.addInstructionsAtControlFlowLabel(
                    index,
                    "invoke-static/range { p1 .. p2 }, $SETTINGS_SECTION_CLASS->addTo(Landroid/content/Context;Landroid/preference/PreferenceScreen;)V",
                )
            }
            println("[Z-Feed] Added dedicated Z-Feed section to Settings screen.")
        }

        println("[Z-Feed] Hooked TikTok Lite launcher activities for floating shortcut.")
    }
}
