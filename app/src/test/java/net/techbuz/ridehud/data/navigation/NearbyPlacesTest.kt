package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.map.MapTokenPaint
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchException
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class NearbyPlacesTest {
    private val rider = GeoPoint(9.9252, 78.1198)
    private val now = 1_000_000L

    private fun fix(kmh: Double = 0.0) = LocationFix(rider, 5.0, kmh / 3.6, null, now)

    private suspend fun NearbyPlaces.find(place: NearbyPlace, fix: LocationFix?) = find(place) { fix }

    @Test
    fun asksForTheExactKindAndKeepsNearestFirstOrder() = runTest {
        var asked: Triple<LatLon, String, String>? = null
        val nearby = NearbyPlaces(nearest = { focus, category, kind, _ ->
            asked = Triple(focus, category, kind)
            Result.success(listOf(toilet(1, "Toilets", 400.0), toilet(2, "Bus stand toilets", 2_300.0)))
        })

        val found = nearby.find(NearbyPlace.TOILETS, fix()).getOrThrow()

        assertEquals(Triple(LatLon(9.9252, 78.1198), "toilets", "toilets"), asked)
        assertEquals(listOf("Toilets", "Bus stand toilets"), found.map { it.title })
        assertEquals("Toilets, Madurai - 2.3 km (offline)", found[1].subtitle)
        assertEquals(GeoPoint(9.92, 78.12), found[0].point)
    }

    @Test
    fun explainsAMissingLocationWithoutSearching() = runTest {
        var asked = false
        val nearby = NearbyPlaces(nearest = { _, _, _, _ ->
            asked = true
            Result.success(emptyList())
        })

        val failure = nearby.find(NearbyPlace.FUEL, fix = null).exceptionOrNull()

        assertEquals("Turn on location to find the nearest fuel stations.", failure?.message)
        assertEquals(false, asked)
    }

    @Test
    fun aMovingPersonStillGetsAListWithoutARunningRide() = runTest {
        var searches = 0
        val nearby = NearbyPlaces(nearest = { _, _, _, _ -> Result.success(emptyList<PlaceSearchResult>()).also { searches += 1 } })

        assertTrue(nearby.find(NearbyPlace.FUEL, fix(kmh = 40.0)).isSuccess)
        assertEquals(1, searches)
        assertTrue(nearby.find(NearbyPlace.FUEL, fix(kmh = 5.0)).isSuccess)
        assertEquals(2, searches)
    }

    @Test
    fun aCancelledSearchNeverAnswers() = runTest {
        var answered = false
        val nearby = NearbyPlaces(nearest = { _, _, _, _ -> Result.success(emptyList()) })
        val search = launch {
            nearby.find(NearbyPlace.FUEL) { runCatching<LocationFix?> { awaitCancellation() }.getOrNull() }
            answered = true
        }
        runCurrent()
        search.cancel()
        runCurrent()
        assertEquals(false, answered)
    }

    @Test
    fun pointsToOfflineMapsWhenNoRegionIsInstalled() = runTest {
        val nearby = NearbyPlaces(nearest = { _, _, _, _ -> Result.failure(PlaceSearchException.NotInstalled(null)) })

        val failure = nearby.find(NearbyPlace.POLICE, fix()).exceptionOrNull()

        assertEquals("Download this region in Offline Maps to find police stations near you.", failure?.message)
    }

    @Test
    fun everyButtonMatchesARegionPackRule() {
        val config = Json.parseToJsonElement(File("../tools/region-builder/config/place-categories.json").readText()).jsonObject
        val pois = config.getValue("pois").jsonObject
        for (place in NearbyPlace.entries) {
            val rules = pois.getValue(place.category).jsonObject.getValue("rules").jsonArray
            assertTrue("$place", rules.any { it.jsonObject.getValue("kind").jsonPrimitive.content == place.kind })
        }
    }

    @Test
    fun waterAndRepairsAskForTheirOwnKindOnBothSearches() = runTest {
        val asked = mutableSetOf<Pair<String, String>>()
        val nearby = NearbyPlaces(nearest = { _, category, kind, _ ->
            asked += category to kind
            Result.success(emptyList())
        })
        val road = listOf(GeoPoint(10.0, 78.0), GeoPoint(10.05, 78.0))

        // An older region pack has no such rows and answers with an empty list, which must stay a list and not become an error.
        for (place in listOf(NearbyPlace.WATER, NearbyPlace.BIKE_REPAIR, NearbyPlace.MOTO_WORKSHOP)) {
            asked.clear()
            assertEquals(emptyList<SearchResult>(), nearby.find(place, fix()).getOrThrow())
            assertEquals(emptyList<NearbyResult>(), nearby.findAlong(place, road).getOrThrow())
            assertEquals(setOf(place.category to place.kind), asked)
        }
        assertEquals("drinking_water" to "drinking_water", NearbyPlace.WATER.category to NearbyPlace.WATER.kind)
        assertEquals("vehicle_service" to "bicycle_repair_station", NearbyPlace.BIKE_REPAIR.category to NearbyPlace.BIKE_REPAIR.kind)
        assertEquals("vehicle_service" to "motorcycle_repair", NearbyPlace.MOTO_WORKSHOP.category to NearbyPlace.MOTO_WORKSHOP.kind)
    }

    @Test
    fun everyButtonHasAMapMarker() {
        assertTrue(MapTokenPaint.POI_KIND_COLORS.keys.containsAll(NearbyPlace.entries.map { it.kind }))
    }

    @Test
    fun labelsAtmsAndHouseNumbersReadably() {
        val place = toilet(3, "SBI", 500.0)

        assertEquals("ATM, Madurai - 0.5 km (offline)", SqliteGeocoder.formatSubtitle(place.copy(category = "atm", kind = "atm")))
        assertEquals("Address, Madurai - 0.5 km (offline)", SqliteGeocoder.formatSubtitle(place.copy(category = "address", kind = "house")))
    }

    private fun toilet(id: Long, name: String, meters: Double) = PlaceSearchResult(
        id = id,
        name = name,
        nameEn = null,
        category = "toilets",
        kind = "toilets",
        location = LatLon(9.92, 78.12),
        context = "Madurai",
        isGenericName = id == 1L,
        importance = 0.12,
        distanceMeters = meters,
        score = 0.0,
    )

    private fun pump(id: Long, name: String, lat: Double, lon: Double) = toilet(id, name, 1.0).copy(location = LatLon(lat, lon))

    @Test
    fun placesAlongTheRouteAreSortedByHowFarOffTheRoadTheyAre() = runTest {
        val road = listOf(GeoPoint(10.0, 78.0), GeoPoint(10.2, 78.0))
        val nearby = NearbyPlaces(nearest = { _, _, _, _ ->
            Result.success(listOf(pump(1, "Far town", 10.1, 78.2), pump(2, "One km off", 10.02, 78.009), pump(3, "On the road", 10.15, 78.0001)))
        })

        val found = nearby.findAlong(NearbyPlace.FUEL, road).getOrThrow()

        assertEquals(listOf("On the road", "One km off"), found.map { it.place.title })
        assertEquals(16_700.0, found[0].offset!!.alongMeters, 100.0)
        assertEquals(985.0, found[1].offset!!.offMeters, 20.0)
        assertEquals("every row needs its own key", 2, found.map { it.place.id }.toSet().size)
    }

    @Test
    fun aLongRouteDoesNotPushOutTheNextPump() = runTest {
        val road = listOf(GeoPoint(10.0, 78.0), GeoPoint(12.7, 78.0))
        val far = List(20) { pump(it + 2L, "Far $it", 11.2 + it / 100.0, 78.0001) }
        val nearby = NearbyPlaces(nearest = { _, _, _, _ -> Result.success(far + pump(1, "Next", 10.07, 78.0006)) })

        val found = nearby.findAlong(NearbyPlace.FUEL, road).getOrThrow()

        assertEquals(listOf("Next", "Far 0", "Far 1"), found.take(3).map { it.place.title })
        assertEquals(15, found.size)
    }

    // Crowds of pumps in side streets fill the lists asked for around the start and the end, 5 km apart.
    @Test
    fun aCrowdNearTheStartDoesNotHideAPumpOnTheRoad() = runTest {
        val road = listOf(GeoPoint(10.0, 78.0), GeoPoint(10.044, 78.0))
        val crowds = List(40) { pump(it + 2L, "Side street $it", if (it < 20) 10.0 else 10.044, 78.004 + it % 20 / 5_000.0) }
        val all = crowds + pump(1, "On the road", 10.022, 78.0)
        val nearby = NearbyPlaces(nearest = { focus, _, _, limit ->
            val here = GeoPoint(focus.latitude, focus.longitude)
            Result.success(all.map { it.copy(distanceMeters = ReplayNavigationEngine.haversineMeters(here, GeoPoint(it.location.latitude, it.location.longitude))) }.sortedBy { it.distanceMeters }.take(limit))
        })

        assertEquals("On the road", nearby.findAlong(NearbyPlace.FUEL, road).getOrThrow().first().place.title)
    }

    @Test
    fun aSparseRouteIsAskedAboutOnceEveryFewKilometres() = runTest {
        var asked = 0
        val nearby = NearbyPlaces(nearest = { _, _, _, _ -> Result.success(listOf(pump(1, "Pump", 10.1, 78.0))).also { asked += 1 } })
        nearby.findAlong(NearbyPlace.FUEL, listOf(GeoPoint(10.0, 78.0), GeoPoint(10.2, 78.0))).getOrThrow()
        assertEquals(6, asked)
    }

    @Test
    fun aRoundTripKeepsTheRoadStillAhead() {
        val loop = listOf(GeoPoint(10.0, 78.0), GeoPoint(10.1, 78.0), GeoPoint(10.1, 78.1), GeoPoint(10.0, 78.1), GeoPoint(10.0, 78.0))
        val length = RouteLine(loop).lengthMeters
        val ahead = aheadOf(loop, (length - 200).toInt())
        assertEquals(loop.drop(1), ahead.drop(1))
        assertEquals(200.0, ReplayNavigationEngine.haversineMeters(loop[0], ahead[0]), 2.0)
        assertEquals("the way back", 5_000.0, RouteLine(aheadOf(loop, 5_000)).lengthMeters, 5.0)
        assertEquals("before the first position", loop, aheadOf(loop, null))
        assertEquals("a detour can be longer than the route", loop, aheadOf(loop, length.toInt() + 500))
        assertEquals("arrived", listOf(loop.last()), aheadOf(loop, 0))
    }

    @Test
    fun oneRegionThatCannotBeReadDoesNotHideTheOthers() = runTest {
        val road = listOf(GeoPoint(10.0, 78.0), GeoPoint(10.2, 78.0))
        var asked = 0
        val partly = NearbyPlaces(nearest = { _, _, _, _ -> if (asked++ == 0) Result.failure(IllegalStateException()) else Result.success(listOf(pump(1, "Pump", 10.1, 78.0))) })
        assertEquals(1, partly.findAlong(NearbyPlace.FUEL, road).getOrThrow().size)
        val none = NearbyPlaces(nearest = { _, _, _, _ -> Result.failure(PlaceSearchException.NotInstalled("maps")) })
        assertEquals("Download this region in Offline Maps to find fuel stations near you.", none.findAlong(NearbyPlace.FUEL, road).exceptionOrNull()?.message)
        assertTrue(partly.findAlong(NearbyPlace.FUEL, emptyList()).isFailure)
    }
}
