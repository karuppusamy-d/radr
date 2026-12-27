package net.techbuz.ridehud.navigation

import android.content.Context
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.UnitSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class AudioTestState { IDLE, PLAYING, PLAYED, PLAYED_IN_ENGLISH, UNAVAILABLE }

// Speaks one sample direction exactly as a ride would, then releases the speech engine, so it never competes with the voice of a ride.
class HelmetAudioTest(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(AudioTestState.IDLE)
    val state: StateFlow<AudioTestState> = _state.asStateFlow()
    private var job: Job? = null

    fun play(context: Context, units: UnitSystem) {
        if (_state.value == AudioTestState.PLAYING) return
        _state.value = AudioTestState.PLAYING
        job = scope.launch { _state.value = speakSample(context, units) }
    }

    fun stop() {
        job?.cancel()
        _state.value = AudioTestState.IDLE
    }

    private suspend fun speakSample(context: Context, units: UnitSystem): AudioTestState {
        val events = Channel<VoiceEvent>(Channel.UNLIMITED)
        val voice = VoiceGuidanceController(context) { events.trySend(it) }
        try {
            // A broken engine may never answer, and the rider must still hear that nothing will be spoken.
            val ready = withTimeoutOrNull(ENGINE_TIMEOUT_MS) { events.receive() }
            if (ready == null || ready == VoiceEvent.UNAVAILABLE) return AudioTestState.UNAVAILABLE
            voice.onNavTick(sampleDirection(units))
            val end = withTimeoutOrNull(SPEECH_TIMEOUT_MS) { events.receive() }
            return when {
                end != VoiceEvent.SPOKEN -> AudioTestState.UNAVAILABLE
                ready == VoiceEvent.READY_IN_ENGLISH -> AudioTestState.PLAYED_IN_ENGLISH
                else -> AudioTestState.PLAYED
            }
        } finally {
            voice.shutdown()
        }
    }

    companion object {
        const val ENGINE_TIMEOUT_MS = 5_000L
        const val SPEECH_TIMEOUT_MS = 15_000L

        fun sampleDirection(units: UnitSystem) = NavTickPayload(
            sessionId = "helmet-audio-test",
            sequenceNumber = 1,
            routeRevision = 1,
            timestampMs = 0L,
            state = SessionState.NAVIGATING,
            maneuverType = ManeuverType.TURN_RIGHT,
            distanceToManeuverMeters = 300,
            unitSystem = units,
            hapticCue = HapticCueStage.ADVANCE,
        )
    }
}
