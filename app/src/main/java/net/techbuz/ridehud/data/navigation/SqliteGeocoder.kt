package net.techbuz.ridehud.data.navigation

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import net.techbuz.ridehud.offline.valhalla.search.SqlitePlaceSearch
import kotlinx.coroutines.CancellationException
import java.util.Locale
import kotlin.math.roundToInt

// Maps known OSM/region place kinds to localized string resources before falling back to title-cased words.
internal fun placeTypeLabel(context: Context, kind: String): String {
    val localized = AppLocales.localizedContext(context)
    val clean = kind.trim().lowercase(Locale.ROOT)
    val resId = PLACE_KIND_RES_IDS[clean]
    if (resId != null) return localized.getString(resId)
    val fallback = clean.ifEmpty { return localized.getString(R.string.place_type_place) }
    val locale = AppLocales.effectiveLocale(localized)
    return fallback.replace('_', ' ').replaceFirstChar { it.titlecase(locale) }
}

private val PLACE_KIND_RES_IDS: Map<String, Int> = mapOf(
    "street" to R.string.place_type_street,
    "address" to R.string.place_type_address,
    "atm" to R.string.place_type_atm,
    "place" to R.string.place_type_place,
    "fuel" to R.string.place_type_fuel,
    "charging_station" to R.string.place_type_charging_station,
    "hospital" to R.string.place_type_hospital,
    "police" to R.string.place_type_police,
    "toilets" to R.string.place_type_toilets,
    "restaurant" to R.string.place_type_restaurant,
    "cafe" to R.string.place_type_cafe,
    "fast_food" to R.string.place_type_fast_food,
    "food_court" to R.string.place_type_food_court,
    "hotel" to R.string.place_type_hotel,
    "motel" to R.string.place_type_motel,
    "guest_house" to R.string.place_type_guest_house,
    "hostel" to R.string.place_type_hostel,
    "parking" to R.string.place_type_parking,
    "bank" to R.string.place_type_bank,
    "pharmacy" to R.string.place_type_pharmacy,
    "clinic" to R.string.place_type_clinic,
    "station" to R.string.place_type_station,
    "bus_station" to R.string.place_type_bus_station,
    "aerodrome" to R.string.place_type_aerodrome,
    "supermarket" to R.string.place_type_supermarket,
    "convenience" to R.string.place_type_convenience,
    "motorcycle_repair" to R.string.place_type_motorcycle_repair,
    "bicycle_repair" to R.string.place_type_bicycle_repair,
    "bicycle_repair_station" to R.string.place_type_bicycle_repair_station,
    "viewpoint" to R.string.place_type_viewpoint,
    "camp_site" to R.string.place_type_camp_site,
    "drinking_water" to R.string.place_type_drinking_water,
    "post_office" to R.string.place_type_post_office,
    "library" to R.string.place_type_library,
    "school" to R.string.place_type_school,
    "place_of_worship" to R.string.place_type_place_of_worship,
    "park" to R.string.place_type_park,
    "suburb" to R.string.place_type_suburb,
    "neighbourhood" to R.string.place_type_neighbourhood,
    "locality" to R.string.place_type_locality,
    "town" to R.string.place_type_town,
    "village" to R.string.place_type_village,
    "city" to R.string.place_type_city,
)

// Turns a map or database kind such as "charging_station" into words.
@Deprecated("Use Context overload for localized place types")
internal fun placeTypeLabel(kind: String): String =
    if (kind == "atm") "ATM" else kind.trim().ifEmpty { "place" }.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }

// Adapts the offline SQLite FTS5 place search to the app Geocoder contract; the lambda primary constructor keeps unit tests free of native SQLite loading.
class SqliteGeocoder(
    private val searchPlaces: suspend (query: String, focus: LatLon?, limit: Int) -> Result<List<PlaceSearchResult>>,
    private val limit: Int = SqlitePlaceSearch.DEFAULT_LIMIT,
    private val contextProvider: () -> Context? = { null },
    private val unitSystemProvider: () -> UnitSystem = { UnitSystem.METRIC },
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
            val ctx = contextProvider()?.let(AppLocales::localizedContext)
            val units = unitSystemProvider()
            Result.success(
                places.map { result ->
                    if (ctx != null) toSearchResult(ctx, result, units) else toSearchResult(result)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        private const val MIN_QUERY_LENGTH = 2

        internal fun localizedName(result: PlaceSearchResult, languageCode: String): String {
            val lang = languageCode.trim().lowercase(Locale.ROOT).ifEmpty { "en" }
            return if (lang == "en") {
                result.nameEn?.takeIf { it.isNotBlank() } ?: result.name
            } else {
                result.name.ifBlank { result.nameEn.orEmpty() }
            }
        }

        internal fun typeLabel(context: Context, result: PlaceSearchResult): String = when {
            result.category == "street" -> AppLocales.localizedContext(context).getString(R.string.place_type_street)
            result.category == "address" -> AppLocales.localizedContext(context).getString(R.string.place_type_address)
            else -> placeTypeLabel(context, result.kind.trim().ifEmpty { result.category.trim() })
        }

        internal fun toSearchResult(
            context: Context,
            result: PlaceSearchResult,
            unitSystem: UnitSystem = UnitSystem.METRIC,
        ): SearchResult {
            val localized = AppLocales.localizedContext(context)
            val lang = AppLocales.preferredLanguageCode(localized)
            val title = if (result.isGenericName) {
                typeLabel(localized, result)
            } else {
                localizedName(result, lang)
            }
            return SearchResult(
                id = "sqlite:${result.id}",
                title = title,
                subtitle = formatSubtitle(localized, result, unitSystem),
                point = GeoPoint(result.location.latitude, result.location.longitude),
                isOffline = true,
            )
        }

        internal fun formatSubtitle(
            context: Context,
            result: PlaceSearchResult,
            unitSystem: UnitSystem = UnitSystem.METRIC,
        ): String {
            val localized = AppLocales.localizedContext(context)
            val type = typeLabel(localized, result)
            val area = result.context?.trim()?.takeIf { it.isNotEmpty() }
            // Generic POIs already use the category label as their title, so lead with the context instead of repeating it.
            val label = when {
                result.isGenericName && area != null -> area
                area != null -> localized.getString(R.string.place_subtitle_context_pair, type, area)
                else -> type
            }
            val meters = result.distanceMeters?.roundToInt() ?: return label
            val distance = RideHudFormat.distance(localized, meters.coerceAtLeast(0), unitSystem)
            return localized.getString(R.string.place_subtitle_distance_pair, label, distance)
        }

        internal fun toSearchResult(result: PlaceSearchResult): SearchResult = SearchResult(
            id = "sqlite:${result.id}",
            title = result.name,
            subtitle = formatSubtitle(result),
            point = GeoPoint(result.location.latitude, result.location.longitude),
            isOffline = true,
        )

        @Suppress("DEPRECATION")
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
