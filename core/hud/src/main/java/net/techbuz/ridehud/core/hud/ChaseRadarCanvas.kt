package net.techbuz.ridehud.core.hud

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import kotlin.math.max

@Immutable
data class RadarPose(val x: Float, val y: Float, val headingDeg: Float)

@Immutable
internal class RadarPalette(tokens: ThemeTokens) {
    val background = tokenColor(tokens.background)
    val accent = tokenColor(tokens.hudAccent)
    val water = tokenColor(tokens.water.color).over(background, tokens.water.opacity)
    val major = tokenColor(tokens.majorRoads.color).over(background, tokens.majorRoads.opacity)
    val medium = tokenColor(tokens.mediumRoads.color).over(background, tokens.mediumRoads.opacity)
    val minor = tokenColor(tokens.minorRoads.color).over(background, tokens.minorRoads.opacity)
    val bike = tokenColor(tokens.bikeLanes.color).over(background, tokens.bikeLanes.opacity)
    val majorWidth = tokens.majorRoads.width
    val mediumWidth = tokens.mediumRoads.width
    val minorWidth = tokens.minorRoads.width
    val bikeWidth = tokens.bikeLanes.width
    val majorDash = accent.copy(alpha = 0.44f)
    private val buildingBase = tokenColor(tokens.buildings.color)
    val wallLight = buildingBase.shifted(26).over(background, tokens.buildings.opacity)
    val wallDark = buildingBase.shifted(10).over(background, tokens.buildings.opacity)
    val roof = buildingBase.shifted(46).over(background, tokens.buildings.opacity)
    val footprint = buildingBase.over(background, tokens.buildings.opacity)
    val roofStroke3d = accent.copy(alpha = 0.55f)
    val roofStroke2d = accent.copy(alpha = 0.22f)
    val hazard = tokenColor(tokens.hazards.color, tokens.hazards.opacity)
    val glow = tokenColor(tokens.routeGlow.color)
    val glowWidth = tokens.routeGlow.width
    val core = tokenColor(tokens.routeCore.color, tokens.routeCore.opacity)
    val coreWidth = tokens.routeCore.width
}

// Heading-up vector minimap drawn straight from Sidecar corridor geometry; the watch never decodes map tiles.
@Composable
fun ChaseRadarCanvas(
    scene: RadarScene,
    pose: () -> RadarPose,
    speedKmh: Int,
    style: WatchHudStyle,
    tokens: ThemeTokens,
    showBuildings: Boolean,
    showHazards: Boolean,
    ambient: Boolean,
    dimmed: Boolean,
    isRound: Boolean,
    modifier: Modifier = Modifier,
    // Nobody in always-on, where a place would be old before the screen shows it.
    riders: () -> List<RadarRider> = { emptyList() },
    // Which part of the height the words above and below leave free. It depends on the watch, the size of its text and a status.
    betweenWords: () -> ClosedFloatingPointRange<Float> = { BETWEEN_WORDS },
) {
    val palette = remember(tokens) { RadarPalette(tokens) }
    val text = rememberTextMeasurer(cacheSize = MAX_MARKS)
    val scratch = remember { Scratch() }
    Canvas(modifier = modifier) {
        val p = pose()
        if (ambient) {
            drawAmbientRadar(scene, ChaseCamera.ambient(size.width, size.height, p.headingDeg, speedKmh), p, scratch)
        } else {
            val camera = ChaseCamera.create(size.width, size.height, p.headingDeg, speedKmh, style)
            drawInteractiveRadar(scene, camera, p, palette, scratch, showBuildings, showHazards, dimmed, isRound, riders(), betweenWords(), text)
        }
    }
}

internal class Scratch {
    val a = FloatArray(2)
    val b = FloatArray(2)
    val path = Path()
}

internal const val PROTOTYPE_VIEWPORT = 320f

// One for each of the others in a full group.
private const val MAX_MARKS = 20
private const val PROTOTYPE_WORLD_SCALE = 1.65f
// Real corridors are far denser than the prototype's hand-drawn grid, so strokes are thinned to stay legible.
private const val ROAD_WIDTH_TUNE = 0.6f
private const val ROUTE_WIDTH_TUNE = 0.8f
private const val REFERENCE_LOOKAHEAD_M = 220f

private fun DrawScope.widthUnit(camera: ChaseCamera): Float {
    val lookahead = camera.heightPx * ChaseCamera.RIDER_Y_FRACTION / camera.pixelsPerMeter
    return size.width / PROTOTYPE_VIEWPORT * PROTOTYPE_WORLD_SCALE * (REFERENCE_LOOKAHEAD_M / lookahead)
}

internal fun DrawScope.drawInteractiveRadar(
    scene: RadarScene,
    camera: ChaseCamera,
    pose: RadarPose,
    palette: RadarPalette,
    scratch: Scratch,
    showBuildings: Boolean,
    showHazards: Boolean,
    dimmed: Boolean,
    isRound: Boolean,
    riders: List<RadarRider> = emptyList(),
    betweenWords: ClosedFloatingPointRange<Float> = BETWEEN_WORDS,
    text: TextMeasurer? = null,
) {
    drawRect(palette.background)
    val unit = widthUnit(camera)
    val margin = size.width * 0.15f
    val corridor = scene.corridor

    if (corridor != null) {
        for (ring in corridor.water) {
            if (buildPath(scratch.path, ring.xs, ring.ys, pose, camera, scratch.a, close = true)) {
                drawPath(scratch.path, palette.water)
            }
        }
        val classes = arrayOf(CorridorRoadClass.MINOR, CorridorRoadClass.PATH, CorridorRoadClass.MEDIUM, CorridorRoadClass.MAJOR)
        for (roadClass in classes) {
            val (color, width) = when (roadClass) {
                CorridorRoadClass.MAJOR -> palette.major to palette.majorWidth * 2.8f
                CorridorRoadClass.MEDIUM -> palette.medium to palette.mediumWidth * 2.8f
                CorridorRoadClass.PATH -> palette.bike to palette.bikeWidth * 2.2f
                else -> palette.minor to max(2f, palette.minorWidth * 3f)
            }
            val px = width * unit * ROAD_WIDTH_TUNE
            for (line in corridor.roads) {
                if (line.roadClass != roadClass) continue
                drawGroundPolyline(line.xs, line.ys, pose, camera, scratch, color, px, margin)
            }
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(unit * 4f, unit * 5f))
        for (line in corridor.roads) {
            if (line.roadClass != CorridorRoadClass.MAJOR) continue
            if (buildPath(scratch.path, line.xs, line.ys, pose, camera, scratch.a, close = false)) {
                drawPath(scratch.path, palette.majorDash, style = Stroke(width = max(1f, unit * 0.7f), pathEffect = dash))
            }
        }

        if (showBuildings && corridor.buildings.isNotEmpty()) {
            drawBuildings(scene, camera, pose, palette, scratch, margin)
        }

        if (showHazards) {
            for (i in corridor.hazardXs.indices) {
                camera.project(corridor.hazardXs[i] - pose.x, corridor.hazardYs[i] - pose.y, 0f, scratch.a)
                val x = scratch.a[0]
                val y = scratch.a[1]
                if (x < -margin || x > size.width + margin || y < -margin || y > size.height + margin) continue
                drawHazardBlip(Offset(x, y), unit * 3.4f, palette.hazard)
            }
        }
    }

    val remaining = scene.remainingRoute(pose.x, pose.y)
    if (!remaining.isEmpty && buildPath(scratch.path, remaining.xs, remaining.ys, pose, camera, scratch.a, close = false)) {
        val glowAlpha = if (dimmed) 0.28f else 1f
        val glowPx = palette.glowWidth * 2.1f * unit * ROUTE_WIDTH_TUNE
        drawPath(scratch.path, palette.glow.copy(alpha = 0.30f * glowAlpha), style = Stroke(glowPx * 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(scratch.path, palette.glow.copy(alpha = 0.85f * glowAlpha), style = Stroke(glowPx, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val corePx = max(3f, palette.coreWidth) * unit * ROUTE_WIDTH_TUNE * 0.6f
        drawPath(scratch.path, palette.core.copy(alpha = if (dimmed) 0.55f else 1f), style = Stroke(corePx, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val last = remaining.xs.size - 1
        camera.project(remaining.xs[last] - pose.x, remaining.ys[last] - pose.y, 0f, scratch.a)
        drawDestinationBlip(Offset(scratch.a[0], scratch.a[1]), unit * 4.2f, palette.glow, palette.core)
    }

    if (camera.is3d) {
        drawRect(
            brush = Brush.verticalGradient(
                0f to palette.background.copy(alpha = 0.92f),
                0.24f to palette.background.copy(alpha = 0f),
                endY = size.height,
            ),
        )
    }
    val radius = if (isRound) size.minDimension / 2f else size.minDimension * 0.72f
    drawRect(
        brush = Brush.radialGradient(
            0.62f to Color.Transparent,
            1f to palette.background.copy(alpha = 0.85f),
            center = center,
            radius = radius,
        ),
    )
    // Over the dark edge, which would hide who is far ahead, and under this rider's own arrow.
    if (text != null && riders.isNotEmpty()) {
        drawRiders(RadarRiderLayout.place(riders, camera, pose, isRound, betweenWords), pose.headingDeg, palette.background, text, scratch.path)
    }
    drawRiderChevron(Offset(camera.pivotX, camera.pivotY), size.width / PROTOTYPE_VIEWPORT, palette.accent, filled = true)
    if (dimmed) drawRect(Black.copy(alpha = 0.35f))
}

private fun DrawScope.drawAmbientRadar(scene: RadarScene, camera: ChaseCamera, pose: RadarPose, scratch: Scratch) {
    drawRect(Black)
    val unit = size.width / PROTOTYPE_VIEWPORT
    // The next turn is written below the rider, so nothing is drawn there.
    clipRect(bottom = camera.pivotY) {
        val remaining = scene.remainingRoute(pose.x, pose.y)
        for (piece in scene.branches) {
            // Junctions already ridden would hang in the air, because the route behind the rider is not drawn.
            if (piece.routeAt < remaining.startAt) continue
            camera.project(piece.x1 - pose.x, piece.y1 - pose.y, 0f, scratch.a)
            camera.project(piece.x2 - pose.x, piece.y2 - pose.y, 0f, scratch.b)
            drawLine(
                color = AmbientRoad.copy(alpha = piece.alpha),
                start = Offset(scratch.a[0], scratch.a[1]),
                end = Offset(scratch.b[0], scratch.b[1]),
                strokeWidth = unit * 3f,
            )
        }
        if (!remaining.isEmpty && buildPath(scratch.path, remaining.xs, remaining.ys, pose, camera, scratch.a, close = false)) {
            // A black edge keeps the route apart from the side roads it crosses.
            drawPath(scratch.path, Black, style = Stroke(unit * 11f, join = StrokeJoin.Round))
            drawPath(scratch.path, AmbientRoute, style = Stroke(unit * 6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            val last = remaining.xs.size - 1
            camera.project(remaining.xs[last] - pose.x, remaining.ys[last] - pose.y, 0f, scratch.a)
            drawCircle(AmbientRoute, radius = unit * 7f, center = Offset(scratch.a[0], scratch.a[1]), style = Stroke(unit * 2.2f))
        }
    }
    drawRiderChevron(Offset(camera.pivotX, camera.pivotY), unit, AmbientInk, filled = false)
}

private fun DrawScope.drawGroundPolyline(
    xs: FloatArray,
    ys: FloatArray,
    pose: RadarPose,
    camera: ChaseCamera,
    scratch: Scratch,
    color: Color,
    widthPx: Float,
    margin: Float,
) {
    if (xs.size < 2) return
    var fPrev = camera.project(xs[0] - pose.x, ys[0] - pose.y, 0f, scratch.a)
    for (i in 1 until xs.size) {
        val f = camera.project(xs[i] - pose.x, ys[i] - pose.y, 0f, scratch.b)
        val ax = scratch.a[0]
        val ay = scratch.a[1]
        val bx = scratch.b[0]
        val by = scratch.b[1]
        val offscreen = (ax < -margin && bx < -margin) || (ax > size.width + margin && bx > size.width + margin) ||
            (ay < -margin && by < -margin) || (ay > size.height + margin && by > size.height + margin)
        if (!offscreen) {
            // Per-segment width follows perspective so far roads taper toward the horizon in 3D.
            drawLine(color, Offset(ax, ay), Offset(bx, by), strokeWidth = widthPx * (fPrev + f) * 0.5f, cap = StrokeCap.Round)
        }
        scratch.a[0] = bx
        scratch.a[1] = by
        fPrev = f
    }
}

private fun DrawScope.drawBuildings(
    scene: RadarScene,
    camera: ChaseCamera,
    pose: RadarPose,
    palette: RadarPalette,
    scratch: Scratch,
    margin: Float,
) {
    val corridor = scene.corridor ?: return
    val extrude = camera.is3d
    val projected = RadarBuildingProjector.project(camera, corridor.buildings, pose.x, pose.y, extrude, margin)
    val path = scratch.path
    val edgeStroke = Stroke(width = 0.7f * size.width / PROTOTYPE_VIEWPORT, join = StrokeJoin.Round)
    val roofStroke = Stroke(width = 1f * size.width / PROTOTYPE_VIEWPORT, join = StrokeJoin.Round)
    val wallEdge = Black.copy(alpha = 0.45f)
    for (b in projected) {
        val n = b.baseXs.size
        if (extrude) {
            for (e in b.wallOrder) {
                val nx = (e + 1) % n
                path.reset()
                path.moveTo(b.baseXs[e], b.baseYs[e])
                path.lineTo(b.baseXs[nx], b.baseYs[nx])
                path.lineTo(b.topXs[nx], b.topYs[nx])
                path.lineTo(b.topXs[e], b.topYs[e])
                path.close()
                drawPath(path, if (b.wallLit[e]) palette.wallLight else palette.wallDark)
                drawPath(path, wallEdge, style = edgeStroke)
            }
        }
        path.reset()
        path.moveTo(b.topXs[0], b.topYs[0])
        for (i in 1 until n) path.lineTo(b.topXs[i], b.topYs[i])
        path.close()
        drawPath(path, if (extrude) palette.roof else palette.footprint)
        drawPath(path, if (extrude) palette.roofStroke3d else palette.roofStroke2d, style = roofStroke)
    }
}

private fun buildPath(
    path: Path,
    xs: FloatArray,
    ys: FloatArray,
    pose: RadarPose,
    camera: ChaseCamera,
    tmp: FloatArray,
    close: Boolean,
): Boolean {
    if (xs.size < 2) return false
    path.reset()
    camera.project(xs[0] - pose.x, ys[0] - pose.y, 0f, tmp)
    path.moveTo(tmp[0], tmp[1])
    for (i in 1 until xs.size) {
        camera.project(xs[i] - pose.x, ys[i] - pose.y, 0f, tmp)
        path.lineTo(tmp[0], tmp[1])
    }
    if (close) path.close()
    return true
}

private fun DrawScope.drawHazardBlip(center: Offset, radius: Float, color: Color) {
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        lineTo(center.x + radius * 0.9f, center.y + radius * 0.7f)
        lineTo(center.x - radius * 0.9f, center.y + radius * 0.7f)
        close()
    }
    drawPath(path, color)
    drawPath(path, Black, style = Stroke(radius * 0.25f, join = StrokeJoin.Round))
}

private fun DrawScope.drawDestinationBlip(center: Offset, radius: Float, ring: Color, dot: Color) {
    drawCircle(ring.copy(alpha = 0.35f), radius = radius * 1.6f, center = center)
    drawCircle(ring, radius = radius, center = center, style = Stroke(radius * 0.35f))
    drawCircle(dot, radius = radius * 0.4f, center = center)
}

// Prototype player blip: an upward chevron at the rider pivot, outline-only in ambient to avoid lit fills.
private fun DrawScope.drawRiderChevron(center: Offset, unit: Float, color: Color, filled: Boolean) {
    val s = unit * 1.15f
    val path = Path().apply {
        moveTo(center.x, center.y - 13f * s)
        lineTo(center.x + 9.5f * s, center.y + 10f * s)
        lineTo(center.x, center.y + 5f * s)
        lineTo(center.x - 9.5f * s, center.y + 10f * s)
        close()
    }
    if (filled) {
        drawCircle(color.copy(alpha = 0.22f), radius = 17f * s, center = center)
        drawPath(path, color)
        drawPath(path, Black, style = Stroke(2f * s, join = StrokeJoin.Round))
    } else {
        drawPath(path, Black)
        drawPath(path, color, style = Stroke(2.4f * s, join = StrokeJoin.Round))
    }
}
