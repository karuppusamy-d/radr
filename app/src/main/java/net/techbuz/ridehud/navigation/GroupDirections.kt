package net.techbuz.ridehud.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.techbuz.ridehud.data.group.GroupRideRepository
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase

// What directions on a shared route mean for the group ride. [routeId] is the one of the shared route.
interface GroupDirections {
    fun onStarted(routeId: String)

    fun onArrived(routeId: String)

    // Ended by the rider before they arrived.
    fun onEnded(routeId: String)

    // Null when the rider is not in that ride, or the phone is still reading it.
    fun plan(routeId: String): GroupPlan? = null
}

internal class GroupRideDirections(private val rides: GroupRideRepository, private val scope: CoroutineScope) : GroupDirections {
    // Directions start again after a restart, and a group that already knows needs no second report.
    override fun onStarted(routeId: String) = inRide(routeId) { if (it?.state != RideMemberState.STARTED && it?.state != RideMemberState.ARRIVED) rides.reportStarted() }

    override fun onArrived(routeId: String) = inRide(routeId) { if (it?.state != RideMemberState.ARRIVED) rides.reportArrived() }

    override fun onEnded(routeId: String) = inRide(routeId) { rides.leave() }

    override fun plan(routeId: String): GroupPlan? {
        val ride = rides.state.value as? GroupRideState.InRide
        val shared = (ride?.route as? GroupRouteState.Ready)?.shared?.takeIf { it.route.routeId == routeId } ?: return null
        val regroup = ride.regroup
        // Whoever has checked in may ride off without being sent back.
        val hasCheckedIn = ride.self?.number in regroup?.checkedIn.orEmpty()
        return GroupPlan(shared, isRiding = ride.phase == RidePhase.RIDING, stops = regroup?.stops.orEmpty().drop(if (hasCheckedIn) 1 else 0))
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
