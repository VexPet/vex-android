package app.vex.pet

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared look for the two small sheets. */
abstract class VexSheet : Activity() {
    protected val app get() = VexApp.of(this)
    protected val scope = MainScope()
    protected fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    protected fun text(size: Float, color: Int = MainActivity.GREEN) = TextView(this).apply { typeface = Skin.typeface(); textSize = size; setTextColor(color) }
    protected fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = true; typeface = Skin.typeface(); textSize = 12f; setTextColor(MainActivity.GREEN)
        background = GradientDrawable().apply { setColor(Skin.background); setStroke(dp(1), MainActivity.GREEN); cornerRadius = dp(3).toFloat() }
        minHeight = dp(44); minimumHeight = dp(44); stateListAnimator = null
        setOnClickListener { onClick() }
    }
    protected fun row(vararg b: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        b.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
    }
    protected fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)); setBackgroundColor(Skin.background)
        minimumWidth = (resources.displayMetrics.widthPixels * 0.85).toInt()
    }
    protected fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    protected fun askWhen(title: String, then: (When) -> Unit) {
        val f = EditText(this).apply { hint = "in 1 hour · tomorrow 9am · at 5pm"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine() }
        AlertDialog.Builder(this).setTitle(title).setView(f)
            .setPositiveButton("SET") { _, _ ->
                val w = TimeParse.parse(f.text.toString(), System.currentTimeMillis())
                if (w == null) toast("I didn't get that time. Try \"in 1 hour\" or \"tomorrow 9am\".") else then(w)
            }.setNegativeButton("CANCEL", null).show()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}

/** Long-press the floating Vex: jot a note, a to-do, a voice memo or a photo without opening the app. */
class QuickCaptureActivity : VexSheet() {
    companion object { private const val REQ_VOICE = 31; private const val REQ_PHOTO = 32 }
    private lateinit var field: EditText
    private var photoUri: Uri? = null; private var photoName = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
        val col = column()
        col.addView(text(15f, MainActivity.HOT).apply { text = "QUICK CAPTURE" })
        field = EditText(this).apply {
            hint = "Type a note or to-do…"; setHintTextColor(MainActivity.DIM); setTextColor(MainActivity.GREEN); typeface = Skin.typeface()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 2
        }
        col.addView(field)
        col.addView(row(btn("SAVE NOTE") { save(false) }, btn("ADD TO-DO") { save(true) }))
        col.addView(row(btn("VOICE MEMO") { voice() }, btn("PHOTO") { photo() }))
        col.addView(row(btn("TALK TO VEX") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.EXTRA_TALK, true)); finish()
        }, btn("CLOSE") { finish() }))
        setContentView(ScrollView(this).apply { addView(col) })
    }

    private fun save(todo: Boolean) {
        val t = field.text.toString().trim()
        if (t.isEmpty()) { toast("Type something first."); return }
        if (todo) { app.planner.addTodo(t) ?: return toast("To-do list is full.") ; toast("To-do added.") }
        else { app.store.addNote(t); app.store.save(); toast("Noted.") }
        app.changed(); finish()
    }

    @Suppress("DEPRECATION")
    private fun voice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Voice memo for Vex")
        try { startActivityForResult(i, REQ_VOICE) } catch (_: Exception) { toast("No speech recogniser on this phone.") }
    }

    @Suppress("DEPRECATION")
    private fun photo() {
        photoName = "vex-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, photoName); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Vex/")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return toast("Couldn't make a photo file.")
        photoUri = uri
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = ClipData.newRawUri("photo", uri)
        try { startActivityForResult(i, REQ_PHOTO) } catch (_: Exception) { contentResolver.delete(uri, null, null); photoUri = null; toast("No camera app found.") }
    }

    @Deprecated("framework")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_VOICE -> {
                val heard = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
                if (resultCode == RESULT_OK && !heard.isNullOrBlank()) {
                    val extra = field.text.toString().trim()
                    app.store.addNote("Voice memo: $heard" + if (extra.isNotEmpty()) " ($extra)" else ""); app.store.save(); app.changed()
                    toast("Voice memo saved to notes."); finish()
                }
            }
            REQ_PHOTO -> {
                val uri = photoUri ?: return
                if (resultCode == RESULT_OK) {
                    val caption = field.text.toString().trim()
                    app.store.addNote("Photo: Pictures/Vex/$photoName" + if (caption.isNotEmpty()) " ($caption)" else ""); app.store.save(); app.changed()
                    toast("Photo saved in Pictures/Vex and noted."); finish()
                } else { runCatching { contentResolver.delete(uri, null, null) }; photoUri = null }
            }
        }
    }
}

/** "Share → Vex" from any app: text, links or a picture. Vex sums it up and offers note / to-do / reminder. */
class ShareActivity : VexSheet() {
    private var sharedText = ""
    private var fullText = ""
    private var subject: String? = null
    private var summary = ""
    private var imageBytes: ByteArray? = null
    private lateinit var sumView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        if (i?.action != Intent.ACTION_SEND) { finish(); return }
        // A shared pack file (.vexpack / .json) or pasted pack JSON goes to the PACKS screen, which validates it.
        @Suppress("DEPRECATION") val anyStream: Uri? = i.getParcelableExtra(Intent.EXTRA_STREAM)
        if (anyStream != null && i.type?.startsWith("image/") != true) {
            // A text file (.txt / .md / text/*) is digested into memory; anything else (a .vexpack, a .json) goes to PACKS.
            val fileName = DocImportActivity.describe(this, anyStream).first.orEmpty()
            val textual = i.type?.startsWith("text/") == true || Regex("(?i).*\\.(txt|md|markdown|text|log|csv)$").matches(fileName)
            val target = if (textual) DocImportActivity::class.java else PacksActivity::class.java
            startActivity(Intent(this, target).setData(anyStream).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            finish(); return
        }
        val txt = i.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        if (txt.length <= PackLimits.MAX_MANIFEST && txt.trimStart().startsWith("{") && txt.contains("\"vex-pack\"")) {
            startActivity(Intent(this, PacksActivity::class.java).putExtra(PacksActivity.EXTRA_PACK_TEXT, txt)); finish(); return
        }
        fullText = txt
        sharedText = txt.take(20_000)
        subject = i.getStringExtra(Intent.EXTRA_SUBJECT)
        @Suppress("DEPRECATION")
        val stream: Uri? = if (i.type?.startsWith("image/") == true) i.getParcelableExtra(Intent.EXTRA_STREAM) else null

        val col = column()
        col.addView(text(15f, MainActivity.HOT).apply { text = "SHARED WITH ${app.store.state.name.uppercase()}" })
        sumView = text(13f).apply { setPadding(0, dp(6), 0, dp(8)); text = "Reading…" }
        col.addView(sumView)
        col.addView(row(btn("SAVE TO NOTES") { saveNote() }, btn("MAKE TO-DO") { makeTodo() }))
        col.addView(row(btn("REMIND ME") { remind() }, btn("CLOSE") { finish() }))
        if (fullText.length >= 40) col.addView(row(btn("DIGEST INTO MEMORY") { digestIntoMemory() }))
        setContentView(ScrollView(this).apply { addView(col) })

        scope.launch {
            if (stream != null) imageBytes = withContext(Dispatchers.IO) { shrink(stream) }
            summary = when {
                imageBytes != null -> "A picture" + (if (sharedText.isNotBlank()) ": " + ShareText.offlineSummary(sharedText, subject) else "")
                stream != null -> "A picture you shared (I couldn't open it, so only this line is saved)"
                else -> ShareText.offlineSummary(sharedText, subject)
            }
            sumView.text = summary + if (app.online.active) "\n(asking my online brain…)" else ""
            if (app.online.active) {
                val img = imageBytes?.let { "image/jpeg" to it }
                val s = try { OnlineIntentHelper(app.online).summarise(listOfNotNull(subject, sharedText).joinToString("\n"), img) } catch (_: Exception) { null }
                if (!s.isNullOrBlank()) summary = Persona.clean(s, "Vex").take(300)
                sumView.text = summary + if (s.isNullOrBlank()) "\n(online brain unavailable, offline summary)" else "\n(summary by Gemini online)"
            }
        }
    }

    /** Downscale to ≤768 px JPEG; kept privately for the note and (if online is on) for the summary. */
    private fun shrink(uri: Uri): ByteArray? = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1; while (maxOf(opts.outWidth, opts.outHeight) / sample > 1536) sample *= 2
        val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        bmp?.let {
            val scale = 768f / maxOf(it.width, it.height)
            val b2 = if (scale < 1f) Bitmap.createScaledBitmap(it, (it.width * scale).toInt(), (it.height * scale).toInt(), true) else it
            ByteArrayOutputStream().also { o -> b2.compress(Bitmap.CompressFormat.JPEG, 80, o) }.toByteArray()
        }
    } catch (_: Exception) { null }

    private fun keepImage(): String? {
        val b = imageBytes ?: return null
        val dir = File(filesDir, "shared").apply { mkdirs() }
        val f = File(dir, "shared-${System.currentTimeMillis()}.jpg"); f.writeBytes(b)
        return f.name
    }

    /** Hands the full shared text (not just the first 20,000 characters) to the document importer via a private cache file. */
    private fun digestIntoMemory() {
        val bytes = fullText.toByteArray()
        if (bytes.size > DocLimits.MAX_BYTES) { toast(DocStream.tooBig(bytes.size.toLong()).userMessage); return }
        val f = File(DocImportActivity.importDir(this).apply { mkdirs() }, "share-${System.currentTimeMillis()}.txt")
        f.writeBytes(bytes)
        val name = subject?.takeIf { it.isNotBlank() }?.take(60) ?: "Shared text " + SimpleDateFormat("d MMM h:mm a", Locale.getDefault()).format(Date())
        startActivity(Intent(this, DocImportActivity::class.java).putExtra(DocImportActivity.EXTRA_CACHE_FILE, f.name).putExtra(DocImportActivity.EXTRA_NAME, name))
        finish()
    }

    private fun title() = ShareText.title(summary, sharedText)
    private fun link() = ShareText.links(sharedText).firstOrNull()

    private fun saveNote() {
        val img = keepImage()
        val note = listOfNotNull(title(), link(), img?.let { "[image kept in Vex: $it]" }).joinToString(" ").take(500)
        app.store.addNote(note); app.store.save(); app.changed(); toast("Saved to notes."); finish()
    }

    private fun makeTodo() {
        val t = (title() + (link()?.let { " $it" } ?: "")).take(Planner.TEXT_MAX)
        if (app.planner.addTodo(t) == null) toast("To-do list is full.") else { app.changed(); toast("Added to to-dos.") }
        finish()
    }

    private fun remind() = askWhen("Remind you when?") { w ->
        val r = app.planner.addReminder(w.at, (title() + (link()?.let { " $it" } ?: "")).take(Planner.TEXT_MAX))
        Alarms.sync(this); app.changed()
        toast("Reminder set for ${TimeParse.describe(r.at, System.currentTimeMillis())}."); finish()
    }
}
