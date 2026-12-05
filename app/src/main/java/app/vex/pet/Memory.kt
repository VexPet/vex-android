package app.vex.pet

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A fact the user asked Vex to keep, or a short note Vex wrote after a chat. Lives only on the phone. */
data class Memory(
    val id: String,
    val text: String,
    val kind: String,          // "fact" or "summary"
    val at: Long,
    val tokens: List<String> = Retrieve.tokens(text),
    /** Imported document: file name, a per-import group id, the paragraph it came from and how many paragraphs it has. Null/0 for facts the user typed. */
    val src: String? = null,
    val doc: String? = null,
    val pos: Int = 0,
    val posOf: Int = 0,
) {
    val fromDoc: Boolean get() = doc != null
}

/** One imported document, as the memory store sees it. */
data class DocInfo(val id: String, val name: String, val facts: Int, val at: Long, val summary: String?)

/**
 * On-device long-term memory. Plain JSON, included in encrypted backups, never written to logs.
 * Retrieval is TF-IDF cosine over tokens — no network and no embeddings library.
 */
class MemoryStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val file get() = File(dir, "memory.json")
    private val items = mutableListOf<Memory>()
    /** Chat size (user+vex turns) already folded into a summary, so we don't write the same one twice. */
    private var summarizedUpTo = 0

    val size: Int get() = synchronized(this) { items.size }
    fun all(): List<Memory> = synchronized(this) { items.toList() }

    init { load() }

    @Synchronized fun load() {
        dir.mkdirs()
        items.clear(); summarizedUpTo = 0
        val o = try { if (file.exists()) JSONObject(file.readText()) else null } catch (_: Exception) { null } ?: return
        summarizedUpTo = o.optInt("summarizedUpTo", 0)
        val a = o.optJSONArray("items") ?: return
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { fromJson(it)?.let { m -> items += m } }
        trim()
    }

    @Synchronized fun save() {
        dir.mkdirs()
        val a = JSONArray().apply { items.forEach { put(toJson(it)) } }
        val tmp = File(dir, ".memory.json.tmp")
        tmp.writeText(JSONObject().put("summarizedUpTo", summarizedUpTo).put("items", a).toString())
        if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
    }

    /** Facts and notes the user (or a chat) made, not imported from a document. */
    fun personal(): List<Memory> = synchronized(this) { items.filter { !it.fromDoc } }

    /** Imported documents, newest first. */
    @Synchronized fun documents(): List<DocInfo> =
        items.filter { it.doc != null }.groupBy { it.doc!! }.map { (id, ms) ->
            DocInfo(id, ms.first().src ?: "document", ms.count { it.kind == "fact" }, ms.maxOf { it.at }, ms.firstOrNull { it.kind == KIND_DOC_SUMMARY }?.text)
        }.sortedByDescending { it.at }

    @Synchronized fun docFacts(docId: String): List<Memory> = items.filter { it.doc == docId && it.kind == "fact" }.sortedBy { it.pos }

    /** How many more imported-document memories fit before the document store is full. */
    @Synchronized fun docRoomLeft(): Int = (DOC_MAX - items.count { it.fromDoc }).coerceAtLeast(0)

    /** Texts of every stored memory, for de-duplicating an import against what Vex already knows. */
    @Synchronized fun texts(): List<String> = items.map { it.text }

    /**
     * Save facts from one imported document as a group (one save to disk). Skips anything that duplicates a stored
     * memory, never evicts the user's own facts, and stops at [DOC_MAX]. Returns how many facts were stored.
     */
    @Synchronized fun addImported(docName: String, facts: List<ImportedFact>, summary: String?, docId: String = newId()): ImportResult {
        val index = DupIndex(items.map { it.text })
        val name = docName.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").trim().take(80).ifBlank { "document" }
        val now = clock()
        var room = DOC_MAX - items.count { it.fromDoc }
        var saved = 0; var dup = 0; var full = 0
        if (!summary.isNullOrBlank() && room > 0) {
            items += Memory(newId(), summary.take(SUMMARY_MAX), KIND_DOC_SUMMARY, now, src = name, doc = docId)
            room--
        }
        for (f in facts) {
            if (room <= 0) { full++; continue }
            val t = f.text.take(TEXT_MAX)
            if (index.isDup(t)) { dup++; continue }
            index.add(t)
            items += Memory(newId(), t, "fact", now, src = name, doc = docId, pos = f.pos, posOf = f.posOf)
            room--; saved++
        }
        if (saved == 0 && items.none { it.doc == docId && it.kind == KIND_DOC_SUMMARY }) return ImportResult(docId, 0, dup, full)
        trim(); save()
        return ImportResult(docId, saved, dup, full)
    }

    /** Forget everything that came from one imported document (its facts and its summary). */
    @Synchronized fun removeDocument(docId: String): Int {
        val gone = items.filter { it.doc == docId }
        if (gone.isEmpty()) return 0
        items.removeAll(gone.toSet()); save(); return gone.size
    }

    /** Add a user-told fact. Returns null if the text is empty, too long, a link, or a duplicate. */
    @Synchronized fun addFact(raw: String): Memory? {
        val text = clean(raw) ?: return null
        if (items.any { it.text.equals(text, ignoreCase = true) }) return items.first { it.text.equals(text, ignoreCase = true) }
        val m = Memory(newId(), text, "fact", clock())
        items += m
        trim(); save()
        return m
    }

    @Synchronized fun edit(id: String, raw: String): Memory? {
        val text = clean(raw) ?: return null
        val i = items.indexOfFirst { it.id == id }; if (i < 0) return null
        val old = items[i]
        items[i] = old.copy(text = text, tokens = Retrieve.tokens(text), at = clock())
        save(); return items[i]
    }

    @Synchronized fun remove(id: String): Memory? {
        val i = items.indexOfFirst { it.id == id }; if (i < 0) return null
        val gone = items.removeAt(i); save(); return gone
    }

    /** Delete memories whose text contains [needle]. */
    @Synchronized fun removeMatching(needle: String): List<Memory> {
        val q = needle.trim(); if (q.isBlank()) return emptyList()
        val gone = items.filter { it.text.contains(q, ignoreCase = true) }
        if (gone.isEmpty()) return emptyList()
        items.removeAll(gone.toSet()); save(); return gone
    }

    /**
     * Ranked memories for [query]. Facts beat summaries at the same score.
     * Returns an empty list when nothing is relevant enough, so the brain isn't stuffed with noise.
     */
    @Synchronized fun relevant(query: String, limit: Int = 8): List<Memory> {
        if (items.isEmpty() || query.isBlank()) return emptyList()
        val qTok = Retrieve.tokens(query)
        if (qTok.isEmpty()) return emptyList()
        val idf = Retrieve.idf(items.map { it.tokens } + listOf(qTok))
        val qSet = qTok.toHashSet()
        return items.filter { m -> m.tokens.any { it in qSet } }
            .map { it to Retrieve.cosine(qTok, it.tokens, idf) * (if (it.kind == "fact" && !it.fromDoc) 1.15 else 1.0) }
            .filter { it.second >= 0.12 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /**
     * After a stretch of chat, write one short extractive note if the user said something worth keeping
     * and it isn't already stored. Offline and deterministic — never calls a network brain.
     */
    @Synchronized fun maybeSummarize(chat: List<ChatTurn>): Memory? {
        if (chat.size - summarizedUpTo < MIN_TURNS_FOR_SUMMARY) return null
        val fresh = chat.drop(summarizedUpTo)
        summarizedUpTo = chat.size
        val lines = fresh.filter { it.who == "me" }.map { it.text.trim() }
            .filter { it.length in 16..240 && !looksLikeCommand(it) && !it.endsWith("?") }
        if (lines.isEmpty()) { save(); return null }
        // Prefer the most specific (rarer tokens) user sentences, up to two.
        val idf = Retrieve.idf(lines.map { Retrieve.tokens(it) })
        val picked = lines.sortedByDescending { Retrieve.tokens(it).sumOf { t -> idf[t] ?: 0.0 } }.take(2)
        val text = if (picked.size == 1) picked[0].trimEnd('.') else picked.joinToString("; ") { it.trimEnd('.') }
        if (items.any { it.text.equals(text, ignoreCase = true) }) { save(); return null }
        val m = Memory(newId(), text.take(TEXT_MAX), "summary", clock())
        items += m
        trim(); save()
        return m
    }

    @Synchronized fun toBackup(): JSONObject = JSONObject()
        .put("summarizedUpTo", summarizedUpTo)
        .put("items", JSONArray().apply { items.forEach { put(toJson(it)) } })

    @Synchronized fun importBackup(o: JSONObject?): Int {
        if (o == null) return 0
        items.clear()
        summarizedUpTo = o.optInt("summarizedUpTo", 0)
        val a = o.optJSONArray("items")
        if (a != null) for (i in 0 until a.length()) a.optJSONObject(i)?.let { fromJson(it)?.let { m -> items += m } }
        trim(); save()
        return items.size
    }

    /** The user's own memories keep the old cap of [MAX]; imported documents have their own, separate cap, so one can never push out the other. */
    private fun trim() {
        while (items.count { !it.fromDoc } > MAX) items.removeAt(items.indexOfFirst { !it.fromDoc })
        while (items.count { it.fromDoc } > DOC_MAX) items.removeAt(items.indexOfFirst { it.fromDoc })
    }

    companion object {
        const val MAX = 400
        const val TEXT_MAX = 400
        /** Separate cap for facts and summaries that came from imported documents. */
        const val DOC_MAX = 6000
        const val SUMMARY_MAX = 600
        const val KIND_DOC_SUMMARY = "docsummary"
        const val MIN_TURNS_FOR_SUMMARY = 8
        private val COMMANDISH = Regex(
            """^(note|remember|forget|remind|todo|timer|feed|pet|play|sleep|wake|help|quiz|routine|prompt|open|call|text|backup|restore)\b""",
            RegexOption.IGNORE_CASE,
        )
        fun clean(raw: String): String? = Validator.text(raw.trim().trimEnd('.', '!', ' '), 4, TEXT_MAX)
        fun looksLikeCommand(s: String) = COMMANDISH.containsMatchIn(s.trim())
        private fun newId() = UUID.randomUUID().toString().take(12)
        private fun toJson(m: Memory) = JSONObject().put("id", m.id).put("text", m.text).put("kind", m.kind).put("at", m.at).apply {
            if (m.doc != null) put("doc", m.doc).put("src", m.src ?: "document").put("pos", m.pos).put("of", m.posOf)
        }
        private fun fromJson(o: JSONObject): Memory? {
            val text = o.optString("text"); if (text.isBlank()) return null
            val kind = o.optString("kind", "fact").ifBlank { "fact" }
            val doc = o.optString("doc", "").ifBlank { null }
            return Memory(
                o.optString("id").ifBlank { newId() }, text.take(if (kind == KIND_DOC_SUMMARY) SUMMARY_MAX else TEXT_MAX), kind, o.optLong("at"),
                src = if (doc != null) o.optString("src", "document").take(80) else null, doc = doc?.take(40),
                pos = if (doc != null) o.optInt("pos") else 0, posOf = if (doc != null) o.optInt("of") else 0,
            )
        }
    }
}

/** Tiny TF-IDF helper. Pure Kotlin, no allocations of note. */
object Retrieve {
    private val STOP = setOf(
        "the", "a", "an", "and", "or", "to", "of", "in", "on", "for", "that", "this", "it", "is", "are", "was", "be",
        "my", "i", "me", "you", "we", "us", "your", "our", "at", "as", "with", "from", "by", "if", "so", "but",
        "not", "do", "did", "does", "have", "has", "had", "just", "about", "into", "than", "then", "too", "very",
        "can", "will", "im", "ive", "dont", "its",
    )
    private val SPLIT = Regex("[^a-z0-9]+")

    fun isStop(t: String) = t in STOP

    fun tokens(s: String): List<String> =
        s.lowercase().split(SPLIT).filter { it.length >= 2 && it !in STOP }

    fun idf(docs: List<List<String>>): Map<String, Double> {
        val n = docs.size.coerceAtLeast(1).toDouble()
        val df = mutableMapOf<String, Int>()
        for (d in docs) for (t in d.distinct()) df[t] = (df[t] ?: 0) + 1
        return df.mapValues { (_, c) -> kotlin.math.ln(n / c) + 1.0 }
    }

    fun cosine(query: List<String>, doc: List<String>, idf: Map<String, Double>): Double {
        if (query.isEmpty() || doc.isEmpty()) return 0.0
        fun vec(toks: List<String>): Map<String, Double> {
            val tf = toks.groupingBy { it }.eachCount()
            return tf.mapValues { (t, c) -> c * (idf[t] ?: 0.0) }
        }
        val q = vec(query); val d = vec(doc)
        var dot = 0.0; var nq = 0.0; var nd = 0.0
        for ((t, v) in q) { nq += v * v; dot += v * (d[t] ?: 0.0) }
        for (v in d.values) nd += v * v
        val den = kotlin.math.sqrt(nq) * kotlin.math.sqrt(nd)
        return if (den == 0.0) 0.0 else dot / den
    }
}
