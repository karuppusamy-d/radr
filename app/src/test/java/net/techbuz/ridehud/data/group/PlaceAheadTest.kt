package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.haversineMeters
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceAheadTest {
    private fun at(east: Int, north: Int) = GeoPoint(north / 111_195.0, east / 111_195.0)

    // A kilometre north, and then a kilometre east.
    private val line = RouteLine(listOf(at(0, 0), at(0, 1_000), at(1_000, 1_000)))

    private fun rider(east: Int, north: Int, along: Int, kmh: Int = 72, heading: Double = 0.0, isOnRoute: Boolean = true) =
        positionAt(along, kmh).copy(point = at(east, north), headingDegrees = heading, isOnRoute = isOnRoute)

    private fun assertNear(east: Int, north: Int, place: GeoPoint?) = assertEquals("$place", 0.0, haversineMeters(at(east, north), checkNotNull(place)), 1.5)

    // 72 km/h are 20 m a second.
    @Test
    fun `along the line, also around a bend`() {
        assertNear(0, 540, rider(0, 500, 500).ahead(2_000, line))
        assertNear(30, 1_000, rider(0, 990, 990).ahead(2_000, line))
        assertNear(0, 500, rider(0, 500, 500).ahead(-500, line))
    }

    @Test
    fun `never further than a few seconds`() {
        assertNear(0, 580, rider(0, 500, 500).ahead(4_000, line))
        assertNear(0, 580, rider(0, 500, 500).ahead(40_000, line))
        assertNear(50, 500, rider(0, 500, 500, heading = 90.0, isOnRoute = false).ahead(40_000, line))
        assertNear(1_000, 1_000, rider(990, 1_000, 1_990, heading = 90.0).ahead(4_000, line))
    }

    @Test
    fun `beside the line it stays as far from it`() = assertNear(8, 540, rider(8, 500, 500).ahead(2_000, line))

    // Somebody comes back to help, or has turned off at a junction.
    @Test
    fun `riding back goes back, and turning off goes nowhere`() {
        assertNear(0, 460, rider(0, 500, 500, heading = 175.0).ahead(2_000, line))
        assertNear(0, 540, rider(0, 500, 500, heading = 320.0).ahead(2_000, line))
        assertNull(rider(0, 500, 500, heading = 90.0).ahead(2_000, line))
        assertNull(rider(0, 500, 500, heading = 270.0).ahead(2_000, line))
    }

    // Out and back on the same road: the reported distance tells which way.
    @Test
    fun `where the line passes twice it is the reported pass`() {
        val loop = RouteLine(listOf(at(0, 0), at(0, 1_000), at(5, 1_000), at(5, 0)))
        assertNear(0, 540, rider(2, 500, 500).ahead(2_000, loop)?.let { GeoPoint(it.latitude, 0.0) })
        assertNear(0, 460, rider(3, 500, 1_505, heading = 180.0).ahead(2_000, loop)?.let { GeoPoint(it.latitude, 0.0) })
    }

    @Test
    fun `a guess stays on the earth`() {
        for (edge in listOf(GeoPoint(90.0, 0.0), GeoPoint(-90.0, 0.0), GeoPoint(10.0, 180.0))) {
            assertNull(rider(0, 0, 0, heading = 80.0, isOnRoute = false).copy(point = edge).ahead(2_000, line))
        }
    }

    @Test
    fun `away from the line, or on another version of it, straight on`() {
        assertNear(40, 500, rider(0, 500, 300, heading = 90.0, isOnRoute = false).ahead(2_000, line))
        assertNear(0, 540, rider(0, 500, 500).ahead(2_000, null))
        // The direction of somebody who walks is noise.
        assertNull(rider(0, 500, 300, kmh = 9, isOnRoute = false).ahead(2_000, line))
    }

    @Test
    fun `nobody who stands, has no GPS or has arrived is moved`() {
        val moving = rider(0, 500, 500)
        assertNotNull(moving.ahead(2_000, line))
        for (still in listOf(moving.copy(isStanding = true), moving.copy(hasNoGps = true), moving.copy(hasArrived = true), moving.copy(speedKmh = 2))) assertNull(still.ahead(2_000, line))
    }
}
