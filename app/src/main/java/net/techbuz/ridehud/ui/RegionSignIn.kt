package net.techbuz.ridehud.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

// The regions a guest asked for. Their downloads start once the guest is signed in.
internal class RegionSignIn(pending: MutableState<List<String>>, route: MutableState<String?>, asking: MutableState<Boolean>) {
    var regionIds by pending

    // The planned route they were chosen for, if any.
    var routeId by route
    var isAsking by asking

    fun ask(ids: List<String>, forRoute: String?) {
        regionIds = ids
        routeId = forRoute
        isAsking = true
    }
}

@Composable
internal fun rememberRegionSignIn(signedIn: Boolean, onSignInScreen: Boolean, onSignedIn: (regionIds: List<String>, routeId: String?) -> Unit): RegionSignIn {
    val pending = rememberSaveable { mutableStateOf(emptyList<String>()) }
    val route = rememberSaveable { mutableStateOf<String?>(null) }
    val asking = rememberSaveable { mutableStateOf(false) }
    val state = remember { RegionSignIn(pending, route, asking) }
    val start by rememberUpdatedState(onSignedIn)
    LaunchedEffect(signedIn, state.regionIds) {
        val ids = state.regionIds
        if (signedIn && ids.isNotEmpty()) {
            state.regionIds = emptyList()
            state.isAsking = false
            start(ids, state.routeId)
        }
    }
    // Leaving the sign-in screen drops the request, so a later sign-in never starts a forgotten download.
    LaunchedEffect(onSignInScreen, state.isAsking) {
        if (!state.isAsking && !onSignInScreen) state.regionIds = emptyList()
    }
    return state
}
