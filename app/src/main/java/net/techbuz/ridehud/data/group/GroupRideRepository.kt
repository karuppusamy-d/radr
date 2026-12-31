package net.techbuz.ridehud.data.group

import com.google.crypto.tink.util.Bytes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.techbuz.ridehud.data.map.online.NetworkState
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import kotlin.random.Random

// [hasSession] is false when the account is still known but has to sign in again before anything online works.
internal data class RideAccount(val subject: String, val hasSession: Boolean) {
    override fun toString(): String = "RideAccount($hasSession)"
}

// An invite that opened. What it shows is all a guest may know before the leader lets them in.
internal class Invitation(val invite: RideInvite, val preview: RidePreview, val phase: RidePhase, val freePlaces: Int, val hasLivePositions: Boolean = false) {
    override fun toString(): String = "Invitation"
}

// What a block did in this ride. [numbers] are the rows of the rider, and [notParted] is why a leader still has them in the ride.
internal class Blocked(val numbers: Set<Int>, val notParted: RideFailure?)

// Somebody this account has blocked. The name is null when another phone did it.
internal class BlockedRider(val id: String, val name: String?, val atMs: Long) {
    override fun toString(): String = "BlockedRider"
}

// The route as the group will get it, for the leader to look at before anything is sent.
internal class PlannedRide(val shared: SharedRoute, val packed: ByteArray, val usesBasicRouter: Boolean = false) {
    override fun toString(): String = "PlannedRide"
}

internal sealed interface RidePlan {
    class Ready(val ride: PlannedRide) : RidePlan

    // Every other answer of [SharedRoutePlanner].
    class NotPlanned(val plan: SharedRoutePlan) : RidePlan

    data object TooLong : RidePlan
}

// The one group ride of this phone: it stores every change, talks to the server and tells the screens. docs/group-rides-connection.md describes it from outside.
// One instance per app, because the server takes the commands of a phone only one after the other.
@OptIn(ExperimentalCoroutinesApi::class)
internal class GroupRideRepository(
    // Null where group rides do not exist, and then nothing here starts.
    private val server: RideServerClient?,
    private val store: GroupRideStore,
    private val planner: SharedRoutePlanner,
    // Null without a signed-in account. Emits nothing while that is not known.
    accounts: Flow<RideAccount?>,
    // Whether the app is visible or directions are running.
    isActive: Flow<Boolean>,
    network: Flow<NetworkState>,
    private val mayLead: () -> Boolean,
    private val scope: CoroutineScope,
    private val time: RideTime,
    private val random: Random = Random.Default,
    private val background: CoroutineDispatcher = Dispatchers.Default,
) {
    private enum class Storage { LOADING, BUSY, READY }

    private data class Model(
        val storage: Storage = Storage.LOADING,
        val live: LiveRide? = null,
        val route: GroupRouteState = GroupRouteState.None,
        val ending: RideEnding? = null,
        val refusal: RideFailure? = null,
        val link: RideLink = RideLink.IDLE,
        val errands: List<RideErrand> = emptyList(),
        val isAccountKnown: Boolean = false,
        val account: RideAccount? = null,
        // A new number means a new connection.
        val connection: Int = 0,
    ) {
        val isSignedIn: Boolean get() = account?.hasSession == true

        // Not before the stored ride has been looked at: an errand can say that it was already left.
        val canSendErrands: Boolean get() = storage == Storage.READY && errands.any { it.account == account?.subject }
    }

    // A command that the server has confirmed or refused.
    private class Settled(val kind: RideCommand.Kind, val member: Int?, val why: RideFailure?)

    private data class ConnectionKey(val place: Bytes?, val number: Int, val linkWithout: RideLink)

    private val network: StateFlow<NetworkState> =
        if (server == null) MutableStateFlow(NetworkState()) else network.stateIn(scope, SharingStarted.Eagerly, NetworkState())
    private val isActive: StateFlow<Boolean> =
        if (server == null) MutableStateFlow(false) else isActive.stateIn(scope, SharingStarted.Eagerly, false)
    private val model = MutableStateFlow(Model())
    private val _state = MutableStateFlow(if (server == null) GroupRideState.NotAvailable else GroupRideState.Loading)
    val state: StateFlow<GroupRideState> = _state.asStateFlow()

    // Whether [preview], [join] and [create] can work, so a screen that sent the rider to sign in knows when to go on.
    val isSignedIn: Flow<Boolean> = model.map { it.isSignedIn }.distinctUntilChanged()

    val positions = LivePositions(time)

    // Guards [model] and the store. Never held while waiting for the server, so leaving works at any time.
    private val storing = Mutex()

    // Held for a whole command: the server cannot know that an old one overtook a newer one.
    private val sending = Mutex()

    // Grows only while [sending] is held, so a call can tell what was settled while it waited for its turn. Without names and keys.
    @Volatile
    private var settled = emptyList<Settled>()

    // The server's limit counts for the whole account, so after a 429 nothing is sent before this.
    @Volatile
    private var quietUntilMs = 0L

    init {
        if (server != null) {
            scope.launch(background) { load() }
            scope.launch(background) { accounts.collect(::use) }
            val connection = RideConnection(server, this.network, positions.isExpected)
            launchFor(::connectionKey) { key ->
                if (key.place == null) setLink(key.linkWithout) else stayConnected(connection, key.place)
            }
            launchFor({ model, _ -> model.live?.ride?.takeIf { model.isSignedIn }?.place }) { place ->
                emptying({ rideAt(place)?.outbox?.isNotEmpty() == true }) { failures ->
                    // The function that put a command there has just tried it.
                    if (failures == 0) pause(1, null)
                    sending.withLock { flush(place) }?.takeIf { it.isOpen }
                }
            }
            launchFor({ model, _ -> model.account?.takeIf { it.hasSession }?.subject }) {
                emptying({ it.canSendErrands }) { sending.withLock { sendErrands() } }
            }
            launchFor({ model, isActive -> model.live?.ride?.takeIf { isActive && model.isSignedIn && it.needsRoute }?.let { it.place to it.serverState?.routeVersion } }) { (place, _) ->
                repeating { fetchRoute(place) }
            }
            launchFor({ model, _ -> model.live?.ride?.place }) { watchClock(it) }
        }
    }

    // Joining

    suspend fun preview(link: String): RideResult<Invitation> {
        val invite = when (val parsed = RideInvite.parse(link, RideInvite.HOST)) {
            InviteLink.Invalid -> return RideResult.Failed(RideFailure.NotAnInvite)
            InviteLink.NewerVersion -> return RideResult.Failed(RideFailure.InviteNeedsUpdate)
            is InviteLink.Valid -> parsed.invite
        }
        val whyNot = whyNotReady()
        // Said first, because no signal and no sign-in would change it.
        model.value.live?.let { return RideResult.Failed(if (it.ride.id == invite.rideId) RideFailure.InThisRide else RideFailure.InAnotherRide) }
        whyNot?.let { return RideResult.Failed(it) }
        return withContext(background) {
            when (val answer = ask { it.preview(invite) }) {
                is RideResult.Failed -> answer
                is RideResult.Done -> {
                    val preview = Base64Url.decode(answer.value.preview)?.let(invite::openPreview)
                    // The token was right, so the rest of the link is damaged or the server answers nonsense.
                    if (preview == null) RideResult.Failed(RideFailure.NotAnInvite) else RideResult.Done(Invitation(invite, preview, answer.value.state, answer.value.freePlaces, answer.value.livePositions))
                }
            }
        }
    }

    // With [otherPlace] the account first gives up the place that [RideFailure.OnOtherPhone] told about.
    // [agreesToPositions] only when the rider was told that the others see where they are. Without it this phone never says so, whatever ride it is.
    suspend fun join(invitation: Invitation, name: String, otherPlace: Int? = null, agreesToPositions: Boolean = false): RideResult<Unit> = starting(
        again = { ride ->
            // The stored request goes out as it is, but the rider agreed only to what every page said.
            if (ride.id == invitation.invite.rideId && !agreesToPositions) change(ride.place) { it.copy(ride = it.ride.copy(agreesToPositions = false)) }
            val request = waiting(ride.place) { it.kind == RideCommand.Kind.JOIN }
            when {
                ride.id != invitation.invite.rideId -> RideFailure.InAnotherRide
                request == null -> RideFailure.InThisRide
                else -> flush(ride.place, request)
            }
        },
    ) { account ->
        val ownName = cleanName(name, MAX_RIDER_NAME_CHARS) ?: return@starting RideFailure.NameNotAllowed
        val invite = invitation.invite
        // Sent later, it would take the rider out of the ride again.
        if (model.value.errands.any { it.rideId == invite.rideId && it.account == account }) sendErrands()?.let { return@starting it }
        if (otherPlace != null) (ask { it.post(invite.rideId, LEAVE, RideCommand.leaving(otherPlace)) } as? RideResult.Failed)?.let { return@starting it.why }
        val pair = RiderKeyPair.generate()
        val request = invite.sealJoinRequest(JoinRequest(ownName, pair.publicKey)) ?: return@starting RideFailure.NameNotAllowed
        begin(
            GroupRide(
                invite.rideId, account, RideClock.at(null, time), RideRole.RIDER, pair, invite.secret, invitation.preview,
                joinRequest = RideSecret(request), outbox = listOf(RideCommand.join(request)), agreesToPositions = agreesToPositions,
            ),
        )
    }

    // Leading

    // Nothing is sent. The leader looks at the route and its meeting point first.
    suspend fun plan(trip: SharedTrip, meetingPoint: RouteStop? = trip.defaultMeetingPoint): RidePlan = withContext(background) {
        when (val plan = planner.plan(trip, meetingPoint)) {
            is SharedRoutePlan.Planned -> when (val packed = RoutePackage.encode(plan)) {
                is PackedRoute.Ready -> RidePlan.Ready(PlannedRide(packed.shared, packed.bytes, usesBasicRouter = plan.route.source == RouteSource.PHONE_BASIC))
                PackedRoute.TooLong -> RidePlan.TooLong
                PackedRoute.PlannedOnline, PackedRoute.Invalid -> RidePlan.NotPlanned(SharedRoutePlan.NoRoute(IllegalStateException("This route cannot be shared")))
            }
            else -> RidePlan.NotPlanned(plan)
        }
    }

    // The ride has live positions when the leader has agreed to them, and that stays as it is for the whole ride.
    suspend fun create(planned: PlannedRide, rideName: String, name: String, agreesToPositions: Boolean = false): RideResult<Unit> = starting { account ->
        if (!mayLead()) return@starting RideFailure.SubscriptionRequired
        val ownName = cleanName(name, MAX_RIDER_NAME_CHARS)
        val title = cleanName(rideName, MAX_RIDE_NAME_CHARS)
        if (ownName == null || title == null) return@starting RideFailure.NameNotAllowed
        val id = RideId.random()
        val invite = RideInvite.create(id)
        val pair = RiderKeyPair.generate()
        val keys = RideKeys.create(id)
        val preview = RidePreview(title, ownName, planned.shared.route.totalDistanceMeters, planned.shared.regroupStops.size)
        val route = SealedRoute.seal(id, planned.packed) ?: return@starting RideFailure.Failed(mayRepeat = false)
        val roster = Roster(route.key, listOf(RosterRider(0, ownName, pair.publicKey)))
        val sealedPreview = invite.sealPreview(preview)
        val sealedRoster = keys.sealRoster(roster)
        val sealedInvite = keys.sealInvite(invite)
        if (sealedPreview == null || sealedRoster == null || sealedInvite == null) return@starting RideFailure.Failed(mayRepeat = false)
        begin(
            GroupRide(
                id, account, RideClock.at(null, time), RideRole.LEADER, pair, invite.secret, preview,
                keys = keys, roster = roster, route = HeldRoute(0, RideSecret(route.bytes)),
                // The roster goes before the route, whose key is in it.
                outbox = listOf(
                    RideCommand.create(invite, sealedPreview, agreesToPositions), RideCommand.roster(keys.newest, sealedRoster),
                    RideCommand.invite(keys.newest, sealedInvite), RideCommand.route,
                ),
                agreesToPositions = agreesToPositions,
            ),
        )
    }

    suspend fun accept(number: Int): RideResult<Unit> = commanding(RideCommand.Kind.ACCEPT, number) { place ->
        whyNotLeading(place)?.let { return@commanding it }
        if (recordRegroup(place)) whyNotLeading(place)?.let { return@commanding it }
        val live = liveAt(place) ?: return@commanding RideFailure.NoRide
        val ride = live.ride
        val guest = live.guests.firstOrNull { it.number == number } ?: return@commanding RideFailure.WrongMemberState(ride.members.firstOrNull { it.number == number }?.state)
        val request = guest.request ?: return@commanding RideFailure.UnreadableRequest
        val keys = checkNotNull(ride.keys)
        val rider = RosterRider(number, request.name, request.publicKey)
        val roster = ride.rosterOf(ride.present) { it + rider } ?: return@commanding RideFailure.KeyMissing
        // Whoever is missing here would lose their public key for everyone, and then nobody else could be removed any more.
        if (roster.riders.size != ride.present.size + 1) {
            reconnect()
            return@commanding RideFailure.OutOfDate
        }
        val box = ride.invite?.let { keys.boxForNewRider(it, rider) } ?: return@commanding RideFailure.UnreadableRequest
        val sealed = keys.sealRoster(roster) ?: return@commanding RideFailure.Failed(mayRepeat = false)
        submit(place, RideCommand.accept(number, keys.newest, box, roster, sealed))
    }

    suspend fun decline(number: Int): RideResult<Unit> = asLeader("members/$number", """{"action":"decline"}""")

    // Changes the ride key, so the rider can read nothing any more. Also for a rider who has left.
    suspend fun remove(number: Int): RideResult<Unit> = commanding(RideCommand.Kind.REMOVE, number) { place ->
        whyNotLeading(place)?.let { return@commanding it }
        val ride = rideAt(place) ?: return@commanding RideFailure.NoRide
        val target = ride.members.firstOrNull { it.number == number }
        if (target?.role == RideRole.LEADER) return@commanding RideFailure.HandOverFirst
        if (target == null || !(target.state.isInRide || target.state == RideMemberState.LEFT)) return@commanding RideFailure.WrongMemberState(target?.state)
        val staying = ride.present - number
        val roster = ride.rosterOf(staying)
        // Without a rider's public key there is no box for them, and the server takes no change that leaves somebody out.
        if (roster == null || roster.riders.size != staying.size) return@commanding RideFailure.KeyMissing
        val change = checkNotNull(ride.keys).change(roster.riders)
        val items = mapOf(
            RideItemKind.ROSTER to change?.sealRoster(roster),
            RideItemKind.INVITE to ride.invite?.let { change?.sealInvite(it) },
            RideItemKind.REGROUP to ride.regroup?.let { change?.sealRegroup(it.toByteArray()) },
        )
        if (change == null || items[RideItemKind.ROSTER] == null || items[RideItemKind.INVITE] == null) return@commanding RideFailure.Failed(mayRepeat = false)
        submit(place, RideCommand.remove(number, change, roster, items.mapNotNull { (kind, sealed) -> sealed?.let { kind to it } }.toMap()))
    }

    suspend fun setSweep(number: Int, isSweep: Boolean): RideResult<Unit> =
        asLeader("members/$number", """{"action":"role","role":"${if (isSweep) "sweep" else "rider"}"}""")

    suspend fun handOver(number: Int): RideResult<Unit> = asLeader("members/$number", LEAD)

    // The caller checks that the rider has stopped; the server cannot see that.
    suspend fun takeOver(): RideResult<Unit> = commanding { place ->
        whyStuck(place)?.let { return@commanding it }
        whyNoKey(place)?.let { return@commanding it }
        val why = post(place, "members/${rideAt(place)?.ownNumber}", LEAD)
        if (why is RideFailure.LeaderPresent) RideFailure.LeaderPresent(rideAt(place)?.takeOverAtMs(why.takeOverAtMs)) else why
    }

    // The old link stops working, and guests who are still waiting need the new one.
    suspend fun makeNewLink(): RideResult<Unit> = commanding(RideCommand.Kind.NEW_LINK) { place ->
        whyNotLeading(place)?.let { return@commanding it }
        val ride = rideAt(place) ?: return@commanding RideFailure.NoRide
        val keys = checkNotNull(ride.keys)
        val invite = RideInvite.create(ride.id)
        val ownName = ride.roster?.riders?.firstOrNull { it.number == ride.ownNumber }?.name
        val preview = if (ownName == null) ride.preview else ride.preview?.copy(leaderName = ownName)
        val sealedPreview = preview?.let(invite::sealPreview)
        val sealedInvite = keys.sealInvite(invite)
        if (sealedPreview == null || sealedInvite == null) return@commanding RideFailure.Failed(mayRepeat = false)
        submit(place, RideCommand.newLink(invite, sealedPreview), RideCommand.invite(keys.newest, sealedInvite))
    }

    // Where the group waits next. Stops of the trip before it are skipped. Both are stored and sent as soon as there is a signal, and a newer change replaces one that still waits.
    suspend fun setRegroupStop(stop: RegroupStop): RideResult<Unit> =
        changeRegroup(RideFailure.Failed(mayRepeat = false)) { ride, shared, _ -> ride.settingRegroup(shared, stop) }

    // The group goes on to the next stop of the trip, if there is one. Does nothing when it no longer waits at [stop].
    suspend fun clearRegroupStop(stop: RegroupStop): RideResult<Unit> =
        changeRegroup(null) { ride, shared, now -> if (now.active?.alongCm == stop.alongCm) ride.finishingRegroup(shared, stop) else null }

    // Starts the ride for the group. Every rider, the leader too, then reports [reportStarted] on their own.
    suspend fun start(): RideResult<Unit> = asLeader("state", """{"state":"riding"}""")

    // Needs a connection. Nothing else has to be sent first, because it ends with the ride.
    suspend fun endForEveryone(): RideResult<Unit> = commanding { place ->
        if (rideAt(place)?.role != RideRole.LEADER) return@commanding RideFailure.NotLeader
        val why = post(place, "state", """{"state":"ended"}""")
        if (why == null || why == RideFailure.Gone) {
            finish(place, RideEnding.ENDED)
            null
        } else {
            why
        }
    }

    // Every rider

    // These two are stored and sent as soon as there is a signal, also after a restart.
    suspend fun reportStarted() = report(RideMemberState.STARTED)

    suspend fun reportArrived() = report(RideMemberState.ARRIVED)

    // "I am here" at the stop where the group waits, stored and sent like the reports. Does nothing when it no longer waits there.
    suspend fun checkIn(stop: RegroupStop): RideResult<Unit> = regrouping { live, shared, now ->
        val ride = live.ride
        if (now.active?.alongCm != stop.alongCm || ride.ownNumber in now.checkedIn) return@regrouping null
        val number = numberAfter(ride.ownNumber?.let(ride::checkInOf)?.number ?: 0)
        val content = CheckInContent(number, shared.revision, stop.alongCm, ride.clock.serverNowMs(time) ?: time.wallMs).encode()
        val changed = content?.let { ride.withOwnCheckIn(RideSecret(it)) } ?: return@regrouping RideFailure.Failed(mayRepeat = false)
        put(live, changed)
    }

    // The two are no longer let into the same ride. In this one only a leader can part them, so that follows here, also when the page is closed by then.
    // Needs a connection, because only the server knows the account behind a number.
    suspend fun block(number: Int): RideResult<Blocked> = inApp {
        var now: Int? = null
        val answer = commanding { place -> sendBlock(place, number) { now = it } }
        if (answer is RideResult.Failed) return@inApp answer
        val isLeader = model.value.live?.ride?.role == RideRole.LEADER
        RideResult.Done(Blocked(setOfNotNull(number, now), if (isLeader) part(number, now) else null))
    }

    // Somebody who left and came back has two numbers.
    private suspend fun part(old: Int, now: Int?): RideFailure? {
        if (now != null && now != old) {
            val wasRider = memberState(now) != null
            val why = part(now)
            // Without the removal of a rider the key of the ride is still the one they had before they left.
            if (why != null || wasRider) return why
        }
        return part(old)
    }

    // A number without a state is a guest, also one this phone has not heard of yet, because riders are let in from here.
    private suspend fun part(number: Int): RideFailure? = when (memberState(number)) {
        null -> (decline(number) as? RideResult.Failed)?.why.takeUnless { it is RideFailure.WrongMemberState && it.state?.isInRide != true }
        RideMemberState.REMOVED, RideMemberState.DECLINED -> null
        else -> (remove(number) as? RideResult.Failed)?.why
    }

    private fun memberState(number: Int): RideMemberState? = model.value.live?.ride?.members?.firstOrNull { it.number == number }?.state

    private suspend fun sendBlock(place: Bytes, number: Int, onNumber: (Int?) -> Unit): RideFailure? {
        whyStuck(place)?.let { return it }
        val live = liveAt(place) ?: return RideFailure.NoRide
        val name = live.guests.firstOrNull { it.number == number }?.request?.name ?: live.ride.roster?.riders?.firstOrNull { it.number == number }?.name
        val id = RideId.random().text
        // First, because without an answer the server may still have done it.
        if (name != null) locked { store.saveBlocked(store.loadBlocked() + BlockedName(id, live.ride.account, name)) }
        return when (val answer = ask { it.block(live.ride.id, number, id) }) {
            is RideResult.Done -> null.also { onNumber(answer.value.number) }
            is RideResult.Failed -> answer.why.also { why -> endingFor(why, live.ride)?.let { finish(place, it) } }
        }
    }

    // Everybody this account has blocked, the newest first.
    suspend fun blocks(): RideResult<List<BlockedRider>> = asAccount { account ->
        when (val answer = ask { it.blocks() }) {
            is RideResult.Failed -> answer
            is RideResult.Done -> {
                val blocks = answer.value.blocks
                val ids = blocks.mapTo(HashSet()) { it.id }
                val names = locked {
                    val stored = store.loadBlocked()
                    // Taken back on another phone, or never done.
                    val kept = stored.filter { it.account != account || it.id in ids }
                    if (kept.size < stored.size) store.saveBlocked(kept)
                    kept.associate { it.id to it.name }
                }
                RideResult.Done(blocks.map { BlockedRider(it.id, names[it.id], it.atMs) })
            }
        }
    }

    suspend fun unblock(id: String): RideResult<Unit> = asAccount {
        when (val answer = ask { it.unblock(id) }) {
            is RideResult.Failed -> answer
            is RideResult.Done -> {
                locked { store.saveBlocked(store.loadBlocked().filter { it.id != id }) }
                done
            }
        }
    }

    // Leaves the ride or cancels a request, at once and also without a signal. The server hears of it when it can.
    suspend fun leave() {
        positions.end()
        if (server == null) return
        inApp {
            awaitLoaded()
            locked { model.value.live?.let { forget(it, RideEnding.LEFT, tellServer = true) } }
        }
    }

    // Before the session is gone, because afterwards nobody can tell the server. Never keeps the rider waiting for long.
    suspend fun leaveBeforeSignOut() {
        positions.end()
        if (server == null) return
        inApp {
            withTimeoutOrNull(SIGN_OUT_WAIT_MS) {
                awaitLoaded()
                locked { model.value.live?.let { forget(it, RideEnding.SIGNED_OUT, tellServer = true) } }
                sending.withLock { sendErrands() }
            }
        }
    }

    // Sends now what waits for a signal, such as a ride that could not be created. The phone also does it by itself.
    // A refusal that came while this waited is the answer, and the phone goes on by itself with what is stored behind it.
    suspend fun retry(): RideResult<Unit> = commanding({ _, settled -> settled.why != null }) { place ->
        // The caller hears a refusal, so the state need not say it as well.
        flush(place).also { if (it?.isOpen == false) clearRefusal() }
    }

    // After [RideLink.OTHER_PHONE], when the rider wants to go on here.
    suspend fun connectAgain() = inApp { reconnect() }

    suspend fun dismissEnding() = inApp { locked { publish(model.value.copy(ending = null, refusal = null)) } }

    // Only for [GroupRideState.StorageBusy]. The other riders see this phone in the ride until it ends, because its ID is lost too.
    suspend fun giveUpStoredRide() = inApp {
        locked {
            if (model.value.storage == Storage.BUSY) {
                store.delete()
                publish(model.value.copy(storage = Storage.READY))
            }
        }
    }

    // Storage

    private fun liveAt(place: Bytes): LiveRide? = model.value.live?.takeIf { it.ride.place == place }

    private fun rideAt(place: Bytes): GroupRide? = liveAt(place)?.ride

    private suspend fun <T> locked(block: suspend () -> T): T = storing.withLock { withContext(NonCancellable) { block() } }

    private fun publish(new: Model) {
        model.value = new
        positions.onRide(new.live?.ride, (new.route as? GroupRouteState.Ready)?.shared)
        if (server == null) return
        _state.value = when {
            new.storage == Storage.LOADING -> GroupRideState.Loading
            new.storage == Storage.BUSY -> GroupRideState.StorageBusy
            new.live == null -> GroupRideState.None(new.ending, new.refusal)
            else -> new.live.toState(new.link, new.route, new.refusal)
        }
    }

    private suspend fun awaitLoaded() = model.first { it.storage != Storage.LOADING }

    private suspend fun load() {
        locked {
            val stored = store.loadErrands()
            val errands = stored.filter { it.since.ageMs(time) < MAX_RIDE_MS }
            if (errands.size < stored.size) store.saveErrands(errands)
            publish(model.value.copy(errands = errands))
        }
        var failures = 0
        while (true) {
            var stored = store.load()
            if (stored == StoredRide.Unreadable) {
                // Android 11 and older may also say this while the Keystore is not answering.
                delay(SECOND_LOOK_MS)
                stored = store.load()
            }
            // Nobody may see the ride of another account, not even for a moment.
            if (stored is StoredRide.Loaded) model.first { it.isAccountKnown }
            val isLoaded = locked {
                // The rider may have given up the ride in the meantime.
                if (model.value.storage != Storage.READY) takeStored(stored)
                model.value.storage == Storage.READY
            }
            if (isLoaded) return
            pause(++failures, null)
        }
    }

    private suspend fun takeStored(stored: StoredRide) {
        when (stored) {
            StoredRide.TryLater -> publish(model.value.copy(storage = Storage.BUSY))
            StoredRide.None -> publish(model.value.copy(storage = Storage.READY))
            StoredRide.Unreadable -> {
                store.delete()
                publish(model.value.copy(storage = Storage.READY, ending = RideEnding.LOST))
            }
            is StoredRide.Loaded -> {
                val ride = stored.ride
                val live = LiveRide(ride)
                when {
                    // The app was stopped between noting this and deleting the ride.
                    model.value.errands.any { it.kind == RideErrand.Kind.LEAVE && it.rideId == ride.id && it.account == ride.account } -> {
                        store.delete()
                        publish(model.value.copy(storage = Storage.READY))
                    }
                    ride.leftMs(time) <= 0 -> forget(live, RideEnding.EXPIRED)
                    model.value.account?.subject != ride.account -> forget(live, RideEnding.SIGNED_OUT, tellServer = true)
                    else -> publish(model.value.copy(storage = Storage.READY, live = live, route = ride.openRoute()))
                }
            }
        }
    }

    private suspend fun use(account: RideAccount?) = locked {
        publish(model.value.copy(isAccountKnown = true, account = account))
        model.value.live?.takeIf { it.ride.account != account?.subject }?.let { forget(it, RideEnding.SIGNED_OUT, tellServer = true) }
    }

    // The memory keeps the change even when the phone could not store it, because the server will not tell it again.
    private suspend fun change(place: Bytes, block: (LiveRide) -> LiveRide?): Boolean = locked {
        val old = liveAt(place) ?: return@locked false
        val new = block(old) ?: return@locked false
        if (new.ride != old.ride) store.save(new.ride)
        show(old.ride, new)
        true
    }

    private fun show(old: GroupRide?, new: LiveRide) {
        val held = new.ride.route
        // Opening a route takes time, so only when something about it has changed.
        val isSameRoute = held != null && held.sealed === old?.route?.sealed && new.ride.roster?.routeKey == old.roster?.routeKey &&
            new.ride.serverState?.routeVersion == old.serverState?.routeVersion
        publish(model.value.copy(live = new, route = if (isSameRoute) model.value.route else new.ride.openRoute()))
    }

    private suspend fun finish(place: Bytes, ending: RideEnding, refusal: RideFailure? = null, tellServer: Boolean = false) {
        locked { liveAt(place)?.let { forget(it, ending, refusal, tellServer) } }
    }

    // Deletes keys, names and route. Only [ending] stays, and only in memory.
    private suspend fun forget(live: LiveRide, ending: RideEnding, refusal: RideFailure? = null, tellServer: Boolean = false) {
        val ride = live.ride
        var errands = model.value.errands
        if (tellServer) {
            val arrival = ride.outbox.firstOrNull { it.kind == RideCommand.Kind.OWN_STATE && it.state == RideMemberState.ARRIVED }
            val leaving = RideCommand.leaving(ride.ownNumber ?: 0.takeIf { ride.role == RideRole.LEADER }, ride.joinRequest)
            fun errand(kind: RideErrand.Kind, body: String) = RideErrand(kind, ride.id, ride.account, RideClock.at(null, time), body)
            errands = errands + listOfNotNull(arrival?.let { errand(RideErrand.Kind.ARRIVED, it.body.orEmpty()) }, errand(RideErrand.Kind.LEAVE, leaving))
            // Before the ride is deleted, so that a stop of the app in between forgets neither.
            store.saveErrands(errands)
        }
        store.delete()
        publish(
            model.value.copy(
                storage = Storage.READY, live = null, route = GroupRouteState.None, ending = ending, refusal = refusal, link = RideLink.IDLE, errands = errands,
            ),
        )
    }

    // Commands

    private suspend fun <T> ask(request: suspend (RideServerClient) -> RideResult<T>): RideResult<T> {
        val restMs = quietUntilMs - time.elapsedMs
        if (restMs > 0) return RideResult.Failed(RideFailure.TooManyRequests(restMs))
        val answer = request(server ?: return RideResult.Failed(RideFailure.NotAvailable))
        if (answer is RideResult.Failed) respect(answer.why)
        return answer
    }

    private fun respect(why: RideFailure) {
        if (why is RideFailure.TooManyRequests) quietUntilMs = time.elapsedMs + why.waitMs
    }

    private suspend fun whyNotReady(): RideFailure? {
        if (server == null) return RideFailure.NotAvailable
        val now = withTimeoutOrNull(ACCOUNT_WAIT_MS) { model.first { it.isAccountKnown && it.storage != Storage.LOADING } } ?: return RideFailure.NotVerified
        return when {
            now.storage == Storage.BUSY -> RideFailure.StorageBusy
            !now.isSignedIn -> RideFailure.SignInAgain
            else -> null
        }
    }

    // In the scope of the app: what the rider did has to be finished, also when its screen is closed.
    private suspend fun <T> inApp(work: suspend () -> T): T = scope.async(background) { work() }.await()

    private suspend fun owned(whyNot: suspend () -> RideFailure?, work: suspend () -> RideFailure?): RideResult<Unit> =
        inApp { whyNot() ?: sending.withLock { work() } }?.let { RideResult.Failed(it) } ?: done

    // After an account was deleted. For every account, because by now nobody can say which one it was.
    suspend fun forgetBlockedNames() = inApp { locked { store.saveBlocked(emptyList()) } }

    // Without a ride. In line with the commands, so that a list cannot miss a block that is just being made.
    private suspend fun <T> asAccount(work: suspend (account: String) -> RideResult<T>): RideResult<T> = inApp {
        whyNotReady()?.let { return@inApp RideResult.Failed(it) }
        sending.withLock { model.value.account?.takeIf { it.hasSession }?.let { work(it.subject) } ?: RideResult.Failed(RideFailure.SignInAgain) }
    }

    private suspend fun starting(
        again: suspend (GroupRide) -> RideFailure? = { RideFailure.InAnotherRide },
        work: suspend (account: String) -> RideFailure?,
    ): RideResult<Unit> {
        if (server == null) return RideResult.Failed(RideFailure.NotAvailable)
        return owned(::whyNotReady) {
            val now = model.value
            when {
                now.live != null -> again(now.live.ride)
                // The session may have ended while this waited for its turn.
                now.account == null || !now.isSignedIn -> RideFailure.SignInAgain
                else -> work(now.account.subject)
            }
        }
    }

    // Stored before anything is sent, so that every repeat has the same bytes.
    private suspend fun begin(ride: GroupRide): RideFailure? {
        val isStored = locked {
            // The rider may have signed out while the ride was made.
            val isOwn = model.value.account?.subject == ride.account
            (isOwn && store.save(ride)).also {
                if (it) {
                    publish(model.value.copy(ending = null, refusal = null))
                    show(null, LiveRide(ride))
                }
            }
        }
        return if (isStored) flushFrom(ride.place, ride.outbox.first(), isFirstTry = true) else RideFailure.StorageFailed
    }

    // What [isAnswer] picks from the commands that were settled while this waited is the answer, and then there is no work. It also gets the model as it was at the call.
    private suspend fun commanding(
        isAnswer: (Model, Settled) -> Boolean = { _, _ -> false },
        work: suspend (place: Bytes) -> RideFailure?,
    ): RideResult<Unit> {
        if (server == null) return RideResult.Failed(RideFailure.NotAvailable)
        var known = 0
        var before = model.value
        val whyNot: suspend () -> RideFailure? = {
            awaitLoaded()
            known = settled.size
            before = model.value
            null
        }
        return owned(whyNot) {
            val news = settled.drop(known)
            val answer = news.firstOrNull { isAnswer(before, it) }
            // Only a refusal that was there at the call: the rider may not have seen a later one.
            if (news.none { it.why != null && it !== answer }) clearRefusal()
            val now = model.value
            when {
                answer != null -> answer.why
                now.storage == Storage.BUSY -> RideFailure.StorageBusy
                now.live == null -> RideFailure.NoRide
                else -> work(now.live.ride.place)
            }
        }
    }

    // For the commands that are stored. The same call again sends the same bytes, or says what became of them in the meantime.
    private suspend fun commanding(kind: RideCommand.Kind, member: Int? = null, work: suspend (place: Bytes) -> RideFailure?): RideResult<Unit> {
        val isSame = { command: RideCommand -> command.kind == kind && command.member == member }
        return commanding({ before, settled -> settled.kind == kind && settled.member == member && before.live?.ride?.outbox.orEmpty().any(isSame) }) { place ->
            val same = waiting(place, isSame)
            if (same != null) flush(place, same) else work(place)
        }
    }

    private fun waiting(place: Bytes, isWanted: (RideCommand) -> Boolean): RideCommand? = rideAt(place)?.outbox?.firstOrNull(isWanted)

    // A command that the server refused is dropped, and does not hold up the ones after it.
    private suspend fun whyStuck(place: Bytes): RideFailure? {
        flush(place)?.takeIf { it.isOpen }?.let { return it }
        return if (rideAt(place) == null) RideFailure.Gone else null
    }

    // For the commands that are stored. Their bytes build on the ones before, so they cannot wait in line behind them.
    private suspend fun whyNotLeading(place: Bytes): RideFailure? {
        val before = rideAt(place)?.outbox?.lastOrNull { !it.isReport }
        val why = before?.let { flush(place, it) }
        if (why?.isOpen == true) return RideFailure.NotStored(why)
        // The caller asked for something else, so the answer cannot say it.
        if (why != null) showRefusal(place, why)
        if (rideAt(place) == null) return RideFailure.Gone
        if (rideAt(place)?.role != RideRole.LEADER) return RideFailure.NotLeader
        return whyNoKey(place)
    }

    // After a removal this phone's own key comes back over the live connection, usually within a moment.
    private suspend fun whyNoKey(place: Bytes): RideFailure? {
        withTimeoutOrNull(KEY_WAIT_MS) { model.first { rideAt(place)?.canRead != false } }
        return if (rideAt(place)?.canRead == true) null else RideFailure.KeyMissing
    }

    // The server may refuse an old key before the live connection has brought the new one.
    private suspend fun awaitNewKey(place: Bytes, command: RideCommand): Boolean =
        withTimeoutOrNull(KEY_WAIT_MS) { model.first { rideAt(place)?.keys?.newest != command.key } } != null

    private suspend fun asLeader(path: String, body: String): RideResult<Unit> = commanding { place ->
        whyStuck(place) ?: if (rideAt(place)?.role != RideRole.LEADER) RideFailure.NotLeader else post(place, path, body)
    }

    // For commands without encrypted parts. The rider repeats them, and the bytes are the same anyway.
    private suspend fun post(place: Bytes, path: String, body: String): RideFailure? {
        val ride = rideAt(place) ?: return RideFailure.NoRide
        val why = (ask { it.post(ride.id, path, body) } as? RideResult.Failed)?.why ?: return null
        endingFor(why, ride)?.let { finish(place, it) }
        return why
    }

    private suspend fun report(state: RideMemberState) {
        if (server == null) return
        inApp {
            awaitLoaded()
            locked {
                val live = model.value.live ?: return@locked
                val command = RideCommand.ownState(live.ride.ownNumber ?: return@locked, state)
                if (command in live.ride.outbox) return@locked
                val ride = live.ride.copy(outbox = live.ride.outbox + command)
                store.save(ride)
                show(live.ride, live.copy(ride = ride))
            }
        }
    }

    // Never waits for the server, because at a stop there is often no signal.
    private suspend fun regrouping(work: suspend (LiveRide, SharedRoute, GroupRegroup) -> RideFailure?): RideResult<Unit> {
        if (server == null) return RideResult.Failed(RideFailure.NotAvailable)
        val why = inApp {
            awaitLoaded()
            locked {
                val live = model.value.live
                val shared = (model.value.route as? GroupRouteState.Ready)?.shared
                val now = (_state.value as? GroupRideState.InRide)?.regroup
                when {
                    model.value.storage == Storage.BUSY -> RideFailure.StorageBusy
                    live == null -> RideFailure.NoRide
                    live.ride.serverState?.state != RidePhase.RIDING -> RideFailure.NotStarted
                    shared == null || now == null -> RideFailure.KeyMissing
                    else -> {
                        publish(model.value.copy(refusal = null))
                        work(live, shared, now)
                    }
                }
            }
        }
        return why?.let { RideResult.Failed(it) } ?: done
    }

    // [unchanged] is the answer when there is nothing to store.
    private suspend fun changeRegroup(unchanged: RideFailure?, change: (GroupRide, SharedRoute, GroupRegroup) -> RegroupContent?): RideResult<Unit> = regrouping { live, shared, now ->
        if (live.ride.role != RideRole.LEADER) return@regrouping RideFailure.NotLeader
        val content = change(live.ride, shared, now) ?: return@regrouping unchanged
        putRegroup(live, content)
    }

    // A rider who comes later has not checked in at a stop that is done, and would make the group wait there again.
    private suspend fun recordRegroup(place: Bytes): Boolean = locked {
        val live = liveAt(place) ?: return@locked false
        val shared = (model.value.route as? GroupRouteState.Ready)?.shared ?: return@locked false
        val done = (_state.value as? GroupRideState.InRide)?.regroup?.everyoneAt ?: return@locked false
        putRegroup(live, live.ride.finishingRegroup(shared, done)) == null
    }

    // Someone has to hold [storing] for these two.
    private suspend fun putRegroup(live: LiveRide, content: RegroupContent): RideFailure? {
        val keys = live.ride.keys ?: return RideFailure.KeyMissing
        val bytes = content.encode() ?: return RideFailure.Failed(mayRepeat = false)
        val sealed = keys.sealItem(RideItemKind.REGROUP, bytes) ?: return RideFailure.Failed(mayRepeat = false)
        val (reports, others) = live.ride.outbox.filter { it.kind != RideCommand.Kind.REGROUP }.partition { it.isReport }
        return put(live, live.ride.copy(outbox = others + RideCommand.regroup(keys.newest, sealed, RideSecret(bytes)) + reports))
    }

    private suspend fun put(live: LiveRide, ride: GroupRide): RideFailure? {
        if (!store.save(ride)) return RideFailure.StorageFailed
        show(live.ride, live.copy(ride = ride))
        return null
    }

    private suspend fun submit(place: Bytes, vararg commands: RideCommand): RideFailure? {
        val isStored = locked {
            val live = liveAt(place) ?: return@locked false
            // A report of this rider does not depend on them and may have to wait.
            val (reports, others) = live.ride.outbox.partition { it.isReport }
            val ride = live.ride.copy(outbox = others + commands + reports)
            store.save(ride).also { if (it) show(live.ride, live.copy(ride = ride)) }
        }
        return if (isStored) flushFrom(place, commands.first()) else RideFailure.StorageFailed
    }

    // What the rider asked for has worked when the first command has. The others only follow from it, and are sent later if need be.
    private suspend fun flushFrom(place: Bytes, first: RideCommand, isFirstTry: Boolean = false): RideFailure? {
        flush(place, first, isFirstTry)?.let { return it }
        flush(place)
        return null
    }

    // Sends what is stored, in order, up to and including [last]. Answers why [last] or anything before it could not be sent; without [last] the first refusal.
    // Someone has to hold [sending].
    private suspend fun flush(place: Bytes, last: RideCommand? = null, isFirstTry: Boolean = false): RideFailure? {
        var refused: RideFailure? = null
        var hasSent = false
        while (true) {
            // The last thing that was sent can also have ended the ride.
            val ride = rideAt(place) ?: return refused ?: RideFailure.Gone.takeUnless { last == null && hasSent }
            if (ride.leftMs(time) <= 0) {
                finish(place, RideEnding.EXPIRED)
                return RideFailure.Gone
            }
            val command = ride.outbox.firstOrNull() ?: return refused
            val why = when (val answer = ask { it.send(ride, command) }) {
                is RideResult.Done -> confirm(place, command, answer)
                is RideResult.Failed -> refuse(place, ride, command, answer.why, isFirstTry)
            }
            if (command.kind != RideCommand.Kind.OWN_STATE && (why == null || !command.waitsAfter(why))) {
                // A check-in under an old key goes out again by itself when the new one is there.
                if (why != null && command != last && !(command.kind == RideCommand.Kind.CHECK_IN && why == RideFailure.OutOfDate)) {
                    refused = refused ?: why
                    showRefusal(place, why)
                }
                // Only now, or a call in between would clear a refusal that nobody has seen.
                settled = settled + Settled(command.kind, command.member, why)
            }
            if (command == last || why?.isOpen == true) return why
            if (why == null) hasSent = true
        }
    }

    private suspend fun confirm(place: Bytes, command: RideCommand, answer: RideResult<ByteArray>): RideFailure? {
        val created = if (command.kind == RideCommand.Kind.CREATE) answer.parse(RideCreatedAnswer.serializer()) else null
        val joined = if (command.kind == RideCommand.Kind.JOIN) answer.parse(RideJoinedAnswer.serializer()) else null
        ((created ?: joined) as? RideResult.Failed)?.let { return it.why }
        change(place) { live ->
            val sent = live.copy(ride = live.ride.copy(outbox = live.ride.outbox - command))
            when {
                created is RideResult.Done -> sent.copy(ride = sent.ride.copy(ownNumber = created.value.number, serverState = created.value.ride))
                joined is RideResult.Done -> sent.copy(ride = sent.ride.copy(ownNumber = joined.value.number))
                else -> sent.afterSending(command)
            }
        }
        return null
    }

    private suspend fun refuse(place: Bytes, ride: GroupRide, command: RideCommand, why: RideFailure, isFirstTry: Boolean): RideFailure? {
        if (command.waitsAfter(why)) return why
        val ending = endingFor(why, ride)
        when {
            ending != null -> finish(place, ending)
            // An earlier try may have worked and only its answer was lost. A server that refuses a request has none from before, but one that is switched off has not looked.
            command.isFirst -> finish(place, RideEnding.REFUSED, why, tellServer = !isFirstTry && (command.kind == RideCommand.Kind.CREATE || why == RideFailure.SwitchedOff))
            else -> {
                // With the new key a check-in is already there again, and so may be a newer regroup stop.
                val hasNewKey = why == RideFailure.OutOfDate && (command.kind == RideCommand.Kind.REGROUP || command.kind == RideCommand.Kind.CHECK_IN) && awaitNewKey(place, command)
                val again = if (why == RideFailure.OutOfDate) (rideAt(place) ?: ride).sealAgain(command) else null
                change(place) { live -> live.copy(ride = live.ride.copy(outbox = listOfNotNull(again) + (live.ride.outbox - command))) }
                if (again != null || hasNewKey) return null
                if (why == RideFailure.OutOfDate) reconnect()
            }
        }
        // These two can end the ride, and then their repeat finds nothing. That is success.
        val mayEndRide = command.kind == RideCommand.Kind.REMOVE || command.kind == RideCommand.Kind.OWN_STATE
        return why.takeUnless { it == RideFailure.Gone && mayEndRide }
    }

    private fun endingFor(why: RideFailure, ride: GroupRide): RideEnding? = when (why) {
        RideFailure.Gone -> when {
            ride.leftMs(time) <= 0 -> RideEnding.EXPIRED
            ride.isAsking -> RideEnding.INVITE_GONE
            else -> RideEnding.ENDED
        }
        RideFailure.Removed -> RideEnding.REMOVED
        RideFailure.Declined -> RideEnding.DECLINED
        else -> null
    }

    // Someone has to hold [sending].
    private suspend fun sendErrands(): RideFailure? {
        while (true) {
            val now = model.value
            val errand = now.errands.firstOrNull { now.canSendErrands && it.account == now.account?.subject } ?: return null
            if (errand.since.ageMs(time) < MAX_RIDE_MS) {
                val path = if (errand.kind == RideErrand.Kind.LEAVE) LEAVE else RideCommand.OWN_STATE
                val answer = ask { it.post(errand.rideId, path, errand.body) }
                // Any other refusal means that there is nothing left to tell.
                if (answer is RideResult.Failed && answer.why.isOpen) return answer.why
            }
            locked {
                val rest = model.value.errands - errand
                store.saveErrands(rest)
                publish(model.value.copy(errands = rest))
            }
        }
    }

    private val GroupRide.needsRoute: Boolean
        get() = canRead && roster != null && serverState != null && serverState.routeVersion > (route?.version ?: 0) && outbox.none { it.kind == RideCommand.Kind.ROUTE }

    private suspend fun fetchRoute(place: Bytes): RideFailure? {
        val ride = rideAt(place) ?: return null
        val held = when (val answer = ask { it.route(ride.id) }) {
            is RideResult.Failed -> return answer.why.takeIf { it.isOpen }
            is RideResult.Done -> answer.value
        }
        // Stored even when it does not open: then the state says so, and the phone does not ask for the same bytes again and again.
        change(place) { live -> live.copy(ride = live.ride.copy(route = held)) }
        return if (held.version < (ride.serverState?.routeVersion ?: 0)) RideFailure.Failed(mayRepeat = true) else null
    }

    // The live connection

    private fun connectionKey(model: Model, isActive: Boolean): ConnectionKey {
        val ride = model.live?.ride
        val link = when {
            !isActive || ride == null -> RideLink.IDLE
            !model.isSignedIn -> RideLink.SIGN_IN_AGAIN
            // The server does not know this phone yet.
            ride.ownNumber == null -> RideLink.WAITING
            else -> return ConnectionKey(ride.place, model.connection, RideLink.CONNECTING)
        }
        return ConnectionKey(null, model.connection, link)
    }

    private suspend fun reconnect() = locked { publish(model.value.copy(connection = model.value.connection + 1)) }

    private suspend fun showRefusal(place: Bytes, why: RideFailure) = locked { if (liveAt(place) != null) publish(model.value.copy(refusal = why)) }

    private suspend fun clearRefusal() = locked { if (model.value.live != null) publish(model.value.copy(refusal = null)) }

    private suspend fun setLink(link: RideLink) = locked { if (model.value.live != null) publish(model.value.copy(link = link)) }

    private suspend fun stayConnected(connection: RideConnection, place: Bytes) {
        var failures = 0
        while (true) {
            val ride = rideAt(place) ?: return
            if (ride.leftMs(time) <= 0) return finish(place, RideEnding.EXPIRED)
            // Opening the connection counts as a request too.
            delay(quietUntilMs - time.elapsedMs)
            setLink(RideLink.CONNECTING)
            var onlineSinceMs: Long? = null
            val end = try {
                connection.run(ride.id, positions::receive) { event, line ->
                    val isFine = take(place, event)
                    if (isFine && event is RideEvent.Hello) {
                        event.positions.mapNotNull(Base64Url::decode).forEach(positions::receive)
                        // The same connection can say hello again.
                        if (onlineSinceMs == null) positions.onConnected(line)
                        onlineSinceMs = onlineSinceMs ?: time.elapsedMs
                        setLink(RideLink.ONLINE)
                    }
                    isFine
                }
            } finally {
                positions.onDisconnected()
            }
            val why = when (end) {
                is ConnectionEnd.Refused -> end.why
                is ConnectionEnd.Closed -> when (end.code) {
                    CLOSE_LEFT -> return finish(place, RideEnding.OTHER_PHONE)
                    CLOSE_REPLACED -> return setLink(RideLink.OTHER_PHONE)
                    CLOSE_REMOVED -> RideFailure.Removed
                    CLOSE_ENDED -> RideFailure.Gone
                    CLOSE_DECLINED -> RideFailure.Declined
                    else -> null
                }
                ConnectionEnd.Lost -> null
            }
            why?.let { endingFor(it, rideAt(place) ?: return) }?.let { return finish(place, it) }
            setLink(
                when (why) {
                    RideFailure.SignInAgain -> RideLink.SIGN_IN_AGAIN
                    RideFailure.SwitchedOff -> RideLink.SWITCHED_OFF
                    else -> RideLink.WAITING
                },
            )
            why?.let(::respect)
            val wasStable = onlineSinceMs?.let { time.elapsedMs - it >= STABLE_MS } == true
            failures = if (wasStable) 1 else failures + 1
            pause(failures, why)
        }
    }

    private suspend fun take(place: Bytes, event: RideEvent): Boolean {
        if (event is RideEvent.Hello && event.you.number != rideAt(place)?.ownNumber) {
            // The account has left and joined again on another phone, so the place this phone knows is gone.
            finish(place, RideEnding.OTHER_PHONE)
            return true
        }
        return change(place) { live ->
            val changed = when (event) {
                is RideEvent.Hello -> live.after(event, time)
                is RideEvent.MemberChanged -> live.after(event)
                is RideEvent.KeyChanged -> live.after(event)
                is RideEvent.ItemChanged -> live.after(event)
                is RideEvent.RouteChanged -> live.after(event)
                is RideEvent.StateChanged -> live.after(event)
            }
            changed?.copy(ride = changed.ride.withCheckInUnderNewestKey())
        }
    }

    private suspend fun watchClock(place: Bytes) {
        while (true) {
            val leftMs = rideAt(place)?.leftMs(time) ?: return
            if (leftMs <= 0) return finish(place, RideEnding.EXPIRED)
            // A delay does not count the time the phone sleeps, so it looks again every minute.
            delay(leftMs.coerceAtMost(CLOCK_CHECK_MS))
        }
    }

    // Trying again

    private fun <K : Any> launchFor(key: (Model, Boolean) -> K?, work: suspend (K) -> Unit) {
        scope.launch(background) {
            combine(model, isActive) { model, isActive -> key(model, isActive) }.distinctUntilChanged().collectLatest { if (it != null) work(it) }
        }
    }

    private suspend fun repeating(work: suspend (failures: Int) -> RideFailure?) {
        var failures = 0
        while (true) {
            val why = work(failures) ?: return
            pause(++failures, why, wakesOnline = true)
        }
    }

    // Never ends: something new can come before [launchFor] has seen that nothing was left, and then it would not start this again.
    private suspend fun emptying(isWaiting: (Model) -> Boolean, send: suspend (failures: Int) -> RideFailure?) {
        while (true) {
            model.first(isWaiting)
            repeating(send)
        }
    }

    private suspend fun pause(failures: Int, why: RideFailure?, wakesOnline: Boolean = false) {
        when (why) {
            is RideFailure.TooManyRequests -> delay(why.waitMs)
            RideFailure.SwitchedOff -> delay(SWITCHED_OFF_WAIT_MS)
            else -> {
                val waitMs = minOf(MAX_WAIT_MS, FIRST_WAIT_MS shl (failures - 1).coerceAtMost(6))
                val randomMs = (waitMs * (1 - random.nextDouble() / 4)).toLong()
                if (!wakesOnline) return network.waitForNetwork(randomMs)
                val isOnline = model.map { it.link == RideLink.ONLINE }.distinctUntilChanged().drop(1).filter { it }
                withTimeoutOrNull(randomMs) { merge(network.drop(1).filter { it.online }, isOnline).first() }
            }
        }
        // While nobody looks, a timer is no reason to try without a network or to ask a server that is switched off.
        combine(network, isActive) { network, isActive -> isActive || (network.online && why != RideFailure.SwitchedOff) }.first { it }
    }

    companion object {
        private const val LEAVE = "leave"
        private const val LEAD = """{"action":"role","role":"leader"}"""

        private const val CLOSE_LEFT = 1000
        private const val CLOSE_REMOVED = 4001
        private const val CLOSE_ENDED = 4002
        private const val CLOSE_REPLACED = 4003
        private const val CLOSE_DECLINED = 4004

        private const val FIRST_WAIT_MS = 1_000L
        private const val MAX_WAIT_MS = 60_000L
        private const val SWITCHED_OFF_WAIT_MS = 10 * 60_000L

        // A connection that breaks sooner does not start the waiting times again.
        private const val STABLE_MS = 10_000L
        private const val SECOND_LOOK_MS = 1_000L
        private const val KEY_WAIT_MS = 5_000L
        private const val ACCOUNT_WAIT_MS = 5_000L
        private const val SIGN_OUT_WAIT_MS = 3_000L
        private const val CLOCK_CHECK_MS = 60_000L
    }
}

private val RideCommand.isFirst get() = kind == RideCommand.Kind.CREATE || kind == RideCommand.Kind.JOIN

// A new ride or request would otherwise appear by itself on the day the server turns group rides on.
private fun RideCommand.waitsAfter(why: RideFailure): Boolean = why.isOpen && !(isFirst && why == RideFailure.SwitchedOff)

// Riders who are gone stay out, or the list would grow until the server refuses it.
private fun GroupRide.rosterOf(numbers: Set<Int>, change: (List<RosterRider>) -> List<RosterRider> = { it }): Roster? =
    roster?.let { old -> Roster(old.routeKey, change(old.riders.filter { it.number in numbers })) }

// The server had a newer key when an item came, so nothing was stored. Null when this phone has no newer key either.
private fun GroupRide.sealAgain(command: RideCommand): RideCommand? {
    val keys = keys?.takeIf { it.newest != command.key } ?: return null
    return when (command.kind) {
        RideCommand.Kind.ROSTER -> roster?.let(keys::sealRoster)?.let { RideCommand.roster(keys.newest, it) }
        RideCommand.Kind.INVITE -> invite?.let(keys::sealInvite)?.let { RideCommand.invite(keys.newest, it) }
        // Only when no newer change has taken its place.
        RideCommand.Kind.REGROUP -> command.content?.takeIf { command in outbox }
            ?.let { content -> keys.sealItem(RideItemKind.REGROUP, content.toByteArray())?.let { RideCommand.regroup(keys.newest, it, content) } }
        else -> null
    }
}

// The answer may overtake the events that say the same, and the next command must already build on it.
private fun LiveRide.afterSending(command: RideCommand): LiveRide {
    fun GroupRide.withState(number: Int?, state: RideMemberState) = copy(members = members.map { if (it.number == number) it.copy(state = state) else it })
    return when (command.kind) {
        RideCommand.Kind.ACCEPT -> {
            // A rider who is already in the list may even have left again.
            val isNew = command.member != null && ride.members.none { it.number == command.member }
            // A repeat changes nothing on the server, where somebody else may have led and accepted since.
            val isKnown = ride.roster?.riders?.any { it.number == command.member } == true
            val members = if (isNew) ride.members + RideServerMember(checkNotNull(command.member), RideRole.RIDER, RideMemberState.JOINED) else ride.members
            val roster = if (isKnown) ride.roster else command.roster ?: ride.roster
            LiveRide(ride.copy(roster = roster, members = members.sortedBy { it.number }), guests.filter { it.number != command.member })
        }
        RideCommand.Kind.REMOVE -> {
            val key = command.key ?: 0
            val state = ride.serverState?.let { it.copy(key = maxOf(it.key, key)) }
            // With this key or a newer one the roster comes from the server, and the next command leaves out who is gone.
            val roster = if (key > (ride.serverState?.key ?: 0)) command.roster ?: ride.roster else ride.roster
            copy(ride = ride.copy(roster = roster, serverState = state).withState(command.member, RideMemberState.REMOVED))
        }
        // The server has cancelled every request that came with the old link.
        RideCommand.Kind.NEW_LINK -> LiveRide(ride.copy(inviteSecret = command.inviteSecret ?: ride.inviteSecret))
        RideCommand.Kind.ROUTE -> {
            val version = maxOf(1, ride.serverState?.routeVersion ?: 0)
            copy(ride = ride.copy(route = ride.route?.copy(version = version), serverState = ride.serverState?.copy(routeVersion = version)))
        }
        // The event with it may come first, and somebody else may lead by then.
        RideCommand.Kind.REGROUP -> {
            val numbers = listOf(ride.regroup, command.content).map { it?.let { content -> RegroupContent.decode(content.toByteArray()) }?.number ?: 0 }
            if (numbers[1] > numbers[0]) copy(ride = ride.copy(regroup = command.content)) else this
        }
        RideCommand.Kind.OWN_STATE -> {
            val hasArrived = ride.members.any { it.number == ride.ownNumber && it.state == RideMemberState.ARRIVED }
            if (hasArrived || command.state == null) this else copy(ride = ride.withState(ride.ownNumber, command.state))
        }
        else -> this
    }
}
