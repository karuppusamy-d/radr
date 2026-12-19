package com.radr.app.presentation.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.radr.core.protocol.SidecarColors

val Black = Color(0xFF000000)
val White = Color(0xFFFFFFFF)

// Ambient is greyscale-only so low-bit and burn-in-protected displays never hold saturated pixels.
val AmbientInk = Color(0xFFA6A6A6)
val AmbientRoute = Color(0xFF808080)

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
