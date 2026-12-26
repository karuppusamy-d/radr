package com.radr.app.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.MAX_STOPS
import com.radr.app.domain.navigation.NavigationProgress
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.app.domain.navigation.alreadyOnTrip
import com.radr.app.domain.navigation.reroute
import com.radr.app.domain.navigation.samePlace
import com.radr.app.domain.navigation.withStop
import com.radr.app.ui.addedStopMessage
import com.radr.core.protocol.SessionState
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
) {
    // A skipped stop and a missed turn can ask at the same time, and the second must start from the first one's route.
    private val requests = Mutex()
    private var offSince: Long? = null
    private var lastAttempt: Long? = null

    suspend fun follow() {
        progress.collect { requests.withLock { onProgress(it) } }
    }

    private suspend fun onProgress(latest: NavigationProgress) {
        val here = latest.riderLocation
        if (latest.state != SessionState.OFF_ROUTE || here == null || hasArrived()) {
            offSince = null
            onNote(null)
            return
        }
        val now = elapsedMs()
        val since = offSince ?: now.also {
            offSince = it
            onNote(REROUTING)
        }
        if (now - since < REROUTE_AFTER_MS || lastAttempt?.let { now - it < REROUTE_COOLDOWN_MS } == true) return
        lastAttempt = now
        onNote(REROUTING)
        findRoute(here, latest, remainingStops())
            .onSuccess { if (ride(it)) onNote(null) }
            .onFailure { onNote("no new route yet: ${it.message ?: "no route"}") }
    }

    // Returns why the stop could not be skipped, or null when there is nothing to tell the rider.
    suspend fun skipStop(): String? {
        // The screen names the old stop until the first fix on the new route, and a second tap must not drop the one after it.
        val shown = progress.value.remainingStops.firstOrNull()
        return requests.withLock {
            val stops = remainingStops()
            if (stops.isEmpty() || stops.first() != shown || hasArrived()) return null
            val latest = progress.value
            val here: GeoPoint = latest.riderLocation ?: return "Radr needs a GPS fix before it can skip a stop."
            findRoute(here, latest, stops.drop(1)).fold(
                onSuccess = {
                    ride(it)
                    null
                },
                onFailure = { "Could not skip ${stops.first().label}. ${it.message ?: "No route found."}" },
            )
        }
    }

    // Returns what to tell the rider, whether or not the stop could be added.
    suspend fun addStop(stop: RouteStop): String = requests.withLock {
        if (hasArrived()) return "This ride has already arrived."
        val stops = remainingStops()
        // A second tap can wait here for the first one's route, which already has the stop.
        if ((stops + RouteStop(route.geometry.last(), route.destinationLabel)).any { samePlace(it.point, it.label, stop.point, stop.label) }) return alreadyOnTrip(stop.label)
        if (stops.size >= MAX_STOPS) return "A trip can have up to $MAX_STOPS stops."
        val latest = progress.value
        val here = latest.riderLocation ?: return "Radr needs a GPS fix before it can add a stop."
        val longer = stops.withStop(stop, here, route.geometry.last())
        findRoute(here, latest, longer).fold(
            onSuccess = {
                val before = latest.remainingDistanceMeters
                if (ride(it)) addedStopMessage(longer.indexOf(stop), before, it.totalDistanceMeters, it.riderProfile) else "The ride has ended."
            },
            onFailure = { "Could not add ${stop.label}. ${it.message ?: "No route found."}" },
        )
    }

    private suspend fun findRoute(here: GeoPoint, latest: NavigationProgress, stops: List<RouteStop>) =
        withContext(routingContext) { routing.reroute(route, here, latest.course(), stops) }

    private fun ride(fresh: NavigationRoute): Boolean {
        if (!replaceRoute(fresh)) return false
        route = fresh
        offSince = null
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
