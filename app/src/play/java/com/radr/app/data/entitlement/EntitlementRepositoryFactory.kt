package com.radr.app.data.entitlement

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Play flavor seam for Milestone 6 Google Play Billing and server-verified Pro entitlement sync.
class PlayEntitlementRepository(@Suppress("UNUSED_PARAMETER") private val context: Context) : EntitlementRepository {
    private val mutableState = MutableStateFlow(
        EntitlementState(
            tier = RadrTier.FREE,
            channel = DistributionChannel.PLAY,
            billingAvailable = true,
        ),
    )

    override val state: StateFlow<EntitlementState> = mutableState.asStateFlow()

    override suspend fun refresh(): Result<EntitlementState> = Result.success(mutableState.value)
}

object EntitlementRepositoryFactory {
    fun create(context: Context): EntitlementRepository = PlayEntitlementRepository(context.applicationContext)
}
