package net.techbuz.ridehud.data.map.search

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.map.OfflineMapCoverage
import net.techbuz.ridehud.data.map.pmtiles.MvtDecoder
import net.techbuz.ridehud.data.map.pmtiles.MvtGeomType
import net.techbuz.ridehud.data.map.pmtiles.MvtLayer
import net.techbuz.ridehud.data.map.pmtiles.PmtilesArchive
import net.techbuz.ridehud.data.map.pmtiles.PmtilesHeader
import net.techbuz.ridehud.data.navigation.placeTypeLabel
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.core.protocol.UnitSystem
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
    private val contextProvider: () -> Context? = { null },
    private val unitSystemProvider: () -> UnitSystem = { UnitSystem.METRIC },
) : Geocoder, Closeable {

    private val coverage = sharedCoverage ?: OfflineMapCoverage(regionFiles)

    internal class Place(val name: String, val kind: String, val point: GeoPoint, val rank: Int)

    private val mutex = Mutex()
    private var archive: Pair<String, PmtilesArchive>? = null
    private var index: Pair<IndexKey, List<Place>>? = null

    override suspend fun search(query: String, focusPoint: GeoPoint?): Result<List<SearchResult>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext Result.success(emptyList())
        val ctx = contextProvider()?.let(AppLocales::localizedContext)
        val lang = ctx?.let(AppLocales::preferredLanguageCode) ?: "en"
        try {
            val places = mutex.withLock { placesAround(focusPoint, lang) }
                ?: return@withContext Result.failure(
                    IllegalStateException(ctx?.getString(R.string.pmtiles_no_offline_map) ?: "No offline map covers this area"),
                )
            Result.success(rank(places, trimmed, focusPoint, ctx, unitSystemProvider()))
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

    private suspend fun placesAround(focus: GeoPoint?, languageCode: String): List<Place>? {
        val (path, opened) = archiveFor(focus) ?: return null
        val header = opened.header
        val center = focus ?: GeoPoint(header.centerLatitude, header.centerLongitude)
        // Re-index only when the rider moves to another ~5 km cell or switches language.
        val key = IndexKey(path, floor(center.latitude / CELL_DEG).toInt(), floor(center.longitude / CELL_DEG).toInt(), languageCode)
        index?.takeIf { it.first == key }?.let { return it.second }
        val places = ArrayList<Place>()
        scan(opened, min(PLACES_ZOOM, header.maxZoom), center, PLACES_RADIUS_M, LAYER_PLACES, languageCode, places)
        scan(opened, min(POIS_ZOOM, header.maxZoom), center, POIS_RADIUS_M, LAYER_POIS, languageCode, places)
        index = key to places
        return places
    }

    private suspend fun scan(
        archive: PmtilesArchive,
        z: Int,
        center: GeoPoint,
        radiusM: Double,
        layerName: String,
        languageCode: String,
        out: MutableList<Place>,
    ) {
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
                collect(layer, z, x, y, languageCode, out)
            }
        }
    }

    private fun collect(layer: MvtLayer, z: Int, tx: Int, ty: Int, languageCode: String, out: MutableList<Place>) {
        val nameKey = layer.keys.indexOf("name")
        val nameEnKey = layer.keys.indexOf("name:en")
        val nameLangKey = if (languageCode == "en") -1 else layer.keys.indexOf("name:$languageCode")
        if (nameKey < 0 && nameEnKey < 0 && nameLangKey < 0) return
        val kindKey = layer.keys.indexOf("kind")
        val detailKey = layer.keys.indexOf("kind_detail")
        val n = (1 shl z).toDouble()
        val extent = layer.extent.toDouble()
        for (feature in layer.features) {
            if (feature.type != MvtGeomType.POINT) continue
            var localName: String? = null
            var enName: String? = null
            var langName: String? = null
            var kind: String? = null
            var detail: String? = null
            val tags = feature.tags
            var i = 0
            while (i + 1 < tags.size) {
                val value = layer.values.getOrNull(tags[i + 1]) as? String
                when (tags[i]) {
                    nameKey -> localName = value
                    nameEnKey -> enName = value
                    nameLangKey -> if (nameLangKey >= 0) langName = value
                    kindKey -> kind = value
                    detailKey -> detail = value
                }
                i += 2
            }
            val chosen = if (languageCode == "en") {
                enName?.takeIf { it.isNotBlank() } ?: localName?.takeIf { it.isNotBlank() }
            } else {
                langName?.takeIf { it.isNotBlank() }
                    ?: localName?.takeIf { it.isNotBlank() }
                    ?: enName?.takeIf { it.isNotBlank() }
            } ?: continue
            val part = feature.parts.firstOrNull() ?: continue
            if (part.size < 2) continue
            val px = part[0].toDouble()
            val py = part[1].toDouble()
            // Tile buffers repeat points from neighbours; keep each point only in the tile that owns it.
            if (px < 0 || py < 0 || px >= extent || py >= extent) continue
            val lon = (tx + px / extent) / n * 360.0 - 180.0
            val lat = atan(sinh(PI * (1.0 - 2.0 * (ty + py / extent) / n))) * 180.0 / PI
            val label = (detail?.takeIf { it != kind } ?: kind ?: "place")
            out.add(Place(chosen.trim(), label, GeoPoint(lat, lon), kindRank(kind, detail)))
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

    private data class IndexKey(val archive: String, val cellLat: Int, val cellLon: Int, val languageCode: String)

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
        internal fun rank(
            places: List<Place>,
            query: String,
            focus: GeoPoint?,
            context: Context? = null,
            unitSystem: UnitSystem = UnitSystem.METRIC,
        ): List<SearchResult> {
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
                val meters = focus?.let { distanceMeters(it, place.point) } ?: 0.0
                val km = meters / 1000.0
                Triple(place, match + place.rank - km * 0.6, meters)
            }
            val seen = HashSet<String>()
            val localized = context?.let(AppLocales::localizedContext)
            return scored.sortedByDescending { it.second }
                .filter { seen.add(it.first.name.lowercase(Locale.ROOT)) }
                .take(MAX_RESULTS)
                .map { (place, _, meters) ->
                    val subtitle = if (localized != null) {
                        val kind = placeTypeLabel(localized, place.kind)
                        if (focus != null) {
                            val dist = RideHudFormat.distance(localized, meters.roundToInt().coerceAtLeast(0), unitSystem)
                            localized.getString(R.string.place_subtitle_distance_pair, kind, dist)
                        } else {
                            kind
                        }
                    } else {
                        val kind = place.kind.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
                        val km = meters / 1000.0
                        val where = if (focus != null) " - ${if (km < 10) String.format(Locale.US, "%.1f", km) else km.roundToInt().toString()} km" else ""
                        "$kind$where (offline map)"
                    }
                    SearchResult(
                        id = "pmtiles:${place.name}:${place.point.latitude}:${place.point.longitude}",
                        title = place.name,
                        subtitle = subtitle,
                        point = place.point,
                        isOffline = true,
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
