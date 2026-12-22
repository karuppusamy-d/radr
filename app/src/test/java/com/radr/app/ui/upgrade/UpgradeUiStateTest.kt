package com.radr.app.ui.upgrade

import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.ProFeature
import com.radr.app.data.entitlement.RadrTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpgradeUiStateTest {
    private val free = EntitlementState(RadrTier.FREE, DistributionChannel.PLAY, true)
    private val lifetime = free.copy(tier = RadrTier.PRO_LIFETIME)
    private val subscription = free.copy(tier = RadrTier.PRO_SUBSCRIPTION)
    private val calls = mutableListOf<String>()
    private val offline = UpgradeOption(RadrTier.PRO_LIFETIME, "price A", null) { calls += "offline" }
    private val monthly = UpgradeOption(RadrTier.PRO_SUBSCRIPTION, "price B", "P1M") { calls += "monthly" }
    private val yearly = monthly.copy(billingPeriod = "P1Y", onPurchase = { calls += "yearly" })
    private val store = UpgradeUiState(
        options = listOf(offline, monthly, yearly),
        onLoadOffers = { calls += "offers" },
        onRestore = { calls += "restore" },
    )

    @Test
    fun honorUnlockAffectsOnlyStudioAndPaidTiersBypassPrompt() {
        assertFalse(free.canEnterStudio(false))
        assertTrue(free.canEnterStudio(true))
        assertFalse(free.hasAccess(ProFeature.CURVY_SCENIC_ROUTING))
        assertTrue(lifetime.canEnterStudio(false))
        assertTrue(subscription.canEnterStudio(false))
    }

    @Test
    fun usesExactOfferAndStoreTermsAndWaitsForRepositoryAccess() {
        val state = store.forAccess(free)
        assertEquals(listOf("price A once", "price B per month", "price B per year"), state.options.map { it.terms })
        state.onLoadOffers!!.invoke()
        state.options.last().onPurchase()
        state.onRestore!!.invoke()
        assertEquals(listOf("offers", "yearly", "restore"), calls)
        assertEquals(store.options, store.forAccess(free).options)
        assertEquals(listOf(monthly, yearly), store.forAccess(lifetime).options)
        assertTrue(store.forAccess(subscription).options.isEmpty())
    }

    @Test
    fun missingOrUnknownTermsCannotBePurchasedButRestoreStillWorks() {
        val invalid = listOf(
            monthly.copy(formattedPrice = " "), monthly.copy(billingPeriod = null),
            monthly.copy(billingPeriod = "P0M"), monthly.copy(billingPeriod = "invalid"),
            offline.copy(billingPeriod = "P1M"), offline.copy(tier = RadrTier.FREE),
        )
        val state = store.copy(options = invalid).forAccess(free)
        assertTrue(state.options.isEmpty())
        assertTrue(state.message!!.contains("unavailable"))
        state.onRestore!!.invoke()
        assertEquals(listOf("restore"), calls)
        assertEquals("price B every 3 months", monthly.copy(billingPeriod = "P3M").terms)
    }

    @Test
    fun unavailableLoadingOrPendingStatesSuppressActions() {
        val states = listOf(
            store.forAccess(free.copy(channel = DistributionChannel.FOSS)),
            store.forAccess(free.copy(billingAvailable = false)),
            store.copy(loading = true).forAccess(free),
            store.copy(busy = true, message = "Pending").forAccess(free),
            UpgradeUiState().forAccess(free),
        )
        for (state in states) {
            assertTrue(state.options.isEmpty())
            assertNull(state.onRestore)
            assertNull(state.onLoadOffers)
            assertFalse(state.message.isNullOrBlank())
        }
        assertEquals("Pending", states[3].message)
        assertTrue(calls.isEmpty())
    }
}
