package net.techbuz.ridehud.map

import kotlin.math.abs
import kotlin.math.hypot

enum class TwoFingerStep {
    // Too early to tell. The map must not move yet, or it would jump before it tilts.
    WAIT,
    TILT,
    // A pinch, a turn or a two-finger drag, which the map handles itself.
    MAP,
}

// Decides whether two fingers are tilting the map, and how far. Sizes are in dp, y grows downwards, and tilt runs from 0 (flat) to 1 (3D).
class TwoFingerTilt(private val startTilt: Float, private val was3d: Boolean, x0: Float, y0: Float, x1: Float, y1: Float) {
    private val startX = (x0 + x1) / 2f
    private var startY = (y0 + y1) / 2f
    private val startGap = hypot(x1 - x0, y1 - y0)
    private val firstY = floatArrayOf(y0, y1)
    private var step = TwoFingerStep.WAIT

    var tilt: Float = startTilt
        private set

    fun move(x0: Float, y0: Float, x1: Float, y1: Float): TwoFingerStep {
        val midY = (y0 + y1) / 2f
        if (step == TwoFingerStep.WAIT) {
            val up = abs(midY - startY)
            val sideways = abs((x0 + x1) / 2f - startX)
            val pinch = abs(hypot(x1 - x0, y1 - y0) - startGap)
            // Turning the map also moves fingers up and down, but in opposite directions, or one of them around the other.
            val first = abs(y0 - firstY[0])
            val second = abs(y1 - firstY[1])
            val opposite = (y0 - firstY[0]) * (y1 - firstY[1]) < 0f && maxOf(first, second) > SLOP_DP
            val oneOnly = minOf(first, second) < SLOP_DP / 2f && maxOf(first, second) > SLOP_DP * 1.5f
            step = when {
                maxOf(sideways, pinch) > maxOf(up, SLOP_DP) || opposite || oneOnly -> TwoFingerStep.MAP
                up >= SLOP_DP -> TwoFingerStep.TILT
                else -> TwoFingerStep.WAIT
            }
            if (step == TwoFingerStep.TILT) startY = midY
        }
        if (step == TwoFingerStep.TILT) tilt = (startTilt + (startY - midY) / FULL_TILT_DP).coerceIn(0f, 1f)
        return step
    }

    // Letting go settles on the view the drag was heading for, once it is about a third of the way there.
    fun settlesIn3d(): Boolean = if (was3d) tilt > 1f - SETTLE_FRACTION else tilt > SETTLE_FRACTION

    companion object {
        const val SLOP_DP = 14f
        const val FULL_TILT_DP = 170f
        const val SETTLE_FRACTION = 0.3f
    }
}
