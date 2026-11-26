package app.vex.pet

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Effect { ZERO_G, LAND, OVERLAY_ON, OVERLAY_OFF, BACKUP, BACKUP_PASSWORD, RESTORE, ANIM_EAT, ANIM_PET, ANIM_PLAY, ANIM_SLEEP, ANIM_TALK, REFRESH }

data class EngineResult(val replies: List<String>, val effects: Set<Effect>)

/** Turns commands into replies + side effects. No Android types, so it is unit-testable. */
class Engine(
    val store: Store,
    var brain: Brain,
    private val clock: () -> Long = System::currentTimeMillis,
    private val brainStatus: () -> String = { brain.label },
) {
    fun context() = BrainContext(store.state.name, store.state.summary(), store.notes.toList(), store.chat.toList())

    suspend fun handleAll(lines: List<String>): EngineResult {
        val replies = mutableListOf<String>(); val fx = linkedSetOf<Effect>()
        for (l in lines.take(8)) { val r = handle(l); replies += r.replies; fx += r.effects }
        return EngineResult(replies, fx)
    }

    suspend fun handle(input: String): EngineResult {
        val cmd = Commands.parse(input)
        if (cmd.name == "empty") return EngineResult(emptyList(), emptySet())
        val now = clock()
        val s = store.state
        s.applyElapsed(now)
        store.addChat("me", cmd.raw.ifBlank { input })
        val fx = linkedSetOf(Effect.REFRESH)
        val name = s.name
        val reply: String = when (cmd.name) {
            "help" -> Commands.HELP
            "feed", "pet", "play" -> {
                val r = s.act(cmd.name, now)
                fx += when (cmd.name) { "feed" -> Effect.ANIM_EAT; "pet" -> Effect.ANIM_PET; else -> Effect.ANIM_PLAY }
                careLine(cmd.name, r)
            }
            "sleep" -> {
                if (s.sleeping) "Already asleep. Zzz… (say \"wake\" to wake me)"
                else { s.act("sleep", now); fx += Effect.ANIM_SLEEP; "Lights out. Wake me if anything interesting happens." }
            }
            "wake" -> if (s.act("wake", now) == "awake") "I'm up. I was absolutely not drooling." else "Wide awake already."
            "zerog" -> if (s.sleeping) "I'm asleep. Weightlessness can wait." else { fx += Effect.ZERO_G; "Gravity off. Wheee — weightless drift for a bit." }
            "land" -> { fx += Effect.LAND; "Touching down. Gravity, I missed you. Not really." }
            "stats" -> s.summary()
            "notes" -> if (store.notes.isEmpty()) "No notes yet. Say \"note buy milk\"."
                else store.notes.takeLast(10).mapIndexed { i, n -> "${i + 1}. ${n.text}" }.joinToString("\n")
            "note" -> { store.addNote(cmd.arg); "Noted: ${cmd.arg.take(120)}" }
            "forget_last" -> if (store.notes.isEmpty()) "Nothing to forget." else "Forgot: ${store.notes.removeAt(store.notes.lastIndex).text.take(80)}"
            "forget" -> {
                val before = store.notes.size
                store.notes.removeAll { it.text.contains(cmd.arg, ignoreCase = true) }
                val n = before - store.notes.size
                if (n == 0) "No notes mention \"${cmd.arg}\"." else "Forgot $n note${if (n == 1) "" else "s"} about \"${cmd.arg}\"."
            }
            "rename" -> {
                val nn = cmd.arg.replace(Regex("[^\\p{L}\\p{N} '-]"), "").trim().take(24)
                if (nn.isBlank()) "That's not a name, that's a keyboard sneeze." else { s.name = nn; "Fine. Call me $nn." }
            }
            "time" -> SimpleDateFormat("EEEE d MMMM, h:mm a", Locale.getDefault()).format(Date(now))
            "brain" -> "Brain: ${brainStatus()}"
            "backup" -> { fx += Effect.BACKUP; "Packing an encrypted backup…" }
            "backup_password" -> { fx += Effect.BACKUP_PASSWORD; "Type a backup password on screen (never say it out loud)." }
            "restore" -> { fx += Effect.RESTORE; "Pick a Vex backup file to restore." }
            "overlay_on" -> { fx += Effect.OVERLAY_ON; "Floating mode on. I'll hover over your other apps." }
            "overlay_off" -> { fx += Effect.OVERLAY_OFF; "Hiding. I'm still in here." }
            "clear_chat" -> { store.chat.clear(); "Chat cleared. Fresh start." }
            else -> {
                fx += Effect.ANIM_TALK
                if (s.sleeping) "Mmf… asleep. Say \"wake\" first."
                else brain.reply(cmd.arg, context()).also { s.bond = PetState.clamp(s.bond + 0.5); s.mood = PetState.clamp(s.mood + 0.5) }
            }
        }
        store.addChat("vex", reply)
        store.save()
        return EngineResult(listOf(reply), fx)
    }

    private fun careLine(action: String, r: String): String = when {
        r.startsWith("evolved:") -> {
            val st = PetState.STAGE_LABELS[r.removePrefix("evolved:")] ?: "something new"
            "…wait. I'm changing. I'm a $st now. Look at these tentacles!"
        }
        r == "full" -> "I'm stuffed. One more bite and I'll sink."
        r == "too_tired" -> "Too tired to play. Let me sleep first."
        action == "feed" -> "Om nom. Bolts and noodles, my favourite."
        action == "pet" -> "…okay, that's nice. Don't stop. Or do. (Don't.)"
        else -> "Play time! Try to catch a tentacle."
    }
}
