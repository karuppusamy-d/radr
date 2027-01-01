package net.techbuz.ridehud.data.group

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlinx.serialization.Serializable

internal const val RIDING_MS = 12 * 3_600_000L
private const val LOBBY_MS = 7 * 86_400_000L

// No ride lives longer, so this also ends one whose server time the phone never learned.
internal const val MAX_RIDE_MS = LOBBY_MS + RIDING_MS

internal interface RideTime {
    // The rider can change this one.
    val wallMs: Long

    // Since the phone was switched on, asleep or not.
    val elapsedMs: Long

    // Different after every restart of the phone, which sets [elapsedMs] back.
    val boot: Int
}

internal class PhoneTime(private val context: Context) : RideTime {
    override val wallMs: Long get() = System.currentTimeMillis()
    override val elapsedMs: Long get() = SystemClock.elapsedRealtime()
    override val boot: Int get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
}

// The server's time when the phone last heard it, counted on from there without trusting the phone's own date.
@Serializable
internal data class RideClock(
    // Null until the server has said it.
    val serverMs: Long?,
    val wallMs: Long,
    val elapsedMs: Long,
    val boot: Int,
) {
    fun ageMs(now: RideTime): Long =
        if (now.boot == boot && now.elapsedMs >= elapsedMs) now.elapsedMs - elapsedMs else (now.wallMs - wallMs).coerceAtLeast(0)

    fun serverNowMs(now: RideTime): Long? = serverMs?.plus(ageMs(now))

    // A time of the server as this phone's clock would show it.
    fun onThisPhone(serverTimeMs: Long): Long = if (serverMs == null) serverTimeMs else serverTimeMs - serverMs + wallMs

    companion object {
        fun at(serverMs: Long?, now: RideTime) = RideClock(serverMs, now.wallMs, now.elapsedMs, now.boot)
    }
}

internal val RideServerState.endsAtMs: Long get() = if (startedAtMs == null) expiresAtMs else minOf(expiresAtMs, startedAtMs + RIDING_MS)

// How long this phone may keep the ride without hearing from the server. 0 or less means it is over.
internal fun GroupRide.leftMs(now: RideTime): Long {
    val serverNow = clock.serverNowMs(now)
    return if (serverState == null || serverNow == null) MAX_RIDE_MS - clock.ageMs(now) else serverState.endsAtMs - serverNow
}
