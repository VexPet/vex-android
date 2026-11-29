package app.vex.pet

import android.app.Activity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Monetisation, deliberately small and local.
 *  NONE = foss build: no billing code at all, every pack free, nothing locked.
 *  OFF  = play build before the Play Console exists: nothing locked, no Google calls (DEFAULT).
 *  DEMO = pretend purchases stored on the phone, for trying the screens. Never charges, never talks to Google.
 *  LIVE = real Google Play Billing. Only switch on after the Console products exist (see MONETISATION.md).
 */
enum class BillingMode {
    NONE, OFF, DEMO, LIVE;
    val gating get() = this == DEMO || this == LIVE
    companion object {
        fun of(s: String?) = when (s?.lowercase()) { "none" -> NONE; "demo" -> DEMO; "live" -> LIVE; else -> OFF }
    }
}

enum class Feature { ONLINE_BRAIN, EXTRA_MEMORY, UNLIMITED_IDEAS, PREMIUM_PACKS }

/** Placeholder product ids. Create exactly these in the Play Console (or change them here) before going LIVE. */
object Products {
    const val PRO_MONTHLY = "vex_pro_monthly"
    const val PRO_YEARLY = "vex_pro_yearly"
    val SUBS = listOf(PRO_MONTHLY, PRO_YEARLY)
    /** Paid pack product ids look like pack_neon_reef (Play allows a-z 0-9 _ .). */
    val PACK_ID = Regex("^pack_[a-z0-9_]{2,36}$")
}

/** What free vs Pro gets once gating is on. With gating off everything gets the Pro column. */
object Tier {
    const val FREE_NOTES = 200
    const val PRO_NOTES = 1000
    const val FREE_IDEAS_PER_DAY = 5
    /** If Google Play can't confirm the subscription for this long (offline phone), Pro pauses until it can. */
    const val PRO_GRACE_MS = 35L * 24 * 3_600_000
}

data class ProductInfo(val id: String, val title: String, val price: String, val subscription: Boolean)
data class OwnedPurchase(val productId: String, val subscription: Boolean, val token: String, val pending: Boolean = false)

/** The only thing the app knows about a store. play: PlayBilling / DemoBilling. foss + OFF: NoBilling. */
interface BillingGateway {
    val label: String
    /** Purchases that finish (or change) while the app is open. */
    var onPurchases: ((List<OwnedPurchase>) -> Unit)?
    suspend fun connect(): Boolean
    suspend fun products(inApp: List<String>, subs: List<String>): List<ProductInfo>
    /** Opens the store's purchase sheet. Returns null if it opened, otherwise a short reason. */
    fun launch(activity: Activity?, productId: String, subscription: Boolean): String?
    /** Everything currently owned, or null when the store couldn't be asked. */
    suspend fun owned(): List<OwnedPurchase>?
    fun close() {}
}

object NoBilling : BillingGateway {
    override val label = "none"
    override var onPurchases: ((List<OwnedPurchase>) -> Unit)? = null
    override suspend fun connect() = false
    override suspend fun products(inApp: List<String>, subs: List<String>) = emptyList<ProductInfo>()
    override fun launch(activity: Activity?, productId: String, subscription: Boolean) = "Purchases aren't available in this build."
    override suspend fun owned(): List<OwnedPurchase>? = null
}

/** Local pretend store for DEMO mode: everything "costs" a labelled demo price and nothing is charged. */
class DemoBilling(private val file: File) : BillingGateway {
    override val label = "demo (no real money)"
    override var onPurchases: ((List<OwnedPurchase>) -> Unit)? = null
    private val owned = mutableListOf<OwnedPurchase>()
    init {
        runCatching { JSONArray(file.readText()) }.getOrNull()?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { owned += OwnedPurchase(it.optString("id"), it.optBoolean("sub"), it.optString("token")) }
        }
    }
    override suspend fun connect() = true
    override suspend fun products(inApp: List<String>, subs: List<String>) =
        subs.map { ProductInfo(it, if (it == Products.PRO_YEARLY) "Vex Pro (yearly)" else "Vex Pro (monthly)", if (it == Products.PRO_YEARLY) "A\$29.99/yr (demo)" else "A\$3.99/mo (demo)", true) } +
            inApp.map { ProductInfo(it, it, "A\$1.99 (demo)", false) }
    override fun launch(activity: Activity?, productId: String, subscription: Boolean): String? {
        owned.removeAll { it.productId == productId }
        owned += OwnedPurchase(productId, subscription, "demo-$productId-${System.currentTimeMillis()}")
        save(); onPurchases?.invoke(owned.toList()); return null
    }
    override suspend fun owned(): List<OwnedPurchase> = owned.toList()
    fun reset() { owned.clear(); save() }
    private fun save() = runCatching {
        file.writeText(JSONArray().apply { owned.forEach { put(JSONObject().put("id", it.productId).put("sub", it.subscription).put("token", it.token)) } }.toString())
    }
}

/** Cached entitlements so purchases keep working offline. Stored in the app's private files only. */
class Entitlements(private val file: File?, private val clock: () -> Long = System::currentTimeMillis) {
    var pro = false; private set
    var proConfirmedAt = 0L; private set
    val packs = linkedSetOf<String>()
    var lastSync = 0L; private set

    init { load() }

    fun proValid(now: Long = clock()) = pro && now - proConfirmedAt < Tier.PRO_GRACE_MS

    /** Full answer from the store: replaces the cache (refunds and cancellations disappear). */
    @Synchronized fun replaceWith(owned: List<OwnedPurchase>) {
        val now = clock()
        val active = owned.filter { !it.pending }
        pro = active.any { it.subscription && it.productId in Products.SUBS }
        if (pro) proConfirmedAt = now
        packs.clear(); packs += active.filter { !it.subscription }.map { it.productId }
        lastSync = now; save()
    }

    /** A purchase that just completed (pending ones are ignored until they clear). */
    @Synchronized fun add(p: OwnedPurchase) {
        if (p.pending) return
        if (p.subscription && p.productId in Products.SUBS) { pro = true; proConfirmedAt = clock() }
        else if (!p.subscription) packs += p.productId
        save()
    }

    private fun load() {
        val o = file?.takeIf { it.exists() }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() } ?: return
        pro = o.optBoolean("pro"); proConfirmedAt = o.optLong("proAt"); lastSync = o.optLong("sync")
        o.optJSONArray("packs")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { Products.PACK_ID.matches(it) }?.let { packs += it } }
    }

    private fun save() {
        val f = file ?: return
        runCatching { f.writeText(JSONObject().put("pro", pro).put("proAt", proConfirmedAt).put("sync", lastSync).put("packs", JSONArray(packs.toList())).toString()) }
    }
}

/** Glue between a store, the cache and the rest of the app. All of it is a no-op in OFF / NONE. */
class Monetiser(
    val mode: BillingMode,
    private val gateway: BillingGateway,
    val entitlements: Entitlements,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile var available = false; private set
    @Volatile var lastMessage = ""; private set
    var onChange: (() -> Unit)? = null

    init {
        gateway.onPurchases = { list -> list.forEach { entitlements.add(it) }; onChange?.invoke() }
    }

    val gating get() = mode.gating
    val storeLabel get() = gateway.label

    /** The online brain is always free once the user supplies their own Gemini key. Pro gates memory, ideas and packs only. */
    fun allows(f: Feature): Boolean =
        f == Feature.ONLINE_BRAIN || !gating || entitlements.proValid(clock())
    fun notesLimit() = if (allows(Feature.EXTRA_MEMORY)) Tier.PRO_NOTES else Tier.FREE_NOTES
    fun ideasPerDay(): Int? = if (allows(Feature.UNLIMITED_IDEAS)) null else Tier.FREE_IDEAS_PER_DAY

    /** foss: every pack is free. play OFF: nothing is locked. Otherwise premium packs need Pro or their own purchase. */
    fun packUnlocked(premium: Boolean, productId: String?): Boolean =
        !premium || !gating || entitlements.proValid(clock()) || (productId != null && productId in entitlements.packs)

    fun status(): String = when (mode) {
        BillingMode.NONE -> "free software build: everything included"
        BillingMode.OFF -> "not on sale yet: everything unlocked"
        else -> (if (entitlements.proValid(clock())) "Vex Pro active" else "free tier") +
            (if (entitlements.packs.isNotEmpty()) " · ${entitlements.packs.size} pack${if (entitlements.packs.size == 1) "" else "s"} bought" else "") +
            (if (mode == BillingMode.DEMO) " · DEMO store, no real money" else "")
    }

    suspend fun products(packIds: List<String>): List<ProductInfo> {
        if (!gating) return emptyList()
        if (!connectQuietly()) return emptyList()
        return runCatching { gateway.products(packIds.filter { Products.PACK_ID.matches(it) }, Products.SUBS) }.getOrDefault(emptyList())
    }

    /** Ask the store what's owned. Keeps the cache if the store can't be reached. */
    suspend fun refresh(): String {
        if (!gating) return status()
        if (!connectQuietly()) { lastMessage = "Google Play isn't reachable right now, so I'm using your saved purchases."; return lastMessage }
        val owned = runCatching { gateway.owned() }.getOrNull()
        if (owned == null) { lastMessage = "Couldn't check purchases just now. Your saved purchases still work."; return lastMessage }
        entitlements.replaceWith(owned)
        onChange?.invoke()
        lastMessage = "Purchases restored: " + status() + "."
        return lastMessage
    }

    suspend fun restore(): String = if (!gating) "Nothing to restore: ${status()}." else refresh()

    fun buy(activity: Activity?, productId: String): String? {
        if (!gating) return "Nothing is for sale yet. Everything is already unlocked."
        val sub = productId in Products.SUBS
        if (!sub && !Products.PACK_ID.matches(productId)) return "That isn't a product I know."
        if (!available) return "Google Play billing isn't available on this phone right now. Try again later."
        return gateway.launch(activity, productId, sub)
    }

    private suspend fun connectQuietly(): Boolean {
        available = runCatching { gateway.connect() }.getOrDefault(false)
        return available
    }
}
