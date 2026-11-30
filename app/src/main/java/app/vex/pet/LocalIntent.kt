package app.vex.pet

/**
 * On-device rewrite of messy utility requests into a single command line.
 * Used *before* the online brain, so reminders, timers, maths and conversions stay fast and offline.
 * Returns null when it isn't sure — vague requests can still go to the online helper.
 */
object LocalIntents {
    private val I = RegexOption.IGNORE_CASE
    private val POLITE = Regex(
        """^\s*(?:please\s+|can you\s+|could you\s+|would you\s+|will you\s+|i want you to\s+|i need you to\s+|i'd like you to\s+|id like you to\s+)?""",
        I,
    )
    private val TYPOS = listOf(
        Regex("""\btommor?ow\b""", I) to "tomorrow",
        Regex("""\btonigt\b""", I) to "tonight",
        Regex("""\bremid(?:\s+me)?\b""", I) to "remind me",
        Regex("""\balaram\b""", I) to "alarm",
        Regex("""\bminuites?\b""", I) to "minutes",
        Regex("""\bcaclulate\b""", I) to "calculate",
        Regex("""\bwats\b""", I) to "what's",
    )

    /** A command line, or null if this shouldn't be forced through the utility handlers. */
    fun rewrite(raw: String): String? {
        var t = Commands.stripPrefix(raw).trim().trimEnd('.', '!', '?')
        if (t.isBlank()) return null
        for ((pat, rep) in TYPOS) t = pat.replace(t, rep)
        t = POLITE.replace(t, "").trim()
        m("""(?:set\s+(?:a\s+)?|start\s+(?:a\s+)?|give me\s+(?:a\s+)?)?timer(?:\s+for)?\s+(\d+)\s*(minutes?|mins?|seconds?|secs?|hours?|hrs?)""", t)?.let {
            return "timer ${it.groupValues[1]} ${it.groupValues[2]}"
        }
        m("""(?:i need to|i have to|i've got to|add|put)\s+(.+?)\s+(?:on|to|in)\s+(?:my\s+)?(?:to-?do|todo|task)\s+list""", t)?.let {
            return "todo ${it.groupValues[1]}"
        }
        m("""(?:add|make|create)\s+(?:a\s+)?(?:to-?do|todo|task)\s+(?:to\s+|for\s+)?(.+)""", t)?.let {
            return "todo ${it.groupValues[1]}"
        }
        m("""(?:what's|whats|what is|how much is)\s+(.+)""", t)?.let { q ->
            val rest = q.groupValues[1]
            if (Calc.looksLikeMath(rest) || Calc.convertRequest(rest) != null) {
                Commands.parse(rest).takeIf { it.name in UtilParser.NAMES }?.let { return it.raw.ifBlank { rest } }
            }
        }
        // Time first, then the thing: "remind me in 20 minutes to stretch"
        m("""(?:remind me|nudge me|don't let me forget)\s+(in \d+\s+(?:minutes?|mins?|hours?|hrs?)|tomorrow(?:\s+at\s+\S+)?|tonight(?:\s+at\s+\S+)?|at\s+\d{1,2}(?::\d{2})?\s*(?:am|pm)?)\s+(?:to\s+)?(.+)""", t)?.let {
            val when_ = it.groupValues[1].trim()
            val thing = it.groupValues[2].trim().removePrefix("to ").trim()
            if (thing.isNotBlank()) return "remind me $when_ to $thing"
        }
        // A clearly dated reminder, but worded politely / out of order. Leave vague "remind me later" alone.
        m("""(?:remind me|nudge me|don't let me forget)\s+(?:to\s+)?(.+?)\s+(in \d+\s+(?:minutes?|mins?|hours?|hrs?)|tomorrow(?:\s+at\s+\S+)?|tonight(?:\s+at\s+\S+)?|at\s+\d{1,2}(?::\d{2})?\s*(?:am|pm)?|on \w+ at .+)""", t)?.let {
            val thing = it.groupValues[1].trim().removePrefix("to ").trim()
            val when_ = it.groupValues[2].trim()
            if (thing.isNotBlank()) return "remind me $when_ to $thing"
        }
        return null
    }

    private fun m(r: String, s: String) = Regex(r, I).find(s)
}
