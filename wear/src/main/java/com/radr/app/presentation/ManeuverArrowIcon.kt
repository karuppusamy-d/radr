package com.radr.app.presentation

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.radr.core.protocol.ManeuverType

// High-contrast vector maneuver arrow rendered with thick neon stroke interactively and thin wireframe in ambient mode.
@Composable
fun ManeuverArrowIcon(
    maneuverType: ManeuverType,
    color: Color,
    isAmbient: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(
            width = (if (isAmbient) 2.5.dp else 5.dp).toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )

        fun drawArrowHead(tipX: Float, tipY: Float, leftX: Float, leftY: Float, rightX: Float, rightY: Float) {
            val head = Path().apply {
                moveTo(leftX, leftY)
                lineTo(tipX, tipY)
                lineTo(rightX, rightY)
            }
            drawPath(head, color = color, style = stroke)
        }

        when (maneuverType) {
            ManeuverType.TURN_RIGHT -> {
                val shaft = Path().apply {
                    moveTo(w * 0.35f, h * 0.85f)
                    lineTo(w * 0.35f, h * 0.38f)
                    lineTo(w * 0.82f, h * 0.38f)
                }
                drawPath(shaft, color = color, style = stroke)
                drawArrowHead(w * 0.82f, h * 0.38f, w * 0.64f, h * 0.20f, w * 0.64f, h * 0.56f)
            }
            ManeuverType.TURN_LEFT -> {
                val shaft = Path().apply {
                    moveTo(w * 0.65f, h * 0.85f)
                    lineTo(w * 0.65f, h * 0.38f)
                    lineTo(w * 0.18f, h * 0.38f)
                }
                drawPath(shaft, color = color, style = stroke)
                drawArrowHead(w * 0.18f, h * 0.38f, w * 0.36f, h * 0.20f, w * 0.36f, h * 0.56f)
            }
            ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK -> {
                val shaft = Path().apply {
                    moveTo(w * 0.38f, h * 0.85f)
                    lineTo(w * 0.38f, h * 0.52f)
                    lineTo(w * 0.75f, h * 0.18f)
                }
                drawPath(shaft, color = color, style = stroke)
                drawArrowHead(w * 0.75f, h * 0.18f, w * 0.52f, h * 0.20f, w * 0.74f, h * 0.42f)
            }
            ManeuverType.SLIGHT_LEFT -> {
                val shaft = Path().apply {
                    moveTo(w * 0.62f, h * 0.85f)
                    lineTo(w * 0.62f, h * 0.52f)
                    lineTo(w * 0.25f, h * 0.18f)
                }
                drawPath(shaft, color = color, style = stroke)
                drawArrowHead(w * 0.25f, h * 0.18f, w * 0.48f, h * 0.20f, w * 0.26f, h * 0.42f)
            }
            ManeuverType.SHARP_RIGHT -> {
                val shaft = Path().apply {
                    moveTo(w * 0.30f, h * 0.85f)
                    lineTo(w * 0.30f, h * 0.25f)
                    lineTo(w * 0.78f, h * 0.65f)
                }
                drawPath(shaft, color = color, style = stroke)
                drawArrowHead(w * 0.78f, h * 0.65f, w * 0.76f, h * 0.42f, w * 0.56f, h * 0.64f)
            }
            ManeuverType.SHARP_LEFT -> {
                val shaft = Path().apply {
                    moveTo(w * 0.70f, h * 0.85f)
                    lineTo(w * 0.70f, h * 0.25f)
                    lineTo(w * 0.22f, h * 0.65f)
                }
                drawPath(shaft, color = color, style = stroke)
                drawArrowHead(w * 0.22f, h * 0.65f, w * 0.24f, h * 0.42f, w * 0.44f, h * 0.64f)
            }
            ManeuverType.UTURN -> {
                val shaft = Path().apply {
                    moveTo(w * 0.68f, h * 0.85f)
                    lineTo(w * 0.68f, h * 0.32f)
                    cubicTo(w * 0.68f, h * 0.12f, w * 0.32f, h * 0.12f, w * 0.32f, h * 0.32f)
                    lineTo(w * 0.32f, h * 0.72f)
                }
                drawPath(shaft, color = color, style = stroke)
                drawArrowHead(w * 0.32f, h * 0.72f, w * 0.18f, h * 0.55f, w * 0.46f, h * 0.55f)
            }
            ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT -> {
                drawCircle(
                    color = color,
                    radius = w * 0.22f,
                    center = Offset(w * 0.50f, h * 0.52f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.50f, h * 0.88f), Offset(w * 0.50f, h * 0.74f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(color, Offset(w * 0.50f, h * 0.30f), Offset(w * 0.50f, h * 0.12f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawArrowHead(w * 0.50f, h * 0.12f, w * 0.36f, h * 0.24f, w * 0.64f, h * 0.24f)
            }
            ManeuverType.ARRIVE -> {
                drawCircle(
                    color = color,
                    radius = w * 0.26f,
                    center = Offset(w * 0.50f, h * 0.42f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.50f, h * 0.68f), Offset(w * 0.50f, h * 0.88f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            else -> {
                drawLine(color, Offset(w * 0.50f, h * 0.86f), Offset(w * 0.50f, h * 0.16f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawArrowHead(w * 0.50f, h * 0.16f, w * 0.30f, h * 0.36f, w * 0.70f, h * 0.36f)
            }
        }
    }
}
