package app.vex.pet

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** PACKS screen: add (file picker / Share → Vex / free samples), switch on/off, pick a skin, remove. */
class PacksActivity : VexSheet() {
    companion object {
        private const val REQ_PICK = 41
        const val EXTRA_PACK_TEXT = "pack_text"
    }
    private lateinit var list: LinearLayout
    private var gen = Skin.generation

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = column().apply { fitsSystemWindows = true }
        col.addView(text(16f, MainActivity.HOT).apply { text = "PACKS"; typeface = Skin.typeface(true) })
        col.addView(text(11f, MainActivity.DIM).apply {
            text = "Packs are data only: looks, personalities, replies, shortcuts, quizzes, routines and prompt templates. " +
                "No code, no permissions, no links. Every pack is checked before it's added." +
                if (Flavor.ALL_PACKS_FREE) " In this build every pack is free." else ""
        })
        col.addView(row(btn("+ ADD PACK FILE") { pick() }, btn("FREE SAMPLES") { samples() }))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        col.addView(row(btn("DEFAULT SKIN") { app.packs.useSkin(null); changed("Back to the default look.") }, btn("CLOSE") { finish() }))
        setContentView(col)
        render()
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    override fun onResume() {
        super.onResume()
        if (Skin.generation != gen) { recreate(); return }
        render()
    }

    private fun handle(i: Intent?) {
        i?.getStringExtra(EXTRA_PACK_TEXT)?.let { t -> i.removeExtra(EXTRA_PACK_TEXT); offer(t.toByteArray(), "share"); return }
        i?.data?.let { u -> i.data = null; importUri(u, "share") }
    }

    private fun changed(msg: String) {
        app.packsChanged()
        toast(msg)
        if (Skin.generation != gen) recreate() else render()
    }

    private fun render() {
        list.removeAllViews()
        val pm = app.packs
        if (pm.installed.isEmpty()) {
            list.addView(text(13f).apply { text = "\nNo packs yet. Tap FREE SAMPLES to try the bundled packs (Necrotic and Neon Reef skins, Aussie Trivia, Focus and Habits), or add a .vexpack / .json file."; setPadding(0, dp(8), 0, 0) })
            return
        }
        for (e in pm.installed) {
            val p = e.pack
            val unlocked = pm.isUnlocked(p)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8))
                background = android.graphics.drawable.GradientDrawable().apply { setColor(Skin.background); setStroke(dp(1), MainActivity.DIM) }
            }
            val state = when { !unlocked -> "LOCKED"; e.enabled -> "ON"; else -> "OFF" }
            card.addView(text(14f, MainActivity.HOT).apply { text = "${p.name} ${p.version} · $state" + if (pm.skinPack == p.id) " · SKIN IN USE" else ""; typeface = Skin.typeface(true) })
            card.addView(text(11f).apply {
                text = "by ${p.author} · ${p.licence} · ${if (p.zipped) ".vexpack" else ".json"}\n" + p.contentsLine() +
                    (if (p.description.isNotBlank()) "\n" + p.description else "") +
                    "\nSHA-256 ${p.shortHash()} … (unsigned community pack)" +
                    (if (p.premium) "\nPremium" + (if (unlocked) " (unlocked)" else ": needs Vex Pro or its own purchase (${p.productId})") else "") +
                    hints(p)
            })
            val b = mutableListOf(
                btn(if (e.enabled) "TURN OFF" else "TURN ON") { pm.setEnabled(p.id, !e.enabled); changed(if (e.enabled) "${p.name} off." else "${p.name} on.") },
                btn("REMOVE") { confirmRemove(p) },
            )
            if (p.skin != null && pm.skinPack != p.id && unlocked) b.add(0, btn("USE SKIN") { pm.useSkin(p.id); changed("Skin: ${p.name}") })
            if (!unlocked && p.productId != null) b.add(0, btn("BUY") { app.monetiser.buy(this, p.productId)?.let { toast(it) } })
            card.addView(row(*b.toTypedArray()))
            if (unlocked && e.enabled) for (pp in p.personas) card.addView(btn("USE PERSONA ${pp.name}") {
                app.ideas.applyPreset(pp.persona, pp.greeting, "pack ${p.name}").fold(
                    { toast(if (it == "already") "Already using ${pp.name}." else "Persona: ${pp.name}. Undo on IDEAS → HISTORY."); app.changed() },
                    { toast("Couldn't switch: ${it.message}") })
            }.apply { textSize = 11f })
            list.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(6), 0, 0) })
        }
    }

    private fun hints(p: Pack): String {
        val h = p.quizzes.map { "quiz ${it.title}" } + p.routines.map { "routine ${it.title}" } + p.prompts.map { "prompt ${it.name}: …" } + p.shortcuts.map { it.phrase }
        return if (h.isEmpty()) "" else "\nSay: " + h.take(6).joinToString(" · ")
    }

    private fun confirmRemove(p: Pack) {
        AlertDialog.Builder(this).setTitle("Remove ${p.name}?")
            .setMessage("Its replies, shortcuts, quizzes and routines go away. To-dos and reminders it already added stay.")
            .setPositiveButton("REMOVE") { _, _ -> app.packs.remove(p.id); changed("Removed ${p.name}.") }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        @Suppress("DEPRECATION") startActivityForResult(i, REQ_PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK) data?.data?.let { importUri(it, "file") }
    }

    private fun importUri(uri: Uri, source: String) = scope.launch {
        val bytes = withContext(Dispatchers.IO) {
            runCatching {
                contentResolver.openInputStream(uri)?.use { ins ->
                    val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384); var total = 0
                    while (true) { val n = ins.read(buf); if (n < 0) break; total += n; if (total > PackLimits.MAX_FILE) return@use null; out.write(buf, 0, n) }
                    out.toByteArray()
                }
            }.getOrNull()
        }
        if (bytes == null) { refuse("Couldn't read that file, or it's bigger than ${PackLimits.MAX_FILE / 1024 / 1024} MB."); return@launch }
        offer(bytes, source)
    }

    private fun offer(bytes: ByteArray, source: String) {
        val p = try { app.packs.preview(bytes) } catch (e: PackException) { refuse(e.message ?: "Not a valid pack."); return } catch (e: Exception) { refuse("Not a valid pack."); return }
        val existing = app.packs.get(p.id)
        val premiumLine = if (p.premium && !app.packs.isUnlocked(p)) "\n\nPremium pack: it installs now but stays locked until you have Vex Pro or buy ${p.productId}." else ""
        AlertDialog.Builder(this).setTitle(if (existing != null) "Update ${p.name}?" else "Add ${p.name}?")
            .setMessage("Version ${p.version}${existing?.let { " (you have ${it.pack.version})" } ?: ""}\nBy ${p.author} · licence ${p.licence}\n\nAdds: ${p.contentsLine()}" +
                (if (p.description.isNotBlank()) "\n\n${p.description}" else "") +
                "\n\nSHA-256:\n${p.sha256}\nUnsigned community pack: only add packs from people you trust. It can't run code or ask for permissions." + premiumLine)
            .setPositiveButton(if (existing != null) "UPDATE" else "ADD") { _, _ ->
                app.packs.install(bytes, source).fold({ changed("Added ${it.name}.") }, { refuse(it.message ?: "Couldn't add it.") })
            }
            .setNegativeButton("CANCEL", null).show()
    }

    private fun refuse(msg: String) {
        AlertDialog.Builder(this).setTitle("Pack refused").setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun samples() {
        val names = runCatching { assets.list("packs")?.filter { it.endsWith(".vexpack") || it.endsWith(".json") }?.sorted() }.getOrNull().orEmpty()
        var added = 0
        val fails = mutableListOf<String>()
        for (n in names) {
            val bytes = runCatching { assets.open("packs/$n").use { it.readBytes() } }.getOrNull() ?: continue
            val p = runCatching { app.packs.preview(bytes) }.getOrNull() ?: continue
            if (app.packs.get(p.id)?.pack?.sha256 == p.sha256) continue
            app.packs.install(bytes, "sample").fold({ added++ }, { fails += "$n: ${it.message}" })
        }
        changed(if (added == 0 && fails.isEmpty()) "The samples are already added." else "Added $added sample pack${if (added == 1) "" else "s"}." + if (fails.isNotEmpty()) " Failed: ${fails.joinToString()}" else "")
    }
}
