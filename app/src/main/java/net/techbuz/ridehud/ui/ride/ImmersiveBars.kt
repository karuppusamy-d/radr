package net.techbuz.ridehud.ui.ride

import android.view.Window
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

// A swipe from the edge still brings the bars back for a moment.
internal fun Window.setSystemBarsHidden(hidden: Boolean) {
    val controller = WindowCompat.getInsetsController(this, decorView)
    if (hidden) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
    }
}

// A swipe that calls the bars back must not count as the tap that wakes the view. Swipes elsewhere still wake it, as a gloved tap often slides.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.ignoreBarSwipes(): Modifier {
    val density = LocalDensity.current
    val top = WindowInsets.statusBarsIgnoringVisibility.getTop(density)
    val bottom = WindowInsets.navigationBarsIgnoringVisibility.getBottom(density)
    return pointerInput(top, bottom) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!startsOnBar(down.position.y, size.height, top, bottom)) return@awaitEachGesture
            var swiping = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                swiping = swiping || (finger.position - down.position).getDistance() > viewConfiguration.touchSlop
                if (swiping) event.changes.forEach { it.consume() }
            } while (finger.pressed)
        }
    }
}

internal fun startsOnBar(y: Float, height: Int, topBar: Int, bottomBar: Int): Boolean = y < topBar || y >= height - bottomBar

// Hidden bars report no height, so keep their space: it clears the camera and nothing jumps as they come and go.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.hiddenStatusBarPadding(): Modifier =
    windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top))

// The same space at the bottom keeps the numbers clear of rounded corners.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.hiddenNavigationBarPadding(): Modifier =
    windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
