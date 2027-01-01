package net.techbuz.ridehud

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.techbuz.ridehud.data.group.GroupRide
import net.techbuz.ridehud.data.group.GroupRideStore
import net.techbuz.ridehud.data.group.RideClock
import net.techbuz.ridehud.data.group.RideId
import net.techbuz.ridehud.data.group.RideKeys
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.data.group.RideSecret
import net.techbuz.ridehud.data.group.RiderKeyPair
import net.techbuz.ridehud.data.group.StoredRide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

// Only a device has the Android Keystore. This ends with an empty store, so it also deletes a real group ride of the debug app.
@RunWith(AndroidJUnit4::class)
class GroupRideKeystoreTest {
    @Test
    fun aRideSurvivesARestartAndDamageAndDeletionAreFinal() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(File(context.filesDir, GroupRideStore.DIR_NAME), GroupRideStore.RIDE_FILE)
        val id = RideId.random()
        val ride = GroupRide(id, "account", RideClock(null, 0, 0, 0), RideRole.LEADER, RiderKeyPair.generate(), RideSecret.randomKey(), keys = RideKeys.create(id))

        assertTrue(GroupRideStore(context).save(ride))
        assertEquals(ride, (GroupRideStore(context).load() as StoredRide.Loaded).ride)

        val sealed = file.readBytes()
        for (damaged in listOf(ByteArray(0), byteArrayOf(1), sealed.copyOf(27), sealed.copyOf(sealed.size - 1), sealed.copyOf().also { it[sealed.size / 2]++ })) {
            file.writeBytes(damaged)
            assertEquals("${damaged.size} bytes", StoredRide.Unreadable, GroupRideStore(context).load())
        }
        file.writeBytes(sealed)
        assertEquals(ride, (GroupRideStore(context).load() as StoredRide.Loaded).ride)

        assertTrue(GroupRideStore(context).delete())
        assertEquals(StoredRide.None, GroupRideStore(context).load())

        // The key went with the files, so a copy of them is worthless.
        file.parentFile?.mkdirs()
        file.writeBytes(sealed)
        assertEquals(StoredRide.Unreadable, GroupRideStore(context).load())
        assertTrue(GroupRideStore(context).delete())
    }
}
