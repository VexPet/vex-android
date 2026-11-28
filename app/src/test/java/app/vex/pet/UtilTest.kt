package app.vex.pet

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

private val SYD: ZoneId = ZoneId.of("Australia/Sydney")
/** Sunday 29 Nov 2026, 9:51 am Sydney */
private val NOW: Long = ZonedDateTime.of(2026, 11, 29, 9, 51, 0, 0, SYD).toInstant().toEpochMilli()
private fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(SYD)

class TimeParseTest {
    private fun p(s: String, am: Boolean = false) = TimeParse.parse(s, NOW, SYD, am)

    @Test fun relativeTimes() {
        assertEquals(NOW + 20 * 60_000L, p("in 20 minutes to stretch")!!.at)
        assertEquals("stretch", p("in 20 minutes to stretch")!!.rest)
        assertEquals(NOW + 3_600_000L, p("in an hour")!!.at)
        assertEquals(NOW + 30 * 60_000L, p("in half an hour check oven")!!.at)
        assertEquals(NOW + 90 * 60_000L, p("in 1.5 hours")!!.at)
        assertEquals(NOW + 2 * 86_400_000L, p("in 2 days pay rent")!!.at)
        assertEquals(NOW + 75 * 60_000L, p("in 1 hour and 15 minutes")!!.at)
    }

    @Test fun clockTimes() {
        p("at 3 to call Dave")!!.let { assertEquals(15, at(it.at).hour); assertEquals(29, at(it.at).dayOfMonth); assertEquals("call Dave", it.rest) }
        p("to call Dave at 3")!!.let { assertEquals(15, at(it.at).hour); assertEquals("call Dave", it.rest) }
        assertEquals(10, at(p("at 10")!!.at).hour) // 10am still ahead today
        p("at 9")!!.let { assertEquals(21, at(it.at).hour) } // 9am has passed, so 9pm
        p("at 9am")!!.let { assertEquals(30, at(it.at).dayOfMonth); assertEquals(9, at(it.at).hour) }
        p("at 15:30")!!.let { assertEquals(15, at(it.at).hour); assertEquals(30, at(it.at).minute) }
        assertEquals(12, at(p("at noon lunch")!!.at).hour)
        assertNull(p("buy 2 apples")) // a bare number isn't a time
    }

    @Test fun daysAndParts() {
        p("tomorrow 9am call Dave")!!.let { assertEquals(30, at(it.at).dayOfMonth); assertEquals(9, at(it.at).hour); assertEquals("call Dave", it.rest); assertTrue(it.explicitDay) }
        p("tomorrow at 3")!!.let { assertEquals(15, at(it.at).hour) }
        p("tomorrow")!!.let { assertEquals(9, at(it.at).hour) }
        p("tonight at 8 bins")!!.let { assertEquals(20, at(it.at).hour); assertEquals(29, at(it.at).dayOfMonth); assertEquals("bins", it.rest) }
        p("on friday at 10 dentist")!!.let { assertEquals(java.time.DayOfWeek.FRIDAY, at(it.at).dayOfWeek); assertEquals(10, at(it.at).hour); assertEquals("dentist", it.rest) }
        p("this afternoon")!!.let { assertEquals(15, at(it.at).hour) }
        p("on 5 dec at 9 rego")!!.let { assertEquals(12, at(it.at).monthValue); assertEquals(5, at(it.at).dayOfMonth) }
        p("dec 1st")!!.let { assertEquals(1, at(it.at).dayOfMonth) }
    }

    @Test fun alarmsPreferMorning() {
        p("at 6", am = true)!!.let { assertEquals(6, at(it.at).hour); assertEquals(30, at(it.at).dayOfMonth) }
        p("at 6:30pm", am = true)!!.let { assertEquals(18, at(it.at).hour) }
    }

    @Test fun durations() {
        assertEquals(10 * 60_000L, TimeParse.duration("10 minutes"))
        assertEquals(90_000L, TimeParse.duration("90 seconds"))
        assertEquals(5_400_000L, TimeParse.duration("for 1.5 hours"))
        assertNull(TimeParse.duration("pasta"))
    }

    @Test fun describes() {
        assertEquals("today 3:00 pm", TimeParse.describe(ZonedDateTime.of(2026, 11, 29, 15, 0, 0, 0, SYD).toInstant().toEpochMilli(), NOW, SYD))
        assertEquals("tomorrow 9:00 am", TimeParse.describe(ZonedDateTime.of(2026, 11, 30, 9, 0, 0, 0, SYD).toInstant().toEpochMilli(), NOW, SYD))
    }
}

class PlannerTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = NOW

    @Test fun remindersFireOnceAndPersist() {
        val dir = tmp.newFolder(); val p = Planner(dir) { now }
        val r = p.addReminder(NOW + 60_000, "call Dave")
        assertNull("not due yet", p.fire(r.id, NOW - 120_000))
        assertNotNull(p.fire(r.id, NOW + 60_000)); assertNull("only once", p.fire(r.id, NOW + 61_000))
        assertTrue(p.upcoming().isEmpty())
        val p2 = Planner(dir) { now }; assertTrue(p2.reminders.single().fired)
    }

    @Test fun cancelByNumberWordsAndAll() {
        val p = Planner(tmp.newFolder()) { now }
        p.addReminder(NOW + 3_600_000, "bins"); p.addReminder(NOW + 60_000, "call Dave"); p.addReminder(NOW + 7_200_000, "dentist")
        assertEquals("call Dave", p.cancelReminders("1").single().text) // list is sorted by time
        assertEquals("dentist", p.cancelReminders("dent").single().text)
        assertTrue(p.cancelReminders("nothing").isEmpty())
        assertEquals(1, p.cancelReminders("all").size); assertTrue(p.upcoming().isEmpty())
    }

    @Test fun snoozeAndDeletedReminderIsIgnored() {
        val p = Planner(tmp.newFolder()) { now }
        val r = p.addReminder(NOW + 1000, "tea")
        val s = p.snooze(r.id, 10)!!
        assertEquals(NOW + 600_000, s.at); assertNull(p.get(r.id))
        p.cancelById(s.id); assertNull("cancelled alarms that still fire are ignored", p.fire(s.id, NOW + 700_000))
    }

    @Test fun todosTickClearAndSummary() {
        val p = Planner(tmp.newFolder()) { now }
        p.addTodo("buy milk"); p.addTodo("call Mum"); assertNull(p.addTodo("  "))
        assertEquals("call Mum", p.complete("mum")!!.text)
        assertEquals("buy milk", p.complete("1")!!.text)
        assertNull(p.complete("nothing like this"))
        assertEquals(2, p.clearDone()); assertTrue(p.todos.isEmpty())
        p.addTodo("rego"); p.addReminder(ZonedDateTime.of(2026, 11, 29, 15, 0, 0, 0, SYD).toInstant().toEpochMilli(), "call Dave")
        p.addReminder(NOW + 3 * 86_400_000L, "later thing")
        val s = p.summary(NOW, SYD)
        assertTrue(s, s.contains("3:00 pm call Dave")); assertTrue(s.contains("1 to-do: rego")); assertFalse(s.contains("later thing"))
    }

    @Test fun checkinScheduling() {
        val p = Planner(tmp.newFolder()) { now }
        assertEquals(ZonedDateTime.of(2026, 11, 30, 8, 0, 0, 0, SYD).toInstant().toEpochMilli(), p.nextCheckin(NOW, SYD))
        p.setCheckin(true, 10, 15)
        assertEquals(ZonedDateTime.of(2026, 11, 29, 10, 15, 0, 0, SYD).toInstant().toEpochMilli(), p.nextCheckin(NOW, SYD))
        p.setCheckin(false); assertFalse(Planner(tmp.root.listFiles()!!.first()) { now }.checkinOn)
    }

    @Test fun overdueAfterRebootAndBackupRoundTrip() {
        val p = Planner(tmp.newFolder()) { now }
        p.addReminder(NOW + 1000, "missed while off"); p.addTodo("x")
        assertEquals(1, p.overdue(NOW + 5000).size)
        val p2 = Planner(tmp.newFolder()) { now }; p2.importJson(JSONObject(p.toJson().toString()))
        assertEquals(1, p2.upcoming().size); assertEquals(1, p2.open().size)
        val r = p2.addReminder(NOW + 9000, "new"); assertTrue("ids don't collide", p2.reminders.map { it.id }.distinct().size == p2.reminders.size && r.id > 0)
    }
}

class CalcTest {
    private fun e(s: String) = Calc.eval(s)
    @Test fun arithmeticAndPrecedence() {
        assertEquals(87.0, e("12*7+3"), 1e-9)
        assertEquals(20.0, e("(2+3)*4"), 1e-9)
        assertEquals(512.0, e("2^3^2"), 1e-9)
        assertEquals(-5.0, e("-(2+3)"), 1e-9)
        assertEquals(4.0, e("sqrt 16"), 1e-9)
        assertEquals(2.5, e("what is 10 divided by 4"), 1e-9)
        assertEquals(12.0, e("3 times 4"), 1e-9)
        assertEquals(12.0, e("3 x 4"), 1e-9)
        assertEquals(2000.0, e("1,000 + 1,000"), 1e-9)
    }
    @Test fun percentages() {
        assertEquals(12.0, e("15% of 80"), 1e-9)
        assertEquals(88.0, e("80 + 10%"), 1e-9)
        assertEquals(72.0, e("80 - 10%"), 1e-9)
        assertEquals(25.0, e("20 is what percent of 80"), 1e-9)
    }
    @Test fun refusesAnythingThatIsntMaths() {
        for (bad in listOf("System.exit(0)", "2+2; rm -rf", "Runtime.getRuntime()", "1/0", "2^99999", "((((((((((((((((((((((((((((((((((((((((((1))))))))))))))))))))))))))))))))))))))))))", "2+", "x".repeat(300))) {
            try { e(bad); throw AssertionError("accepted $bad") } catch (_: CalcError) {}
        }
    }
    @Test fun formatting() {
        assertEquals("1,234,567.5", Calc.fmt(1234567.5)); assertEquals("0.333333333333", Calc.fmt(1.0 / 3)); assertEquals("42", Calc.fmt(42.0))
    }
    @Test fun tipsAndGst() {
        assertTrue(Calc.tip("tip 15% on 80"), Calc.tip("tip 15% on 80").contains("$12.00, total $92.00"))
        assertTrue(Calc.tip("tip on 50").contains("$5.00") && Calc.tip("tip on 50").contains("I used 10%"))
        assertTrue(Calc.tip("tip 20% on 120 split 4").contains("$36.00 each for 4"))
        assertEquals("$100.00 + 10% GST ($10.00) = $110.00", Calc.gst("add gst 100"))
        assertTrue(Calc.gst("remove gst 110").contains("$100.00 before GST (GST part $10.00)"))
        assertTrue(Calc.gst("gst on 50").contains("= $55.00"))
    }
    @Test fun units() {
        fun c(s: String) = Calc.convertUnits(Calc.convertRequest(s)!!)
        assertEquals("5 km = 3.10686 mi", c("convert 5 km to miles"))
        assertEquals("30 °C = 86 °F", c("30 c to f"))
        assertEquals("98.6 °F = 37 °C", c("98.6 fahrenheit in celsius"))
        assertEquals("10 kg = 22.0462 lb", c("10 kg to pounds"))
        assertEquals("2 cup = 500 ml (metric 250 ml cup)", c("2 cups to ml"))
        assertEquals("100 km/h = 62.1371 mph", c("100 km/h to mph"))
        assertEquals("1 GB = 1000 MB", c("1 gb to mb")); assertEquals("20 GB = 20,000 MB", c("20 gb to mb"))
        assertNull(c("100 usd to aud")) // not units: currency
        try { c("5 kg to km"); throw AssertionError() } catch (_: CalcError) {}
        try { c("-500 c to f"); throw AssertionError() } catch (_: CalcError) {}
    }
}

class RatesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val body = """{"amount":1.0,"base":"EUR","date":"2026-11-27","rates":{"AUD":1.6431,"USD":1.05,"GBP":0.835}}"""

    class GetTransport(var resp: HttpResponse?, var fail: Boolean = false) : HttpTransport {
        var calls = 0; val urls = mutableListOf<String>()
        override fun post(url: String, headers: Map<String, String>, body: String, connectMs: Int, readMs: Int) = throw java.io.IOException("no")
        override fun get(url: String, headers: Map<String, String>, connectMs: Int, readMs: Int): HttpResponse {
            calls++; urls += url; if (fail) throw java.io.IOException("down"); return resp!!
        }
    }

    @Test fun convertsCachesAndWorksOffline() {
        var now = NOW; var online = true
        val dir = tmp.newFolder(); val t = GetTransport(HttpResponse(200, body))
        val r = Rates(dir, t, { now }, { online })
        val out = r.convert(100.0, "USD", "AUD")
        assertTrue(out, out.startsWith("100 USD = 156.49 AUD (rates from 27 Nov 2026"))
        assertEquals("https://api.frankfurter.dev/v1/latest", t.urls.single())
        r.convert(1.0, "EUR", "GBP"); assertEquals("cached for hours", 1, t.calls)
        // later, no internet: last rates are used and labelled
        now += 24 * 3_600_000L; online = false
        val off = Rates(dir, t, { now }, { online }).convert(10.0, "GBP", "EUR")
        assertTrue(off, off.contains("11.98 EUR") && off.contains("rates from 27 Nov 2026, saved offline copy"))
        assertEquals(1, t.calls)
        // online again but the API fails: still the cached copy
        online = true; t.fail = true
        assertTrue(Rates(dir, t, { now }, { online }).convert(1.0, "AUD", "USD").contains("saved offline copy"))
    }

    @Test fun noCacheNoInternetExplains() {
        val r = Rates(tmp.newFolder(), GetTransport(null, fail = true), { NOW }, { true })
        try { r.convert(1.0, "USD", "AUD"); throw AssertionError() } catch (e: CalcError) { assertTrue(e.message!!.contains("internet once")) }
    }

    @Test fun currencyNames() {
        val r = Rates(tmp.newFolder(), GetTransport(null), { NOW }, { false })
        assertEquals("AUD", r.code("aud")); assertEquals("EUR", r.code("euros")); assertEquals("GBP", r.code("quid")); assertNull(r.code("bananas"))
    }
}

class UtilParserTest {
    private fun n(s: String) = Commands.parse(s).name
    @Test fun classifiesUtilityRequests() {
        assertEquals("remind", n("Vex, remind me at 3 to call Dave"))
        assertEquals("remind", n("remind me in 20 minutes to stretch"))
        assertEquals("reminders", n("list reminders"))
        assertEquals("cancel_reminder", n("cancel reminder 2"))
        assertEquals("all", Commands.parse("cancel all reminders").arg)
        assertEquals("alarm", n("wake me at 6"))
        assertEquals("alarm", n("set an alarm for 7:30am"))
        assertEquals("timer", n("timer 10 minutes")); assertEquals("timer", n("set a timer for 5 min")); assertEquals("timer", n("10 minute timer"))
        assertEquals("todo_add", n("todo buy milk")); assertEquals("buy milk", Commands.parse("add buy milk to my to-do list").arg)
        assertEquals("todos", n("my todos")); assertEquals("todo_done", n("done 1")); assertEquals("todo_clear", n("clear done"))
        assertEquals("agenda", n("what's on today")); assertEquals("checkin", n("check-in at 7:30")); assertEquals("checkin", n("check in off"))
        assertEquals("torch", n("torch on")); assertEquals("off", Commands.parse("turn off the flashlight").arg)
        assertEquals("battery", n("battery")); assertEquals("battery", n("what's my battery"))
        assertEquals("volume", n("volume 50%")); assertEquals("volume", n("silent")); assertEquals("volume", n("turn it up"))
        assertEquals("settings_panel", n("wifi")); assertEquals("settings_panel", n("bluetooth settings"))
        assertEquals("open_app", n("open Spotify")); assertEquals("open_app", n("launch google maps"))
        assertEquals("call", n("call Dave")); assertEquals("sms", n("text Mum saying on my way"))
        assertEquals("calc", n("12*7+3")); assertEquals("calc", n("what's 15% of 80")); assertEquals("tip", n("tip 15% on 80"))
        assertEquals("gst", n("add gst 100")); assertEquals("convert", n("convert 5 km to miles")); assertEquals("convert", n("100 usd to aud"))
    }
    @Test fun normalChatAndOldCommandsAreUntouched() {
        assertEquals("chat", n("I love pizza")); assertEquals("chat", n("what is love")); assertEquals("chat", n("did you eat?"))
        assertEquals("rename", n("call you Zorp")); assertEquals("note", n("remember to buy milk")); assertEquals("feed", n("feed"))
        assertEquals("play", n("play")); assertEquals("help", n("help")); assertEquals("chat", n("I had an idea about lunch"))
    }
    @Test fun messageSplitting() {
        assertEquals("Mum" to "on my way", Assistant.splitMessage("Mum saying on my way"))
        assertEquals("Dave" to "late", Assistant.splitMessage("Dave: late"))
        assertEquals("0412 345 678" to "hi there", Assistant.splitMessage("0412 345 678 hi there"))
        assertEquals("Sam" to "I'm here", Assistant.splitMessage("Sam I'm here"))
    }
    @Test fun appMatching() {
        val apps = listOf("Maps" to "com.google.android.apps.maps", "Spotify" to "com.spotify.music", "Camera" to "com.sec.android.app.camera",
            "YouTube Music" to "com.google.android.apps.youtube.music", "YouTube" to "com.google.android.youtube", "My Files" to "com.sec.android.app.myfiles")
        assertEquals("com.spotify.music", AppMatcher.match("spotify", apps))
        assertEquals("com.google.android.apps.maps", AppMatcher.match("google maps", apps))
        assertEquals("com.google.android.youtube", AppMatcher.match("YouTube", apps))
        assertEquals("com.sec.android.app.myfiles", AppMatcher.match("files", apps))
        assertEquals("com.spotify.music", AppMatcher.match("music", apps))
        assertNull(AppMatcher.match("tiktok", apps))
    }
    @Test fun shareSummaries() {
        val s = ShareText.offlineSummary("Check this out https://www.abc.net.au/news/story-123 Big storm hits Sydney tonight. Stay safe. More text here.", "Storm warning")
        assertTrue(s, s.startsWith("Storm warning: Check this out Big storm hits Sydney tonight.") && s.contains("(link: abc.net.au)"))
        assertEquals(listOf("https://www.abc.net.au/news/story-123"), ShareText.links("x https://www.abc.net.au/news/story-123."))
        assertEquals("Something you shared.", ShareText.offlineSummary(""))
        assertTrue(ShareText.offlineSummary("a".repeat(1000)).length < 260)
    }
}

class AssistantEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = NOW
    private fun env(intents: IntentHelper? = null): Triple<Engine, Planner, IdeaManager> {
        val dir = tmp.newFolder(); val store = Store(dir) { now }
        val planner = Planner(dir) { now }; val ideas = IdeaManager(dir, store) { now }
        val a = Assistant(planner, Rates(dir, RatesTest.GetTransport(null, fail = true), { now }, { false }), { now }, { SYD })
        return Triple(Engine(store, RuleBrain { 0 }, { now }, ideas = ideas, assistant = a, intents = intents), planner, ideas)
    }

    @Test fun reminderByTextEndToEnd() = runBlocking {
        val (e, p, _) = env()
        val r = e.handle("Vex, remind me at 3 to call Dave")
        assertEquals("Okay, I'll remind you today 3:00 pm: call Dave.", r.replies.single())
        assertTrue(Effect.PLAN in r.effects); assertEquals("Vex tools", r.source)
        assertEquals(15, at(p.upcoming().single().at).hour)
        assertTrue(e.handle("reminders").replies.single().contains("1. today 3:00 pm: call Dave"))
        assertTrue(e.handle("cancel reminder dave").replies.single().startsWith("Cancelled 1"))
        assertTrue(p.upcoming().isEmpty())
        assertTrue(e.handle("remind me to do the thing").replies.single().startsWith("When should I remind you"))
    }

    @Test fun todosByText() = runBlocking {
        val (e, p, _) = env()
        e.handle("todo buy milk"); e.handle("add call Mum to my to-do list")
        assertEquals(2, p.open().size)
        assertTrue(e.handle("done milk").replies.single().startsWith("Ticked off: buy milk"))
        assertTrue(e.handle("today").replies.single().contains("call Mum"))
    }

    @Test fun phoneActionsComeBackForTheActivity() = runBlocking {
        val (e, _, _) = env()
        assertEquals(PhoneAction.Torch(true), e.handle("torch on").actions.single())
        assertEquals(PhoneAction.Timer(600, "Vex timer"), e.handle("timer 10 minutes").actions.single())
        (e.handle("wake me at 6").actions.single() as PhoneAction.Alarm).let { assertEquals(6, it.hour); assertEquals(0, it.minute) }
        assertEquals(PhoneAction.OpenApp("Spotify"), e.handle("open Spotify").actions.single())
        val call = e.handle("call Dave").actions.single(); assertTrue(call is PhoneAction.Call && call.risky)
        val sms = e.handle("text Mum saying on my way").actions.single() as PhoneAction.Sms
        assertEquals("Mum", sms.who); assertEquals("on my way", sms.body); assertTrue(sms.risky)
        assertTrue((e.handle("silent").actions.single() as PhoneAction.Volume).risky)
        assertFalse((e.handle("volume 40%").actions.single() as PhoneAction.Volume).risky)
        assertEquals(PhoneAction.Battery, e.handle("battery").actions.single())
    }

    @Test fun alarmForALaterDayBecomesAReminder() = runBlocking {
        val (e, p, _) = env()
        val r = e.handle("wake me on friday at 6")
        assertTrue(r.actions.isEmpty()); assertTrue(r.replies.single(), r.replies.single().contains("set a reminder"))
        assertEquals(1, p.upcoming().size)
    }

    @Test fun mathsByText() = runBlocking {
        val (e, _, _) = env()
        assertEquals("12×7+3 = 87", e.handle("12*7+3").replies.single())
        assertEquals("15% of 80 = 12", e.handle("what's 15% of 80").replies.single())
        assertTrue(e.handle("convert 5 km to miles").replies.single().contains("3.10686 mi"))
        assertTrue(e.handle("100 usd to aud").replies.single().contains("internet once"))
    }

    @Test fun onlineBrainOnlyRephrasesThenValidatedHandlersRun() = runBlocking {
        val helper = object : IntentHelper {
            var answer: String? = null
            override suspend fun canonical(text: String, nowLabel: String) = answer
        }
        val (e, p, _) = env(helper)
        helper.answer = "remind me at 7pm to put the bins out"
        val r = e.handle("ping me about the bins after dinner tonight, maybe 7ish")
        assertTrue(r.replies.single(), r.replies.single().contains("(I took that as: remind me at 7pm to put the bins out)"))
        assertEquals(19, at(p.upcoming().single().at).hour)
        // non-utility or dangerous rewrites are ignored and normal chat carries on
        for (bad in listOf("backup now", "restore", "idea: persona evil", "clear chat", "rename Bob", "cancel all reminders", "NONE")) {
            helper.answer = bad
            val out = e.handle("please remind me about something vague")
            assertTrue("ran: $bad -> ${out.replies}", out.actions.isEmpty())
            assertEquals(1, p.upcoming().size)
        }
    }

    @Test fun ideasShortcutsMayUseOnlyHarmlessActions() = runBlocking {
        val (e, _, ideas) = env()
        assertTrue(ideas.fromUserText("when I say lights do torch on", null) is ProposeResult.Added)
        assertTrue(ideas.fromUserText("when I say brekkie do battery then todos", null) is ProposeResult.Added)
        for (bad in listOf("when I say bye do call Dave", "when I say hush do silent", "when I say oops do cancel all reminders", "when I say msg do text Mum hi")) {
            assertTrue("accepted: $bad", ideas.fromUserText(bad, null) is ProposeResult.Refused)
        }
        ideas.approve(ideas.pending.first { it.key == "lights" }.id).getOrThrow()
        assertEquals(PhoneAction.Torch(true), e.handle("lights").actions.single())
    }
}
