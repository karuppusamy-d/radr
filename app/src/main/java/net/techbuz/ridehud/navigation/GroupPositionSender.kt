package net.techbuz.ridehud.navigation

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import net.techbuz.ridehud.data.group.LivePositions
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.data.group.RiderPosition
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.haversineMeters
import net.techbuz.ridehud.domain.group.GroupRideRules
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import kotlin.math.roundToInt

// Tells the group where this rider is, while the directions of the group ride run. [LivePositions] says when that is allowed, and only then this does anything.
// It listens to the positions of the directions and asks for none itself. Everything but [listenTo] is called on the main thread.
internal class GroupPositionSender(
    private val positions: LivePositions,
    private val routeId: String,
    private val plan: () -> GroupPlan?,
    private val elapsedMs: () -> Long,
    // Precise location. An approximate one is no position to share.
    private val mayLocate: () -> Boolean,
) {
    // Since [atMs] at almost no speed and near [point].
    private class Halt(val point: GeoPoint, val atMs: Long)

    // Phones give no direction to somebody who stands, so [heading] is the last one.
    private class Good(val fix: LocationFix, val atMs: Long, val halt: Halt?, val heading: Double)

    private enum class Kind { MOVING, STANDING, NO_GPS }

    val sharing: StateFlow<RideSharing?> get() = positions.sharing

    // How far the rider is comes from the shared line, never from the route of the directions.
    var way: GroupWay? = null

    @Volatile
    private var good: Good? = null
    private var notedMs = -1L

    // What went out last on this connection.
    private var sentMs: Long? = null
    private var sentKind: Kind? = null

    fun listenTo(gps: LocationProvider): LocationProvider = object : LocationProvider by gps {
        override fun locationUpdates(intervalMs: Long) = gps.locationUpdates(intervalMs).onEach(::onFix)
    }

    private fun onFix(fix: LocationFix) {
        if (fix.horizontalAccuracyMeters > GroupRideRules.MAX_ACCURACY_METERS) return
        val nowMs = elapsedMs()
        val atMs = fix.elapsedMs?.coerceAtMost(nowMs) ?: nowMs
        val halt = (good?.halt ?: Halt(fix.point, atMs)).takeIf { fix.speedKmh <= GroupRideRules.STANDING_KMH && haversineMeters(it.point, fix.point) <= GroupRideRules.STANDING_RADIUS_METERS }
        good = Good(fix, atMs, halt, fix.bearingDegrees ?: good?.heading ?: 0.0)
    }

    // A new connection starts it again, so that the newest position goes out at once.
    suspend fun follow() {
        positions.begin(routeId)
        positions.sharing.map { Pair(it != null, it?.connection) }.distinctUntilChanged().collectLatest { (isOn, connection) ->
            sentMs = null
            sentKind = null
            while (isOn) {
                look(isOpen = connection != null)
                delay(LOOK_EVERY_MS)
            }
        }
    }

    private fun look(isOpen: Boolean) {
        if (!mayLocate()) return stop()
        way?.spot?.takeIf { it.atMs > notedMs }?.let {
            notedMs = it.atMs
            positions.note(it.point, it.alongMeters ?: 0.0, isOnRoute = it.offMeters != null, fixAgeMs = elapsedMs() - it.atMs)
        }
        if (!isOpen) return
        val nowMs = elapsedMs()
        val good = good ?: return
        val kind = good.kind(nowMs)
        // Somebody who stops or sets off does not have to wait for the longer time.
        val everyMs = if (kind != Kind.MOVING && kind == sentKind) GroupRideRules.SEND_RESTING_MS else GroupRideRules.SEND_MOVING_MS
        if (sentMs?.let { nowMs - it < everyMs } == true) return
        // What did not go out is not kept. The next look makes a newer one.
        if (!positions.send(good.record(nowMs, kind) ?: return)) return
        sentMs = nowMs
        sentKind = kind
    }

    // One last record. If it does not go out, the group hears of the arrival from the server.
    fun arrive() {
        val nowMs = elapsedMs()
        if (mayLocate()) good?.let { it.record(nowMs, it.kind(nowMs), hasArrived = true) }?.let(positions::send)
        stop()
    }

    // No position is sent after this, whatever is still running.
    fun stop() = positions.end()

    private fun Good.kind(nowMs: Long) = when {
        nowMs - atMs > GroupRideRules.FIX_LOST_MS -> Kind.NO_GPS
        halt != null && nowMs - halt.atMs >= GroupRideRules.STANDING_AFTER_MS -> Kind.STANDING
        else -> Kind.MOVING
    }

    // Null until the rider's place on the shared line was looked for.
    private fun Good.record(nowMs: Long, kind: Kind, hasArrived: Boolean = false): RiderPosition? {
        val spot = way?.spot ?: return null
        val shared = plan()?.shared ?: return null
        return RiderPosition(
            point = fix.point,
            alongMeters = (spot.alongMeters ?: 0.0).roundToInt(),
            offLineMeters = (spot.offMeters ?: shared.line.offsetOf(fix.point).offMeters).roundToInt(),
            revision = shared.revision,
            speedKmh = fix.speedKmh.coerceAtLeast(0),
            headingDegrees = heading,
            accuracyMeters = fix.horizontalAccuracyMeters.roundToInt(),
            isOnRoute = spot.offMeters != null,
            hasNoGps = kind == Kind.NO_GPS,
            hasArrived = hasArrived,
            isStanding = kind == Kind.STANDING,
            fixAgeSeconds = ((nowMs - atMs) / 1000).toInt(),
        )
    }

    private val LocationFix.speedKmh get() = (speedMetersPerSecond * 3.6).roundToInt()

    private companion object {
        const val LOOK_EVERY_MS = 1_000L
    }
}
