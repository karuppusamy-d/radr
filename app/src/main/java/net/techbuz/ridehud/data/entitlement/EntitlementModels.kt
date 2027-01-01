package net.techbuz.ridehud.data.entitlement

import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import kotlinx.coroutines.flow.StateFlow

enum class RideHudTier {
    FREE,
    PRO_SUBSCRIPTION,
    PRO_LIFETIME,
}

enum class DistributionChannel {
    FOSS,
    PLAY,
}

enum class ProFeature {
    UNLIMITED_REGION_DOWNLOADS,
    MONTHLY_MAP_UPDATES,
    ONLINE_STADIA_ROUTING,
    ONLINE_STADIA_SEARCH,
    CURVY_SCENIC_ROUTING,
    CHASE_RADAR_3D,
    THEME_STUDIO,
    TRIP_TEMPLATES,
    CLOUD_SYNC,

    // Joining is free. The server checks this when a ride is created.
    GROUP_RIDE_LEADING,
}

data class EntitlementState(
    val tier: RideHudTier,
    val channel: DistributionChannel,
    val billingAvailable: Boolean,
    val freeRegionQuota: Int = FREE_REGION_QUOTA,
    val freeMonthlyOnlineTrialQuota: Int = FREE_MONTHLY_ONLINE_TRIAL_QUOTA,
) {
    val isPro: Boolean
        get() = tier == RideHudTier.PRO_SUBSCRIPTION || tier == RideHudTier.PRO_LIFETIME

    // Lifetime unlocks offline/local Pro capabilities without covering ongoing cloud API or sync costs.
    fun hasAccess(feature: ProFeature): Boolean = when (tier) {
        RideHudTier.PRO_SUBSCRIPTION -> true
        RideHudTier.PRO_LIFETIME -> when (feature) {
            ProFeature.UNLIMITED_REGION_DOWNLOADS,
            ProFeature.MONTHLY_MAP_UPDATES,
            ProFeature.CURVY_SCENIC_ROUTING,
            ProFeature.CHASE_RADAR_3D,
            ProFeature.THEME_STUDIO,
            ProFeature.TRIP_TEMPLATES,
            -> true

            ProFeature.ONLINE_STADIA_ROUTING,
            ProFeature.ONLINE_STADIA_SEARCH,
            ProFeature.CLOUD_SYNC,
            ProFeature.GROUP_RIDE_LEADING,
            -> false
        }

        RideHudTier.FREE -> false
    }

    // Counts every template on the phone, so a rider who leaves Pro with more than the free number adds none until they delete some.
    fun mayAddTemplate(existing: Int): Boolean = hasAccess(ProFeature.TRIP_TEMPLATES) || existing < FREE_TEMPLATE_QUOTA

    companion object {
        const val FREE_REGION_QUOTA = 2
        const val FREE_TEMPLATE_QUOTA = 2
        const val FREE_MONTHLY_ONLINE_TRIAL_QUOTA = 15
    }
}

interface EntitlementRepository {
    val state: StateFlow<EntitlementState>
    suspend fun refresh(): Result<EntitlementState>
    val purchases: PurchaseController? get() = null
    fun purchaseHeaders(expectedSubject: String): BackendProxyAuthHeaders = BackendProxyAuthHeaders()
}
