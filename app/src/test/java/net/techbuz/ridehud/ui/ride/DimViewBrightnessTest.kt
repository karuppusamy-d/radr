package net.techbuz.ridehud.ui.ride

import net.techbuz.ridehud.ui.ride.BatterySaverPolicy.DIM_SCREEN_BRIGHTNESS
import net.techbuz.ridehud.ui.ride.BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DimViewBrightnessTest {
    private fun DimViewBrightness.settle(lux: Float, seconds: Int = 30): Float {
        repeat(seconds * 2) { update(lux, 500) }
        return level
    }

    @Test
    fun `night stays as dim as before and daylight gets brighter in steps`() {
        val levels = listOf(0f, 10f, 100f, 1_000f, 5_000f).map { DimViewBrightness().update(it, 500) }
        assertEquals(DIM_SCREEN_BRIGHTNESS, levels[0], 0.001f)
        assertEquals(DIM_SCREEN_BRIGHTNESS, levels[1], 0.001f)
        assertTrue("$levels", levels.drop(1).zipWithNext().all { (dark, bright) -> bright > dark })
        assertEquals(0.65f, levels.last(), 0.01f)
    }

    @Test
    fun `direct sun is left to the phone and does not flip back at the edge`() {
        val brightness = DimViewBrightness()
        assertEquals(SYSTEM_SCREEN_BRIGHTNESS, brightness.settle(20_000f), 0f)
        assertEquals(SYSTEM_SCREEN_BRIGHTNESS, brightness.settle(8_000f), 0f)
        assertTrue(brightness.settle(5_000f) in 0.6f..0.7f)
    }

    @Test
    fun `a street lamp barely shows but leaving a tunnel is quick`() {
        val night = DimViewBrightness().apply { settle(1f) }
        night.update(60f, 500)
        assertTrue(night.level < 0.1f)

        val tunnel = DimViewBrightness().apply { settle(20f) }
        assertTrue(tunnel.settle(5_000f, seconds = 3) > 0.5f)
    }

    @Test
    fun `tiny changes and broken readings leave the screen alone`() {
        val brightness = DimViewBrightness()
        val before = brightness.settle(500f)
        assertEquals(before, brightness.settle(520f), 0f)
        assertEquals(before, brightness.update(Float.NaN, 500), 0f)
        assertEquals(before, brightness.update(-1f, 500), 0f)
    }

    @Test
    fun `a brightness set by hand is never passed`() {
        fun window(manual: Float?, ambient: Float?) = BatterySaverPolicy.windowBrightness(true, BatterySaverTone.DIMMED, manual, ambient)
        assertEquals(0.3f, window(manual = 0.3f, ambient = 0.6f), 0f)
        assertEquals(0.6f, window(manual = null, ambient = 0.6f), 0f)
        assertEquals(DIM_SCREEN_BRIGHTNESS, window(manual = null, ambient = null), 0f)
        assertEquals(SYSTEM_SCREEN_BRIGHTNESS, window(manual = 0.3f, ambient = SYSTEM_SCREEN_BRIGHTNESS), 0f)
    }
}
