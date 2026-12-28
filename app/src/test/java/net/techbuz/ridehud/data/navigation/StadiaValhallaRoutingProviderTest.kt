package net.techbuz.ridehud.data.navigation

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class StadiaValhallaRoutingProviderTest {

    private class HttpEvents : EventListener() {
        val requestSent = CompletableDeferred<Unit>()
        val readingBody = CompletableDeferred<Unit>()
        val cancelledOn = CompletableDeferred<Thread>()

        override fun requestBodyEnd(call: Call, byteCount: Long) {
            requestSent.complete(Unit)
        }

        override fun responseBodyStart(call: Call) {
            readingBody.complete(Unit)
        }

        override fun canceled(call: Call) {
            cancelledOn.complete(Thread.currentThread())
        }
    }

    private suspend fun RoutingProvider.plan() =
        computeRoute(GeoPoint(13.058, 80.254), GeoPoint(13.06, 80.258), "Marina", RiderProfile.MOTORCYCLE)

    private fun withServer(answer: (HttpExchange) -> Unit, test: suspend CoroutineScope.(BackendProxyConfig) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/route", answer)
        server.start()
        try {
            runBlocking { test(BackendProxyConfig("http://127.0.0.1:${server.address.port}")) }
        } finally {
            server.stop(0)
        }
    }

    private fun cancelsTheHttpCall(startAnswer: (HttpExchange) -> Unit, waitUntil: suspend (HttpEvents) -> Unit) {
        val finish = CountDownLatch(1)
        val events = HttpEvents()
        withServer({ exchange ->
            startAnswer(exchange)
            finish.await(20, TimeUnit.SECONDS)
            exchange.close()
        }) { proxy ->
            val provider = StadiaValhallaRoutingProvider("", httpClient = OkHttpClient.Builder().eventListener(events).build(), proxyConfig = proxy)
            var result: Result<*>? = null
            val request = launch(Dispatchers.Default) { result = provider.plan() }
            try {
                withTimeout(5_000) {
                    waitUntil(events)
                    request.cancel()
                    assertNotSame(Thread.currentThread(), events.cancelledOn.await())
                    request.join()
                }
                assertNull(result)
            } finally {
                finish.countDown()
            }
        }
    }

    @Test
    fun cancellingBeforeTheAnswerCancelsTheHttpCall() = cancelsTheHttpCall({}) { it.requestSent.await() }

    @Test
    fun cancellingWhileTheBodyIsReadCancelsTheHttpCall() = cancelsTheHttpCall({ exchange ->
        exchange.requestBody.close()
        exchange.sendResponseHeaders(200, 0)
        exchange.responseBody.write("{".toByteArray())
        exchange.responseBody.flush()
    }) { it.readingBody.await() }

    @Test
    fun finishedCallIsNotCancelled() {
        val events = HttpEvents()
        withServer({ exchange ->
            exchange.requestBody.close()
            exchange.sendResponseHeaders(503, -1)
            exchange.close()
        }) { proxy ->
            val provider = StadiaValhallaRoutingProvider("", httpClient = OkHttpClient.Builder().eventListener(events).build(), proxyConfig = proxy)
            assertTrue(provider.plan().exceptionOrNull()?.message.orEmpty().contains("503"))
        }
        assertFalse(events.cancelledOn.isCompleted)
    }

    @Test
    fun aHostedRouteSaysThatItIsFromOnline() {
        val answer = """{"trip":{"summary":{"length":0.5,"time":60},"legs":[{"shape":"????","maneuvers":[{"type":4,"begin_shape_index":1}]}]}}""".toByteArray()
        withServer({ exchange ->
            exchange.requestBody.close()
            exchange.sendResponseHeaders(200, answer.size.toLong())
            exchange.responseBody.write(answer)
            exchange.close()
        }) { proxy ->
            assertEquals(RouteSource.ONLINE, StadiaValhallaRoutingProvider("", proxyConfig = proxy).plan().getOrThrow().source)
        }
    }

    @Test
    fun cancellingWhileWaitingForHeadersIsNotAFailedRoute() = runTest {
        val proxy = BackendProxyConfig("https://proxy.ridehud.example") { awaitCancellation() }
        val provider = StadiaValhallaRoutingProvider("", proxyConfig = proxy, dispatcher = StandardTestDispatcher(testScheduler))
        var result: Result<*>? = null
        val request = launch { result = provider.plan() }
        runCurrent()
        request.cancelAndJoin()
        assertNull(result)
    }

    @Test
    fun waitingForATokenCountsTowardTheOnlineHeadStart() = runTest {
        var askedAt: Long? = null
        var stoppedAt: Long? = null
        val proxy = BackendProxyConfig("https://proxy.ridehud.example") {
            askedAt = currentTime
            try {
                awaitCancellation()
            } finally {
                stoppedAt = currentTime
            }
        }
        val remote = StadiaValhallaRoutingProvider("", proxyConfig = proxy, dispatcher = StandardTestDispatcher(testScheduler))
        val native = FixedRoute(Result.success(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE).copy(routeId = "native")))
        val access = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true)
        assertEquals("native", FallbackRoutingProvider(remote, native, native) { access }.plan().getOrThrow().routeId)
        assertEquals(FallbackRoutingProvider.NATIVE_AFTER_MS, currentTime)
        runCurrent()
        assertEquals(0L, askedAt)
        assertEquals(FallbackRoutingProvider.NATIVE_AFTER_MS, stoppedAt)
    }

    @Test
    fun deadConnectionIsReplacedAfterACancelledRequest() = runBlocking {
        SilentHttp2Server().use { server ->
            val client = OkHttpClient.Builder().protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE)).build()
            val provider = StadiaValhallaRoutingProvider("", httpClient = client, proxyConfig = BackendProxyConfig(server.url), pingIntervalMs = 200)
            withTimeout(10_000) {
                assertTrue(provider.plan().exceptionOrNull()?.message.orEmpty().contains("500"))
                val unanswered = launch(Dispatchers.Default) { provider.plan() }
                server.secondRequest.await()
                unanswered.cancelAndJoin()
                assertEquals(1, server.connections.get())
                server.firstClosed.await()
                assertTrue(provider.plan().exceptionOrNull()?.message.orEmpty().contains("500"))
                assertEquals(2, server.connections.get())
            }
        }
    }

    @Test
    fun everyRoutingClientChecksItsConnections() {
        val debugKey = StadiaValhallaRoutingProvider("key").httpClient
        val proxy = StadiaValhallaRoutingProvider("", proxyConfig = BackendProxyConfig("https://proxy.ridehud.example")).httpClient
        assertEquals(10_000, debugKey.pingIntervalMillis)
        assertEquals(10_000, proxy.pingIntervalMillis)
        assertTrue(debugKey.followRedirects)
        assertFalse(proxy.followRedirects)
    }

    // Answers one request on each connection with HTTP 500. From the second one on it is silent, even to pings, like a link that died without closing.
    private class SilentHttp2Server : AutoCloseable {
        private val listener = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${listener.localPort}"
        val connections = AtomicInteger()
        val secondRequest = CompletableDeferred<Unit>()
        val firstClosed = CompletableDeferred<Unit>()

        init {
            thread(isDaemon = true) {
                try {
                    while (true) {
                        val socket = listener.accept()
                        connections.incrementAndGet()
                        thread(isDaemon = true) { serve(socket) }
                    }
                } catch (_: IOException) {
                    // Closed at the end of the test.
                }
            }
        }

        private fun serve(socket: Socket) {
            try {
                val input = DataInputStream(socket.getInputStream())
                input.readFully(ByteArray(CLIENT_PREFACE_BYTES))
                socket.send(SETTINGS, flags = 0, stream = 0)
                var requests = 0
                while (true) {
                    val lengthAndType = input.readInt()
                    val flags = input.readUnsignedByte()
                    val stream = input.readInt()
                    val payload = ByteArray(lengthAndType ushr 8).also(input::readFully)
                    val type = lengthAndType and 0xFF
                    if (type == HEADERS && ++requests == 2) secondRequest.complete(Unit)
                    if (type == PING && flags and ACK == 0 && requests < 2) socket.send(PING, ACK, stream = 0, *payload)
                    if (type == DATA && flags and END_STREAM != 0 && requests == 1) {
                        socket.send(HEADERS, flags = END_HEADERS or END_STREAM, stream = stream, STATUS_500)
                    }
                }
            } catch (_: IOException) {
                firstClosed.complete(Unit)
            }
        }

        private fun Socket.send(type: Int, flags: Int, stream: Int, vararg payload: Byte) {
            val header = byteArrayOf(0, 0, payload.size.toByte(), type.toByte(), flags.toByte(), 0, 0, 0, stream.toByte())
            getOutputStream().write(header + payload)
        }

        override fun close() = listener.close()

        private companion object {
            const val CLIENT_PREFACE_BYTES = 24
            const val DATA = 0
            const val HEADERS = 1
            const val SETTINGS = 4
            const val PING = 6
            const val ACK = 1
            const val END_STREAM = 1
            const val END_HEADERS = 4

            // Entry 14 of the HPACK static table.
            const val STATUS_500 = 0x8E.toByte()
        }
    }

    private class FixedRoute(private val result: Result<NavigationRoute>) : RoutingProvider {
        override suspend fun computeRoute(
            origin: GeoPoint,
            destination: GeoPoint,
            destinationLabel: String,
            profile: RiderProfile,
            originHeadingDegrees: Double?,
            rideStyle: RideStyle,
            stops: List<RouteStop>,
            avoid: RouteAvoid,
        ) = result
    }
}
