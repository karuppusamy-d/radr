package net.techbuz.ridehud.ui.ride

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

// Turns light sensor readings into a steady screen brightness for the dim view, so tree shade and street lamps do not make it flicker.
internal class DimViewBrightness {
    private var logLux: Double? = null
    private var inSunlight = false

    var level: Float = BatterySaverPolicy.DIM_SCREEN_BRIGHTNESS
        private set

    fun update(lux: Float, elapsedMs: Long): Float {
        if (!lux.isFinite() || lux < 0f) return level
        val target = ln(1.0 + lux)
        val previous = logLux
        // Riding into the sun has to show quickly; going dark can take its time.
        val settleMs = if (previous != null && target > previous) BRIGHTEN_MS else DARKEN_MS
        val smoothed = if (previous == null) target else previous + (target - previous) * (1 - exp(-elapsedMs / settleMs))
        logLux = smoothed
        val steadyLux = exp(smoothed) - 1
        inSunlight = steadyLux >= if (inSunlight) SUNLIGHT_LEAVE_LUX else SUNLIGHT_ENTER_LUX
        val next = if (inSunlight) BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS else levelFor(smoothed)
        if (previous == null || inSunlight || level == BatterySaverPolicy.SYSTEM_SCREEN_BRIGHTNESS || abs(next - level) >= level * MIN_CHANGE) level = next
        return level
    }

    private fun levelFor(logLux: Double): Float {
        val above = CURVE.indexOfFirst { ln(1.0 + it.first) >= logLux }
        if (above == 0) return CURVE.first().second
        if (above < 0) return CURVE.last().second
        val (darkLux, darkLevel) = CURVE[above - 1]
        val (brightLux, brightLevel) = CURVE[above]
        val start = ln(1.0 + darkLux)
        val part = (logLux - start) / (ln(1.0 + brightLux) - start)
        return (darkLevel + (brightLevel - darkLevel) * part).toFloat()
    }

    private companion object {
        const val BRIGHTEN_MS = 1_000.0
        const val DARKEN_MS = 4_000.0
        const val MIN_CHANGE = 0.1f

        // Only the phone's own brightness can use the extra sunlight boost, so direct sun is left to it.
        const val SUNLIGHT_ENTER_LUX = 10_000.0
        const val SUNLIGHT_LEAVE_LUX = 7_000.0

        // Lux to brightness: street at night, lit street, dusk, overcast day, open shade.
        val CURVE = listOf(
            10.0 to BatterySaverPolicy.DIM_SCREEN_BRIGHTNESS,
            100.0 to 0.16f,
            1_000.0 to 0.38f,
            5_000.0 to 0.65f,
            10_000.0 to 0.85f,
        )
    }
}

// The dim view's brightness for the light around the phone, or null while it is off or the phone has no light sensor.
@Composable
internal fun rememberDimViewBrightness(active: Boolean): Float? {
    val sensors = LocalContext.current.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val owner = LocalLifecycleOwner.current
    var level by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(active, owner) {
        val sensor = if (active) sensors.getDefaultSensor(Sensor.TYPE_LIGHT) else null
        if (sensor == null) {
            level = null
            return@LaunchedEffect
        }
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val brightness = DimViewBrightness()
            var lux: Float? = null
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val reading = event.values.firstOrNull() ?: return
                    // The first reading counts at once, or daylight would start with half a second of near-black.
                    if (lux == null) level = brightness.update(reading, 0L)
                    lux = reading
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            }
            sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            try {
                // The sensor only reports changes, so keep stepping toward its last value.
                while (true) {
                    lux?.let { level = brightness.update(it, STEP_MS) }
                    delay(STEP_MS)
                }
            } finally {
                sensors.unregisterListener(listener)
            }
        }
    }
    return level.takeIf { active }
}

private const val STEP_MS = 500L
