package app.nearby.platform

import android.app.Activity
import android.content.Context
import app.nearby.BuildConfig
import app.nearby.core.data.repository.PremiumRepository
import com.android.billingclient.api.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class PlanOffer(val basePlanId: String, val price: String, val offerToken: String, val period: String)

sealed interface BillingState {
    data object Connecting : BillingState
    data class Ready(val offers: List<PlanOffer>) : BillingState
    data class Unavailable(val reason: String) : BillingState
    data object Purchasing : BillingState
    data object Verifying : BillingState
    data object Purchased : BillingState
    data class Failed(val message: String) : BillingState
}

/**
 * Google Play Billing for the "nearby_premium" subscription (base plans "monthly" and "annual").
 * Entitlement is granted ONLY by the server after it verifies the purchase token with Google.
 */
@Singleton
class BillingManager @Inject constructor(@ApplicationContext private val context: Context, private val premium: PremiumRepository, private val analytics: Analytics) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow<BillingState>(BillingState.Connecting)
    val state: StateFlow<BillingState> = _state
    private var details: ProductDetails? = null

    private val client: BillingClient = BillingClient.newBuilder(context)
        .setListener { result, purchases -> onPurchases(result, purchases) }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    fun connect() {
        if (client.isReady) { loadProducts(); return }
        _state.value = BillingState.Connecting
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) { loadProducts(); restore() }
                else _state.value = BillingState.Unavailable("Google Play billing isn't available on this device.")
            }
            override fun onBillingServiceDisconnected() {}
        })
    }

    private fun loadProducts() {
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(QueryProductDetailsParams.Product.newBuilder()
            .setProductId(BuildConfig.PREMIUM_PRODUCT_ID).setProductType(BillingClient.ProductType.SUBS).build())).build()
        client.queryProductDetailsAsync(params) { result, res ->
            val d = res.productDetailsList.firstOrNull()
            if (result.responseCode != BillingClient.BillingResponseCode.OK || d == null) {
                _state.value = BillingState.Unavailable("Premium isn't available in this build yet. It appears once the subscription is published on Google Play.")
                return@queryProductDetailsAsync
            }
            details = d
            _state.value = BillingState.Ready(d.subscriptionOfferDetails.orEmpty().map { o ->
                val phase = o.pricingPhases.pricingPhaseList.last()
                PlanOffer(o.basePlanId, phase.formattedPrice, o.offerToken, phase.billingPeriod)
            })
        }
    }

    fun buy(activity: Activity, offer: PlanOffer, userId: String) {
        val d = details ?: return
        _state.value = BillingState.Purchasing
        val flow = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(d).setOfferToken(offer.offerToken).build()))
            .setObfuscatedAccountId(userId.hashCode().toString())   // fraud signal, not the raw id
            .build()
        client.launchBillingFlow(activity, flow)
    }

    private fun onPurchases(result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> purchases.orEmpty().forEach { verify(it) }
            BillingClient.BillingResponseCode.USER_CANCELED -> loadProducts()
            else -> _state.value = BillingState.Failed("The purchase didn't go through (${result.debugMessage.ifBlank { "code ${result.responseCode}" }}).")
        }
    }

    private fun verify(p: Purchase) {
        if (p.purchaseState != Purchase.PurchaseState.PURCHASED) return
        _state.value = BillingState.Verifying
        scope.launch {
            val ok = runCatching { premium.verify(p.products.first(), p.purchaseToken) }.getOrDefault(false)
            if (ok && !p.isAcknowledged) acknowledge(p.purchaseToken)
            _state.value = if (ok) BillingState.Purchased.also { analytics.track("subscription_started", mapOf("plan" to p.products.first())) }
                else BillingState.Failed("We couldn't confirm your purchase yet. It will be restored automatically.")
        }
    }

    private suspend fun acknowledge(token: String) = suspendCancellableCoroutine { cont ->
        client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()) { cont.resume(it) }
    }

    /** Re-verifies existing subscriptions (new device, reinstall). */
    fun restore() {
        client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()) { _, list -> list.forEach { verify(it) } }
    }

    fun manageSubscriptionUrl() = "https://play.google.com/store/account/subscriptions?sku=${BuildConfig.PREMIUM_PRODUCT_ID}&package=${context.packageName}"
}
