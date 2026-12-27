package net.techbuz.ridehud.offline.valhalla

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

data class LatLon(val latitude: Double, val longitude: Double) {
    init {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Invalid coordinate $latitude,$longitude" }
    }
}

enum class ValhallaCosting(val wireName: String) {
    MOTORCYCLE("motorcycle"),
    BICYCLE("bicycle"),
}

/** Per-costing preferences sent as `costing_options.<costing>`; a null field keeps Valhalla's default. */
sealed interface CostingOptions {
    val costing: ValhallaCosting

    fun toJson(): JsonObject
}

/** Valhalla motorcycle costing (src/sif/motorcyclecost.cc). Preferences run from 0 (avoid) to 1 (prefer). */
data class MotorcycleCostingOptions(
    // Valhalla default 0.5; low values keep to secondary roads.
    val useHighways: Double? = null,
    // Valhalla default 0.5.
    val useTolls: Double? = null,
    // Valhalla default 0; higher values accept tracks and unpaved roads and push further off major roads.
    val useTrails: Double? = null,
    // Shared base option: below 0.5 penalises highway=track, above 0.5 favours it.
    val useTracks: Double? = null,
    val useFerry: Double? = null,
    val useLivingStreets: Double? = null,
    val excludeUnpaved: Boolean? = null,
    val shortest: Boolean? = null,
    val topSpeedKmh: Int? = null,
) : CostingOptions {
    init {
        requireUnit("useHighways", useHighways)
        requireUnit("useTolls", useTolls)
        requireUnit("useTrails", useTrails)
        requireUnit("useTracks", useTracks)
        requireUnit("useFerry", useFerry)
        requireUnit("useLivingStreets", useLivingStreets)
        require(topSpeedKmh == null || topSpeedKmh in 10..252) { "topSpeedKmh must be between 10 and 252" }
    }

    override val costing: ValhallaCosting get() = ValhallaCosting.MOTORCYCLE

    override fun toJson(): JsonObject = buildJsonObject {
        useHighways?.let { put("use_highways", it) }
        useTolls?.let { put("use_tolls", it) }
        useTrails?.let { put("use_trails", it) }
        useTracks?.let { put("use_tracks", it) }
        useFerry?.let { put("use_ferry", it) }
        useLivingStreets?.let { put("use_living_streets", it) }
        excludeUnpaved?.let { put("exclude_unpaved", it) }
        shortest?.let { put("shortest", it) }
        topSpeedKmh?.let { put("top_speed", it) }
    }

    companion object {
        /** Starting points for a ride-style picker; not yet tuned on real rides. */
        fun forStyle(style: RideStyle): MotorcycleCostingOptions = when (style) {
            RideStyle.FASTEST -> MotorcycleCostingOptions(useHighways = 1.0, useTolls = 1.0)
            RideStyle.BALANCED -> MotorcycleCostingOptions()
            RideStyle.SCENIC -> MotorcycleCostingOptions(useHighways = 0.15, useTolls = 0.0, useTracks = 0.0, excludeUnpaved = true)
            RideStyle.CURVY -> MotorcycleCostingOptions(useHighways = 0.0, useTolls = 0.2, useTrails = 0.3, excludeUnpaved = true)
        }
    }
}

enum class RideStyle { FASTEST, BALANCED, CURVY, SCENIC }

enum class BicycleType(val wireName: String) {
    ROAD("road"),
    HYBRID("hybrid"),
    CITY("city"),
    CROSS("cross"),
    MOUNTAIN("mountain"),
}

/** Valhalla bicycle costing (src/sif/bicyclecost.cc). Preferences run from 0 (avoid) to 1 (prefer). */
data class BicycleCostingOptions(
    val bicycleType: BicycleType? = null,
    val cyclingSpeedKmh: Double? = null,
    // Valhalla default 0.5; low values keep to cycleways and quiet streets.
    val useRoads: Double? = null,
    // Valhalla default 0.5; low values route around climbs.
    val useHills: Double? = null,
    val avoidBadSurfaces: Double? = null,
    val useFerry: Double? = null,
    val useLivingStreets: Double? = null,
    val shortest: Boolean? = null,
) : CostingOptions {
    init {
        requireUnit("useRoads", useRoads)
        requireUnit("useHills", useHills)
        requireUnit("avoidBadSurfaces", avoidBadSurfaces)
        requireUnit("useFerry", useFerry)
        requireUnit("useLivingStreets", useLivingStreets)
        require(cyclingSpeedKmh == null || cyclingSpeedKmh in 5.0..60.0) { "cyclingSpeedKmh must be between 5 and 60" }
    }

    override val costing: ValhallaCosting get() = ValhallaCosting.BICYCLE

    override fun toJson(): JsonObject = buildJsonObject {
        bicycleType?.let { put("bicycle_type", it.wireName) }
        cyclingSpeedKmh?.let { put("cycling_speed", it) }
        useRoads?.let { put("use_roads", it) }
        useHills?.let { put("use_hills", it) }
        avoidBadSurfaces?.let { put("avoid_bad_surfaces", it) }
        useFerry?.let { put("use_ferry", it) }
        useLivingStreets?.let { put("use_living_streets", it) }
        shortest?.let { put("shortest", it) }
    }
}

/**
 * A Valhalla `/route` request. With no options set it serialises to the same JSON as the app's hosted Stadia request (ValhallaRouteCodec.buildRequestJson), so both backends see one contract.
 */
data class ValhallaRouteRequest(
    val origin: LatLon,
    val destination: LatLon,
    val costing: ValhallaCosting,
    // Rider's course over ground; Valhalla prefers edges within headingToleranceDegrees of it (default 60).
    val originHeadingDegrees: Double? = null,
    val headingToleranceDegrees: Int? = null,
    val costingOptions: CostingOptions? = null,
    val units: String = "kilometers",
    val language: String? = null,
    // Visited in this order; the answer has one leg more than there are stops.
    val stops: List<LatLon> = emptyList(),
) {
    init {
        require(costingOptions == null || costingOptions.costing == costing) {
            "costingOptions are for ${costingOptions?.costing}, request costing is $costing"
        }
        require(headingToleranceDegrees == null || headingToleranceDegrees in 0..180) { "headingToleranceDegrees must be 0..180" }
        require(units == "kilometers" || units == "miles") { "units must be kilometers or miles" }
    }

    fun toJsonObject(): JsonObject = buildJsonObject {
        put(
            "locations",
            JsonArray(
                listOf(location(origin, originHeadingDegrees?.let(::normalizeHeading), headingToleranceDegrees)) +
                    (stops + destination).map { location(it, null, null) },
            ),
        )
        put("costing", costing.wireName)
        costingOptions?.toJson()?.takeIf { it.isNotEmpty() }?.let { options ->
            put("costing_options", buildJsonObject { put(costing.wireName, options) })
        }
        put(
            "directions_options",
            buildJsonObject {
                put("units", units)
                language?.let { put("language", it) }
            },
        )
    }

    fun toJson(): String = toJsonObject().toString()

    private fun location(point: LatLon, heading: Int?, tolerance: Int?): JsonObject = buildJsonObject {
        put("lat", JsonPrimitive(point.latitude))
        put("lon", JsonPrimitive(point.longitude))
        heading?.let { put("heading", it) }
        tolerance?.let { put("heading_tolerance", it) }
    }

    companion object {
        // Same normalisation as ValhallaRouteCodec: whole degrees in 0..359.
        fun normalizeHeading(degrees: Double): Int = ((degrees.roundToInt() % 360) + 360) % 360
    }
}

private fun requireUnit(name: String, value: Double?) {
    require(value == null || value in 0.0..1.0) { "$name must be between 0 and 1, was $value" }
}
