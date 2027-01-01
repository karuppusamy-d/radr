package net.techbuz.ridehud.navigation

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import net.techbuz.ridehud.R
import net.techbuz.ridehud.RideHudApplication
import net.techbuz.ridehud.data.group.LivePositions
import net.techbuz.ridehud.data.group.SharedRide
import net.techbuz.ridehud.data.navigation.ActiveRouteStore
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.SavedGroupWay
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.di.AppContainer
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RideLeft
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.domain.navigation.on
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.map.RiderPin
import net.techbuz.ridehud.map.TapSource
import net.techbuz.ridehud.map.TappedPlace
import net.techbuz.ridehud.sidecar.PhoneSidecarTransport
import net.techbuz.ridehud.ui.IncomingStep
import net.techbuz.ridehud.ui.RideHudAppViewModel
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.SelectedPlace
import net.techbuz.ridehud.ui.incomingStep
import net.techbuz.ridehud.core.protocol.CommandAckPayload
import net.techbuz.ridehud.core.protocol.CommandType
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchCommandPayload
import net.techbuz.ridehud.core.protocol.WatchRider
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

class FakeGps : LocationProvider {
    // Without dropping the older one, a new position is lost while a slow listener has not read the last.
    private val fixes = MutableSharedFlow<LocationFix>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override suspend fun lastKnownLocation(): LocationFix? = fixes.replayCache.lastOrNull()
    override fun locationUpdates(intervalMs: Long): Flow<LocationFix> = fixes.also { requests += intervalMs }

    val requests = CopyOnWriteArrayList<Long>()

    fun at(point: GeoPoint, speedMps: Double = 10.0) {
        fixes.tryEmit(LocationFix(point, 5.0, speedMps, null, System.currentTimeMillis()))
    }
}

class FakeWatch : PhoneSidecarTransport {
    private val commands = MutableSharedFlow<WatchCommandPayload>(extraBufferCapacity = 8)
    override val incomingCommands: Flow<WatchCommandPayload> = commands
    val ticks = CopyOnWriteArrayList<NavTickPayload>()

    // The app itself listens from its start, and a command from before the ride does would be lost.
    val isRideListening get() = commands.subscriptionCount.value > 1
    val acks = CopyOnWriteArrayList<CommandAckPayload>()

    fun stopRide(sessionId: String) {
        commands.tryEmit(
            WatchCommandPayload(commandId = "stop-$sessionId", type = CommandType.STOP_NAV, sessionId = sessionId, timestampMs = System.currentTimeMillis()),
        )
    }

    override suspend fun putRoute(payload: RouteMetadataPayload) = Unit
    override suspend fun putSession(payload: SessionStatePayload) = Unit
    override suspend fun putNavSnapshot(payload: NavTickPayload) = Unit
    override suspend fun putSettings(payload: SettingsPayload) = Unit
    override suspend fun sendNavTick(payload: NavTickPayload) { ticks += payload }
    override suspend fun sendCommandAck(payload: CommandAckPayload) { acks += payload }
    override suspend fun sendSyncSnapshot(payload: SyncSnapshotPayload) = Unit

    // With the number of ticks before it.
    val riders = CopyOnWriteArrayList<Pair<Int, RidersPayload>>()
    override fun sendRiders(payload: RidersPayload) { riders += ticks.size to payload }
}

// Answers every request with the same line under a new id, keeping the stops it was asked for.
class FakeRouting : RoutingProvider {
    val requestedStops = CopyOnWriteArrayList<List<String>>()
    val requestedEnds = CopyOnWriteArrayList<String>()

    @Volatile var fails = false
    @Volatile var pause: CompletableDeferred<Unit>? = null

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
        requestedEnds += destinationLabel
        requestedStops += stops.map { it.label }
        val id = "new-${requestedStops.size}"
        pause?.await()
        if (fails) return Result.failure(IOException("No road there."))
        return Result.success(ReplayNavigationEngine.sampleRoute(profile).copy(routeId = id, stops = stops))
    }
}

// An online result has no position until it is looked up.
class FakeOnlinePlaces : Geocoder {
    @Volatile var answer = CompletableDeferred<Result<GeoPoint>>()
    @Volatile var lookups = 0

    override suspend fun search(query: String, focusPoint: GeoPoint?): Result<List<SearchResult>> = Result.success(emptyList())

    override suspend fun locate(result: SearchResult): Result<GeoPoint> {
        lookups += 1
        return answer.await()
    }
}

class FakeGroupDirections : GroupDirections {
    val told = CopyOnWriteArrayList<String>()
    @Volatile var plan: GroupPlan? = null
    @Volatile override var positions: LivePositions? = null
    val riders = MutableStateFlow(emptyList<RiderPin>())

    override fun riders(routeId: String): Flow<List<RiderPin>> = riders
    override fun plan(routeId: String): GroupPlan? = plan?.takeIf { it.shared.route.routeId == routeId }
    override fun onStarted(routeId: String) { told += "started $routeId" }
    override fun onArrived(routeId: String) { told += "arrived $routeId" }
    override fun onEnded(routeId: String) { told += "ended $routeId" }
}

class TestRideHudApplication : RideHudApplication() {
    val group = FakeGroupDirections()
    val gps = FakeGps()
    val watch = FakeWatch()
    val routing = FakeRouting()
    val onlinePlaces = FakeOnlinePlaces()

    override fun createContainer() = AppContainer(this, liveLocations = gps, sidecar = watch, routing = routing, onlinePlaces = onlinePlaces, groupDirections = group)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestRideHudApplication::class)
class NavigationServiceTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestRideHudApplication
    private val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
    private val start = route.geometry.first()
    private val end = route.geometry.last()
    private val farAway = GeoPoint(13.0700, 80.2400)
    private lateinit var controller: ServiceController<NavigationService>
    private var startId = 0
    private val watching = mutableListOf<Job>()

    private val savedRoute get() = ActiveRouteStore(app).load()
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))
    private val ongoing: Notification? get() = notifications.getNotification(RideNotifications.ONGOING_ID)
    private val stopped get() = shadowOf(controller.get()).isStoppedBySelf

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
        // The settings file outlives a test, so each one starts from known values.
        runBlocking {
            app.container.settingsRepository.setWatchFreeRoamMap(false)
            app.container.settingsRepository.setUnitSystem(UnitSystem.METRIC)
            app.container.settingsRepository.setMotionLockout(true)
        }
        controller = Robolectric.buildService(NavigationService::class.java).create()
    }

    @After
    fun tearDown() {
        watching.forEach { it.cancel() }
        controller.destroy()
    }

    @Test
    fun `a ride shows its next turn on the phone, the notification and the watch`() {
        startRide()
        assertTrue(NavigationService.isRunning.value)

        app.gps.at(start)
        await("the first turn") { NavigationService.liveTick.value?.distanceToManeuverMeters != null }

        await("the notification") { ongoing?.title?.contains("Right") == true || ongoing?.title?.contains("right") == true }
        await("the watch") { app.watch.ticks.any { it.state == SessionState.NAVIGATING && it.distanceToManeuverMeters != null } }
        assertEquals(route.routeId, savedRoute?.routeId)
    }

    @Test
    fun `End ride on the notification stops the service, forgets the route and logs the ride`() {
        startRide()
        app.gps.at(start)
        await("the ride to begin") { NavigationService.liveTick.value?.latitude == start.latitude }
        app.gps.at(route.geometry[1])
        await("the rider to move") { NavigationService.liveTick.value?.latitude == route.geometry[1].latitude }

        tap("End ride")
        await("the ride to end") { !NavigationService.isRunning.value }

        assertTrue(stopped)
        assertNull(savedRoute)
        assertNull(NavigationService.activeRoute.value)
        assertEquals("Idle", NavigationService.statusSummary.value)
        await("the ride log") { app.container.rideLog.entries.value.any { it.destinationLabel == route.destinationLabel } }
    }

    @Test
    fun `only End ride takes a rider out of the group, also after a reroute`() {
        startRide(route.copy(groupRouteId = "group-1"))
        app.gps.at(start)
        await("the ride to begin") { NavigationService.liveTick.value != null }
        assertEquals(listOf("started group-1"), app.group.told)

        app.gps.at(farAway)
        await("the ride to be off the route") { NavigationService.liveTick.value?.state == SessionState.OFF_ROUTE }
        idleFor(RideRerouter.REROUTE_AFTER_MS + 1_000)
        app.gps.at(GeoPoint(13.0701, 80.2401))
        await("the new route") { NavigationService.activeRoute.value?.routeId == "new-1" }
        assertEquals("group-1", NavigationService.activeRoute.value?.groupRouteId)
        await("the saved route") { savedRoute?.routeId == "new-1" }
        assertEquals("group-1", savedRoute?.toNavigationRoute()?.groupRouteId)

        tap("End ride")
        await("the ride to end") { !NavigationService.isRunning.value }
        assertEquals(listOf("started group-1", "ended group-1"), app.group.told)
    }

    @Test
    fun `off the shared line the way leads to the regroup stop, and a restart remembers where the rider was`() {
        val shared = sharedRoute(road(0 to 0, 0 to 3_000), 2_000 to "Cafe")
        val id = shared.route.routeId
        app.group.plan = GroupPlan(shared, isRiding = true, stops = shared.regroupStops)
        startRide(shared.route)
        app.gps.at(at(0, 0))
        await("the ride to begin") { NavigationService.liveTick.value != null }
        app.gps.at(at(400, 60))
        await("the ride to be off the route") { NavigationService.liveTick.value?.state == SessionState.OFF_ROUTE }
        idleFor(RideRerouter.REROUTE_AFTER_MS + 1_000)
        app.gps.at(at(410, 60))
        await("the way back") { NavigationService.activeRoute.value?.stops?.map { it.label } == listOf("Cafe") && NavigationService.activeRoute.value?.isOn(shared) == false }
        assertEquals(listOf("Cafe"), app.routing.requestedEnds.toList())
        assertEquals("End", NavigationService.activeRoute.value?.destinationLabel)
        await("the saved route") { savedRoute?.groupRouteId == id && savedRoute?.routeId != id }
        assertEquals(200_000, ActiveRouteStore(app).loadGroupWay(id)?.goalCm)
        assertNull("only for this ride", ActiveRouteStore(app).loadGroupWay("group-9-other"))
        tap("End ride")
        await("the ride to end") { !NavigationService.isRunning.value }
        assertNull(ActiveRouteStore(app).loadGroupWay(id))
    }

    // What the store and the tracker do with it is tested apart; this is that the service joins them.
    @Test
    fun `a group ride goes on where the rider was before the restart`() {
        val shared = sharedRoute(road(0 to 0, 0 to 2_000, 0 to 0), 1_500 to "Cafe")
        val id = shared.route.routeId
        app.group.plan = GroupPlan(shared, isRiding = true, stops = shared.regroupStops)
        fun left() = NavigationService.liveTick.value?.remainingDistanceMeters
        for ((file, expected) in listOf(SavedGroupWay(id, 2_800.0, hasRiddenHalf = true) to 1_000, null to 3_000)) {
            file?.let(ActiveRouteStore(app)::saveGroupWay) ?: File(app.filesDir, "active_route.json.group").writeText("{")
            startRide(shared.route)
            app.gps.at(at(0, 1_000))
            await("the first fix") { NavigationService.liveTick.value?.latitude?.let { abs(it - at(0, 1_000).latitude) < 1e-5 } == true }
            assertEquals(expected.toDouble(), checkNotNull(left()).toDouble(), 30.0)
            app.gps.at(at(0, 0))
            // The half before the restart counts.
            if (file != null) await("the arrival") { NavigationService.liveTick.value?.state == SessionState.ARRIVED }
            tap("End ride")
            await("the ride to end") { !NavigationService.isRunning.value }
        }
    }

    @Test
    fun `ending the directions to plan another place keeps the rider in the group`() {
        startRide(route.copy(groupRouteId = "group-1"))
        deliver(Intent(app, NavigationService::class.java).setAction(NavigationService.ACTION_STOP).putExtra(NavigationService.EXTRA_STAYS_IN_GROUP, true))
        await("the ride to end") { !NavigationService.isRunning.value }
        assertEquals(listOf("started group-1"), app.group.told)
    }

    @Test
    fun `End ride at the destination counts as arrived`() {
        arriveInGroup()
        tap("End ride")
        await("the ride to end") { !NavigationService.isRunning.value }
        assertEquals(listOf("started group-1", "arrived group-1"), app.group.told)
    }

    private fun arriveInGroup() {
        startRide(route.copy(groupRouteId = "group-1"))
        for (point in route.geometry) {
            app.gps.at(point)
            await("the rider to move") { NavigationService.liveTick.value?.latitude == point.latitude }
        }
        app.gps.at(end, speedMps = 0.0)
        await("the arrival") { NavigationService.liveTick.value?.state == SessionState.ARRIVED }
    }

    @Test
    fun `planning something else at the destination counts as arrived too`() {
        arriveInGroup()
        deliver(Intent(app, NavigationService::class.java).setAction(NavigationService.ACTION_STOP).putExtra(NavigationService.EXTRA_STAYS_IN_GROUP, true))
        await("the ride to end") { !NavigationService.isRunning.value }
        assertEquals(listOf("started group-1", "arrived group-1"), app.group.told)
    }

    // No End ride here, so only the end of the service itself forgets the route.
    @Test
    fun `directions that stop by themselves forget the shared route`() {
        startRide(route.copy(groupRouteId = "group-1"))
        app.gps.at(start)
        await("the ride to begin") { NavigationService.liveTick.value != null }
        fun groupRouteId() = ReflectionHelpers.getField<String?>(controller.get(), "groupRouteId")
        assertEquals("group-1", groupRouteId())
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        app.gps.at(route.geometry[1])
        await("the ride to end") { !NavigationService.isRunning.value }
        assertNull(groupRouteId())
        assertEquals("the rider can start again", listOf("started group-1"), app.group.told)
    }

    // Live positions

    private val shared = sharedRoute(road(0 to 0, 0 to 3_000))
    private val ongoingLines get() = ongoing?.extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.lines()
    private val ongoingNote get() = ongoing?.extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()

    // A ride with 5 others that sees where this rider is.
    private fun shareRide(isLive: Boolean = true): SharedRide {
        val group = SharedRide(shared, SystemClock::elapsedRealtime)
        app.group.plan = GroupPlan(shared, isRiding = true, stops = emptyList())
        app.group.positions = group.positions
        group.know(group.ride.copy(agreesToPositions = isLive))
        group.connect()
        startRide(shared.route)
        return group
    }

    private fun rideTo(north: Int, speedMps: Double = 10.0) {
        app.gps.at(at(0, north), speedMps)
        await("the rider to be at $north") { NavigationService.liveTick.value?.latitude?.let { abs(it - at(0, north).latitude) < 1e-5 } == true }
        idleFor(1_000)
    }

    @Test
    fun `the notification says that the group sees this rider, from the start until they leave`() {
        val group = shareRide()
        assertEquals("before the first position", "Location sharing is on", ongoingNote)
        assertEquals(listOf("End ride", "Leave group"), ongoing?.buttons)
        rideTo(100)
        assertEquals(1, group.out.size)
        assertEquals("Sharing location with 5 riders", ongoingNote)
        assertEquals("Sharing location with 5 riders", ongoingLines?.first())
        assertTrue("Ending the ride also leaves the group." in ongoingLines.orEmpty())

        group.disconnect()
        idleFor(1_000)
        assertEquals("Location sharing is on, no connection", ongoingNote)
        assertEquals(listOf("End ride", "Leave group"), ongoing?.buttons)
        rideTo(200)
        assertEquals("Location sharing is on, no connection", ongoingNote)
        assertEquals(1, group.out.size)

        group.connect()
        idleFor(1_000)
        assertEquals("Sharing location with 5 riders", ongoingNote)
        assertEquals(2, group.out.size)
        group.knowOthers(1)
        idleFor(1_000)
        assertEquals("Sharing location with 1 rider", ongoingNote)
        group.knowOthers(0)
        idleFor(1_000)
        assertEquals("nobody to send to, but the next one who joins gets it", "Location sharing is on", ongoingNote)
        group.know()

        tap("Leave group")
        assertEquals(listOf("End ride"), ongoing?.buttons)
        assertNull(ongoingLines)
        assertFalse(ongoingNote.orEmpty().contains("haring"))
    }

    @Test
    fun `a new language stays when only the sharing changes`() {
        val group = shareRide()
        val english = ongoing?.title
        RuntimeEnvironment.setQualifiers("+de")
        controller.get().onConfigurationChanged(app.resources.configuration)
        val german = ongoing?.title
        assertNotEquals(english, german)
        group.disconnect()
        idleFor(1_000)
        assertEquals(german, ongoing?.title)
    }

    @Test
    fun `Leave group works at speed and without a signal, and the directions go on`() {
        val group = shareRide()
        rideTo(100, speedMps = 30.0)
        group.disconnect()
        tap("Leave group")
        assertEquals(listOf("started ${shared.route.routeId}", "ended ${shared.route.routeId}"), app.group.told)
        assertNull(group.positions.sharing.value)
        assertTrue(NavigationService.isRunning.value)
        val sent = group.out.size
        group.connect()
        rideTo(400, speedMps = 30.0)
        idleFor(60_000)
        assertEquals(sent, group.out.size)
        // The place in the group is already given up.
        tap("End ride")
        await("the ride to end") { !NavigationService.isRunning.value }
        assertEquals(2, app.group.told.size)
    }

    @Test
    fun `End ride tells the group nothing more, and at the destination one last thing`() {
        for (arrives in listOf(false, true)) {
            app.group.told.clear()
            val group = shareRide()
            rideTo(100)
            if (arrives) {
                for (north in 200..3_000 step 100) rideTo(north)
                await("the arrival") { NavigationService.liveTick.value?.state == SessionState.ARRIVED }
                idleFor(1_000)
                assertFalse("End ride does not leave the group here", ongoingLines.orEmpty().any { it.contains("leaves the group") })
                assertEquals(listOf("End ride", "Leave group"), ongoing?.buttons)
            }
            val sent = group.out.size
            tap("End ride")
            assertNull(group.positions.sharing.value)
            assertEquals(if (arrives) sent + 1 else sent, group.out.size)
            assertEquals(arrives, group.out.last().position.hasArrived)
            assertEquals(if (arrives) "arrived" else "ended", app.group.told.last().substringBefore(' '))
            await("the ride to end") { !NavigationService.isRunning.value }
        }
    }

    @Test
    fun `the notification stops saying it when the leader ends the ride`() {
        val group = shareRide()
        rideTo(100)
        assertEquals("Sharing location with 5 riders", ongoingNote)
        group.know(null)
        idleFor(1_000)
        assertEquals(listOf("End ride"), ongoing?.buttons)
        assertFalse(ongoingNote.orEmpty().contains("haring"))
    }

    @Test
    fun `planning another place keeps the place in the group and shares nothing`() {
        val group = shareRide()
        rideTo(100)
        deliver(Intent(app, NavigationService::class.java).setAction(NavigationService.ACTION_STOP).putExtra(NavigationService.EXTRA_STAYS_IN_GROUP, true))
        assertNull(group.positions.sharing.value)
        assertEquals(1, app.group.told.size)
    }

    @Test
    fun `without precise location the group gets nothing more`() {
        val group = shareRide()
        rideTo(100)
        assertEquals("Sharing location with 5 riders", ongoingNote)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        // Also when Android sends no more positions, and the notification says so within moments.
        idleFor(1_000)
        assertFalse(ongoingNote.orEmpty().contains("haring"))
        idleFor(60_000)
        assertNull(group.positions.sharing.value)
        assertFalse(ongoingNote.orEmpty().contains("haring"))
        assertEquals(1, group.out.size)
    }

    @Test
    fun `the watch shows the others with each tick until this rider leaves`() {
        app.group.riders.value = listOf(RiderPin(3, at(0, 500), "J"))
        shareRide()
        rideTo(100)
        await("the others on the watch") { app.watch.riders.any { it.second.riders.singleOrNull()?.mark == "J" } }
        val ticksBefore = app.watch.riders.last().first
        rideTo(200)
        await("them again") { app.watch.riders.last().first > ticksBefore }
        assertEquals(app.watch.ticks.last().sessionId, app.watch.riders.last().second.sessionId)

        tap("Leave group")
        assertEquals("at once", emptyList<WatchRider>(), app.watch.riders.last().second.riders)
        val sent = app.watch.riders.size
        rideTo(400)
        idleFor(10_000)
        assertEquals(sent, app.watch.riders.size)
    }

    @Test
    fun `a ride without a group tells the watch of nobody`() {
        app.group.riders.value = listOf(RiderPin(3, at(0, 500), "J"))
        startRide()
        rideTo(100)
        assertEquals(0, app.watch.riders.size)
    }

    @Test
    fun `a late Leave group tap starts nothing`() {
        deliver(Intent(app, NavigationService::class.java).setAction(NavigationService.ACTION_LEAVE_GROUP))
        assertTrue(stopped)
        assertNull(ongoing)
        assertEquals(emptyList<String>(), app.group.told)
    }

    @Test
    fun `a rider who shares nothing notices nothing`() {
        // The time of arrival follows the real clock, which can reach the next minute between two rides.
        fun shown() = ongoing?.run { listOf(title, ongoingNote?.replace(Regex("\\d+:\\d\\d.*"), "a time"), ongoingLines, buttons, extras.getString(Notification.EXTRA_TEMPLATE), extras.getInt(Notification.EXTRA_PROGRESS)) }
        val rides = listOf<() -> Unit>(
            { startRide(shared.route.copy(groupRouteId = null)) },
            { startRide(shared.route) },
            { shareRide(isLive = false) },
        ).map { start ->
            val requests = app.gps.requests.size
            // The fake one repeats its last position to a new listener.
            app.gps.at(at(0, 50))
            start()
            val steps = listOf(50, 100, 200).map { north -> rideTo(north).let { shown() } }
            tap("End ride")
            await("the ride to end") { !NavigationService.isRunning.value }
            steps to app.gps.requests.drop(requests)
        }
        assertEquals(rides[0], rides[1])
        assertEquals(rides[0], rides[2])
        assertEquals(listOf(1_000L), rides[0].second)
        assertEquals(listOf("End ride"), rides[0].first[1]?.get(3))
    }

    @Test
    fun `a guest without Pro keeps the style of the shared route`() {
        val screen = screen()
        val curvy = route.copy(rideStyle = RideStyle.CURVY)
        assertFalse(screen.replanIfUnavailable(curvy.copy(groupRouteId = "group-1")))
        assertTrue(screen.replanIfUnavailable(curvy))
    }

    @Test
    fun `an ordinary ride tells the group nothing`() {
        startRide()
        tap("End ride")
        await("the ride to end") { !NavigationService.isRunning.value }
        assertEquals(emptyList<String>(), app.group.told)
    }

    @Test
    fun `a late End ride tap keeps the route of a ride about to start`() {
        val pendingStart = startIntent()

        deliver(Intent(app, NavigationService::class.java).setAction(NavigationService.ACTION_STOP))

        assertNotNull(savedRoute)
        deliver(pendingStart)
        assertTrue(NavigationService.isRunning.value)
    }

    @Test
    fun `without location permission a ride does not start`() {
        val intent = startIntent()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        deliver(intent)

        assertFalse(NavigationService.isRunning.value)
        assertTrue(stopped)
        assertNull(savedRoute)
        assertEquals("Fine location permission required", NavigationService.statusSummary.value)
    }

    @Test
    fun `losing location permission during a ride ends it`() {
        startRide()
        app.gps.at(start)
        await("the ride to begin") { NavigationService.liveTick.value != null }

        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        app.gps.at(route.geometry[1])

        await("the ride to end") { !NavigationService.isRunning.value }
        assertNull(savedRoute)
    }

    @Test
    fun `Mute and Unmute change the button on the notification`() {
        startRide(voice = true)
        assertEquals(listOf("End ride", "Mute"), ongoing?.buttons)

        tap("Mute")
        assertEquals(listOf("End ride", "Unmute"), ongoing?.buttons)

        tap("Unmute")
        assertEquals(listOf("End ride", "Mute"), ongoing?.buttons)
    }

    @Test
    fun `a ride without spoken directions has no Mute button`() {
        startRide()
        assertEquals(listOf("End ride"), ongoing?.buttons)
    }

    @Test
    fun nextTurnChangesLanguageWithoutAnotherGpsFix() {
        startRide()
        app.gps.at(start)
        await("the first turn") { ongoing?.title?.contains("right", ignoreCase = true) == true }
        val tick = NavigationService.liveTick.value!!
        for (tag in listOf("de", "ta")) {
            val locale = Locale.forLanguageTag(tag)
            val localized = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocale(locale)
            })
            val expected = localized.getString(
                R.string.nav_status_next_turn,
                localized.getString(R.string.maneuver_turn_right),
                RideHudFormat.distance(localized, tick.distanceToManeuverMeters, tick.unitSystem),
                tick.roadName ?: localized.getString(R.string.nav_status_default_route),
            )
            NavigationService.refreshForLocale(localized)
            assertEquals(expected, NavigationService.statusSummary.value)
            assertEquals(expected, NavigationService.statusSummaryText.value.resolve(localized))
        }
    }

    @Test
    fun `a dismissed notification returns at the next turn, not before`() {
        startRide()
        app.gps.at(start)
        await("the first turn") { ongoing?.title?.contains("right", ignoreCase = true) == true }

        val manager = app.getSystemService(NotificationManager::class.java)
        val dismissed = ongoing!!.deleteIntent
        manager.cancel(RideNotifications.ONGOING_ID)
        dismissed.send()
        deliver(shadowOf(app).nextStartedService)

        controller.get().onConfigurationChanged(Configuration(app.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
        })
        assertNull(ongoing)

        val closer = GeoPoint(13.0590, 80.2540)
        app.gps.at(closer)
        await("the rider to move") { NavigationService.liveTick.value?.latitude == closer.latitude }
        assertNull(ongoing)

        app.gps.at(GeoPoint(13.0604, 80.2560))
        await("the notification to return") { ongoing != null }
    }

    @Test
    fun `leaving the route brings a new one that is saved and shown`() {
        startRide()
        app.gps.at(start)
        await("the ride to begin") { NavigationService.liveTick.value != null }

        app.gps.at(farAway)
        await("the ride to be off the route") { NavigationService.liveTick.value?.state == SessionState.OFF_ROUTE }
        assertTrue(app.routing.requestedStops.isEmpty())
        idleFor(RideRerouter.REROUTE_AFTER_MS + 1_000)
        app.gps.at(GeoPoint(13.0701, 80.2401))

        await("the new route") { NavigationService.activeRoute.value?.routeId == "new-1" }
        assertEquals("new-1", savedRoute?.routeId)
        assertEquals(2, savedRoute?.routeRevision)
    }

    @Test
    fun `Skip stop drops the next stop, and says so when it cannot`() {
        startRide(route.copy(stops = listOf(RouteStop(route.geometry[1], "Cafe"), RouteStop(farAway, "Fuel"))))
        app.gps.at(start)
        await("the next stop") { NavigationService.nextStop.value == "Cafe" }

        skipStop()
        await("the stop to be gone") { NavigationService.activeRoute.value?.stops?.map { it.label } == listOf("Fuel") }
        assertEquals(listOf("Fuel"), savedRoute?.stops?.map { it.label })
        app.gps.at(start)
        await("the stop after it") { NavigationService.nextStop.value == "Fuel" }

        app.routing.fails = true
        val notices = CopyOnWriteArrayList<String>()
        val listening = Thread { runBlocking { notices += NavigationService.notices.first() } }.apply { start() }
        await("a listener") { listening.state == Thread.State.WAITING || listening.state == Thread.State.TIMED_WAITING }
        skipStop()
        await("the reason") { notices.isNotEmpty() }
        assertEquals("Could not skip Fuel. No road there.", notices.single())
        assertEquals(listOf("Fuel"), NavigationService.activeRoute.value?.stops?.map { it.label })
    }

    @Test
    fun `a stop the rider has been to is no longer part of the ride on screen`() {
        val cafe = route.maneuvers[0].copy(maneuverType = ManeuverType.ARRIVE)
        startRide(route.copy(maneuvers = listOf(cafe, route.maneuvers[1]), stops = listOf(RouteStop(cafe.location, "Cafe"))))
        val screen = RideHudAppViewModel(app)
        app.gps.at(start)
        await("the stop on screen") { screen.rideRoute.value?.stops?.map { it.label } == listOf("Cafe") }

        app.gps.at(cafe.location)

        await("the stop to be done") { screen.rideRoute.value?.stops?.isEmpty() == true }
        assertEquals(route.geometry, screen.rideRoute.value?.geometry)
    }

    @Test
    fun `positions that come faster than the phone reads them end with the last one`() {
        val cafe = route.maneuvers[0].copy(maneuverType = ManeuverType.ARRIVE)
        startRide(route.copy(maneuvers = listOf(cafe, route.maneuvers[1]), stops = listOf(RouteStop(cafe.location, "Cafe"))))

        repeat(20) { app.gps.at(start) }
        app.gps.at(cafe.location)

        await("the last position") { NavigationService.rideLeft.value?.stops?.isEmpty() == true }
    }

    @Test
    fun `the app can be opened while the ride is already moving`() {
        startRide()
        ride(speedMps = 10.0)
        // A crash in the screen's own coroutines closes the app, but a test only sees it here.
        val main = Thread.currentThread()
        val before = main.uncaughtExceptionHandler
        var crash: Throwable? = null
        main.setUncaughtExceptionHandler { _, thrown -> crash = thrown }

        val screen = try {
            screen()
        } finally {
            main.uncaughtExceptionHandler = before
        }

        assertNull(crash)
        assertTrue(screen.isMotionLocked.value)
        assertNull(screen.place.value)
    }

    @Test
    fun `a nearby button at speed leaves the ride bar and the map alone`() {
        startRide()
        val screen = screen()
        ride(speedMps = 10.0)
        await("the motion lock") { screen.isMotionLocked.value }

        val prompts = lockedPromptsFrom(screen) { screen.openNearby(NearbyPlace.FUEL) }

        assertNull(screen.nearby.value)
        assertEquals(1, prompts)
    }

    @Test
    fun `free roam and moving without a ride do not lock search, places, nearby or shares`() {
        val screen = screen()
        val shared = SharedLocation.Place(SharedPoint(farAway, "Cafe"))

        // Moving without a ride (e.g. passenger on a bus).
        app.gps.at(start, speedMps = 14.0)
        await("moving idle fix") { screen.currentFix.value?.speedMetersPerSecond == 14.0 }
        assertFalse(screen.isNavigating.value)
        assertFalse(screen.isMotionLocked.value)

        screen.search("Marina")
        idleFor(1_000)
        await("search results while moving without a ride") { screen.search.value.results.isNotEmpty() }
        screen.openSaved(farAway, "Cafe")
        assertEquals("Cafe", screen.place.value?.name)
        assertNull("openSaved opens the place sheet instead of planning directly", screen.plan.value.destination)
        screen.openNearby(NearbyPlace.FUEL)
        await("nearby search while moving without a ride") { screen.nearby.value?.isSearching == false }
        assertEquals(NearbyPlace.FUEL, screen.nearby.value?.kind)
        assertEquals(IncomingStep.OPEN, incomingStep(shared, locked = screen.isMotionLocked.value, navigating = screen.isNavigating.value))

        // Free roam at speed is also not navigating.
        screen.closeNearby()
        screen.clearSearch()
        startFreeRoam()
        ride(speedMps = 14.0)
        assertTrue(screen.isFreeRoamActive.value)
        assertFalse(screen.isNavigating.value)
        assertFalse(screen.isMotionLocked.value)

        screen.search("Marina")
        idleFor(1_000)
        await("search results in free roam") { screen.search.value.results.isNotEmpty() }
        screen.openPlace(SelectedPlace("Cafe", farAway))
        assertEquals("Cafe", screen.place.value?.name)
        screen.openNearby(NearbyPlace.FUEL)
        await("nearby search in free roam") { screen.nearby.value?.isSearching == false }
        assertEquals(IncomingStep.OPEN, incomingStep(shared, locked = screen.isMotionLocked.value, navigating = screen.isNavigating.value))
    }

    @Test
    fun `navigation locks at 8 kmh, ignores empty map taps, and unlocks for a passenger or when disabled`() {
        startRide()
        val screen = screen()
        val shared = SharedLocation.Place(SharedPoint(farAway, "Cafe"))

        // Below 8 km/h: not locked (2.0 m/s = 7 km/h).
        ride(speedMps = 0.0)
        assertFalse(screen.isMotionLocked.value)
        // Prepare a pasted coordinate result before accelerating so openSearchResult's shared-link branch is exercised while locked.
        screen.search("13.0700, 80.2400")
        val pastedShared = screen.search.value.results.single()
        ride(speedMps = 2.0)
        assertFalse(screen.isMotionLocked.value)

        // At 8 km/h and faster: locked (2.3 m/s = 8 km/h).
        ride(speedMps = 2.3)
        await("lock at 8 km/h") { screen.isMotionLocked.value }
        ride(speedMps = 10.0)
        assertTrue(screen.isMotionLocked.value)

        val tappedPlace = TappedPlace(TapSource.POI, farAway, name = "Cafe", kind = "cafe")
        assertEquals(1, lockedPromptsFrom(screen) { screen.onMapTap(MapTap(farAway, tappedPlace), emptyList()) })
        assertEquals(0, lockedPromptsFrom(screen) { screen.onMapTap(MapTap(farAway, place = null), emptyList()) })
        assertEquals(1, lockedPromptsFrom(screen) { screen.onMapLongPress(MapTap(farAway)) })
        assertEquals(1, lockedPromptsFrom(screen) { screen.search("Marina") })
        assertEquals(1, lockedPromptsFrom(screen) { screen.openSaved(farAway, "Cafe") })
        assertEquals(1, lockedPromptsFrom(screen) { screen.planRouteTo(farAway, "Cafe") })
        assertEquals(1, lockedPromptsFrom(screen) { screen.openSearchResult(pastedShared) })
        assertNull(screen.place.value)
        assertNull(screen.plan.value.destination)
        assertNull("pasted share in openSearchResult must not stop the ride while locked", shadowOf(app).nextStartedService)
        assertEquals(IncomingStep.WAIT_UNTIL_STOPPED, incomingStep(shared, locked = screen.isMotionLocked.value, navigating = screen.isNavigating.value))

        // Confirming passenger unlocks everything for this ride immediately.
        screen.setPassengerUnlocked(true)
        await("passenger unlock") { screen.isPassengerUnlocked.value && !screen.isMotionLocked.value }
        assertEquals(IncomingStep.ASK_ABOUT_RIDE, incomingStep(shared, locked = screen.isMotionLocked.value, navigating = screen.isNavigating.value))
        screen.openPlace(SelectedPlace("Cafe", farAway))
        assertEquals("Cafe", screen.place.value?.name)

        // Turning the setting off keeps it unlocked even without passenger mode.
        screen.setPassengerUnlocked(false)
        await("re-locked") { screen.isMotionLocked.value }
        runBlocking { app.container.settingsRepository.setMotionLockout(false) }
        await("unlocked by setting") { !screen.isMotionLocked.value }
    }

    @Test
    fun `passenger choice survives a reroute and an added stop, and clears on ride end or a new ride`() {
        startRide()
        val screen = screen()
        ride(speedMps = 10.0)
        await("lock") { screen.isMotionLocked.value }

        screen.setPassengerUnlocked(true)
        await("passenger unlock") { screen.isPassengerUnlocked.value && !screen.isMotionLocked.value }

        // Adding a stop keeps passenger mode.
        NavigationService.addStop(app, RouteStop(farAway, "Fuel"))
        deliver(shadowOf(app).nextStartedService)
        await("stop added") { NavigationService.activeRoute.value?.stops?.map { it.label } == listOf("Fuel") }
        assertTrue(screen.isPassengerUnlocked.value)
        assertFalse(screen.isMotionLocked.value)

        // Rerouting keeps passenger mode.
        app.gps.at(farAway, speedMps = 10.0)
        await("off route") { NavigationService.liveTick.value?.state == SessionState.OFF_ROUTE }
        idleFor(RideRerouter.REROUTE_AFTER_MS + 1_000)
        app.gps.at(GeoPoint(13.0701, 80.2401), speedMps = 10.0)
        await("rerouted") { NavigationService.activeRoute.value?.routeId == "new-2" }
        assertTrue(screen.isPassengerUnlocked.value)
        assertFalse(screen.isMotionLocked.value)

        // A new ride clears passenger mode.
        startRide()
        await("cleared for new ride") { !screen.isPassengerUnlocked.value }
        ride(speedMps = 10.0)
        await("locked again on new ride") { screen.isMotionLocked.value }

        // Ending a ride (even back to free roam) clears passenger mode, and it cannot be armed while idle.
        screen.setPassengerUnlocked(true)
        await("passenger unlock again") { screen.isPassengerUnlocked.value }
        runBlocking { app.container.settingsRepository.setWatchFreeRoamMap(true) }
        tap("End ride")
        await("free roam after ride") { NavigationService.isFreeRoam.value }
        assertFalse(screen.isPassengerUnlocked.value)
        screen.setPassengerUnlocked(true)
        assertFalse(screen.isPassengerUnlocked.value)
    }

    @Test
    fun `switching passenger off while moving locks again and closes open sheets, while Save and Share finish for a passenger`() {
        startRide()
        val screen = screen()
        ride(speedMps = 0.0)
        screen.setPassengerUnlocked(true)
        await("passenger unlock") { screen.isPassengerUnlocked.value }

        // Save or Share lookup on an online place finishes when a confirmed passenger sets off.
        app.onlinePlaces.answer = CompletableDeferred()
        screen.openSearchResult(SearchResult("1", "Cafe", "Cafe", null))
        var located: SelectedPlace? = null
        screen.withLocatedPlace { located = it }
        await("lookup") { app.onlinePlaces.lookups == 1 }
        ride(speedMps = 10.0)
        assertNotNull("passenger keeps the open place while moving", screen.place.value)
        app.onlinePlaces.answer.complete(Result.success(farAway))
        await("Save/Share callback finished") { located?.point == farAway }

        // Nearby sheet stays open while moving as a passenger, then closes when passenger mode turns off.
        screen.openNearby(NearbyPlace.FUEL)
        await("nearby open while passenger") { screen.nearby.value != null }
        screen.setPassengerUnlocked(false)
        await("locked again") { screen.isMotionLocked.value }
        assertNull(screen.place.value)
        assertNull(screen.nearby.value)
    }

    @Test
    fun `voice, dim view, Skip stop and End ride still work while locked`() {
        startRide(route.copy(stops = listOf(RouteStop(route.geometry[1], "Cafe"))))
        val screen = screen()
        ride(speedMps = 10.0)
        await("lock") { screen.isMotionLocked.value }
        await("next stop") { NavigationService.nextStop.value == "Cafe" }

        screen.toggleVoice()
        deliver(shadowOf(app).nextStartedService)
        assertTrue(NavigationService.voiceOn.value)

        screen.enterBatterySaver()
        await("dim view on") { screen.batterySaverActive.value }
        screen.exitBatterySaver()
        await("dim view off") { !screen.batterySaverActive.value }

        screen.skipStop()
        deliver(shadowOf(app).nextStartedService)
        await("stop skipped") { NavigationService.activeRoute.value?.stops?.isEmpty() == true }

        screen.stopRide()
        deliver(shadowOf(app).nextStartedService)
        await("ride ended") { !NavigationService.isRunning.value }
    }

    @Test
    fun `download prompt stays hidden while moving without a ride or in free roam`() {
        val screen = screen()
        watching += Job()
        CoroutineScope(Dispatchers.Main + watching.last()).launch { screen.riderMoving.collect {} }
        shadowOf(Looper.getMainLooper()).idle()

        app.gps.at(start, speedMps = 0.0)
        await("parked") { !screen.riderMoving.value }

        app.gps.at(start, speedMps = 14.0)
        await("moving without a ride") { screen.riderMoving.value }
        assertFalse(screen.isMotionLocked.value)

        startFreeRoam()
        ride(speedMps = 14.0)
        // Even without an idle fix stream, free-roam speed keeps riderMoving true so the prompt stays away.
        screen.onLocationPermission(false)
        await("idle fix cleared") { screen.currentFix.value == null }
        assertTrue(screen.riderMoving.value)
        assertFalse(screen.isMotionLocked.value)
    }

    @Test
    fun `Go here instead ends the ride only once the new route is there`() {
        startRide()
        val screen = screen()
        ride(speedMps = 0.0)
        app.routing.fails = true
        screen.openPlace(SelectedPlace("Cafe", farAway))
        screen.goToPlaceInstead()
        await("the failed route") { app.routing.requestedStops.size == 1 && screen.plan.value.destination == null }
        assertNull("the ride goes on", shadowOf(app).nextStartedService)

        app.routing.fails = false
        screen.openPlace(SelectedPlace("Cafe", farAway))
        screen.goToPlaceInstead()
        await("the new route") { screen.plan.value.route != null }
        deliver(shadowOf(app).nextStartedService)
        await("the ride to end") { !NavigationService.isRunning.value }
        assertEquals("Cafe", screen.plan.value.label)
    }

    @Test
    fun `without a position Go here instead leaves the ride alone`() {
        startRide()
        val screen = screen()
        screen.openPlace(SelectedPlace("Cafe", farAway))

        val said = saidBy(screen, skip = 1) { screen.goToPlaceInstead() }

        assertEquals("No route found to Cafe. Your ride goes on.", said)
        assertNull(screen.plan.value.destination)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `a rider who sets off before the new route is there keeps the ride`() = keepsTheRide { }

    @Test
    fun `stopping again before the new route is there keeps the ride too`() = keepsTheRide { ride(speedMps = 0.0) }

    @Test
    fun `setting off keeps the ride with the motion lockout off`() {
        runBlocking { app.container.settingsRepository.setMotionLockout(false) }
        keepsTheRide { }
    }

    @Test
    fun `setting off during a lookup keeps the ride with the motion lockout off`() {
        runBlocking { app.container.settingsRepository.setMotionLockout(false) }
        startRide()
        val screen = screen()
        ride(speedMps = 0.0)
        await("the setting") { !screen.settings.value.motionLockout }
        screen.openSearchResult(SearchResult("1", "Cafe", "Cafe", null))
        screen.goToPlaceInstead()
        await("the lookup") { app.onlinePlaces.lookups == 1 }

        ride(speedMps = 10.0)
        ride(speedMps = 0.0)
        val said = saidBy(screen) { app.onlinePlaces.answer.complete(Result.success(farAway)) }

        assertEquals("You set off, so your ride goes on.", said)
        assertTrue(app.routing.requestedStops.isEmpty())
        assertNull(shadowOf(app).nextStartedService)
    }

    private fun keepsTheRide(then: () -> Unit) {
        startRide()
        val screen = screen()
        ride(speedMps = 0.0)
        app.routing.pause = CompletableDeferred()
        screen.openPlace(SelectedPlace("Cafe", farAway))
        screen.goToPlaceInstead()
        await("the request") { app.routing.requestedStops.size == 1 }

        ride(speedMps = 10.0)
        then()
        app.routing.pause!!.complete(Unit)

        await("the change to be dropped") { screen.plan.value.destination == null }
        assertNull(shadowOf(app).nextStartedService)
        assertTrue(NavigationService.isRunning.value)
    }

    @Test
    fun `a rider who sets off during a lookup gets the stop they added, but not a new destination`() {
        startRide()
        val screen = screen()
        fun lookUp(action: () -> Unit) {
            ride(speedMps = 0.0)
            await("the rider to stop") { !screen.isMotionLocked.value }
            val before = app.onlinePlaces.lookups
            app.onlinePlaces.answer = CompletableDeferred()
            screen.openSearchResult(SearchResult("1", "Cafe", "Cafe", null))
            action()
            await("the lookup") { app.onlinePlaces.lookups == before + 1 }
            ride(speedMps = 10.0)
            await("the sheet to close") { screen.place.value == null }
            app.onlinePlaces.answer.complete(Result.success(farAway))
            shadowOf(Looper.getMainLooper()).idle()
        }

        lookUp(screen::goToPlaceInstead)
        assertTrue(app.routing.requestedStops.isEmpty())
        assertNull(shadowOf(app).nextStartedService)

        lookUp(screen::addPlaceAsStop)
        assertEquals(NavigationService.ACTION_ADD_STOP, shadowOf(app).nextStartedService?.action)
    }

    @Test
    fun `a stop found online that is already on the trip is not added again`() {
        val screen = screen()
        app.gps.at(start, speedMps = 0.0)
        screen.planRouteTo(farAway, "Beach")
        await("the route") { screen.plan.value.route != null }
        val planned = screen.plan.value

        screen.chooseStop(true)
        app.onlinePlaces.answer.complete(Result.success(farAway))
        val said = saidBy(screen) { screen.openSearchResult(SearchResult("1", "Beach", "Beach", null)) }

        assertEquals("Beach is already on this trip.", said)
        await("the route to come back") { screen.plan.value == planned }
        assertEquals(1, app.routing.requestedStops.size)
    }

    @Test
    fun `leaving a search result on the map does not fill the next search`() {
        val screen = screen()
        screen.search("Marina")
        idleFor(1_000)
        await("results") { screen.search.value.results.isNotEmpty() }

        screen.openSearchResult(screen.search.value.results.first())
        screen.closePlace()
        assertEquals("Back shows them again", "Marina", screen.search.value.query)

        screen.openSearchResult(screen.search.value.results.first())
        screen.onMapTap(MapTap(farAway), emptyList())
        assertNull(screen.place.value)
        assertEquals("", screen.search.value.query)
    }

    @Test
    fun `a new route shows all its stops until its first position`() {
        val stops = listOf(RouteStop(start, "Cafe"), RouteStop(end, "Fuel"))
        val ride = route.copy(stops = stops)
        assertEquals(stops, null.on(ride).stops)
        assertEquals(RideLeft(ride.routeId, null, stops), RideLeft("old", 900, emptyList()).on(ride))
        assertEquals(400 to stops.drop(1), RideLeft(ride.routeId, 400, stops.drop(1)).on(ride).let { it.meters to it.stops })
    }

    // The next turn of this U-shaped road is 3 km away in a straight line and 13 km by road.
    @Test
    fun `parking beside the road keeps the distance still to ride`() {
        val road = listOf(GeoPoint(13.00, 80.20), GeoPoint(13.05, 80.20), GeoPoint(13.05, 80.23), GeoPoint(13.00, 80.23))
        startRide(route.copy(geometry = road, maneuvers = listOf(route.maneuvers.last().copy(location = road.last(), distanceFromStartMeters = 14_000))))
        app.gps.at(GeoPoint(13.002, 80.20))
        await("the ride to begin") { NavigationService.rideLeft.value?.meters != null }
        val left = NavigationService.rideLeft.value!!.meters!!
        assertTrue("$left", left > 13_000)

        app.gps.at(GeoPoint(13.002, 80.1994), speedMps = 0.0)
        await("the rider to be off the route") { NavigationService.liveTick.value?.state == SessionState.OFF_ROUTE }
        assertTrue("${NavigationService.liveTick.value}", NavigationService.liveTick.value!!.remainingDistanceMeters!! < 4_000)
        assertEquals(left, NavigationService.rideLeft.value?.meters)
    }

    @Test
    fun `adding a stop to a replay says why nothing changed`() {
        startRide(live = false)
        val notices = CopyOnWriteArrayList<String>()
        val listening = Thread { runBlocking { notices += NavigationService.notices.first() } }.apply { start() }
        await("a listener") { listening.state == Thread.State.WAITING || listening.state == Thread.State.TIMED_WAITING }

        NavigationService.addStop(app, RouteStop(farAway, "Fuel"))
        deliver(shadowOf(app).nextStartedService)

        await("the reason") { notices.isNotEmpty() }
        assertEquals("A replay keeps its own route, so it cannot take a new stop.", notices.single())
    }

    @Test
    fun `a ride ends itself 30 seconds after arriving and leaves an arrival notification`() {
        startRide()
        arrive()

        idleFor(ArrivalCountdown.LINGER_MS - 2_000)
        assertTrue(NavigationService.isRunning.value)

        idleFor(4_000)
        await("the ride to end") { !NavigationService.isRunning.value }
        assertTrue(notifications.allNotifications.any { it.title == "You have arrived" })
        assertNull(savedRoute)
    }

    @Test
    fun `riding away after arriving keeps the ride going, even at a red light`() {
        startRide()
        arrive()

        app.gps.at(farAway)
        await("the rider to leave") { NavigationService.liveTick.value?.state == SessionState.OFF_ROUTE }
        app.gps.at(farAway, speedMps = 0.0)
        await("the rider to stop") { NavigationService.currentSpeedKmh.value == 0 }
        idleFor(ArrivalCountdown.LINGER_MS + 2_000)

        // Posted at once when the countdown ends, before the ride itself is closed.
        assertFalse(notifications.allNotifications.any { it.title == "You have arrived" })
        assertTrue(NavigationService.isRunning.value)
    }

    @Test
    fun `walking away from the parked bike still ends the ride`() {
        startRide()
        arrive()

        app.gps.at(farAway, speedMps = 1.0)
        await("the walk") { app.watch.ticks.last().speedKmh == 4 }
        idleFor(ArrivalCountdown.LINGER_MS + 2_000)

        await("the ride to end") { !NavigationService.isRunning.value }
    }

    @Test
    fun `ending a ride returns to the watch map when the rider has it on`() {
        runBlocking { app.container.settingsRepository.setWatchFreeRoamMap(true) }
        startRide()

        tap("End ride")
        await("the watch map") { NavigationService.isFreeRoam.value }

        assertTrue(NavigationService.isRunning.value)
        assertFalse(stopped)
        assertNull(savedRoute)
        assertEquals("Watch map is on", ongoing?.title)
        assertEquals(listOf("Stop"), ongoing?.buttons)
    }

    @Test
    fun `Stop on the watch map also turns its setting off`() {
        runBlocking { app.container.settingsRepository.setWatchFreeRoamMap(true) }
        startFreeRoam()
        assertTrue(NavigationService.isFreeRoam.value)

        tap("Stop")

        assertFalse(NavigationService.isRunning.value)
        assertTrue(stopped)
        await("the setting") { !runBlocking { app.container.settingsRepository.settings.first() }.watchFreeRoamMap }
    }

    @Test
    fun `a late Stop from the watch map does not end the ride that replaced it`() {
        startFreeRoam()
        val lateStop = ongoing!!.actions.single { it.title == "Stop" }.actionIntent
        startRide()

        lateStop.send()
        deliver(shadowOf(app).nextStartedService)

        assertTrue(NavigationService.isRunning.value)
        assertFalse(NavigationService.isFreeRoam.value)
        assertFalse(stopped)
    }

    @Test
    fun `turning on the watch map leaves a ride alone`() {
        startRide()

        startFreeRoam()

        assertFalse(NavigationService.isFreeRoam.value)
        assertEquals(route.routeId, NavigationService.activeRoute.value?.routeId)
    }

    @Test
    fun `the watch can end the ride it shows, but not a later one`() {
        startRide()
        await("the watch link") { app.watch.isRideListening }

        app.watch.stopRide("an-older-ride")
        await("the refusal") { app.watch.acks.any { !it.accepted } }
        assertTrue(NavigationService.isRunning.value)

        app.watch.stopRide(savedRoute!!.sessionId)
        await("the ride to end") { !NavigationService.isRunning.value }
        assertNull(savedRoute)
    }

    @Test
    fun `changing units in Settings changes the ride`() {
        startRide()
        app.gps.at(start)
        await("kilometres") { NavigationService.liveTick.value?.unitSystem == UnitSystem.METRIC }

        runBlocking { app.container.settingsRepository.setUnitSystem(UnitSystem.IMPERIAL) }

        await("miles") { NavigationService.liveTick.value?.unitSystem == UnitSystem.IMPERIAL }
    }

    private fun screen() = RideHudAppViewModel(app).also {
        it.onLocationPermission(true)
        // The screen always watches these, which keeps them up to date.
        watching += Job()
        CoroutineScope(Dispatchers.Main + watching.last()).launch { it.currentFix.collect {} }
        shadowOf(Looper.getMainLooper()).idle()
        while (shadowOf(app).nextStartedService != null) Unit
    }

    private fun ride(speedMps: Double) {
        app.gps.at(start, speedMps)
        await("the speed") { NavigationService.currentSpeedKmh.value == (speedMps * 3.6).toInt() && NavigationService.liveTick.value != null }
    }

    // The first message after [skip] others.
    private fun saidBy(screen: RideHudAppViewModel, skip: Int = 0, action: () -> Unit): String {
        val said = CopyOnWriteArrayList<String>()
        watching += Job()
        CoroutineScope(Dispatchers.Main + watching.last()).launch { screen.messages.collect { said += it } }
        shadowOf(Looper.getMainLooper()).idle()
        action()
        await("a message") { said.size > skip }
        return said[skip]
    }

    private fun lockedPromptsFrom(screen: RideHudAppViewModel, action: () -> Unit): Int {
        var count = 0
        watching += Job()
        CoroutineScope(Dispatchers.Main + watching.last()).launch { screen.lockedPrompts.collect { count += 1 } }
        shadowOf(Looper.getMainLooper()).idle()
        action()
        shadowOf(Looper.getMainLooper()).idle()
        return count
    }

    private fun startIntent(ride: NavigationRoute = route, voice: Boolean = false, live: Boolean = true): Intent {
        NavigationService.startNavigation(app, ride, ThemeId.PHOSPHOR, UnitSystem.METRIC, hapticsEnabled = true, ttsEnabled = voice, useLiveGps = live)
        return shadowOf(app).nextStartedService
    }

    private fun startRide(ride: NavigationRoute = route, voice: Boolean = false, live: Boolean = true) = deliver(startIntent(ride, voice, live))

    private fun arrive() {
        app.gps.at(start)
        await("the ride to begin") { NavigationService.liveTick.value != null }
        app.gps.at(end, speedMps = 0.0)
        await("arrival") { NavigationService.liveTick.value?.state == SessionState.ARRIVED }
    }

    private fun startFreeRoam() {
        assertTrue(NavigationService.startFreeRoam(app, RiderProfile.MOTORCYCLE, ThemeId.PHOSPHOR, UnitSystem.METRIC, hapticsEnabled = true))
        deliver(shadowOf(app).nextStartedService)
    }

    private fun skipStop() {
        NavigationService.skipStop(app)
        deliver(shadowOf(app).nextStartedService)
    }

    private fun tap(button: String) {
        ongoing!!.actions.single { it.title == button }.actionIntent.send()
        deliver(shadowOf(app).nextStartedService)
    }

    // Robolectric records a started service instead of running it.
    private fun deliver(intent: Intent) {
        controller.get().onStartCommand(intent, 0, ++startId)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    // The service works on background threads too, so give them real time to catch up.
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(5)
        }
    }

    private val Notification.title: String? get() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private val Notification.buttons: List<String> get() = actions.orEmpty().map { it.title.toString() }
}
