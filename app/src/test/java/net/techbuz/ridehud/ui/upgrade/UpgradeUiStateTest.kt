package net.techbuz.ridehud.ui.upgrade

import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.entitlement.RideHudTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpgradeUiStateTest {
    private val free = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true)
    private val lifetime = free.copy(tier = RideHudTier.PRO_LIFETIME)
    private val subscription = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
    private val calls = mutableListOf<String>()
    private val offline = UpgradeOption(RideHudTier.PRO_LIFETIME, "price A", null) { calls += "offline" }
    private val monthly = UpgradeOption(RideHudTier.PRO_SUBSCRIPTION, "price B", "P1M") { calls += "monthly" }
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
        assertEquals(
            listOf(BillingTerms.Once, BillingTerms.Recurring(1, BillingUnit.MONTH), BillingTerms.Recurring(1, BillingUnit.YEAR)),
            state.options.map { it.billingTerms },
        )
        state.onLoadOffers!!.invoke()
        state.options.last().onPurchase()
        state.onRestore!!.invoke()
        assertEquals(listOf("offers", "yearly", "restore"), calls)
        assertEquals(store.options, store.forAccess(free).options)
        assertEquals(listOf(monthly, yearly), store.forAccess(lifetime).options)
        assertTrue(store.forAccess(subscription).options.isEmpty())
        assertNull(store.forAccess(subscription).onLoadOffers)
        assertTrue(store.forAccess(subscription).onRestore != null)
    }

    @Test
    fun missingOrUnknownTermsCannotBePurchasedButRestoreStillWorks() {
        val invalid = listOf(
            monthly.copy(formattedPrice = " "), monthly.copy(billingPeriod = null),
            monthly.copy(billingPeriod = "P0M"), monthly.copy(billingPeriod = "invalid"),
            offline.copy(billingPeriod = "P1M"), offline.copy(tier = RideHudTier.FREE),
        )
        val state = store.copy(options = invalid).forAccess(free)
        assertTrue(state.options.isEmpty())
        assertEquals(R.string.upgrade_prices_unavailable, state.messageRes)
        state.onRestore!!.invoke()
        assertEquals(listOf("restore"), calls)
        assertEquals(BillingTerms.Recurring(3, BillingUnit.MONTH), monthly.copy(billingPeriod = "P3M").billingTerms)
    }

    @Test
    fun unavailableLoadingOrPendingStatesSuppressActions() {
        val states = listOf(
            store.forAccess(free.copy(channel = DistributionChannel.FOSS)),
            store.forAccess(free.copy(billingAvailable = false)),
            store.copy(loading = true).forAccess(free),
            store.copy(busy = true, messageRes = R.string.upgrade_payment_pending).forAccess(free),
            UpgradeUiState().forAccess(free),
        )
        for (state in states) {
            assertTrue(state.options.isEmpty())
            assertNull(state.onRestore)
            assertNull(state.onLoadOffers)
            assertTrue(state.messageRes != null)
        }
        assertEquals(R.string.upgrade_store_unavailable, states[0].messageRes)
        assertEquals(R.string.upgrade_store_unavailable, states[1].messageRes)
        assertEquals(R.string.upgrade_checking_prices, states[2].messageRes)
        assertEquals(R.string.upgrade_payment_pending, states[3].messageRes)
        assertEquals(R.string.upgrade_prices_unavailable, states[4].messageRes)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aMessageIsKeptOverTheOneAboutMissingPrices() {
        val state = store.copy(options = emptyList(), messageRes = R.string.upgrade_prices_failed).forAccess(free)
        assertEquals(R.string.upgrade_prices_failed, state.messageRes)
        assertEquals(R.string.upgrade_canceled, store.copy(messageRes = R.string.upgrade_canceled).forAccess(free).messageRes)
        assertNull(store.forAccess(free).messageRes)
    }
}
