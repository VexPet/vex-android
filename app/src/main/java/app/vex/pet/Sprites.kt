package app.vex.pet

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Squid frames from assets/sprites/<stage>/<pose>_NN_<l|r>.webp, cached per pose. */
class Sprites(private val assets: AssetManager, private val skin: () -> Map<String, List<Bitmap>> = { emptyMap() }) {
    private val cache = HashMap<String, List<Bitmap>>()
    private var skinRef: Map<String, List<Bitmap>>? = null

    fun frames(stage: String, pose: String, right: Boolean): List<Bitmap> {
        // A skin pack's frames replace the squid (same frames for every stage). Packs draw facing right; left is mirrored.
        val sk = skin()
        if (sk !== skinRef) { skinRef = sk; cache.clear() }
        if (sk.isNotEmpty()) {
            val key = "skin/$pose/${if (right) "r" else "l"}"
            cache[key]?.let { return it }
            val base = sk[pose] ?: sk["hover"] ?: emptyList()
            val list = if (right) base else base.map { b ->
                Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { preScale(-1f, 1f) }, true)
            }
            cache[key] = list
            return list
        }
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
