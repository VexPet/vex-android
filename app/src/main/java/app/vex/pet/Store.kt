package app.vex.pet

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Plain JSON files in the app's private storage. Nothing here leaves the phone. */
class Store(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val stateFile get() = File(dir, "state.json")
    private val notesFile get() = File(dir, "notes.json")
    private val chatFile get() = File(dir, "chat.json")

    var state: PetState = PetState.fresh(clock()); private set
    /** Set by IdeaManager (approved tuning edits); re-attached whenever the state object is replaced. */
    var tuning: Tuning = Tuning()
        set(v) { field = v; state.tuning = v }
    val notes = mutableListOf<Note>()
    /** Set from the tier (Pro gets more). Lowering it never deletes notes you already have. */
    @Volatile var maxNotes: Int = MAX_NOTES
    val chat = mutableListOf<ChatTurn>()

    init { load() }

    @Synchronized fun load() {
        dir.mkdirs()
        state = PetState.fromJson(readObj(stateFile), clock()).also { it.tuning = tuning }
        notes.clear(); notes += notesFrom(readArr(notesFile))
        chat.clear(); chat += chatFrom(readArr(chatFile))
    }

    @Synchronized fun save() {
        write(stateFile, state.toJson().toString())
        write(notesFile, notesJson().toString())
        write(chatFile, chatJson().toString())
    }

    fun addNote(text: String) {
        val limit = maxOf(maxNotes, notes.size)
        notes += Note(text.trim().take(500), clock())
        while (notes.size > limit) notes.removeAt(0)
    }

    fun addChat(who: String, text: String) {
        chat += ChatTurn(who, text.take(2000), clock())
        while (chat.size > MAX_CHAT) chat.removeAt(0)
    }

    fun notesJson() = JSONArray().apply { notes.forEach { put(JSONObject().put("text", it.text).put("at", it.at)) } }
    fun chatJson() = JSONArray().apply { chat.forEach { put(JSONObject().put("who", it.who).put("text", it.text).put("at", it.at)) } }

    /** Bundle used by encrypted backups. */
    @Synchronized fun exportBundle(extras: Map<String, JSONObject> = emptyMap()): JSONObject = JSONObject()
        .put("format", "vex-android-backup").put("version", 1).put("created", clock())
        .put("state", state.toJson()).put("notes", notesJson()).put("chat", chatJson())
        .also { b -> extras.forEach { (k, v) -> b.put(k, v) } }

    @Synchronized fun importBundle(o: JSONObject) {
        require(o.optString("format") == "vex-android-backup") { "Not a Vex backup" }
        state = PetState.fromJson(o.optJSONObject("state"), clock()).also { it.tuning = tuning }
        notes.clear(); notes += notesFrom(o.optJSONArray("notes"))
        chat.clear(); chat += chatFrom(o.optJSONArray("chat"))
        save()
    }

    private fun notesFrom(a: JSONArray?) = buildList {
        if (a != null) for (i in 0 until a.length()) a.optJSONObject(i)?.let {
            val t = it.optString("text"); if (t.isNotBlank()) add(Note(t, it.optLong("at")))
        }
    }.takeLast(Tier.PRO_NOTES)

    private fun chatFrom(a: JSONArray?) = buildList {
        if (a != null) for (i in 0 until a.length()) a.optJSONObject(i)?.let {
            add(ChatTurn(it.optString("who", "vex"), it.optString("text"), it.optLong("at")))
        }
    }.takeLast(MAX_CHAT)

    private fun readObj(f: File) = try { if (f.exists()) JSONObject(f.readText()) else null } catch (_: Exception) { null }
    private fun readArr(f: File) = try { if (f.exists()) JSONArray(f.readText()) else null } catch (_: Exception) { null }

    private fun write(f: File, text: String) {
        val tmp = File(f.parentFile, ".${f.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }

    companion object { const val MAX_NOTES = 200; const val MAX_CHAT = 200 }
}
