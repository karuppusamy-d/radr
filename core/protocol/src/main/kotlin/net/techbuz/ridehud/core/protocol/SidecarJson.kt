package net.techbuz.ridehud.core.protocol

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@OptIn(ExperimentalSerializationApi::class)
object SidecarJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    inline fun <reified T> encodeToString(value: T): String = json.encodeToString(value)

    inline fun <reified T> decodeFromString(raw: String): T = json.decodeFromString(raw)

    inline fun <reified T> encodeToBytes(value: T): ByteArray =
        encodeToString(value).encodeToByteArray()

    inline fun <reified T> decodeFromBytes(bytes: ByteArray): T =
        decodeFromString(bytes.decodeToString())

    // Bounds road labels to 48 UTF-8 characters without splitting surrogate pairs.
    fun truncateRoadName(roadName: String?, maxChars: Int = SidecarConstants.MAX_ROAD_NAME_CHARS): String? {
        if (roadName == null) return null
        val trimmed = roadName.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.length <= maxChars) return trimmed
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(trimmed[end - 1])) {
            end -= 1
        }
        return trimmed.substring(0, end)
    }
}
