package app.vex.pet

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * One TALK window: up to 30 s, ends after 2.5 s of silence once speech was heard,
 * or on a second tap (which still transcribes). Each recogniser result is one
 * pause-separated segment; the recogniser is restarted until the window closes.
 * Prefers the on-device recogniser so audio stays on the phone.
 */
class VoiceController(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onDone: (commands: List<String>, reason: String) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var window: TalkWindow? = null
    private var partial = ""
    private var stopping = false
    var onDevice = false; private set
    /** Set once the on-device recogniser reports no language pack; later windows use the system recogniser. */
    private var onDeviceLangMissing = false
    val active get() = window != null

    fun available() = SpeechRecognizer.isOnDeviceRecognitionAvailable(context) || SpeechRecognizer.isRecognitionAvailable(context)

    fun toggle() { if (active) stopByTap() else start() }

    fun start() {
        if (active) return
        onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(context) && !onDeviceLangMissing
        recognizer = try {
            if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
        } catch (_: Exception) { null }
        val r = recognizer ?: return onDone(emptyList(), "unavailable")
        r.setRecognitionListener(listener)
        window = TalkWindow(SystemClock.uptimeMillis())
        partial = ""; stopping = false
        listen()
        handler.post(watch)
    }

    private fun recognizerIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)

    private fun listen() {
        try { recognizer?.startListening(recognizerIntent()) } catch (_: Exception) { finish("error") }
    }

    /** On-device pack missing: ask the system to fetch it, and carry on with the standard recogniser. */
    private fun switchToSystemRecognizer() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            try { recognizer?.triggerModelDownload(recognizerIntent()) } catch (_: Throwable) {}
        }
        try { recognizer?.destroy() } catch (_: Exception) {}
        onDeviceLangMissing = true; onDevice = false
        recognizer = try { SpeechRecognizer.createSpeechRecognizer(context) } catch (_: Exception) { null }
        val r = recognizer ?: return finish("language")
        r.setRecognitionListener(listener)
        onStatus("Listening (standard recogniser)…")
        listen()
    }

    private fun stopByTap() {
        val w = window ?: return
        w.userStop(); stopping = true
        onStatus("Finishing…")
        try { recognizer?.stopListening() } catch (_: Exception) {}
        handler.postDelayed({ if (window === w) finish("tap") }, 1500)
    }

    fun cancel() { if (active) finish("cancel", process = false) }

    private val watch = object : Runnable {
        override fun run() {
            val w = window ?: return
            val now = SystemClock.uptimeMillis()
            val reason = w.endReason(now)
            if (reason != null && !stopping) { finish(reason); return }
            onStatus("Listening… ${(w.remainingMs(now) / 1000) + 1}s")
            handler.postDelayed(this, 200)
        }
    }

    private fun finish(reason: String, process: Boolean = true) {
        val w = window ?: return
        window = null
        handler.removeCallbacksAndMessages(null)
        if (partial.isNotBlank()) w.onSegment(partial, SystemClock.uptimeMillis())
        partial = ""
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        onDone(if (process) w.commands() else emptyList(), reason)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() { window?.onSpeech(SystemClock.uptimeMillis()) }
        override fun onRmsChanged(rmsdB: Float) { if (rmsdB > 7f) window?.onSpeech(SystemClock.uptimeMillis()) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (t.isNotBlank() && t != partial) { partial = t; window?.onSpeech(SystemClock.uptimeMillis()); onPartial(t) }
        }
        override fun onResults(results: Bundle?) {
            val w = window ?: return
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            partial = ""
            w.onSegment(t, SystemClock.uptimeMillis())
            if (t.isNotBlank()) onPartial(w.segments.joinToString(" · "))
            if (stopping || w.endReason(SystemClock.uptimeMillis()) != null) finish(if (stopping) "tap" else "silence")
            else listen()
        }
        override fun onError(error: Int) {
            val w = window ?: return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> finish("permission")
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    if (onDevice && SpeechRecognizer.isRecognitionAvailable(context)) switchToSystemRecognizer() else finish("language")
                else -> {
                    if (stopping || w.endReason(SystemClock.uptimeMillis()) != null) finish(if (stopping) "tap" else "silence")
                    else handler.postDelayed({ if (window === w) listen() }, if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 400L else 60L)
                }
            }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
