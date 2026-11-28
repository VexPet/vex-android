package app.vex.pet

import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** Care stats, decay and evolution. Ported from the desktop state.py rules. */
data class PetState(
    var name: String = "Vex",
    var bornAt: Long = 0L,
    var lastUpdate: Long = 0L,
    var hunger: Double = 80.0,
    var energy: Double = 75.0,
    var mood: Double = 70.0,
    var bond: Double = 18.0,
    var carePoints: Int = 0,
    var stage: String = "kit",
    var sleeping: Boolean = false,
) {
    /** Approved "stat tuning" edits. Not saved here (it lives in behavior.json); attached by Store. */
    @Transient var tuning: Tuning = Tuning()

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("born_at", bornAt).put("last_update", lastUpdate)
        .put("hunger", hunger).put("energy", energy).put("mood", mood).put("bond", bond)
        .put("care_points", carePoints).put("stage", stage).put("sleeping", sleeping)

    val stageLabel: String get() = STAGE_LABELS[stage] ?: "Imp Kit"
    val withered: Boolean get() = hunger < 12 && energy < 18 && mood < 22

    companion object {
        val STAGES = listOf("kit", "symbiote", "hive", "alpha")
        val STAGE_LABELS = mapOf(
            "kit" to "Imp Kit", "symbiote" to "Shade Symbiote",
            "hive" to "Hive Demon", "alpha" to "Necrotic Alpha",
        )
        private val DECAY_AWAKE = mapOf("hunger" to 12.0, "energy" to 8.0, "mood" to 6.0, "bond" to 1.4)
        private val DECAY_SLEEP = mapOf("hunger" to 4.0, "energy" to -16.0, "mood" to 1.5, "bond" to 0.4)
        private const val MAX_CATCHUP_HOURS = 24.0 * 7

        /** age hours, bond, care points */
        val EVOLVE = mapOf(
            "symbiote" to Triple(12.0, 32.0, 6),
            "hive" to Triple(72.0, 55.0, 22),
            "alpha" to Triple(168.0, 75.0, 55),
        )
        private val ACTIONS = mapOf(
            "feed" to doubleArrayOf(36.0, 6.0, 10.0, 3.0),
            "play" to doubleArrayOf(-8.0, -18.0, 26.0, 6.0),
            "pet" to doubleArrayOf(0.0, 3.0, 16.0, 7.0),
        )

        fun clamp(v: Double) = max(0.0, min(100.0, v))

        fun fresh(now: Long) = PetState(bornAt = now, lastUpdate = now)

        fun fromJson(o: JSONObject?, now: Long): PetState {
            if (o == null) return fresh(now)
            val s = fresh(now)
            s.name = o.optString("name", "Vex").ifBlank { "Vex" }.take(24)
            s.bornAt = o.optLong("born_at", now)
            s.lastUpdate = o.optLong("last_update", now)
            s.hunger = clamp(o.optDouble("hunger", 80.0).orIf(80.0))
            s.energy = clamp(o.optDouble("energy", 75.0).orIf(75.0))
            s.mood = clamp(o.optDouble("mood", 70.0).orIf(70.0))
            s.bond = clamp(o.optDouble("bond", 18.0).orIf(18.0))
            s.carePoints = max(0, o.optInt("care_points", 0))
            s.stage = o.optString("stage", "kit").takeIf { it in STAGES } ?: "kit"
            s.sleeping = o.optBoolean("sleeping", false)
            return s
        }

        private fun Double.orIf(d: Double) = if (isNaN()) d else this
    }

    /** Apply real-time decay since lastUpdate. [now] is epoch millis. */
    fun applyElapsed(now: Long) {
        val hours = min(MAX_CATCHUP_HOURS, max(0.0, (now - lastUpdate) / 3_600_000.0))
        if (hours <= 0) { lastUpdate = max(lastUpdate, now); return }
        val rates = if (sleeping) DECAY_SLEEP else DECAY_AWAKE
        var moodExtra = 0.0
        if (hunger < 25) moodExtra += 4.0
        if (energy < 20) moodExtra += 3.0
        val t = tuning
        val eRate = rates.getValue("energy").let { if (it > 0) it * t.energy else it } // sleeping recovery is never slowed
        hunger = clamp(hunger - rates.getValue("hunger") * t.hunger * hours)
        energy = clamp(energy - eRate * hours)
        mood = clamp(mood - (rates.getValue("mood") * hours + moodExtra * hours) * t.mood)
        bond = clamp(bond - rates.getValue("bond") * t.bond * hours)
        lastUpdate = now
    }

    fun ageHours(now: Long) = max(0.0, (now - bornAt) / 3_600_000.0)

    /** Returns the new stage name if he evolved. Forms never go backwards. */
    fun maybeEvolve(now: Long): String? {
        val idx = STAGES.indexOf(stage).coerceAtLeast(0)
        var next: String? = null
        for (st in STAGES.drop(idx + 1)) {
            val (age, b, care) = EVOLVE.getValue(st)
            if (ageHours(now) >= age && bond >= b && carePoints >= care) next = st else break
        }
        if (next != null) {
            stage = next
            mood = clamp(mood + 12); energy = clamp(energy + 8)
        }
        return next
    }

    /** Care action: feed, play, pet, sleep. Returns a short result code. */
    fun act(action: String, now: Long): String {
        applyElapsed(now)
        if (action == "sleep") {
            sleeping = !sleeping
            maybeEvolve(now)
            return if (sleeping) "asleep" else "awake"
        }
        if (action == "wake") {
            val was = sleeping; sleeping = false
            return if (was) "awake" else "already_awake"
        }
        val d = ACTIONS[action] ?: return "unknown"
        if (action == "play" && energy < 12) return "too_tired"
        if (action == "feed" && hunger >= 98) return "full"
        if (sleeping && action == "play") sleeping = false
        val bst = tuning.boost
        fun g(x: Double) = if (x > 0) x * bst else x // care helps more/less; costs stay the same
        hunger = clamp(hunger + g(d[0])); energy = clamp(energy + g(d[1]))
        mood = clamp(mood + g(d[2])); bond = clamp(bond + g(d[3]))
        carePoints += 1
        return maybeEvolve(now)?.let { "evolved:$it" } ?: action
    }

    fun summary(): String =
        "Hunger ${hunger.toInt()} · Energy ${energy.toInt()} · Mood ${mood.toInt()} · Bond ${bond.toInt()} · $stageLabel" +
            if (sleeping) " · asleep" else ""
}
