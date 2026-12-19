package com.radr.core.protocol

object SidecarConstants {
    const val PROTOCOL_VERSION: Int = 1
    const val DATA_KEY_PAYLOAD: String = "payload"
    const val MAX_ROAD_NAME_CHARS: Int = 48

    const val HEARTBEAT_INTERVAL_MS: Long = 2_500L
    const val LIVE_THRESHOLD_MS: Long = 4_000L
    const val DELAYED_THRESHOLD_MS: Long = 7_000L
    const val CLEAR_GUIDANCE_THRESHOLD_MS: Long = 15_000L
}

object SidecarPaths {
    const val PREFIX: String = "/radr/v1/"

    // Durable state sent over DataClient.
    const val ROUTE: String = "/radr/v1/route"
    const val SESSION: String = "/radr/v1/session"
    const val NAV_SNAPSHOT: String = "/radr/v1/nav_snapshot"
    const val SETTINGS: String = "/radr/v1/settings"

    // Ephemeral live ticks and commands sent over MessageClient.
    const val NAV: String = "/radr/v1/nav"
    const val CMD: String = "/radr/v1/cmd"
    const val ACK: String = "/radr/v1/ack"
    const val SYNC: String = "/radr/v1/sync"
}

object SidecarCapabilities {
    const val PHONE: String = "radr_phone_v1"
    const val WATCH: String = "radr_watch_v1"
}
