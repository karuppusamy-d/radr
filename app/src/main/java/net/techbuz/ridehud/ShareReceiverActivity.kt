package net.techbuz.ridehud

import android.app.Activity
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedLocationParser
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.waitingShare
import kotlinx.coroutines.flow.update

// Shows nothing: takes the shared place or GPX file, then opens RideHud in its own task instead of inside the chat app.
class ShareReceiverActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocales.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_VIEW) {
            finish()
            return
        }
        val gpx = runCatching { gpxFile(intent) }.getOrNull()
        if (gpx != null) {
            openRideHud(gpx)
            finish()
            return
        }
        // Extras from another app can hold objects Android fails to unpack, and that must not end a ride.
        val raw = runCatching {
            if (intent.action == Intent.ACTION_SEND) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() else intent.dataString
        }.getOrNull()
        applicationContext.appContainer.incomingLocation.update { waitingShare(it, SharedLocationParser.parse(raw)) }
        openRideHud()
        finish()
    }

    // A message sent along with a file is the place; the file is only read when there is no message, or when its type says it is a map file.
    private fun gpxFile(intent: Intent): Uri? {
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            else -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.takeIf { intent.type != "text/plain" || intent.getCharSequenceExtra(Intent.EXTRA_TEXT).isNullOrBlank() }
        }
        return uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT && isFromAnotherApp(it.authority, packageName) }
    }

    private fun openRideHud(gpx: Uri? = null) {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (gpx == null) return startActivity(open)
        try {
            // This window closes at once, so the main one has to hold the permission to read the file.
            startActivity(Intent(open).apply { clipData = ClipData.newRawUri(null, gpx) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            applicationContext.appContainer.incomingGpx.value = gpx
        } catch (_: SecurityException) {
            // The sender named a file without letting RideHud read it.
            applicationContext.appContainer.incomingLocation.update { waitingShare(it, SharedLocation.Unreadable) }
            startActivity(open)
        }
    }
}

// Another app must not make RideHud read its own files. Android ignores a user id before the @, as in 0@net.techbuz.ridehud.
internal fun isFromAnotherApp(authority: String?, packageName: String): Boolean =
    authority != null && !authority.substringAfterLast('@').startsWith(packageName, ignoreCase = true)
