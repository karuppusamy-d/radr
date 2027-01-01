package net.techbuz.ridehud.data.group

import com.google.crypto.tink.util.Bytes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import net.techbuz.ridehud.domain.group.Freshness
import net.techbuz.ridehud.domain.group.GroupRideRules
import net.techbuz.ridehud.domain.group.GroupSight
import net.techbuz.ridehud.domain.group.RiderGap
import net.techbuz.ridehud.domain.group.RiderStage
import net.techbuz.ridehud.domain.group.SeenPlace
import net.techbuz.ridehud.domain.group.SeenRider
import net.techbuz.ridehud.domain.navigation.GeoPoint

// Whether the group gets to know where this rider is. There is none while location sharing is off.
data class RideSharing(
    // Records can go now. A new number means that the phone has connected again. Null without a connection, before the server knows that the rider has started, and while nobody else is in the ride.
    val connection: Int?,
    // Everybody else in the ride.
    val riders: Int,
    val isConnected: Boolean,
    // At least one record has gone out on [connection].
    val isSending: Boolean,
)

// What this phone knows of another rider in the ride.
internal data class LiveRider(
    val number: Int,
    // Null while there is no position, before the rider has started, and after they have arrived.
    val freshness: Freshness?,
    // When their phone was last heard, by the clock of this phone, and how many full minutes ago.
    val heardAtMs: Long?,
    val heardMinutesAgo: Int?,
    // The last known one, and how many full minutes old it is, with its time by the clock of this phone. Without GPS it is older than [heardMinutesAgo].
    val place: GeoPoint?,
    val placeMinutesAgo: Int?,
    val placeAtMs: Long?,
    val isOnRoute: Boolean,
    val gap: RiderGap,
    // Only for a pin: where the rider should be [GroupRideRules.GLIDE_MS] from now. Null when [place] is all that is known.
    val ahead: GeoPoint? = null,
    // Null for somebody who is not moving or not live.
    val heading: Double? = null,
) {
    override fun toString(): String = "LiveRider($number)"
}

// The whole group as this phone sees it now.
internal data class GroupLive(
    // Without it this phone hears nobody, and nobody counts as lost.
    val isConnected: Boolean,
    // Everybody else in the ride.
    val riders: List<LiveRider>,
    // Numbers of all who are on the line, this rider too, the first one ahead of all others.
    val order: List<Int>,
    // How many of [riding] are together. [riding] have started and not arrived, this rider too.
    val together: Int,
    val riding: Int,
    // Nobody is missing. False while somebody in the ride has not started.
    val isAllTogether: Boolean,
    // While this phone has no connection, and the newest position is too old to be live.
    val staleMinutes: Int?,
) {
    override fun toString(): String = "GroupLive(${riders.size})"
}

// Where the riders of the group ride are, and what this phone tells them. Only in memory: it is never stored, logged or printed. docs/group-rides-positions.md describes it.
// [GroupRideRepository] owns it and tells it what happens to the ride and the connection. It can be called from any thread and never waits.
class LivePositions internal constructor(private val time: RideTime) {
    private class Line(val number: Int, val out: RecordLine)

    private var ride: GroupRide? = null
    private var shared: SharedRoute? = null
    private var heard = RidePositions()

    // When the newest position of each rider came, by this phone's own count.
    private val cameMs = HashMap<Int, Long>()
    private val news = MutableStateFlow(0)
    private var line: Line? = null
    private var lines = 0
    private var hasSent = false
    private var lastSentMs = 0L

    // The shared route whose directions run, between [begin] and [end].
    private var riding: String? = null

    // This rider in the last minute, while they ride.
    private var ownTrack = emptyList<SeenPlace>()

    private val _isExpected = MutableStateFlow(false)
    private val _sharing = MutableStateFlow<RideSharing?>(null)

    // Whether positions come and go in this ride, for as long as the ride lasts.
    internal val isExpected: StateFlow<Boolean> = _isExpected.asStateFlow()

    // Not null from the moment in which this phone may send its position until it no longer does.
    internal val sharing: StateFlow<RideSharing?> = _sharing.asStateFlow()

    // Null in a ride without live positions, and for a rider who has not agreed to them. It looks when a position comes and each second, but only while somebody collects it.
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val live: Flow<GroupLive?> = _isExpected.flatMapLatest { isExpected ->
        flow {
            while (isExpected) {
                val seen = news.value
                emit(look())
                delay(LOOK_AT_MOST_EVERY_MS)
                withTimeoutOrNull(LOOK_EVERY_MS - LOOK_AT_MOST_EVERY_MS) { news.first { it != seen } }
            }
            emit(null)
        }
    }.distinctUntilChanged()

    // With the directions of the group ride, which start only when the rider has tapped Start riding or Resume.
    @Synchronized
    internal fun begin(routeId: String) {
        riding = routeId
        update()
    }

    // No position is sent after this has returned. What was written before can still be on its way.
    @Synchronized
    internal fun end() {
        riding = null
        ownTrack = emptyList()
        update()
    }

    // [route] is null while this phone cannot read the shared route.
    @Synchronized
    internal fun onRide(new: GroupRide?, route: SharedRoute?) {
        val old = ride
        ride = new
        shared = route
        if (old != null && old.place != new?.place) {
            riding = null
            ownTrack = emptyList()
            lastSentMs = 0
            heard = RidePositions()
        }
        heard = heard.only(others)
        cameMs.keys.retainAll(others)
        update()
    }

    @Synchronized
    internal fun onConnected(out: RecordLine) {
        line = Line(++lines, out)
        hasSent = false
        update()
    }

    @Synchronized
    internal fun onDisconnected() {
        line = null
        update()
    }

    // A rider who shares nothing gets nothing: the phone does not even keep it.
    @Synchronized
    internal fun receive(record: ByteArray) {
        val ride = ride?.takeIf { it.sharesPositions } ?: return
        val serverNowMs = ride.clock.serverNowMs(time) ?: return
        val before = heard
        heard = before.receive(ride.keys ?: return, record, serverNowMs)?.only(others) ?: return
        others.filter { heard[it] !== before[it] }.forEach { cameMs[it] = time.elapsedMs }
        news.value += 1
    }

    // False when it did not go out. Then it is gone, because by the next time there is a newer one.
    @Synchronized
    internal fun send(position: RiderPosition): Boolean {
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

    // Where this rider is, with every good fix. The gaps to the others need it, whether or not it was sent.
    @Synchronized
    internal fun note(point: GeoPoint, alongMeters: Double, isOnRoute: Boolean, fixAgeMs: Long) {
        val nowMs = ride?.takeIf { isRiding && it.sharesPositions }?.clock?.serverNowMs(time) ?: return
        ownTrack = ownTrack.filter { nowMs - it.atMs in 0..GroupRideRules.TRACK_MS } + SeenPlace(nowMs - fixAgeMs, point, alongMeters, isOnRoute)
    }

    @Synchronized
    internal fun look(): GroupLive? {
        val ride = ride?.takeIf { it.sharesPositions } ?: return null
        val nowMs = ride.clock.serverNowMs(time) ?: return null
        val isConnected = line != null
        val members = ride.members.filter { it.state.isInRide }.associateBy { it.number }
        val riders = others.sorted().map { number ->
            val newest = heard[number]
            val stage = if (newest?.position?.hasArrived == true) RiderStage.ARRIVED else members.getValue(number).state.stage
            val track = heard.track(number).map { it.seen(shared?.revision) }
            SeenRider(number, stage, newest?.atMs, track, newest?.position?.isStanding == true, newest?.position?.hasNoGps == true)
        }
        // This rider counts as riding with the directions, before the server has said so.
        val ownStage = if (_sharing.value != null) RiderStage.RIDING else ride.ownNumber?.let(members::get)?.state?.stage ?: RiderStage.NOT_STARTED
        val sight = GroupSight.of(SeenRider(ride.ownNumber ?: return null, ownStage, nowMs, ownTrack), riders, nowMs, isConnected)
        fun minutesSince(atMs: Long) = ((nowMs - atMs).coerceAtLeast(0) / 60_000).toInt()
        val newestMs = riders.mapNotNull { it.heardAtMs }.maxOrNull()
        return GroupLive(
            isConnected,
            sight.riders.zip(riders) { rider, seen ->
                val record = heard[rider.number]?.takeIf { rider.freshness == Freshness.LIVE }
                LiveRider(
                    rider.number, rider.freshness, seen.heardAtMs?.let(ride.clock::onThisPhone), seen.heardAtMs?.let(::minutesSince),
                    rider.place?.point, rider.place?.let { minutesSince(it.atMs) }, rider.place?.let { ride.clock.onThisPhone(it.atMs) }, rider.place?.isOnRoute == true, rider.gap,
                    ahead = record?.let { aheadOf(it, nowMs) },
                    heading = record?.position?.takeIf { it.isMoving }?.headingDegrees,
                )
            },
            sight.order, sight.together, sight.riding,
            isAllTogether = sight.riding > 1 && sight.together == sight.riding && ownStage != RiderStage.NOT_STARTED && riders.none { it.stage == RiderStage.NOT_STARTED },
            staleMinutes = newestMs?.takeIf { !isConnected && nowMs - it > GroupRideRules.LIVE_MS }?.let { minutesSince(it).coerceAtLeast(1) },
        )
    }

    // The time since it came leaves out how long it was on its way, so the server's time counts when that says much more, as after a dead zone.
    private fun aheadOf(record: PositionRecord, nowMs: Long): GeoPoint? {
        val fixAgeMs = record.position.fixAgeSeconds * 1000L
        val sinceMs = cameMs[record.member]?.let { time.elapsedMs - it } ?: 0
        val ageMs = fixAgeMs + maxOf(sinceMs, nowMs - record.atMs - CLOCK_SLACK_MS)
        return record.position.ahead(ageMs + GroupRideRules.GLIDE_MS, shared?.takeIf { it.revision == record.position.revision }?.line)
    }

    @Synchronized
    internal fun newest(member: Int): PositionRecord? = heard[member]

    private val others: Set<Int> get() = ride?.run { present - setOfNotNull(ownNumber) }.orEmpty()

    private val isRiding get() = riding != null && riding == shared?.route?.routeId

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

    private companion object {
        const val LOOK_EVERY_MS = 1_000L

        // In a large group a position comes ten times a second.
        const val LOOK_AT_MOST_EVERY_MS = 250L

        // The time in a record has no parts of a second, and two phones know the server's time only about this well.
        const val CLOCK_SLACK_MS = 2_000L
    }
}

private val RideMemberState.stage get() = when (this) {
    RideMemberState.STARTED -> RiderStage.RIDING
    RideMemberState.ARRIVED -> RiderStage.ARRIVED
    else -> RiderStage.NOT_STARTED
}

// The distance along another version of the route says nothing about this one.
private fun PositionRecord.seen(revision: Int?) =
    SeenPlace(atMs - position.fixAgeSeconds * 1000L, position.point, position.alongMeters.toDouble(), position.isOnRoute && position.revision == revision)

// Which place in a ride this is. A rider who joins again gets another one.
internal val GroupRide.place: Bytes get() = keyPair.publicKey

internal val GroupRide.present: Set<Int> get() = members.filter { it.state.isInRide }.mapTo(HashSet()) { it.number }

// Both have to be true: the ride was created with live positions, and this rider has agreed to them.
internal val GroupRide.hasPositions: Boolean get() = agreesToPositions && serverState?.livePositions == true

private val GroupRide.sharesPositions: Boolean get() = hasPositions && serverState?.state == RidePhase.RIDING
