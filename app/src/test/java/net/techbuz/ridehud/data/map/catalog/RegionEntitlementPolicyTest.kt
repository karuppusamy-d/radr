package net.techbuz.ridehud.data.map.catalog

import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionEntitlementPolicyTest {

    private val freeState = EntitlementState(
        tier = RideHudTier.FREE,
        channel = DistributionChannel.FOSS,
        billingAvailable = false,
        freeRegionQuota = 2,
    )

    private val proSubState = EntitlementState(
        tier = RideHudTier.PRO_SUBSCRIPTION,
        channel = DistributionChannel.PLAY,
        billingAvailable = true,
    )

    private val proLifetimeState = EntitlementState(
        tier = RideHudTier.PRO_LIFETIME,
        channel = DistributionChannel.PLAY,
        billingAvailable = true,
    )

    @Test
    fun freeTierEnforcesTwoRegionQuotaIncludingActiveDownloads() {
        val installedOne = mapOf("in-tamil-nadu" to "2026-01-01T00:00:00Z")
        assertEquals(
            RegionDownloadGate.Allowed,
            RegionEntitlementPolicy.evaluateDownload(
                regionId = "in-karnataka",
                availableBuildDate = "2026-01-01T00:00:00Z",
                installedPackBuildDates = installedOne,
                activeNewDownloadIds = emptySet(),
                entitlement = freeState,
            ),
        )

        val installedTwo = mapOf(
            "in-tamil-nadu" to "2026-01-01T00:00:00Z",
            "in-karnataka" to "2026-01-01T00:00:00Z",
        )
        val thirdGate = RegionEntitlementPolicy.evaluateDownload(
            regionId = "in-kerala",
            availableBuildDate = "2026-01-01T00:00:00Z",
            installedPackBuildDates = installedTwo,
            activeNewDownloadIds = emptySet(),
            entitlement = freeState,
        )
        assertEquals(RegionDownloadGate.QuotaReached(usedSlots = 2, freeRegionQuota = 2), thirdGate)

        // One installed plus one active download also fills the 2-region Free quota.
        val concurrentThird = RegionEntitlementPolicy.evaluateDownload(
            regionId = "in-kerala",
            availableBuildDate = "2026-01-01T00:00:00Z",
            installedPackBuildDates = installedOne,
            activeNewDownloadIds = setOf("in-karnataka"),
            entitlement = freeState,
        )
        assertEquals(RegionDownloadGate.QuotaReached(usedSlots = 2, freeRegionQuota = 2), concurrentThird)
    }

    @Test
    fun proSubscriptionAndLifetimeUnlockUnlimitedRegions() {
        val installedThree = mapOf(
            "in-tamil-nadu" to "2026-01-01T00:00:00Z",
            "in-karnataka" to "2026-01-01T00:00:00Z",
            "in-kerala" to "2026-01-01T00:00:00Z",
        )
        assertEquals(
            RegionDownloadGate.Allowed,
            RegionEntitlementPolicy.evaluateDownload(
                regionId = "in-andhra-pradesh",
                availableBuildDate = "2026-02-01T00:00:00Z",
                installedPackBuildDates = installedThree,
                activeNewDownloadIds = emptySet(),
                entitlement = proSubState,
            ),
        )
        assertEquals(
            RegionDownloadGate.Allowed,
            RegionEntitlementPolicy.evaluateDownload(
                regionId = "in-andhra-pradesh",
                availableBuildDate = "2026-02-01T00:00:00Z",
                installedPackBuildDates = installedThree,
                activeNewDownloadIds = emptySet(),
                entitlement = proLifetimeState,
            ),
        )
    }

    @Test
    fun freeEnforcesQuarterlyUpdatesWhileProUnlocksMonthlyUpdatesAcrossIsoTimestampsAndPlainDates() {
        // 1 month newer (ISO-8601 UTC timestamps): locked for Free until 3 months after install, unlocked for Pro.
        val monthlyFree = RegionEntitlementPolicy.evaluateUpdate(
            installedBuildDate = "2026-01-15T01:02:03Z",
            availableBuildDate = "2026-02-15T01:02:03Z",
            entitlement = freeState,
        )
        assertEquals(
            RegionUpdateStatus.ProMonthlyUpdateLocked(
                installedBuildDate = "2026-01-15T01:02:03Z",
                availableBuildDate = "2026-02-15T01:02:03Z",
                nextFreeEligibleDate = "2026-04-15",
            ),
            monthlyFree,
        )

        val monthlyPro = RegionEntitlementPolicy.evaluateUpdate(
            installedBuildDate = "2026-01-15T01:02:03Z",
            availableBuildDate = "2026-02-15T01:02:03Z",
            entitlement = proSubState,
        )
        assertEquals(
            RegionUpdateStatus.UpdateAvailable(
                installedBuildDate = "2026-01-15T01:02:03Z",
                availableBuildDate = "2026-02-15T01:02:03Z",
                cadence = UpdateCadence.MONTHLY,
            ),
            monthlyPro,
        )

        val monthlyLifetime = RegionEntitlementPolicy.evaluateUpdate("2026-01-15", "2026-02-15", proLifetimeState)
        assertTrue(monthlyLifetime is RegionUpdateStatus.UpdateAvailable && monthlyLifetime.cadence == UpdateCadence.MONTHLY)

        // Same UTC day with a later rebuild timestamp counts as newer for Pro and quarterly-locked for Free.
        val sameDayRebuildPro = RegionEntitlementPolicy.evaluateUpdate(
            installedBuildDate = "2026-01-15T01:00:00Z",
            availableBuildDate = "2026-01-15T18:00:00Z",
            entitlement = proSubState,
        )
        assertTrue(sameDayRebuildPro is RegionUpdateStatus.UpdateAvailable)

        // Exactly 3 months newer: Free quarterly update unlocks even when quota is already full (2/2).
        val quarterlyFree = RegionEntitlementPolicy.evaluateUpdate(
            installedBuildDate = "2026-01-15T10:30:00Z",
            availableBuildDate = "2026-04-15T00:00:00Z",
            entitlement = freeState,
        )
        assertEquals(
            RegionUpdateStatus.UpdateAvailable(
                installedBuildDate = "2026-01-15T10:30:00Z",
                availableBuildDate = "2026-04-15T00:00:00Z",
                cadence = UpdateCadence.QUARTERLY,
            ),
            quarterlyFree,
        )

        val installedTwo = mapOf("in-tamil-nadu" to "2026-01-15T01:02:03Z", "in-karnataka" to "2026-01-15T01:02:03Z")
        assertEquals(
            RegionDownloadGate.Allowed,
            RegionEntitlementPolicy.evaluateDownload(
                regionId = "in-tamil-nadu",
                availableBuildDate = "2026-04-15T00:00:00Z",
                installedPackBuildDates = installedTwo,
                activeNewDownloadIds = emptySet(),
                entitlement = freeState,
            ),
        )

        val blockedMonthlyDownload = RegionEntitlementPolicy.evaluateDownload(
            regionId = "in-tamil-nadu",
            availableBuildDate = "2026-02-15T01:02:03Z",
            installedPackBuildDates = installedTwo,
            activeNewDownloadIds = emptySet(),
            entitlement = freeState,
        )
        assertEquals(
            RegionDownloadGate.UpdateLockedUntilQuarter(
                installedBuildDate = "2026-01-15T01:02:03Z",
                availableBuildDate = "2026-02-15T01:02:03Z",
                nextFreeEligibleDate = "2026-04-15",
            ),
            blockedMonthlyDownload,
        )
    }

    @Test
    fun identicalOrOlderBuildDateReportsUpToDate() {
        assertEquals(RegionUpdateStatus.UpToDate, RegionEntitlementPolicy.evaluateUpdate("2026-04-15T00:00:00Z", "2026-04-15", freeState))
        assertEquals(RegionUpdateStatus.UpToDate, RegionEntitlementPolicy.evaluateUpdate("2026-04-15T12:00:00Z", "2026-03-01T00:00:00Z", proSubState))
        assertEquals(RegionUpdateStatus.NotInstalled, RegionEntitlementPolicy.evaluateUpdate(null, "2026-04-15T00:00:00Z", freeState))
    }
}
