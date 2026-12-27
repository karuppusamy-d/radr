package net.techbuz.ridehud.ui.upgrade

import android.os.Looper
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.navigation.TestRadrApplication
import net.techbuz.ridehud.ui.RadrAppViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestRadrApplication::class)
class SupportPromptOnceTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestRadrApplication

    private fun openApp() = RadrAppViewModel(app).also { screen ->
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
