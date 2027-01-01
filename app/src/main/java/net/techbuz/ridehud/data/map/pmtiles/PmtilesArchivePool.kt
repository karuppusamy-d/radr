package net.techbuz.ridehud.data.map.pmtiles

import java.io.Closeable
import java.io.File
import java.io.IOException

data class ArchiveKey(val path: String, val length: Long, val lastModified: Long) {
    companion object {
        fun of(file: File) = ArchiveKey(file.absolutePath, file.length(), file.lastModified())
    }
}

class OpenArchive(val key: ArchiveKey, val file: File, val archive: PmtilesArchive)

// Keeps one open reader per region file and reopens it when the file is replaced in place.
class PmtilesArchivePool : Closeable {
    private val open = HashMap<String, OpenArchive>()

    fun open(file: File): OpenArchive? = synchronized(open) {
        if (!file.isFile) {
            open.remove(file.absolutePath)?.archive?.closeQuietly()
            return null
        }
        val key = ArchiveKey.of(file)
        open[key.path]?.let { current ->
            if (current.key == key) return current
            current.archive.closeQuietly()
            open.remove(key.path)
        }
        val archive = try {
            PmtilesArchive(file)
        } catch (e: IOException) {
            return null
        }
        OpenArchive(key, file, archive).also { open[key.path] = it }
    }

    // An open reader keeps a deleted file's space in use, so readers of removed regions must go.
    fun retainOnly(files: Collection<File>) {
        synchronized(open) {
            val keep = files.mapTo(HashSet()) { it.absolutePath }
            open.keys.filter { it !in keep }.forEach { open.remove(it)?.archive?.closeQuietly() }
        }
    }

    override fun close() {
        synchronized(open) {
            open.values.forEach { it.archive.closeQuietly() }
            open.clear()
        }
    }

    private fun PmtilesArchive.closeQuietly() {
        try {
            close()
        } catch (e: IOException) {
            // Closing a read-only file has nothing to recover.
        }
    }
}
