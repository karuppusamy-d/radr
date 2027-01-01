package net.techbuz.ridehud.presentation

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.core.protocol.WatchRider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RiderGlideTest {
    private val clock = BroadcastFrameClock()
    private var frameNanos = 0L
    private val glide = RiderGlide()

    private fun rider(number: Int, north: Double) = WatchRider(number, north / 111_195, 0.0, "J")

    private fun meters() = glide.current.map { it.latitude * 111_195 }

    private fun TestScope.frames(count: Int) = repeat(count) {
        frameNanos += 16_000_000L
        clock.sendFrame(frameNanos)
        testScheduler.runCurrent()
    }

    private fun TestScope.goTo(vararg riders: WatchRider) = launch { glide.glideTo(riders.toList()) }.also { testScheduler.runCurrent() }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(StandardTestDispatcher() + clock) { block() }

    @Test
    fun aRiderSlidesAndANewOneIsThereAtOnce() = test {
        assertTrue(goTo(rider(1, 0.0)).isCompleted)
        val slide = goTo(rider(2, 500.0), rider(1, 20.0))
        frames(8)
        assertEquals(500.0, meters()[0], 0.01)
        assertTrue("${meters()}", meters()[1] in 1.0..19.0)
        // The next place comes before this one is reached.
        val between = meters()[1]
        slide.cancel()
        val next = goTo(rider(2, 500.0), rider(1, 40.0))
        assertEquals(between, meters()[1], 0.5)
        frames(40)
        assertEquals(40.0, meters()[1], 0.01)
        assertTrue(next.isCompleted)
    }

    // Each frame costs battery, so there are none for riders who stand, and none for a jump.
    @Test
    fun nothingMovesWithoutAReason() = test {
        goTo(rider(1, 0.0))
        assertTrue(goTo(rider(1, 0.0).copy(isOld = true)).isCompleted)
        assertTrue(glide.current.single().isOld)
        assertTrue(goTo(rider(1, 400.0)).isCompleted)
        assertEquals(400.0, meters().single(), 0.01)
        assertTrue(goTo().isCompleted)
        assertFalse(glide.current.any())
    }
}
