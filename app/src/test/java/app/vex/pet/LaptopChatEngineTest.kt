package app.vex.pet

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ConnectException

class LaptopCommandTest {
    private fun p(s: String) = Commands.parse(s)

    @Test fun laptopPrefixAndAtSignAreChatToTheLaptop() {
        assertEquals("laptop_chat", p("laptop: how's your morning").name)
        assertEquals("how's your morning", p("laptop: how's your morning").arg)
        assertEquals("hi there", p("@laptop hi there").arg)
        assertEquals("hi there", p("@laptop: hi there").arg)
        assertEquals("laptop_chat", p("Vex, laptop: ping").name)
        assertEquals("", p("laptop:").arg)
        assertEquals("chat", p("can you link me to laptop vex").name) // persona, not a status poll
        assertEquals("chat", p("laptop hello").name) // no colon — not a send
    }

    @Test fun laptopStatusPhrasesDoNotGoToTheLlmPath() {
        for (s in listOf("how's the laptop", "hows the laptop?", "how is the laptop", "laptop status", "laptop cpu", "laptop ram", "how's the laptop cpu")) {
            val c = p(s)
            assertEquals(s, "laptop_status", c.name)
        }
        assertEquals("cpu", p("laptop cpu").arg)
        assertEquals("ram", p("laptop ram").arg)
        assertEquals("", p("how's the laptop").arg)
        // a message for laptop Vex stays a chat, even if it mentions cpu
        assertEquals("laptop_chat", p("laptop: what's your cpu").name)
        assertEquals("what's your cpu", p("laptop: what's your cpu").arg)
    }
}

class LaptopPersonaTest {
    private fun ctx(paired: Boolean) = BrainContext("Vex", "Hunger 80", emptyList(), emptyList(), laptopPaired = paired)

    @Test fun systemPromptKnowsAboutPairingAndTheLaptopCommand() {
        val paired = Persona.system(ctx(true))
        assertTrue(paired.contains("laptop:"))
        assertTrue(paired.contains("@laptop") || paired.contains("or @laptop"))
        assertTrue(paired.contains("how's the laptop"))
        assertTrue(paired.contains("Never call the laptop link a disaster") || paired.contains("never call the laptop link a disaster") || paired.contains("Never call the laptop link a disaster"))
        assertTrue(paired.contains("IDEAS"))
        assertFalse(paired.contains("HOW TO PAIR")) // that's the unpaired hint
        val unpaired = Persona.system(ctx(false))
        assertTrue(unpaired.contains("MORE → LAPTOP → HOW TO PAIR"))
        assertTrue(unpaired.contains("IDEAS"))
        assertFalse("unpaired prompt shouldn't teach the send command as if it already works", unpaired.contains("for example: laptop:"))
    }

    @Test fun offlineBrainPointsAtTheCommandOrHowToPair() = runBlocking {
        val b = RuleBrain { 0 }
        val linked = b.reply("can you link me to laptop vex", ctx(true))
        assertTrue(linked, linked.contains("laptop:"))
        assertFalse(linked, linked.contains("IDEAS") || linked.contains("disaster"))
        val un = b.reply("can you link me to laptop vex", ctx(false))
        assertTrue(un, un.contains("MORE → LAPTOP → HOW TO PAIR"))
        assertFalse(un, un.contains("IDEAS"))
    }
}

class LaptopChatEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 5L

    private class FailBrain : Brain {
        override val label = "should-not-run"
        var called = false
        override suspend fun reply(userText: String, ctx: BrainContext): String {
            called = true
            fail("phone LLM should not run for laptop: or laptop status")
            return "no"
        }
    }

    private class Bridge(
        var isPaired: Boolean = true,
        var answer: String = "On the desk, slightly bored.",
        var st: LaptopStatus = LaptopStatus("Vex", "Imp Kit", 2, 40, 80, 55, 12, false, "groq", "CPU 5%", "sit", null, cpu = 5, ram = 42),
        var err: Exception? = null,
        val asked: MutableList<String> = mutableListOf(),
        var statusHits: Int = 0,
    ) : LaptopBridge {
        override fun paired() = isPaired
        override suspend fun ask(text: String): LaptopAnswer {
            asked += text
            err?.let { throw it }
            return LaptopAnswer(answer, "groq", st)
        }
        override suspend fun status(): LaptopStatus {
            statusHits++
            err?.let { throw it }
            return st
        }
    }

    private fun env(bridge: Bridge, brain: Brain = FailBrain()): Engine {
        val store = Store(tmp.newFolder()) { now }
        return Engine(store, brain, { now }, laptop = bridge)
    }

    @Test fun laptopColonSendsToLaptopAndPrefixesTheReply() = runBlocking {
        val b = Bridge(); val brain = FailBrain()
        val r = env(b, brain).handle("laptop: how's your morning")
        assertEquals(listOf("how's your morning"), b.asked)
        assertEquals("Laptop Vex: On the desk, slightly bored.", r.replies.single())
        assertEquals("laptop vex", r.source)
        assertFalse(brain.called)
        assertEquals(0, b.statusHits)
    }

    @Test fun atLaptopWorksTheSame() = runBlocking {
        val b = Bridge()
        assertEquals("Laptop Vex: On the desk, slightly bored.", env(b).handle("@laptop ping").replies.single())
        assertEquals(listOf("ping"), b.asked)
    }

    @Test fun doesNotDoublePrefixIfLaptopAlreadyDid() = runBlocking {
        val b = Bridge(answer = "Laptop Vex: already prefixed")
        assertEquals("Laptop Vex: already prefixed", env(b).handle("laptop: hi").replies.single())
    }

    @Test fun emptyLaptopColonAsksForAMessageAndDoesNotCallTheLaptop() = runBlocking {
        val b = Bridge()
        val r = env(b).handle("laptop:")
        assertTrue(r.replies.single(), r.replies.single().contains("laptop: how's your morning"))
        assertTrue(b.asked.isEmpty())
    }

    @Test fun statusPhrasesUseTheStatusCallAndSkipTheLlm() = runBlocking {
        val b = Bridge(); val brain = FailBrain()
        val r = env(b, brain).handle("how's the laptop")
        assertEquals(1, b.statusHits)
        assertTrue(b.asked.isEmpty())
        assertFalse(brain.called)
        assertEquals("laptop vex", r.source)
        assertTrue(r.replies.single(), r.replies.single().startsWith("Laptop Vex:"))
        assertTrue(r.replies.single(), r.replies.single().contains("Hunger 40") && r.replies.single().contains("CPU 5%"))
        val cpu = env(b, brain).handle("laptop cpu").replies.single()
        assertTrue(cpu, cpu.contains("CPU 5%"))
    }

    @Test fun notPairedOfflineAuthAndRateLimitAreOneLiners() = runBlocking {
        val unpaired = env(Bridge(isPaired = false)).handle("laptop: hi").replies.single()
        assertEquals(LaptopTalk.NOT_PAIRED, unpaired)
        assertTrue(unpaired.contains("MORE → LAPTOP → HOW TO PAIR"))

        val offline = env(Bridge(err = ConnectException("Connection refused"))).handle("laptop: hi").replies.single()
        assertEquals(LaptopTalk.OFFLINE, offline)

        val auth = env(Bridge(err = LaptopAuthException())).handle("laptop: hi").replies.single()
        assertEquals(LaptopTalk.AUTH, auth)

        val rate = env(Bridge(err = LaptopHttpException(429, "rate limited"))).handle("how's the laptop").replies.single()
        assertEquals(LaptopTalk.RATE, rate)
        assertTrue(listOf(unpaired, offline, auth, rate).all { it.lines().size == 1 })
    }

    @Test fun contextFlagsPairingForThePersona() {
        val paired = env(Bridge(isPaired = true)).context()
        assertTrue(paired.laptopPaired)
        assertTrue(Persona.system(paired).contains("laptop:"))
        val no = env(Bridge(isPaired = false)).context()
        assertFalse(no.laptopPaired)
        assertTrue(Persona.system(no).contains("HOW TO PAIR"))
    }

    @Test fun ordinaryChatStillReachesTheBrainWhenItIsNotALaptopCommand() = runBlocking {
        val b = Bridge()
        val brain = object : Brain {
            override val label = "rule"
            override suspend fun reply(userText: String, ctx: BrainContext) = "phone says $userText"
        }
        val r = env(b, brain).handle("tell me a joke")
        assertEquals("phone says tell me a joke", r.replies.single())
        assertTrue(b.asked.isEmpty())
        assertEquals(0, b.statusHits)
    }
}
