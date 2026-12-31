package net.techbuz.ridehud.data.group

// Everything a screen may show about the group ride of this phone. It holds names and places, so no class here prints them.
internal sealed interface GroupRideState {
    // Only for a moment after the app has started.
    data object Loading : GroupRideState

    // This build has no group rides.
    data object NotAvailable : GroupRideState

    // There is a ride, but the phone cannot open its storage just now. It keeps trying; the rider can also give the ride up.
    data object StorageBusy : GroupRideState

    // [ending] says why the last ride is gone, until [GroupRideRepository.dismissEnding].
    data class None(val ending: RideEnding? = null, val refusal: RideFailure? = null) : GroupRideState

    // Asked to join and waiting for the leader.
    data class Asked(
        val preview: RidePreview?,
        // False while the server has not confirmed the request.
        val isSent: Boolean,
        val link: RideLink,
    ) : GroupRideState

    data class InRide(
        val rideName: String,
        // False while the server has not confirmed the new ride. There is no link to share before that.
        val isCreated: Boolean,
        val phase: RidePhase,
        val riders: List<GroupRider>,
        // For the leader only.
        val guests: List<GroupGuest>,
        val inviteLink: String?,
        val route: GroupRouteState,
        // Times of this phone's clock. When a stopped rider may offer to take over, null while the leader counts as connected.
        val takeOverAtMs: Long?,
        val endsAtMs: Long?,
        // Something the rider did has not reached the server yet. The phone sends it by itself.
        val isSending: Boolean,
        // This phone did not get the newest ride key. It cannot lead, and names may be out of date.
        val isKeyMissing: Boolean,
        val link: RideLink,
        // Why the server did not take something that was sent without anybody waiting for the answer. Until [GroupRideRepository.dismissEnding] or the next command.
        val refusal: RideFailure? = null,
        // Null while the group is not riding, or this phone cannot read the route.
        val regroup: GroupRegroup? = null,
        // The ride has live positions, and this rider has agreed to them.
        val hasPositions: Boolean = false,
        // For a report to support, together with the number of a rider. It lets nobody in.
        val rideId: String = "",
    ) : GroupRideState {
        val self: GroupRider? get() = riders.firstOrNull { it.isSelf }
        val isLeader: Boolean get() = self?.role == RideRole.LEADER

        override fun toString(): String = "InRide($phase, ${riders.size} riders, $link)"
    }
}

// Everyone who was ever accepted, also those who left or were removed.
internal data class GroupRider(
    val number: Int,
    // Null when the roster does not name them.
    val name: String?,
    val role: RideRole,
    val state: RideMemberState,
    val isSelf: Boolean,
) {
    override fun toString(): String = "GroupRider($number)"
}

// [name] is null when the request does not open. Such a guest can only be declined.
internal data class GroupGuest(val number: Int, val name: String?) {
    override fun toString(): String = "GroupGuest($number)"
}

internal sealed interface GroupRouteState {
    // The leader has not uploaded one.
    data object None : GroupRouteState

    data object Loading : GroupRouteState

    data class Ready(val shared: SharedRoute) : GroupRouteState

    // RideHud needs an update to read it.
    data object NeedsUpdate : GroupRouteState

    data object Damaged : GroupRouteState
}

internal enum class RideLink {
    // Nobody is looking and no directions are running.
    IDLE,
    CONNECTING,
    ONLINE,

    // No signal, or trouble on the server. The phone tries again by itself.
    WAITING,
    SIGN_IN_AGAIN,

    // The same account connected from another phone. This one stays quiet until the app is opened again or [GroupRideRepository.connectAgain].
    OTHER_PHONE,
    SWITCHED_OFF,
}

internal enum class RideEnding {
    LEFT,
    ENDED,
    REMOVED,
    DECLINED,
    EXPIRED,

    // For a waiting guest: the ride has ended or the leader made a new link. The server does not say which.
    INVITE_GONE,

    // The account gave up this place on another phone.
    OTHER_PHONE,
    SIGNED_OUT,

    // The server did not create the ride or take the request; [GroupRideState.None.refusal] says why.
    REFUSED,

    // What was stored could not be read any more.
    LOST,
}

internal val GroupRide.isAsking: Boolean get() = role != RideRole.LEADER && serverState == null

private const val TAKE_OVER_MS = 15 * 60_000L

internal fun LiveRide.toState(link: RideLink, route: GroupRouteState, refusal: RideFailure? = null): GroupRideState {
    val sending = ride.outbox.map { it.kind }
    if (ride.isAsking) return GroupRideState.Asked(ride.preview, isSent = RideCommand.Kind.JOIN !in sending, link)
    val server = ride.serverState
    val isCreated = RideCommand.Kind.CREATE !in sending
    val phase = server?.state ?: RidePhase.LOBBY
    val names = ride.roster?.riders.orEmpty().associate { it.number to it.name }
    // What the rider has reported counts here at once, whether or not the server has heard of it.
    val reported = ride.outbox.filter { it.kind == RideCommand.Kind.OWN_STATE }.map { it.state }
    fun ownState(state: RideMemberState) = if (state == RideMemberState.ARRIVED || RideMemberState.ARRIVED in reported) RideMemberState.ARRIVED else reported.lastOrNull() ?: state
    // Before the first hello the leader is alone.
    val ownNumber = ride.ownNumber ?: 0
    val members = ride.members.ifEmpty { listOf(RideServerMember(ownNumber, ride.role, RideMemberState.JOINED)) }
    val isLeader = ride.role == RideRole.LEADER
    val riders = members.map {
        val isSelf = it.number == ownNumber
        GroupRider(it.number, names[it.number], it.role, if (isSelf) ownState(it.state) else it.state, isSelf)
    }
    return GroupRideState.InRide(
        rideName = ride.preview?.rideName.orEmpty(),
        isCreated = isCreated,
        phase = phase,
        riders = riders,
        guests = guests.map { GroupGuest(it.number, it.request?.name) },
        inviteLink = if (isLeader && isCreated) ride.invite?.link(RideInvite.HOST) else null,
        route = route,
        takeOverAtMs = if (phase == RidePhase.RIDING && !isLeader) ride.takeOverAtMs(server?.leaderAwaySinceMs) else null,
        endsAtMs = server?.let { ride.clock.onThisPhone(it.endsAtMs) },
        isSending = sending.isNotEmpty(),
        isKeyMissing = server != null && !ride.canRead,
        link = link,
        refusal = refusal,
        regroup = (route as? GroupRouteState.Ready)?.let { ready -> ride.regroupOn(ready.shared, riders.associate { it.number to it.state }) },
        hasPositions = ride.hasPositions,
        rideId = ride.id.text,
    )
}

internal fun GroupRide.takeOverAtMs(leaderAwaySinceMs: Long?): Long? = leaderAwaySinceMs?.let { clock.onThisPhone(it + TAKE_OVER_MS) }

// Opens what the phone has stored. The key is in the roster, so a newer roster can make a route readable.
internal fun GroupRide.openRoute(): GroupRouteState {
    val hasNewer = (serverState?.routeVersion ?: 0) > (route?.version ?: 0)
    val held = route ?: return if (hasNewer) GroupRouteState.Loading else GroupRouteState.None
    // The key of a newer route can come before the route itself.
    val unreadable = if (hasNewer) GroupRouteState.Loading else GroupRouteState.Damaged
    val content = roster?.let { SealedRoute.open(id, it.routeKey, held.sealed.toByteArray()) } ?: return unreadable
    return when (val opened = RoutePackage.decode(content)) {
        is OpenedRoute.Opened -> GroupRouteState.Ready(opened.shared)
        OpenedRoute.NewerVersion -> GroupRouteState.NeedsUpdate
        OpenedRoute.Damaged -> unreadable
    }
}
