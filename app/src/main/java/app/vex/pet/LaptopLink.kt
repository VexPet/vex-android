package app.vex.pet

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/*
 * LAPTOP VEX: a remote for the Vex that lives on the user's Windows laptop (a different pet from the phone Vex).
 *
 * Security rules (see README "Laptop tab"):
 *  - Pairing comes only from a vexpet://pair link (the laptop's Phone Link QR, read by the system scanner).
 *  - HTTPS only. Hosts must be a Tailscale name (*.ts.net) or an ngrok / Cloudflare tunnel name. No IPs, no LAN.
 *  - Every request goes to one of the two paired hosts and nowhere else (redirects are not followed).
 *  - The token travels only in the X-Vex-Token header. It is never put in a URL, a log, a backup, chat or an
 *    exception message. Stored wrapped by the Android Keystore (KeyVault).
 */

enum class OriginKind { TAILSCALE, NGROK, CLOUDFLARE }

object LaptopHosts {
    private val NGROK = listOf(".ngrok-free.dev", ".ngrok-free.app", ".ngrok-free.pizza", ".ngrok.app", ".ngrok.dev", ".ngrok.pizza", ".ngrok.io")
    private val LABEL = "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"
    private val HOST_RE = Regex("^$LABEL(\\.$LABEL)+$")

    fun kind(host: String): OriginKind? {
        val h = host.lowercase()
        if (h.length > 253 || !HOST_RE.matches(h)) return null
        return when {
            h.endsWith(".ts.net") -> OriginKind.TAILSCALE
            NGROK.any { h.endsWith(it) && h.length > it.length } -> OriginKind.NGROK
            h.endsWith(".trycloudflare.com") -> OriginKind.CLOUDFLARE
            else -> null
        }
    }

    /** "host" or "host:port" from a pair link -> "https://host[:port]", or null if not allowed. */
    fun originFromHost(raw: String): String? {
        val s = raw.trim().lowercase()
        if (s.isEmpty() || s.length > 260) return null
        val host: String; val port: Int
        val i = s.lastIndexOf(':')
        if (i >= 0) {
            host = s.substring(0, i)
            port = s.substring(i + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        } else { host = s; port = 443 }
        kind(host) ?: return null
        return "https://$host" + if (port == 443) "" else ":$port"
    }

    /** Normalise a full origin ("https://host[:port]", nothing else). HTTPS only. */
    fun origin(raw: String): String? {
        val u = try { URI(raw.trim()) } catch (_: Exception) { return null }
        if (u.scheme?.lowercase() != "https" || u.rawUserInfo != null) return null
        if (!(u.rawPath.isNullOrEmpty() || u.rawPath == "/") || u.rawQuery != null || u.rawFragment != null) return null
        val host = u.host ?: return null
        return originFromHost(if (u.port == -1) host else "$host:${u.port}")
    }

    fun host(origin: String): String = URI(origin).host.lowercase()
    fun kindOf(origin: String): OriginKind? = runCatching { kind(host(origin)) }.getOrNull()
}

/** What a pair link carries. toString() never shows the token. */
class PairInfo(val primary: String, val alt: String?, val token: String) {
    val hosts: Set<String> get() = setOfNotNull(LaptopHosts.host(primary), alt?.let { LaptopHosts.host(it) })
    override fun toString() = "PairInfo(primary=$primary, alt=$alt, token=***)"
}

sealed class PairResult {
    class Ok(val info: PairInfo) : PairResult()
    class Bad(val reason: String) : PairResult()
}

/**
 * vexpet://pair?h=<host[:port]>[&a=<host[:port]>]#<token>
 * Hosts only (always HTTPS) and the token in the fragment keep the link short enough for the laptop's
 * version-6 QR. Reasons returned on failure never contain the token.
 */
object PairLink {
    const val SCHEME = "vexpet"
    const val HOST = "pair"
    const val MAX_LEN = 600

    fun validToken(t: String) = t.length in 16..256 && t.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' }

    fun parse(link: String?): PairResult {
        val raw = link?.trim().orEmpty()
        if (raw.isEmpty()) return PairResult.Bad("empty link")
        if (raw.length > MAX_LEN) return PairResult.Bad("link too long")
        val u = try { URI(raw) } catch (_: Exception) { return PairResult.Bad("not a Vex pairing link") }
        if (u.scheme?.lowercase() != SCHEME || u.host?.lowercase() != HOST) return PairResult.Bad("not a Vex pairing link")
        if (!(u.rawPath.isNullOrEmpty() || u.rawPath == "/")) return PairResult.Bad("not a Vex pairing link")
        val q = query(u.rawQuery ?: return PairResult.Bad("link has no laptop address")) ?: return PairResult.Bad("broken link")
        if (q.keys.any { it !in setOf("h", "a") }) return PairResult.Bad("unknown field in link")
        val primary = LaptopHosts.originFromHost(q["h"] ?: return PairResult.Bad("link has no laptop address"))
            ?: return PairResult.Bad("laptop address must be a Tailscale (.ts.net) or tunnel name")
        val alt = q["a"]?.let {
            LaptopHosts.originFromHost(it) ?: return PairResult.Bad("backup address must be a Tailscale or tunnel name")
        }?.takeIf { it != primary }
        val token = u.rawFragment?.let { decode(it) }.orEmpty()
        if (!validToken(token)) return PairResult.Bad("link has no valid pairing code")
        return PairResult.Ok(PairInfo(primary, alt, token))
    }

    private fun decode(s: String): String? = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { null }

    private fun query(raw: String): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        for (part in raw.split('&')) {
            if (part.isEmpty()) continue
            val k = decode(part.substringBefore('=')) ?: return null
            val v = decode(part.substringAfter('=', "")) ?: return null
            if (k in out) return null // duplicate keys are refused
            out[k] = v
        }
        return out
    }
}

object LaptopPoll {
    const val TAILSCALE_MS = 3_000L
    const val TUNNEL_MS = 30_000L
    /** 3 s on the tailnet, 30 s on ngrok/Cloudflare (ngrok's free plan caps requests per month). */
    fun intervalMs(origin: String?): Long = if (origin != null && LaptopHosts.kindOf(origin) == OriginKind.TAILSCALE) TAILSCALE_MS else TUNNEL_MS
}

class LaptopAuthException : IOException("The laptop refused the pairing code. Scan the Phone Link QR again.")
class LaptopHttpException(val code: Int, msg: String) : IOException(msg)
class LaptopBlockedException(msg: String) : IOException(msg)

/** Sends requests to the paired laptop only. The token is a header, never part of the URL. */
class LaptopClient(
    private val transport: HttpTransport,
    private val pairedHosts: Set<String>,
    private val token: () -> String?,
    private val connectMs: Int = 6_000,
    private val readMs: Int = 15_000,
) {
    companion object {
        val PATHS = setOf("/api/status", "/api/chat", "/api/action", "/api/motion", "/api/proposals", "/api/ci")
        const val HEADER = "X-Vex-Token"
    }

    internal fun url(origin: String, path: String): String {
        val o = LaptopHosts.origin(origin) ?: throw LaptopBlockedException("Laptop address is not allowed.")
        if (LaptopHosts.host(o) !in pairedHosts) throw LaptopBlockedException("Laptop address is not one of the paired hosts.")
        if (path !in PATHS) throw LaptopBlockedException("Unknown laptop API path.")
        return o + path
    }

    internal fun headers(origin: String, json: Boolean): Map<String, String> {
        val t = token()?.takeIf { PairLink.validToken(it) } ?: throw LaptopAuthException()
        val h = linkedMapOf(HEADER to t, "Accept" to "application/json")
        if (json) h["Content-Type"] = "application/json"
        // ngrok's free tunnel shows a browser warning page unless this header is present.
        if (LaptopHosts.kindOf(origin) == OriginKind.NGROK) h["ngrok-skip-browser-warning"] = "1"
        return h
    }

    fun get(origin: String, path: String): JSONObject =
        handle(transport.get(url(origin, path), headers(origin, false), connectMs, readMs))

    fun post(origin: String, path: String, body: JSONObject, readMs: Int = this.readMs): JSONObject =
        handle(transport.post(url(origin, path), headers(origin, true), body.toString(), connectMs, readMs))

    private fun handle(r: HttpResponse): JSONObject {
        if (r.code == 401 || r.code == 403) throw LaptopAuthException()
        val obj = runCatching { JSONObject(r.body) }.getOrNull()
        if (r.code !in 200..299) {
            val msg = obj?.optString("error")?.takeIf { it.isNotBlank() } ?: obj?.optString("message")?.takeIf { it.isNotBlank() }
            throw LaptopHttpException(r.code, (msg ?: "Laptop answered HTTP ${r.code}").take(160))
        }
        return obj ?: throw LaptopHttpException(r.code, "Laptop sent something that isn't Vex data.")
    }
}

/** Tracks which origin is in use and fails over primary <-> alt. */
class LaptopSession(
    val primary: String,
    val alt: String?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object { const val RETRY_PRIMARY_MS = 120_000L }

    @Volatile var active: String = primary; private set
    private var altSince = 0L

    val onBackup: Boolean get() = alt != null && active == alt
    val pollMs: Long get() = LaptopPoll.intervalMs(active)

    /** Network failures where the request can't have reached Vex, so trying the other origin is safe for POSTs. */
    fun neverArrived(e: IOException): Boolean = e is ConnectException || e is UnknownHostException ||
        e is NoRouteToHostException || e is SSLHandshakeException ||
        (e is SocketTimeoutException && e.message?.contains("connect", ignoreCase = true) == true)

    /**
     * Run [block] against the active origin, then the other one. Auth and blocked errors never fail over.
     * Non-idempotent calls (chat, care, approve) only fail over when the first attempt never arrived.
     */
    fun <T> call(idempotent: Boolean, block: (String) -> T): T {
        val order = mutableListOf<String>()
        if (onBackup && clock() - altSince >= RETRY_PRIMARY_MS) { order += primary; order += alt!! }
        else { order += active; (if (active == primary) alt else primary)?.let { order += it } }
        var last: IOException? = null
        for ((i, o) in order.withIndex()) {
            try {
                val r = block(o)
                use(o)
                return r
            } catch (e: LaptopAuthException) { throw e }
            catch (e: LaptopBlockedException) { throw e }
            catch (e: LaptopHttpException) { throw e }
            catch (e: IOException) {
                last = e
                if (i == 0 && !idempotent && !neverArrived(e)) throw e
            }
        }
        if (onBackup) altSince = clock() // reset the retry timer after a failed primary retry
        throw last ?: IOException("No laptop address")
    }

    private fun use(o: String) {
        if (o != active) { active = o; if (o == alt) altSince = clock() }
    }
}

data class LaptopStatus(
    val name: String, val stageLabel: String, val generation: Int,
    val hunger: Int, val energy: Int, val mood: Int, val bond: Int,
    val sleeping: Boolean, val brain: String, val ticker: String, val pose: String,
    val links: Pair<String?, String?>?,
    val cpu: Int? = null, val ram: Int? = null, val disk: Int? = null, val battery: Int? = null, val uptime: String? = null,
) {
    companion object {
        private fun pct(v: Double) = v.toInt().coerceIn(0, 100) // laptop stats are 0-100, same as the web page bars
        private fun optPct(o: JSONObject?, key: String): Int? {
            if (o == null || !o.has(key) || o.isNull(key)) return null
            val v = o.optDouble(key, Double.NaN)
            return if (v.isNaN()) null else pct(v)
        }
        fun parse(o: JSONObject): LaptopStatus {
            val l = o.optJSONObject("links")
            val h = o.optJSONObject("health")
            return LaptopStatus(
                name = o.optString("name", "Vex").ifBlank { "Vex" }.take(40),
                stageLabel = o.optString("stage_label", o.optString("stage", "")).take(40),
                generation = o.optInt("generation", 1),
                hunger = pct(o.optDouble("hunger", 0.0)), energy = pct(o.optDouble("energy", 0.0)),
                mood = pct(o.optDouble("mood", 0.0)), bond = pct(o.optDouble("bond", 0.0)),
                sleeping = o.optBoolean("sleeping", false),
                brain = o.optString("brain", "").take(60), ticker = o.optString("ticker", "").take(120),
                pose = o.optString("pose", "").take(30),
                links = l?.let { (it.optString("primary").ifBlank { null }) to (it.optString("alt").ifBlank { null }) },
                cpu = optPct(h, "cpu_percent"), ram = optPct(h, "ram_percent"),
                disk = optPct(h, "disk_percent"), battery = optPct(h, "battery_percent"),
                uptime = h?.optString("uptime")?.ifBlank { null }?.take(40),
            )
        }
    }
}

data class LaptopChat(val id: String, val role: String, val content: String)

data class LaptopProposal(
    val id: String, val title: String, val rationale: String, val risk: String, val files: List<String>,
    val status: String, val kind: String, val canRedraft: Boolean, val diff: String,
) {
    val actionable get() = status == "pending" || canRedraft
    val approveLabel get() = if (canRedraft) "DRAFT CODE" else "APPROVE"
}

data class LaptopProposals(val nonce: String, val items: List<LaptopProposal>, val pending: Int, val failedHidden: Int)

object LaptopParse {
    fun ci(o: JSONObject): LaptopCi {
        val a = o.optJSONArray("sources") ?: JSONArray()
        val sources = (0 until minOf(a.length(), 4)).mapNotNull { i ->
            val x = a.optJSONObject(i) ?: return@mapNotNull null
            val ra = x.optJSONArray("runs") ?: JSONArray()
            val runs = (0 until minOf(ra.length(), 5)).mapNotNull { j ->
                val r = ra.optJSONObject(j) ?: return@mapNotNull null
                CiRun(r.optString("ref").take(60), r.optString("sha").take(12), r.optString("status", "unknown").take(12),
                    r.optString("updated").take(30), r.optString("url").take(300), r.optString("title").take(80))
            }
            CiSource(x.optString("provider").take(10), x.optString("project").take(120), x.optBoolean("ok", false), x.optString("error").take(60), runs)
        }
        return LaptopCi(o.optString("overall", "unknown").take(12), o.optLong("checked", 0L), o.optBoolean("stale", false),
            o.optBoolean("pending", false), sources)
    }

    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optString(it).takeIf { s -> s.isNotBlank() } }

    fun chat(o: JSONObject): List<LaptopChat> {
        val a = o.optJSONArray("messages") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val m = a.optJSONObject(i) ?: return@mapNotNull null
            val c = m.optString("content").trim()
            if (c.isEmpty()) null else LaptopChat(m.optString("id"), m.optString("role", "assistant"), c.take(2000))
        }
    }

    fun proposals(o: JSONObject): LaptopProposals {
        val a = o.optJSONArray("items") ?: JSONArray()
        val items = (0 until a.length()).mapNotNull { i ->
            val p = a.optJSONObject(i) ?: return@mapNotNull null
            val id = p.optString("id").trim()
            if (id.isEmpty()) null else LaptopProposal(
                id = id, title = p.optString("title").take(200), rationale = p.optString("rationale").take(600),
                risk = p.optString("risk").take(40), files = strings(p.optJSONArray("files")).take(20),
                status = p.optString("status"), kind = p.optString("kind", "code"),
                canRedraft = p.optBoolean("can_redraft", false), diff = p.optString("diff").take(800),
            )
        }
        return LaptopProposals(o.optString("nonce"), items, o.optInt("pending_count", items.count { it.status == "pending" }), o.optInt("failed_hidden", 0))
    }
}

/** One CI run as the laptop's read-only /api/ci reports it. */
data class CiRun(val ref: String, val sha: String, val status: String, val updated: String, val url: String, val title: String)
data class CiSource(val provider: String, val project: String, val ok: Boolean, val error: String, val runs: List<CiRun>)
data class LaptopCi(val overall: String, val checked: Long, val stale: Boolean, val pending: Boolean, val sources: List<CiSource>) {
    /** Plain-text card body. [nowSec] is passed in so tests are deterministic. */
    fun summary(nowSec: Long): String {
        if (pending && sources.isEmpty()) return "CI · checking…"
        if (sources.isEmpty()) return "CI · no projects configured on the laptop"
        val head = "CI · ${label(overall)}" + if (stale) " (old data)" else ""
        val lines = sources.map { s ->
            val name = (if (s.provider == "gitlab") "GitLab " else "GitHub ") + s.project
            val r = s.runs.firstOrNull()
            when {
                !s.ok -> "$name: ${s.error.ifBlank { "unavailable" }}"
                r == null -> "$name: no runs yet"
                else -> "$name: ${label(r.status)} · ${r.ref.ifBlank { "?" }}${if (r.sha.isNotBlank()) " @${r.sha}" else ""}${ago(r.updated, nowSec)}"
            }
        }
        return (listOf(head) + lines).joinToString("\n")
    }

    /** First run link on github.com / gitlab.com over https, for tap-to-open. Anything else is ignored. */
    fun openUrl(): String? = sources.asSequence().flatMap { it.runs.asSequence() }.map { it.url }.firstOrNull { safeUrl(it) }

    companion object {
        fun label(status: String) = when (status) {
            "passed" -> "PASSING"; "failed" -> "FAILING"; "running" -> "RUNNING"; "queued" -> "QUEUED"; "cancelled" -> "CANCELLED"; else -> "UNKNOWN"
        }
        fun safeUrl(u: String): Boolean = runCatching {
            val x = URI(u); x.scheme == "https" && x.rawUserInfo == null && (x.host == "github.com" || x.host == "gitlab.com")
        }.getOrDefault(false)
        internal fun ago(iso: String, nowSec: Long): String {
            val t = runCatching { java.time.Instant.parse(iso).epochSecond }.getOrNull() ?: return ""
            val d = (nowSec - t).coerceAtLeast(0)
            return " · " + when { d < 90 -> "just now"; d < 3600 -> "${d / 60} min ago"; d < 86400 -> "${d / 3600} h ago"; else -> "${d / 86400} d ago" }
        }
    }
}

/** The laptop Vex API as the Laptop screen uses it. Blocking; call off the main thread. */
data class LaptopAnswer(val reply: String, val source: String?, val status: LaptopStatus?)

/** Phone-chat bridge to the already-paired laptop. Engine stays Android-free; VexApp wires this up. */
interface LaptopBridge {
    fun paired(): Boolean
    suspend fun ask(text: String): LaptopAnswer
    suspend fun status(): LaptopStatus
}

/** One-line errors and a compact live-stats line for the phone chat. Never includes hosts or tokens. */
object LaptopTalk {
    const val NOT_PAIRED = "Not paired with laptop Vex. Open MORE → LAPTOP → HOW TO PAIR."
    const val OFFLINE = "Laptop Vex is offline right now. Check the Laptop tab, or try again when the laptop is up."
    const val AUTH = "The laptop refused the pairing code. Open MORE → LAPTOP and scan the Phone Link QR again."
    const val RATE = "Laptop Vex is rate-limited right now. Wait a bit and try again."
    const val TIMEOUT = "Laptop Vex didn't answer in time. Try again in a moment."
    const val EMPTY = "Say what you want me to tell laptop Vex, like: laptop: how's your morning."

    fun error(e: Exception): String = when (e) {
        is LaptopAuthException -> AUTH
        is LaptopHttpException -> when (e.code) {
            401, 403 -> AUTH
            429 -> RATE
            else -> e.message?.takeIf { it.isNotBlank() }?.let { "Laptop Vex didn't answer: ${it.take(120)}" }
                ?: "Laptop Vex didn't answer (${e.code})."
        }
        is java.net.SocketTimeoutException -> TIMEOUT
        is java.io.IOException -> OFFLINE
        else -> "Couldn't reach laptop Vex."
    }

    fun statusLine(s: LaptopStatus, focus: String = ""): String {
        val wake = if (s.sleeping) "asleep" else "awake"
        val who = "${s.name} on the laptop" + listOfNotNull(
            s.stageLabel.ifBlank { null },
            if (s.generation > 0) "gen ${s.generation}" else null,
        ).let { if (it.isEmpty()) "" else " (${it.joinToString(", ")})" }
        val vitals = "Hunger ${s.hunger}, energy ${s.energy}, mood ${s.mood}, bond ${s.bond}."
        val hw = listOfNotNull(
            s.cpu?.let { "CPU $it%" }, s.ram?.let { "RAM $it%" }, s.disk?.let { "disk $it%" },
            s.battery?.let { "battery $it%" }, s.uptime?.let { "up $it" },
        ).joinToString(", ").ifBlank { s.ticker }
        val brain = s.brain.takeIf { it.isNotBlank() }?.let { " Brain: $it." } ?: ""
        val focusBit = when (focus) {
            "cpu" -> s.cpu?.let { "CPU $it%." } ?: s.ticker.takeIf { it.isNotBlank() }?.let { "$it." }
            "ram" -> s.ram?.let { "RAM $it%." } ?: s.ticker.takeIf { it.isNotBlank() }?.let { "$it." }
            else -> null
        }
        return "Laptop Vex: " + listOfNotNull(focusBit, "$who is $wake.", vitals, hw.ifBlank { null }?.let { "$it." }, brain.ifBlank { null }).joinToString(" ").replace("..", ".").trim()
    }
}

class LaptopRemote(val session: LaptopSession, private val client: LaptopClient) {
    data class Result(val ok: Boolean, val message: String, val status: LaptopStatus?)

    fun status(): LaptopStatus = session.call(true) { LaptopStatus.parse(client.get(it, "/api/status")) }
    fun chat(): List<LaptopChat> = session.call(true) { LaptopParse.chat(client.get(it, "/api/chat")) }

    /**
     * Send one line to laptop Vex (POST /api/chat). Uses the existing 8787 endpoint; no extra laptop deploy needed.
     * Prefers the `reply` field; falls back to the last assistant message if an older laptop only returns history.
     * Chat can take a while, so the read timeout is longer than for status polls. Failover stays as for other POSTs
     * (only when the first attempt never arrived) — no retry loop on 401 or 429.
     */
    fun ask(text: String): LaptopAnswer {
        val t = text.trim().take(8_000)
        require(t.isNotEmpty()) { "empty message" }
        return session.call(false) { o ->
            val r = client.post(o, "/api/chat", JSONObject().put("text", t), readMs = 45_000)
            val reply = r.optString("reply").ifBlank {
                LaptopParse.chat(r).lastOrNull { it.role == "assistant" || it.role == "vex" }?.content.orEmpty()
            }.trim().take(2_000)
            LaptopAnswer(reply, r.optString("source").ifBlank { null }, r.optJSONObject("status")?.let { LaptopStatus.parse(it) })
        }
    }

    fun say(text: String): List<LaptopChat> {
        val t = text.trim().take(2000)
        require(t.isNotEmpty())
        return session.call(false) { LaptopParse.chat(client.post(it, "/api/chat", JSONObject().put("text", t))) }
    }

    /** FEED or TOUCH. The laptop accepts feed / pet / play / sleep; "touch" is its alias for pet. */
    fun care(action: String): Result {
        val a = when (action.lowercase()) { "feed" -> "feed"; "touch", "pet" -> "pet"; else -> throw IllegalArgumentException("care action") }
        return session.call(false) { o ->
            val r = client.post(o, "/api/action", JSONObject().put("action", a))
            Result(r.optBoolean("ok", false), r.optString("line").ifBlank { r.optString("error").ifBlank { r.optString("reason") } },
                r.optJSONObject("status")?.let { LaptopStatus.parse(it) })
        }
    }

    /** ZERO-G goes through /api/motion and needs the fresh desk nonce from a GET first. */
    fun zeroG(): Result = session.call(false) { o ->
        val nonce = client.get(o, "/api/motion").optString("nonce")
        val r = client.post(o, "/api/motion", JSONObject().put("action", "zero g").put("nonce", nonce))
        Result(r.optBoolean("ok", false), r.optString("message").ifBlank { r.optString("error") }, null)
    }

    /** Read-only CI status from the laptop (GET /api/ci). Laptops without the CI module answer 404. */
    fun ci(): LaptopCi = session.call(true) { LaptopParse.ci(client.get(it, "/api/ci")) }

    fun proposals(): LaptopProposals = session.call(true) { LaptopParse.proposals(client.get(it, "/api/proposals")) }

    /** Approve or deny one proposal. Re-reads the list for a fresh nonce and refuses if it is no longer actionable. */
    fun decide(id: String, approve: Boolean): Pair<Result, LaptopProposals> = session.call(false) { o ->
        val list = LaptopParse.proposals(client.get(o, "/api/proposals"))
        val item = list.items.firstOrNull { it.id == id }
        if (item == null || !item.actionable) return@call Result(false, "That proposal is no longer waiting.", null) to list
        val body = JSONObject().put("action", if (approve) "approve" else "deny").put("id", id).put("nonce", list.nonce)
        val r = client.post(o, "/api/proposals", body)
        Result(r.optBoolean("ok", false), r.optString("message").ifBlank { r.optString("error") }.take(300), null) to LaptopParse.proposals(r)
    }
}
