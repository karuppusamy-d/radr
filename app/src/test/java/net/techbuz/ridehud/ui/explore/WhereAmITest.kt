package net.techbuz.ridehud.ui.explore

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.core.protocol.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WhereAmITest {
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private val now = 1_800_000_000_000L

    private fun report(ageMs: Long = 0, accuracy: Double = 7.2, units: UnitSystem = UnitSystem.METRIC) =
        positionReport(context, LocationFix(GeoPoint(13.0604, 80.2496), accuracy, 0.0, null, now - ageMs), units, now)

    @Test
    fun aFreshFixIsNotCalledOld() {
        val report = report(ageMs = 30_000)

        assertEquals("13.060400,80.249600", report.coordinates)
        assertEquals("Accurate to about 8 m", report.accuracy)
        assertEquals("Updated less than a minute ago", report.age)
        assertFalse(report.isStale)
    }

    @Test
    fun anOldFixIsLabeledWithItsAge() {
        assertTrue(report(ageMs = 30_001).isStale)
        val report = report(ageMs = 125 * 60_000L)

        assertTrue(report.isStale)
        assertEquals("Updated 2 hr 5 min ago", report.age)
    }

    @Test
    fun aMissingAccuracyIsNotShownAsPerfect() {
        assertEquals("Accuracy unknown", report(accuracy = 0.0).accuracy)
        assertEquals("Accurate to about 24 ft", report(units = UnitSystem.IMPERIAL).accuracy)
    }

    @Test
    fun aClockBehindTheFixDoesNotGiveANegativeAge() {
        val report = report(ageMs = -90_000)

        assertEquals("Updated less than a minute ago", report.age)
        assertFalse(report.isStale)
    }

    @Test
    fun theMessageCarriesTheTimeAndALink() {
        val message = report(ageMs = 60_000).message

        assertTrue(message, message.startsWith("My position: 13.060400,80.249600\nAccurate to about 8 m\nTaken: "))
        assertTrue(message, message.endsWith("\nhttps://www.google.com/maps/search/?api=1&query=13.060400,80.249600"))
    }
}
