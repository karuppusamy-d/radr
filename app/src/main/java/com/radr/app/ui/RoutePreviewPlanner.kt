package com.radr.app.ui

import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.ProFeature
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.data.navigation.allowedFor
import com.radr.app.data.navigation.requiresPro
import com.radr.app.data.share.SharedPoint
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RiderSafetyPolicy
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
) {
    // An online result was opened and its coordinates are still being looked up.
    val isLocating: Boolean get() = isRouting && destination == null

    val usedFallback: Boolean get() = route != null && route.rideStyle != requestedStyle

    fun canStart(access: EntitlementState): Boolean =
        route != null && requestedStyle.allowedFor(profile, access) == requestedStyle
}

internal enum class SharedStartStep { START, WAIT_FOR_GPS, PLAN_FROM_HERE }

private const val NEAR_START_METERS = 200.0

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
        if (preview.isLocating) {
            current.value = preview.copy(profile = profile)
        } else if (preview.profile == profile) {
            changeStyle(preview.requestedStyle)
        } else {
            planRoute(preview.destination ?: return, preview.label, profile, start = preview.start)
        }
    }

    fun replanIfUnavailable(route: NavigationRoute, clearRecovery: () -> Unit): Boolean {
        if (route.rideStyle.allowedFor(route.riderProfile, entitlement.value) == route.rideStyle) return false
        clearRecovery()
        val start = current.value.takeIf { it.route == route }?.start
        route.geometry.lastOrNull()?.let { planRoute(it, route.destinationLabel, route.riderProfile, start = start) }
        return true
    }

    fun changeStyle(style: RideStyle) {
        val preview = current.value
        val point = preview.destination ?: return
        if (style.allowedFor(preview.profile, entitlement.value) != style) return
        // Retapping a failed or fallback request retries it. A matching result would spend another trial request.
        if (style == preview.requestedStyle && (preview.isRouting || preview.route?.rideStyle == style)) return
        planRoute(point, preview.label, preview.profile, style, preview.start)
    }

    fun planFromHere() {
        val preview = current.value
        planRoute(preview.destination ?: return, preview.label, preview.profile, preview.requestedStyle)
    }

    fun planRoute(
        point: GeoPoint,
        label: String?,
        profile: RiderProfile,
        style: RideStyle = RideStyle.BALANCED,
        start: SharedPoint? = null,
    ) {
        job?.cancel()
        val title = label ?: String.format(Locale.US, "%.4f, %.4f", point.latitude, point.longitude)
        val requested = style.allowedFor(profile, entitlement.value)
        val preview = RoutePlanState(point, title, profile, requested, isRouting = true, start = start)
        current.value = preview
        job = scope.launch {
            val origin = start?.point ?: freshOrigin()
            // Location and provider adapters can return failures after a new preview has already started.
            ensureActive()
            if (origin == null) {
                current.value = preview.copy(isRouting = false, error = "Current location unavailable. Allow location access and wait for a GPS fix.")
                return@launch
            }
            val result = routing.computeRoute(origin, point, title, profile, rideStyle = requested)
            ensureActive()
            current.value = result.fold(
                onSuccess = { preview.copy(route = it, isRouting = false) },
                onFailure = {
                    val localOnly = requested.requiresPro && !entitlement.value.hasAccess(ProFeature.ONLINE_STADIA_ROUTING)
                    val reason = if (localOnly) "Check offline map coverage or try Balanced." else it.message ?: "Try again offline."
                    preview.copy(isRouting = false, error = "No route found. $reason")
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

    fun clear() {
        job?.cancel()
        current.value = RoutePlanState()
    }
}
