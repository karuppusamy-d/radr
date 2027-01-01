package net.techbuz.ridehud.data.entitlement

import net.techbuz.ridehud.BuildConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntitlementModelsTest {

    @Test
    fun freeTierBlocksAllProOnlyFeatures() {
        val state = EntitlementState(
            tier = RideHudTier.FREE,
            channel = DistributionChannel.FOSS,
            billingAvailable = false,
        )

        assertFalse(state.isPro)
        assertEquals(2, state.freeRegionQuota)
        assertEquals(15, state.freeMonthlyOnlineTrialQuota)
        for (feature in ProFeature.entries) {
            assertFalse("Expected FREE to disallow $feature", state.hasAccess(feature))
        }
    }

    @Test
    fun proSubscriptionUnlocksEveryProFeature() {
        val state = EntitlementState(
            tier = RideHudTier.PRO_SUBSCRIPTION,
            channel = DistributionChannel.PLAY,
            billingAvailable = true,
        )

        assertTrue(state.isPro)
        for (feature in ProFeature.entries) {
            assertTrue("Expected PRO_SUBSCRIPTION to allow $feature", state.hasAccess(feature))
        }
    }

    @Test
    fun proLifetimeUnlocksOfflineProFeaturesOnly() {
        val state = EntitlementState(
            tier = RideHudTier.PRO_LIFETIME,
            channel = DistributionChannel.PLAY,
            billingAvailable = true,
        )

        assertTrue(state.isPro)
        assertTrue(state.hasAccess(ProFeature.UNLIMITED_REGION_DOWNLOADS))
        assertTrue(state.hasAccess(ProFeature.MONTHLY_MAP_UPDATES))
        assertTrue(state.hasAccess(ProFeature.CURVY_SCENIC_ROUTING))
        assertTrue(state.hasAccess(ProFeature.CHASE_RADAR_3D))
        assertTrue(state.hasAccess(ProFeature.THEME_STUDIO))
        assertTrue(state.hasAccess(ProFeature.TRIP_TEMPLATES))

        assertFalse(state.hasAccess(ProFeature.ONLINE_STADIA_ROUTING))
        assertFalse(state.hasAccess(ProFeature.ONLINE_STADIA_SEARCH))
        assertFalse(state.hasAccess(ProFeature.CLOUD_SYNC))
        assertFalse(state.hasAccess(ProFeature.GROUP_RIDE_LEADING))
    }

    @Test
    fun buildConfigMatchesActiveDistributionFlavor() = runTest {
        val expectedChannel = when (BuildConfig.DISTRIBUTION_CHANNEL) {
            "foss" -> DistributionChannel.FOSS
            "play" -> DistributionChannel.PLAY
            else -> error("Unexpected distribution channel: ${BuildConfig.DISTRIBUTION_CHANNEL}")
        }
        assertEquals(expectedChannel == DistributionChannel.PLAY, BuildConfig.PLAY_BILLING_ENABLED)
        if (!BuildConfig.DEBUG) {
            assertEquals("", BuildConfig.STADIA_MAPS_API_KEY)
        }
    }
}
