package net.techbuz.ridehud.ui.ride

import net.techbuz.ridehud.data.settings.DimMapMotion
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.map.RiderPinStyle
import net.techbuz.ridehud.core.protocol.LayerStyleToken
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.TurnLead
import net.techbuz.ridehud.core.protocol.withSide
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import java.util.Locale

enum class BatterySaverTone {
    DIMMED,
    BRIGHT_TURN,
    ALERT_REROUTING,
    WARN_GPS_LOST,
}

// Tracks the maneuver and distance where pre-turn brightening latched so braking never re-dims mid-approach.
data class BrightTurnLatch(
    val maneuverId: String? = null,
    val latchedDistanceMeters: Int = 0,
)

// Pure rules for pre-turn brightening, OLED burn-in shift, brightness override, and wireframe map tokens.
object BatterySaverPolicy {
    const val DIM_SCREEN_BRIGHTNESS: Float = 0.08f
    const val SYSTEM_SCREEN_BRIGHTNESS: Float = -1f
    const val BURN_IN_SHIFT_INTERVAL_MS: Long = 60_000L

    private const val DIM_ACCENT_FACTOR = 0.56f
    private const val DIM_ROUTE_FACTOR = 0.45f

    const val ALERT_COLOR_HEX: String = "#FF6B4A"
    const val WARN_COLOR_HEX: String = "#FFB77C"

    // 9-point loop within +/- 6 dp so static HUD glyphs never sit on the same OLED subpixels.
    private val BURN_IN_OFFSETS_DP: List<Pair<Float, Float>> = listOf(
        0f to 0f,
        4f to -5f,
        -5f to -4f,
        -4f to 5f,
        5f to 4f,
        0f to -6f,
        6f to 0f,
        0f to 6f,
        -6f to 0f,
    )

    fun leadDistanceMeters(speedKmh: Int, profile: RiderProfile, maneuverType: ManeuverType): Int =
        TurnLead.meters(speedKmh, profile, maneuverType)

    fun resolveTone(
        tick: NavTickPayload?,
        profile: RiderProfile,
        latch: BrightTurnLatch = BrightTurnLatch(),
    ): BatterySaverTone {
        if (tick == null) return BatterySaverTone.DIMMED
        return when (tick.state) {
            SessionState.OFF_ROUTE, SessionState.REROUTING -> BatterySaverTone.ALERT_REROUTING
            SessionState.GPS_UNAVAILABLE -> BatterySaverTone.WARN_GPS_LOST
            SessionState.ARRIVED -> BatterySaverTone.BRIGHT_TURN
            else -> {
                val distance = tick.distanceToManeuverMeters ?: return BatterySaverTone.DIMMED
                val lead = leadDistanceMeters(tick.speedKmh, profile, tick.maneuverType)
                val sameManeuver = latch.maneuverId != null && latch.maneuverId == tick.maneuverId
                // Keep the latched distance while braking on the same maneuver so slower speed never re-dims the view.
                val threshold = if (sameManeuver) max(lead, latch.latchedDistanceMeters) + TurnLead.HYSTERESIS_METERS else lead
                if (distance <= threshold) {
                    BatterySaverTone.BRIGHT_TURN
                } else {
                    BatterySaverTone.DIMMED
                }
            }
        }
    }

    fun nextLatch(
        active: Boolean,
        tick: NavTickPayload?,
        tone: BatterySaverTone,
        profile: RiderProfile,
        previous: BrightTurnLatch,
    ): BrightTurnLatch {
        if (!active) return BrightTurnLatch()
        // Keep the pre-turn latch across brief GPS loss so regaining GPS after braking stays bright.
        if (tick == null || tone == BatterySaverTone.WARN_GPS_LOST) return previous
        if (tone != BatterySaverTone.BRIGHT_TURN) return BrightTurnLatch()
        val lead = leadDistanceMeters(tick.speedKmh, profile, tick.maneuverType)
        val distance = tick.distanceToManeuverMeters ?: return previous
        val anchored = max(lead, distance)
        return if (previous.maneuverId == tick.maneuverId) {
            BrightTurnLatch(tick.maneuverId, max(previous.latchedDistanceMeters, anchored))
        } else {
            BrightTurnLatch(tick.maneuverId, anchored)
        }
    }

    // Returns 0..1 fill progress for the thin pre-turn countdown bar, using latched lead distance so braking never runs it backward.
    fun turnProgress(
        tick: NavTickPayload?,
        profile: RiderProfile,
        tone: BatterySaverTone,
        latch: BrightTurnLatch = BrightTurnLatch(),
    ): Float? {
        if (tick == null) return null
        return when (tone) {
            BatterySaverTone.BRIGHT_TURN -> {
                if (tick.state == SessionState.ARRIVED) return 1f
                val distance = tick.distanceToManeuverMeters ?: return null
                val lead = leadDistanceMeters(tick.speedKmh, profile, tick.maneuverType)
                val sameManeuver = latch.maneuverId != null && latch.maneuverId == tick.maneuverId
                val denom = (if (sameManeuver) max(lead, latch.latchedDistanceMeters) else lead).toFloat().coerceAtLeast(1f)
                (1f - distance / denom).coerceIn(0.08f, 1f)
            }
            BatterySaverTone.ALERT_REROUTING -> 0.42f
            else -> null
        }
    }

    // Resolves directional merge maneuvers to angled arrows while preserving Fork and other types as-is.
    fun resolveGlyphType(type: ManeuverType, side: ManeuverModifier): ManeuverType =
        if (type == ManeuverType.MERGE) type.withSide(side) else type

    // Clips route segments to a bounding box around the rider (Liang-Barsky) so long straight segments stay visible and paths stay small.
    fun clipRouteNearAnchor(
        route: List<GeoPoint>,
        anchor: GeoPoint,
        radiusMeters: Double = 1_200.0,
    ): List<List<GeoPoint>> {
        if (route.size < 2 || radiusMeters <= 0.0) return emptyList()
        val metersPerDegLat = 111_320.0
        val metersPerDegLon = metersPerDegLat * cos(Math.toRadians(anchor.latitude)).coerceAtLeast(0.1)
        val runs = mutableListOf<List<GeoPoint>>()
        var current = mutableListOf<GeoPoint>()
        var x0 = (route[0].longitude - anchor.longitude) * metersPerDegLon
        var y0 = (route[0].latitude - anchor.latitude) * metersPerDegLat
        for (i in 0 until route.lastIndex) {
            val a = route[i]
            val b = route[i + 1]
            val x1 = (b.longitude - anchor.longitude) * metersPerDegLon
            val y1 = (b.latitude - anchor.latitude) * metersPerDegLat
            // Reject segments entirely outside one side of the box without running clipping or allocating objects.
            val trivialReject = (x0 < -radiusMeters && x1 < -radiusMeters) ||
                (x0 > radiusMeters && x1 > radiusMeters) ||
                (y0 < -radiusMeters && y1 < -radiusMeters) ||
                (y0 > radiusMeters && y1 > radiusMeters)
            var visible = !trivialReject
            var t0 = 0.0
            var t1 = 1.0
            val dx = x1 - x0
            val dy = y1 - y0
            if (visible) {
                for (edge in 0..3) {
                    val p: Double
                    val q: Double
                    when (edge) {
                        0 -> { p = -dx; q = x0 + radiusMeters }
                        1 -> { p = dx; q = radiusMeters - x0 }
                        2 -> { p = -dy; q = y0 + radiusMeters }
                        else -> { p = dy; q = radiusMeters - y0 }
                    }
                    if (p == 0.0) {
                        if (q < 0.0) {
                            visible = false
                            break
                        }
                    } else {
                        val r = q / p
                        if (p < 0.0) {
                            if (r > t1) {
                                visible = false
                                break
                            }
                            if (r > t0) t0 = r
                        } else {
                            if (r < t0) {
                                visible = false
                                break
                            }
                            if (r < t1) t1 = r
                        }
                    }
                }
            }
            if (visible) {
                val start = if (t0 == 0.0) a else GeoPoint(
                    anchor.latitude + (y0 + t0 * dy) / metersPerDegLat,
                    anchor.longitude + (x0 + t0 * dx) / metersPerDegLon,
                )
                val end = if (t1 == 1.0) b else GeoPoint(
                    anchor.latitude + (y0 + t1 * dy) / metersPerDegLat,
                    anchor.longitude + (x0 + t1 * dx) / metersPerDegLon,
                )
                if (current.isEmpty()) {
                    current.add(start)
                    current.add(end)
                } else if (current.last() == start) {
                    current.add(end)
                } else {
                    if (current.size >= 2) runs.add(current)
                    current = mutableListOf(start, end)
                }
            } else if (current.size >= 2) {
                runs.add(current)
                current = mutableListOf()
            } else if (current.isNotEmpty()) {
                current.clear()
            }
            x0 = x1
            y0 = y1
        }
        if (current.size >= 2) runs.add(current)
        return runs
    }

    // Dim only while idle between turns; never raise brightness above what the rider set by hand.
    fun windowBrightness(active: Boolean, tone: BatterySaverTone, manualBrightness: Float? = null, ambientBrightness: Float? = null): Float {
        if (!active || tone != BatterySaverTone.DIMMED) return SYSTEM_SCREEN_BRIGHTNESS
        val dim = ambientBrightness ?: DIM_SCREEN_BRIGHTNESS
        if (dim == SYSTEM_SCREEN_BRIGHTNESS) return dim
        val limit = manualBrightness?.takeIf { it.isFinite() && it >= 0f && it <= 1f }
        return if (limit != null) min(limit, dim) else dim
    }

    // Every option glides near a turn; between turns the rider's choice decides how often the map redraws.
    fun mapMotion(active: Boolean, tone: BatterySaverTone, chosen: DimMapMotion): DimMapMotion =
        if (active && tone == BatterySaverTone.DIMMED) chosen else DimMapMotion.SMOOTH

    fun riderPinStyle(active: Boolean, tone: BatterySaverTone, look: RiderLook): RiderPinStyle =
        RiderPinStyle(look, if (active && tone == BatterySaverTone.DIMMED) DIM_ACCENT_FACTOR else 1f)

    fun burnInOffsetDp(stepIndex: Int): Pair<Float, Float> {
        val index = Math.floorMod(stepIndex, BURN_IN_OFFSETS_DP.size)
        return BURN_IN_OFFSETS_DP[index]
    }

    fun shouldShowFirstRidePrompt(
        settingsLoaded: Boolean,
        safetyNoticeAccepted: Boolean,
        prompted: Boolean,
        dismissedForRide: Boolean,
        isNavigating: Boolean,
        isLocked: Boolean,
        isMoving: Boolean,
    ): Boolean = settingsLoaded && safetyNoticeAccepted && !prompted && !dismissedForRide && isNavigating && !isLocked && !isMoving

    // Strips fills, buildings, labels, water, and POIs so MapLibre renders thin grey roads + route on pure #000000.
    fun wireframeMapSpec(base: MapRenderSpec, tone: BatterySaverTone, hudAccentHex: String? = null): MapRenderSpec {
        val accentHex = SidecarColors.normalize(hudAccentHex ?: base.effectiveTokens.hudAccent, "#39FF14")
        val dimAccent = scaleHex(accentHex, DIM_ACCENT_FACTOR)
        val dimRoute = scaleHex(accentHex, DIM_ROUTE_FACTOR)
        val invisible = LayerStyleToken("#000000", 0f, 0f)

        val (minor, medium, major, routeCore, routeGlow, hudAccent) = when (tone) {
            BatterySaverTone.DIMMED -> WireframePalette(
                minor = LayerStyleToken("#181D20", 0.9f, 0.85f),
                medium = LayerStyleToken("#232A2E", 1.5f, 0.9f),
                major = LayerStyleToken("#2C343A", 2.2f, 0.95f),
                routeCore = LayerStyleToken(dimRoute, 4.2f, 0.95f),
                routeGlow = invisible,
                hudAccent = dimAccent,
            )
            BatterySaverTone.BRIGHT_TURN -> WireframePalette(
                minor = LayerStyleToken("#242C31", 1.1f, 0.9f),
                medium = LayerStyleToken("#364047", 1.8f, 0.95f),
                major = LayerStyleToken("#47535A", 2.6f, 1.0f),
                routeCore = LayerStyleToken(accentHex, 5.5f, 1.0f),
                routeGlow = LayerStyleToken(accentHex, 4.5f, 0.35f),
                hudAccent = accentHex,
            )
            BatterySaverTone.ALERT_REROUTING -> WireframePalette(
                minor = LayerStyleToken("#242B30", 1.0f, 0.9f),
                medium = LayerStyleToken("#343D43", 1.6f, 0.95f),
                major = LayerStyleToken("#454E54", 2.4f, 1.0f),
                routeCore = LayerStyleToken("#5E4640", 3.2f, 0.7f),
                routeGlow = invisible,
                hudAccent = ALERT_COLOR_HEX,
            )
            BatterySaverTone.WARN_GPS_LOST -> WireframePalette(
                minor = LayerStyleToken("#20262B", 1.0f, 0.85f),
                medium = LayerStyleToken("#2E363C", 1.6f, 0.9f),
                major = LayerStyleToken("#3B444A", 2.2f, 0.95f),
                routeCore = LayerStyleToken("#7A5B3A", 4.0f, 0.85f),
                routeGlow = invisible,
                hudAccent = WARN_COLOR_HEX,
            )
        }

        val tokens = ThemeTokens(
            id = "BATTERY_SAVER_${tone.name}",
            label = "Battery Saver",
            background = "#000000",
            water = invisible,
            buildings = invisible,
            minorRoads = minor,
            mediumRoads = medium,
            majorRoads = major,
            bikeLanes = invisible,
            routeGlow = routeGlow,
            routeCore = routeCore,
            hazards = invisible,
            labels = invisible,
            hudAccent = hudAccent,
        )
        return base.copy(
            tokens = tokens,
            overlays = emptySet(),
            baseStyle = MapBaseStyle.OLED_STEALTH,
            camera3d = false,
        )
    }

    // Scales each RGB channel downward to dim accent colors without shifting hue.
    fun scaleHex(hex: String, factor: Float): String {
        val clamped = factor.coerceIn(0f, 1f)
        val rgb = SidecarColors.normalize(hex, "#39FF14").substring(1).toInt(16)
        val r = (((rgb shr 16) and 0xFF) * clamped).roundToInt().coerceIn(0, 255)
        val g = (((rgb shr 8) and 0xFF) * clamped).roundToInt().coerceIn(0, 255)
        val b = ((rgb and 0xFF) * clamped).roundToInt().coerceIn(0, 255)
        return String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
    }

    private data class WireframePalette(
        val minor: LayerStyleToken,
        val medium: LayerStyleToken,
        val major: LayerStyleToken,
        val routeCore: LayerStyleToken,
        val routeGlow: LayerStyleToken,
        val hudAccent: String,
    )
}
