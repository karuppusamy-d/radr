package com.radr.app.data.entitlement

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// FOSS flavor intentionally excludes proprietary Google Play Billing libraries and stays GPLv3-pure.
class FossEntitlementRepository : EntitlementRepository {
    private val mutableState = MutableStateFlow(
        EntitlementState(
            tier = RadrTier.FREE,
            channel = DistributionChannel.FOSS,
            billingAvailable = false,
        ),
    )

    override val state: StateFlow<EntitlementState> = mutableState.asStateFlow()

    override suspend fun refresh(): Result<EntitlementState> = Result.success(mutableState.value)
}

object EntitlementRepositoryFactory {
    fun create(@Suppress("UNUSED_PARAMETER") context: Context): EntitlementRepository = FossEntitlementRepository()
}
