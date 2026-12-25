package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.Geocoder
import com.radr.app.domain.navigation.SearchResult
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.search.PlaceSearchResult
import com.radr.offline.valhalla.search.SqlitePlaceSearch
import kotlinx.coroutines.CancellationException
import java.util.Locale
import kotlin.math.roundToInt

// Turns a map or database kind such as "charging_station" into words.
internal fun placeTypeLabel(kind: String): String =
    if (kind == "atm") "ATM" else kind.trim().ifEmpty { "place" }.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }

// Adapts the offline SQLite FTS5 place search to the app Geocoder contract; the lambda primary constructor keeps unit tests free of native SQLite loading.
class SqliteGeocoder(
    private val searchPlaces: suspend (query: String, focus: LatLon?, limit: Int) -> Result<List<PlaceSearchResult>>,
    private val limit: Int = SqlitePlaceSearch.DEFAULT_LIMIT,
) : Geocoder {

    constructor(
        placeSearch: SqlitePlaceSearch,
        limit: Int = SqlitePlaceSearch.DEFAULT_LIMIT,
    ) : this(placeSearch::search, limit)

    override suspend fun search(
        query: String,
        focusPoint: GeoPoint?,
    ): Result<List<SearchResult>> {
        val trimmed = query.trim()
        if (trimmed.length < MIN_QUERY_LENGTH) {
            return Result.success(emptyList())
        }
        return try {
            val focus = focusPoint?.let { LatLon(it.latitude, it.longitude) }
            val places = searchPlaces(trimmed, focus, limit).getOrElse { return Result.failure(it) }
            Result.success(places.map(::toSearchResult))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        private const val MIN_QUERY_LENGTH = 2

        internal fun toSearchResult(result: PlaceSearchResult): SearchResult = SearchResult(
            id = "sqlite:${result.id}",
            title = result.name,
            subtitle = formatSubtitle(result),
            point = GeoPoint(result.location.latitude, result.location.longitude),
        )

        internal fun formatSubtitle(result: PlaceSearchResult): String {
            val typeLabel = when {
                result.category == "street" -> "Street"
                result.category == "address" -> "Address"
                else -> placeTypeLabel(result.kind.trim().ifEmpty { result.category.trim() })
            }
            val context = result.context?.trim()?.takeIf { it.isNotEmpty() }
            // Generic POIs already use the category label as their title, so lead with the context instead of repeating it.
            val label = when {
                result.isGenericName && context != null -> context
                context != null -> "$typeLabel, $context"
                else -> typeLabel
            }
            val distance = result.distanceMeters?.let { meters ->
                val km = (meters / 1_000.0).coerceAtLeast(0.0)
                val formatted = if (km < 10.0) {
                    String.format(Locale.US, "%.1f km", km)
                } else {
                    "${km.roundToInt()} km"
                }
                " - $formatted"
            } ?: ""
            return "$label$distance (offline)"
        }
    }
}
