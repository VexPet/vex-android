package app.vex.pet

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** View, edit and delete long-term memories. Facts the user told Vex, plus short notes Vex wrote after a chat. */
class MemoryActivity : VexSheet() {
    private lateinit var list: LinearLayout
    private var gen = Skin.generation
    private val reqDoc = 71

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = column().apply { fitsSystemWindows = true }
        col.addView(text(16f, MainActivity.HOT).apply { text = "MEMORY"; typeface = Skin.typeface(true) })
        col.addView(text(11f, MainActivity.DIM).apply {
            text = "Things you asked me to keep, and a few notes I wrote after we talked. They stay on this phone, go into your encrypted backups, and are never logged. Say \"remember that …\" in chat to add one. IMPORT DOCUMENT digests a .txt or .md file (up to ${DocLimits.limitText()}) into facts you can review first."
        })
        col.addView(row(btn("+ ADD FACT") { edit(null) }, btn("IMPORT DOCUMENT") { pickDocument() }))
        col.addView(row(btn("CLOSE") { finish() }))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(col)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (Skin.generation != gen) { recreate(); return }
        render()
    }

    private fun pickDocument() {
        // System file picker: no storage permission needed. Any file can be chosen; non-text files get a friendly message.
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try { startActivityForResult(i, reqDoc) } catch (_: Exception) { toast("No file picker found on this phone.") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val u = data?.data
        if (requestCode == reqDoc && resultCode == RESULT_OK && u != null)
            startActivity(Intent(this, DocImportActivity::class.java).setData(u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun showFacts(d: DocInfo) {
        val facts = app.memories.docFacts(d.id)
        val shown = facts.take(200)
        AlertDialog.Builder(this).setTitle("${d.name} · ${facts.size} facts")
            .setItems(shown.map { "¶${it.pos}  ${it.text}" }.toTypedArray(), null)
            .setPositiveButton("CLOSE", null).show()
    }

    private fun confirmDeleteDoc(d: DocInfo) {
        AlertDialog.Builder(this).setTitle("DELETE DOCUMENT").setMessage("Forget all ${d.facts} facts (and the summary) imported from ${d.name}?")
            .setPositiveButton("DELETE") { _, _ -> app.memories.removeDocument(d.id); render() }
            .setNegativeButton("KEEP", null).show()
    }

    private fun render() {
        list.removeAllViews()
        val all = app.memories.personal().sortedByDescending { it.at }
        val docs = app.memories.documents()
        if (all.isEmpty() && docs.isEmpty()) {
            list.addView(text(12f, MainActivity.DIM).apply { text = "\nNo memories yet." })
            return
        }
        val fmt = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault())
        if (docs.isNotEmpty()) {
            list.addView(text(11f, MainActivity.HOT).apply { setPadding(dp(4), dp(10), dp(4), 0); text = "IMPORTED DOCUMENTS" })
            for (d in docs) {
                val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(8), dp(4), dp(4)) }
                card.addView(text(13f).apply { text = d.name })
                card.addView(text(11f, MainActivity.DIM).apply { text = "${d.facts} fact${if (d.facts == 1) "" else "s"}  ·  " + fmt.format(Date(d.at)) })
                d.summary?.let { sm -> card.addView(text(12f).apply { text = "Summary: $sm" }) }
                card.addView(row(btn("VIEW FACTS") { showFacts(d) }, btn("DELETE DOC") { confirmDeleteDoc(d) }))
                list.addView(card)
            }
            if (all.isNotEmpty()) list.addView(text(11f, MainActivity.HOT).apply { setPadding(dp(4), dp(14), dp(4), 0); text = "YOUR FACTS" })
        }
        for (m in all) {
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(8), dp(4), dp(4)) }
            val kind = if (m.kind == "summary") "note I wrote" else "fact"
            card.addView(text(11f, MainActivity.HOT).apply { text = kind.uppercase() + "  ·  " + fmt.format(Date(m.at)) })
            card.addView(text(13f).apply { text = m.text })
            card.addView(row(btn("EDIT") { edit(m) }, btn("DELETE") { confirmDelete(m) }))
            list.addView(card)
        }
    }

    private fun edit(existing: Memory?) {
        val box = EditText(this).apply {
            hint = "a short fact, no links"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(existing?.text ?: "")
            setSelection(text.length)
        }
        AlertDialog.Builder(this).setTitle(if (existing == null) "ADD FACT" else "EDIT MEMORY").setView(box)
            .setPositiveButton("SAVE") { _, _ ->
                val raw = box.text.toString()
                val ok = if (existing == null) app.memories.addFact(raw) != null else app.memories.edit(existing.id, raw) != null
                if (!ok) toast("I need a short fact with no links.")
                render()
            }.setNegativeButton("CANCEL", null).show()
    }

    private fun confirmDelete(m: Memory) {
        AlertDialog.Builder(this).setTitle("DELETE MEMORY").setMessage("Forget this?\n\n${m.text}")
            .setPositiveButton("DELETE") { _, _ -> app.memories.remove(m.id); render() }
            .setNegativeButton("KEEP", null).show()
    }
}
