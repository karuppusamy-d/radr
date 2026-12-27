package net.techbuz.ridehud.core.protocol

import kotlin.math.roundToInt

// Enforces monotonic session, revision, and sequence ordering so delayed DataItems or reordered messages cannot resurrect obsolete maneuvers.
class SidecarOrderingGuard {
    private var activeSessionId: String? = null
    private var activeRevision: Int = -1
    private var lastSequenceNumber: Long = -1L
    private val retiredSessionIds = ArrayDeque<String>()

    fun currentSessionId(): String? = activeSessionId

    fun currentRevision(): Int = activeRevision

    fun lastAppliedSequence(): Long = lastSequenceNumber

    // Accepts authoritative session updates from /ridehud/v1/session or /ridehud/v1/sync and retires superseded sessions.
    fun acceptAuthoritativeSession(session: SessionStatePayload): Boolean {
        val current = activeSessionId
        if (current != null && session.sessionId != current && retiredSessionIds.contains(session.sessionId)) {
            return false
        }
        if (current != null && session.sessionId == current && session.routeRevision < activeRevision) {
            return false
        }
        if (current != null && session.sessionId != current) {
            retireSession(current)
            activeSessionId = session.sessionId
            activeRevision = session.routeRevision
            lastSequenceNumber = -1L
            return true
        }
        if (current == null || session.routeRevision > activeRevision) {
            activeSessionId = session.sessionId
            activeRevision = session.routeRevision
            lastSequenceNumber = -1L
            return true
        }
        return true
    }

    fun acceptNavTick(tick: NavTickPayload): Boolean {
        val current = activeSessionId
        if (current != null && tick.sessionId != current) {
            if (retiredSessionIds.contains(tick.sessionId)) {
                return false
            }
            // A live tick for an unseen session supersedes the previous session only if the session was never retired.
            retireSession(current)
            activeSessionId = tick.sessionId
            activeRevision = tick.routeRevision
            lastSequenceNumber = tick.sequenceNumber
            return true
        }
        if (current == null) {
            activeSessionId = tick.sessionId
            activeRevision = tick.routeRevision
            lastSequenceNumber = tick.sequenceNumber
            return true
        }
        if (tick.routeRevision < activeRevision) {
            return false
        }
        if (tick.routeRevision > activeRevision) {
            activeRevision = tick.routeRevision
            lastSequenceNumber = tick.sequenceNumber
            return true
        }
        if (tick.sequenceNumber <= lastSequenceNumber) {
            return false
        }
        lastSequenceNumber = tick.sequenceNumber
        return true
    }

    private fun retireSession(sessionId: String) {
        if (!retiredSessionIds.contains(sessionId)) {
            retiredSessionIds.addLast(sessionId)
            while (retiredSessionIds.size > MAX_RETIRED_SESSIONS) {
                retiredSessionIds.removeFirst()
            }
        }
    }

    private companion object {
        const val MAX_RETIRED_SESSIONS = 32
    }
}

enum class FreshnessState {
    IDLE,
    LIVE,
    DELAYED,
    STALE,
    DISCONNECTED,
    GPS_UNAVAILABLE,
}

data class FreshnessEvaluation(
    val freshness: FreshnessState,
    val ageMs: Long?,
    val allowHaptics: Boolean,
    val allowDistanceInterpolation: Boolean,
    val dimGuidance: Boolean,
    val clearGuidance: Boolean,
    val showReconnectingBanner: Boolean,
)

object WatchFreshnessEvaluator {
    // Evaluates watch HUD freshness strictly from watch-local monotonic elapsedRealtime timestamps.
    fun evaluate(
        sessionState: SessionState,
        isPhoneReachable: Boolean,
        lastPacketElapsedRealtimeMs: Long?,
        nowElapsedRealtimeMs: Long,
    ): FreshnessEvaluation {
        if (sessionState == SessionState.IDLE || sessionState == SessionState.ARRIVED) {
            return FreshnessEvaluation(
                freshness = FreshnessState.IDLE,
                ageMs = null,
                allowHaptics = sessionState == SessionState.ARRIVED && isPhoneReachable,
                allowDistanceInterpolation = false,
                dimGuidance = false,
                clearGuidance = false,
                showReconnectingBanner = false,
            )
        }

        val ageMs = lastPacketElapsedRealtimeMs?.let { (nowElapsedRealtimeMs - it).coerceAtLeast(0L) }

        if (!isPhoneReachable) {
            val clear = ageMs == null || ageMs > SidecarConstants.CLEAR_GUIDANCE_THRESHOLD_MS
            return FreshnessEvaluation(
                freshness = FreshnessState.DISCONNECTED,
                ageMs = ageMs,
                allowHaptics = false,
                allowDistanceInterpolation = false,
                dimGuidance = true,
                clearGuidance = clear,
                showReconnectingBanner = true,
            )
        }

        if (sessionState == SessionState.GPS_UNAVAILABLE) {
            return FreshnessEvaluation(
                freshness = FreshnessState.GPS_UNAVAILABLE,
                ageMs = ageMs,
                allowHaptics = false,
                allowDistanceInterpolation = false,
                dimGuidance = true,
                clearGuidance = false,
                showReconnectingBanner = false,
            )
        }

        if (ageMs == null || ageMs > SidecarConstants.DELAYED_THRESHOLD_MS) {
            val clear = ageMs == null || ageMs > SidecarConstants.CLEAR_GUIDANCE_THRESHOLD_MS
            return FreshnessEvaluation(
                freshness = FreshnessState.STALE,
                ageMs = ageMs,
                allowHaptics = false,
                allowDistanceInterpolation = false,
                dimGuidance = true,
                clearGuidance = clear,
                showReconnectingBanner = true,
            )
        }

        if (ageMs > SidecarConstants.LIVE_THRESHOLD_MS) {
            return FreshnessEvaluation(
                freshness = FreshnessState.DELAYED,
                ageMs = ageMs,
                allowHaptics = sessionState == SessionState.NAVIGATING,
                allowDistanceInterpolation = false,
                dimGuidance = false,
                clearGuidance = false,
                showReconnectingBanner = false,
            )
        }

        return FreshnessEvaluation(
            freshness = FreshnessState.LIVE,
            ageMs = ageMs,
            allowHaptics = sessionState == SessionState.NAVIGATING,
            allowDistanceInterpolation = sessionState == SessionState.NAVIGATING,
            dimGuidance = false,
            clearGuidance = false,
            showReconnectingBanner = false,
        )
    }
}

data class HapticCueKey(
    val sessionId: String,
    val routeRevision: Int,
    val maneuverId: String,
    val cueStage: HapticCueStage,
)

class HapticCueDeduplicator(private val maxEntries: Int = 64) {
    private val firedKeys = LinkedHashSet<HapticCueKey>()

    fun shouldFire(key: HapticCueKey): Boolean {
        if (key.cueStage == HapticCueStage.NONE || key.cueStage == HapticCueStage.UNKNOWN) {
            return false
        }
        if (firedKeys.contains(key)) {
            return false
        }
        firedKeys.add(key)
        while (firedKeys.size > maxEntries) {
            val oldest = firedKeys.iterator().next()
            firedKeys.remove(oldest)
        }
        return true
    }

    fun clear() {
        firedKeys.clear()
    }
}

object SpeedAwareHapticPolicy {
    // Computes time-to-maneuver cue thresholds (~8s advance, ~3s imminent) clamped per rider profile.
    fun computeCueStage(
        distanceMeters: Int,
        speedKmh: Int,
        riderProfile: RiderProfile,
    ): HapticCueStage {
        if (distanceMeters < 0) return HapticCueStage.NONE
        val speedMps = (speedKmh.coerceAtLeast(0) / 3.6)

        val (minAdvanceM, maxAdvanceM, minImminentM, maxImminentM) = when (riderProfile) {
            RiderProfile.BICYCLE -> Quadruple(30, 120, 12, 45)
            RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> Quadruple(60, 260, 20, 90)
        }

        val imminentThreshold = (speedMps * 3.0).roundToInt().coerceIn(minImminentM, maxImminentM)
        val advanceThreshold = (speedMps * 8.0).roundToInt().coerceIn(minAdvanceM, maxAdvanceM)

        return when {
            distanceMeters <= imminentThreshold -> HapticCueStage.IMMINENT
            distanceMeters <= advanceThreshold -> HapticCueStage.ADVANCE
            else -> HapticCueStage.NONE
        }
    }

    private data class Quadruple(
        val minAdvance: Int,
        val maxAdvance: Int,
        val minImminent: Int,
        val maxImminent: Int,
    )
}
