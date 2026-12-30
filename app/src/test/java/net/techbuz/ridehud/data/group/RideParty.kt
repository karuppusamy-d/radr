package net.techbuz.ridehud.data.group

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.account.InvalidSessionException
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.map.online.NetworkState
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import net.techbuz.ridehud.data.navigation.FallbackRoutingProvider
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.offline.valhalla.RideStyle
import java.io.File
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random

internal val TOWN = RouteStop(GeoPoint(13.0, 80.0), "Town Gate")
internal val CAFE = RouteStop(GeoPoint(13.1, 80.0), "Hill Cafe")
internal val LAKE = RouteStop(GeoPoint(13.2, 80.0), "Lake View")
internal val HILLS = SharedTrip(LAKE, TOWN, listOf(CAFE), RiderProfile.MOTORCYCLE, RideStyle.BALANCED, RouteAvoid(), emptySet())

// Straight lines, as if the phone had planned them.
internal object StraightRouter : RoutingProvider {
    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        originHeadingDegrees: Double?,
        rideStyle: RideStyle,
        stops: List<RouteStop>,
        avoid: RouteAvoid,
    ): Result<NavigationRoute> {
        val places = stops + RouteStop(destination, destinationLabel)
        val turns = places.mapIndexed { i, place -> RouteManeuver("a$i", ManeuverType.ARRIVE, ManeuverModifier.NONE, place.label, place.point, 0) }
        return Result.success(NavigationRoute("r", destinationLabel, profile, 22_000, listOf(origin) + places.map { it.point }, turns, stops = stops, source = RouteSource.PHONE))
    }
}

// One server and some phones under the clock of a test.
@OptIn(ExperimentalCoroutinesApi::class)
internal class RideParty(private val test: TestScope, private val folder: File) {
    val serverNowMs get() = 1_798_000_000_000 + test.currentTime
    val server = FakeRideServer { serverNowMs }

    fun phone(name: String, account: String = name) = TestPhone(name, account)

    fun settle() = test.runCurrent()

    fun later(ms: Long) {
        test.advanceTimeBy(ms)
        settle()
    }

    // A phone with its own storage, clock and signal. [rides] is the app; a restart replaces it and keeps the rest.
    inner class TestPhone(val name: String, account: String) {
        val radio = FakeRadio(server)
        val keystore = MemoryKeystore()
        val dir = File(folder, "$name-${GroupRideStore.DIR_NAME}")
        val accounts = MutableStateFlow<RideAccount?>(RideAccount(account, hasSession = true))

        // False while the phone still reads who is signed in.
        val isAccountKnown = MutableStateFlow(true)
        val isActive = MutableStateFlow(true)
        val network = MutableStateFlow(NetworkState(online = true))
        val clock = TestTime()
        var isSubscriber = true
        var beforeHeaders: suspend () -> Unit = {}

        // Every state since the last start, also those that lasted only for a moment.
        val shown = mutableListOf<GroupRideState>()
        val background = HeldDispatcher(StandardTestDispatcher(test.testScheduler))
        val disk = HeldDispatcher(StandardTestDispatcher(test.testScheduler))
        private lateinit var app: CoroutineScope
        lateinit var rides: GroupRideRepository
            private set

        init {
            start()
        }

        private fun headers(receipt: String?) = BackendProxyAuthProvider {
            beforeHeaders()
            val account = accounts.value?.takeIf { it.hasSession } ?: throw InvalidSessionException()
            BackendProxyAuthHeaders(bearerToken = account.subject, playPurchaseToken = receipt)
        }

        fun store() = GroupRideStore(dir, keystore, disk)

        fun start() {
            app = CoroutineScope(background + Job(test.backgroundScope.coroutineContext.job))
            val access = EntitlementState(RideHudTier.PRO_SUBSCRIPTION, DistributionChannel.PLAY, billingAvailable = true)
            rides = GroupRideRepository(
                server = RideServerClient("https://proxy.test", headers(null), headers("receipt"), radio.calls, radio) { network.value.online },
                store = store(),
                planner = SharedRoutePlanner(FallbackRoutingProvider(null, StraightRouter, StraightRouter) { access }, background) { true },
                accounts = isAccountKnown.filter { it }.flatMapLatest { accounts }, isActive = isActive, network = network, mayLead = { isSubscriber },
                scope = app, time = clock, random = Random(1), background = background,
            )
            shown.clear()
            app.launch(Dispatchers.Unconfined) { rides.state.toList(shown) }
            settle()
        }

        fun kill() {
            app.cancel()
            radio.sockets.toList().forEach { it.broken() }
            settle()
        }

        fun restart() {
            kill()
            start()
        }

        // The files and the key as they are now. The answer puts them back, as if the app had been stopped before it deleted them.
        fun keepFiles(): () -> Unit {
            val files = dir.listFiles().orEmpty().filter { it.name != GroupRideStore.ERRANDS_FILE }.associate { it.name to it.readBytes() }
            val key = keystore.key
            return {
                files.forEach { (name, bytes) -> File(dir, name).writeBytes(bytes) }
                keystore.key = key
            }
        }

        fun loseSignal() {
            radio.hasSignal = false
            network.value = NetworkState(online = false)
            settle()
        }

        fun findSignal() {
            radio.hasSignal = true
            network.value = NetworkState(online = true)
            settle()
        }

        fun signIn(other: String?) {
            accounts.value = other?.let { RideAccount(it, hasSession = true) }
            settle()
        }

        val state get() = rides.state.also { settle() }.value
        val inRide get() = state as GroupRideState.InRide
        val ending get() = (state as GroupRideState.None).ending
        val socket get() = radio.sockets.single()

        suspend fun stored(): GroupRide? = (store().load() as? StoredRide.Loaded)?.ride

        // Whether this rider was told that the others see where they are. No page says so yet.
        var agreesToPositions = false

        suspend fun lead(trip: SharedTrip = HILLS): String {
            rides.create((rides.plan(trip) as RidePlan.Ready).ride, "Sunday hills", name, agreesToPositions).isDone()
            settle()
            return checkNotNull(inRide.inviteLink)
        }

        suspend fun ask(link: String) {
            rides.join((rides.preview(link) as RideResult.Done).value, name, agreesToPositions = agreesToPositions).isDone()
            settle()
        }

        suspend fun letIn(vararg guests: TestPhone): TestPhone {
            for (guest in guests) {
                guest.ask(checkNotNull(inRide.inviteLink))
                rides.accept(inRide.guests.single { it.name == guest.name }.number).isDone()
                settle()
            }
            return this
        }

        fun number(name: String) = inRide.riders.single { it.name == name }.number

        // For what the wall clock and a restart of the phone do to the time.
        inner class TestTime : RideTime {
            var wallOffsetMs = 0L
            var bootedAtMs = -1_000_000L
            override var boot = 1
            override val wallMs get() = serverNowMs + wallOffsetMs
            override val elapsedMs get() = test.currentTime - bootedAtMs
        }
    }
}

// Real threads finish in any order. While [isHolding] everything new waits here, and a test can let the last one go first.
@OptIn(InternalCoroutinesApi::class)
internal class HeldDispatcher(private val next: CoroutineDispatcher) : CoroutineDispatcher(), Delay by next as Delay {
    private val held = mutableListOf<Pair<CoroutineContext, Runnable>>()
    var isHolding = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (isHolding) held += context to block else next.dispatch(context, block)
    }

    fun releaseLast() = held.removeLast().let { (context, block) -> next.dispatch(context, block) }

    fun release() {
        isHolding = false
        held.forEach { (context, block) -> next.dispatch(context, block) }
        held.clear()
    }
}

internal fun RideResult<*>.isDone() = check(this is RideResult.Done) { "Failed: ${(this as RideResult.Failed).why}" }

internal val RideResult<*>.why get() = (this as RideResult.Failed).why

internal class MemoryKeystore : RideStoreCipher {
    var key: RideSecret? = null
    var failure: Exception? = null
    private val context = RideContext(RideId.random(), RidePurpose.ROUTE)

    override fun encrypt(content: ByteArray): ByteArray {
        failure?.let { throw it }
        return RideCrypto.seal(key ?: RideSecret.randomKey().also { key = it }, context, content)
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        failure?.let { throw it }
        return RideCrypto.open(key ?: throw UnrecoverableKeyException(), context, sealed) ?: throw ProviderException()
    }

    override fun deleteKey() {
        key = null
    }
}
