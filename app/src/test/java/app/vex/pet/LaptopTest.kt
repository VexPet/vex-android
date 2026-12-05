package app.vex.pet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException

private const val TOKEN = "Abc_def-1234567890XYZabcdefghij"
private const val TS = "desktop-ebabbr0.tail2bf21a.ts.net"
private const val NG = "ferocity-ruby-applause.ngrok-free.dev"

/** Records every request; answers from a per-URL script. Never touches the network. */
class FakeLaptop : HttpTransport {
    data class Req(val method: String, val url: String, val headers: Map<String, String>, val body: String?)
    val reqs = mutableListOf<Req>()
    val down = mutableSetOf<String>()          // hosts that refuse connections
    val readTimeout = mutableSetOf<String>()   // hosts that accept then time out
    var code = 200
    var chatPostCode: Int? = null
    var chatPost = """{"ok":true,"reply":"On the desk, slightly bored.","source":"groq","messages":[{"id":"1","role":"user","content":"hi"},{"id":"2","role":"assistant","content":"On the desk, slightly bored."}]}"""
    var ci404 = false
    var ciJson = """{"ok":true,"checked":1796481784,"overall":"failed","sources":[{"provider":"github","project":"VexPet/vex-android","ok":true,"runs":[{"id":"1","ref":"laptop-tab","sha":"abc1234","status":"failed","updated":"2026-12-06T01:00:00Z","url":"https://github.com/VexPet/vex-android/actions/runs/1","title":"x"}]},{"provider":"gitlab","project":"g/p","ok":false,"error":"project not found or private","runs":[]}]}"""
    var proposals = """{"ok":true,"nonce":"n1","pending_count":1,"failed_hidden":0,"items":[{"id":"ab12","title":"Tidy","risk":"low","files":["tools.py"],"status":"pending","kind":"code","can_redraft":false,"diff":"+x"}]}"""
    private fun answer(m: String, url: String, h: Map<String, String>, body: String?): HttpResponse {
        reqs += Req(m, url, h, body)
        val host = java.net.URI(url).host
        if (host in down) throw ConnectException("Connection refused")
        if (host in readTimeout) throw SocketTimeoutException("Read timed out")
        val path = java.net.URI(url).path
        if (path == "/api/chat" && m == "POST" && chatPostCode != null) {
            val c = chatPostCode!!
            val err = if (c == 429) "rate limited" else if (c == 401 || c == 403) "pairing token required" else "request failed"
            return HttpResponse(c, """{"ok":false,"error":"$err"}""")
        }
        if (code != 200) return HttpResponse(code, """{"ok":false,"error":"pairing token required"}""")
        return HttpResponse(200, when (path) {
            "/api/status" -> """{"ok":true,"name":"Vex","stage_label":"Imp Kit","generation":2,"hunger":40.5,"energy":80,"mood":55,"bond":12,"sleeping":false,"brain":"groq","ticker":"CPU 5%  RAM 42%","health":{"cpu_percent":5.4,"ram_percent":42.0,"disk_percent":70.0,"battery_percent":88.0,"uptime":"3h"},"links":{"primary":"https://$TS","alt":"https://$NG"}}"""
            "/api/ci" -> if (ci404) """{"ok":false,"error":"not found"}""" else ciJson
            "/api/chat" -> if (m == "POST") chatPost else """{"ok":true,"messages":[{"id":"1","role":"user","content":"hi"},{"id":"2","role":"assistant","content":"yo"}]}"""
            "/api/action" -> """{"ok":true,"line":"nom","status":{"name":"Vex","hunger":90}}"""
            "/api/motion" -> if (m == "GET") """{"nonce":"m1"}""" else """{"ok":true,"message":"Zero-G on."}"""
            "/api/proposals" -> if (m == "GET") proposals else """{"ok":true,"message":"Applied.","nonce":"n2","items":[]}"""
            else -> """{}"""
        })
    }
    override fun get(url: String, headers: Map<String, String>, connectMs: Int, readMs: Int) = answer("GET", url, headers, null)
    override fun post(url: String, headers: Map<String, String>, body: String, connectMs: Int, readMs: Int) = answer("POST", url, headers, body)
}

class LaptopTest {
    private fun pair(link: String) = PairLink.parse(link)
    private fun ok(link: String) = (pair(link) as PairResult.Ok).info
    private fun bad(link: String) = assertTrue(link, pair(link) is PairResult.Bad)

    private var now = 1_000_000L
    private fun remote(fake: FakeLaptop, alt: String? = "https://$NG", token: String? = TOKEN): LaptopRemote {
        val primary = "https://$TS"
        val hosts = setOfNotNull(TS, alt?.let { LaptopHosts.host(it) })
        return LaptopRemote(LaptopSession(primary, alt) { now }, LaptopClient(fake, hosts, { token }))
    }

    // ---- pairing link ----
    @Test fun parsesCompactPairLink() {
        val i = ok("vexpet://pair?h=$TS&a=$NG#$TOKEN")
        assertEquals("https://$TS", i.primary); assertEquals("https://$NG", i.alt); assertEquals(TOKEN, i.token)
        assertEquals(setOf(TS, NG), i.hosts)
    }

    @Test fun pairLinkFitsLaptopQr() {
        // laptop qr.py tops out at version 6, ECC L: 134 bytes of payload
        assertTrue("vexpet://pair?h=$TS&a=$NG#$TOKEN".toByteArray().size <= 134)
    }

    @Test fun altIsOptionalAndPortsAllowed() {
        val i = ok("vexpet://pair?h=$TS:8443#$TOKEN")
        assertEquals("https://$TS:8443", i.primary); assertNull(i.alt)
        assertEquals("https://$TS", ok("vexpet://pair?h=$TS:443#$TOKEN").primary)
    }

    @Test fun toStringNeverShowsToken() {
        assertFalse(ok("vexpet://pair?h=$TS#$TOKEN").toString().contains(TOKEN))
    }

    @Test fun rejectsUnsafeOrBrokenLinks() {
        bad("vexpet://pair?h=$TS")                                  // no token
        bad("vexpet://pair?h=$TS#short")                            // token too short
        bad("vexpet://pair?h=$TS#${TOKEN}%20x")                      // bad token chars
        bad("vexpet://pair?h=evil.example.com#$TOKEN")              // not tailscale / tunnel
        bad("vexpet://pair?h=192.168.1.5#$TOKEN")                   // IPs / LAN refused
        bad("vexpet://pair?h=100.102.255.78#$TOKEN")
        bad("vexpet://pair?h=$TS&a=evil.example.com#$TOKEN")        // bad alt
        bad("vexpet://pair?h=$TS&h=x.ts.net#$TOKEN")                // duplicate key
        bad("vexpet://pair?h=$TS&t=$TOKEN")                         // token in query is not accepted
        bad("vexpet://pair?h=$TS&x=1#$TOKEN")                       // unknown field
        bad("https://pair?h=$TS#$TOKEN")                            // wrong scheme
        bad("vexpet://other?h=$TS#$TOKEN")                          // wrong host
        bad("vexpet://pair/x?h=$TS#$TOKEN")                         // path
        bad("vexpet://pair?h=user@$TS#$TOKEN")
        bad("vexpet://pair?h=$TS:99999#$TOKEN")
        bad("vexpet://pair?h=.ngrok-free.dev#$TOKEN")
        bad("vexpet://pair?h=ts.net#$TOKEN")
        bad(""); bad("vexpet://pair?h=" + "a".repeat(700) + ".ts.net#$TOKEN")
    }

    @Test fun badReasonsNeverContainTheToken() {
        val r = pair("vexpet://pair?h=evil.example.com#$TOKEN") as PairResult.Bad
        assertFalse(r.reason.contains(TOKEN))
    }

    @Test fun originsAreHttpsOnly() {
        assertEquals("https://$TS", LaptopHosts.origin("https://$TS/"))
        assertNull(LaptopHosts.origin("http://$TS:8787"))           // no cleartext, not even on the tailnet
        assertNull(LaptopHosts.origin("https://$TS/?t=x"))
        assertNull(LaptopHosts.origin("https://$TS/path"))
        assertEquals(OriginKind.NGROK, LaptopHosts.kindOf("https://$NG"))
        assertEquals(OriginKind.CLOUDFLARE, LaptopHosts.kindOf("https://abc-def.trycloudflare.com"))
    }

    @Test fun pollIntervals() {
        assertEquals(3_000L, LaptopPoll.intervalMs("https://$TS"))
        assertEquals(30_000L, LaptopPoll.intervalMs("https://$NG"))
        assertEquals(30_000L, LaptopPoll.intervalMs(null))
    }

    // ---- requests ----
    @Test fun tokenOnlyInHeaderNeverInUrlOrBody() {
        val f = FakeLaptop(); val r = remote(f)
        r.status(); r.chat(); r.say("hello"); r.care("feed"); r.zeroG(); r.decide("ab12", true)
        assertTrue(f.reqs.isNotEmpty())
        for (q in f.reqs) {
            assertEquals(TOKEN, q.headers["X-Vex-Token"])
            assertFalse(q.url, q.url.contains(TOKEN)); assertFalse(q.url.contains("?"))
            assertFalse(q.body.orEmpty().contains(TOKEN))
            assertNull(q.headers["Authorization"]); assertNull(q.headers["Cookie"])
            assertTrue(q.url.startsWith("https://$TS/api/"))
            assertNull(q.headers["ngrok-skip-browser-warning"])
        }
    }

    @Test fun onlyPairedHostsAndKnownPathsAreContacted() {
        val c = LaptopClient(FakeLaptop(), setOf(TS), { TOKEN })
        try { c.get("https://other.ts.net", "/api/status"); fail() } catch (_: LaptopBlockedException) {}
        try { c.get("https://$TS", "/api/money"); fail() } catch (_: LaptopBlockedException) {}
        try { c.get("http://$TS", "/api/status"); fail() } catch (_: LaptopBlockedException) {}
        try { c.get("https://$TS", "/api/status?t=x"); fail() } catch (_: LaptopBlockedException) {}
    }

    @Test fun missingTokenIsAnAuthError() {
        try { remote(FakeLaptop(), token = null).status(); fail() } catch (_: LaptopAuthException) {}
    }

    @Test fun unauthorizedNeedsRescanAndDoesNotFailOver() {
        val f = FakeLaptop().apply { code = 401 }
        try { remote(f).status(); fail() } catch (e: LaptopAuthException) { assertFalse(e.message!!.contains(TOKEN)) }
        assertEquals(1, f.reqs.size)
    }

    @Test fun failsOverToNgrokAndPollsSlower() {
        val f = FakeLaptop().apply { down += TS }; val r = remote(f)
        val s = r.status()
        assertEquals("Vex", s.name); assertEquals(40, s.hunger)
        assertTrue(r.session.onBackup); assertEquals(30_000L, r.session.pollMs)
        val last = f.reqs.last()
        assertTrue(last.url.startsWith("https://$NG/")); assertEquals("1", last.headers["ngrok-skip-browser-warning"])
        // primary not retried until the retry window passes
        f.reqs.clear(); r.status(); assertEquals(1, f.reqs.size)
        // back on Tailscale after it recovers and the window passes
        f.down.clear(); now += LaptopSession.RETRY_PRIMARY_MS; r.status()
        assertFalse(r.session.onBackup); assertEquals(3_000L, r.session.pollMs)
    }

    @Test fun nonIdempotentPostsDontRepeatOnAmbiguousFailure() {
        val f = FakeLaptop().apply { readTimeout += TS }; val r = remote(f)
        try { r.say("hi"); fail() } catch (e: IOException) {}
        assertEquals(1, f.reqs.size) // not resent to ngrok: it may already have reached Vex
        val g = FakeLaptop().apply { down += TS }; val r2 = remote(g)
        r2.say("hi"); assertEquals(2, g.reqs.size) // connection refused never arrived, safe to try the backup
    }

    @Test fun bothDownGivesNetworkError() {
        val f = FakeLaptop().apply { down += TS; down += NG }
        try { remote(f).status(); fail() } catch (e: IOException) { assertFalse(e is LaptopAuthException) }
    }

    @Test fun noAltMeansNoFailover() {
        val f = FakeLaptop().apply { down += TS }
        try { remote(f, alt = null).status(); fail() } catch (_: IOException) {}
        assertEquals(1, f.reqs.size)
    }

    // ---- API shapes ----
    @Test fun careMapsTouchToPetAndZeroGUsesNonce() {
        val f = FakeLaptop(); val r = remote(f)
        val res = r.care("touch"); assertTrue(res.ok); assertEquals("nom", res.message)
        assertEquals("pet", JSONObject(f.reqs.last().body!!).getString("action"))
        r.zeroG()
        val post = f.reqs.last(); assertEquals("/api/motion", java.net.URI(post.url).path)
        val b = JSONObject(post.body!!); assertEquals("zero g", b.getString("action")); assertEquals("m1", b.getString("nonce"))
        try { r.care("delete everything"); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun chatParses() {
        val c = remote(FakeLaptop()).chat()
        assertEquals(listOf("user", "assistant"), c.map { it.role })
    }

    @Test fun approveUsesFreshNonceAndRefusesStaleItems() {
        val f = FakeLaptop(); val r = remote(f)
        val list = r.proposals(); assertEquals(1, list.pending); assertTrue(list.items[0].actionable)
        val (res, after) = r.decide("ab12", true)
        assertTrue(res.ok); assertTrue(after.items.isEmpty())
        val b = JSONObject(f.reqs.last().body!!)
        assertEquals("approve", b.getString("action")); assertEquals("ab12", b.getString("id")); assertEquals("n1", b.getString("nonce"))
        f.reqs.clear()
        val (stale, _) = r.decide("zz99", false)
        assertFalse(stale.ok); assertTrue(f.reqs.none { it.method == "POST" })
        f.proposals = f.proposals.replace("\"pending\"", "\"denied\"")
        val (done, _) = r.decide("ab12", true); assertFalse(done.ok)
    }

    @Test fun statusCarriesOfferedLinks() {
        val s = remote(FakeLaptop()).status()
        assertEquals("https://$TS" to "https://$NG", s.links)
    }

    // ---- CI card (read-only /api/ci) ----
    @Test fun ciIsAllowedPathAndParses() {
        val f = FakeLaptop()
        val ci = remote(f).ci()
        assertEquals("failed", ci.overall)
        assertEquals(2, ci.sources.size)
        assertEquals("abc1234", ci.sources[0].runs[0].sha)
        assertEquals("GET", f.reqs.last().method)
        assertEquals("https://$TS/api/ci", f.reqs.last().url)
        assertEquals(TOKEN, f.reqs.last().headers["X-Vex-Token"])
        assertFalse(f.reqs.last().url.contains(TOKEN))
    }

    @Test fun ciSummaryReadsPlainly() {
        val ci = remote(FakeLaptop()).ci()
        val now = java.time.Instant.parse("2026-12-06T01:12:00Z").epochSecond
        val text = ci.summary(now)
        assertTrue(text, text.startsWith("CI · FAILING"))
        assertTrue(text, text.contains("GitHub VexPet/vex-android: FAILING · laptop-tab @abc1234 · 12 min ago"))
        assertTrue(text, text.contains("GitLab g/p: project not found or private"))
    }

    @Test fun ciPendingAndEmptyAndStale() {
        assertEquals("CI · checking…", LaptopParse.ci(JSONObject("""{"ok":true,"pending":true,"sources":[]}""")).summary(0))
        assertTrue(LaptopParse.ci(JSONObject("""{"ok":true,"sources":[]}""")).summary(0).contains("no projects"))
        val stale = LaptopParse.ci(JSONObject("""{"overall":"passed","stale":true,"sources":[{"provider":"github","project":"o/r","ok":true,"runs":[]}]}"""))
        assertTrue(stale.summary(0).contains("(old data)"))
        assertTrue(stale.summary(0).contains("no runs yet"))
    }

    @Test fun ciOpenUrlOnlyForGithubOrGitlabHttps() {
        assertTrue(LaptopCi.safeUrl("https://github.com/a/b/actions/runs/1"))
        assertTrue(LaptopCi.safeUrl("https://gitlab.com/a/b/-/pipelines/1"))
        assertFalse(LaptopCi.safeUrl("http://github.com/a"))
        assertFalse(LaptopCi.safeUrl("https://evil.example/github.com"))
        assertFalse(LaptopCi.safeUrl("https://user@github.com/a"))
        assertFalse(LaptopCi.safeUrl("javascript:alert(1)"))
        val bad = LaptopParse.ci(JSONObject("""{"sources":[{"provider":"github","project":"o/r","ok":true,"runs":[{"ref":"m","status":"passed","url":"https://evil.example/x"}]}]}"""))
        assertNull(bad.openUrl())
        assertEquals("https://github.com/VexPet/vex-android/actions/runs/1", remote(FakeLaptop()).ci().openUrl())
    }

    @Test fun ciOldLaptopAnswers404WithoutBreakingOtherCalls() {
        val f = FakeLaptop(); f.code = 404
        try { remote(f).ci(); fail("expected 404") } catch (e: LaptopHttpException) { assertEquals(404, e.code) }
    }

    @Test fun ciIsStillTokenGatedAndHostLocked() {
        try { remote(FakeLaptop(), token = null).ci(); fail("needs token") } catch (_: LaptopAuthException) {}
        val f = FakeLaptop(); f.code = 401
        try { remote(f).ci(); fail("auth") } catch (_: LaptopAuthException) {}
    }

    // ---- phone chat talks to laptop Vex (existing POST /api/chat) ----
    @Test fun askPostsTextAndReturnsReply() {
        val f = FakeLaptop()
        val a = remote(f).ask("how's your morning")
        assertEquals("On the desk, slightly bored.", a.reply)
        assertEquals("groq", a.source)
        val post = f.reqs.single { it.method == "POST" && java.net.URI(it.url).path == "/api/chat" }
        assertEquals("""{"text":"how's your morning"}""", post.body)
        assertTrue(post.headers.containsKey(LaptopClient.HEADER))
        assertFalse(post.url.contains(TOKEN))
        assertFalse(post.body!!.contains(TOKEN))
    }

    @Test fun askFallsBackToLastAssistantMessageWhenReplyFieldMissing() {
        val f = FakeLaptop()
        f.chatPost = """{"ok":true,"messages":[{"id":"1","role":"user","content":"hi"},{"id":"2","role":"assistant","content":"yo from history"}]}"""
        assertEquals("yo from history", remote(f).ask("hi").reply)
    }

    @Test fun ask401And429AreOneShotAndHaveClearErrors() {
        val f = FakeLaptop(); f.chatPostCode = 401
        try { remote(f).ask("hi"); fail() } catch (_: LaptopAuthException) {}
        assertEquals(1, f.reqs.size)
        assertEquals(LaptopTalk.AUTH, LaptopTalk.error(LaptopAuthException()))
        val t = FakeLaptop(); t.chatPostCode = 429
        try { remote(t).ask("hi"); fail() } catch (e: LaptopHttpException) {
            assertEquals(429, e.code)
            assertEquals(LaptopTalk.RATE, LaptopTalk.error(e))
        }
        assertEquals(1, t.reqs.size) // no retry loop
    }

    @Test fun statusParsesHealthAndStatusLineLeadsWithCpu() {
        val s = remote(FakeLaptop()).status()
        assertEquals(5, s.cpu); assertEquals(42, s.ram); assertEquals(88, s.battery); assertEquals("3h", s.uptime)
        val line = LaptopTalk.statusLine(s, "cpu")
        assertTrue(line, line.startsWith("Laptop Vex: CPU 5%."))
        assertTrue(line, line.contains("Hunger 40") && line.contains("energy 80"))
        assertFalse("token must not appear", line.contains(TOKEN))
        assertFalse(line.contains(TS) || line.contains(NG))
    }
}
