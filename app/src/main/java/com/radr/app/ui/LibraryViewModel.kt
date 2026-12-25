package com.radr.app.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.radr.app.BuildConfig
import com.radr.app.appContainer
import com.radr.app.data.account.AccountResult
import com.radr.app.data.account.AccountState
import com.radr.app.data.account.AuthActionLinkParser
import com.radr.app.data.account.AuthActionMode
import com.radr.app.data.account.FirebaseAuthRestClient
import com.radr.app.data.account.GoogleCredentialResult
import com.radr.app.data.account.GoogleSignInHelper
import com.radr.app.data.account.PendingEmailVerification
import com.radr.app.data.account.SignInMethod
import com.radr.app.data.account.SyncScope
import com.radr.app.data.gpx.GpxCodec
import com.radr.app.data.gpx.GpxDocument
import com.radr.app.data.gpx.placesToSave
import com.radr.app.data.gpx.title
import com.radr.app.data.gpx.trip
import com.radr.app.data.pins.PinRole
import com.radr.app.data.pins.SavedPin
import com.radr.app.data.pins.SavedPinsStore
import com.radr.app.data.pins.SavedPlaceList
import com.radr.app.data.ridelog.RideLogEntry
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.MAX_STOPS
import com.radr.app.ui.components.SyncTone
import com.radr.app.ui.settings.AccountSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class PasswordResetUiState(
    val active: Boolean = false,
    val email: String = "",
    val oobCode: String = "",
    val codeVerified: Boolean = false,
    val emailSent: Boolean = false,
    val resendCount: Int = 0,
)

// Uses the authoritative state email once sent/verified, otherwise preserves what the rider edited locally.
internal fun resolvePasswordResetResendEmail(state: PasswordResetUiState, editedEmail: String): String =
    if (state.codeVerified || state.emailSent) {
        state.email.ifBlank { editedEmail }
    } else {
        editedEmail
    }

// Saved places, custom lists, Home/Work pins, ride log, GPX, and Firebase/Guest account state.
class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val container = application.appContainer

    val pins: StateFlow<List<SavedPin>> = container.savedPins.pins
    val placeLists: StateFlow<List<SavedPlaceList>> = container.savedPins.lists
    val homePin: StateFlow<SavedPin?> = pins.map { list -> list.firstOrNull { it.role == PinRole.HOME } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val workPin: StateFlow<SavedPin?> = pins.map { list -> list.firstOrNull { it.role == PinRole.WORK } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val rides: StateFlow<List<RideLogEntry>> = container.rideLog.entries
    val account: StateFlow<AccountState> = container.account.state.stateIn(viewModelScope, SharingStarted.Eagerly, AccountState())
    val accountLoaded: StateFlow<Boolean> = container.account.state.map { true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val accountSummary: StateFlow<AccountSummary> = account.map { it.toSummary() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AccountState().toSummary())
    val pendingVerification: StateFlow<PendingEmailVerification?> = container.account.pendingVerification

    private val _passwordReset = MutableStateFlow(PasswordResetUiState())
    val passwordReset: StateFlow<PasswordResetUiState> = _passwordReset.asStateFlow()

    private val _accountStatus = MutableStateFlow<String?>(null)
    val accountStatus: StateFlow<String?> = _accountStatus.asStateFlow()

    private val _accountStatusIsInfo = MutableStateFlow(false)
    val accountStatusIsInfo: StateFlow<Boolean> = _accountStatusIsInfo.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    // Sticky state survives cold-start intent handling before RadrApp starts collecting.
    private val _openAccountPending = MutableStateFlow(false)
    val openAccountPending: StateFlow<Boolean> = _openAccountPending.asStateFlow()

    // Track in-flight and completed codes separately so failed deep links can be retried.
    private val inFlightAuthOobCodes = LinkedHashSet<String>()
    private val completedAuthOobCodes = LinkedHashSet<String>()
    private var pendingExportId: String? = null

    fun isSaved(point: GeoPoint?): Boolean = point != null && pins.value.any { it.point.isNear(point) }

    fun savePin(
        label: String,
        point: GeoPoint,
        source: String = SavedPin.SOURCE_MAP,
        listId: String = SavedPlaceList.FAVORITES_ID,
        role: PinRole = PinRole.NONE,
    ) = guarded("Could not save place") {
        if (role == PinRole.HOME || role == PinRole.WORK) {
            val pin = container.savedPins.setHomeOrWork(role, label, point, source)
            val roleName = if (role == PinRole.HOME) "Home" else "Work"
            notify("Pinned \"${pin.label}\" as $roleName")
            return@guarded
        }
        val existing = pins.value.firstOrNull { it.point.isNear(point) }
        if (existing != null) {
            container.savedPins.moveToList(existing.id, listId)
            val listName = placeLists.value.firstOrNull { it.id == listId }?.name ?: "Saved"
            notify("Moved \"${existing.label}\" to $listName")
            return@guarded
        }
        val pin = container.savedPins.add(label, point, source, listId, role)
        val listName = placeLists.value.firstOrNull { it.id == listId }?.name ?: "Saved"
        notify("Saved \"${pin.label}\" to $listName")
    }

    fun setPinRole(id: String, role: PinRole) = guarded("Could not update pinned place") {
        container.savedPins.setPinRole(id, role)
        val msg = when (role) {
            PinRole.HOME -> "Pinned as Home"
            PinRole.WORK -> "Pinned as Work"
            PinRole.NONE -> "Unpinned Home/Work"
        }
        notify(msg)
    }

    fun movePinToList(id: String, listId: String) = guarded("Could not move place") {
        container.savedPins.moveToList(id, listId)
        val listName = placeLists.value.firstOrNull { it.id == listId }?.name ?: "list"
        notify("Moved to $listName")
    }

    fun createList(name: String) = guarded("Could not create list") {
        val created = container.savedPins.createList(name)
        if (created != null) {
            notify("Created list \"${created.name}\"")
        } else {
            notify("Enter a valid list name")
        }
    }

    fun deleteList(listId: String) = guarded("Could not delete list") {
        container.savedPins.deleteList(listId)
        notify("List removed; places kept in Favorites")
    }

    fun removePin(id: String) = guarded("Could not remove place") { container.savedPins.remove(id) }

    fun removeRide(id: String) = guarded("Could not remove ride") { container.rideLog.remove(id) }

    fun importGpx(uri: Uri) = guarded("GPX import failed") { savePlaces(readGpx(uri)) }

    fun savePlacesFrom(document: GpxDocument) = guarded("GPX import failed") { savePlaces(document) }

    private suspend fun savePlaces(document: GpxDocument) {
        val places = document.placesToSave()
        if (places.isEmpty()) return notify("No waypoints or track points found in that GPX file")
        val added = container.savedPins.addAll(places.map { it.label.orEmpty() to it.point }, SavedPin.SOURCE_GPX)
        val full = if (container.savedPins.pins.value.size >= SavedPinsStore.MAX_PINS) ". Your saved places are full." else ""
        notify("Imported $added place${if (added == 1) "" else "s"} from ${document.title}$full")
    }

    private suspend fun readGpx(uri: Uri): GpxDocument = withContext(Dispatchers.IO) {
        getApplication<Application>().contentResolver.openInputStream(uri)?.use { GpxCodec.parse(it) }
            ?: throw IOException("Unable to open the selected file")
    }

    private val _incomingGpx = MutableStateFlow<GpxDocument?>(null)
    val incomingGpx: StateFlow<GpxDocument?> = _incomingGpx.asStateFlow()

    // Read at once, even for a moving rider, because the permission to read it may not last.
    private suspend fun openIncomingGpx(uri: Uri) {
        val document = try {
            readGpx(uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return notify("Could not open that file. ${e.message.orEmpty()}".trim())
        }
        if (document.trip(MAX_STOPS) == null) notify("That GPX file has no places in it.") else _incomingGpx.value = document
    }

    init {
        viewModelScope.launch {
            container.incomingGpx.filterNotNull().collect { uri ->
                container.incomingGpx.compareAndSet(uri, null)
                openIncomingGpx(uri)
            }
        }
    }

    fun consumeIncomingGpx() {
        _incomingGpx.value = null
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

    fun signInWithEmailPassword(email: String, password: String) =
        accountCall { container.account.signInWithEmailPassword(email, password) }

    fun signUpWithEmailPassword(email: String, password: String, displayName: String? = null) =
        accountCall { container.account.signUpWithEmailPassword(email, password, displayName) }

    fun signInWithGoogle(activityContext: Context) {
        viewModelScope.launch {
            if (BuildConfig.FIREBASE_WEB_API_KEY.isBlank()) {
                _accountStatus.value = FirebaseAuthRestClient.NOT_CONFIGURED_MESSAGE
                _accountStatusIsInfo.value = true
                return@launch
            }
            if (BuildConfig.FIREBASE_GOOGLE_WEB_CLIENT_ID.isBlank()) {
                _accountStatus.value = GoogleSignInHelper.NOT_CONFIGURED_MESSAGE
                _accountStatusIsInfo.value = true
                return@launch
            }
            _busy.value = true
            _accountStatus.value = null
            when (val cred = GoogleSignInHelper.requestGoogleIdToken(activityContext, BuildConfig.FIREBASE_GOOGLE_WEB_CLIENT_ID)) {
                is GoogleCredentialResult.Success -> {
                    val result = try {
                        container.account.signInWithGoogleIdToken(
                            idToken = cred.idToken,
                            rawNonce = cred.rawNonce,
                            fallbackEmail = cred.email,
                            fallbackDisplayName = cred.displayName,
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        AccountResult.Failed(e.message ?: "Unexpected error")
                    }
                    _busy.value = false
                    applyAccountResult(result)
                }
                GoogleCredentialResult.Cancelled -> {
                    _busy.value = false
                }
                is GoogleCredentialResult.NotConfigured -> {
                    _busy.value = false
                    _accountStatus.value = cred.message
                    _accountStatusIsInfo.value = true
                }
                is GoogleCredentialResult.Error -> {
                    _busy.value = false
                    _accountStatus.value = cred.message
                    _accountStatusIsInfo.value = false
                }
            }
        }
    }

    fun resendVerificationEmail() = accountCall { container.account.resendVerificationEmail() }

    fun checkEmailVerification() = accountCall { container.account.checkEmailVerification() }

    fun applyEmailVerificationCode(rawLinkOrCode: String) =
        accountCall { container.account.applyEmailVerificationCode(rawLinkOrCode) }

    fun cancelEmailVerification() {
        container.account.clearPendingVerification()
        clearAccountStatus()
    }

    fun openPasswordReset(prefillEmail: String = "") {
        clearAccountStatus()
        _passwordReset.value = PasswordResetUiState(active = true, email = prefillEmail.trim())
    }

    fun closePasswordReset() {
        _passwordReset.value = PasswordResetUiState()
        clearAccountStatus()
    }

    fun sendPasswordReset(email: String) {
        viewModelScope.launch {
            val trimmed = email.trim()
            _busy.value = true
            val result = try {
                container.account.sendPasswordReset(trimmed)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AccountResult.Failed(e.message ?: "Unexpected error")
            }
            _busy.value = false
            if (result is AccountResult.Info) {
                // Clear any prior verified or manually typed code so resending always starts fresh.
                _passwordReset.value = PasswordResetUiState(
                    active = true,
                    email = trimmed,
                    oobCode = "",
                    codeVerified = false,
                    emailSent = true,
                    resendCount = _passwordReset.value.resendCount + 1,
                )
            }
            applyAccountResult(result)
        }
    }

    fun verifyPasswordResetCode(rawLinkOrCode: String) {
        viewModelScope.launch {
            _busy.value = true
            val result = try {
                container.account.verifyPasswordResetCode(rawLinkOrCode)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AccountResult.Failed(e.message ?: "Unexpected error")
            }
            _busy.value = false
            if (result is AccountResult.PasswordResetReady) {
                _passwordReset.value = PasswordResetUiState(
                    active = true,
                    email = result.email.ifBlank { _passwordReset.value.email },
                    oobCode = result.oobCode,
                    codeVerified = true,
                    emailSent = true,
                )
                _accountStatus.value = null
                _accountStatusIsInfo.value = false
            } else {
                applyAccountResult(result)
            }
        }
    }

    fun confirmPasswordReset(rawLinkOrCode: String, newPassword: String) {
        viewModelScope.launch {
            _busy.value = true
            val result = try {
                container.account.confirmPasswordReset(rawLinkOrCode, newPassword)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AccountResult.Failed(e.message ?: "Unexpected error")
            }
            _busy.value = false
            if (result is AccountResult.Info) {
                _passwordReset.value = PasswordResetUiState()
            }
            applyAccountResult(result)
        }
    }

    fun consumeOpenAccountRequest() {
        _openAccountPending.value = false
    }

    // Handles deep links from Firebase verification and password reset emails inside Radr.
    fun handleAuthActionUri(rawUri: String?): Boolean {
        val parsed = AuthActionLinkParser.parseIncomingIntentUri(rawUri, BuildConfig.FIREBASE_AUTH_DOMAIN) ?: return false
        val code = parsed.oobCode
        if (code in inFlightAuthOobCodes || code in completedAuthOobCodes) return true
        inFlightAuthOobCodes += code
        _openAccountPending.value = true
        when (parsed.mode) {
            AuthActionMode.VERIFY_EMAIL -> {
                viewModelScope.launch {
                    _busy.value = true
                    val result = try {
                        container.account.applyEmailVerificationCode(code)
                    } catch (ce: CancellationException) {
                        inFlightAuthOobCodes.remove(code)
                        throw ce
                    } catch (e: Exception) {
                        AccountResult.Failed(e.message ?: "Unexpected error")
                    } finally {
                        inFlightAuthOobCodes.remove(code)
                    }
                    _busy.value = false
                    if (result is AccountResult.Success || result is AccountResult.Info) {
                        completedAuthOobCodes += code
                    }
                    applyAccountResult(result)
                }
            }
            AuthActionMode.RESET_PASSWORD -> {
                _passwordReset.value = PasswordResetUiState(
                    active = true,
                    oobCode = code,
                    emailSent = true,
                )
                viewModelScope.launch {
                    _busy.value = true
                    val result = try {
                        container.account.verifyPasswordResetCode(code)
                    } catch (ce: CancellationException) {
                        inFlightAuthOobCodes.remove(code)
                        throw ce
                    } catch (e: Exception) {
                        AccountResult.Failed(e.message ?: "Unexpected error")
                    } finally {
                        inFlightAuthOobCodes.remove(code)
                    }
                    _busy.value = false
                    if (result is AccountResult.PasswordResetReady) {
                        completedAuthOobCodes += code
                        _passwordReset.value = PasswordResetUiState(
                            active = true,
                            email = result.email.ifBlank { _passwordReset.value.email },
                            oobCode = result.oobCode,
                            codeVerified = true,
                            emailSent = true,
                            resendCount = _passwordReset.value.resendCount,
                        )
                        _accountStatus.value = null
                        _accountStatusIsInfo.value = false
                    } else {
                        applyAccountResult(result)
                    }
                }
            }
            null -> {
                inFlightAuthOobCodes.remove(code)
                return false
            }
        }
        return true
    }

    fun continueAsGuest() = guarded("Could not enter guest mode") {
        _passwordReset.value = PasswordResetUiState()
        container.account.continueAsGuest()
        clearAccountStatus()
    }

    fun syncNow() = accountCall { container.account.syncNow() }

    fun signOut() = guarded("Sign out failed") {
        _passwordReset.value = PasswordResetUiState()
        container.account.signOut()
        GoogleSignInHelper.clearCredentialState(getApplication())
        clearAccountStatus()
    }

    fun setAutoSync(enabled: Boolean) = guarded("Could not update sync") { container.account.setAutoSync(enabled) }

    fun setScope(scope: SyncScope, enabled: Boolean) = guarded("Could not update sync") { container.account.setScopeEnabled(scope, enabled) }

    fun clearAccountStatus() {
        _accountStatus.value = null
        _accountStatusIsInfo.value = false
    }

    private fun accountCall(block: suspend () -> AccountResult) {
        viewModelScope.launch {
            _busy.value = true
            val result = try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AccountResult.Failed(e.message ?: "Unexpected error")
            }
            _busy.value = false
            applyAccountResult(result)
        }
    }

    private fun applyAccountResult(result: AccountResult) {
        when (result) {
            AccountResult.Success -> {
                _accountStatus.value = null
                _accountStatusIsInfo.value = false
            }
            is AccountResult.Info -> {
                _accountStatus.value = result.message
                _accountStatusIsInfo.value = true
            }
            is AccountResult.VerificationRequired -> {
                _accountStatus.value = result.message
                _accountStatusIsInfo.value = result.emailSent
            }
            is AccountResult.PasswordResetReady -> {
                _accountStatus.value = null
                _accountStatusIsInfo.value = false
            }
            is AccountResult.NotConfigured -> {
                _accountStatus.value = result.message
                _accountStatusIsInfo.value = true
            }
            is AccountResult.Failed -> {
                _accountStatus.value = result.message
                _accountStatusIsInfo.value = false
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
            title = when {
                isSignedIn -> displayName ?: email ?: "Radr rider"
                isGuest -> "Guest Mode"
                else -> "Sign in to Radr"
            },
            subtitle = when {
                isSignedIn -> email.orEmpty()
                isGuest -> "Local-first offline riding. Sign in anytime for sync."
                else -> "Optional Firebase account for cloud sync & Pro receipts"
            },
            badge = syncBadge,
            tone = when {
                !isSignedIn -> SyncTone.GUEST
                syncBadge == "Synced" || syncBadge == "Signed In" -> SyncTone.OK
                else -> SyncTone.QUEUED
            },
        )

        private fun GeoPoint.isNear(other: GeoPoint): Boolean =
            kotlin.math.abs(latitude - other.latitude) < SAME_PIN_DEGREES && kotlin.math.abs(longitude - other.longitude) < SAME_PIN_DEGREES
    }
}
