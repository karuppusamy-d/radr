package net.techbuz.ridehud

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import net.techbuz.ridehud.i18n.AppLocales

// Shows nothing: keeps the invite link in memory and opens RideHud without it, so that Android does not store the secret with the main window.
class GroupInviteActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocales.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString
        if (link != null && BuildConfig.GROUP_RIDES_ENABLED) {
            applicationContext.appContainer.incomingInvite.value = link
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
        finish()
    }
}
