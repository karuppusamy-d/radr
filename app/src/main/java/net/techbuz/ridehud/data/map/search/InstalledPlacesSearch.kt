package net.techbuz.ridehud.data.map.search

import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceRanking
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchException
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import net.techbuz.ridehud.offline.valhalla.search.SqlitePlaceSearch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.Closeable
import java.io.File

interface PlacesDatabase : Closeable {
    suspend fun search(query: String, focus: LatLon?, limit: Int): Result<List<PlaceSearchResult>>

    suspend fun nearest(focus: LatLon, category: String, kind: String, limit: Int): Result<List<PlaceSearchResult>>

    suspend fun around(focus: LatLon, radiusKm: Double, limit: Int): Result<List<PlaceSearchResult>> = Result.success(emptyList())
}

// Asks every downloaded region's place index at once and merges the answers into one ranked list.
class InstalledPlacesSearch(
    private val databaseFiles: () -> List<File>,
    private val open: (File) -> PlacesDatabase = ::SqlitePlacesDatabase,
) : Closeable {
    private val databases = LinkedHashMap<File, PlacesDatabase>()

    suspend fun search(query: String, focus: LatLon?, limit: Int): Result<List<PlaceSearchResult>> =
        merge(limit, SAME_PLACE_METERS, compareByDescending<PlaceSearchResult> { it.score }.thenBy { it.distanceMeters ?: 0.0 }) { it.search(query, focus, limit) }

    // The closest hospital can be across the border, so every region is asked. Two pumps of one brand can face each other there, so only exact copies are dropped.
    suspend fun nearest(focus: LatLon, category: String, kind: String, limit: Int): Result<List<PlaceSearchResult>> =
        merge(limit, SAME_SPOT_METERS, compareBy { it.distanceMeters ?: Double.MAX_VALUE }) { it.nearest(focus, category, kind, limit) }

    // The town or area that the places closest to a point belong to. Map tiles name a shop but not the area it is in.
    suspend fun areaAt(point: LatLon): String? =
        merge(AREA_SAMPLE, SAME_SPOT_METERS, compareBy { it.distanceMeters ?: Double.MAX_VALUE }) { it.around(point, AREA_RADIUS_KM, AREA_SAMPLE) }
            .getOrNull()?.firstNotNullOfOrNull { place -> place.context?.trim()?.takeIf { it.isNotEmpty() } }

    private suspend fun merge(
        limit: Int,
        samePlaceMeters: Double,
        order: Comparator<PlaceSearchResult>,
        ask: suspend (PlacesDatabase) -> Result<List<PlaceSearchResult>>,
    ): Result<List<PlaceSearchResult>> {
        val current = databases()
        if (current.isEmpty()) return Result.failure(PlaceSearchException.NotInstalled(null))
        val answers = coroutineScope { current.map { db -> async { ask(db) } }.awaitAll() }
        // One damaged region must not hide the others' places.
        if (answers.all { it.isFailure }) return answers.first()
        val best = answers.flatMapIndexed { region, answer -> answer.getOrDefault(emptyList()).map { region to it } }
            .sortedWith(compareBy(order) { it.second })
        val merged = ArrayList<Pair<Int, PlaceSearchResult>>()
        for ((region, place) in best) {
            // Each region has already dropped its own duplicates.
            if (merged.none { (other, kept) -> other != region && kept.isSamePlace(place, samePlaceMeters) }) merged += region to place
        }
        // Row ids repeat between databases, and the result list needs unique keys.
        return Result.success(merged.take(limit).mapIndexed { index, (_, place) -> place.copy(id = index.toLong()) })
    }

    override fun close() {
        synchronized(databases) {
            databases.values.forEach { it.close() }
            databases.clear()
        }
    }

    private fun databases(): List<PlacesDatabase> = synchronized(databases) {
        val files = databaseFiles()
        val gone = databases.keys.filter { it !in files }
        gone.forEach { databases.remove(it)?.close() }
        files.map { file -> databases.getOrPut(file) { open(file) } }
    }

    // Neighbouring regions share a border strip, so both list the places in it. A highway gets one row per region, often far apart, but a namesake in another city is a different road.
    private fun PlaceSearchResult.isSamePlace(other: PlaceSearchResult, samePlaceMeters: Double): Boolean =
        category == other.category && name.equals(other.name, ignoreCase = true) &&
            (category != CATEGORY_STREET || kind == other.kind) &&
            PlaceRanking.haversineMeters(location, other.location) < if (category == CATEGORY_STREET) SAME_STREET_METERS else samePlaceMeters

    private class SqlitePlacesDatabase(file: File) : PlacesDatabase {
        private val delegate = SqlitePlaceSearch(databaseFile = { file })

        override suspend fun search(query: String, focus: LatLon?, limit: Int) = delegate.search(query, focus, limit)

        override suspend fun nearest(focus: LatLon, category: String, kind: String, limit: Int) = delegate.nearest(focus, category, kind, limit)

        override suspend fun around(focus: LatLon, radiusKm: Double, limit: Int) = delegate.nearby(focus, radiusKm, limit = limit)

        override fun close() = delegate.close()
    }

    private companion object {
        const val CATEGORY_STREET = "street"
        const val SAME_STREET_METERS = 50_000.0
        const val SAME_PLACE_METERS = 250.0
        const val SAME_SPOT_METERS = 50.0
        const val AREA_RADIUS_KM = 2.0
        const val AREA_SAMPLE = 10
    }
}
