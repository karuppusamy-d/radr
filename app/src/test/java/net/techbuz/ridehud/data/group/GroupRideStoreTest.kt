package net.techbuz.ridehud.data.group

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.IllegalBlockSizeException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GroupRideStoreTest {
    // The Android Keystore does not exist on the JVM; this one has the same three behaviours the store relies on.
    private class FakeKeystore : RideStoreCipher {
        var key: RideSecret? = null
        var failure: Exception? = null
        private val context = RideContext(RideId.random(), RidePurpose.ROUTE)

        override fun encrypt(content: ByteArray): ByteArray {
            failure?.let { throw it }
            return RideCrypto.seal(key ?: RideSecret.randomKey().also { key = it }, context, content)
        }

        override fun decrypt(sealed: ByteArray): ByteArray {
            failure?.let { throw it }
            return RideCrypto.open(key ?: throw UnrecoverableKeyException(), context, sealed) ?: throw AEADBadTagException()
        }

        override fun deleteKey() {
            failure?.let { throw it }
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
    private val keys = checkNotNull(RideKeys.of(rideId, 1, listOf(RideSecret.randomKey())))
    private val checkIn = checkNotNull(keys.sealItem(RideItemKind.CHECKIN, byteArrayOf(3), member = 3))

    private val waiting = GroupRide(
        rideId, "firebase:demo:rider", RideClock(1_000, 900, 50, 3), RideRole.RIDER, pair, invite.secret, RidePreview("Sunday hills", "Nila", 24_310, 1),
        joinRequest = RideSecret(checkNotNull(invite.sealJoinRequest(JoinRequest("Ravi", pair.publicKey)))),
    )
    private val riding = waiting.copy(
        role = RideRole.SWEEP,
        ownNumber = 3,
        keys = keys,
        roster = Roster(route.key, listOf(RosterRider(3, "Ravi", pair.publicKey))),
        regroup = RideSecret(byteArrayOf(1, 2)),
        checkIns = checkNotNull(RideKeys.CheckIns().receive(keys, 3, 1, checkIn)),
        route = HeldRoute(2, RideSecret(route.bytes)),
        serverState = RideServerState(RidePhase.RIDING, false, 1, 1, 5, 9, null),
        members = listOf(RideServerMember(3, RideRole.SWEEP, RideMemberState.STARTED, 4)),
        outbox = listOf(
            RideCommand.accept(4, 1, byteArrayOf(1), Roster(route.key, listOf(RosterRider(3, "Ravi", pair.publicKey))), byteArrayOf(2)),
            RideCommand.newLink(RideInvite.create(rideId), byteArrayOf(3)), RideCommand.route, RideCommand.ownState(3, RideMemberState.ARRIVED),
        ),
    )
    private val errands = RideErrand.Kind.entries.map { RideErrand(it, rideId, "firebase:demo:rider", RideClock(null, 900, 50, 3), RideCommand.leaving(3)) }

    private fun assertSame(expected: GroupRide, stored: StoredRide) = assertEquals(expected, (stored as StoredRide.Loaded).ride)

    private val routeFile get() = checkNotNull(dir.listFiles()).single { it.name.startsWith("route-") }

    @Test
    fun aRideSurvivesARestart() = runTest {
        assertEquals(StoredRide.None, store().load())
        assertTrue(store().save(waiting))
        assertSame(waiting, store().load())
        assertTrue(store().save(riding))
        assertSame(riding, store().load())
        val restored = (store().load() as StoredRide.Loaded).ride
        val opened = SealedRoute.open(rideId, checkNotNull(restored.roster).routeKey, checkNotNull(restored.route).sealed.toByteArray())
        assertEquals("line", opened?.decodeToString())
        assertEquals("Sunday hills", restored.preview?.rideName)
        assertEquals(2, restored.route?.version)
    }

    @Test
    fun aRideOfAnOlderVersionHasNoAgreementToLivePositions() = runTest {
        store().save(riding.copy(agreesToPositions = true))
        assertTrue((store().load() as StoredRide.Loaded).ride.agreesToPositions)
        val file = File(dir, GroupRideStore.RIDE_FILE)
        val text = checkNotNull(keystore.decrypt(file.readBytes())).decodeToString()
        val older = text.replace(",\"agreesToPositions\":true", "")
        assertTrue(older.length < text.length)
        file.writeBytes(keystore.encrypt(older.encodeToByteArray()))
        assertSame(riding, store().load())
        assertFalse(riding.agreesToPositions)
    }

    @Test
    fun nothingIsReadableOnDisk() = runTest {
        store().save(riding)
        val texts = dir.listFiles().orEmpty().map { it.name + it.readText(Charsets.ISO_8859_1) }
        for (secret in listOf("Ravi", "Sunday", rideId.text, Base64Url.encode(invite.secret.toByteArray()), "joinRequest")) {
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
    fun errandsOutliveTheRideTheyAreAbout() = runTest {
        assertEquals(emptyList<RideErrand>(), store().loadErrands())
        store().save(riding)
        assertTrue(store().saveErrands(errands))
        assertTrue(store().delete())
        assertNull(keystore.key)
        assertEquals(listOf(GroupRideStore.ERRANDS_FILE), dir.list()?.toList())
        store().save(waiting)
        // A broken Keystore must not keep a rider in the ride they left.
        keystore.failure = ProviderException()
        assertEquals(errands, store().loadErrands())
        keystore.failure = null
        assertTrue(store().saveErrands(emptyList()))
        assertSame(waiting, store().load())
        assertTrue(store().delete())
        assertFalse(dir.exists())
    }

    @Test
    fun damagedErrandsAreNone() = runTest {
        store().saveErrands(errands)
        File(dir, GroupRideStore.ERRANDS_FILE).writeText("[{}")
        assertEquals(emptyList<RideErrand>(), store().loadErrands())
        assertTrue(store().saveErrands(errands))
        assertEquals(errands, store().loadErrands())
    }

    @Test
    fun aDamagedFileIsACleanResult() = runTest {
        store().save(riding)
        val good = rideFile.readBytes()
        val damaged = listOf(
            ByteArray(0), byteArrayOf(1), good.copyOf(good.size - 1), good.copyOf().also { it[good.size / 2]++ }, ByteArray(1 shl 21),
            keystore.encrypt(ByteArray(0)), keystore.encrypt("{".toByteArray()), keystore.encrypt("{}".toByteArray()), keystore.encrypt(byteArrayOf(-1)),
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
    fun aFailureThatMayPassIsNotALostRide() = runTest {
        store().save(riding)
        val passing = listOf(
            // What AndroidKeyStore throws when a call to the Keystore fails.
            UnrecoverableKeyException("Failed to obtain information about key").apply { initCause(KeyStoreException()) },
            InvalidKeyException("Keystore operation failed"), IllegalBlockSizeException(), KeyStoreException(), ProviderException(), IOException(),
        )
        for (failure in passing) {
            keystore.failure = failure
            assertEquals(failure.toString(), StoredRide.TryLater, store().load())
            assertFalse(store().save(waiting))
        }
        for (failure in listOf(AEADBadTagException(), KeyPermanentlyInvalidatedException(), UnrecoverableKeyException("Invalidated"))) {
            keystore.failure = failure
            assertEquals(failure.toString(), StoredRide.Unreadable, store().load())
        }
        keystore.failure = null
        assertSame(riding, store().load())
    }

    @Test
    fun aFileThatCannotBeReadIsNotALostRide() = runTest {
        // Reading a folder fails with an IOException, whoever runs the test.
        rideFile.mkdirs()
        assertEquals(StoredRide.TryLater, store().load())
    }

    @Test
    fun aRestartDoesNotForgetTheKeyOfACheckIn() = runTest {
        val change = checkNotNull(keys.change(listOf(RosterRider(3, "Ravi", pair.publicKey))))
        val opened = RideKeys.open(keys, listOf(RideKeyBox(2, change.boxes.getValue(3))), 2, invite, pair, 3)
        val newKeys = checkNotNull(opened.keys)
        val newer = checkNotNull(newKeys.sealItem(RideItemKind.CHECKIN, byteArrayOf(4), member = 3))
        store().save(riding.copy(keys = newKeys, checkIns = checkNotNull(riding.checkIns.receive(newKeys, 3, 2, newer))))
        val restored = (store().load() as StoredRide.Loaded).ride
        assertEquals(RideSecret(byteArrayOf(4)), restored.checkIns[3])
        assertNull(restored.checkIns.receive(newKeys, 3, 1, checkIn))
    }

    @Test
    fun aDamagedOrMissingRouteCostsOnlyTheRoute() = runTest {
        store().save(riding)
        val file = routeFile
        val withoutRoute = riding.copy(route = null)
        val sameLength = route.bytes.copyOf().also { it[30]++ }
        for (bytes in listOf(byteArrayOf(1), sameLength, ByteArray(RideServerLimits.ROUTE_BYTES + 1))) {
            file.writeBytes(bytes)
            assertSame(withoutRoute, store().load())
            // The file has the right name, so saving must look inside.
            assertTrue(store().save(riding))
            assertSame(riding, store().load())
        }
        file.delete()
        assertSame(withoutRoute, store().load())
        store().save(riding)
        file.setReadable(false)
        // Root can read every file.
        assumeFalse(file.canRead())
        assertSame(withoutRoute, store().load())
    }

    @Test
    fun onlyARouteFileIsReadAsTheRoute() = runTest {
        store().save(riding)
        val json = keystore.decrypt(rideFile.readBytes()).decodeToString()
        val outside = File(tmp.root, routeFile.name).apply { writeBytes(route.bytes) }
        for (name in listOf("../${outside.name}", outside.path, GroupRideStore.RIDE_FILE, "", "route-")) {
            rideFile.writeBytes(keystore.encrypt(json.replace(routeFile.name, name).toByteArray()))
            assertSame(riding.copy(route = null), store().load())
        }
        assertTrue(outside.exists())
    }

    @Test
    fun aFailedSaveKeepsWhatWasThereAndLeavesNothingNew() = runTest {
        store().save(waiting)
        val old = rideFile.readBytes()
        // A folder that is not empty cannot be replaced, as if the last step of saving had failed.
        rideFile.delete()
        File(rideFile, "x").mkdirs()
        assertFalse(store().save(riding))
        assertEquals(listOf(GroupRideStore.RIDE_FILE), dir.list()?.toList())
        rideFile.deleteRecursively()
        rideFile.writeBytes(old)
        assertSame(waiting, store().load())
    }

    @Test
    fun aFailedSaveKeepsTheRouteOfTheOldRide() = runTest {
        store().save(riding)
        val old = rideFile.readBytes()
        routeFile.writeBytes(byteArrayOf(1))
        rideFile.delete()
        File(rideFile, "x").mkdirs()
        assertFalse(store().save(riding.copy(ownNumber = 4)))
        rideFile.deleteRecursively()
        rideFile.writeBytes(old)
        assertSame(riding, store().load())
    }

    @Test
    fun whatACrashLeftBehindIsCleanedUp() = runTest {
        store().save(riding)
        // Killed after the new route was written and before the ride file was replaced.
        File(dir, "route-" + "A".repeat(43)).writeBytes(byteArrayOf(1))
        File(dir, "${GroupRideStore.RIDE_FILE}.tmp").writeBytes(byteArrayOf(1))
        assertSame(riding, store().load())
        store().save(riding)
        assertEquals(setOf(GroupRideStore.RIDE_FILE, routeFile.name), dir.list()?.toSet())
    }

    @Test
    fun theNamesOfBlockedRidersStayAfterTheRide() = runTest {
        val names = listOf(BlockedName("a", "me", "Ravi"))
        assertTrue(store().saveBlocked(names))
        store().save(riding)
        assertTrue(store().delete())
        assertEquals(names, store().loadBlocked())
        assertEquals(listOf(GroupRideStore.BLOCKED_FILE), dir.list()?.toList())
        assertTrue(store().saveBlocked(emptyList()))
        assertEquals(emptyList<BlockedName>(), store().loadBlocked())
    }

    @Test
    fun deleteRemovesTheFilesEvenWhenTheKeystoreFails() = runTest {
        store().save(riding)
        keystore.failure = ProviderException()
        assertFalse(store().delete())
        assertFalse(dir.exists())
        keystore.failure = null
        assertTrue(store().delete())
    }

    @Test
    fun callsAtTheSameTimeDoNotMix() = runBlocking {
        val store = GroupRideStore(dir, keystore, Dispatchers.IO)
        val rides = List(4) { riding.copy(ownNumber = it, route = HeldRoute(it, RideSecret(ByteArray(100_000) { _ -> it.toByte() }))) }
        assertTrue(store.save(rides[0]))
        val results = List(80) { i ->
            async(Dispatchers.Default) { if (i % 2 == 0) store.save(rides[i / 2 % 4]) else (store.load() as? StoredRide.Loaded)?.ride in rides }
        }.awaitAll()
        assertTrue(results.all { it })
        assertEquals(2, dir.list()?.size)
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
