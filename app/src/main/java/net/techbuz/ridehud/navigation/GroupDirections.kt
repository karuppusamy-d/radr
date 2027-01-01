package net.techbuz.ridehud.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import net.techbuz.ridehud.data.group.GroupRideRepository
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.LivePositions
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.map.RiderPin
import net.techbuz.ridehud.ui.group.pins

// What directions on a shared route mean for the group ride. [routeId] is the one of the shared route.
interface GroupDirections {
    fun onStarted(routeId: String)

    fun onArrived(routeId: String)

    // The rider gives up their place: they ended the directions before they arrived, or left the group.
    fun onEnded(routeId: String)

    // Null when the rider is not in that ride, or the phone is still reading it.
    fun plan(routeId: String): GroupPlan? = null

    // Null where nobody can share a position.
    val positions: LivePositions? get() = null

    // The others in that ride as the maps of this phone show them, without an age. Empty when the rider is not in it.
    fun riders(routeId: String): Flow<List<RiderPin>> = flowOf(emptyList())
}

internal class GroupRideDirections(private val rides: GroupRideRepository, private val scope: CoroutineScope) : GroupDirections {
    // Directions start again after a restart, and a group that already knows needs no second report.
    override fun onStarted(routeId: String) = inRide(routeId) { if (it?.state != RideMemberState.STARTED && it?.state != RideMemberState.ARRIVED) rides.reportStarted() }

    override fun onArrived(routeId: String) = inRide(routeId) { if (it?.state != RideMemberState.ARRIVED) rides.reportArrived() }

    override fun onEnded(routeId: String) = inRide(routeId) { rides.leave() }

    override val positions: LivePositions get() = rides.positions

    override fun riders(routeId: String): Flow<List<RiderPin>> = combine(rides.state, rides.positions.live) { state, live ->
        val ride = (state as? GroupRideState.InRide)?.takeIf { (it.route as? GroupRouteState.Ready)?.shared?.route?.routeId == routeId }
        ride?.pins(live).orEmpty()
    }.distinctUntilChanged()

    override fun plan(routeId: String): GroupPlan? {
        val ride = rides.state.value as? GroupRideState.InRide
        val shared = (ride?.route as? GroupRouteState.Ready)?.shared?.takeIf { it.route.routeId == routeId } ?: return null
        return GroupPlan(shared, isRiding = ride.phase == RidePhase.RIDING, stops = ride.regroup?.stopsFor(ride.self?.number).orEmpty())
    }

    // The rider may have left that ride and joined another while the directions went on. A ride that is still being read decides later.
    private fun inRide(routeId: String, tell: suspend (self: GroupRider?) -> Unit) {
        scope.launch {
            val ride = rides.state.first { it.isSettled } as? GroupRideState.InRide
            val route = ride?.route as? GroupRouteState.Ready
            if (route?.shared?.route?.routeId == routeId) tell(ride.self)
        }
    }

    private val GroupRideState.isSettled: Boolean
        get() = when (this) {
            GroupRideState.Loading, GroupRideState.StorageBusy -> false
            is GroupRideState.InRide -> route != GroupRouteState.Loading
            else -> true
        }
}
