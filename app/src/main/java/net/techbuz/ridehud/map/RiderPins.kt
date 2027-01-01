package net.techbuz.ridehud.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.haversineMeters
import net.techbuz.ridehud.domain.group.GroupRideRules
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.sqrt

// Another rider of the group ride. [rider] tells them apart. [mark] is an initial and never a name. [age] says how old the place is, when that matters.
data class RiderPin(val rider: Int, val point: GeoPoint, val mark: String, val isOld: Boolean = false, val age: String? = null) {
    // Where somebody is must not end up in a log.
    override fun toString(): String = "RiderPin"
}

internal class PinColors(val fill: String, val ink: String, val rim: String)

// What a style needs for the pins. Apart from the style itself, because MapLibre cannot make one in a test.
internal interface PinCanvas {
    // False when a newer style has replaced this one, and MapLibre would throw.
    val isReady: Boolean

    fun put(image: String, bitmap: Bitmap)

    fun remove(image: String)

    fun show(pins: FeatureCollection, areThereAny: Boolean)
}

internal class StylePins(private val style: Style) : PinCanvas {
    override val isReady: Boolean get() = style.isFullyLoaded

    override fun put(image: String, bitmap: Bitmap) = style.addImage(image, bitmap)

    override fun remove(image: String) = style.removeImage(image)

    override fun show(pins: FeatureCollection, areThereAny: Boolean) {
        style.getSourceAs<GeoJsonSource>(RideHudMapLayers.SOURCE_RIDER_PINS)?.setGeoJson(pins)
        style.getLayer(RideHudMapLayers.ROUTE_OVER_PINS)?.setProperties(PropertyFactory.visibility(if (areThereAny) Property.VISIBLE else Property.NONE))
    }
}

// Reads [pins] in a flow and not in the composition, so a rider who moves changes one source of the map and draws nothing else again.
@Composable
internal fun ShowRiderPins(canvas: PinCanvas?, tokens: ThemeTokens, density: Float, glides: Boolean = true, pins: () -> List<RiderPin>) {
    val latest by rememberUpdatedState(pins)
    val mayGlide by rememberUpdatedState(glides)
    LaunchedEffect(canvas, tokens.hudAccent, tokens.background) {
        if (canvas == null) return@LaunchedEffect
        // Starts empty for new colours too, so every image is drawn again over the one with the same name.
        var drawn = emptySet<String>()
        var places = emptyMap<Int, GeoPoint>()
        snapshotFlow { latest() }.collectLatest { shown ->
            if (!canvas.isReady) return@collectLatest
            val looks = shown.associateBy(RiderPinBitmaps::image)
            (looks - drawn).forEach { (image, pin) -> canvas.put(image, RiderPinBitmaps.draw(pin, tokens, density)) }
            val from = places
            fun showAt(share: Double) {
                val now = shown.map { pin -> pin.copy(point = pin.pointAt(share, from[pin.rider])) }
                places = now.associate { it.rider to it.point }
                canvas.show(FeatureCollection.fromFeatures(now.map(::feature)), now.isNotEmpty())
            }
            val steps = if (mayGlide && shown.any { it.glidesFrom(from[it.rider]) }) GLIDE_STEPS else 1
            showAt(1.0 / steps)
            // Only after the source stopped using them. An age changes every minute, so they would pile up on a long ride.
            (drawn - looks.keys).forEach(canvas::remove)
            drawn = looks.keys.toSet()
            for (step in 2..steps) {
                delay(GroupRideRules.GLIDE_MS / GLIDE_STEPS)
                if (!canvas.isReady) return@collectLatest
                showAt(step.toDouble() / steps)
            }
        }
    }
}

// Ten times a second looks smooth at the size of a pin, and every time the map draws again.
private const val GLIDE_STEPS = 10

// Somebody who was not heard for a while is at once where they are now. Nobody has seen them ride there.
private const val MAX_GLIDE_METERS = 300.0

private fun RiderPin.glidesFrom(before: GeoPoint?) = before != null && before != point && haversineMeters(before, point) <= MAX_GLIDE_METERS

private fun RiderPin.pointAt(share: Double, before: GeoPoint?): GeoPoint {
    if (before == null || share >= 1.0 || !glidesFrom(before)) return point
    return GeoPoint(before.latitude + (point.latitude - before.latitude) * share, before.longitude + (point.longitude - before.longitude) * share)
}

private fun feature(pin: RiderPin): Feature = Feature.fromGeometry(Point.fromLngLat(pin.point.longitude, pin.point.latitude)).apply {
    addStringProperty(RideHudMapLayers.PROP_IMAGE, RiderPinBitmaps.image(pin))
}

// A disc up and to the right of the place. There it clears the road ahead, a road that crosses, and this rider's own arrow at the same place.
internal object RiderPinBitmaps {
    // The place is this far from the left and the bottom edge of the image, and the disc this far from the place in both directions.
    const val PLACE_DP = 4f
    const val DISC_DP = 25f
    const val RADIUS_DP = 14f
    private const val RIM_DP = 2f
    private const val PLACE_RADIUS_DP = 3f
    private const val AGE_GAP_DP = 5f
    private const val AGE_SIZE_DP = 13f

    // Drawn here like the letters of the stops, because a rider's own basemap may bring no font.
    fun image(pin: RiderPin): String = "${RideHudMapLayers.IMAGE_RIDER_PIN_PREFIX}${if (pin.isOld) "old" else "live"}-${pin.mark}-${pin.age.orEmpty()}"

    fun colors(isOld: Boolean, tokens: ThemeTokens): PinColors {
        val fill = if (isOld) tokens.background else tokens.hudAccent
        val ink = inkOn(fill)
        // The rim of an old pin is its sign, and the one of a live pin sets it off from a light map.
        return PinColors(fill, ink, rim = if (isOld) ink else MapTokenPaint.MARKER_STROKE)
    }

    fun draw(pin: RiderPin, tokens: ThemeTokens, density: Float): Bitmap {
        val colors = colors(pin.isOld, tokens)
        val agePaint = textPaint(inkOn(tokens.background), AGE_SIZE_DP * density).apply { textAlign = Paint.Align.LEFT }
        val disc = (PLACE_DP + DISC_DP) * density
        val radius = RADIUS_DP * density
        val ageX = disc + radius + AGE_GAP_DP * density
        val width = if (pin.age == null) disc + radius + RIM_DP * density else ageX + agePaint.measureText(pin.age) + 3f * density
        val bitmap = createBitmap(ceil(width).toInt(), ceil(disc + radius + RIM_DP * density).toInt())
        val canvas = Canvas(bitmap)
        val middle = radius + RIM_DP * density
        val place = PLACE_DP * density
        val placeY = bitmap.height - place
        // Where the stem meets the disc.
        val edge = radius / sqrt(2f)
        // The stem twice, so that it can be seen over a light and over a dark map.
        canvas.drawLine(place, placeY, disc - edge, middle + edge, strokePaint(inkOn(colors.rim), 3f * density))
        canvas.drawLine(place, placeY, disc - edge, middle + edge, strokePaint(colors.rim, 1.5f * density))
        canvas.drawCircle(place, placeY, PLACE_RADIUS_DP * density, fillPaint(colors.rim))
        canvas.drawCircle(disc, middle, radius, fillPaint(colors.fill))
        val rim = strokePaint(colors.rim, RIM_DP * density)
        if (pin.isOld) rim.pathEffect = DashPathEffect(floatArrayOf(4f * density, 3f * density), 0f)
        canvas.drawCircle(disc, middle, radius, rim)
        val markPaint = textPaint(colors.ink, (if (pin.mark.length > 1) 12f else 15f) * density)
        canvas.drawText(pin.mark, disc, middle.centred(markPaint), markPaint)
        if (pin.age != null) {
            canvas.drawText(pin.age, ageX, middle.centred(agePaint), Paint(agePaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f * density
                strokeJoin = Paint.Join.ROUND
                color = SidecarColors.toArgb(tokens.background)
            })
            canvas.drawText(pin.age, ageX, middle.centred(agePaint), agePaint)
        }
        return bitmap
    }

    // Themes choose their own colours, so black or white is taken by contrast and not from the theme.
    fun inkOn(fill: String): String = if (contrast(fill, WHITE) >= contrast(fill, BLACK)) WHITE else BLACK

    fun contrast(a: String, b: String): Double {
        val (dark, light) = listOf(luminance(a), luminance(b)).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun luminance(hex: String): Double {
        val argb = SidecarColors.toArgb(hex)
        fun part(shift: Int) = (((argb ushr shift) and 0xFF) / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * part(16) + 0.7152 * part(8) + 0.0722 * part(0)
    }

    private fun Float.centred(paint: Paint) = this - (paint.ascent() + paint.descent()) / 2f

    private fun textPaint(hex: String, size: Float) = fillPaint(hex).apply {
        textSize = size
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private fun fillPaint(hex: String) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SidecarColors.toArgb(hex) }

    private fun strokePaint(hex: String, width: Float) = fillPaint(hex).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
    }

    private const val WHITE = "#FFFFFF"
    private const val BLACK = "#000000"
}
