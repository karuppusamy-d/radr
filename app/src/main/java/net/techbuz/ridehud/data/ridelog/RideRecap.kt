package net.techbuz.ridehud.data.ridelog

import net.techbuz.ridehud.core.protocol.RiderProfile
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

data class RideTotals(val rides: Int = 0, val distanceMeters: Long = 0, val seconds: Long = 0) {
    operator fun plus(ride: RideLogEntry) = RideTotals(rides + 1, distanceMeters + ride.distanceMeters, seconds + ride.durationSeconds)
    operator fun plus(other: RideTotals) = RideTotals(rides + other.rides, distanceMeters + other.distanceMeters, seconds + other.seconds)
}

data class RideRecap(val motorcycle: RideTotals, val bicycle: RideTotals, val mayMissRides: Boolean) {
    val all: RideTotals get() = motorcycle + bicycle
}

private fun monthOf(epochMs: Long, zone: ZoneId): YearMonth = YearMonth.from(Instant.ofEpochMilli(epochMs).atZone(zone))

// A ride belongs to the month it started in, on the rider's own calendar.
fun recapOf(rides: List<RideLogEntry>, month: YearMonth, zone: ZoneId, droppedThroughEpochMs: Long?): RideRecap {
    val (bicycle, motorcycle) = rides.filter { monthOf(it.startedAtEpochMs, zone) == month }.partition { it.riderProfile == RiderProfile.BICYCLE }
    return RideRecap(
        motorcycle = motorcycle.fold(RideTotals(), RideTotals::plus),
        bicycle = bicycle.fold(RideTotals(), RideTotals::plus),
        mayMissRides = droppedThroughEpochMs != null && month <= monthOf(droppedThroughEpochMs, zone),
    )
}

// Every month from the first ride to now, so a month without rides can be opened too.
fun recapMonths(rides: List<RideLogEntry>, nowEpochMs: Long, zone: ZoneId): List<YearMonth> {
    val current = monthOf(nowEpochMs, zone)
    val times = rides.map { monthOf(it.startedAtEpochMs, zone) }
    val first = minOf(times.minOrNull() ?: current, current)
    val last = maxOf(times.maxOrNull() ?: current, current)
    return generateSequence(first) { it.plusMonths(1) }.takeWhile { it <= last }.toList()
}
