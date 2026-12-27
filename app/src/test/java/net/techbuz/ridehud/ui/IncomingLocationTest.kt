package net.techbuz.ridehud.ui

import android.app.Application
import android.content.Context
import net.techbuz.ridehud.data.gpx.GpxTrip
import net.techbuz.ridehud.isFromAnotherApp
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.domain.navigation.RouteStop
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class IncomingLocationTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val place = SharedLocation.Place(SharedPoint(GeoPoint(13.0827, 80.2707)))
    private fun fix(point: GeoPoint, at: Long) = LocationFix(point, horizontalAccuracyMeters = 5.0, speedMetersPerSecond = 0.0, bearingDegrees = null, timestampEpochMs = at)
    private val all = listOf(place, SharedLocation.Named("Marina"), SharedLocation.ShortLink, SharedLocation.Unreadable)

    @Test
    fun `a locked ride waits before asking anything`() {
        for (shared in all) {
            assertEquals(IncomingStep.WAIT_UNTIL_STOPPED, incomingStep(shared, locked = true, navigating = true))
        }
        assertEquals(false, ShareChecks(locked = true, ready = true, usesTrial = false).mayAsk)
        assertEquals(true, ShareChecks(locked = false, ready = true, usesTrial = false).mayAsk)
    }

    @Test
    fun `a share during an unlocked ride asks before ending it`() {
        assertEquals(IncomingStep.ASK_ABOUT_RIDE, incomingStep(place, locked = false, navigating = true))
        assertEquals(IncomingStep.ASK_ABOUT_RIDE, incomingStep(SharedLocation.Named("Marina"), locked = false, navigating = true))
    }

    @Test
    fun `without a ride a share goes straight to the place or the reason it cannot open`() {
        assertEquals(
            listOf(IncomingStep.OPEN, IncomingStep.OPEN, IncomingStep.EXPLAIN_SHORT_LINK, IncomingStep.SAY_UNREADABLE),
            all.map { incomingStep(it, locked = false, navigating = false) },
        )
        assertEquals(IncomingStep.NONE, incomingStep(null, locked = false, navigating = false))
    }

    @Test
    fun `a share waits until it is known what planning costs, and locked rides still wait`() {
        for (shared in all) assertEquals(IncomingStep.NONE, incomingStep(shared, locked = false, navigating = false, ready = false))
        assertEquals(IncomingStep.WAIT_UNTIL_STOPPED, incomingStep(place, locked = true, navigating = true, ready = false))
    }

    @Test
    fun `asks before a shared place spends a free online request`() {
        assertEquals(IncomingStep.ASK_BEFORE_PLANNING, incomingStep(place, locked = false, navigating = false, usesTrial = true))
        assertEquals(IncomingStep.ASK_ABOUT_RIDE, incomingStep(place, locked = false, navigating = true, usesTrial = true))
        // A name is only looked up in the downloaded maps.
        assertEquals(IncomingStep.OPEN, incomingStep(SharedLocation.Named("Marina"), locked = false, navigating = false, usesTrial = true))
    }

    @Test
    fun `says which shared stops were left out`() {
        assertEquals(null, leftOutStops(context, place.copy(stops = List(8) { place.destination })))
        assertEquals("1 stop was left out, because the link does not say where it is.", leftOutStops(context, place.copy(skippedStops = 1)))
        assertEquals("RideHud plans up to 8 stops, so the others were left out.", leftOutStops(context, place.copy(stops = List(9) { place.destination })))
    }

    @Test
    fun `a GPX file says that its line is not followed`() {
        val end = SharedPoint(GeoPoint(13.0827, 80.2707), "Hill")
        val stop = RouteStop(GeoPoint(13.0, 80.0), "Tea")
        assertEquals("2 places. RideHud can plan its own route through them, ending at Hill.", gpxSummary(context, GpxTrip(listOf(stop), end, true), navigating = false, usesTrial = false))
        val track = gpxSummary(context, GpxTrip(emptyList(), end, false), navigating = true, usesTrial = true)
        assertEquals(true, track.startsWith("RideHud cannot follow this file's exact line."))
        assertEquals(true, "ends your current ride" in track && "free online requests" in track)
    }

    @Test
    fun `RideHud's own files are never read for another app`() {
        val own = listOf(null, "net.techbuz.ridehud", "net.techbuz.ridehud.files", "0@net.techbuz.ridehud.files", "NET.TECHBUZ.RIDEHUD.files")
        assertEquals(emptyList<String?>(), own.filter { isFromAnotherApp(it, "net.techbuz.ridehud") })
        assertEquals(true, isFromAnotherApp("com.whatsapp.provider.media", "net.techbuz.ridehud"))
        assertEquals(true, isFromAnotherApp("0@com.android.externalstorage.documents", "net.techbuz.ridehud"))
    }

    @Test
    fun `an unreadable share does not replace a waiting place`() {
        assertEquals(place, waitingShare(place, SharedLocation.Unreadable))
        assertEquals(SharedLocation.ShortLink, waitingShare(place, SharedLocation.ShortLink))
        assertEquals(SharedLocation.Unreadable, waitingShare(null, SharedLocation.Unreadable))
        assertEquals(place, waitingShare(SharedLocation.Unreadable, place))
    }

    @Test
    fun `pasted places and short links need no search`() {
        val pasted = pastedResult(context, "13.0827, 80.2707", place)!!
        assertEquals(place.destination.point, pasted.results.single().point)
        assertEquals(false, pasted.canSearchOnline)
        val trip = place.copy(start = SharedPoint(GeoPoint(12.9716, 77.5946)), skippedStops = 1)
        assertEquals(trip, pastedResult(context, "https://maps.google.com/x", trip)?.shared)
        assertEquals(true, pastedResult(context, "google.navigation:mode=d", SharedLocation.Unreadable)?.error != null)
        assertEquals(true, pastedResult(context, "https://maps.app.goo.gl/x", SharedLocation.ShortLink)?.error != null)
        assertEquals(null, pastedResult(context, "Marina", SharedLocation.Named("Marina")))
        assertEquals(null, pastedResult(context, "??", SharedLocation.Unreadable))
        assertEquals(true, pastedResult(context, "https://example.com/x", SharedLocation.Unreadable)?.error != null)
    }

    @Test
    fun `a shared start is compared with a real position`() {
        val start = GeoPoint(13.0827, 80.2707)
        assertEquals(SharedStartStep.WAIT_FOR_GPS, sharedStartStep(start, null, nowEpochMs = 31_000))
        assertEquals(SharedStartStep.START, sharedStartStep(start, fix(GeoPoint(13.0830, 80.2707), at = 1_000), nowEpochMs = 31_000))
        assertEquals(SharedStartStep.PLAN_FROM_HERE, sharedStartStep(start, fix(GeoPoint(13.0900, 80.2707), at = 1_000), nowEpochMs = 31_000))
        // A cached fix at the start says nothing about where the rider is now.
        assertEquals(SharedStartStep.WAIT_FOR_GPS, sharedStartStep(start, fix(start, at = 1_000), nowEpochMs = 31_001))
    }

    @Test
    fun `typed words reach the search unchanged and links do not`() {
        assertEquals("Marina  Beach\u200E", searchWords("Marina  Beach\u200E", SharedLocation.Named("Marina Beach")))
        assertEquals("Marina Beach", searchWords("https://maps.google.com/?q=Marina+Beach", SharedLocation.Named("Marina Beach")))
        assertEquals("Marina Beach", searchWords("Meet here geo:0,0?q=Marina%20Beach", SharedLocation.Named("Marina Beach")))
        assertEquals("location", searchWords("location", SharedLocation.Unreadable))
    }

    @Test
    fun `a riding speed without new fixes stops counting`() {
        assertEquals(12, RiderSafetyPolicy.currentSpeedKmh(12, fixAtEpochMs = 1_000, nowEpochMs = 31_000))
        assertEquals(0, RiderSafetyPolicy.currentSpeedKmh(12, fixAtEpochMs = 1_000, nowEpochMs = 31_001))
    }
}
