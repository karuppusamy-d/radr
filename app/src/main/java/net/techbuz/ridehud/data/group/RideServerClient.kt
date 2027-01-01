package net.techbuz.ridehud.data.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.data.account.InvalidSessionException
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

@Serializable
internal class RideInviteAnswer(val preview: String, val state: RidePhase, val livePositions: Boolean = false, val freePlaces: Int = 0)

@Serializable
internal class RideCreatedAnswer(val number: Int, val ride: RideServerState)

@Serializable
internal class RideJoinedAnswer(val number: Int, val state: RideMemberState)

// The number that the blocked account has in the ride now. Another one than before when it left and came back, and null when it is gone.
@Serializable
internal class BlockAnswer(val number: Int? = null)

@Serializable
internal class BlocksAnswer(val blocks: List<Block>) {
    @Serializable
    class Block(val id: String, val atMs: Long)
}

// The requests of docs/group-rides-server.md. It keeps nothing and repeats nothing; [GroupRideRepository] decides what to send and when.
internal class RideServerClient(
    private val baseUrl: String,
    private val auth: BackendProxyAuthProvider,
    // Also proves the subscription, which only the creation of a ride needs.
    private val leaderAuth: BackendProxyAuthProvider,
    private val calls: Call.Factory,
    private val sockets: WebSocket.Factory,
    private val isOnline: () -> Boolean,
) {
    suspend fun preview(invite: RideInvite): RideResult<RideInviteAnswer> =
        call(invite.rideId, "preview", joinToken = invite.joinToken).parse(RideInviteAnswer.serializer())

    suspend fun send(ride: GroupRide, command: RideCommand): RideResult<ByteArray> = when (command.kind) {
        RideCommand.Kind.CREATE -> call(null, "rides", "POST", command.json(), auth = leaderAuth)
        RideCommand.Kind.JOIN -> {
            val invite = RideInvite.of(ride.id, ride.inviteSecret)
            call(ride.id, command.path, "POST", command.json(), joinToken = invite?.joinToken)
        }
        RideCommand.Kind.ROSTER, RideCommand.Kind.INVITE, RideCommand.Kind.REGROUP, RideCommand.Kind.CHECK_IN -> call(ride.id, command.path, "PUT", command.json())
        RideCommand.Kind.ROUTE -> {
            val route = ride.route?.sealed?.toByteArray() ?: ByteArray(0)
            call(ride.id, command.path, "PUT", route.toRequestBody(BYTES), timeoutSeconds = ROUTE_TIMEOUT_SECONDS)
        }
        else -> post(ride.id, command.path, command.body.orEmpty())
    }

    suspend fun post(rideId: RideId, path: String, body: String = ""): RideResult<ByteArray> =
        call(rideId, path, "POST", if (body.isEmpty()) ByteArray(0).toRequestBody() else body.toRequestBody(JSON))

    suspend fun block(rideId: RideId, number: Int, id: String): RideResult<BlockAnswer> =
        post(rideId, "members/$number", """{"action":"block","id":"$id"}""").parse(BlockAnswer.serializer())

    suspend fun blocks(): RideResult<BlocksAnswer> = call(null, BLOCKS).parse(BlocksAnswer.serializer())

    suspend fun unblock(id: String): RideResult<ByteArray> = call(null, "$BLOCKS/$id", "DELETE")

    // As the server has it, still encrypted.
    suspend fun route(rideId: RideId): RideResult<HeldRoute> {
        var version: Int? = null
        val answer = call(rideId, "route", timeoutSeconds = ROUTE_TIMEOUT_SECONDS, maxBytes = RideServerLimits.ROUTE_BYTES) { response ->
            version = response.header("X-Ride-Route-Version")?.toIntOrNull()?.takeIf { it > 0 }
        }
        return when (answer) {
            is RideResult.Failed -> answer
            is RideResult.Done -> RideResult.Done(HeldRoute(version ?: return UNREADABLE, RideSecret(answer.value)))
        }
    }

    // The listener hears nothing when this fails.
    suspend fun openLive(rideId: RideId, listener: WebSocketListener): RideResult<WebSocket> {
        val headers = when (val headers = headers(auth)) {
            is RideResult.Failed -> return headers
            is RideResult.Done -> headers.value
        }
        val request = Request.Builder().url(address(rideId, "live"))
        headers.forEach { (name, value) -> request.header(name, value) }
        return RideResult.Done(sockets.newWebSocket(request.build(), listener))
    }

    private suspend fun call(
        rideId: RideId?,
        path: String,
        method: String = "GET",
        body: RequestBody? = null,
        auth: BackendProxyAuthProvider = this.auth,
        joinToken: RideSecret? = null,
        timeoutSeconds: Long = TIMEOUT_SECONDS,
        maxBytes: Int = MAX_ANSWER_BYTES,
        onSuccess: (Response) -> Unit = {},
    ): RideResult<ByteArray> {
        val headers = when (val headers = headers(auth)) {
            is RideResult.Failed -> return headers
            is RideResult.Done -> headers.value
        }
        val request = Request.Builder().url(address(rideId, path)).method(method, body)
        headers.forEach { (name, value) -> request.header(name, value) }
        joinToken?.let { request.header("X-Ride-Join-Token", Base64Url.encode(it.toByteArray())) }
        val call = calls.newCall(request.build())
        call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        return try {
            call.await { response ->
                if (response.isSuccessful) {
                    onSuccess(response)
                    response.readAtMost(maxBytes)?.let { RideResult.Done(it) } ?: UNREADABLE
                } else {
                    RideResult.Failed(response.failure())
                }
            }
        } catch (_: IOException) {
            RideResult.Failed(RideFailure.NoSignal)
        }
    }

    private suspend fun headers(auth: BackendProxyAuthProvider): RideResult<Map<String, String>> = try {
        RideResult.Done(auth.getHeaders().toHeaderMap())
    } catch (e: CancellationException) {
        throw e
    } catch (_: InvalidSessionException) {
        RideResult.Failed(RideFailure.SignInAgain)
    } catch (_: IOException) {
        // The session gives one error for a refused token and for no network.
        RideResult.Failed(if (isOnline()) RideFailure.NotVerified else RideFailure.NoSignal)
    }

    private fun address(rideId: RideId?, path: String) = "$baseUrl/v1/" + if (rideId == null) path else "rides/${rideId.text}/$path"

    private fun RideCommand.json(): RequestBody = body.orEmpty().toRequestBody(JSON)

    companion object {
        private const val BLOCKS = "blocks"
        private const val TIMEOUT_SECONDS = 30L
        private const val ROUTE_TIMEOUT_SECONDS = 120L
        private const val MAX_ANSWER_BYTES = 64 * 1024
        private const val HTTP_PING_SECONDS = 10L
        private const val MAX_IDLE = 5
        private const val IDLE_SECONDS = 30L
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val BYTES = "application/octet-stream".toMediaType()
        private val UNREADABLE = RideResult.Failed(RideFailure.Failed(mayRepeat = true))

        fun create(
            baseUrl: String,
            auth: BackendProxyAuthProvider,
            leaderAuth: BackendProxyAuthProvider,
            http: OkHttpClient = OkHttpClient(),
            isOnline: () -> Boolean,
        ): RideServerClient {
            // Sign-in headers must stay on the configured origin.
            val live = http.newBuilder().followRedirects(false).build()
            // Without pings a dead HTTP/2 connection in the pool would serve every later request. The live connection has its own, rarer ones.
            // An idle connection would keep the radio awake with them, so it closes soon.
            val calls = live.newBuilder().pingInterval(HTTP_PING_SECONDS, TimeUnit.SECONDS)
                .connectionPool(ConnectionPool(MAX_IDLE, IDLE_SECONDS, TimeUnit.SECONDS)).build()
            return RideServerClient(baseUrl, auth, leaderAuth, calls, live, isOnline)
        }
    }
}

internal fun <T : Any> RideResult<ByteArray>.parse(format: DeserializationStrategy<T>): RideResult<T> = when (this) {
    is RideResult.Failed -> this
    is RideResult.Done -> try {
        RideResult.Done(SidecarJson.json.decodeFromString(format, value.decodeToString()))
    } catch (_: IllegalArgumentException) {
        RideResult.Failed(RideFailure.Failed(mayRepeat = true))
    }
}

@Serializable
private class ErrorAnswer(val error: Detail) {
    @Serializable
    class Detail(val code: String, val details: JsonObject? = null)
}

private const val MAX_ERROR_BYTES = 64 * 1024

// Also for the answer to a refused WebSocket.
internal fun Response.failure(): RideFailure {
    val error = try {
        readAtMost(MAX_ERROR_BYTES)?.let { SidecarJson.json.decodeFromString(ErrorAnswer.serializer(), it.decodeToString()).error }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
    // Something between the phone and the server answered, so it says nothing about the ride.
    if (error == null) return RideFailure.Failed(mayRepeat = true)
    val waitMs = TimeUnit.SECONDS.toMillis(header("Retry-After")?.toLongOrNull()?.coerceIn(1, MAX_WAIT_SECONDS) ?: DEFAULT_WAIT_SECONDS)
    val details = error.details.orEmpty()
    fun state() = (details["state"] as? JsonPrimitive)?.let { decodeOrNull(RideMemberState.serializer(), it) }
    return when (error.code) {
        "NOT_FOUND" -> RideFailure.SwitchedOff
        "ATTESTATION_FAILED" -> RideFailure.NotVerified
        "RATE_LIMIT_EXCEEDED" -> RideFailure.TooManyRequests(waitMs)
        "SUBSCRIPTION_REQUIRED" -> RideFailure.SubscriptionRequired
        "BILLING_UNAVAILABLE" -> RideFailure.BillingUnavailable
        "RIDE_QUOTA_EXCEEDED" -> RideFailure.TooManyNewRides(waitMs)
        "RIDE_NOT_FOUND" -> RideFailure.Gone
        "RIDE_REMOVED" -> RideFailure.Removed
        "RIDE_DECLINED" -> RideFailure.Declined
        "ALREADY_IN_RIDE" -> RideFailure.OnOtherPhone((details["number"] as? JsonPrimitive)?.intOrNull, state())
        "RIDE_FULL" -> RideFailure.RideFull
        "REQUESTS_FULL" -> RideFailure.RequestsFull
        "JOIN_LIMIT" -> RideFailure.JoinLimit
        "NOT_LEADER" -> RideFailure.NotLeader
        "NOT_ACCEPTED" -> RideFailure.NotAccepted
        "RIDE_NOT_STARTED" -> RideFailure.NotStarted
        "LEADER_PRESENT" -> RideFailure.LeaderPresent((details["leaderAwaySinceMs"] as? JsonPrimitive)?.longOrNull)
        "SWEEP_PRESENT" -> RideFailure.SweepPresent
        "HAND_OVER_FIRST" -> RideFailure.HandOverFirst
        "WRONG_MEMBER_STATE" -> RideFailure.WrongMemberState(state())
        "RIDE_HAS_BLOCKED" -> RideFailure.HasBlocked
        "RIDER_BLOCKED" -> RideFailure.RiderBlocked
        "BLOCK_LIMIT" -> RideFailure.BlockLimit
        "KEY_MISMATCH", "KEY_CHANGE_INCOMPLETE" -> RideFailure.OutOfDate
        else -> RideFailure.Failed(mayRepeat = code >= 500)
    }
}

private const val DEFAULT_WAIT_SECONDS = 60L
private const val MAX_WAIT_SECONDS = 86_400L

internal fun <T> decodeOrNull(format: DeserializationStrategy<T>, json: JsonElement): T? = try {
    SidecarJson.json.decodeFromJsonElement(format, json)
} catch (_: IllegalArgumentException) {
    null
}

// Null when there is more.
private fun Response.readAtMost(maxBytes: Int): ByteArray? {
    val source = body.source()
    return if (source.request(maxBytes + 1L)) null else source.readByteArray()
}

private suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)

        override fun onResponse(call: Call, response: Response) = waiting.resumeWith(runCatching { response.use(read) })
    })
}
