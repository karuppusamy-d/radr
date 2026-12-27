package net.techbuz.ridehud.data.pins

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.domain.navigation.DROPPED_PIN
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.SidecarJson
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
enum class PinRole {
    NONE,
    HOME,
    WORK,
}

@Serializable
data class SavedPlaceList(
    val id: String,
    val name: String,
    val builtIn: Boolean = false,
) {
    fun displayName(context: Context): String {
        val localized = AppLocales.localizedContext(context)
        return when (id) {
            FAVORITES_ID -> localized.getString(R.string.saved_list_favorites)
            WEEKEND_RIDES_ID -> localized.getString(R.string.saved_list_weekend_rides)
            PIT_STOPS_ID -> localized.getString(R.string.saved_list_pit_stops)
            else -> name
        }
    }

    companion object {
        const val FAVORITES_ID = "favorites"
        const val WEEKEND_RIDES_ID = "weekend_rides"
        const val PIT_STOPS_ID = "pit_stops"

        val BUILT_IN: List<SavedPlaceList> = listOf(
            SavedPlaceList(FAVORITES_ID, "Favorites", builtIn = true),
            SavedPlaceList(WEEKEND_RIDES_ID, "Weekend Rides", builtIn = true),
            SavedPlaceList(PIT_STOPS_ID, "Pit Stops", builtIn = true),
        )
    }
}

@Serializable
data class SavedPin(
    val id: String,
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val createdAtEpochMs: Long,
    val source: String = SOURCE_MAP,
    val listId: String = SavedPlaceList.FAVORITES_ID,
    val role: PinRole = PinRole.NONE,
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
    val version: Int = 2,
    val pins: List<SavedPin> = emptyList(),
    val lists: List<SavedPlaceList> = emptyList(),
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
    private val listsState = MutableStateFlow<List<SavedPlaceList>>(SavedPlaceList.BUILT_IN)
    private val readOnlyListsState = listsState.asStateFlow()
    private val loadStarted = AtomicBoolean(false)
    private var loaded = false
    private val scope = CoroutineScope(SupervisorJob() + io)

    val pins: StateFlow<List<SavedPin>>
        get() {
            // Kick off the disk read on first observation so callers never block the main thread.
            if (loadStarted.compareAndSet(false, true)) scope.launch { load() }
            return readOnlyState
        }

    val lists: StateFlow<List<SavedPlaceList>>
        get() {
            if (loadStarted.compareAndSet(false, true)) scope.launch { load() }
            return readOnlyListsState
        }

    suspend fun load() {
        loadStarted.set(true)
        mutex.withLock { ensureLoadedLocked() }
    }

    suspend fun add(
        label: String,
        point: GeoPoint,
        source: String = SavedPin.SOURCE_MAP,
        listId: String = SavedPlaceList.FAVORITES_ID,
        role: PinRole = PinRole.NONE,
    ): SavedPin {
        require(isValidCoordinate(point.latitude, point.longitude)) { "Invalid pin coordinates" }
        return mutex.withLock {
            ensureLoadedLocked()
            val resolvedListId = if (listsState.value.any { it.id == listId }) listId else SavedPlaceList.FAVORITES_ID
            val pin = SavedPin(
                id = idGenerator(),
                label = normalizeLabel(label),
                latitude = point.latitude,
                longitude = point.longitude,
                createdAtEpochMs = now(),
                source = source,
                listId = resolvedListId,
                role = role,
            )
            val base = if (role != PinRole.NONE) {
                state.value.map { if (it.role == role) it.copy(role = PinRole.NONE) else it }
            } else {
                state.value
            }
            persistLocked((listOf(pin) + base).capped(), listsState.value)
            pin
        }
    }

    suspend fun setHomeOrWork(
        role: PinRole,
        label: String,
        point: GeoPoint,
        source: String = SavedPin.SOURCE_MAP,
    ): SavedPin {
        require(role == PinRole.HOME || role == PinRole.WORK) { "Role must be HOME or WORK" }
        require(isValidCoordinate(point.latitude, point.longitude)) { "Invalid pin coordinates" }
        return mutex.withLock {
            ensureLoadedLocked()
            val normalized = normalizeLabel(label)
            val existingAtPoint = state.value.firstOrNull { coordinateKey(it.latitude, it.longitude) == coordinateKey(point.latitude, point.longitude) }
            if (existingAtPoint != null) {
                val updated = existingAtPoint.copy(label = normalized, role = role)
                val next = state.value.map { pin ->
                    when {
                        pin.id == existingAtPoint.id -> updated
                        pin.role == role -> pin.copy(role = PinRole.NONE)
                        else -> pin
                    }
                }
                persistLocked(next, listsState.value)
                updated
            } else {
                val pin = SavedPin(
                    id = idGenerator(),
                    label = normalized,
                    latitude = point.latitude,
                    longitude = point.longitude,
                    createdAtEpochMs = now(),
                    source = source,
                    listId = SavedPlaceList.FAVORITES_ID,
                    role = role,
                )
                val cleared = state.value.map { if (it.role == role) it.copy(role = PinRole.NONE) else it }
                persistLocked((listOf(pin) + cleared).capped(), listsState.value)
                pin
            }
        }
    }

    // A full list makes room by dropping the oldest ordinary place, never Home or Work.
    private fun List<SavedPin>.capped(): List<SavedPin> =
        if (size <= MAX_PINS) this else indexOfLast { it.role == PinRole.NONE }.let { drop -> filterIndexed { i, _ -> i != drop } }

    suspend fun setPinRole(id: String, role: PinRole) {
        mutex.withLock {
            ensureLoadedLocked()
            if (state.value.none { it.id == id }) return
            val next = state.value.map { pin ->
                when {
                    pin.id == id -> pin.copy(role = role)
                    role != PinRole.NONE && pin.role == role -> pin.copy(role = PinRole.NONE)
                    else -> pin
                }
            }
            if (next != state.value) persistLocked(next, listsState.value)
        }
    }

    suspend fun moveToList(id: String, listId: String) {
        mutex.withLock {
            ensureLoadedLocked()
            if (listsState.value.none { it.id == listId }) return
            val next = state.value.map { if (it.id == id) it.copy(listId = listId) else it }
            if (next != state.value) persistLocked(next, listsState.value)
        }
    }

    suspend fun createList(name: String): SavedPlaceList? {
        val normalized = normalizeListName(name) ?: return null
        return mutex.withLock {
            ensureLoadedLocked()
            val existing = listsState.value.firstOrNull { it.name.equals(normalized, ignoreCase = true) }
            if (existing != null) return@withLock existing
            if (listsState.value.size >= MAX_LISTS) return@withLock null
            val slug = normalized.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24).ifEmpty { "list" }
            var id = "list_$slug"
            var suffix = 2
            while (listsState.value.any { it.id == id }) {
                id = "list_${slug}_${suffix++}"
            }
            val created = SavedPlaceList(id = id, name = normalized, builtIn = false)
            persistLocked(state.value, listsState.value + created)
            created
        }
    }

    suspend fun deleteList(listId: String) {
        mutex.withLock {
            ensureLoadedLocked()
            val target = listsState.value.firstOrNull { it.id == listId } ?: return
            if (target.builtIn) return
            val nextLists = listsState.value.filterNot { it.id == listId }
            val nextPins = state.value.map { if (it.listId == listId) it.copy(listId = SavedPlaceList.FAVORITES_ID) else it }
            persistLocked(nextPins, nextLists)
        }
    }

    suspend fun addAll(
        points: List<Pair<String, GeoPoint>>,
        source: String,
        listId: String = SavedPlaceList.FAVORITES_ID,
    ): Int = mutex.withLock {
        ensureLoadedLocked()
        val resolvedListId = if (listsState.value.any { it.id == listId }) listId else SavedPlaceList.FAVORITES_ID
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
                listId = resolvedListId,
            )
        }
        // A large file must not push out places the rider saved, such as Home.
        val added = fresh.take((MAX_PINS - state.value.size).coerceAtLeast(0))
        if (added.isEmpty()) return@withLock 0
        persistLocked(added + state.value, listsState.value)
        added.size
    }

    suspend fun remove(id: String) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = state.value.filterNot { it.id == id }
            if (next.size != state.value.size) persistLocked(next, listsState.value)
        }
    }

    suspend fun rename(id: String, label: String) {
        val normalized = normalizeLabel(label)
        mutex.withLock {
            ensureLoadedLocked()
            val current = state.value
            if (current.none { it.id == id && it.label != normalized }) return
            persistLocked(current.map { if (it.id == id) it.copy(label = normalized) else it }, listsState.value)
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        val loadedData = withContext(io) { readFromDisk() }
        state.value = loadedData.first
        listsState.value = loadedData.second
        loaded = true
    }

    // Writes before publishing so the flow never shows pins that failed to reach disk.
    private suspend fun persistLocked(nextPins: List<SavedPin>, nextLists: List<SavedPlaceList>) {
        val customOnly = nextLists.filterNot { it.builtIn }
        val payload = SidecarJson.json.encodeToString(
            SavedPinsFile.serializer(),
            SavedPinsFile(pins = nextPins, lists = customOnly),
        )
        withContext(io) { writeAtomically(file, payload) }
        state.value = nextPins
        listsState.value = nextLists
    }

    private fun readFromDisk(): Pair<List<SavedPin>, List<SavedPlaceList>> {
        if (!file.isFile) return emptyList<SavedPin>() to SavedPlaceList.BUILT_IN
        return try {
            if (file.length() > MAX_FILE_BYTES) throw IOException("Saved pins file is too large")
            val decoded = SidecarJson.json.decodeFromString(SavedPinsFile.serializer(), file.readText())
            val builtInIds = SavedPlaceList.BUILT_IN.mapTo(HashSet()) { it.id }
            val customs = decoded.lists
                .filter { it.id.isNotBlank() && it.id !in builtInIds }
                .mapNotNull { list -> normalizeListName(list.name)?.let { list.copy(name = it, builtIn = false) } }
                .distinctBy { it.id }
                .take(MAX_LISTS - SavedPlaceList.BUILT_IN.size)
            val allLists = SavedPlaceList.BUILT_IN + customs
            val validListIds = allLists.mapTo(HashSet()) { it.id }
            val seenRoles = HashSet<PinRole>()
            val pins = decoded.pins
                .filter { it.id.isNotBlank() && isValidCoordinate(it.latitude, it.longitude) }
                .map {
                    it.copy(
                        label = normalizeLabel(it.label),
                        listId = if (it.listId in validListIds) it.listId else SavedPlaceList.FAVORITES_ID,
                    )
                }
                .distinctBy { it.id }
                .sortedByDescending { it.createdAtEpochMs }
                .map { pin ->
                    // Keep only the newest pin for singleton HOME/WORK roles.
                    if (pin.role != PinRole.NONE && !seenRoles.add(pin.role)) {
                        pin.copy(role = PinRole.NONE)
                    } else {
                        pin
                    }
                }
                .take(MAX_PINS)
            pins to allLists
        } catch (e: Exception) {
            // Keep the unreadable file aside so the next save cannot overwrite data a support step might still recover.
            file.renameTo(File(file.absoluteFile.parentFile, "${file.name}.corrupt"))
            emptyList<SavedPin>() to SavedPlaceList.BUILT_IN
        }
    }

    companion object {
        const val MAX_PINS = 500
        const val MAX_LISTS = 20
        const val MAX_LABEL_CHARS = 60
        const val MAX_LIST_NAME_CHARS = 32
        const val DEFAULT_LABEL = DROPPED_PIN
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

        internal fun normalizeListName(raw: String): String? {
            val collapsed = raw.replace(CONTROL_OR_SPACE, " ").trim()
            if (collapsed.isEmpty()) return null
            return collapsed.take(MAX_LIST_NAME_CHARS).trimEnd().ifEmpty { null }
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
