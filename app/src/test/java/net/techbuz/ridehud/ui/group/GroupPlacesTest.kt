package net.techbuz.ridehud.ui.group

import android.os.Looper
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.coroutines.runBlocking
import net.techbuz.ridehud.data.group.HILLS
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.navigation.TestRideHudApplication
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestRideHudApplication::class)
class GroupPlacesTest {
    // One wrong tap there would send it to the whole group.
    @Test
    fun `home is not offered as a meeting point`() {
        val app = RuntimeEnvironment.getApplication() as TestRideHudApplication
        runBlocking {
            app.container.savedPins.setHomeOrWork(PinRole.HOME, "Home", GeoPoint(13.0, 80.0))
            app.container.savedPins.add("Tea stall", GeoPoint(13.1, 80.1))
        }
        val model = GroupRideViewModel.factory(app.container).create(GroupRideViewModel::class.java, CreationExtras.Empty)
        model.rideTogether(HILLS, null)
        model.pickMeetingPoint(true)
        val deadline = System.nanoTime() + 10_000_000_000
        while (model.ui.value.create?.saved.isNullOrEmpty() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(listOf("Tea stall"), model.ui.value.create?.saved?.map { it.label })
    }
}
