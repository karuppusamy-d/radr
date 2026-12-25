package com.radr.app.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import com.radr.app.data.settings.MapOverlay
import com.radr.app.domain.navigation.GeoPoint
import com.radr.core.protocol.SidecarColors
import com.radr.core.protocol.ThemeTokens
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

// Live updates on an already loaded style, so Theme Studio edits and toggles never trigger a full restyle.
internal object MapStyleRuntime {

    // Ensures Radr's GeoJSON route, pin, and rider layers exist on an external MapLibre Style JSON URL.
    fun ensureExternalOverlayLayers(style: Style, tokens: ThemeTokens) {
        if (!style.isFullyLoaded) return
        listOf(
            RadrMapLayers.SOURCE_ROUTE,
            RadrMapLayers.SOURCE_SAVED_PINS,
            RadrMapLayers.SOURCE_STOPS,
            RadrMapLayers.SOURCE_DESTINATION,
            RadrMapLayers.SOURCE_RIDER,
        ).forEach { sourceId ->
            if (style.getSource(sourceId) == null) {
                style.addSource(GeoJsonSource(sourceId, FeatureCollection.fromFeatures(emptyList())))
            }
        }
        if (style.getLayer(RadrMapLayers.ROUTE_GLOW) == null) {
            val glow = MapTokenPaint.paintFor(RadrMapLayers.ROUTE_GLOW, tokens)
            style.addLayer(
                LineLayer(RadrMapLayers.ROUTE_GLOW, RadrMapLayers.SOURCE_ROUTE).withProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(glow?.color ?: tokens.routeGlow.color),
                    PropertyFactory.lineOpacity(glow?.opacity ?: 0.45f),
                    PropertyFactory.lineWidth(widthValue(RadrMapLayers.ROUTE_GLOW, glow?.width ?: 10f)),
                ),
            )
        }
        if (style.getLayer(RadrMapLayers.ROUTE_CORE) == null) {
            val core = MapTokenPaint.paintFor(RadrMapLayers.ROUTE_CORE, tokens)
            style.addLayer(
                LineLayer(RadrMapLayers.ROUTE_CORE, RadrMapLayers.SOURCE_ROUTE).withProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(core?.color ?: tokens.routeCore.color),
                    PropertyFactory.lineOpacity(core?.opacity ?: 1f),
                    PropertyFactory.lineWidth(widthValue(RadrMapLayers.ROUTE_CORE, core?.width ?: 5f)),
                ),
            )
        }
        if (style.getLayer(RadrMapLayers.SAVED_PINS) == null) {
            style.addLayer(
                CircleLayer(RadrMapLayers.SAVED_PINS, RadrMapLayers.SOURCE_SAVED_PINS).withProperties(
                    PropertyFactory.circleRadius(5.5f),
                    PropertyFactory.circleColor(tokens.hudAccent),
                    PropertyFactory.circleStrokeColor(MapTokenPaint.MARKER_STROKE),
                    PropertyFactory.circleStrokeWidth(1.5f),
                ),
            )
        }
        if (style.getLayer(RadrMapLayers.STOP_PINS) == null) {
            style.addLayer(
                CircleLayer(RadrMapLayers.STOP_PINS, RadrMapLayers.SOURCE_STOPS).withProperties(
                    PropertyFactory.circleRadius(5.5f),
                    PropertyFactory.circleColor(MapTokenPaint.MARKER_STROKE),
                    PropertyFactory.circleStrokeColor(tokens.hudAccent),
                    PropertyFactory.circleStrokeWidth(3f),
                ),
            )
        }
        if (style.getLayer(RadrMapLayers.DESTINATION_PIN) == null) {
            style.addLayer(
                CircleLayer(RadrMapLayers.DESTINATION_PIN, RadrMapLayers.SOURCE_DESTINATION).withProperties(
                    PropertyFactory.circleRadius(8f),
                    PropertyFactory.circleColor(tokens.hudAccent),
                    PropertyFactory.circleStrokeColor(MapTokenPaint.MARKER_STROKE),
                    PropertyFactory.circleStrokeWidth(2.5f),
                ),
            )
        }
        if (style.getLayer(RadrMapLayers.RIDER_HALO) == null) {
            style.addLayer(
                CircleLayer(RadrMapLayers.RIDER_HALO, RadrMapLayers.SOURCE_RIDER).withProperties(
                    PropertyFactory.circleRadius(15f),
                    PropertyFactory.circleColor(tokens.hudAccent),
                    PropertyFactory.circleOpacity(MapTokenPaint.RIDER_HALO_OPACITY),
                ),
            )
        }
        if (style.getLayer(RadrMapLayers.RIDER) == null) {
            style.addLayer(
                SymbolLayer(RadrMapLayers.RIDER, RadrMapLayers.SOURCE_RIDER).withProperties(
                    PropertyFactory.iconImage(
                        Expression.switchCase(
                            Expression.eq(Expression.get(RadrMapLayers.PROP_HAS_HEADING), Expression.literal(true)),
                            Expression.literal(RadrMapLayers.IMAGE_RIDER_ARROW),
                            Expression.literal(RadrMapLayers.IMAGE_RIDER_DOT),
                        ),
                    ),
                    PropertyFactory.iconRotate(Expression.coalesce(Expression.get(RadrMapLayers.PROP_HEADING), Expression.literal(0f))),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
    }

    fun applyTokens(style: Style, tokens: ThemeTokens) {
        if (!style.isFullyLoaded) return
        for (layer in style.layers) {
            val id = RadrMapLayers.baseId(layer.id)
            if (id !in RadrMapLayers.TOKEN_LAYERS) continue
            val paint = MapTokenPaint.paintFor(id, tokens) ?: continue
            when (layer) {
                is BackgroundLayer -> layer.setProperties(PropertyFactory.backgroundColor(paint.color))
                is FillLayer -> layer.setProperties(
                    *listOfNotNull(
                        PropertyFactory.fillColor(paint.color),
                        PropertyFactory.fillOpacity(paint.opacity),
                        paint.strokeColor?.let { PropertyFactory.fillOutlineColor(it) },
                    ).toTypedArray(),
                )
                is LineLayer -> layer.setProperties(
                    *listOfNotNull(
                        PropertyFactory.lineColor(paint.color),
                        PropertyFactory.lineOpacity(paint.opacity),
                        paint.width?.let { PropertyFactory.lineWidth(widthValue(id, it)) },
                        paint.blur?.let { PropertyFactory.lineBlur(widthValue(id, it)) },
                    ).toTypedArray(),
                )
                is FillExtrusionLayer -> layer.setProperties(
                    PropertyFactory.fillExtrusionColor(paint.color),
                    PropertyFactory.fillExtrusionOpacity(paint.opacity),
                )
                is CircleLayer -> layer.setProperties(
                    *listOfNotNull(
                        PropertyFactory.circleColor(paint.color),
                        PropertyFactory.circleOpacity(paint.opacity),
                        paint.strokeColor?.let { PropertyFactory.circleStrokeColor(it) },
                    ).toTypedArray(),
                )
                is SymbolLayer -> layer.setProperties(
                    *listOfNotNull(
                        PropertyFactory.textColor(paint.color),
                        PropertyFactory.textOpacity(paint.opacity),
                        paint.strokeColor?.let { PropertyFactory.textHaloColor(it) },
                    ).toTypedArray(),
                )
            }
        }
    }

    fun applyOverlays(style: Style, overlays: Set<MapOverlay>) {
        if (!style.isFullyLoaded) return
        for (layer in style.layers) {
            val overlay = RadrMapLayers.overlayFor(layer.id) ?: continue
            layer.setProperties(PropertyFactory.visibility(if (overlay in overlays) Property.VISIBLE else Property.NONE))
        }
    }

    fun updateRiderImages(style: Style, accentHex: String, density: Float) {
        if (!style.isFullyLoaded) return
        style.addImage(RadrMapLayers.IMAGE_RIDER_ARROW, RiderMarkerBitmaps.arrow(accentHex, density))
        style.addImage(RadrMapLayers.IMAGE_RIDER_DOT, RiderMarkerBitmaps.dot(accentHex, density))
    }

    fun setRoute(style: Style, points: List<GeoPoint>) {
        val features = if (points.size >= 2) {
            FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(points.map { it.toPoint() })))
        } else {
            FeatureCollection.fromFeatures(emptyList())
        }
        setSource(style, RadrMapLayers.SOURCE_ROUTE, features)
    }

    fun setPoints(style: Style, sourceId: String, points: List<GeoPoint>) {
        setSource(style, sourceId, FeatureCollection.fromFeatures(points.map { Feature.fromGeometry(it.toPoint()) }))
    }

    fun setRider(style: Style, rider: RiderMarker?) {
        val features = if (rider == null) {
            FeatureCollection.fromFeatures(emptyList())
        } else {
            val feature = Feature.fromGeometry(rider.point.toPoint())
            val heading = rider.headingDegrees?.takeIf { it.isFinite() }
            feature.addBooleanProperty(RadrMapLayers.PROP_HAS_HEADING, heading != null)
            feature.addNumberProperty(RadrMapLayers.PROP_HEADING, heading ?: 0.0)
            FeatureCollection.fromFeature(feature)
        }
        setSource(style, RadrMapLayers.SOURCE_RIDER, features)
    }

    fun setRegionOutlines(style: Style, regions: List<PmtilesRegion>) {
        val features = regions.map { region -> Feature.fromGeometry(LineString.fromLngLats(region.outline.map { it.toPoint() })) }
        setSource(style, RadrMapLayers.SOURCE_PMTILES_BOUNDS, FeatureCollection.fromFeatures(features))
    }

    private fun setSource(style: Style, sourceId: String, features: FeatureCollection) {
        if (!style.isFullyLoaded) return
        style.getSourceAs<GeoJsonSource>(sourceId)?.setGeoJson(features)
    }

    private fun widthValue(id: String, value: Float): Expression =
        if (id in MapTokenPaint.ZOOM_SCALED_LAYERS) {
            Expression.interpolate(
                Expression.linear(),
                Expression.zoom(),
                *MapTokenPaint.scaledWidthStops(value).map { (zoom, width) -> Expression.stop(zoom, width) }.toTypedArray(),
            )
        } else {
            Expression.literal(value)
        }

    private fun GeoPoint.toPoint(): Point = Point.fromLngLat(longitude, latitude)
}

// Rider puck from the prototype: an accent arrow with a white rim, or a dot when heading is unknown.
internal object RiderMarkerBitmaps {
    private const val ARROW_SIZE_DP = 34f
    private const val DOT_SIZE_DP = 22f

    fun arrow(accentHex: String, density: Float): Bitmap {
        val size = (ARROW_SIZE_DP * density).toInt().coerceAtLeast(8)
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val unit = density * 1.3f
        val cx = size / 2f
        val cy = size / 2f
        // Prototype polygon 0,-10 8,8 0,3.5 -8,8, tip pointing north so icon-rotate equals the heading.
        val path = Path().apply {
            moveTo(cx, cy - 10f * unit)
            lineTo(cx + 8f * unit, cy + 8f * unit)
            lineTo(cx, cy + 3.5f * unit)
            lineTo(cx - 8f * unit, cy + 8f * unit)
            close()
        }
        canvas.drawPath(path, fillPaint(accentHex))
        canvas.drawPath(path, rimPaint(1.8f * density))
        return bitmap
    }

    fun dot(accentHex: String, density: Float): Bitmap {
        val size = (DOT_SIZE_DP * density).toInt().coerceAtLeast(8)
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val radius = 7f * density
        canvas.drawCircle(size / 2f, size / 2f, radius, fillPaint(accentHex))
        canvas.drawCircle(size / 2f, size / 2f, radius, rimPaint(2.5f * density))
        return bitmap
    }

    private fun fillPaint(hex: String) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = SidecarColors.toArgb(hex)
    }

    private fun rimPaint(strokeWidth: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        this.strokeWidth = strokeWidth
        strokeJoin = Paint.Join.ROUND
        color = android.graphics.Color.WHITE
    }
}

