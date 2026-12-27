package net.techbuz.ridehud.core.hud

import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleRideTest {

    @Test
    fun theRiderIsOnTheRouteBeforeTheTurn() {
        val remaining = SampleRide.scene.remainingRoute(SampleRide.RIDER_X, SampleRide.RIDER_Y)
        assertEquals(0f, remaining.offRouteMeters, 0.01f)
        assertEquals(SampleRide.DISTANCE, "${(remaining.ys[1] - remaining.ys[0]).toInt()} m")
    }

    @Test
    fun housesStayClearOfRoadsWaterAndThePark() {
        assertTrue("${SampleRide.buildings.size} houses", SampleRide.buildings.size > 60)
        SampleRide.buildings.forEach { house ->
            assertTrue(SampleRide.roads.none { it.isWithin(house.centroidX, house.centroidY, 6f) })
            assertTrue(!SampleRide.lake.isNear(house.centroidX, house.centroidY, 6f) && !SampleRide.park.isNear(house.centroidX, house.centroidY, 4f))
        }
    }

    @Test
    fun everyThemeColourHasSomethingToShowOnTheWatch() {
        val camera = ChaseCamera.create(200f, 200f, 0f, SampleRide.SPEED_KMH, WatchHudStyle.CHASE_RADAR_3D)
        val out = FloatArray(2)
        fun visible(x: Float, y: Float): Boolean {
            camera.project(x - SampleRide.RIDER_X, y - SampleRide.RIDER_Y, 0f, out)
            return out[0] in 0f..200f && out[1] in 0f..200f
        }
        val classes = SampleRide.roads.filter { road -> road.xs.indices.any { visible(road.xs[it], road.ys[it]) } }.map { it.roadClass }.toSet()
        assertTrue(classes.containsAll(listOf(CorridorRoadClass.MAJOR, CorridorRoadClass.MEDIUM, CorridorRoadClass.PATH, CorridorRoadClass.MINOR)))
        assertTrue(SampleRide.lake.xs.indices.any { visible(SampleRide.lake.xs[it], SampleRide.lake.ys[it]) })
        assertTrue(SampleRide.hazardXs.indices.any { visible(SampleRide.hazardXs[it], SampleRide.hazardYs[it]) })
    }
}
