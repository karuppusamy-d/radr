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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

// What directions need to know of the group ride. [stops] are the regroup stops where this rider still has to go, the active one first.
class GroupPlan internal constructor(internal val shared: SharedRoute, internal val isRiding: Boolean, internal val stops: List<RegroupStop>)

// The way back to the group for a rider who has left the shared line, as docs/group-rides-regroup.md describes it. [RideRerouter] asks and rides it, always on the same thread, because a rider can come back to the line while a new way is still being looked for.
internal class GroupWay(
    private val routing: RoutingProvider,
    // Null when the rider is not in that ride any more, or it is still being read. Then a new route is an ordinary one.
    private val plan: () -> GroupPlan?,
    route: NavigationRoute,
    private var saved: SavedGroupWay,
    private val routingContext: CoroutineContext = Dispatchers.Default,
    private val save: (SavedGroupWay) -> Unit,
) {
    // A route that was found but is not ridden yet. [accept] makes it count.
    class Way(val route: NavigationRoute, val goalCm: Int?, val passed: Set<Int>, val added: List<RouteStop>)

    // Where the last good position is on the shared line. [offMeters] is null away from it, and then [alongMeters] is where the rider left it, or null when they were never on it.
    class Spot(val point: GeoPoint, val alongMeters: Double?, val offMeters: Double?, val atMs: Long)

    // A place on the shared line where this rider has to go. The middle of a round trip has no stop.
    private class Goal(val alongMeters: Double, val stop: RouteStop?) {
        val cm = (alongMeters * 100).roundToInt()
    }

    // On the way to the next goals. Without a [goal] it is a stop that the rider has added. Two of them can be the same place, for example on the way out and back.
    private class Place(val at: RouteStop, val goal: Goal?) {
        val isSilent get() = goal != null && goal.stop == null
    }

    // Riding along the line without a break since [sinceMs] and [fromMeters].
    private class OnLine(val sinceMs: Long, val fromMeters: Double, val lastMs: Long, val lastMeters: Double, val lastPoint: GeoPoint) {
        val isBack get() = lastMs - sinceMs >= BACK_AFTER_MS && lastMeters - fromMeters >= BACK_AFTER_METERS
    }

    private var added = saved.added.map { it.toRouteStop() }.filter { it in route.stops }
    private var passed = saved.passed
    private var goalCm = saved.goalCm
    private var hasReachedGoal = false
    private var progress: GroupProgress? = null
    private var onLine: OnLine? = null
    private var stopsBehind = saved.stopsBehind
    private var stopsBehindOn = saved.stopsBehindOn

    // For the riders of the group, so that nobody has to measure it twice.
    val spots: StateFlow<Spot?> get() = _spots
    val spot: Spot? get() = _spots.value
    private val _spots = MutableStateFlow<Spot?>(null)

    val isActive: Boolean get() = plan() != null

    @Volatile var hasRiddenHalf = saved.hasRiddenHalf
        private set

    // Call with every progress. The shared route from where the rider is, once they have been back on it for 10 seconds and 100 m.
    fun backOnLine(latest: NavigationProgress, route: NavigationRoute, nowMs: Long): Way? {
        val plan = plan() ?: return null
        val here = latest.riderLocation
        // Right after a change the progress can still be the one of the old route, which says nothing about the new one. Only a bad fix ends the count.
        if (here == null || latest.state !in RIDING || latest.routeId != route.routeId) {
            if (here != null && latest.state !in RIDING) onLine = null
            return null
        }
        val isAway = !route.isOn(plan.shared)
        stopsBehind = route.stops.size - latest.remainingStops.size
        stopsBehindOn = route.routeId
        added = added.filter { it in latest.remainingStops }
        if (isAway && !hasReachedGoal) noteGoal(plan, latest, route, here)
        // The road back can be the same one, and must not take the rider past the place where everyone waits.
        val goal = if (isAway || latest.isOffRoute) goals(plan).firstOrNull { it.stop != null }?.takeUnless { hasReachedGoal && it.cm == goalCm } else null
        val match = progressOn(plan).locate(here, goal?.let { it.alongMeters + PASSED_METERS } ?: Double.MAX_VALUE)
        _spots.value = Spot(here, progress?.alongMeters, match?.offMeters, nowMs)
        val now = match?.takeIf { it.isForward && it.offMeters <= BACK_ON_LINE_METERS }?.let { onLineAt(it.alongMeters, here, nowMs) }
        onLine = now
        if (now?.isBack == true && now.lastMeters >= plan.middle) hasRiddenHalf = true
        store(plan)
        if (now?.isBack != true || added.isNotEmpty() || !(isAway || latest.isOffRoute)) return null
        return Way(plan.shared.from(now.lastMeters, passed), null, passed, added)
    }

    // After a gap, or a jump to another part of the line, it begins again.
    private fun onLineAt(alongMeters: Double, here: GeoPoint, nowMs: Long): OnLine {
        val before = onLine?.takeIf {
            nowMs - it.lastMs <= MAX_GAP_MS && abs(alongMeters - it.lastMeters) <= 2 * haversineMeters(it.lastPoint, here) + JUMP_METERS
        }
        return OnLine(before?.sinceMs ?: nowMs, before?.fromMeters ?: alongMeters, nowMs, alongMeters, here)
    }

    // The leader has set, cleared or finished a stop while this rider was on the way back to one.
    fun hasNewGoal(latest: NavigationProgress, route: NavigationRoute): Boolean {
        val plan = plan() ?: return false
        if (latest.state !in RIDING) return false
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
        val order = added.fold(goals.map { Place(it.stop ?: RouteStop(shared.line.pointAt(it.alongMeters), ""), it) }) { places, stop ->
            val i = places.map { it.at }.withStop(stop, here, destination.point).indexOf(stop)
            places.take(i) + Place(stop, null) + places.drop(i)
        }
        val behindAdded = order.indexOfLast { it.goal == null } + 1
        val before = order.take(behindAdded)
        val join = order.getOrNull(behindAdded)
        val to = join?.at ?: destination
        val leftLineAt = progress?.alongMeters ?: saved.alongMeters
        return withContext(routingContext) {
            routing.computeRoute(here, to.point, to.label, shared.route.riderProfile, course, stops = before.map { it.at }).map { leg ->
                val way = if (join == null) leg.through(before) else leg.through(before).joinedTo(shared, join, passed)
                Way(way.copy(leftLineAtMeters = leftLineAt), goals.firstOrNull()?.cm, passed, added)
            }
        }
    }

    // While the phone was looking for [way], the rider can have been at a stop or left the group, and the leader can have changed the goal. It was asked for because of [adding] or [skipping], if there is one.
    fun isStillWanted(way: Way, adding: RouteStop? = null, skipping: RouteStop? = null): Boolean =
        plan()?.let { goals(it, passed + way.passed).firstOrNull()?.cm == way.goalCm && way.added == (skipping?.let { added - it } ?: (added + listOfNotNull(adding))) } ?: false

    // For a rider who does not want to go to [stop].
    suspend fun findWithout(stop: RouteStop, latest: NavigationProgress, here: GeoPoint, course: Double?): Result<Way> {
        val plan = plan() ?: return Result.failure(IllegalStateException())
        return find(here, course, added - stop, passedWithout(stop, plan, latest))
    }

    // The same on the line, where no new route is needed and only the arrival there goes. Null anywhere else.
    fun onLineWithout(stop: RouteStop, latest: NavigationProgress, route: NavigationRoute, nowMs: Long): Way? {
        val plan = plan() ?: return null
        val stillAdded = added - stop
        val along = when {
            stillAdded.isNotEmpty() -> null
            route.isOn(plan.shared) && latest.routeId != route.routeId -> plan.shared.line.lengthMeters - route.totalDistanceMeters
            route.isOn(plan.shared) && !latest.isOffRoute -> latest.remainingDistanceMeters?.let { plan.shared.line.lengthMeters - it }
            else -> onLine?.takeIf { it.isBack && nowMs - it.lastMs <= MAX_GAP_MS }?.lastMeters
        } ?: return null
        val nowPassed = passedWithout(stop, plan, latest)
        return Way(plan.shared.from(along, nowPassed), null, nowPassed, stillAdded)
    }

    private fun passedWithout(stop: RouteStop, plan: GroupPlan, latest: NavigationProgress): Set<Int> = if (stop in added) passed else passed + listOfNotNull(cmOf(stop, plan, latest))

    suspend fun findWith(stop: RouteStop, here: GeoPoint, course: Double?): Result<Way> = find(here, course, added + stop)

    fun accept(way: Way) {
        goalCm = way.goalCm
        // A stop can have been reached while the phone was looking for the way.
        passed = passed + way.passed
        added = way.added
        hasReachedGoal = false
        plan()?.let(::store)
    }

    private fun progressOn(plan: GroupPlan) = progress ?: GroupProgress(plan.shared.line, saved.alongMeters).also { progress = it }

    private fun isPast(alongMeters: Double): Boolean = (progress?.alongMeters ?: saved.alongMeters)?.let { it >= alongMeters - PASSED_METERS } ?: false

    // Whoever has been to a stop is not led there again. Before the start the group still waits at the meeting point.
    private fun noteGoal(plan: GroupPlan, latest: NavigationProgress, route: NavigationRoute, here: GeoPoint) {
        val cm = goalCm ?: return
        val stop = if (cm == START_CM) plan.shared.meetingPoint else plan.allStops.firstOrNull { it.alongCm == cm }?.place
        // The goal is the first of the stops at that place. The middle of a round trip is none, so there only the distance tells.
        val isThere = if (stop == null) haversineMeters(here, plan.shared.line.pointAt(cm / 100.0)) <= PASSED_METERS else stop in route.stops.dropLast(latest.remainingStops.size)
        if (!isThere) return
        hasReachedGoal = true
        if (stop != null && cm != START_CM) passed = passed + cm
        if (cm / 100.0 >= plan.middle - ROUNDING_METERS) hasRiddenHalf = true
    }

    // Where this rider has to go before the destination, in the order of the ride.
    private fun goals(plan: GroupPlan, passed: Set<Int> = this.passed): List<Goal> {
        val shared = plan.shared
        val waits = !plan.isRiding && START_CM !in passed
        val stops = (if (plan.isRiding) plan.stops else shared.regroupStops).filter { it.alongCm !in passed && (waits || !isPast(it.alongMeters)) }
        // The destination of a round trip is near the start, so without a stop in its second half the rider could be sent home.
        val needsMiddle = shared.isRoundTrip && !hasRiddenHalf && stops.none { it.alongMeters >= plan.middle - PASSED_METERS }
        return listOfNotNull(Goal(0.0, shared.meetingPoint).takeIf { waits }) + stops.map { Goal(it.alongMeters, it.place) } + listOfNotNull(Goal(plan.middle, null).takeIf { needsMiddle })
    }

    private val GroupPlan.middle get() = shared.line.lengthMeters / 2

    private val GroupPlan.allStops get() = (stops + shared.regroupStops).distinctBy { it.alongCm }.sortedBy { it.alongCm }

    // The same place can come again, and what is left of the route tells which time it is.
    private fun cmOf(stop: RouteStop, plan: GroupPlan, latest: NavigationProgress): Int? =
        if (stop == plan.shared.meetingPoint && goalCm == START_CM) START_CM else plan.allStops.filter { it.place == stop && it.alongCm !in passed }.takeLast(latest.remainingStops.count { it == stop }).firstOrNull()?.alongCm

    // The router arrives at every place, and nothing is announced in the middle of a round trip.
    private fun NavigationRoute.through(places: List<Place>): NavigationRoute {
        val middle = places.indexOfFirst { it.isSilent }.takeIf { it >= 0 }?.let { nth -> maneuvers.indices.filter { maneuvers[it].maneuverType == ManeuverType.ARRIVE }.getOrNull(nth) }
        val heard = places.filter { !it.isSilent }
        return copy(
            maneuvers = maneuvers.filterIndexed { i, _ -> i != middle },
            stops = heard.map { it.at },
            holdsAtStops = heard.indices.filter { heard[it].goal != null },
            noArrivalBeforeMeters = middle?.let { maneuvers[it].distanceFromStartMeters },
        )
    }

    private fun NavigationRoute.joinedTo(shared: SharedRoute, join: Place, passed: Set<Int>): NavigationRoute {
        val goal = checkNotNull(join.goal)
        val rest = shared.from(goal.alongMeters, passed + goal.cm)
        val whole = joinLegs(listOf(this, rest), listOf(join.at))
        val silent = if (join.isSilent) maneuvers.indexOfLast { it.maneuverType == ManeuverType.ARRIVE } else -1
        return whole.copy(
            routeId = "$routeId@${goal.cm}${backTo(shared)}",
            maneuvers = whole.maneuvers.filterIndexed { i, _ -> i != silent },
            stops = stops + listOfNotNull(goal.stop) + rest.stops,
            holdsAtStops = holdsAtStops + listOfNotNull(stops.size.takeIf { !join.isSilent }),
            noArrivalBeforeMeters = shared.route.noArrivalBeforeMeters?.let { totalDistanceMeters + (rest.noArrivalBeforeMeters ?: 0) },
        )
    }

    // Not with every fix: a restarted app finds the place again from some hundred metres away.
    private fun store(plan: GroupPlan) {
        val along = progress?.alongMeters ?: saved.alongMeters
        val now = SavedGroupWay(plan.shared.route.routeId, along, goalCm, passed, added.map(PersistedStop::from), hasRiddenHalf, stopsBehind, stopsBehindOn)
        val hasMoved = along != null && saved.alongMeters.let { it == null || abs(along - it) >= SAVE_EVERY_METERS }
        if (!hasMoved && now.copy(alongMeters = saved.alongMeters) == saved) return
        saved = now
        save(now)
    }

    companion object {
        const val BACK_AFTER_MS = 10_000L

        // Somebody who crosses the line, or waits on it at a red light, does not ride along it.
        private const val BACK_AFTER_METERS = 100.0

        // A fix comes every second. After more than this nobody knows where the rider has been.
        private const val MAX_GAP_MS = 5_000L
        private const val JUMP_METERS = 20.0

        // A place is kept in whole centimetres.
        private const val ROUNDING_METERS = 0.01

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

// A saved shared route, or its rest, goes on from the stored distance. A way back goes on behind the stops the rider has been to.
internal fun NavigationRoute.resumedAt(saved: SavedGroupWay?): NavigationRoute {
    if (saved == null) return this
    if (routeId != saved.groupRouteId && !routeId.startsWith("${saved.groupRouteId}+")) return copy(resumesAfterStops = if (saved.stopsBehindOn == routeId) saved.stopsBehind else 0)
    val along = saved.alongMeters ?: return this
    val cutMeters = if (routeId == saved.groupRouteId) 0.0 else routeId.removePrefix("${saved.groupRouteId}+").substringBefore('-').toIntOrNull()?.let { it / 100.0 } ?: return this
    return copy(resumesAtMeters = (along - cutMeters).coerceAtLeast(0.0))
}

// Where a rider is on the shared line, as far as the phone can tell. A way back comes to it at [joinCm] and ends like the shared route.
internal data class LinePlace(private val alongMeters: Double, private val isOnLine: Boolean, private val joinCm: Int? = null, private val leftAtMeters: Double? = null) {
    // How far along the line the rider has been. On a way back that is where they left it or, if the phone never saw them on it, where they come to it.
    val reachedMeters: Double? get() = if (isOnLine) alongMeters else leftAtMeters ?: joinCm?.let { it / 100.0 }

    // Below 0 behind the rider. Before the join the way can lead anywhere, for example to a stop that the rider has added.
    fun metersTo(stop: RegroupStop): Int? = if (isOnLine || (joinCm != null && stop.alongCm >= joinCm)) (stop.alongMeters - alongMeters).roundToInt() else null
}

// From the directions.
internal fun SharedRoute.placeOf(route: NavigationRoute, leftMeters: Int?): LinePlace? {
    val along = line.lengthMeters - (leftMeters ?: return null)
    return when {
        route.isOn(this) -> LinePlace(along, isOnLine = true)
        route.routeId.endsWith(backTo(this)) -> LinePlace(along, isOnLine = false, joinCm = route.routeId.removeSuffix(backTo(this)).substringAfterLast('@').toIntOrNull(), route.leftLineAtMeters)
        else -> route.leftLineAtMeters?.let { LinePlace(along, isOnLine = false, leftAtMeters = it) }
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
