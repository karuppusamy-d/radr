package com.radr.app.ui

import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.ProFeature
import com.radr.app.data.navigation.FREE_ONLINE_STOPS
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.data.navigation.allowedFor
import com.radr.app.data.navigation.requiresPro
import com.radr.app.data.share.SharedPoint
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RiderSafetyPolicy
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.core.protocol.RiderProfile
import com.radr.offline.valhalla.RideStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

data class RoutePlanState(
    val destination: GeoPoint? = null,
    val label: String? = null,
    val profile: RiderProfile = RiderProfile.MOTORCYCLE,
    val requestedStyle: RideStyle = RideStyle.BALANCED,
    val route: NavigationRoute? = null,
    val isRouting: Boolean = false,
    val error: String? = null,
    // Null plans from the rider's own position; a shared trip can start somewhere else.
    val start: SharedPoint? = null,
    val stops: List<RouteStop> = emptyList(),
    // The next place the rider picks becomes a stop instead of a new destination.
    val choosingStop: Boolean = false,
) {
    val canAddStop: Boolean get() = destination != null && stops.size < MAX_STOPS

    // An online result was opened and its coordinates are still being looked up.
    val isLocating: Boolean get() = isRouting && destination == null

    val usedFallback: Boolean get() = route != null && route.rideStyle != requestedStyle

    fun canStart(access: EntitlementState): Boolean =
        route != null && requestedStyle.allowedFor(profile, access) == requestedStyle
}

internal const val MAX_STOPS = 8

// Riders add stops in any order, so each goes where it lengthens the trip least.
internal fun List<RouteStop>.withStop(stop: RouteStop, origin: GeoPoint?, destination: GeoPoint): List<RouteStop> {
    if (origin == null) return this + stop
    val points = listOf(origin) + map { it.point } + destination
    val at = (0..size).minBy { i ->
        ReplayNavigationEngine.haversineMeters(points[i], stop.point) + ReplayNavigationEngine.haversineMeters(stop.point, points[i + 1]) -
            ReplayNavigationEngine.haversineMeters(points[i], points[i + 1])
    }
    return take(at) + stop + drop(at)
}

internal enum class SharedStartStep { START, WAIT_FOR_GPS, PLAN_FROM_HERE }

internal const val NEAR_START_METERS = 200.0

// Without a new fix the phone answers with its last one, which can be from hours ago and far away.
internal fun sharedStartStep(start: GeoPoint, here: LocationFix?, nowEpochMs: Long): SharedStartStep = when {
    here == null || nowEpochMs - here.timestampEpochMs > RiderSafetyPolicy.FIX_MAX_AGE_MS -> SharedStartStep.WAIT_FOR_GPS
    ReplayNavigationEngine.haversineMeters(here.point, start) <= NEAR_START_METERS -> SharedStartStep.START
    else -> SharedStartStep.PLAN_FROM_HERE
}

internal class RoutePreviewPlanner(
    private val scope: CoroutineScope,
    private val routing: RoutingProvider,
    private val entitlement: StateFlow<EntitlementState>,
    private val freshOrigin: suspend () -> GeoPoint?,
) {
    private val current = MutableStateFlow(RoutePlanState())
    val plan = current.asStateFlow()
    private var job: Job? = null
    private var stopLookup: Job? = null

    init {
        scope.launch {
            entitlement.collect { access ->
                val preview = current.value
                if (preview.requestedStyle.allowedFor(preview.profile, access) != preview.requestedStyle) {
                    changeStyle(RideStyle.BALANCED)
                }
            }
        }
    }

    fun changeProfile(profile: RiderProfile) {
        val preview = current.value
        if (preview.isLocating || stopLookup?.isActive == true) {
            current.value = preview.copy(profile = profile)
        } else if (preview.profile == profile) {
            changeStyle(preview.requestedStyle)
        } else {
            planRoute(preview.destination ?: return, preview.label, profile, start = preview.start, stops = preview.stops)
        }
    }

    fun replanIfUnavailable(route: NavigationRoute, clearRecovery: () -> Unit): Boolean {
        if (route.rideStyle.allowedFor(route.riderProfile, entitlement.value) == route.rideStyle) return false
        clearRecovery()
        val start = current.value.takeIf { it.route == route }?.start
        route.geometry.lastOrNull()?.let { planRoute(it, route.destinationLabel, route.riderProfile, start = start, stops = route.stops) }
        return true
    }

    fun changeStyle(style: RideStyle) {
        val preview = current.value
        val point = preview.destination ?: return
        if (style.allowedFor(preview.profile, entitlement.value) != style) return
        // Retapping a failed or fallback request retries it. A matching result would spend another trial request.
        if (style == preview.requestedStyle && (preview.isRouting || preview.route?.rideStyle == style)) return
        if (stopLookup?.isActive == true) {
            current.value = preview.copy(requestedStyle = style)
            return
        }
        planRoute(point, preview.label, preview.profile, style, preview.start, preview.stops)
    }

    fun planFromHere() {
        val preview = current.value
        planRoute(preview.destination ?: return, preview.label, preview.profile, preview.requestedStyle, stops = preview.stops)
    }

    fun chooseStop(choosing: Boolean) {
        val preview = current.value
        if (!choosing || preview.canAddStop) current.value = preview.copy(choosingStop = choosing)
    }

    fun removeStop(index: Int) {
        val preview = current.value
        if (index in preview.stops.indices) replan(preview.copy(stops = preview.stops.filterIndexed { i, _ -> i != index }))
    }

    // Keeps the old route when the place cannot be found, so a failed lookup costs the rider nothing.
    fun addStop(label: String?, locate: suspend () -> GeoPoint?) {
        val before = current.value.copy(choosingStop = false)
        val destination = before.destination ?: return
        if (!before.canAddStop) return
        job?.cancel()
        current.value = before.copy(route = null, isRouting = true, error = null)
        val lookup = scope.launch(start = CoroutineStart.LAZY) {
            val point = locate()
            ensureActive()
            // The rider can switch the vehicle or the route style while the lookup runs.
            val now = current.value
            when {
                point != null -> {
                    val origin = before.start?.point ?: before.route?.geometry?.firstOrNull()
                    replan(now.copy(stops = before.stops.withStop(RouteStop(point, label ?: coordinates(point)), origin, destination)))
                }
                before.route == null || now.profile != before.profile || now.requestedStyle != before.requestedStyle -> replan(now)
                else -> current.value = before
            }
        }
        job = lookup
        stopLookup = lookup
        lookup.start()
    }

    private fun replan(preview: RoutePlanState) {
        planRoute(preview.destination ?: return, preview.label, preview.profile, preview.requestedStyle, preview.start, preview.stops)
    }

    fun planRoute(
        point: GeoPoint,
        label: String?,
        profile: RiderProfile,
        style: RideStyle = RideStyle.BALANCED,
        start: SharedPoint? = null,
        stops: List<RouteStop> = emptyList(),
        // A route in a file usually begins with the place its rider sets off from.
        skipFirstStopIfNear: Boolean = false,
    ) {
        job?.cancel()
        val title = label ?: coordinates(point)
        val requested = style.allowedFor(profile, entitlement.value)
        val preview = RoutePlanState(point, title, profile, requested, isRouting = true, start = start, stops = stops)
        current.value = preview
        job = scope.launch {
            val origin = start?.point ?: freshOrigin()
            // Location and provider adapters can return failures after a new preview has already started.
            ensureActive()
            if (origin == null) {
                current.value = preview.copy(isRouting = false, error = "Current location unavailable. Allow location access and wait for a GPS fix.")
                return@launch
            }
            val isAtFirstStop = skipFirstStopIfNear && stops.isNotEmpty() && ReplayNavigationEngine.haversineMeters(origin, stops.first().point) <= NEAR_START_METERS
            val planned = if (isAtFirstStop) preview.copy(stops = stops.drop(1)) else preview
            val result = routing.computeRoute(origin, point, title, profile, rideStyle = requested, stops = planned.stops)
            ensureActive()
            current.value = result.fold(
                onSuccess = { planned.copy(route = it, isRouting = false) },
                onFailure = {
                    val subscribed = entitlement.value.hasAccess(ProFeature.ONLINE_STADIA_ROUTING)
                    val reason = when {
                        requested.requiresPro && !subscribed -> "Check offline map coverage or try Balanced."
                        planned.stops.size > FREE_ONLINE_STOPS && !subscribed -> "Trips with more than $FREE_ONLINE_STOPS stops need downloaded maps for the whole way."
                        else -> it.message ?: "Try again offline."
                    }
                    planned.copy(isRouting = false, error = "No route found. $reason")
                },
            )
        }
    }

    // Shows the new place at once, so Start can never launch the previous preview while [locate] waits for a signal.
    fun planRoute(label: String, profile: RiderProfile, locate: suspend () -> GeoPoint?) {
        job?.cancel()
        current.value = RoutePlanState(label = label, profile = profile, isRouting = true)
        // An installed place is located without waiting, so planRoute can set its own job before launch returns here. Start only after storing this one.
        val lookup = scope.launch(start = CoroutineStart.LAZY) {
            val point = locate()
            ensureActive()
            if (point == null) current.value = RoutePlanState() else planRoute(point, label, current.value.profile)
        }
        job = lookup
        lookup.start()
    }

    private fun coordinates(point: GeoPoint): String = String.format(Locale.US, "%.4f, %.4f", point.latitude, point.longitude)

    fun clear() {
        job?.cancel()
        current.value = RoutePlanState()
    }
}
