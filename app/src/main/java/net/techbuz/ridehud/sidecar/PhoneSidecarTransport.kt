package net.techbuz.ridehud.sidecar

import net.techbuz.ridehud.core.protocol.CommandAckPayload
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.WatchCommandPayload
import kotlinx.coroutines.flow.Flow

interface PhoneSidecarTransport {
    val incomingCommands: Flow<WatchCommandPayload>

    suspend fun putRoute(payload: RouteMetadataPayload)
    suspend fun putSession(payload: SessionStatePayload)
    suspend fun putNavSnapshot(payload: NavTickPayload)
    suspend fun putSettings(payload: SettingsPayload)
    suspend fun sendNavTick(payload: NavTickPayload)
    suspend fun sendCommandAck(payload: CommandAckPayload)
    suspend fun sendSyncSnapshot(payload: SyncSnapshotPayload)

    // Defaulted so transports predating the Chase Radar extensions keep compiling.
    suspend fun putThemeTokens(payload: ThemeTokensPayload) {}

    suspend fun putCorridor(payload: CorridorPayload) {}

    // Does not wait, so nothing can come between the decision to send and the sending.
    fun sendRiders(payload: RidersPayload) {}
}
