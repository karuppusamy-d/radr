package net.techbuz.ridehud.core.hud

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

// Another rider of the group ride, in the metres of the [RadarScene]. [mark] is an initial, or null for a dot. [color] counts in [RiderColors.EACH].
@Immutable
data class RadarRider(val x: Float, val y: Float, val mark: String?, val color: Int? = null, val headingDeg: Float? = null, val isOld: Boolean = false) {
    override fun toString(): String = "RadarRider"
}

// [outDeg] says in which direction a rider outside the picture is, clockwise from the top of the screen. Null for one who is on it.
internal class PlacedRider(val rider: RadarRider, val x: Float, val y: Float, val outDeg: Float?)

// From the lower end of the words at the top to the upper end of those at the bottom, as parts of the height. For a large watch and no status.
internal val BETWEEN_WORDS = 0.30f..0.78f

internal object RadarRiderLayout {
    // All of the screen width. A disc on the ring stays between the bar around the edge and the pills.
    const val RING = 0.43f
    const val DISC = 0.042f
    private const val PIP = 0.032f

    // The words of the next turn and the speed at their widest, and how far they are from the edge.
    private const val WORDS_EDGE = 0.12f
    private const val TURN_HALF = 0.37f
    private const val SPEED_HALF = 0.30f

    private class Pill(val top: Float, val bottom: Float, val halfWidth: Float) {
        // [x] counts from the middle of the screen.
        fun isNear(x: Float, y: Float, gap: Float) = hypot((abs(x) - halfWidth).coerceAtLeast(0f), maxOf(top - y, y - bottom, 0f)) < gap
    }

    // Who is in the picture stands at their place. Of the others only the nearest one ahead and the nearest one behind are at the edge, or it would be full of discs. The last one is drawn on top.
    fun place(riders: List<RadarRider>, camera: ChaseCamera, pose: RadarPose, isRound: Boolean, betweenWords: ClosedFloatingPointRange<Float> = BETWEEN_WORDS): List<PlacedRider> {
        val pills = listOf(Pill(WORDS_EDGE, betweenWords.start, TURN_HALF), Pill(betweenWords.endInclusive, 1f - WORDS_EDGE, SPEED_HALF))
        val out = FloatArray(2)
        val (inside, outside) = riders.sortedWith(compareBy({ !it.isOld }, { -it.metersFrom(pose) })).map { rider ->
            camera.project(rider.x - pose.x, rider.y - pose.y, 0f, out)
            PlacedRider(rider, out[0], out[1], outDeg = null)
        }.partition { isInPicture(it.x / camera.widthPx - 0.5f, it.y / camera.heightPx, pills, isRound) }
        val (ahead, behind) = outside.map { it.rider }.partition { abs(it.bearingFrom(pose)) <= PI / 2 }
        return listOfNotNull(behind.lastOrNull(), ahead.lastOrNull()).map { atEdge(it, camera, pose, pills, isRound) } + inside
    }

    // A disc may be half under a pill. Nobody is between the turn and the top, where the N can be.
    private fun isInPicture(x: Float, y: Float, pills: List<Pill>, isRound: Boolean): Boolean {
        val isOnScreen = if (isRound) hypot(x, y - 0.5f) <= RING else abs(x) <= RING && abs(y - 0.5f) <= RING
        return isOnScreen && y > WORDS_EDGE && pills.none { it.isNear(x, y, DISC / 2) }
    }

    // On the ring in the direction of the rider, or as near to it as the pills and the N leave room.
    private fun atEdge(rider: RadarRider, camera: ChaseCamera, pose: RadarPose, pills: List<Pill>, isRound: Boolean): PlacedRider {
        val size = camera.widthPx
        val bearing = rider.bearingFrom(pose)
        val wanted = ring(0f, camera.pivotY / size - 0.5f, sin(bearing), -cos(bearing), isRound)
        val (pipX, pipY) = RadarHudMath.northPipCenter(pose.headingDeg, size, isRound)
        fun isFree(x: Float, y: Float) = hypot(0.5f + x - pipX / size, 0.5f + y - pipY / size) >= DISC + PIP && pills.none { it.isNear(x, 0.5f + y, DISC) }
        val angle = atan2(wanted.second, wanted.first)
        val (x, y) = (sequenceOf(wanted) + (1..180).asSequence().flatMap { step -> listOf(step, -step) }.map { step ->
            val turned = angle + Math.toRadians(step.toDouble()).toFloat()
            ring(0f, 0f, cos(turned), sin(turned), isRound)
        }).firstOrNull { isFree(it.first, it.second) } ?: wanted
        return PlacedRider(rider, (0.5f + x) * size, (0.5f + y) * size, outDeg = Math.toDegrees(bearing.toDouble()).toFloat())
    }

    // Where a line from [fromX], [fromY] meets the ring, all measured from the middle of the screen.
    private fun ring(fromX: Float, fromY: Float, dirX: Float, dirY: Float, isRound: Boolean): Pair<Float, Float> {
        val far = if (isRound) {
            val along = fromX * dirX + fromY * dirY
            -along + sqrt(along * along + RING * RING - fromX * fromX - fromY * fromY)
        } else {
            fun reach(from: Float, dir: Float) = if (abs(dir) < 1e-4f) Float.MAX_VALUE else (sign(dir) * RING - from) / dir
            min(reach(fromX, dirX), reach(fromY, dirY))
        }
        return (fromX + dirX * far) to (fromY + dirY * far)
    }

    private fun RadarRider.metersFrom(pose: RadarPose) = hypot(x - pose.x, y - pose.y)

    // Clockwise from where this rider is heading, between -PI and PI.
    private fun RadarRider.bearingFrom(pose: RadarPose): Float = turn(atan2(x - pose.x, y - pose.y) - Math.toRadians(pose.headingDeg.toDouble()).toFloat())

    private fun turn(rad: Float): Float = atan2(sin(rad), cos(rad))
}

internal fun DrawScope.drawRiders(placed: List<PlacedRider>, headingDeg: Float, background: Color, text: TextMeasurer, path: Path) {
    val unit = size.width / PROTOTYPE_VIEWPORT
    for (place in placed) {
        val rider = place.rider
        val center = Offset(place.x, place.y)
        val radius = (if (rider.mark == null) DOT_RADIUS else DISC_RADIUS) * unit
        // An old place is hollow, whatever its rider's color is.
        val oldInk = if (background.luminance() < 0.5f) Color.White else Color.Black
        val fill = if (rider.isOld) background else tokenColor(rider.color?.let(RiderColors.EACH::get) ?: RiderColors.DISC)
        val rim = if (rider.isOld) oldInk else tokenColor(if (rider.color == null) RiderColors.RIM else RiderColors.WHITE)
        (place.outDeg ?: rider.headingDeg?.let { it - headingDeg })?.let { drawTip(path, center, it, radius, unit, rim) }
        drawCircle(fill, radius, center)
        val dashes = if (rider.isOld) PathEffect.dashPathEffect(floatArrayOf(4f * unit, 3f * unit)) else null
        drawCircle(rim, radius, center, style = Stroke(2f * unit, pathEffect = dashes))
        rider.mark?.let { mark ->
            val ink = if (rider.isOld) oldInk else tokenColor(if (rider.color == null) RiderColors.INK else RiderColors.WHITE)
            val size = (if (mark.length > 1) 13f else 17f) * unit
            val layout = text.measure(mark, TextStyle(color = ink, fontSize = size.toSp(), fontWeight = FontWeight.Bold), maxLines = 1, softWrap = false)
            drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f))
        }
    }
}

private fun DrawScope.drawTip(path: Path, center: Offset, degrees: Float, radius: Float, unit: Float, color: Color) {
    path.reset()
    path.moveTo(center.x, center.y - radius - 6f * unit)
    path.lineTo(center.x + radius * 0.6f, center.y - radius * 0.8f)
    path.lineTo(center.x - radius * 0.6f, center.y - radius * 0.8f)
    path.close()
    rotate(degrees, center) { drawPath(path, color) }
}

private const val DISC_RADIUS = 14f
private const val DOT_RADIUS = 7f
