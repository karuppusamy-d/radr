package net.techbuz.ridehud.data.map.online

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException

// OpenFreeMap's tile address carries a build date that changes, so the map style uses a fixed local address and this gate fills in the real one.
class OpenFreeMapTiles(
    // Blocking; true when downloaded regions already draw the whole tile.
    private val coveredOffline: (z: Int, x: Int, y: Int) -> Boolean,
    private val tileJsonUrl: HttpUrl = TILE_JSON_URL.toHttpUrl(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) : Interceptor {

    private class Template(val value: String, val fetchedAtMs: Long)

    private val lock = Any()
    private var template: Template? = null

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != LOCAL_HOST) return chain.proceed(request)
        val tile = tileOf(request.url) ?: throw IOException("Unexpected map tile address ${request.url.encodedPath}")
        val (z, x, y) = tile
        if (coveredOffline(z, x, y)) return coveredResponse(request)

        val current = templateFor(chain, stale = null)
        val response = chain.proceed(request.newBuilder().url(tileUrl(current, z, x, y)).build())
        // Old builds are removed from the server, so a missing tile can mean the address moved on.
        if (response.code != 404) return response.cacheable()
        if (nowMs() - current.fetchedAtMs < TEMPLATE_MIN_AGE_MS) return response
        // OkHttp allows one open response per call.
        response.close()
        val fresh = templateFor(chain, stale = current)
        if (fresh.value == current.value) return response.newBuilder().body(ByteArray(0).toResponseBody()).build()
        return chain.proceed(request.newBuilder().url(tileUrl(fresh, z, x, y)).build()).cacheable()
    }

    private fun templateFor(chain: Interceptor.Chain, stale: Template?): Template = synchronized(lock) {
        val current = template
        val usable = current != null && current !== stale && nowMs() - current.fetchedAtMs < TEMPLATE_MAX_AGE_MS
        if (current != null && usable) return current
        val fetched = try {
            fetchTemplate(chain)
        } catch (e: IOException) {
            // Yesterday's address usually still works, which beats a blank map, unless a tile has just gone missing there.
            if (current != null && current !== stale) return current
            // MapLibre never retries a plain IOException, so one bad answer (a busy server, a Wi-Fi sign-in page, a cut-off reply) would leave the map blank.
            throw if (e is InterruptedIOException) e else SocketException(e.message).apply { initCause(e) }
        }
        Template(fetched, nowMs()).also { template = it }
    }

    private fun fetchTemplate(chain: Interceptor.Chain): String {
        val request = Request.Builder().url(tileJsonUrl).build()
        return chain.proceed(request).use { response ->
            if (!response.isSuccessful) throw IOException("OpenFreeMap tile list returned HTTP ${response.code}")
            val value = try {
                Json.parseToJsonElement(response.body.string()).jsonObject.getValue("tiles").jsonArray.first().jsonPrimitive.content
            } catch (e: RuntimeException) {
                throw IOException("OpenFreeMap tile list is unreadable", e)
            }
            val sample = fill(value, 0, 0, 0).toHttpUrlOrNull()
            // Tile requests reveal where the rider is, so they must never follow the list to another host or to plain HTTP.
            if (sample == null || sample.scheme != tileJsonUrl.scheme || sample.host != tileJsonUrl.host || PLACEHOLDERS.any { it !in value }) {
                throw IOException("OpenFreeMap tile list has an unexpected address")
            }
            value
        }
    }

    private fun tileUrl(template: Template, z: Int, x: Int, y: Int): HttpUrl = fill(template.value, z, x, y).toHttpUrl()

    private fun fill(template: String, z: Int, x: Int, y: Int): String =
        template.replace("{z}", z.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())

    // 204 means "no tile here"; revalidating each time lets the online map return once a region is deleted.
    private fun coveredResponse(request: Request): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(204)
        .message("Covered by a downloaded region")
        .header("Cache-Control", "max-age=0, must-revalidate")
        .body(ByteArray(0).toResponseBody())
        .build()

    // The server says ten years because its address is dated; ours is not, so roads would never update.
    private fun Response.cacheable(): Response =
        if (isSuccessful || code == 304) newBuilder().removeHeader("Expires").header("Cache-Control", "max-age=$TILE_MAX_AGE_S").build() else this

    companion object {
        const val TILE_JSON_URL = "https://tiles.openfreemap.org/planet"
        const val MAX_ZOOM = 14
        // .invalid never resolves (RFC 2606), so a request that skips this gate cannot reach a stranger's server.
        private const val LOCAL_HOST = "tiles.ridehud.invalid"
        const val TEMPLATE = "https://$LOCAL_HOST/openfreemap/{z}/{x}/{y}.pbf"
        private const val TEMPLATE_MAX_AGE_MS = 24L * 60 * 60 * 1000
        private const val TEMPLATE_MIN_AGE_MS = 10L * 60 * 1000
        private const val TILE_MAX_AGE_S = 7 * 24 * 60 * 60
        private val PLACEHOLDERS = listOf("{z}", "{x}", "{y}")

        internal fun tileOf(url: HttpUrl): Triple<Int, Int, Int>? {
            val parts = url.pathSegments
            if (parts.size != 4 || parts[0] != "openfreemap") return null
            val z = parts[1].toIntOrNull()?.takeIf { it in 0..MAX_ZOOM } ?: return null
            val n = 1 shl z
            val x = parts[2].toIntOrNull()?.takeIf { it in 0 until n } ?: return null
            val y = parts[3].removeSuffix(".pbf").toIntOrNull()?.takeIf { it in 0 until n } ?: return null
            return Triple(z, x, y)
        }
    }
}
