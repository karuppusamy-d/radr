package net.techbuz.ridehud.core.hud

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

class BezelPath {
    internal val track = Path()
    internal val segment = Path()
    internal val measure = PathMeasure()
}

// Leg progress around a square screen, along its rounded edge.
fun DrawScope.drawSquareProgress(path: BezelPath, progress: Float, color: Color, strokePx: Float, gapPx: Float) {
    val inset = strokePx / 2f + gapPx
    val corner = size.width * 38f / 320f
    val l = inset
    val t = inset
    val r = size.width - inset
    val b = size.height - inset
    val cx = size.width / 2f
    val track = path.track
    track.reset()
    // Start at top-centre and run clockwise so progress reads like the round bezel arc.
    track.moveTo(cx, t)
    track.lineTo(r - corner, t)
    track.arcTo(Rect(r - 2 * corner, t, r, t + 2 * corner), 270f, 90f, false)
    track.lineTo(r, b - corner)
    track.arcTo(Rect(r - 2 * corner, b - 2 * corner, r, b), 0f, 90f, false)
    track.lineTo(l + corner, b)
    track.arcTo(Rect(l, b - 2 * corner, l + 2 * corner, b), 90f, 90f, false)
    track.lineTo(l, t + corner)
    track.arcTo(Rect(l, t, l + 2 * corner, t + 2 * corner), 180f, 90f, false)
    track.close()
    drawPath(track, color.copy(alpha = 0.18f), style = Stroke(strokePx))
    path.measure.setPath(track, false)
    path.segment.reset()
    val length = path.measure.length * progress.coerceIn(0f, 1f)
    if (length > 0f && path.measure.getSegment(0f, length, path.segment, true)) {
        drawPath(path.segment, color, style = Stroke(strokePx, cap = StrokeCap.Round))
    }
}

internal fun DrawScope.drawRoundProgress(progress: Float, color: Color, strokePx: Float, gapPx: Float) {
    val inset = strokePx / 2f + gapPx
    val arcSize = Size(size.width - 2 * inset, size.height - 2 * inset)
    drawCircle(color.copy(alpha = 0.18f), radius = arcSize.width / 2f, style = Stroke(strokePx))
    drawArc(color, -90f, 360f * progress.coerceIn(0f, 1f), useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(strokePx, cap = StrokeCap.Round))
}
