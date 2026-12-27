package net.techbuz.ridehud.data.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import net.techbuz.ridehud.BuildConfig
import kotlinx.coroutines.tasks.await
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun createProxySession(context: Context, auth: FirebaseAuthRestClient): FirebaseProxySession? {
    val projectId = BuildConfig.FIREBASE_PROJECT_ID
    val appId = BuildConfig.FIREBASE_APP_ID
    if (projectId.isBlank() || appId.isBlank() || !auth.isConfigured) return null

    // Keep Firebase and Play Integrity idle until a signed-in rider actually needs the proxy.
    val appCheck by lazy {
        val options = proxyFirebaseOptions(projectId, appId, BuildConfig.FIREBASE_WEB_API_KEY)
        val app = FirebaseApp.initializeApp(context, options, "ridehud-proxy")
        FirebaseAppCheck.getInstance(app).apply {
            installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance(), false)
        }
    }
    return FirebaseProxySession(
        store = context.accountDataStore,
        projectId = projectId,
        cipher = KeystoreRefreshTokenCipher,
        refresh = auth::refresh,
        appCheck = { appCheck.getAppCheckToken(false).await().token },
    )
}

internal fun proxyFirebaseOptions(projectId: String, appId: String, apiKey: String): FirebaseOptions =
    FirebaseOptions.Builder()
        .setProjectId(projectId)
        .setApplicationId(appId)
        .setApiKey(apiKey)
        // Play Integrity reads the project number from here and fails without it. An app ID is 1:<project number>:android:<suffix>.
        .setGcmSenderId(appId.split(':').getOrNull(1))
        .build()

private object KeystoreRefreshTokenCipher : RefreshTokenCipher {
    private const val ALIAS = "ridehud.proxy.refresh.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12

    private val key by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    override fun encrypt(subject: String, token: String): ByteArray = Cipher.getInstance(TRANSFORMATION).run {
        init(Cipher.ENCRYPT_MODE, key)
        updateAAD(subject.toByteArray())
        check(iv.size == IV_SIZE)
        iv + doFinal(token.toByteArray())
    }

    override fun decrypt(subject: String, ciphertext: ByteArray): String = Cipher.getInstance(TRANSFORMATION).run {
        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ciphertext, 0, IV_SIZE))
        updateAAD(subject.toByteArray())
        doFinal(ciphertext, IV_SIZE, ciphertext.size - IV_SIZE).decodeToString()
    }
}
