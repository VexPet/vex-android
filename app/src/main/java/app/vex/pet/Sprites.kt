package app.vex.pet

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Squid frames from assets/sprites/<stage>/<pose>_NN_<l|r>.webp, cached per pose. */
class Sprites(private val assets: AssetManager) {
    private val cache = HashMap<String, List<Bitmap>>()

    fun frames(stage: String, pose: String, right: Boolean): List<Bitmap> {
        val key = "$stage/$pose/${if (right) "r" else "l"}"
        cache[key]?.let { return it }
        val st = if (stage in PetState.STAGES) stage else "kit"
        val dir = if (right) "r" else "l"
        val list = (0 until 12).mapNotNull { i ->
            val path = "sprites/$st/${pose}_%02d_$dir.webp".format(i)
            try { assets.open(path).use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
        }.ifEmpty { if (pose != "hover") frames(st, "hover", right) else emptyList() }
        if (cache.size > 24) cache.clear()
        cache[key] = list
        return list
    }

    fun clear() = cache.clear()
}
