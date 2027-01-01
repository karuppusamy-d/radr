package net.techbuz.ridehud.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import net.techbuz.ridehud.data.settings.MapOverlay
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.stopLetter
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeTokens
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

// Live updates on an already loaded style, so Theme Studio edits and toggles never trigger a full restyle.
internal object MapStyleRuntime {

    // Ensures RideHud's GeoJSON route, pin, and rider layers exist on an external MapLibre Style JSON URL.
    fun ensureExternalOverlayLayers(style: Style, tokens: ThemeTokens) {
        if (!style.isFullyLoaded) return
        listOf(
            RideHudMapLayers.SOURCE_ROUTE,
            RideHudMapLayers.SOURCE_SAVED_PINS,
            RideHudMapLayers.SOURCE_STOPS,
            RideHudMapLayers.SOURCE_DESTINATION,
            RideHudMapLayers.SOURCE_RESULTS,
            RideHudMapLayers.SOURCE_SELECTED,
            RideHudMapLayers.SOURCE_RIDER,
            RideHudMapLayers.SOURCE_RIDER_PINS,
        ).forEach { sourceId ->
            if (style.getSource(sourceId) == null) {
                style.addSource(GeoJsonSource(sourceId, FeatureCollection.fromFeatures(emptyList())))
            }
        }
        if (style.getLayer(RideHudMapLayers.ROUTE_GLOW) == null) {
            val glow = MapTokenPaint.paintFor(RideHudMapLayers.ROUTE_GLOW, tokens)
            style.addLayer(
                LineLayer(RideHudMapLayers.ROUTE_GLOW, RideHudMapLayers.SOURCE_ROUTE).withProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(glow?.color ?: tokens.routeGlow.color),
                    PropertyFactory.lineOpacity(glow?.opacity ?: 0.45f),
                    PropertyFactory.lineWidth(widthValue(RideHudMapLayers.ROUTE_GLOW, glow?.width ?: 10f)),
                ),
            )
        }
        fun addRoute(id: String) {
            if (style.getLayer(id) != null) return
            val core = MapTokenPaint.paintFor(id, tokens)
            style.addLayer(
                LineLayer(id, RideHudMapLayers.SOURCE_ROUTE).withProperties(
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    PropertyFactory.lineColor(core?.color ?: tokens.routeCore.color),
                    PropertyFactory.lineOpacity(core?.opacity ?: 1f),
                    PropertyFactory.lineWidth(widthValue(RideHudMapLayers.ROUTE_CORE, core?.width ?: 5f)),
                ),
            )
        }
        addRoute(RideHudMapLayers.ROUTE_CORE)
        if (style.getLayer(RideHudMapLayers.RIDER_HEADINGS) == null) {
            style.addLayer(
                iconLayer(RideHudMapLayers.RIDER_HEADINGS, RideHudMapLayers.SOURCE_RIDER_PINS, PropertyFactory.iconImage(RideHudMapLayers.IMAGE_RIDER_HEADING), Property.ICON_ANCHOR_CENTER)
                    .withProperties(
                        PropertyFactory.iconRotate(Expression.get(RideHudMapLayers.PROP_HEADING)),
                        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    )
                    .withFilter(Expression.has(RideHudMapLayers.PROP_HEADING)),
            )
        }
        if (style.getLayer(RideHudMapLayers.RIDER_PINS) == null) {
            val image = Expression.get(RideHudMapLayers.PROP_IMAGE)
            style.addLayer(
                iconLayer(RideHudMapLayers.RIDER_PINS, RideHudMapLayers.SOURCE_RIDER_PINS, PropertyFactory.iconImage(image), Property.ICON_ANCHOR_BOTTOM_LEFT)
                    .withProperties(PropertyFactory.iconOffset(arrayOf(-RiderPinBitmaps.PLACE_DP, RiderPinBitmaps.PLACE_DP))),
            )
        }
        addRoute(RideHudMapLayers.ROUTE_OVER_PINS)
        style.getLayer(RideHudMapLayers.ROUTE_OVER_PINS)?.setProperties(PropertyFactory.visibility(Property.NONE))
        if (style.getLayer(RideHudMapLayers.SAVED_PINS) == null) {
            style.addLayer(
                CircleLayer(RideHudMapLayers.SAVED_PINS, RideHudMapLayers.SOURCE_SAVED_PINS).withProperties(
                    PropertyFactory.circleRadius(5.5f),
                    PropertyFactory.circleColor(tokens.hudAccent),
                    PropertyFactory.circleStrokeColor(MapTokenPaint.MARKER_STROKE),
                    PropertyFactory.circleStrokeWidth(1.5f),
                ),
            )
        }
        if (style.getLayer(RideHudMapLayers.STOP_PINS) == null) {
            style.addLayer(
                CircleLayer(RideHudMapLayers.STOP_PINS, RideHudMapLayers.SOURCE_STOPS).withProperties(
                    PropertyFactory.circleRadius(10f),
                    PropertyFactory.circleColor(MapTokenPaint.MARKER_STROKE),
                    PropertyFactory.circleStrokeColor(tokens.hudAccent),
                    PropertyFactory.circleStrokeWidth(2.5f),
                ),
            )
        }
        if (style.getLayer(RideHudMapLayers.STOP_LETTERS) == null) {
            val image = Expression.concat(Expression.literal(RideHudMapLayers.IMAGE_STOP_LETTER_PREFIX), Expression.get(RideHudMapLayers.PROP_LETTER))
            style.addLayer(iconLayer(RideHudMapLayers.STOP_LETTERS, RideHudMapLayers.SOURCE_STOPS, PropertyFactory.iconImage(image), Property.ICON_ANCHOR_CENTER))
        }
        if (style.getLayer(RideHudMapLayers.DESTINATION_PIN) == null) {
            style.addLayer(
                CircleLayer(RideHudMapLayers.DESTINATION_PIN, RideHudMapLayers.SOURCE_DESTINATION).withProperties(
                    PropertyFactory.circleRadius(8f),
                    PropertyFactory.circleColor(tokens.hudAccent),
                    PropertyFactory.circleStrokeColor(MapTokenPaint.MARKER_STROKE),
                    PropertyFactory.circleStrokeWidth(2.5f),
                ),
            )
        }
        if (style.getLayer(RideHudMapLayers.RESULT_PINS) == null) {
            style.addLayer(
                CircleLayer(RideHudMapLayers.RESULT_PINS, RideHudMapLayers.SOURCE_RESULTS).withProperties(
                    PropertyFactory.circleRadius(8f),
                    PropertyFactory.circleColor(tokens.hudAccent),
                    PropertyFactory.circleStrokeColor(MapTokenPaint.MARKER_STROKE),
                    PropertyFactory.circleStrokeWidth(2.5f),
                ),
            )
        }
        if (style.getLayer(RideHudMapLayers.SELECTED_PIN) == null) {
            style.addLayer(iconLayer(RideHudMapLayers.SELECTED_PIN, RideHudMapLayers.SOURCE_SELECTED, PropertyFactory.iconImage(RideHudMapLayers.IMAGE_SELECTED), Property.ICON_ANCHOR_BOTTOM))
        }
        if (style.getLayer(RideHudMapLayers.RIDER_HALO) == null) {
            style.addLayer(
                CircleLayer(RideHudMapLayers.RIDER_HALO, RideHudMapLayers.SOURCE_RIDER).withProperties(
                    PropertyFactory.circleRadius(15f),
                    PropertyFactory.circleColor(tokens.hudAccent),
                    PropertyFactory.circleOpacity(MapTokenPaint.RIDER_HALO_OPACITY),
                ),
            )
        }
        if (style.getLayer(RideHudMapLayers.RIDER) == null) {
            style.addLayer(
                SymbolLayer(RideHudMapLayers.RIDER, RideHudMapLayers.SOURCE_RIDER).withProperties(
                    PropertyFactory.iconImage(
                        Expression.switchCase(
                            Expression.eq(Expression.get(RideHudMapLayers.PROP_HAS_HEADING), Expression.literal(true)),
                            Expression.literal(RideHudMapLayers.IMAGE_RIDER_ARROW),
                            Expression.literal(RideHudMapLayers.IMAGE_RIDER_DOT),
                        ),
                    ),
                    PropertyFactory.iconRotate(Expression.coalesce(Expression.get(RideHudMapLayers.PROP_HEADING), Expression.literal(0f))),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
    }

    // A fixed image must be given by its name. MapLibre drops one that comes as Expression.literal and draws nothing.
    private fun iconLayer(id: String, source: String, image: PropertyValue<*>, anchor: String) = SymbolLayer(id, source).withProperties(
        image,
        PropertyFactory.iconAnchor(anchor),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true),
    )

    fun applyTokens(style: Style, tokens: ThemeTokens) {
        if (!style.isFullyLoaded) return
        for (layer in style.layers) {
            val id = RideHudMapLayers.baseId(layer.id)
            if (id !in RideHudMapLayers.TOKEN_LAYERS) continue
            val paint = MapTokenPaint.paintFor(layer.id, tokens) ?: continue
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
            val shown = RideHudMapLayers.isShown(layer.id, overlays) ?: continue
            layer.setProperties(PropertyFactory.visibility(if (shown) Property.VISIBLE else Property.NONE))
        }
    }

    fun updateMarkerImages(style: Style, accentHex: String, density: Float) {
        if (!style.isFullyLoaded) return
        RiderMarkerBitmaps.all(accentHex, density).forEach { (id, bitmap) -> style.addImage(id, bitmap) }
    }

    fun setStops(style: Style, stops: List<GeoPoint>) {
        val features = stops.mapIndexed { i, stop ->
            Feature.fromGeometry(stop.toPoint()).apply { addStringProperty(RideHudMapLayers.PROP_LETTER, stopLetter(i)) }
        }
        setSource(style, RideHudMapLayers.SOURCE_STOPS, FeatureCollection.fromFeatures(features))
    }

    fun setRoute(style: Style, points: List<GeoPoint>) {
        val features = if (points.size >= 2) {
            FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(points.map { it.toPoint() })))
        } else {
            FeatureCollection.fromFeatures(emptyList())
        }
        setSource(style, RideHudMapLayers.SOURCE_ROUTE, features)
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
            feature.addBooleanProperty(RideHudMapLayers.PROP_HAS_HEADING, heading != null)
            feature.addNumberProperty(RideHudMapLayers.PROP_HEADING, heading ?: 0.0)
            FeatureCollection.fromFeature(feature)
        }
        setSource(style, RideHudMapLayers.SOURCE_RIDER, features)
    }

    fun setRegionOutlines(style: Style, regions: List<PmtilesRegion>) {
        val features = regions.map { region -> Feature.fromGeometry(LineString.fromLngLats(region.outline.map { it.toPoint() })) }
        setSource(style, RideHudMapLayers.SOURCE_PMTILES_BOUNDS, FeatureCollection.fromFeatures(features))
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
    private const val LETTER_SIZE_DP = 20f
    private const val PLACE_DOT_SIZE_DP = 11f
    private const val PIN_WIDTH_DP = 30f
    private const val PIN_HEIGHT_DP = 40f
    private const val PIN_COLOR = "#DC2626"

    // Letters are drawn here rather than as map text, because a rider's own basemap may bring no font.
    fun all(accentHex: String, density: Float): Map<String, Bitmap> = buildMap {
        put(RideHudMapLayers.IMAGE_RIDER_ARROW, arrow(accentHex, density))
        put(RideHudMapLayers.IMAGE_RIDER_DOT, dot(accentHex, density))
        put(RideHudMapLayers.IMAGE_PLACE_DOT, placeDot(density))
        put(RideHudMapLayers.IMAGE_SELECTED, selectedPin(density))
        repeat(MAX_STOPS) { i -> put(RideHudMapLayers.imageForStop(stopLetter(i)), letter(stopLetter(i), accentHex, density)) }
    }

    private fun letter(text: String, accentHex: String, density: Float): Bitmap {
        val size = (LETTER_SIZE_DP * density).toInt().coerceAtLeast(8)
        val bitmap = createBitmap(size, size)
        val paint = fillPaint(accentHex).apply {
            textSize = 13f * density
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        Canvas(bitmap).drawText(text, size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
        return bitmap
    }

    private fun placeDot(density: Float): Bitmap {
        val size = (PLACE_DOT_SIZE_DP * density).toInt().coerceAtLeast(4)
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val radius = size / 2f - 1.5f * density
        canvas.drawCircle(size / 2f, size / 2f, radius, fillPaint(MapTokenPaint.POI_DEFAULT_COLOR))
        canvas.drawCircle(size / 2f, size / 2f, radius, rimPaint(1.5f * density).apply { color = SidecarColors.toArgb(MapTokenPaint.POI_FILL) })
        return bitmap
    }

    // Red like the destination of every map app, with the tip at the bottom centre where the icon is anchored.
    private fun selectedPin(density: Float): Bitmap {
        val width = (PIN_WIDTH_DP * density).toInt().coerceAtLeast(8)
        val height = (PIN_HEIGHT_DP * density).toInt().coerceAtLeast(12)
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val inset = 2f * density
        val cx = width / 2f
        val radius = cx - inset
        val path = Path().apply {
            moveTo(cx, height - inset)
            cubicTo(cx - radius * 0.25f, height * 0.72f, inset, height * 0.6f, inset, inset + radius)
            arcTo(inset, inset, width - inset, inset + 2 * radius, 180f, 180f, false)
            cubicTo(width - inset, height * 0.6f, cx + radius * 0.25f, height * 0.72f, cx, height - inset)
            close()
        }
        canvas.drawPath(path, fillPaint(PIN_COLOR))
        canvas.drawPath(path, rimPaint(2f * density))
        canvas.drawCircle(cx, inset + radius, radius * 0.36f, fillPaint("#FFFFFF"))
        return bitmap
    }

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

