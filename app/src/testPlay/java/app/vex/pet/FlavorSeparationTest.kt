package app.vex.pet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** play build: proprietary pieces present, monetisation OFF by default. */
class FlavorSeparationTest {
    private fun present(cls: String) = runCatching { Class.forName(cls) }.isSuccess

    @Test fun playHasNanoAndBillingButMonetisationIsOff() {
        assertEquals("play", Flavor.ID)
        assertEquals("play", BuildConfig.FLAVOR)
        assertEquals("app.vex.pet", BuildConfig.APPLICATION_ID.removeSuffix(".laptoptest"))
        assertEquals("off", BuildConfig.BILLING_MODE)
        assertEquals(BillingMode.OFF, BillingMode.of(BuildConfig.BILLING_MODE))
        assertTrue(present("com.google.mlkit.genai.prompt.Generation"))
        assertTrue(present("com.android.billingclient.api.BillingClient"))
        assertTrue(Flavor.deviceBrain(RuleBrain()) is NanoBrain)
        assertSame(NoBilling, Flavor.billing(null, BillingMode.OFF))
        assertFalse(Flavor.ALL_PACKS_FREE)
    }
}
