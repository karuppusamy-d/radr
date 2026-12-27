package net.techbuz.ridehud.presentation

import androidx.compose.runtime.Composable
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import androidx.wear.compose.ui.tooling.preview.WearPreviewFontScales
import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.core.hud.RadarCorridor
import net.techbuz.ridehud.core.hud.RadarRoute
import net.techbuz.ridehud.core.protocol.CorridorBuilding
import net.techbuz.ridehud.core.protocol.CorridorLine
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.LocalMetricProjection
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarGeoPoint
import net.techbuz.ridehud.core.protocol.SidecarGeometry
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.WatchHudStyle

// Synthetic Chennai-like block grid so previews exercise roads, water, extruded buildings, and the route ribbon.
internal object PreviewFixtures {
    private const val SID = "preview-sid"
    private const val ORIGIN_LAT = 13.0580
    private const val ORIGIN_LON = 80.2540
    private val projection = LocalMetricProjection(ORIGIN_LAT, ORIGIN_LON)

    private fun line(roadClass: CorridorRoadClass, vararg pts: Int): CorridorLine {
        val xs = IntArray(pts.size / 2) { pts[it * 2] }
        val ys = IntArray(pts.size / 2) { pts[it * 2 + 1] }
        return CorridorLine(roadClass, SidecarGeometry.encodeMeters(xs, ys))
    }

    private fun block(x: Int, y: Int, w: Int, d: Int, h: Int) = CorridorBuilding(
        ring = SidecarGeometry.encodeMeters(intArrayOf(x, x + w, x + w, x), intArrayOf(y, y, y + d, y + d)),
        heightMeters = h,
    )

    val corridor: RadarCorridor by lazy {
        val roads = buildList {
            add(line(CorridorRoadClass.MAJOR, 0, -700, 0, 700))
            add(line(CorridorRoadClass.MAJOR, -700, 270, 700, 270))
            add(line(CorridorRoadClass.MEDIUM, -700, -120, 700, -120))
            for (x in listOf(-270, -180, -90, 90, 180, 270, 360)) add(line(CorridorRoadClass.MINOR, x, -700, x, 700))
            for (y in listOf(-30, 60, 150, 360, 450, 540)) add(line(CorridorRoadClass.MINOR, -700, y, 480, y))
            add(line(CorridorRoadClass.PATH, -320, -400, -120, 520))
        }
        val buildings = buildList {
            for (bx in listOf(-260, -170, -80, 100, 190, 280)) {
                for (by in listOf(-110, -20, 70, 160, 280, 370, 460)) {
                    add(block(bx + 12, by + 12, 56, 52, 8 + ((bx * 7 + by * 3) and 31)))
                }
            }
        }
        RadarCorridor.fromPayload(
            CorridorPayload(
                sessionId = SID,
                corridorSequence = 1,
                originLatitude = ORIGIN_LAT,
                originLongitude = ORIGIN_LON,
                roads = roads,
                water = listOf(SidecarGeometry.encodeMeters(intArrayOf(500, 700, 700, 520), intArrayOf(-700, -700, 700, 700))),
                buildings = buildings,
                hazards = SidecarGeometry.encodeMeters(intArrayOf(0, 180), intArrayOf(200, 270)),
                timestampMs = 0L,
            ),
        )
    }

    val route: RadarRoute by lazy {
        val pts = listOf(0 to 0, 0 to 270, 433 to 270).map { (x, y) ->
            SidecarGeoPoint(projection.toLatitude(y.toDouble()), projection.toLongitude(x.toDouble()))
        }
        RadarRoute.decode(SID, 1, SidecarGeometry.encodeRoute(pts))!!
    }

    fun navigating(style: WatchHudStyle, themeKey: String = ThemeCatalog.DEFAULT.id) = WatchHudUiState(
        activeSessionId = SID,
        routeRevision = 1,
        sessionState = SessionState.NAVIGATING,
        freshness = FreshnessState.LIVE,
        hudStyle = style,
        themeKey = themeKey,
        themeTokens = ThemeCatalog.builtIn(themeKey) ?: ThemeCatalog.DEFAULT,
        maneuverType = ManeuverType.TURN_RIGHT,
        distanceToManeuverMeters = 160,
        legDistanceMeters = 270,
        roadName = "Anna Salai",
        speedKmh = 38,
        etaEpochSeconds = 1_797_672_620L,
        destinationLabel = "Marina Beach",
        riderLatitude = projection.toLatitude(110.0),
        riderLongitude = projection.toLongitude(0.0),
        riderHeadingDeg = 0,
        route = route,
        corridor = corridor,
    )
}

@WearPreviewDevices
@WearPreviewFontScales
@Composable
fun ChaseRadar3dPreview() {
    WatchHudApp(PreviewFixtures.navigating(WatchHudStyle.CHASE_RADAR_3D), isAmbient = false, isRound = true, actions = WatchHudActions())
}

@WearPreviewDevices
@Composable
fun ChaseRadar2dPreview() {
    WatchHudApp(PreviewFixtures.navigating(WatchHudStyle.CHASE_RADAR_2D, "VOLTAGE"), isAmbient = false, isRound = true, actions = WatchHudActions())
}

@WearPreviewDevices
@Composable
fun ChaseRadarSquarePreview() {
    WatchHudApp(PreviewFixtures.navigating(WatchHudStyle.CHASE_RADAR_3D, "DUSK_SLATE"), isAmbient = false, isRound = false, actions = WatchHudActions())
}

@WearPreviewDevices
@WearPreviewFontScales
@Composable
fun TurnOnlyHudPreview() {
    WatchHudApp(PreviewFixtures.navigating(WatchHudStyle.TURN_ONLY), isAmbient = false, isRound = true, actions = WatchHudActions())
}

@WearPreviewDevices
@Composable
fun AmbientRadarPreview() {
    WatchHudApp(PreviewFixtures.navigating(WatchHudStyle.CHASE_RADAR_3D), isAmbient = true, isRound = true, actions = WatchHudActions())
}

@WearPreviewDevices
@Composable
fun StaleRadarPreview() {
    val state = PreviewFixtures.navigating(WatchHudStyle.CHASE_RADAR_3D).copy(
        freshness = FreshnessState.STALE,
        showReconnectingBanner = true,
        dimGuidance = true,
    )
    WatchHudApp(state, isAmbient = false, isRound = true, actions = WatchHudActions())
}

@WearPreviewDevices
@WearPreviewFontScales
@Composable
fun IdleHudPreview() {
    WatchHudApp(WatchHudUiState(), isAmbient = false, isRound = true, actions = WatchHudActions())
}
