package net.techbuz.ridehud.data.share

import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedLocationParserTest {
    private val chennai = GeoPoint(13.0827, 80.2707)
    private val bengaluru = GeoPoint(12.9716, 77.5946)

    private fun place(text: String) = SharedLocationParser.parse(text) as SharedLocation.Place

    @Test
    fun `reads what chat apps send for a location`() {
        // Telegram, Element and Signal, taken from their published source.
        assertEquals(chennai, place("geo:13.0827,80.2707?q=13.0827,80.2707").destination.point)
        assertEquals(SharedPoint(chennai, "Asha's place"), place("geo:0,0?q=13.082700,80.270700 (Asha%27s+place)").destination)
        val signal = place("Marina Beach\nChennai\nhttps://maps.google.com/maps?q=13.0827%2C80.2707")
        assertEquals(SharedPoint(chennai, "Marina Beach"), signal.destination)
        assertEquals(chennai, place("http://maps.google.com/maps?saddr=&daddr=13.082700,80.270700").destination.point)
    }

    @Test
    fun `reads the link WhatsApp sends for a location`() {
        // The shape was copied from a message a rider received; these coordinates are made up.
        assertEquals(SharedLocation.Place(SharedPoint(chennai)), place("https://maps.google.com/?q=13.082700,80.270700"))
    }

    @Test
    fun `reads start and destination when both are coordinates`() {
        val path = place("https://www.google.com/maps/dir/12.9716,77.5946/13.0827,80.2707/@13.0,79.0,8z/data=!4m2!4m1!3e0")
        assertEquals(bengaluru, path.start?.point)
        assertEquals(chennai, path.destination.point)
        val params = place("https://www.google.com/maps/dir/?api=1&origin=12.9716,77.5946&destination=13.0827,80.2707&waypoints=12.9,79.1%7C12.8,79.7")
        assertEquals(bengaluru, params.start?.point)
        assertEquals(listOf(GeoPoint(12.9, 79.1), GeoPoint(12.8, 79.7)), params.stops.map { it.point })
        assertEquals(0, params.skippedStops)
        val mixed = place("https://www.google.com/maps/dir/12.9716,77.5946/12.9,79.1/Vellore/13.0827,80.2707")
        assertEquals(listOf(GeoPoint(12.9, 79.1)), mixed.stops.map { it.point })
        assertEquals(1, mixed.skippedStops)
        val via = place("https://www.google.com/maps/dir/?api=1&destination=13.0827,80.2707&waypoints=via:12.9,79.1%7Cplace_id:abc")
        assertEquals(listOf(GeoPoint(12.9, 79.1)) to 1, via.stops.map { it.point } to via.skippedStops)
        assertEquals(bengaluru, place("https://maps.apple.com/?saddr=12.9716,77.5946&daddr=13.0827,80.2707").start?.point)
    }

    @Test
    fun `an empty or named start means the rider's own position`() {
        val empty = place("https://www.google.com/maps/dir//13.0827,80.2707")
        assertNull(empty.start)
        assertEquals(chennai, empty.destination.point)
        assertNull(place("https://www.google.com/maps/dir/Bengaluru/13.0827,80.2707").start)
    }

    @Test
    fun `never mistakes the map view for the place`() {
        val link = "https://www.google.com/maps/place/Marina+Beach/@13.05,80.28,15z/data=!3m1!4b1!4m6!3m5!8m2!3d13.0500!4d80.2824"
        assertEquals(SharedLocation.Named("Marina Beach"), SharedLocationParser.parse(link))
        assertEquals(SharedLocation.Named("Marina Beach"), SharedLocationParser.parse("Marina Beach\n$link"))
        assertEquals(SharedLocation.Unreadable, SharedLocationParser.parse("https://www.google.com/maps/@13.05,80.28,15z"))
        assertEquals(SharedLocation.Unreadable, SharedLocationParser.parse("https://www.google.com/maps/place/13%C2%B004'57.7%22N+80%C2%B016'14.5%22E/@13.05,80.28,15z"))
    }

    @Test
    fun `short links offer the shared name or explain themselves`() {
        val link = "https://maps.app.goo.gl/AbCdEf123"
        assertEquals(SharedLocation.Named("Hotel Saravana Bhavan"), SharedLocationParser.parse("Hotel Saravana Bhavan\n12 Usman Rd, Chennai\n$link"))
        assertEquals(SharedLocation.ShortLink, SharedLocationParser.parse(link))
        assertEquals(SharedLocation.ShortLink, SharedLocationParser.parse("Dropped pin\n$link"))
    }

    @Test
    fun `reads other map links and navigation intents`() {
        assertEquals(SharedPoint(chennai, "Marina"), place("https://maps.apple.com/?ll=13.0827,80.2707&q=Marina").destination)
        assertEquals(chennai, place("https://www.openstreetmap.org/?mlat=13.0827&mlon=80.2707#map=15/1/2").destination.point)
        assertEquals(chennai, place("https://osmand.net/map?pin=13.0827,80.2707#15/1/2").destination.point)
        assertEquals(chennai, place("google.navigation:q=13.0827,80.2707&mode=l").destination.point)
        assertEquals(SharedLocation.Named("MG Road, Bengaluru"), SharedLocationParser.parse("google.navigation:q=MG+Road,+Bengaluru"))
        assertEquals(SharedLocation.Named("MG Road"), SharedLocationParser.parse("geo:0,0?q=MG%20Road"))
    }

    @Test
    fun `reads coordinates in a message but not other numbers`() {
        assertEquals(chennai, place("Meet here 13.0827, 80.2707 at 6").destination.point)
        assertEquals(SharedLocation.Named("Paid 12,50 on 24.12"), SharedLocationParser.parse("Paid 12,50 on 24.12"))
    }

    @Test
    fun `keeps labels and coordinates that end in punctuation`() {
        assertEquals(SharedPoint(chennai, "Cafe"), place("https://maps.google.com/?q=13.0827,80.2707(Cafe)").destination)
        assertEquals(SharedPoint(chennai, "Cafe"), place("Look (https://maps.google.com/?q=13.0827,80.2707(Cafe)).").destination)
        assertEquals(SharedPoint(chennai, "Cafe"), place("Try this geo:0,0?q=13.0827,80.2707(Cafe)").destination)
        assertEquals(chennai, place("(https://maps.google.com/?q=13.0827,80.2707)").destination.point)
        assertEquals(chennai, place("Meet me at 13.0827, 80.2707.").destination.point)
        assertEquals(chennai, place("geo:13.0827,80.2707 see you there").destination.point)
    }

    @Test
    fun `reads long decimals and compass letters`() {
        assertEquals(13.0827, place("geo:13.08270000000000000001,80.27070000000000000001").destination.point.latitude, 1e-9)
        assertEquals(GeoPoint(40.7128, -74.006), place("40.7128, 74.0060 W").destination.point)
        assertEquals(GeoPoint(-33.8688, 151.2093), place("33.8688 S, 151.2093 E").destination.point)
        assertEquals(GeoPoint(40.7128, -74.006), place("40.7128 n, 74.0060 w").destination.point)
        assertEquals(chennai, place("13.0827, 80.2707 West gate").destination.point)
        assertEquals(GeoPoint(40.7128, -74.006), place("Meet at 40.7128 n, 74.0060 w at 6").destination.point)
        assertEquals(GeoPoint(40.7128, -74.006), place("40.7128, 74.0060 w (Central Park)").destination.point)
        assertEquals(GeoPoint(40.7128, -74.006), place("40.7128\u00B0, 74.0060\u00B0 w cafe").destination.point)
        assertEquals(chennai, place("13.0827, 80.2707 w/ Ravi").destination.point)
        assertEquals(chennai, place("13.0827, 80.2707 w Ravi").destination.point)
        assertEquals(SharedPoint(chennai, "W Hotel Chennai"), place("13.0827, 80.2707\nW Hotel Chennai").destination)
        assertEquals(SharedPoint(chennai, "W Hotel"), place("13.0827, 80.2707 W Hotel").destination)
    }

    @Test
    fun `skips number pairs that are not places`() {
        assertEquals(SharedLocation.Named("Fuel was 12.500, 15.000"), SharedLocationParser.parse("Fuel was 12.500, 15.000"))
        assertEquals(chennai, place("Order 95.1234, 200.4567 - meet at 13.0827, 80.2707").destination.point)
    }

    @Test
    fun `directions links end at the last real stop`() {
        val travelMode = place("https://www.google.com/maps/dir/12.9716,77.5946/13.0827,80.2707/am=t/data=!4m2!4m1!3e0")
        assertEquals(bengaluru, travelMode.start?.point)
        assertEquals(chennai, travelMode.destination.point)
        assertEquals(0, travelMode.skippedStops)
        // The sender never chose a destination, so the start must not become one.
        assertEquals(SharedLocation.Unreadable, SharedLocationParser.parse("https://www.google.com/maps/dir/12.9716,77.5946//@13.0,79.0,8z"))
    }

    @Test
    fun `reads coordinates written in the path of a Google link`() {
        assertEquals(chennai, place("https://www.google.com/maps/place/13.0827,80.2707/@13.05,80.28,15z").destination.point)
        assertEquals(chennai, place("https://www.google.com/maps/search/13.0827,+80.2707?entry=tts").destination.point)
    }

    @Test
    fun `keeps the joiners Indian scripts are spelled with`() {
        val road = "\u0CB0\u0CBE\u0C9C\u0CCD\u200C\u0C95\u0CC1\u0CAE\u0CBE\u0CB0\u0CCD"
        assertEquals(SharedLocation.Named(road), SharedLocationParser.parse(road))
    }

    @Test
    fun `a search near a point does not name the point`() {
        assertEquals(SharedPoint(chennai), place("geo:13.0827,80.2707?q=restaurants").destination)
    }

    @Test
    fun `reads parameters where the link really has them`() {
        assertEquals(SharedLocation.Unreadable, SharedLocationParser.parse("https://maps.google.com/#x?q=13.0827,80.2707"))
        assertEquals(chennai, place("https://maps.google.com/?q=&ll=13.0827,80.2707").destination.point)
        assertEquals(chennai, place("https://waze.com/ul?ll=&to=ll.13.0827,80.2707").destination.point)
        assertEquals(SharedLocation.Named("Marina Beach"), SharedLocationParser.parse("Meet here\nhttps://maps.google.com/?q=Marina+Beach"))
    }

    @Test
    fun `rejects unusable and hostile input`() {
        for (bad in listOf(null, "", "   ", "geo:0,0", "geo:91,10", "geo:NaN,NaN", "geo:10,181", "https://example.com/?q=13.0827,80.2707",
            "https://maps.google.com@evil.example/maps?q=13.0827,80.2707", "https://google.com.evil.example/maps?q=13.0827,80.2707")) {
            assertEquals("$bad", SharedLocation.Unreadable, SharedLocationParser.parse(bad))
        }
        assertEquals("Homework", place("geo:0,0?q=13.0827,80.2707(\u202EHome\u0000work)").destination.label)
        assertEquals(chennai, place("geo:13.0827,80.2707?q=100%zz").destination.point)
        val started = System.nanoTime()
        SharedLocationParser.parse("1".repeat(200_000) + "(".repeat(200_000))
        SharedLocationParser.parse("geo:0,0?q=" + "1,".repeat(200_000))
        assert(System.nanoTime() - started < 2_000_000_000L)
    }
}
