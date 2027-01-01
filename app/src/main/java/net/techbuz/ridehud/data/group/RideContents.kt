package net.techbuz.ridehud.data.group

import com.google.crypto.tink.util.Bytes
import net.techbuz.ridehud.data.storage.cleanLine
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

// What is inside the encrypted fields. Another phone wrote it, so decoding checks everything and answers null instead of throwing.
private const val CONTENT_VERSION: Byte = 1
private const val PUBLIC_KEY_BYTES = 32

internal const val MAX_RIDER_NAME_CHARS = 24
internal const val MAX_RIDE_NAME_CHARS = 40
internal const val MAX_PLACE_NAME_CHARS = 60

internal data class JoinRequest(val name: String, val publicKey: Bytes) {
    override fun toString(): String = "JoinRequest"

    fun encode(): ByteArray? {
        if (publicKey.size() != PUBLIC_KEY_BYTES) return null
        return content(publicKey.toByteArray(), encodeName(name, MAX_RIDER_NAME_CHARS) ?: return null)
    }

    companion object {
        fun decode(bytes: ByteArray): JoinRequest? = readContent(bytes) {
            val publicKey = Bytes.copyFrom(take(PUBLIC_KEY_BYTES))
            JoinRequest(readName(MAX_RIDER_NAME_CHARS) ?: return null, publicKey)
        }
    }
}

// What a guest sees before the leader lets them in.
internal data class RidePreview(val rideName: String, val leaderName: String, val lengthMeters: Int, val regroupStops: Int) {
    override fun toString(): String = "RidePreview"

    fun encode(): ByteArray? {
        if (lengthMeters < 0 || regroupStops !in 0..0xFF) return null
        return content(
            ByteBuffer.allocate(5).putInt(lengthMeters).put(regroupStops.toByte()).array(),
            encodeName(rideName, MAX_RIDE_NAME_CHARS) ?: return null,
            encodeName(leaderName, MAX_RIDER_NAME_CHARS) ?: return null,
        )
    }

    companion object {
        fun decode(bytes: ByteArray): RidePreview? = readContent(bytes) {
            val lengthMeters = getInt()
            if (lengthMeters < 0) return null
            val regroupStops = readByte()
            RidePreview(
                rideName = readName(MAX_RIDE_NAME_CHARS) ?: return null,
                leaderName = readName(MAX_RIDER_NAME_CHARS) ?: return null,
                lengthMeters = lengthMeters,
                regroupStops = regroupStops,
            )
        }
    }
}

internal data class RosterRider(val number: Int, val name: String, val publicKey: Bytes) {
    override fun toString(): String = "RosterRider($number)"
}

internal data class Roster(val routeKey: RideSecret, val riders: List<RosterRider>) {
    override fun toString(): String = "Roster(${riders.size} riders)"

    // Null when a name, key or number is not allowed. Riders go in order of their numbers.
    fun encode(): ByteArray? {
        val sorted = riders.sortedBy { it.number }
        if (sorted.size !in 1..0xFF || routeKey.size != RideSecret.KEY_BYTES) return null
        if (sorted.zipWithNext().any { (a, b) -> a.number == b.number }) return null
        val entries = sorted.map { rider ->
            if (rider.number !in 0..RideServerLimits.MAX_NUMBER || rider.publicKey.size() != PUBLIC_KEY_BYTES) return null
            val name = encodeName(rider.name, MAX_RIDER_NAME_CHARS) ?: return null
            byteArrayOf(rider.number.toByte()) + rider.publicKey.toByteArray() + name
        }
        return content(routeKey.toByteArray(), byteArrayOf(sorted.size.toByte()), *entries.toTypedArray())
    }

    companion object {
        fun decode(bytes: ByteArray): Roster? = readContent(bytes) {
            val routeKey = RideSecret(take(RideSecret.KEY_BYTES))
            val count = readByte()
            if (count == 0) return null
            var last = -1
            val riders = List(count) {
                val number = readByte()
                if (number <= last) return null
                last = number
                val publicKey = Bytes.copyFrom(take(PUBLIC_KEY_BYTES))
                RosterRider(number, readName(MAX_RIDER_NAME_CHARS) ?: return null, publicKey)
            }
            Roster(routeKey, riders)
        }
    }
}

internal object InviteContent {
    fun encode(secret: RideSecret): ByteArray? = if (secret.size == RideSecret.KEY_BYTES) content(secret.toByteArray()) else null

    fun decode(bytes: ByteArray): RideSecret? = readContent(bytes) { RideSecret(take(RideSecret.KEY_BYTES)) }
}

// A place on the shared line. Only a distance along it, so it cannot be anywhere else.
internal data class RegroupPlace(val alongCm: Int, val name: String) {
    override fun toString(): String = "RegroupPlace"
}

// Where the group waits. Regroup stops up to [doneCm] are done, and [stop] is one that the leader has set.
// [number] rises with every change, so a phone never goes back to an older one it is sent again.
internal data class RegroupContent(val number: Int, val revision: Int, val doneCm: Int, val stop: RegroupPlace?) {
    override fun toString(): String = "RegroupContent($number)"

    fun encode(): ByteArray? {
        if (!isPossible) return null
        val head = ByteBuffer.allocate(10).putInt(number).putShort(revision.toShort()).putInt(doneCm).array()
        if (stop == null) return content(head, byteArrayOf(0))
        return content(head, byteArrayOf(1), ByteBuffer.allocate(4).putInt(stop.alongCm).array(), encodeText(stop.name) ?: return null)
    }

    private val isPossible get() = number > 0 && revision in 0..0xFFFF && doneCm >= 0 && (stop == null || stop.alongCm > doneCm)

    companion object {
        fun decode(bytes: ByteArray): RegroupContent? = readContent(bytes) {
            val number = getInt()
            val revision = readShort()
            val doneCm = getInt()
            val stop = when (readByte()) {
                0 -> null
                1 -> RegroupPlace(getInt(), readText() ?: return null)
                else -> return null
            }
            RegroupContent(number, revision, doneCm, stop)
        }?.takeIf { it.isPossible }
    }
}

// "I am here" at the regroup stop [alongCm]. Always as long as any other, so the size says nothing. [atMs] is the server's time.
internal data class CheckInContent(val number: Int, val revision: Int, val alongCm: Int, val atMs: Long) {
    override fun toString(): String = "CheckInContent($number)"

    fun encode(): ByteArray? =
        if (isPossible) content(ByteBuffer.allocate(18).putInt(number).putShort(revision.toShort()).putInt(alongCm).putLong(atMs).array()) else null

    private val isPossible get() = number > 0 && revision in 0..0xFFFF && alongCm > 0

    companion object {
        fun decode(bytes: ByteArray): CheckInContent? =
            readContent(bytes) { CheckInContent(getInt(), readShort(), getInt(), getLong()) }?.takeIf { it.isPossible }
    }
}

// Direction controls, and characters that no name needs and nobody sees: they could make one name look like another.
// Joiners, variation selectors and emoji tags stay, because Indian scripts and emoji need them.
private val REFUSED_IN_NAMES =
    setOf(0x00AD, 0x034F, 0x061C, 0x180E, 0x200B, 0x200E, 0x200F, 0xFEFF) + (0x202A..0x202E) + (0x2060..0x2064) + (0x2066..0x206F)

// Letters and a symbol to Unicode, but blank on the screen.
private val BLANK_IN_NAMES = setOf(0x115F, 0x1160, 0x2800, 0x3164, 0xFFA0)

// Counted in Unicode characters, not in Kotlin's 16-bit units, so that every platform counts the same.
internal fun isValidName(name: String, maxChars: Int): Boolean {
    if (name.isEmpty() || name.codePointCount(0, name.length) > maxChars) return false
    if (isBlank(name.codePointAt(0)) || isBlank(name.codePointBefore(name.length))) return false
    var visible = false
    var i = 0
    while (i < name.length) {
        val char = name.codePointAt(i)
        i += Character.charCount(char)
        if (char in REFUSED_IN_NAMES) return false
        when (Character.getType(char).toByte()) {
            Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> return false
            // A mark needs a letter to sit on.
            Character.FORMAT, Character.SPACE_SEPARATOR, Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> Unit
            else -> if (char !in BLANK_IN_NAMES) visible = true
        }
    }
    return visible
}

// What a rider typed, or a map called a place, as a name that every phone accepts. Null when nothing visible is left.
internal fun cleanName(text: String, maxChars: Int): String? {
    val clean = StringBuilder()
    text.codePoints().forEach { char ->
        // A letter in front, because [isValidName] also refuses a name with nothing to see in it.
        val alone = String(Character.toChars(char))
        clean.append(if (isValidName("x$alone", 2)) alone else " ")
    }
    val line = clean.toString().cleanLine(Int.MAX_VALUE)
    val end = if (line.codePointCount(0, line.length) > maxChars) line.offsetByCodePoints(0, maxChars) else line.length
    return line.substring(0, end).trim().takeIf { isValidName(it, maxChars) }
}

private fun isBlank(char: Int) = char in BLANK_IN_NAMES || Character.getType(char).toByte() == Character.SPACE_SEPARATOR

private fun content(vararg parts: ByteArray): ByteArray = parts.fold(byteArrayOf(CONTENT_VERSION)) { all, part -> all + part }

private inline fun <T> readContent(bytes: ByteArray, read: ByteBuffer.() -> T): T? = try {
    val buffer = ByteBuffer.wrap(bytes)
    if (buffer.get() != CONTENT_VERSION) null else buffer.read().takeUnless { buffer.hasRemaining() }
} catch (_: BufferUnderflowException) {
    null
}

internal fun ByteBuffer.readByte(): Int = get().toInt() and 0xFF

internal fun ByteBuffer.readShort(): Int = getShort().toInt() and 0xFFFF

private fun ByteBuffer.take(size: Int): ByteArray = ByteArray(size).also { get(it) }

private fun encodeName(name: String, maxChars: Int): ByteArray? = if (isValidName(name, maxChars)) encodeUtf8(name) else null

// Like a name, but it may be empty: a place on the map often has none.
private fun encodeText(text: String): ByteArray? = if (isPlaceName(text)) encodeUtf8(text) else null

private fun encodeUtf8(text: String): ByteArray = text.toByteArray(Charsets.UTF_8).let { byteArrayOf(it.size.toByte()) + it }

private fun ByteBuffer.readName(maxChars: Int): String? = readUtf8()?.takeIf { isValidName(it, maxChars) }

private fun ByteBuffer.readText(): String? = readUtf8()?.takeIf(::isPlaceName)

private fun isPlaceName(text: String) = text.isEmpty() || isValidName(text, MAX_PLACE_NAME_CHARS)

private fun ByteBuffer.readUtf8(): String? = try {
    take(readByte()).decodeToString(throwOnInvalidSequence = true)
} catch (_: CharacterCodingException) {
    null
}
