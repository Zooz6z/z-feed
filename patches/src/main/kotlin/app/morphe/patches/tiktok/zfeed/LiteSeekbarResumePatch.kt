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
    description = "Adds a smooth Liquid Glass seekbar (feed-only, hides native TikTok seekbar, " +
        "live progress + -10s/+10s) and automatic resume after scrolling in TikTok Lite.",
    default = true,
) {
    category("Playback")
    dependsOn(settingsPatch, sharedExtensionPatch)
    compatibleWith(AppCompatibilities.tiktokLite())

    execute {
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

        val playerDef = classDefByOrNull(playerType)
            ?: throw PatchException("Z-Feed Lite seekbar: player interface $playerType not found.")

        // 1. Discover seek(float percentage) method on player interface (LIIILL(F)V on 47.8.2).
        val seekMethod = playerDef.methods.filter { m ->
            m.returnType == "V" &&
                m.parameterTypes.map(CharSequence::toString) == listOf("F") &&
                m.name != "setSpeed"
        }.singleOrPatchException("Z-Feed Lite seekbar: seek(F)V method on $playerType")

        // 2. Discover info provider getter returning an interface with getCurrentPosition()J & getDuration()J.
        val infoGetter = playerDef.methods.firstOrNull { m ->
            m.parameterTypes.isEmpty() && m.returnType.startsWith("L") && run {
                val infoDef = classDefByOrNull(m.returnType) ?: return@run false
                val hasPos = infoDef.methods.any { it.name == "getCurrentPosition" && it.returnType == "J" && it.parameterTypes.isEmpty() }
                val hasDur = infoDef.methods.any { it.name == "getDuration" && it.returnType == "J" && it.parameterTypes.isEmpty() }
                hasPos && hasDur
            }
        }

        val extClass = mutableClassDefBy(EXTENSION_CLASS)

        // Bridge seekPlayer(Object, float)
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

        // Bridge getPositionMs(Object) & getDurationMs(Object) when info provider is present
        if (infoGetter != null) {
            val infoType = infoGetter.returnType
            listOf("getPositionMs" to "getCurrentPosition", "getDurationMs" to "getDuration").forEach { (stubName, targetName) ->
                val stub = extClass.methods.firstOrNull { it.name == stubName } ?: return@forEach
                val bridge = stub.cloneMutable().apply {
                    addInstructions(
                        0,
                        """
                            if-eqz p0, :zfeed_zero
                            check-cast p0, $playerType
                            invoke-interface { p0 }, $playerType->${infoGetter.name}()$infoType
                            move-result-object v0
                            if-eqz v0, :zfeed_zero
                            invoke-interface { v0 }, $infoType->$targetName()J
                            move-result-wide v0
                            return-wide v0
                            :zfeed_zero
                            const-wide/16 v0, 0x0
                            return-wide v0
                        """,
                    )
                }
                extClass.methods.remove(stub)
                extClass.methods.add(bridge)
            }
        }

        // 3. Insert player capture calls before each resume/setLoop site.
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

        // 4. Hook OnUIPlayListener implementations for progress, playing, pause/stop, and completion.
        val listenerTypes = mutableListOf<String>()
        classDefForEach { classDef ->
            if (ON_UI_PLAY_LISTENER in classDef.interfaces) {
                listenerTypes.add(classDef.type)
            }
        }

        var progressHooks = 0
        var playingHooks = 0
        var pauseHooks = 0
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
                    (method.name == "onPausePlay" || method.name == "onPlayPause" || method.name == "onStopPlay") &&
                        method.returnType == "V" &&
                        params == listOf("Ljava/lang/String;") -> {
                        method.addInstruction(
                            0,
                            "invoke-static/range { p1 .. p1 }, " +
                                "$EXTENSION_CLASS->onPausedOrStopped(Ljava/lang/String;)V",
                        )
                        pauseHooks++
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

        // 5. Install the overlay from Lite's MainActivity.onCreate.
        launcherOnCreates(AppCompatibilities.TIKTOK_LITE_PACKAGE).forEach { onCreate ->
            onCreate.addInstruction(
                0,
                "invoke-static/range { p0 .. p0 }, $EXTENSION_CLASS->install(Landroid/app/Activity;)V",
            )
        }

        println(
            "[Z-Feed] TikTok Lite seekbar & auto-resume hooked: player=$playerType seek=${seekMethod.name}(F)V " +
                "info=${infoGetter?.name ?: "none"}, captures=${captureSites.size}, " +
                "progress=$progressHooks, playing=$playingHooks, pause=$pauseHooks, completed=$completedHooks.",
        )
    }
}
