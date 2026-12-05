package app.vex.pet

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private const val LTOKEN = "Abc_def-1234567890XYZabcdefghij"
private const val LTS = "desktop-ebabbr0.tail2bf21a.ts.net"
private const val LNG = "ferocity-ruby-applause.ngrok-free.dev"

/** A tiny laptop link server: same caps as vex_link.py (2 auto turns, 6 phone auto posts an hour). */
class FakeLinkLaptop : HttpTransport {
    data class Req(val method: String, val url: String, val headers: Map<String, String>, val body: String?)
    val reqs = mutableListOf<Req>()
    val msgs = mutableListOf<JSONObject>()
    var nextId = 1L
    var remoteAuto = true
    var sendCode: Int? = null
    var inbox404 = false
    var now = 0.0

    fun laptopEvent(kind: String, text: String = "event $kind", turns: Int = 1, auto: Boolean = true, replyTo: Long? = null): Long {
        val id = nextId++
        msgs += JSONObject().put("id", id).put("at", now).put("from", "laptop").put("text", text).put("auto", auto)
            .put("turns", turns).put("kind", kind).apply { if (replyTo != null) put("reply_to", replyTo) }
        return id
    }

    private fun status() = JSONObject().put("ok", true).put("enabled", true).put("auto", remoteAuto).put("remote_auto", remoteAuto)
        .put("auto_left", 6).put("quiet", false).put("last_id", nextId - 1)

    private fun answer(m: String, url: String, h: Map<String, String>, body: String?): HttpResponse {
        reqs += Req(m, url, h, body)
        val u = java.net.URI(url)
        when (u.path) {
            "/api/link/inbox" -> {
                if (inbox404) return HttpResponse(404, """{"ok":false,"error":"not found"}""")
                val since = u.query.substringAfter("since=").toLong()
                val a = JSONArray(); msgs.filter { it.getLong("id") > since }.forEach { a.put(it) }
                return HttpResponse(200, status().put("messages", a).toString())
            }
            "/api/link/send" -> {
                sendCode?.let { return HttpResponse(it, """{"ok":false,"error":"rate limited: phone auto cap"}""") }
                val b = JSONObject(body!!)
                val auto = b.optBoolean("auto")
                val parent = if (b.has("reply_to")) msgs.firstOrNull { it.getLong("id") == b.getLong("reply_to") } else null
                val turns = if (auto) (parent?.optInt("turns") ?: 0) + 1 else 0
                if (turns > 2) return HttpResponse(429, """{"ok":false,"error":"loop guard"}""")
                val id = nextId++
                val msg = JSONObject().put("id", id).put("at", now).put("from", b.getString("from")).put("text", b.getString("text"))
                    .put("auto", auto).put("turns", turns).put("kind", if (parent != null) "reply" else "chat")
                    .apply { parent?.let { put("reply_to", it.getLong("id")) } }
                msgs += msg
                return HttpResponse(200, status().put("message", msg).put("reply_pending", false).toString())
            }
            "/api/link/auto" -> { remoteAuto = JSONObject(body!!).getBoolean("on"); return HttpResponse(200, status().toString()) }
        }
        return HttpResponse(404, """{"ok":false,"error":"not found"}""")
    }
    override fun get(url: String, headers: Map<String, String>, connectMs: Int, readMs: Int) = answer("GET", url, headers, null)
    override fun post(url: String, headers: Map<String, String>, body: String, connectMs: Int, readMs: Int) = answer("POST", url, headers, body)
    fun sends() = reqs.filter { it.method == "POST" && it.url.endsWith("/api/link/send") }.map { JSONObject(it.body!!) }
}

class MemLinkStore : LinkStore {
    val m = HashMap<String, String>()
    override fun get(key: String) = m[key]
    override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
}

class LinkChannelTest {
    private var now = 1_000_000_000L
    private fun remote(fake: HttpTransport) =
        LaptopRemote(LaptopSession("https://$LTS", "https://$LNG") { now }, LaptopClient(fake, setOf(LTS, LNG), { LTOKEN }))
    private fun engine(store: LinkStore = MemLinkStore()) = LinkEngine(store) { now }

    @Test fun linkPathsAllowedQueryLocked() {
        val fake = FakeLinkLaptop()
        val c = LaptopClient(fake, setOf(LTS), { LTOKEN })
        c.get("https://$LTS", "/api/link/inbox", "since=0")
        assertTrue(fake.reqs.last().url.endsWith("/api/link/inbox?since=0"))
        assertFalse(fake.reqs.last().url.contains(LTOKEN))
        assertEquals(LTOKEN, fake.reqs.last().headers[LaptopClient.HEADER])
        for (q in listOf("since=1&x=2", "since=abc", "t=$LTOKEN", "since=-1", "")) {
            try { c.get("https://$LTS", "/api/link/inbox", q); fail(q) } catch (_: LaptopBlockedException) {}
        }
        try { c.get("https://$LTS", "/api/link/other"); fail() } catch (_: LaptopBlockedException) {}
    }

    @Test fun firstSyncNeverAutoReplies() {
        val fake = FakeLinkLaptop(); fake.laptopEvent("greeting"); fake.laptopEvent("ci_failed")
        val v = engine().poll(remote(fake))
        assertEquals(2, v.messages.size)
        assertTrue(fake.sends().isEmpty())
        assertTrue(v.fresh.isEmpty())
    }

    @Test fun repliesOnceToLaptopInitiatedMessage() {
        val fake = FakeLinkLaptop(); val e = engine(); val r = remote(fake)
        e.poll(r)
        val id = fake.laptopEvent("ci_failed", "CI failed on main@abc.")
        val v = e.poll(r)
        assertEquals(1, v.autoSent)
        val s = fake.sends().single()
        assertEquals("phone", s.getString("from")); assertTrue(s.getBoolean("auto")); assertEquals(id, s.getLong("reply_to"))
        assertEquals(LinkPolicy.replyText(LinkMsg(id, 0.0, "laptop", "x", true, 1, "ci_failed", null)), s.getString("text"))
        assertEquals(2, fake.msgs.last().getInt("turns"))
        assertEquals(listOf(id), v.fresh.map { it.id })
        e.poll(r); e.poll(r)
        assertEquals(1, fake.sends().size)
        assertEquals(2, e.cached().size)
    }

    @Test fun neverRepliesToRepliesOrSpentChains() {
        val fake = FakeLinkLaptop(); val e = engine(); val r = remote(fake)
        e.poll(r)
        fake.laptopEvent("reply", "answer to Quentin", turns = 1, replyTo = 1)
        fake.laptopEvent("cpu_hot", turns = 2)
        fake.laptopEvent("greeting", auto = false, turns = 0)
        e.poll(r)
        assertTrue(fake.sends().isEmpty())
    }

    @Test fun killSwitchStopsRepliesAndMirrorsToLaptop() {
        val fake = FakeLinkLaptop(); val e = engine(); val r = remote(fake)
        e.poll(r)
        assertFalse(e.setAuto(null, false)) // offline toggle: stored locally only
        assertTrue(fake.remoteAuto)
        fake.laptopEvent("proposals")
        e.poll(r)
        assertTrue(fake.sends().isEmpty())
        assertFalse(fake.remoteAuto) // mirrored on the next poll
        assertTrue(e.setAuto(r, true))
        assertTrue(fake.remoteAuto)
    }

    @Test fun laptopSideOffAlsoStopsPhoneThatRound() {
        val fake = FakeLinkLaptop(); val e = engine(); val r = remote(fake)
        e.poll(r)
        fake.remoteAuto = false
        fake.laptopEvent("greeting")
        e.poll(r)
        assertTrue(fake.sends().isEmpty())
    }

    @Test fun hourlyCapOfSix() {
        val fake = FakeLinkLaptop(); val e = engine(); val r = remote(fake)
        e.poll(r)
        repeat(8) { fake.laptopEvent("cpu_hot", "hot $it") }
        e.poll(r)
        assertEquals(6, fake.sends().size)
        e.poll(r)
        assertEquals(6, fake.sends().size)
        now += LinkPolicy.HOUR_MS + 1
        fake.laptopEvent("greeting")
        e.poll(r)
        assertEquals(7, fake.sends().size)
    }

    @Test fun rateLimitedSendIsNotRetried() {
        val fake = FakeLinkLaptop(); val e = engine(); val r = remote(fake)
        e.poll(r)
        fake.sendCode = 429
        fake.laptopEvent("ci_recovered")
        e.poll(r); e.poll(r); e.poll(r)
        assertEquals(1, fake.sends().size)
    }

    @Test fun quentinPostIsManual() {
        val fake = FakeLinkLaptop(); val e = engine(); val r = remote(fake)
        val m = e.post(r, "  hi both \u0007 ")!!
        val s = fake.sends().single()
        assertEquals("quentin", s.getString("from")); assertFalse(s.getBoolean("auto"))
        assertEquals("hi both", m.text)
        assertEquals(listOf(m.id), e.cached().map { it.id })
        assertEquals(0, LinkPolicy.recent(e.sentTimes(), now))
    }

    @Test fun laptopLogResetResyncs() {
        val fake = FakeLinkLaptop(); val store = MemLinkStore(); val e = engine(store); val r = remote(fake)
        repeat(3) { fake.laptopEvent("greeting") }
        e.poll(r)
        assertEquals("3", store.get("last"))
        fake.msgs.clear(); fake.nextId = 1; fake.laptopEvent("greeting", "fresh")
        val v = e.poll(r)
        assertEquals(listOf("fresh"), v.messages.map { it.text })
        assertTrue(fake.sends().isEmpty())
    }

    @Test fun olderLaptopAnswers404() {
        val fake = FakeLinkLaptop().apply { inbox404 = true }
        try { engine().poll(remote(fake)); fail() } catch (e: LaptopHttpException) { assertEquals(404, e.code) }
    }

    @Test fun parseRejectsJunkAndCadence() {
        assertEquals(null, LinkParse.msg(JSONObject().put("id", 1).put("from", "evil").put("text", "x")))
        assertEquals(null, LinkParse.msg(JSONObject().put("id", 0).put("from", "laptop").put("text", "x")))
        val ib = LinkParse.inbox(JSONObject().put("messages", JSONArray().put("junk").put(JSONObject().put("id", 4).put("from", "laptop").put("text", "y"))))
        assertEquals(1, ib.messages.size); assertEquals(4L, ib.lastId)
        assertEquals(60_000L, LinkPolicy.backgroundMs("https://$LTS"))
        assertEquals(300_000L, LinkPolicy.backgroundMs("https://$LNG"))
        assertEquals(LinkPolicy.MAX_TEXT, LinkPolicy.clean("z".repeat(5000)).length)
    }
}
