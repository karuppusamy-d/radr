package com.radr.app.data.pins

import android.content.Context
import com.radr.app.domain.navigation.GeoPoint
import com.radr.core.protocol.SidecarJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

@Serializable
data class SavedPin(
    val id: String,
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val createdAtEpochMs: Long,
    val source: String = SOURCE_MAP,
) {
    val point: GeoPoint get() = GeoPoint(latitude, longitude)

    companion object {
        const val SOURCE_MAP = "map"
        const val SOURCE_GPX = "gpx"
        const val SOURCE_SEARCH = "search"
    }
}

@Serializable
private data class SavedPinsFile(
    val version: Int = 1,
    val pins: List<SavedPin> = emptyList(),
)

class SavedPinsStore(
    private val file: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, FILE_NAME))

    private val mutex = Mutex()
    private val state = MutableStateFlow<List<SavedPin>>(emptyList())
    private val readOnlyState = state.asStateFlow()
    private val loadStarted = AtomicBoolean(false)
    private var loaded = false
    private val scope = CoroutineScope(SupervisorJob() + io)

    val pins: StateFlow<List<SavedPin>>
        get() {
            // Kick off the disk read on first observation so callers never block the main thread.
            if (loadStarted.compareAndSet(false, true)) scope.launch { load() }
            return readOnlyState
        }

    suspend fun load() {
        loadStarted.set(true)
        mutex.withLock { ensureLoadedLocked() }
    }

    suspend fun add(label: String, point: GeoPoint, source: String = SavedPin.SOURCE_MAP): SavedPin {
        require(isValidCoordinate(point.latitude, point.longitude)) { "Invalid pin coordinates" }
        return mutex.withLock {
            ensureLoadedLocked()
            val pin = SavedPin(
                id = idGenerator(),
                label = normalizeLabel(label),
                latitude = point.latitude,
                longitude = point.longitude,
                createdAtEpochMs = now(),
                source = source,
            )
            persistLocked((listOf(pin) + state.value).take(MAX_PINS))
            pin
        }
    }

    suspend fun addAll(points: List<Pair<String, GeoPoint>>, source: String): Int = mutex.withLock {
        ensureLoadedLocked()
        val seen = state.value.mapTo(HashSet()) { coordinateKey(it.latitude, it.longitude) }
        val createdAt = now()
        val fresh = ArrayList<SavedPin>()
        for ((label, point) in points) {
            if (!isValidCoordinate(point.latitude, point.longitude)) continue
            if (!seen.add(coordinateKey(point.latitude, point.longitude))) continue
            fresh += SavedPin(
                id = idGenerator(),
                label = normalizeLabel(label),
                latitude = point.latitude,
                longitude = point.longitude,
                createdAtEpochMs = createdAt,
                source = source,
            )
        }
        if (fresh.isEmpty()) return@withLock 0
        persistLocked((fresh + state.value).take(MAX_PINS))
        fresh.size.coerceAtMost(MAX_PINS)
    }

    suspend fun remove(id: String) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = state.value.filterNot { it.id == id }
            if (next.size != state.value.size) persistLocked(next)
        }
    }

    suspend fun rename(id: String, label: String) {
        val normalized = normalizeLabel(label)
        mutex.withLock {
            ensureLoadedLocked()
            val current = state.value
            if (current.none { it.id == id && it.label != normalized }) return
            persistLocked(current.map { if (it.id == id) it.copy(label = normalized) else it })
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        state.value = withContext(io) { readFromDisk() }
        loaded = true
    }

    // Writes before publishing so the flow never shows pins that failed to reach disk.
    private suspend fun persistLocked(next: List<SavedPin>) {
        val payload = SidecarJson.json.encodeToString(SavedPinsFile.serializer(), SavedPinsFile(pins = next))
        withContext(io) { writeAtomically(file, payload) }
        state.value = next
    }

    private fun readFromDisk(): List<SavedPin> {
        if (!file.isFile) return emptyList()
        return try {
            if (file.length() > MAX_FILE_BYTES) throw IOException("Saved pins file is too large")
            val decoded = SidecarJson.json.decodeFromString(SavedPinsFile.serializer(), file.readText())
            decoded.pins
                .filter { it.id.isNotBlank() && isValidCoordinate(it.latitude, it.longitude) }
                .map { it.copy(label = normalizeLabel(it.label)) }
                .distinctBy { it.id }
                .sortedByDescending { it.createdAtEpochMs }
                .take(MAX_PINS)
        } catch (e: Exception) {
            // Keep the unreadable file aside so the next save cannot overwrite data a support step might still recover.
            file.renameTo(File(file.absoluteFile.parentFile, "${file.name}.corrupt"))
            emptyList()
        }
    }

    companion object {
        const val MAX_PINS = 500
        const val MAX_LABEL_CHARS = 60
        const val DEFAULT_LABEL = "Dropped pin"
        private const val FILE_NAME = "saved_pins.json"
        private const val MAX_FILE_BYTES = 4L * 1024 * 1024
        private val CONTROL_OR_SPACE = Regex("[\\s\\p{Cc}]+")

        internal fun isValidCoordinate(latitude: Double, longitude: Double): Boolean =
            latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0

        internal fun normalizeLabel(raw: String): String {
            val collapsed = raw.replace(CONTROL_OR_SPACE, " ").trim()
            if (collapsed.isEmpty()) return DEFAULT_LABEL
            if (collapsed.length <= MAX_LABEL_CHARS) return collapsed
            var end = MAX_LABEL_CHARS
            if (Character.isHighSurrogate(collapsed[end - 1])) end -= 1
            return collapsed.substring(0, end).trimEnd()
        }

        private fun coordinateKey(latitude: Double, longitude: Double): Pair<Long, Long> =
            (latitude * 1e6).roundToLong() to (longitude * 1e6).roundToLong()

        private fun writeAtomically(target: File, text: String) {
            val dir = target.absoluteFile.parentFile ?: throw IOException("Missing parent directory")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.name}")
            val temp = File(dir, "${target.name}.tmp")
            FileOutputStream(temp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            // rename(2) replaces atomically on Android; the delete fallback covers filesystems that refuse to overwrite.
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.delete()
                    throw IOException("Cannot replace ${target.name}")
                }
            }
        }
    }
}
