package net.techbuz.ridehud.data.storage

import net.techbuz.ridehud.core.protocol.SidecarJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

// One small JSON document on the phone. A change is on disk before anyone sees it, so nothing shown can be lost by a crash.
class JsonFileStore<T>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val empty: T,
    private val io: CoroutineDispatcher,
    // Runs on what was read, because the file may come from another version or a restored backup.
    private val clean: (T) -> T = { it },
) {
    private val mutex = Mutex()
    private val state = MutableStateFlow(empty)
    private val loadStarted = AtomicBoolean(false)
    private var loaded = false
    private val scope = CoroutineScope(SupervisorJob() + io)

    // The first look starts the disk read, so callers never block the main thread.
    val value: StateFlow<T>
        get() {
            if (loadStarted.compareAndSet(false, true)) scope.launch { load() }
            return state.asStateFlow()
        }

    suspend fun load() {
        loadStarted.set(true)
        mutex.withLock { ensureLoadedLocked() }
    }

    // [change] returns the same document to leave the file alone.
    suspend fun update(change: (T) -> T) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = change(state.value)
            if (next == state.value) return@withLock
            withContext(io) { writeAtomically(SidecarJson.json.encodeToString(serializer, next)) }
            state.value = next
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (loaded) return
        state.value = withContext(io) { readFromDisk() }
        loaded = true
    }

    private fun readFromDisk(): T {
        if (!file.isFile) return empty
        return try {
            if (file.length() > MAX_FILE_BYTES) throw IOException("${file.name} is too large")
            clean(SidecarJson.json.decodeFromString(serializer, file.readText()))
        } catch (_: Exception) {
            // Kept aside so the next save cannot overwrite data that might still be recovered.
            file.renameTo(File(file.absoluteFile.parentFile, "${file.name}.corrupt"))
            empty
        }
    }

    private fun writeAtomically(text: String) {
        val dir = file.absoluteFile.parentFile ?: throw IOException("Missing parent directory")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.name}")
        val temp = File(dir, "${file.name}.tmp")
        FileOutputStream(temp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        // rename(2) replaces the old file in one step on Android.
        if (!temp.renameTo(file)) {
            temp.delete()
            throw IOException("Cannot replace ${file.name}")
        }
    }

    private companion object {
        const val MAX_FILE_BYTES = 8L * 1024 * 1024
    }
}
