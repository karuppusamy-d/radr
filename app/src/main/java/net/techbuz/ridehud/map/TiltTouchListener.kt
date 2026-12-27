package net.techbuz.ridehud.map

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View

// Watches two-finger touches before the map does. Until it is clear what they are doing the map sees nothing, so a tilt never pans the map or stops it following the rider.
internal class TiltTouchListener(
    private val density: Float,
    private val enabled: () -> Boolean,
    private val tiltNow: () -> Float,
    private val is3d: () -> Boolean,
    private val onTilt: (Float) -> Unit,
    private val onRelease: (settles3d: Boolean) -> Unit,
) : View.OnTouchListener {
    private var gesture: TwoFingerTilt? = null
    private var tilting = false
    // After a tilt the other finger is still down, and must not start dragging the map.
    private var ignoreRest = false

    // Single taps still go to the map view, which reports its own clicks.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture = null
                tilting = false
                ignoreRest = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val held = tilting
                finish()
                if (!held && !ignoreRest && event.pointerCount == 2 && enabled()) {
                    gesture = TwoFingerTilt(tiltNow(), is3d(), event.getX(0) / density, event.getY(0) / density, event.getX(1) / density, event.getY(1) / density)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val current = gesture
                if (current != null && event.pointerCount == 2) {
                    when (current.move(event.getX(0) / density, event.getY(0) / density, event.getX(1) / density, event.getY(1) / density)) {
                        TwoFingerStep.WAIT -> return true
                        TwoFingerStep.MAP -> gesture = null
                        TwoFingerStep.TILT -> {
                            if (!tilting) {
                                tilting = true
                                view.cancelTouch(event)
                            }
                            onTilt(current.tilt)
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> finish()
        }
        return tilting || ignoreRest
    }

    private fun finish() {
        val current = gesture
        if (tilting && current != null) {
            onRelease(current.settlesIn3d())
            ignoreRest = true
        }
        gesture = null
        tilting = false
    }

    private fun View.cancelTouch(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        onTouchEvent(cancel)
        cancel.recycle()
    }
}
