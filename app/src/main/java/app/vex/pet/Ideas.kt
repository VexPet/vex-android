package app.vex.pet

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.TimeZone

enum class Kind { PERSONA, GREETING, NAME, CATCHPHRASE, RULE, SHORTCUT, TUNING;
    val label get() = when (this) {
        PERSONA -> "Personality"; GREETING -> "Greeting"; NAME -> "Name"; CATCHPHRASE -> "Catchphrase"
        RULE -> "Reply rule"; SHORTCUT -> "Shortcut"; TUNING -> "Stat tuning"
    }
}
enum class Status { PENDING, APPROVED, REJECTED, UNDONE }

/**
 * One suggested edit to Vex's own data. [key]/[value] meaning per kind:
 * PERSONA/GREETING/NAME: value = new text. CATCHPHRASE: value = phrase.
 * RULE: key = trigger, value = reply. SHORTCUT: key = phrase, value = commands joined by "|".
 * TUNING: key = parameter, value = number. [remove] deletes a list entry instead of adding.
 */
data class Proposal(
    val id: String,
    val kind: Kind,
    val key: String = "",
    val value: String = "",
    val remove: Boolean = false,
    val source: String = "you",
    val createdAt: Long = 0,
    var status: Status = Status.PENDING,
    var decidedAt: Long = 0,
    /** Captured at approval: what was there before (used by UNDO) and display strings. */
    var prev: String? = null,
    var before: String = "",
    var after: String = "",
) {
    fun summary(): String = when (kind) {
        Kind.PERSONA -> "Change my personality"
        Kind.GREETING -> "Change my greeting"
        Kind.NAME -> "Rename me to “$value”"
        Kind.CATCHPHRASE -> if (remove) "Drop the catchphrase “$value”" else "Add the catchphrase “$value”"
        Kind.RULE -> if (remove) "Drop my reply to “$key”" else "When you say “$key”, I reply “$value”"
        Kind.SHORTCUT -> if (remove) "Drop the shortcut “$key”" else "Shortcut: “$key” runs ${commandList().joinToString(" → ")}"
        Kind.TUNING -> "Tune ${key}: x$value" + when (key) {
            "boost" -> " (care helps ${if ((value.toDoubleOrNull() ?: 1.0) >= 1.0) "more" else "less"})"
            else -> " (${key} ${if ((value.toDoubleOrNull() ?: 1.0) <= 1.0) "drops slower" else "drops faster"})"
        }
    }
    fun commandList(): List<String> = value.split("|").map { it.trim() }.filter { it.isNotEmpty() }
    /** Same edit regardless of id/source; used to avoid piling up duplicates. */
    fun signature() = listOf(kind, key.lowercase(), value.lowercase(), remove).joinToString("§")

    fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind.name).put("key", key).put("value", value)
        .put("remove", remove).put("source", source).put("created", createdAt).put("status", status.name)
        .put("decided", decidedAt).put("prev", prev ?: JSONObject.NULL).put("before", before).put("after", after)

    companion object {
        fun fromJson(o: JSONObject): Proposal? {
            val kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrNull() ?: return null
            val status = runCatching { Status.valueOf(o.optString("status")) }.getOrNull() ?: Status.PENDING
            return Proposal(
                id = o.optString("id").ifBlank { return null }, kind = kind, key = o.optString("key"),
                value = o.optString("value"), remove = o.optBoolean("remove"), source = o.optString("source", "you"),
                createdAt = o.optLong("created"), status = status, decidedAt = o.optLong("decided"),
                prev = if (o.isNull("prev")) null else o.optString("prev"), before = o.optString("before"), after = o.optString("after"),
            )
        }
    }
}

/** What the IdeaManager asks of a smarter brain (the online one). Returns raw JSON text or null. */
interface IdeaHelper {
    suspend fun translate(userText: String, behavior: Behavior): String?
    suspend fun suggest(behavior: Behavior, recent: List<ChatTurn>, notes: List<Note>): String?
}

sealed interface ProposeResult {
    data class Added(val proposal: Proposal) : ProposeResult
    data class Refused(val reason: String) : ProposeResult
}

object IdeaJson {
    /** Parse a model/user supplied JSON proposal. Unknown kinds (e.g. "permissions") are refused. */
    fun parse(raw: String?, source: String, now: Long, id: String): Proposal? {
        if (raw == null) return null
        val t = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val o = runCatching { JSONObject(t) }.getOrNull() ?: return null
        val kindName = o.optString("kind").trim().uppercase()
        if (kindName == "NONE" || kindName.isEmpty()) return null
        val kind = runCatching { Kind.valueOf(kindName) }.getOrNull() ?: return null
        return Proposal(
            id = id, kind = kind, key = o.optString("key").take(200), value = o.optString("value").take(800),
            remove = o.optBoolean("remove", false), source = source, createdAt = now,
        )
    }
}

object IdeaParser {
    private val I = RegexOption.IGNORE_CASE
    private val RULE = Regex("""^(?:when|if)\s+i\s+say\s+(.+?)[,;:]?\s+(?:then\s+)?(?:say|reply|answer|respond)(?:\s+with)?\s+(.+)$""", I)
    private val DOIT = Regex("""^(?:when|if)\s+i\s+say\s+(.+?)[,;:]?\s+(?:then\s+)?(?:do|run|perform)\s+(.+)$""", I)
    private val SHORT = Regex("""^shortcut\s+(.+?)\s*(?:=|->|=>|:|\bis\b)\s*(.+)$""", I)
    private val UNRULE = Regex("""^(?:remove|forget|delete|drop)\s+(?:the\s+)?(rule|shortcut|catchphrase)\s+(.+)$""", I)
    private val PERS = Regex("""^(?:persona|personality|style)\s*[:\-]?\s*(.+)$""", I)
    private val BE = Regex("""^be\s+(more\s+|less\s+)?(.+)$""", I)
    private val GREET = Regex("""^(?:greeting|greet me(?:\s+with)?)\s*[:\-]?\s*(.+)$""", I)
    private val NAME = Regex("""^(?:name|call yourself|your name is|be called|rename yourself(?:\s+to)?)\s*[:\-]?\s*(.+)$""", I)
    private val CATCH1 = Regex("""^(?:catchphrase|new catchphrase)\s*[:\-]?\s*(.+)$""", I)
    private val CATCH2 = Regex("""^say\s+(.+?)\s+sometimes$""", I)
    private val TUNE1 = Regex("""^(hunger|energy|mood|bond)\s+(slower|faster)$""", I)
    private val TUNE2 = Regex("""^(slower|faster)\s+(hunger|energy|mood|bond)$""", I)
    private val TUNE3 = Regex("""^(care|boost|feeding)\s+(stronger|weaker|more|less)$""", I)
    private val TUNE4 = Regex("""^tune\s+(hunger|energy|mood|bond|boost)\s+([0-9.]+)$""", I)

    private fun splitCmds(s: String) = s.split(Regex("""\s*(?:,|\band then\b|\bthen\b|\band\b)\s*""", I)).map { it.trim() }.filter { it.isNotEmpty() }

    /** Returns a draft proposal (unvalidated), or null when the free text needs a smarter translator. */
    fun parse(text: String, b: Behavior, id: String, now: Long): Proposal? {
        val t = text.trim().trimEnd('.', '!')
        fun p(kind: Kind, key: String = "", value: String = "", remove: Boolean = false) = Proposal(id, kind, key, value, remove, "you", now)
        UNRULE.matchEntire(t)?.let { m ->
            val what = m.groupValues[1].lowercase(); val x = m.groupValues[2].trim().trim('"', '“', '”')
            return when (what) { "rule" -> p(Kind.RULE, key = x, remove = true); "shortcut" -> p(Kind.SHORTCUT, key = x, remove = true); else -> p(Kind.CATCHPHRASE, value = x, remove = true) }
        }
        RULE.matchEntire(t)?.let { return p(Kind.RULE, it.groupValues[1].trim().trim('"', '“', '”'), it.groupValues[2].trim().trim('"', '“', '”')) }
        DOIT.matchEntire(t)?.let { return p(Kind.SHORTCUT, it.groupValues[1].trim().trim('"', '“', '”'), splitCmds(it.groupValues[2]).joinToString("|")) }
        SHORT.matchEntire(t)?.let { return p(Kind.SHORTCUT, it.groupValues[1].trim().trim('"', '“', '”'), splitCmds(it.groupValues[2]).joinToString("|")) }
        PERS.matchEntire(t)?.let { return p(Kind.PERSONA, value = it.groupValues[1].trim()) }
        GREET.matchEntire(t)?.let { return p(Kind.GREETING, value = it.groupValues[1].trim().trim('"', '“', '”')) }
        NAME.matchEntire(t)?.let { return p(Kind.NAME, value = it.groupValues[1].trim()) }
        CATCH1.matchEntire(t)?.let { return p(Kind.CATCHPHRASE, value = it.groupValues[1].trim().trim('"', '“', '”')) }
        CATCH2.matchEntire(t)?.let { return p(Kind.CATCHPHRASE, value = it.groupValues[1].trim().trim('"', '“', '”')) }
        TUNE4.matchEntire(t)?.let { m ->
            val v = m.groupValues[2].toDoubleOrNull() ?: return null
            return p(Kind.TUNING, m.groupValues[1].lowercase(), Tuning.safe(m.groupValues[1].lowercase(), v)?.toString() ?: m.groupValues[2])
        }
        val step = 0.15
        TUNE1.matchEntire(t)?.let { m -> val k = m.groupValues[1].lowercase(); return tune(::p, k, if (m.groupValues[2].equals("slower", true)) -step else step, b) }
        TUNE2.matchEntire(t)?.let { m -> val k = m.groupValues[2].lowercase(); return tune(::p, k, if (m.groupValues[1].equals("slower", true)) -step else step, b) }
        TUNE3.matchEntire(t)?.let { m -> return tune(::p, "boost", if (m.groupValues[2].lowercase() in setOf("stronger", "more")) step else -step, b) }
        BE.matchEntire(t)?.let { m ->
            val more = m.groupValues[1].trim().lowercase().ifEmpty { "" }
            val trait = m.groupValues[2].trim()
            val add = if (more == "less") "Be less $trait." else if (more == "more") "Be more $trait." else "Be $trait."
            return p(Kind.PERSONA, value = (b.persona.trimEnd('.') + ". " + add).take(Limits.PERSONA_MAX + 50))
        }
        return null
    }

    private fun tune(mk: (Kind, String, String, Boolean) -> Proposal, key: String, delta: Double, b: Behavior): Proposal {
        val next = Tuning.safe(key, b.tuning.get(key) + delta) ?: 1.0
        return mk(Kind.TUNING, key, next.toString(), false)
    }

    const val EXAMPLES = """Ideas I can understand (I only ever change my own talk and stats, never apps, permissions, network or keys):
• idea: persona dry and sarcastic, short answers
• idea: be more cheerful
• idea: greeting Boo. Miss me?
• idea: catchphrase Tentacles up
• idea: when I say pizza, say Mmm cheese
• idea: when I say morning do feed then pet
• idea: hunger slower   (or faster / energy / mood / bond / care stronger)
• idea: remove rule pizza
Anything else works too when my online brain is on. Nothing changes until you tap APPROVE on the IDEAS tab."""
}

/** Holds Vex's editable behaviour, the pending ideas and the approved-edit history. */
class IdeaManager(
    private val dir: File,
    private val store: Store,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    var behavior: Behavior = Behavior.DEFAULT; private set
    val pending = mutableListOf<Proposal>()
    val history = mutableListOf<Proposal>()
    private var autoDay = -1L
    private var autoCount = 0
    private var chatsSince = 0
    private var seq = 0
    /** Ideas you ask for per day (null = unlimited). Only set when monetisation is live and you're on the free tier. */
    @Volatile var dailyCap: () -> Int? = { null }
    private var userDay = -1L
    private var userCount = 0

    init { load(); applyRuntime() }

    companion object {
        const val MAX_PENDING = 10
        const val MAX_HISTORY = 100
        const val AUTO_PER_DAY = 3
        const val AUTO_PENDING_LIMIT = 5
        const val CHATS_BETWEEN = 8
    }

    private val bFile get() = File(dir, "behavior.json")
    private val iFile get() = File(dir, "ideas.json")

    private fun newId() = "i" + clock().toString(36) + (seq++).toString(36)
    private fun dayIndex(now: Long) = (now + TimeZone.getDefault().getOffset(now)) / 86_400_000L

    // ---- persistence ----
    @Synchronized fun load() {
        behavior = Behavior.fromJson(readObj(bFile))
        pending.clear(); history.clear()
        readObj(iFile)?.let { o ->
            o.optJSONArray("pending")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let(Proposal::fromJson)?.let { p -> if (p.status == Status.PENDING) pending += p } }
            o.optJSONArray("history")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let(Proposal::fromJson)?.let { p -> if (p.status != Status.PENDING) history += p } }
            o.optJSONObject("auto")?.let { autoDay = it.optLong("day", -1); autoCount = it.optInt("count"); chatsSince = it.optInt("chats"); userDay = it.optLong("uday", -1); userCount = it.optInt("ucount") }
        }
        pending.take(MAX_PENDING).let { val keep = it.toList(); pending.clear(); pending += keep }
    }

    @Synchronized fun save() {
        dir.mkdirs()
        write(bFile, behavior.toJson().toString())
        write(iFile, ideasJson().toString())
    }

    private fun ideasJson() = JSONObject()
        .put("pending", JSONArray().apply { pending.forEach { put(it.toJson()) } })
        .put("history", JSONArray().apply { history.takeLast(MAX_HISTORY).forEach { put(it.toJson()) } })
        .put("auto", JSONObject().put("day", autoDay).put("count", autoCount).put("chats", chatsSince).put("uday", userDay).put("ucount", userCount))

    fun exportExtras(): Map<String, JSONObject> = mapOf("behavior" to behavior.toJson(), "ideas" to ideasJson())

    /** Restore from a backup bundle; older backups without these keys leave things as they are. */
    @Synchronized fun importExtras(o: JSONObject) {
        if (o.optJSONObject("behavior") == null && o.optJSONObject("ideas") == null) return
        write(bFile, (o.optJSONObject("behavior") ?: behavior.toJson()).toString())
        write(iFile, (o.optJSONObject("ideas") ?: ideasJson()).toString())
        load(); applyRuntime(); save()
    }

    private fun applyRuntime() {
        store.state.applyElapsed(clock()) // settle with the old tuning first
        store.tuning = behavior.tuning
    }

    // ---- validation ----
    /** Returns a cleaned copy or an explanation of why it was refused. */
    fun validate(p: Proposal): Pair<Proposal?, String?> {
        fun bad(msg: String) = null to msg
        val b = behavior
        return when (p.kind) {
            Kind.PERSONA -> Validator.persona(p.value)?.let { p.copy(value = it, key = "") to null }
                ?: bad("That personality text isn't allowed (10–${Limits.PERSONA_MAX} characters, no links, and nothing about permissions, network, keys, passwords or payments).")
            Kind.GREETING -> Validator.text(p.value, 1, Limits.GREETING_MAX)?.let { p.copy(value = it, key = "") to null }
                ?: bad("A greeting must be 1–${Limits.GREETING_MAX} characters with no links.")
            Kind.NAME -> Validator.name(p.value)?.let { p.copy(value = it, key = "") to null }
                ?: bad("A name must be 1–${Limits.NAME_MAX} letters or numbers.")
            Kind.CATCHPHRASE -> Validator.text(p.value, 1, Limits.CATCH_MAX)?.let { v ->
                when {
                    p.remove && b.catchphrases.none { it.equals(v, true) } -> bad("I don't have that catchphrase.")
                    !p.remove && b.catchphrases.any { it.equals(v, true) } -> bad("I already have that catchphrase.")
                    !p.remove && b.catchphrases.size >= Limits.CATCH_COUNT -> bad("I'm full of catchphrases (max ${Limits.CATCH_COUNT}). Drop one first.")
                    else -> p.copy(value = v, key = "") to null
                }
            } ?: bad("A catchphrase must be 1–${Limits.CATCH_MAX} characters with no links.")
            Kind.RULE -> {
                val t = Validator.text(p.key, Limits.TRIGGER_MIN, Limits.TRIGGER_MAX) ?: return bad("The trigger must be ${Limits.TRIGGER_MIN}–${Limits.TRIGGER_MAX} characters with no links.")
                if (p.remove) {
                    if (b.rules.none { it.trigger.equals(t, true) }) bad("I have no rule for “$t”.") else p.copy(key = t, value = "") to null
                } else {
                    val r = Validator.text(p.value, 1, Limits.REPLY_MAX) ?: return bad("The reply must be 1–${Limits.REPLY_MAX} characters with no links.")
                    if (b.rules.none { it.trigger.equals(t, true) } && b.rules.size >= Limits.RULE_COUNT) bad("I'm full of rules (max ${Limits.RULE_COUNT}).")
                    else p.copy(key = t, value = r) to null
                }
            }
            Kind.SHORTCUT -> {
                val ph = Validator.phrase(p.key) ?: return bad("The shortcut phrase must be ${Limits.TRIGGER_MIN}–${Limits.PHRASE_MAX} characters and can't be one of my normal commands.")
                if (p.remove) {
                    if (b.shortcuts.none { it.phrase.equals(ph, true) }) bad("I have no shortcut “$ph”.") else p.copy(key = ph, value = "") to null
                } else {
                    val cmds = Validator.commands(p.commandList())
                        ?: return bad("Shortcuts may chain up to ${Limits.SHORTCUT_CMDS} simple commands (${Validator.SHORTCUT_HELP}). Never calls, texts, volume, cancelling, backups, restore, floating or rename.")
                    if (b.shortcuts.none { it.phrase.equals(ph, true) } && b.shortcuts.size >= Limits.SHORTCUT_COUNT) bad("I'm full of shortcuts (max ${Limits.SHORTCUT_COUNT}).")
                    else p.copy(key = ph, value = cmds.joinToString("|")) to null
                }
            }
            Kind.TUNING -> {
                val k = p.key.lowercase().trim()
                val v = p.value.toDoubleOrNull()?.let { Tuning.safe(k, it) }
                    ?: return bad("Tuning must be one of ${Tuning.PARAMS.joinToString("/")} with a number between 0.5 and 1.5 (care boost 0.75–1.5).")
                p.copy(key = k, value = v.toString(), remove = false) to null
            }
        }
    }

    // ---- proposing ----
    @Synchronized fun propose(draft: Proposal): ProposeResult {
        val (clean, err) = validate(draft)
        if (clean == null) return ProposeResult.Refused(err ?: "That idea isn't allowed.")
        val sig = clean.signature()
        if (pending.any { it.signature() == sig }) return ProposeResult.Refused("That idea is already waiting on the IDEAS tab.")
        if (draft.source != "you" && history.takeLast(40).any { it.status == Status.REJECTED && it.signature() == sig })
            return ProposeResult.Refused("You already rejected that one.")
        if (pending.size >= MAX_PENDING) return ProposeResult.Refused("I already have $MAX_PENDING ideas waiting. Approve or reject some first.")
        val (b, a) = previewStrings(clean)
        val withText = clean.copy(before = b, after = a)
        pending += withText
        save()
        return ProposeResult.Added(withText)
    }

    /** Free-tier daily limit (only when monetisation is live). Returns a refusal or null if there's room. */
    private fun capRefusal(now: Long): ProposeResult.Refused? {
        val cap = dailyCap() ?: return null
        val d = dayIndex(now)
        if (d != userDay) { userDay = d; userCount = 0 }
        return if (userCount >= cap) ProposeResult.Refused("That's today's $cap free ideas. Vex Pro lifts the limit, or try again tomorrow.") else null
    }
    private fun countUser(r: ProposeResult): ProposeResult { if (r is ProposeResult.Added && dailyCap() != null) { userCount++; save() }; return r }

    /** A persona preset from a pack: goes through the same validation, lands in HISTORY and can be undone. */
    @Synchronized fun applyPreset(persona: String, greeting: String, source: String): Result<String> {
        val ids = mutableListOf<String>()
        for ((kind, v) in listOf(Kind.PERSONA to persona, Kind.GREETING to greeting)) {
            if (v.isBlank() || (kind == Kind.PERSONA && v == behavior.persona) || (kind == Kind.GREETING && v == behavior.greeting)) continue
            pending.removeAll { it.kind == kind && it.value == v }
            when (val r = propose(Proposal(newId(), kind, value = v, source = source, createdAt = clock()))) {
                is ProposeResult.Added -> ids += r.proposal.id
                is ProposeResult.Refused -> return Result.failure(IllegalStateException(r.reason))
            }
        }
        for (id in ids) approve(id).onFailure { return Result.failure(it) }
        return Result.success(if (ids.isEmpty()) "already" else "applied")
    }

    suspend fun fromUserText(text: String, helper: IdeaHelper?): ProposeResult {
        val now = clock()
        capRefusal(now)?.let { return it }
        val draft = IdeaParser.parse(text, behavior, newId(), now)
            ?: IdeaJson.parse(helper?.translate(text, behavior), "you", now, newId())
            ?: return ProposeResult.Refused(
                if (helper == null) "I couldn't turn that into an edit I'm allowed to make.\n${IdeaParser.EXAMPLES}"
                else "I couldn't turn that into an edit I'm allowed to make. Try one of the formats:\n${IdeaParser.EXAMPLES}")
        return countUser(propose(draft))
    }

    // ---- previews ----
    /** Human-readable before/after for a proposal against the CURRENT state. */
    fun previewStrings(p: Proposal): Pair<String, String> {
        val b = behavior
        fun list(l: List<String>) = if (l.isEmpty()) "(none)" else l.joinToString("; ")
        return when (p.kind) {
            Kind.PERSONA -> b.persona to p.value
            Kind.GREETING -> (b.greeting.ifBlank { "(none)" }) to p.value
            Kind.NAME -> store.state.name to p.value
            Kind.CATCHPHRASE -> {
                val after = if (p.remove) b.catchphrases.filterNot { it.equals(p.value, true) } else b.catchphrases + p.value
                list(b.catchphrases) to list(after)
            }
            Kind.RULE -> {
                val old = b.rules.firstOrNull { it.trigger.equals(p.key, true) }
                (old?.let { "“${it.trigger}” → “${it.reply}”" } ?: "(no rule for “${p.key}”)") to
                    (if (p.remove) "(rule removed)" else "“${p.key}” → “${p.value}”")
            }
            Kind.SHORTCUT -> {
                val old = b.shortcuts.firstOrNull { it.phrase.equals(p.key, true) }
                (old?.let { "“${it.phrase}” → ${it.commands.joinToString(" → ")}" } ?: "(no shortcut “${p.key}”)") to
                    (if (p.remove) "(shortcut removed)" else "“${p.key}” → ${p.commandList().joinToString(" → ")}")
            }
            Kind.TUNING -> "${p.key} x${b.tuning.get(p.key)}" to "${p.key} x${p.value}"
        }
    }

    // ---- decisions ----
    @Synchronized fun approve(id: String): Result<Proposal> {
        val p = pending.firstOrNull { it.id == id } ?: return Result.failure(IllegalStateException("That idea is no longer pending."))
        val (clean, err) = validate(p) // re-check against the current state
        if (clean == null) { pending.remove(p); p.status = Status.REJECTED; p.decidedAt = clock(); history += p; save(); return Result.failure(IllegalStateException(err ?: "Not allowed anymore.")) }
        val now = clock()
        store.state.applyElapsed(now)
        val b = behavior
        val (before, after) = previewStrings(clean)
        var prev: String? = null
        var nb = b
        when (clean.kind) {
            Kind.PERSONA -> { prev = b.persona; nb = b.copy(persona = clean.value) }
            Kind.GREETING -> { prev = b.greeting; nb = b.copy(greeting = clean.value) }
            Kind.NAME -> { prev = store.state.name; store.state.name = clean.value }
            Kind.CATCHPHRASE ->
                if (clean.remove) { prev = b.catchphrases.first { it.equals(clean.value, true) }; nb = b.copy(catchphrases = b.catchphrases.filterNot { it.equals(clean.value, true) }) }
                else nb = b.copy(catchphrases = b.catchphrases + clean.value)
            Kind.RULE -> {
                val old = b.rules.firstOrNull { it.trigger.equals(clean.key, true) }
                prev = old?.reply
                nb = b.copy(rules = b.rules.filterNot { it.trigger.equals(clean.key, true) } + (if (clean.remove) emptyList() else listOf(ReplyRule(clean.key, clean.value))))
            }
            Kind.SHORTCUT -> {
                val old = b.shortcuts.firstOrNull { it.phrase.equals(clean.key, true) }
                prev = old?.commands?.joinToString("|")
                nb = b.copy(shortcuts = b.shortcuts.filterNot { it.phrase.equals(clean.key, true) } + (if (clean.remove) emptyList() else listOf(Shortcut(clean.key, clean.commandList()))))
            }
            Kind.TUNING -> { prev = b.tuning.get(clean.key).toString(); nb = b.copy(tuning = b.tuning.with(clean.key, clean.value.toDouble())) }
        }
        behavior = nb.copy(version = b.version + 1)
        applyRuntime()
        pending.remove(p)
        p.status = Status.APPROVED; p.decidedAt = now; p.prev = prev; p.before = before; p.after = after
        history += clean.copy(status = Status.APPROVED, decidedAt = now, prev = prev, before = before, after = after)
        save()
        return Result.success(clean)
    }

    @Synchronized fun reject(id: String): Boolean {
        val p = pending.firstOrNull { it.id == id } ?: return false
        pending.remove(p); p.status = Status.REJECTED; p.decidedAt = clock(); history += p; save(); return true
    }

    /** Restores the value this edit replaced. Safe to call for any approved edit, in any order. */
    @Synchronized fun undo(id: String): Result<Proposal> {
        val p = history.firstOrNull { it.id == id && it.status == Status.APPROVED }
            ?: return Result.failure(IllegalStateException("That edit can't be undone (already undone, or not approved)."))
        val b = behavior
        var nb = b
        when (p.kind) {
            Kind.PERSONA -> nb = b.copy(persona = p.prev ?: Behavior.DEFAULT_PERSONA)
            Kind.GREETING -> nb = b.copy(greeting = p.prev ?: "")
            Kind.NAME -> store.state.name = p.prev?.takeIf { it.isNotBlank() } ?: "Vex"
            Kind.CATCHPHRASE ->
                nb = if (p.remove) (if (b.catchphrases.any { it.equals(p.value, true) } || b.catchphrases.size >= Limits.CATCH_COUNT) b else b.copy(catchphrases = b.catchphrases + (p.prev ?: p.value)))
                else b.copy(catchphrases = b.catchphrases.filterNot { it.equals(p.value, true) })
            Kind.RULE -> {
                val rest = b.rules.filterNot { it.trigger.equals(p.key, true) }
                nb = b.copy(rules = if (p.prev != null && rest.size < Limits.RULE_COUNT) rest + ReplyRule(p.key, p.prev!!) else rest)
            }
            Kind.SHORTCUT -> {
                val rest = b.shortcuts.filterNot { it.phrase.equals(p.key, true) }
                val cmds = p.prev?.split("|")?.filter { it.isNotBlank() }
                nb = b.copy(shortcuts = if (cmds != null && Validator.commands(cmds) != null && rest.size < Limits.SHORTCUT_COUNT) rest + Shortcut(p.key, cmds) else rest)
            }
            Kind.TUNING -> nb = b.copy(tuning = b.tuning.with(p.key, p.prev?.toDoubleOrNull()?.let { Tuning.safe(p.key, it) } ?: 1.0))
        }
        store.state.applyElapsed(clock())
        behavior = nb.copy(version = b.version + 1)
        applyRuntime()
        p.status = Status.UNDONE; p.decidedAt = clock()
        save()
        return Result.success(p)
    }

    // ---- Vex's own suggestions ----
    fun noteChat() { chatsSince++; if (chatsSince % 4 == 0) save() }

    private fun autoBudgetLeft(now: Long): Boolean {
        val d = dayIndex(now)
        if (d != autoDay) { autoDay = d; autoCount = 0 }
        return autoCount < AUTO_PER_DAY
    }

    /** Called after chats. At most [AUTO_PER_DAY] per day, one per [CHATS_BETWEEN] chats, never a pile-up. */
    suspend fun maybeSuggest(helper: IdeaHelper?): Proposal? {
        val now = clock()
        if (chatsSince < CHATS_BETWEEN || pending.size >= AUTO_PENDING_LIMIT || !autoBudgetLeft(now)) return null
        return suggest(helper, now, counted = true)
    }

    /** User pressed "ask Vex for an idea": ignores the chat/day pacing but still respects the pending limit. */
    suspend fun suggestNow(helper: IdeaHelper?): ProposeResult {
        if (pending.size >= MAX_PENDING) return ProposeResult.Refused("I already have $MAX_PENDING ideas waiting. Approve or reject some first.")
        capRefusal(clock())?.let { return it }
        val p = suggest(helper, clock(), counted = false)
        if (p != null) countUser(ProposeResult.Added(p))
        return if (p != null) ProposeResult.Added(p) else ProposeResult.Refused("I'm all out of ideas for now. Chat with me a bit more, or tell me one with “idea: …”.")
    }

    private suspend fun suggest(helper: IdeaHelper?, now: Long, counted: Boolean): Proposal? {
        chatsSince = 0
        var result: Proposal? = null
        if (helper != null) {
            val raw = runCatching { helper.suggest(behavior, store.chat.takeLast(14), store.notes.takeLast(6)) }.getOrNull()
            IdeaJson.parse(raw, "vex-online", now, newId())?.let { d -> (propose(d) as? ProposeResult.Added)?.let { result = it.proposal } }
        }
        if (result == null) {
            for (d in RuleSuggestor.candidates(behavior, store.chat, store.state, history, newId(), now)) {
                val r = propose(d)
                if (r is ProposeResult.Added) { result = r.proposal; break }
            }
        }
        if (result != null && counted) { autoCount++ }
        save()
        return result
    }

    private fun readObj(f: File) = try { if (f.exists()) JSONObject(f.readText()) else null } catch (_: Exception) { null }
    private fun write(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, ".${f.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }
}

/** Offline, deterministic idea generator used when the online brain is off or has nothing. */
object RuleSuggestor {
    private val CATCHES = listOf("Tentacles up.", "Hunt mode: snacks.", "Zero-g and zero worries.", "Just lurking. Productively.", "Bolts and noodles!")

    fun candidates(b: Behavior, chat: List<ChatTurn>, s: PetState, history: List<Proposal>, id: String, now: Long): List<Proposal> {
        val out = mutableListOf<Proposal>()
        var n = 0
        fun mk(kind: Kind, key: String = "", value: String = "") = Proposal(id + "r" + (n++), kind, key, value, false, "vex-rules", now)
        // 1) a command pair you keep doing back-to-back becomes a shortcut
        val cmds = chat.filter { it.who == "me" }.map { Commands.parse(it.text).name }
        val pairs = HashMap<Pair<String, String>, Int>()
        for (i in 0 until cmds.size - 1) {
            val a = cmds[i]; val c = cmds[i + 1]
            if (a in Validator.BASE_COMMANDS && c in Validator.BASE_COMMANDS && a != c && a != "note" && c != "note" && a != "help" && c != "help") pairs.merge(a to c, 1, Int::plus)
        }
        pairs.filter { it.value >= 3 }.maxByOrNull { it.value }?.let { (pair, _) ->
            val words = pair.toList().map { if (it == "zerog") "zero g" else it }
            val existing = b.shortcuts.any { sc -> sc.commands.map { Commands.parse(it).name } == pair.toList() }
            if (!existing) {
                var phrase = "my usual"; var k = 2
                while (b.shortcuts.any { it.phrase.equals(phrase, true) }) phrase = "my usual ${k++}"
                out += mk(Kind.SHORTCUT, phrase, words.joinToString("|"))
            }
        }
        // 2) if he's often hungry, offer gentler hunger
        if (b.tuning.hunger >= 1.0 && s.hunger < 30) out += mk(Kind.TUNING, "hunger", "0.85")
        // 3) a greeting if he has none
        if (b.greeting.isBlank()) out += mk(Kind.GREETING, value = "Boo. Miss me?")
        // 4) a new catchphrase
        CATCHES.firstOrNull { c -> b.catchphrases.none { it.equals(c, true) } }?.let { out += mk(Kind.CATCHPHRASE, value = it) }
        return out
    }
}
