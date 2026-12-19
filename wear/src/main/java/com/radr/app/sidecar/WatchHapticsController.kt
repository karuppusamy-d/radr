package com.radr.app.sidecar

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.radr.core.protocol.HapticCueStage

// Executes service-driven vibration patterns so maneuver haptics continue reliably while the watch is in ambient mode.
class WatchHapticsController(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun play(stage: HapticCueStage) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        val effect = when (stage) {
            HapticCueStage.ADVANCE -> VibrationEffect.createOneShot(120L, VibrationEffect.DEFAULT_AMPLITUDE)
            HapticCueStage.IMMINENT -> VibrationEffect.createWaveform(longArrayOf(0L, 120L, 80L, 180L), -1)
            HapticCueStage.OFF_ROUTE -> VibrationEffect.createWaveform(longArrayOf(0L, 80L, 60L, 80L, 60L, 80L), -1)
            HapticCueStage.ARRIVED -> VibrationEffect.createOneShot(300L, VibrationEffect.DEFAULT_AMPLITUDE)
            HapticCueStage.NONE, HapticCueStage.UNKNOWN -> return
        }
        vib.vibrate(effect)
    }
}
