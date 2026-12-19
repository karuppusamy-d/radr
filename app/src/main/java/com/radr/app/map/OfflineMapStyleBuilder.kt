package com.radr.app.map

import com.radr.core.protocol.ThemeId
import java.io.File

object OfflineMapStyleBuilder {

    const val OSM_ATTRIBUTION: String = "OpenStreetMap contributors"

    fun pmtilesSourceUrl(file: File): String = "pmtiles://file://${file.absolutePath}"

    // Builds an OLED #000000 MapLibre style JSON for Protomaps v4 vector tiles without any network URLs.
    fun buildStyleJson(
        pmtilesFile: File?,
        themeId: ThemeId,
        glyphsAssetUrl: String? = null,
        spriteAssetUrl: String? = null,
    ): String {
        val (primaryHex, secondaryHex, minorHex, waterHex) = when (themeId) {
            ThemeId.VECTOR -> Palette("#00F0FF", "#007A85", "#003B42", "#00141A")
            ThemeId.RACE_TRACK -> Palette("#FF6B00", "#8A3B00", "#421D00", "#140A00")
            ThemeId.GREEN_CRT, ThemeId.UNKNOWN -> Palette("#00FF41", "#008A23", "#003B0F", "#001406")
        }

        val sourcesBlock = if (pmtilesFile != null) {
            """
            "protomaps": {
              "type": "vector",
              "url": "${escapeJson(pmtilesSourceUrl(pmtilesFile))}",
              "attribution": "$OSM_ATTRIBUTION"
            }
            """.trimIndent()
        } else {
            ""
        }

        val glyphsLine = glyphsAssetUrl?.let { """  "glyphs": "${escapeJson(it)}",""" } ?: ""
        val spriteLine = spriteAssetUrl?.let { """  "sprite": "${escapeJson(it)}",""" } ?: ""

        val vectorLayers = if (pmtilesFile != null) {
            """
            ,{
              "id": "water",
              "type": "fill",
              "source": "protomaps",
              "source-layer": "water",
              "paint": { "fill-color": "$waterHex" }
            },
            {
              "id": "roads-minor",
              "type": "line",
              "source": "protomaps",
              "source-layer": "roads",
              "filter": ["in", "kind", "minor_road", "path"],
              "layout": { "line-cap": "round", "line-join": "round" },
              "paint": { "line-color": "$minorHex", "line-width": 1.5 }
            },
            {
              "id": "roads-medium",
              "type": "line",
              "source": "protomaps",
              "source-layer": "roads",
              "filter": ["in", "kind", "medium_road"],
              "layout": { "line-cap": "round", "line-join": "round" },
              "paint": { "line-color": "$secondaryHex", "line-width": 2.5 }
            },
            {
              "id": "roads-major",
              "type": "line",
              "source": "protomaps",
              "source-layer": "roads",
              "filter": ["in", "kind", "major_road", "highway"],
              "layout": { "line-cap": "round", "line-join": "round" },
              "paint": { "line-color": "$primaryHex", "line-width": 4.0 }
            }
            """.trimIndent()
        } else {
            ""
        }

        return buildString {
            appendLine("{")
            appendLine("""  "version": 8,""")
            appendLine("""  "name": "radr-hud-${themeId.name.lowercase()}",""")
            if (spriteLine.isNotEmpty()) appendLine(spriteLine)
            if (glyphsLine.isNotEmpty()) appendLine(glyphsLine)
            appendLine("""  "sources": { $sourcesBlock },""")
            appendLine("""  "layers": [""")
            appendLine("""    { "id": "background", "type": "background", "paint": { "background-color": "#000000" } }$vectorLayers""")
            appendLine("  ]")
            append("}")
        }
    }

    fun findActivePmtilesFile(mapsDir: File): File? {
        if (!mapsDir.isDirectory) return null
        return mapsDir.listFiles { file -> file.isFile && file.name.endsWith(".pmtiles", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?.firstOrNull()
    }

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private data class Palette(
        val primary: String,
        val secondary: String,
        val minor: String,
        val water: String,
    )
}
