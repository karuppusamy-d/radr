package net.techbuz.ridehud.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import net.techbuz.ridehud.R
import net.techbuz.ridehud.ui.components.RideHudListItem

// Google Play wants the policy inside the app too.
@Composable
internal fun PrivacyPolicyLink() = PageLink(stringResource(R.string.privacy_policy), "ridehud.techbuz.net/privacy")

@Composable
internal fun TermsOfUseLink() = PageLink(stringResource(R.string.group_terms_read), "ridehud.techbuz.net/terms")

// The address is in the row for phones without a browser.
@Composable
private fun PageLink(title: String, address: String) {
    val browser = LocalUriHandler.current
    RideHudListItem(title = title, subtitle = address, onClick = { runCatching { browser.openUri("https://$address") } })
}
