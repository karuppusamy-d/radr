package net.techbuz.ridehud.ui.ride

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideLockScreenControllerTest {
    // Like Android, keeps this permission when the app's own objects are gone.
    private class FakeWindow(override var isKeyguardLocked: Boolean = false, var aboveLock: Boolean = false) : LockWindow {
        var hidden = false
        var unlockRequested = false
        var onUnlocked: () -> Unit = {}
        override fun setShowWhenLocked(show: Boolean) { aboveLock = show }
        override fun setContentHidden(hidden: Boolean) { this.hidden = hidden }
        override fun requestUnlock(onUnlocked: () -> Unit) {
            unlockRequested = true
            this.onUnlocked = onUnlocked
        }
        override fun clearUnlockRequest() { unlockRequested = false }
    }

    private fun RideLockScreenController.drawFrame() = uncover(coverGeneration)

    @Test
    fun `an activity recreated above the lock screen never shows the full app`() {
        val window = FakeWindow(isKeyguardLocked = true, aboveLock = true)
        val controller = RideLockScreenController(window)
        assertTrue(controller.isLocked)
        controller.onShown()
        controller.drawFrame()
        assertTrue(controller.isLocked)
        // The killed process took the ride with it.
        controller.setAllowed(false)
        assertFalse(window.aboveLock)
        assertTrue(controller.isLocked)
        window.isKeyguardLocked = false
        controller.refresh()
        assertFalse(controller.isLocked)
    }

    @Test
    fun `hides the full app before a locked ride can show`() {
        val window = FakeWindow()
        val controller = RideLockScreenController(window)
        controller.setAllowed(true)
        assertTrue(window.aboveLock)
        assertFalse(controller.isLocked)
        controller.onHidden()
        assertTrue(window.hidden)
        window.isKeyguardLocked = true
        controller.onShown()
        assertTrue(controller.isLocked && window.hidden)
        controller.drawFrame()
        assertFalse(window.hidden)
    }

    @Test
    fun `notices a lock and an unlock that send no event`() {
        val window = FakeWindow()
        val controller = RideLockScreenController(window)
        controller.setAllowed(true)
        window.isKeyguardLocked = true
        assertTrue(controller.needsChecking)
        controller.refresh()
        assertTrue(controller.isLocked && window.hidden)
        controller.drawFrame()
        window.isKeyguardLocked = false
        controller.refresh()
        assertFalse(controller.isLocked || window.hidden)
    }

    @Test
    fun `a lock reported just before the frame keeps the full app hidden`() {
        val window = FakeWindow()
        val controller = RideLockScreenController(window)
        controller.setAllowed(true)
        controller.onScreenOff()
        controller.onShown()
        window.isKeyguardLocked = true
        controller.drawFrame()
        assertTrue(controller.isLocked && window.hidden)
        controller.drawFrame()
        assertFalse(window.hidden)
    }

    @Test
    fun `a lock reported just after the frame is noticed at once`() = runTest {
        val window = FakeWindow()
        val controller = RideLockScreenController(window)
        controller.setAllowed(true)
        controller.onScreenOff()
        controller.onShown()
        backgroundScope.launch { controller.uncoverAndWatch(controller.coverGeneration) }
        runCurrent()
        assertFalse(window.hidden)
        window.isKeyguardLocked = true
        advanceTimeBy(51)
        assertTrue(controller.isLocked && window.hidden)
    }

    @Test
    fun `a frame from before the cover does not lift it`() {
        val window = FakeWindow()
        val controller = RideLockScreenController(window)
        controller.setAllowed(true)
        val old = controller.coverGeneration
        controller.onHidden()
        controller.uncover(old)
        assertTrue(window.hidden)
        window.isKeyguardLocked = true
        controller.onShown()
        controller.uncover(old)
        assertTrue(window.hidden)
    }

    @Test
    fun `a ride that ends above the lock screen leaves the full app hidden until unlock`() {
        val window = FakeWindow()
        val controller = RideLockScreenController(window)
        controller.setAllowed(true)
        window.isKeyguardLocked = true
        controller.onShown()
        controller.setAllowed(false)
        assertFalse(window.aboveLock)
        assertTrue(controller.isLocked)
    }

    @Test
    fun `does nothing while the setting is off`() {
        val window = FakeWindow()
        val controller = RideLockScreenController(window)
        controller.setAllowed(false)
        controller.onHidden()
        window.isKeyguardLocked = true
        controller.onShown()
        assertFalse(controller.needsChecking || controller.isLocked || window.hidden)
        assertEquals(0, controller.coverGeneration)
    }

    @Test
    fun `unlock returns to the full app and is not left pending`() {
        val window = FakeWindow(isKeyguardLocked = true)
        val controller = RideLockScreenController(window)
        controller.requestUnlock()
        assertTrue(window.unlockRequested)
        window.isKeyguardLocked = false
        window.onUnlocked()
        assertFalse(controller.isLocked || window.unlockRequested)
        window.isKeyguardLocked = true
        controller.refresh()
        controller.requestUnlock()
        controller.onHidden()
        assertFalse(window.unlockRequested)
    }

    @Test
    fun `asking for the PIN on Android 7 does not cost the ride its place above the lock screen`() {
        val window = FakeWindow()
        val controller = RideLockScreenController(window)
        controller.setAllowed(true)
        window.isKeyguardLocked = true
        controller.onShown()
        window.aboveLock = false
        // The keyguard covers the activity while it asks, and that alone must not push the ride back on top of it.
        controller.onHidden()
        assertFalse(window.aboveLock)
        controller.onScreenOff()
        assertTrue(window.aboveLock)
        window.aboveLock = false
        window.isKeyguardLocked = false
        controller.refresh()
        assertTrue(window.aboveLock)
    }
}
