package net.techbuz.ridehud.data.gpx

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.i18n.AppLocales
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParser
import javax.xml.parsers.SAXParserFactory

data class GpxDocument(
    val name: String?,
    val waypoints: List<GpxWaypoint>,
    val track: List<GeoPoint>,
    // The planned route's own points, which [track] also holds.
    val routePoints: List<GpxWaypoint> = emptyList(),
)

data class GpxWaypoint(
    val name: String?,
    val point: GeoPoint,
)

class GpxFormatException(message: String) : IOException(message)

object GpxCodec {
    const val MAX_INPUT_BYTES: Int = 8 * 1024 * 1024
    private const val GPX_NAMESPACE = "http://www.topografix.com/GPX/1/1"
    private const val DEFAULT_RIDE_NAME = "RideHud ride"
    private const val MAX_NAME_CHARS = 256
    private const val TOO_LARGE_MESSAGE = "GPX file is larger than 8 MB"
    private val WHITESPACE = Regex("\\s+")

    fun exportRide(entry: RideLogEntry, creator: String = "RideHud"): String {
        val title = escapeXml(entry.destinationLabel.trim().ifEmpty { DEFAULT_RIDE_NAME })
        val points = entry.trackPoints()
        val out = StringBuilder(512 + points.size * 56)
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<gpx version=\"1.1\" creator=\"").append(escapeXml(creator)).append("\" xmlns=\"").append(GPX_NAMESPACE).append("\">\n")
        out.append("  <metadata>\n")
        out.append("    <name>").append(title).append("</name>\n")
        out.append("    <time>").append(isoUtc(entry.startedAtEpochMs)).append("</time>\n")
        out.append("  </metadata>\n")
        out.append("  <trk>\n")
        out.append("    <name>").append(title).append("</name>\n")
        out.append("    <desc>").append(escapeXml(describe(entry))).append("</desc>\n")
        out.append("    <trkseg>\n")
        for (point in points) {
            out.append("      <trkpt lat=\"").append(formatCoordinate(point.latitude))
                .append("\" lon=\"").append(formatCoordinate(point.longitude)).append("\"/>\n")
        }
        out.append("    </trkseg>\n")
        out.append("  </trk>\n")
        out.append("</gpx>\n")
        return out.toString()
    }

    // Only the places, without the planned line: the line would show where the rider set off from.
    fun exportTrip(name: String, places: List<GpxWaypoint>, creator: String = "RideHud"): String {
        val title = escapeXml(name.trim().ifEmpty { DEFAULT_RIDE_NAME })
        val out = StringBuilder(512 + places.size * 96)
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<gpx version=\"1.1\" creator=\"").append(escapeXml(creator)).append("\" xmlns=\"").append(GPX_NAMESPACE).append("\">\n")
        out.append("  <metadata>\n    <name>").append(title).append("</name>\n  </metadata>\n")
        out.append("  <rte>\n    <name>").append(title).append("</name>\n")
        for (place in places) {
            out.append("    <rtept lat=\"").append(formatCoordinate(place.point.latitude))
                .append("\" lon=\"").append(formatCoordinate(place.point.longitude)).append("\">")
            place.name?.takeIf { it.isNotBlank() }?.let { out.append("<name>").append(escapeXml(it.trim())).append("</name>") }
            out.append("</rtept>\n")
        }
        out.append("  </rte>\n</gpx>\n")
        return out.toString()
    }

    fun parse(context: Context, input: InputStream): GpxDocument = parse(input, context)

    fun parse(input: InputStream, context: Context? = null): GpxDocument {
        val bytes = readBounded(input, context)
        val utf16 = bytes.size >= 2 &&
            ((bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) || (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()))
        return parse(String(bytes, if (utf16) Charsets.UTF_16 else Charsets.UTF_8), context)
    }

    fun parse(context: Context, xml: String): GpxDocument = parse(xml, context)

    fun parse(xml: String, context: Context? = null): GpxDocument {
        val localized = context?.let(AppLocales::localizedContext)
        val body = xml.removePrefix("\uFEFF")
        if (exceedsUtf8Bytes(body, MAX_INPUT_BYTES)) {
            throw GpxFormatException(localized?.getString(R.string.gpx_error_too_large) ?: TOO_LARGE_MESSAGE)
        }
        // Entities can only be declared in a DOCTYPE, so refusing it blocks XXE and entity bombs on every parser.
        if (body.contains("<!DOCTYPE", ignoreCase = true)) {
            throw GpxFormatException(localized?.getString(R.string.gpx_error_doctype) ?: "GPX files with a DOCTYPE are not supported")
        }
        val handler = GpxHandler(localized)
        try {
            newParser().parse(InputSource(StringReader(body)), handler)
        } catch (e: RejectedGpxException) {
            throw GpxFormatException(e.message ?: localized?.getString(R.string.gpx_error_not_gpx) ?: "Not a GPX file")
        } catch (e: SAXException) {
            throw GpxFormatException(localized?.getString(R.string.gpx_error_malformed) ?: "Malformed GPX file")
        } catch (e: IOException) {
            throw GpxFormatException(localized?.getString(R.string.gpx_error_read_failed) ?: "Could not read GPX file")
        } catch (e: RuntimeException) {
            throw GpxFormatException(localized?.getString(R.string.gpx_error_malformed) ?: "Malformed GPX file")
        }
        return handler.toDocument()
    }

    private fun newParser(): SAXParser {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isValidating = false
        // Android's factory rejects most of these flags, so each one is best effort on top of the DOCTYPE pre-check.
        trySetFeature(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true)
        trySetFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true)
        trySetFeature(factory, "http://xml.org/sax/features/external-general-entities", false)
        trySetFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false)
        trySetFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        return factory.newSAXParser()
    }

    private fun trySetFeature(factory: SAXParserFactory, name: String, value: Boolean) {
        try {
            factory.setFeature(name, value)
        } catch (e: Exception) {
            return
        }
    }

    private fun readBounded(input: InputStream, context: Context? = null): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_INPUT_BYTES) {
                throw GpxFormatException(
                    context?.let(AppLocales::localizedContext)?.getString(R.string.gpx_error_too_large) ?: TOO_LARGE_MESSAGE,
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun exceedsUtf8Bytes(text: String, limit: Int): Boolean {
        if (text.length > limit) return true
        if (text.length.toLong() * 3 <= limit) return false
        var bytes = 0L
        for (c in text) {
            bytes += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                c.isSurrogate() -> 2
                else -> 3
            }
            if (bytes > limit) return true
        }
        return false
    }

    private fun describe(entry: RideLogEntry): String {
        val km = String.format(Locale.US, "%.2f km", entry.distanceMeters / 1000.0)
        val total = entry.durationSeconds.coerceAtLeast(0)
        val duration = String.format(Locale.US, "%d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
        return "Distance $km, duration $duration"
    }

    private fun isoUtc(epochMs: Long): String = Instant.ofEpochMilli(epochMs).truncatedTo(ChronoUnit.SECONDS).toString()

    private fun formatCoordinate(value: Double): String = String.format(Locale.US, "%.6f", value)

    private fun escapeXml(text: String): String {
        val out = StringBuilder(text.length + 16)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '&' -> out.append("&amp;")
                c == '<' -> out.append("&lt;")
                c == '>' -> out.append("&gt;")
                c == '"' -> out.append("&quot;")
                c == '\'' -> out.append("&apos;")
                c == '\t' || c == '\n' || c == '\r' -> out.append(c)
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                    out.append(c).append(text[i + 1])
                    i++
                }
                // XML 1.0 forbids other control characters, lone surrogates and U+FFFE/U+FFFF.
                c < ' ' || c.isSurrogate() || c == '\uFFFE' || c == '\uFFFF' -> Unit
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    private fun normalizeName(raw: CharSequence?): String? =
        raw?.toString()?.replace(WHITESPACE, " ")?.trim()?.takeIf { it.isNotEmpty() }

    private fun readPoint(attributes: Attributes): GeoPoint? {
        val lat = attribute(attributes, "lat")?.trim()?.toDoubleOrNull() ?: return null
        val lon = attribute(attributes, "lon")?.trim()?.toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }

    private fun attribute(attributes: Attributes, name: String): String? =
        attributes.getValue("", name) ?: attributes.getValue(name)

    private class RejectedGpxException(message: String) : SAXException(message)

    private class GpxHandler(private val context: Context? = null) : DefaultHandler() {
        private val path = ArrayList<String>()
        private val waypoints = ArrayList<GpxWaypoint>()
        private val track = ArrayList<GeoPoint>()
        private val routePoints = ArrayList<GpxWaypoint>()
        private var metadataName: String? = null
        private var rootName: String? = null
        private var firstRouteName: String? = null
        private var waypointPoint: GeoPoint? = null
        private var waypointName: String? = null
        private var text: StringBuilder? = null

        fun toDocument(): GpxDocument = GpxDocument(
            name = metadataName ?: rootName ?: firstRouteName,
            waypoints = waypoints.toList(),
            track = track.toList(),
            routePoints = routePoints.toList(),
        )

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw RejectedGpxException(
                context?.getString(R.string.gpx_error_external_entities) ?: "External entities are not allowed in GPX files",
            )

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val name = elementName(localName, qName)
            if (path.isEmpty() && name != "gpx") {
                throw RejectedGpxException(context?.getString(R.string.gpx_error_not_gpx) ?: "Not a GPX file")
            }
            val parent = path.lastOrNull()
            path += name
            when (name) {
                "wpt", "rtept" -> {
                    waypointPoint = readPoint(attributes)
                    waypointName = null
                    if (name == "rtept") waypointPoint?.let(track::add)
                }
                "trkpt" -> readPoint(attributes)?.let(track::add)
                "name" -> if (parent in NAMED_PARENTS) text = StringBuilder()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            val buffer = text ?: return
            val room = MAX_NAME_CHARS - buffer.length
            if (room > 0) buffer.appendRange(ch, start, start + minOf(length, room))
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = path.removeLastOrNull() ?: return
            val parent = path.lastOrNull()
            when (name) {
                "name" -> {
                    val value = normalizeName(text)
                    text = null
                    when (parent) {
                        "metadata" -> if (path.size == 2 && metadataName == null) metadataName = value
                        "gpx" -> if (rootName == null) rootName = value
                        "trk", "rte" -> if (firstRouteName == null) firstRouteName = value
                        "wpt", "rtept" -> waypointName = value
                    }
                }
                "wpt", "rtept" -> {
                    waypointPoint?.let { (if (name == "wpt") waypoints else routePoints) += GpxWaypoint(waypointName, it) }
                    waypointPoint = null
                    waypointName = null
                }
            }
        }

        private fun elementName(localName: String?, qName: String?): String =
            localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty().substringAfter(':')

        companion object {
            private val NAMED_PARENTS = setOf("metadata", "gpx", "trk", "rte", "wpt", "rtept")
        }
    }
}
