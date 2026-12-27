package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.joinLegs
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.BicycleCostingOptions
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.MotorcycleCostingOptions
import net.techbuz.ridehud.offline.valhalla.RideStyle
import net.techbuz.ridehud.offline.valhalla.ValhallaCosting
import net.techbuz.ridehud.offline.valhalla.ValhallaRouteRequest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.math.roundToInt

// Valhalla reads 0 as "avoid where possible", and leaves an option that is not sent at its own default.
internal fun MotorcycleCostingOptions?.avoiding(avoid: RouteAvoid): MotorcycleCostingOptions? = if (!avoid.any) this else (this ?: MotorcycleCostingOptions()).let {
    it.copy(
        useHighways = if (avoid.highways) 0.0 else it.useHighways,
        useTolls = if (avoid.tolls) 0.0 else it.useTolls,
        useFerry = if (avoid.ferries) 0.0 else it.useFerry,
    )
}

// Bicycles are never sent down motorways and pay no tolls, so only ferries are a choice.
internal fun BicycleCostingOptions?.avoiding(avoid: RouteAvoid): BicycleCostingOptions? =
    if (avoid.ferries) (this ?: BicycleCostingOptions()).copy(useFerry = 0.0) else this

object ValhallaRouteCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Serializable
    private data class ValhallaResponse(
        val trip: ValhallaTrip,
    )

    @Serializable
    private data class ValhallaTrip(
        val summary: ValhallaSummary,
        val legs: List<ValhallaLeg>,
    )

    @Serializable
    private data class ValhallaSummary(
        val length: Double,
        val time: Double,
    )

    @Serializable
    private data class ValhallaLeg(
        val shape: String,
        val maneuvers: List<ValhallaManeuver>,
    )

    @Serializable
    private data class ValhallaManeuver(
        val type: Int,
        @SerialName("street_names") val streetNames: List<String> = emptyList(),
        val length: Double = 0.0,
        @SerialName("begin_shape_index") val beginShapeIndex: Int = 0,
    )

    fun buildRequestJson(
        origin: GeoPoint,
        destination: GeoPoint,
        profile: RiderProfile,
        originHeadingDegrees: Double? = null,
        rideStyle: RideStyle = RideStyle.BALANCED,
        stops: List<RouteStop> = emptyList(),
        avoid: RouteAvoid = RouteAvoid(),
        units: UnitSystem = UnitSystem.METRIC,
        language: String? = null,
    ): String = ValhallaRouteRequest(
        origin = LatLon(origin.latitude, origin.longitude),
        destination = LatLon(destination.latitude, destination.longitude),
        costing = if (profile == RiderProfile.BICYCLE) ValhallaCosting.BICYCLE else ValhallaCosting.MOTORCYCLE,
        originHeadingDegrees = originHeadingDegrees,
        costingOptions = when (profile) {
            RiderProfile.MOTORCYCLE -> MotorcycleCostingOptions.forStyle(rideStyle).avoiding(avoid)
            RiderProfile.BICYCLE -> (null as BicycleCostingOptions?).avoiding(avoid)
            RiderProfile.UNKNOWN -> (null as MotorcycleCostingOptions?).avoiding(avoid)
        },
        units = units.toValhallaUnits(),
        language = language?.trim()?.takeIf { it.isNotEmpty() },
        stops = stops.map { LatLon(it.point.latitude, it.point.longitude) },
    ).toJson()

    internal fun UnitSystem.toValhallaUnits(): String =
        if (this == UnitSystem.IMPERIAL) "miles" else "kilometers"

    fun parseValhallaResponse(
        rawJson: String,
        destinationLabel: String,
        profile: RiderProfile,
        routeId: String = UUID.randomUUID().toString(),
        stops: List<RouteStop> = emptyList(),
    ): NavigationRoute {
        val trip = json.decodeFromString<ValhallaResponse>(rawJson).trip
        if (trip.legs.size != stops.size + 1) {
            throw IllegalArgumentException("Valhalla response contained ${trip.legs.size} route legs instead of ${stops.size + 1}")
        }
        val labels = stops.map { it.label } + destinationLabel
        val route = joinLegs(trip.legs.mapIndexed { i, leg -> parseLeg(leg, labels[i], profile, routeId) }, stops)
        return route.copy(totalDistanceMeters = (trip.summary.length * 1_000.0).roundToInt().coerceAtLeast(0))
    }

    private fun parseLeg(leg: ValhallaLeg, destinationLabel: String, profile: RiderProfile, routeId: String): NavigationRoute {
        val geometry = decodePolyline6(leg.shape)
        if (geometry.isEmpty()) {
            throw IllegalArgumentException("Valhalla route shape decoded to zero coordinates")
        }

        var cumulativeMeters = 0
        val maneuvers = leg.maneuvers.mapIndexed { index, m ->
            val pointIndex = m.beginShapeIndex.coerceIn(0, geometry.lastIndex)
            val (type, modifier) = mapValhallaManeuverType(m.type)
            // An unnamed road stays blank; Valhalla's own sentence in its place read as "Bear left onto Bear left".
            val road = if (type == ManeuverType.ARRIVE) destinationLabel else m.streetNames.firstOrNull().orEmpty()
            val maneuver = RouteManeuver(
                maneuverId = "v-${index + 1}",
                maneuverType = type,
                maneuverModifier = modifier,
                roadName = SidecarJson.truncateRoadName(road).orEmpty(),
                location = geometry[pointIndex],
                distanceFromStartMeters = cumulativeMeters,
            )
            cumulativeMeters += (m.length * 1_000.0).roundToInt().coerceAtLeast(0)
            maneuver
        }

        return NavigationRoute(
            routeId = routeId,
            destinationLabel = destinationLabel,
            riderProfile = profile,
            totalDistanceMeters = cumulativeMeters,
            geometry = geometry,
            maneuvers = maneuvers,
        )
    }

    // Decodes Valhalla precision-6 encoded polyline strings (1e-6 degrees per unit).
    fun decodePolyline6(encoded: String): List<GeoPoint> {
        val result = ArrayList<GeoPoint>()
        var index = 0
        var lat = 0
        var lon = 0
        val len = encoded.length

        while (index < len) {
            var shift = 0
            var b: Int
            var dLat = 0
            do {
                b = encoded[index++].code - 63
                dLat = dLat or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            lat += if ((dLat and 1) != 0) (dLat shr 1).inv() else (dLat shr 1)

            if (index >= len) break
            shift = 0
            var dLon = 0
            do {
                b = encoded[index++].code - 63
                dLon = dLon or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            lon += if ((dLon and 1) != 0) (dLon shr 1).inv() else (dLon shr 1)

            result.add(GeoPoint(lat / 1e6, lon / 1e6))
        }
        return result
    }

    // Maps Valhalla maneuver type codes (1..38) onto RideHud's Sidecar v1 maneuver enums.
    fun mapValhallaManeuverType(code: Int): Pair<ManeuverType, ManeuverModifier> = when (code) {
        1, 2, 3 -> ManeuverType.DEPART to ManeuverModifier.STRAIGHT
        4, 5, 6 -> ManeuverType.ARRIVE to ManeuverModifier.NONE
        7, 8 -> ManeuverType.STRAIGHT to ManeuverModifier.STRAIGHT
        9 -> ManeuverType.SLIGHT_RIGHT to ManeuverModifier.SLIGHT_RIGHT
        10 -> ManeuverType.TURN_RIGHT to ManeuverModifier.RIGHT
        11 -> ManeuverType.SHARP_RIGHT to ManeuverModifier.SHARP_RIGHT
        12, 13 -> ManeuverType.UTURN to ManeuverModifier.UTURN
        14 -> ManeuverType.SHARP_LEFT to ManeuverModifier.SHARP_LEFT
        15 -> ManeuverType.TURN_LEFT to ManeuverModifier.LEFT
        16 -> ManeuverType.SLIGHT_LEFT to ManeuverModifier.SLIGHT_LEFT
        17 -> ManeuverType.STRAIGHT to ManeuverModifier.STRAIGHT
        18, 20, 23 -> ManeuverType.FORK to ManeuverModifier.SLIGHT_RIGHT
        19, 21, 24 -> ManeuverType.FORK to ManeuverModifier.SLIGHT_LEFT
        22 -> ManeuverType.STRAIGHT to ManeuverModifier.STRAIGHT
        25 -> ManeuverType.MERGE to ManeuverModifier.STRAIGHT
        37 -> ManeuverType.MERGE to ManeuverModifier.SLIGHT_RIGHT
        38 -> ManeuverType.MERGE to ManeuverModifier.SLIGHT_LEFT
        26 -> ManeuverType.ROUNDABOUT to ManeuverModifier.RIGHT
        27 -> ManeuverType.EXIT_ROUNDABOUT to ManeuverModifier.RIGHT
        else -> ManeuverType.UNKNOWN to ManeuverModifier.NONE
    }
}
