package net.techbuz.ridehud.data

import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.data.ridelog.RideTotals
import net.techbuz.ridehud.data.ridelog.recapMonths
import net.techbuz.ridehud.data.ridelog.recapOf
import net.techbuz.ridehud.core.protocol.RiderProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

class RideRecapTest {
    private val chennai = ZoneId.of("Asia/Kolkata")
    private val march = YearMonth.of(2026, 3)

    private fun at(text: String, zone: ZoneId = chennai) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun ride(start: String, meters: Int, seconds: Int, profile: RiderProfile = RiderProfile.MOTORCYCLE) =
        RideLogEntry(start, at(start), at(start) + seconds * 1_000L, meters, seconds, profile, "x")

    @Test
    fun addsUpTheChosenMonthAndSplitsItByVehicle() {
        val rides = listOf(
            ride("2026-03-31T23:59:59", 12_000, 1_800),
            ride("2026-03-10T08:00:00", 30_000, 3_600),
            ride("2026-03-01T00:00:00", 5_000, 1_200, RiderProfile.BICYCLE),
            ride("2026-02-28T23:59:59", 99_000, 9_000),
            ride("2026-04-01T00:00:00", 99_000, 9_000),
            ride("2025-03-10T08:00:00", 99_000, 9_000),
        )

        val recap = recapOf(rides, march, chennai, null)

        assertEquals(RideTotals(2, 42_000, 5_400), recap.motorcycle)
        assertEquals(RideTotals(1, 5_000, 1_200), recap.bicycle)
        assertEquals(RideTotals(3, 47_000, 6_600), recap.all)
        assertFalse(recap.mayMissRides)
    }

    @Test
    fun theMonthFollowsTheRidersOwnClock() {
        val lateNight = listOf(ride("2026-04-01T02:00:00", 1_000, 60))

        assertEquals(0, recapOf(lateNight, march, chennai, null).all.rides)
        assertEquals(1, recapOf(lateNight, march, ZoneId.of("UTC"), null).all.rides)
    }

    @Test
    fun aMonthWithoutRidesIsZeroAndLargeTotalsDoNotOverflow() {
        assertEquals(RideTotals(), recapOf(emptyList(), march, chennai, null).all)
        val huge = List(3) { ride("2026-03-10T08:00:00", Int.MAX_VALUE, Int.MAX_VALUE) }
        assertEquals(3L * Int.MAX_VALUE, recapOf(huge, march, chennai, null).all.distanceMeters)
    }

    @Test
    fun saysWhenOlderRidesWereDropped() {
        val dropped = at("2026-03-05T10:00:00")

        assertTrue(recapOf(emptyList(), march.minusMonths(1), chennai, dropped).mayMissRides)
        assertTrue(recapOf(emptyList(), march, chennai, dropped).mayMissRides)
        assertFalse(recapOf(emptyList(), march.plusMonths(1), chennai, dropped).mayMissRides)
    }

    @Test
    fun offersEveryMonthFromTheFirstRideToNow() {
        val now = at("2026-03-15T12:00:00")

        assertEquals(listOf(march), recapMonths(emptyList(), now, chennai))
        assertEquals(
            listOf(YearMonth.of(2025, 12), YearMonth.of(2026, 1), YearMonth.of(2026, 2), march),
            recapMonths(listOf(ride("2025-12-31T10:00:00", 1, 1)), now, chennai),
        )
        assertEquals("a wrong clock hides no ride", march.plusMonths(1), recapMonths(listOf(ride("2026-04-02T10:00:00", 1, 1)), now, chennai).last())
    }
}
