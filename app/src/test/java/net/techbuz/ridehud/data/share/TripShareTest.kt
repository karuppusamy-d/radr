package net.techbuz.ridehud.data.share

import net.techbuz.ridehud.data.gpx.GpxCodec
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.ui.writeTrip
import net.techbuz.ridehud.core.protocol.RiderProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TripShareTest {
    @get:Rule val temp = TemporaryFolder()

    private fun place(lat: Double, lon: Double, name: String? = null) = SharedPoint(GeoPoint(lat, lon), name)

    private val trip = OutgoingShare.Trip(
        destination = place(12.6208, 80.1945, "Mahabalipuram & Beach"),
        stops = listOf(place(13.0604, 80.258, "Tea"), place(-1.5, 80.2)),
        profile = RiderProfile.MOTORCYCLE,
    )

    @Test
    fun aSharedTripOpensAgainInRideHudWithTheSamePlaces() {
        val read = SharedLocationParser.parse(trip.message) as SharedLocation.Place
        assertEquals(trip.destination.point, read.destination.point)
        assertEquals(trip.stops.map { it.point }, read.stops.map { it.point })
        assertEquals("Mahabalipuram & Beach", read.destination.label)
        val direct = OutgoingShare.Trip(place(12.6, 80.1, "Cafe via Road"), emptyList(), RiderProfile.MOTORCYCLE)
        assertEquals("Cafe via Road", (SharedLocationParser.parse(direct.message) as SharedLocation.Place).destination.label)
        val both = trip.copy(destination = place(12.6, 80.1, "Cafe via Road"))
        assertEquals("Cafe via Road", (SharedLocationParser.parse(both.message) as SharedLocation.Place).destination.label)
        val unnamed = trip.copy(destination = place(12.6, 80.1))
        assertEquals(null, (SharedLocationParser.parse(unnamed.message) as SharedLocation.Place).destination.label)
        val spot = OutgoingShare.Place(place(13.0604, 80.258, "Tea"))
        assertEquals(spot.place.point, (SharedLocationParser.parse(spot.message) as SharedLocation.Place).destination.point)
    }

    @Test
    fun theRidersPositionIsLeftOutUnlessAskedFor() {
        assertFalse(trip.message.contains("origin"))
        assertFalse(trip.gpx().contains("Start"))
        val withMe = trip.copy(from = GeoPoint(13.1, 80.3))
        assertTrue(withMe.link.contains("&origin=13.100000,80.300000&"))
        assertEquals(4, GpxCodec.parse(withMe.gpx()).routePoints.size)
    }

    @Test
    fun theLinkSaysHowTheRiderTravels() {
        assertTrue(trip.link.endsWith("&waypoints=13.060400,80.258000%7C-1.500000,80.200000&travelmode=two-wheeler"))
        assertTrue(trip.copy(profile = RiderProfile.BICYCLE).link.endsWith("&travelmode=bicycling"))
        assertEquals("Ride to Mahabalipuram & Beach via Tea", trip.title)
        assertFalse(trip.copy(stops = List(3) { trip.stops[0] }).exceedsBrowserStops)
        assertTrue(trip.copy(stops = List(4) { trip.stops[0] }).exceedsBrowserStops)
    }

    @Test
    fun theGpxFileKeepsNamesAndOrder() {
        val read = GpxCodec.parse(trip.gpx())
        assertEquals(listOf("Tea", null, "Mahabalipuram & Beach"), read.routePoints.map { it.name })
        assertEquals((trip.stops + trip.destination).map { it.point }, read.routePoints.map { it.point })
    }

    @Test
    fun onlyTheLatestSharedFileIsKept() {
        val folder = File(temp.root, "shared")
        writeTrip(folder, trip.copy(from = GeoPoint(13.1, 80.3)))
        val file = writeTrip(folder, trip)
        assertEquals("Ride-to-Mahabalipuram-Beach-via-Tea.gpx", file.name)
        assertEquals(listOf(file), folder.listFiles()!!.toList())
        assertEquals("Ride-to.gpx", writeTrip(folder, trip.copy(destination = place(1.0, 2.0, "\u0b95"), stops = emptyList())).name)
    }
}
