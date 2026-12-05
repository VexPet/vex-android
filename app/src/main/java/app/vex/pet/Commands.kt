package app.vex.pet

/** A parsed "Vex, ..." command. [name] is a fixed verb; [arg] is free text. */
data class Command(val name: String, val arg: String = "", val raw: String = "")

object Commands {
    private val SPLIT_THEN = Regex("""\s*,?\s*\b(?:and then|then)\b\s*""", RegexOption.IGNORE_CASE)
    private val PREFIX = Regex("""^\s*(?:hey\s+|ok\s+|okay\s+)?vex\b[\s,:.!-]*""", RegexOption.IGNORE_CASE)

    /** Split speech segments (already split on pauses) further on "then" / "and then". */
    fun splitUtterances(segments: List<String>): List<String> =
        segments.flatMap { it.split(SPLIT_THEN) }
            .map { it.trim().trim(',', '.', ' ') }
            .filter { it.isNotBlank() }

    fun stripPrefix(text: String): String = text.replace(PREFIX, "").trim()

    fun parse(input: String): Command {
        val raw = input.trim()
        val t = stripPrefix(raw).trimEnd('.', '!', '?')
        val low = t.lowercase()
        fun after(vararg heads: String): String? {
            for (h in heads) {
                if (low == h) return ""
                if (low.startsWith("$h ") || low.startsWith("$h:")) return t.substring(h.length).trimStart(':', ' ').trim()
            }
            return null
        }
        return when {
            low.isEmpty() -> Command("empty", raw = raw)
            low in setOf("help", "commands", "what can you do", "what can you do?") -> Command("help", raw = raw)
            low in setOf("feed", "eat", "food", "snack", "feed you", "dinner") -> Command("feed", raw = raw)
            low in setOf("pet", "touch", "pat", "good boy", "scratch") -> Command("pet", raw = raw)
            low in setOf("play", "lets play", "let's play") -> Command("play", raw = raw)
            low in setOf("sleep", "go to sleep", "nap", "bed time", "bedtime") -> Command("sleep", raw = raw)
            low in setOf("wake", "wake up") -> Command("wake", raw = raw)
            low in setOf("zero g", "zero-g", "zero gravity", "float", "zerog") -> Command("zerog", raw = raw)
            low in setOf("land", "stop floating") -> Command("land", raw = raw)
            low in setOf("mood", "stats", "status", "how are you", "how are you?") -> Command("stats", raw = raw)
            low in setOf("notes", "show notes", "list notes", "my notes") -> Command("notes", raw = raw)
            low in setOf("memories", "show memories", "list memories", "my memories", "what do you remember") -> Command("memories", raw = raw)
            low in setOf("memory", "open memory", "memory screen") -> Command("memory_screen", raw = raw)
            low in setOf("forget last", "delete last note", "forget last note") -> Command("forget_last", raw = raw)
            low in setOf("backup", "backup now", "back up", "back up now") -> Command("backup", raw = raw)
            low in setOf("set backup password", "backup password") -> Command("backup_password", raw = raw)
            low in setOf("restore", "restore backup") -> Command("restore", raw = raw)
            low in setOf("brain", "brain status", "local brain") -> Command("brain", raw = raw)
            low in setOf("time", "what time is it", "date", "what's the date", "whats the time") -> Command("time", raw = raw)
            low in setOf("overlay on", "show", "come out", "float on screen") -> Command("overlay_on", raw = raw)
            low in setOf("overlay off", "hide", "go away") -> Command("overlay_off", raw = raw)
            low in setOf("clear chat", "clear history") -> Command("clear_chat", raw = raw)
            laptopChatArg(t) != null -> Command("laptop_chat", laptopChatArg(t)!!, raw)
            laptopStatusArg(low) != null -> Command("laptop_status", laptopStatusArg(low)!!, raw)
            low in setOf("ideas", "show ideas", "my ideas", "pending ideas", "list ideas") -> Command("ideas", raw = raw)
            low in setOf("suggest", "suggest something", "suggest an idea", "give me an idea", "any ideas", "got any ideas", "what would you change") -> Command("idea_ask", raw = raw)
            low.startsWith("idea:") -> Command("idea", stripPrefix(raw).substring(5).trim(), raw)
            low.startsWith("suggest ") -> Command("idea", stripPrefix(raw).substring(8).trim(), raw)
            low in setOf("packs", "my packs", "list packs", "show packs") -> Command("packs", raw = raw)
            low in setOf("quiz", "quiz me", "trivia", "quizzes") -> Command("quiz", raw = raw)
            low in setOf("stop quiz", "end quiz", "quit quiz") -> Command("quiz_stop", raw = raw)
            low in setOf("routines", "list routines", "routine") -> Command("routine", raw = raw)
            low in setOf("prompts", "list prompts", "prompt") -> Command("prompt", raw = raw)
            low in setOf("personas", "list personas", "use persona") -> Command("use_persona", raw = raw)
            else -> {
                after("quiz me on", "quiz", "trivia", "start quiz", "play quiz")?.let { if (it.isNotBlank()) return Command("quiz", it, raw) }
                after("start routine", "run routine", "routine")?.let { if (it.isNotBlank()) return Command("routine", it, raw) }
                after("prompt")?.let { if (it.isNotBlank()) return Command("prompt", it, raw) }
                after("use persona", "persona preset")?.let { if (it.isNotBlank()) return Command("use_persona", it, raw) }
                after("remember that", "remember this", "don't forget that", "dont forget that", "don't forget this", "dont forget this")?.let {
                    if (it.isNotBlank()) return Command("remember_fact", it, raw)
                }
                after("remember I", "remember i", "remember my", "remember I'm", "remember i'm", "remember I've", "remember i've")?.let {
                    if (it.isNotBlank()) {
                        // Keep the first-person / possessive so the stored fact still reads naturally.
                        val kept = when {
                            low.startsWith("remember i ") -> "I $it"
                            low.startsWith("remember my ") -> "my $it"
                            low.startsWith("remember i'm ") || low.startsWith("remember i’m ") -> "I'm $it"
                            low.startsWith("remember i've ") || low.startsWith("remember i’ve ") -> "I've $it"
                            else -> it
                        }
                        return Command("remember_fact", kept, raw)
                    }
                }
                after("what do you remember about", "what did I tell you about", "what did i tell you about", "recall")?.let {
                    if (it.isNotBlank()) return Command("recall", it, raw)
                }
                after("forget that", "forget this memory", "delete memory")?.let { if (it.isNotBlank()) return Command("forget_memory", it, raw) }
                UtilParser.classify(t)?.let { return it }
                after("note", "remember", "take a note", "write down")?.let { if (it.isNotBlank()) return Command("note", it, raw) }
                after("forget")?.let { if (it.isNotBlank()) return Command("forget", it, raw) }
                after("rename", "your name is", "call you")?.let { if (it.isNotBlank()) return Command("rename", it, raw) }
                Command("chat", t, raw)
            }
        }
    }

    const val HELP = """Vex commands (say or type, "Vex," is optional):
• feed · pet · play · sleep · wake
• zero g — weightless drift · land — stop floating
• note <text> / remember <text> · notes · forget last · forget <word>
• remember that <fact> · memories · what do you remember about <thing> · forget that <word>
• stats / mood · time · brain
• idea: <change>  or  suggest <change> — propose an edit to ME (you approve it on IDEAS)
• ideas — what's waiting · suggest — ask me for an idea
• remind me at 3 to call Dave · remind me in 20 minutes … · tomorrow 9am …
• reminders · cancel reminder 2 · wake me at 6 · timer 10 minutes
• todo buy milk · todos · done 1 · clear done · today (your day) · check-in at 7:30 / off
• torch on/off · battery · volume 50% / up / down · silent · vibrate · wifi · bluetooth
• open Spotify · call Dave · text Mum saying on my way (I open the dialer/SMS, you press send)
• 12*7+3 · 15% of 80 · tip 15% on 80 · add gst 100 · remove gst 110
• convert 5 km to miles · 30 c to f · 100 usd to aud
• packs — what your packs add · quiz / quiz <name> · routine <name> · prompt <name>: <text> · use persona <name>
• set backup password · backup now · restore
• laptop: <message>  or  @laptop <message> — send a line to laptop Vex (needs MORE → LAPTOP pairing)
• how's the laptop · laptop status · laptop cpu — live laptop stats, no internet brain needed
• overlay on / off — the floating squid
• rename <name> · clear chat · help
TALK listens for 30 s. Chain commands with a pause or "then"."""

    /** "laptop: hi" or "@laptop hi" / "@laptop: hi". Returns the message (possibly blank). Null if this isn't that command. */
    fun laptopChatArg(t: String): String? {
        val low = t.lowercase()
        for (p in listOf("laptop:", "@laptop:", "@laptop")) {
            if (low.startsWith(p)) return t.substring(p.length).trim()
        }
        return null
    }

    /** Live-stats questions about the already-paired laptop. Not "laptop:" chat, and not a request to pair. */
    fun laptopStatusArg(low: String): String? {
        val t = low.trim().trimEnd('.', '!', '?').trim()
        if (t.startsWith("laptop:") || t.startsWith("@laptop")) return null
        if (!t.contains("laptop")) return null
        val focus = when {
            t.contains("cpu") || t.contains("processor") -> "cpu"
            t.contains("ram") || (t.contains("memory") && !t.contains("remember")) -> "ram"
            else -> ""
        }
        val exact = setOf(
            "how's the laptop", "hows the laptop", "how is the laptop",
            "how's the laptop doing", "hows the laptop doing", "how is the laptop doing",
            "how's laptop vex", "hows laptop vex", "how is laptop vex",
            "how's my laptop", "hows my laptop", "how is my laptop",
            "laptop status", "laptop stats", "laptop health", "laptop ticker", "laptop vitals",
            "laptop vex status", "what's the laptop status", "whats the laptop status", "what is the laptop status",
            "is the laptop awake", "is laptop vex awake",
            "laptop cpu", "laptop ram", "laptop memory",
            "how's the laptop cpu", "hows the laptop cpu", "what's the laptop cpu", "whats the laptop cpu",
        )
        if (t in exact) return focus
        // short "how is / how's … laptop … status/cpu" variants, not pairing or linking talk
        if (t.length > 48) return null
        if (listOf("pair", "link", "connect", "talk to", "tell", "say ", "remember", "idea").any { it in t }) return null
        val asked = t.startsWith("how") || t.startsWith("what") || t.startsWith("is ") || t.startsWith("laptop ")
        val cue = listOf("status", "stats", "cpu", "ram", "ticker", "health", "vitals", "awake").any { it in t }
        return if (asked && cue) focus else null
    }
}
