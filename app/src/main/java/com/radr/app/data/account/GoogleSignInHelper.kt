package com.radr.app.data.account

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.security.SecureRandom

sealed interface GoogleCredentialResult {
    data class Success(
        val idToken: String,
        val rawNonce: String,
        val displayName: String?,
        val email: String?,
    ) : GoogleCredentialResult

    data object Cancelled : GoogleCredentialResult
    data class NotConfigured(val message: String) : GoogleCredentialResult
    data class Error(val message: String) : GoogleCredentialResult
}

// Wraps AndroidX Credential Manager to request a Google ID token with a SHA-256 bound nonce for Firebase signInWithIdp.
object GoogleSignInHelper {
    const val NOT_CONFIGURED_MESSAGE =
        "Google Sign-In is not configured in this build. Add FIREBASE_GOOGLE_WEB_CLIENT_ID to local.properties (see docs/firebase-setup.md)."

    private val secureRandom = SecureRandom()

    suspend fun requestGoogleIdToken(context: Context, webClientId: String): GoogleCredentialResult {
        val trimmedClientId = webClientId.trim()
        if (trimmedClientId.isEmpty()) {
            return GoogleCredentialResult.NotConfigured(NOT_CONFIGURED_MESSAGE)
        }
        val activity = context.findActivity()
            ?: return GoogleCredentialResult.Error("Unable to open Google Sign-In from this screen. Try again or use email.")

        val rawNonce = generateRawNonce()
        val hashedNonce = sha256Hex(rawNonce)
        val option = GetSignInWithGoogleOption.Builder(trimmedClientId)
            .setNonce(hashedNonce)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()

        return try {
            val response = CredentialManager.create(activity).getCredential(activity, request)
            val credential = response.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleId = GoogleIdTokenCredential.createFrom(credential.data)
                GoogleCredentialResult.Success(
                    idToken = googleId.idToken,
                    rawNonce = rawNonce,
                    displayName = googleId.displayName?.takeIf { it.isNotBlank() },
                    email = googleId.id.takeIf { it.isNotBlank() },
                )
            } else {
                GoogleCredentialResult.Error("Google Sign-In returned an unexpected credential. Try email sign-in or Guest mode.")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: GetCredentialCancellationException) {
            GoogleCredentialResult.Cancelled
        } catch (_: NoCredentialException) {
            GoogleCredentialResult.Error("No Google account is available on this device. Add one in Android Settings or sign in with email.")
        } catch (_: GetCredentialUnsupportedException) {
            GoogleCredentialResult.Error("Google Sign-In is unavailable on this device. Use email sign-in or continue as Guest.")
        } catch (_: GoogleIdTokenParsingException) {
            GoogleCredentialResult.Error("Could not verify the Google account token. Please try again.")
        } catch (_: GetCredentialException) {
            GoogleCredentialResult.Error("Google Sign-In could not complete. Check your Firebase SHA-1 and Web Client ID or try email.")
        } catch (_: Exception) {
            GoogleCredentialResult.Error("Google Sign-In failed. Check your connection or continue as Guest.")
        }
    }

    suspend fun clearCredentialState(context: Context) {
        try {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // Best-effort cleanup so account switching works when Credential Manager is available.
        }
    }

    internal fun generateRawNonce(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    internal fun sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
