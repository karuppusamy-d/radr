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

    // The needed regions and the possible ones.
    private fun LineMapGaps.ids(vararg regions: RegionCatalogEntry, onTheWay: Set<String> = emptySet(), settling: Set<String> = emptySet()) =
        regionsFor(regions.toList(), onTheWay, settling).let { (needed, possible) -> needed.map { it.regionId } to possible.map { it.regionId } }

    private val nothing = emptyList<String>()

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
    fun aGapIsFoundAtTheStartAndAtTheDestination() {
        for (extra in 0..20) {
            val end = 60.0 + extra * 0.1
            val atStart = LineMapGaps.along(line(0.0, km(end))) { it.longitude > km(6.1) }.gaps.single()
            assertEquals(0.0, atStart.fromMeters, 0.0)
            assertEquals(6_000.0, atStart.toMeters, 1_100.0)
            val atEnd = LineMapGaps.along(line(0.0, km(end))) { it.longitude < km(end - 6.1) }.gaps.single()
            assertEquals(end * 1_000 - 6_000, atEnd.fromMeters, 1_100.0)
            assertEquals(end * 1_000, atEnd.toMeters, 100.0)
            assertEquals(0, LineMapGaps.along(line(0.0, km(end))) { it.longitude > km(2.5) }.gaps.size)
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
    fun theOnlyLikelyRegionOfAStretchIsNeededAndCoversItsNeighboursOverlap() {
        val whole = nothingOn(line(0.0, 4.0))
        assertEquals(listOf("west", "east") to nothing, whole.ids(region("middle", 0.8, 3.2), region("west", -1.0, 2.1), region("east", 1.9, 5.0)))
    }

    @Test
    fun regionsThatFitEquallyWellAreLeftToTheRider() {
        assertEquals(nothing to listOf("near", "wide"), nothingOn(line(0.0, 1.0)).ids(region("wide", -5.0, 5.0), region("near", -0.5, 1.5)))
        // Only the east is certain, and the west can be either of two.
        val some = nothingOn(line(0.0, 4.0)).ids(region("east", 2.0, 5.0), region("a", -1.0, 2.0), region("b", -2.0, 2.0), region("beyond", 2.5, 3.5))
        assertEquals(listOf("east") to listOf("a", "b"), some)
    }

    private val towns = mapOf(
        "Bengaluru" to GeoPoint(12.97, 77.59), "Mysuru" to GeoPoint(12.30, 76.65), "Coimbatore" to GeoPoint(11.00, 76.96), "Ooty" to GeoPoint(11.41, 76.70),
        "Madikeri" to GeoPoint(12.42, 75.74), "Anantapur" to GeoPoint(14.68, 77.60), "Kurnool" to GeoPoint(15.83, 78.04),
    )

    @Test
    fun theStateOfAShortRideIsAlwaysOnTheListAndAWrongOneIsNeverTicked() {
        val routes = mapOf(
            ("Bengaluru" to "Mysuru") to setOf("in-karnataka"),
            ("Coimbatore" to "Ooty") to setOf("in-tamil-nadu"),
            ("Mysuru" to "Madikeri") to setOf("in-karnataka"),
            ("Mysuru" to "Ooty") to setOf("in-karnataka", "in-tamil-nadu"),
            ("Anantapur" to "Kurnool") to setOf("in-andhra-pradesh"),
        )
        routes.forEach { (ends, states) ->
            val gaps = nothingOn(listOf(towns.getValue(ends.first), towns.getValue(ends.second)))
            val (needed, possible) = gaps.regionsFor(BundledRegionCatalog.downloadableRegions)
            val listed = (needed + possible).map { it.regionId }
            assertTrue("$ends lists $listed", listed.containsAll(states))
            assertTrue("$ends ticks ${needed.map { it.regionId }}", states.containsAll(needed.map { it.regionId }))
            assertFalse("$ends", "in-puducherry" in listed)
        }
    }

    @Test
    fun aRegionThatOnlyCoversASliverIsNotOffered() {
        val gaps = nothingOn(line(0.0, 1.0))
        assertEquals(listOf("main") to nothing, gaps.ids(region("main", 0.0, 1.0 - km(3.0)), region("next", 0.5, 2.0)))
        assertEquals(nothing to nothing, gaps.ids(region("next", 1.0 - km(3.0), 2.0)))
    }

    @Test
    fun partsNoRegionCoversLeaveNothingToOffer() {
        val gaps = nothingOn(line(0.0, 4.0))
        assertEquals(1, gaps.gaps.size)
        assertEquals(nothing to nothing, gaps.ids(region("elsewhere", 10.0, 12.0)))
        assertEquals(listOf("start") to nothing, gaps.ids(region("start", 0.0, 1.0)))
    }

    @Test
    fun aRegionOnItsWayCountsAsCovered() {
        val gaps = nothingOn(line(0.0, 4.0))
        val west = region("west", 0.0, 2.1)
        val east = region("east", 1.9, 4.0)
        assertEquals(listOf("east") to nothing, gaps.ids(west, east, onTheWay = setOf("west")))
        assertEquals(nothing to nothing, gaps.ids(west, east, onTheWay = setOf("west", "east")))
    }

    @Test
    fun aRegionOnItsWayAnswersAnUnclearStretchOnlyWhenItWasPickedForIt() {
        val gaps = nothingOn(line(0.0, 4.0))
        val a = region("a", 0.0, 4.0)
        val b = region("b", 0.0, 4.0)
        assertEquals(nothing to listOf("b"), gaps.ids(a, b, onTheWay = setOf("a")))
        assertEquals(nothing to nothing, gaps.ids(a, b, onTheWay = setOf("a"), settling = setOf("a")))
        assertEquals(nothing to nothing, gaps.ids(a, b, onTheWay = setOf("a", "b")))
        // It is certain for the west, so it is not in doubt where the boxes overlap either.
        assertEquals(nothing to nothing, gaps.ids(a, region("b", 2.0, 5.0), onTheWay = setOf("a")))
    }

    @Test
    fun aPossibleRegionIsOnlyCertainToBeMissingWhereNothingIsOnItsWay() {
        val gaps = nothingOn(line(0.0, 4.0))
        val (a, b, c) = listOf(region("a", 0.0, 2.0), region("b", 0.0, 2.0), region("c", 2.0, 4.0))
        val d = region("d", 2.0, 4.0)
        assertTrue(gaps.regionsFor(listOf(a, b)).mustChoose)
        assertFalse(gaps.regionsFor(listOf(a, b), onTheWay = setOf("a")).mustChoose)
        assertTrue(gaps.regionsFor(listOf(a, b, c, d), onTheWay = setOf("a")).mustChoose)
        assertFalse(gaps.regionsFor(listOf(a, c)).mustChoose)
    }

    @Test
    fun namesTheRegionsOnTheirWayThatWereLeftOutOfTheChoice() {
        val gaps = nothingOn(line(0.0, 4.0))
        val (a, b, c) = listOf(region("a", 0.0, 2.0), region("b", 0.0, 2.0), region("c", 2.0, 4.0))
        fun loading(onTheWay: Set<String>, settling: Set<String> = emptySet()) = gaps.regionsFor(listOf(a, b, c), onTheWay, settling).loading.map { it.regionId }
        assertEquals(nothing, loading(emptySet()))
        assertEquals(listOf("a"), loading(setOf("a")))
        assertEquals(listOf("a", "b"), loading(setOf("a", "b")))
        // Nothing is asked about a stretch that is certain or picked.
        assertEquals(nothing, loading(setOf("c")))
        assertEquals(nothing, loading(setOf("a"), settling = setOf("a")))
    }

    @Test
    fun theMostUsefulRegionComesFirst() {
        assertEquals(listOf("long", "short") to nothing, nothingOn(line(0.0, 4.0)).ids(region("short", 0.0, 1.0, megabytes = 30), region("long", 1.0, 4.0)))
    }

    @Test
    fun puducherrysBoxDoesNotStandInForTheStatesBetweenItsTowns() {
        // Coimbatore to Vijayawada lies fully inside the box around four towns far apart.
        val gaps = nothingOn(listOf(GeoPoint(11.0, 76.96), GeoPoint(16.5, 80.6)))
        val (needed, possible) = gaps.regionsFor(BundledRegionCatalog.downloadableRegions)
        val listed = (needed + possible).map { it.regionId }
        assertTrue("$listed", listed.containsAll(listOf("in-tamil-nadu", "in-andhra-pradesh")))
        assertFalse("in-puducherry" in listed)
        assertFalse("in-puducherry" in gaps.likelyRegions(BundledRegionCatalog.downloadableRegions).map { it.regionId })
        // With no other region left to offer, it is the only answer.
        val alone = gaps.regionsFor(BundledRegionCatalog.downloadableRegions.filter { it.regionId == "in-puducherry" })
        assertEquals(listOf("in-puducherry"), alone.needed.map { it.regionId })
    }

    @Test
    fun aRuralStateStaysOnTheListNextToADenseCity() {
        val state = region("state", -3.0, 3.0, megabytes = 110)
        assertEquals(nothing to listOf("city", "state"), nothingOn(line(0.0, 0.3)).ids(state, region("city", -0.1, 0.4, megabytes = 135)))
        assertEquals(listOf("city") to nothing, nothingOn(line(0.0, 0.3)).ids(state, region("city", -0.1, 0.4, megabytes = 400)))
    }

    @Test
    fun aBoxWithoutAnAreaPushesNoOtherRegionOut() {
        val flat = region("flat", -1.0, 2.0, height = 0.0, megabytes = 900)
        assertEquals(nothing to listOf("flat", "real"), nothingOn(line(0.0, 1.0)).ids(flat, region("real", -1.0, 2.0)))
    }

    @Test
    fun aRegionOfUnknownSizeIsStillOffered() {
        assertEquals(nothing to listOf("near", "wide"), nothingOn(line(0.0, 1.0)).ids(region("near", -0.5, 1.5, megabytes = 0), region("wide", -5.0, 5.0)))
    }
}
