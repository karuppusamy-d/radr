package net.techbuz.ridehud.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.core.graphics.createBitmap
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.haversineMeters
import net.techbuz.ridehud.data.settings.DimMapMotion
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.domain.group.GroupRideRules
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

// Another rider of the group ride. [rider] tells them apart. [mark] is an initial and never a name. [age] says how old the place is, when that matters. [heading] is null for somebody who is not moving.
data class RiderPin(val rider: Int, val point: GeoPoint, val mark: String, val isOld: Boolean = false, val age: String? = null, val heading: Double? = null) {
    // Where somebody is must not end up in a log.
    override fun toString(): String = "RiderPin"
}

// [brightness] is below 1 in the dim view, where nothing may be brighter than the rest.
data class RiderPinStyle(val look: RiderLook = RiderLook.DEFAULT, val brightness: Float = 1f)

internal class PinColors(val fill: String, val ink: String, val rim: String)

// What a style needs for the pins. Apart from the style itself, because MapLibre cannot make one in a test.
internal interface PinCanvas {
    // False when a newer style has replaced this one, and MapLibre would throw.
    val isReady: Boolean

    fun put(image: String, bitmap: Bitmap)

    fun remove(image: String)

    // How far the place is from the left and the bottom edge of each image.
    fun anchor(placeDp: Float)

    fun show(pins: FeatureCollection, isUnderRoute: Boolean)
}

internal class StylePins(private val style: Style) : PinCanvas {
    override val isReady: Boolean get() = style.isFullyLoaded

    override fun put(image: String, bitmap: Bitmap) = style.addImage(image, bitmap)

    override fun remove(image: String) = style.removeImage(image)

    override fun anchor(placeDp: Float) {
        style.getLayer(RideHudMapLayers.RIDER_PINS)?.setProperties(PropertyFactory.iconOffset(arrayOf(-placeDp, placeDp)))
    }

    override fun show(pins: FeatureCollection, isUnderRoute: Boolean) {
        style.getSourceAs<GeoJsonSource>(RideHudMapLayers.SOURCE_RIDER_PINS)?.setGeoJson(pins)
        style.getLayer(RideHudMapLayers.ROUTE_OVER_PINS)?.setProperties(PropertyFactory.visibility(if (isUnderRoute) Property.VISIBLE else Property.NONE))
    }
}

// Reads [pins] in a flow and not in the composition, so a rider who moves changes one source of the map and draws nothing else again.
// Every change draws the whole map, so in the dim view [motion] also counts for the pins. Null while nobody can see the map.
@Composable
internal fun ShowRiderPins(canvas: PinCanvas?, tokens: ThemeTokens, density: Float, style: RiderPinStyle = RiderPinStyle(), motion: DimMapMotion? = DimMapMotion.SMOOTH, pins: () -> List<RiderPin>) {
    val latest by rememberUpdatedState(pins)
    val drawn = remember(canvas) { mutableSetOf<String>() }
    LaunchedEffect(canvas, tokens.hudAccent, tokens.background, style, motion) {
        if (canvas == null || motion == null) return@LaunchedEffect
        // For new colours and another look every image is drawn again, over the one with the same name.
        var isNew = true
        var places = emptyMap<Int, GeoPoint>()
        suspend fun show(shown: List<RiderPin>) {
            if (!canvas.isReady) return
            val looks = shown.associateBy { RiderPinBitmaps.image(it, style.look) }
            if (isNew) {
                canvas.anchor(RiderPinBitmaps.placeDp(style.look))
                if (style.look == RiderLook.DIRECTION) canvas.put(RideHudMapLayers.IMAGE_RIDER_HEADING, RiderPinBitmaps.drawHeading(style, density))
            }
            looks.forEach { (image, pin) -> if (isNew || image !in drawn) canvas.put(image, RiderPinBitmaps.draw(pin, style, tokens, density)) }
            isNew = false
            drawn += looks.keys
            val from = places
            fun showAt(share: Double) {
                val now = shown.map { pin -> pin.copy(point = pin.pointAt(share, from[pin.rider])) }
                places = now.associate { it.rider to it.point }
                canvas.show(FeatureCollection.fromFeatures(now.map { feature(it, style.look) }), isUnderRoute = style.look == RiderLook.PIN && now.isNotEmpty())
            }
            val steps = if (motion == DimMapMotion.SMOOTH && shown.any { it.glidesFrom(from[it.rider]) }) GLIDE_STEPS else 1
            showAt(1.0 / steps)
            // Only after the source stopped using them. An age changes every minute, so they would pile up on a long ride.
            (drawn - looks.keys).forEach(canvas::remove)
            drawn.retainAll(looks.keys)
            for (step in 2..steps) {
                delay(GroupRideRules.GLIDE_MS / GLIDE_STEPS)
                if (!canvas.isReady) return
                showAt(step.toDouble() / steps)
            }
        }
        val changes = snapshotFlow { latest() }
        when (motion) {
            DimMapMotion.SMOOTH -> changes.collectLatest(::show)
            DimMapMotion.TEN_PER_SECOND -> changes.showEvery(STEP_MS, ::show)
            DimMapMotion.ONCE_PER_SECOND -> changes.showEvery(1_000, ::show)
        }
    }
}

// Always the newest, and nothing in between.
private suspend fun Flow<List<RiderPin>>.showEvery(ms: Long, show: suspend (List<RiderPin>) -> Unit) = conflate().collect {
    show(it)
    delay(ms)
}

// Between two of these a fast rider moves by less than the width of a disc, and the map, which has its own ten steps a second, draws only twice more.
private const val STEP_MS = 500L

// Ten times a second looks smooth at the size of a pin, and every time the map draws again.
private const val GLIDE_STEPS = 10

// Somebody who was not heard for a while is at once where they are now. Nobody has seen them ride there.
private const val MAX_GLIDE_METERS = 300.0

private fun RiderPin.glidesFrom(before: GeoPoint?) = before != null && before != point && haversineMeters(before, point) <= MAX_GLIDE_METERS

private fun RiderPin.pointAt(share: Double, before: GeoPoint?): GeoPoint {
    if (before == null || share >= 1.0 || !glidesFrom(before)) return point
    return GeoPoint(before.latitude + (point.latitude - before.latitude) * share, before.longitude + (point.longitude - before.longitude) * share)
}

private fun feature(pin: RiderPin, look: RiderLook): Feature = Feature.fromGeometry(Point.fromLngLat(pin.point.longitude, pin.point.latitude)).apply {
    addStringProperty(RideHudMapLayers.PROP_IMAGE, RiderPinBitmaps.image(pin, look))
    pin.heading?.takeIf { look == RiderLook.DIRECTION }?.let { addNumberProperty(RideHudMapLayers.PROP_HEADING, it) }
}

// A disc on the place, or for [RiderLook.PIN] up and to the right of it. There it clears the road ahead, a road that crosses, and this rider's own arrow at the same place.
internal object RiderPinBitmaps {
    // The place is this far from the left and the bottom edge of the image, and the disc this far from the place in both directions.
    const val PLACE_DP = 4f
    const val DISC_DP = 25f
    const val RADIUS_DP = 14f
    private const val DOT_RADIUS_DP = 6f
    private const val RIM_DP = 2f

    // Half the height of a dot's image, which has room for its age.
    private const val DOT_HALF_DP = 11f
    private const val PLACE_RADIUS_DP = 3f
    private const val AGE_GAP_DP = 5f
    private const val AGE_SIZE_DP = 13f

    // Drawn here like the letters of the stops, because a rider's own basemap may bring no font.
    fun image(pin: RiderPin, look: RiderLook): String =
        "${RideHudMapLayers.IMAGE_RIDER_PIN_PREFIX}${if (pin.isOld) "old" else "live"}-${if (look == RiderLook.COLORS) colorOf(pin.rider) else 0}-${pin.mark}-${pin.age.orEmpty()}"

    fun placeDp(look: RiderLook): Float = if (look == RiderLook.PIN) PLACE_DP else halfDp(look)

    private fun halfDp(look: RiderLook) = if (look == RiderLook.DOT) DOT_HALF_DP else RADIUS_DP + RIM_DP

    private fun radiusDp(look: RiderLook) = if (look == RiderLook.DOT) DOT_RADIUS_DP else RADIUS_DP

    private fun colorOf(rider: Int) = rider.mod(RIDER_COLORS.size)

    fun colors(pin: RiderPin, style: RiderPinStyle, tokens: ThemeTokens): PinColors {
        // The theme of the dim view is dim already.
        fun of(fill: String, ink: String, rim: String) = PinColors(fill, readable(ink, fill, style.brightness), dimmed(rim, style.brightness))
        return when {
            // The rim of an old pin is its sign.
            pin.isOld -> inkOn(tokens.background).let { of(tokens.background, it, rim = it) }
            // The rim of a live pin sets it off from a light map.
            style.look == RiderLook.PIN -> of(tokens.hudAccent, inkOn(tokens.hudAccent), rim = MapTokenPaint.MARKER_STROKE)
            style.look == RiderLook.COLORS -> of(dimmed(RIDER_COLORS[colorOf(pin.rider)], style.brightness), WHITE, rim = WHITE)
            // Not from the theme, or it would vanish on a route of the same colour.
            else -> of(dimmed(DISC, style.brightness), DISC_INK, rim = DISC_RIM)
        }
    }

    // As dim as the rest, or brighter when it could not be read.
    private fun readable(ink: String, on: String, brightness: Float): String =
        (0..9).firstNotNullOfOrNull { step -> dimmed(ink, brightness + (1 - brightness) * step / 10f).takeIf { contrast(it, on) >= READABLE } } ?: ink

    fun ageColor(style: RiderPinStyle, tokens: ThemeTokens): String = dimmed(inkOn(tokens.background), style.brightness)

    private fun dimmed(hex: String, brightness: Float): String {
        val argb = SidecarColors.toArgb(hex)
        return listOf(16, 8, 0).joinToString("", "#") { "%02X".format(Locale.ROOT, (((argb ushr it) and 0xFF) * brightness).roundToInt()) }
    }

    // A tip that looks out at the top of a disc. The map turns it around the middle, and the initial stays upright.
    fun drawHeading(style: RiderPinStyle, density: Float): Bitmap {
        val middle = HEADING_DP * density
        val side = ceil(2 * middle).toInt()
        val bitmap = createBitmap(side, side)
        // Both sides touch the round edge of the disc, which hides the rest.
        val edge = (RADIUS_DP + RIM_DP / 2) * density
        val up = edge * edge / middle
        val out = sqrt(edge * edge - up * up)
        val tip = Path().apply {
            moveTo(middle, 0f)
            lineTo(middle + out, middle - up)
            lineTo(middle - out, middle - up)
            close()
        }
        Canvas(bitmap).drawPath(tip, fillPaint(dimmed(DISC_RIM, style.brightness)))
        return bitmap
    }

    fun draw(pin: RiderPin, style: RiderPinStyle, tokens: ThemeTokens, density: Float): Bitmap {
        val colors = colors(pin, style, tokens)
        val agePaint = textPaint(ageColor(style, tokens), AGE_SIZE_DP * density).apply { textAlign = Paint.Align.LEFT }
        val hasStem = style.look == RiderLook.PIN
        val disc = (placeDp(style.look) + if (hasStem) DISC_DP else 0f) * density
        val radius = radiusDp(style.look) * density
        val ageX = disc + radius + AGE_GAP_DP * density
        val middle = halfDp(style.look) * density
        val width = if (pin.age == null) disc + middle else ageX + agePaint.measureText(pin.age) + 3f * density
        val bitmap = createBitmap(ceil(width).toInt(), ceil(disc + middle).toInt())
        val canvas = Canvas(bitmap)
        if (hasStem) {
            val place = PLACE_DP * density
            val placeY = bitmap.height - place
            // Where the stem meets the disc.
            val edge = radius / sqrt(2f)
            // The stem twice, so that it can be seen over a light and over a dark map.
            canvas.drawLine(place, placeY, disc - edge, middle + edge, strokePaint(inkOn(colors.rim), 3f * density))
            canvas.drawLine(place, placeY, disc - edge, middle + edge, strokePaint(colors.rim, 1.5f * density))
            canvas.drawCircle(place, placeY, PLACE_RADIUS_DP * density, fillPaint(colors.rim))
        }
        canvas.drawCircle(disc, middle, radius, fillPaint(colors.fill))
        val rim = strokePaint(colors.rim, RIM_DP * density)
        if (pin.isOld) rim.pathEffect = DashPathEffect(floatArrayOf(4f * density, 3f * density), 0f)
        canvas.drawCircle(disc, middle, radius, rim)
        if (style.look != RiderLook.DOT) {
            val markPaint = textPaint(colors.ink, (if (pin.mark.length > 1) 12f else 15f) * density)
            canvas.drawText(pin.mark, disc, middle.centred(markPaint), markPaint)
        }
        if (pin.age != null) {
            canvas.drawText(pin.age, ageX, middle.centred(agePaint), Paint(agePaint).apply {
                this.style = Paint.Style.STROKE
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

    private const val DISC = "#255430"
    private const val DISC_RIM = "#8CE6A0"
    private const val DISC_INK = "#DDF7E3"

    // From the middle of a disc to the end of its tip.
    private const val HEADING_DP = 25f

    // Dark enough for a white initial, and neither red nor amber, which mean a warning.
    val RIDER_COLORS = listOf("#2F6FED", "#8E44EC", "#0B7F7F", "#C2338B", "#5E7A12", "#8A5A3B", "#2B3A8C", "#5A6775")

    // As WCAG asks for text.
    private const val READABLE = 4.5
    private const val WHITE = "#FFFFFF"
    private const val BLACK = "#000000"
}
