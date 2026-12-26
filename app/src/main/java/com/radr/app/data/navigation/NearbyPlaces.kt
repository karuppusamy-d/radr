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
        val answers = if (route.isEmpty()) emptyList() else answersAlong(line) { nearest(LatLon(it.latitude, it.longitude), place.category, place.kind, LIMIT) }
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

    // In a city the closest places can all lie within a kilometre, so it looks again between two points until their answers meet, starting where the rider is.
    private suspend fun answersAlong(line: RouteLine, ask: suspend (GeoPoint) -> Result<List<PlaceSearchResult>>): List<Result<List<PlaceSearchResult>>> {
        suspend fun look(along: Double) = Look(along, ask(line.pointAt(along)))
        val count = (line.lengthMeters / SAMPLE_EVERY_METERS).toInt().plus(2).coerceAtMost(MAX_SAMPLES)
        val looks = MutableList(count) { look(line.lengthMeters * it / (count - 1)) }
        var i = 0
        while (i < looks.lastIndex && looks.size < MAX_LOOKS) {
            val gap = looks[i + 1].along - looks[i].along
            if (gap <= CLOSEST_LOOKS_METERS || looks[i].reach + looks[i + 1].reach >= gap + 2 * BESIDE_ROUTE_METERS) i++ else looks.add(i + 1, look(looks[i].along + gap / 2))
        }
        return looks.map { it.answer }
    }

    private class Look(val along: Double, val answer: Result<List<PlaceSearchResult>>) {
        // How far around the point nothing is missing. A list that is not full has every place there is, and asking again would not repair a failure.
        val reach: Double = answer.getOrNull()?.takeIf { it.size >= LIMIT }?.maxOf { it.distanceMeters ?: 0.0 } ?: Double.MAX_VALUE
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
        private const val MAX_LOOKS = 80
        private const val CLOSEST_LOOKS_METERS = 500.0
    }
}
