package net.techbuz.ridehud.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwoFingerTiltTest {
    private fun flat() = TwoFingerTilt(startTilt = 0f, was3d = false, 100f, 500f, 200f, 500f)

    private fun TwoFingerTilt.up(dp: Float, from: Float = 500f) = move(100f, from - dp, 200f, from - dp)

    @Test
    fun draggingUpTiltsWithTheFingersAndSettlesIn3d() {
        val tilt = flat()
        assertEquals(TwoFingerStep.WAIT, tilt.up(10f))
        assertEquals(0f, tilt.tilt, 0f)
        assertEquals(TwoFingerStep.TILT, tilt.up(14f))
        // The tilt starts from where it was recognised, so the map does not jump.
        assertEquals(0f, tilt.tilt, 0.001f)
        tilt.up(14f + 85f)
        assertEquals(0.5f, tilt.tilt, 0.001f)
        assertTrue(tilt.settlesIn3d())
        tilt.up(400f)
        assertEquals(1f, tilt.tilt, 0f)
    }

    @Test
    fun aShortDragFallsBackToTheOldView() {
        val up = flat()
        up.up(14f)
        up.up(14f + 40f)
        assertFalse(up.settlesIn3d())

        val down = TwoFingerTilt(startTilt = 1f, was3d = true, 100f, 300f, 200f, 300f)
        down.up(-14f, from = 300f)
        down.up(-54f, from = 300f)
        assertTrue(down.settlesIn3d())
        down.up(-14f - 100f, from = 300f)
        assertFalse(down.settlesIn3d())
    }

    @Test
    fun pinchesTurnsAndSidewaysDragsStayWithTheMap() {
        assertEquals(TwoFingerStep.MAP, flat().move(80f, 500f, 220f, 500f))
        assertEquals(TwoFingerStep.MAP, flat().move(100f, 520f, 200f, 480f))
        assertEquals(TwoFingerStep.MAP, flat().move(130f, 505f, 230f, 505f))
        // Turning the map around a thumb that stays put.
        val turn = flat()
        turn.move(100f, 500f, 199f, 486f)
        assertEquals(TwoFingerStep.MAP, turn.move(100f, 500f, 195f, 469f))
        // Two fingers rarely move by the same amount.
        assertEquals(TwoFingerStep.TILT, flat().move(100f, 490f, 200f, 481f))
        // Once it is the map's, moving up later must not take it over.
        val pinch = flat()
        pinch.move(80f, 500f, 220f, 500f)
        assertEquals(TwoFingerStep.MAP, pinch.up(100f))
    }
}
