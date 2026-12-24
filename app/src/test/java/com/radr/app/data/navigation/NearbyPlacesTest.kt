package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.map.MapTokenPaint
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.search.PlaceSearchException
import com.radr.offline.valhalla.search.PlaceSearchResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyPlacesTest {
    private val rider = GeoPoint(9.9252, 78.1198)

    @Test
    fun asksForTheExactKindAndKeepsNearestFirstOrder() = runTest {
        var asked: Pair<LatLon, String>? = null
        val nearby = NearbyPlaces { focus, kind, _ ->
            asked = focus to kind
            Result.success(listOf(toilet(1, "Toilets", 400.0), toilet(2, "Bus stand toilets", 2_300.0)))
        }

        val found = nearby.find(NearbyPlace.TOILETS, rider).getOrThrow()

        assertEquals(LatLon(9.9252, 78.1198) to "toilets", asked)
        assertEquals(listOf("Toilets", "Bus stand toilets"), found.map { it.title })
        assertEquals("Toilets, Madurai - 2.3 km (offline)", found[1].subtitle)
        assertEquals(GeoPoint(9.92, 78.12), found[0].point)
    }

    @Test
    fun explainsAMissingLocationWithoutSearching() = runTest {
        var asked = false
        val nearby = NearbyPlaces { _, _, _ ->
            asked = true
            Result.success(emptyList())
        }

        val failure = nearby.find(NearbyPlace.FUEL, focus = null).exceptionOrNull()

        assertEquals("Turn on location to find the nearest fuel stations.", failure?.message)
        assertEquals(false, asked)
    }

    @Test
    fun pointsToOfflineMapsWhenNoRegionIsInstalled() = runTest {
        val nearby = NearbyPlaces { _, _, _ -> Result.failure(PlaceSearchException.NotInstalled(null)) }

        val failure = nearby.find(NearbyPlace.POLICE, rider).exceptionOrNull()

        assertEquals("Download this region in Offline Maps to find police stations near you.", failure?.message)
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
}
