package com.radr.app.ui

import com.radr.app.data.share.SharedLocation
import com.radr.app.data.share.SharedPoint
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.RiderSafetyPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class IncomingLocationTest {
    private val place = SharedLocation.Place(SharedPoint(GeoPoint(13.0827, 80.2707)))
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
        assertEquals(SharedStartStep.WAIT_FOR_GPS, sharedStartStep(start, null))
        assertEquals(SharedStartStep.START, sharedStartStep(start, GeoPoint(13.0830, 80.2707)))
        assertEquals(SharedStartStep.PLAN_FROM_HERE, sharedStartStep(start, GeoPoint(13.0900, 80.2707)))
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
