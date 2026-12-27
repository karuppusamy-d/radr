package net.techbuz.ridehud.core.hud

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.WatchHudStyle

// SMALL leaves out the text that would be too small to read on a list tile.
enum class HudPictureDetail { SMALL, FULL }

data class HudSampleLabels(
    val north: String = "N",
    val distance: String = SampleRide.DISTANCE,
    val roadName: String = SampleRide.ROAD_NAME,
    val telemetry: String = SampleRide.TELEMETRY,
)

private data class HudPictureKey(
    val tokens: ThemeTokens,
    val style: WatchHudStyle,
    val isRound: Boolean,
    val detail: HudPictureDetail,
    val labels: HudSampleLabels,
)

// What a theme looks like on the watch, drawn by the same code as the ride screen.
@Composable
fun HudPicture(
    tokens: ThemeTokens,
    style: WatchHudStyle,
    isRound: Boolean,
    detail: HudPictureDetail,
    modifier: Modifier = Modifier,
    labels: HudSampleLabels = HudSampleLabels(),
) {
    CachedPicture(
        key = HudPictureKey(tokens, style, isRound, detail, labels),
        placeholder = if (style == WatchHudStyle.TURN_ONLY) Black else tokenColor(tokens.background),
        modifier = modifier.clip(if (isRound) CircleShape else RoundedCornerShape(percent = 17)),
    ) { text -> drawHudPicture(tokens, style, isRound, detail, text, labels) }
}

// Sizes are in dp of a 225 dp watch, scaled to the picture.
fun DrawScope.drawHudPicture(
    tokens: ThemeTokens,
    style: WatchHudStyle,
    isRound: Boolean,
    detail: HudPictureDetail,
    text: TextMeasurer,
    labels: HudSampleLabels = HudSampleLabels(),
) {
    val u = size.width / 225f
    val accent = tokenColor(tokens.hudAccent)
    if (style == WatchHudStyle.TURN_ONLY) {
        drawRect(Black)
        if (detail == HudPictureDetail.SMALL) {
            arrow(Offset(center.x, 88f * u), 92f * u, accent, 11f * u)
            write(text, labels.distance, 160f * u, 46f * u, FontWeight.Bold, White)
        } else {
            arrow(Offset(center.x, 62f * u), 52f * u, accent, 5f * u)
            write(text, labels.distance, 107f * u, 29f * u, FontWeight.Bold, White)
            write(text, labels.roadName, 134f * u, 15f * u, FontWeight.SemiBold, accent)
            write(text, labels.telemetry, 155f * u, 11.5f * u, FontWeight.Medium, Color(0xFFC4C7CC))
        }
        return
    }

    drawInteractiveRadar(
        scene = SampleRide.scene,
        camera = ChaseCamera.create(size.width, size.height, headingDeg = 0f, speedKmh = SampleRide.SPEED_KMH, style = style),
        pose = RadarPose(SampleRide.RIDER_X, SampleRide.RIDER_Y, 0f),
        palette = RadarPalette(tokens),
        scratch = Scratch(),
        showBuildings = true,
        showHazards = true,
        dimmed = false,
        isRound = isRound,
    )
    if (isRound) {
        drawRoundProgress(SampleRide.LEG_PROGRESS, accent, strokePx = 5f * u, gapPx = 1.5f * u)
    } else {
        drawSquareProgress(BezelPath(), SampleRide.LEG_PROGRESS, accent, strokePx = 5f * u, gapPx = 2f * u)
    }
    if (detail == HudPictureDetail.SMALL) return

    val (pipX, pipY) = RadarHudMath.northPipCenter(0f, size.width, isRound)
    val pip = size.width * 0.032f
    drawCircle(Black, pip, Offset(pipX, pipY))
    drawCircle(White, pip, Offset(pipX, pipY), style = Stroke(1.5f * u))
    write(text, labels.north, pipY, 9f * u, FontWeight.Bold, White)

    val turnTop = size.height * 0.12f
    val turnLeft = center.x - 56f * u
    pill(turnTop, 112f * u, 39f * u, 0.8f, accent, 1.5f * u)
    arrow(Offset(turnLeft + 21f * u, turnTop + 19.5f * u), 24f * u, accent, 4f * u)
    write(text, labels.distance, turnTop + 13.5f * u, 16f * u, FontWeight.ExtraBold, White, left = turnLeft + 40f * u)
    write(text, labels.roadName, turnTop + 28.5f * u, 11f * u, FontWeight.Medium, accent, left = turnLeft + 40f * u)

    val speedTop = size.height * 0.9f - 22f * u
    pill(speedTop, 112f * u, 22f * u, 0.75f, accent.copy(alpha = 0.45f), 1f * u)
    write(text, labels.telemetry, speedTop + 11f * u, 11.8f * u, FontWeight.SemiBold, White)
}

private fun DrawScope.arrow(center: Offset, sizePx: Float, color: Color, strokePx: Float) {
    val half = sizePx / 2f
    inset(center.x - half, center.y - half, size.width - center.x - half, size.height - center.y - half) {
        drawManeuverArrow(ManeuverType.TURN_RIGHT, color, strokePx)
    }
}

private fun DrawScope.pill(top: Float, width: Float, height: Float, alpha: Float, border: Color, borderPx: Float) {
    val topLeft = Offset(center.x - width / 2f, top)
    val radius = CornerRadius(height / 2f)
    drawRoundRect(Black.copy(alpha = alpha), topLeft, Size(width, height), radius)
    drawRoundRect(border, topLeft, Size(width, height), radius, style = Stroke(borderPx))
}

// The text belongs to the picture, so it follows the picture's size and not the font size setting.
private fun DrawScope.write(text: TextMeasurer, value: String, centerY: Float, sizePx: Float, weight: FontWeight, color: Color, left: Float? = null) {
    val layout = text.measure(value, TextStyle(color = color, fontSize = sizePx.toSp(), fontWeight = weight), maxLines = 1, softWrap = false)
    drawText(layout, topLeft = Offset(left ?: (center.x - layout.size.width / 2f), centerY - layout.size.height / 2f))
}
