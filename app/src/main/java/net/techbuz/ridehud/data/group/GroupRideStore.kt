package net.techbuz.ridehud.data.group

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.techbuz.ridehud.core.protocol.SidecarJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal sealed interface StoredRide {
    data object None : StoredRide

    class Loaded(val ride: GroupRide) : StoredRide

    // Damaged, from another version, or the Keystore key is gone. The files stay until [GroupRideStore.delete] is called.
    data object Unreadable : StoredRide
}

internal interface RideStoreCipher {
    fun encrypt(content: ByteArray): ByteArray

    fun decrypt(sealed: ByteArray): ByteArray

    fun deleteKey()
}

// One group ride at a time, encrypted, and kept out of backups by backup_rules.xml and data_extraction_rules.xml.
internal class GroupRideStore(
    private val dir: File,
    private val cipher: RideStoreCipher,
    private val io: CoroutineDispatcher,
) {
    constructor(context: Context) : this(File(context.filesDir, DIR_NAME), KeystoreRideCipher, Dispatchers.IO)

    private val mutex = Mutex()
    private val rideFile = File(dir, RIDE_FILE)

    suspend fun load(): StoredRide = locked {
        if (!rideFile.exists()) return@locked StoredRide.None
        val ride = attempt {
            if (rideFile.length() > MAX_RIDE_FILE_BYTES) return@attempt null
            val json = cipher.decrypt(rideFile.readBytes()).decodeToString()
            val stored = SidecarJson.json.decodeFromString(StoredGroupRide.serializer(), json)
            stored.toRide(stored.routeFile?.let(::readRoute))
        }
        if (ride == null) StoredRide.Unreadable else StoredRide.Loaded(ride)
    }

    // Replaces whatever was stored. False when nothing was changed, for example because the phone is full.
    suspend fun save(ride: GroupRide): Boolean = locked {
        attempt {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.name}")
            val routeFile = ride.sealedRoute?.let { route ->
                val bytes = route.toByteArray()
                File(dir, routeName(bytes)).also { if (!it.exists()) writeAtomically(it, bytes) }
            }
            val json = SidecarJson.json.encodeToString(StoredGroupRide.serializer(), StoredGroupRide.of(ride, routeFile?.name))
            writeAtomically(rideFile, cipher.encrypt(json.toByteArray()))
            dir.listFiles()?.forEach { if (it != rideFile && it != routeFile) it.delete() }
        } != null
    }

    // Without its key a file is unreadable, even if the phone's storage still holds the old blocks.
    suspend fun delete(): Boolean = locked {
        val keyDeleted = attempt { cipher.deleteKey() } != null
        dir.deleteRecursively() && keyDeleted
    }

    // The route is already encrypted with the key in the roster, so it is stored as it came. It is large and rarely changes.
    // Its name is its hash: a new route never overwrites the old one before the ride file points to it.
    private fun readRoute(name: String): RideSecret? {
        val file = File(dir, name)
        if (!file.isFile || file.length() > RideServerLimits.ROUTE_BYTES) return null
        val bytes = file.readBytes()
        if (routeName(bytes) == name) return RideSecret(bytes)
        file.delete()
        return null
    }

    private fun routeName(bytes: ByteArray) = "route-" + Base64Url.encode(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun writeAtomically(file: File, bytes: ByteArray) {
        val temp = File(dir, "${file.name}.tmp")
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!temp.renameTo(file)) throw IOException("Cannot replace ${file.name}")
    }

    private suspend fun <T> locked(block: () -> T): T = mutex.withLock { withContext(io) { block() } }

    // Errors of the JSON parser quote their input, so no exception may leave this class.
    private inline fun <T : Any> attempt(block: () -> T?): T? = try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    companion object {
        const val DIR_NAME = "group-ride"
        const val RIDE_FILE = "ride.bin"
        private const val MAX_RIDE_FILE_BYTES = 1L shl 20
    }
}

private object KeystoreRideCipher : RideStoreCipher {
    private const val ALIAS = "ridehud.group.ride.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12
    private const val TAG_BITS = 128
    private val purpose = "group-ride/v1 store".toByteArray()

    private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun existingKey() = keyStore.getKey(ALIAS, null) as? SecretKey

    override fun encrypt(content: ByteArray): ByteArray = Cipher.getInstance(TRANSFORMATION).run {
        init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
        updateAAD(purpose)
        check(iv.size == IV_SIZE)
        iv + doFinal(content)
    }

    override fun decrypt(sealed: ByteArray): ByteArray = Cipher.getInstance(TRANSFORMATION).run {
        val key = existingKey() ?: throw UnrecoverableKeyException("No key")
        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_SIZE))
        updateAAD(purpose)
        doFinal(sealed, IV_SIZE, sealed.size - IV_SIZE)
    }

    override fun deleteKey() = keyStore.deleteEntry(ALIAS)

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        generateKey()
    }
}
