package app.vex.pet

import android.content.Context

/**
 * foss (F-Droid) build: no Google Play services, ML Kit, AICore/Gemini Nano, billing or any other proprietary
 * library. Rule-based offline brain by default. The optional Gemini online brain is plain HTTPS with the user's
 * own key and is OFF until they add one (F-Droid anti-feature: NonFreeNet). Every pack is free.
 */
object Flavor {
    const val ID = "foss"
    const val ALL_PACKS_FREE = true
    /** "Support Vex" tip link. Placeholder until the owner picks Liberapay / Ko-fi (see MONETISATION.md). */
    const val SUPPORT_URL = ""

    fun deviceBrain(fallback: Brain): DeviceBrain = OfflineDeviceBrain(fallback)

    @Suppress("UNUSED_PARAMETER")
    fun billing(ctx: Context?, mode: BillingMode): BillingGateway = NoBilling
}
