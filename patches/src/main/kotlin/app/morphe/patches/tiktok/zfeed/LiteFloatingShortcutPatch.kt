/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.patches.tiktok.zfeed

import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.interaction.cleardisplay.findLiteClearSwitch
import app.morphe.patches.tiktok.misc.extension.launcherOnCreates
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.tiktok.misc.settings.settingsPatch
import app.morphe.util.addInstruction
import app.morphe.util.getReference
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/tiktok/zfeed/LiteFloatingShortcut;"
private const val SETTINGS_SECTION_CLASS =
    "Lapp/morphe/extension/tiktok/zfeed/ZFeedSettingsSection;"
private const val PREFERENCE_FRAGMENT_CLASS =
    "Lapp/morphe/extension/tiktok/settings/preference/TikTokPreferenceFragment;"

@Suppress("unused")
val liteFloatingShortcutPatch = bytecodePatch(
    name = "Z-Feed floating shortcut",
    description = "Adds a dedicated Z-Feed section in Settings, a toggleable Liquid Glass " +
        "floating shortcut inside TikTok Lite, and auto-hides all Z-Feed overlays during Clear Display.",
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

        // Inject dedicated "مميزات Z-Feed" section at index 0 of createMasterMenu(Context, PreferenceScreen).
        // Index 0 guarantees p1 is Context and p2 is PreferenceScreen (never reused by D8/R8).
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
            createMasterMenu.addInstruction(
                0,
                "invoke-static/range { p1 .. p2 }, $SETTINGS_SECTION_CLASS->addTo(Landroid/content/Context;Landroid/preference/PreferenceScreen;)V",
            )
            println("[Z-Feed] Added dedicated Z-Feed section at start of createMasterMenu.")
        }

        // Hook TikTok Lite's Clear Display setter so Z-Feed overlays (Z orb + seekbar) vanish completely
        // when Clear Display is active, leaving a 100% pure screen for screenshots.
        try {
            val clearSite = findLiteClearSwitch { classDefByOrNull(it) }
            val clearOwner = mutableClassDefBy(clearSite.state.definingClass)
            val clearSetter = clearOwner.methods.firstOrNull { m ->
                AccessFlags.STATIC.isSet(m.accessFlags) &&
                    m.returnType == "V" &&
                    m.parameterTypes.size == 4 &&
                    m.parameterTypes[0].toString() == clearSite.stateType &&
                    m.implementation?.instructions?.any {
                        it.opcode == Opcode.CONST_STRING && it.getReference<StringReference>()?.string == "clear_mode"
                    } == true
            }
            if (clearSetter != null) {
                clearSetter.addInstruction(
                    0,
                    "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS->onClearModeState(Ljava/lang/Object;)V",
                )
                println("[Z-Feed] Hooked TikTok Lite Clear Display setter for pure-screen mode.")
            }
        } catch (error: Throwable) {
            println("[Z-Feed] Clear Display hook skipped: ${error.message}")
        }
    }
}
