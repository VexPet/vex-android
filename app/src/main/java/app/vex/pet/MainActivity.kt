package app.vex.pet

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Care screen: stats, chat, notes, TALK, settings. Works on the cover screen and main screen. */
class MainActivity : Activity() {
    companion object {
        const val EXTRA_TALK = "talk"
        const val EXTRA_TAB = "tab"
        const val TAB_PLAN = 1
        private const val REQ_CONTACTS = 13
        private const val REQ_MIC = 11
        private const val REQ_NOTIF = 12
        private const val REQ_RESTORE = 21
        // Colours come from the active skin pack (default: Vex green on black).
        val GREEN: Int get() = Skin.primary
        val HOT: Int get() = Skin.accent
        val DIM: Int get() = Skin.dim
    }

    private val scope = MainScope()
    private val app get() = VexApp.of(this)
    private val store get() = app.store
    private val vault get() = app.vault
    private val backups get() = app.backup
    private val ideas get() = app.ideas
    private lateinit var sprites: Sprites
    private lateinit var voice: VoiceController
    private val handler = Handler(Looper.getMainLooper())
    private var linkBusy = false

    /** Vex-to-Vex link while the main screen is open: slow cadence (1 min Tailscale, 5 min tunnel). Never while paused. */
    private val linkTick = object : Runnable {
        override fun run() {
            val r = LaptopPairing.remote(this@MainActivity)
            if (r == null) return // not paired: stop until next resume
            handler.postDelayed(this, LinkPolicy.backgroundMs(r.session.active))
            if (linkBusy) return
            linkBusy = true
            scope.launch {
                try {
                    val v = withContext(Dispatchers.IO) { LinkHub.engine(this@MainActivity).poll(r) }
                    v.fresh.filter { it.from == "laptop" && it.kind in LinkPolicy.EVENT_KINDS }.takeLast(2)
                        .forEach { say("Laptop Vex (link): ${it.text.take(200)}") }
                } catch (_: Exception) { /* offline, unpaired or an older laptop: stay quiet */ }
                finally { linkBusy = false }
            }
        }
    }

    private lateinit var spriteView: ImageView
    private lateinit var title: TextView
    private lateinit var statLine: TextView
    private lateinit var bars: LinearLayout
    private val barViews = mutableMapOf<String, ProgressBar>()
    private lateinit var chatScroll: ScrollView
    private lateinit var chatText: TextView
    private lateinit var notesText: TextView
    private lateinit var notesPane: View
    private lateinit var morePane: View
    private lateinit var ideasPane: View
    private lateinit var planPane: View
    private lateinit var planList: LinearLayout
    private lateinit var phone: PhoneActions
    private var afterContacts: (() -> Unit)? = null
    private lateinit var ideasList: LinearLayout
    private lateinit var srcText: TextView
    private var lastSource: String = ""
    private lateinit var brainText: TextView
    private lateinit var input: EditText
    private lateinit var sayBtn: Button
    private lateinit var talkBtn: Button
    private lateinit var heard: TextView
    private val tabs = mutableListOf<Button>()
    private var tab = 0
    private var compact = false
    private var busy = false
    private var pose = "hover"; private var poseUntil = 0L; private var frame = 0; private var facingRight = true
    private var pendingTalk = false
    private var skinGen = Skin.generation
    private val onChange = { if (Skin.generation != skinGen) recreate() else render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sprites = Sprites(assets) { VexApp.of(this).skinFrames }
        voice = VoiceController(this,
            onStatus = { talkBtn.text = it },
            onPartial = { heard.text = "“$it”"; heard.visibility = View.VISIBLE },
            onDone = { cmds, reason -> onTalkDone(cmds, reason) })
        phone = PhoneActions(this, { say(it) }) { cont ->
            afterContacts = cont
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_CONTACTS)
        }
        compact = resources.configuration.screenHeightDp < 600
        setContentView(buildUi())
        app.addListener(onChange)
        render()
        if (store.chat.isEmpty()) {
            store.addChat("vex", "Boo. I live on this phone now. Tap TALK or type to me — say \"help\" for tricks.")
            store.save(); render()
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent) }

    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_TALK, false) == true) { i.removeExtra(EXTRA_TALK); startTalk() }
        if (i?.hasExtra(EXTRA_TAB) == true) { selectTab(i.getIntExtra(EXTRA_TAB, 0)); i.removeExtra(EXTRA_TAB) }
    }

    override fun onResume() {
        super.onResume()
        OverlayService.appInFront = true
        if (Skin.generation != skinGen) { recreate(); return }
        store.state.applyElapsed(System.currentTimeMillis()); store.save(); render()
        runCatching { Alarms.sync(this) }
        if (app.monetiser.gating) scope.launch { app.monetiser.refresh() }
        handler.post(animTick)
        handler.removeCallbacks(linkTick); handler.postDelayed(linkTick, 8_000)
        scope.launch {
            val st = app.nano.refresh()
            if (st == DeviceState.DOWNLOADABLE && !getPreferences(MODE_PRIVATE).getBoolean("nano_dl_asked", false)) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("nano_dl_asked", true).apply()
                app.nano.download { ok -> runOnUiThread { say(if (ok) "Gemini Nano is ready. My on-device brain just got bigger." else "Gemini Nano didn't download. I'll keep using my simple offline brain."); renderBrain() } }
            }
            renderBrain()
        }
        scope.launch(Dispatchers.IO) {
            backups.autoBackupIfDue()?.let { withContext(Dispatchers.Main) { say("Daily backup done. $it") } }
        }
    }

    override fun onPause() {
        super.onPause()
        OverlayService.appInFront = false
        handler.removeCallbacks(animTick)
        handler.removeCallbacks(linkTick)
        voice.cancel()
        store.save()
    }

    override fun onDestroy() {
        app.removeListener(onChange)
        scope.cancel()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val c = newConfig.screenHeightDp < 600
        if (c != compact) { compact = c; applyCompact() }
    }

    // ---------- UI ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun mono(size: Float, color: Int = GREEN) = TextView(this).apply {
        typeface = Skin.typeface(); textSize = size; setTextColor(color)
    }
    private fun wire(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = true; typeface = Skin.typeface(); textSize = 13f; setTextColor(GREEN)
        background = GradientDrawable().apply { setColor(Skin.background); setStroke(dp(1), GREEN); cornerRadius = dp(3).toFloat() }
        minHeight = dp(44); minimumHeight = dp(44); setPadding(dp(6), 0, dp(6), 0)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }
    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Skin.background)
            setPadding(dp(8), dp(8), dp(8), dp(8)); fitsSystemWindows = true
        }
        // header
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        spriteView = ImageView(this).apply { contentDescription = getString(R.string.overlay_desc); setOnClickListener { act("pet") } }
        header.addView(spriteView, LinearLayout.LayoutParams(dp(72), dp(72)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
        title = mono(16f, HOT).apply { typeface = Skin.typeface(true) }
        statLine = mono(11f)
        bars = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (k in listOf("hunger", "energy", "mood", "bond")) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(mono(10f).apply { text = k.uppercase().padEnd(7) }, LinearLayout.LayoutParams(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT))
            val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100; progressTintList = android.content.res.ColorStateList.valueOf(GREEN)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(DIM)
            }
            barViews[k] = pb
            row.addView(pb, LinearLayout.LayoutParams(0, dp(8), 1f))
            bars.addView(row)
        }
        col.addView(title); col.addView(statLine); col.addView(bars)
        header.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        root.addView(header)

        // care row
        val care = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, cmd) in listOf("FEED" to "feed", "PET" to "pet", "PLAY" to "play", "SLEEP" to "sleep", "ZERO-G" to "zero g")) {
            care.addView(wire(label) { act(cmd) }.apply { textSize = 11f }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(care)

        // tabs
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("CHAT", "PLAN", "NOTES", "IDEAS", "MORE", "LAPTOP").forEachIndexed { i, l ->
            // LAPTOP opens the remote for the Vex on the laptop (a separate pet), not a pane of this one.
            val onTap = if (i == 5) ({ startActivity(Intent(this, LaptopActivity::class.java)) }) else ({ selectTab(i) })
            val b = wire(l) { onTap() }.apply { textSize = if (compact) 9f else 10f; minHeight = dp(36); minimumHeight = dp(36); setPadding(dp(2), 0, dp(2), 0) }
            tabs += b; tabRow.addView(b, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabRow)

        // panes
        val panes = FrameLayout(this)
        chatText = mono(13f).apply { setTextIsSelectable(true); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        chatScroll = ScrollView(this).apply { addView(chatText) }
        panes.addView(chatScroll)
        planPane = buildPlanPane(); panes.addView(planPane)
        notesPane = buildNotesPane(); panes.addView(notesPane)
        ideasPane = buildIdeasPane(); panes.addView(ideasPane)
        morePane = buildMorePane(); panes.addView(morePane)
        root.addView(panes, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        heard = mono(11f, DIM).apply { visibility = View.GONE; maxLines = 2 }
        root.addView(heard)
        srcText = mono(10f, DIM).apply { visibility = View.GONE; maxLines = 1 }
        root.addView(srcText)

        // input
        val inRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        input = EditText(this).apply {
            hint = getString(R.string.say_hint); setHintTextColor(DIM); setTextColor(GREEN); typeface = Skin.typeface(); textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_SEND; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(); background = GradientDrawable().apply { setColor(Skin.background); setStroke(dp(1), DIM) }
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnEditorActionListener { _, id, ev ->
                val hwEnter = id == EditorInfo.IME_NULL && ev?.action == android.view.KeyEvent.ACTION_DOWN
                if (id == EditorInfo.IME_ACTION_SEND || id == EditorInfo.IME_ACTION_DONE || hwEnter) { sendTyped(); true }
                else id == EditorInfo.IME_NULL // swallow the matching key-up so focus doesn't jump to TALK
            }
        }
        inRow.addView(input, lp(0, dp(44), 1f))
        sayBtn = wire("SAY") { sendTyped() }
        inRow.addView(sayBtn, lp(dp(68), ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(inRow)
        talkBtn = wire("TALK") { startTalk() }.apply { textSize = 15f }
        root.addView(talkBtn, lp())

        selectTab(0); applyCompact()
        return root
    }

    private fun buildNotesPane(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        notesText = mono(13f).apply { setTextIsSelectable(true) }
        col.addView(ScrollView(this).apply { addView(notesText) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        col.addView(wire("FORGET LAST NOTE") { run("forget last") }, lp())
        return col
    }

    private fun buildMorePane(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brainText = mono(12f)
        col.addView(brainText)
        col.addView(wire("FLOATING VEX ON / OFF") { toggleOverlay() }, lp())
        col.addView(wire("SET BACKUP PASSWORD") { askBackupPassword() }, lp())
        col.addView(wire("BACKUP NOW") { run("backup now") }, lp())
        col.addView(wire("RESTORE FROM BACKUP") { pickRestore() }, lp())
        col.addView(wire("ONLINE BRAIN") { showOnlineDialog() }, lp())
        col.addView(wire("MORNING CHECK-IN") { checkinDialog() }, lp())
        col.addView(wire("EXACT REMINDERS") { exactReminders() }, lp())
        col.addView(wire("LAPTOP VEX") { startActivity(Intent(this, LaptopActivity::class.java)) }, lp())
        col.addView(wire("PACKS") { startActivity(Intent(this, PacksActivity::class.java)) }, lp())
        col.addView(wire("MEMORY") { startActivity(Intent(this, MemoryActivity::class.java)) }, lp())
        col.addView(wire(if (Flavor.ID == "foss") "SUPPORT VEX" else "VEX PRO") { if (Flavor.ID == "foss") supportDialog() else proDialog() }, lp())
        col.addView(wire("CHECK BRAIN") { scope.launch { app.nano.refresh(); renderBrain(); run("brain") } }, lp())
        col.addView(wire("HELP") { run("help") }, lp())
        col.addView(wire("RENAME") { askRename() }, lp())
        col.addView(mono(10f, DIM).apply {
            text = getString(R.string.privacy_line)
            setPadding(0, dp(8), 0, 0)
        })
        return ScrollView(this).apply { addView(col) }
    }

    private fun selectTab(i: Int) {
        tab = i
        chatScroll.visibility = if (i == 0) View.VISIBLE else View.GONE
        planPane.visibility = if (i == 1) View.VISIBLE else View.GONE
        notesPane.visibility = if (i == 2) View.VISIBLE else View.GONE
        ideasPane.visibility = if (i == 3) View.VISIBLE else View.GONE
        morePane.visibility = if (i == 4) View.VISIBLE else View.GONE
        tabs.forEachIndexed { j, b -> b.setTextColor(if (j == i) HOT else DIM) }
        if (i == 1) renderPlan()
        if (i == 3) renderIdeas()
        if (i == 4) renderBrain()
    }

    private fun applyCompact() {
        // Cover screen (FlexWindow) is short: shrink the header and hide the bars.
        bars.visibility = if (compact) View.GONE else View.VISIBLE
        statLine.visibility = if (compact) View.VISIBLE else View.GONE
        spriteView.layoutParams = spriteView.layoutParams.apply { val s = dp(if (compact) 52 else 84); width = s; height = s }
        chatText.textSize = if (compact) 12f else 13f
        talkBtn.minHeight = dp(if (compact) 40 else 52)
    }

    private fun render() {
        val s = store.state
        title.text = "${s.name.uppercase()} · ${s.stageLabel}${if (s.sleeping) " · zzz" else ""}"
        statLine.text = "H${s.hunger.toInt()} E${s.energy.toInt()} M${s.mood.toInt()} B${s.bond.toInt()}"
        barViews["hunger"]?.progress = s.hunger.toInt(); barViews["energy"]?.progress = s.energy.toInt()
        barViews["mood"]?.progress = s.mood.toInt(); barViews["bond"]?.progress = s.bond.toInt()
        chatText.text = store.chat.takeLast(60).joinToString("\n\n") { (if (it.who == "me") "> " else "${s.name}: ") + it.text }
        chatScroll.post { chatScroll.scrollTo(0, chatText.height) } // fullScroll() would steal focus from the input
        notesText.text = if (store.notes.isEmpty()) getString(R.string.no_notes)
            else store.notes.reversed().joinToString("\n") { "• ${it.text}" }
        renderIdeasBadge()
        if (tab == 1) renderPlan()
    }

    private fun renderBrain() {
        brainText.text = "BRAIN: ${app.brainStatus()}" +
            (if (lastSource.isNotBlank()) "\nLAST ANSWER: $lastSource" else "") +
            "\nVOICE: ${if (android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) "on-device" else "system recogniser"}" +
            "\nFLOATING: ${if (OverlayService.running) "on" else "off"}" +
            "\nBACKUP: ${if (vault.hasPassword()) "password set" else "no password yet"}" +
            "\nREMINDERS: ${if (Alarms.canExact(this)) "exact" else "approximate (tap EXACT REMINDERS)"}" +
            "\nCHECK-IN: ${if (app.planner.checkinOn) Assistant.fmtTime(app.planner.checkinHour, app.planner.checkinMinute) else "off"}" +
            "\nPACKS: ${app.packs.active().size} out of ${app.packs.installed.size}" + (app.packs.activeSkin()?.let { " · skin: ${it.name}" } ?: "") +
            "\nBUILD: ${BuildConfig.VERSION_NAME} (${Flavor.ID}) · ${app.monetiser.status()}" +
            "\n\nVEX CORE\n" + app.core.snapshot(
                memories = app.memories.size,
                batterySaver = getSystemService(android.os.PowerManager::class.java).isPowerSaveMode,
                overlayRunning = OverlayService.running,
                overlayPaused = OverlayService.appInFront,
            )
    }

    private val animTick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val s = store.state
            val p = if (now < poseUntil) pose else if (s.sleeping) "sleep" else if (s.hunger < 25) "hungry" else "hover"
            val frames = sprites.frames(s.stage, p, facingRight)
            if (frames.isNotEmpty()) spriteView.setImageBitmap(frames[frame++ % frames.size])
            spriteView.alpha = if (s.withered) 0.6f else 1f
            val slow = getSystemService(android.os.PowerManager::class.java).isPowerSaveMode
            handler.postDelayed(this, if (slow) 200 else 120)
        }
    }

    private fun showPose(p: String, ms: Long = 1800) {
        pose = p; poseUntil = System.currentTimeMillis() + ms; frame = 0
        if (OverlayService.running) OverlayService.send(this, OverlayService.ACTION_POSE, p)
    }

    // ---------- actions ----------
    private fun say(msg: String) { store.addChat("vex", msg); store.save(); render() }

    private fun act(cmd: String) = run(cmd)

    private fun sendTyped() {
        val t = input.text.toString().trim()
        if (t.isEmpty() || busy) return
        input.setText("")
        // Typed "feed then pet" runs as two commands, but only when every part is a known
        // command, so normal sentences containing "then" still go to chat.
        val parts = Commands.splitUtterances(listOf(t))
        if (parts.size > 1 && parts.all { Commands.parse(it).name != "chat" }) runAll(parts) else run(t)
    }

    private fun run(text: String) = runAll(listOf(text))

    private fun runAll(lines: List<String>) {
        if (busy) return
        busy = true; sayBtn.isEnabled = false
        if (lines.any { Commands.parse(it).name == "chat" }) showPose("talk", 6000)
        scope.launch {
            val r = try { app.engine.handleAll(lines) } catch (e: Exception) { EngineResult(listOf("Something glitched: ${e.javaClass.simpleName}"), emptySet()) }
            busy = false; sayBtn.isEnabled = true
            val src = r.source
            if (src != null) { lastSource = src; srcText.text = "↳ answered by: $src"; srcText.visibility = View.VISIBLE }
            else srcText.visibility = View.GONE   // don't leave an older answer's label showing
            render()
            applyEffects(r.effects)
            if (r.actions.isNotEmpty()) phone.run(r.actions)
            if (lines.any { Commands.parse(it).name == "chat" }) {
                // Vex may come up with an idea of his own (a few per day at most). Never applied without APPROVE.
                val p = try { app.engine.maybeSuggest() } catch (_: Exception) { null }
                if (p != null) { say("I had an idea: ${p.summary()}. Check the IDEAS tab and APPROVE or REJECT."); renderIdeas() }
            }
        }
    }

    private fun selectTabHint() { /* the IDEAS tab badge updates in render(); we don't yank the user away from chat */ }

    // ---------- PLAN (to-dos + reminders) ----------
    private fun buildPlanPane(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        planList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(this).apply { addView(planList) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(wire("+ TO-DO") { askLine("New to-do", "buy milk") { t -> run("todo $t") } }.apply { textSize = 11f }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(wire("+ REMINDER") { askLine("New reminder", "in 20 minutes to stretch") { t -> run("remind me $t") } }.apply { textSize = 11f }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(row)
        return col
    }

    private fun askLine(title: String, example: String, then: (String) -> Unit) {
        val f = EditText(this).apply { hint = example; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; setSingleLine() }
        AlertDialog.Builder(this).setTitle(title).setView(f)
            .setPositiveButton("ADD") { _, _ -> f.text.toString().trim().takeIf { it.isNotEmpty() }?.let(then) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun renderPlan() {
        if (!::planList.isInitialized) return
        val p = app.planner; val now = System.currentTimeMillis()
        val l = planList; l.removeAllViews()
        fun head(s: String) = mono(12f, HOT).apply { text = s; setPadding(dp(4), dp(8), dp(4), dp(2)) }
        l.addView(head("TO-DO  (tap to tick, long-press to delete)"))
        val open = p.open()
        if (open.isEmpty()) l.addView(mono(12f, DIM).apply { text = "Nothing to do. Say \"todo buy milk\"."; setPadding(dp(4), dp(2), dp(4), dp(2)) })
        (open + p.todos.filter { it.done }.takeLast(5)).forEach { t ->
            l.addView(mono(14f, if (t.done) DIM else GREEN).apply {
                text = (if (t.done) "[x] " else "[ ] ") + t.text
                setPadding(dp(4), dp(8), dp(4), dp(8))
                if (t.done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                setOnClickListener { p.toggle(t.id); renderPlan(); renderIdeasBadge() }
                setOnLongClickListener { p.deleteTodo(t.id); renderPlan(); renderIdeasBadge(); true }
            })
        }
        if (p.todos.any { it.done }) l.addView(wire("CLEAR DONE") { p.clearDone(); renderPlan() }, lp())
        l.addView(head("REMINDERS"))
        val up = p.upcoming()
        if (up.isEmpty()) l.addView(mono(12f, DIM).apply { text = "None. Say \"remind me at 3 to call Dave\"."; setPadding(dp(4), dp(2), dp(4), dp(2)) })
        up.take(30).forEach { r ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(mono(13f).apply { text = "${TimeParse.describe(r.at, now)}: ${r.text}" }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(wire("CANCEL") { p.cancelById(r.id); Alarms.cancel(this, r.id); renderPlan() }.apply { textSize = 10f; minHeight = dp(36); minimumHeight = dp(36) }, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            l.addView(row)
        }
        l.addView(mono(10f, DIM).apply {
            text = "Morning check-in: " + (if (p.checkinOn) Assistant.fmtTime(p.checkinHour, p.checkinMinute) else "off") +
                " (MORE → MORNING CHECK-IN)" + if (!Alarms.canExact(this@MainActivity)) "\nReminders may run a few minutes late: MORE → EXACT REMINDERS." else ""
            setPadding(dp(4), dp(10), dp(4), dp(4))
        })
    }

    private fun checkinDialog() {
        val p = app.planner
        val items = arrayOf("Change time (now ${Assistant.fmtTime(p.checkinHour, p.checkinMinute)})", if (p.checkinOn) "Turn check-in OFF" else "Turn check-in ON")
        AlertDialog.Builder(this).setTitle("Morning check-in").setItems(items) { _, which ->
            if (which == 0) android.app.TimePickerDialog(this, { _, h, mi -> p.setCheckin(true, h, mi); Alarms.sync(this); say("Morning check-in set for ${Assistant.fmtTime(h, mi)}."); renderBrain() },
                p.checkinHour, p.checkinMinute, false).show()
            else { p.setCheckin(!p.checkinOn); Alarms.sync(this); say(if (p.checkinOn) "Morning check-in is on." else "Morning check-in is off."); renderBrain() }
        }.show()
    }

    private fun exactReminders() {
        if (Alarms.canExact(this)) { say("Reminders already ring on the dot."); return }
        AlertDialog.Builder(this).setTitle("Exact reminders")
            .setMessage("Android makes apps ask before ringing at an exact minute. On the next screen switch on \"Allow setting alarms and reminders\" for Vex, then come back.")
            .setPositiveButton(R.string.open_settings) { _, _ ->
                try { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---------- IDEAS ----------
    private fun buildIdeasPane(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ideasList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(this).apply { addView(ideasList) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        col.addView(wire("ASK VEX FOR AN IDEA") { run("suggest") }, lp())
        return col
    }

    private fun renderIdeasBadge() {
        val n = ideas.pending.size
        tabs.getOrNull(3)?.text = if (n > 0) "IDEAS ($n)" else "IDEAS"
        val open = app.planner.open().size
        tabs.getOrNull(1)?.text = if (open > 0) "PLAN ($open)" else "PLAN"
    }

    private fun renderIdeas() {
        renderIdeasBadge()
        val l = ideasList
        l.removeAllViews()
        l.addView(mono(11f, DIM).apply {
            text = "Vex can only change how he talks and how his stats tick. Nothing changes until you tap APPROVE. " +
                "Type \"idea: …\" in chat, or tap ASK VEX FOR AN IDEA."
            setPadding(dp(4), dp(2), dp(4), dp(6))
        })
        fun card(p: Proposal, buttons: List<Pair<String, () -> Unit>>): View {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply { setColor(Skin.background); setStroke(dp(1), DIM) }
            }
            c.addView(mono(13f, HOT).apply { text = p.summary(); typeface = Skin.typeface(true) })
            c.addView(mono(10f, DIM).apply { text = if (p.source == "you") "from you" else "Vex's own idea" })
            c.addView(mono(11f, DIM).apply { text = "BEFORE: ${p.before}" })
            c.addView(mono(11f).apply { text = "AFTER:  ${p.after}" })
            if (buttons.isNotEmpty()) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                buttons.forEach { (label, act) -> row.addView(wire(label, act), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
                c.addView(row)
            }
            return c
        }
        val pend = ideas.pending.toList()
        if (pend.isEmpty()) l.addView(mono(12f).apply { text = "No ideas waiting.\n"; setPadding(dp(4), dp(4), dp(4), dp(4)) })
        pend.forEach { p ->
            l.addView(card(p, listOf(
                "APPROVE" to {
                    ideas.approve(p.id).onSuccess { say("Done: ${p.summary()}. You can UNDO it in the history below."); app.changed() }
                        .onFailure { say("Couldn't apply that: ${it.message}") }
                    renderIdeas()
                },
                "REJECT" to { ideas.reject(p.id); renderIdeas() },
            )), lp())
        }
        val hist = ideas.history.takeLast(15).reversed()
        if (hist.isNotEmpty()) {
            l.addView(mono(12f, HOT).apply { text = "HISTORY"; setPadding(dp(4), dp(10), dp(4), dp(2)) })
            hist.forEach { p ->
                val undo = if (p.status == Status.APPROVED) listOf("UNDO" to {
                    ideas.undo(p.id).onSuccess { say("Undone: ${p.summary()}."); app.changed() }.onFailure { say(it.message ?: "Can't undo that.") }
                    renderIdeas()
                }) else emptyList()
                l.addView(card(p, undo).also { v ->
                    (v as LinearLayout).addView(mono(10f, DIM).apply { text = p.status.name }, 1)
                }, lp())
            }
        }
    }

    // ---------- ONLINE BRAIN ----------
    private fun showOnlineDialog() {
        val pad = dp(16)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, dp(8), pad, 0) }
        box.addView(TextView(this).apply {
            text = getString(R.string.online_msg)
            textSize = 13f
        })
        box.addView(TextView(this).apply {
            text = "1. Open this page and sign in with Google:\nhttps://aistudio.google.com/apikey\n2. Tap Create API key, then Copy.\n3. Paste it below and tap SAVE KEY."
            textSize = 13f; setPadding(0, dp(10), 0, dp(6))
            android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS)
        })
        val keyBox = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = if (vault.hasApiKey()) "Key saved (${vault.apiKeyHint()}). Paste to replace" else "Paste your Gemini API key"
            setSingleLine()
        }
        box.addView(keyBox)
        val status = TextView(this).apply { textSize = 12f; setPadding(0, dp(8), 0, dp(4)) }
        val sw = android.widget.Switch(this).apply {
            text = "ONLINE BRAIN ON"; isChecked = vault.onlineEnabled; setPadding(0, dp(8), 0, dp(8))
        }
        fun refresh(msg: String? = null) { status.text = msg ?: ("Status: " + app.online.status()) }
        sw.setOnCheckedChangeListener { b, on ->
            if (on && !vault.hasApiKey()) { b.isChecked = false; refresh("Paste and save a key first."); return@setOnCheckedChangeListener }
            vault.onlineEnabled = on; app.online.clearError(); refresh(); renderBrain()
        }
        box.addView(sw)
        box.addView(status)
        val remove = wire("REMOVE KEY") {
            vault.clearApiKey(); app.online.clearError(); sw.isChecked = false
            keyBox.hint = "Paste your Gemini API key"; refresh("Key removed from this phone."); renderBrain()
        }
        box.addView(remove, lp())
        refresh()
        val dlg = AlertDialog.Builder(this).setTitle("ONLINE BRAIN").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("SAVE KEY", null).setNeutralButton("TEST", null).setNegativeButton("CLOSE", null).create()
        dlg.show()
        fun storeTypedKey(): Boolean {
            val typed = keyBox.text.toString().trim().trim('"', '\'')
            if (typed.isEmpty()) return vault.hasApiKey()
            if (typed.length < 20 || typed.any { it.isWhitespace() }) { refresh("That doesn't look like an API key (copy the whole thing, no spaces)."); return false }
            vault.setApiKey(typed); keyBox.text.clear()
            keyBox.hint = "Key saved (${vault.apiKeyHint()}). Paste to replace"
            app.online.clearError()
            return true
        }
        fun runTest(enableOnSuccess: Boolean) {
            if (!storeTypedKey()) { if (!vault.hasApiKey()) refresh("Paste your API key first."); return }
            refresh("Testing… (up to 10 seconds)")
            scope.launch {
                app.online.test().fold(
                    { hi ->
                        if (enableOnSuccess) { vault.onlineEnabled = true; sw.isChecked = true }
                        refresh("OK. Google answered: “$hi”" + if (vault.onlineEnabled) "\nOnline brain is ON." else "\nSwitch it on above to use it.")
                    },
                    { e -> refresh("Test failed: ${e.message}. Vex keeps using his offline brain.") },
                )
                renderBrain()
            }
        }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { runTest(true) }
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { runTest(false) }
    }

    // ---------- Vex Pro (play) / Support (foss) ----------
    private fun proDialog() {
        val m = app.monetiser
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val status = mono(12f).apply { text = "Status: ${m.status()}" }
        col.addView(mono(13f, HOT).apply { text = "Vex Pro: 1000 notes instead of 200, unlimited ideas and every premium pack. The online brain stays free when you use your own Gemini key." })
        col.addView(status)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        val dlg = AlertDialog.Builder(this).setTitle("VEX PRO").setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("CLOSE", null)
            .setNeutralButton("RESTORE PURCHASES") { _, _ -> scope.launch { val msg = m.restore(); say(msg); renderBrain() } }
            .create()
        dlg.show()
        if (!m.gating) {
            list.addView(mono(12f, DIM).apply { text = "\nNot on sale yet, so everything is unlocked for free right now. Nothing will ever be charged without Google Play asking you first." })
            return
        }
        list.addView(mono(12f, DIM).apply { text = "\nChecking Google Play…" })
        scope.launch {
            val premiumIds = app.packs.installed.mapNotNull { it.pack.productId }
            val products = m.products(premiumIds)
            m.refresh()
            list.removeAllViews()
            status.text = "Status: ${m.status()}"
            if (products.isEmpty()) {
                list.addView(mono(12f, DIM).apply { text = "\n" + (if (!m.available) "Google Play billing isn't available on this phone right now. Your saved purchases still work." else "Nothing for sale yet.") })
                return@launch
            }
            products.sortedBy { !it.subscription }.forEach { p ->
                val owned = if (p.subscription) m.entitlements.proValid() else p.id in m.entitlements.packs
                list.addView(wire(if (owned) "${p.title}: OWNED" else "${p.title} · ${p.price}") {
                    if (!owned) m.buy(this@MainActivity, p.id)?.let { say(it) }
                    dlg.dismiss()
                }.apply { textSize = 11f; isEnabled = !owned }, lp())
            }
        }
    }

    private fun supportDialog() {
        val url = Flavor.SUPPORT_URL
        AlertDialog.Builder(this).setTitle("SUPPORT VEX")
            .setMessage("Vex is free software (GPL-3.0-or-later). Every pack is free in this build, and there are no ads or trackers.\n\n" +
                if (url.isBlank()) "A tip link (Liberapay / Ko-fi) is coming soon." else "If you'd like to chip in, there's a tip jar at:\n$url")
            .setPositiveButton(if (url.isBlank()) "OK" else "OPEN TIP JAR") { _, _ ->
                if (url.isNotBlank()) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
            .setNegativeButton("CLOSE", null).show()
    }

    private fun applyEffects(fx: Set<Effect>) {
        for (e in fx) when (e) {
            Effect.ANIM_EAT -> showPose("eat")
            Effect.ANIM_PET -> showPose("pet")
            Effect.ANIM_PLAY -> showPose("play")
            Effect.ANIM_TALK -> showPose("talk", 2500)
            Effect.ANIM_SLEEP -> showPose("sleep", 0)
            Effect.ZERO_G -> { showPose("float", 25_000); if (OverlayService.running) OverlayService.send(this, OverlayService.ACTION_ZERO_G) }
            Effect.LAND -> { poseUntil = 0; if (OverlayService.running) OverlayService.send(this, OverlayService.ACTION_LAND) }
            Effect.OVERLAY_ON -> ensureOverlay()
            Effect.OVERLAY_OFF -> { OverlayService.stop(this); renderBrain() }
            Effect.BACKUP -> doBackup()
            Effect.BACKUP_PASSWORD -> askBackupPassword()
            Effect.RESTORE -> pickRestore()
            Effect.IDEAS -> { renderIdeas(); selectTabHint() }
            Effect.PLAN -> { runCatching { Alarms.sync(this) }; renderPlan(); renderIdeasBadge() }
            Effect.MEMORY -> startActivity(Intent(this, MemoryActivity::class.java))
            Effect.REFRESH -> app.changed()
        }
    }

    private fun toggleOverlay() = if (OverlayService.running) { OverlayService.stop(this); say("Floating mode off.") } else ensureOverlay()

    private fun ensureOverlay() {
        if (!OverlayService.canDraw(this)) {
            AlertDialog.Builder(this)
                .setTitle(R.string.overlay_perm_title)
                .setMessage(R.string.overlay_perm_msg)
                .setPositiveButton(R.string.open_settings) { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
                .setNegativeButton(android.R.string.cancel, null).show()
            return
        }
        OverlayService.send(this)
        handler.postDelayed({ renderBrain() }, 400)
    }

    private fun doBackup() {
        if (!vault.hasPassword()) { say("Set a backup password first (MORE → SET BACKUP PASSWORD)."); askBackupPassword(); return }
        scope.launch {
            val r = withContext(Dispatchers.IO) { backups.backupNow() }
            say(r.getOrElse { "Backup failed: ${it.message}" })
        }
    }

    private fun passwordField(hint: Int) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        setHint(hint)
    }

    private fun askBackupPassword() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val a = passwordField(R.string.pw_hint); val b = passwordField(R.string.pw_again)
        box.addView(a); box.addView(b)
        AlertDialog.Builder(this).setTitle(R.string.pw_title).setMessage(R.string.pw_msg).setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val p1 = a.text.toString(); val p2 = b.text.toString()
                when {
                    p1.length < 8 -> say("Backup password needs at least 8 characters.")
                    p1 != p2 -> say("Those passwords didn't match. Try again.")
                    else -> { vault.setPassword(p1.toCharArray()); say("Backup password saved on this phone (encrypted). Daily backups are on."); renderBrain() }
                }
                a.text.clear(); b.text.clear()
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    @Suppress("DEPRECATION")
    private fun pickRestore() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        startActivityForResult(i, REQ_RESTORE)
    }

    @Deprecated("Activity result API without AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQ_RESTORE || resultCode != RESULT_OK || uri == null) return
        val f = passwordField(R.string.pw_hint)
        val box = FrameLayout(this).apply { setPadding(dp(16), dp(8), dp(16), 0); addView(f) }
        AlertDialog.Builder(this).setTitle(R.string.restore_title).setMessage(R.string.restore_msg).setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val pw = f.text.toString().toCharArray(); f.text.clear()
                scope.launch {
                    val r = withContext(Dispatchers.IO) { try { backups.restore(uri, pw) } finally { pw.fill(' ') } }
                    say(r.getOrElse { "Restore failed: ${it.message}" }); app.changed()
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun askRename() {
        val f = EditText(this).apply { setText(store.state.name); inputType = InputType.TYPE_CLASS_TEXT }
        val box = FrameLayout(this).apply { setPadding(dp(16), dp(8), dp(16), 0); addView(f) }
        AlertDialog.Builder(this).setTitle(R.string.rename).setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ -> run("rename ${f.text}") }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---------- TALK ----------
    private fun startTalk() {
        if (voice.active) { voice.toggle(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingTalk = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC); return
        }
        if (!voice.available()) { say("This phone has no speech recogniser available. Type to me instead."); return }
        selectTab(0)
        heard.text = ""; heard.visibility = View.VISIBLE
        talkBtn.setTextColor(HOT)
        showPose("talk", 30_000)
        voice.start()
    }

    private fun onTalkDone(cmds: List<String>, reason: String) {
        talkBtn.text = getString(R.string.talk); talkBtn.setTextColor(GREEN); poseUntil = 0
        heard.visibility = View.GONE
        when {
            reason == "permission" -> say("I need the microphone permission to listen.")
            reason == "language" -> say("No speech pack for this language yet. Install an offline speech language in your phone's settings, or type to me.")
            reason == "unavailable" -> say("Couldn't start the speech recogniser. Type to me instead.")
            cmds.isEmpty() && reason != "cancel" -> Toast.makeText(this, R.string.heard_nothing, Toast.LENGTH_SHORT).show()
            cmds.isNotEmpty() -> runAll(cmds)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CONTACTS) {
            afterContacts?.invoke(); afterContacts = null
            return
        }
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) { if (pendingTalk) startTalk() }
            else say("No mic, no TALK. You can still type to me.")
            pendingTalk = false
        }
    }
}
