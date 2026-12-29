package net.techbuz.ridehud.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import net.techbuz.ridehud.MainActivity
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.SidecarConstants
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

// Builds and posts the ongoing ride notification and the one left behind after arriving.
class RideNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val largeIcons = ConcurrentHashMap<NavIcon, Bitmap>()

    private fun localized(): Context = AppLocales.localizedContext(context)

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val localized = localized()
        // Android hides low-importance notifications from the lock screen, so rides use a normal one without sound.
        val ride = NotificationChannel(RIDE_CHANNEL_ID, localized.getString(R.string.notif_channel_ride), NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
        }
        val watchMap = NotificationChannel(WATCH_MAP_CHANNEL_ID, localized.getString(R.string.notif_channel_watch_map), NotificationManager.IMPORTANCE_LOW)
        manager?.createNotificationChannels(listOf(ride, watchMap))
    }

    // voiceMuted is null when this ride has no spoken directions to mute.
    fun ongoing(content: NavNotificationContent, voiceMuted: Boolean?, promote: Boolean): Notification {
        val localized = localized()
        val builder = base(content, if (content.isFreeRoam) WATCH_MAP_CHANNEL_ID else RIDE_CHANNEL_ID)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setRequestPromotedOngoing(promote)
            .setDeleteIntent(serviceIntent(3, NavigationService.ACTION_NOTIFICATION_DISMISSED))
            // The watch app shows the ride itself and filters this tag, so a wrist never gets it twice.
            .extend(NotificationCompat.WearableExtender().setBridgeTag(SidecarConstants.RIDE_NOTIFICATION_BRIDGE_TAG))
        if (content.isFreeRoam) {
            builder.addAction(0, localized.getString(R.string.notif_action_stop), serviceIntent(4, NavigationService.ACTION_STOP_FREE_ROAM))
        } else {
            builder.addAction(0, localized.getString(R.string.notif_action_end_ride), serviceIntent(1, NavigationService.ACTION_STOP))
        }
        if (content.groupLines != null) builder.addAction(0, localized.getString(R.string.group_leave), serviceIntent(5, NavigationService.ACTION_LEAVE_GROUP))
        content.chip?.let(builder::setShortCriticalText)
        if (content.icon != NavIcon.APP) builder.setLargeIcon(largeIcons.getOrPut(content.icon) { drawLargeIcon(content.icon) })
        if (content.groupLines != null) {
            // Without the bar of the trip, which would take the room of these lines in a Live Update.
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(content.groupLines.joinToString("\n")))
        } else {
            content.progressPercent?.let { builder.setStyle(NotificationCompat.ProgressStyle().setProgress(it)) }
        }
        if (voiceMuted != null) {
            val labelRes = if (voiceMuted) R.string.notif_action_unmute else R.string.notif_action_mute
            builder.addAction(0, localized.getString(labelRes), serviceIntent(2, NavigationService.ACTION_TOGGLE_VOICE))
        }
        return builder.build()
    }

    fun post(notification: Notification) = notify(ONGOING_ID, notification)

    fun postArrival(destinationLabel: String) {
        val hidden = NavNotificationContent(title = localized().getString(R.string.notif_arrived), icon = NavIcon.ARRIVE, stageKey = "arrived")
        val notification = base(hidden.copy(text = destinationLabel))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            // A place name such as "Home" stays off a locked phone that hides sensitive content.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(base(hidden).build())
            .extend(NotificationCompat.WearableExtender().setBridgeTag(SidecarConstants.RIDE_NOTIFICATION_BRIDGE_TAG))
            .build()
        notify(ARRIVAL_ID, notification)
    }

    fun cancelArrival() {
        manager?.cancel(ARRIVAL_ID)
    }

    private fun base(content: NavNotificationContent, channelId: String = RIDE_CHANNEL_ID): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channelId)
            .setSmallIcon(content.icon.drawable)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setSubText(content.subText)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            // Phones before Android 8 have no channels; without a sound this stays silent.
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )

    private fun notify(id: Int, notification: Notification) {
        try {
            manager?.notify(id, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS may be denied on API 33+; the ride keeps running without it.
        }
    }

    private fun serviceIntent(requestCode: Int, action: String): PendingIntent = PendingIntent.getService(
        context,
        requestCode,
        Intent(context, NavigationService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // The arrows are white, so they need their own dark disc to show on a light notification shade.
    private fun drawLargeIcon(icon: NavIcon): Bitmap {
        val size = (LARGE_ICON_DP * context.resources.displayMetrics.density).roundToInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK })
        ContextCompat.getDrawable(context, icon.drawable)?.run {
            val inset = size / 5
            setBounds(inset, inset, size - inset, size - inset)
            draw(canvas)
        }
        return bitmap
    }

    companion object {
        const val ONGOING_ID = 1001
        private const val ARRIVAL_ID = 1002
        private const val RIDE_CHANNEL_ID = "ridehud_ride"
        private const val WATCH_MAP_CHANNEL_ID = "ridehud_navigation"
        private const val LARGE_ICON_DP = 64
    }
}
