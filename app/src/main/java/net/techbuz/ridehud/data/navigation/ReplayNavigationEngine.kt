package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.NavigationEngine
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Pure Kotlin route-progression engine used for offline M0/Gate G3 replay validation and deterministic unit tests.
class ReplayNavigationEngine(
    private val locationProvider: LocationProvider,
    private val scope: CoroutineScope,
    private val offRouteThresholdMeters: Double = 45.0,
    private val maxAccuracyMeters: Double = 50.0,
    private val epochSecondsProvider: () -> Long = { System.currentTimeMillis() / 1_000L },
) : NavigationEngine {

    private val _progress = MutableStateFlow(NavigationProgress())
    override val progress: StateFlow<NavigationProgress> = _progress.asStateFlow()

    private var job: Job? = null

    // Set for a group ride, which knows how far the rider has been on the shared line whatever route they were on.
    @Volatile var hasRiddenHalf: () -> Boolean = { false }

    override fun startNavigation(route: NavigationRoute) {
        job?.cancel()
        val tracker = RouteTracker(route.geometry, offRouteThresholdMeters, route.resumesAtMeters)
        val maneuverAlong = tracker.maneuverPositions(route.maneuvers)
        val destination = route.geometry.lastOrNull() ?: route.maneuvers.lastOrNull()?.location
        val loopRoute = destination == null || route.geometry.isEmpty() ||
            haversineMeters(route.geometry.first(), destination) <= 2 * ARRIVAL_RADIUS_M
        val stopManeuvers = route.maneuvers.indices.filter { it < route.maneuvers.lastIndex && route.maneuvers[it].maneuverType == ManeuverType.ARRIVE }
        var stopsReached = route.resumesAfterStops.coerceIn(0, stopManeuvers.size)
        var maneuverIndex = if (stopsReached == 0) 0 else stopManeuvers[stopsReached - 1] + 1
        if (stopsReached > 0) tracker.startAt(maneuverAlong[maneuverIndex - 1])
        var metAtMeters: Double? = null
        var riddenMeters = 0.0
        var riddenTo: GeoPoint? = null
        var previousPoint: GeoPoint? = null
        var lastHeading: Double? = null
        job = scope.launch {
            locationProvider.locationUpdates().collect { fix ->
                val moved = previousPoint?.let { haversineMeters(it, fix.point) } ?: 0.0
                // Derive a course from consecutive fixes when the provider omits bearing; ignore jitter while stopped.
                val heading = fix.bearingDegrees ?: if (moved >= MIN_HEADING_MOVE_M) bearingDegrees(previousPoint!!, fix.point) else lastHeading
                if (moved >= MIN_HEADING_MOVE_M || previousPoint == null) previousPoint = fix.point
                lastHeading = heading
                if (fix.horizontalAccuracyMeters > maxAccuracyMeters) {
                    _progress.value = _progress.value.copy(
                        state = SessionState.GPS_UNAVAILABLE,
                        riderLocation = fix.point,
                        speedKmh = (fix.speedMetersPerSecond * 3.6).roundToInt().coerceAtLeast(0),
                    )
                    return@collect
                }

                val maneuvers = route.maneuvers
                if (maneuvers.isEmpty()) {
                    _progress.value = NavigationProgress(state = SessionState.ARRIVED)
                    return@collect
                }

                tracker.limitMeters = route.holdsAtStops.firstOrNull { it >= stopsReached }?.let(stopManeuvers::getOrNull)?.let { maneuverAlong[it] + PAST_STOP_M } ?: Double.POSITIVE_INFINITY
                val match = tracker.locate(fix.point)
                val isOffRoute = !match.onRoute
                // The tracker can jump to the end of a round trip, so this counts what was ridden, from where the rider first met the route.
                if (metAtMeters == null && match.onRoute) metAtMeters = tracker.furthestMeters
                val step = riddenTo?.let { haversineMeters(it, fix.point) }
                if (step == null || step >= RIDDEN_STEP_M) {
                    riddenMeters += step ?: 0.0
                    riddenTo = fix.point
                }
                // Progress is distance along the route line, so a turn counts as done once the rider is past it, however wide the junction.
                while (maneuverIndex < maneuvers.lastIndex && maneuverAlong[maneuverIndex] <= tracker.alongMeters + PASSED_TOLERANCE_M) {
                    maneuverIndex += 1
                }
                stopsReached = maxOf(stopsReached, stopManeuvers.count { it < maneuverIndex })
                // Someone who parks short of the stop has still been there, even if they ride off another way.
                val nextStop = stopManeuvers.getOrNull(stopsReached)
                if (nextStop != null && nextStop == maneuverIndex && haversineMeters(fix.point, maneuvers[nextStop].location) <= ARRIVAL_RADIUS_M) stopsReached += 1

                val current = maneuvers[maneuverIndex]
                val distToManeuver = if (isOffRoute) {
                    haversineMeters(fix.point, current.location).roundToInt()
                } else {
                    (maneuverAlong[maneuverIndex] - tracker.alongMeters).roundToInt().coerceAtLeast(0)
                }
                val toEnd = if (isOffRoute) {
                    tracker.totalMeters - maneuverAlong[maneuverIndex] + distToManeuver
                } else {
                    tracker.totalMeters - tracker.alongMeters
                }
                // Being at the destination counts even when the route still loops past it, as one-way streets and reroutes can make it do.
                val atDestination = destination != null && stopsReached >= stopManeuvers.size && haversineMeters(fix.point, destination) <= ARRIVAL_RADIUS_M &&
                    (!loopRoute || tracker.furthestMeters >= tracker.totalMeters / 2)
                val mayArrive = route.noArrivalBeforeMeters.let { it == null || (metAtMeters ?: 0.0) + riddenMeters >= it || hasRiddenHalf() }
                val reachedFinal = mayArrive && (
                    atDestination || (
                        maneuverIndex == maneuvers.lastIndex &&
                            (haversineMeters(fix.point, current.location) <= ARRIVAL_RADIUS_M || (!isOffRoute && toEnd <= ARRIVAL_RADIUS_M))
                        )
                    )
                val remaining = if (reachedFinal) 0 else toEnd.roundToInt().coerceAtLeast(distToManeuver)
                val speedMps = fix.speedMetersPerSecond.coerceAtLeast(0.0)
                val speedKmh = (speedMps * 3.6).roundToInt()
                val effectiveMps = speedMps.coerceAtLeast(defaultSpeedMps(route.riderProfile))
                val etaSec = epochSecondsProvider() + (remaining / effectiveMps).roundToInt()

                _progress.value = NavigationProgress(
                    state = when {
                        reachedFinal -> SessionState.ARRIVED
                        isOffRoute -> SessionState.OFF_ROUTE
                        else -> SessionState.NAVIGATING
                    },
                    maneuverId = current.maneuverId,
                    maneuverType = if (reachedFinal) ManeuverType.ARRIVE else current.maneuverType,
                    maneuverModifier = if (reachedFinal) ManeuverModifier.NONE else current.maneuverModifier,
                    distanceToManeuverMeters = if (reachedFinal) 0 else distToManeuver,
                    roadName = SidecarJson.truncateRoadName(current.roadName),
                    speedKmh = speedKmh,
                    remainingDistanceMeters = remaining,
                    etaEpochSeconds = etaSec,
                    isOffRoute = isOffRoute,
                    isRerouting = false,
                    riderLocation = fix.point,
                    headingDegrees = heading,
                    legDistanceMeters = legDistance(maneuverAlong, maneuverIndex),
                    routeId = route.routeId,
                    remainingStops = route.stops.drop(stopsReached),
                )
            }
        }
    }

    override fun stopNavigation() {
        job?.cancel()
        job = null
        _progress.value = NavigationProgress()
    }

    private fun legDistance(maneuverAlong: DoubleArray, index: Int): Int? {
        val start = if (index == 0) 0.0 else maneuverAlong[index - 1]
        return (maneuverAlong[index] - start).roundToInt().takeIf { it > 0 }
    }

    private fun defaultSpeedMps(profile: RiderProfile): Double = when (profile) {
        RiderProfile.BICYCLE -> 5.0
        RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> 12.0
    }

    companion object {
        private const val PASSED_TOLERANCE_M = 3.0
        private const val ARRIVAL_RADIUS_M = 25.0

        // A rider who comes to a stop from the other side is a little past it.
        private const val PAST_STOP_M = 50.0

        // Less is the GPS noise of a rider who stands.
        private const val RIDDEN_STEP_M = 10.0

        fun distanceToPolylineMeters(point: GeoPoint, polyline: List<GeoPoint>): Double {
            if (polyline.isEmpty()) return 0.0
            if (polyline.size == 1) return haversineMeters(point, polyline.first())
            var best = Double.POSITIVE_INFINITY
            for (i in 0 until polyline.lastIndex) {
                val dist = distanceToSegmentMeters(point, polyline[i], polyline[i + 1])
                if (dist < best) best = dist
            }
            return best
        }

        private fun distanceToSegmentMeters(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
            // Equirectangular local projection is accurate to < 0.1% at road-segment scale.
            val refLatRad = Math.toRadians((a.latitude + b.latitude) * 0.5)
            val mPerDegLat = 111_320.0
            val mPerDegLon = 111_320.0 * cos(refLatRad)
            val ax = 0.0
            val ay = 0.0
            val bx = (b.longitude - a.longitude) * mPerDegLon
            val by = (b.latitude - a.latitude) * mPerDegLat
            val px = (p.longitude - a.longitude) * mPerDegLon
            val py = (p.latitude - a.latitude) * mPerDegLat
            val abx = bx - ax
            val aby = by - ay
            val abLenSq = abx * abx + aby * aby
            val t = if (abLenSq <= 1e-6) 0.0 else ((px * abx + py * aby) / abLenSq).coerceIn(0.0, 1.0)
            val dx = px - t * abx
            val dy = py - t * aby
            return sqrt(dx * dx + dy * dy)
        }

        private const val MIN_HEADING_MOVE_M = 2.0

        fun bearingDegrees(from: GeoPoint, to: GeoPoint): Double {
            val lat1 = Math.toRadians(from.latitude)
            val lat2 = Math.toRadians(to.latitude)
            val dLon = Math.toRadians(to.longitude - from.longitude)
            val y = sin(dLon) * cos(lat2)
            val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }

        fun haversineMeters(a: GeoPoint, b: GeoPoint): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(b.latitude - a.latitude)
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            // Rounding can take this above 1 on opposite sides of the earth, and the root below would then be NaN.
            val h = min(1.0, sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2))
            return 2.0 * r * atan2(sqrt(h), sqrt(1.0 - h))
        }

        // Sample offline Chennai fixtures for motorcycle and bicycle Gate G3 verification.
        fun sampleRoute(profile: RiderProfile): NavigationRoute {
            val p0 = GeoPoint(13.0580, 80.2540)
            val p1 = GeoPoint(13.0604, 80.2540)
            val p2 = GeoPoint(13.0604, 80.2580)
            return NavigationRoute(
                routeId = "fixture-${profile.name.lowercase()}",
                destinationLabel = "Marina Beach",
                riderProfile = profile,
                totalDistanceMeters = 700,
                geometry = listOf(p0, p1, p2),
                maneuvers = listOf(
                    RouteManeuver(
                        maneuverId = "m-01",
                        maneuverType = ManeuverType.TURN_RIGHT,
                        maneuverModifier = ManeuverModifier.RIGHT,
                        roadName = "Anna Salai",
                        location = p1,
                        distanceFromStartMeters = 270,
                    ),
                    RouteManeuver(
                        maneuverId = "m-02",
                        maneuverType = ManeuverType.ARRIVE,
                        maneuverModifier = ManeuverModifier.NONE,
                        roadName = "Marina Beach",
                        location = p2,
                        distanceFromStartMeters = 700,
                    ),
                ),
            )
        }

        fun sampleFixes(profile: RiderProfile): List<LocationFix> =
            fixesAlongRoute(sampleRoute(profile))

        // Seconds of travel between replay fixes; matches the service's replay emit cadence so replays run in real time.
        const val REPLAY_STEP_SECONDS: Double = 1.0

        // Evenly spaced across bends, so the distance covered matches the speed each fix reports; the watch counts down with that speed.
        fun fixesAlongRoute(route: NavigationRoute, stepSeconds: Double = REPLAY_STEP_SECONDS): List<LocationFix> {
            val speedMps = if (route.riderProfile == RiderProfile.BICYCLE) 5.0 else 15.0
            val geom = route.geometry
            if (geom.isEmpty()) return emptyList()
            if (geom.size == 1) {
                return listOf(LocationFix(geom.first(), 5.0, 0.0, 0.0, 1_000L))
            }
            val stepMeters = (speedMps * stepSeconds).coerceAtLeast(1.0)
            val stepMs = (stepSeconds * 1000).toLong().coerceAtLeast(1L)
            val result = mutableListOf<LocationFix>()
            var ts = 1_000L
            var course = bearingDegrees(geom[0], geom[1])
            var untilNext = 0.0
            for (i in 0 until geom.lastIndex) {
                val a = geom[i]
                val b = geom[i + 1]
                val length = haversineMeters(a, b)
                if (length <= 0.0) continue
                // Real course per segment so the heading-up watch radar turns with the replayed route.
                course = bearingDegrees(a, b)
                while (untilNext < length) {
                    val f = untilNext / length
                    val point = GeoPoint(a.latitude + (b.latitude - a.latitude) * f, a.longitude + (b.longitude - a.longitude) * f)
                    result.add(LocationFix(point, 5.0, speedMps, course, ts))
                    ts += stepMs
                    untilNext += stepMeters
                }
                untilNext -= length
            }
            result.add(LocationFix(geom.last(), 5.0, 0.0, course, ts))
            return result
        }
    }
}
