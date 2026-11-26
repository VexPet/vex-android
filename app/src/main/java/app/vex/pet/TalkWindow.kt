package app.vex.pet

/**
 * Timing rules for a TALK window, kept free of Android types so it can be tested.
 * - Hard limit 30 s.
 * - Ends after 2.5 s of silence, but only once speech has been heard
 *   (leading silence never ends it).
 * - A second tap stops early; whatever was heard is still processed.
 */
class TalkWindow(
    private val startedAt: Long,
    val maxMs: Long = 30_000L,
    val silenceMs: Long = 2_500L,
) {
    var heardSpeech = false; private set
    private var lastSpeechAt = startedAt
    var stoppedByUser = false; private set
    val segments = mutableListOf<String>()

    fun onSpeech(now: Long) { heardSpeech = true; lastSpeechAt = now }

    fun onSegment(text: String, now: Long) {
        val t = text.trim()
        if (t.isNotEmpty()) { segments += t; onSpeech(now) }
    }

    fun userStop() { stoppedByUser = true }

    fun remainingMs(now: Long) = (startedAt + maxMs - now).coerceAtLeast(0L)

    /** Null while the window should stay open; otherwise the reason it ended. */
    fun endReason(now: Long): String? = when {
        stoppedByUser -> "tap"
        now - startedAt >= maxMs -> "timeout"
        heardSpeech && now - lastSpeechAt >= silenceMs -> "silence"
        else -> null
    }

    fun commands(): List<String> = Commands.splitUtterances(segments)
}
