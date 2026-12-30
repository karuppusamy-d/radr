package net.techbuz.ridehud.domain.group

import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.haversineMeters
import net.techbuz.ridehud.domain.navigation.GeoPoint

internal enum class RiderStage { NOT_STARTED, RIDING, ARRIVED }

// Where somebody was at [atMs], the server's time of the GPS fix. Away from the line [alongMeters] is where they left it.
internal class SeenPlace(val atMs: Long, val point: GeoPoint, val alongMeters: Double, val isOnRoute: Boolean) {
    override fun toString(): String = "SeenPlace"
}

// What this phone has of one rider. [track] is their last minute, the newest last.
internal class SeenRider(
    val number: Int,
    val stage: RiderStage,
    val heardAtMs: Long? = null,
    val track: List<SeenPlace> = emptyList(),
    val isStanding: Boolean = false,
    val hasNoGps: Boolean = false,
)

// From the reader to another rider. The numbers are rounded, and those of a rider who is not [Freshness.LIVE] belong to their last known place.
internal sealed interface RiderGap {
    // Along the line. Above 0 the other one is ahead.
    data class Along(val meters: Int) : RiderGap

    // One of the two is off the line, so nobody is ahead.
    data class Straight(val meters: Int) : RiderGap

    data class None(val why: NoGap) : RiderGap
}

internal enum class NoGap {
    NOT_STARTED,
    ARRIVED,

    // Nothing was ever heard from this rider, or not since this phone has joined.
    NO_POSITION,

    // The rider is in contact, but their phone has no good position.
    NO_GPS,

    // The phone of the reader has none.
    NO_OWN_POSITION,
}

internal class RiderSight(val number: Int, val freshness: Freshness?, val place: SeenPlace?, val gap: RiderGap)

// The group as one rider sees it at one moment.
internal class GroupSight(
    val riders: List<RiderSight>,
    // Everybody who is on the line, the reader too, the first one ahead of all others.
    val order: List<Int>,
    // Of [riding].
    val together: Int,
    // Started and not arrived, the reader too.
    val riding: Int,
) {
    companion object {
        fun of(own: SeenRider, others: List<SeenRider>, nowMs: Long, isConnected: Boolean): GroupSight {
            val look = Look(nowMs, isConnected)
            val riding = (others + own).filter { it.stage == RiderStage.RIDING }
            val order = look.order(own, riding)
            return GroupSight(
                others.map { RiderSight(it.number, look.freshness(it), it.track.lastOrNull(), look.gap(own, it)) },
                order.map { it.number }, look.together(order), riding.size,
            )
        }
    }
}

private class Look(private val nowMs: Long, private val isConnected: Boolean) {
    fun freshness(rider: SeenRider): Freshness? = rider.heardAtMs?.takeIf { rider.stage == RiderStage.RIDING }?.let { GroupRideRules.freshness(nowMs - it, isConnected) }

    private fun isLive(rider: SeenRider) = freshness(rider) == Freshness.LIVE

    fun gap(own: SeenRider, other: SeenRider): RiderGap {
        val why = when {
            other.stage == RiderStage.NOT_STARTED -> NoGap.NOT_STARTED
            other.stage == RiderStage.ARRIVED -> NoGap.ARRIVED
            other.track.isEmpty() -> NoGap.NO_POSITION
            other.hasNoGps -> NoGap.NO_GPS
            !own.hasPlace -> NoGap.NO_OWN_POSITION
            else -> null
        }
        if (why != null) return RiderGap.None(why)
        val meters = metersAhead(own, other)
        if (meters != null) return RiderGap.Along(GroupRideRules.rounded(meters))
        val (from, to) = placesOf(own, other)
        return RiderGap.Straight(GroupRideRules.rounded(haversineMeters(from.point, to.point)))
    }

    private val SeenRider.hasPlace get() = stage == RiderStage.RIDING && !hasNoGps && track.isNotEmpty() && nowMs - track.last().atMs <= GroupRideRules.LIVE_MS

    private val SeenRider.isOnLine get() = track.lastOrNull()?.isOnRoute == true && !hasNoGps

    // Null when one of them is off the line.
    private fun metersAhead(from: SeenRider, to: SeenRider): Double? {
        if (!from.isOnLine || !to.isOnLine) return null
        return placesOf(from, to).let { (a, b) -> b.alongMeters - a.alongMeters }
    }

    // Positions are some seconds old, which is hundreds of metres at speed. So both are taken at the older of the two times.
    // Somebody who stands is still there now, and an old position is no more than the last known place, to be compared with now.
    private fun placesOf(a: SeenRider, b: SeenRider): Pair<SeenPlace, SeenPlace> {
        val moment = listOf(a, b).filter { isLive(it) && !it.isStanding }.minOfOrNull { it.track.last().atMs } ?: Long.MAX_VALUE
        return a.placeAt(moment) to b.placeAt(moment)
    }

    private fun SeenRider.placeAt(atMs: Long): SeenPlace {
        val newest = track.last()
        if (isStanding || !isLive(this) || newest.atMs <= atMs) return newest
        val after = track.firstOrNull { it.atMs >= atMs } ?: return newest
        val before = track.lastOrNull { it.atMs <= atMs } ?: return after
        // Between a place on the line and one away from it nobody knows how the rider went.
        if (!before.isOnRoute || !after.isOnRoute || after.atMs == before.atMs) return after
        val share = (atMs - before.atMs).toDouble() / (after.atMs - before.atMs)
        fun between(from: Double, to: Double) = from + (to - from) * share
        val point = GeoPoint(between(before.point.latitude, after.point.latitude), between(before.point.longitude, after.point.longitude))
        return SeenPlace(atMs, point, between(before.alongMeters, after.alongMeters), isOnRoute = true)
    }

    // The reader is the measure, so that the order fits the gaps. When they are off the line, one moment for all is.
    fun order(own: SeenRider, riding: List<SeenRider>): List<SeenRider> {
        val onLine = riding.filter { it.isOnLine && (it !== own || own.hasPlace) }
        val moment = onLine.filter { isLive(it) && !it.isStanding }.minOfOrNull { it.track.last().atMs } ?: Long.MAX_VALUE
        return onLine.sortedByDescending { if (own in onLine) metersAhead(own, it) else it.placeAt(moment).alongMeters }
    }

    // Live, on the line, and no large gap to the next one ahead.
    fun together(order: List<SeenRider>): Int {
        val live = order.filter(::isLive)
        return live.withIndex().count { (i, rider) -> i == 0 || checkNotNull(metersAhead(rider, live[i - 1])) <= GroupRideRules.LARGE_GAP_METERS }
    }
}
