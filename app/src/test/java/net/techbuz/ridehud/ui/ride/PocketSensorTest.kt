package net.techbuz.ridehud.ui.ride

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PocketSensorTest {
    @Test
    fun aLockedPhoneStaysOnOnlyInTheOpen() {
        fun on(riding: Boolean = true, chosen: Boolean = true, locked: Boolean = false, inTheOpen: Boolean = false) = keepsScreenOn(riding, chosen, locked, inTheOpen)
        assertTrue("unlocked, whatever the sensor says", on())
        assertTrue("locked on the handlebar", on(locked = true, inTheOpen = true))
        assertFalse("locked in a pocket", on(locked = true))
        assertFalse("switched off in Settings", on(chosen = false, locked = true, inTheOpen = true))
        assertFalse("no ride", on(riding = false, inTheOpen = true))
    }

    @Test
    fun nearAndFarAreReadOnEveryKindOfSensor() {
        assertTrue(isCovered(0f, 5f))
        assertFalse("far is reported as the range", isCovered(5f, 5f))
        assertFalse("a range of 1 on sensors that only say near or far", isCovered(1f, 1f))
        assertTrue(isCovered(3f, 10f))
        assertFalse(isCovered(8f, 10f))
    }

    @Test
    fun aPassingHandDoesNotCountAsAPocket() = runTest {
        val covered = MutableSharedFlow<Boolean>()
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { covered.toInTheOpen().collect(seen::add) }
        runCurrent()
        covered.emit(false)
        runCurrent()
        assertEquals("in the open at once", listOf(true), seen)
        covered.emit(true)
        advanceTimeBy(COVERED_AFTER_MS - 1)
        covered.emit(false)
        runCurrent()
        assertEquals(listOf(true, true), seen)
        covered.emit(true)
        advanceTimeBy(COVERED_AFTER_MS + 1)
        assertEquals(listOf(true, true, false), seen)
    }
}
