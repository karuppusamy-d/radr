package com.radr.app.data.map.download

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementRepository
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.RadrTier
import com.radr.app.data.map.OfflineRegionStore
import com.radr.app.data.map.catalog.ChecksumMismatchException
import com.radr.app.data.map.catalog.PresignedFileUrl
import com.radr.app.data.map.catalog.RegionBbox
import com.radr.app.data.map.catalog.RegionCatalog
import com.radr.app.data.map.catalog.RegionCatalogClient
import com.radr.app.data.map.catalog.RegionCatalogEntry
import com.radr.app.data.map.catalog.RegionDownloadGate
import com.radr.app.data.map.catalog.RegionDownloadGrant
import com.radr.app.data.map.catalog.RegionPackCrypto
import com.radr.app.data.map.catalog.RegionPackFile
import com.radr.app.data.map.catalog.RegionPackManifest
import com.radr.app.data.map.catalog.RegionPackStoreAndCryptoTest
import com.radr.app.data.map.catalog.UpdateCadence
import com.radr.app.data.settings.RadrPreferencesRepository
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress

class ResumableDownloadTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
            val engine = RegionPackDownloadEngine(
                store = store,
                catalogClient = client,
                availableBytesProvider = { 50L * 1024L * 1024L },
            )

            val statuses = mutableListOf<RegionDownloadStatus>()
            val installed = engine.downloadAndInstall(manifest, channel = UpdateCadence.MONTHLY) { progress ->
                if (statuses.lastOrNull() != progress.status) statuses.add(progress.status)
            }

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
        val prefs = RadrPreferencesRepository(dataStore)
        val store = OfflineRegionStore(
            mapsDir = File(tempFolder.root, "maps"),
            regionsDir = File(tempFolder.root, "regions"),
            storageHeadroomBytes = 1024L,
        )
        val entitlements = FakeEntitlementRepository(
            EntitlementState(RadrTier.FREE, DistributionChannel.FOSS, billingAvailable = false, freeRegionQuota = 2),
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

        // Summary catalog entry (without inline files) resolves full manifest via fetchManifest before enqueueing.
        val summaryEntry1 = RegionCatalogEntry(
            regionId = "in-tamil-nadu",
            displayName = "Tamil Nadu",
            countryCode = "IN",
            bbox = RegionBbox(76.0, 8.0, 80.0, 13.0),
            buildId = "20261220T000000Z",
            buildDate = "2026-12-20T00:00:00Z",
            osmTimestamp = "2026-12-20T00:00:00Z",
            downloadBytes = 17_000L,
            installBytes = 25_000L,
            tier = "free",
            files = null,
        )
        assertTrue(manager.enqueueCatalogEntry(summaryEntry1).isSuccess)
        assertEquals(1, client.manifestFetchCount)
        assertEquals(listOf("in-tamil-nadu" to true), scheduler.enqueued)

        // Toggle Wi-Fi-only off and enqueue second pack.
        manager.setWifiOnly(false)
        assertFalse(manager.wifiOnlyDownloads.value)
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
            lastChannel = channel
            return Result.success(
                RegionDownloadGrant(
                    regionId = regionId,
                    buildId = manifest.buildId,
                    buildDate = manifest.buildDate,
                    channel = channel?.wireValue,
                    files = fileNames.map { name -> PresignedFileUrl(filename = name, url = "$baseUrl/$name") },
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
        override fun enqueue(manifest: RegionPackManifest, wifiOnly: Boolean) {
            enqueued.add(manifest.regionId to wifiOnly)
        }
        override fun cancel(regionId: String) {
            cancelled.add(regionId)
        }
    }
}
