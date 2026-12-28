package net.techbuz.ridehud.navigation

import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.group.alongCm
import net.techbuz.ridehud.data.group.regroupStopsNear
import net.techbuz.ridehud.data.navigation.PersistedStop
import net.techbuz.ridehud.data.navigation.SavedGroupWay
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.haversineMeters
import net.techbuz.ridehud.domain.group.GroupProgress
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.domain.navigation.joinLegs
import net.techbuz.ridehud.domain.navigation.withStop
import kotlin.math.abs
import kotlin.math.roundToInt

// What directions need to know of the group ride. [stops] are the regroup stops where this rider still has to go, the active one first.
class GroupPlan internal constructor(internal val shared: SharedRoute, internal val isRiding: Boolean, internal val stops: List<RegroupStop>)

// The way back to the group for a rider who has left the shared line, as docs/group-rides-regroup.md describes it. [RideRerouter] asks and rides it, one call after the other.
internal class GroupWay(
    private val routing: RoutingProvider,
    // Null when the rider is not in that ride any more, or it is still being read. Then a new route is an ordinary one.
    private val plan: () -> GroupPlan?,
    route: NavigationRoute,
    private var saved: SavedGroupWay,
    private val save: (SavedGroupWay) -> Unit,
) {
    // A route that was found but is not ridden yet. [accept] makes it count.
    class Way(val route: NavigationRoute, val goalCm: Int?, val passed: Set<Int>, val added: List<RouteStop>)

    // A place on the shared line where this rider has to go. The middle of a round trip has no stop.
    private class Goal(val alongMeters: Double, val stop: RouteStop?) {
        val cm = (alongMeters * 100).roundToInt()
    }

    private var added = saved.added.map { it.toRouteStop() }.filter { it in route.stops }
    private var passed = saved.passed
    private var goalCm = saved.goalCm
    private var hasReachedGoal = false
    private var progress: GroupProgress? = null
    private var backSinceMs: Long? = null

    val isActive: Boolean get() = plan() != null

    // Call with every progress. The shared route from where the rider is, once they have been back on it for 10 seconds.
    fun backOnLine(latest: NavigationProgress, route: NavigationRoute, nowMs: Long): Way? {
        val plan = plan() ?: return null
        val here = latest.riderLocation
        if (here == null || latest.state !in RIDING) return null
        val isAway = !route.isOn(plan.shared)
        if (latest.routeId == route.routeId) {
            added = added.filter { it in latest.remainingStops }
            if (isAway && !hasReachedGoal) noteGoal(plan, latest, route)
        }
        // The road back can be the same one, and must not take the rider past the place where everyone waits.
        val goal = if (isAway || latest.isOffRoute) goals(plan).firstOrNull { it.stop != null }?.takeUnless { hasReachedGoal && it.cm == goalCm } else null
        val match = progressOn(plan).locate(here, goal?.let { it.alongMeters + PASSED_METERS } ?: Double.MAX_VALUE)
        store(plan)
        if (match == null || !match.isForward || match.offMeters > BACK_ON_LINE_METERS) {
            backSinceMs = null
            return null
        }
        val since = backSinceMs ?: nowMs.also { backSinceMs = it }
        if (added.isNotEmpty() || !(isAway || latest.isOffRoute) || nowMs - since < BACK_AFTER_MS) return null
        return Way(plan.shared.from(match.alongMeters, passed), null, passed, added)
    }

    // The leader has set, cleared or finished a stop while this rider was on the way back to one.
    fun hasNewGoal(route: NavigationRoute): Boolean {
        val plan = plan() ?: return false
        // Behind the goal the way back is the shared line itself, and there a new stop changes nothing.
        if (route.isOn(plan.shared) || hasReachedGoal || goalCm?.let { it != START_CM && isPast(it / 100.0) } == true) return false
        return goals(plan).firstOrNull()?.cm != goalCm
    }

    // First to where the group waits and then on along the shared line. Only up to there it needs a new route.
    suspend fun find(here: GeoPoint, course: Double?, added: List<RouteStop> = this.added, passed: Set<Int> = this.passed): Result<Way> {
        val plan = plan() ?: return Result.failure(IllegalStateException())
        val shared = plan.shared
        val destination = RouteStop(shared.route.geometry.last(), shared.route.destinationLabel)
        val goals = goals(plan, passed)
        val places = goals.associateBy { it.stop ?: RouteStop(shared.line.pointAt(it.alongMeters), "") }
        val order = added.fold(places.keys.toList()) { stops, stop -> stops.withStop(stop, here, destination.point) }
        val behindAdded = order.indexOfLast { it in added } + 1
        val before = order.take(behindAdded).filter { it in added || places[it]?.stop != null }
        val target = order.getOrNull(behindAdded)
        val join = target?.let(places::get)
        return routing.computeRoute(here, (target ?: destination).point, (target ?: destination).label, shared.route.riderProfile, course, stops = before).map { leg ->
            val held = before.indexOfFirst { places[it]?.stop != null }.takeIf { it >= 0 }
            Way(if (join == null) leg.copy(holdsAtStop = held) else leg.joinedTo(shared, join, before, passed), goals.firstOrNull()?.cm, passed, added)
        }
    }

    // For a rider who does not want to go to [stop]. On the line no new route is needed, only the arrival there goes.
    suspend fun findWithout(stop: RouteStop, latest: NavigationProgress, route: NavigationRoute, here: GeoPoint, course: Double?): Result<Way> {
        val plan = plan() ?: return Result.failure(IllegalStateException())
        val stillAdded = added - stop
        val nowPassed = if (stop in added) passed else passed + listOfNotNull(cmOf(stop, plan))
        val left = latest.remainingDistanceMeters
        val along = when {
            stillAdded.isNotEmpty() -> null
            route.isOn(plan.shared) && !latest.isOffRoute && left != null -> plan.shared.line.lengthMeters - left
            backSinceMs != null -> progress?.alongMeters
            else -> null
        } ?: return find(here, course, stillAdded, nowPassed)
        return Result.success(Way(plan.shared.from(along, nowPassed), null, nowPassed, stillAdded))
    }

    suspend fun findWith(stop: RouteStop, here: GeoPoint, course: Double?): Result<Way> = find(here, course, added + stop)

    fun accept(way: Way) {
        goalCm = way.goalCm
        passed = way.passed
        added = way.added
        hasReachedGoal = false
        plan()?.let(::store)
    }

    private fun progressOn(plan: GroupPlan) = progress ?: GroupProgress(plan.shared.line, saved.alongMeters).also { progress = it }

    private fun isPast(alongMeters: Double): Boolean = (progress?.alongMeters ?: saved.alongMeters)?.let { it >= alongMeters - PASSED_METERS } ?: false

    // Whoever has been to a stop is not led there again. Before the start the group still waits at the meeting point.
    private fun noteGoal(plan: GroupPlan, latest: NavigationProgress, route: NavigationRoute) {
        val cm = goalCm ?: return
        val stop = if (cm == START_CM) plan.shared.meetingPoint else plan.allStops.firstOrNull { it.alongCm == cm }?.place
        if (stop == null || stop !in route.stops || stop in latest.remainingStops) return
        hasReachedGoal = true
        if (cm != START_CM) passed = passed + cm
    }

    // Where this rider has to go before the destination, in the order of the ride.
    private fun goals(plan: GroupPlan, passed: Set<Int> = this.passed): List<Goal> {
        val shared = plan.shared
        if (!plan.isRiding && START_CM !in passed) {
            return listOf(Goal(0.0, shared.meetingPoint)) + shared.regroupStops.filter { it.alongCm !in passed }.map { Goal(it.alongMeters, it.place) }
        }
        val stops = (if (plan.isRiding) plan.stops else shared.regroupStops).filter { it.alongCm !in passed && !isPast(it.alongMeters) }
        // The destination of a round trip is near the start, so without a stop on the way the rider would be sent home.
        val middle = shared.line.lengthMeters / 2
        if (stops.isEmpty() && shared.isRoundTrip && !isPast(middle)) return listOf(Goal(middle, null))
        return stops.map { Goal(it.alongMeters, it.place) }
    }

    private val GroupPlan.allStops get() = stops + shared.regroupStops

    private fun cmOf(stop: RouteStop, plan: GroupPlan): Int? =
        if (stop == plan.shared.meetingPoint && goalCm == START_CM) START_CM else plan.allStops.firstOrNull { it.place == stop && it.alongCm !in passed }?.alongCm

    private fun NavigationRoute.joinedTo(shared: SharedRoute, join: Goal, before: List<RouteStop>, passed: Set<Int>): NavigationRoute {
        val rest = shared.from(join.alongMeters, passed + join.cm)
        val whole = joinLegs(listOf(this, rest), listOf(join.stop ?: RouteStop(rest.geometry.first(), "")))
        val silent = if (join.stop == null) maneuvers.indexOfLast { it.maneuverType == ManeuverType.ARRIVE } else -1
        return whole.copy(
            routeId = routeId + backTo(shared),
            maneuvers = whole.maneuvers.filterIndexed { i, _ -> i != silent },
            stops = before + listOfNotNull(join.stop) + rest.stops,
            holdsAtStop = join.stop?.let { before.size },
            noArrivalBeforeMeters = shared.route.noArrivalBeforeMeters?.let { totalDistanceMeters + (rest.noArrivalBeforeMeters ?: 0) },
        )
    }

    // Not with every fix: a restarted app finds the place again from some hundred metres away.
    private fun store(plan: GroupPlan) {
        val along = progress?.alongMeters ?: saved.alongMeters
        val now = SavedGroupWay(plan.shared.route.routeId, along, goalCm, passed, added.map(PersistedStop::from))
        val hasMoved = along != null && saved.alongMeters.let { it == null || abs(along - it) >= SAVE_EVERY_METERS }
        if (!hasMoved && now.copy(alongMeters = saved.alongMeters) == saved) return
        saved = now
        save(now)
    }

    companion object {
        const val BACK_AFTER_MS = 10_000L

        // Nearer than what counts as leaving it, so that a road beside the line does not swap the directions back and forth.
        private const val BACK_ON_LINE_METERS = 30.0

        // Whoever parks a little before the stop has been there.
        private const val PASSED_METERS = 50.0
        private const val SAVE_EVERY_METERS = 500.0
        private const val START_CM = 0

        // The states with a position that can be trusted.
        private val RIDING = setOf(SessionState.NAVIGATING, SessionState.OFF_ROUTE)
    }
}

private const val ROUND_TRIP_METERS = 1_000.0

private val SharedRoute.isRoundTrip get() = haversineMeters(route.geometry.first(), route.geometry.last()) <= ROUND_TRIP_METERS

// The parts that [from] cuts have their own ids, or the engine's progress on the old one would count for the new one.
internal fun NavigationRoute.isOn(shared: SharedRoute): Boolean = routeId == shared.route.routeId || routeId.startsWith("${shared.route.routeId}+")

// Where a rider is on the shared line, as far as the phone can tell. [joins] are the stops on a way back to it, which ends like the shared route.
internal data class LinePlace(private val alongMeters: Double, private val isOnLine: Boolean, private val joins: Set<Int> = emptySet()) {
    // Null on a way back, where it would be a distance to the end and not a place.
    val onLineMeters: Double? get() = alongMeters.takeIf { isOnLine }

    // Below 0 behind the rider.
    fun metersTo(stop: RegroupStop): Int? = if (isOnLine || stop.alongCm in joins) (stop.alongMeters - alongMeters).roundToInt() else null
}

// From the directions. [route] has only the stops that are still ahead.
internal fun SharedRoute.placeOf(route: NavigationRoute, leftMeters: Int?, stops: List<RegroupStop>): LinePlace? {
    val along = line.lengthMeters - (leftMeters ?: return null)
    return when {
        route.isOn(this) -> LinePlace(along, isOnLine = true)
        route.routeId.endsWith(backTo(this)) -> LinePlace(along, isOnLine = false, joins = stops.filter { it.place in route.stops }.mapTo(HashSet()) { it.alongCm })
        else -> null
    }
}

// Without directions. Null also where the line passes twice, because one position does not tell which time it is.
internal fun SharedRoute.placeOf(position: GeoPoint): LinePlace? = regroupStopsNear(position, null).singleOrNull()?.let { LinePlace(it.alongMeters, isOnLine = true) }

private fun backTo(shared: SharedRoute) = "@${shared.route.routeId}"

// The shared route without what is behind the rider, so that the tracker cannot match an earlier leg, and without arrivals at stops that are [passed].
internal fun SharedRoute.from(alongMeters: Double, passed: Set<Int> = emptySet()): NavigationRoute {
    val cut = alongMeters.coerceIn(0.0, (line.lengthMeters - 1).coerceAtLeast(0.0))
    val stops = regroupStops.iterator()
    val left = mutableListOf<RouteStop>()
    val turns = route.maneuvers.filterIndexed { i, turn ->
        val stop = if (turn.maneuverType == ManeuverType.ARRIVE && i < route.maneuvers.lastIndex) stops.next() else null
        when {
            i == route.maneuvers.lastIndex -> true
            stop == null -> turn.distanceFromStartMeters > cut
            stop.alongMeters <= cut || stop.alongCm in passed -> false
            else -> left.add(stop.place)
        }
    }
    return route.copy(
        routeId = "${route.routeId}+${(cut * 100).roundToInt()}-${passed.hashCode()}",
        totalDistanceMeters = (line.lengthMeters - cut).roundToInt(),
        geometry = line.after(cut),
        maneuvers = turns.map { it.copy(distanceFromStartMeters = (it.distanceFromStartMeters - cut).roundToInt().coerceAtLeast(0)) },
        stops = left,
        noArrivalBeforeMeters = route.noArrivalBeforeMeters?.minus(cut.roundToInt())?.takeIf { it > 0 },
    )
}
