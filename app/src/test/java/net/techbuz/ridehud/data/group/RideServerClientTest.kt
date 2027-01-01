package net.techbuz.ridehud.data.group

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import net.techbuz.ridehud.data.account.InvalidSessionException
import net.techbuz.ridehud.data.map.online.NetworkState
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

// The client on real HTTP and WebSocket connections, without the rules that [GroupRideRepositoryTest] covers.
class RideServerClientTest {
    private val server = MockWebServer()
    private val invite = RideInvite.create(RideId.random())
    private val pair = RiderKeyPair.generate()
    private val ride = GroupRide(invite.rideId, "a", RideClock(null, 0, 0, 0), RideRole.RIDER, pair, invite.secret)
    private var isOnline = true

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun client(auth: BackendProxyAuthProvider = BackendProxyAuthProvider { BackendProxyAuthHeaders(bearerToken = "me", appCheckToken = "app") }) = RideServerClient.create(
        server.url("").toString().trimEnd('/'), auth,
        leaderAuth = { BackendProxyAuthHeaders(bearerToken = "me", appCheckToken = "app", playPurchaseToken = "receipt") }, isOnline = { isOnline },
    )

    private fun answer(code: Int, body: String = "", vararg headers: Pair<String, String>) = server.enqueue(
        MockResponse.Builder().code(code).body(body).apply { headers.forEach { (name, value) -> setHeader(name, value) } }.build(),
    )

    private fun error(code: String, details: String = "null") = """{"error":{"code":"$code","message":"m","requestId":"r","details":$details}}"""

    @Test
    fun everyRequestIsWhatTheContractSays() = runBlocking {
        val base = "/v1/rides/${invite.rideId.text}"
        val token = Base64Url.encode(invite.joinToken.toByteArray())
        val client = client()

        answer(200, """{"preview":"AA","state":"riding","livePositions":false,"freePlaces":3,"later":1}""")
        val preview = (client.preview(invite) as RideResult.Done).value
        assertEquals(RidePhase.RIDING to 3, preview.state to preview.freePlaces)
        server.takeRequest().let {
            assertEquals("GET $base/preview", "${it.method} ${it.target}")
            assertEquals(token, it.headers["X-Ride-Join-Token"])
            assertEquals(listOf("Bearer me", "app"), listOf(it.headers["Authorization"], it.headers["X-Firebase-AppCheck"]))
        }

        answer(201, """{"number":0}""")
        client.send(ride, RideCommand.create(invite, byteArrayOf(1))).isDone()
        server.takeRequest().let {
            assertEquals("POST /v1/rides", "${it.method} ${it.target}")
            assertEquals("receipt", it.headers["X-Play-Purchase-Token"])
            assertTrue(it.headers["Content-Type"].orEmpty().startsWith("application/json"))
            assertNull(it.headers["X-Ride-Join-Token"])
        }

        answer(201, """{"number":1,"state":"pending"}""")
        client.send(ride, RideCommand.join(byteArrayOf(2))).isDone()
        server.takeRequest().let {
            assertEquals("POST $base/join", "${it.method} ${it.target}")
            assertEquals(token, it.headers["X-Ride-Join-Token"])
            assertNull(it.headers["X-Play-Purchase-Token"])
        }

        answer(204)
        client.post(invite.rideId, "leave").isDone()
        server.takeRequest().let {
            assertEquals("POST $base/leave", "${it.method} ${it.target}")
            assertEquals(0L, it.body?.size?.toLong() ?: 0L)
        }

        answer(204)
        client.send(ride.copy(route = HeldRoute(0, RideSecret(byteArrayOf(7, 8)))), RideCommand.route).isDone()
        server.takeRequest().let {
            assertEquals("PUT $base/route", "${it.method} ${it.target}")
            assertEquals("application/octet-stream", it.headers["Content-Type"])
            assertArrayEquals(byteArrayOf(7, 8), it.body?.toByteArray())
        }

        server.enqueue(MockResponse.Builder().body(Buffer().write(byteArrayOf(9))).setHeader("X-Ride-Route-Version", "4").build())
        val route = (client.route(invite.rideId) as RideResult.Done).value
        assertEquals(4, route.version)
        assertArrayEquals(byteArrayOf(9), route.sealed.toByteArray())
    }

    @Test
    fun everyErrorThatAScreenTellsApartHasItsOwnResult() = runBlocking {
        val wait = "Retry-After" to "7"
        val answers = listOf(
            Triple(404, error("NOT_FOUND"), RideFailure.SwitchedOff), Triple(401, error("ATTESTATION_FAILED"), RideFailure.NotVerified),
            Triple(429, error("RATE_LIMIT_EXCEEDED"), RideFailure.TooManyRequests(7_000)), Triple(429, error("RIDE_QUOTA_EXCEEDED"), RideFailure.TooManyNewRides(7_000)),
            Triple(403, error("SUBSCRIPTION_REQUIRED"), RideFailure.SubscriptionRequired), Triple(503, error("BILLING_UNAVAILABLE"), RideFailure.BillingUnavailable),
            Triple(404, error("RIDE_NOT_FOUND"), RideFailure.Gone), Triple(403, error("RIDE_REMOVED"), RideFailure.Removed), Triple(403, error("RIDE_DECLINED"), RideFailure.Declined),
            Triple(409, error("ALREADY_IN_RIDE", """{"number":2,"state":"pending"}"""), RideFailure.OnOtherPhone(2, RideMemberState.PENDING)),
            Triple(409, error("ALREADY_IN_RIDE", """{"state":"new"}"""), RideFailure.OnOtherPhone(null, null)),
            Triple(409, error("RIDE_FULL"), RideFailure.RideFull), Triple(409, error("REQUESTS_FULL"), RideFailure.RequestsFull), Triple(409, error("JOIN_LIMIT"), RideFailure.JoinLimit),
            Triple(403, error("NOT_LEADER"), RideFailure.NotLeader), Triple(403, error("NOT_ACCEPTED"), RideFailure.NotAccepted), Triple(409, error("RIDE_NOT_STARTED"), RideFailure.NotStarted),
            Triple(409, error("LEADER_PRESENT", """{"leaderAwaySinceMs":5}"""), RideFailure.LeaderPresent(5)), Triple(409, error("LEADER_PRESENT", """{"leaderAwaySinceMs":null}"""), RideFailure.LeaderPresent(null)),
            Triple(409, error("SWEEP_PRESENT"), RideFailure.SweepPresent), Triple(409, error("HAND_OVER_FIRST"), RideFailure.HandOverFirst),
            Triple(409, error("WRONG_MEMBER_STATE", """{"state":"left"}"""), RideFailure.WrongMemberState(RideMemberState.LEFT)),
            Triple(409, error("KEY_MISMATCH", """{"key":3}"""), RideFailure.OutOfDate), Triple(409, error("KEY_CHANGE_INCOMPLETE"), RideFailure.OutOfDate),
            Triple(400, error("INVALID_REQUEST"), RideFailure.Failed(mayRepeat = false)), Triple(409, error("SOMETHING_NEW"), RideFailure.Failed(mayRepeat = false)),
            Triple(500, error("INTERNAL_ERROR"), RideFailure.Failed(mayRepeat = true)),
            // Not from the ride server, so it says nothing about the ride.
            Triple(404, "<html>Not here</html>", RideFailure.Failed(mayRepeat = true)), Triple(302, "", RideFailure.Failed(mayRepeat = true)), Triple(403, "{}", RideFailure.Failed(mayRepeat = true)),
        )
        for ((status, body, why) in answers) {
            answer(status, body, wait, "Location" to "/elsewhere")
            assertEquals(body, why, client().post(invite.rideId, "state", "{}").why)
            server.takeRequest()
        }
        assertEquals("a redirect must not get the sign-in", answers.size, server.requestCount)
        answer(429, error("RATE_LIMIT_EXCEEDED"))
        assertEquals("without a time", RideFailure.TooManyRequests(60_000), client().post(invite.rideId, "leave").why)
    }

    @Test
    fun noSignalIsNotARefusal() = runBlocking {
        server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build())
        assertEquals(RideFailure.NoSignal, client().post(invite.rideId, "leave").why)
        assertEquals(RideFailure.SignInAgain, client { throw InvalidSessionException() }.post(invite.rideId, "leave").why)
        assertEquals(RideFailure.NotVerified, client { throw IOException() }.post(invite.rideId, "leave").why)
        isOnline = false
        assertEquals(RideFailure.NoSignal, client { throw IOException() }.post(invite.rideId, "leave").why)
    }

    @Test
    fun aDamagedAnswerIsAskedForAgain() = runBlocking {
        for (body in listOf("", "[]", """{"preview":"AA","state":"sleeping"}""", "x".repeat(70_000))) {
            answer(200, body)
            assertEquals(RideFailure.Failed(mayRepeat = true), client().preview(invite).why)
        }
        for (version in listOf("", "0", "x")) {
            answer(200, "route", "X-Ride-Route-Version" to version)
            assertEquals(RideFailure.Failed(mayRepeat = true), client().route(invite.rideId).why)
        }
    }

    private suspend fun connect(onRecord: (ByteArray) -> Unit = {}, onLine: (RecordLine) -> Unit = {}, onEvent: suspend (RideEvent) -> Boolean = { true }) = withTimeout(20_000) {
        RideConnection(client(), MutableStateFlow(NetworkState(true)), MutableStateFlow(true)).run(invite.rideId, onRecord) { event, line ->
            onLine(line)
            onEvent(event)
        }
    }

    @Test
    fun blocksBelongToTheAccountAndNotToARide() = runBlocking {
        val id = RideId.random().text
        answer(200, """{"blocks":[{"id":"$id","atMs":5,"later":1}]}""")
        val block = (client().blocks() as RideResult.Done).value.blocks.single()
        assertEquals(id to 5L, block.id to block.atMs)
        answer(204)
        client().unblock(id).isDone()
        assertEquals(listOf("GET /v1/blocks", "DELETE /v1/blocks/$id"), List(2) { server.takeRequest().let { "${it.method} ${it.target}" } })
        for ((code, why) in mapOf("RIDE_HAS_BLOCKED" to RideFailure.HasBlocked, "RIDER_BLOCKED" to RideFailure.RiderBlocked, "BLOCK_LIMIT" to RideFailure.BlockLimit)) {
            answer(409, error(code))
            assertEquals(why, (client().preview(invite) as RideResult.Failed).why)
        }
    }

    @Test
    fun aRefusedConnectionSaysWhy() = runBlocking {
        answer(403, error("RIDE_REMOVED"))
        assertEquals(RideFailure.Removed, (connect() as ConnectionEnd.Refused).why)
        assertEquals("GET /v1/rides/${invite.rideId.text}/live", server.takeRequest().let { "${it.method} ${it.target}" })
        answer(429, error("RATE_LIMIT_EXCEEDED"), "Retry-After" to "9")
        assertEquals(RideFailure.TooManyRequests(9_000), (connect() as ConnectionEnd.Refused).why)
        answer(404, error("NOT_FOUND"))
        assertEquals(RideFailure.SwitchedOff, (connect() as ConnectionEnd.Refused).why)
        server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build())
        assertEquals(ConnectionEnd.Lost, connect())
    }

    private class Room(val onOpen: (WebSocket) -> Unit) : WebSocketListener() {
        val closed = CompletableDeferred<Int>()

        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) = onOpen.invoke(webSocket)

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
            closed.complete(code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
            closed.complete(-1)
        }
    }

    private val hello = """{"type":"hello","serverTimeMs":1,"you":{"number":1,"role":"rider","state":"pending"}}"""

    @Test
    fun theLiveConnectionDeliversEventsInOrderAndTheCloseCode() = runBlocking {
        val room = Room {
            it.send(hello)
            it.send("pong")
            it.send(byteArrayOf(1, 2).toByteString())
            it.send("""{"type":"tomorrow"}""")
            it.send("""{"type":"route","version":2}""")
            it.close(4002, "ended")
        }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(room).build())
        val events = mutableListOf<RideEvent>()
        val end = connect { events.add(it) }
        assertEquals(4002, (end as ConnectionEnd.Closed).code)
        assertEquals(listOf("Hello", "RouteChanged"), events.map { it.javaClass.simpleName })
    }

    @Test
    fun recordsGoBothWaysAsTheyAre() = runBlocking {
        val sent = CompletableDeferred<ByteString>()
        fun record(first: Int) = ByteArray(79) { (first + it).toByte() }
        val room = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                webSocket.send(record(9).toByteString())
                webSocket.send(hello)
                webSocket.send(record(1).toByteString())
                webSocket.send(record(1).copyOf(78).toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                sent.complete(bytes)
                webSocket.close(4002, "ended")
            }
        }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(room).build())
        val received = mutableListOf<ByteArray>()
        var line: RecordLine? = null
        connect(onRecord = { received += it }, onLine = {
            line = it
            assertTrue(it.send(record(5)))
        })
        assertEquals("not the one before the hello", listOf(record(1).toList()), received.map { it.toList() })
        assertEquals(record(5).toByteString(), withTimeout(10_000) { sent.await() })
        assertFalse("a closed connection takes nothing", checkNotNull(line).send(record(6)))
    }

    @Test
    fun aConnectionWithoutAGoodHelloIsClosed() = runBlocking {
        val early = Room { it.send("""{"type":"route","version":2}""") }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(early).build())
        assertEquals(ConnectionEnd.Lost, connect())
        assertEquals("the server hears at once that the phone is gone", 1000, withTimeout(10_000) { early.closed.await() })
        val impossible = Room { it.send(hello) }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(impossible).build())
        assertEquals(ConnectionEnd.Lost, connect { false })
        assertEquals(1000, withTimeout(10_000) { impossible.closed.await() })
    }
}
