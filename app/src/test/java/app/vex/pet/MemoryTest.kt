package app.vex.pet

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RetrieveTest {
    @Test fun tokensDropStopsAndSplitWords() {
        assertEquals(listOf("sister", "called", "jane"), Retrieve.tokens("My sister is called Jane."))
        assertTrue(Retrieve.tokens("the a an of to").isEmpty())
    }

    @Test fun tfIdfRanksTheRelevantFact() {
        val docs = listOf(
            Retrieve.tokens("I take milk in tea"),
            Retrieve.tokens("the meeting is on Tuesday"),
            Retrieve.tokens("sister Jane lives in Perth"),
        )
        val idf = Retrieve.idf(docs)
        val q = Retrieve.tokens("where does Jane live")
        val scores = docs.map { Retrieve.cosine(q, it, idf) }
        assertTrue(scores[2] > scores[0] && scores[2] > scores[1])
        assertTrue(scores[2] >= 0.12)
    }
}

class MemoryStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_700_000_000_000L
    private fun store() = MemoryStore(tmp.newFolder()) { now }

    @Test fun addEditDeleteAndRejectLinks() {
        val s = store()
        val a = s.addFact("I take milk in tea")!!
        assertEquals("I take milk in tea", a.text)
        assertEquals("fact", a.kind)
        assertNull(s.addFact("see https://example.com"))
        assertNull(s.addFact("ab")) // too short
        assertEquals(a.id, s.addFact("I take milk in tea")!!.id) // duplicate returns the original
        assertNotNull(s.edit(a.id, "I take oat milk in tea"))
        assertEquals("I take oat milk in tea", s.all().single().text)
        assertEquals("I take oat milk in tea", s.remove(a.id)!!.text)
        assertTrue(s.all().isEmpty())
    }

    @Test fun relevantPullsTheRightMemoriesAndIgnoresNoise() {
        val s = store()
        s.addFact("My sister Jane lives in Perth")
        s.addFact("I take milk in tea")
        s.addFact("The wifi code is written on the router")
        val hits = s.relevant("where does Jane live")
        assertTrue(hits.isNotEmpty())
        assertTrue(hits.first().text.contains("Jane"))
        assertTrue(s.relevant("zzzz qqqq not a thing").isEmpty())
    }

    @Test fun survivesReloadAndBackupRoundTrip() {
        val dir = tmp.newFolder()
        val s = MemoryStore(dir) { now }
        s.addFact("I cycle on Sundays")
        val bak = s.toBackup()
        val t = MemoryStore(tmp.newFolder()) { now }
        assertEquals(1, t.importBackup(bak))
        assertEquals("I cycle on Sundays", t.all().single().text)
        val s2 = MemoryStore(dir) { now }
        assertEquals("I cycle on Sundays", s2.all().single().text)
    }

    @Test fun maybeSummarizeWritesOneNoteAfterAStretchOfChat() {
        val s = store()
        val chat = mutableListOf<ChatTurn>()
        assertNull(s.maybeSummarize(chat))
        repeat(4) { i ->
            chat += ChatTurn("me", "I had a long chat about renovating the kitchen cabinets $i", now + i)
            chat += ChatTurn("vex", "Mm-hm.", now + i)
        }
        val m = s.maybeSummarize(chat)
        assertNotNull(m)
        assertEquals("summary", m!!.kind)
        assertTrue(m.text.contains("kitchen") || m.text.contains("renovat"))
        assertNull(s.maybeSummarize(chat)) // not enough new turns
    }

    @Test fun neverKeepsALinkEvenInASummaryPath() {
        assertNull(MemoryStore.clean("go to www.example.org please"))
    }
}

class MemoryEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_800_000_000_000L
    private fun env(): Pair<Engine, MemoryStore> {
        val dir = tmp.newFolder()
        val store = Store(dir) { now }
        val mem = MemoryStore(dir) { now }
        val ideas = IdeaManager(tmp.newFolder(), store) { now }
        val planner = Planner(tmp.newFolder(), { now })
        val a = Assistant(planner, Rates(dir, RatesTest.GetTransport(null, fail = true), { now }, { false }), { now }, { java.time.ZoneId.of("Australia/Sydney") })
        return Engine(store, RuleBrain { 0 }, { now }, ideas = ideas, assistant = a, memories = mem, planner = planner) to mem
    }

    @Test fun rememberThatStoresAFactAndRecallFindsIt() = runBlocking {
        val (e, mem) = env()
        val r = e.handle("remember that my sister Jane lives in Perth")
        assertTrue(r.replies.single(), r.replies.single().contains("Jane"))
        assertEquals(1, mem.size)
        val hit = e.handle("what do you remember about Jane")
        assertTrue(hit.replies.single(), hit.replies.single().contains("Perth"))
        assertTrue(e.handle("memories").replies.single().contains("Jane"))
        assertTrue(e.handle("forget that Jane").replies.single().startsWith("Forgot"))
        assertEquals(0, mem.size)
    }

    @Test fun rememberWithoutThatStillTakesANote() = runBlocking {
        val (e, mem) = env()
        e.handle("remember buy milk")
        assertEquals(0, mem.size)
        assertEquals("buy milk", e.store.notes.single().text)
    }

    @Test fun memoriesAreIncludedInTheBrainContext() = runBlocking {
        val (e, _) = env()
        e.handle("remember that I take milk in tea")
        val ctx = e.context("tea")
        assertTrue(ctx.memories.any { it.text.contains("milk") })
        assertTrue(Persona.system(ctx).contains("milk in tea"))
    }

    @Test fun backupsCarryMemories() = runBlocking {
        val (e, mem) = env()
        e.handle("remember that the spare key is in the drawer")
        val bak = mem.toBackup()
        mem.remove(mem.all().single().id)
        assertEquals(0, mem.size)
        mem.importBackup(bak)
        assertEquals("the spare key is in the drawer", mem.all().single().text)
    }

    @Test fun openingMemoryIsAnEffect() = runBlocking {
        val (e, _) = env()
        val r = e.handle("memory")
        assertTrue(Effect.MEMORY in r.effects)
    }
}

class LocalIntentTest {
    @Test fun rewritesPoliteAndMistypedUtilityRequests() {
        assertEquals("timer 10 minutes", LocalIntents.rewrite("can you set a timer for 10 minutes"))
        assertEquals("todo buy milk", LocalIntents.rewrite("add buy milk to my to-do list"))
        val rem = LocalIntents.rewrite("remind me to call Dave in 20 minutes")
        assertNotNull(rem); assertTrue(rem!!, rem.startsWith("remind me"))
        val typo = LocalIntents.rewrite("remid me in 5 minutes to stretch")
        assertNotNull(typo); assertTrue(typo!!, typo.contains("remind me") && typo.contains("stretch"))
        assertNull("vague requests stay unset so the online helper can try", LocalIntents.rewrite("ping me about the bins after dinner tonight, maybe 7ish"))
    }

    @Test fun engineUsesLocalRewriteBeforeANetworkHelper() = runBlocking {
        val tmp = org.junit.rules.TemporaryFolder(); tmp.create()
        try {
            var now = 1_800_000_000_000L
            var calledOnline = 0
            val online = object : IntentHelper {
                override suspend fun canonical(text: String, nowLabel: String): String? {
                    calledOnline++; return "remind me at 7pm to put the bins out"
                }
            }
            val store = Store(tmp.newFolder()) { now }
            val planner = Planner(tmp.newFolder(), { now })
            val ideas = IdeaManager(tmp.newFolder(), store) { now }
            val a = Assistant(planner, null, { now }, { java.time.ZoneId.of("Australia/Sydney") })
            val e = Engine(store, RuleBrain { 0 }, { now }, ideas = ideas, assistant = a, intents = online, planner = planner)
            val r = e.handle("can you set a timer for 10 minutes")
            assertEquals(0, calledOnline)
            assertEquals("Vex tools (on-device)", r.source)
            assertEquals(PhoneAction.Timer(600, "Vex timer"), r.actions.single())
        } finally { tmp.delete() }
    }
}

class RuleBrainMemoryTest {
    @Test fun offlineBrainCanMentionARelevantMemory() = runBlocking {
        val b = RuleBrain { 0 }
        val ctx = BrainContext(
            "Vex", "Hunger 80", emptyList(), emptyList(), Behavior(),
            listOf(Memory("1", "My sister Jane lives in Perth", "fact", 1)),
        )
        val r = b.reply("what did I tell you about Jane", ctx)
        assertTrue(r, r.contains("Perth") || r.contains("Jane"))
    }

    @Test fun typoGreetingStillGetsAHello() = runBlocking {
        val b = RuleBrain { 0 }
        val r = b.reply("helo", BrainContext("Vex", "Hunger 80", emptyList(), emptyList()))
        assertTrue(r.lowercase().contains("hey") || r.lowercase().contains("hello") || r.lowercase().contains("back"))
    }
}

class CoreStatsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun recordsCountsWithoutStoringAnyChat() {
        val f = java.io.File(tmp.newFolder(), "core.json")
        val c = CoreStats(f) { 10L }
        c.record("Vex tools", 12)
        c.record("Gemini online", 80)
        c.record("Gemini online", 5, cacheHit = true)
        assertEquals(3, c.replies)
        assertEquals(1, c.localUtil)
        assertEquals(2, c.onlineReplies)
        assertEquals(1, c.cacheHits)
        assertEquals(5, c.lastMs)
        val c2 = CoreStats(f) { 20L }
        assertEquals(3, c2.replies)
        val snap = c2.snapshot(4, batterySaver = true, overlayRunning = true, overlayPaused = false)
        assertTrue(snap.contains("Memories stored: 4"))
        assertTrue(snap.contains("Battery saver: on"))
        assertFalse(snap.contains("tea") || snap.contains("Jane"))
    }
}
