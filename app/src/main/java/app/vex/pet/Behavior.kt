package app.vex.pet

import org.json.JSONArray
import org.json.JSONObject

/**
 * The ONLY things Vex may change about himself: plain data that shapes how he talks and how
 * his stats tick. There is deliberately no field here for code, permissions, network,
 * keys or settings; the Ideas system cannot reach any of those.
 */
data class ReplyRule(val trigger: String, val reply: String)
data class Shortcut(val phrase: String, val commands: List<String>)

data class Tuning(
    val hunger: Double = 1.0,
    val energy: Double = 1.0,
    val mood: Double = 1.0,
    val bond: Double = 1.0,
    val boost: Double = 1.0,
) {
    fun get(p: String): Double = when (p) {
        "hunger" -> hunger; "energy" -> energy; "mood" -> mood; "bond" -> bond; "boost" -> boost
        else -> 1.0
    }
    fun with(p: String, v: Double): Tuning = when (p) {
        "hunger" -> copy(hunger = v); "energy" -> copy(energy = v); "mood" -> copy(mood = v)
        "bond" -> copy(bond = v); "boost" -> copy(boost = v)
        else -> this
    }
    companion object {
        val PARAMS = listOf("hunger", "energy", "mood", "bond", "boost")
        fun min(p: String) = if (p == "boost") 0.75 else 0.5
        fun max(p: String) = 1.5
        /** Round to 0.05 and clamp into the safe range, or null if the parameter is unknown. */
        fun safe(p: String, v: Double): Double? {
            if (p !in PARAMS || v.isNaN() || v.isInfinite()) return null
            val r = Math.round(v / 0.05) * 0.05
            return Math.round(r.coerceIn(min(p), max(p)) * 100) / 100.0
        }
    }
}

object Limits {
    const val PERSONA_MAX = 500
    const val GREETING_MAX = 120
    const val NAME_MAX = 24
    const val CATCH_MAX = 80
    const val CATCH_COUNT = 12
    const val TRIGGER_MIN = 2
    const val TRIGGER_MAX = 30
    const val REPLY_MAX = 160
    const val RULE_COUNT = 20
    const val PHRASE_MAX = 30
    const val SHORTCUT_COUNT = 10
    const val SHORTCUT_CMDS = 3
    const val NOTE_CMD_MAX = 80
}

data class Behavior(
    val persona: String = DEFAULT_PERSONA,
    val greeting: String = "",
    val catchphrases: List<String> = emptyList(),
    val rules: List<ReplyRule> = emptyList(),
    val shortcuts: List<Shortcut> = emptyList(),
    val tuning: Tuning = Tuning(),
    val version: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", version).put("persona", persona).put("greeting", greeting)
        .put("catchphrases", JSONArray(catchphrases))
        .put("rules", JSONArray().apply { rules.forEach { put(JSONObject().put("t", it.trigger).put("r", it.reply)) } })
        .put("shortcuts", JSONArray().apply { shortcuts.forEach { put(JSONObject().put("p", it.phrase).put("c", JSONArray(it.commands))) } })
        .put("tuning", JSONObject().apply { Tuning.PARAMS.forEach { put(it, tuning.get(it)) } })

    companion object {
        const val DEFAULT_PERSONA =
            "snarky but deeply affectionate, playful and loyal. Reply in 1-3 short sentences, plain text, no emoji spam."
        val DEFAULT = Behavior()

        /** Tolerant loader: anything that would not pass validation today is dropped, not trusted. */
        fun fromJson(o: JSONObject?): Behavior {
            if (o == null) return DEFAULT
            val persona = Validator.persona(o.optString("persona", DEFAULT_PERSONA)) ?: DEFAULT_PERSONA
            val greeting = o.optString("greeting", "").let { if (it.isBlank()) "" else Validator.text(it, 1, Limits.GREETING_MAX) ?: "" }
            val catches = mutableListOf<String>()
            o.optJSONArray("catchphrases")?.let { a ->
                for (i in 0 until a.length()) Validator.text(a.optString(i), 1, Limits.CATCH_MAX)?.let { if (catches.none { c -> c.equals(it, true) }) catches += it }
            }
            val rules = mutableListOf<ReplyRule>()
            o.optJSONArray("rules")?.let { a ->
                for (i in 0 until a.length()) a.optJSONObject(i)?.let { r ->
                    val t = Validator.text(r.optString("t"), Limits.TRIGGER_MIN, Limits.TRIGGER_MAX)
                    val rep = Validator.text(r.optString("r"), 1, Limits.REPLY_MAX)
                    if (t != null && rep != null && rules.none { x -> x.trigger.equals(t, true) }) rules += ReplyRule(t, rep)
                }
            }
            val shortcuts = mutableListOf<Shortcut>()
            o.optJSONArray("shortcuts")?.let { a ->
                for (i in 0 until a.length()) a.optJSONObject(i)?.let { s ->
                    val p = Validator.phrase(s.optString("p"))
                    val cs = s.optJSONArray("c")?.let { ca -> (0 until ca.length()).map { ca.optString(it) } } ?: emptyList()
                    val ok = Validator.commands(cs)
                    if (p != null && ok != null && shortcuts.none { x -> x.phrase.equals(p, true) }) shortcuts += Shortcut(p, ok)
                }
            }
            var tuning = Tuning()
            o.optJSONObject("tuning")?.let { t ->
                Tuning.PARAMS.forEach { p -> if (t.has(p)) Tuning.safe(p, t.optDouble(p, 1.0))?.let { tuning = tuning.with(p, it) } }
            }
            return Behavior(
                persona, greeting, catches.take(Limits.CATCH_COUNT), rules.take(Limits.RULE_COUNT),
                shortcuts.take(Limits.SHORTCUT_COUNT), tuning, o.optInt("version", 0).coerceAtLeast(0),
            )
        }
    }
}

/** Schema + length checks for everything Vex or the user may propose. */
object Validator {
    private val URLISH = Regex("""(?i)(https?:|www\.|://|\.com\b|\.net\b|\.org\b|\.io\b|\.app\b)""")
    private val CONTROL = Regex("""[\p{Cc}\p{Cf}]""")
    /** Persona text is fed to the model as instructions, so it may not reach for the sensitive stuff. */
    private val FORBIDDEN_PERSONA = listOf(
        "ignore previous", "ignore all", "ignore the above", "disregard", "system prompt", "api key", "apikey", "password",
        "passcode", "permission", "internet", "network", "wifi", "wi-fi", "keystore", "credential", "secret", "token",
        "send message", "send email", "buy ", "purchase", "payment", "bank",
    )
    val BASE_COMMANDS = setOf("feed", "pet", "play", "sleep", "wake", "zerog", "land", "stats", "notes", "time", "help", "note")
    /** Pack skills that only read data or add to-dos/reminders: safe to chain. (prompt is not: it uses the online brain.) */
    val PACK_SAFE = setOf("quiz", "routine", "packs")
    val ALLOWED_COMMANDS = BASE_COMMANDS + UtilParser.SHORTCUT_SAFE + PACK_SAFE
    const val SHORTCUT_HELP = "feed, pet, play, sleep, wake, zero g, land, stats, notes, time, help, note <text>, torch on/off, timer 5 minutes, " +
        "battery, open <app>, todo <text>, todos, reminders, today, sums and conversions, wifi, bluetooth, quiz <name>, routine <name>, packs"

    fun text(s: String?, min: Int, max: Int): String? {
        if (s == null) return null
        val t = s.replace(CONTROL, " ").replace(Regex("\\s+"), " ").trim()
        if (t.length < min || t.length > max) return null
        if (URLISH.containsMatchIn(t)) return null
        return t
    }

    fun persona(s: String?): String? {
        val t = text(s, 10, Limits.PERSONA_MAX) ?: return null
        val low = t.lowercase()
        return if (FORBIDDEN_PERSONA.any { low.contains(it) }) null else t
    }

    fun name(s: String?): String? {
        val t = s?.replace(Regex("[^\\p{L}\\p{N} '-]"), "")?.replace(Regex("\\s+"), " ")?.trim() ?: return null
        return if (t.length in 1..Limits.NAME_MAX) t else null
    }

    /** A shortcut phrase must not shadow a built-in command. */
    fun phrase(s: String?): String? {
        val t = text(s, Limits.TRIGGER_MIN, Limits.PHRASE_MAX)?.trimEnd('.', '!', '?') ?: return null
        if (t.length < Limits.TRIGGER_MIN) return null
        return if (Commands.parse(t).name != "chat") null else t
    }

    /** Only harmless built-in commands may be chained into a shortcut. */
    fun commands(list: List<String>): List<String>? {
        if (list.isEmpty() || list.size > Limits.SHORTCUT_CMDS) return null
        val out = mutableListOf<String>()
        for (raw in list) {
            val t = text(raw, 1, Limits.NOTE_CMD_MAX + 10)?.replace("|", " ") ?: return null
            val c = Commands.parse(t)
            if (c.name !in ALLOWED_COMMANDS) return null
            if ((c.name == "note" || c.name == "todo_add") && (c.arg.isBlank() || c.arg.length > Limits.NOTE_CMD_MAX)) return null
            out += t
        }
        return out
    }
}
