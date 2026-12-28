package net.techbuz.ridehud.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.techbuz.ridehud.data.group.GroupRideRepository
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRouteState

// What directions on a shared route mean for the group ride. [routeId] is the one of the shared route.
interface GroupDirections {
    fun onStarted(routeId: String)

    fun onArrived(routeId: String)

    // Ended by the rider before they arrived.
    fun onEnded(routeId: String)
}

internal class GroupRideDirections(private val rides: GroupRideRepository, private val scope: CoroutineScope) : GroupDirections {
    override fun onStarted(routeId: String) = inRide(routeId) { rides.reportStarted() }

    override fun onArrived(routeId: String) = inRide(routeId) { rides.reportArrived() }

    override fun onEnded(routeId: String) = inRide(routeId) { rides.leave() }

    // The rider may have left that ride and joined another while the directions went on. A ride that is still being read decides later.
    private fun inRide(routeId: String, tell: suspend () -> Unit) {
        scope.launch {
            val state = rides.state.first { it.isSettled }
            val route = (state as? GroupRideState.InRide)?.route as? GroupRouteState.Ready
            if (route?.shared?.route?.routeId == routeId) tell()
        }
    }

    private val GroupRideState.isSettled: Boolean
        get() = when (this) {
            GroupRideState.Loading, GroupRideState.StorageBusy -> false
            is GroupRideState.InRide -> route != GroupRouteState.Loading
            else -> true
        }
}
