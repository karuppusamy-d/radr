package net.techbuz.ridehud.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

data class PhonePermissionState(
    val fineLocationGranted: Boolean = true,
    val coarseLocationGranted: Boolean = true,
    val notificationsGranted: Boolean = true,
    val ignoringBatteryOptimizations: Boolean = true,
)

enum class PermissionAction {
    NONE,
    REQUEST_SYSTEM,
    OPEN_SETTINGS,
}

fun requiredStartupPermissions(
    sdkInt: Int,
    state: PhonePermissionState,
    locationPrompted: Boolean,
    notificationPrompted: Boolean,
): List<String> = buildList {
    if (!state.fineLocationGranted && !locationPrompted) {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU && !state.notificationsGranted && !notificationPrompted) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

// Keeps requesting POST_NOTIFICATIONS on ride start even when fine location was already granted earlier.
fun rideStartPermissions(
    sdkInt: Int,
    state: PhonePermissionState,
    notificationPromptedThisSession: Boolean,
): List<String> = buildList {
    if (!state.fineLocationGranted) {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU && !state.notificationsGranted && !notificationPromptedThisSession) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

// Startup denials must not consume the separate ride-start prompt allowance.
fun shouldMarkRideNotificationPrompted(
    sdkInt: Int,
    fromRideStart: Boolean,
    requestedPermissions: List<String>,
): Boolean = fromRideStart && sdkInt >= Build.VERSION_CODES.TIRAMISU && Manifest.permission.POST_NOTIFICATIONS in requestedPermissions

fun resolvePermissionAction(
    granted: Boolean,
    alreadyPrompted: Boolean,
    shouldShowRationale: Boolean,
): PermissionAction = when {
    granted -> PermissionAction.NONE
    alreadyPrompted && !shouldShowRationale -> PermissionAction.OPEN_SETTINGS
    else -> PermissionAction.REQUEST_SYSTEM
}

fun readPhonePermissionState(context: Context): PhonePermissionState {
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val ignoringBattery = context.getSystemService(PowerManager::class.java)
        ?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    return PhonePermissionState(
        fineLocationGranted = fine,
        coarseLocationGranted = coarse,
        notificationsGranted = notifications,
        ignoringBatteryOptimizations = ignoringBattery,
    )
}

fun findActivity(context: Context): Activity? {
    var current: Context? = context
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

fun openAppDetailsSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: RuntimeException) {
    }
}

fun openBatteryOptimizationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: RuntimeException) {
        openAppDetailsSettings(context)
    }
}
