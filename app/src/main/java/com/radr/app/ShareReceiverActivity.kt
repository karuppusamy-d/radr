package com.radr.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.radr.app.data.share.SharedLocationParser
import com.radr.app.ui.waitingShare
import kotlinx.coroutines.flow.update

// Shows nothing: reads the shared place, then opens Radr in its own task instead of inside the chat app.
class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_VIEW) {
            finish()
            return
        }
        // Extras from another app can hold objects Android fails to unpack, and that must not end a ride.
        val raw = runCatching {
            if (intent.action == Intent.ACTION_SEND) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() else intent.dataString
        }.getOrNull()
        applicationContext.appContainer.incomingLocation.update { waitingShare(it, SharedLocationParser.parse(raw)) }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
