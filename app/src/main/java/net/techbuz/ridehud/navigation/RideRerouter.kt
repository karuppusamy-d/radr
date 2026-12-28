package net.techbuz.ridehud.navigation

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.domain.navigation.alreadyOnTrip
import net.techbuz.ridehud.domain.navigation.reroute
import net.techbuz.ridehud.domain.navigation.samePlace
import net.techbuz.ridehud.domain.navigation.withStop
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.i18n.UiText
import net.techbuz.ridehud.ui.addedStopMessage
import net.techbuz.ridehud.core.protocol.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

// Finds a new line when the rider leaves the route or skips a stop. Only live rides need it, because a replay follows its own line.
internal class RideRerouter(
    private val routing: RoutingProvider,
    private val progress: StateFlow<NavigationProgress>,
    private var route: NavigationRoute,
    private val elapsedMs: () -> Long,
    private val hasArrived: () -> Boolean,
    // What to say about being off the route, or null once the rider is back on one.
    private val onNote: (String?) -> Unit,
    // False when the ride this belongs to is already over.
    private val replaceRoute: (NavigationRoute) -> Boolean,
    private val routingContext: CoroutineContext = Dispatchers.Default,
    private val context: Context? = null,
    private val onNoteText: (UiText?) -> Unit = {},
    // Only for the shared route of a group ride.
    private val group: GroupWay? = null,
) {
    // A skipped stop and a missed turn can ask at the same time, and the second must start from the first one's route.
    private val requests = Mutex()
    private var offSince: Long? = null
    private var lastAttempt: Long? = null

    // The phone's own request in a group ride.
    private var search: Job? = null

    private fun localized(): Context? = context?.let(AppLocales::localizedContext)

    private fun emitNote(note: UiText?, fallback: String?) {
        onNoteText(note)
        onNote(note?.let { text -> localized()?.let(text::resolve) } ?: fallback)
    }

    private fun resolveText(text: UiText, fallback: String): String =
        localized()?.let(text::resolve) ?: fallback

    suspend fun follow(): Unit = coroutineScope {
        progress.collect { if (group == null) requests.withLock { if (isDue(it)) reroute(it) } else onGroupProgress(group, it) }
    }

    // A request can take as long as it wants, and the rider can still come back to the shared line without its answer.
    private fun CoroutineScope.onGroupProgress(group: GroupWay, latest: NavigationProgress) {
        val back = if (latest.riderLocation == null || hasArrived()) null else group.backOnLine(latest, route, elapsedMs())
        if (back != null) {
            search?.cancel()
            if (ride(back)) emitNote(null, null)
            return
        }
        val hasNewGoal = latest.riderLocation != null && !hasArrived() && group.hasNewGoal(latest, route) && !isTooEarly()
        if (!(isDue(latest) || hasNewGoal) || requests.isLocked) return
        // At once, so that a skipped stop cannot come in between.
        search = launch(start = CoroutineStart.UNDISPATCHED) { requests.withLock { if (hasNewGoal) findNewGoal(group, latest) else reroute(latest) } }
    }

    private suspend fun findNewGoal(group: GroupWay, latest: NavigationProgress) {
        lastAttempt = elapsedMs()
        val way = group.find(latest.riderLocation ?: return, latest.course()).getOrNull() ?: return
        if (group.isStillWanted(way) && ride(way)) emitNote(null, null)
    }

    private fun isTooEarly(): Boolean = lastAttempt?.let { elapsedMs() - it < REROUTE_COOLDOWN_MS } == true

    // Whether the rider has been off the route long enough for a new one. Says so to them, too.
    private fun isDue(latest: NavigationProgress): Boolean {
        if (latest.state != SessionState.OFF_ROUTE || latest.riderLocation == null || hasArrived()) {
            offSince = null
            emitNote(null, null)
            return false
        }
        val now = elapsedMs()
        val since = offSince ?: now.also {
            offSince = it
            emitNote(UiText.of(R.string.nav_notice_rerouting), REROUTING)
        }
        return now - since >= REROUTE_AFTER_MS && !isTooEarly()
    }

    private suspend fun reroute(latest: NavigationProgress) {
        val here = latest.riderLocation ?: return
        lastAttempt = elapsedMs()
        emitNote(UiText.of(R.string.nav_notice_rerouting), REROUTING)
        (groupWay { it.find(here, latest.course()) } ?: findRoute(here, latest, remainingStops()))
            .onSuccess { if (it.forGroup?.let { way -> group?.isStillWanted(way) } != false && ride(it)) emitNote(null, null) }
            .onFailure {
                val reason = it.message
                val text = if (reason != null) {
                    UiText.of(R.string.nav_notice_no_new_route, reason)
                } else {
                    UiText.of(R.string.nav_notice_no_new_route, UiText.of(R.string.nav_notice_no_route_short))
                }
                emitNote(text, "no new route yet: ${reason ?: "no route"}")
            }
    }

    // Returns why the stop could not be skipped, or null when there is nothing to tell the rider.
    suspend fun skipStop(): String? {
        // The screen names the old stop until the first fix on the new route, and a second tap must not drop the one after it.
        val shown = progress.value.remainingStops.firstOrNull()
        return requests.withLock {
            val stops = remainingStops()
            if (stops.isEmpty() || stops.first() != shown || hasArrived()) return null
            val found = findWithout(stops.first())
                ?: return resolveText(UiText.of(R.string.nav_notice_need_gps_skip_stop), "RideHud needs a GPS fix before it can skip a stop.")
            found.fold(
                onSuccess = {
                    ride(it)
                    null
                },
                onFailure = {
                    val reason = it.message
                    val text = UiText.of(
                        R.string.nav_notice_skip_stop_failed,
                        stops.first().label,
                        reason ?: UiText.of(R.string.nav_notice_no_route_found),
                    )
                    resolveText(text, "Could not skip ${stops.first().label}. ${reason ?: "No route found."}")
                },
            )
        }
    }

    // Null without a position.
    private suspend fun findWithout(stop: RouteStop): Result<Found>? {
        while (true) {
            val latest = progress.value
            val here = latest.riderLocation ?: return null
            // Without a request where the rider is on the shared line, also when they have come back to it during one.
            onLineWithout(stop)?.let { return it }
            val found = groupWay { it.findWithout(stop, latest, here, latest.course()) } ?: return findRoute(here, latest, remainingStops() - stop)
            onLineWithout(stop)?.let { return it }
            // As for an added stop: a way that leads back to what the rider has reached meanwhile is not ridden.
            if (hasArrived() || found.getOrNull()?.forGroup?.let { group?.isStillWanted(it, skipping = stop) } != false) return found
        }
    }

    // Returns what to tell the rider, whether or not the stop could be added.
    suspend fun addStop(stop: RouteStop): String = requests.withLock {
        if (hasArrived()) {
            return resolveText(UiText.of(R.string.nav_notice_already_arrived), "This ride has already arrived.")
        }
        val stops = remainingStops()
        // A second tap can wait here for the first one's route, which already has the stop.
        if ((stops + RouteStop(route.geometry.last(), route.destinationLabel)).any { samePlace(it.point, it.label, stop.point, stop.label) }) {
            return resolveText(UiText.of(R.string.nav_notice_already_on_trip, stop.label), alreadyOnTrip(stop.label))
        }
        if (stops.size >= MAX_STOPS) {
            return resolveText(UiText.plural(R.plurals.nav_notice_max_stops, MAX_STOPS, MAX_STOPS), "A trip can have up to $MAX_STOPS stops.")
        }
        var latest: NavigationProgress
        var longer: List<RouteStop>
        var answer: Result<Found>
        do {
            latest = progress.value
            val here = latest.riderLocation
                ?: return resolveText(UiText.of(R.string.nav_notice_need_gps_add_stop), "RideHud needs a GPS fix before it can add a stop.")
            longer = remainingStops().withStop(stop, here, route.geometry.last())
            answer = groupWay { it.findWith(stop, here, latest.course()) } ?: findRoute(here, latest, longer)
            // A way that leads back to a stop the rider has reached meanwhile is not ridden. From here the next one leads on.
        } while (!hasArrived() && answer.getOrNull()?.forGroup?.let { group?.isStillWanted(it, adding = stop) } == false)
        answer.fold(
            onSuccess = { found ->
                val it = found.route
                // On the way back to the group the regroup stops can be others than before.
                val at = (if (found.forGroup == null) longer else it.stops).indexOf(stop)
                val before = latest.remainingDistanceMeters
                if (ride(found)) {
                    val ctx = localized()
                    if (ctx != null) {
                        addedStopMessage(ctx, at, before, it.totalDistanceMeters, it.riderProfile)
                    } else {
                        @Suppress("DEPRECATION")
                        addedStopMessage(at, before, it.totalDistanceMeters, it.riderProfile)
                    }
                } else if (hasArrived()) {
                    resolveText(UiText.of(R.string.nav_notice_already_arrived), "This ride has already arrived.")
                } else {
                    resolveText(UiText.of(R.string.nav_notice_ride_ended), "The ride has ended.")
                }
            },
            onFailure = {
                val reason = it.message
                val text = UiText.of(
                    R.string.nav_notice_add_stop_failed,
                    stop.label,
                    reason ?: UiText.of(R.string.nav_notice_no_route_found),
                )
                resolveText(text, "Could not add ${stop.label}. ${reason ?: "No route found."}")
            },
        )
    }

    // [forGroup] is set for a way back to the group.
    private class Found(val route: NavigationRoute, val forGroup: GroupWay.Way? = null)

    private suspend fun findRoute(here: GeoPoint, latest: NavigationProgress, stops: List<RouteStop>): Result<Found> =
        withContext(routingContext) { routing.reroute(route, here, latest.course(), stops) }.map { Found(it) }

    // Null outside a group ride, where every new route is an ordinary one.
    private suspend fun groupWay(find: suspend (GroupWay) -> Result<GroupWay.Way>): Result<Found>? =
        group?.takeIf { it.isActive }?.let { way -> find(way).map { Found(it.route, it) } }

    private fun onLineWithout(stop: RouteStop): Result<Found>? = group?.onLineWithout(stop, progress.value, route, elapsedMs())?.let { Result.success(Found(it.route, it)) }

    private fun ride(way: GroupWay.Way): Boolean = ride(Found(way.route, way))

    private fun ride(found: Found): Boolean {
        // The rider can have arrived while the phone was looking, and a new route would start the ride again.
        if (hasArrived() || !replaceRoute(found.route)) return false
        route = found.route
        offSince = null
        found.forGroup?.let { group?.accept(it) }
        return true
    }

    // Until the first fix on a new route, the progress still counts the old one's stops.
    private fun remainingStops(): List<RouteStop> = progress.value.let { if (it.routeId == route.routeId) it.remainingStops else route.stops }

    // Below walking pace the course is GPS noise, so the router may then start either way.
    private fun NavigationProgress.course(): Double? = headingDegrees?.takeIf { speedKmh >= HEADING_MIN_SPEED_KMH }

    companion object {
        const val REROUTE_AFTER_MS = 4_000L
        const val REROUTE_COOLDOWN_MS = 12_000L
        const val HEADING_MIN_SPEED_KMH = 8
        const val REROUTING = "rerouting"
    }
}
