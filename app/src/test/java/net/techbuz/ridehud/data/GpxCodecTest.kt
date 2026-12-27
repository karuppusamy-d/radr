package net.techbuz.ridehud.data

import net.techbuz.ridehud.data.gpx.GpxCodec
import net.techbuz.ridehud.data.gpx.GpxDocument
import net.techbuz.ridehud.data.gpx.GpxFormatException
import net.techbuz.ridehud.data.gpx.GpxWaypoint
import net.techbuz.ridehud.data.gpx.placesToSave
import net.techbuz.ridehud.data.gpx.trip
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SidecarGeoPoint
import net.techbuz.ridehud.core.protocol.SidecarPolyline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.Instant
import java.util.Locale

class GpxCodecTest {

    @Test
    fun exportThenParseRoundTripsTrackAndEscapedName() {
        val label = "Tea & <Snacks> \"Stop\""
        val points = (0 until 50).map { i -> GeoPoint(13.05801 + i * 0.00037, 80.25403 - i * 0.00011) }
        val entry = RideLogEntry(
            id = "ride-1",
            startedAtEpochMs = Instant.parse("2026-12-19T10:00:00Z").toEpochMilli() + 750,
            endedAtEpochMs = Instant.parse("2026-12-19T11:02:03Z").toEpochMilli(),
            distanceMeters = 12_345,
            durationSeconds = 3_723,
            riderProfile = RiderProfile.MOTORCYCLE,
            destinationLabel = label,
            encodedTrack = SidecarPolyline.encodeCoordinates(points.map { SidecarGeoPoint(it.latitude, it.longitude) }, 5),
            pointCount = points.size,
        )

        val previous = Locale.getDefault()
        val xml = try {
            Locale.setDefault(Locale.GERMANY)
            GpxCodec.exportRide(entry)
        } finally {
            Locale.setDefault(previous)
        }

        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
        assertTrue(xml.contains("xmlns=\"http://www.topografix.com/GPX/1/1\""))
        assertTrue(xml.contains("version=\"1.1\""))
        assertTrue(xml.contains("creator=\"RideHud\""))
        assertTrue(xml.contains("<time>2026-12-19T10:00:00Z</time>"))
        assertTrue(xml.contains("Tea &amp; &lt;Snacks&gt; &quot;Stop&quot;"))
        assertTrue(xml.contains("<desc>Distance 12.35 km, duration 1:02:03</desc>"))
        assertTrue(xml.contains("<trkpt lat=\"13.058010\" lon=\"80.254030\"/>"))
        assertFalse(xml.contains("<Snacks>"))

        val parsed = GpxCodec.parse(xml)
        assertEquals(label, parsed.name)
        assertTrue(parsed.waypoints.isEmpty())
        val expected = entry.trackPoints()
        assertEquals(expected.size, parsed.track.size)
        expected.zip(parsed.track).forEach { (a, b) ->
            assertEquals(a.latitude, b.latitude, 1e-6)
            assertEquals(a.longitude, b.longitude, 1e-6)
        }
    }

    @Test
    fun parsesWaypointsRoutesAndTracksInDocumentOrder() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Hand" xmlns="http://www.topografix.com/GPX/1/1">
              <metadata><name>  Coastal
                loop </name></metadata>
              <wpt lat="13.0500" lon="80.2800"><name>Lighthouse</name><ele>12</ele></wpt>
              <wpt lat="13.0600" lon="80.2700"></wpt>
              <rte>
                <name>Route name</name>
                <rtept lat="13.1" lon="80.1"><name>ignored</name></rtept>
                <rtept lat="13.2" lon="80.2"/>
              </rte>
              <trk>
                <name>Track name</name>
                <trkseg>
                  <trkpt lat="13.3" lon="80.3"><ele>4</ele></trkpt>
                  <trkpt lat="13.4" lon="80.4"/>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent()

        val doc = GpxCodec.parse(xml)

        assertEquals("Coastal loop", doc.name)
        assertEquals(
            listOf(GpxWaypoint("Lighthouse", GeoPoint(13.05, 80.28)), GpxWaypoint(null, GeoPoint(13.06, 80.27))),
            doc.waypoints,
        )
        assertEquals(
            listOf(GeoPoint(13.1, 80.1), GeoPoint(13.2, 80.2), GeoPoint(13.3, 80.3), GeoPoint(13.4, 80.4)),
            doc.track,
        )
        assertEquals(listOf(GpxWaypoint("ignored", GeoPoint(13.1, 80.1)), GpxWaypoint(null, GeoPoint(13.2, 80.2))), doc.routePoints)
    }

    @Test
    fun aRouteBecomesATripWithStopsAndLongerFilesOnlyTheirEnd() {
        val names = listOf("Start", "Tea", null, "Hill")
        val points = names.mapIndexed { i, name -> GpxWaypoint(name, GeoPoint(13.0 + i, 80.0)) }
        val route = GpxDocument("Loop", emptyList(), points.map { it.point }, points)
        val trip = route.trip(maxStops = 8)!!
        assertEquals(listOf("Start", "Tea", "Loop 3"), trip.stops.map { it.label })
        assertEquals("Hill", trip.destination.label)
        assertTrue(trip.isExact)

        val long = route.trip(maxStops = 2)!!
        assertEquals(emptyList<Any>() to "Hill", long.stops to long.destination.label)
        assertFalse(long.isExact)

        val track = GpxDocument(null, emptyList(), listOf(GeoPoint(1.0, 2.0), GeoPoint(3.0, 4.0)))
        assertEquals("GPX (track end)", track.trip(8)!!.destination.label)
        assertFalse(track.trip(8)!!.isExact)
        assertEquals(listOf("GPX (track end)"), track.placesToSave().map { it.label })

        val marked = track.copy(waypoints = points)
        assertEquals(track.trip(8), marked.trip(8))
        assertEquals(4, marked.placesToSave().size)
        val waypointsOnly = GpxDocument("Places", points, emptyList())
        assertEquals(3 to "Hill", waypointsOnly.trip(8)!!.let { it.stops.size to it.destination.label })
        assertNull(GpxDocument("Empty", emptyList(), emptyList()).trip(8))
    }

    @Test
    fun fallsBackToFirstTrackNameWithoutMetadataOrNamespace() {
        val xml = """
            <gpx version="1.0">
              <trk><name>Morning ride</name><trkseg><trkpt lat="1" lon="2"/></trkseg></trk>
              <rte><name>Second</name></rte>
            </gpx>
        """.trimIndent()

        val doc = GpxCodec.parse(xml)
        assertEquals("Morning ride", doc.name)
        assertEquals(listOf(GeoPoint(1.0, 2.0)), doc.track)

        assertNull(GpxCodec.parse("<gpx xmlns=\"http://www.topografix.com/GPX/1/1\"/>").name)
    }

    @Test
    fun rejectsDoctypeAndExternalEntities() {
        val xxe = """
            <?xml version="1.0"?>
            <!DOCTYPE gpx [<!ENTITY secret SYSTEM "file:///etc/passwd">]>
            <gpx version="1.1"><wpt lat="1" lon="2"><name>&secret;</name></wpt></gpx>
        """.trimIndent()
        assertThrows(GpxFormatException::class.java) { GpxCodec.parse(xxe) }

        val bomb = """
            <!doctype gpx [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;">]>
            <gpx><metadata><name>&b;</name></metadata></gpx>
        """.trimIndent()
        assertThrows(GpxFormatException::class.java) { GpxCodec.parse(bomb) }
    }

    @Test
    fun rejectsNonGpxRootAndMalformedXml() {
        assertThrows(GpxFormatException::class.java) { GpxCodec.parse("<kml><Placemark/></kml>") }
        assertThrows(GpxFormatException::class.java) { GpxCodec.parse("<gpx><trk><trkseg></trk></gpx>") }
        assertThrows(GpxFormatException::class.java) { GpxCodec.parse("") }
        assertThrows(GpxFormatException::class.java) { GpxCodec.parse("not xml") }
    }

    @Test
    fun skipsPointsWithInvalidCoordinates() {
        val xml = """
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="95" lon="10"><name>Too far</name></wpt>
              <wpt lat="45" lon="10"><name>Fine</name></wpt>
              <trk><trkseg>
                <trkpt lat="abc" lon="10"/>
                <trkpt lat="10" lon="181"/>
                <trkpt lat="NaN" lon="10"/>
                <trkpt lat="10" lon="Infinity"/>
                <trkpt lat="10"/>
                <trkpt lat=" 10.5 " lon="-20.25"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent()

        val doc = GpxCodec.parse(xml)
        assertEquals(listOf(GpxWaypoint("Fine", GeoPoint(45.0, 10.0))), doc.waypoints)
        assertEquals(listOf(GeoPoint(10.5, -20.25)), doc.track)
    }

    @Test
    fun rejectsInputsOverEightMegabytes() {
        val oversized = "<gpx>" + " ".repeat(GpxCodec.MAX_INPUT_BYTES) + "</gpx>"
        assertThrows(GpxFormatException::class.java) { GpxCodec.parse(oversized) }

        val stream = ByteArrayInputStream(ByteArray(GpxCodec.MAX_INPUT_BYTES + 1) { ' '.code.toByte() })
        assertThrows(GpxFormatException::class.java) { GpxCodec.parse(stream) }
    }

    @Test
    fun parsesUtf8StreamWithByteOrderMark() {
        val body = "<gpx><wpt lat=\"1\" lon=\"2\"><name>Caf\u00e9</name></wpt></gpx>".toByteArray(Charsets.UTF_8)
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body

        val doc = GpxCodec.parse(ByteArrayInputStream(withBom))
        assertEquals(listOf(GpxWaypoint("Caf\u00e9", GeoPoint(1.0, 2.0))), doc.waypoints)
    }
}
