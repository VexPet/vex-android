package app.vex.pet

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId

data class Reminder(val id: Int, val at: Long, val text: String, val created: Long, var fired: Boolean = false)
data class Todo(val id: Int, val text: String, val created: Long, var done: Boolean = false, var doneAt: Long = 0)

/** Reminders, to-dos and the morning check-in setting. Plain JSON on the phone (planner.json). */
class Planner(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    val reminders = mutableListOf<Reminder>()
    val todos = mutableListOf<Todo>()
    var checkinOn = true
    var checkinHour = 8
    var checkinMinute = 0
    private var nextId = 1
    /** Set whenever alarms need (re)scheduling. */
    @Volatile var dirty = false

    private val file get() = File(dir, "planner.json")

    init { load() }

    companion object { const val MAX_REMINDERS = 100; const val MAX_TODOS = 200; const val TEXT_MAX = 200 }

    @Synchronized fun load() {
        reminders.clear(); todos.clear()
        val o = try { if (file.exists()) JSONObject(file.readText()) else null } catch (_: Exception) { null }
        if (o != null) fromJson(o)
    }

    private fun fromJson(o: JSONObject) {
        reminders.clear(); todos.clear()
        o.optJSONArray("reminders")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let {
            val t = it.optString("text").take(TEXT_MAX); if (t.isNotBlank() || true) reminders += Reminder(it.optInt("id"), it.optLong("at"), t, it.optLong("created"), it.optBoolean("fired"))
        } }
        o.optJSONArray("todos")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let {
            val t = it.optString("text").take(TEXT_MAX); if (t.isNotBlank()) todos += Todo(it.optInt("id"), t, it.optLong("created"), it.optBoolean("done"), it.optLong("done_at"))
        } }
        o.optJSONObject("checkin")?.let { c ->
            checkinOn = c.optBoolean("on", true)
            checkinHour = c.optInt("h", 8).coerceIn(0, 23); checkinMinute = c.optInt("m", 0).coerceIn(0, 59)
        }
        nextId = maxOf(o.optInt("next", 1), (reminders.map { it.id } + todos.map { it.id }).maxOrNull()?.plus(1) ?: 1)
    }

    fun toJson(): JSONObject = JSONObject().put("next", nextId)
        .put("reminders", JSONArray().apply { reminders.forEach { put(JSONObject().put("id", it.id).put("at", it.at).put("text", it.text).put("created", it.created).put("fired", it.fired)) } })
        .put("todos", JSONArray().apply { todos.forEach { put(JSONObject().put("id", it.id).put("text", it.text).put("created", it.created).put("done", it.done).put("done_at", it.doneAt)) } })
        .put("checkin", JSONObject().put("on", checkinOn).put("h", checkinHour).put("m", checkinMinute))

    @Synchronized fun save() {
        dir.mkdirs()
        val tmp = File(dir, ".planner.json.tmp"); tmp.writeText(toJson().toString())
        if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
    }

    @Synchronized fun importJson(o: JSONObject?) { if (o == null) return; fromJson(o); dirty = true; save() }

    // ---- reminders ----
    @Synchronized fun addReminder(at: Long, text: String): Reminder {
        val r = Reminder(nextId++, at, text.trim().take(TEXT_MAX).ifBlank { "Reminder" }, clock())
        reminders += r
        // keep the list bounded: drop the oldest fired ones first
        while (reminders.size > MAX_REMINDERS) reminders.remove(reminders.firstOrNull { it.fired } ?: reminders.first())
        dirty = true; save(); return r
    }

    fun upcoming(): List<Reminder> = reminders.filter { !it.fired }.sortedBy { it.at }

    @Synchronized fun get(id: Int) = reminders.firstOrNull { it.id == id }

    /** Cancel by list number (1-based, as shown), id, or words. Returns what was removed. */
    @Synchronized fun cancelReminders(query: String): List<Reminder> {
        val q = query.trim().lowercase().removePrefix("#")
        val list = upcoming()
        val hit = when {
            q in setOf("all", "everything", "all reminders") -> list
            q.toIntOrNull() != null -> listOfNotNull(list.getOrNull(q.toInt() - 1))
            q == "last" || q == "latest" -> listOfNotNull(list.maxByOrNull { it.created })
            q == "next" -> listOfNotNull(list.firstOrNull())
            q.isBlank() -> emptyList()
            else -> list.filter { it.text.lowercase().contains(q) }
        }
        reminders.removeAll(hit.toSet()); if (hit.isNotEmpty()) { dirty = true; save() }
        return hit
    }

    @Synchronized fun cancelById(id: Int): Boolean = reminders.removeAll { it.id == id }.also { if (it) { dirty = true; save() } }

    /** Called when the alarm fires. Returns the reminder if it should be shown (still exists and is due). */
    @Synchronized fun fire(id: Int, now: Long = clock()): Reminder? {
        val r = reminders.firstOrNull { it.id == id } ?: return null
        if (r.fired || r.at > now + 60_000) return null
        r.fired = true; save(); return r
    }

    @Synchronized fun snooze(id: Int, minutes: Int = 10): Reminder? {
        val old = reminders.firstOrNull { it.id == id } ?: return null
        reminders.remove(old)
        return addReminder(clock() + minutes * 60_000L, old.text)
    }

    /** Reminders whose time passed while the phone was off. */
    fun overdue(now: Long = clock()) = reminders.filter { !it.fired && it.at <= now }

    // ---- to-dos ----
    @Synchronized fun addTodo(text: String): Todo? {
        val t = text.trim().trim('.', ',').take(TEXT_MAX)
        if (t.isBlank()) return null
        if (todos.count { !it.done } >= MAX_TODOS) return null
        val td = Todo(nextId++, t, clock()); todos += td; save(); return td
    }

    fun open(): List<Todo> = todos.filter { !it.done }

    /** Tick off by list number (1-based over open items) or words. */
    @Synchronized fun complete(query: String): Todo? {
        val q = query.trim().lowercase().removePrefix("#")
        val open = open()
        val t = q.toIntOrNull()?.let { open.getOrNull(it - 1) } ?: open.firstOrNull { it.text.lowercase() == q } ?: open.firstOrNull { q.isNotBlank() && it.text.lowercase().contains(q) }
        t?.let { it.done = true; it.doneAt = clock(); save() }
        return t
    }

    @Synchronized fun toggle(id: Int) { todos.firstOrNull { it.id == id }?.let { it.done = !it.done; it.doneAt = if (it.done) clock() else 0; save() } }
    @Synchronized fun deleteTodo(id: Int) { if (todos.removeAll { it.id == id }) save() }
    @Synchronized fun clearDone(): Int { val n = todos.count { it.done }; todos.removeAll { it.done }; save(); return n }

    // ---- check-in ----
    @Synchronized fun setCheckin(on: Boolean, h: Int = checkinHour, m: Int = checkinMinute) {
        checkinOn = on; checkinHour = h.coerceIn(0, 23); checkinMinute = m.coerceIn(0, 59); dirty = true; save()
    }

    fun nextCheckin(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val n = Instant.ofEpochMilli(now).atZone(zone)
        var z = n.withHour(checkinHour).withMinute(checkinMinute).withSecond(0).withNano(0)
        if (!z.isAfter(n)) z = z.plusDays(1)
        return z.toInstant().toEpochMilli()
    }

    fun today(now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Reminder> {
        val d = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return upcoming().filter { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() == d }
    }

    fun summary(now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val open = open(); val today = today(now, zone)
        if (open.isEmpty() && today.isEmpty()) return "Nothing on today. No reminders, no to-dos. Suspiciously relaxing."
        val sb = StringBuilder()
        if (today.isNotEmpty()) sb.append("Today: ").append(today.joinToString("; ") { TimeParse.describe(it.at, now, zone).removePrefix("today ") + " " + it.text })
        if (open.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n")
            sb.append("${open.size} to-do${if (open.size == 1) "" else "s"}: ").append(open.take(5).joinToString("; ") { it.text })
            if (open.size > 5) sb.append("; …")
        }
        return sb.toString()
    }

    fun listReminders(now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val up = upcoming()
        if (up.isEmpty()) return "No reminders set. Try \"remind me in 20 minutes to stretch\"."
        return up.take(15).mapIndexed { i, r -> "${i + 1}. ${TimeParse.describe(r.at, now, zone)}: ${r.text}" }.joinToString("\n")
    }

    fun listTodos(): String {
        val open = open()
        if (open.isEmpty()) return "To-do list is empty. Add one with \"todo buy milk\"."
        return open.take(20).mapIndexed { i, t -> "${i + 1}. ${t.text}" }.joinToString("\n") + "\nSay \"done 1\" (or done <words>) to tick one off."
    }
}
