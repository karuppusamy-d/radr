package com.radr.offline.valhalla.search

import com.radr.offline.valhalla.LatLon

/** Constants of the places.sqlite contract; the full DDL is offline-valhalla/schema/places-v1.sql (copied from tools/region-builder/schemas/places.sql). */
object PlacesSchema {
    const val FILE_NAME = "places.sqlite"
    const val SCHEMA_VERSION = 1
    // "RADR" in ASCII; matches PRAGMA application_id in tools/region-builder/schemas/places.sql.
    const val APPLICATION_ID = 1_380_009_042L
    const val ALT_NAME_SEPARATOR = ";"
}

data class PlaceSearchResult(
    val id: Long,
    val name: String,
    val nameEn: String?,
    val category: String,
    val kind: String,
    val location: LatLon,
    val context: String?,
    val isGenericName: Boolean,
    val importance: Double,
    // Null when the search had no focus point.
    val distanceMeters: Double?,
    val score: Double,
)

sealed class PlaceSearchException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** No places database is installed for the active region; search other sources instead. */
    class NotInstalled(val path: String?) :
        PlaceSearchException(if (path == null) "No offline places database installed" else "Offline places database not found at $path")

    /** Built for a different schema than this app reads; the region needs updating. */
    class UnsupportedSchema(val found: Long) :
        PlaceSearchException("Offline places database has schema $found, this app reads ${PlacesSchema.SCHEMA_VERSION}")

    /** The file is not a usable places database (wrong application_id, truncated, corrupt, or missing required tables). */
    class InvalidDatabase(val path: String, cause: Throwable?) :
        PlaceSearchException("Offline places database at $path is unreadable: ${cause?.message}", cause)
}
