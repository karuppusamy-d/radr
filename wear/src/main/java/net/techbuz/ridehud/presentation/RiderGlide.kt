package net.techbuz.ridehud.presentation

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import net.techbuz.ridehud.core.hud.RadarRider
import net.techbuz.ridehud.core.hud.RadarScene
import net.techbuz.ridehud.core.hud.RiderColors
import net.techbuz.ridehud.core.protocol.LocalMetricProjection
import net.techbuz.ridehud.core.protocol.WatchRider
import kotlin.math.hypot

// Slides the other riders as long as this rider's own pose slides, so that the screen is drawn no more often than without them.
internal class RiderGlide {
    private class Slide(val from: Map<Int, WatchRider>, val to: List<WatchRider>, val progress: Float)

    private var slide by mutableStateOf(Slide(emptyMap(), emptyList(), 1f))

    val current: List<WatchRider>
        get() = slide.run { if (progress >= 1f) to else to.map { it.glidedFrom(from[it.number], progress) } }

    suspend fun glideTo(riders: List<WatchRider>) {
        val from = current.associateBy { it.number }
        slide = Slide(from, riders, 0f)
        if (riders.none { it.canGlideFrom(from[it.number]) }) {
            slide = Slide(emptyMap(), riders, 1f)
            return
        }
        animate(0f, 1f, animationSpec = tween(POSE_SLIDE_MS, easing = LinearOutSlowInEasing)) { value, _ -> slide = Slide(from, riders, value) }
    }

    private fun WatchRider.glidedFrom(before: WatchRider?, progress: Float): WatchRider {
        if (before == null || !canGlideFrom(before)) return this
        return copy(latitude = before.latitude + (latitude - before.latitude) * progress, longitude = before.longitude + (longitude - before.longitude) * progress)
    }

    // Nobody has seen a rider ride a long way who was not heard for a while.
    private fun WatchRider.canGlideFrom(before: WatchRider?) = before != null &&
        (latitude != before.latitude || longitude != before.longitude) &&
        LocalMetricProjection(before.latitude, before.longitude).run { hypot(eastMeters(longitude), northMeters(latitude)) } <= MAX_GLIDE_METERS
}

@Composable
internal fun rememberRiderGlide(riders: List<WatchRider>): RiderGlide {
    val glide = remember { RiderGlide() }
    LaunchedEffect(glide, riders) { glide.glideTo(riders) }
    return glide
}

internal fun WatchRider.inScene(scene: RadarScene, inColors: Boolean) = RadarRider(
    x = scene.riderX(longitude),
    y = scene.riderY(latitude),
    mark = mark,
    color = if (inColors) RiderColors.indexOf(number) else null,
    headingDeg = headingDeg?.toFloat(),
    isOld = isOld,
)

private const val MAX_GLIDE_METERS = 300.0
