package net.techbuz.ridehud.data.entitlement

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.AppLocales
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal class Receipt(val productId: String, val tier: RideHudTier, val token: String, val pending: Boolean)

internal interface PlayStore {
    var onUpdate: (PurchaseStatus) -> Unit
    suspend fun offers(): List<StoreOffer>
    suspend fun owned(): List<Receipt>
    suspend fun checkout(activity: Activity, offer: StoreOffer, owner: String, isCurrent: () -> Boolean)
}

internal suspend fun <T : Any> awaitPlay(context: Context? = null, start: ((BillingResult, T) -> Unit) -> Unit): T {
    val localized = context?.let(AppLocales::localizedContext)
    val (result, value) = withTimeoutOrNull(20_000) {
        suspendCancellableCoroutine<Pair<BillingResult, T>> { continuation ->
            val delivered = AtomicBoolean()
            start { result, value ->
                if (delivered.compareAndSet(false, true)) continuation.resume(result to value)
            }
        }
    } ?: error(localized?.getString(R.string.billing_timed_out) ?: "Google Play timed out")
    check(result.responseCode == BillingResponseCode.OK) {
        localized?.getString(R.string.billing_unavailable) ?: "Google Play unavailable"
    }
    return value
}

internal class GooglePlayStore(
    context: Context,
    subscriptions: Set<String>,
    lifetime: Set<String>,
) : PlayStore {
    private val appContext = context.applicationContext
    private val products = mapOf(ProductType.SUBS to subscriptions, ProductType.INAPP to lifetime)
        .filterValues { it.isNotEmpty() }
    override var onUpdate: (PurchaseStatus) -> Unit = {}
    private val connection = Mutex()
    private val client = BillingClient.newBuilder(context)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .setListener { result, purchases ->
            val pending = purchases.orEmpty().any { it.purchaseState == Purchase.PurchaseState.PENDING }
            onUpdate(
                when (result.responseCode) {
                    BillingResponseCode.USER_CANCELED -> PurchaseStatus.CANCELED
                    BillingResponseCode.ITEM_ALREADY_OWNED -> PurchaseStatus.IDLE
                    BillingResponseCode.OK -> if (pending) PurchaseStatus.PENDING else PurchaseStatus.IDLE
                    else -> PurchaseStatus.FAILED
                },
            )
        }.build()

    private suspend fun connect() = connection.withLock {
        if (client.isReady) return@withLock
        awaitPlay<Unit>(appContext) { done ->
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) = done(result, Unit)
                override fun onBillingServiceDisconnected() = Unit
            })
        }
    }

    override suspend fun owned(): List<Receipt> {
        connect()
        return products.flatMap { (type, ids) ->
            val params = QueryPurchasesParams.newBuilder().setProductType(type).build()
            val purchases = awaitPlay<List<Purchase>>(appContext) { done ->
                client.queryPurchasesAsync(params) { result, list -> done(result, list) }
            }
            purchases.mapNotNull { purchase ->
                val id = purchase.productsList.singleOrNull()?.productId ?: return@mapNotNull null
                if (id !in ids || purchase.purchaseToken.isBlank() || purchase.isSuspended) return@mapNotNull null
                val pending = when (purchase.purchaseState) {
                    Purchase.PurchaseState.PENDING -> true
                    Purchase.PurchaseState.PURCHASED -> false
                    else -> return@mapNotNull null
                }
                val tier = if (type == ProductType.SUBS) RideHudTier.PRO_SUBSCRIPTION else RideHudTier.PRO_LIFETIME
                Receipt(id, tier, purchase.purchaseToken, pending)
            }
        }
    }

    private class Option(val offer: StoreOffer, val details: ProductDetails, val token: String?)

    private suspend fun options(): List<Option> {
        connect()
        return products.flatMap { (type, ids) ->
            val params = QueryProductDetailsParams.newBuilder().setProductList(ids.map { id ->
                QueryProductDetailsParams.Product.newBuilder().setProductId(id).setProductType(type).build()
            }).build()
            val details = awaitPlay<List<ProductDetails>>(appContext) { done ->
                client.queryProductDetailsAsync(params) { result, data -> done(result, data.productDetailsList) }
            }
            details.filter { it.productType == type && it.productId in ids }.flatMap { product ->
                if (type == ProductType.SUBS) subscriptions(product) else oneTime(product)
            }
        }
    }

    // A single price and period cannot describe introductory, prepaid or installment terms.
    private fun subscriptions(product: ProductDetails) = product.subscriptionOfferDetails.orEmpty().mapNotNull { plan ->
        val phase = plan.pricingPhases.pricingPhaseList.singleOrNull() ?: return@mapNotNull null
        if (plan.offerId != null || plan.installmentPlanDetails != null ||
            phase.recurrenceMode != ProductDetails.RecurrenceMode.INFINITE_RECURRING
        ) return@mapNotNull null
        val offer = StoreOffer(
            product.productId, RideHudTier.PRO_SUBSCRIPTION, phase.formattedPrice, phase.billingPeriod, plan.basePlanId,
        )
        Option(offer, product, plan.offerToken)
    }

    private fun oneTime(product: ProductDetails) = product.oneTimePurchaseOfferDetailsList.orEmpty()
        .filter { it.offerId == null && it.rentalDetails == null && it.preorderDetails == null }
        .take(1).map {
            Option(StoreOffer(product.productId, RideHudTier.PRO_LIFETIME, it.formattedPrice), product, it.offerToken)
        }

    override suspend fun offers() = options().map { it.offer }

    override suspend fun checkout(activity: Activity, offer: StoreOffer, owner: String, isCurrent: () -> Boolean) {
        // Require a fresh exact quote so a stale price or offer token cannot launch checkout.
        val option = options().single { it.offer == offer }
        val details = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(option.details)
        option.token?.takeIf { it.isNotBlank() }?.let { details.setOfferToken(it) }
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(details.build()))
            .setObfuscatedAccountId(owner)
            .build()
        withContext(Dispatchers.Main.immediate) {
            check(isCurrent() && !activity.isFinishing && !activity.isDestroyed)
            val result = client.launchBillingFlow(activity, params)
            if (result.responseCode == BillingResponseCode.ITEM_ALREADY_OWNED) onUpdate(PurchaseStatus.IDLE)
            else check(result.responseCode == BillingResponseCode.OK) {
                AppLocales.localizedContext(appContext).getString(R.string.billing_checkout_failed)
            }
        }
    }
}
