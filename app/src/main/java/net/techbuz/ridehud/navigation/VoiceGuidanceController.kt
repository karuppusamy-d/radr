package net.techbuz.ridehud.navigation

import android.content.Context
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.core.protocol.HapticCueDeduplicator
import net.techbuz.ridehud.core.protocol.HapticCueKey
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.arrivesAtStop
import net.techbuz.ridehud.core.protocol.withSide
import java.util.Locale
import kotlin.math.abs

object VoiceCueFormatter {
    fun formatAnnouncement(
        context: Context,
        tick: NavTickPayload,
        ttsLocale: Locale = AppLocales.effectiveLocale(context),
    ): String? {
        if (tick.hapticCue == HapticCueStage.NONE || tick.hapticCue == HapticCueStage.UNKNOWN) {
            return null
        }
        val localized = contextForLocale(context, ttsLocale)
        return when (tick.state) {
            SessionState.OFF_ROUTE -> localized.getString(R.string.tts_off_route)
            SessionState.ARRIVED -> localized.getString(R.string.tts_arrived)
            SessionState.NAVIGATING -> {
                val actionRes = if (tick.arrivesAtStop) {
                    R.string.tts_arrive_at_stop
                } else {
                    maneuverPhraseRes(tick.maneuverType, tick.maneuverModifier) ?: return null
                }
                val action = localized.getString(actionRes)
                val hasRoad = tick.maneuverType != ManeuverType.ROUNDABOUT && tick.maneuverType != ManeuverType.ARRIVE
                val road = tick.roadName?.takeIf { it.isNotBlank() && hasRoad }
                val dist = tick.distanceToManeuverMeters
                when {
                    dist != null && tick.hapticCue == HapticCueStage.IMMINENT -> {
                        if (road != null) localized.getString(R.string.tts_now_onto, action, road)
                        else localized.getString(R.string.tts_now, action)
                    }
                    dist != null -> {
                        val spoken = spokenDistance(localized, dist, tick.unitSystem, ttsLocale)
                        if (road != null) localized.getString(R.string.tts_in_distance_onto, spoken, action, road)
                        else localized.getString(R.string.tts_in_distance, spoken, action)
                    }
                    road != null -> localized.getString(R.string.tts_action_onto, action, road)
                    else -> localized.getString(R.string.tts_action_only, action)
                }
            }
            else -> null
        }
    }

    private fun contextForLocale(context: Context, locale: Locale): Context {
        val base = AppLocales.localizedContext(context)
        val resources = base.resources ?: return base
        val config = Configuration(resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }

    private fun maneuverPhraseRes(type: ManeuverType, modifier: ManeuverModifier): Int? = when (type) {
        ManeuverType.TURN_LEFT -> R.string.tts_maneuver_turn_left
        ManeuverType.TURN_RIGHT -> R.string.tts_maneuver_turn_right
        ManeuverType.SLIGHT_LEFT -> R.string.tts_maneuver_slight_left
        ManeuverType.SLIGHT_RIGHT -> R.string.tts_maneuver_slight_right
        ManeuverType.SHARP_LEFT -> R.string.tts_maneuver_sharp_left
        ManeuverType.SHARP_RIGHT -> R.string.tts_maneuver_sharp_right
        ManeuverType.STRAIGHT -> R.string.tts_maneuver_straight
        ManeuverType.UTURN -> R.string.tts_maneuver_uturn
        ManeuverType.ROUNDABOUT -> R.string.tts_maneuver_roundabout
        ManeuverType.EXIT_ROUNDABOUT -> R.string.tts_maneuver_exit_roundabout
        ManeuverType.MERGE -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> R.string.tts_maneuver_merge_left
            ManeuverType.SLIGHT_RIGHT -> R.string.tts_maneuver_merge_right
            else -> R.string.tts_maneuver_merge
        }
        ManeuverType.FORK -> when (type.withSide(modifier)) {
            ManeuverType.SLIGHT_LEFT -> R.string.tts_maneuver_keep_left
            ManeuverType.SLIGHT_RIGHT -> R.string.tts_maneuver_keep_right
            else -> R.string.tts_maneuver_fork
        }
        ManeuverType.ARRIVE -> R.string.tts_maneuver_arrive
        ManeuverType.DEPART, ManeuverType.UNKNOWN -> null
    }

    private fun spokenDistance(context: Context, meters: Int, unitSystem: UnitSystem, locale: Locale): String = when (unitSystem) {
        UnitSystem.IMPERIAL -> {
            val feet = ((meters * 3.28084) / 50.0).toInt().coerceAtLeast(1) * 50
            if (feet >= 1000) {
                val miles = meters / 1609.34
                val quantity = if (abs(miles - 1.0) < 0.05) 1 else 2
                context.resources.getQuantityString(R.plurals.tts_distance_miles, quantity, RideHudFormat.formatOneDecimal(miles, locale))
            } else {
                context.resources.getQuantityString(R.plurals.tts_distance_feet, feet, RideHudFormat.formatInt(feet, locale))
            }
        }
        UnitSystem.METRIC, UnitSystem.UNKNOWN -> {
            val rounded = ((meters + 25) / 50).coerceAtLeast(1) * 50
            if (rounded >= 1000) {
                val km = meters / 1000.0
                val quantity = if (abs(km - 1.0) < 0.05) 1 else 2
                context.resources.getQuantityString(R.plurals.tts_distance_kilometers, quantity, RideHudFormat.formatOneDecimal(km, locale))
            } else {
                context.resources.getQuantityString(R.plurals.tts_distance_meters, rounded, RideHudFormat.formatInt(rounded, locale))
            }
        }
    }

    @Deprecated("Use Context overload for localized voice cues")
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

enum class VoiceEvent { READY, READY_IN_ENGLISH, UNAVAILABLE, SPOKEN }

// Opt-in phone-side TextToSpeech controller using AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK for helmet Bluetooth intercoms.
class VoiceGuidanceController(
    context: Context,
    private val onEvent: (VoiceEvent) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val deduplicator = HapticCueDeduplicator()
    private val navAudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady = false
    @Volatile
    private var requestedLocale: Locale = AppLocales.effectiveLocale(appContext)
    @Volatile
    private var activeTtsLocale: Locale = requestedLocale
    // Ticks, the Mute button and the speech engine all change this from different threads.
    private var activeFocusRequest: AudioFocusRequest? = null

    init {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                engine.setAudioAttributes(navAudioAttributes)
                val spoken = applyLocale(engine, requestedLocale)
                activeTtsLocale = spoken ?: Locale.US
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        abandonAudioFocus()
                        onEvent(VoiceEvent.SPOKEN)
                    }
                    @Deprecated("Deprecated in Android API")
                    override fun onError(utteranceId: String?) = speechFailed()
                    override fun onError(utteranceId: String?, errorCode: Int) = speechFailed()
                })
                isReady = true
                onEvent(
                    when (spoken?.language) {
                        null -> VoiceEvent.UNAVAILABLE
                        requestedLocale.language -> VoiceEvent.READY
                        else -> VoiceEvent.READY_IN_ENGLISH
                    },
                )
            } else {
                onEvent(VoiceEvent.UNAVAILABLE)
            }
        }
    }

    fun onNavTick(tick: NavTickPayload) {
        if (!isReady) return
        val announcement = VoiceCueFormatter.formatAnnouncement(appContext, tick, activeTtsLocale) ?: return
        val key = HapticCueKey(
            sessionId = tick.sessionId,
            routeRevision = tick.routeRevision,
            maneuverId = tick.maneuverId ?: tick.state.name,
            cueStage = tick.hapticCue,
        )
        if (!deduplicator.shouldFire(key)) return

        requestDuckingAudioFocus()
        val queued = tts?.speak(announcement, TextToSpeech.QUEUE_FLUSH, null, "ridehud-${tick.sequenceNumber}")
        if (queued != TextToSpeech.SUCCESS) speechFailed()
    }

    private fun speechFailed() {
        abandonAudioFocus()
        onEvent(VoiceEvent.UNAVAILABLE)
    }

    @Synchronized
    fun updateLocale(locale: Locale) {
        requestedLocale = locale
        val engine = tts
        if (isReady && engine != null) {
            activeTtsLocale = applyLocale(engine, locale) ?: Locale.US
        } else {
            activeTtsLocale = locale
        }
    }

    // Null when the engine has a voice for neither the app language nor English.
    private fun applyLocale(engine: TextToSpeech, requested: Locale): Locale? {
        val candidates = buildList {
            add(requested)
            val languageOnly = Locale.forLanguageTag(requested.language)
            if (languageOnly.language.isNotEmpty() && languageOnly != requested) add(languageOnly)
            if (requested != Locale.US && languageOnly != Locale.US) add(Locale.US)
        }
        for (candidate in candidates) {
            val result = engine.setLanguage(candidate)
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                return candidate
            }
        }
        return null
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
