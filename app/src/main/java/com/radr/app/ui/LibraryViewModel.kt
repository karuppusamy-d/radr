package com.radr.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.radr.app.appContainer
import com.radr.app.data.account.AccountResult
import com.radr.app.data.account.AccountState
import com.radr.app.data.account.SignInMethod
import com.radr.app.data.account.SyncScope
import com.radr.app.data.gpx.GpxCodec
import com.radr.app.data.pins.SavedPin
import com.radr.app.data.ridelog.RideLogEntry
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.ui.components.SyncTone
import com.radr.app.ui.settings.AccountSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

// Saved pins, ride log, GPX and the local-first account; split from RadrAppViewModel to keep each screen's state small.
class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val container = application.appContainer

    val pins: StateFlow<List<SavedPin>> = container.savedPins.pins
    val rides: StateFlow<List<RideLogEntry>> = container.rideLog.entries
    val account: StateFlow<AccountState> = container.account.state.stateIn(viewModelScope, SharingStarted.Eagerly, AccountState())
    val accountSummary: StateFlow<AccountSummary> = account.map { it.toSummary() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AccountState().toSummary())

    private val _accountStatus = MutableStateFlow<String?>(null)
    val accountStatus: StateFlow<String?> = _accountStatus.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var pendingExportId: String? = null

    fun isSaved(point: GeoPoint?): Boolean = point != null && pins.value.any { it.point.isNear(point) }

    fun savePin(label: String, point: GeoPoint, source: String = SavedPin.SOURCE_MAP) = guarded("Could not save pin") {
        if (isSaved(point)) return@guarded
        val pin = container.savedPins.add(label, point, source)
        notify("Saved \"${pin.label}\"")
    }

    fun removePin(id: String) = guarded("Could not remove pin") { container.savedPins.remove(id) }

    fun removeRide(id: String) = guarded("Could not remove ride") { container.rideLog.remove(id) }

    fun importGpx(uri: Uri) = guarded("GPX import failed") {
        val document = withContext(Dispatchers.IO) {
            getApplication<Application>().contentResolver.openInputStream(uri)?.use { GpxCodec.parse(it) }
                ?: throw IOException("Unable to open the selected file")
        }
        val fallbackName = document.name?.takeIf { it.isNotBlank() } ?: "GPX"
        val points = document.waypoints.mapIndexed { i, wp -> (wp.name?.takeIf { it.isNotBlank() } ?: "$fallbackName ${i + 1}") to wp.point }
            .ifEmpty {
                // Track-only files become one pin at the track end so the rider can route to where it finishes.
                document.track.lastOrNull()?.let { listOf("$fallbackName (track end)" to it) }.orEmpty()
            }
        if (points.isEmpty()) {
            notify("No waypoints or track points found in that GPX file")
            return@guarded
        }
        val added = container.savedPins.addAll(points, SavedPin.SOURCE_GPX)
        notify("Imported $added pin${if (added == 1) "" else "s"} from $fallbackName")
    }

    fun prepareExport(rideId: String): String? {
        val entry = rides.value.firstOrNull { it.id == rideId } ?: return null
        pendingExportId = rideId
        return "radr-ride-${RadrFormat.rideDate(entry.startedAtEpochMs).replace(Regex("[^0-9A-Za-z]+"), "-")}.gpx"
    }

    fun exportPendingRide(uri: Uri) = guarded("GPX export failed") {
        val entry = rides.value.firstOrNull { it.id == pendingExportId } ?: return@guarded
        pendingExportId = null
        val xml = GpxCodec.exportRide(entry)
        withContext(Dispatchers.IO) {
            getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(xml.toByteArray(Charsets.UTF_8)) }
                ?: throw IOException("Unable to write the selected file")
        }
        notify("Exported ${entry.destinationLabel.ifBlank { "ride" }} as GPX")
    }

    fun signIn(method: SignInMethod, email: String? = null) = accountCall { container.account.signIn(method, email) }

    fun syncNow() = accountCall { container.account.syncNow() }

    fun signOut() = guarded("Sign out failed") {
        container.account.signOut()
        _accountStatus.value = null
    }

    fun setAutoSync(enabled: Boolean) = guarded("Could not update sync") { container.account.setAutoSync(enabled) }

    fun setScope(scope: SyncScope, enabled: Boolean) = guarded("Could not update sync") { container.account.setScopeEnabled(scope, enabled) }

    fun clearAccountStatus() {
        _accountStatus.value = null
    }

    private fun accountCall(block: suspend () -> AccountResult) {
        viewModelScope.launch {
            _busy.value = true
            val result = runCatching { block() }.getOrElse { AccountResult.Failed(it.message ?: "Unexpected error") }
            _busy.value = false
            _accountStatus.value = when (result) {
                AccountResult.Success -> null
                is AccountResult.NotConfigured -> result.message
                is AccountResult.Failed -> result.message
            }
        }
    }

    private fun guarded(failure: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: IOException) {
                notify("$failure: ${e.message ?: "I/O error"}")
            }
        }
    }

    private fun notify(message: String) {
        _messages.tryEmit(message)
    }

    companion object {
        private const val SAME_PIN_DEGREES = 0.00005

        fun AccountState.toSummary(): AccountSummary = AccountSummary(
            initials = if (isSignedIn) initials else null,
            title = if (isSignedIn) displayName ?: email ?: "Radr rider" else "Sign in to Radr Cloud",
            subtitle = if (isSignedIn) email.orEmpty() else "Optional: sync saved pins, custom themes & watch prefs",
            badge = syncBadge,
            tone = when {
                !isSignedIn -> SyncTone.GUEST
                syncBadge == "Synced" -> SyncTone.OK
                else -> SyncTone.QUEUED
            },
        )

        private fun GeoPoint.isNear(other: GeoPoint): Boolean =
            kotlin.math.abs(latitude - other.latitude) < SAME_PIN_DEGREES && kotlin.math.abs(longitude - other.longitude) < SAME_PIN_DEGREES
    }
}
