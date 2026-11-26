package app.vex.pet

data class Note(val text: String, val at: Long)
data class ChatTurn(val who: String, val text: String, val at: Long)

/** Everything a brain may look at. No accounts, keys or network data. */
data class BrainContext(
    val name: String,
    val statsLine: String,
    val notes: List<Note>,
    val recent: List<ChatTurn>,
)

interface Brain {
    val label: String
    suspend fun reply(userText: String, ctx: BrainContext): String
}

/** Offline, deterministic-ish fallback used when Gemini Nano / AICore is unavailable. */
class RuleBrain(private val pick: (Int) -> Int = { n -> (0 until n).random() }) : Brain {
    override val label = "rule-based (offline)"

    private fun one(vararg lines: String) = lines[pick(lines.size).coerceIn(0, lines.size - 1)]

    override suspend fun reply(userText: String, ctx: BrainContext): String = respond(userText, ctx)

    fun respond(userText: String, ctx: BrainContext): String {
        val t = userText.lowercase()
        fun has(vararg w: String) = w.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(t) }
        return when {
            t.isBlank() -> "I heard static. Very artistic."
            has("hi", "hello", "hey", "yo", "morning", "evening") ->
                one("Hey. I was guarding the screen. From what? Exactly.", "You're back. I pretended not to notice. Badly.", "Hello, warm-blooded friend.")
            has("thanks", "thank you", "cheers", "ta") ->
                one("Anytime. I accept payment in snacks.", "Noted, filed, cherished.", "You're welcome. Tell no one I'm nice.")
            has("love", "like you", "cute", "good boy", "best") ->
                one("I'm a tentacled hunter machine. I am not blushing. My eyes are just… greener.", "Affection detected. Tentacles wiggling involuntarily.")
            has("sad", "tired", "stressed", "bad day", "lonely", "upset") ->
                one("Come here. I'll hover menacingly at whatever's bothering you.", "Rough one? Drink some water, then tell me one small thing to do next.", "I'm right here. Small steps. I'll keep watch.")
            has("bored", "boring") ->
                one("Say \"zero g\" and watch me drift like a lost satellite.", "We could play. Or I could stare at you. Your call.")
            has("joke", "funny") ->
                one("Why did the squid cross the screen? To get to the other tab.", "I tried to write a joke about tentacles. It got out of hand. Eight times.")
            has("who are you", "what are you", "your name") ->
                "I'm ${ctx.name}. Biomechanical squid, part-time pet, full-time lurker. I live on this phone."
            has("hungry", "food", "eat") ->
                "If you're offering, say \"feed\". If you're asking about you, go eat something real."
            has("weather", "news", "search", "google", "internet") ->
                "I live fully offline on this phone, so no web for me. Ask me to take a note instead."
            t.endsWith("?") ->
                one("Good question. My offline brain is small, so I'll say: trust your gut, then check twice.", "Hmm. I'd need a bigger brain for that one. Want me to note it so you remember to look it up?")
            else -> one("Mm-hm. Logged in my squishy memory.", "Interesting. Tell me more, or say \"help\" for my tricks.", "I'm listening. Tentacles at attention.")
        }
    }
}

object Persona {
    /** Compact prompt for Gemini Nano. Kept well under the ~4k-token input limit. */
    fun prompt(userText: String, ctx: BrainContext): String {
        val notes = ctx.notes.takeLast(6).joinToString("\n") { "- ${it.text.take(160)}" }.ifBlank { "(none)" }
        val turns = ctx.recent.takeLast(8).joinToString("\n") { "${if (it.who == "me") "Friend" else ctx.name}: ${it.text.take(300)}" }
        return """
You are ${ctx.name}, a small biomechanical squid pet who lives on the user's phone.
Personality: snarky but deeply affectionate, playful, loyal. Reply in 1-3 short sentences, plain text, no emoji spam.
You run fully offline. Never claim to browse, send messages, buy things, or access accounts. Never ask for passwords.
Current stats: ${ctx.statsLine}
Things the user asked you to remember:
$notes
Recent chat:
$turns
Friend: ${userText.take(600)}
${ctx.name}:
""".trimIndent()
    }

    fun clean(raw: String, name: String): String =
        raw.trim().removePrefix("$name:").trim().lines().take(6).joinToString("\n").take(600)
}
