package app.vex.pet

import android.content.Context
import java.io.File

/** play build: Gemini Nano on-device brain + Google Play Billing (billing OFF until the Play Console exists). */
object Flavor {
    const val ID = "play"
    const val ALL_PACKS_FREE = false
    /** foss shows a tip link instead of billing; play has none. */
    const val SUPPORT_URL = ""

    fun deviceBrain(fallback: Brain): DeviceBrain = NanoBrain(fallback)

    fun billing(ctx: Context?, mode: BillingMode): BillingGateway = when (mode) {
        BillingMode.LIVE -> PlayBilling(requireNotNull(ctx).applicationContext)
        BillingMode.DEMO -> DemoBilling(File(requireNotNull(ctx).filesDir, "demo-billing.json"))
        else -> NoBilling
    }
}
