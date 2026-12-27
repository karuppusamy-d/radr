package net.techbuz.ridehud.ui.explore

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.core.protocol.RiderProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareSaversTest {
    private val point = GeoPoint(13.0, 80.2)

    private fun <T> Saver<T, Any>.turn(value: T): T? = with(this) { SaverScope { true }.save(value) }?.let(::restore)

    @Test
    fun whatIsSharedOrSavedSurvivesTurningThePhone() {
        val stops = listOf(SharedPoint(GeoPoint(13.1, 80.3), "Tea"), SharedPoint(GeoPoint(-1.5, 80.4), null))
        val trip = OutgoingShare.Trip(SharedPoint(point, "Beach"), stops, RiderProfile.BICYCLE)
        for (share in listOf(trip, trip.copy(from = GeoPoint(12.9, 77.5), stops = emptyList()), OutgoingShare.Place(SharedPoint(point, null)), null)) {
            assertEquals(share, SharingSaver.turn(share))
        }
        for (stop in listOf(RouteStop(point, "Cafe"), null)) assertEquals(stop, SavingSaver.turn(stop))
    }
}
