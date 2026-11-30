package app.vex.pet

import org.json.JSONObject
import java.io.File

/**
 * Real, boring numbers for the Vex Core card: how the brain actually behaved on this phone.
 * Counts only — no chat, no memories, no keys.
 */
class CoreStats(private val file: File? = null, private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile var replies = 0; private set
    @Volatile var localUtil = 0; private set
    @Volatile var onlineReplies = 0; private set
    @Volatile var cacheHits = 0; private set
    @Volatile var lastMs = 0L; private set
    @Volatile var lastSource = ""; private set
    @Volatile var lastAt = 0L; private set
    @Volatile var overlayPausedHidden = 0L   // ticks skipped because the care screen was in front
    @Volatile var overlayPausedIdle = 0L     // ticks skipped because the screen was off

    init { load() }

    @Synchronized fun record(source: String?, elapsedMs: Long, cacheHit: Boolean = false) {
        replies++
        lastMs = elapsedMs.coerceAtLeast(0)
        lastSource = source ?: ""
        lastAt = clock()
        if (cacheHit) cacheHits++
        val s = (source ?: "").lowercase()
        when {
            s.contains("vex tools") -> localUtil++
            s.contains("gemini online") && !s.contains("understood") -> onlineReplies++
            s.contains("gemini online") -> { /* understood + tools: count as local util already? */ localUtil++ }
        }
        save()
    }

    fun noteOverlaySkip(hidden: Boolean, screenOff: Boolean) {
        if (hidden) overlayPausedHidden++ else if (screenOff) overlayPausedIdle++
    }

    fun snapshot(memories: Int, batterySaver: Boolean, overlayRunning: Boolean, overlayPaused: Boolean): String {
        val brain = lastSource.ifBlank { "—" }
        val time = if (replies == 0) "—" else "${lastMs} ms"
        val saver = if (batterySaver) "on" else "off"
        val overlay = when {
            !overlayRunning -> "off"
            overlayPaused -> "paused (saving battery)"
            batterySaver -> "on, slower frames"
            else -> "on"
        }
        return "Memories stored: $memories\n" +
            "Replies this install: $replies  ·  on-device tools: $localUtil  ·  online: $onlineReplies  ·  cache hits: $cacheHits\n" +
            "Last brain: $brain\n" +
            "Last response: $time\n" +
            "Battery saver: $saver\n" +
            "Floating Vex: $overlay\n" +
            "Animation skips while hidden / screen off: $overlayPausedHidden / $overlayPausedIdle"
    }

    @Synchronized private fun load() {
        val f = file ?: return
        val o = try { if (f.exists()) JSONObject(f.readText()) else return } catch (_: Exception) { return }
        replies = o.optInt("replies")
        localUtil = o.optInt("localUtil")
        onlineReplies = o.optInt("onlineReplies")
        cacheHits = o.optInt("cacheHits")
        lastMs = o.optLong("lastMs")
        lastSource = o.optString("lastSource")
        lastAt = o.optLong("lastAt")
        overlayPausedHidden = o.optLong("overlayPausedHidden")
        overlayPausedIdle = o.optLong("overlayPausedIdle")
    }

    @Synchronized private fun save() {
        val f = file ?: return
        val tmp = File(f.parentFile, ".${f.name}.tmp")
        val o = JSONObject()
            .put("replies", replies).put("localUtil", localUtil).put("onlineReplies", onlineReplies)
            .put("cacheHits", cacheHits).put("lastMs", lastMs).put("lastSource", lastSource).put("lastAt", lastAt)
            .put("overlayPausedHidden", overlayPausedHidden).put("overlayPausedIdle", overlayPausedIdle)
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) { f.writeText(o.toString()); tmp.delete() }
    }
}
