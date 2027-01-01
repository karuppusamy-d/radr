package net.techbuz.ridehud.core.protocol

object SidecarConstants {
    const val PROTOCOL_VERSION: Int = 1
    const val DATA_KEY_PAYLOAD: String = "payload"
    const val MAX_ROAD_NAME_CHARS: Int = 48

    // Marks the phone's ride notifications, which the watch app replaces with its own.
    const val RIDE_NOTIFICATION_BRIDGE_TAG: String = "ridehud_ride"

    // From this speed, the phone locks typing and the watch locks its menus.
    const val MOTION_LOCK_SPEED_KMH: Int = 8

    const val HEARTBEAT_INTERVAL_MS: Long = 2_500L
    const val LIVE_THRESHOLD_MS: Long = 4_000L
    const val DELAYED_THRESHOLD_MS: Long = 7_000L
    const val CLEAR_GUIDANCE_THRESHOLD_MS: Long = 15_000L

    // The phone repeats the other riders with each heartbeat, so one lost message changes nothing and two missing in a row say that they are not where they were.
    const val RIDERS_OLD_MS: Long = 5_500L
    const val RIDERS_GONE_MS: Long = 7_000L

    // Corridor geometry is refreshed after the rider moves this far from the last corridor origin.
    const val CORRIDOR_RADIUS_M: Int = 700
    const val CORRIDOR_REFRESH_DISTANCE_M: Int = 250
    // Keeps durable DataItems well under the 100 KB Data Layer limit.
    const val MAX_ROUTE_POLYLINE_POINTS: Int = 1_500
    const val MAX_CORRIDOR_PAYLOAD_BYTES: Int = 48_000
}

object SidecarPaths {
    const val PREFIX: String = "/ridehud/v1/"

    // Durable state sent over DataClient.
    const val ROUTE: String = "/ridehud/v1/route"
    const val SESSION: String = "/ridehud/v1/session"
    const val NAV_SNAPSHOT: String = "/ridehud/v1/nav_snapshot"
    const val SETTINGS: String = "/ridehud/v1/settings"
    const val CORRIDOR: String = "/ridehud/v1/corridor"
    const val THEME_TOKENS: String = "/ridehud/v1/theme_tokens"

    // Ephemeral live ticks and commands sent over MessageClient.
    const val NAV: String = "/ridehud/v1/nav"
    const val RIDERS: String = "/ridehud/v1/riders"
    const val CMD: String = "/ridehud/v1/cmd"
    const val ACK: String = "/ridehud/v1/ack"
    const val SYNC: String = "/ridehud/v1/sync"
}

object SidecarCapabilities {
    const val PHONE: String = "ridehud_phone_v1"
    const val WATCH: String = "ridehud_watch_v1"
}
