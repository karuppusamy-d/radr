package net.techbuz.ridehud.core.hud

import net.techbuz.ridehud.core.protocol.CorridorBuilding
import net.techbuz.ridehud.core.protocol.CorridorLine
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.LocalMetricProjection
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SidecarGeoPoint
import net.techbuz.ridehud.core.protocol.SidecarGeometry
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class ChaseRadarGeometryTest {

    private val out = FloatArray(2)

    @Test
    fun flatCameraIsHeadingUpWithRiderAtPivot() {
        val north = ChaseCamera.create(400f, 400f, headingDeg = 0f, speedKmh = 0, style = WatchHudStyle.CHASE_RADAR_2D)
        north.project(0f, 0f, 0f, out)
        assertEquals(north.pivotX, out[0], 0.01f)
        assertEquals(north.pivotY, out[1], 0.01f)
        north.project(0f, 100f, 0f, out)
        assertEquals(north.pivotX, out[0], 0.01f)
        assertEquals(north.pivotY - 100f * north.pixelsPerMeter, out[1], 0.01f)

        // Riding east: a point 100 m east is straight ahead and a point 100 m north is on the left.
        val east = ChaseCamera.create(400f, 400f, headingDeg = 90f, speedKmh = 0, style = WatchHudStyle.CHASE_RADAR_2D)
        east.project(100f, 0f, 0f, out)
        assertEquals(east.pivotX, out[0], 0.01f)
        assertTrue(out[1] < east.pivotY)
        east.project(0f, 100f, 0f, out)
        assertTrue(out[0] < east.pivotX)
    }

    @Test
    fun pitchedCameraFillsTheTopEdgeWithCorridorGround() {
        val maxVisible = (SidecarConstants.CORRIDOR_RADIUS_M - SidecarConstants.CORRIDOR_REFRESH_DISTANCE_M).toFloat()
        for (size in listOf(384f, 454f, 466f)) {
            for (speed in 0..140 step 10) {
                val cam = ChaseCamera.create(size, size, 0f, speed, WatchHudStyle.CHASE_RADAR_3D)
                assertTrue("horizon must stay above the screen", cam.horizonScreenY() < 0f)
                val ahead = cam.groundMetersAheadAtTopEdge()
                assertNotNull(ahead)
                ahead!!
                assertTrue("top edge sees $ahead m, beyond corridor coverage", ahead <= maxVisible)
                // The top edge really does land on that ground distance.
                cam.project(0f, ahead, 0f, out)
                assertEquals(0f, out[1], 0.5f)
            }
        }
    }

    @Test
    fun extrudedBuildingsArePainterSortedWithRoofsAboveFootprints() {
        val near = building(x = -10, y = 40, h = 30)
        val far = building(x = -10, y = 160, h = 12)
        val cam = ChaseCamera.create(454f, 454f, 0f, 20, WatchHudStyle.CHASE_RADAR_3D)
        val projected = RadarBuildingProjector.project(cam, listOf(near, far), 0f, 0f, extrude = true, cullMarginPx = 60f)
        assertEquals(2, projected.size)
        assertTrue("far building drawn first", projected[0].depthKey < projected[1].depthKey)
        val nearProjected = projected[1]
        for (i in nearProjected.baseYs.indices) assertTrue(nearProjected.topYs[i] < nearProjected.baseYs[i])
        val mids = nearProjected.wallOrder.map { e ->
            val n = nearProjected.baseYs.size
            (nearProjected.baseYs[e] + nearProjected.baseYs[(e + 1) % n]) / 2f
        }
        assertEquals(mids.sorted(), mids)

        val flat = RadarBuildingProjector.project(cam, listOf(near), 0f, 0f, extrude = false, cullMarginPx = 60f).single()
        assertTrue(flat.topYs.contentEquals(flat.baseYs))
        // Buildings far behind the rider are culled.
        assertTrue(RadarBuildingProjector.project(cam, listOf(building(0, -900, 10)), 0f, 0f, true, 60f).isEmpty())
    }

    @Test
    fun remainingRouteStartsAtTheSnappedRiderPosition() {
        val origin = LocalMetricProjection(13.0580, 80.2540)
        val pts = listOf(0.0 to 0.0, 0.0 to 270.0, 433.0 to 270.0).map { (x, y) ->
            SidecarGeoPoint(origin.toLatitude(y), origin.toLongitude(x))
        }
        val route = RadarRoute.decode("s", 1, SidecarGeometry.encodeRoute(pts))!!
        val scene = RadarScene.build(route, null)!!
        val slice = scene.remainingRoute(8f, 100f)
        assertEquals(3, slice.xs.size)
        assertEquals(0f, slice.xs[0], 1f)
        assertEquals(100f, slice.ys[0], 1f)
        assertEquals(433f, slice.xs.last(), 1.5f)
        assertEquals(8f, slice.offRouteMeters, 0.5f)
        assertNull(RadarScene.build(null, null))
        assertNull(RadarRoute.decode("s", 1, "?"))
    }

    @Test
    fun corridorPayloadDecodesIntoSceneFrame() {
        val payload = CorridorPayload(
            sessionId = "s",
            corridorSequence = 3,
            originLatitude = 13.0580,
            originLongitude = 80.2540,
            roads = listOf(
                CorridorLine(CorridorRoadClass.MAJOR, SidecarGeometry.encodeMeters(intArrayOf(0, 0), intArrayOf(-700, 700))),
                CorridorLine(CorridorRoadClass.MINOR, "garbage"),
            ),
            water = listOf(SidecarGeometry.encodeMeters(intArrayOf(500, 700, 700), intArrayOf(0, 0, 300))),
            buildings = listOf(CorridorBuilding(SidecarGeometry.encodeMeters(intArrayOf(10, 30, 30, 10), intArrayOf(10, 10, 40, 40)), 24)),
            hazards = SidecarGeometry.encodeMeters(intArrayOf(5), intArrayOf(200)),
            timestampMs = 1L,
        )
        val corridor = RadarCorridor.fromPayload(payload)
        assertEquals(1, corridor.roads.size)
        assertEquals(1, corridor.water.size)
        assertEquals(24f, corridor.buildings.single().heightMeters)
        assertEquals(20f, corridor.buildings.single().centroidX, 0.01f)
        assertEquals(200f, corridor.hazardYs.single())
        val scene = RadarScene.build(null, corridor)!!
        assertEquals(0f, scene.riderX(80.2540), 0.01f)
        assertEquals(0f, scene.riderY(13.0580), 0.01f)
    }

    @Test
    fun legProgressAndNorthPipHugTheBezel() {
        assertEquals(0.75f, RadarHudMath.legProgress(100, 400)!!, 1e-4f)
        assertEquals(1f, RadarHudMath.legProgress(-5, 400)!!, 1e-4f)
        assertEquals(0f, RadarHudMath.legProgress(900, 400)!!, 1e-4f)
        assertNull(RadarHudMath.legProgress(100, null))
        assertNull(RadarHudMath.legProgress(100, 0))

        val size = 454f
        val (nx, ny) = RadarHudMath.northPipCenter(0f, size, isRound = true)
        assertEquals(size / 2f, nx, 0.01f)
        assertTrue(ny < size * 0.1f)
        // Heading east puts north on the left edge.
        val (ex, ey) = RadarHudMath.northPipCenter(90f, size, isRound = true)
        assertTrue(ex < size * 0.1f)
        assertEquals(size / 2f, ey, 0.01f)
        for (heading in 0 until 360 step 15) {
            val (rx, ry) = RadarHudMath.northPipCenter(heading.toFloat(), size, isRound = true)
            assertEquals(size * RadarHudMath.ROUND_PIP_RADIUS, hypot(rx - size / 2f, ry - size / 2f), 0.01f)
            val (sx, sy) = RadarHudMath.northPipCenter(heading.toFloat(), size, isRound = false)
            val half = size * RadarHudMath.SQUARE_PIP_HALF
            assertTrue(abs(sx - size / 2f) <= half + 0.01f && abs(sy - size / 2f) <= half + 0.01f)
            assertTrue("pip must sit on the perimeter", maxOf(abs(sx - size / 2f), abs(sy - size / 2f)) >= half - size * RadarHudMath.SQUARE_PIP_CORNER)
        }
    }

    @Test
    fun headingSmoothingTakesTheShortWayRound() {
        assertEquals(0f, RadarScene.smoothHeading(350f, 10f, 0.5f), 0.01f)
        assertEquals(355f, RadarScene.smoothHeading(10f, 340f, 0.5f), 0.01f)
    }

    private fun building(x: Int, y: Int, h: Int): RadarBuilding {
        val xs = floatArrayOf(x.toFloat(), x + 20f, x + 20f, x.toFloat())
        val ys = floatArrayOf(y.toFloat(), y.toFloat(), y + 20f, y + 20f)
        return RadarBuilding(xs, ys, h.toFloat(), x + 10f, y + 10f)
    }
}
