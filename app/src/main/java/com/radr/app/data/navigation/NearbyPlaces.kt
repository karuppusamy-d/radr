package com.radr.app.data.navigation

import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.RiderSafetyPolicy
import com.radr.app.domain.navigation.SearchResult
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.search.PlaceSearchException
import com.radr.offline.valhalla.search.PlaceSearchResult
import com.radr.offline.valhalla.search.SqlitePlaceSearch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Both are needed in region packs: "health" also holds clinics, and a shop that sells firewood has the kind "fuel" too.
enum class NearbyPlace(val category: String, val kind: String, val label: String, val plural: String) {
    FUEL("fuel", "fuel", "Fuel", "fuel stations"),
    CHARGING("charging", "charging_station", "Charging", "charging stations"),
    HOSPITAL("health", "hospital", "Hospital", "hospitals"),
    POLICE("emergency", "police", "Police", "police stations"),
    TOILETS("toilets", "toilets", "Toilets", "toilets"),
}

class NearbyPlacesException(message: String, cause: Throwable? = null) : Exception(message, cause)

// Finds the closest places of one type in the installed region. It never goes online, so it costs no monthly requests.
class NearbyPlaces(
    private val nearest: suspend (focus: LatLon, category: String, kind: String, limit: Int) -> Result<List<PlaceSearchResult>>,
) {
    constructor(placeSearch: SqlitePlaceSearch) : this(placeSearch::nearest)

    suspend fun find(
        place: NearbyPlace,
        lockWhileMoving: Boolean,
        nowEpochMs: () -> Long = System::currentTimeMillis,
        locate: suspend () -> LocationFix?,
    ): Result<List<SearchResult>> {
        val fix = locate()
        // A cancelled location request can return null, and that answer must not replace a newer search.
        currentCoroutineContext().ensureActive()
        if (fix == null) {
            return Result.failure(NearbyPlacesException("Turn on location to find the nearest ${place.plural}."))
        }
        // The buttons work without a ride or free roam, when only the GPS fix knows the speed.
        if (lockWhileMoving && RiderSafetyPolicy.isMoving(fix, nowEpochMs())) return Result.failure(NearbyPlacesException(MOVING_MESSAGE))
        return nearest(LatLon(fix.point.latitude, fix.point.longitude), place.category, place.kind, LIMIT).fold(
            onSuccess = { places -> Result.success(places.map(SqliteGeocoder::toSearchResult)) },
            onFailure = { Result.failure(NearbyPlacesException(problem(place, it), it)) },
        )
    }

    private fun problem(place: NearbyPlace, failure: Throwable): String = when (failure) {
        is PlaceSearchException.NotInstalled -> "Download this region in Offline Maps to find ${place.plural} near you."
        else -> "Could not read ${place.plural} from your installed map. Try downloading the region again."
    }

    companion object {
        const val MOVING_MESSAGE = "Stop riding to see places near you."
        private const val LIMIT = 15
    }
}
