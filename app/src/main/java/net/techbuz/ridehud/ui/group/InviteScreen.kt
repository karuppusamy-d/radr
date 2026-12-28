package net.techbuz.ridehud.ui.group

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.ByteMatrix
import com.google.zxing.qrcode.encoder.Encoder
import net.techbuz.ridehud.R
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.saved.SavedPage
import kotlin.math.floor

@Composable
internal fun InviteScreen(link: String, ui: GroupUi, actions: GroupActions, contentPadding: PaddingValues) {
    var asksForNewLink by rememberSaveable { mutableStateOf(false) }
    HideFromRecents()
    SavedPage(stringResource(R.string.group_invite_title), actions.onBack, contentPadding) {
        ui.failure?.let { GroupNote(it.text(LocalContext.current), RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.common_ok), onAction = actions.onDismissFailure) }
        SectionHeading(stringResource(R.string.group_invite_scan))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrCode(link, Modifier.widthIn(max = 320.dp)) }
        Text(stringResource(R.string.group_invite_body), style = MaterialTheme.typography.bodyMedium)
        FitRow {
            SheetButton(stringResource(R.string.group_invite_send), RideHudIcons.Send, { actions.onSendLink(link) })
            SheetButton(stringResource(R.string.group_invite_copy), RideHudIcons.Copy, { actions.onCopyLink(link) }, primary = false)
        }
        if (ui.isBusy) {
            GroupProgress(stringResource(R.string.group_sending))
        } else {
            SheetButton(stringResource(R.string.group_invite_new), RideHudIcons.Refresh, { asksForNewLink = true }, Modifier.fillMaxWidth(), primary = false)
        }
        SheetButton(stringResource(R.string.group_open_ride), null, actions.onBack, Modifier.fillMaxWidth(), primary = false)
    }
    if (asksForNewLink) {
        Confirm(
            title = stringResource(R.string.group_invite_new_title),
            body = stringResource(R.string.group_invite_new_body),
            confirm = stringResource(R.string.group_invite_new),
            dismiss = stringResource(R.string.common_cancel),
            onDismiss = { asksForNewLink = false },
            onConfirm = actions.onNewLink,
        )
    }
}

// Black on white in every theme, because many cameras cannot read a light code on a dark ground.
@Composable
internal fun QrCode(text: String, modifier: Modifier = Modifier) {
    val modules = remember(text) { Encoder.encode(text, ErrorCorrectionLevel.M).matrix }
    val label = stringResource(R.string.group_invite_cd_qr)
    Canvas(
        modifier.fillMaxWidth().aspectRatio(1f).semantics {
            role = Role.Image
            contentDescription = label
        },
    ) { drawModules(modules) }
}

private const val QUIET_ZONE = 4

private fun DrawScope.drawModules(modules: ByteMatrix) {
    drawRect(Color.White)
    // Whole pixels, or thin light lines would run through the dark parts.
    val module = floor(size.minDimension / (modules.width + 2 * QUIET_ZONE)).coerceAtLeast(1f)
    val left = floor((size.width - module * modules.width) / 2)
    val top = floor((size.height - module * modules.height) / 2)
    for (y in 0 until modules.height) for (x in 0 until modules.width) {
        if (modules[x, y] == 1.toByte()) drawRect(Color.Black, Offset(left + x * module, top + y * module), Size(module, module))
    }
}

// The code holds the secret of the ride, so the picture of the app in the list of recent apps must not show it.
@Composable
private fun HideFromRecents() {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        activity.showInRecents(false)
        onDispose { activity.showInRecents(true) }
    }
}

private fun Activity.showInRecents(shows: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        setRecentsScreenshotEnabled(shows)
    } else if (shows) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
