package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RouteManeuver
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SidecarJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.math.roundToInt

object ValhallaRouteCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Serializable
    private data class ValhallaLocation(
        val lat: Double,
        val lon: Double,
        val heading: Int? = null,
    )

    @Serializable
    private data class ValhallaDirectionsOptions(
        val units: String = "kilometers",
    )

    @Serializable
    private data class ValhallaRouteRequest(
        val locations: List<ValhallaLocation>,
        val costing: String,
        @SerialName("directions_options") val directionsOptions: ValhallaDirectionsOptions = ValhallaDirectionsOptions(),
    )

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
        val instruction: String = "",
        @SerialName("street_names") val streetNames: List<String> = emptyList(),
        val length: Double = 0.0,
        @SerialName("begin_shape_index") val beginShapeIndex: Int = 0,
    )

    fun buildRequestJson(
        origin: GeoPoint,
        destination: GeoPoint,
        profile: RiderProfile,
        originHeadingDegrees: Double? = null,
    ): String {
        val request = ValhallaRouteRequest(
            locations = listOf(
                ValhallaLocation(origin.latitude, origin.longitude, originHeadingDegrees?.let { ((it.roundToInt() % 360) + 360) % 360 }),
                ValhallaLocation(destination.latitude, destination.longitude),
            ),
            costing = FerrostarMappers.toValhallaCostingProfile(profile),
        )
        return json.encodeToString(request)
    }

    fun parseValhallaResponse(
        rawJson: String,
        destinationLabel: String,
        profile: RiderProfile,
        routeId: String = UUID.randomUUID().toString(),
    ): NavigationRoute {
        val response = json.decodeFromString<ValhallaResponse>(rawJson)
        val leg = response.trip.legs.firstOrNull()
            ?: throw IllegalArgumentException("Valhalla response contained no route legs")
        val geometry = decodePolyline6(leg.shape)
        if (geometry.isEmpty()) {
            throw IllegalArgumentException("Valhalla route shape decoded to zero coordinates")
        }

        val totalMeters = (response.trip.summary.length * 1_000.0).roundToInt().coerceAtLeast(0)
        var cumulativeMeters = 0
        val maneuvers = leg.maneuvers.mapIndexed { index, m ->
            val pointIndex = m.beginShapeIndex.coerceIn(0, geometry.lastIndex)
            val (type, modifier) = mapValhallaManeuverType(m.type)
            val road = SidecarJson.truncateRoadName(
                m.streetNames.firstOrNull() ?: m.instruction.ifBlank { destinationLabel }
            ) ?: destinationLabel
            val maneuver = RouteManeuver(
                maneuverId = "v-${index + 1}",
                maneuverType = type,
                maneuverModifier = modifier,
                roadName = road,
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
            totalDistanceMeters = totalMeters,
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

    // Maps Valhalla maneuver type codes (1..37) onto Radr's Sidecar v1 maneuver enums.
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
        25, 37 -> ManeuverType.MERGE to ManeuverModifier.STRAIGHT
        26 -> ManeuverType.ROUNDABOUT to ManeuverModifier.RIGHT
        27 -> ManeuverType.EXIT_ROUNDABOUT to ManeuverModifier.RIGHT
        else -> ManeuverType.UNKNOWN to ManeuverModifier.NONE
    }
}
