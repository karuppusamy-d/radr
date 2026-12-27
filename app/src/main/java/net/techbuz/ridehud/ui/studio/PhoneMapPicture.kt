package net.techbuz.ridehud.ui.studio

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import net.techbuz.ridehud.R
import net.techbuz.ridehud.map.LayerPaint
import net.techbuz.ridehud.map.MapTokenPaint
import net.techbuz.ridehud.map.RideHudMapLayers
import net.techbuz.ridehud.core.hud.CachedPicture
import net.techbuz.ridehud.core.hud.RadarLine
import net.techbuz.ridehud.core.hud.SampleRide
import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.ThemeTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

data class PhoneMapSampleLabels(
    val stops: List<String> = SampleRide.stops.map { it.name },
    val areas: List<String> = SampleRide.areas.map { it.name },
    val roadNames: List<String> = SampleRide.roadNames.map { it.name },
)

@Composable
fun rememberPhoneMapSampleLabels(): PhoneMapSampleLabels = PhoneMapSampleLabels(
    stops = listOf(
        stringResource(R.string.studio_sample_stop_fuel),
        stringResource(R.string.studio_sample_stop_hospital),
        stringResource(R.string.studio_sample_stop_cafe),
    ),
    areas = listOf(
        stringResource(R.string.studio_sample_area_park),
        stringResource(R.string.studio_sample_area_lake),
        stringResource(R.string.studio_sample_area_district),
    ),
    roadNames = listOf(
        stringResource(R.string.studio_sample_road_station),
        stringResource(R.string.studio_sample_road_lake),
        stringResource(R.string.studio_sample_road_mill),
    ),
)

private data class PhoneMapKey(val tokens: ThemeTokens, val labels: PhoneMapSampleLabels)

// A theme on the phone map, small enough for a list tile, so names are left out.
@Composable
fun PhoneMapPicture(
    tokens: ThemeTokens,
    modifier: Modifier = Modifier,
    labels: PhoneMapSampleLabels = rememberPhoneMapSampleLabels(),
) {
    CachedPicture(PhoneMapKey(tokens, labels), hexColor(tokens.background), modifier) { text ->
        drawPhoneMap(tokens, text, PhoneMapView(centerX = 62f, centerY = -14f, metersPerDp = 3.5f, lineScale = 0.82f, markerScale = 0.62f, names = false), labels)
    }
}

// lineScale is how much wider than at zoom 14 the lines are.
class PhoneMapView(val centerX: Float, val centerY: Float, val metersPerDp: Float, val lineScale: Float, val markerScale: Float, val names: Boolean)

val LargePhoneMapView = PhoneMapView(centerX = 92f, centerY = -28f, metersPerDp = 1.75f, lineScale = 1.35f, markerScale = 1f, names = true)

private fun LayerPaint.fill(): Color = hexColor(color, opacity)

// Takes every color, width and opacity from MapTokenPaint, so the picture changes whenever the real map style does.
fun DrawScope.drawPhoneMap(
    tokens: ThemeTokens,
    text: TextMeasurer,
    view: PhoneMapView,
    labels: PhoneMapSampleLabels = PhoneMapSampleLabels(),
) {
    fun paint(layer: String): LayerPaint = MapTokenPaint.paintFor(layer, tokens)!!
    val metersToPx = density / view.metersPerDp
    fun at(x: Float, y: Float) = Offset(center.x + (x - view.centerX) * metersToPx, center.y - (y - view.centerY) * metersToPx)
    val path = Path()
    fun trace(xs: FloatArray, ys: FloatArray, close: Boolean = false): Path = path.apply {
        reset()
        xs.indices.forEach { i -> at(xs[i], ys[i]).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
        if (close) close()
    }
    fun widthPx(layer: LayerPaint) = layer.width!! * view.lineScale * density
    fun road(line: RadarLine, layer: LayerPaint) =
        drawPath(trace(line.xs, line.ys), layer.fill(), style = Stroke(widthPx(layer), cap = StrokeCap.Round, join = StrokeJoin.Round))
    fun dot(x: Float, y: Float, radiusDp: Float, fill: Color, ring: String? = null, ringDp: Float = 0f) {
        drawCircle(fill, radiusDp * view.markerScale * density, at(x, y))
        if (ring != null) drawCircle(hexColor(ring), radiusDp * view.markerScale * density, at(x, y), style = Stroke(ringDp * view.markerScale * density))
    }

    clipRect {
        drawRect(paint(RideHudMapLayers.BACKGROUND).fill())
        drawPath(trace(SampleRide.park.xs, SampleRide.park.ys, close = true), paint(RideHudMapLayers.LANDUSE).fill())
        drawPath(trace(SampleRide.lake.xs, SampleRide.lake.ys, close = true), paint(RideHudMapLayers.WATER).fill())
        val layers = listOf(
            CorridorRoadClass.MINOR to RideHudMapLayers.ROADS_MINOR,
            CorridorRoadClass.MEDIUM to RideHudMapLayers.ROADS_MEDIUM,
            CorridorRoadClass.MAJOR to RideHudMapLayers.ROADS_MAJOR,
            CorridorRoadClass.PATH to RideHudMapLayers.BIKE_LANES,
        )
        layers.forEach { (roadClass, layer) -> SampleRide.roads.forEach { if (it.roadClass == roadClass) road(it, paint(layer)) } }

        val building = paint(RideHudMapLayers.BUILDINGS_FLAT)
        val outline = hexColor(tokens.hudAccent, MapTokenPaint.BUILDING_OUTLINE_ALPHA)
        SampleRide.buildings.forEach { house ->
            trace(house.xs, house.ys, close = true)
            drawPath(path, building.fill())
            drawPath(path, outline, style = Stroke(0.7f * density))
        }

        val glow = paint(RideHudMapLayers.ROUTE_GLOW)
        trace(SampleRide.route.xs, SampleRide.route.ys)
        drawIntoCanvas { canvas ->
            val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = glow.fill().toArgb()
                style = Paint.Style.STROKE
                strokeWidth = widthPx(glow)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                maskFilter = BlurMaskFilter((glow.blur!! * view.lineScale * GLOW_BLUR * density).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
            }
            canvas.nativeCanvas.drawPath(path.asAndroidPath(), brush)
        }
        road(SampleRide.route, paint(RideHudMapLayers.ROUTE_CORE))

        SampleRide.stops.forEach { dot(it.x, it.y, 4.6f, hexColor(MapTokenPaint.POI_FILL), MapTokenPaint.POI_KIND_COLORS.getValue(it.kind), 2f) }
        val hazard = paint(RideHudMapLayers.HAZARDS)
        SampleRide.hazardXs.indices.forEach { dot(SampleRide.hazardXs[it], SampleRide.hazardYs[it], 4.4f, hazard.fill(), MapTokenPaint.MARKER_STROKE, 1.2f) }

        if (view.names) {
            val label = paint(RideHudMapLayers.LABELS_ROADS)
            fun name(value: String, center: Offset, sizeDp: Float, weight: FontWeight, degrees: Float = 0f) {
                // Map names keep their size on the real map whatever the font size setting is, so these do too.
                val style = TextStyle(fontSize = (sizeDp * density).toSp(), fontWeight = weight)
                val layout: TextLayoutResult = text.measure(value, style, maxLines = 1, softWrap = false)
                val topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f)
                // Half a name at the edge reads as a mistake, so it is left out.
                val upright = abs(degrees) > 45f
                val halfWidth = (if (upright) layout.size.height else layout.size.width) / 2f
                val halfHeight = (if (upright) layout.size.width else layout.size.height) / 2f
                if (center.x < halfWidth || center.x > size.width - halfWidth || center.y < halfHeight || center.y > size.height - halfHeight) return
                rotate(degrees, center) {
                    drawText(layout, hexColor(label.strokeColor!!), topLeft, drawStyle = Stroke(sizeDp * 0.26f * density, join = StrokeJoin.Round))
                    // Text keeps the last draw style it was given, so the fill has to be asked for.
                    drawText(layout, label.fill(), topLeft, drawStyle = Fill)
                }
            }
            SampleRide.roadNames.forEachIndexed { index, road ->
                val line = road.road
                val displayName = labels.roadNames.getOrElse(index) { road.name }
                if (road.horizontal) {
                    val i = (1 until line.xs.size).first { road.at >= line.xs[it - 1] && road.at <= line.xs[it] }
                    val dx = line.xs[i] - line.xs[i - 1]
                    val dy = line.ys[i] - line.ys[i - 1]
                    val y = line.ys[i - 1] + dy * (road.at - line.xs[i - 1]) / dx
                    name(displayName, at(road.at, y), 11.5f, FontWeight.Medium, degrees = -(atan2(dy, dx) * 180f / PI.toFloat()))
                } else {
                    name(displayName, at(-10f, road.at), 11.5f, FontWeight.Medium, degrees = -90f)
                }
            }
            SampleRide.areas.forEachIndexed { index, area ->
                val displayName = labels.areas.getOrElse(index) { area.name }
                name(displayName, at(area.x, area.y), if (area.kind == "district") 13f else 11f, FontWeight.SemiBold)
            }
            SampleRide.stops.forEachIndexed { index, stop ->
                val displayName = labels.stops.getOrElse(index) { stop.name }
                name(displayName, at(stop.x, stop.y) + Offset(0f, 13f * density), 10.5f, FontWeight.Medium)
            }
        }

        val end = SampleRide.route
        dot(end.xs.last(), end.ys.last(), 8f, paint(RideHudMapLayers.DESTINATION_PIN).fill(), MapTokenPaint.MARKER_STROKE, 2.5f)
        dot(SampleRide.RIDER_X, SampleRide.RIDER_Y, 20f, paint(RideHudMapLayers.RIDER_HALO).fill())
        drawRider(at(SampleRide.RIDER_X, SampleRide.RIDER_Y), view.markerScale * 1.15f * density, paint(RideHudMapLayers.RIDER).fill())
    }
}

private fun DrawScope.drawRider(at: Offset, scale: Float, color: Color) {
    val chevron = Path().apply {
        moveTo(at.x, at.y - 11f * scale)
        lineTo(at.x + 8.5f * scale, at.y + 9f * scale)
        lineTo(at.x, at.y + 4.5f * scale)
        lineTo(at.x - 8.5f * scale, at.y + 9f * scale)
        close()
    }
    drawPath(chevron, color)
    drawPath(chevron, hexColor(MapTokenPaint.MARKER_STROKE), style = Stroke(1.8f * scale, join = StrokeJoin.Round))
}

// MapLibre fades a blurred line out inside its width, which looks tighter than a blur of the same size here.
private const val GLOW_BLUR = 0.6f
