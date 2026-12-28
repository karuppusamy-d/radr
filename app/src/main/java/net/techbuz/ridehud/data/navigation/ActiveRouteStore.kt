package net.techbuz.ridehud.data.navigation

import android.content.Context
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PersistedGeoPoint(
    val lat: Double,
    val lon: Double,
)

@Serializable
data class PersistedManeuver(
    val maneuverId: String,
    val maneuverType: ManeuverType,
    val maneuverModifier: ManeuverModifier,
    val roadName: String,
    val location: PersistedGeoPoint,
    val distanceFromStartMeters: Int,
)

@Serializable
data class PersistedStop(
    val label: String,
    val location: PersistedGeoPoint,
)

@Serializable
data class PersistedActiveRoute(
    val sessionId: String,
    val routeRevision: Int,
    val routeId: String,
    val destinationLabel: String,
    val riderProfile: RiderProfile,
    val totalDistanceMeters: Int,
    val geometry: List<PersistedGeoPoint>,
    val maneuvers: List<PersistedManeuver>,
    val savedAtEpochMs: Long,
    val rideStyle: String = RideStyle.BALANCED.name,
    val fallbackFrom: String? = null,
    // Missing in snapshots saved before this field existed, where a real ride is the safe guess.
    val useLiveGps: Boolean = true,
    val stops: List<PersistedStop> = emptyList(),
    val avoidHighways: Boolean = false,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false,
    val source: String = RouteSource.ONLINE.name,
    val groupRouteId: String? = null,
) {
    val appliedStyle: RideStyle get() = RideStyle.entries.find { it.name == rideStyle } ?: RideStyle.BALANCED

    fun toNavigationRoute(): NavigationRoute = NavigationRoute(
        routeId = routeId,
        destinationLabel = destinationLabel,
        riderProfile = riderProfile,
        rideStyle = appliedStyle,
        fallbackFrom = RideStyle.entries.find { it.name == fallbackFrom },
        totalDistanceMeters = totalDistanceMeters,
        geometry = geometry.map { GeoPoint(it.lat, it.lon) },
        maneuvers = maneuvers.map {
            RouteManeuver(
                maneuverId = it.maneuverId,
                maneuverType = it.maneuverType,
                maneuverModifier = it.maneuverModifier,
                roadName = it.roadName,
                location = GeoPoint(it.location.lat, it.location.lon),
                distanceFromStartMeters = it.distanceFromStartMeters,
            )
        },
        stops = stops.map { RouteStop(GeoPoint(it.location.lat, it.location.lon), it.label) },
        avoid = RouteAvoid(avoidHighways, avoidTolls, avoidFerries),
        source = RouteSource.entries.find { it.name == source } ?: RouteSource.ONLINE,
        groupRouteId = groupRouteId,
    )

    companion object {
        fun from(
            sessionId: String,
            routeRevision: Int,
            route: NavigationRoute,
            savedAtEpochMs: Long = System.currentTimeMillis(),
            useLiveGps: Boolean = true,
        ): PersistedActiveRoute = PersistedActiveRoute(
            sessionId = sessionId,
            routeRevision = routeRevision,
            routeId = route.routeId,
            destinationLabel = route.destinationLabel,
            riderProfile = route.riderProfile,
            rideStyle = route.rideStyle.name,
            fallbackFrom = route.fallbackFrom?.name,
            totalDistanceMeters = route.totalDistanceMeters,
            geometry = route.geometry.map { PersistedGeoPoint(it.latitude, it.longitude) },
            maneuvers = route.maneuvers.map {
                PersistedManeuver(
                    maneuverId = it.maneuverId,
                    maneuverType = it.maneuverType,
                    maneuverModifier = it.maneuverModifier,
                    roadName = it.roadName,
                    location = PersistedGeoPoint(it.location.latitude, it.location.longitude),
                    distanceFromStartMeters = it.distanceFromStartMeters,
                )
            },
            savedAtEpochMs = savedAtEpochMs,
            useLiveGps = useLiveGps,
            stops = route.stops.map { PersistedStop(it.label, PersistedGeoPoint(it.point.latitude, it.point.longitude)) },
            avoidHighways = route.avoid.highways,
            avoidTolls = route.avoid.tolls,
            avoidFerries = route.avoid.ferries,
            source = route.source.name,
            groupRouteId = route.groupRouteId,
        )
    }
}

// Atomically persists the active route snapshot so offline turn-by-turn guidance survives UI backgrounding and restarts.
class ActiveRouteStore(
    private val snapshotFile: File,
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "active_route.json"))

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun save(snapshot: PersistedActiveRoute) {
        snapshotFile.parentFile?.mkdirs()
        val partFile = File(snapshotFile.parentFile, "${snapshotFile.name}.part")
        partFile.writeText(json.encodeToString(snapshot))
        if (snapshotFile.exists()) snapshotFile.delete()
        partFile.renameTo(snapshotFile)
    }

    @Synchronized
    fun load(): PersistedActiveRoute? {
        if (!snapshotFile.isFile) return null
        return runCatching { json.decodeFromString<PersistedActiveRoute>(snapshotFile.readText()) }.getOrNull()
    }

    // A ride that is ending must not delete the route a new ride has already saved.
    @Synchronized
    fun clearSession(sessionId: String?) {
        if (sessionId == null || load()?.sessionId == sessionId) clear()
    }

    @Synchronized
    fun clear() {
        if (snapshotFile.exists()) snapshotFile.delete()
        val partFile = File(snapshotFile.parentFile, "${snapshotFile.name}.part")
        if (partFile.exists()) partFile.delete()
    }
}
