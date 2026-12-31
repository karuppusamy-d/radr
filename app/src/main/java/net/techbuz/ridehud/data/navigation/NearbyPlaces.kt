package net.techbuz.ridehud.data.navigation

import android.content.Context
import androidx.annotation.StringRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchException
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Both are needed in region packs: "health" also holds clinics, "vehicle_service" also holds shops that only sell, and a shop that sells firewood has the kind "fuel" too.
enum class NearbyPlace(
    val category: String,
    val kind: String,
    val label: String,
    val plural: String,
    @StringRes val labelRes: Int,
    @StringRes val pluralRes: Int,
) {
    FUEL("fuel", "fuel", "Fuel", "fuel stations", R.string.nearby_fuel_label, R.string.nearby_fuel_plural),
    CHARGING("charging", "charging_station", "Charging", "charging stations", R.string.nearby_charging_label, R.string.nearby_charging_plural),
    HOSPITAL("health", "hospital", "Hospital", "hospitals", R.string.nearby_hospital_label, R.string.nearby_hospital_plural),
    POLICE("emergency", "police", "Police", "police stations", R.string.nearby_police_label, R.string.nearby_police_plural),
    TOILETS("toilets", "toilets", "Toilets", "toilets", R.string.nearby_toilets_label, R.string.nearby_toilets_plural),
    WATER("drinking_water", "drinking_water", "Water", "drinking water", R.string.nearby_water_label, R.string.nearby_water_plural),
    BIKE_REPAIR("vehicle_service", "bicycle_repair_station", "Bike repair", "bike repair stations", R.string.nearby_bike_repair_label, R.string.nearby_bike_repair_plural),
    MOTO_WORKSHOP("vehicle_service", "motorcycle_repair", "Motorcycle workshop", "motorcycle workshops", R.string.nearby_moto_workshop_label, R.string.nearby_moto_workshop_plural),
    ;

    fun label(context: Context): String = AppLocales.localizedContext(context).getString(labelRes)

    fun plural(context: Context): String = AppLocales.localizedContext(context).getString(pluralRes)
}

// The offset is set for places along a route, and null for places around the rider.
data class NearbyResult(val place: SearchResult, val offset: LineOffset? = null)

class NearbyPlacesException(message: String, cause: Throwable? = null) : Exception(message, cause)

// Finds the closest places of one type in the installed regions. It never goes online, so it costs no monthly requests.
class NearbyPlaces(
    private val nearest: suspend (focus: LatLon, category: String, kind: String, limit: Int) -> Result<List<PlaceSearchResult>>,
    private val contextProvider: () -> Context? = { null },
    private val unitSystemProvider: () -> UnitSystem = { UnitSystem.METRIC },
) {
    private fun localized(): Context? = contextProvider()?.let(AppLocales::localizedContext)

    private fun toSearchResult(context: Context?, result: PlaceSearchResult, units: UnitSystem): SearchResult =
        if (context != null) SqliteGeocoder.toSearchResult(context, result, units) else SqliteGeocoder.toSearchResult(result)

    suspend fun find(
        place: NearbyPlace,
        locate: suspend () -> LocationFix?,
    ): Result<List<SearchResult>> {
        val fix = locate()
        // A cancelled location request can return null, and that answer must not replace a newer search.
        currentCoroutineContext().ensureActive()
        val ctx = localized()
        if (fix == null) {
            val message = ctx?.getString(R.string.nearby_error_location_off, place.plural(ctx))
                ?: "Turn on location to find the nearest ${place.plural}."
            return Result.failure(NearbyPlacesException(message))
        }
        val units = unitSystemProvider()
        return nearest(LatLon(fix.point.latitude, fix.point.longitude), place.category, place.kind, LIMIT).fold(
            onSuccess = { places -> Result.success(places.map { toSearchResult(ctx, it, units) }) },
            onFailure = { Result.failure(NearbyPlacesException(problem(ctx, place, it), it)) },
        )
    }

    // Around any point and without the distance to it, for a list that sorts and measures by itself. Closest first.
    suspend fun around(category: String, kind: String, point: GeoPoint, limit: Int): Result<List<SearchResult>> {
        val ctx = localized()
        val units = unitSystemProvider()
        return nearest(LatLon(point.latitude, point.longitude), category, kind, limit).map { places -> places.map { toSearchResult(ctx, it.copy(distanceMeters = null), units) } }
    }

    suspend fun findAlong(place: NearbyPlace, route: List<GeoPoint>): Result<List<NearbyResult>> =
        along(place.category, place.kind, route).fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(NearbyPlacesException(problem(localized(), place, it), it)) },
        )

    // Places beside the road come in the order the rider reaches them, so a long route cannot push out the next pump. The others follow, closest to the route first.
    // [isWanted] comes before the limit, so places that are left out make room for others.
    suspend fun along(category: String, kind: String, route: List<GeoPoint>, isWanted: (NearbyResult) -> Boolean = { true }): Result<List<NearbyResult>> = withContext(Dispatchers.Default) {
        val ctx = localized()
        val units = unitSystemProvider()
        val line = RouteLine(route)
        val answers = if (route.isEmpty()) emptyList() else answersAlong(line) { nearest(LatLon(it.latitude, it.longitude), category, kind, LIMIT) }
        val failure = answers.firstNotNullOfOrNull { it.exceptionOrNull() }
        if (answers.isEmpty() || (failure != null && answers.all { it.isFailure })) {
            return@withContext Result.failure(failure ?: IllegalStateException("No route"))
        }
        val found = answers.flatMap { it.getOrDefault(emptyList()) }
            .distinctBy { it.name to it.location }
            // The distance in each answer is from the sample point, which means nothing to the rider.
            .map { NearbyResult(toSearchResult(ctx, it.copy(distanceMeters = null), units), line.offsetOf(GeoPoint(it.location.latitude, it.location.longitude))) }
            .filter { it.offset!!.offMeters <= MAX_OFF_ROUTE_METERS && isWanted(it) }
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

    private fun problem(context: Context?, place: NearbyPlace, failure: Throwable): String = when (failure) {
        is PlaceSearchException.NotInstalled -> context?.getString(R.string.nearby_error_region_missing, place.plural(context))
            ?: "Download this region in Offline Maps to find ${place.plural} near you."
        else -> context?.getString(R.string.nearby_error_read_failed, place.plural(context))
            ?: "Could not read ${place.plural} from your installed maps. Try downloading the region again."
    }

    companion object {
        const val MAX_OFF_ROUTE_METERS = 5_000.0
        private const val BESIDE_ROUTE_METERS = 200.0
        private const val LIMIT = 15
        private const val SAMPLE_EVERY_METERS = 5_000.0
        private const val MAX_SAMPLES = 40
        private const val MAX_LOOKS = 80
        private const val CLOSEST_LOOKS_METERS = 500.0
    }
}
