package app.vex.pet

import java.time.Instant
import java.time.ZoneId

/** Things only the phone can do. The engine describes them; MainActivity's PhoneActions runs them. */
sealed class PhoneAction {
    /** Needs an on-screen confirmation before running. */
    open val risky: Boolean get() = false
    data class Torch(val on: Boolean) : PhoneAction()
    data class Timer(val seconds: Int, val label: String) : PhoneAction()
    data class Alarm(val hour: Int, val minute: Int, val label: String, val at: Long) : PhoneAction()
    data class OpenApp(val name: String) : PhoneAction()
    object Battery : PhoneAction() { override fun toString() = "Battery" }
    /** percent 0-100, or delta +1/-1, or mode silent/vibrate/normal */
    data class Volume(val percent: Int? = null, val delta: Int = 0, val mode: String? = null) : PhoneAction() {
        override val risky get() = mode == "silent" || mode == "vibrate"
    }
    data class SettingsPanel(val which: String) : PhoneAction()
    data class Call(val who: String) : PhoneAction() { override val risky get() = true }
    data class Sms(val who: String, val body: String) : PhoneAction() { override val risky get() = true }
}

data class UtilOut(
    val reply: String,
    val actions: List<PhoneAction> = emptyList(),
    val planChanged: Boolean = false,
    /** The request was about a utility but I couldn't pin it down: a smarter parser may retry. */
    val fuzzy: Boolean = false,
)

/** Recognises utility requests. Only the command NAME is decided here; details are parsed when run. */
object UtilParser {
    private val I = RegexOption.IGNORE_CASE
    /** Every utility command name. */
    val NAMES = setOf("remind", "reminders", "cancel_reminder", "alarm", "timer", "todo_add", "todos", "todo_done", "todo_clear",
        "agenda", "checkin", "torch", "battery", "volume", "settings_panel", "open_app", "call", "sms", "calc", "convert", "tip", "gst")
    /** Safe enough to chain in an approved IDEAS shortcut (no calls, texts, volume or cancelling). */
    val SHORTCUT_SAFE = setOf("torch", "timer", "battery", "open_app", "todos", "todo_add", "reminders", "agenda", "calc", "convert", "tip", "gst", "settings_panel")

    private fun m(r: String, s: String) = Regex(r, I).matchEntire(s)

    fun classify(t: String): Command? {
        val low = t.lowercase().trim()
        fun c(name: String, arg: String = t) = Command(name, arg.trim(), t)
        // reminders
        if (low in setOf("reminders", "my reminders", "list reminders", "show reminders", "show my reminders", "what are my reminders", "any reminders")) return c("reminders", "")
        m("""(?:cancel|delete|remove|clear|forget|stop)\s+(?:the\s+|my\s+)?(all\s+)?reminders?\s*(?:number\s+|#)?(.*)""", t)?.let { mm ->
            return c("cancel_reminder", if (mm.groupValues[1].isNotBlank()) "all" else mm.groupValues[2].ifBlank { if (low.contains("reminders")) "all" else "" })
        }
        m("""(?:remind\s+me|set\s+(?:a\s+)?reminder|reminder|remind)\b[\s,:]*(.*)""", t)?.let { return c("remind", it.groupValues[1]) }
        // alarms and timers (handed to the Clock app)
        m("""(?:wake\s+me(?:\s+up)?|set\s+(?:an?\s+|my\s+)?alarm|alarm)\b\s*(?:for\s+)?(.*)""", t)?.let { return c("alarm", it.groupValues[1]) }
        m("""(?:set\s+(?:a\s+)?timer|start\s+(?:a\s+)?timer|timer)\b\s*(?:for\s+)?(.*)""", t)?.let { return c("timer", it.groupValues[1]) }
        m("""(\S+\s+(?:seconds?|secs?|minutes?|mins?|hours?|hrs?))\s+timer""", t)?.let { return c("timer", it.groupValues[1]) }
        // to-dos and agenda
        if (low in setOf("todos", "to-dos", "to dos", "todo", "to-do", "my todos", "my to-dos", "todo list", "to-do list", "to do list", "my list", "show todos", "show my todos", "show to-dos", "list todos", "what's on my list", "whats on my list")) return c("todos", "")
        m("""(?:add\s+)?(?:a\s+)?(?:todo|to-do|to do|task)\s*[:\-]?\s+(.+)""", t)?.let { return c("todo_add", it.groupValues[1]) }
        m("""add\s+(.+?)\s+to\s+(?:my\s+|the\s+)?(?:todo|to-do|to do|task|shopping)\s*list""", t)?.let { return c("todo_add", it.groupValues[1]) }
        m("""(?:done|tick(?:\s+off)?|check\s+off|finished|completed)\s+(.+)""", t)?.let { return c("todo_done", it.groupValues[1]) }
        if (low in setOf("clear done", "clear completed", "clear finished", "clear ticked")) return c("todo_clear", "")
        if (low in setOf("agenda", "today", "my day", "what's on today", "whats on today", "what's on", "whats on", "plan for today", "check in", "check-in", "what's today")) return c("agenda", "")
        m("""(?:morning\s+)?check[\s-]?in\s+(on|off|at\s+.+|\d.+)""", t)?.let { return c("checkin", it.groupValues[1]) }
        // phone bits
        m("""(?:turn\s+|switch\s+)?(on|off)\s+(?:the\s+)?(?:torch|flashlight|flash\s*light|light)""", t)?.let { return c("torch", it.groupValues[1]) }
        m("""(?:turn\s+|switch\s+)?(?:the\s+)?(?:torch|flashlight|flash\s*light|light)\s+(on|off)""", t)?.let { return c("torch", it.groupValues[1]) }
        if (low in setOf("torch", "flashlight", "lumos")) return c("torch", if (low == "lumos") "on" else "toggle")
        if (low == "nox") return c("torch", "off")
        if (low.matches(Regex("""(?:what'?s\s+(?:my\s+|the\s+)?|how\s+much\s+|check\s+(?:my\s+)?)?battery(?:\s+level|\s+left|\s+status)?\??"""))) return c("battery", "")
        m("""(?:set\s+)?(?:the\s+)?volume\s*(?:to\s+)?(.*)""", t)?.let { return c("volume", it.groupValues[1].ifBlank { "show" }) }
        m("""turn\s+(?:it|the\s+volume|the\s+sound)\s+(up|down)""", t)?.let { return c("volume", it.groupValues[1]) }
        if (low in setOf("silent", "silent mode", "go silent", "mute", "mute phone", "mute my phone", "mute ringer", "put my phone on silent", "phone on silent")) return c("volume", "silent")
        if (low in setOf("vibrate", "vibrate mode", "vibrate only")) return c("volume", "vibrate")
        if (low in setOf("sound on", "unmute", "ringer on", "normal mode", "unmute phone")) return c("volume", "normal")
        m("""(?:open\s+|show\s+)?(wi-?fi|wireless|bluetooth|internet)(?:\s+settings)?""", t)?.let { return c("settings_panel", it.groupValues[1].lowercase().replace("-", "")) }
        // calls and texts (never placed or sent automatically)
        m("""(?:send\s+(?:a\s+)?(?:text|sms|message)\s+to|text|sms|message)\s+(.+)""", t)?.let { return c("sms", it.groupValues[1]) }
        m("""(?:call|ring|phone|dial)\s+(.+)""", t)?.let { mm ->
            val who = mm.groupValues[1].lowercase()
            if (!who.startsWith("you ") && !who.startsWith("me ") && who != "you" && who != "me") return c("call", mm.groupValues[1])
        }
        // apps
        m("""(?:open|launch|start)\s+(?:the\s+|my\s+)?(.+?)(?:\s+app)?""", t)?.let { return c("open_app", it.groupValues[1]) }
        // maths
        if (Regex("""\btip\b""", I).containsMatchIn(low) && Regex("""\d""").containsMatchIn(low)) return c("tip", t)
        if (Regex("""\bgst\b""", I).containsMatchIn(low) && Regex("""\d""").containsMatchIn(low)) return c("gst", t)
        if (Calc.convertRequest(t) != null) return c("convert", t)
        if (Calc.looksLikeMath(t) || Regex("""^(?:calc|calculate)\b""", I).containsMatchIn(low) ||
            Regex("""^(?:what'?s|what is)?\s*-?[\d.]+\s*%\s*of\s+-?[\d.]+\??$""", I).matches(low) ||
            Regex("""^-?[\d.]+\s+is\s+what\s*(?:%|percent)\s+of\s+-?[\d.]+\??$""", I).matches(low)) return c("calc", t)
        return null
    }

    /** Free text that smells like a utility request (worth asking the online brain to rephrase). */
    fun looksActionable(text: String): Boolean = Regex(
        """\b(remind|reminder|ping me|nudge me|don.t let me forget|tonight|tomorrow|in \d+ (?:minutes?|mins?|hours?)|alarm|wake me|timer|to-?do|todo|task list|torch|flashlight|battery|volume|silent|launch|open|call|ring|text|message|sms|convert|exchange|gst|tip|calculate|how much is|percent|celsius|fahrenheit|kilos?|miles?|km|dollars?|euros?|pounds?)\b""",
        RegexOption.IGNORE_CASE).containsMatchIn(text)
}

/** Asks the online brain to rewrite a fuzzy request into one canonical command line (validated afterwards). */
interface IntentHelper { suspend fun canonical(text: String, nowLabel: String): String? }

/** Runs utility commands. Pure Kotlin: Android bits come back as [PhoneAction]s. */
class Assistant(
    val planner: Planner,
    val rates: Rates?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val reminderHint: () -> String? = { null },
) {
    suspend fun run(cmd: Command): UtilOut {
        val now = clock(); val z = zone()
        val a = cmd.arg
        return try { when (cmd.name) {
            "remind" -> {
                val w = TimeParse.parse(a, now, z)
                    ?: return UtilOut("When should I remind you? Try \"remind me in 20 minutes to stretch\" or \"remind me tomorrow 9am to call Dave\".", fuzzy = true)
                val r = planner.addReminder(w.at, w.rest.ifBlank { "Reminder" })
                UtilOut("Okay, I'll remind you ${TimeParse.describe(r.at, now, z)}: ${r.text}." + (reminderHint()?.let { " $it" } ?: ""), planChanged = true)
            }
            "reminders" -> UtilOut(planner.listReminders(now, z))
            "cancel_reminder" -> {
                if (a.isBlank()) return UtilOut("Which one? Say \"cancel reminder 2\" or \"cancel reminder Dave\". " + planner.listReminders(now, z))
                val gone = planner.cancelReminders(a)
                if (gone.isEmpty()) UtilOut("No reminder matches \"$a\".\n" + planner.listReminders(now, z))
                else UtilOut("Cancelled ${gone.size} reminder${if (gone.size == 1) "" else "s"}: " + gone.joinToString("; ") { it.text }, planChanged = true)
            }
            "alarm" -> {
                val aa = if (Regex("""^\d""").containsMatchIn(a.trim())) "at ${a.trim()}" else a
                val w = TimeParse.parse(aa, now, z, preferAm = true)
                    ?: return UtilOut("What time? Try \"wake me at 6:30\" or \"set an alarm for 7am\".", fuzzy = true)
                val zt = Instant.ofEpochMilli(w.at).atZone(z)
                val label = w.rest.ifBlank { "Wake up" }.take(60)
                // The Clock app only takes a time of day; if that would ring earlier than asked, use my own reminder.
                val nextOccur = zt.toLocalDate() == Instant.ofEpochMilli(now).atZone(z).toLocalDate() ||
                    (zt.toLocalDate() == Instant.ofEpochMilli(now).atZone(z).toLocalDate().plusDays(1) && zt.toLocalTime() <= Instant.ofEpochMilli(now).atZone(z).toLocalTime())
                if (!nextOccur) {
                    val r = planner.addReminder(w.at, "⏰ $label")
                    UtilOut("The Clock app can only set the next ${fmtTime(zt.hour, zt.minute)}, so I set a reminder for ${TimeParse.describe(r.at, now, z)} instead.", planChanged = true)
                } else UtilOut("Setting an alarm in your Clock app for ${TimeParse.describe(w.at, now, z)}.", listOf(PhoneAction.Alarm(zt.hour, zt.minute, label, w.at)))
            }
            "timer" -> {
                val ms = TimeParse.duration(a) ?: return UtilOut("How long? Try \"timer 10 minutes\".", fuzzy = true)
                val secs = (ms / 1000).toInt()
                if (secs < 1 || secs > 24 * 3600) return UtilOut("Timers can be 1 second to 24 hours.")
                val label = a.replace(Regex("""(?i)\b(?:for\s+)?\S+\s*(?:seconds?|secs?|minutes?|mins?|hours?|hrs?)\b"""), "").trim().trim(',', '.').removePrefix("for ").ifBlank { "Vex timer" }
                UtilOut("Starting a ${durationText(secs)} timer.", listOf(PhoneAction.Timer(secs, label.take(60))))
            }
            "todo_add" -> {
                val td = planner.addTodo(a) ?: return UtilOut("That to-do was empty (or the list is full).")
                UtilOut("Added to your to-dos: ${td.text}. (${planner.open().size} open)", planChanged = true)
            }
            "todos" -> UtilOut(planner.listTodos())
            "todo_done" -> {
                val td = planner.complete(a) ?: return UtilOut("I can't find a to-do matching \"$a\".\n" + planner.listTodos())
                UtilOut("Ticked off: ${td.text}. ${planner.open().size} left.", planChanged = true)
            }
            "todo_clear" -> UtilOut("Cleared ${planner.clearDone()} finished to-dos.", planChanged = true)
            "agenda" -> UtilOut(planner.summary(now, z))
            "checkin" -> {
                val l = a.lowercase().trim()
                when {
                    l == "off" -> { planner.setCheckin(false); UtilOut("Morning check-in is off.", planChanged = true) }
                    l == "on" -> { planner.setCheckin(true); UtilOut("Morning check-in is on at ${fmtTime(planner.checkinHour, planner.checkinMinute)}.", planChanged = true) }
                    else -> {
                        val w = TimeParse.parse(if (l.startsWith("at")) l else "at $l", now, z, preferAm = true)
                            ?: return UtilOut("Say \"check-in at 7:30\" or \"check-in off\".")
                        val zt = Instant.ofEpochMilli(w.at).atZone(z)
                        planner.setCheckin(true, zt.hour, zt.minute)
                        UtilOut("Morning check-in set for ${fmtTime(zt.hour, zt.minute)} every day.", planChanged = true)
                    }
                }
            }
            "torch" -> {
                val on = when (a.lowercase()) { "on" -> true; "off" -> false; else -> null }
                UtilOut(if (on == false) "Torch off." else "Torch on.", listOf(PhoneAction.Torch(on ?: true)))
            }
            "battery" -> UtilOut("", listOf(PhoneAction.Battery))
            "volume" -> {
                val l = a.lowercase().trim()
                val act = when {
                    l in setOf("silent", "mute", "off", "0") -> PhoneAction.Volume(mode = "silent")
                    l == "vibrate" -> PhoneAction.Volume(mode = "vibrate")
                    l in setOf("normal", "on", "unmute") -> PhoneAction.Volume(mode = "normal")
                    l.startsWith("up") || l == "louder" || l == "higher" -> PhoneAction.Volume(delta = 1)
                    l.startsWith("down") || l == "quieter" || l == "lower" -> PhoneAction.Volume(delta = -1)
                    l in setOf("max", "full", "maximum") -> PhoneAction.Volume(percent = 100)
                    Regex("""(\d{1,3})\s*%?""").matchEntire(l) != null -> PhoneAction.Volume(percent = l.trimEnd('%', ' ').toInt().coerceIn(0, 100))
                    l == "show" -> PhoneAction.Volume()
                    else -> return UtilOut("Say \"volume 50%\", \"volume up\", \"silent\" or \"vibrate\".", fuzzy = true)
                }
                UtilOut("", listOf(act))
            }
            "settings_panel" -> UtilOut("Opening ${if (a.startsWith("blue")) "Bluetooth" else "Wi-Fi"} settings.", listOf(PhoneAction.SettingsPanel(if (a.startsWith("blue")) "bluetooth" else "wifi")))
            "open_app" -> {
                val name = a.trim().trim('.', '!').take(40)
                if (name.isBlank()) UtilOut("Open which app?") else UtilOut("", listOf(PhoneAction.OpenApp(name)))
            }
            "call" -> {
                val who = a.trim().trim('.', '!').take(60)
                if (who.isBlank()) UtilOut("Call who?") else UtilOut("", listOf(PhoneAction.Call(who)))
            }
            "sms" -> {
                val (who, body) = splitMessage(a)
                if (who.isBlank()) UtilOut("Text who?") else UtilOut("", listOf(PhoneAction.Sms(who.take(60), body.take(500))))
            }
            "calc" -> {
                val v = Calc.eval(a)
                UtilOut("${Calc.normalise(a).replace("*", "×").replace("/", "÷")} = ${Calc.fmt(v)}")
            }
            "tip" -> UtilOut(Calc.tip(a))
            "gst" -> UtilOut(Calc.gst(a))
            "convert" -> {
                val req = Calc.convertRequest(a) ?: return UtilOut("Try \"convert 5 km to miles\" or \"100 usd to aud\".", fuzzy = true)
                Calc.convertUnits(req)?.let { return UtilOut(it) }
                val r = rates ?: return UtilOut("I don't know those units.")
                val f = r.code(req.from); val t = r.code(req.to)
                if (f == null || t == null) return UtilOut("I don't know \"${if (f == null) req.from else req.to}\". Units I know: length, weight, volume, temperature, speed, data, and currency codes like AUD, USD, EUR.")
                UtilOut(withDeadline(9_000) { r.convert(req.amount, f, t) }?.getOrElse { e -> if (e is CalcError) throw e else throw CalcError("Couldn't get exchange rates right now.") }
                    ?: "Exchange rates took too long. Try again in a moment.")
            }
            else -> UtilOut("I don't know how to do that yet.")
        } } catch (e: CalcError) { UtilOut(e.message ?: "That didn't compute.") }
    }

    companion object {
        fun fmtTime(h: Int, m: Int): String = "%d:%02d %s".format(if (h % 12 == 0) 12 else h % 12, m, if (h < 12) "am" else "pm")
        fun durationText(secs: Int): String = when {
            secs % 3600 == 0 -> "${secs / 3600} hour${if (secs == 3600) "" else "s"}"
            secs >= 3600 -> "${secs / 3600} h ${(secs % 3600) / 60} min"
            secs % 60 == 0 -> "${secs / 60} minute${if (secs == 60) "" else "s"}"
            secs > 60 -> "${secs / 60} min ${secs % 60} s"
            else -> "$secs second${if (secs == 1) "" else "s"}"
        }

        /** "Dave saying running late", "mum: on my way", "0412 345 678 hello", "Sam I'm here". */
        fun splitMessage(a: String): Pair<String, String> {
            val t = a.trim().removePrefix("to ").trim()
            Regex("""^(.+?)(?:\s+(?:saying|that says|that|with)\s+|\s*:\s*)(.*)$""", RegexOption.IGNORE_CASE).matchEntire(t)?.let { return it.groupValues[1].trim() to it.groupValues[2].trim() }
            Regex("""^(\+?[\d\s()-]{6,})\s+(\D.*)$""").matchEntire(t)?.let { return it.groupValues[1].trim() to it.groupValues[2].trim() }
            val parts = t.split(Regex("\\s+"), limit = 2)
            return parts[0] to (parts.getOrNull(1) ?: "")
        }
    }
}

/** Picks the best launcher entry for a spoken app name. Pure, so it is unit-tested. */
object AppMatcher {
    private val ALIASES = mapOf(
        "maps" to listOf("Maps", "Google Maps"), "google maps" to listOf("Maps"), "youtube" to listOf("YouTube"),
        "messages" to listOf("Messages"), "texts" to listOf("Messages"), "browser" to listOf("Chrome", "Samsung Internet", "Internet"),
        "internet" to listOf("Samsung Internet", "Internet", "Chrome"), "gallery" to listOf("Gallery", "Photos"), "photos" to listOf("Photos", "Gallery"),
        "email" to listOf("Gmail", "Email", "Outlook"), "mail" to listOf("Gmail", "Email"), "play store" to listOf("Play Store"),
        "store" to listOf("Play Store", "Galaxy Store"), "music" to listOf("Spotify", "YouTube Music", "Samsung Music"),
        "clock" to listOf("Clock"), "calculator" to listOf("Calculator"), "calendar" to listOf("Calendar", "Google Calendar"),
        "phone" to listOf("Phone"), "dialer" to listOf("Phone"), "contacts" to listOf("Contacts"), "settings" to listOf("Settings"),
        "files" to listOf("My Files", "Files"), "my files" to listOf("My Files"), "insta" to listOf("Instagram"), "fb" to listOf("Facebook"),
        "whatsapp" to listOf("WhatsApp"), "camera" to listOf("Camera"),
    )

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), "").replace(Regex("\\s+"), " ").trim()

    /** [apps] = label to package. Returns the package or null. */
    fun match(name: String, apps: List<Pair<String, String>>): String? {
        val n = norm(name).removeSuffix(" app").trim()
        if (n.isEmpty()) return null
        val byLabel = apps.map { norm(it.first) to it.second }
        byLabel.firstOrNull { it.first == n }?.let { return it.second }
        ALIASES[n]?.forEach { alias -> byLabel.firstOrNull { it.first == norm(alias) }?.let { return it.second } }
        byLabel.filter { it.first.startsWith(n) }.minByOrNull { it.first.length }?.let { return it.second }
        if (n.length >= 3) byLabel.filter { it.first.split(" ").any { w -> w == n } || it.first.contains(n) }.minByOrNull { it.first.length }?.let { return it.second }
        return null
    }
}

/** Offline "summary" of shared text: the gist without any network. */
object ShareText {
    private val URL = Regex("""https?://[^\s]+""", RegexOption.IGNORE_CASE)

    fun links(text: String): List<String> = URL.findAll(text).map { it.value.trimEnd('.', ',', ')', '"') }.toList()

    fun offlineSummary(text: String, subject: String? = null): String {
        val t = text.trim()
        val urls = links(t)
        val noUrls = URL.replace(t, "").replace(Regex("\\s+"), " ").trim()
        val head = subject?.trim()?.takeIf { it.isNotBlank() }
        val sentences = noUrls.split(Regex("""(?<=[.!?])\s+""")).filter { it.isNotBlank() }
        val gist = sentences.take(2).joinToString(" ").let { if (it.length > 220) it.take(217).trimEnd() + "…" else it }
        val site = urls.firstOrNull()?.let { u -> runCatching { java.net.URI(u).host?.removePrefix("www.") }.getOrNull() }
        return buildString {
            if (head != null) append(head.take(120))
            if (gist.isNotBlank()) { if (isNotEmpty()) append(": "); append(gist) }
            if (site != null) { if (isNotEmpty()) append(" "); append("(link: $site)") }
            if (isEmpty()) append("Something you shared.")
        }
    }

    /** Short line suitable for a note / to-do title. */
    fun title(summary: String, text: String): String {
        val s = summary.ifBlank { text }.replace(Regex("\\s+"), " ").trim()
        return if (s.length > 120) s.take(117) + "…" else s
    }
}
