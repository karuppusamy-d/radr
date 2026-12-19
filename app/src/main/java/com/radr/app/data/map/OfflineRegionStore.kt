package com.radr.app.data.map

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

data class InstalledRegion(
    val fileName: String,
    val file: File,
    val sizeBytes: Long,
)

// Manages local .pmtiles region files under app-private filesDir/maps with atomic .part -> verify -> rename imports.
class OfflineRegionStore(
    private val mapsDir: File,
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "maps"))

    fun listRegions(): List<InstalledRegion> {
        if (!mapsDir.isDirectory) return emptyList()
        return mapsDir.listFiles { f -> f.isFile && f.name.endsWith(".pmtiles", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            ?.map { InstalledRegion(fileName = it.name, file = it, sizeBytes = it.length()) }
            ?: emptyList()
    }

    // Reconciles preferred region name from DataStore with files actually present on disk.
    fun resolveActiveRegion(preferredFileName: String?): InstalledRegion? {
        val installed = listRegions()
        if (installed.isEmpty()) return null
        if (preferredFileName != null) {
            installed.firstOrNull { it.fileName == preferredFileName }?.let { return it }
        }
        return installed.first()
    }

    fun deleteRegion(fileName: String): Boolean {
        val safeName = sanitizeFileName(fileName)
        val target = File(mapsDir, safeName)
        if (!target.exists()) return false
        return target.delete()
    }

    fun importFromUri(context: Context, uri: Uri): Result<InstalledRegion> = runCatching {
        val displayName = queryDisplayName(context, uri) ?: "region-${System.currentTimeMillis()}.pmtiles"
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open selected document")
        stream.use { input ->
            importFromStream(displayName, input).getOrThrow()
        }
    }

    fun importFromStream(rawFileName: String, input: InputStream): Result<InstalledRegion> = runCatching {
        if (!mapsDir.exists() && !mapsDir.mkdirs()) {
            throw IOException("Failed to create maps directory")
        }
        val finalName = sanitizeFileName(rawFileName)
        val partFile = File(mapsDir, "$finalName.part")
        val targetFile = File(mapsDir, finalName)

        try {
            FileOutputStream(partFile).use { out ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                }
                out.fd.sync()
            }

            if (!isValidPmtilesV3Header(partFile)) {
                throw IllegalArgumentException("Selected file is not a valid PMTiles v3 archive")
            }

            if (targetFile.exists() && !targetFile.delete()) {
                throw IOException("Failed to replace existing region $finalName")
            }
            if (!partFile.renameTo(targetFile)) {
                throw IOException("Failed to finalize imported region $finalName")
            }

            InstalledRegion(
                fileName = targetFile.name,
                file = targetFile,
                sizeBytes = targetFile.length(),
            )
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }

    fun isValidPmtilesV3Header(file: File): Boolean {
        if (!file.isFile || file.length() < PMTILES_MIN_HEADER_BYTES) return false
        val header = ByteArray(8)
        RandomAccessFile(file, "r").use { raf ->
            raf.readFully(header)
        }
        return header.contentEquals(PMTILES_V3_MAGIC)
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .ifEmpty { "region" }
        return if (base.endsWith(".pmtiles", ignoreCase = true)) base else "$base.pmtiles"
    }

    companion object {
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val PMTILES_MIN_HEADER_BYTES = 127L
        // PMTiles v3 spec magic bytes: 7-byte ASCII "PMTiles" followed by version byte 0x03.
        val PMTILES_V3_MAGIC: ByteArray = byteArrayOf(
            0x50, 0x4D, 0x54, 0x69, 0x6C, 0x65, 0x73, 0x03
        )
    }
}
