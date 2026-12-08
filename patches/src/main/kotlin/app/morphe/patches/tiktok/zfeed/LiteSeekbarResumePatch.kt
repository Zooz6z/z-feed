/*
 * Copyright 2026 Z-Feed / Hushfeed contributors (GPL-3.0)
 */
package app.morphe.patches.tiktok.zfeed

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.tiktok.interaction.backgroundplay.LITE_FEED_FRAGMENTS
import app.morphe.patches.tiktok.interaction.backgroundplay.isLitePlayer
import app.morphe.patches.tiktok.misc.extension.launcherOnCreates
import app.morphe.patches.tiktok.misc.extension.sharedExtensionPatch
import app.morphe.patches.tiktok.misc.settings.configurableBytecodePatch as bytecodePatch
import app.morphe.patches.tiktok.misc.settings.settingsPatch
import app.morphe.util.addInstruction
import app.morphe.util.addInstructions
import app.morphe.util.cloneMutable
import app.morphe.util.findMutableMethodOf
import app.morphe.util.getReference
import app.morphe.util.readOnly
import app.morphe.util.singleOrPatchException
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val EXTENSION_CLASS =
    "Lapp/morphe/extension/tiktok/zfeed/LiteSeekbarResume;"
private const val ON_UI_PLAY_LISTENER =
    "Lcom/ss/android/ugc/aweme/player/sdk/api/OnUIPlayListener;"

private data class PlayerCaptureSite(
    val owner: String,
    val method: Method,
    val index: Int,
    val register: Int,
    val playerType: String,
)

@Suppress("unused")
val liteSeekbarResumePatch = bytecodePatch(
    name = "Z-Feed Lite seekbar and auto-resume",
    description = "Adds a smooth interactive seekbar (with -10s/+10s and time preview) and " +
        "automatic playback resume after scrolling away and returning to a video in TikTok Lite.",
    default = true,
) {
    category("Playback")
    dependsOn(settingsPatch, sharedExtensionPatch)
    compatibleWith(AppCompatibilities.tiktokLite())

    execute {
        // 1. Discover Lite's feed player interface & capture sites (resume/setLoop so we never collide with BackgroundPlay's pause hook).
        val playersCache = mutableMapOf<String, Boolean>()
        val captureSites = LITE_FEED_FRAGMENTS.flatMap { fragmentType ->
            val owner = classDefByOrNull(fragmentType) ?: return@flatMap emptyList()
            owner.methods.map(Method::readOnly).flatMap { method ->
                val insns = method.implementation?.instructions?.toList() ?: emptyList()
                insns.withIndex().mapNotNull { (index, insn) ->
                    if (insn.opcode != Opcode.INVOKE_INTERFACE && insn.opcode != Opcode.INVOKE_INTERFACE_RANGE) {
                        return@mapNotNull null
                    }
                    val call = insn.getReference<MethodReference>() ?: return@mapNotNull null
                    val isResume = call.name == "resume" && call.returnType == "V" && call.parameterTypes.isEmpty()
                    val isSetLoop = call.name == "setLoop" && call.returnType == "V" &&
                        call.parameterTypes.map(CharSequence::toString) == listOf("Z")
                    if (!isResume && !isSetLoop) return@mapNotNull null
                    val playerType = call.definingClass
                    if (!playersCache.getOrPut(playerType) { isLitePlayer(playerType) { classDefByOrNull(it) } }) {
                        return@mapNotNull null
                    }
                    val reg = when (insn) {
                        is FiveRegisterInstruction -> insn.registerC
                        is RegisterRangeInstruction -> insn.startRegister
                        else -> return@mapNotNull null
                    }
                    PlayerCaptureSite(fragmentType, method, index, reg, playerType)
                }
            }
        }

        if (captureSites.isEmpty()) {
            throw PatchException("Z-Feed Lite seekbar: could not find Lite feed player call sites.")
        }

        val playerType = captureSites.map { it.playerType }.distinct().singleOrNull()
            ?: throw PatchException("Z-Feed Lite seekbar: multiple player interfaces found in Lite feed.")

        // 2. Discover the seek(float percentage) method on the player interface:
        //    the single (F)V method other than setSpeed(F)V (LIIILL(F)V on 47.8.2).
        val playerDef = classDefByOrNull(playerType)
            ?: throw PatchException("Z-Feed Lite seekbar: player interface $playerType not found.")
        val seekMethod = playerDef.methods.filter { m ->
            m.returnType == "V" &&
                m.parameterTypes.map(CharSequence::toString) == listOf("F") &&
                m.name != "setSpeed"
        }.singleOrPatchException("Z-Feed Lite seekbar: seek(F)V method on $playerType")

        // 3. Rewrite LiteSeekbarResume.seekPlayer(Object, float) to invoke the discovered seek method directly.
        val extClass = mutableClassDefBy(EXTENSION_CLASS)
        val seekStub = extClass.methods.filter { it.name == "seekPlayer" }
            .singleOrPatchException("Z-Feed Lite seekbar: seekPlayer bridge stub")
        val seekBridge = seekStub.cloneMutable().apply {
            addInstructions(
                0,
                """
                    check-cast p0, $playerType
                    invoke-interface { p0, p1 }, $playerType->${seekMethod.name}(F)V
                    return-void
                """,
            )
        }
        extClass.methods.remove(seekStub)
        extClass.methods.add(seekBridge)

        // 4. Insert player capture calls before each resume/setLoop site (in reverse index order per method).
        captureSites.groupBy { it.owner to it.method }.forEach { (key, sites) ->
            val targetMethod = mutableClassDefBy(key.first).findMutableMethodOf(key.second)
            sites.sortedByDescending { it.index }.forEach { site ->
                targetMethod.addInstruction(
                    site.index,
                    "invoke-static/range { v${site.register} .. v${site.register} }, " +
                        "$EXTENSION_CLASS->capturePlayer(Ljava/lang/Object;)V",
                )
            }
        }

        // 5. Hook all OnUIPlayListener implementations for progress, playing, and completion events.
        val listenerTypes = mutableListOf<String>()
        classDefForEach { classDef ->
            if (ON_UI_PLAY_LISTENER in classDef.interfaces) {
                listenerTypes.add(classDef.type)
            }
        }

        var progressHooks = 0
        var playingHooks = 0
        var completedHooks = 0

        listenerTypes.forEach { type ->
            val mutable = mutableClassDefBy(type)
            mutable.methods.forEach { method ->
                if (method.implementation == null) return@forEach
                val params = method.parameterTypes.map(CharSequence::toString)
                when {
                    method.name == "onPlayProgressChange" &&
                        method.returnType == "V" &&
                        params == listOf("Ljava/lang/String;", "J", "J") -> {
                        method.addInstruction(
                            0,
                            "invoke-static/range { p1 .. p5 }, " +
                                "$EXTENSION_CLASS->onProgress(Ljava/lang/String;JJ)V",
                        )
                        progressHooks++
                    }
                    method.name == "onPlaying" &&
                        method.returnType == "V" &&
                        params == listOf("Ljava/lang/String;") -> {
                        method.addInstruction(
                            0,
                            "invoke-static/range { p1 .. p1 }, " +
                                "$EXTENSION_CLASS->onPlaying(Ljava/lang/String;)V",
                        )
                        playingHooks++
                    }
                    method.name == "onPlayCompleted" &&
                        method.returnType == "V" &&
                        params == listOf("Ljava/lang/String;") -> {
                        method.addInstruction(
                            0,
                            "invoke-static/range { p1 .. p1 }, " +
                                "$EXTENSION_CLASS->onCompleted(Ljava/lang/String;)V",
                        )
                        completedHooks++
                    }
                }
            }
        }

        // 6. Install the smooth seekbar overlay from Lite's launcher / home MainActivity.onCreate.
        launcherOnCreates(AppCompatibilities.TIKTOK_LITE_PACKAGE).forEach { onCreate ->
            onCreate.addInstruction(
                0,
                "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS->install(Landroid/app/Activity;)V",
            )
        }

        println(
            "[Z-Feed] TikTok Lite seekbar & auto-resume hooked: player=$playerType seek=${seekMethod.name}(F)V, " +
                "captures=${captureSites.size}, progress=$progressHooks, playing=$playingHooks, completed=$completedHooks.",
        )
    }
}
