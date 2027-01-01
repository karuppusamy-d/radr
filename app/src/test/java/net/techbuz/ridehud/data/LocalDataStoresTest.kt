package net.techbuz.ridehud.data

import net.techbuz.ridehud.data.gpx.GpxCodec
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.data.pins.SavedPin
import net.techbuz.ridehud.data.pins.SavedPinsStore
import net.techbuz.ridehud.data.pins.SavedPlaceList
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.data.ridelog.RideLogStore
import net.techbuz.ridehud.data.ridelog.RideRecorder
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.core.protocol.RiderProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs
import kotlin.math.cos

@OptIn(ExperimentalCoroutinesApi::class)
class LocalDataStoresTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val home = GeoPoint(13.0580, 80.2540)

    private fun TestScope.pinsStore(file: File, startMs: Long = 1_000L): SavedPinsStore {
        var clock = startMs
        var nextId = 0
        return SavedPinsStore(
            file = file,
            io = UnconfinedTestDispatcher(testScheduler),
            now = { clock++ },
            idGenerator = { "pin-${nextId++}" },
        )
    }

    private fun TestScope.rideStore(file: File) = RideLogStore(file, UnconfinedTestDispatcher(testScheduler))

    @Test
    fun pinsAddRenameRemoveAndReloadFromDisk() = runTest {
        val file = File(tmp.root, "saved_pins.json")
        val store = pinsStore(file)
        store.load()
        assertTrue(store.pins.value.isEmpty())

        val first = store.add("  Home   base ", home)
        val second = store.add("   ", north(home, 200.0), SavedPin.SOURCE_SEARCH)
        val third = store.add("x".repeat(80), north(home, 400.0))

        assertEquals("Home base", first.label)
        assertEquals(SavedPinsStore.DEFAULT_LABEL, second.label)
        assertEquals(SavedPin.SOURCE_SEARCH, second.source)
        assertEquals(SavedPinsStore.MAX_LABEL_CHARS, third.label.length)
        assertEquals(listOf(third.id, second.id, first.id), store.pins.value.map { it.id })
        assertEquals(home, first.point)

        store.rename(first.id, "  Work\n place ")
        store.remove(second.id)
        store.remove("missing-id")
        store.load()

        val expected = listOf(third, first.copy(label = "Work place"))
        assertEquals(expected, store.pins.value)

        val reloaded = pinsStore(file)
        reloaded.load()
        assertEquals(expected, reloaded.pins.value)
    }

    @Test
    fun pinsSupportCustomListsAndUniqueHomeWorkRoles() = runTest {
        val file = File(tmp.root, "saved_places_lists.json")
        val store = pinsStore(file)
        store.load()
        assertEquals(SavedPlaceList.BUILT_IN.map { it.id }, store.lists.value.map { it.id })

        val custom = store.createList("Mountain Passes")
        assertNotNull(custom)
        assertNull(store.createList("   "))

        val pass = store.add("Nandi Hills", north(home, 500.0), listId = custom!!.id)
        assertEquals(custom.id, pass.listId)

        val homePin1 = store.setHomeOrWork(PinRole.HOME, "Apartment", home)
        assertEquals(PinRole.HOME, homePin1.role)
        val homePin2 = store.setHomeOrWork(PinRole.HOME, "New House", east(home, 300.0))
        assertEquals(PinRole.HOME, homePin2.role)
        assertEquals(1, store.pins.value.count { it.role == PinRole.HOME })

        store.setPinRole(pass.id, PinRole.WORK)
        assertEquals(PinRole.WORK, store.pins.value.first { it.id == pass.id }.role)

        store.deleteList(custom.id)
        assertFalse(store.lists.value.any { it.id == custom.id })
        // Deleting a custom list moves its places back to Favorites instead of deleting them.
        assertEquals(SavedPlaceList.FAVORITES_ID, store.pins.value.first { it.id == pass.id }.listId)

        val reloaded = pinsStore(file)
        reloaded.load()
        assertEquals(store.pins.value, reloaded.pins.value)
        assertEquals(store.lists.value, reloaded.lists.value)
    }

    @Test
    fun pinsLoadLazilyOnFirstAccess() = runTest {
        val file = File(tmp.root, "saved_pins.json")
        val writer = pinsStore(file)
        writer.add("Cafe", home)

        val reader = pinsStore(file)
        val flow = reader.pins
        advanceUntilIdle()
        assertEquals(listOf("Cafe"), flow.value.map { it.label })
    }

    @Test
    fun pinsAddAllSkipsDuplicatesAndInvalidCoordinates() = runTest {
        val store = pinsStore(File(tmp.root, "saved_pins.json"))
        store.add("Home", GeoPoint(13.0500001, 80.25))

        val added = store.addAll(
            listOf(
                "Home again" to GeoPoint(13.05000014, 80.2500004),
                "Fuel" to GeoPoint(1.0, 2.0),
                "Fuel twice" to GeoPoint(1.0, 2.0),
                "Too far north" to GeoPoint(91.0, 0.0),
                "Too far east" to GeoPoint(0.0, 180.5),
                "Not a number" to GeoPoint(Double.NaN, 0.0),
                "Infinite" to GeoPoint(0.0, Double.POSITIVE_INFINITY),
                "Harbour" to GeoPoint(-33.8568, 151.2153),
            ),
            SavedPin.SOURCE_GPX,
        )

        assertEquals(2, added)
        assertEquals(listOf("Fuel", "Harbour", "Home"), store.pins.value.map { it.label })
        assertEquals(SavedPin.SOURCE_GPX, store.pins.value.first().source)
        assertEquals(0, store.addAll(listOf("Fuel" to GeoPoint(1.0, 2.0)), SavedPin.SOURCE_GPX))

        val rejected = runCatching { store.add("Nowhere", GeoPoint(-91.0, 0.0)) }.exceptionOrNull()
        assertTrue(rejected is IllegalArgumentException)
        assertEquals(3, store.pins.value.size)
    }

    @Test
    fun pinsAreCappedDroppingOldest() = runTest {
        val store = pinsStore(File(tmp.root, "saved_pins.json"))
        val batch = (0 until 498).map { "b$it" to GeoPoint(10.0 + it * 0.001, 20.0) }
        assertEquals(498, store.addAll(batch, SavedPin.SOURCE_GPX))
        repeat(5) { store.add("s$it", GeoPoint(-10.0 - it * 0.001, 20.0)) }

        val labels = store.pins.value.map { it.label }
        assertEquals(SavedPinsStore.MAX_PINS, labels.size)
        assertEquals(listOf("s4", "s3", "s2", "s1", "s0", "b0"), labels.take(6))
        assertTrue("b494" in labels)
        assertFalse(labels.any { it == "b495" || it == "b496" || it == "b497" })

        val bulk = pinsStore(File(tmp.root, "bulk.json"))
        val many = (0 until 600).map { "p$it" to GeoPoint(0.0, it * 0.001) }
        assertEquals(SavedPinsStore.MAX_PINS, bulk.addAll(many, SavedPin.SOURCE_GPX))
        assertEquals(SavedPinsStore.MAX_PINS, bulk.pins.value.size)

        val own = pinsStore(File(tmp.root, "own.json"))
        own.add("Home", GeoPoint(-10.0, 20.0))
        assertEquals(SavedPinsStore.MAX_PINS - 1, own.addAll(many, SavedPin.SOURCE_GPX))
        assertEquals("Home", own.pins.value.last().label)
        assertEquals(0, own.addAll(listOf("Late" to GeoPoint(-11.0, 20.0)), SavedPin.SOURCE_GPX))
        own.setPinRole(own.pins.value.last().id, PinRole.HOME)
        own.add("One more", GeoPoint(-12.0, 20.0))
        assertEquals(SavedPinsStore.MAX_PINS, own.pins.value.size)
        assertEquals(listOf("One more", "Home"), own.pins.value.let { listOf(it.first().label, it.last().label) })
    }

    @Test
    fun corruptOrMissingPinsFileYieldsEmptyList() = runTest {
        val missing = pinsStore(File(tmp.root, "absent/saved_pins.json"))
        missing.load()
        missing.load()
        assertTrue(missing.pins.value.isEmpty())

        val file = File(tmp.root, "saved_pins.json")
        file.writeText("{\"version\":1,\"pins\":[{\"id\":")
        val store = pinsStore(file)
        store.load()
        assertTrue(store.pins.value.isEmpty())
        assertTrue(File(tmp.root, "saved_pins.json.corrupt").isFile)

        store.add("Fresh start", home)
        val reloaded = pinsStore(file)
        reloaded.load()
        assertEquals(listOf("Fresh start"), reloaded.pins.value.map { it.label })
        assertFalse(File(tmp.root, "saved_pins.json.tmp").exists())
    }

    @Test
    fun rideLogAddRemoveLimitAndReload() = runTest {
        val file = File(tmp.root, "ride_log.json")
        val store = rideStore(file)
        store.add(rideEntry("a", startedAt = 2_000L))
        store.add(rideEntry("b", startedAt = 3_000L))
        store.add(rideEntry("c", startedAt = 1_000L))
        assertEquals(listOf("b", "a", "c"), store.entries.value.map { it.id })

        store.remove("a")
        store.add(rideEntry("b", startedAt = 3_000L, distance = 999))
        assertEquals(listOf("b", "c"), store.entries.value.map { it.id })
        assertEquals(999, store.entries.value.first().distanceMeters)

        val reloaded = rideStore(file)
        reloaded.load()
        assertEquals(store.entries.value, reloaded.entries.value)

        val capped = rideStore(File(tmp.root, "capped.json"))
        repeat(RideLogStore.MAX_ENTRIES + 5) { capped.add(rideEntry("r$it", startedAt = it * 1_000L)) }
        val ids = capped.entries.value.map { it.id }
        assertEquals(RideLogStore.MAX_ENTRIES, ids.size)
        assertEquals("r${RideLogStore.MAX_ENTRIES + 4}", ids.first())
        assertFalse("r4" in ids)
        assertTrue("r5" in ids)
    }

    @Test
    fun corruptRideLogYieldsEmptyList() = runTest {
        val file = File(tmp.root, "ride_log.json")
        file.writeText("not json at all")
        val store = rideStore(file)
        store.load()
        assertTrue(store.entries.value.isEmpty())
        store.add(rideEntry("after", startedAt = 1L))
        assertEquals(listOf("after"), store.entries.value.map { it.id })
    }

    @Test
    fun recorderIgnoresJitterUnderFiveMeters() {
        val recorder = RideRecorder(now = { 0L }, idGenerator = { "ride" })
        recorder.start(RiderProfile.BICYCLE, "Beach")
        val p0 = home
        recorder.onFix(p0)
        recorder.onFix(north(p0, 2.0))
        recorder.onFix(east(p0, 3.0))
        recorder.onFix(north(p0, -4.0))
        val p1 = north(p0, 60.0)
        recorder.onFix(p1)
        recorder.onFix(east(p1, 4.5))
        val p2 = north(p1, 60.0)
        recorder.onFix(p2)

        val entry = recorder.finish()
        assertNotNull(entry)
        entry!!
        assertEquals(3, entry.pointCount)
        assertEquals(120, entry.distanceMeters)
        assertEquals(3, entry.trackPoints().size)
    }

    @Test
    fun recorderAccumulatesHaversineDistance() {
        var clock = 1_000_000L
        val recorder = RideRecorder(now = { clock }, idGenerator = { "ride-1" })
        recorder.onFix(north(home, -500.0))
        recorder.start(RiderProfile.MOTORCYCLE, "  Marina Beach ")
        assertTrue(recorder.isRecording)

        val path = ArrayList<GeoPoint>()
        var current = home
        for (i in 0 until 100) {
            path += current
            current = if (i % 2 == 0) north(current, 10.0 + i % 7) else east(current, 15.0 + i % 5)
        }
        path.forEach(recorder::onFix)
        clock += 125_500L

        val entry = recorder.finish()!!
        val expected = path.zipWithNext { a, b -> ReplayNavigationEngine.haversineMeters(a, b) }.sum()
        assertTrue(abs(entry.distanceMeters - expected) <= expected * 0.01)
        assertEquals(100, entry.pointCount)
        assertEquals(125, entry.durationSeconds)
        assertEquals("ride-1", entry.id)
        assertEquals("Marina Beach", entry.destinationLabel)
        assertEquals(RiderProfile.MOTORCYCLE, entry.riderProfile)
        assertEquals(1_000_000L, entry.startedAtEpochMs)
        val decoded = entry.trackPoints()
        assertEquals(path.size, decoded.size)
        path.zip(decoded).forEach { (a, b) ->
            assertEquals(a.latitude, b.latitude, 1e-5)
            assertEquals(a.longitude, b.longitude, 1e-5)
        }
        assertFalse(recorder.isRecording)
    }

    @Test
    fun recorderReturnsNullForShortRidesAndSecondFinish() {
        val recorder = RideRecorder()
        assertNull(recorder.finish())

        recorder.start(RiderProfile.MOTORCYCLE, "Corner shop")
        recorder.onFix(home)
        recorder.onFix(north(home, 20.0))
        recorder.onFix(north(home, 40.0))
        assertNull(recorder.finish())
        assertFalse(recorder.isRecording)

        recorder.start(RiderProfile.MOTORCYCLE, "Single fix")
        recorder.onFix(home)
        assertNull(recorder.finish())

        recorder.start(RiderProfile.MOTORCYCLE, "Real ride")
        recorder.onFix(home)
        recorder.onFix(north(home, 80.0))
        assertNotNull(recorder.finish())
        assertNull(recorder.finish())
        recorder.onFix(north(home, 500.0))
        assertNull(recorder.finish())
    }

    @Test
    fun recorderDecimatesLongTracksAndKeepsDistance() {
        val recorder = RideRecorder()
        recorder.start(RiderProfile.BICYCLE, "Long haul")
        val path = ArrayList<GeoPoint>(12_000)
        var current = home
        repeat(12_000) {
            path += current
            current = north(current, 6.0)
        }
        path.forEach(recorder::onFix)

        val entry = recorder.finish()!!
        val expected = path.zipWithNext { a, b -> ReplayNavigationEngine.haversineMeters(a, b) }.sum()
        assertTrue(entry.pointCount < RideRecorder.MAX_TRACK_POINTS)
        assertTrue(abs(entry.distanceMeters - expected) <= expected * 0.01)
        val decoded = entry.trackPoints()
        assertEquals(entry.pointCount, decoded.size)
        assertEquals(path.first().latitude, decoded.first().latitude, 1e-5)
        assertEquals(path.last().latitude, decoded.last().latitude, 1e-5)
    }

    @Test
    fun malformedTrackDecodesToEmptyList() {
        assertTrue(rideEntry("x", startedAt = 0L).copy(encodedTrack = null).trackPoints().isEmpty())
        assertTrue(rideEntry("y", startedAt = 0L).copy(encodedTrack = "\u0001\u0002").trackPoints().isEmpty())
    }

    @Test
    fun pinsReloadDeduplicatesHomeAndWorkRolesKeepingNewest() = runTest {
        val file = File(tmp.root, "dup_roles.json")
        file.writeText(
            """
            {
              "version": 2,
              "pins": [
                {"id":"old-home","label":"Old Home","latitude":13.01,"longitude":80.21,"createdAtEpochMs":1000,"role":"HOME"},
                {"id":"new-home","label":"New Home","latitude":13.02,"longitude":80.22,"createdAtEpochMs":2000,"role":"HOME"},
                {"id":"old-work","label":"Old Work","latitude":13.03,"longitude":80.23,"createdAtEpochMs":1500,"role":"WORK"},
                {"id":"new-work","label":"New Work","latitude":13.04,"longitude":80.24,"createdAtEpochMs":2500,"role":"WORK"}
              ]
            }
            """.trimIndent(),
        )
        val store = pinsStore(file)
        store.load()

        val byId = store.pins.value.associateBy { it.id }
        assertEquals(PinRole.HOME, byId.getValue("new-home").role)
        assertEquals(PinRole.NONE, byId.getValue("old-home").role)
        assertEquals(PinRole.WORK, byId.getValue("new-work").role)
        assertEquals(PinRole.NONE, byId.getValue("old-work").role)
    }

    @Test
    fun rideLogRemembersThatOlderRidesWereDropped() = runTest {
        val file = File(tmp.root, "dropped.json")
        val store = RideLogStore(file, UnconfinedTestDispatcher(testScheduler))
        repeat(RideLogStore.MAX_ENTRIES) { store.add(rideEntry("r$it", startedAt = 1_000L + it)) }
        assertNull("nothing is missing from a log that is just full", store.droppedThroughEpochMs.value)

        store.add(rideEntry("newest", startedAt = 9_000L))
        assertEquals(1_000L, store.droppedThroughEpochMs.value)
        store.remove("newest")

        val reloaded = RideLogStore(file, UnconfinedTestDispatcher(testScheduler))
        reloaded.load()
        assertEquals("deleting a ride does not bring the dropped one back", 1_000L, reloaded.droppedThroughEpochMs.value)
    }

    @Test
    fun aFullRideLogFromAnOlderVersionCountsAsPossiblyIncomplete() = runTest {
        val file = File(tmp.root, "old_full.json")
        val rows = (0 until RideLogStore.MAX_ENTRIES).joinToString(",") {
            """{"id":"r$it","startedAtEpochMs":${5_000 + it},"endedAtEpochMs":${6_000 + it},"distanceMeters":100,"durationSeconds":1,"riderProfile":"BICYCLE","destinationLabel":"x"}"""
        }
        file.writeText("""{"version":1,"entries":[$rows]}""")
        val store = RideLogStore(file, UnconfinedTestDispatcher(testScheduler))
        store.load()

        assertEquals(RideLogStore.MAX_ENTRIES, store.entries.value.size)
        assertEquals(5_000L, store.droppedThroughEpochMs.value)
    }

    @Test
    fun rideJournalIsKeptWithItsRideAndLeavesWithIt() = runTest {
        val file = File(tmp.root, "journal.json")
        val store = RideLogStore(file, UnconfinedTestDispatcher(testScheduler))
        store.add(rideEntry("a", startedAt = 1_000L))
        store.add(rideEntry("b", startedAt = 2_000L))

        assertTrue(store.setJournal("a", "  Wet road \n", listOf(" #Rain", "rain", "Night  ride", "#")))
        assertFalse(store.setJournal("gone", "x", emptyList()))

        val reloaded = RideLogStore(file, UnconfinedTestDispatcher(testScheduler))
        reloaded.load()
        val ride = reloaded.entries.value.single { it.id == "a" }
        assertEquals("Wet road", ride.note)
        assertEquals(listOf("Rain", "Night ride"), ride.tags)
        assertEquals("the ride itself is unchanged", rideEntry("a", startedAt = 1_000L), ride.copy(note = "", tags = emptyList()))
        assertEquals(rideEntry("b", startedAt = 2_000L), reloaded.entries.value.first())
        assertFalse(GpxCodec.exportRide(ride).let { it.contains("Wet road") || it.contains("Rain") })

        reloaded.remove("a")
        assertFalse(file.readText().contains("Wet road"))
    }

    @Test
    fun ridesWithoutAJournalStillLoad() = runTest {
        val file = File(tmp.root, "before_journal.json")
        file.writeText("""{"version":1,"entries":[{"id":"r","startedAtEpochMs":1,"endedAtEpochMs":2,"distanceMeters":100,"durationSeconds":1,"riderProfile":"BICYCLE","destinationLabel":"x"}]}""")
        val store = RideLogStore(file, UnconfinedTestDispatcher(testScheduler))
        store.load()

        val ride = store.entries.value.single()
        assertEquals("" to emptyList<String>(), ride.note to ride.tags)
    }

    private fun rideEntry(id: String, startedAt: Long, distance: Int = 1_200) = RideLogEntry(
        id = id,
        startedAtEpochMs = startedAt,
        endedAtEpochMs = startedAt + 600_000L,
        distanceMeters = distance,
        durationSeconds = 600,
        riderProfile = RiderProfile.MOTORCYCLE,
        destinationLabel = "Ride $id",
        encodedTrack = "_p~iF~ps|U_ulLnnqC",
        pointCount = 2,
    )

    private fun north(from: GeoPoint, meters: Double) = GeoPoint(from.latitude + meters / METERS_PER_DEGREE, from.longitude)

    private fun east(from: GeoPoint, meters: Double) =
        GeoPoint(from.latitude, from.longitude + meters / (METERS_PER_DEGREE * cos(Math.toRadians(from.latitude))))

    private companion object {
        const val METERS_PER_DEGREE = 111_194.93
    }
}
