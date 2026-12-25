package com.radr.app.navigation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.radr.core.protocol.HapticCueDeduplicator
import com.radr.core.protocol.HapticCueKey
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.arrivesAtStop
import com.radr.core.protocol.withSide
import java.util.Locale

object VoiceCueFormatter {
    fun formatAnnouncement(tick: NavTickPayload): String? {
        if (tick.hapticCue == HapticCueStage.NONE || tick.hapticCue == HapticCueStage.UNKNOWN) {
            return null
        }
        return when (tick.state) {
            SessionState.OFF_ROUTE -> "Off route. Looking for a new route."
            SessionState.ARRIVED -> "You have arrived at your destination."
            SessionState.NAVIGATING -> {
                val action = if (tick.arrivesAtStop) "arrive at your stop" else maneuverPhrase(tick.maneuverType, tick.maneuverModifier) ?: return null
                val hasRoad = tick.maneuverType != ManeuverType.ROUNDABOUT && tick.maneuverType != ManeuverType.ARRIVE
                val road = tick.roadName?.takeIf { it.isNotBlank() && hasRoad }?.let { " onto $it" } ?: ""
                val distPhrase = tick.distanceToManeuverMeters?.let { dist ->
                    if (tick.hapticCue == HapticCueStage.IMMINENT) {
                        "Now, $action$road."
                    } else {
                        "In ${spokenDistance(dist, tick.unitSystem)}, $action$road."
                    }
                } ?: "$action$road."
                distPhrase
            }
            else -> null
        }
    }

    private fun maneuverPhrase(type: ManeuverType, modifier: ManeuverModifier): String? = when (type) {
        ManeuverType.TURN_LEFT -> "turn left"
        ManeuverType.TURN_RIGHT -> "turn right"
        ManeuverType.SLIGHT_LEFT -> "take a slight left"
        ManeuverType.SLIGHT_RIGHT -> "take a slight right"
        ManeuverType.SHARP_LEFT -> "take a sharp left"
        ManeuverType.SHARP_RIGHT -> "take a sharp right"
        ManeuverType.STRAIGHT -> "continue straight"
        ManeuverType.UTURN -> "make a U-turn"
        ManeuverType.ROUNDABOUT -> "enter the roundabout"
        ManeuverType.EXIT_ROUNDABOUT -> "exit the roundabout"
        ManeuverType.MERGE -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> "merge left"
            ManeuverType.SLIGHT_RIGHT -> "merge right"
            else -> "merge"
        }
        ManeuverType.FORK -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> "keep left"
            ManeuverType.SLIGHT_RIGHT -> "keep right"
            else -> "take the fork"
        }
        ManeuverType.ARRIVE -> "arrive at your destination"
        ManeuverType.DEPART, ManeuverType.UNKNOWN -> null
    }

    private fun spokenDistance(meters: Int, unitSystem: UnitSystem): String = when (unitSystem) {
        UnitSystem.IMPERIAL -> {
            val feet = ((meters * 3.28084) / 50.0).toInt().coerceAtLeast(1) * 50
            if (feet >= 1000) String.format(Locale.US, "%.1f miles", meters / 1609.34) else "$feet feet"
        }
        UnitSystem.METRIC, UnitSystem.UNKNOWN -> {
            val rounded = ((meters + 25) / 50).coerceAtLeast(1) * 50
            if (rounded >= 1000) String.format(Locale.US, "%.1f kilometers", meters / 1000.0) else "$rounded meters"
        }
    }
}

// Opt-in phone-side TextToSpeech controller using AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK for helmet Bluetooth intercoms.
class VoiceGuidanceController(
    context: Context,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val deduplicator = HapticCueDeduplicator()
    private val navAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady = false
    // Ticks, the Mute button and the speech engine all change this from different threads.
    private var activeFocusRequest: AudioFocusRequest? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setAudioAttributes(navAudioAttributes)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) = abandonAudioFocus()
                    @Deprecated("Deprecated in Android API")
                    override fun onError(utteranceId: String?) = abandonAudioFocus()
                    override fun onError(utteranceId: String?, errorCode: Int) = abandonAudioFocus()
                })
                isReady = true
            }
        }
    }

    fun onNavTick(tick: NavTickPayload) {
        if (!isReady) return
        val announcement = VoiceCueFormatter.formatAnnouncement(tick) ?: return
        val key = HapticCueKey(
            sessionId = tick.sessionId,
            routeRevision = tick.routeRevision,
            maneuverId = tick.maneuverId ?: tick.state.name,
            cueStage = tick.hapticCue,
        )
        if (!deduplicator.shouldFire(key)) return

        requestDuckingAudioFocus()
        tts?.speak(announcement, TextToSpeech.QUEUE_FLUSH, null, "radr-${tick.sequenceNumber}")
    }

    fun silence() {
        tts?.stop()
        abandonAudioFocus()
    }

    fun shutdown() {
        isReady = false
        deduplicator.clear()
        tts?.stop()
        tts?.shutdown()
        tts = null
        abandonAudioFocus()
    }

    @Synchronized
    private fun requestDuckingAudioFocus() {
        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(navAudioAttributes)
                .setAcceptsDelayedFocusGain(false)
                .build()
            activeFocusRequest = request
            manager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            )
        }
    }

    @Synchronized
    private fun abandonAudioFocus() {
        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activeFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
            activeFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            manager.abandonAudioFocus(null)
        }
    }
}
