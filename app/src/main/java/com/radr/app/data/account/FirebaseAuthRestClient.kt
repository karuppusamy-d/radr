package com.radr.app.data.account

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
)

sealed interface FirebaseAuthResponse {
    data class Authenticated(val session: FirebaseAuthSession) : FirebaseAuthResponse
    data object ResetEmailSent : FirebaseAuthResponse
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
    suspend fun sendPasswordReset(email: String): FirebaseAuthResponse
}

// Pure OkHttp client for the Firebase Identity Toolkit REST API so Email/Password and Google ID token auth work in both foss and play flavors.
class FirebaseAuthRestClient(
    private val apiKey: String,
    private val googleWebClientId: String = "",
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : FirebaseAuthClient {

    override val isConfigured: Boolean
        get() = apiKey.isNotBlank()

    override val isGoogleSignInConfigured: Boolean
        get() = isConfigured && googleWebClientId.isNotBlank()

    override suspend fun signInWithPassword(email: String, password: String): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(NOT_CONFIGURED_MESSAGE)
        return postAuth(
            path = "accounts:signInWithPassword",
            body = json.encodeToString(
                PasswordAuthRequest.serializer(),
                PasswordAuthRequest(email = email, password = password, returnSecureToken = true),
            ),
            fallbackEmail = email,
            fallbackDisplayName = null,
        )
    }

    override suspend fun signUpWithPassword(email: String, password: String, displayName: String?): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(NOT_CONFIGURED_MESSAGE)
        val created = postAuth(
            path = "accounts:signUp",
            body = json.encodeToString(
                PasswordAuthRequest.serializer(),
                PasswordAuthRequest(email = email, password = password, returnSecureToken = true),
            ),
            fallbackEmail = email,
            fallbackDisplayName = displayName?.trim()?.takeIf { it.isNotEmpty() },
        )
        if (created is FirebaseAuthResponse.Authenticated && !displayName.isNullOrBlank()) {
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
        return created
    }

    override suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
        fallbackEmail: String?,
        fallbackDisplayName: String?,
    ): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(NOT_CONFIGURED_MESSAGE)
        val trimmedToken = idToken.trim()
        if (trimmedToken.isEmpty()) return FirebaseAuthResponse.Error(GENERIC_AUTH_ERROR)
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
        )
    }

    override suspend fun sendPasswordReset(email: String): FirebaseAuthResponse {
        if (!isConfigured) return FirebaseAuthResponse.NotConfigured(NOT_CONFIGURED_MESSAGE)
        return withContext(ioDispatcher) {
            try {
                val payload = json.encodeToString(
                    PasswordResetRequest.serializer(),
                    PasswordResetRequest(requestType = "PASSWORD_RESET", email = email),
                )
                val response = postRaw("accounts:sendOobCode", payload)
                if (response.isSuccessful) {
                    FirebaseAuthResponse.ResetEmailSent
                } else {
                    FirebaseAuthResponse.Error(parseFirebaseError(response.body))
                }
            } catch (_: IOException) {
                FirebaseAuthResponse.Error(NETWORK_ERROR_MESSAGE)
            }
        }
    }

    private suspend fun postAuth(
        path: String,
        body: String,
        fallbackEmail: String,
        fallbackDisplayName: String?,
    ): FirebaseAuthResponse = withContext(ioDispatcher) {
        try {
            val response = postRaw(path, body)
            if (!response.isSuccessful) {
                return@withContext FirebaseAuthResponse.Error(parseFirebaseError(response.body))
            }
            val parsed = json.decodeFromString(PasswordAuthResponse.serializer(), response.body)
            if (parsed.localId.isBlank() || parsed.idToken.isBlank()) {
                return@withContext FirebaseAuthResponse.Error(GENERIC_AUTH_ERROR)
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
                ),
            )
        } catch (_: IOException) {
            FirebaseAuthResponse.Error(NETWORK_ERROR_MESSAGE)
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(GENERIC_AUTH_ERROR)
        }
    }

    private data class RawResponse(val code: Int, val isSuccessful: Boolean, val body: String)

    private fun postRaw(path: String, jsonBody: String): RawResponse {
        val url = "${baseUrl.trimEnd('/')}/$path?key=$apiKey"
        val request = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        httpClient.newCall(request).execute().use { res ->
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
    private data class PasswordResetRequest(
        val requestType: String,
        val email: String,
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
            "Firebase Auth is not configured in this build (missing FIREBASE_WEB_API_KEY). Continue as Guest to use Radr offline."
        const val GOOGLE_NOT_CONFIGURED_MESSAGE =
            "Google Sign-In is not configured in this build (missing FIREBASE_GOOGLE_WEB_CLIENT_ID). Use email sign-in or Guest mode."
        const val NETWORK_ERROR_MESSAGE = "Could not reach Firebase Auth. Check your connection or continue as Guest."
        const val GENERIC_AUTH_ERROR = "Authentication failed. Please check your details and try again."

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

        internal fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()

        internal fun parseFirebaseError(rawBody: String): String {
            val code = runCatching {
                json.decodeFromString(FirebaseErrorEnvelope.serializer(), rawBody).error?.message
            }.getOrNull().orEmpty().substringBefore(':').trim()
            return when (code) {
                "EMAIL_NOT_FOUND", "INVALID_PASSWORD", "INVALID_LOGIN_CREDENTIALS" ->
                    "Incorrect email or password."
                "EMAIL_EXISTS" ->
                    "An account with this email already exists. Sign in instead."
                "INVALID_EMAIL" ->
                    "Enter a valid email address."
                "WEAK_PASSWORD" ->
                    "Password must be at least 6 characters."
                "USER_DISABLED" ->
                    "This account has been disabled."
                "TOO_MANY_ATTEMPTS_TRY_LATER" ->
                    "Too many attempts. Please wait a moment and try again."
                "OPERATION_NOT_ALLOWED" ->
                    "This sign-in method is not enabled in Firebase Authentication yet."
                "INVALID_IDP_RESPONSE", "MISSING_OR_INVALID_NONCE" ->
                    "Google Sign-In could not be verified by Firebase. Check your Google provider and Web Client ID setup."
                "ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL" ->
                    "An account already exists with this email using a different sign-in method."
                else -> GENERIC_AUTH_ERROR
            }
        }
    }
}
