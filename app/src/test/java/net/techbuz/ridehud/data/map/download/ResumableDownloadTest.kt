package net.techbuz.ridehud.data.map.download

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.work.WorkInfo
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementRepository
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.map.OfflineRegionStore
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.ChecksumMismatchException
import net.techbuz.ridehud.data.map.catalog.PresignedFileUrl
import net.techbuz.ridehud.data.map.catalog.RegionBbox
import net.techbuz.ridehud.data.map.catalog.RegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogClient
import net.techbuz.ridehud.data.map.catalog.RegionDownloadGate
import net.techbuz.ridehud.data.map.catalog.RegionDownloadGrant
import net.techbuz.ridehud.data.map.catalog.RegionPackCrypto
import net.techbuz.ridehud.data.map.catalog.RegionPackFile
import net.techbuz.ridehud.data.map.catalog.RegionPackManifest
import net.techbuz.ridehud.data.map.catalog.RegionPackStoreAndCryptoTest
import net.techbuz.ridehud.data.map.catalog.UpdateCadence
import net.techbuz.ridehud.data.settings.RideHudPreferencesRepository
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.UUID

class ResumableDownloadTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun storageRetriesOnlyTimeoutsRateLimitsAndServerErrors() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            ex.sendResponseHeaders(ex.requestURI.path.removePrefix("/").toInt(), -1)
            ex.close()
        }
        server.start()
        try {
            val downloader = ResumableFileDownloader()
            for (code in listOf(401, 403, 404, 408, 409, 416, 429, 500, 501, 503, 507, 599)) {
                val error = runCatching {
                    downloader.downloadFile(
                        url = "http://127.0.0.1:${server.address.port}/$code",
                        partFile = File(tempFolder.root, "map.part"),
                        expectedBytes = 10,
                    )
                }.exceptionOrNull()
                assertTrue(error is HttpDownloadException)
                assertEquals("HTTP $code", code == 408 || code == 429 || code in 500..599, RegionDownloadWorker.isRetryableFailure(error!!))
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun resumesPartialFileWithHttpRange206() = runTest {
        val payload = ByteArray(128 * 1024) { (it * 31 and 0xFF).toByte() }
        val seenRanges = mutableListOf<String?>()
        val server = startRangeServer(mapOf("/pack.bin" to payload), seenRanges = seenRanges)

        try {
            val partFile = File(tempFolder.root, "pack.bin.part")
            val preSeeded = 40_000
            partFile.writeBytes(payload.copyOfRange(0, preSeeded))

            val downloader = ResumableFileDownloader(bufferBytes = 8192)
            val progressPoints = mutableListOf<Long>()
            val totalWritten = downloader.downloadFile(
                url = "http://127.0.0.1:${server.address.port}/pack.bin",
                partFile = partFile,
                expectedBytes = payload.size.toLong(),
            ) { downloaded, _ -> progressPoints.add(downloaded) }

            assertEquals(listOf("bytes=$preSeeded-"), seenRanges)
            assertEquals(payload.size.toLong(), totalWritten)
            assertArrayEquals(payload, partFile.readBytes())
            assertTrue(progressPoints.first() >= preSeeded.toLong())
            assertEquals(payload.size.toLong(), progressPoints.last())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun restartsCleanlyWhenServerIgnoresRangeAndReturns200() = runTest {
        val payload = ByteArray(32 * 1024) { (it * 17 and 0xFF).toByte() }
        val server = startRangeServer(mapOf("/full.bin" to payload), supportRange = false)

        try {
            val partFile = File(tempFolder.root, "full.bin.part")
            partFile.writeBytes(ByteArray(10_000) { 0x55 })

            val downloader = ResumableFileDownloader()
            downloader.downloadFile(
                url = "http://127.0.0.1:${server.address.port}/full.bin",
                partFile = partFile,
                expectedBytes = payload.size.toLong(),
            )

            assertArrayEquals(payload, partFile.readBytes())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun recoversFromHttp416WhenPartialOffsetIsStale() = runTest {
        val payload = ByteArray(16 * 1024) { (it and 0xFF).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var attempts = 0
        server.createContext("/stale.bin") { ex ->
            attempts++
            if (ex.requestHeaders.getFirst("Range") != null) {
                ex.responseHeaders.add("Content-Range", "bytes */${payload.size}")
                ex.sendResponseHeaders(416, -1)
                ex.close()
            } else {
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }
        server.start()

        try {
            val partFile = File(tempFolder.root, "stale.bin.part")
            partFile.writeBytes(ByteArray(4096) { 0x77 })

            val downloader = ResumableFileDownloader()
            downloader.downloadFile(
                url = "http://127.0.0.1:${server.address.port}/stale.bin",
                partFile = partFile,
                expectedBytes = 0L,
            )

            assertEquals(2, attempts)
            assertArrayEquals(payload, partFile.readBytes())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun engineDownloadsWithResumeVerifiesSha256AndInstallsTarExtract() = runTest {
        val mapBytes = RegionPackStoreAndCryptoTest.validPmtilesBytes(24 * 1024)
        val tarRaw = RegionPackStoreAndCryptoTest.buildTarBytes(
            mapOf("2/000/456.gph" to "valhalla-level2-tile".encodeToByteArray()),
        )
        val valhallaZst = RegionPackStoreAndCryptoTest.compressZstBytes(tarRaw)
        val placesRaw = RegionPackStoreAndCryptoTest.validSqliteBytes("fts5-places")
        val placesZst = RegionPackStoreAndCryptoTest.compressZstBytes(placesRaw)

        val seenRanges = mutableListOf<String?>()
        val server = startRangeServer(
            files = mapOf(
                "/map.pmtiles" to mapBytes,
                "/valhalla_tiles.tar.zst" to valhallaZst,
                "/places.sqlite.zst" to placesZst,
            ),
            seenRanges = seenRanges,
        )

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val manifest = RegionPackManifest(
                schemaVersion = 1,
                regionId = "de-bavaria",
                displayName = "Bavaria",
                countryCode = "DE",
                buildId = "20261220T000000Z",
                buildDate = "2026-12-20T00:00:00Z",
                bbox = RegionBbox(8.98, 47.27, 13.84, 50.56),
                osmTimestamp = "2026-12-20T00:00:00Z",
                files = listOf(
                    RegionPackFile("map.pmtiles", RegionPackCrypto.sha256Hex(mapBytes), mapBytes.size.toLong(), mapBytes.size.toLong(), role = "map", compression = "none"),
                    RegionPackFile("valhalla_tiles.tar.zst", RegionPackCrypto.sha256Hex(valhallaZst), valhallaZst.size.toLong(), tarRaw.size.toLong(), role = "routing", uncompressedSha256 = RegionPackCrypto.sha256Hex(tarRaw), compression = "zstd"),
                    RegionPackFile("places.sqlite.zst", RegionPackCrypto.sha256Hex(placesZst), placesZst.size.toLong(), placesRaw.size.toLong(), role = "search", uncompressedSha256 = RegionPackCrypto.sha256Hex(placesRaw), compression = "zstd"),
                ),
            )

            val store = OfflineRegionStore(
                mapsDir = File(tempFolder.root, "maps"),
                regionsDir = File(tempFolder.root, "regions"),
                storageHeadroomBytes = 1024L,
            )

            // Pre-seed half of map.pmtiles.part to prove resume works inside the full engine.
            val stagingDir = store.stagingDirFor("de-bavaria")
            stagingDir.mkdirs()
            val halfMap = mapBytes.size / 2
            File(stagingDir, "map.pmtiles.part").writeBytes(mapBytes.copyOfRange(0, halfMap))

            val client = StaticGrantCatalogClient(baseUrl, manifest)
            server.createContext("/expired") { ex ->
                ex.sendResponseHeaders(403, -1)
                ex.close()
            }
            client.expireFirstRoutingUrl = true
            val engine = RegionPackDownloadEngine(
                store = store,
                catalogClient = client,
                availableBytesProvider = { 50L * 1024L * 1024L },
            )

            val statuses = mutableListOf<RegionDownloadStatus>()
            val installed = engine.downloadAndInstall(manifest, channel = UpdateCadence.MONTHLY) { progress ->
                if (statuses.lastOrNull() != progress.status) statuses.add(progress.status)
            }

            assertEquals(2, client.grantCount)
            assertEquals(UpdateCadence.MONTHLY, client.lastChannel)
            assertTrue(seenRanges.contains("bytes=$halfMap-"))
            assertEquals("de-bavaria", installed.manifest.regionId)
            assertEquals(OfflineRegionStore.VALHALLA_TILES_FILE_NAME, installed.valhallaTilesFile.name)
            assertArrayEquals(tarRaw, installed.valhallaTilesFile.readBytes())
            assertArrayEquals(placesRaw, installed.placesDbFile.readBytes())
            assertTrue(statuses.contains(RegionDownloadStatus.DOWNLOADING))
            assertTrue(statuses.contains(RegionDownloadStatus.VERIFYING))
            assertTrue(statuses.contains(RegionDownloadStatus.EXTRACTING))
            assertEquals(RegionDownloadStatus.COMPLETED, statuses.last())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun engineDeletesCorruptPartFileOnSha256Mismatch() = runTest {
        val mapBytes = RegionPackStoreAndCryptoTest.validPmtilesBytes(2048)
        val server = startRangeServer(mapOf("/map.pmtiles" to mapBytes))
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val manifest = RegionPackManifest(
                schemaVersion = 1,
                regionId = "gb-greater-london",
                displayName = "Greater London",
                countryCode = "GB",
                buildId = "20261220T000000Z",
                buildDate = "2026-12-20T00:00:00Z",
                bbox = RegionBbox(-0.51, 51.28, 0.33, 51.69),
                osmTimestamp = "2026-12-20T00:00:00Z",
                files = listOf(
                    RegionPackFile("map.pmtiles", "e".repeat(64), mapBytes.size.toLong(), mapBytes.size.toLong(), role = "map", compression = "none"),
                    RegionPackFile("valhalla_tiles.tar.zst", "b".repeat(64), 100L, 200L, role = "routing", uncompressedSha256 = "d".repeat(64), compression = "zstd"),
                    RegionPackFile("places.sqlite.zst", "c".repeat(64), 100L, 200L, role = "search", uncompressedSha256 = "f".repeat(64), compression = "zstd"),
                ),
            )
            val store = OfflineRegionStore(
                mapsDir = File(tempFolder.root, "maps"),
                regionsDir = File(tempFolder.root, "regions"),
                storageHeadroomBytes = 1024L,
            )
            val engine = RegionPackDownloadEngine(
                store = store,
                catalogClient = StaticGrantCatalogClient(baseUrl, manifest),
                availableBytesProvider = { 50L * 1024L * 1024L },
            )

            val err = runCatching { engine.downloadAndInstall(manifest) }.exceptionOrNull()
            assertTrue(err is ChecksumMismatchException)
            assertFalse(File(store.stagingDirFor("gb-greater-london"), "map.pmtiles.part").exists())
        } finally {
            server.stop(0)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun managerResolvesSummaryEntryManifestEnforcesQuotaPauseResumeCancelAndWifiToggle() = runTest {
        val testDispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
            File(tempFolder.root, "settings.preferences_pb")
        }
        val prefs = RideHudPreferencesRepository(dataStore)
        val store = OfflineRegionStore(
            mapsDir = File(tempFolder.root, "maps"),
            regionsDir = File(tempFolder.root, "regions"),
            storageHeadroomBytes = 1024L,
        )
        val entitlements = FakeEntitlementRepository(
            EntitlementState(RideHudTier.FREE, DistributionChannel.FOSS, billingAvailable = false, freeRegionQuota = 2),
        )
        val scheduler = RecordingWorkScheduler()
        val manifest1 = sampleManifest("in-tamil-nadu", "Tamil Nadu")
        val manifest2 = sampleManifest("in-karnataka", "Karnataka")
        val manifest3 = sampleManifest("in-kerala", "Kerala")
        val client = StaticGrantCatalogClient("http://127.0.0.1:1", manifest1)

        val manager = RegionDownloadManager(
            store = store,
            catalogClient = client,
            entitlements = entitlements,
            settingsRepository = prefs,
            scheduler = scheduler,
            scope = scope,
            availableBytesProvider = { 500L * 1024L * 1024L },
        )

        val summaryEntry1 = BundledRegionCatalog.catalog.regions.single { it.regionId == manifest1.regionId }
        assertTrue(manager.enqueueCatalogEntry(summaryEntry1).isSuccess)
        assertEquals(1, client.manifestFetchCount)
        assertEquals(manifest1, store.loadStagingManifest(manifest1.regionId))
        assertEquals(listOf("in-tamil-nadu" to true), scheduler.enqueued)

        // Toggle Wi-Fi-only off and enqueue second pack.
        manager.setWifiOnly(false)
        assertFalse(manager.wifiOnlyDownloads.value)
        assertEquals("in-tamil-nadu" to false, scheduler.enqueued.last())
        assertEquals(false, manager.downloads.value[manifest1.regionId]?.requiresWifi)
        assertTrue(manager.enqueueDownload(manifest2).isSuccess)
        assertEquals("in-karnataka" to false, scheduler.enqueued.last())

        // Third new pack is blocked by Free quota (2/2).
        val thirdResult = manager.enqueueDownload(manifest3)
        assertTrue(thirdResult.isFailure)
        val gateErr = thirdResult.exceptionOrNull() as RegionDownloadGateException
        assertEquals(RegionDownloadGate.QuotaReached(2, 2), gateErr.gate)

        // Pause preserves staging directory and cancels WorkManager job.
        val partialFile = File(store.stagingDirFor("in-tamil-nadu"), "map.pmtiles.part")
        partialFile.writeBytes(ByteArray(1234))
        manager.pauseDownload("in-tamil-nadu")
        assertEquals(RegionDownloadStatus.PAUSED, manager.downloads.value["in-tamil-nadu"]?.status)
        assertTrue(partialFile.exists())
        assertTrue(scheduler.cancelled.contains("in-tamil-nadu"))

        // Resume via resumeOrRetry uses staged manifest without losing partial bytes.
        assertTrue(manager.resumeOrRetry("in-tamil-nadu").isSuccess)
        assertEquals(RegionDownloadStatus.QUEUED, manager.downloads.value["in-tamil-nadu"]?.status)
        assertEquals(1234L, manager.downloads.value["in-tamil-nadu"]?.downloadedBytes)

        // Cancel deletes staging directory and frees the Free quota slot for manifest3.
        manager.cancelDownload("in-tamil-nadu")
        assertFalse(store.stagingDirFor("in-tamil-nadu").exists())
        assertTrue(manager.enqueueDownload(manifest3).isSuccess)
    }

    private val testRegion = sampleManifest("in-goa", "Goa")
    private val testStore by lazy { OfflineRegionStore(File(tempFolder.root, "maps")) }

    private fun TestScope.createManager(
        remote: RegionPackManifest = testRegion,
        scheduler: RecordingWorkScheduler = RecordingWorkScheduler(),
        client: RegionCatalogClient = StaticGrantCatalogClient("http://127.0.0.1:1", remote),
        availableBytes: () -> Long = { Long.MAX_VALUE },
    ): RegionDownloadManager {
        val prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            File(tempFolder.root, "test.preferences_pb")
        }
        return RegionDownloadManager(
            store = testStore,
            catalogClient = client,
            entitlements = FakeEntitlementRepository(EntitlementState(RideHudTier.FREE, DistributionChannel.FOSS, false)),
            settingsRepository = RideHudPreferencesRepository(prefs),
            scheduler = scheduler,
            scope = backgroundScope,
            availableBytesProvider = availableBytes,
        )
    }

    @Test
    fun restoredWorkTracksQueueRunningAndFailure() = runTest {
        testStore.saveStagingManifest(testRegion)
        val manager = createManager()
        val id = UUID.randomUUID()
        fun emit(state: WorkInfo.State) {
            manager.reconcileWorkInfos(listOf(WorkInfo(id, state, setOf(AndroidRegionWorkScheduler.regionTag(testRegion.regionId)))))
        }
        fun progress() = manager.downloads.value.getValue(testRegion.regionId)
        emit(WorkInfo.State.ENQUEUED)
        assertEquals(RegionDownloadStatus.QUEUED, progress().status)
        assertFalse(progress().requiresWifi)
        emit(WorkInfo.State.RUNNING)
        assertEquals(RegionDownloadStatus.DOWNLOADING, progress().status)
        emit(WorkInfo.State.FAILED)
        assertEquals(RegionDownloadStatus.FAILED, progress().status)
    }

    @Test
    fun pausedAndReplacementWorkIgnoreOldResults() = runTest {
        val scheduler = RecordingWorkScheduler()
        val manager = createManager(scheduler = scheduler)
        val region = testRegion.regionId
        manager.enqueueDownload(testRegion).getOrThrow()
        val oldId = scheduler.lastId
        fun late(state: WorkInfo.State) {
            manager.reconcileWorkInfos(listOf(WorkInfo(oldId, state, setOf(AndroidRegionWorkScheduler.regionTag(region)))))
        }
        manager.pauseDownload(region)
        late(WorkInfo.State.RUNNING)
        late(WorkInfo.State.FAILED)
        assertEquals(RegionDownloadStatus.PAUSED, manager.downloads.value[region]?.status)
        manager.resumeOrRetry(region).getOrThrow()
        late(WorkInfo.State.SUCCEEDED)
        assertEquals(RegionDownloadStatus.QUEUED, manager.downloads.value[region]?.status)
        manager.cancelDownload(region)
        late(WorkInfo.State.RUNNING)
        assertTrue(manager.downloads.value.isEmpty())
    }

    @Test
    fun resumeWithNewCatalogBuildDropsObsoletePartialBytes() = runTest {
        testStore.saveStagingManifest(testRegion)
        val part = File(testStore.stagingDirFor(testRegion.regionId), "map.pmtiles.part")
        part.writeBytes(ByteArray(17))
        val newBuild = testRegion.copy(
            buildId = "20270120T000000Z",
            buildDate = "2027-01-20",
            files = testRegion.files.map { if (it.role == "map") it.copy(sha256 = "e".repeat(64)) else it },
        )
        val manager = createManager(newBuild)
        manager.resumeOrRetry(testRegion.regionId, newBuild.toCatalogEntry().copy(files = null)).getOrThrow()
        assertEquals(newBuild, testStore.loadStagingManifest(testRegion.regionId))
        assertFalse(part.exists())
    }

    private class PendingManifestClient(manifest: RegionPackManifest) :
        RegionCatalogClient by StaticGrantCatalogClient("http://127.0.0.1:1", manifest) {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<RegionPackManifest>()

        override suspend fun fetchManifest(regionId: String): Result<RegionPackManifest> {
            started.complete(Unit)
            return Result.success(response.await())
        }
    }

    @Test
    fun cancelDuringRetryInvalidatesPendingManifest() = runTest {
        val region = testRegion.regionId
        testStore.saveStagingManifest(testRegion)
        val client = PendingManifestClient(testRegion)
        val scheduler = RecordingWorkScheduler()
        val manager = createManager(scheduler = scheduler, client = client)
        val tag = AndroidRegionWorkScheduler.regionTag(region)
        manager.reconcileWorkInfos(listOf(WorkInfo(UUID.randomUUID(), WorkInfo.State.FAILED, setOf(tag))))

        val retry = async { manager.resumeOrRetry(region) }
        client.started.await()
        manager.cancelDownload(region)
        client.response.complete(testRegion)
        val result = runCatching { retry.await() }
        assertTrue(scheduler.enqueued.isEmpty())
        assertTrue(manager.downloads.value.isEmpty())
        assertFalse(testStore.stagingDirFor(region).exists())
        assertTrue(result.exceptionOrNull() is CancellationException)

        manager.resumeOrRetry(region).getOrThrow()
        assertEquals(1, scheduler.enqueued.size)
    }

    @Test
    fun pausePreventsPendingReplacementFromRestartingWork() = runTest {
        val client = PendingManifestClient(testRegion)
        val scheduler = RecordingWorkScheduler()
        val manager = createManager(scheduler = scheduler, client = client)
        manager.enqueueDownload(testRegion).getOrThrow()
        val entry = testRegion.toCatalogEntry().copy(files = null)
        val replacement = async { manager.enqueueCatalogEntry(entry) }
        client.started.await()
        manager.pauseDownload(testRegion.regionId)
        client.response.complete(testRegion)
        assertTrue(runCatching { replacement.await() }.exceptionOrNull() is CancellationException)
        assertEquals(1, scheduler.enqueued.size)
        assertEquals(RegionDownloadStatus.PAUSED, manager.downloads.value.getValue(testRegion.regionId).status)
    }

    @Test
    fun olderResponseCannotReplaceANewerRequest() = runTest {
        val client = PendingManifestClient(testRegion)
        val scheduler = RecordingWorkScheduler()
        val manager = createManager(scheduler = scheduler, client = client)
        val oldEntry = testRegion.toCatalogEntry().copy(files = null)
        val older = async { manager.enqueueCatalogEntry(oldEntry) }
        client.started.await()
        val latest = testRegion.copy(buildId = "20270120T000000Z", buildDate = "2027-01-20")
        manager.enqueueCatalogEntry(latest.toCatalogEntry()).getOrThrow()
        client.response.complete(testRegion)
        assertTrue(runCatching { older.await() }.exceptionOrNull() is CancellationException)
        assertEquals(1, scheduler.enqueued.size)
        assertEquals(latest.buildId, testStore.loadStagingManifest(testRegion.regionId)?.buildId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aFinishedRegionIsKnownBeforeItsDownloadIsGoneAndForgottenWhenDeleted() = runTest {
        val region = testRegion.regionId
        val scheduler = RecordingWorkScheduler()
        val manager = createManager(scheduler = scheduler)
        manager.enqueueDownload(testRegion).getOrThrow()
        val seen = mutableListOf<Pair<Boolean, Boolean>>()
        val watcher = launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.downloads.collect { seen += (region in it) to (region in manager.finishedIds.value) }
        }
        manager.reconcileWorkInfos(listOf(WorkInfo(scheduler.lastId, WorkInfo.State.SUCCEEDED, setOf(AndroidRegionWorkScheduler.regionTag(region)))))
        watcher.cancel()
        assertEquals(listOf(true to false, false to true), seen)
        manager.cancelDownload(region)
        assertEquals(emptySet<String>(), manager.finishedIds.value)
    }

    @Test
    fun spaceForQueuedDownloadsIsNotPromisedTwice() = runTest {
        val second = sampleManifest("in-kerala", "Kerala")
        val alone = testStore.estimateRequiredBytes(second)
        val outstanding = testStore.outstandingBytes(testRegion)
        assertTrue(outstanding > 0)
        var free = alone + outstanding - 1
        val manager = createManager(availableBytes = { free })
        manager.enqueueDownload(testRegion).getOrThrow()
        assertTrue(manager.enqueueDownload(second).exceptionOrNull() is InsufficientStorageException)
        free += 1
        manager.enqueueDownload(second).getOrThrow()

        // A paused download holds no space back.
        manager.cancelDownload(second.regionId)
        manager.pauseDownload(testRegion.regionId)
        free = alone
        manager.enqueueDownload(second).getOrThrow()
    }

    @Test
    fun obsoleteFilesFreeSpaceWithoutInflatingProgress() = runTest {
        val region = testRegion.regionId
        testStore.saveStagingManifest(testRegion)
        val staging = testStore.stagingDirFor(region)
        val obsoleteMap = File(staging, "map.pmtiles.part").apply { writeBytes(ByteArray(4000)) }
        val obsoleteIndex = File(staging, "places.sqlite.zst").apply { writeBytes(ByteArray(2000)) }
        val retained = File(staging, "valhalla_tiles.tar.zst.part").apply { writeBytes(ByteArray(1000)) }
        val latest = testRegion.copy(
            buildId = "20270120T000000Z",
            buildDate = "2027-01-20",
            files = testRegion.files.map { if (it.role == "routing") it else it.copy(sha256 = "e".repeat(64)) },
        )
        val minimum = testStore.estimateRequiredBytes(latest, retained.length()) - obsoleteMap.length() - obsoleteIndex.length()
        var free = minimum - 1
        val manager = createManager(latest, availableBytes = { free })
        val entry = latest.toCatalogEntry().copy(files = null)
        assertTrue(manager.resumeOrRetry(region, entry).exceptionOrNull() is InsufficientStorageException)
        assertTrue(obsoleteMap.exists() && obsoleteIndex.exists())
        assertEquals(testRegion, testStore.loadStagingManifest(region))

        free = minimum
        manager.resumeOrRetry(region, entry).getOrThrow()
        assertFalse(obsoleteMap.exists() || obsoleteIndex.exists())
        assertEquals(1000L, retained.length())
        assertEquals(1000L, manager.downloads.value.getValue(region).downloadedBytes)

        // WorkManager sees free space after cleanup and cannot credit the deleted files a second time.
        val error = runCatching { manager.createEngine().downloadAndInstall(latest) }.exceptionOrNull()
        assertTrue(error is InsufficientStorageException)
        assertEquals(testStore.estimateRequiredBytes(latest, retained.length()), (error as InsufficientStorageException).requiredBytes)
    }

    @Test
    fun failedVerificationReportsOnlyRetainedBytes() = runTest {
        val region = testRegion.regionId
        testStore.saveStagingManifest(testRegion)
        val staging = testStore.stagingDirFor(region)
        val files = testRegion.files.map { spec ->
            File(staging, "${spec.filename}.part").apply { writeBytes(ByteArray(spec.compressedBytes.toInt())) }
        }
        val manager = createManager()
        val id = UUID.randomUUID()
        val tags = setOf(AndroidRegionWorkScheduler.regionTag(region))
        manager.reconcileWorkInfos(listOf(WorkInfo(id, WorkInfo.State.RUNNING, tags)))
        assertEquals(testRegion.totalCompressedBytes, manager.downloads.value.getValue(region).downloadedBytes)
        assertTrue(files.last().delete())
        manager.reconcileWorkInfos(listOf(WorkInfo(id, WorkInfo.State.FAILED, tags)))
        val failed = manager.downloads.value.getValue(region)
        assertEquals(RegionDownloadStatus.FAILED, failed.status)
        assertEquals(15_000L, failed.downloadedBytes)
        assertTrue(failed.progressFraction < 1f)
    }

    @Test
    fun wrongRegionManifestIsNeverScheduled() = runTest {
        val scheduler = RecordingWorkScheduler()
        val manager = createManager(scheduler = scheduler)
        val entry = testRegion.toCatalogEntry().copy(regionId = "in-kerala", files = null)
        assertTrue(manager.enqueueCatalogEntry(entry).isFailure)
        assertTrue(manager.resumeOrRetry(entry.regionId).isFailure)
        assertTrue(scheduler.enqueued.isEmpty())
    }

    @Test
    fun mismatchedGrantIsRejectedBeforeTransfer() = runTest {
        val client = StaticGrantCatalogClient("http://127.0.0.1:1", testRegion.copy(buildId = "20270120T000000Z"))
        val engine = RegionPackDownloadEngine(testStore, client, availableBytesProvider = { Long.MAX_VALUE })
        val error = runCatching { engine.downloadAndInstall(testRegion) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertFalse(RegionDownloadWorker.isRetryableFailure(error!!))
    }

    @Test
    fun stalePartialResponseDoesNotOverwriteGoodBytes() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            ex.responseHeaders.add("Content-Range", "bytes 4-5/6")
            ex.sendResponseHeaders(206, 2)
            ex.responseBody.use { it.write(byteArrayOf(4, 5)) }
        }
        server.start()
        try {
            val part = tempFolder.newFile("test.part")
            val original = byteArrayOf(0, 1, 2)
            part.writeBytes(original)
            val error = runCatching {
                ResumableFileDownloader().downloadFile("http://127.0.0.1:${server.address.port}/", part, 6)
            }.exceptionOrNull()
            assertArrayEquals(original, part.readBytes())
            assertTrue(error is IOException)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rejectsCleartextPackUrlsBeforeNetworkAccess() = runTest {
        val client = StaticGrantCatalogClient("http://192.0.2.1", testRegion)
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Unexpected network call") }.build()
        val engine = RegionPackDownloadEngine(testStore, client, ResumableFileDownloader(http), availableBytesProvider = { Long.MAX_VALUE })
        val error = runCatching { engine.downloadAndInstall(testRegion) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun grantCannotOverrideHostOrResumeOffset() = runTest {
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Unexpected network call") }.build()
        val downloader = ResumableFileDownloader(http)
        for (name in listOf("host", "Range")) {
            val error = runCatching {
                downloader.downloadFile("https://example.invalid/map", tempFolder.newFile(), 10, mapOf(name to "wrong"))
            }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        }
    }

    @Test
    fun failedWorkRetriesWithFreshManifestEvenWhenCatalogIsStale() = runTest {
        testStore.saveStagingManifest(testRegion)
        val latest = testRegion.copy(buildId = "20270120T000000Z", buildDate = "2027-01-20")
        val manager = createManager(latest)
        val tag = AndroidRegionWorkScheduler.regionTag(testRegion.regionId)
        manager.reconcileWorkInfos(listOf(WorkInfo(UUID.randomUUID(), WorkInfo.State.FAILED, setOf(tag))))
        manager.resumeOrRetry(testRegion.regionId, testRegion.toCatalogEntry()).getOrThrow()
        assertEquals(latest, testStore.loadStagingManifest(testRegion.regionId))
    }

    @Test
    fun retryPolicyDistinguishesTransientErrorsFromPermanentFailures() {
        assertTrue(RegionDownloadWorker.isRetryableFailure(IOException("interrupted")))
        assertTrue(RegionDownloadWorker.isRetryableFailure(HttpDownloadException(503, true, "busy")))
        assertFalse(RegionDownloadWorker.isRetryableFailure(HttpDownloadException(403, false, "denied")))
        assertFalse(RegionDownloadWorker.isRetryableFailure(ChecksumMismatchException("map", "a", "b")))
        assertFalse(RegionDownloadWorker.isRetryableFailure(InsufficientStorageException(42, 1, "full")))
    }

    private fun sampleManifest(id: String, name: String): RegionPackManifest = RegionPackManifest(
        schemaVersion = 1,
        regionId = id,
        displayName = name,
        countryCode = "IN",
        buildId = "20261220T000000Z",
        buildDate = "2026-12-20T00:00:00Z",
        bbox = RegionBbox(76.0, 8.0, 80.0, 13.0),
        osmTimestamp = "2026-12-20T00:00:00Z",
        files = listOf(
            RegionPackFile("map.pmtiles", "a".repeat(64), 10_000L, 10_000L, role = "map", compression = "none"),
            RegionPackFile("valhalla_tiles.tar.zst", "b".repeat(64), 5_000L, 10_000L, role = "routing", uncompressedSha256 = "d".repeat(64), compression = "zstd"),
            RegionPackFile("places.sqlite.zst", "c".repeat(64), 2_000L, 5_000L, role = "search", uncompressedSha256 = "e".repeat(64), compression = "zstd"),
        ),
    )

    private fun startRangeServer(
        files: Map<String, ByteArray>,
        supportRange: Boolean = true,
        seenRanges: MutableList<String?> = mutableListOf(),
    ): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        for ((path, payload) in files) {
            server.createContext(path) { ex: HttpExchange ->
                val rangeHeader = ex.requestHeaders.getFirst("Range")
                seenRanges.add(rangeHeader)
                if (supportRange && rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                    val start = rangeHeader.removePrefix("bytes=").substringBefore("-").toInt()
                    val slice = payload.copyOfRange(start, payload.size)
                    ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                    ex.sendResponseHeaders(206, slice.size.toLong())
                    ex.responseBody.use { it.write(slice) }
                } else {
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
            }
        }
        server.start()
        return server
    }

    private class StaticGrantCatalogClient(
        private val baseUrl: String,
        private val manifest: RegionPackManifest,
    ) : RegionCatalogClient {
        var lastChannel: UpdateCadence? = null
        var manifestFetchCount: Int = 0
        var expireFirstRoutingUrl = false
        var grantCount = 0
        override val isRemoteConfigured: Boolean = true
        override suspend fun fetchCatalog(): Result<RegionCatalog> =
            Result.success(RegionCatalog(regions = listOf(manifest.toCatalogEntry())))

        override suspend fun fetchManifest(regionId: String): Result<RegionPackManifest> {
            manifestFetchCount++
            return Result.success(manifest)
        }

        override suspend fun requestDownloadGrant(
            regionId: String,
            fileNames: List<String>,
            channel: UpdateCadence?,
        ): Result<RegionDownloadGrant> {
            grantCount++
            lastChannel = channel
            return Result.success(
                RegionDownloadGrant(
                    regionId = regionId,
                    buildId = manifest.buildId,
                    buildDate = manifest.buildDate,
                    channel = channel?.wireValue,
                    files = fileNames.map { name ->
                        val path = if (expireFirstRoutingUrl && grantCount == 1 && name == RegionPackManifest.FILE_VALHALLA_TILES) "expired" else name
                        PresignedFileUrl(filename = name, url = "$baseUrl/$path")
                    },
                ),
            )
        }
    }

    private class FakeEntitlementRepository(initial: EntitlementState) : EntitlementRepository {
        val mutable = MutableStateFlow(initial)
        override val state: StateFlow<EntitlementState> = mutable
        override suspend fun refresh(): Result<EntitlementState> = Result.success(mutable.value)
    }

    private class RecordingWorkScheduler : RegionWorkScheduler {
        val enqueued = mutableListOf<Pair<String, Boolean>>()
        val cancelled = mutableListOf<String>()
        var lastId = UUID.randomUUID()
        override fun enqueue(manifest: RegionPackManifest, wifiOnly: Boolean): UUID {
            enqueued.add(manifest.regionId to wifiOnly)
            lastId = UUID.randomUUID()
            return lastId
        }
        override fun cancel(regionId: String) {
            cancelled.add(regionId)
        }
    }
}
