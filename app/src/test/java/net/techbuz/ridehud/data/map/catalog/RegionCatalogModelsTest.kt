package net.techbuz.ridehud.data.map.catalog

import net.techbuz.ridehud.data.map.download.RegionDownloadWorker
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.data.navigation.BackendProxyConfig
import net.techbuz.ridehud.di.createRegionCatalogClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress

class RegionCatalogModelsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val validHashA = "a".repeat(64)
    private val validHashB = "b".repeat(64)
    private val validHashC = "c".repeat(64)
    private val validHashD = "d".repeat(64)
    private val validHashE = "e".repeat(64)

    private fun sampleM2ManifestJson(
        schemaVersion: Int = 1,
        regionId: String = "in-tamil-nadu",
        buildDate: String = "2026-12-20T01:02:03Z",
        bboxJson: String = "[76.23, 8.07, 80.35, 13.56]",
        includePlaces: Boolean = true,
        includeUncompressedShaOnZstd: Boolean = true,
    ): String {
        val uncompressedField = if (includeUncompressedShaOnZstd) """"uncompressed_sha256": "$validHashD",""" else ""
        val placesEntry = if (includePlaces) {
            """,
            {
              "filename": "places.sqlite.zst",
              "role": "search",
              "sha256": "$validHashC",
              "uncompressed_sha256": "$validHashE",
              "compressed_bytes": 18874368,
              "uncompressed_bytes": 52428800,
              "compression": "zstd"
            }"""
        } else {
            ""
        }
        return """
        {
          "schema_version": $schemaVersion,
          "region_id": "$regionId",
          "display_name": "Tamil Nadu",
          "country_code": "IN",
          "subdivision_codes": ["IN-TN"],
          "build_id": "20261220T010203Z",
          "build_date": "$buildDate",
          "bbox": $bboxJson,
          "osm_timestamp": "2026-12-20T00:00:00Z",
          "attribution": "Map data (c) OpenStreetMap contributors (ODbL).",
          "files": [
            {
              "filename": "map.pmtiles",
              "role": "map",
              "sha256": "$validHashA",
              "compressed_bytes": 193986560,
              "uncompressed_bytes": 193986560,
              "compression": "none"
            },
            {
              "filename": "valhalla_tiles.tar.zst",
              "role": "routing",
              "sha256": "$validHashB",
              $uncompressedField
              "compressed_bytes": 65011712,
              "uncompressed_bytes": 143025766,
              "compression": "zstd"
            }$placesEntry
          ]
        }
        """.trimIndent()
    }

    private fun sampleM2SummaryCatalogJson(): String = """
        {
          "schema_version": 1,
          "generated_at": "2026-12-20T02:00:00Z",
          "tier": "FREE",
          "update_cadence": "quarterly",
          "quota": { "unlimited": false, "max_regions": 2 },
          "regions": [
            {
              "region_id": "in-tamil-nadu",
              "display_name": "Tamil Nadu",
              "country_code": "IN",
              "subdivision_codes": ["IN-TN"],
              "bbox": [76.23, 8.07, 80.35, 13.56],
              "build_id": "20261220T010203Z",
              "build_date": "2026-12-20T01:02:03Z",
              "osm_timestamp": "2026-12-20T00:00:00Z",
              "download_bytes": 277872640,
              "install_bytes": 389441126,
              "tier": "free",
              "claimed": false,
              "available_on_tier": true
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesM2ManifestWithIsoTimestampAndUncompressedSha256() {
        val manifest = RegionCatalogJson.decodeManifest(sampleM2ManifestJson()).getOrThrow()

        assertEquals(1, manifest.schemaVersion)
        assertEquals("in-tamil-nadu", manifest.regionId)
        assertEquals("Tamil Nadu", manifest.displayName)
        assertEquals("IN", manifest.countryCode)
        assertEquals(listOf("IN-TN"), manifest.subdivisionCodes)
        assertEquals("20261220T010203Z", manifest.buildId)
        assertEquals("2026-12-20T01:02:03Z", manifest.buildDate)
        assertEquals("2026-12-20", RegionDates.formatShortDate(manifest.buildDate))
        assertEquals("India", manifest.resolvedCountryName)
        assertEquals(RegionBbox(76.23, 8.07, 80.35, 13.56), manifest.bbox)
        assertEquals(3, manifest.files.size)
        assertEquals(validHashD, manifest.valhallaTilesFile?.uncompressedSha256)
        assertEquals(validHashE, manifest.placesDbFile?.uncompressedSha256)
        assertEquals("zstd", manifest.valhallaTilesFile?.compression)
        assertEquals("routing", manifest.valhallaTilesFile?.role)

        val encoded = RegionCatalogJson.encodeManifest(manifest)
        val roundTripped = RegionCatalogJson.decodeManifest(encoded).getOrThrow()
        assertEquals(manifest, roundTripped)
    }

    @Test
    fun parsesPlainDateAndObjectBboxFormAndRejectsInvalidInputs() {
        val objBbox = """{"min_lon": 8.98, "min_lat": 47.27, "max_lon": 13.84, "max_lat": 50.56}"""
        val manifest = RegionCatalogJson.decodeManifest(
            sampleM2ManifestJson(buildDate = "2026-12-20", bboxJson = objBbox),
        ).getOrThrow()
        assertEquals(RegionBbox(8.98, 47.27, 13.84, 50.56), manifest.bbox)
        assertEquals("2026-12-20", RegionDates.formatShortDate(manifest.buildDate))

        assertTrue(RegionCatalogJson.decodeManifest(sampleM2ManifestJson(bboxJson = "[80.0, 10.0, 76.0, 13.0]")).isFailure)
        assertTrue(RegionCatalogJson.decodeManifest(sampleM2ManifestJson(schemaVersion = 2)).isFailure)
        assertTrue(RegionCatalogJson.decodeManifest(sampleM2ManifestJson(includePlaces = false)).isFailure)
        assertTrue(RegionCatalogJson.decodeManifest(sampleM2ManifestJson(includeUncompressedShaOnZstd = false)).isFailure)
        assertTrue(RegionCatalogJson.decodeManifest(sampleM2ManifestJson(regionId = "../escape")).isFailure)
    }

    @Test
    fun parsesM2SummaryCatalogWithoutInlineFiles() {
        val catalog = RegionCatalogJson.decodeCatalog(sampleM2SummaryCatalogJson()).getOrThrow()
        assertEquals(1, catalog.regions.size)
        val entry = catalog.regions.single()
        assertEquals("in-tamil-nadu", entry.regionId)
        assertEquals("20261220T010203Z", entry.buildId)
        assertEquals(277872640L, entry.resolvedDownloadBytes)
        assertEquals(389441126L, entry.resolvedInstallBytes)
        assertEquals("free", entry.tier)
        assertEquals(false, entry.claimed)
        assertEquals(true, entry.availableOnTier)
        assertNull(entry.files)
        assertNull(entry.toInlineManifestOrNull())
    }

    @Test
    fun bundledCatalogIncludesAllM2LaunchRegionsGroupedByCountry() {
        val groups = BundledRegionCatalog.catalog.groupedByCountry()
        assertEquals(listOf("Germany", "India", "United Kingdom", "United States"), groups.map { it.countryName })
        val indiaIds = groups.first { it.countryCode == "IN" }.regions.map { it.regionId }.toSet()
        assertEquals(
            setOf(
                "in-tamil-nadu",
                "in-kerala",
                "in-karnataka",
                "in-andhra-pradesh",
                "in-telangana",
                "in-goa",
                "in-puducherry",
            ),
            indiaIds,
        )
        assertTrue(BundledRegionCatalog.catalog.validate().isSuccess)
    }

    @Test
    fun bundledPreviewsOnlyProvideSizeEstimates() {
        BundledRegionCatalog.catalog.regions.forEach { entry ->
            assertNull(entry.files)
            assertTrue(entry.resolvedDownloadBytes > 0)
            assertTrue(entry.resolvedInstallBytes >= entry.resolvedDownloadBytes)
        }
    }

    @Test
    fun configuredManifestFailureSurvivesOfflineCatalogFallback() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            ex.sendResponseHeaders(503, -1)
            ex.close()
        }
        server.start()
        try {
            val client = CachingRegionCatalogClient(
                remote = HttpRegionCatalogClient("http://127.0.0.1:${server.address.port}"),
                cacheFile = File(tempFolder.root, "catalog_cache.json"),
            )
            val entry = client.fetchCatalog().getOrThrow().regions.first()
            val error = client.fetchManifest(entry.regionId).exceptionOrNull()
            assertEquals(503, (error as? RegionCatalogHttpException)?.statusCode)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun regionProxyDoesNotRedirectCredentials() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/regions/catalog") { ex ->
            ex.responseHeaders.add("Location", "/other")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/other") { ex ->
            ex.sendResponseHeaders(401, -1)
            ex.close()
        }
        server.start()
        try {
            val client = BackendProxyConfig("http://127.0.0.1:${server.address.port}") {
                BackendProxyAuthHeaders(appCheckToken = "token")
            }.createRegionCatalogClient()
            val error = client.fetchCatalog().exceptionOrNull()
            assertEquals(302, (error as? RegionCatalogHttpException)?.statusCode)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun interruptedErrorBodyKeepsTerminalHttpStatus() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            ex.responseHeaders.add("Connection", "close")
            ex.sendResponseHeaders(403, 100)
            ex.responseBody.write('{'.code)
            ex.close()
        }
        server.start()
        try {
            val client = HttpRegionCatalogClient("http://127.0.0.1:${server.address.port}")
            val denial = client.requestDownloadGrant("in-kerala", listOf("map.pmtiles")).exceptionOrNull()
            assertFalse(RegionDownloadWorker.isRetryableFailure(requireNotNull(denial)))
            assertEquals(403, (denial as RegionCatalogHttpException).statusCode)
            val error = client.fetchManifest("in-kerala").exceptionOrNull()
            assertEquals(403, (error as? RegionCatalogHttpException)?.statusCode)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun grantRateLimitRemainsRetryable() = runTest {
        assertGrantRetry(429, true)
    }

    @Test
    fun grantRetriesOnlyTimeoutsRateLimitsAndServerErrors() = runTest {
        for (code in listOf(400, 401, 403, 404, 409, 422, 499)) assertGrantRetry(code, false)
        for (code in listOf(408, 500, 503, 599)) assertGrantRetry(code, true)
    }

    private suspend fun assertGrantRetry(code: Int, retryable: Boolean) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            ex.sendResponseHeaders(code, -1)
            ex.close()
        }
        server.start()
        try {
            val client = HttpRegionCatalogClient("http://127.0.0.1:${server.address.port}")
            val error = client.requestDownloadGrant("in-kerala", listOf("map.pmtiles")).exceptionOrNull()
            assertEquals("HTTP $code", retryable, RegionDownloadWorker.isRetryableFailure(requireNotNull(error)))
            assertEquals(code, (error as RegionCatalogHttpException).statusCode)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun httpCatalogClientUsesM5RoutesForwardsAuthMapsErrorsAndCachesOffline() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var tokenVersion = 0
        val capturedHeaders = mutableListOf<Triple<String?, String?, String?>>()
        fun capture(headers: com.sun.net.httpserver.Headers) {
            capturedHeaders += Triple(
                headers.getFirst("Authorization"),
                headers.getFirst("X-Firebase-AppCheck"),
                headers.getFirst("X-Play-Purchase-Token"),
            )
        }
        var capturedDownloadUrlsBody: String? = null

        val grantJson = """
        {
          "region_id": "in-tamil-nadu",
          "build_id": "20261220T010203Z",
          "build_date": "2026-12-20T01:02:03Z",
          "channel": "quarterly",
          "tier": "FREE",
          "quota": { "unlimited": false, "remaining_regions": 1 },
          "expires_in_seconds": 900,
          "expires_at": "2026-12-20T02:15:00Z",
          "files": [
            {
              "filename": "map.pmtiles",
              "role": "map",
              "url": "https://r2.example/map.pmtiles?sig=1",
              "sha256": "$validHashA",
              "compressed_bytes": 193986560,
              "uncompressed_bytes": 193986560,
              "compression": "none"
            }
          ]
        }
        """.trimIndent()

        server.createContext("/v1/regions/catalog") { ex ->
            capture(ex.requestHeaders)
            val body = sampleM2SummaryCatalogJson().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/v1/regions/in-tamil-nadu/manifest") { ex ->
            capture(ex.requestHeaders)
            val body = sampleM2ManifestJson().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/v1/regions/in-tamil-nadu/download-urls") { ex ->
            capture(ex.requestHeaders)
            capturedDownloadUrlsBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val body = grantJson.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/v1/regions/quota-hit/download-urls") { ex ->
            val body = """{"error":{"code":"REGION_QUOTA_EXCEEDED"}}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(403, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/v1/regions/monthly-locked/download-urls") { ex ->
            val body = """{"error":{"code":"PRO_REQUIRED_FOR_MONTHLY_UPDATES"}}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(403, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val remote = BackendProxyConfig(baseUrl = "$baseUrl/") {
                tokenVersion++
                BackendProxyAuthHeaders(
                    bearerToken = "id-$tokenVersion",
                    appCheckToken = "token-$tokenVersion",
                    playPurchaseToken = "receipt-$tokenVersion",
                )
            }.createRegionCatalogClient()
            val cacheFile = File(tempFolder.root, "catalog_cache.json")
            val caching = CachingRegionCatalogClient(remote = remote, cacheFile = cacheFile)

            val fetched = caching.fetchCatalog().getOrThrow()
            assertEquals(1, fetched.regions.size)
            assertEquals("in-tamil-nadu", fetched.regions.first().regionId)
            assertEquals(false, fetched.regions.first().claimed)
            assertTrue(cacheFile.isFile)

            val manifest = caching.fetchManifest("in-tamil-nadu").getOrThrow()
            assertEquals("20261220T010203Z", manifest.buildId)

            val grant = caching.requestDownloadGrant(
                regionId = "in-tamil-nadu",
                fileNames = listOf("map.pmtiles"),
                channel = UpdateCadence.QUARTERLY,
            ).getOrThrow()
            assertEquals((1..3).map { Triple("Bearer id-$it", "token-$it", "receipt-$it") }, capturedHeaders)
            assertEquals(manifest.regionId, grant.regionId)
            assertEquals(manifest.buildId, grant.buildId)
            assertEquals(manifest.buildDate, grant.buildDate)
            assertEquals(manifest.mapFile?.sha256, grant.urlFor("map.pmtiles")?.sha256)
            assertTrue(grant.urlFor("map.pmtiles")!!.headers.isEmpty())
            assertEquals("https://r2.example/map.pmtiles?sig=1", grant.urlFor("map.pmtiles")?.url)
            assertEquals("2026-12-20T02:15:00Z", grant.expiresAt)
            assertEquals(900L, grant.expiresInSeconds)
            assertTrue(capturedDownloadUrlsBody.orEmpty().contains("\"channel\":\"quarterly\""))

            val quotaFailure = caching.requestDownloadGrant("quota-hit", listOf("map.pmtiles")).exceptionOrNull()
            assertTrue(quotaFailure is RegionQuotaExceededException)
            assertFalse(RegionDownloadWorker.isRetryableFailure(quotaFailure!!))

            val monthlyFailure = caching.requestDownloadGrant("monthly-locked", listOf("map.pmtiles"), UpdateCadence.MONTHLY).exceptionOrNull()
            assertTrue(monthlyFailure is ProMonthlyUpdatesRequiredException)
            assertFalse(RegionDownloadWorker.isRetryableFailure(monthlyFailure!!))

            // Stop server and verify offline read serves the persisted summary cache file.
            server.stop(0)
            val offlineCatalog = caching.fetchCatalog().getOrThrow()
            assertEquals(1, offlineCatalog.regions.size)
            assertNull(offlineCatalog.regions.first().claimed)
            assertNull(offlineCatalog.regions.first().availableOnTier)
            assertEquals("in-tamil-nadu", offlineCatalog.regions.first().regionId)
        } finally {
            server.stop(0)
        }
    }
}
