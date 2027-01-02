package net.techbuz.ridehud.data.account

import android.content.Context
import android.util.Log
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.AppLocales
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class FirebaseAuthSession(
    val uid: String,
    val email: String,
    val displayName: String?,
    val idToken: String,
    val refreshToken: String?,
    val emailVerified: Boolean = false,
) {
    override fun toString() = "FirebaseAuthSession(redacted)"
}

@Serializable
internal class RefreshedToken(
    @SerialName("user_id") val uid: String,
    @SerialName("id_token") val idToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: String,
)

internal class InvalidSessionException : IllegalStateException("Sign in again to access online services.")

sealed interface FirebaseAuthResponse {
    data class Authenticated(val session: FirebaseAuthSession) : FirebaseAuthResponse
    data class EmailVerificationRequired(
        val session: FirebaseAuthSession,
        val verificationEmailSent: Boolean,
    ) : FirebaseAuthResponse
    data object VerificationEmailSent : FirebaseAuthResponse
    data class EmailVerified(val email: String) : FirebaseAuthResponse
    data object ResetEmailSent : FirebaseAuthResponse
    data class PasswordResetCodeValid(val email: String) : FirebaseAuthResponse
    data object PasswordResetConfirmed : FirebaseAuthResponse
    data object AccountDeleted : FirebaseAuthResponse
    data class NotConfigured(val message: String) : FirebaseAuthResponse
    data class Error(val message: String) : FirebaseAuthResponse
}

interface FirebaseAuthClient {
    val isConfigured: Boolean
    val isGoogleSignInConfigured: Boolean get() = false
    suspend fun signInWithPassword(email: String, password: String): FirebaseAuthResponse
    suspend fun signUpWithPassword(email: String, password: String, displayName: String? = null): FirebaseAuthResponse
    suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String? = null,
        fallbackEmail: String? = null,
        fallbackDisplayName: String? = null,
    ): FirebaseAuthResponse = FirebaseAuthResponse.NotConfigured(FirebaseAuthRestClient.GOOGLE_NOT_CONFIGURED_MESSAGE)
    suspend fun sendEmailVerification(idToken: String): FirebaseAuthResponse =
        FirebaseAuthResponse.NotConfigured(FirebaseAuthRestClient.NOT_CONFIGURED_MESSAGE)
    suspend fun checkEmailVerified(
        idToken: String,
        fallbackEmail: String = "",
        fallbackDisplayName: String? = null,
        fallbackRefreshToken: String? = null,
    ): FirebaseAuthResponse = FirebaseAuthResponse.NotConfigured(FirebaseAuthRestClient.NOT_CONFIGURED_MESSAGE)
    suspend fun applyEmailVerificationCode(oobCode: String): FirebaseAuthResponse =
        FirebaseAuthResponse.NotConfigured(FirebaseAuthRestClient.NOT_CONFIGURED_MESSAGE)
    suspend fun sendPasswordReset(email: String): FirebaseAuthResponse
    suspend fun verifyPasswordResetCode(oobCode: String): FirebaseAuthResponse =
        FirebaseAuthResponse.NotConfigured(FirebaseAuthRestClient.NOT_CONFIGURED_MESSAGE)
    suspend fun confirmPasswordReset(oobCode: String, newPassword: String): FirebaseAuthResponse =
        FirebaseAuthResponse.NotConfigured(FirebaseAuthRestClient.NOT_CONFIGURED_MESSAGE)
    // Needs the token of a sign-in made just now.
    suspend fun deleteAccount(idToken: String): FirebaseAuthResponse =
        FirebaseAuthResponse.NotConfigured(FirebaseAuthRestClient.NOT_CONFIGURED_MESSAGE)
}

// Pure OkHttp client for the Firebase Identity Toolkit REST API so Email/Password, verification, in-app password reset, and Google ID token auth work in both foss and play flavors.
class FirebaseAuthRestClient(
    private val apiKey: String,
    private val googleWebClientId: String = "",
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // The backend deletes the account at Firebase and what it keeps for the rider itself. Without one there is only Firebase.
    private val deleteAccountUrl: String? = null,
    private val localeProvider: () -> String = { "en" },
    private val context: Context? = null,
) : FirebaseAuthClient {

    private fun msg(resId: Int, fallback: String): String =
        context?.let(AppLocales::localizedContext)?.getString(resId) ?: fallback

    private fun errorText(rawBody: String): String =
        parseFirebaseError(rawBody, context?.let(AppLocales::localizedContext))

    override val isConfigured: Boolean
        get() = apiKey.isNotBlank()

    override val isGoogleSignInConfigured: Boolean
        get() = isConfigured && googleWebClientId.isNotBlank()

    override suspend fun signInWithPassword(email: String, password: String): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        val signedIn = postAuth(
            path = "accounts:signInWithPassword",
            body = json.encodeToString(
                PasswordAuthRequest.serializer(),
                PasswordAuthRequest(email = email, password = password, returnSecureToken = true),
            ),
            fallbackEmail = email,
            fallbackDisplayName = null,
            assumeVerified = false,
        )
        if (signedIn !is FirebaseAuthResponse.Authenticated) return signedIn
        // Enforce email verification before granting an active email/password session.
        return checkEmailVerified(
            idToken = signedIn.session.idToken,
            fallbackEmail = signedIn.session.email,
            fallbackDisplayName = signedIn.session.displayName,
            fallbackRefreshToken = signedIn.session.refreshToken,
        )
    }

    override suspend fun signUpWithPassword(email: String, password: String, displayName: String?): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        val created = postAuth(
            path = "accounts:signUp",
            body = json.encodeToString(
                PasswordAuthRequest.serializer(),
                PasswordAuthRequest(email = email, password = password, returnSecureToken = true),
            ),
            fallbackEmail = email,
            fallbackDisplayName = displayName?.trim()?.takeIf { it.isNotEmpty() },
            assumeVerified = false,
        )
        if (created !is FirebaseAuthResponse.Authenticated) return created
        if (!displayName.isNullOrBlank()) {
            // Run the follow-up profile update on IO so ViewModel callers never block Main.
            try {
                val updateResponse = withContext(ioDispatcher) {
                    postRaw(
                        path = "accounts:update",
                        jsonBody = json.encodeToString(
                            UpdateProfileRequest.serializer(),
                            UpdateProfileRequest(
                                idToken = created.session.idToken,
                                displayName = displayName.trim().take(60),
                                returnSecureToken = false,
                            ),
                        ),
                    )
                }
                if (!updateResponse.isSuccessful) {
                    runCatching { Log.w("FirebaseAuthRestClient", "Profile displayName update failed with HTTP ${updateResponse.code}") }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: IOException) {
                runCatching { Log.w("FirebaseAuthRestClient", "Profile displayName update failed: ${e.message}") }
            }
        }
        val verificationSent = sendEmailVerification(created.session.idToken) is FirebaseAuthResponse.VerificationEmailSent
        return FirebaseAuthResponse.EmailVerificationRequired(
            session = created.session.copy(emailVerified = false),
            verificationEmailSent = verificationSent,
        )
    }

    override suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
        fallbackEmail: String?,
        fallbackDisplayName: String?,
    ): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        val trimmedToken = idToken.trim()
        if (trimmedToken.isEmpty()) return FirebaseAuthResponse.Error(msg(R.string.firebase_generic_auth_error, GENERIC_AUTH_ERROR))
        val postBody = buildString {
            append("id_token=").append(URLEncoder.encode(trimmedToken, "UTF-8"))
            append("&providerId=google.com")
            val nonce = rawNonce?.trim()?.takeIf { it.isNotEmpty() }
            if (nonce != null) {
                // Firebase hashes the raw nonce internally and compares it with the hashed nonce claim in the Google ID token.
                append("&nonce=").append(URLEncoder.encode(nonce, "UTF-8"))
            }
        }
        return postAuth(
            path = "accounts:signInWithIdp",
            body = json.encodeToString(
                IdpAuthRequest.serializer(),
                IdpAuthRequest(
                    postBody = postBody,
                    requestUri = "http://localhost",
                    returnIdpCredential = true,
                    returnSecureToken = true,
                ),
            ),
            fallbackEmail = fallbackEmail.orEmpty(),
            fallbackDisplayName = fallbackDisplayName?.trim()?.takeIf { it.isNotEmpty() },
            assumeVerified = true,
        )
    }

    override suspend fun sendEmailVerification(idToken: String): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        if (idToken.isBlank()) return FirebaseAuthResponse.Error(msg(R.string.firebase_session_expired_error, SESSION_EXPIRED_ERROR))
        return withContext(ioDispatcher) {
            try {
                val payload = json.encodeToString(
                    VerifyEmailOobRequest.serializer(),
                    VerifyEmailOobRequest(requestType = "VERIFY_EMAIL", idToken = idToken),
                )
                val response = postRaw("accounts:sendOobCode", payload, includeLocaleHeader = true)
                if (response.isSuccessful) {
                    FirebaseAuthResponse.VerificationEmailSent
                } else {
                    FirebaseAuthResponse.Error(errorText(response.body))
                }
            } catch (_: IOException) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_network_error, NETWORK_ERROR_MESSAGE))
            }
        }
    }

    override suspend fun checkEmailVerified(
        idToken: String,
        fallbackEmail: String,
        fallbackDisplayName: String?,
        fallbackRefreshToken: String?,
    ): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        if (idToken.isBlank()) return FirebaseAuthResponse.Error(msg(R.string.firebase_session_expired_error, SESSION_EXPIRED_ERROR))
        return withContext(ioDispatcher) {
            try {
                val payload = json.encodeToString(LookupRequest.serializer(), LookupRequest(idToken = idToken))
                val response = postRaw("accounts:lookup", payload)
                if (!response.isSuccessful) {
                    return@withContext FirebaseAuthResponse.Error(errorText(response.body))
                }
                val user = json.decodeFromString(LookupResponse.serializer(), response.body).users.firstOrNull()
                    ?: return@withContext FirebaseAuthResponse.Error(msg(R.string.firebase_generic_auth_error, GENERIC_AUTH_ERROR))
                val session = FirebaseAuthSession(
                    uid = user.localId,
                    email = user.email.ifBlank { fallbackEmail },
                    displayName = user.displayName?.takeIf { it.isNotBlank() } ?: fallbackDisplayName,
                    idToken = idToken,
                    refreshToken = fallbackRefreshToken,
                    emailVerified = user.emailVerified,
                )
                if (user.emailVerified) {
                    FirebaseAuthResponse.Authenticated(session)
                } else {
                    FirebaseAuthResponse.EmailVerificationRequired(session = session, verificationEmailSent = false)
                }
            } catch (_: IOException) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_network_error, NETWORK_ERROR_MESSAGE))
            } catch (_: Exception) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_generic_auth_error, GENERIC_AUTH_ERROR))
            }
        }
    }

    override suspend fun applyEmailVerificationCode(oobCode: String): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        val code = oobCode.trim()
        if (code.isEmpty()) return FirebaseAuthResponse.Error(msg(R.string.firebase_invalid_code_error, INVALID_CODE_ERROR))
        return withContext(ioDispatcher) {
            try {
                val payload = json.encodeToString(ApplyOobCodeRequest.serializer(), ApplyOobCodeRequest(oobCode = code))
                val response = postRaw("accounts:update", payload)
                if (!response.isSuccessful) {
                    return@withContext FirebaseAuthResponse.Error(errorText(response.body))
                }
                val parsed = runCatching {
                    json.decodeFromString(ApplyOobCodeResponse.serializer(), response.body)
                }.getOrNull()
                FirebaseAuthResponse.EmailVerified(parsed?.email.orEmpty())
            } catch (_: IOException) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_network_error, NETWORK_ERROR_MESSAGE))
            } catch (_: Exception) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_invalid_code_error, INVALID_CODE_ERROR))
            }
        }
    }

    override suspend fun sendPasswordReset(email: String): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        return withContext(ioDispatcher) {
            try {
                val payload = json.encodeToString(
                    PasswordResetRequest.serializer(),
                    PasswordResetRequest(requestType = "PASSWORD_RESET", email = email),
                )
                val response = postRaw("accounts:sendOobCode", payload, includeLocaleHeader = true)
                if (response.isSuccessful) {
                    FirebaseAuthResponse.ResetEmailSent
                } else {
                    FirebaseAuthResponse.Error(errorText(response.body))
                }
            } catch (_: IOException) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_network_error, NETWORK_ERROR_MESSAGE))
            }
        }
    }

    override suspend fun verifyPasswordResetCode(oobCode: String): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        val code = oobCode.trim()
        if (code.isEmpty()) return FirebaseAuthResponse.Error(msg(R.string.firebase_invalid_code_error, INVALID_CODE_ERROR))
        return withContext(ioDispatcher) {
            try {
                val payload = json.encodeToString(VerifyResetCodeRequest.serializer(), VerifyResetCodeRequest(oobCode = code))
                val response = postRaw("accounts:resetPassword", payload)
                if (!response.isSuccessful) {
                    return@withContext FirebaseAuthResponse.Error(errorText(response.body))
                }
                val parsed = json.decodeFromString(ResetPasswordResponse.serializer(), response.body)
                FirebaseAuthResponse.PasswordResetCodeValid(parsed.email)
            } catch (_: IOException) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_network_error, NETWORK_ERROR_MESSAGE))
            } catch (_: Exception) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_invalid_code_error, INVALID_CODE_ERROR))
            }
        }
    }

    override suspend fun confirmPasswordReset(oobCode: String, newPassword: String): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        val code = oobCode.trim()
        if (code.isEmpty()) return FirebaseAuthResponse.Error(msg(R.string.firebase_invalid_code_error, INVALID_CODE_ERROR))
        return withContext(ioDispatcher) {
            try {
                val payload = json.encodeToString(
                    ConfirmResetRequest.serializer(),
                    ConfirmResetRequest(oobCode = code, newPassword = newPassword),
                )
                val response = postRaw("accounts:resetPassword", payload)
                if (response.isSuccessful) {
                    FirebaseAuthResponse.PasswordResetConfirmed
                } else {
                    FirebaseAuthResponse.Error(errorText(response.body))
                }
            } catch (_: IOException) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_network_error, NETWORK_ERROR_MESSAGE))
            } catch (_: Exception) {
                FirebaseAuthResponse.Error(msg(R.string.firebase_generic_auth_error, GENERIC_AUTH_ERROR))
            }
        }
    }

    override suspend fun deleteAccount(idToken: String): FirebaseAuthResponse = withContext(ioDispatcher) {
        if (!isConfigured) return@withContext FirebaseAuthResponse.NotConfigured(msg(R.string.firebase_not_configured, NOT_CONFIGURED_MESSAGE))
        val builder = Request.Builder()
        val body = if (deleteAccountUrl != null) {
            builder.url(deleteAccountUrl).header("Authorization", "Bearer $idToken")
            json.encodeToString(ProxyDeleteRequest.serializer(), ProxyDeleteRequest(apiKey))
        } else {
            builder.url("${baseUrl.trimEnd('/')}/accounts:delete?key=$apiKey")
            json.encodeToString(LookupRequest.serializer(), LookupRequest(idToken))
        }
        val request = builder.post(body.toRequestBody(JSON_MEDIA_TYPE)).build()
        // The second try finishes a deletion whose answer was lost, because an account that is gone counts as deleted.
        repeat(2) {
            try {
                httpClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful || (deleteAccountUrl == null && errorCode(response.body.string()) == "USER_NOT_FOUND")) {
                        return@withContext FirebaseAuthResponse.AccountDeleted
                    }
                    if (response.code < 500) return@withContext deletionFailed()
                }
            } catch (_: IOException) {
                // Tried once more, then reported below.
            }
        }
        deletionFailed()
    }

    private fun deletionFailed() = FirebaseAuthResponse.Error(
        context?.let(AppLocales::localizedContext)?.getString(R.string.account_delete_failed, SUPPORT_EMAIL) ?: DELETE_FAILED_MESSAGE,
    )

    internal suspend fun refresh(refreshToken: String): RefreshedToken = withContext(ioDispatcher) {
        val request = Request.Builder()
            .url("https://securetoken.googleapis.com/v1/token?key=$apiKey")
            .post(
                FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", refreshToken)
                    .build(),
            )
            .build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                val error = runCatching { json.decodeFromString<FirebaseErrorEnvelope>(body).error?.message }.getOrNull()
                    ?.substringBefore(':')?.trim()
                if (response.code in 400..403 && error in setOf("INVALID_REFRESH_TOKEN", "TOKEN_EXPIRED", "USER_DISABLED", "USER_NOT_FOUND", "INVALID_GRANT")) {
                    throw InvalidSessionException()
                }
                throw IOException(msg(R.string.firebase_network_error, NETWORK_ERROR_MESSAGE))
            }
            json.decodeFromString<RefreshedToken>(body)
        }
    }

    private suspend fun postAuth(
        path: String,
        body: String,
        fallbackEmail: String,
        fallbackDisplayName: String?,
        assumeVerified: Boolean,
    ): FirebaseAuthResponse = withContext(ioDispatcher) {
        try {
            val response = postRaw(path, body)
            if (!response.isSuccessful) {
                return@withContext FirebaseAuthResponse.Error(errorText(response.body))
            }
            val parsed = json.decodeFromString(PasswordAuthResponse.serializer(), response.body)
            if (parsed.localId.isBlank() || parsed.idToken.isBlank()) {
                return@withContext FirebaseAuthResponse.Error(msg(R.string.firebase_generic_auth_error, GENERIC_AUTH_ERROR))
            }
            FirebaseAuthResponse.Authenticated(
                FirebaseAuthSession(
                    uid = parsed.localId,
                    email = parsed.email.ifBlank { fallbackEmail },
                    displayName = parsed.displayName?.takeIf { it.isNotBlank() }
                        ?: parsed.fullName?.takeIf { it.isNotBlank() }
                        ?: fallbackDisplayName,
                    idToken = parsed.idToken,
                    refreshToken = parsed.refreshToken?.takeIf { it.isNotBlank() },
                    emailVerified = parsed.emailVerified ?: assumeVerified,
                ),
            )
        } catch (_: IOException) {
            FirebaseAuthResponse.Error(msg(R.string.firebase_network_error, NETWORK_ERROR_MESSAGE))
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.firebase_generic_auth_error, GENERIC_AUTH_ERROR))
        }
    }

    private data class RawResponse(val code: Int, val isSuccessful: Boolean, val body: String)

    private fun postRaw(path: String, jsonBody: String, includeLocaleHeader: Boolean = false): RawResponse {
        val url = "${baseUrl.trimEnd('/')}/$path?key=$apiKey"
        val builder = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
        if (includeLocaleHeader) {
            val locale = localeProvider().trim().ifEmpty { "en" }
            builder.header("X-Firebase-Locale", locale)
        }
        httpClient.newCall(builder.build()).execute().use { res ->
            return RawResponse(res.code, res.isSuccessful, res.body?.string().orEmpty())
        }
    }

    @Serializable
    private data class PasswordAuthRequest(
        val email: String,
        val password: String,
        val returnSecureToken: Boolean = true,
    )

    @Serializable
    private data class UpdateProfileRequest(
        val idToken: String,
        val displayName: String,
        val returnSecureToken: Boolean = false,
    )

    @Serializable
    private data class VerifyEmailOobRequest(
        val requestType: String,
        val idToken: String,
    )

    @Serializable
    private data class LookupRequest(
        val idToken: String,
    )

    @Serializable
    private data class ProxyDeleteRequest(
        val apiKey: String,
    )

    @Serializable
    private data class LookupResponse(
        val users: List<LookupUser> = emptyList(),
    )

    @Serializable
    private data class LookupUser(
        @SerialName("localId") val localId: String = "",
        @SerialName("email") val email: String = "",
        @SerialName("displayName") val displayName: String? = null,
        @SerialName("emailVerified") val emailVerified: Boolean = false,
    )

    @Serializable
    private data class ApplyOobCodeRequest(
        val oobCode: String,
    )

    @Serializable
    private data class ApplyOobCodeResponse(
        @SerialName("email") val email: String = "",
    )

    @Serializable
    private data class PasswordResetRequest(
        val requestType: String,
        val email: String,
    )

    @Serializable
    private data class VerifyResetCodeRequest(
        val oobCode: String,
    )

    @Serializable
    private data class ConfirmResetRequest(
        val oobCode: String,
        val newPassword: String,
    )

    @Serializable
    private data class ResetPasswordResponse(
        @SerialName("email") val email: String = "",
    )

    @Serializable
    private data class IdpAuthRequest(
        val postBody: String,
        val requestUri: String = "http://localhost",
        val returnIdpCredential: Boolean = true,
        val returnSecureToken: Boolean = true,
    )

    @Serializable
    private data class PasswordAuthResponse(
        @SerialName("localId") val localId: String = "",
        @SerialName("email") val email: String = "",
        @SerialName("displayName") val displayName: String? = null,
        @SerialName("fullName") val fullName: String? = null,
        @SerialName("idToken") val idToken: String = "",
        @SerialName("refreshToken") val refreshToken: String? = null,
        @SerialName("emailVerified") val emailVerified: Boolean? = null,
    )

    @Serializable
    private data class FirebaseErrorEnvelope(
        val error: FirebaseErrorBody? = null,
    )

    @Serializable
    private data class FirebaseErrorBody(
        val message: String? = null,
    )

    companion object {
        const val DEFAULT_BASE_URL = "https://identitytoolkit.googleapis.com/v1"
        const val NOT_CONFIGURED_MESSAGE =
            "Firebase Auth is not configured in this build (missing RIDEHUD_FIREBASE_WEB_API_KEY). Continue as Guest to use RideHud offline."
        const val GOOGLE_NOT_CONFIGURED_MESSAGE =
            "Google Sign-In is not configured in this build (missing RIDEHUD_FIREBASE_GOOGLE_WEB_CLIENT_ID). Use email sign-in or Guest mode."
        const val NETWORK_ERROR_MESSAGE = "Could not reach Firebase Auth. Check your connection or continue as Guest."
        const val GENERIC_AUTH_ERROR = "Authentication failed. Please check your details and try again."
        const val SUPPORT_EMAIL = "support@techbuz.net"
        const val DELETE_FAILED_MESSAGE =
            "The account could not be deleted. Check your connection and try again, or write to $SUPPORT_EMAIL."
        const val INVALID_CODE_ERROR = "Invalid or expired link or code. Copy the latest link from your email."
        const val SESSION_EXPIRED_ERROR = "Your verification session expired. Sign in again to continue."

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

        internal fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()

        private fun errorCode(rawBody: String): String = runCatching {
            json.decodeFromString(FirebaseErrorEnvelope.serializer(), rawBody).error?.message
        }.getOrNull().orEmpty().substringBefore(':').trim()

        internal fun parseFirebaseError(rawBody: String, context: Context? = null): String {
            fun msg(resId: Int, fallback: String): String = context?.getString(resId) ?: fallback
            return when (errorCode(rawBody)) {
                "EMAIL_NOT_FOUND", "INVALID_PASSWORD", "INVALID_LOGIN_CREDENTIALS" ->
                    msg(R.string.firebase_error_wrong_credentials, "Incorrect email or password.")
                "EMAIL_EXISTS" ->
                    msg(R.string.firebase_error_email_exists, "An account with this email already exists. Sign in instead.")
                "INVALID_EMAIL" ->
                    msg(R.string.firebase_error_invalid_email, "Enter a valid email address.")
                "WEAK_PASSWORD" ->
                    msg(R.string.firebase_error_weak_password, "Password must be at least 6 characters.")
                "USER_DISABLED" ->
                    msg(R.string.firebase_error_user_disabled, "This account has been disabled.")
                "TOO_MANY_ATTEMPTS_TRY_LATER" ->
                    msg(R.string.firebase_error_too_many_attempts, "Too many attempts. Please wait a moment and try again.")
                "OPERATION_NOT_ALLOWED" ->
                    msg(R.string.firebase_error_operation_not_allowed, "This sign-in method is not enabled in Firebase Authentication yet.")
                "INVALID_IDP_RESPONSE", "MISSING_OR_INVALID_NONCE" ->
                    msg(
                        R.string.firebase_error_invalid_idp,
                        "Google Sign-In could not be verified by Firebase. Check your Google provider and Web Client ID setup.",
                    )
                "ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL" ->
                    msg(
                        R.string.firebase_error_account_exists_different_cred,
                        "An account already exists with this email using a different sign-in method.",
                    )
                "EXPIRED_OOB_CODE" ->
                    msg(R.string.firebase_error_expired_oob, "This link or code has expired. Request a new email and try again.")
                "INVALID_OOB_CODE" ->
                    msg(R.string.firebase_error_invalid_oob, "Invalid or already used code. Copy the latest link or code from your email.")
                "INVALID_ID_TOKEN", "TOKEN_EXPIRED" ->
                    msg(R.string.firebase_session_expired_error, SESSION_EXPIRED_ERROR)
                else -> msg(R.string.firebase_generic_auth_error, GENERIC_AUTH_ERROR)
            }
        }
    }
}
