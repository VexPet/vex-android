package app.vex.pet

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Real Google Play Billing (used only when BILLING_MODE = live). One-time products for paid packs, one
 * subscription for Vex Pro. Purchases are acknowledged so Google doesn't refund them after 3 days.
 * No server: entitlements are cached on the phone (see Entitlements). Never constructed in OFF mode.
 */
class PlayBilling(context: Context) : BillingGateway {
    override val label = "Google Play"
    override var onPurchases: ((List<OwnedPurchase>) -> Unit)? = null
    private val details = HashMap<String, ProductDetails>()

    private val client: BillingClient = BillingClient.newBuilder(context)
        .setListener { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
                onPurchases?.invoke(purchases.flatMap { map(it) })
                purchases.forEach { ackLater(it) }
            }
        }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    override suspend fun connect(): Boolean {
        if (client.isReady) return true
        return suspendCancellableCoroutine { cont ->
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (cont.isActive) cont.resume(result.responseCode == BillingClient.BillingResponseCode.OK)
                }
                override fun onBillingServiceDisconnected() { if (cont.isActive) cont.resume(false) }
            })
        }
    }

    override suspend fun products(inApp: List<String>, subs: List<String>): List<ProductInfo> {
        val out = mutableListOf<ProductInfo>()
        for ((type, ids) in listOf(BillingClient.ProductType.INAPP to inApp, BillingClient.ProductType.SUBS to subs)) {
            if (ids.isEmpty()) continue
            val params = QueryProductDetailsParams.newBuilder().setProductList(ids.map {
                QueryProductDetailsParams.Product.newBuilder().setProductId(it).setProductType(type).build()
            }).build()
            val r = client.queryProductDetails(params)
            if (r.billingResult.responseCode != BillingClient.BillingResponseCode.OK) continue
            r.productDetailsList.orEmpty().forEach { d ->
                details[d.productId] = d
                val price = if (type == BillingClient.ProductType.SUBS)
                    d.subscriptionOfferDetails?.firstOrNull()?.pricingPhases?.pricingPhaseList?.lastOrNull()?.formattedPrice ?: "?"
                else d.oneTimePurchaseOfferDetails?.formattedPrice ?: "?"
                out += ProductInfo(d.productId, d.name, price, type == BillingClient.ProductType.SUBS)
            }
        }
        return out
    }

    override fun launch(activity: Activity?, productId: String, subscription: Boolean): String? {
        val act = activity ?: return "Open Vex first."
        val d = details[productId] ?: return "That product isn't available from Google Play yet."
        val p = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(d)
        if (subscription) p.setOfferToken(d.subscriptionOfferDetails?.firstOrNull()?.offerToken ?: return "No subscription offer is set up yet.")
        val r = client.launchBillingFlow(act, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(p.build())).build())
        return if (r.responseCode == BillingClient.BillingResponseCode.OK) null else "Google Play couldn't start the purchase (${r.responseCode})."
    }

    override suspend fun owned(): List<OwnedPurchase>? {
        val all = mutableListOf<OwnedPurchase>()
        for (type in listOf(BillingClient.ProductType.INAPP, BillingClient.ProductType.SUBS)) {
            val r = client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build())
            if (r.billingResult.responseCode != BillingClient.BillingResponseCode.OK) return null
            r.purchasesList.forEach { p -> all += map(p, type == BillingClient.ProductType.SUBS); ack(p) }
        }
        return all
    }

    private fun map(p: Purchase, sub: Boolean? = null): List<OwnedPurchase> = p.products.map { id ->
        OwnedPurchase(id, sub ?: (id in Products.SUBS), p.purchaseToken, pending = p.purchaseState != Purchase.PurchaseState.PURCHASED)
    }

    private suspend fun ack(p: Purchase) {
        if (p.purchaseState == Purchase.PurchaseState.PURCHASED && !p.isAcknowledged)
            runCatching { client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()) }
    }

    private fun ackLater(p: Purchase) {
        if (p.purchaseState == Purchase.PurchaseState.PURCHASED && !p.isAcknowledged)
            client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()) { }
    }

    override fun close() { runCatching { client.endConnection() } }
}
