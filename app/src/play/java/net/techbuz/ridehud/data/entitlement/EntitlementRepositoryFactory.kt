package net.techbuz.ridehud.data.entitlement

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import net.techbuz.ridehud.BuildConfig
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal class FileGrants(private val directory: File) : OfflineGrants {
    private fun file(owner: String) = File(directory, "play-grants-$owner.json")

    override suspend fun read(owner: String): List<SavedGrant> = withContext(Dispatchers.IO) {
        try {
            Json.decodeFromString<List<SavedGrant>>(file(owner).readText())
        } catch (_: IOException) {
            emptyList()
        } catch (_: SerializationException) {
            emptyList()
        }
    }

    override suspend fun write(owner: String, grants: List<SavedGrant>) = withContext(Dispatchers.IO) {
        val file = file(owner)
        if (grants.isEmpty()) {
            if (file.exists() && !file.delete()) throw IOException("Could not clear offline grants")
        } else {
            // Same-directory rename leaves the last complete grant readable if a write fails.
            val pending = File.createTempFile("play-grants-", ".tmp", directory)
            try {
                pending.outputStream().use { stream ->
                    stream.write(Json.encodeToString(grants).toByteArray())
                    stream.fd.sync()
                }
                if (!pending.renameTo(file)) throw IOException("Could not replace offline grants")
            } finally {
                pending.delete()
            }
        }
    }
}

object EntitlementRepositoryFactory {
    fun create(context: Context): EntitlementRepository = create(
        context, MutableStateFlow(null), BackendProxyAuthProvider { BackendProxyAuthHeaders() },
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    fun create(
        context: Context,
        subject: StateFlow<String?>,
        authProvider: BackendProxyAuthProvider,
        scope: CoroutineScope,
    ): EntitlementRepository {
        val app = context.applicationContext
        val subs = BuildConfig.PLAY_PRO_SUBSCRIPTION_IDS.split(',').filter(String::isNotBlank).toSet()
        val life = BuildConfig.PLAY_PRO_LIFETIME_IDS.split(',').filter(String::isNotBlank).toSet()
        val url = BuildConfig.BACKEND_PROXY_URL
        val configured = url.startsWith("https://") && (subs + life).isNotEmpty() && subs.intersect(life).isEmpty()
        val repository = PlayEntitlementRepository(
            subject, scope, if (configured) GooglePlayStore(app, subs, life) else null,
            WorkerBillingBackend(url, authProvider, { subject.value }, context = app),
            FileGrants(app.noBackupFilesDir),
            context = app,
        )
        if (configured) scope.launch(Dispatchers.Main.immediate) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                // The subject collector already reconciles the initial session.
                private var firstResume = true

                override fun onResume(owner: LifecycleOwner) {
                    if (!firstResume) scope.launch { repository.refresh() }
                    firstResume = false
                }
            })
        }
        return repository
    }
}
