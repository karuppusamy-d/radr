package net.techbuz.ridehud.data.ridelog

import android.content.Context
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SidecarGeoPoint
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.SidecarPolyline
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
import kotlin.math.roundToInt

@Serializable
data class RideLogEntry(
    val id: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long,
    val distanceMeters: Int,
    val durationSeconds: Int,
    val riderProfile: RiderProfile,
    val destinationLabel: String,
    val encodedTrack: String? = null,
    val pointCount: Int = 0,
    // Written by the rider after the ride, and never part of an export.
    val note: String = "",
    val tags: List<String> = emptyList(),
) {
    fun trackPoints(): List<GeoPoint> {
        val encoded = encodedTrack ?: return emptyList()
        return runCatching { SidecarPolyline.decodeCoordinates(encoded, TRACK_PRECISION) }
            .getOrDefault(emptyList())
            .map { GeoPoint(it.latitude, it.longitude) }
    }

    companion object {
        const val TRACK_PRECISION = 5
    }
}

@Serializable
private data class RideLogFile(
    val version: Int = 1,
    val entries: List<RideLogEntry> = emptyList(),
    // Start of the newest ride that was dropped to keep the log short.
    val droppedThroughEpochMs: Long? = null,
)

class RideLogStore(
    private val file: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, FILE_NAME))

    private val mutex = Mutex()
    private val state = MutableStateFlow<List<RideLogEntry>>(emptyList())
    private val readOnlyState = state.asStateFlow()
    private val dropped = MutableStateFlow<Long?>(null)
    private val loadStarted = AtomicBoolean(false)
    private var loaded = false
    private val scope = CoroutineScope(SupervisorJob() + io)

    val entries: StateFlow<List<RideLogEntry>>
        get() {
            // Kick off the disk read on first observation so callers never block the main thread.
            if (loadStarted.compareAndSet(false, true)) scope.launch { load() }
            return readOnlyState
        }

    // Totals for the month of this moment and earlier can be too low. Null while no ride was ever dropped.
    val droppedThroughEpochMs: StateFlow<Long?> = dropped.asStateFlow()

    suspend fun load() {
        loadStarted.set(true)
        mutex.withLock { ensureLoadedLocked() }
    }

    suspend fun add(entry: RideLogEntry) {
        mutex.withLock {
            ensureLoadedLocked()
            val all = (listOf(entry) + state.value.filterNot { it.id == entry.id }).sortedByDescending { it.startedAtEpochMs }
            persistLocked(all.take(MAX_ENTRIES), listOfNotNull(dropped.value, all.getOrNull(MAX_ENTRIES)?.startedAtEpochMs).maxOrNull())
        }
    }

    // False when the ride is gone, for example because the rider deleted it.
    suspend fun setJournal(id: String, note: String, tags: List<String>): Boolean = mutex.withLock {
        ensureLoadedLocked()
        val ride = state.value.firstOrNull { it.id == id } ?: return@withLock false
        val changed = ride.copy(note = RideJournal.cleanNote(note), tags = RideJournal.cleanTags(tags))
        if (changed != ride) persistLocked(state.value.map { if (it.id == id) changed else it })
        true
    }

    suspend fun remove(id: String) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = state.value.filterNot { it.id == id }
            if (next.size != state.value.size) persistLocked(next)
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        val log = withContext(io) { readFromDisk() }
        dropped.value = log.droppedThroughEpochMs
        state.value = log.entries
        loaded = true
    }

    // Writes before publishing so the flow never shows rides that failed to reach disk.
    private suspend fun persistLocked(next: List<RideLogEntry>, droppedThrough: Long? = dropped.value) {
        val payload = SidecarJson.json.encodeToString(RideLogFile.serializer(), RideLogFile(entries = next, droppedThroughEpochMs = droppedThrough))
        withContext(io) { writeAtomically(file, payload) }
        dropped.value = droppedThrough
        state.value = next
    }

    private fun readFromDisk(): RideLogFile {
        if (!file.isFile) return RideLogFile()
        return try {
            if (file.length() > MAX_FILE_BYTES) throw IOException("Ride log file is too large")
            val log = SidecarJson.json.decodeFromString(RideLogFile.serializer(), file.readText())
            val entries = log.entries
                .filter { it.id.isNotBlank() }
                .distinctBy { it.id }
                .sortedByDescending { it.startedAtEpochMs }
                .take(MAX_ENTRIES)
            // Files from before this field say nothing, and a full one has most likely dropped a ride already.
            val full = entries.lastOrNull()?.startedAtEpochMs?.takeIf { entries.size == MAX_ENTRIES }
            RideLogFile(entries = entries, droppedThroughEpochMs = log.droppedThroughEpochMs ?: full)
        } catch (e: Exception) {
            // Keep the unreadable file aside so the next save cannot overwrite data a support step might still recover.
            file.renameTo(File(file.absoluteFile.parentFile, "${file.name}.corrupt"))
            RideLogFile()
        }
    }

    companion object {
        const val MAX_ENTRIES = 200
        private const val FILE_NAME = "ride_log.json"
        private const val MAX_FILE_BYTES = 32L * 1024 * 1024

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

class RideRecorder(
    private val now: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private val points = ArrayList<GeoPoint>()
    private var distanceMeters = 0.0
    private var startedAtEpochMs = 0L
    private var profile = RiderProfile.MOTORCYCLE
    private var destinationLabel = ""
    private var recording = false

    val isRecording: Boolean
        @Synchronized get() = recording

    @Synchronized
    fun start(profile: RiderProfile, destinationLabel: String) {
        reset()
        this.profile = profile
        this.destinationLabel = destinationLabel.trim()
        startedAtEpochMs = now()
        recording = true
    }

    @Synchronized
    fun onFix(point: GeoPoint) {
        if (!recording) return
        if (!point.latitude.isFinite() || !point.longitude.isFinite()) return
        if (point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0) return
        val last = points.lastOrNull()
        if (last != null) {
            val moved = ReplayNavigationEngine.haversineMeters(last, point)
            if (moved < MIN_MOVE_METERS) return
            distanceMeters += moved
        }
        points += point
        if (points.size >= MAX_TRACK_POINTS) decimate()
    }

    @Synchronized
    fun finish(endedAt: Long = now()): RideLogEntry? {
        if (!recording) return null
        val entry = if (points.size < 2 || distanceMeters < MIN_RIDE_METERS) {
            null
        } else {
            RideLogEntry(
                id = idGenerator(),
                startedAtEpochMs = startedAtEpochMs,
                endedAtEpochMs = endedAt,
                distanceMeters = distanceMeters.roundToInt(),
                durationSeconds = ((endedAt - startedAtEpochMs).coerceAtLeast(0L) / 1000L)
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                riderProfile = profile,
                destinationLabel = destinationLabel,
                encodedTrack = SidecarPolyline.encodeCoordinates(
                    points.map { SidecarGeoPoint(it.latitude, it.longitude) },
                    precision = RideLogEntry.TRACK_PRECISION,
                ),
                pointCount = points.size,
            )
        }
        reset()
        return entry
    }

    // Halves the track but keeps the newest point, since the next fix measures its distance from it.
    private fun decimate() {
        val lastIndex = points.lastIndex
        val kept = points.filterIndexed { index, _ -> index % 2 == 0 || index == lastIndex }
        points.clear()
        points.addAll(kept)
    }

    private fun reset() {
        points.clear()
        distanceMeters = 0.0
        startedAtEpochMs = 0L
        destinationLabel = ""
        recording = false
    }

    companion object {
        const val MIN_MOVE_METERS = 5.0
        const val MIN_RIDE_METERS = 50.0
        const val MAX_TRACK_POINTS = 5_000
    }
}
