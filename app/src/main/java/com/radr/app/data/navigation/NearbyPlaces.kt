package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.RiderSafetyPolicy
import com.radr.app.domain.navigation.SearchResult
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.search.PlaceSearchException
import com.radr.offline.valhalla.search.PlaceSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Both are needed in region packs: "health" also holds clinics, and a shop that sells firewood has the kind "fuel" too.
enum class NearbyPlace(val category: String, val kind: String, val label: String, val plural: String) {
    FUEL("fuel", "fuel", "Fuel", "fuel stations"),
    CHARGING("charging", "charging_station", "Charging", "charging stations"),
    HOSPITAL("health", "hospital", "Hospital", "hospitals"),
    POLICE("emergency", "police", "Police", "police stations"),
    TOILETS("toilets", "toilets", "Toilets", "toilets"),
}

// The offset is set for places along a route, and null for places around the rider.
data class NearbyResult(val place: SearchResult, val offset: LineOffset? = null)

class NearbyPlacesException(message: String, cause: Throwable? = null) : Exception(message, cause)

// Finds the closest places of one type in the installed regions. It never goes online, so it costs no monthly requests.
class NearbyPlaces(
    private val nearest: suspend (focus: LatLon, category: String, kind: String, limit: Int) -> Result<List<PlaceSearchResult>>,
) {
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

    // Places beside the road come in the order the rider reaches them, so a long route cannot push out the next pump. The others follow, closest to the route first.
    suspend fun findAlong(place: NearbyPlace, route: List<GeoPoint>): Result<List<NearbyResult>> = withContext(Dispatchers.Default) {
        val line = RouteLine(route)
        val answers = line.samples(SAMPLE_EVERY_METERS, MAX_SAMPLES).map { nearest(LatLon(it.latitude, it.longitude), place.category, place.kind, LIMIT) }
        val failure = answers.firstNotNullOfOrNull { it.exceptionOrNull() }
        if (answers.isEmpty() || (failure != null && answers.all { it.isFailure })) {
            return@withContext Result.failure(NearbyPlacesException(problem(place, failure ?: IllegalStateException("No route")), failure))
        }
        val found = answers.flatMap { it.getOrDefault(emptyList()) }
            .distinctBy { it.name to it.location }
            // The distance in each answer is from the sample point, which means nothing to the rider.
            .map { NearbyResult(SqliteGeocoder.toSearchResult(it.copy(distanceMeters = null)), line.offsetOf(GeoPoint(it.location.latitude, it.location.longitude))) }
            .filter { it.offset!!.offMeters <= MAX_OFF_ROUTE_METERS }
            .sortedWith(compareBy({ (it.offset!!.offMeters - BESIDE_ROUTE_METERS).coerceAtLeast(0.0) }, { it.offset!!.alongMeters }))
            .take(LIMIT)
            // Row ids repeat between answers, and the list on screen needs unique keys.
            .mapIndexed { i, result -> result.copy(place = result.place.copy(id = "along:$i")) }
        Result.success(found)
    }

    private fun problem(place: NearbyPlace, failure: Throwable): String = when (failure) {
        is PlaceSearchException.NotInstalled -> "Download this region in Offline Maps to find ${place.plural} near you."
        else -> "Could not read ${place.plural} from your installed maps. Try downloading the region again."
    }

    companion object {
        const val MOVING_MESSAGE = "Stop riding to see places near you."
        const val MAX_OFF_ROUTE_METERS = 5_000.0
        private const val BESIDE_ROUTE_METERS = 200.0
        private const val LIMIT = 15
        private const val SAMPLE_EVERY_METERS = 5_000.0
        private const val MAX_SAMPLES = 40
    }
}
