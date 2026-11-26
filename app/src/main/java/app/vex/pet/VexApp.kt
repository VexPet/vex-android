package app.vex.pet

import android.app.Application
import android.os.Handler
import android.os.Looper

class VexApp : Application() {
    lateinit var store: Store; private set
    lateinit var nano: NanoBrain; private set
    lateinit var engine: Engine; private set
    private val listeners = mutableSetOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        store = Store(filesDir)
        nano = NanoBrain(RuleBrain())
        engine = Engine(store, nano)
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    fun changed() = main.post { listeners.toList().forEach { it() } }

    companion object {
        fun of(c: android.content.Context) = c.applicationContext as VexApp
    }
}
