package com.radr.app.data.map.search

import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.search.PlaceSearchException
import com.radr.offline.valhalla.search.PlaceSearchResult
import com.radr.offline.valhalla.search.SqlitePlaceSearch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.Closeable
import java.io.File
import kotlin.math.abs

interface PlacesDatabase : Closeable {
    suspend fun search(query: String, focus: LatLon?, limit: Int): Result<List<PlaceSearchResult>>

    suspend fun nearest(focus: LatLon, category: String, kind: String, limit: Int): Result<List<PlaceSearchResult>>
}

// Asks every downloaded region's place index at once and merges the answers into one ranked list.
class InstalledPlacesSearch(
    private val databaseFiles: () -> List<File>,
    private val open: (File) -> PlacesDatabase = ::SqlitePlacesDatabase,
) : Closeable {
    private val databases = LinkedHashMap<File, PlacesDatabase>()

    suspend fun search(query: String, focus: LatLon?, limit: Int): Result<List<PlaceSearchResult>> =
        merge(limit, compareByDescending<PlaceSearchResult> { it.score }.thenBy { it.distanceMeters ?: 0.0 }) { it.search(query, focus, limit) }

    // The closest hospital can be across the border, so every region is asked.
    suspend fun nearest(focus: LatLon, category: String, kind: String, limit: Int): Result<List<PlaceSearchResult>> =
        merge(limit, compareBy { it.distanceMeters ?: Double.MAX_VALUE }) { it.nearest(focus, category, kind, limit) }

    private suspend fun merge(
        limit: Int,
        order: Comparator<PlaceSearchResult>,
        ask: suspend (PlacesDatabase) -> Result<List<PlaceSearchResult>>,
    ): Result<List<PlaceSearchResult>> {
        val current = databases()
        if (current.isEmpty()) return Result.failure(PlaceSearchException.NotInstalled(null))
        val answers = coroutineScope { current.map { db -> async { ask(db) } }.awaitAll() }
        // One damaged region must not hide the others' places.
        if (answers.all { it.isFailure }) return answers.first()
        val merged = ArrayList<PlaceSearchResult>()
        for (answer in answers) {
            val fromOthers = merged.toList()
            answer.getOrDefault(emptyList()).filterTo(merged) { place -> fromOthers.none { it.isSamePlace(place) } }
        }
        val ranked = merged.sortedWith(order)
        // Row ids repeat between databases, and the result list needs unique keys.
        return Result.success(ranked.take(limit).mapIndexed { index, place -> place.copy(id = index.toLong()) })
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

    // Neighbouring regions share a border strip, so both list the places in it.
    private fun PlaceSearchResult.isSamePlace(other: PlaceSearchResult): Boolean =
        category == other.category && name.equals(other.name, ignoreCase = true) &&
            abs(location.latitude - other.location.latitude) < SAME_PLACE_DEG &&
            abs(location.longitude - other.location.longitude) < SAME_PLACE_DEG

    private class SqlitePlacesDatabase(file: File) : PlacesDatabase {
        private val delegate = SqlitePlaceSearch(databaseFile = { file })

        override suspend fun search(query: String, focus: LatLon?, limit: Int) = delegate.search(query, focus, limit)

        override suspend fun nearest(focus: LatLon, category: String, kind: String, limit: Int) = delegate.nearest(focus, category, kind, limit)

        override fun close() = delegate.close()
    }

    private companion object {
        const val SAME_PLACE_DEG = 0.0005
    }
}
