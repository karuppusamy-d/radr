package net.techbuz.ridehud.ui.ride

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.WindowInsets
import android.view.WindowInsetsController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ImmersiveBarsTest {
    private val window = Robolectric.buildActivity(Activity::class.java).setup().visible().get().window

    private fun isVisible(bars: Int): Boolean {
        shadowOf(Looper.getMainLooper()).idle()
        return window.decorView.rootWindowInsets.isVisible(bars)
    }

    @Test
    fun `only touches that start on a hidden bar can be a swipe for it`() {
        assertTrue(startsOnBar(y = 1f, height = 2400, topBar = 140, bottomBar = 60))
        assertTrue(startsOnBar(y = 2399f, height = 2400, topBar = 140, bottomBar = 60))
        assertFalse(startsOnBar(y = 1200f, height = 2400, topBar = 140, bottomBar = 60))
        assertFalse(startsOnBar(y = 0f, height = 2400, topBar = 0, bottomBar = 0))
    }

    @Test
    fun `the dim view hides both bars until an edge swipe, and leaving it brings them back`() {
        assertTrue(isVisible(WindowInsets.Type.statusBars()))

        window.setSystemBarsHidden(true)
        assertFalse(isVisible(WindowInsets.Type.statusBars()))
        assertFalse(isVisible(WindowInsets.Type.navigationBars()))
        assertEquals(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE, window.insetsController!!.systemBarsBehavior)

        window.setSystemBarsHidden(false)
        assertTrue(isVisible(WindowInsets.Type.statusBars()))
        assertTrue(isVisible(WindowInsets.Type.navigationBars()))
    }
}
