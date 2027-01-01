package net.techbuz.ridehud.ui

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPermissionsTest {

    @Test
    fun startupPermissionsIncludeLocationAndNotificationsWhenMissingAndUnprompted() {
        val missing = PhonePermissionState(
            fineLocationGranted = false,
            coarseLocationGranted = false,
            notificationsGranted = false,
        )
        assertEquals(
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            ),
            requiredStartupPermissions(sdkInt = 33, state = missing, locationPrompted = false, notificationPrompted = false),
        )
        assertEquals(
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
            requiredStartupPermissions(sdkInt = 32, state = missing, locationPrompted = false, notificationPrompted = false),
        )
        assertEquals(
            listOf(Manifest.permission.POST_NOTIFICATIONS),
            requiredStartupPermissions(
                sdkInt = 33,
                state = missing.copy(fineLocationGranted = true),
                locationPrompted = false,
                notificationPrompted = false,
            ),
        )
        assertTrue(
            requiredStartupPermissions(sdkInt = 33, state = missing, locationPrompted = true, notificationPrompted = true).isEmpty(),
        )
    }

    @Test
    fun rideStartPermissionsStillRequestNotificationsWhenFineLocationIsGranted() {
        val locationOnly = PhonePermissionState(
            fineLocationGranted = true,
            coarseLocationGranted = true,
            notificationsGranted = false,
        )
        assertEquals(
            listOf(Manifest.permission.POST_NOTIFICATIONS),
            rideStartPermissions(sdkInt = 33, state = locationOnly, notificationPromptedThisSession = false),
        )
        assertTrue(
            rideStartPermissions(sdkInt = 33, state = locationOnly, notificationPromptedThisSession = true).isEmpty(),
        )
        assertTrue(
            rideStartPermissions(sdkInt = 32, state = locationOnly, notificationPromptedThisSession = false).isEmpty(),
        )

        val none = PhonePermissionState(
            fineLocationGranted = false,
            coarseLocationGranted = false,
            notificationsGranted = false,
        )
        val rideMissing = rideStartPermissions(sdkInt = 33, state = none, notificationPromptedThisSession = false)
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in rideMissing)
        assertTrue(Manifest.permission.ACCESS_COARSE_LOCATION in rideMissing)
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in rideMissing)
        assertFalse(Manifest.permission.POST_NOTIFICATIONS in rideStartPermissions(sdkInt = 33, state = none, notificationPromptedThisSession = true))
    }

    @Test
    fun resolvePermissionActionSeparatesGrantedPromptAndSettingsFallback() {
        assertEquals(PermissionAction.NONE, resolvePermissionAction(granted = true, alreadyPrompted = true, shouldShowRationale = false))
        assertEquals(PermissionAction.REQUEST_SYSTEM, resolvePermissionAction(granted = false, alreadyPrompted = false, shouldShowRationale = false))
        assertEquals(PermissionAction.REQUEST_SYSTEM, resolvePermissionAction(granted = false, alreadyPrompted = true, shouldShowRationale = true))
        assertEquals(PermissionAction.OPEN_SETTINGS, resolvePermissionAction(granted = false, alreadyPrompted = true, shouldShowRationale = false))
    }

    @Test
    fun startupNotificationRequestDoesNotConsumeRideStartAllowance() {
        assertFalse(shouldMarkRideNotificationPrompted(sdkInt = 33, fromRideStart = false, requestedPermissions = listOf(Manifest.permission.POST_NOTIFICATIONS)))
        assertFalse(shouldMarkRideNotificationPrompted(sdkInt = 32, fromRideStart = true, requestedPermissions = listOf(Manifest.permission.POST_NOTIFICATIONS)))
        assertFalse(shouldMarkRideNotificationPrompted(sdkInt = 33, fromRideStart = true, requestedPermissions = listOf(Manifest.permission.ACCESS_FINE_LOCATION)))
        assertTrue(shouldMarkRideNotificationPrompted(sdkInt = 33, fromRideStart = true, requestedPermissions = listOf(Manifest.permission.POST_NOTIFICATIONS)))
    }

    @Test
    fun approximateOnlyLocationStillRequestsPreciseLocationAndRoutesPermanentDenialToSettings() {
        val coarseOnly = PhonePermissionState(
            fineLocationGranted = false,
            coarseLocationGranted = true,
            notificationsGranted = true,
        )
        assertEquals(
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
            requiredStartupPermissions(sdkInt = 33, state = coarseOnly, locationPrompted = false, notificationPrompted = true),
        )
        assertEquals(
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
            rideStartPermissions(sdkInt = 33, state = coarseOnly, notificationPromptedThisSession = false),
        )
        assertEquals(
            PermissionAction.OPEN_SETTINGS,
            resolvePermissionAction(granted = false, alreadyPrompted = true, shouldShowRationale = false),
        )
    }
}
