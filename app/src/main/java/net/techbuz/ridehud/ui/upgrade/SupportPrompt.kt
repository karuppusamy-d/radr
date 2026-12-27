package net.techbuz.ridehud.ui.upgrade

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.ui.components.DialogText
import net.techbuz.ridehud.ui.components.RideHudIcons

// One question for all free features that ask for support, at most once each time the app is opened. A rider who continued free here or in Theme Studio has answered it for good.
internal fun mayAskForSupport(access: EntitlementState, settings: RideHudSettings, settingsLoaded: Boolean, riding: Boolean, askedAlready: Boolean): Boolean =
    settingsLoaded && !riding && !askedAlready && access.channel == DistributionChannel.PLAY && !access.isPro &&
        !settings.supportPromptAnswered && !settings.studioHonorUnlocked

@Composable
fun SupportPromptDialog(onSeePro: () -> Unit, onContinueFree: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(RideHudIcons.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.studio_upgrade_title_support)) },
        text = { DialogText(stringResource(R.string.support_prompt_body)) },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onContinueFree, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.support_prompt_continue)) }
                OutlinedButton(onClick = onSeePro, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.support_prompt_see_pro)) }
            }
        },
    )
}
