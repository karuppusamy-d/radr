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
) {
    fun toRouteStop() = RouteStop(GeoPoint(location.lat, location.lon), label)

    companion object {
        fun from(stop: RouteStop) = PersistedStop(stop.label, PersistedGeoPoint(stop.point.latitude, stop.point.longitude))
    }
}

// How far a group rider was along the shared line, which a restarted app cannot find out again on a road ridden twice.
@Serializable
data class SavedGroupWay(
    val groupRouteId: String,
    val alongMeters: Double? = null,
    // Where the way back leads first, as centimetres along the line. Null when it goes straight to the destination.
    val goalCm: Int? = null,
    // Stops that the rider skipped or has been to, as centimetres along the line.
    val passed: Set<Int> = emptySet(),
    val added: List<PersistedStop> = emptyList(),
    // Half of a round trip, which is enough to arrive at its end. It stays true for a rider who turns around.
    val hasRiddenHalf: Boolean = false,
    // How many stops are behind the rider, and the id of the route they were counted on. On any other route it says nothing.
    val stopsBehind: Int = 0,
    val stopsBehindOn: String? = null,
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
    val noArrivalBeforeMeters: Int? = null,
    val holdsAtStops: List<Int> = emptyList(),
    val leftLineAtMeters: Double? = null,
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
        stops = stops.map { it.toRouteStop() },
        avoid = RouteAvoid(avoidHighways, avoidTolls, avoidFerries),
        source = RouteSource.entries.find { it.name == source } ?: RouteSource.ONLINE,
        groupRouteId = groupRouteId,
        noArrivalBeforeMeters = noArrivalBeforeMeters,
        holdsAtStops = holdsAtStops,
        leftLineAtMeters = leftLineAtMeters,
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
            stops = route.stops.map(PersistedStop::from),
            avoidHighways = route.avoid.highways,
            avoidTolls = route.avoid.tolls,
            avoidFerries = route.avoid.ferries,
            source = route.source.name,
            groupRouteId = route.groupRouteId,
            noArrivalBeforeMeters = route.noArrivalBeforeMeters,
            holdsAtStops = route.holdsAtStops,
            leftLineAtMeters = route.leftLineAtMeters,
        )
    }
}

// Atomically persists the active route snapshot so offline turn-by-turn guidance survives UI backgrounding and restarts.
class ActiveRouteStore(
    private val snapshotFile: File,
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "active_route.json"))

    // Beside the route, because it changes all the time and a long route takes a while to write.
    private val groupFile = File(snapshotFile.parentFile, "${snapshotFile.name}.group")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun save(snapshot: PersistedActiveRoute) {
        snapshotFile.parentFile?.mkdirs()
        write(snapshotFile, json.encodeToString(snapshot))
    }

    private fun partOf(file: File) = File(file.parentFile, "${file.name}.part")

    // The rename replaces the old file, which stays whole until then.
    private fun write(file: File, text: String) {
        partOf(file).writeText(text)
        partOf(file).renameTo(file)
    }

    @Synchronized
    fun load(): PersistedActiveRoute? {
        if (!snapshotFile.isFile) return null
        return runCatching { json.decodeFromString<PersistedActiveRoute>(snapshotFile.readText()) }.getOrNull()
    }

    @Synchronized
    fun saveGroupWay(way: SavedGroupWay) {
        runCatching { write(groupFile, json.encodeToString(way)) }
    }

    @Synchronized
    fun loadGroupWay(groupRouteId: String): SavedGroupWay? {
        if (!groupFile.isFile) return null
        return runCatching { json.decodeFromString<SavedGroupWay>(groupFile.readText()) }.getOrNull()?.takeIf { it.groupRouteId == groupRouteId }
    }

    // A ride that is ending must not delete the route a new ride has already saved.
    @Synchronized
    fun clearSession(sessionId: String?) {
        if (sessionId == null || load()?.sessionId == sessionId) clear()
    }

    @Synchronized
    fun clear() {
        for (file in listOf(snapshotFile, groupFile)) {
            file.delete()
            partOf(file).delete()
        }
    }
}
