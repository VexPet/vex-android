package app.vex.pet

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Where the paired laptop lives. Origins only; the pairing code is in KeyVault. Excluded from backups. */
class LaptopPrefs(context: Context) {
    private val p = context.getSharedPreferences("laptop", Context.MODE_PRIVATE)
    val primary: String? get() = p.getString("primary", null)?.let { LaptopHosts.origin(it) }
    val alt: String? get() = p.getString("alt", null)?.let { LaptopHosts.origin(it) }
    fun save(info: PairInfo) { p.edit().putString("primary", info.primary).putString("alt", info.alt).apply() }
    fun clear() { p.edit().clear().apply() }
}

/** Link-channel state (thread copy, caps, kill switch). Excluded from backups like the pairing. */
class PrefsLinkStore(context: Context) : LinkStore {
    private val p = context.getSharedPreferences("laptop_link", Context.MODE_PRIVATE)
    override fun get(key: String): String? = p.getString(key, null)
    override fun put(key: String, value: String?) { p.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() }
}

object LinkHub {
    @Volatile private var engine: LinkEngine? = null
    fun engine(ctx: Context): LinkEngine = engine ?: synchronized(this) {
        engine ?: LinkEngine(PrefsLinkStore(ctx.applicationContext)).also { engine = it }
    }
}

object LaptopPairing {
    fun remote(ctx: Context): LaptopRemote? {
        val app = VexApp.of(ctx)
        val prefs = LaptopPrefs(ctx)
        val primary = prefs.primary ?: return null
        if (!app.vault.hasLaptopToken()) return null
        val alt = prefs.alt
        val hosts = setOfNotNull(LaptopHosts.host(primary), alt?.let { LaptopHosts.host(it) })
        return LaptopRemote(LaptopSession(primary, alt), LaptopClient(UrlTransport(), hosts, { app.vault.getLaptopToken() }))
    }

    fun save(ctx: Context, info: PairInfo) {
        VexApp.of(ctx).vault.setLaptopToken(info.token)
        LaptopPrefs(ctx).save(info)
    }

    fun forget(ctx: Context) {
        LinkHub.engine(ctx).forget()
        VexApp.of(ctx).vault.clearLaptopToken()
        LaptopPrefs(ctx).clear()
    }

    fun label(origin: String): String = when (LaptopHosts.kindOf(origin)) {
        OriginKind.TAILSCALE -> "Tailscale"
        OriginKind.NGROK -> "ngrok"
        OriginKind.CLOUDFLARE -> "Cloudflare tunnel"
        null -> "unknown"
    }
}

/**
 * Opened by vexpet://pair links (the laptop's Phone Link QR, scanned with the camera app or Google Lens).
 * Asks before saving anything, then hands over to the Laptop screen. Excluded from recents and history,
 * so the link (which carries the pairing code) is not kept around.
 */
class PairActivity : VexSheet() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.dataString
        intent?.data = null
        when (val r = PairLink.parse(link)) {
            is PairResult.Bad -> {
                AlertDialog.Builder(this).setTitle("Not paired")
                    .setMessage("That link can't pair Vex: ${r.reason}.\n\nOn the laptop open Vex → Phone link and scan the VEX APP QR.")
                    .setPositiveButton("OK") { _, _ -> finish() }
                    .setOnCancelListener { finish() }.show()
            }
            is PairResult.Ok -> confirm(r.info)
        }
    }

    private fun confirm(info: PairInfo) {
        val lines = buildString {
            append("Pair this phone with the LAPTOP Vex at:\n\n• ${LaptopHosts.host(info.primary)} (${LaptopPairing.label(info.primary)})")
            info.alt?.let { append("\n• ${LaptopHosts.host(it)} (${LaptopPairing.label(it)} backup)") }
            append("\n\nOnly say yes if you just scanned the QR on your own laptop's Phone link window.")
            if (LaptopPrefs(this@PairActivity).primary != null) append(" This replaces the current pairing.")
        }
        AlertDialog.Builder(this).setTitle("Pair with laptop Vex?").setMessage(lines)
            .setPositiveButton("PAIR") { _, _ ->
                LaptopPairing.save(this, info)
                startActivity(Intent(this, LaptopActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
            .setNegativeButton("CANCEL") { _, _ -> finish() }
            .setOnCancelListener { finish() }.show()
    }
}

/** LAPTOP VEX: status, care, chat, proposals and the Vex-to-Vex LINK thread for the Vex running on the user's laptop. */
class LaptopActivity : VexSheet() {
    private val handler = Handler(Looper.getMainLooper())
    private var remote: LaptopRemote? = null
    private var inFlight = false
    private var authFailed = false
    private var resumed = false
    private var tab = 0

    private lateinit var statusText: TextView
    private lateinit var linkText: TextView
    private lateinit var msgText: TextView
    private lateinit var ciText: TextView
    private var ciAt = 0L
    private var propsAt = 0L
    private var failStreak = 0
    private var ciInFlight = false
    private var ciUrl: String? = null
    private lateinit var paired: View
    private lateinit var unpaired: View
    private lateinit var chatScroll: ScrollView
    private lateinit var chatText: TextView
    private lateinit var propScroll: ScrollView
    private lateinit var propList: LinearLayout
    private lateinit var inputRow: View
    private lateinit var linkPane: View
    private lateinit var linkScroll: ScrollView
    private lateinit var linkThread: TextView
    private lateinit var linkInfo: TextView
    private lateinit var linkAutoBtn: Button
    private var linkInFlight = false
    private val link by lazy { LinkHub.engine(this) }
    private lateinit var input: EditText
    private val tabs = mutableListOf<Button>()

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, LaptopPoll.backoffMs(remote?.session?.pollMs ?: LaptopPoll.TUNNEL_MS, failStreak))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = column().apply { fitsSystemWindows = true; minimumWidth = 0 }
        col.addView(text(16f, MainActivity.HOT).apply { text = "LAPTOP VEX"; typeface = Skin.typeface(true) })
        col.addView(text(11f, MainActivity.DIM).apply { text = "The Vex on your laptop, not the one on this phone." })

        val frame = FrameLayout(this)
        paired = buildPaired(); unpaired = buildUnpaired()
        frame.addView(paired); frame.addView(unpaired)
        col.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        col.addView(row(btn("HOW TO PAIR") { pairHelp() }, btn("UNPAIR") { unpair() }, btn("CLOSE") { finish() }))
        setContentView(col)
        remote = LaptopPairing.remote(this)
        showPairedState()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        remote = LaptopPairing.remote(this); authFailed = false
        showPairedState()
        if (resumed) restartPolling()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (remote == null) { remote = LaptopPairing.remote(this); showPairedState() }
        restartPolling()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        handler.removeCallbacks(tick) // paused while backgrounded
    }

    private fun restartPolling() {
        handler.removeCallbacks(tick)
        if (remote != null && !authFailed) handler.post(tick)
    }

    // ---------- UI ----------
    private fun lp(weight: Float = 0f) = LinearLayout.LayoutParams(
        if (weight > 0f) 0 else ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, weight
    ).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }

    private fun buildPaired(): View {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusText = text(12f).apply { setPadding(0, dp(6), 0, 0) }
        linkText = text(10f, MainActivity.DIM)
        msgText = text(11f, MainActivity.HOT).apply { visibility = View.GONE }
        ciText = text(11f, MainActivity.DIM).apply {
            setPadding(dp(8), dp(6), dp(8), dp(6)); text = "CI · checking…"
            background = GradientDrawable().apply { setColor(Skin.background); setStroke(dp(1), MainActivity.DIM) }
            setOnClickListener { ciUrl?.let { openCi(it) } }
        }
        c.addView(statusText); c.addView(linkText); c.addView(msgText)
        c.addView(ciText, lp())
        c.addView(row(btn("FEED") { care("feed") }, btn("TOUCH") { care("touch") }, btn("ZERO-G") { zeroG() }))
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("CHAT", "PROPOSALS", "LINK").forEachIndexed { i, l ->
            val b = btn(l) { selectTab(i) }.apply { textSize = 11f; minHeight = dp(36); minimumHeight = dp(36) }
            tabs += b; tabRow.addView(b, lp(1f))
        }
        c.addView(tabRow)
        val panes = FrameLayout(this)
        chatText = text(13f).apply { setTextIsSelectable(true); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        chatScroll = ScrollView(this).apply { addView(chatText) }
        propList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        propScroll = ScrollView(this).apply { addView(propList) }
        linkThread = text(13f).apply { setTextIsSelectable(true); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        linkScroll = ScrollView(this).apply { addView(linkThread) }
        linkInfo = text(10f, MainActivity.DIM)
        linkAutoBtn = btn("AUTO") { toggleLinkAuto() }.apply { textSize = 11f }
        linkPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(linkAutoBtn))
            addView(linkInfo)
            addView(linkScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        panes.addView(chatScroll); panes.addView(propScroll); panes.addView(linkPane)
        c.addView(panes, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val ir = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        input = EditText(this).apply {
            hint = "Say something to laptop Vex…"; setHintTextColor(MainActivity.DIM); setTextColor(MainActivity.GREEN)
            typeface = Skin.typeface(); textSize = 14f; setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEND; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = GradientDrawable().apply { setColor(Skin.background); setStroke(dp(1), MainActivity.DIM) }
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false }
        }
        ir.addView(input, LinearLayout.LayoutParams(0, dp(44), 1f))
        ir.addView(btn("SEND") { send() }, LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT))
        inputRow = ir
        c.addView(ir)
        selectTab(0)
        return c
    }

    private fun buildUnpaired(): View = ScrollView(this).apply {
        addView(text(13f).apply {
            setPadding(0, dp(12), 0, 0)
            text = "Not paired yet.\n\n" + PAIR_STEPS
        })
    }

    private fun showPairedState() {
        val on = remote != null
        paired.visibility = if (on) View.VISIBLE else View.GONE
        unpaired.visibility = if (on) View.GONE else View.VISIBLE
        if (on) linkText.text = "connecting via ${remote!!.session.active.let { LaptopPairing.label(it) }}…"
    }

    private fun selectTab(i: Int) {
        tab = i
        chatScroll.visibility = if (i == 0) View.VISIBLE else View.GONE
        propScroll.visibility = if (i == 1) View.VISIBLE else View.GONE
        linkPane.visibility = if (i == 2) View.VISIBLE else View.GONE
        inputRow.visibility = if (i == 0 || i == 2) View.VISIBLE else View.GONE
        input.hint = if (i == 2) "Post into the Vex-to-Vex link…" else "Say something to laptop Vex…"
        if (i == 2) renderLink(LinkView(link.cached(), null, link.autoOn, 0))
        tabs.forEachIndexed { j, b -> b.setTextColor(if (j == i) MainActivity.HOT else MainActivity.DIM) }
        if (remote != null && !authFailed) refresh(force = true)
    }

    private fun flash(m: String) {
        msgText.text = m; msgText.visibility = if (m.isBlank()) View.GONE else View.VISIBLE
    }

    // ---------- network ----------
    private fun refresh(force: Boolean = false) {
        val r = remote ?: return
        if (authFailed || (inFlight && !force)) return
        inFlight = true
        val wantChat = tab == 0
        val wantProps = tab == 1 && LaptopPoll.proposalsDue(propsAt, System.currentTimeMillis(), force)
        scope.launch {
            try {
                val (st, chat, props) = withContext(Dispatchers.IO) {
                    Triple(r.status(), if (wantChat) r.chat() else null, if (wantProps) r.proposals() else null)
                }
                failStreak = 0
                if (props != null) propsAt = System.currentTimeMillis()
                renderStatus(st)
                refreshCi()
                if (tab == 2) refreshLink()
                chat?.let { renderChat(it) }
                props?.let { renderProposals(it) }
            } catch (e: LaptopAuthException) { onAuthFailed() }
            catch (e: IOException) { failStreak++; linkText.text = "laptop offline: ${e.message ?: "no answer"} · retrying" }
            finally { inFlight = false }
        }
    }

    /** CI card: read-only, at most once a minute on Tailscale and every two on a tunnel (ngrok's free plan is metered). */
    private fun refreshCi(force: Boolean = false) {
        val r = remote ?: return
        if (authFailed || ciInFlight) return
        val every = if (r.session.pollMs <= LaptopPoll.TAILSCALE_MS) 60_000L else 120_000L
        val now = System.currentTimeMillis()
        if (!force && now - ciAt < every) return
        ciAt = now; ciInFlight = true
        scope.launch {
            try {
                val ci = withContext(Dispatchers.IO) { r.ci() }
                ciUrl = ci.openUrl()
                ciText.text = ci.summary(System.currentTimeMillis() / 1000) + if (ciUrl != null) "\n(tap to open the latest run)" else ""
            } catch (e: LaptopAuthException) { onAuthFailed() }
            catch (e: LaptopHttpException) {
                ciUrl = null
                ciText.text = if (e.code == 404) "CI · the laptop doesn't offer CI status yet (needs Vex batch 45)" else "CI · laptop answered HTTP ${e.code}"
            }
            catch (e: IOException) { /* the status line already says the laptop is offline */ }
            finally { ciInFlight = false }
        }
    }

    /** LINK tab: polls on the session cadence (3 s Tailscale, 30 s tunnel) while open. Laptops before batch 46 answer 404. */
    private fun refreshLink() {
        val r = remote ?: return
        if (authFailed || linkInFlight) return
        linkInFlight = true
        scope.launch {
            try { renderLink(withContext(Dispatchers.IO) { link.poll(r) }) }
            catch (e: LaptopAuthException) { onAuthFailed() }
            catch (e: LaptopHttpException) {
                linkInfo.text = if (e.code == 404) "The laptop doesn't have the link channel yet (needs Vex batch 46)." else "Link: laptop answered HTTP ${e.code}"
            }
            catch (e: IOException) { /* status line already says offline */ }
            finally { linkInFlight = false }
        }
    }

    private fun renderLink(v: LinkView) {
        linkAutoBtn.text = if (v.autoOn) "AUTO-REPLIES: ON (tap to stop)" else "AUTO-REPLIES: OFF (tap to allow)"
        linkAutoBtn.setTextColor(if (v.autoOn) MainActivity.GREEN else MainActivity.DIM)
        v.inbox?.let { ib ->
            linkInfo.text = buildString {
                append(if (ib.auto) "Laptop auto: on" else if (!ib.enabled) "Laptop auto: off (link_config.json)" else "Laptop auto: off")
                append(" · ${ib.autoLeft}/${LinkPolicy.AUTO_PER_HOUR} auto left this hour")
                if (ib.quiet) append(" · quiet hours")
                append(" · max ${LinkPolicy.MAX_AUTO_TURNS} auto turns per chain")
            }
        }
        linkThread.text = if (v.messages.isEmpty()) "No link messages yet. Laptop Vex posts here when CI fails or recovers, the CPU runs hot, a proposal is waiting, or to say hi. You can post too." else
            v.messages.joinToString("\n\n") { m ->
                val tag = if (m.auto) " (auto)" else ""
                "${LinkPolicy.label(m)}$tag: ${m.text}"
            }
        linkScroll.post { linkScroll.scrollTo(0, linkThread.height) }
    }

    private fun toggleLinkAuto() {
        val on = !link.autoOn
        val r = remote
        scope.launch {
            val mirrored = withContext(Dispatchers.IO) { link.setAuto(r, on) }
            renderLink(LinkView(link.cached(), null, link.autoOn, 0))
            flash(if (on) "Auto-replies allowed on both Vexes." else "Auto-replies stopped" + if (mirrored) " on both Vexes." else " on the phone (the laptop is told on the next link check).")
            if (tab == 2) refreshLink()
        }
    }

    private fun postLink(t: String) = run({ link.post(it, t) }) {
        renderLink(LinkView(link.cached(), null, link.autoOn, 0))
        handler.postDelayed({ if (tab == 2) refreshLink() }, 1_500)
    }

    private fun openCi(url: String) {
        if (!LaptopCi.safeUrl(url)) return
        AlertDialog.Builder(this).setTitle("Open CI run?").setMessage(url)
            .setPositiveButton("OPEN") { _, _ -> startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun <T> run(work: (LaptopRemote) -> T, done: (T) -> Unit) {
        val r = remote ?: return
        if (authFailed) { onAuthFailed(); return }
        scope.launch {
            try { done(withContext(Dispatchers.IO) { work(r) }) }
            catch (e: LaptopAuthException) { onAuthFailed() }
            catch (e: IOException) { flash(e.message ?: "The laptop didn't answer.") }
        }
    }

    private fun care(a: String) = run({ it.care(a) }) { res ->
        res.status?.let { renderStatus(it) }
        flash(res.message)
    }

    private fun zeroG() = run({ it.zeroG() }) { res -> flash(res.message.ifBlank { if (res.ok) "Zero-G on." else "Zero-G refused." }) }

    private fun send() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        input.setText("")
        if (tab == 2) { postLink(t); return }
        chatText.append("\n\n> $t\n…")
        run({ it.say(t) }) { renderChat(it) }
    }

    private fun renderStatus(s: LaptopStatus) {
        val r = remote ?: return
        statusText.text = "${s.name.uppercase()} · ${s.stageLabel} · GEN ${s.generation}${if (s.sleeping) " · zzz" else ""}\n" +
            "HUNGER ${s.hunger}  ENERGY ${s.energy}  MOOD ${s.mood}  BOND ${s.bond}" +
            (if (s.brain.isNotBlank()) "\nBRAIN ${s.brain}" else "") + (if (s.ticker.isNotBlank()) "\n${s.ticker}" else "")
        val via = LaptopPairing.label(r.session.active) + if (r.session.onBackup) " backup" else ""
        var line = "via $via · every ${r.session.pollMs / 1000} s"
        s.links?.let { (p, a) ->
            val offered = setOfNotNull(p?.let { LaptopHosts.origin(it) }, a?.let { LaptopHosts.origin(it) })
            val have = setOfNotNull(r.session.primary, r.session.alt)
            if (offered.isNotEmpty() && offered != have) line += "\nThe laptop has new links. Scan its VEX APP QR again to use them."
        }
        linkText.text = line
    }

    private fun renderChat(items: List<LaptopChat>) {
        chatText.text = if (items.isEmpty()) "No chat yet. Say hi to laptop Vex." else items.joinToString("\n\n") {
            when (it.role) { "user" -> "> ${it.content}"; "meta" -> it.content; else -> "Laptop Vex: ${it.content}" }
        }
        chatScroll.post { chatScroll.scrollTo(0, chatText.height) }
    }

    private fun renderProposals(list: LaptopProposals) {
        propList.removeAllViews()
        tabs.getOrNull(1)?.text = if (list.pending > 0) "PROPOSALS (${list.pending})" else "PROPOSALS"
        if (list.items.isEmpty()) {
            propList.addView(text(12f).apply { text = "No proposals. Only you can approve one." + if (list.failedHidden > 0) " (${list.failedHidden} failed hidden.)" else "" })
            return
        }
        for (p in list.items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply { setColor(Skin.background); setStroke(dp(1), MainActivity.DIM) }
            }
            card.addView(text(13f, MainActivity.HOT).apply { text = "#${p.id} · ${p.title.ifBlank { p.kind }}" })
            card.addView(text(11f).apply {
                text = "${p.status} · ${p.kind}" + (if (p.risk.isNotBlank()) " · risk ${p.risk}" else "") +
                    (if (p.files.isNotEmpty()) "\nfiles: ${p.files.joinToString(", ")}" else "") +
                    (if (p.rationale.isNotBlank()) "\n${p.rationale}" else "")
            })
            if (p.diff.isNotBlank()) card.addView(text(10f, MainActivity.DIM).apply { text = p.diff.take(600); typeface = android.graphics.Typeface.MONOSPACE })
            if (p.actionable) card.addView(row(btn(p.approveLabel) { confirmApprove(p) }, btn("DENY") { decide(p, false) }))
            propList.addView(card, lp())
        }
    }

    private fun confirmApprove(p: LaptopProposal) {
        AlertDialog.Builder(this).setTitle("${p.approveLabel} on the laptop?")
            .setMessage("#${p.id}: ${p.title}\n" + (if (p.risk.isNotBlank()) "Risk: ${p.risk}\n" else "") +
                (if (p.files.isNotEmpty()) "Files: ${p.files.joinToString(", ")}\n" else "") +
                "\nThis applies the change to Vex on your laptop now. It can't be undone from the phone.")
            .setPositiveButton(p.approveLabel) { _, _ -> decide(p, true) }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun decide(p: LaptopProposal, approve: Boolean) = run({ it.decide(p.id, approve) }) { (res, list) ->
        flash(res.message.ifBlank { if (res.ok) "Done." else "Refused." })
        renderProposals(list)
    }

    private fun onAuthFailed() {
        if (authFailed) return
        authFailed = true
        handler.removeCallbacks(tick)
        linkText.text = "paused: the laptop refused this phone's pairing code"
        if (isFinishing) return
        AlertDialog.Builder(this).setTitle("Scan the laptop QR again")
            .setMessage("The laptop didn't accept this phone's pairing code (it may have been rotated).\n\n$PAIR_STEPS")
            .setPositiveButton("OK", null)
            .setNeutralButton("TRY AGAIN") { _, _ -> authFailed = false; restartPolling() }
            .show()
    }

    private fun pairHelp() {
        AlertDialog.Builder(this).setTitle("Pair with laptop Vex").setMessage(PAIR_STEPS).setPositiveButton("OK", null).show()
    }

    private fun unpair() {
        if (remote == null) { toast("Not paired."); return }
        AlertDialog.Builder(this).setTitle("Unpair laptop Vex?")
            .setMessage("This phone forgets the laptop's address and pairing code. Laptop Vex is not changed.")
            .setPositiveButton("UNPAIR") { _, _ ->
                handler.removeCallbacks(tick)
                LaptopPairing.forget(this); remote = null; authFailed = false
                showPairedState()
            }.setNegativeButton("CANCEL", null).show()
    }

    companion object {
        const val PAIR_STEPS = "1. On the laptop, open Vex's menu → Phone link.\n" +
            "2. Point this phone's camera (or Google Lens) at the VEX APP QR.\n" +
            "3. Tap the link, then PAIR.\n\n" +
            "The pairing code goes straight from the QR into this phone's encrypted storage. Never paste it into a chat."
    }
}
