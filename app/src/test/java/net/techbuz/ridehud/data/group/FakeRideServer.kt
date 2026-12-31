package net.techbuz.ridehud.data.group

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.techbuz.ridehud.core.protocol.SidecarJson
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

internal const val MINUTE = 60_000L
internal const val HOUR = 60 * MINUTE

// Answers like docs/group-rides-server.md and backend/worker/src/ride-room.ts, on the thread that asks and by the clock of the test.
internal class FakeRideServer(private val nowMs: () -> Long) {
    class Received(val account: String, val method: String, val path: String, val body: ByteArray, val headers: Map<String, String>) {
        val text get() = body.decodeToString()
        val command get() = "$method ${path.substringAfter("/v1/rides").replace(Regex("^/[A-Za-z0-9_-]{22}"), "")}"
    }

    var isOn = true

    // The answer to the next requests instead of the real one.
    var refuseWith: ((Received) -> Refused?)? = null
    val received = mutableListOf<Received>()
    val rooms = HashMap<String, Room>()

    class Block(val own: String, val other: String, val id: String, val atMs: Long)

    val blocks = mutableListOf<Block>()

    class Refused(val status: Int, val code: String, val details: Map<String, Any?> = emptyMap(), val retryAfter: Int? = null) : Exception(code)

    fun commands(kind: String) = received.filter { it.command.startsWith(kind) }

    fun answer(request: Received): Response.Builder {
        received += request
        val parts = request.path.removePrefix("/v1/rides").split("/").filter { it.isNotEmpty() }
        return try {
            if (!isOn) throw Refused(404, "NOT_FOUND")
            refuseWith?.invoke(request)?.let { throw it }
            if (request.path.startsWith("/v1/blocks")) blocks(request) else if (parts.isEmpty()) create(request) else handle(room(parts[0]), parts.drop(1), request)
        } catch (e: Refused) {
            val error = json("error" to json("code" to e.code, "message" to e.code, "requestId" to "r", "details" to JsonObject(e.details.mapValues { element(it.value) })))
            Response.Builder().code(e.status).body(error.toString().toResponseBody()).apply { e.retryAfter?.let { header("Retry-After", "$it") } }
        }
    }

    fun room(id: String): Room = rooms[id]?.takeIf { it.expiresAtMs > nowMs() }?.also { it.lookForLeader() } ?: throw Refused(404, "RIDE_NOT_FOUND")

    private fun ok(body: Any? = null) = Response.Builder().code(if (body == null) 204 else 200).body((body ?: "").toString().toResponseBody())

    private fun create(request: Received): Response.Builder {
        if ("X-Play-Purchase-Token" !in request.headers) throw Refused(403, "SUBSCRIPTION_REQUIRED")
        val body = request.json()
        val id = body.text("id")
        val room = rooms[id]?.also { if (it.members[0].account != request.account || !it.members[0].isActive) throw Refused(409, "RIDE_EXISTS") }
            ?: Room(id, body.text("joinTokenHash"), body.text("preview"), request.account, body["livePositions"]?.jsonPrimitive?.boolean == true).also { rooms[id] = it }
        return ok(json("number" to 0, "ride" to room.view()))
    }

    private fun blocks(request: Received): Response.Builder {
        val own = blocks.filter { it.own == request.account }
        if (request.method == "GET") return ok(json("blocks" to JsonArray(own.sortedByDescending { it.atMs }.map { json("id" to it.id, "atMs" to it.atMs) })))
        blocks.removeAll(own.filter { it.id == request.path.substringAfterLast("/") })
        return ok()
    }

    private fun handle(room: Room, path: List<String>, request: Received): Response.Builder {
        val account = request.account
        when (path[0]) {
            "preview" -> {
                room.checkToken(request)
                room.checkNotBlocked(room.place(account))
                if (room.place(account)?.isActive != true) room.checkApart(account)
                return ok(json("preview" to room.preview, "state" to room.state, "livePositions" to room.hasLivePositions, "freePlaces" to 20 - room.active.size))
            }
            "join" -> return ok(room.join(account, request))
            "members" -> {
                val body = request.json()
                if (body.text("action") == "block") return ok(json("number" to room.block(account, path[1].toInt(), body.text("id"))))
                room.act(account, path[1].toInt(), body)
            }
            "state" -> {
                room.leader(account)
                if (request.json().text("state") == "ended") room.end() else room.start()
            }
            "invite" -> room.replaceInvite(account, request.json())
            "me" -> room.report(account, request.json().text("number").toInt(), request.json().text("state"))
            "leave" -> room.leave(account, request.json())
            "items" -> {
                if (request.method != "PUT") throw Refused(405, "METHOD_NOT_ALLOWED")
                room.putItem(account, path[1], request.json())
            }
            "route" -> {
                if (request.method == "GET") {
                    room.rider(account)
                    val route = room.route ?: throw Refused(409, "ROUTE_MISSING")
                    return Response.Builder().code(200).header("X-Ride-Route-Version", "${room.routeVersion}").body(route.toResponseBody())
                }
                room.leader(account)
                if (!room.route.contentEquals(request.body)) {
                    if (room.route != null && room.state == "riding") throw Refused(409, "ROUTE_LOCKED")
                    room.route = request.body
                    room.routeVersion++
                    room.broadcast(json("type" to "route", "version" to room.routeVersion))
                }
            }
            else -> error("Unknown path")
        }
        return ok()
    }

    class Member(val number: Int, val account: String, var role: String, var state: String, var request: String?, var joinedAtMs: Long?) {
        val isActive get() = state in setOf("joined", "started", "arrived")
        val isPending get() = state == "pending"
        val boxes = mutableListOf<Pair<Int, String>>()
        var position: ByteArray? = null
    }

    data class Item(val kind: String, val member: Int?, val key: Int, val data: String)

    inner class Room(val id: String, var tokenHash: String, var preview: String, creator: String, val hasLivePositions: Boolean = false) {
        var state = "lobby"
        var key = 0
        val members = mutableListOf(Member(0, creator, "leader", "joined", null, nowMs()))
        var items = listOf<Item>()
        var route: ByteArray? = null
        var routeVersion = 0
        var startedAtMs: Long? = null
        var expiresAtMs = nowMs() + 7 * 24 * HOUR
        val sockets = HashMap<Int, FakeSocket>()

        private var awaySinceMs: Long? = nowMs()

        // A connection counts only for 15 minutes after its last sign of life.
        val leaderAwaySinceMs: Long?
            get() {
                val heard = heardAtMs(members.first { it.role == "leader" }.number)
                val last = maxOf(heard ?: awaySinceMs ?: nowMs(), startedAtMs ?: 0)
                awaySinceMs = if (heard != null && nowMs() - last < 15 * MINUTE) null else last
                return awaySinceMs
            }

        val active get() = members.filter { it.isActive }

        private fun heardAtMs(number: Int) = sockets[number]?.heardAtMs

        // Silence brings no event, so each request looks again.
        fun lookForLeader() {
            if (awaySinceMs != leaderAwaySinceMs) broadcastState()
        }

        fun place(account: String) = members.filter { it.account == account }.let { own -> own.firstOrNull { it.state == "removed" } ?: own.lastOrNull() }

        fun checkNotBlocked(place: Member?) {
            if (place?.state == "removed") throw Refused(403, "RIDE_REMOVED")
            if (place?.state == "declined") throw Refused(403, "RIDE_DECLINED")
        }

        // Only the rider's own block is named.
        fun checkApart(account: String) {
            if (active.any { m -> blocks.any { it.own == account && it.other == m.account } }) throw Refused(409, "RIDE_HAS_BLOCKED")
            if (active.any { m -> blocks.any { it.own == m.account && it.other == account } }) throw Refused(404, "RIDE_NOT_FOUND")
        }

        fun block(account: String, number: Int, id: String): Int? {
            val caller = rider(account)
            val target = members.firstOrNull { it.number == number }
            if (target == null || target.account == caller.account || (target.joinedAtMs == null && caller.role != "leader")) throw Refused(409, "WRONG_MEMBER_STATE", mapOf("state" to null))
            blocks.removeAll { it.own == caller.account && it.other == target.account }
            blocks += Block(caller.account, target.account, id, nowMs())
            return members.firstOrNull { it.account == target.account && (it.isActive || (it.isPending && caller.role == "leader")) }?.number
        }

        fun placeInRide(account: String): Member {
            val place = place(account)
            checkNotBlocked(place)
            return place?.takeIf { it.state != "left" } ?: throw Refused(404, "RIDE_NOT_FOUND")
        }

        fun rider(account: String) = placeInRide(account).also { if (it.isPending) throw Refused(403, "NOT_ACCEPTED") }

        fun leader(account: String) = rider(account).also { if (it.role != "leader") throw Refused(403, "NOT_LEADER") }

        fun checkToken(request: Received) {
            val token = request.headers["X-Ride-Join-Token"]?.let(Base64Url::decode)
            val hash = token?.let { Base64Url.encode(MessageDigest.getInstance("SHA-256").digest(it)) }
            if (hash != tokenHash) throw Refused(404, "RIDE_NOT_FOUND")
        }

        fun join(account: String, request: Received): JsonObject {
            val sealed = request.json().text("request")
            val place = place(account)
            val inRide = place != null && (place.isActive || place.isPending)
            if (!inRide || place.request != sealed) {
                checkToken(request)
                if (inRide) throw Refused(409, "ALREADY_IN_RIDE", mapOf("number" to place.number, "state" to place.state))
                checkNotBlocked(place)
                checkApart(account)
                if (active.size >= 20) throw Refused(409, "RIDE_FULL")
                if (members.count { it.isPending } >= 20) throw Refused(409, "REQUESTS_FULL")
                if (members.size > 255 || members.count { it.account == account } >= 10) throw Refused(409, "JOIN_LIMIT")
                val member = Member(members.size, account, "rider", "pending", sealed, null)
                members += member
                announce(member)
                return json("number" to member.number, "state" to member.state)
            }
            return json("number" to place.number, "state" to place.state)
        }

        fun act(account: String, number: Int, body: JsonObject) {
            val caller = rider(account)
            val target = members.firstOrNull { it.number == number }
            val wrongState = Refused(409, "WRONG_MEMBER_STATE", mapOf("state" to target?.state))
            val action = body.text("action")
            if (action == "role" && body.text("role") == "leader") {
                if (target?.role == "leader") return
                if (caller.role != "leader") {
                    if (target !== caller) throw Refused(403, "NOT_LEADER")
                    checkTakeOver(caller)
                }
                if (target?.isActive != true) throw wrongState
                return promote(target)
            }
            leader(account)
            if (target == null) throw wrongState
            when (action) {
                "accept" -> {
                    if (target.isActive) return
                    if (!target.isPending) throw wrongState
                    if (active.size >= 20) throw Refused(409, "RIDE_FULL")
                    if (active.any { m -> blocks.any { setOf(it.own, it.other) == setOf(m.account, target.account) } }) throw Refused(409, "RIDER_BLOCKED")
                    checkKey(body, key)
                    target.state = "joined"
                    target.joinedAtMs = nowMs()
                    target.boxes += key to body.text("box")
                    val added = putShared(body.getValue("items").jsonObject)
                    hello(target)
                    broadcast(json("type" to "member", "member" to view(target)), except = number)
                    added.forEach { broadcast(event(it), except = number) }
                }
                "decline" -> {
                    if (target.state == "declined") return
                    if (!target.isPending) throw wrongState
                    target.state = "declined"
                    close(number, 4004)
                    announce(target)
                }
                "role" -> {
                    if (target.role == "leader") throw Refused(409, "HAND_OVER_FIRST")
                    if (!target.isActive) throw wrongState
                    members.filter { it.role == "sweep" && it !== target }.forEach {
                        it.role = "rider"
                        announce(it)
                    }
                    target.role = body.text("role")
                    announce(target)
                }
                "remove" -> remove(target, body, wrongState)
            }
        }

        private fun remove(target: Member, body: JsonObject, wrongState: Refused) {
            if (target.state == "removed") return
            if (target.role == "leader") throw Refused(409, "HAND_OVER_FIRST")
            val cameBack = members.any { it !== target && it.account == target.account && (it.isActive || it.isPending) }
            if (cameBack || (!target.isActive && !(target.state == "left" && target.joinedAtMs != null))) throw wrongState
            checkKey(body, key + 1)
            val staying = active - target
            val boxes = body.getValue("boxes").jsonArray.associate { it.jsonObject.getValue("member").jsonPrimitive.int to it.jsonObject.text("box") }
            val shared = body.getValue("items").jsonObject
            val missing = staying.filter { it.number !in boxes }.map { it.number }
            val kinds = items.filter { it.kind != "checkin" && it.kind !in shared }.map { it.kind }
            if (missing.isNotEmpty() || kinds.isNotEmpty()) throw Refused(409, "KEY_CHANGE_INCOMPLETE", mapOf("members" to missing, "items" to kinds))
            takeOut(target, "removed")
            key++
            val added = putShared(shared)
            staying.forEach { it.boxes += key to boxes.getValue(it.number) }
            close(target.number, 4001)
            announce(target)
            staying.forEach { sockets[it.number]?.receive(json("type" to "key", "key" to key, "box" to boxes.getValue(it.number))) }
            added.forEach { broadcast(event(it)) }
            endIfDone()
        }

        private fun checkKey(body: JsonObject, wanted: Int) {
            if (body.getValue("key").jsonPrimitive.int != wanted) throw Refused(409, "KEY_MISMATCH", mapOf("key" to key))
        }

        private fun putShared(shared: JsonObject): List<Item> {
            val added = shared.map { (kind, data) -> Item(kind, null, key, data.jsonPrimitive.content) }
            items = items.filter { old -> added.none { it.kind == old.kind } } + added
            return added
        }

        fun putItem(account: String, kind: String, body: JsonObject) {
            val caller = rider(account)
            if (kind != "checkin") leader(account)
            checkKey(body, key)
            val item = Item(kind, caller.number.takeIf { kind == "checkin" }, key, body.text("data"))
            if (item in items) return
            items = items.filter { it.kind != kind || it.member != item.member } + item
            broadcast(event(item))
        }

        fun start() {
            if (state == "riding") return
            state = "riding"
            startedAtMs = nowMs()
            expiresAtMs = nowMs() + 12 * HOUR
            broadcastState()
        }

        fun replaceInvite(account: String, body: JsonObject) {
            leader(account)
            preview = body.text("preview")
            if (tokenHash == body.text("joinTokenHash")) return
            tokenHash = body.text("joinTokenHash")
            val cancelled = members.filter { it.isPending }
            members.filter { it.isPending || it.state == "declined" }.forEach { it.state = "left" }
            cancelled.forEach {
                close(it.number, 4002)
                announce(it)
            }
        }

        fun report(account: String, number: Int, new: String) {
            val member = placeInRide(account)
            if (member.number != number) return
            rider(account)
            if (state != "riding") throw Refused(409, "RIDE_NOT_STARTED")
            if (member.state == new || member.state == "arrived") return
            member.state = new
            announce(member)
            endIfDone()
        }

        fun leave(account: String, named: JsonObject) {
            val place = place(account) ?: throw Refused(404, "RIDE_NOT_FOUND")
            if (if ("number" in named) place.number != named.text("number").toInt() else place.request != named.text("request")) return
            if (!place.isActive && !place.isPending) return
            val wasLeader = place.role == "leader"
            takeOut(place, "left")
            close(place.number, 1000)
            if (endIfDone()) return
            announce(place)
            if (wasLeader) promote(active.firstOrNull { it.role == "sweep" } ?: active.minBy { it.joinedAtMs ?: 0 })
        }

        private fun takeOut(member: Member, new: String) {
            member.state = new
            member.role = "rider"
            member.boxes.clear()
            member.position = null
            items = items.filter { it.member != member.number }
        }

        private fun checkTakeOver(caller: Member) {
            if (state != "riding") throw Refused(409, "RIDE_NOT_STARTED")
            val since = leaderAwaySinceMs
            if (since == null || nowMs() - since < 15 * MINUTE) throw Refused(409, "LEADER_PRESENT", mapOf("leaderAwaySinceMs" to since))
            val sweep = active.firstOrNull { it.role == "sweep" }
            val heard = sweep?.takeIf { it !== caller }?.let { heardAtMs(it.number) }
            if (heard != null && nowMs() - heard < 15 * MINUTE) throw Refused(409, "SWEEP_PRESENT")
        }

        private fun promote(next: Member) {
            val old = members.firstOrNull { it.role == "leader" }
            old?.role = "rider"
            next.role = "leader"
            awaySinceMs = null
            old?.let(::announce)
            broadcast(json("type" to "member", "member" to view(next)), except = next.number)
            hello(next)
            broadcastState(except = next.number)
        }

        private fun endIfDone(): Boolean = active.all { it.state == "arrived" }.also { if (it) end() }

        fun end() {
            sockets.keys.toList().forEach { close(it, 4002) }
            rooms.remove(id)
        }

        fun open(account: String, socket: FakeSocket) {
            val member = placeInRide(account)
            close(member.number, 4003)
            sockets[member.number] = socket
            socket.onPing = { socket.heardAtMs = nowMs() }
            socket.onPing()
            socket.onMessage = { take(member, socket, it) }
            socket.onGone = { if (sockets[member.number] === socket) gone(member.number) }
            socket.opened()
            hello(member)
            if (member.role == "leader") broadcastState(except = member.number)
        }

        // Null stands for a text.
        private fun take(from: Member, socket: FakeSocket, record: ByteArray?) {
            socket.heardAtMs = nowMs()
            socket.paidUntilMs = maxOf(socket.paidUntilMs, nowMs()) + 3_000
            val isAllowed = hasLivePositions && record?.size == 79 && record[0].toInt() == 1 && record[2].toUByte().toInt() == from.number
            if (!isAllowed || socket.paidUntilMs - nowMs() > 120_000) return close(from.number, 1003)
            if (from.state != "started" && from.state != "arrived") return
            val atMs = record.sentAtMs
            val before = from.position
            if (record.key > key || atMs > nowMs() + MINUTE) return
            if (before != null && (atMs <= before.sentAtMs || record.key < before.key)) return
            from.position = record
            active.filter { it !== from }.forEach { sockets[it.number]?.receive(record) }
        }

        private fun gone(number: Int) {
            // Read while the connection still counts, so that the end of a long silence does not start the time again.
            val wasLeader = members[number].role == "leader" && leaderAwaySinceMs.let { true }
            sockets.remove(number)
            if (wasLeader) broadcastState()
        }

        fun close(number: Int, code: Int) {
            sockets.remove(number)?.closedByServer(code)
        }

        fun view() = json(
            "state" to state, "livePositions" to hasLivePositions, "key" to key, "routeVersion" to routeVersion, "startedAtMs" to startedAtMs, "expiresAtMs" to expiresAtMs,
            "leaderAwaySinceMs" to leaderAwaySinceMs,
        )

        private fun view(m: Member): JsonObject {
            val always = arrayOf("number" to m.number, "role" to m.role, "state" to m.state, "joinedAtMs" to m.joinedAtMs)
            return if (m.isPending) json(*always, "askedAtMs" to nowMs(), "request" to m.request) else json(*always)
        }

        private fun event(item: Item) = json("type" to "item", "kind" to item.kind, "member" to item.member, "key" to item.key, "data" to item.data)

        fun helloFor(member: Member): JsonObject {
            val you = json("number" to member.number, "role" to member.role, "state" to member.state)
            if (member.isPending) return json("type" to "hello", "serverTimeMs" to nowMs(), "you" to you)
            val firstKey = if (member.number == 0) 0 else member.boxes.first().first
            return json(
                "type" to "hello", "serverTimeMs" to nowMs(), "you" to you, "ride" to view(),
                "members" to JsonArray(members.filter { it.joinedAtMs != null || (member.role == "leader" && it.isPending) }.map(::view)),
                "keys" to JsonArray(member.boxes.map { (key, box) -> json("key" to key, "box" to box) }),
                "items" to JsonArray(items.filter { it.key >= firstKey }.map(::event)),
                *(if (hasLivePositions) arrayOf("positions" to active.filter { it !== member }.mapNotNull { it.position }.filter { it.key >= firstKey }.map(Base64Url::encode)) else emptyArray()),
            )
        }

        private fun hello(member: Member) = sockets[member.number]?.receive(helloFor(member))

        fun broadcast(event: JsonObject, except: Int? = null) = active.filter { it.number != except }.forEach { sockets[it.number]?.receive(event) }

        private fun broadcastState(except: Int? = null) = broadcast(json("type" to "state", "ride" to view()), except)

        private fun announce(member: Member) {
            val event = json("type" to "member", "member" to view(member))
            if (member.joinedAtMs != null) broadcast(event) else members.first { it.role == "leader" }.let { sockets[it.number] }?.receive(event)
        }
    }

    private fun Received.json() = SidecarJson.json.parseToJsonElement(text).jsonObject
}

private val ByteArray.key get() = this[1].toUByte().toInt()
private val ByteArray.sentAtMs get() = ByteBuffer.wrap(this, 3, 4).int.toUInt().toLong() * 1000

internal fun json(vararg fields: Pair<String, Any?>) = JsonObject(fields.associate { (name, value) -> name to element(value) })

private fun element(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is List<*> -> JsonArray(value.map(::element))
    else -> JsonPrimitive(value.toString())
}

internal fun JsonObject.text(name: String) = checkNotNull(getValue(name).jsonPrimitive.contentOrNull)

// The radio of one phone. It can lose its signal, or only the answers.
internal class FakeRadio(private val server: FakeRideServer) : WebSocket.Factory {
    var hasSignal = true
        set(value) {
            field = value
            if (!value) sockets.toList().forEach { it.broken() }
        }

    // The server does what it was asked, but the phone never hears of it.
    var losesAnswerTo: (String) -> Boolean = { false }

    // Dead zones that the phone does not notice: nothing arrives, and nothing is closed.
    var isDeaf = false

    // A slow line: events wait in [FakeSocket.arrive], while requests are answered.
    var isLate = false
    val sockets = mutableListOf<FakeSocket>()

    val calls: Call.Factory = OkHttpClient.Builder().dispatcher(Dispatcher(SameThread())).addInterceptor(Interceptor { chain ->
        val request = chain.request()
        if (!hasSignal) throw IOException("No signal")
        val received = request.received()
        val answer = server.answer(received)
        if (!hasSignal || losesAnswerTo(received.command)) throw IOException("Lost answer")
        answer.request(request).protocol(Protocol.HTTP_2).message("").build()
    }).build()

    override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
        val socket = FakeSocket(request, listener, this)
        if (!hasSignal) {
            listener.onFailure(socket, IOException("No signal"), null)
            return socket
        }
        val received = request.received()
        val refusal = try {
            server.received += received
            if (!server.isOn) throw FakeRideServer.Refused(404, "NOT_FOUND")
            server.refuseWith?.invoke(received)?.let { throw it }
            sockets += socket
            server.room(received.path.split("/")[3]).open(received.account, socket)
            return socket
        } catch (e: FakeRideServer.Refused) {
            e
        }
        sockets -= socket
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("").code(refusal.status)
            .body(json("error" to json("code" to refusal.code)).toString().toResponseBody())
        refusal.retryAfter?.let { response.header("Retry-After", "$it") }
        listener.onFailure(socket, IOException("Expected HTTP 101"), response.build())
        return socket
    }

    private fun Request.received() = FakeRideServer.Received(
        account = header("Authorization").orEmpty().removePrefix("Bearer "), method, url.encodedPath, Buffer().also { body?.writeTo(it) }.readByteArray(), headers.toMap(),
    )

    // Requests that are already signed wait here while this is not null.
    var waiting: MutableList<Runnable>? = null

    private inner class SameThread : AbstractExecutorService() {
        override fun execute(command: Runnable) {
            waiting?.add(command) ?: command.run()
        }

        override fun shutdown() = Unit
        override fun shutdownNow(): List<Runnable> = emptyList()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }
}

internal class FakeSocket(private val request: Request, val listener: WebSocketListener, private val radio: FakeRadio) : WebSocket {
    var onGone: () -> Unit = {}
    var onPing: () -> Unit = {}
    var onMessage: (ByteArray?) -> Unit = {}
    var heardAtMs = 0L
    var paidUntilMs = 0L
    private val late = ArrayDeque<String>()
    val sent = mutableListOf<String>()

    // Everything the phone has written, also what got lost in a dead zone.
    val records = mutableListOf<ByteArray>()
    var isOpen = false
        private set

    fun opened() {
        isOpen = true
        listener.onOpen(this, Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(101).message("").build())
    }

    fun receive(event: JsonObject) = receive(event.toString())

    fun receive(text: String) {
        if (radio.isLate) late += text else if (isOpen && !radio.isDeaf) listener.onMessage(this, text)
    }

    // Positions are lost on a slow line: the tests of it are about the order of events.
    fun receive(record: ByteArray) {
        if (isOpen && !radio.isDeaf && !radio.isLate) listener.onMessage(this, record.toByteString())
    }

    fun arrive(count: Int = late.size) = repeat(count) { listener.onMessage(this, late.removeFirst()) }

    fun closedByServer(code: Int) {
        if (isOpen && !radio.isDeaf) listener.onClosing(this, code, "")
        end()
    }

    fun broken() {
        if (isOpen) listener.onFailure(this, IOException("Broken"), null)
        end()
    }

    private fun end() {
        if (!isOpen) return
        isOpen = false
        radio.sockets -= this
        // Out of a dead zone the server hears nothing, so the connection stays open there.
        if (!radio.isDeaf) onGone()
    }

    override fun send(text: String): Boolean {
        sent += text
        if (text == "ping" && !radio.isDeaf) {
            onPing()
            receive("pong")
        }
        if (text != "ping" && isOpen && !radio.isDeaf) onMessage(null)
        return isOpen
    }

    override fun close(code: Int, reason: String?): Boolean = isOpen.also { end() }

    override fun cancel() = end()

    override fun send(bytes: ByteString): Boolean {
        records += bytes.toByteArray()
        if (isOpen && !radio.isDeaf) onMessage(bytes.toByteArray())
        return isOpen
    }

    override fun request() = request

    override fun queueSize() = 0L
}
