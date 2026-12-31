package net.techbuz.ridehud.ui.group

import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.Invitation
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.group.alongCm
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.trips.TemplateRequest
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop

// A page of the settings that the rider went to from a group page, and comes back from.
internal enum class GroupErrand { ACCOUNT, MAPS }

internal enum class GroupScreen { NONE, JOIN, CREATE, NEEDS_PLAN, SIGN_IN, WAITING, RIDE, INVITE, REGROUP, CHECK_IN, ENDED, STORAGE_BUSY }

// Everything the group pages show. It holds names, places and the link, so no class here prints them.
internal data class GroupUi(
    val ride: GroupRideState = GroupRideState.NotAvailable,
    val isOpen: Boolean = false,
    val showsInvite: Boolean = false,
    // While the leader chooses where the group waits.
    val regroup: RegroupDraft? = null,
    // The regroup stop that the check-in page was opened for, in centimetres along the line. It never becomes the page of another one.
    val checkInAtCm: Int? = null,
    val create: CreateDraft? = null,
    val join: JoinDraft? = null,
    val away: GroupErrand? = null,
    val isSignedIn: Boolean = false,
    val mayLead: Boolean = false,
    // A command waits for its answer.
    val isBusy: Boolean = false,
    // Why the last command did not work.
    val failure: RideFailure? = null,
    val asksToLeave: Boolean = false,
    // The numbers of the riders that this rider has blocked during this ride.
    val blocked: Set<Int> = emptySet(),
    // Where the shared route has no map on this phone.
    val routeGaps: LineMapGaps? = null,
) {
    val isAvailable: Boolean get() = ride != GroupRideState.NotAvailable

    val screen: GroupScreen get() = if (isOpen && away == null) page else GroupScreen.NONE

    // The page that is open, or that would be.
    val page: GroupScreen
        get() = when {
            !isAvailable -> GroupScreen.NONE
            join != null && !(join.isAsking && ride is GroupRideState.Asked) -> GroupScreen.JOIN
            ride is GroupRideState.InRide -> when {
                showsInvite && ride.inviteLink != null -> GroupScreen.INVITE
                regroup != null && ride.isLeader && ride.regroup != null -> GroupScreen.REGROUP
                checkInAtCm != null && checkInAtCm == ride.regroup?.active?.alongCm -> GroupScreen.CHECK_IN
                else -> GroupScreen.RIDE
            }
            ride is GroupRideState.Asked -> GroupScreen.WAITING
            ride == GroupRideState.StorageBusy -> GroupScreen.STORAGE_BUSY
            ride is GroupRideState.None && ride.ending != null -> GroupScreen.ENDED
            create != null -> when {
                !mayLead -> GroupScreen.NEEDS_PLAN
                !isSignedIn -> GroupScreen.SIGN_IN
                else -> GroupScreen.CREATE
            }
            else -> GroupScreen.NONE
        }

    override fun toString(): String = "GroupUi($screen)"
}

internal data class RegroupDraft(
    val chosen: RegroupStop? = null,
    // Places beside the line from the maps on this phone. Null while it looks for them.
    val places: List<RegroupStop>? = null,
    val isPicking: Boolean = false,
    // What the last tap on the map hit. Null before one, and empty when no regroup stop can be there.
    val picked: List<RegroupStop>? = null,
    // It was on the route, but behind the leader or at one of the ends.
    val isNotAhead: Boolean = false,
) {
    override fun toString(): String = "RegroupDraft"
}

// Every rider accepts the terms of use once on this phone, with their first ride.
internal enum class Terms { ASKED, TICKED, ACCEPTED }

internal data class CreateDraft(
    val trip: SharedTrip,
    val rideName: String,
    val riderName: String = "",
    val meetingPoint: RouteStop?,
    // Null while the phone is planning.
    val plan: RidePlan? = null,
    // Whether the page says that the others see where the leader is. Creating the ride agrees to exactly that, so nothing else decides it.
    val showsPositions: Boolean = false,
    val isAdult: Boolean = false,
    val terms: Terms = Terms.ASKED,
    val isCreating: Boolean = false,
    val failure: RideFailure? = null,
    // Set while the leader chooses the meeting point.
    val meeting: MeetingDraft? = null,
    // The saved Home, which is never offered.
    val home: GeoPoint? = null,
    // The line of the planned trip on the map, which can start where the leader is. Only the phone uses it.
    val preview: List<GeoPoint> = emptyList(),
    // The planned route on a map, before anybody gets it.
    val showsRoute: Boolean = false,
    // Has already opened by itself at a halt.
    val hasOpened: Boolean = false,
) {
    val canCreate: Boolean get() = plan is RidePlan.Ready && isAdult && terms != Terms.ASKED && !isCreating && rideName.isNotBlank() && riderName.isNotBlank()

    override fun toString(): String = "CreateDraft"
}

internal data class JoinDraft(
    val link: String,
    val riderName: String = "",
    val step: JoinStep = JoinStep.Loading,
    val isAdult: Boolean = false,
    val terms: Terms = Terms.ASKED,
    val isAsking: Boolean = false,
    val failure: RideFailure? = null,
    // Has already opened by itself at a halt.
    val hasOpened: Boolean = false,
) {
    val canAsk: Boolean get() = step is JoinStep.Ready && isAdult && terms != Terms.ASKED && !isAsking && riderName.isNotBlank()

    override fun toString(): String = "JoinDraft"
}

internal sealed interface JoinStep {
    data object Loading : JoinStep

    // [showsPositions] as in [CreateDraft].
    class Ready(val invitation: Invitation, val showsPositions: Boolean = false) : JoinStep

    class Failed(val why: RideFailure) : JoinStep
}

internal val GroupRideState.InRide.sharedRouteId: String? get() = (route as? GroupRouteState.Ready)?.shared?.route?.routeId

// The ordinary link to a trip, without the places that are only where the leader was. Null when that is where the trip ends.
internal fun SharedTrip.toOutgoingShare(): OutgoingShare.Trip? {
    fun RouteStop.shared() = SharedPoint(point, label.ifBlank { null })
    if (destination.point in ownPositions) return null
    return OutgoingShare.Trip(destination.shared(), stops.filter { it.point !in ownPositions }.map { it.shared() }, profile)
}

internal fun TemplateRequest.toSharedTrip(): SharedTrip = SharedTrip(
    destination = RouteStop(destination.point, destination.label.orEmpty()),
    start = start?.let { RouteStop(it.point, it.label.orEmpty()) },
    stops = stops,
    profile = profile,
    style = style,
    avoid = avoid,
    ownPositions = ownPositions,
)
