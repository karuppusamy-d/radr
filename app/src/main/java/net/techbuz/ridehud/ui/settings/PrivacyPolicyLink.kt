package net.techbuz.ridehud.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import net.techbuz.ridehud.R
import net.techbuz.ridehud.ui.components.RideHudListItem

private const val ADDRESS = "ridehud.techbuz.net/privacy"

// Google Play wants the policy inside the app too. The address is in the row for phones without a browser.
@Composable
internal fun PrivacyPolicyLink() {
    val browser = LocalUriHandler.current
    RideHudListItem(
        title = stringResource(R.string.privacy_policy),
        subtitle = ADDRESS,
        onClick = { runCatching { browser.openUri("https://$ADDRESS") } },
    )
}
