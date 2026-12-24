package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.SearchResult
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.search.PlaceSearchException
import com.radr.offline.valhalla.search.PlaceSearchResult
import com.radr.offline.valhalla.search.SqlitePlaceSearch

// [kind] is the exact type in region packs. A category would mix types: "health" also holds clinics and pharmacies.
enum class NearbyPlace(val kind: String, val label: String, val plural: String) {
    FUEL("fuel", "Fuel", "fuel stations"),
    CHARGING("charging_station", "Charging", "charging stations"),
    HOSPITAL("hospital", "Hospital", "hospitals"),
    POLICE("police", "Police", "police stations"),
    TOILETS("toilets", "Toilets", "toilets"),
}

class NearbyPlacesException(message: String, cause: Throwable? = null) : Exception(message, cause)

// Finds the closest places of one type in the installed region. It never goes online, so it costs no monthly requests.
class NearbyPlaces(
    private val nearest: suspend (focus: LatLon, kind: String, limit: Int) -> Result<List<PlaceSearchResult>>,
) {
    constructor(placeSearch: SqlitePlaceSearch) : this(placeSearch::nearest)

    suspend fun find(place: NearbyPlace, focus: GeoPoint?): Result<List<SearchResult>> {
        if (focus == null) {
            return Result.failure(NearbyPlacesException("Turn on location to find the nearest ${place.plural}."))
        }
        return nearest(LatLon(focus.latitude, focus.longitude), place.kind, LIMIT).fold(
            onSuccess = { places -> Result.success(places.map(SqliteGeocoder::toSearchResult)) },
            onFailure = { Result.failure(NearbyPlacesException(problem(place, it), it)) },
        )
    }

    private fun problem(place: NearbyPlace, failure: Throwable): String = when (failure) {
        is PlaceSearchException.NotInstalled -> "Download this region in Offline Maps to find ${place.plural} near you."
        else -> "Could not read ${place.plural} from your installed map. Try downloading the region again."
    }

    private companion object {
        const val LIMIT = 15
    }
}
