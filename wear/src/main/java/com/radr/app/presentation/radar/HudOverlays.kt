package com.radr.app.presentation.radar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.AmbientTickEffect
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ProgressIndicatorDefaults
import androidx.wear.compose.material3.Text
import com.radr.app.presentation.ManeuverArrowIcon
import com.radr.app.presentation.theme.AmbientRoute
import com.radr.app.presentation.theme.AmbientTrack
import com.radr.app.presentation.theme.Black
import com.radr.app.presentation.theme.DangerRed
import com.radr.app.presentation.theme.WarnAmber
import com.radr.app.presentation.theme.White
import com.radr.app.radar.RadarHudMath
import com.radr.core.protocol.ManeuverType
import kotlin.math.roundToInt

enum class HudTone { NORMAL, WARN, DANGER }

fun HudTone.borderColor(accent: Color): Color = when (this) {
    HudTone.NORMAL -> accent
    HudTone.WARN -> WarnAmber
    HudTone.DANGER -> DangerRed
}

// Leg progress hugging the bezel: the M3 indicator on round screens, a rounded-square path elsewhere.
@Composable
fun PerimeterProgress(progress: () -> Float, isRound: Boolean, color: Color, modifier: Modifier = Modifier) {
    if (isRound) {
        CircularProgressIndicator(
            progress = progress,
            modifier = modifier.fillMaxSize(),
            colors = ProgressIndicatorDefaults.colors(indicatorColor = color, trackColor = color.copy(alpha = 0.18f)),
            strokeWidth = 5.dp,
        )
        return
    }
    val track = remember { Path() }
    val segment = remember { Path() }
    val measure = remember { PathMeasure() }
    Canvas(modifier.fillMaxSize()) {
        val stroke = 5.5f * size.width / 280f
        val inset = stroke / 2f + 2.dp.toPx()
        val corner = size.width * 38f / 320f
        val l = inset
        val t = inset
        val r = size.width - inset
        val b = size.height - inset
        val cx = size.width / 2f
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
        drawPath(track, color.copy(alpha = 0.18f), style = Stroke(stroke))
        measure.setPath(track, false)
        segment.reset()
        val length = measure.length * progress().coerceIn(0f, 1f)
        if (length > 0f && measure.getSegment(0f, length, segment, true)) {
            drawPath(segment, color, style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}

// Leg progress on the always-on screen: a short arc under the next turn, filling from left to right.
@Composable
fun AmbientLegProgress(progress: Float, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val stroke = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
        val inset = size.minDimension * 0.055f
        val topLeft = Offset(inset, inset)
        val arcSize = Size(size.width - 2 * inset, size.height - 2 * inset)
        drawArc(AmbientTrack, AMBIENT_ARC_START_DEG, -AMBIENT_ARC_SWEEP_DEG, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        val filled = AMBIENT_ARC_SWEEP_DEG * progress.coerceIn(0f, 1f)
        if (filled > 0f) {
            drawArc(AmbientRoute, AMBIENT_ARC_START_DEG, -filled, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        }
    }
}

private const val AMBIENT_ARC_START_DEG = 130f
private const val AMBIENT_ARC_SWEEP_DEG = 80f

// Moves the always-on picture a little every minute, so nothing stays on the same OLED pixels for a whole ride.
@Composable
fun Modifier.ambientShift(enabled: Boolean): Modifier {
    if (!enabled) return this
    // While the rider stands still nothing else redraws, so the minute tick has to.
    var ticks by remember { mutableIntStateOf(0) }
    LocalAmbientModeManager.current?.AmbientTickEffect { ticks += 1 }
    val (x, y) = remember(ticks, this) { ambientShiftDp(System.currentTimeMillis()) }
    return offset(x.dp, y.dp)
}

internal fun ambientShiftDp(epochMs: Long): Pair<Int, Int> =
    AMBIENT_SHIFTS_DP[Math.floorMod(epochMs / 60_000L, AMBIENT_SHIFTS_DP.size)]

private val AMBIENT_SHIFTS_DP = listOf(0 to 0, 2 to -2, -2 to -1, -1 to 2, 2 to 1, 0 to -3, 3 to 0, 0 to 2, -3 to 0)

// Edge-hugging north pip that orbits the bezel as the heading-up map rotates.
@Composable
fun NorthPip(headingDeg: () -> Float, isRound: Boolean, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val sizePx = constraints.maxWidth.toFloat()
        val pipPx = sizePx * 0.064f
        val pipDp = with(LocalDensity.current) { pipPx.toDp() }
        Box(
            modifier = Modifier
                .offset {
                    val (x, y) = RadarHudMath.northPipCenter(headingDeg(), sizePx, isRound)
                    IntOffset((x - pipPx / 2f).roundToInt(), (y - pipPx / 2f).roundToInt())
                }
                .size(pipDp)
                .background(Black, CircleShape)
                .border(1.5.dp, White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "N",
                color = White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun ManeuverPill(
    maneuverType: ManeuverType,
    distanceText: String,
    roadName: String?,
    accent: Color,
    tone: HudTone,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .widthIn(max = 220.dp)
            .background(Black.copy(alpha = 0.8f), shape)
            .border(1.5.dp, tone.borderColor(accent), shape)
            .padding(start = 8.dp, end = 12.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ManeuverArrowIcon(
            maneuverType = maneuverType,
            color = accent,
            isAmbient = false,
            modifier = Modifier.size(24.dp),
        )
        Column {
            Text(
                text = distanceText,
                color = White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
            if (!roadName.isNullOrBlank()) {
                Text(
                    text = roadName,
                    color = accent,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun StatusPill(text: String, tone: HudTone, modifier: Modifier = Modifier) {
    val color = tone.borderColor(WarnAmber)
    val shape = RoundedCornerShape(50)
    Text(
        text = text,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .widthIn(max = 190.dp)
            .background(Black.copy(alpha = 0.8f), shape)
            .border(1.dp, color.copy(alpha = 0.7f), shape)
            .padding(horizontal = 10.dp, vertical = 2.dp),
    )
}

@Composable
fun TelemetryPill(text: String, accent: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Text(
        text = text,
        color = White,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = modifier
            .background(Black.copy(alpha = 0.75f), shape)
            .border(1.dp, accent.copy(alpha = 0.45f), shape)
            .padding(horizontal = 12.dp, vertical = 3.dp),
    )
}
