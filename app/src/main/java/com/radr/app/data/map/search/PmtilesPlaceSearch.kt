package com.radr.app.data.map.search

import com.radr.app.data.map.OfflineMapCoverage
import com.radr.app.data.map.pmtiles.MvtDecoder
import com.radr.app.data.map.pmtiles.MvtGeomType
import com.radr.app.data.map.pmtiles.MvtLayer
import com.radr.app.data.map.pmtiles.PmtilesArchive
import com.radr.app.data.map.pmtiles.PmtilesHeader
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.Geocoder
import com.radr.app.domain.navigation.SearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

// Offline place search over the named places and POIs baked into the installed .pmtiles regions.
class PmtilesPlaceSearch(
    sharedCoverage: OfflineMapCoverage? = null,
    private val regionFiles: () -> List<File>,
) : Geocoder, Closeable {

    private val coverage = sharedCoverage ?: OfflineMapCoverage(regionFiles)

    internal class Place(val name: String, val kind: String, val point: GeoPoint, val rank: Int)

    private val mutex = Mutex()
    private var archive: Pair<String, PmtilesArchive>? = null
    private var index: Pair<IndexKey, List<Place>>? = null

    override suspend fun search(query: String, focusPoint: GeoPoint?): Result<List<SearchResult>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext Result.success(emptyList())
        try {
            val places = mutex.withLock { placesAround(focusPoint) }
                ?: return@withContext Result.failure(IllegalStateException("No offline map covers this area"))
            Result.success(rank(places, trimmed, focusPoint))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Waits for a running scan, which would otherwise keep a half-read index.
    suspend fun reset() = mutex.withLock { close() }

    override fun close() {
        archive?.second?.let { runCatching { it.close() } }
        archive = null
        index = null
    }

    private suspend fun placesAround(focus: GeoPoint?): List<Place>? {
        val (path, opened) = archiveFor(focus) ?: return null
        val header = opened.header
        val center = focus ?: GeoPoint(header.centerLatitude, header.centerLongitude)
        // Re-index only when the rider moves to another ~5 km cell, so typing a query reuses one tile scan.
        val key = IndexKey(path, floor(center.latitude / CELL_DEG).toInt(), floor(center.longitude / CELL_DEG).toInt())
        index?.takeIf { it.first == key }?.let { return it.second }
        val places = ArrayList<Place>()
        scan(opened, min(PLACES_ZOOM, header.maxZoom), center, PLACES_RADIUS_M, LAYER_PLACES, places)
        scan(opened, min(POIS_ZOOM, header.maxZoom), center, POIS_RADIUS_M, LAYER_POIS, places)
        index = key to places
        return places
    }

    private suspend fun scan(archive: PmtilesArchive, z: Int, center: GeoPoint, radiusM: Double, layerName: String, out: MutableList<Place>) {
        val n = 1 shl z
        val dLat = radiusM / 111_320.0
        val dLon = radiusM / (111_320.0 * cos(Math.toRadians(center.latitude)))
        val x0 = tileX(center.longitude - dLon, n)
        val x1 = tileX(center.longitude + dLon, n)
        val y0 = tileY(center.latitude + dLat, n)
        val y1 = tileY(center.latitude - dLat, n)
        val layers = setOf(layerName)
        for (x in x0..x1) {
            for (y in y0..y1) {
                coroutineContext.ensureActive()
                val bytes = archive.readTile(z, x, y) ?: continue
                val layer = MvtDecoder.decode(bytes, layers).layer(layerName) ?: continue
                collect(layer, z, x, y, out)
            }
        }
    }

    private fun collect(layer: MvtLayer, z: Int, tx: Int, ty: Int, out: MutableList<Place>) {
        val nameKey = layer.keys.indexOf("name")
        if (nameKey < 0) return
        val kindKey = layer.keys.indexOf("kind")
        val detailKey = layer.keys.indexOf("kind_detail")
        val n = (1 shl z).toDouble()
        val extent = layer.extent.toDouble()
        for (feature in layer.features) {
            if (feature.type != MvtGeomType.POINT) continue
            var name: String? = null
            var kind: String? = null
            var detail: String? = null
            val tags = feature.tags
            var i = 0
            while (i + 1 < tags.size) {
                val value = layer.values.getOrNull(tags[i + 1]) as? String
                when (tags[i]) {
                    nameKey -> name = value
                    kindKey -> kind = value
                    detailKey -> detail = value
                }
                i += 2
            }
            if (name.isNullOrBlank()) continue
            val part = feature.parts.firstOrNull() ?: continue
            if (part.size < 2) continue
            val px = part[0].toDouble()
            val py = part[1].toDouble()
            // Tile buffers repeat points from neighbours; keep each point only in the tile that owns it.
            if (px < 0 || py < 0 || px >= extent || py >= extent) continue
            val lon = (tx + px / extent) / n * 360.0 - 180.0
            val lat = atan(sinh(PI * (1.0 - 2.0 * (ty + py / extent) / n))) * 180.0 / PI
            val label = (detail?.takeIf { it != kind } ?: kind ?: "place")
            out.add(Place(name.trim(), label, GeoPoint(lat, lon), kindRank(kind, detail)))
        }
    }

    private fun archiveFor(focus: GeoPoint?): Pair<String, PmtilesArchive>? {
        // Neighbouring regions' boxes overlap, so the one that really holds the rider goes first.
        val covering = focus?.let(coverage::filesCovering).orEmpty()
        for (file in covering + (regionFiles() - covering.toSet())) {
            if (!file.isFile) continue
            val path = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
            val opened = archive?.takeIf { it.first == path }?.second ?: runCatching { PmtilesArchive(file) }.getOrNull()?.also { fresh ->
                archive?.second?.let { runCatching { it.close() } }
                archive = path to fresh
                index = null
            } ?: continue
            val h = opened.header
            if (h.tileType != PmtilesHeader.TILE_TYPE_MVT) continue
            val inside = focus == null || !h.hasBounds ||
                (focus.longitude in h.minLongitude..h.maxLongitude && focus.latitude in h.minLatitude..h.maxLatitude)
            if (inside) return path to opened
        }
        return null
    }

    private data class IndexKey(val archive: String, val cellLat: Int, val cellLon: Int)

    companion object {
        private const val LAYER_PLACES = "places"
        private const val LAYER_POIS = "pois"
        private const val PLACES_ZOOM = 12
        private const val POIS_ZOOM = 14
        private const val PLACES_RADIUS_M = 40_000.0
        private const val POIS_RADIUS_M = 6_000.0
        private const val CELL_DEG = 0.05
        private const val MAX_RESULTS = 8

        private fun min(a: Int, b: Int) = if (a < b) a else b

        private fun tileX(lon: Double, n: Int) = floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)

        private fun tileY(lat: Double, n: Int): Int {
            val rad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            return floor((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
        }

        private fun kindRank(kind: String?, detail: String?): Int = when {
            kind == "locality" -> 30
            detail == "suburb" || kind == "macrohood" -> 25
            kind == "neighbourhood" -> 20
            kind == "station" || kind == "bus_station" || kind == "aerodrome" -> 15
            else -> 0
        }

        // Exact, prefix, word-prefix, then substring matches; nearer and more prominent places break ties.
        internal fun rank(places: List<Place>, query: String, focus: GeoPoint?): List<SearchResult> {
            val q = query.lowercase(Locale.ROOT)
            val scored = places.mapNotNull { place ->
                val name = place.name.lowercase(Locale.ROOT)
                val match = when {
                    name == q -> 100
                    name.startsWith(q) -> 80
                    name.split(' ', '-', ',', '(', '/').any { it.startsWith(q) } -> 60
                    name.contains(q) -> 40
                    else -> return@mapNotNull null
                }
                val km = focus?.let { distanceMeters(it, place.point) / 1000.0 } ?: 0.0
                Triple(place, match + place.rank - km * 0.6, km)
            }
            val seen = HashSet<String>()
            return scored.sortedByDescending { it.second }
                .filter { seen.add(it.first.name.lowercase(Locale.ROOT)) }
                .take(MAX_RESULTS)
                .map { (place, _, km) ->
                    val kind = place.kind.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
                    val where = if (focus != null) " - ${if (km < 10) String.format(Locale.US, "%.1f", km) else km.roundToInt().toString()} km" else ""
                    SearchResult(
                        id = "pmtiles:${place.name}:${place.point.latitude}:${place.point.longitude}",
                        title = place.name,
                        subtitle = "$kind$where (offline map)",
                        point = place.point,
                    )
                }
        }

        private fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
            val dLat = Math.toRadians(b.latitude - a.latitude)
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLon / 2) * sin(dLon / 2)
            return 2.0 * 6_371_000.0 * atan2(sqrt(h), sqrt(1.0 - h))
        }
    }
}
