package app.vex.pet

import android.app.AlertDialog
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = column().apply { fitsSystemWindows = true }
        col.addView(text(16f, MainActivity.HOT).apply { text = "MEMORY"; typeface = Skin.typeface(true) })
        col.addView(text(11f, MainActivity.DIM).apply {
            text = "Things you asked me to keep, and a few notes I wrote after we talked. They stay on this phone, go into your encrypted backups, and are never logged. Say \"remember that …\" in chat to add one."
        })
        col.addView(row(btn("+ ADD FACT") { edit(null) }, btn("CLOSE") { finish() }))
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

    private fun render() {
        list.removeAllViews()
        val all = app.memories.all().sortedByDescending { it.at }
        if (all.isEmpty()) {
            list.addView(text(12f, MainActivity.DIM).apply { text = "\nNo memories yet." })
            return
        }
        val fmt = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault())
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
