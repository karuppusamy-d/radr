package net.techbuz.ridehud.data.map

import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionBbox
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LineMapGapsTest {

    // On the equator one degree is 111 km, so these lines run east and longitude alone says where a point is.
    private fun line(fromLon: Double, toLon: Double) = listOf(GeoPoint(0.0, fromLon), GeoPoint(0.0, toLon))

    private fun km(kilometers: Double) = kilometers / 111.195

    private fun region(id: String, west: Double, east: Double, height: Double = 1.0, megabytes: Long = 100) = RegionCatalogEntry(
        regionId = id,
        displayName = id,
        countryCode = "IN",
        bbox = RegionBbox(west, -height / 2, east, height / 2),
        buildDate = "2026-12-20",
        osmTimestamp = "2026-12-20",
        downloadBytes = megabytes * 1_000_000,
    )

    private fun nothingOn(line: List<GeoPoint>) = LineMapGaps.along(line) { false }

    private fun LineMapGaps.ids(vararg regions: RegionCatalogEntry, onTheWay: Set<String> = emptySet()) =
        regionsToCover(regions.toList(), onTheWay).map { it.regionId }

    @Test
    fun findsWhereTheMapEndsAndStartsAgain() {
        val gap = LineMapGaps.along(line(0.0, km(300.0))) { it.longitude !in km(100.0)..km(140.0) }.gaps.single()
        assertEquals(100_000.0, gap.fromMeters, 2_000.0)
        assertEquals(140_000.0, gap.toMeters, 2_000.0)
        assertTrue(gap.samples.all { it.longitude in km(100.0)..km(140.0) })
    }

    @Test
    fun aGapOfAFewKilometresIsFoundAnywhereOnALongRouteButASliverIsNot() {
        for (start in 0..20) {
            val from = 200.0 + start * 0.2
            fun gaps(length: Double) = LineMapGaps.along(line(0.0, km(500.0))) { it.longitude !in km(from)..km(from + length) }.gaps.size
            assertEquals("7 km from $from", 1, gaps(7.0))
            assertEquals("3 km from $from", 0, gaps(3.0))
        }
    }

    @Test
    fun staysCheapOnALongRoute() {
        var checks = 0
        LineMapGaps.along(line(0.0, km(600.0))) { checks++ >= 0 }
        assertTrue("$checks checks", checks in 200..400)
    }

    @Test
    fun aShortTripWithoutAnyMapCounts() {
        assertEquals(1, nothingOn(line(0.0, km(3.0))).gaps.size)
        assertEquals(0, LineMapGaps.along(line(0.0, km(3.0))) { it.longitude > km(1.0) }.gaps.size)
    }

    @Test
    fun aLineWithoutLengthHasNoGaps() {
        val here = GeoPoint(1.0, 1.0)
        listOf(emptyList(), listOf(here), listOf(here, here)).forEach { assertEquals(0, nothingOn(it).gaps.size) }
    }

    @Test
    fun picksTheFewestRegionsAndNotEveryBoxOnTheWay() {
        val whole = nothingOn(line(0.0, 4.0))
        // The middle box covers the most on its own, but the two others do without it.
        assertEquals(setOf("west", "east"), whole.ids(region("middle", 0.8, 3.2), region("west", -1.0, 2.0), region("east", 2.0, 5.0)).toSet())
        assertEquals(listOf("big"), whole.ids(region("a", 0.0, 2.0), region("b", 2.0, 4.0), region("big", -1.0, 5.0, megabytes = 300)))
    }

    @Test
    fun theSmallerBoxWinsWhenEitherWouldDo() {
        assertEquals(listOf("near"), nothingOn(line(0.0, 1.0)).ids(region("wide", -5.0, 5.0, megabytes = 900), region("near", -0.5, 1.5)))
    }

    @Test
    fun aRegionThatOnlyCoversASliverIsNotOffered() {
        val gaps = nothingOn(line(0.0, 1.0))
        assertEquals(listOf("main"), gaps.ids(region("main", 0.0, 1.0 - km(3.0)), region("next", 0.5, 2.0)))
        assertEquals(emptyList<String>(), gaps.ids(region("next", 1.0 - km(3.0), 2.0)))
    }

    @Test
    fun partsNoRegionCoversLeaveNothingToOffer() {
        val gaps = nothingOn(line(0.0, 4.0))
        assertEquals(1, gaps.gaps.size)
        assertEquals(emptyList<String>(), gaps.ids(region("elsewhere", 10.0, 12.0)))
        assertEquals(listOf("start"), gaps.ids(region("start", 0.0, 1.0)))
    }

    @Test
    fun aRegionOnItsWayCountsAsCovered() {
        val gaps = nothingOn(line(0.0, 4.0))
        val west = region("west", 0.0, 2.1)
        val east = region("east", 1.9, 4.0)
        assertEquals(listOf("east"), gaps.ids(west, east, onTheWay = setOf("west")))
        assertEquals(emptyList<String>(), gaps.ids(west, east, onTheWay = setOf("west", "east")))
        assertFalse(gaps.touches(region("elsewhere", 10.0, 12.0)))
    }

    @Test
    fun theMostUsefulRegionComesFirst() {
        assertEquals(listOf("long", "short"), nothingOn(line(0.0, 4.0)).ids(region("short", 0.0, 1.0, megabytes = 30), region("long", 1.0, 4.0)))
    }

    @Test
    fun puducherrysBoxDoesNotStandInForTheStatesBetweenItsTowns() {
        // Coimbatore to Vijayawada lies fully inside the box around four towns far apart.
        val gaps = nothingOn(listOf(GeoPoint(11.0, 76.96), GeoPoint(16.5, 80.6)))
        val picked = gaps.regionsToCover(BundledRegionCatalog.downloadableRegions).map { it.regionId }
        assertEquals(setOf("in-tamil-nadu", "in-andhra-pradesh"), picked.toSet())
        // With no other region left to offer, it is the only answer.
        assertEquals(listOf("in-puducherry"), gaps.regionsToCover(BundledRegionCatalog.downloadableRegions.filter { it.regionId == "in-puducherry" }).map { it.regionId })
    }

    @Test
    fun aRegionOfUnknownSizeIsStillOffered() {
        assertEquals(listOf("near"), nothingOn(line(0.0, 1.0)).ids(region("near", -0.5, 1.5, megabytes = 0), region("wide", -5.0, 5.0)))
    }
}
