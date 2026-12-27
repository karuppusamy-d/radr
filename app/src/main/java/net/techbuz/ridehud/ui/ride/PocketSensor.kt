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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.transformLatest
import kotlin.math.min

// Above the lock screen a message can wake a phone in a pocket, so there the screen stays on only while the phone is in the open.
internal fun keepsScreenOn(riding: Boolean, chosen: Boolean, locked: Boolean, inTheOpen: Boolean): Boolean = riding && chosen && (!locked || inTheOpen)

// Many phones report only near or far, with far as the sensor's own range.
internal fun isCovered(distanceCm: Float, rangeCm: Float): Boolean = distanceCm < min(rangeCm, COVERED_CM)

// A glove passing over the sensor must not let the screen go dark, so covered counts only once it lasts.
internal fun Flow<Boolean>.toInTheOpen(): Flow<Boolean> = transformLatest { covered ->
    if (covered) delay(COVERED_AFTER_MS)
    emit(!covered)
}

// False until the sensor says otherwise, so a phone without one keeps its normal timeout above the lock screen.
@Composable
internal fun rememberInTheOpen(active: Boolean): Boolean {
    val sensors = LocalContext.current.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val owner = LocalLifecycleOwner.current
    var inTheOpen by remember { mutableStateOf(false) }
    LaunchedEffect(active, owner) {
        val sensor = (if (active) sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY) else null) ?: return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val covered = Channel<Boolean>(Channel.CONFLATED)
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    event.values.firstOrNull()?.let { covered.trySend(isCovered(it, sensor.maximumRange)) }
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            }
            sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            try {
                covered.receiveAsFlow().toInTheOpen().collect { inTheOpen = it }
            } finally {
                sensors.unregisterListener(listener)
                inTheOpen = false
            }
        }
    }
    return inTheOpen && active
}

private const val COVERED_CM = 5f
internal const val COVERED_AFTER_MS = 5_000L
