package com.radr.offline.valhalla.search

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import com.radr.offline.valhalla.LatLon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * Offline place search over the region's places.sqlite (schema in offline-valhalla/schema/places-v1.sql). Keeps one read-only connection per file version, reopens it when the file is replaced, and serialises queries.
 */
class SqlitePlaceSearch(
    private val databaseFile: () -> File?,
    private val driver: SQLiteDriver = BundledSQLiteDriver(),
    private val ranking: PlaceRanking = PlaceRanking(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val useRtree: Boolean = true,
) : Closeable {

    private class Opened(
        val fingerprint: String,
        val path: String,
        val connection: SQLiteConnection,
        val hasRtree: Boolean,
        val categoryKeywords: Map<String, Set<String>>,
    )

    private val mutex = Mutex()
    private val stateLock = Any()
    private var stateEpoch: Long = 0L
    private var opened: Opened? = null

    suspend fun search(
        query: String,
        focus: LatLon? = null,
        limit: Int = DEFAULT_LIMIT,
    ): Result<List<PlaceSearchResult>> {
        if (limit <= 0) return Result.success(emptyList())
        val match = SearchText.matchExpression(query) ?: return Result.success(emptyList())
        val typedName = SearchText.nfcTrimmed(query)
        val poolLimit = max(DEFAULT_POOL_LIMIT, 4 * limit)
        return query { current ->
            val candidates = ArrayList<PlaceCandidate>()
            queryFts(current.connection, match, typedName, focus, poolLimit, candidates)
            val categories = SearchText.matchingCategories(query, current.categoryKeywords)
            if (categories.isNotEmpty()) {
                queryCategories(current, categories, focus, max(limit * 3, MIN_CATEGORY_POOL), candidates)
            }
            ranking.rank(candidates, query, focus, limit)
        }
    }

    /** Finds nearest places within [radiusKm] using places_rtree when available, falling back to places_lat_lon. */
    suspend fun nearby(
        focus: LatLon,
        radiusKm: Double = DEFAULT_NEARBY_RADIUS_KM,
        category: String? = null,
        limit: Int = DEFAULT_LIMIT,
    ): Result<List<PlaceSearchResult>> {
        if (limit <= 0 || radiusKm <= 0.0 || !radiusKm.isFinite()) return Result.success(emptyList())
        return query { current ->
            val rows = queryNearbyRows(current, focus, radiusKm, category, limit)
            rows.map { candidate ->
                val distance = PlaceRanking.haversineMeters(focus, candidate.location)
                PlaceSearchResult(
                    id = candidate.id,
                    name = candidate.name,
                    nameEn = candidate.nameEn,
                    category = candidate.category,
                    kind = candidate.kind,
                    location = candidate.location,
                    context = candidate.context,
                    isGenericName = candidate.isGenericName,
                    importance = candidate.importance,
                    distanceMeters = distance,
                    score = 0.0,
                )
            }.sortedWith(compareBy<PlaceSearchResult> { it.distanceMeters ?: 0.0 }.thenBy { it.id })
        }
    }

    suspend fun metadata(): Result<Map<String, String>> = query { current ->
        current.connection.prepare("SELECT key, value FROM meta").use { statement ->
            buildMap {
                while (statement.step()) put(statement.getText(0), statement.getText(1))
            }
        }
    }

    /** True when a non-empty database file is installed, without opening it. */
    fun isReady(): Boolean = databaseFile()?.let { it.isFile && it.length() > 0 } == true

    override fun close() {
        val closing = synchronized(stateLock) {
            stateEpoch++
            opened.also { opened = null }
        }
        closing?.connection?.closeQuietly()
    }

    private fun queryFts(
        connection: SQLiteConnection,
        match: String,
        typedName: String,
        focus: LatLon?,
        poolLimit: Int,
        out: MutableList<PlaceCandidate>,
    ) {
        val cosLat = focus?.let { cos(Math.toRadians(it.latitude)) } ?: 1.0
        connection.prepare(SEARCH_SQL).use { statement ->
            statement.bindText(1, match)
            statement.bindText(2, typedName)
            if (focus != null) {
                statement.bindDouble(3, focus.latitude)
                statement.bindDouble(4, focus.longitude)
            } else {
                statement.bindNull(3)
                statement.bindNull(4)
            }
            statement.bindDouble(5, cosLat)
            statement.bindLong(6, poolLimit.toLong())
            while (statement.step()) {
                out += statement.readCandidate(bmQuality = statement.getDouble(11), fromCategoryMatch = false)
            }
        }
    }

    private fun queryCategories(
        current: Opened,
        categories: Set<String>,
        focus: LatLon?,
        desiredCount: Int,
        out: MutableList<PlaceCandidate>,
    ) {
        if (focus == null) {
            val placeholders = categories.joinToString(",") { "?" }
            val sql = "SELECT $PLACE_COLUMNS FROM places p WHERE p.category IN ($placeholders) ORDER BY p.importance DESC, p.id ASC LIMIT ?"
            current.connection.prepare(sql).use { statement ->
                var index = 1
                for (category in categories) statement.bindText(index++, category)
                statement.bindLong(index, desiredCount.toLong())
                while (statement.step()) {
                    out += statement.readCandidate(bmQuality = 0.0, fromCategoryMatch = true)
                }
            }
            return
        }
        val byId = LinkedHashMap<Long, PlaceCandidate>()
        for (radiusKm in CATEGORY_RADII_KM) {
            for (category in categories) {
                for (row in queryNearbyRows(current, focus, radiusKm, category, desiredCount)) {
                    byId.putIfAbsent(row.id, row.copy(fromCategoryMatch = true))
                }
            }
            if (byId.size >= desiredCount) break
        }
        if (byId.size < desiredCount) {
            val cosLat = cos(Math.toRadians(focus.latitude))
            val placeholders = categories.joinToString(",") { "?" }
            val sql = "SELECT $PLACE_COLUMNS FROM places p WHERE p.category IN ($placeholders) " +
                "ORDER BY (max(abs(p.lat - ?), abs(p.lon - ?) * ?) + 0.41 * min(abs(p.lat - ?), abs(p.lon - ?) * ?)), p.id ASC LIMIT ?"
            current.connection.prepare(sql).use { statement ->
                var index = 1
                for (category in categories) statement.bindText(index++, category)
                statement.bindDouble(index++, focus.latitude)
                statement.bindDouble(index++, focus.longitude)
                statement.bindDouble(index++, cosLat)
                statement.bindDouble(index++, focus.latitude)
                statement.bindDouble(index++, focus.longitude)
                statement.bindDouble(index++, cosLat)
                statement.bindLong(index, desiredCount.toLong())
                while (statement.step()) {
                    val candidate = statement.readCandidate(bmQuality = 0.0, fromCategoryMatch = true)
                    byId.putIfAbsent(candidate.id, candidate)
                }
            }
        }
        out += byId.values
    }

    private fun queryNearbyRows(
        current: Opened,
        focus: LatLon,
        radiusKm: Double,
        category: String?,
        limit: Int,
    ): List<PlaceCandidate> {
        val cosLat = cos(Math.toRadians(focus.latitude))
        val dLat = radiusKm / KM_PER_DEG
        val dLon = dLat / max(0.01, abs(cosLat))
        val sql = if (useRtree && current.hasRtree) NEARBY_RTREE_SQL else NEARBY_INDEX_SQL
        val results = ArrayList<PlaceCandidate>()
        current.connection.prepare(sql).use { statement ->
            statement.bindDouble(1, focus.latitude)
            statement.bindDouble(2, focus.longitude)
            statement.bindDouble(3, cosLat)
            statement.bindDouble(4, dLat)
            statement.bindDouble(5, dLon)
            if (category != null) statement.bindText(6, category) else statement.bindNull(6)
            statement.bindDouble(7, radiusKm)
            statement.bindLong(8, limit.toLong())
            while (statement.step()) {
                results += statement.readCandidate(bmQuality = 0.0, fromCategoryMatch = false)
            }
        }
        return results
    }

    private suspend fun <T> query(block: (Opened) -> T): Result<T> = withContext(dispatcher) {
        var path: String? = null
        try {
            val value = mutex.withLock {
                val current = connection()
                path = current.path
                try {
                    block(current)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    drop(current)
                    throw e
                }
            }
            Result.success(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: PlaceSearchException) {
            Result.failure(e)
        } catch (e: RuntimeException) {
            // The bundled driver throws android.database.SQLException on Android and a plain RuntimeException subclass on the host JVM.
            Result.failure(PlaceSearchException.InvalidDatabase(path ?: databaseFile()?.absolutePath.orEmpty(), e))
        }
    }

    private fun connection(): Opened {
        val file = databaseFile() ?: throw PlaceSearchException.NotInstalled(null)
        if (!file.isFile || file.length() == 0L) throw PlaceSearchException.NotInstalled(file.absolutePath)
        val fingerprint = "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        val epoch = synchronized(stateLock) {
            opened?.let { current ->
                if (current.fingerprint == fingerprint) return current
                current.connection.closeQuietly()
                opened = null
            }
            stateEpoch
        }
        val fresh = open(file, fingerprint)
        val published = synchronized(stateLock) {
            if (stateEpoch != epoch) {
                false
            } else {
                opened = fresh
                true
            }
        }
        if (!published) {
            fresh.connection.closeQuietly()
            throw CancellationException("Offline place search was closed while opening")
        }
        return fresh
    }

    private fun open(file: File, fingerprint: String): Opened {
        val path = file.absolutePath
        val driver = driver
        val connection = try {
            if (driver is BundledSQLiteDriver) driver.open(path, SQLITE_OPEN_READONLY) else driver.open(path)
        } catch (e: RuntimeException) {
            throw PlaceSearchException.InvalidDatabase(path, e)
        }
        try {
            // Other drivers cannot open read-only, so refuse writes on the connection instead.
            if (driver !is BundledSQLiteDriver) connection.prepare("PRAGMA query_only = ON").use { it.step() }
            // Check application_id first so non-Radr SQLite databases fail as InvalidDatabase rather than UnsupportedSchema.
            val appId = connection.prepare("PRAGMA application_id").use { if (it.step()) it.getLong(0) else 0L }
            if (appId != PlacesSchema.APPLICATION_ID) {
                throw PlaceSearchException.InvalidDatabase(
                    path,
                    IllegalArgumentException("Unexpected SQLite application_id $appId, expected ${PlacesSchema.APPLICATION_ID}"),
                )
            }
            val version = connection.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0) else 0L }
            if (version != PlacesSchema.SCHEMA_VERSION.toLong()) throw PlaceSearchException.UnsupportedSchema(version)
            connection.prepare("SELECT $PLACE_COLUMNS FROM places p LIMIT 0").use { it.step() }
            connection.prepare("SELECT rowid FROM places_fts LIMIT 0").use { it.step() }
            val hasRtree = try {
                connection.prepare("SELECT id FROM places_rtree LIMIT 0").use { it.step() }
                true
            } catch (_: RuntimeException) {
                false
            }
            val keywords = loadCategoryKeywords(connection)
            return Opened(fingerprint, path, connection, hasRtree, keywords)
        } catch (e: PlaceSearchException) {
            connection.closeQuietly()
            throw e
        } catch (e: RuntimeException) {
            connection.closeQuietly()
            throw PlaceSearchException.InvalidDatabase(path, e)
        }
    }

    private fun loadCategoryKeywords(connection: SQLiteConnection): Map<String, Set<String>> {
        val byKeyword = LinkedHashMap<String, LinkedHashSet<String>>()
        try {
            connection.prepare("SELECT category, keywords FROM categories").use { statement ->
                while (statement.step()) {
                    val category = statement.getText(0)
                    if (category in NON_POI_CATEGORIES) continue
                    for (token in SearchText.tokens(statement.getText(1))) {
                        byKeyword.getOrPut(token) { LinkedHashSet() }.add(category)
                    }
                }
            }
        } catch (_: RuntimeException) {
            // Fall back to SearchText's built-in rider shorthand map if categories is absent.
        }
        return byKeyword
    }

    private fun drop(current: Opened) {
        val dropped = synchronized(stateLock) {
            if (opened === current) {
                opened = null
                true
            } else {
                false
            }
        }
        if (dropped) current.connection.closeQuietly()
    }

    private fun SQLiteStatement.readCandidate(bmQuality: Double, fromCategoryMatch: Boolean): PlaceCandidate = PlaceCandidate(
        id = getLong(0),
        name = getText(1),
        nameEn = textOrNull(2),
        altNames = textOrNull(3),
        category = getText(4),
        kind = getText(5),
        location = LatLon(getDouble(6), getDouble(7)),
        importance = getDouble(8),
        context = textOrNull(9),
        isGenericName = getLong(10) != 0L,
        bmQuality = bmQuality,
        fromCategoryMatch = fromCategoryMatch,
    )

    private fun SQLiteStatement.textOrNull(column: Int): String? = if (isNull(column)) null else getText(column)

    private fun SQLiteConnection.closeQuietly() {
        try {
            close()
        } catch (_: RuntimeException) {
        }
    }

    companion object {
        const val DEFAULT_LIMIT: Int = 8
        const val DEFAULT_NEARBY_RADIUS_KM: Double = 10.0

        private const val KM_PER_DEG = 111.32
        private const val DEFAULT_POOL_LIMIT = 200
        private const val MIN_CATEGORY_POOL = 24
        private val CATEGORY_RADII_KM = doubleArrayOf(10.0, 50.0, 250.0)
        private val NON_POI_CATEGORIES = setOf("settlement", "street")

        private const val PLACE_COLUMNS =
            "p.id, p.name, p.name_en, p.alt_names, p.category, p.kind, p.lat, p.lon, p.importance, p.context, p.is_generic_name"

        // Matches places.py SEARCH_SQL with positional parameters: 1=q, 2=name, 3=lat, 4=lon, 5=coslat, 6=poolLimit.
        private const val SEARCH_SQL =
            "WITH hits AS MATERIALIZED (" +
                "SELECT rowid AS id, bm25(places_fts, 10.0, 10.0, 4.0) AS bm FROM places_fts WHERE places_fts MATCH ?" +
                "), best AS (SELECT min(bm) AS bm FROM hits), " +
                "typed AS (SELECT lower(?) AS key), " +
                "params AS (SELECT ? AS lat, ? AS lon, ? AS coslat), " +
                "matched AS (" +
                "SELECT $PLACE_COLUMNS, " +
                "CASE WHEN best.bm IS NULL OR best.bm = 0.0 THEN 0.0 ELSE hits.bm / best.bm END AS bm_quality, " +
                "CASE WHEN lower(p.name) = typed.key OR lower(p.name_en) = typed.key " +
                "OR instr(';' || lower(p.alt_names) || ';', ';' || typed.key || ';') > 0 THEN 1.0 " +
                "WHEN substr(lower(p.name), 1, length(typed.key)) = typed.key " +
                "OR substr(lower(p.name_en), 1, length(typed.key)) = typed.key " +
                "OR instr(';' || lower(p.alt_names), ';' || typed.key) > 0 THEN 0.5 ELSE 0.0 END AS name_match, " +
                "CASE WHEN params.lat IS NULL THEN NULL ELSE " +
                "111.32 * (max(abs(p.lat - params.lat), abs(p.lon - params.lon) * params.coslat) " +
                "+ 0.41 * min(abs(p.lat - params.lat), abs(p.lon - params.lon) * params.coslat)) END AS dist_km " +
                "FROM hits, best, typed, params JOIN places p ON p.id = hits.id" +
                ") SELECT id, name, name_en, alt_names, category, kind, lat, lon, importance, context, is_generic_name, bm_quality " +
                "FROM matched " +
                "ORDER BY (0.30 * max(bm_quality, name_match) + 0.30 * name_match + 0.25 * importance " +
                "+ 0.15 * coalesce(10.0 / (dist_km + 10.0), 0.0)) DESC, id ASC LIMIT ?"

        // Positional parameters: 1=lat, 2=lon, 3=coslat, 4=dlat, 5=dlon, 6=category, 7=radiusKm, 8=limit.
        private const val NEARBY_RTREE_SQL =
            "WITH params AS (SELECT ? AS lat, ? AS lon, ? AS coslat, ? AS dlat, ? AS dlon, ? AS category, ? AS radius_km, ? AS lim) " +
                "SELECT id, name, name_en, alt_names, category, kind, lat, lon, importance, context, is_generic_name FROM (" +
                "SELECT $PLACE_COLUMNS, " +
                "111.32 * (max(abs(p.lat - params.lat), abs(p.lon - params.lon) * params.coslat) " +
                "+ 0.41 * min(abs(p.lat - params.lat), abs(p.lon - params.lon) * params.coslat)) AS dist_km, params.radius_km, params.lim " +
                "FROM params, places_rtree r JOIN places p ON p.id = r.id " +
                "WHERE r.min_lat <= params.lat + params.dlat AND r.max_lat >= params.lat - params.dlat " +
                "AND r.min_lon <= params.lon + params.dlon AND r.max_lon >= params.lon - params.dlon " +
                "AND (params.category IS NULL OR p.category = params.category)" +
                ") WHERE dist_km <= radius_km ORDER BY dist_km ASC, id ASC LIMIT (SELECT lim FROM params)"

        private const val NEARBY_INDEX_SQL =
            "WITH params AS (SELECT ? AS lat, ? AS lon, ? AS coslat, ? AS dlat, ? AS dlon, ? AS category, ? AS radius_km, ? AS lim) " +
                "SELECT id, name, name_en, alt_names, category, kind, lat, lon, importance, context, is_generic_name FROM (" +
                "SELECT $PLACE_COLUMNS, " +
                "111.32 * (max(abs(p.lat - params.lat), abs(p.lon - params.lon) * params.coslat) " +
                "+ 0.41 * min(abs(p.lat - params.lat), abs(p.lon - params.lon) * params.coslat)) AS dist_km, params.radius_km, params.lim " +
                "FROM params, places p " +
                "WHERE p.lat BETWEEN params.lat - params.dlat AND params.lat + params.dlat " +
                "AND p.lon BETWEEN params.lon - params.dlon AND params.lon + params.dlon " +
                "AND (params.category IS NULL OR p.category = params.category)" +
                ") WHERE dist_km <= radius_km ORDER BY dist_km ASC, id ASC LIMIT (SELECT lim FROM params)"
    }
}
