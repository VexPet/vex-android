package app.vex.pet

import android.app.Activity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Stands in for Google Play Billing: no network, no money. */
class FakeBillingClient(var up: Boolean = true) : BillingGateway {
    override val label = "fake"
    override var onPurchases: ((List<OwnedPurchase>) -> Unit)? = null
    val owned = mutableListOf<OwnedPurchase>()
    var ownedFails = false
    val launched = mutableListOf<String>()
    override suspend fun connect() = up
    override suspend fun products(inApp: List<String>, subs: List<String>) =
        subs.map { ProductInfo(it, "Vex Pro", "A\$3.99", true) } + inApp.map { ProductInfo(it, it, "A\$1.99", false) }
    override fun launch(activity: Activity?, productId: String, subscription: Boolean): String? {
        launched += productId
        val p = OwnedPurchase(productId, subscription, "tok-$productId")
        owned += p; onPurchases?.invoke(listOf(p)); return null
    }
    override suspend fun owned(): List<OwnedPurchase>? = if (ownedFails) null else owned.toList()
}

class MonetiseTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_800_000_000_000L
    private fun mon(mode: BillingMode, fake: BillingGateway = FakeBillingClient(), dir: java.io.File = tmp.newFolder()) =
        Monetiser(mode, fake, Entitlements(java.io.File(dir, "ent.json")) { now }) { now }

    @Test fun offModeUnlocksEverythingAndNeverCallsTheStore() = runBlocking {
        val fake = FakeBillingClient()
        val m = mon(BillingMode.OFF, fake)
        Feature.values().forEach { assertTrue(m.allows(it)) }
        assertTrue(m.packUnlocked(true, "pack_x1")); assertEquals(Tier.PRO_NOTES, m.notesLimit()); assertNull(m.ideasPerDay())
        assertNotNull(m.buy(null, Products.PRO_MONTHLY)); assertTrue(fake.launched.isEmpty())
        assertTrue(m.products(listOf("pack_x1")).isEmpty())
        assertTrue(m.restore().startsWith("Nothing to restore"))
    }

    @Test fun fossNoneModeHasAllPacksFree() {
        val m = mon(BillingMode.NONE)
        assertTrue(m.packUnlocked(true, "pack_paid")); assertTrue(m.allows(Feature.ONLINE_BRAIN))
        assertEquals("free software build: everything included", m.status())
    }

    @Test fun liveFreeTierLocksProFeatures() = runBlocking {
        val m = mon(BillingMode.LIVE)
        m.refresh()
        assertTrue(m.allows(Feature.ONLINE_BRAIN))  // always free with your own key
        assertFalse(m.allows(Feature.EXTRA_MEMORY)); assertFalse(m.allows(Feature.UNLIMITED_IDEAS)); assertFalse(m.allows(Feature.PREMIUM_PACKS))
        assertEquals(Tier.FREE_NOTES, m.notesLimit()); assertEquals(Tier.FREE_IDEAS_PER_DAY, m.ideasPerDay())
        assertFalse(m.packUnlocked(true, "pack_neon_reef")); assertTrue(m.packUnlocked(false, null))
    }

    @Test fun buyingProAndAPack() = runBlocking {
        val fake = FakeBillingClient(); val m = mon(BillingMode.LIVE, fake)
        var changes = 0; m.onChange = { changes++ }
        m.refresh()
        assertNull(m.buy(null, "pack_neon_reef"))
        assertTrue(m.packUnlocked(true, "pack_neon_reef")); assertFalse(m.packUnlocked(true, "pack_other"))
        assertTrue(m.allows(Feature.ONLINE_BRAIN)); assertFalse(m.allows(Feature.EXTRA_MEMORY))
        assertNull(m.buy(null, Products.PRO_MONTHLY))
        assertTrue(m.allows(Feature.EXTRA_MEMORY)); assertTrue(m.packUnlocked(true, "pack_other"))
        assertTrue(changes >= 2)
        assertNotNull(m.buy(null, "not a product"))
    }

    @Test fun restoreAfterReinstallAndRefunds() = runBlocking {
        val fake = FakeBillingClient()
        fake.owned += OwnedPurchase("pack_a1", false, "t1"); fake.owned += OwnedPurchase(Products.PRO_YEARLY, true, "t2")
        val m = mon(BillingMode.LIVE, fake)
        assertTrue(m.restore().startsWith("Purchases restored"))
        assertTrue(m.entitlements.proValid()); assertTrue("pack_a1" in m.entitlements.packs)
        fake.owned.clear() // refunded / cancelled
        m.refresh()
        assertFalse(m.entitlements.proValid()); assertTrue(m.entitlements.packs.isEmpty())
    }

    @Test fun billingUnavailableKeepsCachedPurchases() = runBlocking {
        val dir = tmp.newFolder()
        val fake = FakeBillingClient(); fake.owned += OwnedPurchase(Products.PRO_MONTHLY, true, "t")
        mon(BillingMode.LIVE, fake, dir).refresh()
        val offline = mon(BillingMode.LIVE, FakeBillingClient(up = false), dir) // new process, Play unreachable
        assertTrue(offline.refresh().contains("saved purchases"))
        assertTrue(offline.allows(Feature.EXTRA_MEMORY))
        assertNotNull(offline.buy(null, Products.PRO_MONTHLY)) // graceful message, no crash
        val broken = FakeBillingClient().apply { ownedFails = true }
        val m2 = mon(BillingMode.LIVE, broken, dir)
        assertTrue(m2.refresh().contains("saved purchases")); assertTrue(m2.allows(Feature.EXTRA_MEMORY))
    }

    @Test fun proPausesIfPlayCantConfirmForTooLong() = runBlocking {
        val dir = tmp.newFolder()
        val fake = FakeBillingClient(); fake.owned += OwnedPurchase(Products.PRO_MONTHLY, true, "t")
        mon(BillingMode.LIVE, fake, dir).refresh()
        now += Tier.PRO_GRACE_MS + 1
        val later = mon(BillingMode.LIVE, FakeBillingClient(up = false), dir)
        assertFalse(later.allows(Feature.EXTRA_MEMORY)); assertFalse(later.allows(Feature.UNLIMITED_IDEAS)); assertFalse(later.allows(Feature.PREMIUM_PACKS))
        assertTrue(later.allows(Feature.ONLINE_BRAIN))
    }

    @Test fun pendingPurchasesDontUnlock() {
        val e = Entitlements(null) { now }
        e.add(OwnedPurchase("pack_x1", false, "t", pending = true)); assertTrue(e.packs.isEmpty())
        e.replaceWith(listOf(OwnedPurchase(Products.PRO_MONTHLY, true, "t", pending = true))); assertFalse(e.proValid())
    }

    @Test fun demoStoreIsLocalAndLabelled() = runBlocking {
        val f = java.io.File(tmp.newFolder(), "demo.json")
        val m = Monetiser(BillingMode.DEMO, DemoBilling(f), Entitlements(null) { now }) { now }
        assertTrue(m.products(emptyList()).all { it.price.contains("demo") })
        assertNull(m.buy(null, Products.PRO_MONTHLY)); assertTrue(m.allows(Feature.EXTRA_MEMORY))
        assertTrue(m.status().contains("DEMO"))
        assertEquals(1, DemoBilling(f).owned().size)
    }

    @Test fun onlineBrainIsFreeWithYourOwnKey() = runBlocking {
        val b = OnlineBrain(FakeConfig(), GeminiClient(FakeTransport(okJson("hello from gemini"))), FixedBrain("offline"))
        val live = mon(BillingMode.LIVE)
        assertTrue(live.allows(Feature.ONLINE_BRAIN)); assertFalse(live.allows(Feature.EXTRA_MEMORY))
        assertTrue(b.active)
        assertFalse(b.status().contains("Vex Pro"))
        assertEquals("hello from gemini", b.reply("hi", BrainContext("Vex", "", emptyList(), emptyList())))
    }

    @Test fun notesCapNeverDeletesWhatYouHave() {
        val s = Store(tmp.newFolder()) { now }
        s.maxNotes = 5
        repeat(8) { s.addNote("n$it") }
        assertEquals(5, s.notes.size)
        s.maxNotes = 10; repeat(8) { s.addNote("m$it") }; assertEquals(10, s.notes.size)
        s.maxNotes = 5; s.addNote("after lapse")
        assertEquals(10, s.notes.size); assertEquals("after lapse", s.notes.last().text)
    }

    @Test fun freeTierIdeaCap() = runBlocking {
        val dir = tmp.newFolder(); val store = Store(dir) { now }
        val ideas = IdeaManager(dir, store) { now }
        ideas.dailyCap = { 2 }
        assertTrue(ideas.fromUserText("catchphrase One", null) is ProposeResult.Added)
        assertTrue(ideas.fromUserText("catchphrase Two", null) is ProposeResult.Added)
        val r = ideas.fromUserText("catchphrase Three", null)
        assertTrue(r is ProposeResult.Refused && r.reason.contains("Vex Pro"))
        now += 86_400_000L
        assertTrue(ideas.fromUserText("catchphrase Three", null) is ProposeResult.Added)
        ideas.dailyCap = { null }
        repeat(4) { assertTrue(ideas.fromUserText("catchphrase More $it", null) is ProposeResult.Added) }
    }
}
