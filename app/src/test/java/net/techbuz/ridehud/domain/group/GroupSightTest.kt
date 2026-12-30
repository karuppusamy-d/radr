package net.techbuz.ridehud.domain.group

import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_798_000_000_000L

class GroupSightTest {
    // One straight road to the north, so metres along it are also metres on the ground.
    private fun place(alongMeters: Double, agoMs: Long = 0, isOnRoute: Boolean = true) =
        SeenPlace(NOW - agoMs, GeoPoint(13.0 + alongMeters / 111_195.0, 80.0), alongMeters, isOnRoute)

    // Rode at [kmh] with a fix every [everyMs], the last one [agoMs] ago and at [alongMeters].
    private fun rider(
        number: Int, alongMeters: Double, kmh: Double = 0.0, agoMs: Long = 0, everyMs: Long = 10_000, isStanding: Boolean = false, isOnRoute: Boolean = true,
        hasNoGps: Boolean = false, stage: RiderStage = RiderStage.RIDING,
    ): SeenRider {
        val track = (0L until 60_000L step everyMs).map { back -> place(alongMeters - kmh / 3.6 * back / 1_000, agoMs + back, isOnRoute) }.reversed()
        return SeenRider(number, stage, NOW - agoMs, track, isStanding, hasNoGps)
    }

    private fun own(alongMeters: Double, kmh: Double = 0.0, agoMs: Long = 0, isOnRoute: Boolean = true) = SeenRider(0, RiderStage.RIDING, NOW, rider(0, alongMeters, kmh, agoMs, 1_000, isOnRoute = isOnRoute).track)

    private fun sight(own: SeenRider, vararg others: SeenRider, isConnected: Boolean = true) = GroupSight.of(own, others.toList(), NOW, isConnected)

    private fun gap(own: SeenRider, other: SeenRider) = sight(own, other).riders.single().gap

    @Test
    fun twoMovingRidersAreComparedAtTheSameMoment() {
        // Both at 80 km/h, 100 m apart. The position of the other is 9 s old, so they have ridden 200 m since.
        assertEquals(RiderGap.Along(100), gap(own(5_000.0, 80.0), rider(1, 5_100.0 - 200, 80.0, agoMs = 9_000)))
        assertEquals(RiderGap.Along(-100), gap(own(5_000.0, 80.0), rider(1, 4_900.0 - 200, 80.0, agoMs = 9_000)))
        // The own position can be the older one, as in a tunnel.
        assertEquals(RiderGap.Along(100), gap(own(5_000.0 - 400, 80.0, agoMs = 18_000), rider(1, 5_100.0, 80.0)))
    }

    @Test
    fun atARedLightTheGapIsWhatItIsNow() {
        // The other one stands since long before their last record, and this rider comes closer.
        assertEquals(RiderGap.Along(100), gap(own(5_000.0, 80.0), rider(1, 5_100.0, agoMs = 29_000, isStanding = true)))
        // Both stand.
        assertEquals(RiderGap.Along(50), gap(own(5_050.0), rider(1, 5_100.0, agoMs = 29_000, isStanding = true)))
        // The other one has just come to a stop, and where they rode before does not matter any more.
        val stopped = SeenRider(1, RiderStage.RIDING, NOW, listOf(place(4_900.0, 11_000), place(5_100.0)), isStanding = true)
        assertEquals(RiderGap.Along(100), gap(own(5_000.0, agoMs = 5_000), stopped))
    }

    @Test
    fun anOldPositionIsComparedWithNow() {
        val other = rider(1, 5_000.0, 80.0, agoMs = 45_001)
        assertEquals(RiderGap.Along(-1_000), gap(own(6_000.0, 80.0), other))
        // One millisecond younger it is still live, and both are taken at its time.
        assertEquals(RiderGap.Along(0), gap(own(6_000.0, 80.0), rider(1, 5_000.0, 80.0, agoMs = 45_000)))
    }

    @Test
    fun awayFromTheLineThereIsADistanceAndNoOrder() {
        val away = sight(own(5_000.0), rider(1, 5_000.0 + 1_200, isOnRoute = false), rider(2, 4_000.0))
        assertEquals(listOf(RiderGap.Straight(1_200), RiderGap.Along(-1_000)), away.riders.map { it.gap })
        assertEquals(listOf(0, 2), away.order)
        // The reader is the one who has left it. The others keep their order among each other.
        val left = sight(own(5_000.0, isOnRoute = false), rider(1, 4_000.0), rider(2, 6_000.0))
        assertEquals(listOf(RiderGap.Straight(1_000), RiderGap.Straight(1_000)), left.riders.map { it.gap })
        assertEquals(listOf(2, 1), left.order)
    }

    @Test
    fun comingBackToTheLineIsNotSmoothedOver() {
        // Between the last place away and the first one on it nobody knows how the rider went.
        val back = SeenRider(1, RiderStage.RIDING, NOW, listOf(place(1_000.0, 10_000, isOnRoute = false), place(5_000.0)))
        assertEquals(RiderGap.Along(100), gap(own(5_000.0 - 100, agoMs = 5_000), back))
    }

    @Test
    fun everyReasonWithoutAGapHasItsName() {
        val own = own(5_000.0)
        assertEquals(RiderGap.None(NoGap.NOT_STARTED), gap(own, SeenRider(1, RiderStage.NOT_STARTED)))
        assertEquals(RiderGap.None(NoGap.ARRIVED), gap(own, rider(1, 9_000.0, stage = RiderStage.ARRIVED)))
        assertEquals(RiderGap.None(NoGap.NO_POSITION), gap(own, SeenRider(1, RiderStage.RIDING)))
        assertEquals(RiderGap.None(NoGap.NO_GPS), gap(own, rider(1, 4_000.0, hasNoGps = true)))
        val other = rider(1, 4_000.0)
        assertEquals(RiderGap.None(NoGap.NO_OWN_POSITION), gap(SeenRider(0, RiderStage.RIDING, NOW), other))
        assertEquals(RiderGap.None(NoGap.NO_OWN_POSITION), gap(own(5_000.0, agoMs = 45_001), other))
        assertEquals("up to 45 s the own position still counts", RiderGap.Along(-1_000), gap(own(5_000.0, agoMs = 45_000), rider(1, 4_000.0, agoMs = 45_000)))
        assertEquals("a rider without directions has no place", RiderGap.None(NoGap.NO_OWN_POSITION), gap(SeenRider(0, RiderStage.NOT_STARTED, NOW), other))
    }

    @Test
    fun onlyRidersHaveAFreshness() {
        fun freshness(rider: SeenRider, isConnected: Boolean = true) = sight(own(0.0), rider, isConnected = isConnected).riders.single().freshness
        assertEquals(Freshness.LIVE, freshness(rider(1, 0.0, agoMs = 45_000)))
        assertEquals(Freshness.NO_UPDATE, freshness(rider(1, 0.0, agoMs = 45_001)))
        assertEquals(Freshness.LOST_CONTACT, freshness(rider(1, 0.0, agoMs = 180_001)))
        assertEquals(Freshness.NO_UPDATE, freshness(rider(1, 0.0, agoMs = 180_001), isConnected = false))
        assertEquals("no GPS indoors, but still in contact", Freshness.LIVE, freshness(rider(1, 0.0, hasNoGps = true)))
        assertNull(freshness(SeenRider(1, RiderStage.RIDING)))
        assertNull("who has arrived is not lost", freshness(rider(1, 0.0, agoMs = 600_000, stage = RiderStage.ARRIVED)))
    }

    @Test
    fun theOrderFitsTheGaps() {
        val group = sight(own(5_000.0, 60.0), rider(1, 4_900.0, 60.0, agoMs = 8_000), rider(2, 5_200.0, 60.0), rider(3, 4_000.0, isStanding = true), rider(4, 3_000.0, agoMs = 100_000))
        assertEquals(listOf(2, 1, 0, 3, 4), group.order)
        assertEquals(listOf(50, 200, -1_000, -2_000), group.riders.map { (it.gap as RiderGap.Along).meters })
    }

    @Test
    fun togetherNeedsEveryoneCloseAndLive() {
        fun together(vararg others: SeenRider) = sight(own(5_000.0), *others).let { it.together to it.riding }
        assertEquals(3 to 3, together(rider(1, 5_500.0), rider(2, 4_500.0)))
        assertEquals("501 m to the next one ahead", 2 to 3, together(rider(1, 5_500.0), rider(2, 4_499.0)))
        assertEquals("a chain can be long", 4 to 4, together(rider(1, 5_500.0), rider(2, 4_500.0), rider(3, 4_000.0)))
        assertEquals("away from the line", 1 to 2, together(rider(1, 5_000.0, isOnRoute = false)))
        assertEquals("no GPS", 1 to 2, together(rider(1, 5_000.0, hasNoGps = true)))
        assertEquals("no update", 1 to 2, together(rider(1, 5_000.0, agoMs = 45_001)))
        assertEquals("never heard", 1 to 2, together(SeenRider(1, RiderStage.RIDING)))
        assertEquals("who has not started or has arrived does not count", 1 to 1, together(SeenRider(1, RiderStage.NOT_STARTED), rider(2, 5_000.0, stage = RiderStage.ARRIVED)))
        assertEquals("the one with an old position is in between and does not close the gap", 1 to 3, together(rider(1, 5_400.0, agoMs = 60_000), rider(2, 5_800.0)))
    }

    @Test
    fun aWholeGroupOnARoadThatIsRiddenOutAndBack() {
        // 3 km to the north and the same road home. Six riders 300 m apart, and the first is on the way back while the last still rides out.
        val line = RouteLine(listOf(GeoPoint(13.0, 80.0), GeoPoint(13.0 + 3_000 / 111_195.0, 80.0), GeoPoint(13.0, 80.0)))
        val tracks = List(6) { mutableListOf<SeenPlace>() }
        val progress = List(6) { GroupProgress(line) }
        for (second in 0..300) {
            for (n in 0..5) {
                val along = second * 15.0 - n * 300
                if (along < 0) continue
                val north = if (along <= 3_000) along else 6_000 - along
                val here = GeoPoint(13.0 + north / 111_195.0, 80.0)
                val match = progress[n].locate(here)
                tracks[n] += SeenPlace(NOW + second * 1_000L, here, progress[n].alongMeters ?: continue, isOnRoute = match != null)
            }
            if (second < 110 || second % 10 != 0) continue
            val seen = tracks.mapIndexed { n, track -> SeenRider(n, RiderStage.RIDING, track.last().atMs, track.takeLast(60)) }
            val sight = GroupSight.of(seen[2], seen - seen[2], NOW + second * 1_000L, isConnected = true)
            assertEquals("at $second s", (0..5).toList(), sight.order)
            assertEquals("at $second s", listOf(600, 300, -300, -600, -900), sight.riders.map { (it.gap as RiderGap.Along).meters })
            assertEquals("at $second s", 6, sight.together)
        }
    }

    @Test
    fun aRiderWhoTurnsBackComesCloserAlongTheLine() {
        val line = RouteLine(listOf(GeoPoint(13.0, 80.0), GeoPoint(13.0 + 9_000 / 111_195.0, 80.0)))
        val progress = GroupProgress(line, 5_000.0)
        val track = (0..60).map { second ->
            val north = 5_000 - second * 10.0
            val here = GeoPoint(13.0 + north / 111_195.0, 80.0)
            val match = progress.locate(here)
            SeenPlace(NOW - 60_000 + second * 1_000, here, checkNotNull(progress.alongMeters), match != null)
        }
        val seen = SeenRider(1, RiderStage.RIDING, NOW, track)
        assertTrue(track.all { it.isOnRoute })
        assertEquals(RiderGap.Along(400), gap(own(4_000.0), seen))
    }

    @Test
    fun aLoopHasTheSamePlaceTwiceAndOneGap() {
        // A square of 4 km that ends where it began. The first is almost round, the last has just left.
        fun at(north: Double, east: Double) = GeoPoint(13.0 + north / 111_195.0, 80.0 + east / (111_195.0 * kotlin.math.cos(Math.toRadians(13.0))))
        val line = RouteLine(listOf(at(0.0, 0.0), at(1_000.0, 0.0), at(1_000.0, 1_000.0), at(0.0, 1_000.0), at(0.0, 0.0)))
        val first = GroupProgress(line)
        for (meters in 0..3_950 step 10) first.locate(line.pointAt(meters.toDouble()))
        val last = GroupProgress(line)
        for (meters in 0..60 step 10) last.locate(line.pointAt(meters.toDouble()))
        fun seen(number: Int, progress: GroupProgress) = checkNotNull(progress.alongMeters).let { SeenRider(number, RiderStage.RIDING, NOW, listOf(SeenPlace(NOW, line.pointAt(it), it, true))) }
        assertEquals("not the 110 m between them", RiderGap.Along(3_900), gap(seen(0, last), seen(1, first)))
    }
}
