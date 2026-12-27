package net.techbuz.ridehud.ui.upgrade

import android.os.Looper
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.navigation.TestRideHudApplication
import net.techbuz.ridehud.ui.RideHudAppViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestRideHudApplication::class)
class SupportPromptOnceTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestRideHudApplication

    private fun openApp() = RideHudAppViewModel(app).also { screen ->
        val deadline = System.nanoTime() + 10_000_000_000
        while (!screen.settingsLoaded.value) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out" }
            Thread.sleep(5)
        }
    }

    @Test
    fun aClosedPopupStaysAwayUntilTheAppIsOpenedAgain() {
        val screen = openApp()
        // The FOSS build has no store, so it never asks.
        val asks = screen.entitlement.value.channel == DistributionChannel.PLAY
        screen.offerSupport()
        assertEquals(asks, screen.supportPrompt.value)

        screen.closeSupportPrompt()
        screen.offerSupport()
        assertFalse(screen.supportPrompt.value)

        val reopened = openApp()
        reopened.offerSupport()
        assertEquals(asks, reopened.supportPrompt.value)
    }
}
