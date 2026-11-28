package app.vex.pet

import android.app.Application
import android.os.Handler
import android.os.Looper

class VexApp : Application() {
    lateinit var store: Store; private set
    lateinit var nano: NanoBrain; private set
    lateinit var engine: Engine; private set
    lateinit var vault: KeyVault; private set
    lateinit var ideas: IdeaManager; private set
    lateinit var online: OnlineBrain; private set
    lateinit var backup: BackupManager; private set
    private val listeners = mutableSetOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        store = Store(filesDir)
        vault = KeyVault(this)
        ideas = IdeaManager(filesDir, store)
        nano = NanoBrain(RuleBrain())
        online = OnlineBrain(vault.config, GeminiClient(), nano, ::hasInternet)
        engine = Engine(store, online, ideas = ideas, helper = OnlineIdeaHelper(online), brainStatus = { brainStatus() })
        backup = BackupManager(this, store, vault, ideas)
    }

    /** Full brain line for MORE / the "brain" command. */
    fun brainStatus(): String =
        "online ${online.status()} · then ${nano.label}"

    fun hasInternet(): Boolean = try {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (_: Exception) { true }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    fun changed() = main.post { listeners.toList().forEach { it() } }

    companion object {
        fun of(c: android.content.Context) = c.applicationContext as VexApp
    }
}
