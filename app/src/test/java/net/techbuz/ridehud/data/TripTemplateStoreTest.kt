package net.techbuz.ridehud.data

import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.trips.TemplatePlace
import net.techbuz.ridehud.data.trips.TemplateResult
import net.techbuz.ridehud.data.trips.TripTemplate
import net.techbuz.ridehud.data.trips.TripTemplateStore
import net.techbuz.ridehud.data.trips.request
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class TripTemplateStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.root, "templates.json") }
    private var ids = 0
    private var tier = RideHudTier.PRO_LIFETIME

    private var channel = DistributionChannel.PLAY

    private fun access() = EntitlementState(tier, channel, billingAvailable = true)

    private fun TestScope.store() = TripTemplateStore(file, ::access, UnconfinedTestDispatcher(testScheduler)) { "t${ids++}" }

    private val TripTemplateStore.names get() = templates.value.templates.map { it.name }

    private val coast = TripTemplate(
        id = "",
        name = " Coast   road ",
        destination = TemplatePlace(12.6, 80.2, "Mahabalipuram"),
        start = TemplatePlace(13.0, 80.2, "Home"),
        stops = listOf(TemplatePlace(12.9, 80.2, "Coffee"), TemplatePlace(12.8, 80.2)),
        profile = RiderProfile.MOTORCYCLE.name,
        style = RideStyle.CURVY.name,
        avoidTolls = true,
    )

    @Test
    fun everythingTheRiderAskedForSurvivesARestart() = runTest {
        val saved = (store().add(coast) as TemplateResult.Saved).template
        assertEquals(coast.copy(id = "t0", name = "Coast road"), saved)

        val reloaded = store().also { it.load() }
        assertEquals(listOf(saved), reloaded.templates.value.templates)
    }

    @Test
    fun aPlaceThatWasOnlyThePositionStaysMarked() = runTest {
        val store = store()
        store.add(coast.copy(start = TemplatePlace(13.0, 80.2, "Home", wasPosition = true)))
        store.duplicate("t0")
        val reloaded = store().also { it.load() }.templates.value.templates
        assertEquals(listOf(true, true), reloaded.map { it.start!!.wasPosition })
        for (template in reloaded) assertEquals(setOf(GeoPoint(13.0, 80.2)), template.request(access(), RiderProfile.MOTORCYCLE) { "" }.ownPositions)
    }

    @Test
    fun aFileFromBeforePositionsWereMarkedStillOpens() = runTest {
        store().add(coast)
        val old = file.readText().replace(Regex(",\\s*\"wasPosition\"\\s*:\\s*\\w+"), "")
        assertFalse("wasPosition" in old)
        file.writeText(old)
        val template = store().also { it.load() }.templates.value.templates.single()
        assertEquals("Home" to false, template.start!!.let { it.label to it.wasPosition })
        assertEquals(emptySet<GeoPoint>(), template.request(access(), RiderProfile.MOTORCYCLE) { "" }.ownPositions)
    }

    @Test
    fun aCopyGetsItsOwnNameAndNumber() = runTest {
        val store = store()
        store.add(coast)
        store.duplicate("t0")
        store.duplicate("t0")
        store.duplicate("t1")
        assertEquals(listOf("Coast road (4)", "Coast road (3)", "Coast road (2)", "Coast road"), store.names)
        assertEquals(1, store.templates.value.templates.map { it.copy(id = "", name = "") }.distinct().size)

        val long = "x".repeat(TripTemplateStore.MAX_NAME_CHARS)
        val copy = TripTemplateStore.copyName(long, setOf(long))
        assertEquals(TripTemplateStore.MAX_NAME_CHARS, copy.length)
        assertTrue(copy.endsWith(" (2)"))

        val emoji = String(Character.toChars(0x1F3CD))
        assertEquals("x".repeat(TripTemplateStore.MAX_NAME_CHARS - 1), TripTemplateStore.cleanName("x".repeat(TripTemplateStore.MAX_NAME_CHARS - 1) + emoji))
    }

    @Test
    fun freeRidersKeepTwoTemplates() = runTest {
        tier = RideHudTier.FREE
        val store = store()
        assertTrue(store.add(coast) is TemplateResult.Saved)
        assertTrue(store.duplicate("t0") is TemplateResult.Saved)
        assertEquals(TemplateResult.NeedsPro, store.add(coast))
        assertEquals(TemplateResult.NeedsPro, store.duplicate("t0"))

        // The build without a store has nothing to sell, so it names the limit instead.
        channel = DistributionChannel.FOSS
        assertEquals(TemplateResult.Full(2), store.add(coast))
        assertEquals(TemplateResult.Full(2), store().add(coast))
        assertEquals(listOf("Coast road (2)", "Coast road"), store.names)

        store.remove("t0")
        assertTrue(store.add(coast) is TemplateResult.Saved)
    }

    @Test
    fun leavingProKeepsEveryTemplateButMakesNoNewOnes() = runTest {
        val store = store()
        store.add(coast)
        store.add(coast.copy(name = "Hills"))
        store.add(coast.copy(name = "Lake"))

        tier = RideHudTier.FREE
        assertEquals(TemplateResult.NeedsPro, store.add(coast))
        assertEquals(listOf("Lake", "Hills", "Coast road"), store.names)

        store.rename("t0", "Beach")
        store.remove("t2")
        assertEquals(TemplateResult.NeedsPro, store.duplicate("t0"))
        store.remove("t1")
        assertEquals(listOf("Beach"), store().also { it.load() }.names)

        for (paid in listOf(RideHudTier.PRO_LIFETIME, RideHudTier.PRO_SUBSCRIPTION)) {
            tier = paid
            assertTrue(store.duplicate("t0") is TemplateResult.Saved)
        }
    }

    @Test
    fun emptyNamesMissingTemplatesAndAFullListAreRefused() = runTest {
        val store = store()
        assertEquals(TemplateResult.Invalid, store.add(coast.copy(name = "  ")))
        assertEquals(TemplateResult.Invalid, store.duplicate("gone"))
        assertFalse(file.exists())

        repeat(TripTemplateStore.MAX_TEMPLATES) { store.add(coast) }
        assertEquals(TemplateResult.Full(TripTemplateStore.MAX_TEMPLATES), store.add(coast))
        assertEquals(TripTemplateStore.MAX_TEMPLATES, store.names.size)
        val first = store.templates.value.templates.first()
        store.rename(first.id, " ")
        assertEquals("Coast road", store.names.first())
    }

    @Test
    fun aDamagedFileOrPlaceDoesNoHarm() = runTest {
        file.writeText("""{"version":1,"templates":[{"id":"a","name":"Far","destination":{"lat":200.0,"lon":0.0}},{"id":"b","name":"Good","destination":{"lat":1.0,"lon":2.0},"new":true}]}""")
        assertEquals(listOf("Good"), store().also { it.load() }.names)

        file.writeText("not json")
        assertEquals(emptyList<String>(), store().also { it.load() }.names)
        assertTrue(File(tmp.root, "templates.json.corrupt").isFile)
    }

    @Test
    fun openingAsksForTheSameTripAgain() {
        val request = coast.request(access(), RiderProfile.BICYCLE) { "here" }

        assertEquals(GeoPoint(12.6, 80.2), request.destination.point)
        assertEquals("Mahabalipuram", request.destination.label)
        assertEquals("Home", request.start?.label)
        assertEquals(listOf("Coffee", "here"), request.stops.map { it.label })
        assertEquals(RiderProfile.MOTORCYCLE, request.profile)
        assertEquals(RideStyle.CURVY, request.style)
        assertEquals(RouteAvoid(tolls = true), request.avoid)
        assertNull(request.unavailableStyle)
        assertFalse(request.hasUnknownOption)
        assertNull(coast.copy(start = null).request(access(), RiderProfile.BICYCLE) { "" }.start)
    }

    @Test
    fun openingNamesWhatCouldNotBeKept() {
        tier = RideHudTier.FREE
        val downgraded = coast.request(access(), RiderProfile.MOTORCYCLE) { "" }
        assertEquals(RideStyle.BALANCED, downgraded.style)
        assertEquals(RideStyle.CURVY, downgraded.unavailableStyle)

        val fromLater = coast.copy(style = "GRAVEL", profile = "SCOOTER").request(access(), RiderProfile.BICYCLE) { "" }
        assertEquals(RiderProfile.BICYCLE, fromLater.profile)
        assertEquals(RideStyle.BALANCED, fromLater.style)
        assertNull(fromLater.unavailableStyle)
        assertTrue(fromLater.hasUnknownOption)
    }
}
