package app.vex.pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** foss (F-Droid) build: no Google / proprietary classes on the classpath at all. */
class FlavorSeparationTest {
    private fun present(cls: String) = runCatching { Class.forName(cls) }.isSuccess

    @Test fun fossHasNoProprietaryLibraries() {
        assertEquals("foss", Flavor.ID)
        assertEquals("foss", BuildConfig.FLAVOR)
        assertEquals("app.vex.pet.foss", BuildConfig.APPLICATION_ID.removeSuffix(".laptoptest"))
        assertTrue(BuildConfig.VERSION_NAME.endsWith("-foss"))
        assertEquals(BillingMode.NONE, BillingMode.of(BuildConfig.BILLING_MODE))
        for (c in listOf("com.google.mlkit.genai.prompt.Generation", "com.android.billingclient.api.BillingClient",
                "com.google.android.gms.common.GoogleApiAvailability", "com.google.firebase.FirebaseApp", "app.vex.pet.NanoBrain", "app.vex.pet.PlayBilling"))
            assertFalse("$c must not be in the foss build", present(c))
    }

    @Test fun fossDefaultsToTheOfflineBrainAndFreePacks() {
        assertTrue(Flavor.deviceBrain(RuleBrain()) is OfflineDeviceBrain)
        assertSame(NoBilling, Flavor.billing(null, BillingMode.LIVE))
        assertTrue(Flavor.ALL_PACKS_FREE)
        val m = Monetiser(BillingMode.of(BuildConfig.BILLING_MODE), NoBilling, Entitlements(null))
        assertTrue(m.packUnlocked(true, "pack_anything")); assertTrue(m.allows(Feature.PREMIUM_PACKS))
    }
}
