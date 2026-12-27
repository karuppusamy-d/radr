package net.techbuz.ridehud.data.map.catalog

import com.github.luben.zstd.ZstdOutputStream
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.map.OfflineRegionStore
import net.techbuz.ridehud.data.map.RegionSource
import net.techbuz.ridehud.offline.valhalla.ValhallaTileSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

class RegionPackStoreAndCryptoTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun verifiesSha256AndRejectsMismatch() {
        val file = File(tempFolder.root, "sample.bin")
        val payload = "ridehud-offline-region-pack".encodeToByteArray()
        file.writeBytes(payload)

        val expected = RegionPackCrypto.sha256Hex(payload)
        assertTrue(RegionPackCrypto.verifySha256(file, expected))
        assertTrue(RegionPackCrypto.verifySha256(file, expected.uppercase()))
        assertFalse(RegionPackCrypto.verifySha256(file, "0".repeat(64)))

        val err = runCatching {
            RegionPackCrypto.requireSha256(file, "0".repeat(64), "sample.bin")
        }.exceptionOrNull()
        assertTrue(err is ChecksumMismatchException)
    }

    @Test
    fun installsValhallaTarExtractAndPlacesSqliteAtomicallyWithUncompressedShaChecks() = runTest {
        val mapsDir = File(tempFolder.root, "maps")
        val regionsDir = File(tempFolder.root, "regions")
        val store = OfflineRegionStore(mapsDir = mapsDir, regionsDir = regionsDir, storageHeadroomBytes = 1024L)

        // Keep manual SAF import working alongside structured packs.
        val manual = store.importFromStream("manual.pmtiles", ByteArrayInputStream(validPmtilesBytes(200))).getOrThrow()
        assertEquals(RegionSource.MANUAL_IMPORT, manual.source)

        val v1 = stageTestPack(
            store = store,
            regionId = "in-tamil-nadu",
            displayName = "Tamil Nadu",
            buildDate = "2026-01-15T00:00:00Z",
            tileContent = "valhalla-tile-v1",
            placesPayload = validSqliteBytes("v1-places"),
        )

        val installedV1 = store.installPackFromStaging(v1).getOrThrow()
        assertEquals("in-tamil-nadu", installedV1.manifest.regionId)
        assertEquals("2026-01-15T00:00:00Z", installedV1.manifest.buildDate)
        assertTrue(installedV1.mapFile.isFile)
        assertEquals(OfflineRegionStore.VALHALLA_TILES_FILE_NAME, installedV1.valhallaTilesFile.name)
        assertTrue(installedV1.valhallaTilesFile.isFile)
        assertTrue(ValhallaTileSource.extract(installedV1.valhallaTilesFile).isInstalled())
        assertTrue(installedV1.placesDbFile.readBytes().toString(Charsets.ISO_8859_1).contains("v1-places"))
        assertFalse(store.stagingDirFor("in-tamil-nadu").exists())

        // Manual import and structured pack coexist cleanly.
        val allRegions = store.listRegions()
        assertEquals(2, allRegions.size)
        assertEquals(1, store.installedPackCount())
        val packRegion = allRegions.firstOrNull { it.regionId == "in-tamil-nadu" }
        assertEquals(installedV1.mapFile, packRegion?.file)
        assertEquals(installedV1.valhallaTilesFile, packRegion?.valhallaTilesFile)
        assertEquals(installedV1.placesDbFile, packRegion?.placesDbFile)

        // Update to v2 atomically swaps valhalla_tiles.tar and places.sqlite.
        val v2 = stageTestPack(
            store = store,
            regionId = "in-tamil-nadu",
            displayName = "Tamil Nadu",
            buildDate = "2026-04-15T00:00:00Z",
            tileContent = "valhalla-tile-v2",
            placesPayload = validSqliteBytes("v2-places"),
        )
        val freeState = EntitlementState(RideHudTier.FREE, DistributionChannel.FOSS, billingAvailable = false)
        assertTrue(store.checkUpdate(v2, freeState) is RegionUpdateStatus.UpdateAvailable)

        val installedV2 = store.installPackFromStaging(v2).getOrThrow()
        assertEquals("2026-04-15T00:00:00Z", installedV2.manifest.buildDate)
        assertTrue(installedV2.valhallaTilesFile.readBytes().toString(Charsets.ISO_8859_1).contains("valhalla-tile-v2"))
        assertTrue(installedV2.placesDbFile.readBytes().toString(Charsets.ISO_8859_1).contains("v2-places"))

        // Failed update (tampered uncompressed_sha256) leaves v2 intact on disk.
        val stagedV3 = stageTestPack(
            store = store,
            regionId = "in-tamil-nadu",
            displayName = "Tamil Nadu",
            buildDate = "2026-07-15T00:00:00Z",
            tileContent = "valhalla-tile-v3",
            placesPayload = validSqliteBytes("v3-places"),
        )
        val corruptUncompressedV3 = stagedV3.copy(
            files = stagedV3.files.map { f ->
                if (f.filename == RegionPackManifest.FILE_PLACES_SQLITE) f.copy(uncompressedSha256 = "f".repeat(64)) else f
            },
        )
        assertTrue(store.installPackFromStaging(corruptUncompressedV3).isFailure)
        assertEquals(stagedV3.totalCompressedBytes, store.stagedBytesFor(stagedV3))
        assertEquals("2026-04-15T00:00:00Z", store.getInstalledPack("in-tamil-nadu")?.manifest?.buildDate)
        assertTrue(installedV2.placesDbFile.readBytes().toString(Charsets.ISO_8859_1).contains("v2-places"))

        assertTrue(store.deleteRegion(OfflineRegionStore.packSelectionKey("in-tamil-nadu")))
        assertEquals(0, store.installedPackCount())
        assertEquals(1, store.listRegions().size)
    }

    @Test
    fun rejectsCorruptSqliteOrTarHeaderDuringZstdInstall() = runTest {
        val store = OfflineRegionStore(
            mapsDir = File(tempFolder.root, "maps"),
            regionsDir = File(tempFolder.root, "regions"),
            storageHeadroomBytes = 1024L,
        )
        val invalidSqlite = ByteArray(128) { 0x42 }
        val manifest = stageTestPack(
            store = store,
            regionId = "in-goa",
            displayName = "Goa",
            buildDate = "2026-12-20T00:00:00Z",
            tileContent = "tile-data",
            placesPayload = invalidSqlite,
        )
        val result = store.installPackFromStaging(manifest)
        assertTrue(result.isFailure)
        assertEquals(0, store.installedPackCount())
    }

    @Test
    fun storageBudgetAccountsForStagedBytesAndHeadroom() {
        val store = OfflineRegionStore(
            mapsDir = File(tempFolder.root, "maps"),
            regionsDir = File(tempFolder.root, "regions"),
            storageHeadroomBytes = 10_000L,
        )
        val manifest = RegionPackManifest(
            schemaVersion = 1,
            regionId = "in-kerala",
            displayName = "Kerala",
            countryCode = "IN",
            buildDate = "2026-12-20T00:00:00Z",
            bbox = RegionBbox(74.86, 8.29, 77.42, 12.79),
            osmTimestamp = "2026-12-20T00:00:00Z",
            files = listOf(
                RegionPackFile("map.pmtiles", "a".repeat(64), 100_000L, 100_000L, role = "map", compression = "none"),
                RegionPackFile("valhalla_tiles.tar.zst", "b".repeat(64), 50_000L, 120_000L, role = "routing", uncompressedSha256 = "d".repeat(64), compression = "zstd"),
                RegionPackFile("places.sqlite.zst", "c".repeat(64), 20_000L, 40_000L, role = "search", uncompressedSha256 = "e".repeat(64), compression = "zstd"),
            ),
        )
        // Fresh download requires: 170,000 compressed + 160,000 decompressed archives + 10,000 headroom = 340,000 bytes.
        val tight = store.checkStorageBudget(manifest, availableBytes = 300_000L, existingStagedBytes = 0L)
        assertFalse(tight.hasSufficientSpace)
        assertEquals(40_000L, tight.deficitBytes)

        // With 100,000 already staged, remaining requirement drops to 240,000 bytes.
        val resumed = store.checkStorageBudget(manifest, availableBytes = 300_000L, existingStagedBytes = 100_000L)
        assertTrue(resumed.hasSufficientSpace)
        assertEquals(0L, resumed.deficitBytes)
        assertNotNull(resumed)
    }

    companion object {
        fun validPmtilesBytes(extraSize: Int = 256): ByteArray {
            val bytes = ByteArray(OfflineRegionStore.PMTILES_V3_MAGIC.size + extraSize)
            OfflineRegionStore.PMTILES_V3_MAGIC.copyInto(bytes)
            for (i in OfflineRegionStore.PMTILES_V3_MAGIC.size until bytes.size) {
                bytes[i] = (i and 0x7F).toByte()
            }
            return bytes
        }

        // Produces a 128+ byte payload with the 16-byte SQLite 3 file magic header required by ZstdDecompressor.
        fun validSqliteBytes(marker: String = "places"): ByteArray {
            val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
            val markerBytes = marker.toByteArray(StandardCharsets.UTF_8)
            val bytes = ByteArray(maxOf(128, magic.size + markerBytes.size + 16))
            magic.copyInto(bytes, 0)
            markerBytes.copyInto(bytes, 32)
            return bytes
        }

        fun compressZst(raw: ByteArray, dest: File) {
            ZstdOutputStream(FileOutputStream(dest)).use { it.write(raw) }
        }

        fun compressZstBytes(raw: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            ZstdOutputStream(out).use { it.write(raw) }
            return out.toByteArray()
        }

        // Builds a minimal POSIX USTAR tar archive with valid header checksum matching Valhalla's indexed extract format.
        fun buildTarBytes(entries: Map<String, ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            for ((name, data) in entries) {
                val header = ByteArray(512)
                val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
                System.arraycopy(nameBytes, 0, header, 0, minOf(nameBytes.size, 100))
                writeOctal(header, 100, 8, 0b110_100_100)
                writeOctal(header, 108, 8, 0)
                writeOctal(header, 116, 8, 0)
                writeOctal(header, 124, 12, data.size.toLong())
                writeOctal(header, 136, 12, 1_700_000_000L)
                for (i in 148 until 156) header[i] = ' '.code.toByte()
                header[156] = '0'.code.toByte()
                "ustar".toByteArray(StandardCharsets.US_ASCII).copyInto(header, 257)
                "00".toByteArray(StandardCharsets.US_ASCII).copyInto(header, 263)

                var checksum = 0L
                for (b in header) checksum += (b.toInt() and 0xFF)
                writeOctal(header, 148, 7, checksum)
                header[155] = ' '.code.toByte()

                out.write(header)
                out.write(data)
                val pad = (512 - (data.size % 512)) % 512
                if (pad > 0) out.write(ByteArray(pad))
            }
            out.write(ByteArray(1024))
            return out.toByteArray()
        }

        private fun writeOctal(header: ByteArray, offset: Int, length: Int, value: Long) {
            val octal = value.toString(8).padStart(length - 1, '0')
            val bytes = octal.toByteArray(StandardCharsets.US_ASCII)
            System.arraycopy(bytes, 0, header, offset, bytes.size)
            header[offset + length - 1] = 0
        }

        fun stageTestPack(
            store: OfflineRegionStore,
            regionId: String,
            displayName: String,
            buildDate: String,
            tileContent: String,
            placesPayload: ByteArray,
        ): RegionPackManifest {
            val staging = store.stagingDirFor(regionId)
            staging.mkdirs()

            val mapBytes = validPmtilesBytes(512)
            val mapFile = File(staging, RegionPackManifest.FILE_MAP_PMTILES)
            mapFile.writeBytes(mapBytes)

            val tarBytes = buildTarBytes(
                mapOf(
                    "index.bin" to ByteArray(32) { 1 },
                    "0/000/123.gph" to tileContent.encodeToByteArray(),
                ),
            )
            val valhallaFile = File(staging, RegionPackManifest.FILE_VALHALLA_TILES)
            compressZst(tarBytes, valhallaFile)

            val placesFile = File(staging, RegionPackManifest.FILE_PLACES_SQLITE)
            compressZst(placesPayload, placesFile)

            assertArrayEquals(OfflineRegionStore.PMTILES_V3_MAGIC, mapBytes.copyOfRange(0, 8))

            return RegionPackManifest(
                schemaVersion = 1,
                regionId = regionId,
                displayName = displayName,
                countryCode = "IN",
                buildId = "20261220T000000Z",
                buildDate = buildDate,
                bbox = RegionBbox(76.23, 8.07, 80.35, 13.56),
                osmTimestamp = buildDate,
                files = listOf(
                    RegionPackFile(
                        filename = RegionPackManifest.FILE_MAP_PMTILES,
                        role = RegionPackFile.ROLE_MAP,
                        sha256 = RegionPackCrypto.sha256Hex(mapFile),
                        compressedBytes = mapFile.length(),
                        uncompressedBytes = mapFile.length(),
                        compression = RegionPackFile.COMPRESSION_NONE,
                    ),
                    RegionPackFile(
                        filename = RegionPackManifest.FILE_VALHALLA_TILES,
                        role = RegionPackFile.ROLE_ROUTING,
                        sha256 = RegionPackCrypto.sha256Hex(valhallaFile),
                        uncompressedSha256 = RegionPackCrypto.sha256Hex(tarBytes),
                        compressedBytes = valhallaFile.length(),
                        uncompressedBytes = tarBytes.size.toLong(),
                        compression = RegionPackFile.COMPRESSION_ZSTD,
                    ),
                    RegionPackFile(
                        filename = RegionPackManifest.FILE_PLACES_SQLITE,
                        role = RegionPackFile.ROLE_SEARCH,
                        sha256 = RegionPackCrypto.sha256Hex(placesFile),
                        uncompressedSha256 = RegionPackCrypto.sha256Hex(placesPayload),
                        compressedBytes = placesFile.length(),
                        uncompressedBytes = placesPayload.size.toLong(),
                        compression = RegionPackFile.COMPRESSION_ZSTD,
                    ),
                ),
            )
        }
    }
}
