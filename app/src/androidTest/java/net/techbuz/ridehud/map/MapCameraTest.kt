package net.techbuz.ridehud.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import net.techbuz.ridehud.data.map.MapBounds
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

// The map gets no region list, so it never loads a style or tiles; only the camera is under test.
class MapCameraTest {
    @get:Rule val compose = createComposeRule()

    private val rider = GeoPoint(13.0, 80.2)
    private val cafe = GeoPoint(13.05, 80.25)
    private var focus by mutableStateOf(emptyList<GeoPoint>())
    private var follow by mutableStateOf(false)
    private var recenters by mutableIntStateOf(0)
    private var requests by mutableIntStateOf(0)
    private var sheet by mutableStateOf<Dp>(40.dp)

    @Volatile private var view: MapBounds? = null

    private fun shows(point: GeoPoint) = view?.let { point.latitude in it.south..it.north && point.longitude in it.west..it.east } == true

    private fun open(navigating: Boolean, keepsView: Boolean = false, opensOn: GeoPoint = rider) {
        compose.setContent {
            MapLibreHudView(
                regionFiles = null,
                spec = MapRenderSpec(ThemeStudioState().phoneActiveTokens, emptySet(), MapBaseStyle.OLED_STEALTH, camera3d = false),
                routeGeometry = emptyList(),
                destinationPin = null,
                savedPins = emptyList(),
                rider = RiderMarker(rider, null),
                followRider = follow,
                cameraPadding = PaddingValues(bottom = sheet),
                onMapLongClick = {},
                modifier = Modifier.fillMaxSize(),
                recenterRequests = recenters,
                navigating = navigating,
                focus = focus,
                focusRequests = requests,
                keepsView = keepsView,
                onViewport = { bounds, _ -> view = bounds },
            )
        }
        await("where it opens") { shows(opensOn) }
    }

    private fun await(what: String, condition: () -> Boolean) = compose.waitUntil(what, 10_000) { condition() }

    // Sideways, the sheet beside the map changes no insets, so nothing else would move the camera.
    @Test
    fun aPlaceOpenedOnARideIsShownOnceTheMapStopsFollowing() {
        follow = true
        open(navigating = true)
        compose.runOnIdle { focus = listOf(cafe) }
        compose.waitForIdle()
        compose.runOnIdle { follow = false }
        await("the place") { shows(cafe) }
    }

    @Test
    fun theMapStaysOnTheRiderWhenTheSheetGrows() {
        open(navigating = false)
        compose.runOnIdle { focus = listOf(cafe) }
        await("the place") { shows(cafe) }
        compose.runOnIdle { recenters += 1 }
        await("the rider again") { shows(rider) }

        compose.runOnIdle { sheet = 200.dp }
        compose.waitForIdle()
        // Longer than the camera needs to glide back to the place.
        Thread.sleep(1_500)
        compose.runOnIdle { check(shows(rider)) { "The map left the rider for $view" } }
    }

    @Test
    fun aMapToChooseOnMovesOnlyToAPlaceThatItDoesNotShow() {
        val start = GeoPoint(13.2, 80.0)
        fun box(at: GeoPoint) = listOf(GeoPoint(at.latitude - 0.01, at.longitude - 0.02), GeoPoint(at.latitude + 0.01, at.longitude + 0.02))
        focus = box(start)
        open(navigating = false, keepsView = true, opensOn = start)
        await("all of the box") { box(start).all(::shows) }
        val before = checkNotNull(view)
        compose.runOnIdle { focus = listOf(GeoPoint(start.latitude + 0.005, start.longitude)) }
        Thread.sleep(1_500)
        assertEquals("already in view", before, view)
        compose.runOnIdle { focus = listOf(cafe) }
        await("the place") { shows(cafe) && !shows(start) }
        assertEquals("the same zoom", before.north - before.south, checkNotNull(view).let { it.north - it.south }, 0.002)
        compose.runOnIdle { focus = box(start) }
        await("the box again") { box(start).all(::shows) }
        // The leader drags the map away, and then taps the same row again.
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input swipe 300 700 900 1500 400").close()
        await("the map moved away") { !box(start).all(::shows) }
        compose.runOnIdle { requests += 1 }
        await("the box once more") { box(start).all(::shows) }
    }
}
