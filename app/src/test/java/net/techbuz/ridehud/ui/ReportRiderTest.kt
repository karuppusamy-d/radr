package net.techbuz.ridehud.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ReportRiderTest {
    private val activity = Robolectric.setupActivity(android.app.Activity::class.java)

    // A name is whatever the other rider has typed, so it must not add a line to the address.
    @Test
    fun theEmailHasTheNameAndTheRideAndGoesOnlyToSupport() {
        assertTrue(reportRider(activity, "Ravi&cc=x@y.z #1", "ride-id/3"))
        val sent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, sent.action)
        val address = checkNotNull(sent.dataString)
        assertTrue(address, address.startsWith("mailto:support@techbuz.net?subject=Report%20rider&body="))
        assertEquals("only the subject and the text", 1, address.count { it == '&' })
        val text = Uri.decode(address.substringAfter("&body="))
        assertTrue(text, "Rider: Ravi&cc=x@y.z #1\n" in text)
        assertTrue(text, "ride-id/3" in text)
    }

    @Test
    fun aPhoneWithoutAnEmailAppSaysNo() {
        shadowOf(activity.application).checkActivities(true)
        assertFalse(reportRider(activity, "Ravi", "ride-id/3"))
    }
}
