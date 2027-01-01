package net.techbuz.ridehud.map

import android.graphics.Bitmap
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.data.settings.DimMapMotion
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.ui.ride.BatterySaverPolicy
import net.techbuz.ridehud.ui.ride.BatterySaverTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = android.app.Application::class)
class RiderPinsTest {
    @get:Rule
    val compose = createComposeRule()

    // Holds what a loaded style would, and complains as MapLibre does.
    private class FakeStyle : PinCanvas {
        override var isReady = true
        val images = mutableMapOf<String, Bitmap>()
        var places = emptyList<Pair<String, Double>>()
        var isRouteOnTop = false
        var updates = 0

        override fun put(image: String, bitmap: Bitmap) {
            check(isReady)
            images[image] = bitmap
        }

        override fun remove(image: String) {
            check(isReady)
            check(places.none { it.first == image }) { "$image is still on the map" }
            images -= image
        }

        var anchorDp = 0f
        var headings = emptyList<Double?>()

        override fun anchor(placeDp: Float) {
            check(isReady)
            anchorDp = placeDp
        }

        override fun show(pins: FeatureCollection, isUnderRoute: Boolean) {
            check(isReady)
            places = pins.features().orEmpty().map { it.getStringProperty(RideHudMapLayers.PROP_IMAGE) to (it.geometry() as Point).latitude() }
            assertEquals("every pin has its image", emptySet<String>(), places.map { it.first }.toSet() - images.keys)
            headings = pins.features().orEmpty().map { if (it.hasProperty(RideHudMapLayers.PROP_HEADING)) it.getNumberProperty(RideHudMapLayers.PROP_HEADING).toDouble() else null }
            isRouteOnTop = isUnderRoute
            updates += 1
        }
    }

    private val asha = RiderPin(1, GeoPoint(13.01, 80.0), "A")
    private val ravi = RiderPin(2, GeoPoint(13.0, 80.0), "R", isOld = true, age = "2 min")
    private var style by mutableStateOf<FakeStyle?>(null)
    private var tokens by mutableStateOf(ThemeCatalog.DEFAULT_PHONE_DARK)
    private var pins by mutableStateOf(emptyList<RiderPin>())
    private var compositions = 0
    private var motion by mutableStateOf<DimMapMotion?>(DimMapMotion.SMOOTH)
    private var pinStyle by mutableStateOf(RiderPinStyle(RiderLook.PIN))

    private fun open(on: FakeStyle?, vararg shown: RiderPin) {
        style = on
        pins = shown.toList()
        compose.setContent {
            SideEffect { compositions += 1 }
            ShowRiderPins(style, tokens, 2f, pinStyle, motion) { pins }
        }
        compose.waitForIdle()
    }

    @Test
    fun aRiderWhoMovesChangesTheSourceAndNothingElse() {
        val map = FakeStyle()
        open(map, asha, ravi)
        assertEquals(listOf(13.01, 13.0), map.places.map { it.second })
        val before = map.images.toMap()
        for (step in 1..5) {
            pins = listOf(asha.copy(point = GeoPoint(13.01 + step / 1000.0, 80.0)), ravi)
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(1_100)
            compose.waitForIdle()
        }
        assertEquals(13.015, map.places[0].second, 1e-9)
        assertEquals("not drawn again", 1, compositions)
        for ((name, image) in before) assertSame(image, map.images[name])
    }

    private fun FakeStyle.move(vararg to: RiderPin, ms: Long): Double {
        pins = to.toList()
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(ms)
        return places[0].second
    }

    private fun RiderPin.north(meters: Int) = copy(point = GeoPoint(13.01 + meters / 111_195.0, 80.0))

    private fun meters(latitude: Double) = (latitude - 13.01) * 111_195

    @Test
    fun aPinGlidesToItsNextPlaceAndFromWhereItIsToTheOneAfter() {
        val map = FakeStyle()
        open(map, asha)
        compose.mainClock.autoAdvance = false
        assertEquals(50.0, meters(map.move(asha.north(100), ms = 500)), 15.0)
        val between = meters(map.places[0].second)
        // Another position comes before the first one is reached.
        assertEquals(between, meters(map.move(asha.north(150), ms = 32)), 20.0)
        assertEquals(150.0, meters(map.move(asha.north(150), ms = 1_100)), 0.1)
        assertTrue("${map.updates}", map.updates in 14..18)
    }

    @Test
    fun aLongWayIsOneStep() {
        val map = FakeStyle()
        open(map, asha)
        compose.mainClock.autoAdvance = false
        assertEquals(400.0, meters(map.move(asha.north(400), ms = 64)), 0.1)
        assertEquals(2, map.updates)
    }

    // Every update draws the whole map again.
    @Test
    fun aDimMapIsNotDrawnMoreOftenThanTheRiderChose() {
        val map = FakeStyle()
        open(map, asha)
        compose.mainClock.autoAdvance = false
        for ((chosen, most) in listOf(DimMapMotion.TEN_PER_SECOND to 2, DimMapMotion.ONCE_PER_SECOND to 1)) {
            motion = chosen
            map.move(asha, ms = 1_100)
            val before = map.updates
            // As in a large group, where somebody's position comes all the time.
            for (step in 1..40) map.move(asha.north(step * 5), ms = 250)
            assertTrue("$chosen: ${map.updates - before} in 10 s", map.updates - before in 10 * most - 1..10 * most + 1)
            assertEquals("the newest", 200.0, meters(map.move(asha.north(200), ms = 1_100)), 0.1)
        }
    }

    @Test
    fun aMapThatNobodySeesIsLeftAlone() {
        val map = FakeStyle()
        motion = null
        open(map, asha)
        pins = listOf(asha.north(50))
        compose.waitForIdle()
        assertEquals(0, map.updates)
        motion = DimMapMotion.SMOOTH
        compose.waitForIdle()
        assertEquals(50.0, meters(map.places[0].second), 0.1)
    }

    @Test
    fun anAgeBesideADotIsNotCut() {
        // With the tallest and the lowest letters of the ten languages.
        for (age in listOf("2 \u092e\u093f\u0928\u091f", "2 \u0ba8\u0bbf\u0bae\u0bbf", "2 \u00c5g|")) {
            val image = RiderPinBitmaps.draw(ravi.copy(age = age), RiderPinStyle(RiderLook.DOT), ThemeCatalog.DEFAULT_PHONE_DARK, 2f)
            for (x in 0 until image.width) for (y in listOf(0, image.height - 1)) assertEquals("$age at $x, $y", 0, image.getPixel(x, y) ushr 24)
        }
    }

    @Test
    fun aPinThatGetsOlderLeavesNoImageBehind() {
        val map = FakeStyle()
        open(map, asha, ravi)
        for (age in listOf("3 min", "09:40")) {
            pins = listOf(asha, ravi.copy(age = age))
            compose.waitForIdle()
        }
        assertEquals(2, map.images.size)
        // The rider leaves.
        pins = listOf(asha)
        compose.waitForIdle()
        assertEquals(listOf(RiderPinBitmaps.image(asha, RiderLook.PIN)), map.places.map { it.first })
        assertEquals(1, map.images.size)
        assertTrue(map.isRouteOnTop)
        pins = emptyList()
        compose.waitForIdle()
        assertEquals(0 to 0, map.places.size to map.images.size)
        assertFalse(map.isRouteOnTop)
    }

    // The map drops its style first, and then has another one without any image or place in it.
    @Test
    fun thePinsAreBackAfterTheMapChangesItsStyle() {
        val first = FakeStyle()
        open(first, asha, ravi)
        first.isReady = false
        style = null
        pins = listOf(asha.copy(point = GeoPoint(13.02, 80.0)), ravi)
        compose.waitForIdle()
        val second = FakeStyle()
        style = second
        compose.waitForIdle()
        assertEquals(listOf(13.02, 13.0), second.places.map { it.second })
        assertEquals(2, second.images.size)
        assertEquals(1, first.updates)
    }

    @Test
    fun newColoursDrawThePinsAgain() {
        val map = FakeStyle()
        open(map, asha)
        val before = map.images.values.single()
        tokens = ThemeCatalog.DEFAULT_PHONE_LIGHT
        compose.waitForIdle()
        assertNotSame(before, map.images.values.single())
    }

    @Test
    fun aStyleThatIsBeingReplacedIsLeftAlone() {
        val map = FakeStyle().apply { isReady = false }
        open(map, asha)
        assertEquals(0, map.updates)
    }

    // Read as WCAG does: 4.5 for text and 3 for shapes.
    @Test
    fun pinsAreReadableInEveryTheme() {
        for (theme in ThemeCatalog.ALL_BUILT_IN) for (base in MapBaseStyle.entries) {
            val on = base.applyTo(theme)
            val what = "${theme.id} on $base"
            for (pin in listOf(ravi) + (0..8).map { asha.copy(rider = it) }) for (look in RiderLook.entries) {
                val colors = RiderPinBitmaps.colors(pin, RiderPinStyle(look), on)
                assertTrue("$what: the initial", RiderPinBitmaps.contrast(colors.ink, colors.fill) >= 4.5)
                assertTrue("$what, $look: the disc", maxOf(RiderPinBitmaps.contrast(colors.fill, on.background), RiderPinBitmaps.contrast(colors.rim, on.background)) >= 3.0)
            }
            assertTrue("$what: the age", RiderPinBitmaps.contrast(RiderPinBitmaps.inkOn(on.background), on.background) >= 4.5)
        }
    }

    // A road that runs up to the right crosses the disc, and the route is drawn over it.
    @Test
    fun anInitialIsReadableUnderTheRoute() {
        for (theme in ThemeCatalog.ALL_BUILT_IN) for (base in MapBaseStyle.entries) for (isOld in listOf(false, true)) {
            val on = base.applyTo(theme)
            val route = MapTokenPaint.paintFor(RideHudMapLayers.ROUTE_OVER_PINS, on)!!
            val colors = RiderPinBitmaps.colors(if (isOld) ravi else asha, RiderPinStyle(RiderLook.PIN), on)
            fun under(hex: String): String {
                val top = SidecarColors.toArgb(route.color)
                val below = SidecarColors.toArgb(hex)
                return listOf(16, 8, 0).joinToString("", "#") { "%02X".format((((top ushr it) and 0xFF) * route.opacity + ((below ushr it) and 0xFF) * (1 - route.opacity)).toInt()) }
            }
            val contrast = RiderPinBitmaps.contrast(under(colors.ink), under(colors.fill))
            assertTrue("${theme.id} on $base, old $isOld: $contrast", contrast >= 3.0)
        }
    }

    // The road ahead goes up the screen and one that crosses goes sideways. Only the dot and the stem may be near either, or near this rider's arrow at the same place.
    @Test
    fun aPinLeavesRoomForTheRoadAndThisRidersArrow() {
        val density = 2
        val arrow = 17 * density
        val road = 8 * density
        for (pin in listOf(asha, ravi, ravi.copy(mark = "R2"))) {
            val image = RiderPinBitmaps.draw(pin, RiderPinStyle(RiderLook.PIN), ThemeCatalog.DEFAULT_PHONE_DARK, density.toFloat())
            val place = (RiderPinBitmaps.PLACE_DP * density).toInt()
            for (px in 0 until image.width) for (py in 0 until image.height) {
                val x = px - place
                val y = image.height - place - py
                val isStem = kotlin.math.abs(x - y) <= 4 * density || maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) <= 4 * density
                if (!isStem && (x <= road || y <= road || x * x + y * y <= arrow * arrow)) assertEquals("$x, $y", 0, image.getPixel(px, py))
            }
        }
    }

    @Test
    fun everyLookButThePinSitsOnTheRoad() {
        val density = 2
        for (look in RiderLook.entries - RiderLook.PIN) for (pin in listOf(asha, ravi, ravi.copy(mark = "R2"))) {
            val image = RiderPinBitmaps.draw(pin, RiderPinStyle(look), ThemeCatalog.DEFAULT_PHONE_DARK, density.toFloat())
            val place = (RiderPinBitmaps.placeDp(look) * density).toInt()
            fun isDrawn(x: Int, y: Int) = image.getPixel(place + x, image.height - place + y) ushr 24 != 0
            // As far to each side, so the place is the middle.
            val reach = if (look == RiderLook.DOT) 5 * density else place - 2 * density
            for ((x, y) in listOf(reach to 0, -reach to 0, 0 to reach, 0 to -reach)) if (!pin.isOld) assertTrue("$look $x, $y", isDrawn(x, y))
            assertTrue("$look", isDrawn(0, place / 2))
        }
    }

    @Test
    fun anotherLookDrawsThePinsAgainAndLeavesNothingBehind() {
        val map = FakeStyle()
        open(map, asha.copy(heading = 90.0), ravi)
        assertTrue(map.isRouteOnTop)
        assertEquals(RiderPinBitmaps.PLACE_DP, map.anchorDp)
        for (look in RiderLook.entries) {
            val before = map.images.toMap()
            pinStyle = RiderPinStyle(look, brightness = 0.5f)
            compose.waitForIdle()
            assertEquals("$look", look == RiderLook.PIN, map.isRouteOnTop)
            assertEquals(RiderPinBitmaps.placeDp(look), map.anchorDp)
            assertEquals("only a live rider who moves", listOf(90.0.takeIf { look == RiderLook.DIRECTION }, null), map.headings)
            val pinImages = map.images - RideHudMapLayers.IMAGE_RIDER_HEADING
            assertEquals("$look", map.places.map { it.first }.toSet(), pinImages.keys)
            for ((name, image) in pinImages) assertNotSame(before[name], image)
        }
        assertTrue(RideHudMapLayers.IMAGE_RIDER_HEADING in map.images)
    }

    @Test
    fun colorsTellRidersApart() {
        val style = RiderPinStyle(RiderLook.COLORS)
        fun fill(rider: Int) = RiderPinBitmaps.colors(asha.copy(rider = rider), style, tokens).fill
        assertEquals(8, (0..7).map(::fill).toSet().size)
        assertEquals("two riders with one initial", 2, (1..2).map { RiderPinBitmaps.image(asha.copy(rider = it), RiderLook.COLORS) }.toSet().size)
    }

    // The dim view is made to save power, so nothing of a pin may shine, and the initial can still be read.
    @Test
    fun aDimPinIsDimAndReadable() {
        val dim = BatterySaverPolicy.wireframeMapSpec(MapRenderSpec(tokens, emptySet(), MapBaseStyle.entries.first(), camera3d = false), BatterySaverTone.DIMMED).effectiveTokens
        for (look in RiderLook.entries) for (pin in listOf(asha, ravi)) {
            val style = BatterySaverPolicy.riderPinStyle(true, BatterySaverTone.DIMMED, look)
            val colors = RiderPinBitmaps.colors(pin, style, dim)
            val full = RiderPinBitmaps.colors(pin, RiderPinStyle(look), tokens)
            assertTrue("$look", RiderPinBitmaps.contrast(colors.ink, colors.fill) >= 4.5)
            assertTrue("$look", RiderPinBitmaps.contrast(colors.rim, "#000000") < RiderPinBitmaps.contrast(full.rim, "#000000"))
            assertTrue("$look: seen on black", maxOf(RiderPinBitmaps.contrast(colors.fill, "#000000"), RiderPinBitmaps.contrast(colors.rim, "#000000")) >= 3.0)
        }
        assertEquals(1f, BatterySaverPolicy.riderPinStyle(true, BatterySaverTone.BRIGHT_TURN, RiderLook.PIN).brightness)
        assertEquals(1f, BatterySaverPolicy.riderPinStyle(false, BatterySaverTone.DIMMED, RiderLook.PIN).brightness)
    }

    @Test
    fun whereSomebodyIsIsNotPrinted() = assertEquals("RiderPin", ravi.toString())
}
