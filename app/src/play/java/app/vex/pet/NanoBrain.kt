package app.vex.pet

import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import kotlinx.coroutines.withTimeout

/**
 * Gemini Nano through ML Kit GenAI (AICore). On-device only.
 * AICore only serves the app while it is the top foreground app, so callers must
 * be in the visible activity. Any failure falls back to [fallback].
 */
class NanoBrain(private val fallback: Brain) : DeviceBrain {
    @Volatile override var state = DeviceState.UNKNOWN; private set
    @Volatile var modelName: String = ""; private set
    @Volatile var lastError: String = ""; private set
    private var model: GenerativeModel? = null
    @Volatile private var src: String = fallback.label
    override val lastSource: String get() = src

    override val label: String
        get() = when (state) {
            DeviceState.AVAILABLE -> "Gemini Nano on-device" + if (modelName.isNotBlank()) " ($modelName)" else ""
            DeviceState.DOWNLOADING -> "Gemini Nano downloading — using ${fallback.label} for now"
            DeviceState.DOWNLOADABLE -> "Gemini Nano can be downloaded — using ${fallback.label}"
            else -> fallback.label
        }

    private fun client(): GenerativeModel? = model ?: try {
        Generation.getClient().also { model = it }
    } catch (t: Throwable) {
        lastError = t.javaClass.simpleName; null
    }

    /** Check AICore status and start the model download if the system offers it. */
    override suspend fun refresh(): DeviceState {
        val m = client() ?: return DeviceState.UNAVAILABLE.also { state = it }
        state = try {
            when (m.checkStatus()) {
                FeatureStatus.AVAILABLE -> DeviceState.AVAILABLE
                FeatureStatus.DOWNLOADABLE -> DeviceState.DOWNLOADABLE
                FeatureStatus.DOWNLOADING -> DeviceState.DOWNLOADING
                else -> DeviceState.UNAVAILABLE
            }
        } catch (t: Throwable) {
            lastError = describe(t); DeviceState.UNAVAILABLE
        }
        if (state == DeviceState.AVAILABLE && modelName.isBlank()) {
            modelName = try { m.getBaseModelName() } catch (_: Throwable) { "" }
        }
        return state
    }

    override suspend fun download(onDone: (Boolean) -> Unit) {
        val m = client() ?: return onDone(false)
        state = DeviceState.DOWNLOADING
        try {
            m.download().collect { st ->
                when (st) {
                    is DownloadStatus.DownloadCompleted -> { state = DeviceState.AVAILABLE; onDone(true) }
                    is DownloadStatus.DownloadFailed -> { state = DeviceState.UNAVAILABLE; onDone(false) }
                    else -> Unit
                }
            }
        } catch (t: Throwable) {
            lastError = describe(t); state = DeviceState.UNAVAILABLE; onDone(false)
        }
    }

    override suspend fun reply(userText: String, ctx: BrainContext): String {
        suspend fun fb(): String = fallback.reply(userText, ctx).also { src = fallback.lastSource }
        if (state != DeviceState.AVAILABLE) return fb()
        val m = client() ?: return fb()
        return try {
            val resp = withTimeout(45_000) { m.generateContent(Persona.prompt(userText, ctx)) }
            val text = resp.candidates.firstOrNull()?.text.orEmpty()
            val cleaned = Persona.clean(text, ctx.name)
            if (cleaned.isBlank()) fb() else { src = "Gemini Nano on-device"; cleaned }
        } catch (t: Throwable) {
            lastError = describe(t)
            Log.w("Vex", "Nano failed: $lastError")
            val base = fb()
            if (t is GenAiException) "$base (Nano was busy, so that came from my backup brain.)" else base
        }
    }

    fun close() { try { model?.close() } catch (_: Throwable) {} ; model = null }

    private fun describe(t: Throwable) =
        if (t is GenAiException) "GenAI error ${t.errorCode}" else t.javaClass.simpleName
}
