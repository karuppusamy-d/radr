package net.techbuz.ridehud.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import net.techbuz.ridehud.BuildConfig
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.trips.TemplateResult
import net.techbuz.ridehud.data.trips.TripTemplate
import net.techbuz.ridehud.data.trips.TripTemplates
import net.techbuz.ridehud.R
import net.techbuz.ridehud.appContainer
import net.techbuz.ridehud.data.account.AccountResult
import net.techbuz.ridehud.data.account.AccountState
import net.techbuz.ridehud.data.account.AccountSyncBadge
import net.techbuz.ridehud.data.account.AuthActionLinkParser
import net.techbuz.ridehud.data.account.AuthActionMode
import net.techbuz.ridehud.data.account.GoogleCredentialResult
import net.techbuz.ridehud.data.account.GoogleSignInHelper
import net.techbuz.ridehud.data.account.PendingEmailVerification
import net.techbuz.ridehud.data.account.SignInMethod
import net.techbuz.ridehud.data.account.SyncScope
import net.techbuz.ridehud.data.gpx.GpxCodec
import net.techbuz.ridehud.data.gpx.GpxDocument
import net.techbuz.ridehud.data.gpx.placesToSave
import net.techbuz.ridehud.data.gpx.title
import net.techbuz.ridehud.data.gpx.trip
import net.techbuz.ridehud.data.packing.PackingListStore
import net.techbuz.ridehud.data.packing.PackingLists
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.data.pins.SavedPin
import net.techbuz.ridehud.data.pins.SavedPinsStore
import net.techbuz.ridehud.data.pins.SavedPlaceList
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.components.SyncTone
import net.techbuz.ridehud.ui.settings.AccountSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    private fun localized(): Context = AppLocales.localizedContext(getApplication())

    val pins: StateFlow<List<SavedPin>> = container.savedPins.pins
    val placeLists: StateFlow<List<SavedPlaceList>> = container.savedPins.lists
    val homePin: StateFlow<SavedPin?> = pins.map { list -> list.firstOrNull { it.role == PinRole.HOME } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val workPin: StateFlow<SavedPin?> = pins.map { list -> list.firstOrNull { it.role == PinRole.WORK } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val rides: StateFlow<List<RideLogEntry>> = container.rideLog.entries
    val ridesDroppedThrough: StateFlow<Long?> = container.rideLog.droppedThroughEpochMs
    val packingLists: StateFlow<PackingLists> = container.packingLists.lists
    val templates: StateFlow<TripTemplates> = container.tripTemplates.templates
    val account: StateFlow<AccountState> = container.account.state.stateIn(viewModelScope, SharingStarted.Eagerly, AccountState())
    val accountLoaded: StateFlow<Boolean> = container.account.state.map { true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val accountSummary: StateFlow<AccountSummary> = combine(account, AppLocales.overrideTag) { state, _ -> state.toSummary(localized()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AccountState().toSummary(localized()))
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

    // Sticky state survives cold-start intent handling before RideHudApp starts collecting.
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
    ) = guarded(R.string.lib_err_save_place) {
        val ctx = localized()
        if (role == PinRole.HOME || role == PinRole.WORK) {
            val pin = container.savedPins.setHomeOrWork(role, label, point, source)
            val roleName = ctx.getString(if (role == PinRole.HOME) R.string.lib_role_home else R.string.lib_role_work)
            notify(ctx.getString(R.string.lib_pinned_as_role, pin.label, roleName))
            return@guarded
        }
        val existing = pins.value.firstOrNull { it.point.isNear(point) }
        if (existing != null) {
            container.savedPins.moveToList(existing.id, listId)
            val listName = placeLists.value.firstOrNull { it.id == listId }?.displayName(ctx) ?: ctx.getString(R.string.lib_default_list)
            notify(ctx.getString(R.string.lib_moved_pin_to_list, existing.label, listName))
            return@guarded
        }
        val pin = container.savedPins.add(label, point, source, listId, role)
        val listName = placeLists.value.firstOrNull { it.id == listId }?.displayName(ctx) ?: ctx.getString(R.string.lib_default_list)
        notify(ctx.getString(R.string.lib_saved_pin_to_list, pin.label, listName))
    }

    fun setPinRole(id: String, role: PinRole) = guarded(R.string.lib_err_update_pin) {
        val ctx = localized()
        container.savedPins.setPinRole(id, role)
        val msgRes = when (role) {
            PinRole.HOME -> R.string.lib_pinned_home
            PinRole.WORK -> R.string.lib_pinned_work
            PinRole.NONE -> R.string.lib_unpinned_role
        }
        notify(ctx.getString(msgRes))
    }

    fun movePinToList(id: String, listId: String) = guarded(R.string.lib_err_move_place) {
        val ctx = localized()
        container.savedPins.moveToList(id, listId)
        val listName = placeLists.value.firstOrNull { it.id == listId }?.displayName(ctx) ?: ctx.getString(R.string.lib_default_list_lower)
        notify(ctx.getString(R.string.lib_moved_to_list, listName))
    }

    fun createList(name: String) = guarded(R.string.lib_err_create_list) {
        val ctx = localized()
        val created = container.savedPins.createList(name)
        if (created != null) {
            notify(ctx.getString(R.string.lib_created_list, created.name))
        } else {
            notify(ctx.getString(R.string.lib_invalid_list_name))
        }
    }

    fun deleteList(listId: String) = guarded(R.string.lib_err_delete_list) {
        container.savedPins.deleteList(listId)
        notify(localized().getString(R.string.lib_deleted_list))
    }

    fun removePin(id: String) = guarded(R.string.lib_err_remove_place) { container.savedPins.remove(id) }

    fun saveJournal(id: String, note: String, tags: List<String>, onSaved: () -> Unit) = guarded(R.string.journal_save_failed) {
        val saved = container.rideLog.setJournal(id, note, tags)
        notify(localized().getString(if (saved) R.string.journal_saved else R.string.journal_save_failed))
        if (saved) onSaved()
    }

    fun editPacking(edit: suspend PackingListStore.() -> Unit) = guarded(R.string.packing_save_failed) { container.packingLists.edit() }

    fun saveTemplate(draft: TripTemplate) = guarded(R.string.template_save_failed) { notifyTemplate(container.tripTemplates.add(draft)) }

    fun duplicateTemplate(id: String) = guarded(R.string.template_save_failed) { notifyTemplate(container.tripTemplates.duplicate(id)) }

    fun renameTemplate(id: String, name: String) = guarded(R.string.template_save_failed) { container.tripTemplates.rename(id, name) }

    fun removeTemplate(id: String) = guarded(R.string.template_save_failed) { container.tripTemplates.remove(id) }

    fun notifyTemplatesFull() = notifyTemplate(TemplateResult.Full(templates.value.templates.size))

    private fun notifyTemplate(result: TemplateResult) {
        val ctx = localized()
        notify(
            when (result) {
                is TemplateResult.Saved -> ctx.getString(R.string.template_saved, result.template.name)
                is TemplateResult.Full -> ctx.getString(R.string.template_full, RideHudFormat.formatInt(result.count, AppLocales.effectiveLocale(ctx)))
                TemplateResult.NeedsPro -> ctx.getString(R.string.template_pro_body, RideHudFormat.formatInt(EntitlementState.FREE_TEMPLATE_QUOTA, AppLocales.effectiveLocale(ctx)))
                TemplateResult.Invalid -> ctx.getString(R.string.template_save_failed)
            },
        )
    }

    fun removeRide(id: String) = guarded(R.string.lib_err_remove_ride) { container.rideLog.remove(id) }

    fun importGpx(uri: Uri) = guarded(R.string.lib_err_gpx_import) { savePlaces(readGpx(uri)) }

    fun savePlacesFrom(document: GpxDocument) = guarded(R.string.lib_err_gpx_import) { savePlaces(document) }

    private suspend fun savePlaces(document: GpxDocument) {
        val ctx = localized()
        val places = document.placesToSave(ctx)
        if (places.isEmpty()) return notify(ctx.getString(R.string.lib_gpx_empty))
        val added = container.savedPins.addAll(places.map { it.label.orEmpty() to it.point }, SavedPin.SOURCE_GPX)
        val full = if (container.savedPins.pins.value.size >= SavedPinsStore.MAX_PINS) ctx.getString(R.string.lib_gpx_saved_full) else ""
        notify(ctx.resources.getQuantityString(R.plurals.lib_gpx_imported_count, added, added, document.title(ctx), full))
    }

    private suspend fun readGpx(uri: Uri): GpxDocument = withContext(Dispatchers.IO) {
        val ctx = localized()
        getApplication<Application>().contentResolver.openInputStream(uri)?.use { GpxCodec.parse(it, ctx) }
            ?: throw IOException(ctx.getString(R.string.lib_err_open_file))
    }

    private val _incomingGpx = MutableStateFlow<GpxDocument?>(null)
    val incomingGpx: StateFlow<GpxDocument?> = _incomingGpx.asStateFlow()

    // Read at once, even for a moving rider, because the permission to read it may not last.
    private suspend fun openIncomingGpx(uri: Uri) {
        val ctx = localized()
        val document = try {
            readGpx(uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val detail = e.message.orEmpty().trim()
            return notify(
                if (detail.isEmpty()) ctx.getString(R.string.lib_gpx_open_failed)
                else ctx.getString(R.string.lib_gpx_open_failed_reason, detail),
            )
        }
        if (document.trip(MAX_STOPS, ctx) == null) notify(ctx.getString(R.string.lib_gpx_no_places)) else _incomingGpx.value = document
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
        // Invariant timestamp keeps exported filenames ASCII-safe across locales.
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(entry.startedAtEpochMs))
        return "ridehud-ride-$stamp.gpx"
    }

    fun exportPendingRide(uri: Uri) = guarded(R.string.lib_err_gpx_export) {
        val ctx = localized()
        val entry = rides.value.firstOrNull { it.id == pendingExportId } ?: return@guarded
        pendingExportId = null
        val xml = GpxCodec.exportRide(entry)
        withContext(Dispatchers.IO) {
            getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(xml.toByteArray(Charsets.UTF_8)) }
                ?: throw IOException(ctx.getString(R.string.lib_err_write_file))
        }
        notify(ctx.getString(R.string.lib_gpx_exported, entry.destinationLabel.ifBlank { ctx.getString(R.string.lib_default_ride_name) }))
    }

    fun signIn(method: SignInMethod, email: String? = null) = accountCall { container.account.signIn(method, email) }

    fun signInWithEmailPassword(email: String, password: String) =
        accountCall { container.account.signInWithEmailPassword(email, password) }

    fun signUpWithEmailPassword(email: String, password: String, displayName: String? = null) =
        accountCall { container.account.signUpWithEmailPassword(email, password, displayName) }

    fun signInWithGoogle(activityContext: Context) = withGoogleCredential(activityContext) { cred ->
        container.account.signInWithGoogleIdToken(
            idToken = cred.idToken,
            rawNonce = cred.rawNonce,
            fallbackEmail = cred.email,
            fallbackDisplayName = cred.displayName,
        )
    }

    fun deleteAccount(password: String) = accountCall { afterDeletion(container.account.deleteAccount(password)) }

    fun deleteAccountWithGoogle(activityContext: Context) = withGoogleCredential(activityContext) { cred ->
        afterDeletion(container.account.deleteAccountWithGoogle(cred.idToken, cred.rawNonce, cred.email))
    }

    private suspend fun afterDeletion(result: AccountResult): AccountResult {
        if (result is AccountResult.Info) {
            _passwordReset.value = PasswordResetUiState()
            GoogleSignInHelper.clearCredentialState(getApplication())
        }
        return result
    }

    private fun withGoogleCredential(activityContext: Context, use: suspend (GoogleCredentialResult.Success) -> AccountResult) {
        viewModelScope.launch {
            val ctx = localized()
            if (BuildConfig.FIREBASE_WEB_API_KEY.isBlank()) {
                _accountStatus.value = ctx.getString(R.string.firebase_not_configured)
                _accountStatusIsInfo.value = true
                return@launch
            }
            if (BuildConfig.FIREBASE_GOOGLE_WEB_CLIENT_ID.isBlank()) {
                _accountStatus.value = ctx.getString(R.string.google_signin_not_configured)
                _accountStatusIsInfo.value = true
                return@launch
            }
            _busy.value = true
            _accountStatus.value = null
            when (val cred = GoogleSignInHelper.requestGoogleIdToken(activityContext, BuildConfig.FIREBASE_GOOGLE_WEB_CLIENT_ID)) {
                is GoogleCredentialResult.Success -> {
                    val result = try {
                        use(cred)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        AccountResult.Failed(e.message ?: ctx.getString(R.string.lib_err_unexpected))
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
                AccountResult.Failed(e.message ?: localized().getString(R.string.lib_err_unexpected))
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
                AccountResult.Failed(e.message ?: localized().getString(R.string.lib_err_unexpected))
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
                AccountResult.Failed(e.message ?: localized().getString(R.string.lib_err_unexpected))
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

    // Handles deep links from Firebase verification and password reset emails inside RideHud.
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
                        AccountResult.Failed(e.message ?: localized().getString(R.string.lib_err_unexpected))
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
                        AccountResult.Failed(e.message ?: localized().getString(R.string.lib_err_unexpected))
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

    fun continueAsGuest() = guarded(R.string.lib_err_guest_mode) {
        _passwordReset.value = PasswordResetUiState()
        container.account.continueAsGuest()
        clearAccountStatus()
    }

    fun syncNow() = accountCall { container.account.syncNow() }

    fun signOut() = guarded(R.string.lib_err_sign_out) {
        _passwordReset.value = PasswordResetUiState()
        container.account.signOut()
        GoogleSignInHelper.clearCredentialState(getApplication())
        clearAccountStatus()
    }

    fun setAutoSync(enabled: Boolean) = guarded(R.string.lib_err_update_sync) { container.account.setAutoSync(enabled) }

    fun setScope(scope: SyncScope, enabled: Boolean) = guarded(R.string.lib_err_update_sync) { container.account.setScopeEnabled(scope, enabled) }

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
                AccountResult.Failed(e.message ?: localized().getString(R.string.lib_err_unexpected))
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

    private fun guarded(failureRes: Int, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: IOException) {
                val ctx = localized()
                notify(ctx.getString(R.string.lib_err_format, ctx.getString(failureRes), e.message ?: ctx.getString(R.string.lib_err_io)))
            }
        }
    }

    private fun notify(message: String) {
        _messages.tryEmit(message)
    }

    companion object {
        private const val SAME_PIN_DEGREES = 0.00005

        fun AccountState.toSummary(context: Context): AccountSummary {
            val ctx = AppLocales.localizedContext(context)
            return AccountSummary(
                initials = if (isSignedIn) initials else null,
                title = when {
                    isSignedIn -> displayName ?: email ?: ctx.getString(R.string.app_account_default_name)
                    isGuest -> ctx.getString(R.string.app_account_guest_title)
                    else -> ctx.getString(R.string.app_account_signed_out_title)
                },
                subtitle = when {
                    isSignedIn -> email.orEmpty()
                    isGuest -> ctx.getString(R.string.app_account_guest_subtitle)
                    else -> ctx.getString(R.string.app_account_signed_out_subtitle)
                },
                badge = syncBadge(ctx),
                tone = when {
                    !isSignedIn -> SyncTone.GUEST
                    syncBadgeKind == AccountSyncBadge.SYNCED || syncBadgeKind == AccountSyncBadge.SIGNED_IN -> SyncTone.OK
                    else -> SyncTone.QUEUED
                },
            )
        }

        // Kept temporarily for JVM unit tests without an Android Context.
        fun AccountState.toSummary(): AccountSummary = AccountSummary(
            initials = if (isSignedIn) initials else null,
            title = when {
                isSignedIn -> displayName ?: email ?: "RideHud rider"
                isGuest -> "Guest Mode"
                else -> "Sign in to RideHud"
            },
            subtitle = when {
                isSignedIn -> email.orEmpty()
                isGuest -> "Local-first offline riding. Sign in anytime for sync."
                else -> "Optional Firebase account for cloud sync & Pro receipts"
            },
            badge = syncBadge,
            tone = when {
                !isSignedIn -> SyncTone.GUEST
                syncBadgeKind == AccountSyncBadge.SYNCED || syncBadgeKind == AccountSyncBadge.SIGNED_IN -> SyncTone.OK
                else -> SyncTone.QUEUED
            },
        )

        private fun GeoPoint.isNear(other: GeoPoint): Boolean =
            kotlin.math.abs(latitude - other.latitude) < SAME_PIN_DEGREES && kotlin.math.abs(longitude - other.longitude) < SAME_PIN_DEGREES
    }
}
