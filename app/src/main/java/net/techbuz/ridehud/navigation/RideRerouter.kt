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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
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

    private fun localized(): Context? = context?.let(AppLocales::localizedContext)

    private fun emitNote(note: UiText?, fallback: String?) {
        onNoteText(note)
        onNote(note?.let { text -> localized()?.let(text::resolve) } ?: fallback)
    }

    private fun resolveText(text: UiText, fallback: String): String =
        localized()?.let(text::resolve) ?: fallback

    suspend fun follow() {
        progress.collect { requests.withLock { onProgress(it) } }
    }

    private suspend fun onProgress(latest: NavigationProgress) {
        val here = latest.riderLocation
        val now = elapsedMs()
        if (group != null && here != null && !hasArrived()) {
            val back = group.backOnLine(latest, route, now)
            if (back != null) {
                if (ride(back)) emitNote(null, null)
                return
            }
            if (group.hasNewGoal(latest, route) && lastAttempt?.let { now - it < REROUTE_COOLDOWN_MS } != true) {
                lastAttempt = now
                if (withContext(routingContext) { group.find(here, latest.course()) }.getOrNull()?.let(::ride) == true) {
                    emitNote(null, null)
                    return
                }
            }
        }
        if (latest.state != SessionState.OFF_ROUTE || here == null || hasArrived()) {
            offSince = null
            emitNote(null, null)
            return
        }
        val since = offSince ?: now.also {
            offSince = it
            emitNote(UiText.of(R.string.nav_notice_rerouting), REROUTING)
        }
        if (now - since < REROUTE_AFTER_MS || lastAttempt?.let { now - it < REROUTE_COOLDOWN_MS } == true) return
        lastAttempt = now
        emitNote(UiText.of(R.string.nav_notice_rerouting), REROUTING)
        (groupWay { it.find(here, latest.course()) } ?: findRoute(here, latest, remainingStops()))
            .onSuccess { if (ride(it)) emitNote(null, null) }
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
            val latest = progress.value
            val here: GeoPoint = latest.riderLocation
                ?: return resolveText(UiText.of(R.string.nav_notice_need_gps_skip_stop), "RideHud needs a GPS fix before it can skip a stop.")
            (groupWay { it.findWithout(stops.first(), latest, route, here, latest.course(), elapsedMs()) } ?: findRoute(here, latest, stops.drop(1))).fold(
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
        val latest = progress.value
        val here = latest.riderLocation
            ?: return resolveText(UiText.of(R.string.nav_notice_need_gps_add_stop), "RideHud needs a GPS fix before it can add a stop.")
        val longer = stops.withStop(stop, here, route.geometry.last())
        (groupWay { it.findWith(stop, here, latest.course()) } ?: findRoute(here, latest, longer)).fold(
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
        group?.takeIf { it.isActive }?.let { way -> withContext(routingContext) { find(way) }.map { Found(it.route, it) } }

    private fun ride(way: GroupWay.Way): Boolean = ride(Found(way.route, way))

    private fun ride(found: Found): Boolean {
        if (!replaceRoute(found.route)) return false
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
