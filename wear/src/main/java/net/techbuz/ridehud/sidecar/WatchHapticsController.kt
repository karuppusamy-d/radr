package net.techbuz.ridehud.sidecar

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverType

// Executes service-driven directional vibration patterns so haptics stay active and distinguishable in ambient mode.
class WatchHapticsController(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun play(stage: HapticCueStage, maneuverType: ManeuverType = ManeuverType.UNKNOWN) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        val timings = patternFor(stage, maneuverType) ?: return
        val effect = if (timings.size == 1) {
            VibrationEffect.createOneShot(timings[0], VibrationEffect.DEFAULT_AMPLITUDE)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }
        vib.vibrate(effect)
    }

    companion object {
        // Distinct tactile signatures: single/double-long for left, double-tap/triple for right, cadence for U-turn/roundabout.
        fun patternFor(stage: HapticCueStage, maneuverType: ManeuverType): LongArray? = when (stage) {
            HapticCueStage.NONE, HapticCueStage.UNKNOWN -> null
            HapticCueStage.OFF_ROUTE -> longArrayOf(0L, 80L, 60L, 80L, 60L, 80L)
            HapticCueStage.ARRIVED -> longArrayOf(300L)
            HapticCueStage.ADVANCE -> when (maneuverType) {
                ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT ->
                    longArrayOf(110L)
                ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT ->
                    longArrayOf(0L, 70L, 60L, 70L)
                ManeuverType.UTURN, ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT ->
                    longArrayOf(0L, 120L, 60L, 60L)
                else -> longArrayOf(100L)
            }
            HapticCueStage.IMMINENT -> when (maneuverType) {
                ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT ->
                    longArrayOf(0L, 90L, 70L, 180L)
                ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT ->
                    longArrayOf(0L, 85L, 55L, 85L, 55L, 160L)
                ManeuverType.UTURN, ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT ->
                    longArrayOf(0L, 140L, 60L, 80L, 60L, 140L)
                else -> longArrayOf(0L, 120L, 80L, 180L)
            }
        }
    }
}
