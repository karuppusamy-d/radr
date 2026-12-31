package net.techbuz.ridehud.data.group

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import net.techbuz.ridehud.core.protocol.SidecarJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal sealed interface StoredRide {
    data object None : StoredRide

    class Loaded(val ride: GroupRide) : StoredRide

    // Damaged, from another version, or the Keystore key is gone. Load once more before deleting: Android 11 and older may also call a key gone while the Keystore is not answering.
    data object Unreadable : StoredRide

    // The phone could not read the file or use the Keystore just now. The ride may be fine, so only a rider who wants another ride may delete it.
    data object TryLater : StoredRide
}

internal interface RideStoreCipher {
    fun encrypt(content: ByteArray): ByteArray

    // Throws an exception for which [meansLost] is true when no later attempt can succeed, and any other one when it might.
    fun decrypt(sealed: ByteArray): ByteArray

    fun deleteKey()
}

// AndroidKeyStore gives out an invalidated key as an UnrecoverableKeyException without a cause, and a failed call to the Keystore as one with a cause.
internal fun meansLost(e: GeneralSecurityException): Boolean =
    e is AEADBadTagException || e is KeyPermanentlyInvalidatedException || (e is UnrecoverableKeyException && e.cause == null)

// The name of somebody whom [account] has blocked. The server only has the [id], which this phone made.
@Serializable
internal data class BlockedName(val id: String, val account: String, val name: String) {
    override fun toString(): String = "BlockedName"
}

// One group ride at a time, encrypted, and kept out of backups by backup_rules.xml and data_extraction_rules.xml.
// One instance per app: the lock that keeps two calls from using the same files belongs to the instance.
internal class GroupRideStore(
    private val dir: File,
    private val cipher: RideStoreCipher,
    private val io: CoroutineDispatcher,
) {
    constructor(context: Context) : this(File(context.filesDir, DIR_NAME), KeystoreRideCipher, Dispatchers.IO)

    private val mutex = Mutex()
    private val rideFile = File(dir, RIDE_FILE)
    private val errandsFile = File(dir, ERRANDS_FILE)
    private val blockedFile = File(dir, BLOCKED_FILE)

    suspend fun load(): StoredRide = locked {
        if (!rideFile.exists()) return@locked StoredRide.None
        val content = try {
            if (rideFile.length() > MAX_RIDE_FILE_BYTES) return@locked StoredRide.Unreadable
            cipher.decrypt(rideFile.readBytes())
        } catch (e: GeneralSecurityException) {
            return@locked if (meansLost(e)) StoredRide.Unreadable else StoredRide.TryLater
        } catch (_: IOException) {
            return@locked StoredRide.TryLater
        } catch (_: RuntimeException) {
            return@locked StoredRide.TryLater
        }
        val ride = attempt {
            val stored = SidecarJson.json.decodeFromString(StoredGroupRide.serializer(), content.decodeToString())
            stored.toRide(stored.routeFile?.let(::readRoute))
        }
        if (ride == null) StoredRide.Unreadable else StoredRide.Loaded(ride)
    }

    // Replaces whatever was stored, readable or not. False when it did not work, for example because the phone is full; then the old ride is still there.
    // A Keystore key that no longer works also makes it fail, until [delete] has removed the key.
    suspend fun save(ride: GroupRide): Boolean = locked {
        var newRoute: File? = null
        val kept = attempt {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.name}")
            val route = ride.route?.sealed?.toByteArray()
            val routeFile = route?.let { File(dir, routeName(it)) }
            val json = SidecarJson.json.encodeToString(StoredGroupRide.serializer(), StoredGroupRide.of(ride, routeFile?.name))
            val sealed = cipher.encrypt(json.toByteArray())
            if (route != null && routeFile != null && !holds(routeFile, route)) {
                // One that was there and damaged may be the old ride's, so a repaired one stays even if this save fails.
                if (!routeFile.exists()) newRoute = routeFile
                writeAtomically(routeFile, route)
            }
            writeAtomically(rideFile, sealed)
            setOfNotNull(rideFile, routeFile, errandsFile, blockedFile)
        }
        if (kept == null) newRoute?.delete() else dir.listFiles()?.forEach { if (it !in kept) it.delete() }
        kept != null
    }

    // Without its key a file is unreadable, even if the phone's storage still holds the old blocks.
    suspend fun delete(): Boolean = locked {
        val keyDeleted = attempt { cipher.deleteKey() } != null
        val filesDeleted = dir.listFiles().orEmpty().filter { it != errandsFile && it != blockedFile }.map { it.deleteRecursively() }.all { it }
        // Fails while there are errands or names, which stay after the ride.
        dir.delete()
        filesDeleted && keyDeleted
    }

    suspend fun loadErrands(): List<RideErrand> = loadList(errandsFile, errandsFormat)

    suspend fun saveErrands(errands: List<RideErrand>): Boolean = saveList(errandsFile, errandsFormat, errands)

    suspend fun loadBlocked(): List<BlockedName> = loadList(blockedFile, blockedFormat)

    suspend fun saveBlocked(names: List<BlockedName>): Boolean = saveList(blockedFile, blockedFormat, names)

    private suspend fun <T> loadList(file: File, format: KSerializer<List<T>>): List<T> = locked {
        attempt { if (file.exists()) SidecarJson.json.decodeFromString(format, file.readText()) else null }.orEmpty()
    }

    private suspend fun <T> saveList(file: File, format: KSerializer<List<T>>, list: List<T>): Boolean = locked {
        attempt {
            if (list.isEmpty()) {
                if (file.exists() && !file.delete()) throw IOException("Cannot delete ${file.name}")
                // Only when nothing else is in it.
                dir.delete()
            } else {
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create ${dir.name}")
                writeAtomically(file, SidecarJson.json.encodeToString(format, list).toByteArray())
            }
        } != null
    }

    // The route is already encrypted with the key in the roster, so it is stored as it came. It is large and rarely changes.
    // Its name is its hash: a new route never overwrites the old one before the ride file points to it.
    private fun readRoute(name: String): RideSecret? = attempt {
        val file = File(dir, name)
        if (file.length() > RideServerLimits.ROUTE_BYTES) return@attempt null
        // This also refuses every name that is not a plain route-<hash>, such as a path to another folder.
        file.readBytes().takeIf { routeName(it) == name }?.let(::RideSecret)
    }

    private fun holds(file: File, bytes: ByteArray): Boolean =
        file.length() == bytes.size.toLong() && attempt { file.readBytes() }.contentEquals(bytes)

    private fun routeName(bytes: ByteArray) = "route-" + Base64Url.encode(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun writeAtomically(file: File, bytes: ByteArray) {
        val temp = File(dir, "${file.name}.tmp")
        var done = false
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            done = temp.renameTo(file)
        } finally {
            if (!done) temp.delete()
        }
        if (!done) throw IOException("Cannot replace ${file.name}")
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
        const val ERRANDS_FILE = "errands.json"
        const val BLOCKED_FILE = "blocked.json"
        private val errandsFormat = ListSerializer(RideErrand.serializer())
        private val blockedFormat = ListSerializer(BlockedName.serializer())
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
        // Nothing that was saved is this short, and the platform would answer with an exception that says nothing about the content.
        if (sealed.size < IV_SIZE + TAG_BITS / 8) throw AEADBadTagException("Too short")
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
