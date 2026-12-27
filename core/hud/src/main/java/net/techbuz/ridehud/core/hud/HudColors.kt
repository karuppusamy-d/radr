package net.techbuz.ridehud.core.hud

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import net.techbuz.ridehud.core.protocol.SidecarColors

val Black = Color(0xFF000000)
val White = Color(0xFFFFFFFF)

// Ambient is greyscale-only so low-bit and burn-in-protected displays never hold saturated pixels.
val AmbientInk = Color(0xFFA6A6A6)
val AmbientRoute = Color(0xFFD9D9D9)
val AmbientRoad = Color(0xFF7A7A7A)
val AmbientTrack = Color(0xFF4D4D4D)

val WarnAmber = Color(0xFFFFB77C)
val DangerRed = Color(0xFFFF5A4F)

fun tokenColor(hex: String, alpha: Float = 1f): Color = Color(SidecarColors.toArgb(hex, alpha))

// Lightens (positive) or darkens (negative) by a fixed 0..255 step, matching the prototype's adjustHex.
fun Color.shifted(step: Int): Color {
    val d = step / 255f
    return Color(
        red = (red + d).coerceIn(0f, 1f),
        green = (green + d).coerceIn(0f, 1f),
        blue = (blue + d).coerceIn(0f, 1f),
        alpha = alpha,
    )
}

fun Color.over(background: Color, alpha: Float): Color = copy(alpha = alpha).compositeOver(background)
