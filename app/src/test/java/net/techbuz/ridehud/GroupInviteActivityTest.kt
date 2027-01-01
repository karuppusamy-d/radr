package net.techbuz.ridehud

import android.content.Intent
import android.net.Uri
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.RideId
import net.techbuz.ridehud.data.group.RideInvite
import net.techbuz.ridehud.navigation.TestRideHudApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

// Checks the build it runs in. The checks with the switch on need -PRIDEHUD_GROUP_RIDES_ENABLED=true.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestRideHudApplication::class)
class GroupInviteActivityTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestRideHudApplication
    private val link = RideInvite.create(RideId.random()).link(RideInvite.HOST)
    private val isOn = BuildConfig.GROUP_RIDES_ENABLED
    private fun view(link: String) = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app.packageName)

    private fun open(intent: Intent) = Robolectric.buildActivity(GroupInviteActivity::class.java, intent).create().get()

    @Test
    fun `only the Play build with the switch on opens invite links`() {
        val opened = app.packageManager.queryIntentActivities(view(link), 0).map { it.activityInfo.name }
        assertEquals(if (isOn && BuildConfig.FLAVOR == "play") listOf(GroupInviteActivity::class.java.name) else emptyList<String>(), opened)
        assertTrue("another page of the site", app.packageManager.queryIntentActivities(view("https://${RideInvite.HOST}/other"), 0).isEmpty())
    }

    @Test
    fun `the main window opens without the link`() {
        val activity = open(view(link))
        assertTrue(activity.isFinishing)
        assertEquals(link.takeIf { isOn }, app.container.incomingInvite.value)
        val started = shadowOf(activity).nextStartedActivity
        if (!isOn) return assertNull(started)
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertNull(started.dataString)
        assertNull(started.extras)
        assertFalse(link.substringAfter('#') in started.toString())
    }

    @Test
    fun `any other start does nothing`() {
        val activity = open(Intent(app, GroupInviteActivity::class.java))
        assertTrue(activity.isFinishing)
        assertNull(app.container.incomingInvite.value)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    // The window is open to every app on the phone.
    @Test
    fun `only links of the invite address are taken`() {
        val path = link.substringAfter(RideInvite.HOST)
        val others = listOf("https://example.org$path", "http://${RideInvite.HOST}$path", "https://${RideInvite.HOST}/other", "https://${RideInvite.HOST}@example.org$path", "mailto:joel", "https:")
        for (other in others) {
            val activity = open(view(other))
            assertTrue(other, activity.isFinishing)
            assertNull(other, app.container.incomingInvite.value)
            assertNull(other, shadowOf(activity).nextStartedActivity)
        }
        val shouted = link.replace("https://${RideInvite.HOST}", "HTTPS://${RideInvite.HOST.uppercase()}")
        open(view(shouted))
        assertEquals(shouted.takeIf { isOn }, app.container.incomingInvite.value)
    }

    @Test
    fun `live positions need the switch of group rides too`() = assertTrue(isOn || !BuildConfig.GROUP_POSITIONS_ENABLED)

    @Test
    fun `without the switch there is no group ride at all`() {
        if (!isOn) assertEquals(GroupRideState.NotAvailable, app.container.groupRides.state.value)
    }
}
