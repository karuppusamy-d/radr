package net.techbuz.ridehud.ui.upgrade

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.data.entitlement.FossEntitlementRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FossUpgradeBillingTest {
    @Test
    fun aSignedInRiderStillGetsNoStore() = runTest {
        val repository = FossEntitlementRepository()
        val states = backgroundScope.upgradeStates(repository, MutableStateFlow("rider"), "rider") { error("No checkout here") }
        assertNull(repository.purchases)
        assertEquals(UpgradeUiState(), states.value)
    }
}
