package net.techbuz.ridehud.map

import android.graphics.RectF
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import java.util.Locale

enum class TapSource { TRIP, RESULT, SAVED, POI, AREA }

// What the map itself knows about the thing under the finger.
data class TappedPlace(
    val source: TapSource,
    val point: GeoPoint,
    val name: String? = null,
    val localName: String? = null,
    val kind: String? = null,
)

data class MapTap(val point: GeoPoint, val place: TappedPlace? = null, val roadName: String? = null)

// One drawn thing near the finger, without MapLibre types so the choice can be tested.
internal data class TapCandidate(val layerId: String, val point: GeoPoint, val properties: Map<String, String>)

// The rider's own markers win over the map's, and then the closest one wins: names overlap in busy streets.
internal fun pickTapped(candidates: List<TapCandidate>, finger: GeoPoint, languageCode: String = "en"): TappedPlace? =
    candidates
        .filter { RideHudMapLayers.baseId(it.layerId) in RideHudMapLayers.TAP_LAYERS }
        .sortedWith(compareBy({ sourceOf(it.layerId) }, { ReplayNavigationEngine.haversineMeters(it.point, finger) }))
        .firstNotNullOfOrNull { it.toPlace(languageCode) }

private fun sourceOf(layerId: String): TapSource = when (RideHudMapLayers.baseId(layerId)) {
    RideHudMapLayers.STOP_PINS, RideHudMapLayers.DESTINATION_PIN -> TapSource.TRIP
    RideHudMapLayers.RESULT_PINS -> TapSource.RESULT
    RideHudMapLayers.SAVED_PINS -> TapSource.SAVED
    RideHudMapLayers.LABELS_PLACES -> TapSource.AREA
    else -> TapSource.POI
}

internal fun nameKeysFor(languageCode: String, openMapTiles: Boolean): List<String> {
    val lang = languageCode.trim().lowercase(Locale.ROOT).ifEmpty { "en" }
    if (!openMapTiles) {
        return if (lang == "en") listOf("name:en", "name") else listOf("name:$lang", "name", "name:en")
    }
    return if (lang == "en") {
        listOf("name:en", "name_en", "name:latin", "name")
    } else {
        listOf("name:$lang", "name_$lang", "name:latin", "name:en", "name")
    }
}

private fun TapCandidate.toPlace(languageCode: String): TappedPlace? {
    val source = sourceOf(layerId)
    if (source != TapSource.POI && source != TapSource.AREA) return TappedPlace(source, point)
    // OpenFreeMap puts the exact type in subclass, the downloaded regions in kind_detail or kind.
    val kind = listOf("subclass", "kind_detail", "kind", "class").firstNotNullOfOrNull { properties[it]?.takeIf(String::isNotBlank) }
    val local = properties["name"]?.takeIf { it.isNotBlank() }
    val keys = nameKeysFor(languageCode, openMapTiles = layerId.endsWith("@${OfflineMapStyleBuilder.TAG_OPENFREEMAP}"))
    val name = keys.firstNotNullOfOrNull { properties[it]?.takeIf(String::isNotBlank) }
    // Many pumps and toilets have no name in OpenStreetMap, and their type says enough.
    if (name == null && kind == null) return null
    return TappedPlace(source, point, name, local.takeIf { it != name }, kind)
}

// Without [withPlace] it only names the road, which spares a dropped pin a search of every name layer.
internal fun MapLibreMap.tapAt(
    latLng: LatLng,
    view: MapView,
    density: Float,
    withPlace: Boolean = true,
    languageCode: String = "en",
): MapTap {
    val finger = GeoPoint(latLng.latitude, latLng.longitude)
    val loaded = style?.takeIf { it.isFullyLoaded } ?: return MapTap(finger)
    val at = projection.toScreenLocation(latLng)
    if (view.width == 0) return MapTap(finger)
    val reach = TOUCH_RADIUS_DP * density
    val area = RectF(at.x - reach, at.y - reach, at.x + reach, at.y + reach)
    val ids = loaded.layers.map { it.id }
    val candidates = ids.filter { withPlace && RideHudMapLayers.baseId(it) in RideHudMapLayers.TAP_LAYERS }.flatMap { id ->
        queryRenderedFeatures(area, id).mapNotNull { it.toCandidate(id) }
    }
    val roads = ids.filter { RideHudMapLayers.baseId(it) in ROAD_LAYERS }
    val road = if (roads.isEmpty()) null else queryRenderedFeatures(area, *roads.toTypedArray()).firstNotNullOfOrNull { it.localizedName(languageCode) }
    return MapTap(finger, pickTapped(candidates, finger, languageCode), road)
}

private const val TOUCH_RADIUS_DP = 22f
private val ROAD_LAYERS = setOf(RideHudMapLayers.LABELS_ROADS, RideHudMapLayers.ROADS_MAJOR, RideHudMapLayers.ROADS_MEDIUM, RideHudMapLayers.ROADS_MINOR)

private fun Feature.toCandidate(layerId: String): TapCandidate? {
    val at = geometry() as? Point ?: return null
    val values = properties()?.entrySet().orEmpty().filter { it.value.isJsonPrimitive }.associate { it.key to it.value.asString }
    return TapCandidate(layerId, GeoPoint(at.latitude(), at.longitude()), values)
}

private fun Feature.localizedName(languageCode: String): String? {
    // The combined road query returns features without layer ids. OpenMapTiles uses class, Protomaps uses kind.
    val keys = nameKeysFor(languageCode, openMapTiles = hasNonNullValueForProperty("class"))
    return keys.firstNotNullOfOrNull { key ->
        if (hasNonNullValueForProperty(key)) getStringProperty(key)?.takeIf(String::isNotBlank) else null
    }
}
