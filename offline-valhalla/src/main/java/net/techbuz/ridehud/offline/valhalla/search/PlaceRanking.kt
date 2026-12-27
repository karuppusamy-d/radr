package net.techbuz.ridehud.offline.valhalla.search

import net.techbuz.ridehud.offline.valhalla.LatLon
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Weights aligned with tools/region-builder/ridehud_region_builder/places.py SEARCH_SQL. */
data class PlaceRankingWeights(
    val textQuality: Double = 0.30,
    val nameMatchBonus: Double = 0.30,
    val importance: Double = 0.25,
    val distance: Double = 0.15,
    val distanceHalfLifeKm: Double = 10.0,
    val categoryBase: Double = 0.35,
    val categoryImportance: Double = 0.10,
    val categoryDistance: Double = 0.40,
    val categoryNoFocusImportance: Double = 0.25,
)

/** One row read from places.sqlite before scoring. */
internal data class PlaceCandidate(
    val id: Long,
    val name: String,
    val nameEn: String?,
    val altNames: String?,
    val category: String,
    val kind: String,
    val location: LatLon,
    val context: String?,
    val isGenericName: Boolean,
    val importance: Double,
    val bmQuality: Double = 0.0,
    val fromCategoryMatch: Boolean = false,
)

class PlaceRanking(private val weights: PlaceRankingWeights = PlaceRankingWeights()) {

    internal fun rank(candidates: Collection<PlaceCandidate>, query: String, focus: LatLon?, limit: Int): List<PlaceSearchResult> {
        val typedKey = SearchText.normalize(SearchText.nfcTrimmed(query))
        if (typedKey.isEmpty() || limit <= 0) return emptyList()
        val bestById = LinkedHashMap<Long, PlaceSearchResult>()
        for (candidate in candidates) {
            val distance = focus?.let { haversineMeters(it, candidate.location) }
            val result = PlaceSearchResult(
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
                score = score(candidate, typedKey, distance),
            )
            val existing = bestById[result.id]
            if (existing == null || result.score > existing.score) {
                bestById[result.id] = result
            }
        }
        val sorted = bestById.values.sortedWith(
            compareByDescending<PlaceSearchResult> { it.score }
                .thenBy { it.distanceMeters ?: 0.0 }
                .thenBy { it.id },
        )
        val kept = ArrayList<PlaceSearchResult>(limit)
        val seenStreets = HashSet<String>()
        for (result in sorted) {
            if (kept.size == limit) break
            // Split road segments sharing normalized name and kind collapse to the highest-scoring row, matching places.py.
            if (result.category == CATEGORY_STREET) {
                val streetKey = "${SearchText.normalize(result.name)}|${result.kind}"
                if (!seenStreets.add(streetKey)) continue
            } else {
                val normalizedName = SearchText.normalize(result.name)
                val duplicate = kept.any {
                    it.category == result.category &&
                        SearchText.normalize(it.name) == normalizedName &&
                        haversineMeters(it.location, result.location) < DUPLICATE_RADIUS_METERS
                }
                if (duplicate) continue
            }
            kept += result
        }
        return kept
    }

    internal fun score(candidate: PlaceCandidate, typedKey: String, distanceMeters: Double?): Double {
        val importance = candidate.importance.coerceIn(0.0, 1.0)
        val distTerm = if (distanceMeters == null) {
            0.0
        } else {
            weights.distanceHalfLifeKm / (distanceMeters / 1_000.0 + weights.distanceHalfLifeKm)
        }
        val ftsScore = if (!candidate.fromCategoryMatch || candidate.bmQuality > 0.0) {
            val wholeMatch = nameMatch(typedKey, candidate)
            weights.textQuality * max(candidate.bmQuality, wholeMatch) +
                weights.nameMatchBonus * wholeMatch +
                weights.importance * importance +
                weights.distance * distTerm
        } else {
            0.0
        }
        val categoryScore = if (candidate.fromCategoryMatch) {
            if (distanceMeters != null) {
                weights.categoryBase + weights.categoryImportance * importance + weights.categoryDistance * distTerm
            } else {
                weights.categoryBase + weights.categoryNoFocusImportance * importance
            }
        } else {
            0.0
        }
        return max(ftsScore, categoryScore)
    }

    private fun nameMatch(typedKey: String, candidate: PlaceCandidate): Double {
        val candidates = ArrayList<String>(2)
        candidates += candidate.name
        candidate.nameEn?.let { candidates += it }
        candidate.altNames?.split(PlacesSchema.ALT_NAME_SEPARATOR)?.forEach { candidates += it }
        var best = 0.0
        for (raw in candidates) {
            val normalized = SearchText.normalize(SearchText.nfcTrimmed(raw))
            if (normalized.isEmpty()) continue
            if (normalized == typedKey) return 1.0
            if (normalized.startsWith(typedKey)) best = 0.5
        }
        return best
    }

    companion object {
        private const val CATEGORY_STREET = "street"
        private const val DUPLICATE_RADIUS_METERS = 250.0
        internal const val EARTH_RADIUS_METERS = 6_371_008.8

        fun haversineMeters(a: LatLon, b: LatLon): Double {
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val dLat = lat2 - lat1
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val h = sin(dLat / 2).let { it * it } + cos(lat1) * cos(lat2) * sin(dLon / 2).let { it * it }
            return 2 * EARTH_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }
    }
}
