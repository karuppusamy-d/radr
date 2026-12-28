package net.techbuz.ridehud.ui.explore

import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.download.MapDownloadPrompt
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.ui.RoutePlanState
import net.techbuz.ridehud.ui.SearchState
import net.techbuz.ridehud.ui.components.SyncTone
import net.techbuz.ridehud.ui.settings.AccountSummary
import net.techbuz.ridehud.ui.studio.WatchPresence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoutePromptTest {
    private val offer = MapDownloadPrompt.RouteOffer(BundledRegionCatalog.downloadableRegions.take(1))

    @Test
    fun anAnswerIsOnlyShownOnTheRouteItWasMadeFor() {
        val routeA = state("a", offer, madeFor = "a")
        assertEquals(offer, routeA.routePrompt)
        // Undo brings route A back while the answer is still about route B.
        assertNull(routeA.copy(mapPromptRouteId = "b").routePrompt)
        assertNull(routeA.copy(mapPromptRouteId = null).routePrompt)
        assertNull(routeA.copy(isNavigating = true).routePrompt)
        assertNull(state(null, offer, madeFor = null).routePrompt)
        assertNull(routeA.copy(mapPrompt = MapDownloadPrompt.Offer(offer.needed)).routePrompt)
    }

    private fun state(routeId: String?, prompt: MapDownloadPrompt, madeFor: String?) = ExploreUiState(
        settings = RideHudSettings(),
        spec = MapRenderSpec(ThemeStudioState().phoneActiveTokens, emptySet(), MapBaseStyle.OLED_STEALTH, camera3d = false),
        studio = ThemeStudioState(),
        watch = WatchPresence.NEVER,
        entitlement = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true),
        showProBadgeForStudio = false,
        regionFiles = null,
        mapPrompt = prompt,
        mapPromptRouteId = madeFor,
        plan = RoutePlanState(route = routeId?.let { NavigationRoute(it, it, RiderProfile.MOTORCYCLE, 1, emptyList(), emptyList()) }),
        isNavigating = false,
        rideRoute = null,
        tick = null,
        status = "",
        pins = emptyList(),
        account = AccountSummary(null, "", "", "", SyncTone.entries.first()),
        recoverable = null,
        isMotionLocked = false,
        search = SearchState(),
    )
}
