package net.techbuz.ridehud.data.map.download

import net.techbuz.ridehud.data.map.OfflineRegionStore
import net.techbuz.ridehud.data.map.catalog.ChecksumMismatchException
import net.techbuz.ridehud.data.map.catalog.HttpRegionCatalogClient
import net.techbuz.ridehud.data.map.catalog.RegionAuthHeadersProvider
import net.techbuz.ridehud.data.map.catalog.UpdateCadence
import net.techbuz.ridehud.offline.valhalla.archive.ZstdDecompressionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File
import java.net.Proxy

class RegionStagingSmokeTest {
    @Test
    fun resumeAcrossPublicationAndVerifyBeforeSwap() {
        val port = System.getenv("RIDEHUD_STAGING_PORT")?.toIntOrNull()
        val root = System.getenv("RIDEHUD_STAGING_DIR")?.let { File(it) }
        assumeNotNull(port, root)
        requireNotNull(root)
        val baseUrl = "http://127.0.0.1:$port"
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).build()
        val storage = http.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == "acct1234567890.r2.cloudflarestorage.com" && request.url.isHttps)
            check(request.headers.names().all { it == "Range" })
            val local = request.url.newBuilder().scheme("http").host("127.0.0.1").port(port!!).build()
            chain.proceed(request.newBuilder().url(local).build())
        }.build()
        var phase = "initial"
        val client = HttpRegionCatalogClient(
            baseUrl, http, RegionAuthHeadersProvider {
                mapOf("X-Firebase-AppCheck" to "fixture", "X-Fixture" to phase)
            },
        )
        val store = OfflineRegionStore(File(root, "maps"))
        val downloader = ResumableFileDownloader(storage, bufferBytes = 128)
        val engine = RegionPackDownloadEngine(store, client, downloader, availableBytesProvider = { 1L shl 30 })
        val channel = UpdateCadence.QUARTERLY
        runBlocking {
            val entry = client.fetchCatalog().getOrThrow().regions.single()
            val id = entry.regionId
            assertEquals("in-fixture", id)
            val first = client.fetchManifest(id).getOrThrow()
            assertEquals(entry.buildId, first.buildId)
            val staging = store.stagingDirFor(id)
            store.saveStagingManifest(first)
            val map = first.mapFile!!
            val grant = client.requestDownloadGrant(id, listOf(map.filename), channel).getOrThrow()
            val partial = File(staging, "map.pmtiles.part")
            val pause = runCatching {
                downloader.downloadFile(grant.files.single().url, partial, map.compressedBytes) { _, _ ->
                    throw CancellationException("Paused")
                }
            }.exceptionOrNull()
            assertTrue(pause is CancellationException)
            assertEquals(128L, partial.length())

            phase = "publish"
            assertEquals(first.buildId, client.fetchCatalog().getOrThrow().regions.single().buildId)
            phase = "pinned"
            assertEquals(first.buildId, engine.downloadAndInstall(first, channel = channel).manifest.buildId)

            // On day 90 only the graph remains byte-identical across builds.
            store.saveStagingManifest(first)
            for (spec in listOf(map, first.valhallaTilesFile!!)) {
                val old = File(root, "0/pack/${spec.filename}")
                File(staging, "${spec.filename}.part").writeBytes(old.readBytes().copyOf(128))
            }
            phase = "eligible"
            val stale = runCatching { engine.downloadAndInstall(first, channel = channel) }.exceptionOrNull()
            assertTrue(stale is IllegalArgumentException && stale.message.orEmpty().contains("build changed"))
            val second = client.fetchManifest(id).getOrThrow()
            assertEquals("20270201T000000Z", second.buildId)
            val corrupt = runCatching { engine.downloadAndInstall(second, channel = channel) }.exceptionOrNull()
            assertTrue(corrupt is ChecksumMismatchException)
            assertTrue(!File(staging, "places.sqlite.zst.part").exists())
            assertEquals(first.buildId, store.getInstalledPack(id)?.manifest?.buildId)
            val bad = second.copy(files = second.files.map {
                if (it.role == "search") it.copy(uncompressedSha256 = "0".repeat(64)) else it
            })
            val failure = runCatching { engine.downloadAndInstall(bad, channel = channel) }.exceptionOrNull()
            assertTrue(failure is ZstdDecompressionException && failure.message.orEmpty().contains("SHA-256 mismatch"))
            assertEquals(first.buildId, store.getInstalledPack(id)?.manifest?.buildId)
            assertEquals(second.buildId, engine.downloadAndInstall(second, channel = channel).manifest.buildId)
            assertTrue(!staging.exists())
        }
    }
}
