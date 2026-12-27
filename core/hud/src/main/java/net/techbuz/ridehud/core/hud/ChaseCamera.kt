package net.techbuz.ridehud.core.hud

import net.techbuz.ridehud.core.protocol.WatchHudStyle
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sin

// Heading-up chase camera: flat top-down for 2D, a pitched pinhole camera for 3D, matching the approved prototype.
class ChaseCamera(
    val widthPx: Float,
    val heightPx: Float,
    val pixelsPerMeter: Float,
    headingDeg: Float,
    val pitchDeg: Float,
    val zoom: Float,
    riderYFraction: Float = RIDER_Y_FRACTION,
) {
    val pivotX: Float = widthPx * 0.5f
    val pivotY: Float = heightPx * riderYFraction
    private val originX = widthPx * 0.5f
    private val originY = heightPx * 0.5f
    private val perspective = widthPx * PERSPECTIVE_FACTOR
    private val headingRad = Math.toRadians(headingDeg.toDouble())
    private val cosH = cos(headingRad).toFloat()
    private val sinH = sin(headingRad).toFloat()
    private val pitchRad = Math.toRadians(pitchDeg.toDouble())
    private val cosP = cos(pitchRad).toFloat()
    private val sinP = sin(pitchRad).toFloat()
    private val scale = pixelsPerMeter * zoom

    val is3d: Boolean get() = pitchDeg > 0.5f

    // Writes screen x/y into out[0..1] and returns the perspective scale factor at that point.
    fun project(dxMeters: Float, dyMeters: Float, heightMeters: Float, out: FloatArray): Float {
        val right = dxMeters * cosH - dyMeters * sinH
        val forward = dxMeters * sinH + dyMeters * cosH
        val u = right * scale
        val v = -forward * scale
        val w = heightMeters * scale * HEIGHT_EXAGGERATION
        val yRot = v * cosP - w * sinP
        val zRot = v * sinP + w * cosP
        val f = perspective / max(perspective - zRot, perspective * 0.05f)
        out[0] = originX + (pivotX + u - originX) * f
        out[1] = originY + (pivotY + yRot - originY) * f
        return f
    }

    // Screen y of the ground horizon; negative means the ground fills the whole screen (no blank top gap).
    fun horizonScreenY(): Float {
        if (!is3d) return Float.NEGATIVE_INFINITY
        return originY - perspective * cosP / sinP
    }

    // Ground distance ahead of the rider that lands on the top screen edge, or null when the horizon is visible.
    fun groundMetersAheadAtTopEdge(): Float? {
        val denominator = cosP * perspective - originY * sinP
        if (denominator <= 0f) return null
        val v = -perspective * pivotY / denominator
        return -v / scale
    }

    companion object {
        const val RIDER_Y_FRACTION = 0.62f
        // Always-on leaves the lower part of the screen to the next turn.
        const val AMBIENT_RIDER_Y_FRACTION = 0.56f
        const val PERSPECTIVE_FACTOR = 1.75f
        const val PITCH_3D_DEG = 40f
        const val ZOOM_3D = 1.12f
        const val HEIGHT_EXAGGERATION = 1.3f
        const val MIN_LOOKAHEAD_M = 170f
        const val MAX_LOOKAHEAD_M = 280f

        // Zooms out with speed but stays inside the corridor radius minus the refresh distance even in 3D.
        fun lookaheadMeters(speedKmh: Int): Float =
            (MIN_LOOKAHEAD_M + speedKmh.coerceAtLeast(0) * 2f).coerceIn(MIN_LOOKAHEAD_M, MAX_LOOKAHEAD_M)

        // Flat for both radar styles: thin lines on black read better without perspective.
        fun ambient(widthPx: Float, heightPx: Float, headingDeg: Float, speedKmh: Int): ChaseCamera = ChaseCamera(
            widthPx = widthPx,
            heightPx = heightPx,
            pixelsPerMeter = heightPx * AMBIENT_RIDER_Y_FRACTION / lookaheadMeters(speedKmh),
            headingDeg = headingDeg,
            pitchDeg = 0f,
            zoom = 1f,
            riderYFraction = AMBIENT_RIDER_Y_FRACTION,
        )

        fun create(widthPx: Float, heightPx: Float, headingDeg: Float, speedKmh: Int, style: WatchHudStyle): ChaseCamera {
            val is3d = style == WatchHudStyle.CHASE_RADAR_3D
            val ppm = heightPx * RIDER_Y_FRACTION / lookaheadMeters(speedKmh)
            return ChaseCamera(
                widthPx = widthPx,
                heightPx = heightPx,
                pixelsPerMeter = ppm,
                headingDeg = headingDeg,
                pitchDeg = if (is3d) PITCH_3D_DEG else 0f,
                zoom = if (is3d) ZOOM_3D else 1f,
            )
        }
    }
}

object RadarHudMath {

    // Fraction of the current leg already ridden; null hides the perimeter bar.
    fun legProgress(distanceToManeuverMeters: Int?, legDistanceMeters: Int?): Float? {
        val leg = legDistanceMeters ?: return null
        val remaining = distanceToManeuverMeters ?: return null
        if (leg <= 0) return null
        return (1f - remaining.toFloat() / leg.toFloat()).coerceIn(0f, 1f)
    }

    // North pip position in px from the top-left, hugging the inner bezel of round or rounded-square screens.
    fun northPipCenter(headingDeg: Float, sizePx: Float, isRound: Boolean): Pair<Float, Float> {
        val rad = Math.toRadians(-headingDeg.toDouble())
        val dx = sin(rad).toFloat()
        val dy = -cos(rad).toFloat()
        val c = sizePx / 2f
        if (isRound) {
            val r = sizePx * ROUND_PIP_RADIUS
            return (c + dx * r) to (c + dy * r)
        }
        val half = sizePx * SQUARE_PIP_HALF
        val corner = sizePx * SQUARE_PIP_CORNER
        val s = half / max(max(abs(dx), abs(dy)), 1e-4f)
        var px = dx * s
        var py = dy * s
        val inner = half - corner
        if (abs(px) > inner && abs(py) > inner) {
            val sx = sign(px) * inner
            val sy = sign(py) * inner
            val vx = px - sx
            val vy = py - sy
            val len = hypot(vx, vy).takeIf { it > 0f } ?: 1f
            px = sx + vx / len * corner
            py = sy + vy / len * corner
        }
        return (c + px) to (c + py)
    }

    const val ROUND_PIP_RADIUS = 142f / 312f
    const val SQUARE_PIP_HALF = 126f / 280f
    const val SQUARE_PIP_CORNER = 30f / 280f
}
