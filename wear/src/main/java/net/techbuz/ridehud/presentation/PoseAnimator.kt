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
import net.techbuz.ridehud.core.hud.RadarPose
import net.techbuz.ridehud.core.hud.RadarScene

// Kept in degrees, not scene metres, so a slide carries on when new map data moves the scene's origin.
internal data class RiderPosition(val latitude: Double, val longitude: Double, val headingDeg: Float) {
    fun inScene(scene: RadarScene) = RadarPose(scene.riderX(longitude), scene.riderY(latitude), headingDeg)
}

// Interpolates between 1 Hz Sidecar poses so the heading-up map glides instead of jumping each tick.
internal class PoseAnimator(initial: RiderPosition) {
    private data class Slide(val from: RiderPosition, val to: RiderPosition, val progress: Float)

    // One state, so a frame can never draw a new target with the previous slide's progress.
    private var slide by mutableStateOf(Slide(initial, initial, 1f))

    val current: RiderPosition
        get() = slide.run {
            if (progress >= 1f) return to
            RiderPosition(
                latitude = from.latitude + (to.latitude - from.latitude) * progress,
                longitude = from.longitude + (to.longitude - from.longitude) * progress,
                headingDeg = RadarScene.smoothHeading(from.headingDeg, to.headingDeg, progress),
            )
        }

    suspend fun animateTo(target: RiderPosition, durationMs: Int) {
        // A cancelled slide leaves progress short of 1, and must still finish for the same target.
        if (target == slide.to && slide.progress >= 1f) return
        if (durationMs <= 0) {
            slide = Slide(target, target, 1f)
            return
        }
        val start = Slide(current, target, 0f)
        slide = start
        animate(0f, 1f, animationSpec = tween(durationMs, easing = LinearOutSlowInEasing)) { value, _ ->
            slide = start.copy(progress = value)
        }
    }
}

@Composable
internal fun rememberPoseAnimator(scene: RadarScene, target: RiderPosition, isAmbient: Boolean): PoseAnimator {
    val animator = remember { PoseAnimator(target) }
    LaunchedEffect(animator, target, isAmbient) {
        val snap = shouldSnapPose(animator.current.inScene(scene), target.inScene(scene), isAmbient)
        animator.animateTo(target, if (snap) 0 else POSE_SLIDE_MS)
    }
    return animator
}

internal const val POSE_SLIDE_MS = 450
