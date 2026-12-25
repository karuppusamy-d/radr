package com.radr.app.ui

import com.radr.app.data.gpx.GpxTrip
import com.radr.app.isFromAnotherApp
import com.radr.app.data.share.SharedLocation
import com.radr.app.data.share.SharedPoint
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.RiderSafetyPolicy
import com.radr.app.domain.navigation.RouteStop
import org.junit.Assert.assertEquals
import org.junit.Test

class IncomingLocationTest {
    private val place = SharedLocation.Place(SharedPoint(GeoPoint(13.0827, 80.2707)))
    private fun fix(point: GeoPoint, at: Long) = LocationFix(point, horizontalAccuracyMeters = 5.0, speedMetersPerSecond = 0.0, bearingDegrees = null, timestampEpochMs = at)
    private val all = listOf(place, SharedLocation.Named("Marina"), SharedLocation.ShortLink, SharedLocation.Unreadable)

    @Test
    fun `a moving rider is never asked anything`() {
        for (shared in all) for (navigating in listOf(true, false)) {
            assertEquals(IncomingStep.WAIT_UNTIL_STOPPED, incomingStep(shared, moving = true, navigating = navigating))
        }
    }

    @Test
    fun `a share during a ride asks before ending it`() {
        assertEquals(IncomingStep.ASK_ABOUT_RIDE, incomingStep(place, moving = false, navigating = true))
        assertEquals(IncomingStep.ASK_ABOUT_RIDE, incomingStep(SharedLocation.Named("Marina"), moving = false, navigating = true))
    }

    @Test
    fun `a parked rider goes straight to the place or the reason it cannot open`() {
        assertEquals(
            listOf(IncomingStep.OPEN, IncomingStep.OPEN, IncomingStep.EXPLAIN_SHORT_LINK, IncomingStep.SAY_UNREADABLE),
            all.map { incomingStep(it, moving = false, navigating = false) },
        )
        assertEquals(IncomingStep.NONE, incomingStep(null, moving = false, navigating = false))
    }

    @Test
    fun `a share waits until it is known whether the rider moves and what planning costs`() {
        for (shared in all) assertEquals(IncomingStep.NONE, incomingStep(shared, moving = false, navigating = false, ready = false))
        assertEquals(IncomingStep.WAIT_UNTIL_STOPPED, incomingStep(place, moving = true, navigating = false, ready = false))
        assertEquals(true, awaitingPosition(null, sharedAtEpochMs = 40_000, waited = false))
        // A parked rider can have set off since the last fix, however recent it is.
        assertEquals(true, awaitingPosition(fix(place.destination.point, at = 39_000), sharedAtEpochMs = 40_000, waited = false))
        assertEquals(false, awaitingPosition(fix(place.destination.point, at = 40_000), sharedAtEpochMs = 40_000, waited = false))
        // A phone without GPS still opens the place.
        assertEquals(false, awaitingPosition(null, sharedAtEpochMs = 40_000, waited = true))
    }

    @Test
    fun `asks before a shared place spends a free online request`() {
        assertEquals(IncomingStep.ASK_BEFORE_PLANNING, incomingStep(place, moving = false, navigating = false, usesTrial = true))
        assertEquals(IncomingStep.ASK_ABOUT_RIDE, incomingStep(place, moving = false, navigating = true, usesTrial = true))
        // A name is only looked up in the downloaded maps.
        assertEquals(IncomingStep.OPEN, incomingStep(SharedLocation.Named("Marina"), moving = false, navigating = false, usesTrial = true))
    }

    @Test
    fun `says which shared stops were left out`() {
        assertEquals(null, leftOutStops(place.copy(stops = List(8) { place.destination })))
        assertEquals("One stop was left out, because the link does not say where it is.", leftOutStops(place.copy(skippedStops = 1)))
        assertEquals("Radr plans up to 8 stops, so the others were left out.", leftOutStops(place.copy(stops = List(9) { place.destination })))
    }

    @Test
    fun `a GPX file says that its line is not followed`() {
        val end = SharedPoint(GeoPoint(13.0827, 80.2707), "Hill")
        val stop = RouteStop(GeoPoint(13.0, 80.0), "Tea")
        assertEquals("2 places. Radr can plan its own route through them, ending at Hill.", gpxSummary(GpxTrip(listOf(stop), end, true), navigating = false, usesTrial = false))
        val track = gpxSummary(GpxTrip(emptyList(), end, false), navigating = true, usesTrial = true)
        assertEquals(true, track.startsWith("Radr cannot follow this file's exact line."))
        assertEquals(true, "ends your current ride" in track && "free online requests" in track)
    }

    @Test
    fun `Radr's own files are never read for another app`() {
        val own = listOf(null, "com.radr.app", "com.radr.app.files", "0@com.radr.app.files", "COM.RADR.APP.files")
        assertEquals(emptyList<String?>(), own.filter { isFromAnotherApp(it, "com.radr.app") })
        assertEquals(true, isFromAnotherApp("com.whatsapp.provider.media", "com.radr.app"))
        assertEquals(true, isFromAnotherApp("0@com.android.externalstorage.documents", "com.radr.app"))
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
        val pasted = pastedResult("13.0827, 80.2707", place)!!
        assertEquals(place.destination.point, pasted.results.single().point)
        assertEquals(false, pasted.canSearchOnline)
        val trip = place.copy(start = SharedPoint(GeoPoint(12.9716, 77.5946)), skippedStops = 1)
        assertEquals(trip, pastedResult("https://maps.google.com/x", trip)?.shared)
        assertEquals(true, pastedResult("google.navigation:mode=d", SharedLocation.Unreadable)?.error != null)
        assertEquals(true, pastedResult("https://maps.app.goo.gl/x", SharedLocation.ShortLink)?.error != null)
        assertEquals(null, pastedResult("Marina", SharedLocation.Named("Marina")))
        assertEquals(null, pastedResult("??", SharedLocation.Unreadable))
        assertEquals(true, pastedResult("https://example.com/x", SharedLocation.Unreadable)?.error != null)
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
