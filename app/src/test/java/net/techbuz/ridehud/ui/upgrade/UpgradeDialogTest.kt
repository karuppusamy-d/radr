package net.techbuz.ridehud.ui.upgrade

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpgradeDialogTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun pricesLoadOnceEvenIfTheDialogOpensDuringACheckout() {
        var loads = 0
        var store by mutableStateOf(UpgradeUiState(busy = true, onLoadOffers = { loads++ }, onRestore = {}))
        compose.setContent { UpgradeDialog(EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true), store, {}) }
        compose.waitForIdle()
        assertEquals(0, loads)
        store = store.copy(busy = false)
        compose.waitForIdle()
        assertEquals(1, loads)
        // A later restore must not reload the prices, which would wipe its answer.
        store = store.copy(busy = true)
        compose.waitForIdle()
        store = store.copy(busy = false)
        compose.waitForIdle()
        assertEquals(1, loads)
    }

    @Test
    fun theCloseButtonTellsTheStoreToo() {
        val calls = mutableListOf<String>()
        compose.setContent { UpgradeDialog(EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true), UpgradeUiState(onClose = { calls += "store" })) { calls += "dialog" } }
        compose.onNodeWithText("Close").performClick()
        assertEquals(listOf("store", "dialog"), calls)
    }
}
