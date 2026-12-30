package net.techbuz.ridehud.data.entitlement

import android.app.Activity
import kotlinx.coroutines.flow.StateFlow

data class StoreOffer(
    val productId: String,
    val tier: RideHudTier,
    val formattedPrice: String,
    val billingPeriod: String? = null,
    val basePlanId: String? = null,
)

// FAILED means that Play did not complete a checkout, UNVERIFIED that a purchase exists which could not be checked.
enum class PurchaseStatus { IDLE, LAUNCHED, PENDING, VERIFIED, UNVERIFIED, CANCELED, FAILED }

interface PurchaseController {
    val status: StateFlow<PurchaseStatus>
    suspend fun offers(): Result<List<StoreOffer>>

    // A successful launch opens Play checkout. Only verified repository state unlocks features.
    suspend fun purchase(activity: Activity, offer: StoreOffer): Result<Unit>
    suspend fun restore(): Result<EntitlementState>

    // Once the rider has seen that a checkout was canceled or failed. A purchase that waits or is unverified is kept.
    fun forgetOutcome()
}
