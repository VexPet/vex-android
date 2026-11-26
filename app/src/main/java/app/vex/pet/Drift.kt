package app.vex.pet

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Zero-g drift physics for the overlay, independent of Android so it can be tested.
 * Positions are the sprite's top-left in pixels; [w]/[h] are the free area.
 */
class Drift(private val rnd: Random = Random.Default) {
    var x = 0f; var y = 0f
    var vx = 0f; var vy = 0f
    var active = false; private set
    private var endsAt = 0L
    var landing = false; private set
    private var homeX = 0f; private var homeY = 0f

    fun start(now: Long, fromX: Float, fromY: Float, durationMs: Long = 20_000L + rnd.nextLong(20_001L)) {
        x = fromX; y = fromY; homeX = fromX; homeY = fromY
        val ang = rnd.nextDouble(0.0, Math.PI * 2)
        val speed = 1.4f + rnd.nextFloat() * 1.6f // px per ms*16 (scaled in step)
        vx = (cos(ang) * speed).toFloat(); vy = (sin(ang) * speed).toFloat()
        active = true; landing = false; endsAt = now + durationMs
    }

    fun land() { if (active) landing = true }

    /** Advance by [dtMs]. Returns true while still drifting or easing home. */
    fun step(now: Long, dtMs: Long, w: Float, h: Float): Boolean {
        if (!active) return false
        if (now >= endsAt) landing = true
        val k = dtMs / 16f
        if (landing) {
            x += (homeX.coerceIn(0f, w) - x) * 0.08f * k
            y += (homeY.coerceIn(0f, h) - y) * 0.08f * k
            if (abs(homeX.coerceIn(0f, w) - x) < 2f && abs(homeY.coerceIn(0f, h) - y) < 2f) {
                x = homeX.coerceIn(0f, w); y = homeY.coerceIn(0f, h); active = false; landing = false
            }
            return active
        }
        // tiny random thrust so it never looks like a screensaver
        vx += (rnd.nextFloat() - 0.5f) * 0.06f * k
        vy += (rnd.nextFloat() - 0.5f) * 0.06f * k
        val maxV = 3.2f
        vx = vx.coerceIn(-maxV, maxV); vy = vy.coerceIn(-maxV, maxV)
        x += vx * k; y += vy * k
        if (x < 0f) { x = 0f; vx = abs(vx) }
        if (x > w) { x = w; vx = -abs(vx) }
        if (y < 0f) { y = 0f; vy = abs(vy) }
        if (y > h) { y = h; vy = -abs(vy) }
        return true
    }
}
