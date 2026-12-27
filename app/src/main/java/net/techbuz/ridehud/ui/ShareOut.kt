package net.techbuz.ridehud.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import net.techbuz.ridehud.data.share.OutgoingShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal const val SHARED_TRIPS_DIR = "shared_trips"

internal fun shareText(context: Context, share: OutgoingShare): Boolean = shareText(context, share.title, share.message)

internal fun shareText(context: Context, title: String, text: String): Boolean = send(
    context,
    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text),
    title,
)

internal suspend fun shareGpx(context: Context, trip: OutgoingShare.Trip): Boolean {
    val file = try {
        withContext(Dispatchers.IO) { writeTrip(File(context.cacheDir, SHARED_TRIPS_DIR), trip) }
    } catch (_: IOException) {
        return false
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.shared", file)
    val intent = Intent(Intent.ACTION_SEND)
        .setType("application/gpx+xml")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, trip.title)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser passes the read permission on through the clip data.
    intent.clipData = ClipData.newRawUri(trip.title, uri)
    return send(context, intent, trip.title)
}

// One file at a time: a trip can hold the rider's position, so an old one is not left behind.
internal fun writeTrip(folder: File, trip: OutgoingShare.Trip): File {
    folder.deleteRecursively()
    if (!folder.mkdirs()) throw IOException("Could not create ${folder.name}")
    val name = trip.title.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').take(60)
    return File(folder, "$name.gpx").apply { writeText(trip.gpx()) }
}

private fun send(context: Context, intent: Intent, title: String): Boolean = try {
    context.startActivity(Intent.createChooser(intent, title))
    true
} catch (_: ActivityNotFoundException) {
    false
}
