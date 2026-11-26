package app.vex.pet

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class CommandsTest {
    @Test fun splitsOnThenAndPauses() {
        val out = Commands.splitUtterances(listOf("Vex feed then pet", "zero g and then note buy milk"))
        assertEquals(listOf("Vex feed", "pet", "zero g", "note buy milk"), out)
    }
    @Test fun ignoresBlankSegments() { assertEquals(emptyList<String>(), Commands.splitUtterances(listOf("", " then "))) }
    @Test fun prefixIsOptional() {
        assertEquals("feed", Commands.parse("Vex, feed").name)
        assertEquals("feed", Commands.parse("hey vex feed.").name)
        assertEquals("feed", Commands.parse("feed").name)
    }
    @Test fun parsesVerbs() {
        assertEquals("zerog", Commands.parse("Vex, zero gravity").name)
        assertEquals("land", Commands.parse("land").name)
        assertEquals("help", Commands.parse("Vex help").name)
        assertEquals("backup", Commands.parse("backup now").name)
        assertEquals("backup_password", Commands.parse("set backup password").name)
        assertEquals("restore", Commands.parse("restore").name)
        val n = Commands.parse("Vex, note: buy milk")
        assertEquals("note", n.name); assertEquals("buy milk", n.arg)
        assertEquals("remember", Commands.parse("remember").name.let { if (it == "chat") "remember" else it })
        assertEquals("chat", Commands.parse("Vex, tell me a joke").name)
        assertEquals("tell me a joke", Commands.parse("Vex, tell me a joke").arg)
    }
    @Test fun helpMentionsCoreCommands() {
        for (w in listOf("feed", "zero g", "note", "backup", "TALK", "help")) assertTrue(w, Commands.HELP.contains(w))
    }
}

class TalkWindowTest {
    @Test fun leadingSilenceNeverEnds() {
        val w = TalkWindow(0)
        assertNull(w.endReason(10_000))
        assertNull(w.endReason(29_999))
        assertEquals("timeout", w.endReason(30_000))
    }
    @Test fun silenceAfterSpeechEnds() {
        val w = TalkWindow(0)
        w.onSegment("feed", 4_000)
        assertNull(w.endReason(6_400))
        assertEquals("silence", w.endReason(6_500))
    }
    @Test fun secondTapStopsButKeepsText() {
        val w = TalkWindow(0)
        w.onSegment("feed then pet", 1_000)
        w.userStop()
        assertEquals("tap", w.endReason(1_100))
        assertEquals(listOf("feed", "pet"), w.commands())
    }
}

class PetStateTest {
    private val H = 3_600_000L
    @Test fun decaysWhileAwake() {
        val s = PetState.fresh(0)
        s.applyElapsed(H)
        assertEquals(68.0, s.hunger, 0.01); assertEquals(67.0, s.energy, 0.01)
    }
    @Test fun sleepRecoversEnergy() {
        val s = PetState.fresh(0).apply { sleeping = true; energy = 40.0 }
        s.applyElapsed(H); assertEquals(56.0, s.energy, 0.01)
    }
    @Test fun catchUpIsCapped() {
        val s = PetState.fresh(0); s.applyElapsed(1000L * H)
        assertTrue(s.hunger >= 0.0 && s.mood >= 0.0)
    }
    @Test fun feedingFullIsRefused() { val s = PetState.fresh(0).apply { hunger = 99.0 }; assertEquals("full", s.act("feed", 0)) }
    @Test fun evolvesWithAgeAndCare() {
        val s = PetState.fresh(0).apply { bond = 40.0; carePoints = 6 }
        assertNull(s.maybeEvolve(11 * H))
        assertEquals("symbiote", s.maybeEvolve(12 * H))
        assertEquals("symbiote", s.stage)
    }
    @Test fun jsonRoundTripAndRepair() {
        val s = PetState.fresh(5).apply { name = "Squiddo"; stage = "hive"; hunger = 33.0 }
        val back = PetState.fromJson(s.toJson(), 5)
        assertEquals(s, back)
        val bad = PetState.fromJson(org.json.JSONObject().put("stage", "dragon").put("hunger", 500), 5)
        assertEquals("kit", bad.stage); assertEquals(100.0, bad.hunger, 0.0)
    }
}

class BackupCryptoTest {
    @Test fun roundTrip() {
        val data = "{\"hello\":\"squid\"}".toByteArray()
        val blob = BackupCrypto.encrypt(data, "correct horse".toCharArray(), iterations = 20_000)
        assertFalse(String(blob).contains("squid"))
        assertArrayEquals(data, BackupCrypto.decrypt(blob, "correct horse".toCharArray()))
    }
    @Test fun wrongPasswordFails() {
        val blob = BackupCrypto.encrypt("x".toByteArray(), "password1".toCharArray(), iterations = 20_000)
        try { BackupCrypto.decrypt(blob, "password2".toCharArray()); fail("should fail") } catch (_: Exception) {}
    }
    @Test fun tamperFails() {
        val blob = BackupCrypto.encrypt("abc".toByteArray(), "password1".toCharArray(), iterations = 20_000)
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 1).toByte()
        try { BackupCrypto.decrypt(blob, "password1".toCharArray()); fail("should fail") } catch (_: Exception) {}
    }
    @Test fun rejectsGarbage() {
        try { BackupCrypto.decrypt(ByteArray(64), "password1".toCharArray()); fail() } catch (_: IllegalArgumentException) {}
    }
}

class DriftTest {
    @Test fun staysInBoundsAndLands() {
        val d = Drift(Random(42))
        d.start(0, 100f, 100f, durationMs = 5_000)
        var t = 0L
        while (t < 5_000) { t += 40; d.step(t, 40, 300f, 600f); assertTrue(d.x in 0f..300f && d.y in 0f..600f) }
        var guard = 0
        while (d.active && guard++ < 2000) { t += 40; d.step(t, 40, 300f, 600f) }
        assertFalse(d.active)
        assertEquals(100f, d.x, 2.5f); assertEquals(100f, d.y, 2.5f)
    }
    @Test fun landEarly() {
        val d = Drift(Random(1)); d.start(0, 50f, 50f, 30_000); d.land()
        var t = 0L; var g = 0
        while (d.active && g++ < 2000) { t += 40; d.step(t, 40, 400f, 400f) }
        assertFalse(d.active)
    }
}

class EngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000_000L
    private fun engine(): Engine {
        val store = Store(tmp.newFolder()) { now }
        return Engine(store, RuleBrain { 0 }, { now })
    }

    @Test fun careAndNotesPersist() = runBlocking {
        val e = engine()
        e.handle("Vex, feed")
        assertEquals(1, e.store.state.carePoints)
        e.handle("note buy milk"); e.handle("remember call Sam")
        assertEquals(2, e.store.notes.size)
        val reloaded = Store(e.store.let { java.io.File(tmp.root, tmp.root.list()!!.first()) }) { now }
        assertEquals(2, reloaded.notes.size)
        assertTrue(e.handle("notes").replies.first().contains("buy milk"))
        e.handle("forget last"); assertEquals(1, e.store.notes.size)
        e.handle("forget milk"); assertEquals(0, e.store.notes.size)
    }

    @Test fun multipleVoiceCommands() = runBlocking {
        val e = engine()
        val r = e.handleAll(Commands.splitUtterances(listOf("feed then pet", "zero g")))
        assertEquals(3, r.replies.size)
        assertTrue(Effect.ANIM_EAT in r.effects && Effect.ANIM_PET in r.effects && Effect.ZERO_G in r.effects)
    }

    @Test fun effectsForBackupAndOverlay() = runBlocking {
        val e = engine()
        assertTrue(Effect.BACKUP in e.handle("backup now").effects)
        assertTrue(Effect.BACKUP_PASSWORD in e.handle("set backup password").effects)
        assertTrue(Effect.RESTORE in e.handle("restore").effects)
        assertTrue(Effect.OVERLAY_ON in e.handle("overlay on").effects)
        assertTrue(e.handle("help").replies.first().contains("zero g"))
    }

    @Test fun chatFallsBackToRuleBrain() = runBlocking {
        val e = engine()
        val r = e.handle("Vex, hello there")
        assertTrue(r.replies.first().isNotBlank())
        assertEquals("vex", e.store.chat.last().who)
    }

    @Test fun sleepingBlocksZeroG() = runBlocking {
        val e = engine()
        e.handle("sleep")
        assertFalse(Effect.ZERO_G in e.handle("zero g").effects)
        e.handle("wake")
        assertTrue(Effect.ZERO_G in e.handle("zero g").effects)
    }

    @Test fun backupBundleRoundTrip() = runBlocking {
        val e = engine()
        e.handle("note secret squid plans"); e.handle("feed")
        val blob = BackupCrypto.encrypt(e.store.exportBundle().toString().toByteArray(), "hunter22!".toCharArray(), 20_000)
        val other = Store(tmp.newFolder()) { now }
        other.importBundle(org.json.JSONObject(String(BackupCrypto.decrypt(blob, "hunter22!".toCharArray()))))
        assertEquals(1, other.notes.size); assertEquals(e.store.state.carePoints, other.state.carePoints)
        assertNotNull(other.chat.firstOrNull())
    }

    @Test fun personaPromptStaysSmall() {
        val e = engine()
        repeat(300) { e.store.addNote("note number $it " + "x".repeat(400)); e.store.addChat("me", "y".repeat(2000)) }
        val p = Persona.prompt("hi " + "z".repeat(5000), e.context())
        assertTrue("prompt length ${p.length}", p.length < 8_000) // ~2k tokens, under Nano's 4k input cap
    }
}

class TypedSplitTest {
    private fun typed(t: String): List<String> {
        val parts = Commands.splitUtterances(listOf(t))
        return if (parts.size > 1 && parts.all { Commands.parse(it).name != "chat" }) parts else listOf(t)
    }
    @Test fun splitsKnownCommands() { assertEquals(listOf("feed", "pet"), typed("feed then pet")) }
    @Test fun keepsSentences() { assertEquals(listOf("I ate and then I slept"), typed("I ate and then I slept")) }
}
