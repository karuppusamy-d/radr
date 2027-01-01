package net.techbuz.ridehud.presentation

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PoseAnimatorTest {

    private val clock = BroadcastFrameClock()
    private var frameNanos = 0L

    private fun pose(at: Double) = RiderPosition(at, 0.0, 0f)

    // Steps the coroutine queue one task at a time and records what a frame drawn at that moment would show.
    private fun TestScope.drawFrames(animator: PoseAnimator, frames: Int, seen: MutableList<Double>) {
        repeat(frames) {
            Snapshot.sendApplyNotifications()
            seen += animator.current.latitude
            frameNanos += 16_000_000L
            clock.sendFrame(frameNanos)
            seen += animator.current.latitude
            testScheduler.runCurrent()
            seen += animator.current.latitude
        }
    }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(StandardTestDispatcher() + clock) { block() }

    @Test
    fun theDrawnPositionNeverGoesBackWhileTheRiderMovesForward() = test {
        val animator = PoseAnimator(pose(0.0))
        val seen = ArrayList<Double>()
        var effect: Job? = null
        // As LaunchedEffect does: a new target cancels the running slide and starts another.
        for ((tick, target) in listOf(10.0, 20.0, 30.0, 40.0).withIndex()) {
            effect?.cancel()
            effect = launch { animator.animateTo(pose(target), 450) }
            drawFrames(animator, if (tick % 2 == 0) 10 else 40, seen)
        }
        drawFrames(animator, 40, seen)
        assertEquals(40.0, seen.last(), 0.01)
        assertTrue("went back: ${seen.zipWithNext().filter { (a, b) -> b < a - 0.01 }}", seen.zipWithNext().all { (a, b) -> b >= a - 0.01 })
    }

    @Test
    fun anInterruptedSlideStillReachesItsTarget() = test {
        val animator = PoseAnimator(pose(0.0))
        val first = launch { animator.animateTo(pose(10.0), 450) }
        drawFrames(animator, 5, ArrayList())
        // Going into ambient mode restarts the effect with the same target.
        first.cancel()
        launch { animator.animateTo(pose(10.0), 0) }
        testScheduler.runCurrent()
        assertEquals(10.0, animator.current.latitude, 0.01)
    }
}
