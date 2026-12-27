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

enum class PurchaseStatus { IDLE, LAUNCHED, PENDING, VERIFIED, CANCELED, FAILED }

interface PurchaseController {
    val status: StateFlow<PurchaseStatus>
    suspend fun offers(): Result<List<StoreOffer>>

    // A successful launch opens Play checkout. Only verified repository state unlocks features.
    suspend fun purchase(activity: Activity, offer: StoreOffer): Result<Unit>
    suspend fun restore(): Result<EntitlementState>
}
