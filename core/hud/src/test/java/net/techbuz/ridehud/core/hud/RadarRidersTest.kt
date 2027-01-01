package net.techbuz.ridehud.core.hud

import net.techbuz.ridehud.core.protocol.WatchHudStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class RadarRidersTest {
    private val size = 450f
    private val styles = listOf(WatchHudStyle.CHASE_RADAR_2D, WatchHudStyle.CHASE_RADAR_3D)

    // [right] and [ahead] as this rider sees it, whatever the heading is.
    private fun rider(name: String, right: Int, ahead: Int, heading: Float = 0f, isOld: Boolean = false): RadarRider {
        val rad = Math.toRadians(heading.toDouble())
        return RadarRider((right * cos(rad) + ahead * sin(rad)).toFloat(), (ahead * cos(rad) - right * sin(rad)).toFloat(), name, isOld = isOld)
    }

    private fun place(style: WatchHudStyle, vararg riders: RadarRider, heading: Float = 0f, isRound: Boolean = true, betweenWords: ClosedFloatingPointRange<Float> = BETWEEN_WORDS) =
        RadarRiderLayout.place(riders.toList(), ChaseCamera.create(size, size, heading, 40, style), RadarPose(0f, 0f, heading), isRound, betweenWords)

    private fun List<PlacedRider>.of(name: String) = singleOrNull { it.rider.mark == name }

    @Test
    fun whoIsInThePictureStandsAtTheirPlace() {
        for (style in styles) {
            val placed = place(style, rider("A", 0, 60), rider("B", 50, 0))
            val camera = ChaseCamera.create(size, size, 0f, 40, style)
            val at = FloatArray(2)
            camera.project(0f, 60f, 0f, at)
            val asha = placed.of("A")!!
            assertEquals(at[0], asha.x, 0.01f)
            assertEquals(at[1], asha.y, 0.01f)
            assertNull(asha.outDeg)
            assertTrue("to the right of this rider", placed.of("B")!!.x > camera.pivotX)
        }
    }

    @Test
    fun outsideItOnlyTheNearestAheadAndTheNearestBehindAreAtTheEdge() {
        for (style in styles) for (heading in listOf(0f, 77f, 200f)) {
            val placed = place(
                style, rider("far", 0, 2_000, heading), rider("near", 20, 600, heading), rider("behind", -10, -500, heading), rider("last", 0, -5_000, heading),
                heading = heading,
            )
            assertEquals("$style $heading", setOf("near", "behind"), placed.map { it.rider.mark }.toSet())
            assertTrue(placed.of("near")!!.y < size * 0.2f)
            assertTrue("$style: also far behind the camera", placed.of("behind")!!.y > size * 0.8f)
            assertEquals(0f, placed.of("near")!!.outDeg!!, 3f)
            assertEquals(180f, abs(placed.of("behind")!!.outDeg!!), 3f)
        }
    }

    // The words of the next turn are where somebody 150 m ahead would be.
    @Test
    fun nobodyIsUnderTheWords() {
        for (style in styles) for (isRound in listOf(true, false)) for (words in listOf(BETWEEN_WORDS, 0.41f..0.78f, 0.54f..0.74f)) for (heading in listOf(0f, 50f, 180f)) for (ahead in -600..600 step 20) for (right in -600..600 step 20) {
            val placed = place(style, rider("A", right, ahead, heading), heading = heading, isRound = isRound, betweenWords = words).single()
            val (x, y) = placed.x / size to placed.y / size
            val disc = 0.044f
            val dx = abs(x - 0.5f)
            val what = "$style $isRound $words $heading $right $ahead at $x $y"
            assertTrue(what, if (isRound) hypot(dx, y - 0.5f) <= 0.5f - disc + 0.001f else maxOf(dx, abs(y - 0.5f)) <= 0.5f - disc + 0.001f)
            // How far into the words the disc reaches, which are at their widest.
            val room = if (placed.outDeg == null) 0.02f else 0.041f
            fun isClear(top: Float, bottom: Float, half: Float) = hypot((dx - half).coerceAtLeast(0f), maxOf(top - y, y - bottom, 0f)) >= room
            assertTrue(what, isClear(0.12f, words.start, 0.37f) && isClear(words.endInclusive, 0.88f, 0.3f))
            placed.outDeg?.let { assertEquals(what, 0.0, Math.IEEEremainder(it - Math.toDegrees(atan2(right.toDouble(), ahead.toDouble())), 360.0), 0.5) }
        }
    }

    @Test
    fun theOneAtTheEdgeLeavesTheNorthSignFree() {
        for (isRound in listOf(true, false)) for (heading in 0 until 360 step 3) for (toward in 0 until 360 step 7) {
            val rad = Math.toRadians((toward - heading).toDouble())
            val placed = place(WatchHudStyle.CHASE_RADAR_2D, rider("A", (900 * sin(rad)).toInt(), (900 * cos(rad)).toInt(), heading.toFloat()), heading = heading.toFloat(), isRound = isRound).single()
            assertNotNull(placed.outDeg)
            val (x, y) = RadarHudMath.northPipCenter(heading.toFloat(), size, isRound)
            assertTrue("$isRound $heading $toward", hypot(placed.x - x, placed.y - y) >= (0.042f + 0.032f) * size - 0.01f)
        }
    }

    @Test
    fun aKnownPlaceComesBeforeAnOldOne() {
        val placed = place(WatchHudStyle.CHASE_RADAR_2D, rider("old", 0, 500, isOld = true), rider("live", 0, 900), rider("here", 0, 40), rider("here too", 0, 30, isOld = true))
        assertNull(placed.of("old"))
        assertNotNull(placed.of("live"))
        assertEquals("the live one on top", listOf("here too", "here"), placed.takeLast(2).map { it.rider.mark })
        assertEquals("old", place(WatchHudStyle.CHASE_RADAR_2D, rider("old", 0, 500, isOld = true)).single().rider.mark)
    }
}
