package net.techbuz.ridehud.data.group

import com.google.crypto.tink.util.Bytes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Whether the group gets to know where this rider is. There is none while location sharing is off.
internal data class RideSharing(
    // Records can go now. A new number means that the phone has connected again. Null without a connection, before the server knows that the rider has started, and while nobody else is in the ride.
    val connection: Int?,
    // Everybody else in the ride.
    val riders: Int,
    val isConnected: Boolean,
    // At least one record has gone out on [connection].
    val isSending: Boolean,
)

// Where the riders of the group ride are, and what this phone tells them. Only in memory: it is never stored, logged or printed. docs/group-rides-positions.md describes it.
// [GroupRideRepository] owns it and tells it what happens to the ride and the connection. It can be called from any thread and never waits.
internal class LivePositions(private val time: RideTime) {
    private class Line(val number: Int, val out: RecordLine)

    private var ride: GroupRide? = null
    private var heard = RidePositions()
    private var line: Line? = null
    private var lines = 0
    private var hasSent = false
    private var lastSentMs = 0L

    // Between [begin] and [end].
    private var isRiding = false

    private val _isExpected = MutableStateFlow(false)
    private val _sharing = MutableStateFlow<RideSharing?>(null)

    // Whether positions come and go in this ride, for as long as the ride lasts.
    val isExpected: StateFlow<Boolean> = _isExpected.asStateFlow()

    // Not null from the moment in which this phone may send its position until it no longer does.
    val sharing: StateFlow<RideSharing?> = _sharing.asStateFlow()

    // With the directions of the group ride, which start only when the rider has tapped Start riding or Resume.
    @Synchronized
    fun begin() {
        isRiding = true
        update()
    }

    // Nothing leaves the phone after this has returned.
    @Synchronized
    fun end() {
        isRiding = false
        update()
    }

    @Synchronized
    fun onRide(new: GroupRide?) {
        val old = ride
        ride = new
        if (old != null && old.place != new?.place) {
            isRiding = false
            lastSentMs = 0
            heard = RidePositions()
        }
        heard = heard.only(others)
        update()
    }

    @Synchronized
    fun onConnected(out: RecordLine) {
        line = Line(++lines, out)
        hasSent = false
        update()
    }

    @Synchronized
    fun onDisconnected() {
        line = null
        update()
    }

    // A rider who shares nothing gets nothing: the phone does not even keep it.
    @Synchronized
    fun receive(record: ByteArray) {
        val ride = ride?.takeIf { it.sharesPositions } ?: return
        val serverNowMs = ride.clock.serverNowMs(time) ?: return
        heard = heard.receive(ride.keys ?: return, record, serverNowMs)?.only(others) ?: return
    }

    // False when it did not go out. Then it is gone, because by the next time there is a newer one.
    @Synchronized
    fun send(position: RiderPosition): Boolean {
        val out = line?.out?.takeIf { _sharing.value?.connection != null } ?: return false
        val ride = ride ?: return false
        // The others take only what is newer than before, in whole seconds, and a new hello can set the time back a little.
        val atMs = maxOf(ride.clock.serverNowMs(time) ?: return false, lastSentMs + 1000)
        val record = PositionRecord.seal(ride.keys ?: return false, ride.ownNumber ?: return false, atMs, position) ?: return false
        if (!out.send(record)) return false
        lastSentMs = atMs
        hasSent = true
        update()
        return true
    }

    @Synchronized
    fun newest(member: Int): PositionRecord? = heard[member]

    private val others: Set<Int> get() = ride?.run { present - setOfNotNull(ownNumber) }.orEmpty()

    private fun update() {
        val ride = ride?.takeIf { it.sharesPositions }
        _isExpected.value = ride != null
        val known = ride?.members?.firstOrNull { it.number == ride.ownNumber }?.state
        val reported = ride?.outbox.orEmpty().mapNotNull { it.state }
        val hasStarted = (known == RideMemberState.STARTED || RideMemberState.STARTED in reported) && known != RideMemberState.ARRIVED && RideMemberState.ARRIVED !in reported
        val riders = others.size
        // The server drops what comes before it has heard of the start.
        val connection = line?.number?.takeIf { known == RideMemberState.STARTED && riders > 0 }
        _sharing.value = if (isRiding && hasStarted) RideSharing(connection, riders, isConnected = line != null, isSending = connection != null && hasSent) else null
    }

    override fun toString(): String = "LivePositions"
}

// Which place in a ride this is. A rider who joins again gets another one.
internal val GroupRide.place: Bytes get() = keyPair.publicKey

internal val GroupRide.present: Set<Int> get() = members.filter { it.state.isInRide }.mapTo(HashSet()) { it.number }

// Both have to be true: the ride was created with live positions, and this rider has agreed to them.
private val GroupRide.sharesPositions: Boolean get() = agreesToPositions && serverState?.livePositions == true && serverState.state == RidePhase.RIDING
