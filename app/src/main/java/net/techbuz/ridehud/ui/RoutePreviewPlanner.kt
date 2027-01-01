package net.techbuz.ridehud.ui

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.navigation.FREE_ONLINE_STOPS
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.allowedFor
import net.techbuz.ridehud.data.navigation.requiresPro
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.trips.TemplateRequest
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.domain.navigation.samePlace
import net.techbuz.ridehud.domain.navigation.stopLetter
import net.techbuz.ridehud.domain.navigation.withStop
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.i18n.UiText
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    val errorText: UiText? = null,
    // Null plans from the rider's own position; a shared trip can start somewhere else.
    val start: SharedPoint? = null,
    val stops: List<RouteStop> = emptyList(),
    val avoid: RouteAvoid = RouteAvoid(),
    // Where the last route was planned from, which is the rider's own position while [start] is null.
    val origin: GeoPoint? = null,
    // The new stop is not in the list yet, so any other change to the trip would drop it.
    val isAddingStop: Boolean = false,
    // Places of this trip that are only where the rider was. Reversing makes one the destination, and doing it twice the [start].
    val ownPositions: Set<GeoPoint> = emptySet(),
) {
    val isFull: Boolean get() = stops.size >= MAX_STOPS
    val canAddStop: Boolean get() = destination != null && !isFull && !isAddingStop

    // Without a known start there is nothing to make the new destination.
    val canReverse: Boolean get() = destination != null && (start?.point ?: origin) != null && !isRouting && !isAddingStop

    // An online result was opened and its coordinates are still being looked up.
    val isLocating: Boolean get() = isRouting && destination == null

    val usedFallback: Boolean get() = route != null && route.rideStyle != requestedStyle

    fun canStart(access: EntitlementState): Boolean =
        route != null && requestedStyle.allowedFor(profile, access) == requestedStyle
}

// Null without a destination.
internal fun RoutePlanState.toSharedTrip(): SharedTrip? = destination?.let { end ->
    SharedTrip(
        destination = RouteStop(end, label.orEmpty()),
        start = start?.let { RouteStop(it.point, it.title()) },
        stops = stops,
        profile = profile,
        style = requestedStyle,
        avoid = avoid,
        ownPositions = ownPositions,
    )
}

internal fun addedStopMessage(context: Context, index: Int, beforeMeters: Int?, afterMeters: Int, profile: RiderProfile): String {
    val localized = AppLocales.localizedContext(context)
    val letter = stopLetter(index)
    val extra = if (beforeMeters == null) null else RideHudFormat.previewMinutes(afterMeters, profile) - RideHudFormat.previewMinutes(beforeMeters, profile)
    return when {
        extra == null -> localized.getString(R.string.nav_added_stop, letter)
        extra > 0 -> localized.getString(R.string.nav_added_stop_extra_min, letter, RideHudFormat.formatInt(extra, AppLocales.effectiveLocale(localized)))
        else -> localized.getString(R.string.nav_added_stop_no_extra_time, letter)
    }
}

@Deprecated("Use Context overload for localized messages")
internal fun addedStopMessage(index: Int, beforeMeters: Int?, afterMeters: Int, profile: RiderProfile): String {
    val extra = if (beforeMeters == null) null else RideHudFormat.previewMinutes(afterMeters, profile) - RideHudFormat.previewMinutes(beforeMeters, profile)
    return "Added as stop ${stopLetter(index)}" + when {
        extra == null -> ""
        extra > 0 -> ", +$extra min"
        else -> ", no extra time"
    }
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
    private val preferredAvoid: () -> RouteAvoid = { RouteAvoid() },
    private val context: Context? = null,
    private val freshOrigin: suspend () -> GeoPoint?,
) {
    private val current = MutableStateFlow(RoutePlanState())
    val plan = current.asStateFlow()
    private var job: Job? = null
    private var stopLookup: Job? = null

    // The plan before the last stop change. Putting it back needs no new request.
    private var undoPlan: RoutePlanState? = null

    // Kept after [clear] too, because the same place can come back as the destination of the next trip.
    private var ownPositions = emptySet<GeoPoint>()
    private val changes = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private val changesText = MutableSharedFlow<UiText>(extraBufferCapacity = 4)

    // What the last stop change did. [undo] reverses it.
    val tripChanges: SharedFlow<String> = changes.asSharedFlow()
    val tripChangesText: SharedFlow<UiText> = changesText.asSharedFlow()

    private fun localized(): Context? = context?.let(AppLocales::localizedContext)

    private fun resolveText(text: UiText, fallback: String): String =
        localized()?.let(text::resolve) ?: fallback

    private fun emitChange(text: UiText, fallback: String) {
        changesText.tryEmit(text)
        changes.tryEmit(resolveText(text, fallback))
    }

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
            planRoute(preview.destination ?: return, preview.label, profile, start = preview.start, stops = preview.stops, avoid = preview.avoid)
        }
    }

    fun replanIfUnavailable(route: NavigationRoute, clearRecovery: () -> Unit): Boolean {
        if (route.rideStyle.allowedFor(route.riderProfile, entitlement.value) == route.rideStyle) return false
        clearRecovery()
        val preview = current.value.takeIf { it.route == route }
        route.geometry.lastOrNull()?.let { end ->
            // A route from before a restart does not say whether it ends where the rider was, so it counts as if it does.
            val unknown = if (preview == null) setOf(end) else emptySet()
            planRoute(preview?.destination ?: end, route.destinationLabel, route.riderProfile, start = preview?.start, stops = route.stops, avoid = route.avoid, ownPositions = unknown)
        }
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
        planRoute(point, preview.label, preview.profile, style, preview.start, preview.stops, preview.avoid)
    }

    fun planFromHere() {
        val preview = current.value
        if (preview.isAddingStop) return
        planRoute(preview.destination ?: return, preview.label, preview.profile, preview.requestedStyle, stops = preview.stops, avoid = preview.avoid)
    }

    fun changeAvoid(avoid: RouteAvoid) {
        val preview = current.value
        if (preview.avoid == avoid) return
        if (preview.isLocating || stopLookup?.isActive == true) current.value = preview.copy(avoid = avoid) else replan(preview.copy(avoid = avoid))
    }

    fun removeStop(index: Int) {
        val preview = current.value
        if (preview.isAddingStop) return
        val removed = preview.stops.getOrNull(index) ?: return
        change(preview, preview.copy(stops = preview.stops - removed)) {
            UiText.of(R.string.route_plan_removed_stop, removed.label) to "Removed ${removed.label}"
        }
    }

    // Takes the whole new order at once, so moving several stops costs one request. The last place is the destination.
    fun editTrip(places: List<RouteStop>) {
        val preview = current.value
        val end = places.lastOrNull() ?: return
        val stops = places.dropLast(1)
        val destination = preview.destination ?: return
        if (stops == preview.stops && end.point == destination) return
        change(preview, preview.copy(destination = end.point, label = end.label, stops = stops)) {
            UiText.of(R.string.route_plan_updated) to "Route updated"
        }
    }

    // Keeps the other stops, because only the end of the trip changes.
    fun goInstead(point: GeoPoint, label: String?) {
        val preview = current.value
        if (preview.destination == null || preview.isAddingStop) return
        val stops = preview.stops.filterNot { samePlace(it.point, it.label, point, label) }
        change(preview, preview.copy(destination = point, label = label ?: coordinates(point), stops = stops)) {
            UiText.of(R.string.route_plan_going_to, it.destinationLabel) to "Going to ${it.destinationLabel}"
        }
    }

    // Plans a new route the other way, because one-way roads make the old line useless backwards.
    fun reverse(startLabel: String, onReversed: () -> Unit = {}) {
        val preview = current.value
        val end = preview.destination ?: return
        val from = preview.start ?: preview.origin?.let { SharedPoint(it, startLabel) } ?: return
        if (!preview.canReverse) return
        val next = preview.copy(destination = from.point, label = from.label, start = SharedPoint(end, preview.label), stops = preview.stops.reversed())
        change(preview, next) {
            onReversed()
            UiText.of(R.string.trip_reversed) to "Trip reversed. This is a newly planned route."
        }
    }

    val canUndo: Boolean get() = undoPlan != null

    fun undo() {
        if (current.value.isAddingStop) return
        val before = undoPlan ?: return
        job?.cancel()
        undoPlan = null
        current.value = before
    }

    private fun change(before: RoutePlanState, next: RoutePlanState, done: (NavigationRoute) -> Pair<UiText, String>) {
        replan(next) { result ->
            val (text, fallback) = result.fold(done) {
                UiText.of(R.string.route_plan_change_no_route) to "No route found for that change"
            }
            emitChange(text, fallback)
        }
        undoPlan = before.takeIf { it.route != null }
    }

    // Keeps the old route when the place cannot be found, so a failed lookup costs the rider nothing.
    fun addStop(label: String?, locate: suspend () -> GeoPoint?) {
        val before = current.value
        val destination = before.destination ?: return
        if (!before.canAddStop) return
        job?.cancel()
        current.value = before.copy(route = null, isRouting = true, error = null, errorText = null, isAddingStop = true)
        val lookup = scope.launch(start = CoroutineStart.LAZY) {
            val point = locate()
            ensureActive()
            // The rider can switch the vehicle, the route style or what to avoid while the lookup runs.
            val now = current.value
            when {
                point != null -> {
                    val origin = before.start?.point ?: before.route?.geometry?.firstOrNull()
                    val stop = RouteStop(point, label ?: coordinates(point))
                    val stops = before.stops.withStop(stop, origin, destination)
                    val beforeMeters = before.route?.totalDistanceMeters?.takeIf { now.profile == before.profile }
                    change(before, now.copy(stops = stops)) {
                        val index = stops.indexOf(stop)
                        @Suppress("DEPRECATION")
                        val fallback = addedStopMessage(index, beforeMeters, it.totalDistanceMeters, now.profile)
                        val extra = if (beforeMeters == null) null else RideHudFormat.previewMinutes(it.totalDistanceMeters, now.profile) - RideHudFormat.previewMinutes(beforeMeters, now.profile)
                        val letter = stopLetter(index)
                        val uiText = when {
                            extra == null -> UiText.of(R.string.nav_added_stop, letter)
                            extra > 0 -> UiText.of(R.string.nav_added_stop_extra_min, letter, extra.toString())
                            else -> UiText.of(R.string.nav_added_stop_no_extra_time, letter)
                        }
                        val resolved = localized()?.let { ctx -> addedStopMessage(ctx, index, beforeMeters, it.totalDistanceMeters, now.profile) } ?: fallback
                        uiText to resolved
                    }
                }
                before.route == null || now.profile != before.profile || now.requestedStyle != before.requestedStyle || now.avoid != before.avoid -> replan(now)
                else -> current.value = before
            }
        }
        job = lookup
        stopLookup = lookup
        lookup.start()
    }

    private fun replan(preview: RoutePlanState, onResult: (Result<NavigationRoute>) -> Unit = {}) {
        val destination = preview.destination ?: return
        planRoute(destination, preview.label, preview.profile, preview.requestedStyle, preview.start, preview.stops, preview.avoid, onResult)
    }

    // The only way to plan a template, so that the places it marks as positions cannot be left out.
    fun planTemplate(trip: TemplateRequest) =
        planRoute(trip.destination.point, trip.destination.label, trip.profile, trip.style, trip.start, trip.stops, trip.avoid, ownPositions = trip.ownPositions)

    fun planRoute(
        point: GeoPoint,
        label: String?,
        profile: RiderProfile,
        style: RideStyle = RideStyle.BALANCED,
        start: SharedPoint? = null,
        stops: List<RouteStop> = emptyList(),
        avoid: RouteAvoid = preferredAvoid(),
        onResult: (Result<NavigationRoute>) -> Unit = {},
        // A route in a file usually begins with the place its rider sets off from.
        skipFirstStopIfNear: Boolean = false,
        // For a trip from outside the planner that has some.
        ownPositions: Set<GeoPoint> = emptySet(),
    ) {
        job?.cancel()
        undoPlan = null
        this.ownPositions += ownPositions
        val title = label ?: coordinates(point)
        val requested = style.allowedFor(profile, entitlement.value)
        val preview = RoutePlanState(point, title, profile, requested, isRouting = true, start = start, stops = stops, avoid = avoid, ownPositions = this.ownPositions)
        current.value = preview
        job = scope.launch {
            val origin = start?.point ?: freshOrigin()
            // Location and provider adapters can return failures after a new preview has already started.
            ensureActive()
            if (origin == null) {
                val errText = UiText.of(R.string.route_plan_location_unavailable)
                val fallback = "Current location unavailable. Allow location access and wait for a GPS fix."
                current.value = preview.copy(isRouting = false, error = resolveText(errText, fallback), errorText = errText)
                onResult(
                    Result.failure(
                        IllegalStateException(resolveText(UiText.of(R.string.route_plan_location_unavailable_short), "Current location unavailable")),
                    ),
                )
                return@launch
            }
            if (start == null) this@RoutePreviewPlanner.ownPositions += origin
            val isAtFirstStop = skipFirstStopIfNear && stops.isNotEmpty() && ReplayNavigationEngine.haversineMeters(origin, stops.first().point) <= NEAR_START_METERS
            val planned = (if (isAtFirstStop) preview.copy(stops = stops.drop(1)) else preview).copy(origin = origin, ownPositions = this@RoutePreviewPlanner.ownPositions)
            val result = routing.computeRoute(origin, point, title, profile, rideStyle = requested, stops = planned.stops, avoid = avoid)
            ensureActive()
            current.value = result.fold(
                onSuccess = { planned.copy(route = it, isRouting = false) },
                onFailure = {
                    val subscribed = entitlement.value.hasAccess(ProFeature.ONLINE_STADIA_ROUTING)
                    val (reasonText, reasonFallback) = when {
                        requested.requiresPro && !subscribed ->
                            UiText.of(R.string.route_plan_retry_balanced) to "Check offline map coverage or try Balanced."
                        planned.stops.size > FREE_ONLINE_STOPS && !subscribed ->
                            UiText.plural(R.plurals.route_plan_stops_need_offline_maps, FREE_ONLINE_STOPS, FREE_ONLINE_STOPS) to
                                "Trips with more than $FREE_ONLINE_STOPS stops need downloaded maps for the whole way."
                        else -> {
                            val msg = it.message
                            if (msg != null) UiText.literal(msg) to msg
                            else UiText.of(R.string.route_plan_try_again_offline) to "Try again offline."
                        }
                    }
                    val fullText = UiText.of(R.string.route_plan_no_route_reason, reasonText)
                    planned.copy(isRouting = false, error = resolveText(fullText, "No route found. $reasonFallback"), errorText = fullText)
                },
            )
            onResult(result)
        }
    }

    // Shows the new place at once, so Start can never launch the previous preview while [locate] waits for a signal.
    fun planRoute(label: String, profile: RiderProfile, onResult: (Result<NavigationRoute>) -> Unit = {}, locate: suspend () -> GeoPoint?) {
        job?.cancel()
        undoPlan = null
        current.value = RoutePlanState(label = label, profile = profile, isRouting = true, avoid = preferredAvoid())
        // An installed place is located without waiting, so planRoute can set its own job before launch returns here. Start only after storing this one.
        val lookup = scope.launch(start = CoroutineStart.LAZY) {
            val point = locate()
            ensureActive()
            if (point == null) current.value = RoutePlanState() else planRoute(point, label, current.value.profile, avoid = current.value.avoid, onResult = onResult)
        }
        job = lookup
        lookup.start()
    }

    private fun coordinates(point: GeoPoint): String = String.format(Locale.US, "%.4f, %.4f", point.latitude, point.longitude)

    fun clear() {
        job?.cancel()
        undoPlan = null
        current.value = RoutePlanState()
    }
}
