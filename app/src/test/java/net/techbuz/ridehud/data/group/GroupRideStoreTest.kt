package net.techbuz.ridehud.data.group

import android.content.Context
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.security.UnrecoverableKeyException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GroupRideStoreTest {
    // The Android Keystore does not exist on the JVM; this one has the same three behaviours the store relies on.
    private class FakeKeystore : RideStoreCipher {
        var key: RideSecret? = null
        private val context = RideContext(RideId.random(), RidePurpose.ROUTE)

        override fun encrypt(content: ByteArray): ByteArray =
            RideCrypto.seal(key ?: RideSecret.randomKey().also { key = it }, context, content)

        override fun decrypt(sealed: ByteArray): ByteArray =
            RideCrypto.open(key ?: throw UnrecoverableKeyException(), context, sealed) ?: throw UnrecoverableKeyException()

        override fun deleteKey() {
            key = null
        }
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private val keystore = FakeKeystore()
    private val dir by lazy { File(tmp.root, GroupRideStore.DIR_NAME) }
    private val rideFile by lazy { File(dir, GroupRideStore.RIDE_FILE) }

    private fun TestScope.store() = GroupRideStore(dir, keystore, UnconfinedTestDispatcher(testScheduler))

    private val rideId = RideId.random()
    private val invite = RideInvite.create(rideId)
    private val pair = RiderKeyPair.generate()
    private val route = checkNotNull(SealedRoute.seal(rideId, "line".toByteArray()))
    private val leaderKeys = RideKeys.create(rideId).let { checkNotNull(it.change(emptyList())).keys }

    private val waiting = GroupRide(
        rideId, RideRole.RIDER, pair, invite.secret,
        joinRequest = RideSecret(checkNotNull(invite.sealJoinRequest(JoinRequest("Ravi", pair.publicKey)))),
    )
    private val riding = waiting.copy(
        role = RideRole.SWEEP,
        ownNumber = 3,
        keys = RideKeys.of(rideId, 1, leaderKeys.toList().drop(1)),
        roster = Roster(route.key, listOf(RosterRider(3, "Ravi", pair.publicKey))),
        regroup = RideSecret(byteArrayOf(1, 2)),
        checkIns = mapOf(3 to RideSecret(byteArrayOf(3))),
        sealedRoute = RideSecret(route.bytes),
        serverState = RideServerState(RidePhase.RIDING, false, 1, 1, 5, 9, null),
        members = listOf(RideServerMember(3, RideRole.SWEEP, RideMemberState.STARTED, 4)),
    )

    // Two of the types have no equality of their own, because nothing else compares them.
    private fun assertSame(expected: GroupRide, stored: StoredRide) {
        val ride = (stored as StoredRide.Loaded).ride
        assertEquals(expected.keyPair.secret, ride.keyPair.secret)
        assertEquals(expected.keys?.first, ride.keys?.first)
        assertEquals(expected.keys?.toList(), ride.keys?.toList())
        assertEquals(expected, ride.copy(keyPair = expected.keyPair, keys = expected.keys))
    }

    @Test
    fun aRideSurvivesARestart() = runTest {
        assertEquals(StoredRide.None, store().load())
        assertTrue(store().save(waiting))
        assertSame(waiting, store().load())
        assertTrue(store().save(riding))
        assertSame(riding, store().load())
        val restored = (store().load() as StoredRide.Loaded).ride
        val opened = SealedRoute.open(rideId, checkNotNull(restored.roster).routeKey, checkNotNull(restored.sealedRoute).toByteArray())
        assertEquals("line", opened?.decodeToString())
    }

    @Test
    fun nothingIsReadableOnDisk() = runTest {
        store().save(riding)
        val texts = dir.listFiles().orEmpty().map { it.name + it.readText(Charsets.ISO_8859_1) }
        for (secret in listOf("Ravi", rideId.text, Base64Url.encode(invite.secret.toByteArray()), "joinRequest")) {
            assertTrue(texts.none { it.contains(secret) })
        }
    }

    @Test
    fun aNewRideReplacesTheOldOneWithItsRoute() = runTest {
        store().save(riding)
        assertEquals(2, dir.listFiles()?.size)
        val next = waiting.copy(id = RideId.random())
        store().save(next)
        assertSame(next, store().load())
        assertEquals(listOf(GroupRideStore.RIDE_FILE), dir.list()?.toList())
    }

    @Test
    fun deleteLeavesNoFileAndNoKey() = runTest {
        store().save(riding)
        assertTrue(store().delete())
        assertFalse(dir.exists())
        assertNull(keystore.key)
        assertEquals(StoredRide.None, store().load())
        assertTrue(store().delete())
    }

    @Test
    fun aDamagedFileIsACleanResult() = runTest {
        store().save(riding)
        val good = rideFile.readBytes()
        val damaged = listOf(
            ByteArray(0), byteArrayOf(1), good.copyOf(good.size - 1), good.copyOf().also { it[good.size / 2]++ }, ByteArray(1 shl 21),
            keystore.encrypt("{".toByteArray()), keystore.encrypt("{}".toByteArray()), keystore.encrypt(byteArrayOf(-1)),
        )
        for (bytes in damaged) {
            rideFile.writeBytes(bytes)
            assertEquals(StoredRide.Unreadable, store().load())
        }
        val json = keystore.decrypt(good).decodeToString()
        val changes = listOf("\"version\":1" to "\"version\":2", "\"firstKey\":1" to "\"firstKey\":300", "\"role\":\"sweep\"" to "\"role\":\"pilot\"")
        for ((old, new) in changes) {
            assertTrue(json.contains(old))
            rideFile.writeBytes(keystore.encrypt(json.replace(old, new).toByteArray()))
            assertEquals(StoredRide.Unreadable, store().load())
        }
        rideFile.writeBytes(good)
        assertSame(riding, store().load())
    }

    @Test
    fun aLostKeystoreKeyIsACleanResultAndIsNotReplacedByLoading() = runTest {
        store().save(riding)
        keystore.key = null
        assertEquals(StoredRide.Unreadable, store().load())
        assertNull(keystore.key)
        assertTrue(store().save(waiting))
        assertSame(waiting, store().load())
    }

    @Test
    fun aDamagedOrMissingRouteCostsOnlyTheRoute() = runTest {
        store().save(riding)
        val file = checkNotNull(dir.listFiles()).single { it.name != GroupRideStore.RIDE_FILE }
        file.writeBytes(byteArrayOf(1))
        assertSame(riding.copy(sealedRoute = null), store().load())
        assertSame(riding.copy(sealedRoute = null), store().load())
        store().save(riding)
        assertSame(riding, store().load())
    }

    @Test
    fun aFailedSaveKeepsWhatWasThere() = runTest {
        store().save(riding)
        val temp = File(dir, "${GroupRideStore.RIDE_FILE}.tmp")
        temp.mkdir()
        assertFalse(store().save(waiting))
        assertSame(riding, store().load())
    }

    @Test
    fun theFolderIsKeptOutOfEveryBackup() {
        val context: Context = RuntimeEnvironment.getApplication()
        fun excluded(xml: Int): List<String> = buildList {
            val parser = context.resources.getXml(xml)
            var section = ""
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG) continue
                if (parser.name != "exclude") section = parser.name
                val path = parser.getAttributeValue(null, "path")
                if (path == GroupRideStore.DIR_NAME && parser.getAttributeValue(null, "domain") == "file") add(section)
            }
        }
        assertEquals(listOf("full-backup-content"), excluded(R.xml.backup_rules))
        assertEquals(listOf("cloud-backup", "device-transfer"), excluded(R.xml.data_extraction_rules))
    }
}
