package com.radr.app.sidecar

import com.radr.core.protocol.CommandAckPayload
import com.radr.core.protocol.CorridorPayload
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeTokensPayload
import com.radr.core.protocol.WatchCommandPayload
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
}
