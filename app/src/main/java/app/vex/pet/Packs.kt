package app.vex.pet

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipInputStream

/**
 * Plugin packs: DATA ONLY. A pack is a .vexpack (zip: manifest.json + images/) or a plain .json manifest.
 * There is no code path from a pack to anything executable, to a permission, a link, a key or a network call:
 * every field is parsed into fixed data classes and checked with the same rules as IDEAS (Validator).
 * Authoring guide: PACKS.md.
 */
object PackLimits {
    const val FORMAT = "vex-pack"
    const val FORMAT_VERSION = 1
    const val MAX_FILE = 4 * 1024 * 1024
    const val MAX_UNZIPPED = 6 * 1024 * 1024
    const val MAX_ENTRIES = 64
    const val MAX_MANIFEST = 256 * 1024
    const val MAX_IMAGE = 256 * 1024
    const val MAX_IMAGE_PX = 512
    const val MAX_IMAGES = 48
    const val MAX_INSTALLED = 20
    const val NAME_MAX = 40
    const val DESC_MAX = 300
    const val PERSONAS = 5
    const val QUIZZES = 5
    const val QUESTIONS = 50
    const val Q_MAX = 200
    const val CHOICE_MAX = 80
    const val EXPLAIN_MAX = 160
    const val ROUTINES = 8
    const val ROUTINE_TODOS = 10
    const val ROUTINE_REMINDERS = 6
    const val PROMPTS = 8
    const val PROMPT_MAX = 500
    const val FRAMES = 12
    // totals across all enabled packs (on top of your own IDEAS items)
    const val TOTAL_RULES = 60
    const val TOTAL_CATCHES = 40
    const val TOTAL_SHORTCUTS = 30

    val LICENCES = setOf(
        "CC0-1.0", "CC-BY-4.0", "CC-BY-SA-4.0", "CC-BY-NC-4.0", "CC-BY-NC-SA-4.0", "MIT", "Apache-2.0", "BSD-2-Clause", "BSD-3-Clause",
        "GPL-3.0-only", "GPL-3.0-or-later", "LGPL-3.0-or-later", "MPL-2.0", "Unlicense",
    )
    val POSES = listOf("hover", "float", "eat", "pet", "play", "sleep", "hungry", "talk")
    val FONTS = mapOf(
        "mono" to "monospace", "sans" to "sans-serif", "serif" to "serif",
        "condensed" to "sans-serif-condensed", "casual" to "casual", "cursive" to "cursive",
    )
    val TOP_KEYS = setOf("format", "formatVersion", "id", "name", "version", "author", "licence", "license", "description",
        "premium", "productId", "permissions", "minAppVersion", "contents")
    val CONTENT_KEYS = setOf("skin", "personas", "rules", "catchphrases", "shortcuts", "quizzes", "routines", "prompts")
    private val BAD_EXT = Regex("""(?i)\.(dex|jar|apk|aab|so|class|kt|java|js|mjs|html?|svg|sh|bat|exe|py|wasm|lua|jsonc)$""")
    fun badExtension(name: String) = BAD_EXT.containsMatchIn(name)
}

class PackException(message: String) : Exception(message)

data class PackSkin(val primary: Int, val accent: Int, val dim: Int, val background: Int, val font: String, val sprites: Map<String, List<String>>)
data class PersonaPreset(val name: String, val persona: String, val greeting: String)
data class QuizQ(val q: String, val choices: List<String>, val answer: Int, val explain: String)
data class Quiz(val title: String, val questions: List<QuizQ>)
data class RoutineReminder(val hour: Int, val minute: Int, val text: String)
data class Routine(val title: String, val todos: List<String>, val reminders: List<RoutineReminder>)
data class PromptTemplate(val name: String, val template: String)

data class Pack(
    val id: String, val name: String, val version: String, val author: String, val licence: String, val description: String,
    val premium: Boolean, val productId: String?, val minAppVersion: Int,
    val skin: PackSkin?, val personas: List<PersonaPreset>, val rules: List<ReplyRule>, val catchphrases: List<String>,
    val shortcuts: List<Shortcut>, val quizzes: List<Quiz>, val routines: List<Routine>, val prompts: List<PromptTemplate>,
    val sha256: String, val zipped: Boolean, val images: Map<String, ByteArray> = emptyMap(),
) {
    fun contentsLine(): String = listOfNotNull(
        skin?.let { "skin" + if (it.sprites.isNotEmpty()) " + ${it.sprites.values.sumOf { l -> l.size }} sprite frames" else "" },
        personas.size.takeIf { it > 0 }?.let { "$it persona${s(it)}" },
        rules.size.takeIf { it > 0 }?.let { "$it reply rule${s(it)}" },
        catchphrases.size.takeIf { it > 0 }?.let { "$it catchphrase${s(it)}" },
        shortcuts.size.takeIf { it > 0 }?.let { "$it shortcut${s(it)}" },
        quizzes.size.takeIf { it > 0 }?.let { "$it quiz${if (it == 1) "" else "zes"} (${quizzes.sumOf { q -> q.questions.size }} questions)" },
        routines.size.takeIf { it > 0 }?.let { "$it routine${s(it)}" },
        prompts.size.takeIf { it > 0 }?.let { "$it prompt template${s(it)}" },
    ).joinToString(", ").ifBlank { "nothing" }
    fun shortHash() = sha256.take(16).chunked(4).joinToString(" ")
    private fun s(n: Int) = if (n == 1) "" else "s"
}

/** Reads and validates a pack. Every failure is a PackException with a plain-English reason. */
object PackReader {
    private val ID = Regex("^[a-z0-9]+(?:[._-][a-z0-9]+)*$")
    private val VERSION = Regex("""^\d{1,3}(?:\.\d{1,3}){0,2}$""")
    private val HANDLE = Regex("^@?[A-Za-z0-9_.-]{2,32}$")
    private val COLOR = Regex("^#[0-9A-Fa-f]{6}$")
    private val IMAGE_PATH = Regex("^images/[a-z0-9_-]{1,40}\\.(png|webp)$")
    private val HHMM = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)$")

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun read(bytes: ByteArray, appVersion: Int = Int.MAX_VALUE): Pack {
        if (bytes.isEmpty()) throw PackException("That file is empty.")
        if (bytes.size > PackLimits.MAX_FILE) throw PackException("Packs can be at most ${PackLimits.MAX_FILE / 1024 / 1024} MB.")
        val hash = sha256(bytes)
        val zipped = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        val (manifestText, images) = if (zipped) unzip(bytes) else {
            val t = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF").trim()
            if (!t.startsWith("{")) throw PackException("That isn't a Vex pack (expected a .vexpack zip or a .json pack).")
            if (bytes.size > PackLimits.MAX_MANIFEST) throw PackException("The pack manifest is too big.")
            t to emptyMap()
        }
        val o = runCatching { JSONObject(manifestText) }.getOrElse { throw PackException("The pack's manifest isn't valid JSON.") }
        return parse(o, images, hash, zipped, appVersion)
    }

    private fun unzip(bytes: ByteArray): Pair<String, Map<String, ByteArray>> {
        var manifest: String? = null
        val images = LinkedHashMap<String, ByteArray>()
        var total = 0L; var entries = 0
        val seen = HashSet<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
            while (true) {
                val e = try { zin.nextEntry } catch (_: Exception) { throw PackException("The pack zip is damaged.") } ?: break
                val name = e.name
                if (++entries > PackLimits.MAX_ENTRIES) throw PackException("The pack has too many files.")
                if (name.contains("..") || name.startsWith("/") || name.contains('\\') || name.contains(':'))
                    throw PackException("The pack has an unsafe file path: $name")
                if (!seen.add(name)) throw PackException("The pack lists $name twice.")
                if (e.isDirectory) { if (name != "images/") throw PackException("Unexpected folder in the pack: $name"); continue }
                if (PackLimits.badExtension(name)) throw PackException("Packs can't contain code or web files ($name). Only manifest.json, images/*.png|webp, README.md and LICENSE.")
                val cap = when {
                    name == "manifest.json" -> PackLimits.MAX_MANIFEST
                    IMAGE_PATH.matches(name) -> PackLimits.MAX_IMAGE
                    name in setOf("README.md", "LICENSE", "LICENSE.txt") -> 64 * 1024
                    else -> throw PackException("Packs may only contain manifest.json, images/*.png|webp, README.md and LICENSE (found $name).")
                }
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = zin.read(chunk); if (n < 0) break
                    total += n
                    if (buf.size() + n > cap) throw PackException("$name is too big.")
                    if (total > PackLimits.MAX_UNZIPPED) throw PackException("The pack unpacks to more than ${PackLimits.MAX_UNZIPPED / 1024 / 1024} MB.")
                    buf.write(chunk, 0, n)
                }
                when {
                    name == "manifest.json" -> manifest = buf.toString(Charsets.UTF_8.name())
                    IMAGE_PATH.matches(name) -> {
                        if (images.size >= PackLimits.MAX_IMAGES) throw PackException("The pack has more than ${PackLimits.MAX_IMAGES} images.")
                        val data = buf.toByteArray()
                        val dim = ImageSniff.dimensions(data, name.endsWith(".png"))
                            ?: throw PackException("$name isn't a real ${if (name.endsWith(".png")) "PNG" else "WebP"} image.")
                        if (dim.first !in 1..PackLimits.MAX_IMAGE_PX || dim.second !in 1..PackLimits.MAX_IMAGE_PX)
                            throw PackException("$name is ${dim.first}×${dim.second}; images can be at most ${PackLimits.MAX_IMAGE_PX}×${PackLimits.MAX_IMAGE_PX}.")
                        images[name] = data
                    }
                }
            }
        }
        return (manifest ?: throw PackException("The pack has no manifest.json.")) to images
    }

    private fun parse(o: JSONObject, images: Map<String, ByteArray>, hash: String, zipped: Boolean, appVersion: Int): Pack {
        o.keys().forEach { k -> if (k !in PackLimits.TOP_KEYS) throw PackException("Unknown field \"$k\" in the manifest. Packs are data only.") }
        if (o.optString("format") != PackLimits.FORMAT) throw PackException("Not a Vex pack (format must be \"${PackLimits.FORMAT}\").")
        val fv = o.optInt("formatVersion", 1)
        if (fv < 1 || fv > PackLimits.FORMAT_VERSION) throw PackException("This pack needs a newer Vex (pack format $fv).")
        val minApp = o.optInt("minAppVersion", 0)
        if (minApp > appVersion) throw PackException("This pack needs a newer version of Vex.")
        // No permissions, ever: the field may be absent or an empty list.
        if (o.has("permissions")) {
            val p = o.opt("permissions")
            if (p !is JSONArray || p.length() > 0) throw PackException("Packs can't ask for permissions. This one does, so it was refused.")
        }
        val id = o.optString("id").trim().lowercase()
        if (id.length !in 3..64 || !ID.matches(id)) throw PackException("The pack id must be 3-64 characters of a-z, 0-9, dots, dashes or underscores.")
        val name = Validator.text(o.optString("name"), 2, PackLimits.NAME_MAX) ?: throw PackException("The pack needs a name (2-${PackLimits.NAME_MAX} characters, no links).")
        val version = o.optString("version").trim().takeIf { VERSION.matches(it) } ?: throw PackException("The version must look like 1.0 or 1.2.3.")
        val authorRaw = o.optString("author").trim()
        if (!HANDLE.matches(authorRaw)) throw PackException("The author must be a handle like @reefmaker (2-32 letters, numbers, _ . -).")
        val author = "@" + authorRaw.removePrefix("@")
        val licence = (o.optString("licence").ifBlank { o.optString("license") }).trim()
        if (licence !in PackLimits.LICENCES && !Regex("^LicenseRef-[A-Za-z0-9.-]{1,40}$").matches(licence))
            throw PackException("Unknown licence \"$licence\". Use an SPDX id like CC-BY-4.0, CC0-1.0 or MIT (or LicenseRef-… for paid packs).")
        val description = o.optString("description", "").let { if (it.isBlank()) "" else Validator.text(it, 1, PackLimits.DESC_MAX) ?: throw PackException("The description is too long or contains a link.") }
        val premium = o.optBoolean("premium", false)
        val productId = o.optString("productId", "").trim().ifBlank { null }
        if (premium && productId == null) throw PackException("A premium pack needs a productId (like pack_neon_reef).")
        if (productId != null && !Products.PACK_ID.matches(productId)) throw PackException("productId must look like pack_neon_reef (a-z, 0-9, _).")

        val c = o.optJSONObject("contents") ?: throw PackException("The pack has no contents.")
        c.keys().forEach { k -> if (k !in PackLimits.CONTENT_KEYS) throw PackException("Unknown pack section \"$k\".") }

        val skin = c.optJSONObject("skin")?.let { skin(it, images) }
        val personas = list(c, "personas", PackLimits.PERSONAS) { p ->
            val n = Validator.text(p.optString("name"), 2, 24) ?: bad("Each persona needs a short name.")
            val per = Validator.persona(p.optString("persona")) ?: bad("Persona \"$n\" isn't allowed (10-${Limits.PERSONA_MAX} chars, no links, no settings/keys/permissions talk).")
            val g = p.optString("greeting", "").let { if (it.isBlank()) "" else Validator.text(it, 1, Limits.GREETING_MAX) ?: bad("Persona \"$n\" has a greeting that's too long or has a link.") }
            PersonaPreset(n, per, g)
        }
        val rules = list(c, "rules", Limits.RULE_COUNT) { r ->
            val t = Validator.text(r.optString("trigger"), Limits.TRIGGER_MIN, Limits.TRIGGER_MAX) ?: bad("A reply rule trigger must be ${Limits.TRIGGER_MIN}-${Limits.TRIGGER_MAX} characters, no links.")
            val rep = Validator.text(r.optString("reply"), 1, Limits.REPLY_MAX) ?: bad("The reply to \"$t\" must be 1-${Limits.REPLY_MAX} characters, no links.")
            ReplyRule(t, rep)
        }.distinctBy { it.trigger.lowercase() }
        val catches = (c.optJSONArray("catchphrases")?.let { a ->
            if (a.length() > Limits.CATCH_COUNT) bad("At most ${Limits.CATCH_COUNT} catchphrases.")
            (0 until a.length()).map { Validator.text(a.optString(it), 1, Limits.CATCH_MAX) ?: bad("A catchphrase is too long or has a link.") }
        } ?: emptyList()).distinctBy { it.lowercase() }
        val shortcuts = list(c, "shortcuts", Limits.SHORTCUT_COUNT) { s ->
            val p = Validator.phrase(s.optString("phrase")) ?: bad("Shortcut phrase \"${s.optString("phrase").take(30)}\" is too long, has a link, or clashes with a built-in command.")
            val cs = s.optJSONArray("commands")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
            val ok = Validator.commands(cs) ?: bad("Shortcut \"$p\" uses a command packs can't run. Allowed: ${Validator.SHORTCUT_HELP}. Never calls, texts or settings changes.")
            Shortcut(p, ok)
        }.distinctBy { it.phrase.lowercase() }
        val quizzes = list(c, "quizzes", PackLimits.QUIZZES) { q ->
            val title = Validator.text(q.optString("title"), 2, PackLimits.NAME_MAX) ?: bad("Each quiz needs a title.")
            val qs = q.optJSONArray("questions") ?: bad("Quiz \"$title\" has no questions.")
            if (qs.length() !in 1..PackLimits.QUESTIONS) bad("Quiz \"$title\" needs 1-${PackLimits.QUESTIONS} questions.")
            Quiz(title, (0 until qs.length()).map { i ->
                val x = qs.optJSONObject(i) ?: bad("Question ${i + 1} in \"$title\" is malformed.")
                val text = Validator.text(x.optString("q"), 3, PackLimits.Q_MAX) ?: bad("Question ${i + 1} in \"$title\" is too long or has a link.")
                val ch = x.optJSONArray("choices") ?: bad("Question ${i + 1} in \"$title\" has no choices.")
                if (ch.length() !in 2..4) bad("Question ${i + 1} in \"$title\" needs 2-4 choices.")
                val choices = (0 until ch.length()).map { Validator.text(ch.optString(it), 1, PackLimits.CHOICE_MAX) ?: bad("A choice in question ${i + 1} of \"$title\" is too long or has a link.") }
                val ans = x.optInt("answer", -1)
                if (ans !in choices.indices) bad("Question ${i + 1} in \"$title\" has no valid answer index (0-${choices.size - 1}).")
                val ex = x.optString("explain", "").let { if (it.isBlank()) "" else Validator.text(it, 1, PackLimits.EXPLAIN_MAX) ?: bad("An explanation in \"$title\" is too long or has a link.") }
                QuizQ(text, choices, ans, ex)
            })
        }
        val routines = list(c, "routines", PackLimits.ROUTINES) { r ->
            val title = Validator.text(r.optString("title"), 2, PackLimits.NAME_MAX) ?: bad("Each routine needs a title.")
            val todos = r.optJSONArray("todos")?.let { a ->
                if (a.length() > PackLimits.ROUTINE_TODOS) bad("Routine \"$title\" has more than ${PackLimits.ROUTINE_TODOS} to-dos.")
                (0 until a.length()).map { Validator.text(a.optString(it), 1, Limits.NOTE_CMD_MAX) ?: bad("A to-do in \"$title\" is too long or has a link.") }
            } ?: emptyList()
            val rems = r.optJSONArray("reminders")?.let { a ->
                if (a.length() > PackLimits.ROUTINE_REMINDERS) bad("Routine \"$title\" has more than ${PackLimits.ROUTINE_REMINDERS} reminders.")
                (0 until a.length()).map { i ->
                    val x = a.optJSONObject(i) ?: bad("A reminder in \"$title\" is malformed.")
                    val m = HHMM.matchEntire(x.optString("at").trim()) ?: bad("Reminder times in \"$title\" must be HH:MM (24-hour).")
                    val t = Validator.text(x.optString("text"), 1, Limits.NOTE_CMD_MAX) ?: bad("A reminder text in \"$title\" is too long or has a link.")
                    RoutineReminder(m.groupValues[1].toInt(), m.groupValues[2].toInt(), t)
                }
            } ?: emptyList()
            if (todos.isEmpty() && rems.isEmpty()) bad("Routine \"$title\" is empty.")
            Routine(title, todos, rems)
        }
        val prompts = list(c, "prompts", PackLimits.PROMPTS) { p ->
            val n = Validator.text(p.optString("name"), 2, 24)?.takeIf { Regex("^[\\p{L}\\p{N} '-]+$").matches(it) } ?: bad("Each prompt needs a short plain name.")
            val t = Validator.persona(p.optString("template"))?.takeIf { it.length <= PackLimits.PROMPT_MAX && it.contains("{input}") }
                ?: bad("Prompt \"$n\" must be 10-${PackLimits.PROMPT_MAX} characters, contain {input}, and have no links or settings/keys talk.")
            PromptTemplate(n, t)
        }
        if (skin == null && personas.isEmpty() && rules.isEmpty() && catches.isEmpty() && shortcuts.isEmpty() && quizzes.isEmpty() && routines.isEmpty() && prompts.isEmpty())
            throw PackException("The pack doesn't contain anything.")
        val used = skin?.sprites?.values?.flatten()?.toSet() ?: emptySet()
        return Pack(id, name, version, author, licence, description, premium, productId, minApp, skin, personas, rules, catches, shortcuts,
            quizzes, routines, prompts, hash, zipped, images.filterKeys { it in used })
    }

    private fun skin(o: JSONObject, images: Map<String, ByteArray>): PackSkin {
        o.keys().forEach { k -> if (k !in setOf("colors", "colours", "font", "sprites")) bad("Unknown skin field \"$k\".") }
        val col = o.optJSONObject("colors") ?: o.optJSONObject("colours") ?: JSONObject()
        fun color(k: String, def: Int): Int {
            val s = col.optString(k, "").trim()
            if (s.isEmpty()) return def
            if (!COLOR.matches(s)) bad("Skin colour \"$k\" must be #RRGGBB.")
            return (0xFF shl 24) or s.substring(1).toInt(16)
        }
        val primary = color("primary", Skin.DEFAULT_PRIMARY); val bg = color("background", Skin.DEFAULT_BG)
        val accent = color("accent", primary); val dim = color("dim", Skin.DEFAULT_DIM)
        if (Skin.contrast(primary, bg) < 3.0 || Skin.contrast(accent, bg) < 3.0) bad("Skin text colours need more contrast against the background (at least 3:1) so Vex stays readable.")
        val font = o.optString("font", "mono").trim().lowercase()
        if (font !in PackLimits.FONTS) bad("Skin font must be one of ${PackLimits.FONTS.keys.joinToString()}.")
        val sprites = LinkedHashMap<String, List<String>>()
        o.optJSONObject("sprites")?.let { sp ->
            sp.keys().forEach { pose ->
                if (pose !in PackLimits.POSES) bad("Unknown sprite pose \"$pose\". Use ${PackLimits.POSES.joinToString()}.")
                val a = sp.optJSONArray(pose) ?: bad("Sprite pose \"$pose\" must list image files.")
                if (a.length() !in 1..PackLimits.FRAMES) bad("Sprite pose \"$pose\" needs 1-${PackLimits.FRAMES} frames.")
                sprites[pose] = (0 until a.length()).map { i ->
                    val p = a.optString(i)
                    if (!IMAGE_PATH.matches(p)) bad("Sprite frame \"$p\" must be images/<name>.png or .webp.")
                    if (p !in images) bad("Sprite frame $p is missing from the pack.")
                    p
                }
            }
            if (sprites.isNotEmpty() && "hover" !in sprites) bad("A skin with sprites needs at least the \"hover\" pose.")
        }
        return PackSkin(primary, accent, dim, bg, font, sprites)
    }

    private fun <T> list(c: JSONObject, key: String, max: Int, f: (JSONObject) -> T): List<T> {
        val a = c.optJSONArray(key) ?: return emptyList()
        if (a.length() > max) bad("At most $max $key per pack.")
        return (0 until a.length()).map { i -> f(a.optJSONObject(i) ?: bad("Item ${i + 1} in $key is malformed.")) }
    }

    private fun bad(msg: String): Nothing = throw PackException(msg)
}

/** Reads width/height from PNG/WebP headers without decoding (also proves the file really is that format). */
object ImageSniff {
    fun dimensions(b: ByteArray, png: Boolean): Pair<Int, Int>? = try { if (png) png(b) else webp(b) } catch (_: Exception) { null }

    private fun png(b: ByteArray): Pair<Int, Int>? {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (b.size < 24 || !b.copyOfRange(0, 8).contentEquals(sig)) return null
        if (String(b, 12, 4, Charsets.US_ASCII) != "IHDR") return null
        return be(b, 16) to be(b, 20)
    }

    private fun webp(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 30 || String(b, 0, 4, Charsets.US_ASCII) != "RIFF" || String(b, 8, 4, Charsets.US_ASCII) != "WEBP") return null
        return when (String(b, 12, 4, Charsets.US_ASCII)) {
            "VP8 " -> {
                if ((b[23].toInt() and 0xFF) != 0x9D || (b[24].toInt() and 0xFF) != 0x01 || (b[25].toInt() and 0xFF) != 0x2A) return null
                (le16(b, 26) and 0x3FFF) to (le16(b, 28) and 0x3FFF)
            }
            "VP8L" -> {
                if ((b[20].toInt() and 0xFF) != 0x2F) return null
                val bits = (b[21].toInt() and 0xFF) or ((b[22].toInt() and 0xFF) shl 8) or ((b[23].toInt() and 0xFF) shl 16) or ((b[24].toInt() and 0xFF) shl 24)
                ((bits and 0x3FFF) + 1) to (((bits shr 14) and 0x3FFF) + 1)
            }
            "VP8X" -> (le24(b, 24) + 1) to (le24(b, 27) + 1)
            else -> null
        }
    }
    private fun be(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
    private fun le16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun le24(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or ((b[i + 2].toInt() and 0xFF) shl 16)
}

/** Active look. Defaults are Vex's green-on-black. Colours only; fonts are system families (packs can't ship font files). */
object Skin {
    val DEFAULT_PRIMARY = (0xFF shl 24) or 0x33FF66
    val DEFAULT_ACCENT = (0xFF shl 24) or 0xB6FF3D
    val DEFAULT_DIM = (0xFF shl 24) or 0x1E7A3A
    val DEFAULT_BG = (0xFF shl 24) or 0x000000
    @Volatile var primary = DEFAULT_PRIMARY; private set
    @Volatile var accent = DEFAULT_ACCENT; private set
    @Volatile var dim = DEFAULT_DIM; private set
    @Volatile var background = DEFAULT_BG; private set
    @Volatile var family = "monospace"; private set
    @Volatile var packId: String? = null; private set
    /** Bumped on every change so screens know to rebuild. */
    @Volatile var generation = 0; private set

    fun apply(s: PackSkin?, id: String?) {
        val np = s?.primary ?: DEFAULT_PRIMARY; val na = s?.accent ?: DEFAULT_ACCENT; val nd = s?.dim ?: DEFAULT_DIM
        val nb = s?.background ?: DEFAULT_BG; val nf = PackLimits.FONTS[s?.font ?: "mono"] ?: "monospace"
        if (np == primary && na == accent && nd == dim && nb == background && nf == family && id == packId) return
        primary = np; accent = na; dim = nd; background = nb; family = nf; packId = id; generation++
    }

    fun typeface(bold: Boolean = false): android.graphics.Typeface =
        android.graphics.Typeface.create(family, if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)

    private fun lum(c: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((c shr 16) and 0xFF) + 0.7152 * ch((c shr 8) and 0xFF) + 0.0722 * ch(c and 0xFF)
    }
    /** WCAG contrast ratio, 1..21. */
    fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }
}

/** Installed packs, kept as their original files (re-validated on every load and restore). */
class PackManager(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val appVersion: Int = Int.MAX_VALUE,
) {
    data class Installed(val pack: Pack, var enabled: Boolean, val installedAt: Long, val source: String)

    /** Decides whether a premium pack's content may be used (set by the app from the Monetiser). */
    var unlocked: (Pack) -> Boolean = { true }
    val installed = mutableListOf<Installed>()
    var skinPack: String? = null; private set
    /** Bundled sample ids already offered (so a pack the user removed is not put back on the next launch). */
    private val seededBundled = mutableSetOf<String>()
    private val packDir get() = File(dir, "packs")
    private val regFile get() = File(dir, "packs.json")

    init { load() }

    @Synchronized fun load() {
        installed.clear(); skinPack = null; seededBundled.clear()
        val reg = runCatching { JSONObject(regFile.readText()) }.getOrNull() ?: return
        reg.optJSONArray("items")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { e ->
                val f = File(packDir, safeName(e.optString("id")))
                val pack = runCatching { PackReader.read(f.readBytes(), appVersion) }.getOrNull() ?: return@let
                if (installed.none { it.pack.id == pack.id }) installed += Installed(strip(pack), e.optBoolean("enabled", true), e.optLong("at"), e.optString("source", "file"))
            }
        }
        skinPack = reg.optString("skin", "").ifBlank { null }?.takeIf { id -> installed.any { it.pack.id == id && it.pack.skin != null } }
        reg.optJSONArray("seededBundled")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { seededBundled += it } }
    }

    @Synchronized fun save() {
        dir.mkdirs()
        val o = JSONObject().put("skin", skinPack ?: "")
            .put("items", JSONArray().apply { installed.forEach { put(JSONObject().put("id", it.pack.id).put("enabled", it.enabled).put("at", it.installedAt).put("source", it.source)) } })
            .put("seededBundled", JSONArray().apply { seededBundled.sorted().forEach { put(it) } })
        val tmp = File(dir, ".packs.json.tmp"); tmp.writeText(o.toString())
        if (!tmp.renameTo(regFile)) { regFile.writeText(o.toString()); tmp.delete() }
    }

    fun preview(bytes: ByteArray): Pack = PackReader.read(bytes, appVersion)

    /**
     * Install bundled sample packs the user has not been offered yet. Safe on every launch.
     * Already-installed packs are just marked seeded. Packs the user later removes stay gone.
     * Does not change the active skin if none was selected (the default squid stays).
     */
    @Synchronized fun seedBundled(files: List<ByteArray>): Int {
        val skinWas = skinPack
        var added = 0
        for (bytes in files) {
            val p = runCatching { preview(bytes) }.getOrNull() ?: continue
            if (p.id in seededBundled) continue
            if (get(p.id) != null) { seededBundled += p.id; continue }
            if (install(bytes, "sample").isSuccess) { seededBundled += p.id; added++ }
        }
        if (skinWas == null && skinPack != null) skinPack = null
        save()
        return added
    }

    /** Install (or update in place, keeping on/off). The bytes are validated again here. */
    @Synchronized fun install(bytes: ByteArray, source: String = "file"): Result<Pack> = runCatching {
        val pack = PackReader.read(bytes, appVersion)
        val old = installed.indexOfFirst { it.pack.id == pack.id }
        if (old < 0 && installed.size >= PackLimits.MAX_INSTALLED) throw PackException("You already have ${PackLimits.MAX_INSTALLED} packs. Remove one first.")
        packDir.mkdirs()
        File(packDir, safeName(pack.id)).writeBytes(bytes)
        val entry = Installed(strip(pack), if (old >= 0) installed[old].enabled else true, clock(), source)
        if (old >= 0) installed[old] = entry else installed += entry
        if (pack.skin != null && skinPack == null && entry.enabled) skinPack = pack.id
        if (pack.skin == null && skinPack == pack.id) skinPack = null
        save()
        pack
    }

    @Synchronized fun remove(id: String): Boolean {
        val ok = installed.removeAll { it.pack.id == id }
        if (ok) { File(packDir, safeName(id)).delete(); if (skinPack == id) skinPack = null; save() }
        return ok
    }

    @Synchronized fun setEnabled(id: String, on: Boolean) {
        installed.firstOrNull { it.pack.id == id }?.let { it.enabled = on; if (!on && skinPack == id) skinPack = null; save() }
    }

    @Synchronized fun useSkin(id: String?) {
        skinPack = id?.takeIf { x -> installed.any { it.pack.id == x && it.pack.skin != null } }
        skinPack?.let { setEnabled(it, true) }
        save()
    }

    fun get(id: String) = installed.firstOrNull { it.pack.id == id }
    fun isUnlocked(p: Pack) = !p.premium || unlocked(p)
    fun active(): List<Pack> = installed.filter { it.enabled && isUnlocked(it.pack) }.map { it.pack }

    /** Your own IDEAS edits always win; pack items fill in after them. */
    fun merge(b: Behavior): Behavior {
        val act = active(); if (act.isEmpty()) return b
        val rules = b.rules.toMutableList()
        act.flatMap { it.rules }.forEach { r -> if (rules.none { it.trigger.equals(r.trigger, true) } && rules.size < b.rules.size + PackLimits.TOTAL_RULES) rules += r }
        val catches = (b.catchphrases + act.flatMap { it.catchphrases }).distinctBy { it.lowercase() }.take(b.catchphrases.size + PackLimits.TOTAL_CATCHES)
        val shorts = b.shortcuts.toMutableList()
        act.flatMap { it.shortcuts }.forEach { s -> if (shorts.none { it.phrase.equals(s.phrase, true) } && shorts.size < b.shortcuts.size + PackLimits.TOTAL_SHORTCUTS) shorts += s }
        return b.copy(rules = rules, catchphrases = catches, shortcuts = shorts)
    }

    fun quizzes() = active().flatMap { p -> p.quizzes.map { p to it } }
    fun routines() = active().flatMap { p -> p.routines.map { p to it } }
    fun prompts() = active().flatMap { p -> p.prompts.map { p to it } }
    fun personas() = active().flatMap { p -> p.personas.map { p to it } }

    fun activeSkin(): Pack? = skinPack?.let { id -> active().firstOrNull { it.id == id && it.skin != null } }

    /** Sprite images of the active skin, read from the stored pack file on demand. */
    fun skinImages(): Map<String, ByteArray> {
        val p = activeSkin() ?: return emptyMap()
        return runCatching { PackReader.read(File(packDir, safeName(p.id)).readBytes(), appVersion).images }.getOrDefault(emptyMap())
    }

    /** Backups carry the original pack files, so a restore re-validates them exactly like a fresh import. */
    @Synchronized fun toBackup(): JSONObject = JSONObject().put("skin", skinPack ?: "").put("items", JSONArray().apply {
        installed.forEach { e ->
            val f = File(packDir, safeName(e.pack.id))
            if (f.exists()) put(JSONObject().put("enabled", e.enabled).put("source", e.source).put("at", e.installedAt).put("data", Base64.getEncoder().encodeToString(f.readBytes())))
        }
    })

    @Synchronized fun importBackup(o: JSONObject?): Int {
        if (o == null) return 0
        var n = 0
        o.optJSONArray("items")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { e ->
                val bytes = runCatching { Base64.getDecoder().decode(e.optString("data")) }.getOrNull() ?: return@let
                install(bytes, e.optString("source", "backup")).onSuccess { p -> setEnabled(p.id, e.optBoolean("enabled", true)); n++ }
            }
        }
        useSkin(o.optString("skin", "").ifBlank { null })
        return n
    }

    private fun strip(p: Pack) = p.copy(images = emptyMap())
    private fun safeName(id: String) = id.replace(Regex("[^a-z0-9._-]"), "_") + ".pack"
}

/** One running quiz (kept in memory only). */
class QuizSession(val title: String, val questions: List<QuizQ>) {
    var index = 0; private set
    var score = 0; private set
    val done get() = index >= questions.size
    fun current(): QuizQ? = questions.getOrNull(index)

    fun ask(): String {
        val q = current() ?: return ""
        val letters = "ABCD"
        return "Q${index + 1}/${questions.size}: ${q.q}\n" + q.choices.mapIndexed { i, c -> "${letters[i]}) $c" }.joinToString("   ") +
            "\n(answer ${letters[0]}-${letters[q.choices.size - 1]}, or say skip / stop quiz)"
    }

    /** Returns feedback for the answer and moves on. [choice] is 0-based, or -1 to skip. */
    fun answer(choice: Int): String {
        val q = current() ?: return ""
        index++
        val right = "${"ABCD"[q.answer]}) ${q.choices[q.answer]}"
        return when {
            choice < 0 -> "Skipped. It was $right."
            choice == q.answer -> { score++; "Correct!" + if (q.explain.isNotBlank()) " ${q.explain}" else "" }
            else -> "Nope, it was $right." + if (q.explain.isNotBlank()) " ${q.explain}" else ""
        }
    }

    fun summary() = "Quiz over: $score/${questions.size} on $title." + when {
        score == questions.size -> " Flawless. I'm almost impressed."
        score * 2 >= questions.size -> " Not bad, warm-blood."
        else -> " We'll call that a warm-up."
    }

    companion object {
        private val ANSWER = Regex("""^\s*(?:it'?s\s+|answer\s+)?([a-dA-D1-4])\s*[.)!]?\s*$""")
        fun parseAnswer(text: String, n: Int): Int? {
            val m = ANSWER.matchEntire(text) ?: return null
            val ch = m.groupValues[1].lowercase()[0]
            val i = if (ch in '1'..'4') ch - '1' else ch - 'a'
            return if (i in 0 until n) i else null
        }
    }
}
