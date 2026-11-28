package app.vex.pet

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Effect { ZERO_G, LAND, OVERLAY_ON, OVERLAY_OFF, BACKUP, BACKUP_PASSWORD, RESTORE, ANIM_EAT, ANIM_PET, ANIM_PLAY, ANIM_SLEEP, ANIM_TALK, REFRESH, IDEAS, PLAN }

data class EngineResult(val replies: List<String>, val effects: Set<Effect>, val source: String? = null, val actions: List<PhoneAction> = emptyList())

/** Turns commands into replies + side effects. No Android types, so it is unit-testable. */
class Engine(
    val store: Store,
    var brain: Brain,
    private val clock: () -> Long = System::currentTimeMillis,
    private val brainStatus: () -> String = { brain.label },
    val ideas: IdeaManager? = null,
    var helper: IdeaHelper? = null,
    val assistant: Assistant? = null,
    var intents: IntentHelper? = null,
) {
    fun context() = BrainContext(
        store.state.name, store.state.summary(), store.notes.toList(), store.chat.toList(),
        ideas?.behavior ?: Behavior(),
    )

    /** After a chat: maybe Vex has an idea of his own (rate limited inside IdeaManager). */
    suspend fun maybeSuggest(): Proposal? = ideas?.maybeSuggest(helper)

    suspend fun handleAll(lines: List<String>): EngineResult {
        val replies = mutableListOf<String>(); val fx = linkedSetOf<Effect>()
        var source: String? = null
        val acts = mutableListOf<PhoneAction>()
        for (l in lines.take(8)) { val r = handle(l); replies += r.replies; fx += r.effects; acts += r.actions; if (r.source != null) source = r.source }
        return EngineResult(replies.filter { it.isNotBlank() }, fx, source, acts)
    }

    private fun shortcutFor(text: String): Shortcut? {
        val t = Commands.stripPrefix(text).trim().trimEnd('.', '!', '?').trim()
        return ideas?.behavior?.shortcuts?.firstOrNull { it.phrase.equals(t, ignoreCase = true) }
    }

    private fun ruleFor(text: String): ReplyRule? {
        val t = text.lowercase()
        return ideas?.behavior?.rules?.firstOrNull { r ->
            Regex("""(?<![\p{L}\p{N}])${Regex.escape(r.trigger.lowercase())}(?![\p{L}\p{N}])""").containsMatchIn(t)
        }
    }

    suspend fun handle(input: String, echo: Boolean = true): EngineResult {
        val cmd = Commands.parse(input)
        if (cmd.name == "empty") return EngineResult(emptyList(), emptySet())
        val now = clock()
        val s = store.state
        s.applyElapsed(now)
        if (echo) store.addChat("me", cmd.raw.ifBlank { input })
        val fx = linkedSetOf(Effect.REFRESH)
        val name = s.name
        var source: String? = null
        if (cmd.name == "chat") {
            shortcutFor(cmd.arg)?.let { sc ->
                // Approved shortcut: run its (allow-listed, harmless) commands in order.
                val replies = mutableListOf<String>(); val acts = mutableListOf<PhoneAction>()
                for (c in sc.commands.take(Limits.SHORTCUT_CMDS)) {
                    // shortcuts may only run harmless commands, even if old data says otherwise
                    if (Commands.parse(c).name !in Validator.ALLOWED_COMMANDS) continue
                    val r = handle(c, echo = false); replies += r.replies; fx += r.effects; acts += r.actions.filter { !it.risky }
                }
                return EngineResult(replies, fx, "your shortcut “${sc.phrase}”", acts)
            }
        }
        if (assistant != null) {
            var util: Command? = if (cmd.name in UtilParser.NAMES) cmd else null
            var understood: String? = null
            var out: UtilOut? = util?.let { assistant.run(it) }
            // fuzzy request: let the online brain rephrase it, then run it through the same validated parser
            val canAsk = intents != null && !s.sleeping
            if (canAsk && ((out?.fuzzy == true) || (util == null && cmd.name == "chat" && UtilParser.looksActionable(cmd.arg)))) {
                val canon = try { intents!!.canonical(cmd.arg.ifBlank { cmd.raw }, nowLabel(now)) } catch (_: Exception) { null }
                val c2 = canon?.lines()?.firstOrNull()?.trim()?.take(200)?.let { Commands.parse(it) }
                if (c2 != null && c2.name in UtilParser.NAMES && c2.name != "cancel_reminder") {
                    val o2 = assistant.run(c2)
                    if (!o2.fuzzy) { out = o2; util = c2; understood = c2.raw }
                }
            }
            if (out != null && util != null) {
                if (out.planChanged) fx += Effect.PLAN
                val text = (if (understood != null) "(I took that as: $understood)\n" else "") + out.reply
                if (text.isNotBlank()) store.addChat("vex", text)
                store.save()
                return EngineResult(listOf(text), fx, if (understood != null) "Gemini online (understood) + Vex tools" else "Vex tools", out.actions)
            }
        }
        val reply: String = when (cmd.name) {
            "idea" -> {
                val mgr = ideas
                if (mgr == null) "I can't take ideas yet."
                else when (val r = mgr.fromUserText(cmd.arg, helper)) {
                    is ProposeResult.Added -> { fx += Effect.IDEAS; "Idea saved: ${r.proposal.summary()}.\nNothing changes until you open the IDEAS tab and tap APPROVE." }
                    is ProposeResult.Refused -> r.reason
                }
            }
            "idea_ask" -> {
                val mgr = ideas
                if (mgr == null) "I'm out of ideas."
                else when (val r = mgr.suggestNow(helper)) {
                    is ProposeResult.Added -> { fx += Effect.IDEAS; "I have one: ${r.proposal.summary()}.\nSee the IDEAS tab to APPROVE or REJECT." }
                    is ProposeResult.Refused -> r.reason
                }
            }
            "ideas" -> {
                val n = ideas?.pending?.size ?: 0
                fx += Effect.IDEAS
                if (n == 0) "No ideas waiting. Tell me one with \"idea: …\" or say \"suggest\"."
                else "$n idea${if (n == 1) "" else "s"} waiting on the IDEAS tab:\n" + ideas!!.pending.take(5).joinToString("\n") { "• " + it.summary() }
            }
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
                val rule = if (s.sleeping) null else ruleFor(cmd.arg)
                if (s.sleeping) "Mmf… asleep. Say \"wake\" first."
                else if (rule != null) { source = "your custom reply rule"; rule.reply }
                else brain.reply(cmd.arg, context()).also {
                    source = brain.lastSource
                    s.bond = PetState.clamp(s.bond + 0.5); s.mood = PetState.clamp(s.mood + 0.5)
                }.also { ideas?.noteChat() }
            }
        }
        store.addChat("vex", reply)
        store.save()
        return EngineResult(listOf(reply), fx, source)
    }

    private fun nowLabel(now: Long): String =
        java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).let {
            java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH).format(it)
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
