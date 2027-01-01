package net.techbuz.ridehud.data.group

internal const val SERVER_START_MS = 1_798_000_000_000L

// One rider in a running ride with live positions, without a server: the test says what the phone knows, and [out] has what it tells the others.
internal class SharedRide(val route: SharedRoute, private val elapsedMs: () -> Long) {
    private val time = object : RideTime {
        override val wallMs get() = SERVER_START_MS + elapsedMs
        override val elapsedMs get() = this@SharedRide.elapsedMs()
        override val boot = 1
    }
    private val rideId = RideId.random()
    private val pair = RiderKeyPair.generate()
    val keys = checkNotNull(RideKeys.of(rideId, 0, listOf(RideSecret.randomKey())))
    val positions = LivePositions(time)
    val out = mutableListOf<PositionRecord>()

    // False when the connection takes nothing just now.
    var takesRecords = true

    val ride = GroupRide(
        rideId, "rider", RideClock.at(SERVER_START_MS + elapsedMs(), time), RideRole.RIDER, pair, RideSecret.randomKey(), null,
        ownNumber = 0, keys = keys, serverState = RideServerState(RidePhase.RIDING, true, 0, 1, SERVER_START_MS, SERVER_START_MS + 12 * HOUR, null),
        members = members(5), agreesToPositions = true,
    )

    private fun members(others: Int, own: RideMemberState = RideMemberState.STARTED) = (0..others).map { RideServerMember(it, RideRole.RIDER, if (it == 0) own else RideMemberState.STARTED, 1) }

    fun know(ride: GroupRide? = this.ride) = positions.onRide(ride, route)

    fun knowOthers(count: Int) = know(ride.copy(members = members(count)))

    fun knowOwn(state: RideMemberState) = know(ride.copy(members = members(5, state)))

    fun connect() = positions.onConnected { record ->
        takesRecords.also { if (it) out += checkNotNull(PositionRecord.open(keys, record)) }
    }

    fun disconnect() = positions.onDisconnected()
}
