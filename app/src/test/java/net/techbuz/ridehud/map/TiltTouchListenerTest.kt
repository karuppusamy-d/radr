package net.techbuz.ridehud.map

import android.content.Context
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_POINTER_DOWN
import android.view.MotionEvent.ACTION_POINTER_UP
import android.view.MotionEvent.ACTION_UP
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class TiltTouchListenerTest {
    private class MapStub(context: Context) : View(context) {
        val seen = mutableListOf<Int>()

        override fun onTouchEvent(event: MotionEvent): Boolean {
            seen += event.actionMasked
            return true
        }
    }

    private val map = MapStub(RuntimeEnvironment.getApplication())
    private val released = mutableListOf<Boolean>()
    private var enabled = true
    private val listener = TiltTouchListener(1f, { enabled }, { 0f }, { false }, {}, { released += it })

    // True when the map must not see the touch.
    private fun touch(action: Int, vararg ys: Float, finger: Int = 1): Boolean {
        val properties = Array(ys.size) { MotionEvent.PointerProperties().apply { id = it } }
        val places = Array(ys.size) { i -> MotionEvent.PointerCoords().apply { x = 100f + 100f * i; y = ys[i] } }
        val masked = if (action == ACTION_POINTER_DOWN || action == ACTION_POINTER_UP) action or (finger shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        val event = MotionEvent.obtain(0L, 0L, masked, ys.size, properties, places, 0, 0, 1f, 1f, 0, 0, 0, 0)
        return listener.onTouch(map, event).also { event.recycle() }
    }

    private fun twoFingersDown() {
        assertFalse(touch(ACTION_DOWN, 500f))
        assertFalse(touch(ACTION_POINTER_DOWN, 500f, 500f))
    }

    @Test
    fun aTiltIsTakenFromTheMapUntilEveryFingerIsUp() {
        twoFingersDown()
        assertTrue(touch(ACTION_MOVE, 495f, 495f))
        assertEquals(emptyList<Int>(), map.seen)
        assertTrue(touch(ACTION_MOVE, 480f, 480f))
        assertEquals(listOf(ACTION_CANCEL), map.seen)
        assertTrue(touch(ACTION_MOVE, 380f, 380f))
        assertTrue(touch(ACTION_POINTER_UP, 380f, 380f))
        assertEquals(listOf(true), released)
        // The finger still down must not drag the map.
        assertTrue(touch(ACTION_MOVE, 300f))
        assertTrue(touch(ACTION_UP, 300f))
        assertFalse(touch(ACTION_DOWN, 500f))
        assertEquals(1, released.size)
    }

    @Test
    fun aCancelledTiltStillSettles() {
        twoFingersDown()
        touch(ACTION_MOVE, 480f, 480f)
        touch(ACTION_CANCEL, 480f, 480f)
        assertEquals(listOf(false), released)
    }

    @Test
    fun aPinchAndATiltThatIsOffGoToTheMap() {
        twoFingersDown()
        assertFalse(touch(ACTION_MOVE, 460f, 540f))
        touch(ACTION_UP, 460f)

        enabled = false
        twoFingersDown()
        assertFalse(touch(ACTION_MOVE, 400f, 400f))
        assertEquals(emptyList<Boolean>(), released)
    }
}
