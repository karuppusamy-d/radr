package net.techbuz.ridehud.map

import net.techbuz.ridehud.data.settings.DimMapMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FollowMotionTest {

    @Test
    fun mapGlidesIntoANewViewBeforeItStartsToStep() {
        for (chosen in DimMapMotion.entries) {
            assertEquals(chosen, followMotion(chosen, glide = true, framingInPlace = true))
            assertEquals(DimMapMotion.SMOOTH, followMotion(chosen, glide = true, framingInPlace = false))
            assertNull(followMotion(chosen, glide = false, framingInPlace = true))
        }
    }

    @Test
    fun stepsTurnTheShortWayRound() {
        assertEquals(360.0, turnToward(350.0, 10.0, 0.5), 1e-9)
        assertEquals(0.0, turnToward(10.0, 350.0, 0.5), 1e-9)
        assertEquals(100.0, turnToward(90.0, 110.0, 0.5), 1e-9)
        assertEquals(90.0, turnToward(90.0, 110.0, 0.0), 1e-9)
    }
}
