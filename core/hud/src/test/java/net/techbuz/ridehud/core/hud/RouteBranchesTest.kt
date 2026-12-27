package net.techbuz.ridehud.core.hud

import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RouteBranchesTest {

    // North for 200 m, then east.
    private val routeXs = floatArrayOf(0f, 0f, 400f)
    private val routeYs = floatArrayOf(-100f, 200f, 200f)

    private fun line(vararg points: Float, roadClass: CorridorRoadClass = CorridorRoadClass.MINOR) = RadarLine(
        roadClass,
        FloatArray(points.size / 2) { points[it * 2] },
        FloatArray(points.size / 2) { points[it * 2 + 1] },
    )

    private fun find(vararg roads: RadarLine) = RouteBranches.find(
        routeXs,
        routeYs,
        RadarCorridor("s", 1, 0.0, 0.0, 700, roads.toList(), emptyList(), emptyList(), FloatArray(0), FloatArray(0)),
    )

    @Test
    fun crossingRoadIsDrawnOnBothSidesAndFadesOut() {
        val pieces = find(line(-600f, 50f, 600f, 50f))
        assertTrue(pieces.minOf { it.x1 } in -125f..-90f)
        assertTrue(pieces.maxOf { it.x2 } in 90f..125f)
        assertEquals(1f, pieces.first { it.x1 <= 0f && it.x2 >= 0f }.alpha, 0.001f)
        val outward = pieces.filter { it.x1 >= 0f }.sortedBy { it.x1 }.map { it.alpha }
        assertEquals(outward.sortedDescending(), outward)
        assertTrue(outward.last() < 0.2f)
    }

    @Test
    fun roadStraightOnPastTheTurnIsABranchButTheRoutesOwnRoadIsNot() {
        val pieces = find(line(0f, -100f, 0f, 600f))
        assertTrue(pieces.isNotEmpty())
        assertTrue(pieces.all { it.y1 >= 180f })
        assertTrue(find(line(0f, 200f, 600f, 200f)).all { it.x1 > 380f })
    }

    @Test
    fun slipRoadLeavingAtANarrowAngleIsKept() {
        assertTrue(find(line(0f, 0f, 60f, 120f)).any { it.x2 > 50f })
    }

    @Test
    fun roadsThatNeverMeetTheRouteAndFootpathsAreLeftOut() {
        assertTrue(find(line(-60f, -600f, -60f, 600f)).isEmpty())
        assertTrue(find(line(15f, -90f, 15f, 170f)).isEmpty())
        assertTrue(find(line(-600f, 50f, 600f, 50f, roadClass = CorridorRoadClass.PATH)).isEmpty())
        assertTrue(RouteBranches.find(FloatArray(0), FloatArray(0), RadarCorridor("s", 1, 0.0, 0.0, 700, emptyList(), emptyList(), emptyList(), FloatArray(0), FloatArray(0))).isEmpty())
    }

    @Test
    fun closelySpacedPointsDoNotShortenTheStub() {
        val points = FloatArray(400) { if (it % 2 == 0) it.toFloat() else 50f }
        assertTrue(find(line(*points)).maxOf { it.x2 } in 90f..125f)
    }

    @Test
    fun everyPieceKnowsWhichJunctionItBelongsTo() {
        // Crosses the route halfway along its first leg, and again a quarter of the way along the second.
        val first = find(line(-600f, 50f, 600f, 50f))
        assertTrue(first.all { abs(it.routeAt - 0.5f) < 0.05f })
        val second = find(line(100f, 150f, 100f, 400f))
        assertTrue(second.isNotEmpty() && second.all { abs(it.routeAt - 1.25f) < 0.05f })
    }

    @Test
    fun ambientCameraIsFlatAndLeavesRoomBelowTheRider() {
        val camera = ChaseCamera.ambient(450f, 450f, headingDeg = 90f, speedKmh = 40)
        val out = FloatArray(2)
        camera.project(0f, 0f, 0f, out)
        assertTrue(abs(out[1] - 450f * ChaseCamera.AMBIENT_RIDER_Y_FRACTION) < 0.01f)
        assertTrue(!camera.is3d)
        // The full look-ahead distance ends at the top edge.
        camera.project(ChaseCamera.lookaheadMeters(40), 0f, 0f, out)
        assertEquals(0f, out[1], 0.5f)
    }
}
