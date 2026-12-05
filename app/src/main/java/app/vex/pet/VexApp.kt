package app.vex.pet

import android.app.Application
import android.os.Handler
import android.os.Looper

class VexApp : Application() {
    lateinit var store: Store; private set
    lateinit var nano: DeviceBrain; private set
    lateinit var engine: Engine; private set
    lateinit var vault: KeyVault; private set
    lateinit var ideas: IdeaManager; private set
    lateinit var online: OnlineBrain; private set
    lateinit var backup: BackupManager; private set
    lateinit var planner: Planner; private set
    lateinit var rates: Rates; private set
    lateinit var packs: PackManager; private set
    lateinit var monetiser: Monetiser; private set
    lateinit var memories: MemoryStore; private set
    lateinit var core: CoreStats; private set
    /** Decoded sprite frames of the active skin pack (pose -> frames), or empty for the built-in squid. */
    @Volatile var skinFrames: Map<String, List<android.graphics.Bitmap>> = emptyMap(); private set
    private val listeners = mutableSetOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        store = Store(filesDir)
        vault = KeyVault(this)
        ideas = IdeaManager(filesDir, store)
        nano = Flavor.deviceBrain(RuleBrain())
        online = OnlineBrain(vault.config, GeminiClient(), nano, ::hasInternet)
        planner = Planner(filesDir)
        rates = Rates(cacheDir, UrlTransport(), isOnline = ::hasInternet)
        val mode = BillingMode.of(BuildConfig.BILLING_MODE)
        monetiser = Monetiser(mode, Flavor.billing(this, mode), Entitlements(java.io.File(filesDir, "entitlements.json")))
        packs = PackManager(filesDir, appVersion = BuildConfig.VERSION_CODE)
        packs.unlocked = { p -> Flavor.ALL_PACKS_FREE || monetiser.packUnlocked(p.premium, p.productId) }
        runCatching {
            val names = assets.list("packs")?.filter { it.endsWith(".vexpack") || it.endsWith(".json") }?.sorted().orEmpty()
            packs.seedBundled(names.mapNotNull { n -> runCatching { assets.open("packs/$n").use { it.readBytes() } }.getOrNull() })
        }
        ideas.dailyCap = { monetiser.ideasPerDay() }
        memories = MemoryStore(filesDir)
        core = CoreStats(java.io.File(filesDir, "core-stats.json"))
        val assistant = Assistant(planner, rates, reminderHint = { reminderHint() })
        val laptopBridge = object : LaptopBridge {
            override fun paired() = LaptopPairing.remote(this@VexApp) != null
            override suspend fun ask(text: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                (LaptopPairing.remote(this@VexApp) ?: error("not paired")).ask(text)
            }
            override suspend fun status() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                (LaptopPairing.remote(this@VexApp) ?: error("not paired")).status()
            }
        }
        engine = Engine(store, online, ideas = ideas, helper = OnlineIdeaHelper(online), brainStatus = { brainStatus() },
            assistant = assistant, intents = OnlineIntentHelper(online), packs = packs, planner = planner,
            memories = memories, core = core,
            promptRunner = { system, prompt -> if (online.active) online.generate(system, listOf("user" to prompt), 700, json = false) else null },
            laptop = laptopBridge)
        backup = BackupManager(this, store, vault, ideas, planner, packs, memories)
        monetiser.onChange = { applyTier(); packsChanged() }
        applyTier()
        applySkin()
        Alarms.channels(this)
    }

    private fun applyTier() { store.maxNotes = monetiser.notesLimit() }

    /** Call after any pack install/enable/remove: refreshes the skin and tells open screens. */
    fun packsChanged() { applySkin(); changed() }

    private fun applySkin() {
        val p = packs.activeSkin()
        val before = Skin.generation
        Skin.apply(p?.skin, p?.id)
        if (Skin.generation != before || (p != null && skinFrames.isEmpty() && p.skin?.sprites?.isNotEmpty() == true)) {
            val imgs = if (p?.skin?.sprites?.isNotEmpty() == true) packs.skinImages() else emptyMap()
            skinFrames = p?.skin?.sprites?.mapValues { (_, files) ->
                files.mapNotNull { f -> imgs[f]?.let { b -> android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size) } }
            }?.filterValues { it.isNotEmpty() } ?: emptyMap()
        }
    }

    private fun reminderHint(): String? = when {
        !getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() ->
            "But notifications are off for Vex, so I can't ping you. Turn them on in Settings → Apps → Vex → Notifications."
        !Alarms.canExact(this) -> "(Exact timing is off, so it may be a few minutes late. MORE → EXACT REMINDERS fixes that.)"
        else -> null
    }

    /** Full brain line for MORE / the "brain" command. */
    fun brainStatus(): String =
        "online ${online.status()} · then ${nano.label}" + if (Flavor.ID == "foss") " (free software build)" else ""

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
