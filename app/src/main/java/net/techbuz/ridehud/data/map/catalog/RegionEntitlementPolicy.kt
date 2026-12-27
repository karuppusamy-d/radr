package net.techbuz.ridehud.data.map.catalog

import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.ProFeature

enum class UpdateCadence(val wireValue: String) {
    QUARTERLY("quarterly"),
    MONTHLY("monthly"),
}

sealed interface RegionUpdateStatus {
    data object NotInstalled : RegionUpdateStatus

    data object UpToDate : RegionUpdateStatus

    data class UpdateAvailable(
        val installedBuildDate: String,
        val availableBuildDate: String,
        val cadence: UpdateCadence,
    ) : RegionUpdateStatus

    data class ProMonthlyUpdateLocked(
        val installedBuildDate: String,
        val availableBuildDate: String,
        val nextFreeEligibleDate: String,
    ) : RegionUpdateStatus
}

sealed interface RegionDownloadGate {
    data object Allowed : RegionDownloadGate

    data class QuotaReached(
        val usedSlots: Int,
        val freeRegionQuota: Int,
    ) : RegionDownloadGate

    data class UpdateLockedUntilQuarter(
        val installedBuildDate: String,
        val availableBuildDate: String,
        val nextFreeEligibleDate: String,
    ) : RegionDownloadGate
}

// Enforces Free (quota + quarterly updates) vs. Pro (unlimited downloads + monthly updates) rules.
object RegionEntitlementPolicy {
    const val QUARTERLY_UPDATE_MONTHS: Long = 3L

    fun updateCadence(entitlement: EntitlementState): UpdateCadence =
        if (entitlement.hasAccess(ProFeature.MONTHLY_MAP_UPDATES)) UpdateCadence.MONTHLY else UpdateCadence.QUARTERLY

    fun hasUnlimitedDownloads(entitlement: EntitlementState): Boolean =
        entitlement.hasAccess(ProFeature.UNLIMITED_REGION_DOWNLOADS)

    fun evaluateUpdate(
        installedBuildDate: String?,
        availableBuildDate: String,
        entitlement: EntitlementState,
    ): RegionUpdateStatus {
        if (installedBuildDate == null) return RegionUpdateStatus.NotInstalled
        val installedInstant = RegionDates.parseInstant(installedBuildDate) ?: return RegionUpdateStatus.UpToDate
        val availableInstant = RegionDates.parseInstant(availableBuildDate) ?: return RegionUpdateStatus.UpToDate
        if (!availableInstant.isAfter(installedInstant)) return RegionUpdateStatus.UpToDate

        if (entitlement.hasAccess(ProFeature.MONTHLY_MAP_UPDATES)) {
            return RegionUpdateStatus.UpdateAvailable(
                installedBuildDate = installedBuildDate,
                availableBuildDate = availableBuildDate,
                cadence = UpdateCadence.MONTHLY,
            )
        }

        val installedUtcDate = RegionDates.parseUtcDate(installedBuildDate) ?: return RegionUpdateStatus.UpToDate
        val availableUtcDate = RegionDates.parseUtcDate(availableBuildDate) ?: return RegionUpdateStatus.UpToDate
        val nextFreeDate = installedUtcDate.plusMonths(QUARTERLY_UPDATE_MONTHS)
        return if (!availableUtcDate.isBefore(nextFreeDate)) {
            RegionUpdateStatus.UpdateAvailable(
                installedBuildDate = installedBuildDate,
                availableBuildDate = availableBuildDate,
                cadence = UpdateCadence.QUARTERLY,
            )
        } else {
            RegionUpdateStatus.ProMonthlyUpdateLocked(
                installedBuildDate = installedBuildDate,
                availableBuildDate = availableBuildDate,
                nextFreeEligibleDate = nextFreeDate.toString(),
            )
        }
    }

    fun evaluateDownload(
        regionId: String,
        availableBuildDate: String,
        installedPackBuildDates: Map<String, String>,
        activeNewDownloadIds: Set<String>,
        entitlement: EntitlementState,
    ): RegionDownloadGate {
        val installedBuild = installedPackBuildDates[regionId]
        if (installedBuild != null) {
            return when (val update = evaluateUpdate(installedBuild, availableBuildDate, entitlement)) {
                is RegionUpdateStatus.ProMonthlyUpdateLocked -> RegionDownloadGate.UpdateLockedUntilQuarter(
                    installedBuildDate = update.installedBuildDate,
                    availableBuildDate = update.availableBuildDate,
                    nextFreeEligibleDate = update.nextFreeEligibleDate,
                )

                RegionUpdateStatus.NotInstalled,
                RegionUpdateStatus.UpToDate,
                is RegionUpdateStatus.UpdateAvailable,
                -> RegionDownloadGate.Allowed
            }
        }

        if (hasUnlimitedDownloads(entitlement)) {
            return RegionDownloadGate.Allowed
        }

        val usedSlots = (installedPackBuildDates.keys + activeNewDownloadIds - regionId).size
        return if (usedSlots >= entitlement.freeRegionQuota) {
            RegionDownloadGate.QuotaReached(
                usedSlots = usedSlots,
                freeRegionQuota = entitlement.freeRegionQuota,
            )
        } else {
            RegionDownloadGate.Allowed
        }
    }
}
