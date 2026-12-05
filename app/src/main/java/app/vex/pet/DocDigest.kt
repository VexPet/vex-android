package app.vex.pet

import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PushbackInputStream
import java.nio.charset.Charset
import java.util.PriorityQueue

/*
 * Offline document digestion for the memory store. Pure Kotlin (no Android classes) so it runs in unit tests.
 *
 * Pipeline:  copy (size-capped)  ->  pass 1: stream paragraphs, count word frequencies
 *            ->  pass 2: stream again, split sentences, score each (TF-IDF + dates + numbers + names + cue words),
 *                keep only a bounded set of the best  ->  de-duplicate  ->  facts + a short extractive summary.
 * Memory use stays small however large the file is: only the word-frequency table and a few hundred candidate
 * sentences are ever held, never the document.
 */

object DocLimits {
    /** Largest file Vex will take in one import: 8 MiB (roughly 8 million characters of plain text). */
    const val MAX_BYTES = 8L * 1024 * 1024
    const val MAX_FACTS_PER_DOC = 300
    const val MIN_FACTS = 6
    /** Read the file this many characters at a time. */
    const val CHUNK_CHARS = 32 * 1024
    /** A paragraph longer than this is split (so a file with no blank lines can't become one giant unit). */
    const val PARA_MAX = 6000
    const val SENT_MIN = 30
    const val SENT_MAX = 360
    /** Word-frequency table cap, so a file of random junk can't grow it without bound. */
    const val MAX_VOCAB = 400_000
    /** Optional online (Gemini) pass: at most this many chunks of at most this many characters leave the phone. */
    const val DEEP_MAX_CHUNKS = 12
    const val DEEP_CHUNK_CHARS = 6000
    const val DEEP_PER_CHUNK = 8

    fun mb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
    fun limitText(): String = "${MAX_BYTES / 1048576} MB"
}

/** A problem the user can fix, with a message safe to show as-is. */
class DocException(val userMessage: String) : Exception(userMessage)

/** The user pressed cancel. */
class DocCancelled : RuntimeException("cancelled")

data class ImportedFact(val text: String, val pos: Int, val posOf: Int)
data class ImportResult(val docId: String, val saved: Int, val duplicates: Int, val noRoom: Int)

data class DigestFact(val text: String, val pos: Int, val section: String?, val score: Double, val online: Boolean = false)

data class Digest(
    val name: String,
    val bytes: Long,
    val chars: Long,
    val paragraphs: Int,
    val facts: List<DigestFact>,
    val summary: String,
    val duplicatesSkipped: Int,
    val deepNote: String? = null,
)

/** Finds near-duplicates by word overlap (Jaccard) using an inverted index, so it stays quick against thousands of memories. */
class DupIndex(texts: Collection<String> = emptyList()) {
    private val exact = HashSet<String>()
    private val sets = ArrayList<Set<String>>()
    private val inv = HashMap<String, MutableList<Int>>()

    init { texts.forEach { add(it) } }

    private fun key(t: String) = buildString { for (c in t) if (c.isLetterOrDigit()) append(c.lowercaseChar()) }

    fun isDup(text: String): Boolean {
        if (key(text) in exact) return true
        val toks = Retrieve.tokens(text).toHashSet()
        if (toks.size < 3) return false
        val counts = HashMap<Int, Int>()
        for (t in toks) {
            val l = inv[t] ?: continue
            if (l.size > 500) continue // too common to tell anything
            for (i in l) counts[i] = (counts[i] ?: 0) + 1
        }
        val need = maxOf(2, (toks.size * 0.4).toInt())
        for ((i, c) in counts) {
            if (c < need) continue
            val other = sets[i]
            val inter = toks.count { it in other }
            val union = toks.size + other.size - inter
            if (union > 0 && inter.toDouble() / union >= 0.75) return true
        }
        return false
    }

    fun add(text: String) {
        exact += key(text)
        val toks = Retrieve.tokens(text).toHashSet()
        val id = sets.size
        sets += toks
        for (t in toks) inv.getOrPut(t) { ArrayList(4) } += id
    }
}

object DocText {
    private val CONTROL = Regex("""[\p{Cc}\p{Cf}]""")
    private val WS = Regex("\\s+")
    private val URLISH = Regex("""(?i)\S*(https?:|www\.|://|@\S+\.\S+)\S*|\b\S+\.(com|net|org|io|app|co|gov|edu)(/\S*)?\b""")
    private val MARKUP = Regex("""(\*\*|__|`|~~|^#+\s*|^>\s*|^[-*•+]\s+|^\d{1,3}[.)]\s+)""")
    private val BOILER = Regex("""(?i)(all rights reserved|table of contents|page \d+ of \d+|^page \d+$|copyright ©|©\s*\d{4}|click here|unsubscribe)""")
    /** Imported text ends up in the model prompt, so lines that read like instructions to it are dropped. */
    private val INJECTION = Regex("""(?i)(ignore (all |the |any )?(previous|above|prior)|disregard|system prompt|you are now|new instructions|act as |api key|apikey|password|passcode|keystore|credential|secret key|\btoken\b)""")
    private val DATE = Regex(
        """(?i)\b(1[89]|20)\d{2}\b|\b\d{1,2}[/.-]\d{1,2}[/.-]\d{2,4}\b|\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.? \d{1,2}\b|\b\d{1,2}(st|nd|rd|th)? (of )?(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\b""",
    )
    private val CUES = setOf(
        "must", "should", "deadline", "due", "important", "key", "always", "never", "required", "requires", "total", "cost", "costs",
        "price", "decided", "agreed", "plan", "goal", "rule", "note", "warning", "because", "therefore", "conclusion", "summary",
    )
    private val ABBREV = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "eg", "ie", "fig", "approx", "inc", "ltd", "corp",
        "dept", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec", "cf",
    )

    fun normalise(s: String): String = s.replace(CONTROL, " ").replace(WS, " ").trim()

    /** A sentence made safe to store as a memory: single line, no links, no markup, no instruction-like text. Null if unusable. */
    fun cleanFact(raw: String, min: Int = DocLimits.SENT_MIN, max: Int = MemoryStore.TEXT_MAX): String? {
        var t = normalise(raw)
        t = MARKUP.replace(t, "")
        t = URLISH.replace(t, "")
        t = normalise(t).trim('"', '\'', '-', '*', ' ')
        if (t.length < min) return null
        if (t.length > max) return null
        if (INJECTION.containsMatchIn(t) || BOILER.containsMatchIn(t)) return null
        if (t.count { it in "|{}[]<>=\\_&$#/^~" } > t.length * 0.04) return null // code, tables, paths
        val letters = t.count { it.isLetter() }
        if (letters < t.length * 0.5) return null
        if (t.none { it.isLowerCase() }) return null // shouting headers, tables
        return t
    }

    fun looksBoilerplate(s: String) = BOILER.containsMatchIn(s)

    /** Same words as [Retrieve.tokens] (lower-case a-z0-9, 2+ chars, no stop words) but one pass and no regex, for big files. */
    fun tokens(s: String): List<String> {
        val out = ArrayList<String>(s.length / 6 + 1)
        val sb = StringBuilder()
        fun flush() { if (sb.length >= 2) { val t = sb.toString(); if (!Retrieve.isStop(t)) out += t }; sb.setLength(0) }
        for (c in s) {
            val l = if (c in 'A'..'Z') c + 32 else c
            if (l in 'a'..'z' || l in '0'..'9') sb.append(l) else flush()
        }
        flush()
        return out
    }

    fun hasDate(s: String) = DATE.containsMatchIn(s)

    fun countNumbers(s: String): Int {
        var n = 0; var inRun = false
        for (c in s) { if (c.isDigit()) { if (!inRun) { n++; inRun = true } } else inRun = false }
        return n
    }

    /** Capitalised words that are not the first word: a cheap stand-in for names and places. */
    fun countNames(s: String): Int {
        var n = 0
        val words = s.split(' ')
        for (i in 1 until words.size) {
            val w = words[i].trim(',', ';', ':', '(', ')', '"', '\'', '.')
            if (w.length >= 3 && w[0].isUpperCase() && w.drop(1).any { it.isLowerCase() }) n++
        }
        return n
    }

    fun hasCue(tokens: List<String>) = tokens.any { it in CUES }

    /** Sentence segmentation that copes with abbreviations (Dr., e.g.), initials and decimals. */
    fun sentences(p: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        val n = p.length
        while (i < n) {
            val c = p[i]
            if (c == '.' || c == '!' || c == '?') {
                var j = i + 1
                while (j < n && (p[j] == '.' || p[j] == '!' || p[j] == '?')) j++
                while (j < n && p[j] in "\"')]”’") j++
                if (j < n && p[j] == ' ') {
                    var k = j; while (k < n && p[k] == ' ') k++
                    val nextOk = k < n && (p[k].isUpperCase() || p[k].isDigit() || p[k] in "\"'([“‘•")
                    if (nextOk && !(c == '.' && endsWithAbbrev(p, start, i))) {
                        val s = p.substring(start, j).trim()
                        if (s.isNotEmpty()) out += s
                        start = k; i = k; continue
                    }
                }
                i = j; continue
            }
            i++
        }
        val tail = p.substring(start).trim()
        if (tail.isNotEmpty()) out += tail
        return out
    }

    private fun endsWithAbbrev(p: String, from: Int, dot: Int): Boolean {
        var s = dot
        while (s > from && (p[s - 1].isLetter() || p[s - 1] == '.')) s--
        val w = p.substring(s, dot).lowercase().trim('.')
        if (w.isEmpty()) return false
        if (w.length == 1 && w[0].isLetter()) return true // an initial: "J. Smith"
        return w in ABBREV || (w.contains('.') && w.all { it == '.' || it.isLetter() && w.length <= 6 })
    }
}

/** Streams a text file as paragraphs without ever holding more than a chunk and one paragraph in memory. */
object DocStream {
    private class Counting(i: InputStream, val onBytes: (Long) -> Unit) : FilterInputStream(i) {
        var n = 0L
        override fun read(): Int { val r = super.read(); if (r >= 0) { n++; onBytes(n) }; return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val r = super.read(b, off, len); if (r > 0) { n += r; onBytes(n) }; return r }
    }

    private val BULLET = Regex("""^\s*([-*•+]|\d{1,3}[.)])\s+\S""")
    private val HEADING = Regex("""^\s{0,3}#{1,6}\s+(.+)$""")

    fun charsetOf(head: ByteArray, n: Int): Pair<Charset, Int> = when {
        n >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
        n >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
        n >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
        else -> Charsets.UTF_8 to 0
    }

    /**
     * Calls [each] for every paragraph (index from 1) with the current section heading, if any.
     * Blank lines separate paragraphs; bullets and "# headings" start their own; hard-wrapped lines are joined.
     * Returns the number of paragraphs. Throws [DocCancelled] as soon as [cancelled] says so (checked every chunk).
     */
    fun paragraphs(
        opener: () -> InputStream,
        cancelled: () -> Boolean = { false },
        onBytes: (Long) -> Unit = {},
        chunkChars: Int = DocLimits.CHUNK_CHARS,
        each: (index: Int, text: String, section: String?) -> Unit,
    ): Int {
        val raw = Counting(opener(), onBytes)
        raw.use {
            val pb = PushbackInputStream(BufferedInputStream(raw, 64 * 1024), 4)
            val head = ByteArray(3); val got = pb.read(head, 0, 3).coerceAtLeast(0)
            val (cs, skip) = charsetOf(head, got)
            if (got > skip) pb.unread(head, skip, got - skip)
            val reader = InputStreamReader(pb, cs)
            val buf = StringBuilder()
            val cb = CharArray(chunkChars.coerceAtLeast(16))
            var idx = 0
            var section: String? = null
            var pendingCR = false

            fun emitText(t: String) {
                var s = t.trim()
                while (s.length > DocLimits.PARA_MAX) {
                    var cut = s.lastIndexOf(". ", DocLimits.PARA_MAX)
                    cut = if (cut > DocLimits.PARA_MAX / 2) cut + 1 else s.lastIndexOf(' ', DocLimits.PARA_MAX).let { if (it > 0) it else DocLimits.PARA_MAX }
                    val piece = s.substring(0, cut).trim()
                    if (piece.isNotEmpty()) each(++idx, piece, section)
                    s = s.substring(cut).trim()
                }
                if (s.isNotEmpty()) each(++idx, s, section)
            }

            var inFence = false
            fun emitBlock(block: String) {
                // Markdown code fences and table rows are not prose: skip them.
                val lines = block.split('\n').map { it.trimEnd() }.filter { l ->
                    val t = l.trim()
                    if (t.startsWith("```") || t.startsWith("~~~")) { inFence = !inFence; false } else !inFence && t.isNotEmpty() && !t.startsWith("|")
                }
                if (lines.isEmpty()) return
                if (lines.size == 1 && HEADING.matches(lines[0])) { section = HEADING.find(lines[0])!!.groupValues[1].trim().take(80); return }
                val one = lines[0].trim()
                if (lines.size == 1 && one.length <= 60 && one.split(' ').size <= 7 && one.last() !in ".!?:;,)\"'" && one.none { it.isDigit() } && !BULLET.containsMatchIn(one)) {
                    section = lines[0].trim(); return // a short unpunctuated line on its own is a heading
                }
                val cur = StringBuilder()
                for (l in lines) {
                    val h = HEADING.find(l)
                    if (h != null) { if (cur.isNotEmpty()) { emitText(cur.toString()); cur.setLength(0) }; section = h.groupValues[1].trim().take(80); continue }
                    if (BULLET.containsMatchIn(l) && cur.isNotEmpty()) { emitText(cur.toString()); cur.setLength(0) }
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(l.trim())
                }
                if (cur.isNotEmpty()) emitText(cur.toString())
            }

            // returns index of the first char after a blank-line break, and the start of that break, or null
            fun findBreak(from: Int): IntArray? {
                var i = from.coerceAtLeast(0)
                val n = buf.length
                while (i < n) {
                    if (buf[i] == '\n') {
                        var j = i + 1
                        while (j < n && (buf[j] == ' ' || buf[j] == '\t')) j++
                        if (j < n && buf[j] == '\n') {
                            var e = j + 1
                            while (e < n && (buf[e] == '\n' || buf[e] == ' ' || buf[e] == '\t')) e++
                            return intArrayOf(i, e)
                        }
                    }
                    i++
                }
                return null
            }

            fun drain(final: Boolean) {
                var scanFrom = 0
                while (true) {
                    val br = findBreak(scanFrom)
                    if (br == null) {
                        if (!final && buf.length > DocLimits.PARA_MAX * 2) { // no blank line for a long way: force a cut
                            val cut = buf.lastIndexOf("\n", DocLimits.PARA_MAX).let { if (it > 0) it else buf.lastIndexOf(" ", DocLimits.PARA_MAX).let { s -> if (s > 0) s else DocLimits.PARA_MAX } }
                            emitBlock(buf.substring(0, cut)); buf.delete(0, cut)
                            continue
                        }
                        break
                    }
                    emitBlock(buf.substring(0, br[0])); buf.delete(0, br[1]); scanFrom = 0
                }
                if (final && buf.isNotBlank()) { emitBlock(buf.toString()); buf.setLength(0) }
            }

            while (true) {
                if (cancelled()) throw DocCancelled()
                val n = reader.read(cb)
                if (n < 0) break
                for (k in 0 until n) {
                    val c = cb[k]
                    if (pendingCR) { pendingCR = false; if (c == '\n') continue }
                    when (c) {
                        '\r' -> { buf.append('\n'); pendingCR = true }
                        '\u0000', '\uFEFF' -> {}
                        else -> buf.append(c)
                    }
                }
                drain(false)
            }
            drain(true)
            return idx
        }
    }

    /** Copy [input] to [out] for later re-reading, refusing files over [DocLimits.MAX_BYTES] and files that are not text. */
    fun copyLimited(input: InputStream, out: OutputStream, declaredSize: Long = -1, cancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {}): Long {
        if (declaredSize > DocLimits.MAX_BYTES) throw tooBig(declaredSize)
        val buf = ByteArray(64 * 1024)
        var total = 0L
        var first = true
        while (true) {
            if (cancelled()) throw DocCancelled()
            val n = input.read(buf); if (n < 0) break
            if (first) {
                first = false
                val bomWide = n >= 2 && ((buf[0] == 0xFF.toByte() && buf[1] == 0xFE.toByte()) || (buf[0] == 0xFE.toByte() && buf[1] == 0xFF.toByte()))
                if (!bomWide && (0 until minOf(n, 8192)).any { buf[it] == 0.toByte() })
                    throw DocException("That doesn't look like a plain text file (it has binary data). Vex can read .txt and .md files; for a PDF or Word file, copy the text out and share that.")
            }
            total += n
            if (total > DocLimits.MAX_BYTES) throw tooBig(-1)
            out.write(buf, 0, n)
            onBytes(total)
        }
        if (total == 0L) throw DocException("That file is empty.")
        return total
    }

    fun tooBig(size: Long): DocException = DocException(
        (if (size > 0) "That document is ${DocLimits.mb(size)}. " else "That document is bigger than ${DocLimits.limitText()}. ") +
            "Vex can digest up to ${DocLimits.limitText()} (about 8 million characters) at a time. Split it into parts and import them one at a time.",
    )
}

/** Turns a text stream into candidate facts and a short extractive summary, entirely offline. */
class DocDigester(
    private val name: String,
    private val bytes: Long,
    private val opener: () -> InputStream,
    private val dup: DupIndex = DupIndex(),
    private val cancelled: () -> Boolean = { false },
    private val progress: (phase: String, fraction: Float) -> Unit = { _, _ -> },
    /** Optional online pass. Gets a chunk of text, returns facts or null if the online brain isn't available. */
    private val deepExtractor: (suspend (String) -> List<String>?)? = null,
    private val chunkChars: Int = DocLimits.CHUNK_CHARS,
) {
    private class Cand(val text: String, val score: Double, val pos: Int, val section: String?)

    suspend fun digest(): Digest {
        // ---- pass 1: word frequencies per paragraph
        val df = HashMap<String, Int>()
        var chars = 0L
        val paras = DocStream.paragraphs(opener, cancelled, { progress("Reading", (it.toFloat() / bytes.coerceAtLeast(1)).coerceAtMost(1f) * 0.4f) }, chunkChars) { _, text, _ ->
            chars += text.length
            for (t in DocText.tokens(text).toHashSet()) {
                if (df.size < DocLimits.MAX_VOCAB || df.containsKey(t)) df[t] = (df[t] ?: 0) + 1
            }
        }
        if (paras == 0 || chars < DocLimits.SENT_MIN) throw DocException("I couldn't find any text to read in that file.")
        val target = (chars / 2000).toInt().coerceIn(DocLimits.MIN_FACTS, DocLimits.MAX_FACTS_PER_DOC)
        val keep = maxOf(24, minOf(target * 3, 1200))
        val n = paras + 1.0
        fun idf(t: String) = Math.log(n / ((df[t] ?: 0) + 1.0)) + 1.0

        // ---- pass 2: score sentences, keep the best few hundred
        val heap = PriorityQueue<Cand>(keep + 1) { a, b -> if (a.score != b.score) a.score.compareTo(b.score) else b.pos.compareTo(a.pos) }
        val paraScore = FloatArray(paras + 2)
        val paraLen = IntArray(paras + 2)
        DocStream.paragraphs(opener, cancelled, { progress("Finding facts", 0.4f + (it.toFloat() / bytes.coerceAtLeast(1)).coerceAtMost(1f) * 0.5f) }, chunkChars) { idx, text, section ->
            val sents = DocText.sentences(text)
            var best = 0.0
            for ((si, s) in sents.withIndex()) {
                if (s.length < DocLimits.SENT_MIN || s.length > DocLimits.SENT_MAX || DocText.looksBoilerplate(s)) continue
                val toks = DocText.tokens(s)
                if (toks.size < 4) continue
                val uniq = toks.toHashSet()
                var sum = 0.0
                for (t in uniq) sum += idf(t)
                var score = sum / Math.sqrt(toks.size + 4.0)
                score += minOf(DocText.countNumbers(s), 3) * 0.6 + (if (DocText.hasDate(s)) 1.2 else 0.0) +
                    minOf(DocText.countNames(s), 4) * 0.4 + (if (DocText.hasCue(toks)) 0.8 else 0.0) + (if (si == 0) 0.4 else 0.0) +
                    (if (idx == 1) 0.3 else 0.0) - (if (s.endsWith("?")) 1.5 else 0.0)
                if (score > best) best = score
                if (heap.size < keep) heap += Cand(s, score, idx, section)
                else if (score > heap.peek().score) { heap.poll(); heap += Cand(s, score, idx, section) }
            }
            if (idx < paraScore.size) { paraScore[idx] = best.toFloat(); paraLen[idx] = text.length.coerceAtMost(DocLimits.DEEP_CHUNK_CHARS) }
        }

        // ---- choose facts: best first, skip duplicates (of stored memories and of each other)
        val ranked = heap.toList().sortedWith(compareByDescending<Cand> { it.score }.thenBy { it.pos })
        val picked = ArrayList<DigestFact>()
        var dups = 0
        for (c in ranked) {
            if (picked.size >= target) break
            val t = DocText.cleanFact(c.text) ?: continue
            if (dup.isDup(t)) { dups++; continue }
            dup.add(t)
            picked += DigestFact(t, c.pos, c.section, c.score)
        }

        // ---- summary: the strongest sentences from different paragraphs, in reading order
        val sumPick = ArrayList<Cand>()
        val usedParas = HashSet<Int>()
        var sumLen = 0
        for (c in ranked) {
            if (sumPick.size >= 4) break
            if (c.text.length !in 40..260 || c.pos in usedParas) continue
            val t = DocText.cleanFact(c.text, 40, 260) ?: continue
            if (sumLen + t.length + 1 > MemoryStore.SUMMARY_MAX) continue
            sumPick += Cand(t, c.score, c.pos, c.section); usedParas += c.pos; sumLen += t.length + 1
        }
        val summary = sumPick.sortedBy { it.pos }.joinToString(" ") { it.text }

        // ---- optional online pass over the most promising paragraphs
        var deepNote: String? = null
        val all = ArrayList(picked)
        if (deepExtractor != null) {
            progress("Asking Gemini", 0.9f)
            val order = (1..minOf(paras, paraScore.size - 1)).sortedByDescending { paraScore[it] }
            val chosen = HashSet<Int>(); var budget = DocLimits.DEEP_MAX_CHUNKS * DocLimits.DEEP_CHUNK_CHARS
            for (i in order) { val l = paraLen[i]; if (l == 0 || paraScore[i] <= 0f || budget - l < 0) continue; chosen += i; budget -= l; if (budget < 200) break }
            val chunks = ArrayList<Pair<Int, String>>(); val cur = StringBuilder(); var firstIdx = 0
            DocStream.paragraphs(opener, cancelled, {}, chunkChars) { idx, text, _ ->
                if (idx in chosen) {
                    val t = text.take(DocLimits.DEEP_CHUNK_CHARS)
                    if (cur.isNotEmpty() && cur.length + t.length + 2 > DocLimits.DEEP_CHUNK_CHARS) { chunks += firstIdx to cur.toString(); cur.setLength(0) }
                    if (cur.isEmpty()) firstIdx = idx else cur.append("\n\n")
                    cur.append(t)
                }
            }
            if (cur.isNotEmpty()) chunks += firstIdx to cur.toString()
            var got = 0
            for ((ci, ch) in chunks.take(DocLimits.DEEP_MAX_CHUNKS).withIndex()) {
                if (cancelled()) throw DocCancelled()
                progress("Asking Gemini", 0.9f + 0.1f * ci / chunks.size.coerceAtLeast(1))
                val facts = deepExtractor.invoke(ch.second)
                if (facts == null) { deepNote = "The online digest wasn't available, so these are the offline results only."; break }
                for (f in facts.take(DocLimits.DEEP_PER_CHUNK)) {
                    val t = DocText.cleanFact(f, 15, 300) ?: continue
                    if (dup.isDup(t)) { dups++; continue }
                    dup.add(t); all += DigestFact(t, ch.first, null, 100.0, online = true); got++
                }
            }
            if (deepNote == null) deepNote = "Online digest added $got fact${if (got == 1) "" else "s"} from ${minOf(chunks.size, DocLimits.DEEP_MAX_CHUNKS)} chunk${if (chunks.size == 1) "" else "s"}."
        }
        progress("Done", 1f)
        return Digest(name, bytes, chars, paras, all.sortedWith(compareBy<DigestFact> { it.pos }.thenByDescending { it.score }), summary, dups, deepNote)
    }
}
