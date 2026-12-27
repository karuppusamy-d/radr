package net.techbuz.ridehud.data.map.online

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketException

class OpenFreeMapTilesTest {

    private val requested = ArrayList<String>()
    private var build = "20261220_pt"
    private var tileHost = "https://tiles.openfreemap.org"
    private var online = true
    private var now = 1_000_000_000L
    private var covered = false
    private var listCode = 200
    private var list: String? = null

    private val client = OkHttpClient.Builder()
        .addInterceptor(OpenFreeMapTiles({ _, _, _ -> covered }, nowMs = { now }))
        .addInterceptor { chain ->
            val url = chain.request().url.toString()
            requested += url
            if (!online) throw IOException("offline")
            val (code, body) = when {
                url == OpenFreeMapTiles.TILE_JSON_URL -> listCode to (list ?: """{"tiles":["$tileHost/planet/$build/{z}/{x}/{y}.pbf"]}""")
                "/$build/" in url -> 200 to "tile"
                "openfreemap" in url -> 404 to ""
                else -> 200 to "other"
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m")
                .header("Cache-Control", "max-age=315360000, public").body(body.toResponseBody()).build()
        }
        .build()

    private fun get(url: String): Response = client.newCall(Request.Builder().url(url).build()).execute()

    private fun tile(z: Int = 14, x: Int = 11744, y: Int = 7600) =
        get(OpenFreeMapTiles.TEMPLATE.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y"))

    @Test
    fun aTileInsideDownloadedRegionsSendsNothing() {
        covered = true
        tile().use { response ->
            assertEquals(204, response.code)
            assertEquals("max-age=0, must-revalidate", response.header("Cache-Control"))
        }
        assertTrue(requested.isEmpty())
    }

    @Test
    fun otherTilesUseTheCurrentBuildAndExpireInAWeek() {
        tile().use { response ->
            assertEquals("tile", response.body.string())
            assertEquals("max-age=604800", response.header("Cache-Control"))
        }
        tile(z = 9, x = 367, y = 237).close()
        assertEquals(
            listOf(
                "https://tiles.openfreemap.org/planet",
                "https://tiles.openfreemap.org/planet/20261220_pt/14/11744/7600.pbf",
                "https://tiles.openfreemap.org/planet/20261220_pt/9/367/237.pbf",
            ),
            requested,
        )
    }

    @Test
    fun aRemovedBuildIsReplacedOnce() {
        tile().close()
        build = "20261227_pt"
        now += 60L * 60 * 1000
        requested.clear()
        tile().use { assertEquals("tile", it.body.string()) }
        assertEquals("https://tiles.openfreemap.org/planet/20261227_pt/14/11744/7600.pbf", requested.last())
        assertEquals(3, requested.size)
    }

    @Test
    fun aMissingTileDoesNotRefetchTheListEachTime() {
        tile().close()
        build = "20261227_pt"
        requested.clear()
        repeat(3) { tile().use { assertEquals(404, it.code) } }
        assertEquals(3, requested.size)
    }

    @Test
    fun yesterdaysAddressSurvivesALostSignal() {
        tile().close()
        now += 48L * 60 * 60 * 1000
        online = false
        requested.clear()
        assertThrows(IOException::class.java) { tile() }
        assertEquals("https://tiles.openfreemap.org/planet/20261220_pt/14/11744/7600.pbf", requested.last())
    }

    @Test
    fun aBadTileListIsAnErrorMapLibreRetries() {
        listCode = 503
        assertThrows(SocketException::class.java) { tile() }
        listCode = 200
        list = "<html>Sign in to this Wi-Fi</html>"
        assertThrows(SocketException::class.java) { tile() }
        list = null
        online = false
        assertThrows(SocketException::class.java) { tile() }
        online = true
        tile().use { assertEquals("tile", it.body.string()) }
    }

    @Test
    fun aMissingTileIsRetriedWhenTheNewAddressCannotBeRead() {
        tile().close()
        build = "20261227_pt"
        now += 60L * 60 * 1000
        listCode = 503
        assertThrows(SocketException::class.java) { tile() }
        listCode = 200
        tile().use { assertEquals("tile", it.body.string()) }
    }

    @Test
    fun aListPointingElsewhereIsRefused() {
        listOf("https://evil.example", "http://tiles.openfreemap.org").forEach { host ->
            tileHost = host
            requested.clear()
            assertThrows(IOException::class.java) { tile() }
            assertEquals(listOf("https://tiles.openfreemap.org/planet"), requested)
        }
    }

    @Test
    fun malformedAddressesNeverReachTheNetwork() {
        assertThrows(IOException::class.java) { tile(z = 15) }
        assertThrows(IOException::class.java) { tile(z = 3, x = 8, y = 0) }
        assertTrue(requested.isEmpty())
    }

    @Test
    fun otherMapServersAreLeftAlone() {
        covered = true
        get("https://tiles.example.com/1/2/3.pbf").use { assertEquals("other", it.body.string()) }
    }
}
