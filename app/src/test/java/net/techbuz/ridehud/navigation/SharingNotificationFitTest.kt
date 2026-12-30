package net.techbuz.ridehud.navigation

import android.app.Application
import android.app.Notification
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.data.group.RideSharing
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

// Without native graphics every letter is one pixel wide and everything fits.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
class SharingNotificationFitTest {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val tick = NavTickPayload(
        sessionId = "s",
        routeRevision = 1,
        sequenceNumber = 1,
        timestampMs = 1,
        state = SessionState.NAVIGATING,
        maneuverId = "m",
        maneuverType = ManeuverType.TURN_RIGHT,
        distanceToManeuverMeters = 280,
        roadName = "Anna Salai",
        remainingDistanceMeters = 120_000,
    )

    private fun View.texts(): List<TextView> = when {
        visibility != View.VISIBLE -> emptyList()
        this is TextView -> listOf(this)
        this is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).texts() }
        else -> emptyList()
    }

    private fun Context.opened(content: NavNotificationContent, maxHeightDp: Int): List<TextView> {
        val notification = RideNotifications(this).ongoing(content, voiceMuted = false, promote = false)
        val shade = FrameLayout(this)
        shade.addView(Notification.Builder.recoverBuilder(this, notification).createBigContentView().apply(this, shade))
        val density = resources.displayMetrics.density
        shade.measure(
            View.MeasureSpec.makeMeasureSpec((WIDTH_DP * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((maxHeightDp * density).toInt(), View.MeasureSpec.AT_MOST),
        )
        shade.layout(0, 0, shade.measuredWidth, shade.measuredHeight)
        return shade.texts()
    }

    private fun TextView.shows(sentence: String): Boolean {
        val end = text.indexOf(sentence) + sentence.length
        return width > 0 && layout.getLineBottom(layout.getLineForOffset(end)) <= height && (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 }
    }

    @Test
    fun `the opened notification says in every language in full that the group sees the rider, and what End ride does`() {
        val cut = mutableListOf<String>()
        for (tag in listOf("en", "de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
            for (sharing in listOf(RideSharing(1, 19, true, true), RideSharing(1, 0, true, false), RideSharing(null, 19, false, false))) {
                val content = NavNotificationFormatter.withSharing(context, NavNotificationFormatter.ride(context, tick, 200_000, "Home", null), sharing, hasArrived = false)
                val sentences = listOf(LIVE_UPDATE_DP to content.subText.orEmpty(), OPENED_DP to context.getString(R.string.group_end_ride_leaves))
                for ((height, sentence) in sentences) {
                    val body = context.opened(content, height).single { it.text.toString() == content.groupLines.orEmpty().joinToString("\n") }
                    if (!body.shows(sentence)) cut += "$tag: $sentence"
                }
            }
        }
        assertEquals(emptyList<String>(), cut)
    }

    private companion object {
        // A phone of 360 dp less the margins of the shade.
        const val WIDTH_DP = 344

        // notification_max_height_for_promoted_ongoing of Android 16, and the least notification_max_height since Android 8.
        const val LIVE_UPDATE_DP = 218
        const val OPENED_DP = 284
    }
}
