package com.toxon.dashboard.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.toxon.dashboard.state.MapStyleOption
import com.toxon.protocol.TelemetryPacket
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleOpacity
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * MapLibre camera padding (in px) derived from the measured top/bottom HUD heights so the
 * vehicle puck rests at 1/3 up from the bottom HUD inside the unobstructed map band.
 */
data class MapHudInsets(
    val topPx: Int = 0,
    val bottomPx: Int = 0,
)

/**
 * Live MapLibre GL vector map slot rendered inside [MapTurnCard].
 *
 * Streams phone-reported GPS fixes, heading, breadcrumb trail, highlighted route road, and
 * active current-road highlight (enabled once a route to the destination has been received).
 */
@Composable
fun MapLibreNavigationBackground(
    navigation: TelemetryPacket.NavigationState,
    mapStyle: MapStyleOption,
    followCamera: Boolean,
    onFollowCameraChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    hudInsets: MapHudInsets = MapHudInsets(),
) {
    if (LocalInspectionMode.current) {
        PreviewMapGrid(modifier = modifier)
        return
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentFollowChanged by rememberUpdatedState(onFollowCameraChanged)
    val currentNavigation by rememberUpdatedState(navigation)

    var mapInstance by remember { mutableStateOf<MapLibreMap?>(null) }
    var activeStyle by remember { mutableStateOf<Style?>(null) }
    var usingOfflineFallback by remember { mutableStateOf(false) }
    var hasMovedToInitialFix by remember { mutableStateOf(false) }
    var isNetworkOnline by remember { mutableStateOf(hasInternetCapability(context.applicationContext)) }

    val trailPoints = remember { mutableStateListOf<Point>() }
    val puckMotion = remember { PuckMotionState() }
    val arrowBitmap = remember { createNavigationArrowBitmap() }
    val facingConeBitmap = remember { createFacingConeBitmap() }
    val decodedRoutePoints = remember(navigation.routePolyline) {
        RoutePolylineCodec.decode(navigation.routePolyline)
    }

    val mapView = remember {
        Log.i(TAG, "Initializing MapLibre instance and MapView (online=$isNetworkOnline)")
        MapLibre.getInstance(context.applicationContext)
        MapLibre.setConnected(isNetworkOnline)
        HttpRequestUtil.setPrintRequestUrlOnFailure(true)
        val options = MapLibreMapOptions.createFromAttributes(context)
            .textureMode(true)
        MapView(context, options).apply {
            onCreate(null)
            addOnDidFailLoadingMapListener { error ->
                Log.w(TAG, "MapLibre failed loading remote style ($error); falling back to offline style")
                val map = mapInstance ?: return@addOnDidFailLoadingMapListener
                if (!usingOfflineFallback) {
                    usingOfflineFallback = true
                    map.setStyle(Style.Builder().fromJson(OFFLINE_DARK_STYLE_JSON)) { loadedStyle ->
                        ensureNavigationLayers(loadedStyle, arrowBitmap, facingConeBitmap)
                        activeStyle = loadedStyle
                        val routePts = RoutePolylineCodec.decode(currentNavigation.routePolyline)
                        updateRouteAndTrailGeoJson(loadedStyle, currentNavigation, trailPoints, routePts)
                        updateVehicleGeoJson(
                            style = loadedStyle,
                            lat = puckMotion.displayLat ?: currentNavigation.latitude,
                            lon = puckMotion.displayLon ?: currentNavigation.longitude,
                            bearingDeg = puckMotion.displayBearing ?: currentNavigation.bearingDeg ?: currentNavigation.compassBearingDeg,
                            compassBearingDeg = puckMotion.displayCompass ?: currentNavigation.compassBearingDeg ?: currentNavigation.bearingDeg,
                        )
                    }
                }
            }
            getMapAsync { map ->
                map.uiSettings.apply {
                    isCompassEnabled = false
                    isLogoEnabled = false
                    isAttributionEnabled = true
                    attributionGravity = Gravity.CENTER_VERTICAL or Gravity.END
                    setAttributionTintColor(0xFF64748B.toInt())
                    setAttributionMargins(0, 0, 12, 0)
                    isScrollGesturesEnabled = true
                    isZoomGesturesEnabled = true
                    isRotateGesturesEnabled = true
                    isTiltGesturesEnabled = true
                }
                map.addOnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                        currentFollowChanged(false)
                    }
                }
                mapInstance = map
            }
        }
    }

    // Track modern ConnectivityManager state because MapLibre's internal ConnectivityReceiver
    // relies on deprecated NetworkInfo and can report false on Android 14-16 devices.
    DisposableEffect(context) {
        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val updateConnectivity: () -> Unit = {
            val online = hasInternetCapability(appContext)
            mainHandler.post {
                isNetworkOnline = online
                MapLibre.setConnected(online)
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = updateConnectivity()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = updateConnectivity()
            override fun onLost(network: Network) = updateConnectivity()
        }
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
        onDispose {
            runCatching { cm?.unregisterNetworkCallback(callback) }
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        var destroyed = false
        val observer = LifecycleEventObserver { _, event ->
            if (destroyed) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> {
                    destroyed = true
                    mapView.onDestroy()
                }
                else -> Unit
            }
        }
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            mapView.onStart()
        }
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            mapView.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!destroyed) {
                destroyed = true
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    mapView.onPause()
                }
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    mapView.onStop()
                }
                mapView.onDestroy()
            }
            arrowBitmap.recycle()
            facingConeBitmap.recycle()
        }
    }

    // Load offline dark base immediately so MapLibre never paints its blank white default canvas,
    // then pre-fetch the selected remote style JSON off-thread before switching styles.
    LaunchedEffect(mapInstance, mapStyle, isNetworkOnline) {
        val map = mapInstance ?: return@LaunchedEffect
        MapLibre.setConnected(isNetworkOnline)

        if (activeStyle == null) {
            usingOfflineFallback = true
            map.setStyle(Style.Builder().fromJson(OFFLINE_DARK_STYLE_JSON)) { loadedStyle ->
                ensureNavigationLayers(loadedStyle, arrowBitmap, facingConeBitmap)
                activeStyle = loadedStyle
                val routePts = RoutePolylineCodec.decode(currentNavigation.routePolyline)
                updateRouteAndTrailGeoJson(loadedStyle, currentNavigation, trailPoints, routePts)
                updateVehicleGeoJson(
                    style = loadedStyle,
                    lat = puckMotion.displayLat ?: currentNavigation.latitude,
                    lon = puckMotion.displayLon ?: currentNavigation.longitude,
                    bearingDeg = puckMotion.displayBearing ?: currentNavigation.bearingDeg ?: currentNavigation.compassBearingDeg,
                    compassBearingDeg = puckMotion.displayCompass ?: currentNavigation.compassBearingDeg ?: currentNavigation.bearingDeg,
                )
            }
        }

        if (!isNetworkOnline) {
            return@LaunchedEffect
        }

        val fetchUri = MapStyleThemeAdapter.resolveStyleFetchUri(mapStyle)
        val rawStyleJson = fetchRemoteStyleJson(fetchUri)
        if (rawStyleJson != null) {
            val themedStyleJson = MapStyleThemeAdapter.adaptStyleJsonForTheme(rawStyleJson, mapStyle)
            usingOfflineFallback = false
            map.setStyle(Style.Builder().fromJson(themedStyleJson)) { loadedStyle ->
                Log.i(TAG, "Loaded remote MapLibre style: ${mapStyle.label} ($fetchUri, layers=${loadedStyle.layers.size})")
                ensureNavigationLayers(loadedStyle, arrowBitmap, facingConeBitmap)
                activeStyle = loadedStyle
                val routePts = RoutePolylineCodec.decode(currentNavigation.routePolyline)
                updateRouteAndTrailGeoJson(loadedStyle, currentNavigation, trailPoints, routePts)
                updateVehicleGeoJson(
                    style = loadedStyle,
                    lat = puckMotion.displayLat ?: currentNavigation.latitude,
                    lon = puckMotion.displayLon ?: currentNavigation.longitude,
                    bearingDeg = puckMotion.displayBearing ?: currentNavigation.bearingDeg ?: currentNavigation.compassBearingDeg,
                    compassBearingDeg = puckMotion.displayCompass ?: currentNavigation.compassBearingDeg ?: currentNavigation.bearingDeg,
                )
            }
        } else {
            Log.w(TAG, "Remote style fetch unavailable for $fetchUri; keeping offline dark style")
        }
    }

    // Smooth 60fps interpolation for vehicle puck position, arrow bearing, and compass facing cone
    LaunchedEffect(
        activeStyle,
        navigation.latitude,
        navigation.longitude,
        navigation.bearingDeg,
        navigation.compassBearingDeg,
    ) {
        val style = activeStyle ?: return@LaunchedEffect
        val targetLat = navigation.latitude
        val targetLon = navigation.longitude
        if (targetLat == null || targetLon == null) {
            puckMotion.clearPosition()
            updateVehicleGeoJson(style, null, null, null, null)
            return@LaunchedEffect
        }

        val targetBearing = navigation.bearingDeg ?: navigation.compassBearingDeg
        val targetCompass = navigation.compassBearingDeg ?: navigation.bearingDeg

        val startLat = puckMotion.displayLat
        val startLon = puckMotion.displayLon
        if (startLat == null || startLon == null || haversineMeters(startLat, startLon, targetLat, targetLon) > SNAP_DISTANCE_METERS) {
            puckMotion.displayLat = targetLat
            puckMotion.displayLon = targetLon
            puckMotion.displayBearing = targetBearing
            puckMotion.displayCompass = targetCompass
            updateVehicleGeoJson(style, targetLat, targetLon, targetBearing, targetCompass)
            return@LaunchedEffect
        }

        val startBearing = puckMotion.displayBearing
        val startCompass = puckMotion.displayCompass
        var firstFrameNanos = -1L
        while (true) {
            val finished = withFrameNanos { frameNanos ->
                if (firstFrameNanos < 0L) firstFrameNanos = frameNanos
                val rawT = ((frameNanos - firstFrameNanos) / (PUCK_INTERPOLATION_MS * 1_000_000.0))
                    .coerceIn(0.0, 1.0)
                val curLat = startLat + (targetLat - startLat) * rawT
                val curLon = startLon + (targetLon - startLon) * rawT
                val curBearing = interpolateAngle(startBearing, targetBearing, rawT.toFloat())
                val curCompass = interpolateAngle(startCompass, targetCompass, rawT.toFloat())

                puckMotion.displayLat = curLat
                puckMotion.displayLon = curLon
                puckMotion.displayBearing = curBearing
                puckMotion.displayCompass = curCompass
                updateVehicleGeoJson(style, curLat, curLon, curBearing, curCompass)
                rawT >= 1.0
            }
            if (finished) break
        }
    }

    // Update breadcrumb trail, highlighted route road, current road segment, and camera follow
    LaunchedEffect(
        mapInstance,
        activeStyle,
        navigation.latitude,
        navigation.longitude,
        navigation.bearingDeg,
        navigation.compassBearingDeg,
        navigation.speedMps,
        navigation.hasActiveRoute,
        navigation.routePolyline,
        followCamera,
        hudInsets,
    ) {
        val lat = navigation.latitude
        val lon = navigation.longitude
        if (lat != null && lon != null) {
            val newPoint = Point.fromLngLat(lon, lat)
            val lastPoint = trailPoints.lastOrNull()
            if (lastPoint == null || haversineMeters(lastPoint.latitude(), lastPoint.longitude(), lat, lon) >= MIN_TRAIL_STEP_METERS) {
                trailPoints.add(newPoint)
                if (trailPoints.size > MAX_TRAIL_POINTS) {
                    trailPoints.removeAt(0)
                }
            }
        }

        activeStyle?.let { style ->
            updateRouteAndTrailGeoJson(style, navigation, trailPoints, decodedRoutePoints)
        }

        val map = mapInstance
        if (map != null && followCamera && lat != null && lon != null) {
            val speedKmh = (navigation.speedMps ?: 0f) * 3.6f
            val targetZoom = when {
                speedKmh > 80f -> 14.5
                speedKmh > 45f -> 15.5
                else -> 16.5
            }
            val targetTilt = if (navigation.hasActiveRoute || speedKmh > 6f) 42.0 else 28.0
            val targetBearing = (navigation.bearingDeg ?: navigation.compassBearingDeg)?.toDouble() ?: 0.0

            val shouldMoveCamera = !hasMovedToInitialFix ||
                puckMotion.shouldUpdateCamera(lat, lon, targetBearing, targetZoom, targetTilt, hudInsets)

            if (shouldMoveCamera) {
                // Padding shifts the camera's projection centre so the puck lands in the middle of
                // the clear area between the top and bottom HUD blocks.
                val camera = CameraPosition.Builder()
                    .target(LatLng(lat, lon))
                    .zoom(targetZoom)
                    .tilt(targetTilt)
                    .bearing(targetBearing)
                    .padding(0.0, hudInsets.topPx.toDouble(), 0.0, hudInsets.bottomPx.toDouble())
                    .build()
                val update = CameraUpdateFactory.newCameraPosition(camera)
                puckMotion.recordCamera(lat, lon, targetBearing, targetZoom, targetTilt, hudInsets)
                if (!hasMovedToInitialFix) {
                    hasMovedToInitialFix = true
                    map.moveCamera(update)
                } else {
                    map.animateCamera(update, CAMERA_ANIMATION_MS)
                }
            }
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier
            .fillMaxSize()
            .background(DashboardPalette.Canvas),
    )
}

@Composable
private fun PreviewMapGrid(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0A1220)),
    ) {
        ComposeCanvas(modifier = Modifier.fillMaxSize()) {
            val gridStep = 48.dp.toPx()
            val gridColor = Color(0xFF1A2840)
            var x = 0f
            while (x < size.width) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += gridStep
            }
            var y = 0f
            while (y < size.height) {
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += gridStep
            }
            // Mock highlighted route line in preview
            drawLine(
                color = Color(0xFF0284C7),
                start = Offset(size.width * 0.48f, size.height),
                end = Offset(size.width * 0.56f, size.height * 0.42f),
                strokeWidth = 12f,
            )
            drawLine(
                color = Color(0xFF34D399),
                start = Offset(size.width * 0.50f, size.height * 0.80f),
                end = Offset(size.width * 0.525f, size.height * 0.60f),
                strokeWidth = 10f,
            )
            drawCircle(
                color = Color(0xFF38BDF8),
                radius = 12f,
                center = Offset(size.width * 0.52f, size.height * 0.62f),
            )
        }
    }
}

private fun ensureNavigationLayers(style: Style, arrowBitmap: Bitmap, facingConeBitmap: Bitmap) {
    if (style.getImage(VEHICLE_ARROW_IMAGE_ID) == null) {
        style.addImage(VEHICLE_ARROW_IMAGE_ID, arrowBitmap)
    }
    if (style.getImage(FACING_CONE_IMAGE_ID) == null) {
        style.addImage(FACING_CONE_IMAGE_ID, facingConeBitmap)
    }

    val labelAnchorId = findLabelAnchorLayerId(style)

    ensureSource(style, TRAIL_SOURCE_ID)
    ensureSource(style, ROUTE_PASSED_SOURCE_ID)
    ensureSource(style, ROUTE_REMAINING_SOURCE_ID)
    ensureSource(style, CURRENT_ROAD_SOURCE_ID)
    ensureSource(style, DESTINATION_SOURCE_ID)
    ensureSource(style, VEHICLE_SOURCE_ID)

    addRouteLayer(
        style = style,
        belowLayerId = labelAnchorId,
        layer = LineLayer(TRAIL_LAYER_ID, TRAIL_SOURCE_ID).withProperties(
            lineColor("#38BDF8"),
            lineWidth(4.0f),
            lineOpacity(0.55f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )

    addRouteLayer(
        style = style,
        belowLayerId = labelAnchorId,
        layer = LineLayer(ROUTE_PASSED_LAYER_ID, ROUTE_PASSED_SOURCE_ID).withProperties(
            lineColor("#476B94"),
            lineWidth(5.5f),
            lineOpacity(0.55f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )

    addRouteLayer(
        style = style,
        belowLayerId = labelAnchorId,
        layer = LineLayer(ROUTE_CASING_LAYER_ID, ROUTE_REMAINING_SOURCE_ID).withProperties(
            lineColor("#0C4A6E"),
            lineWidth(12.0f),
            lineOpacity(0.95f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )

    addRouteLayer(
        style = style,
        belowLayerId = labelAnchorId,
        layer = LineLayer(ROUTE_LAYER_ID, ROUTE_REMAINING_SOURCE_ID).withProperties(
            lineColor("#38BDF8"),
            lineWidth(7.5f),
            lineOpacity(0.98f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )

    // Current active road highlight (enabled strictly when a destination route has been received)
    addRouteLayer(
        style = style,
        belowLayerId = labelAnchorId,
        layer = LineLayer(CURRENT_ROAD_GLOW_LAYER_ID, CURRENT_ROAD_SOURCE_ID).withProperties(
            lineColor("#22D3EE"),
            lineWidth(15.0f),
            lineOpacity(0.38f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND),
            visibility(Property.NONE),
        ),
    )

    addRouteLayer(
        style = style,
        belowLayerId = labelAnchorId,
        layer = LineLayer(CURRENT_ROAD_LAYER_ID, CURRENT_ROAD_SOURCE_ID).withProperties(
            lineColor("#34D399"),
            lineWidth(8.5f),
            lineOpacity(1.0f),
            lineCap(Property.LINE_CAP_ROUND),
            lineJoin(Property.LINE_JOIN_ROUND),
            visibility(Property.NONE),
        ),
    )

    if (style.getLayer(DESTINATION_HALO_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(DESTINATION_HALO_LAYER_ID, DESTINATION_SOURCE_ID).withProperties(
                circleRadius(14f),
                circleColor("#22C55E"),
                circleOpacity(0.28f),
                visibility(Property.NONE),
            ),
        )
    }
    if (style.getLayer(DESTINATION_PIN_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(DESTINATION_PIN_LAYER_ID, DESTINATION_SOURCE_ID).withProperties(
                circleRadius(7f),
                circleColor("#22C55E"),
                circleStrokeWidth(2.5f),
                circleStrokeColor("#F8FAFC"),
                visibility(Property.NONE),
            ),
        )
    }

    if (style.getLayer(VEHICLE_FACING_CONE_LAYER_ID) == null) {
        style.addLayer(
            SymbolLayer(VEHICLE_FACING_CONE_LAYER_ID, VEHICLE_SOURCE_ID)
                .withProperties(
                    iconImage(FACING_CONE_IMAGE_ID),
                    iconSize(1.0f),
                    iconRotate(Expression.get(PROP_COMPASS_BEARING)),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                )
                .withFilter(Expression.eq(Expression.get(PROP_HAS_COMPASS), Expression.literal(true))),
        )
    }
    if (style.getLayer(VEHICLE_HALO_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(VEHICLE_HALO_LAYER_ID, VEHICLE_SOURCE_ID).withProperties(
                circleRadius(16f),
                circleColor("#38BDF8"),
                circleOpacity(0.28f),
            ),
        )
    }
    if (style.getLayer(VEHICLE_DOT_LAYER_ID) == null) {
        style.addLayer(
            CircleLayer(VEHICLE_DOT_LAYER_ID, VEHICLE_SOURCE_ID)
                .withProperties(
                    circleRadius(7.5f),
                    circleColor("#38BDF8"),
                    circleStrokeWidth(2.5f),
                    circleStrokeColor("#F8FAFC"),
                )
                .withFilter(Expression.neq(Expression.get(PROP_HAS_BEARING), Expression.literal(true))),
        )
    }
    if (style.getLayer(VEHICLE_ARROW_LAYER_ID) == null) {
        style.addLayer(
            SymbolLayer(VEHICLE_ARROW_LAYER_ID, VEHICLE_SOURCE_ID)
                .withProperties(
                    iconImage(VEHICLE_ARROW_IMAGE_ID),
                    iconSize(0.9f),
                    iconRotate(Expression.get(PROP_BEARING)),
                    iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    iconAllowOverlap(true),
                    iconIgnorePlacement(true),
                )
                .withFilter(Expression.eq(Expression.get(PROP_HAS_BEARING), Expression.literal(true))),
        )
    }
}

private fun ensureSource(style: Style, sourceId: String) {
    if (style.getSource(sourceId) == null) {
        style.addSource(GeoJsonSource(sourceId))
    }
}

private fun addRouteLayer(style: Style, belowLayerId: String?, layer: Layer) {
    if (style.getLayer(layer.id) != null) return
    if (belowLayerId != null) {
        style.addLayerBelow(layer, belowLayerId)
    } else {
        style.addLayer(layer)
    }
}

private fun findLabelAnchorLayerId(style: Style): String? =
    style.layers.firstOrNull { layer ->
        layer is SymbolLayer && (
            layer.id.startsWith("highway-name") ||
                layer.id.startsWith("label_") ||
                layer.id.startsWith("place_") ||
                layer.id.startsWith("poi")
            )
    }?.id

private fun updateRouteAndTrailGeoJson(
    style: Style,
    navigation: TelemetryPacket.NavigationState,
    trailPoints: List<Point>,
    decodedRoutePoints: List<RouteGeoPoint>,
) {
    val hasReceivedRoute = navigation.routePolyline.isNotBlank() && decodedRoutePoints.size >= 2

    val trailSource = style.getSourceAs<GeoJsonSource>(TRAIL_SOURCE_ID)
    if (trailSource != null) {
        if (!hasReceivedRoute && trailPoints.size >= 2) {
            trailSource.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(trailPoints)))
        } else {
            trailSource.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        }
    }

    val passedSource = style.getSourceAs<GeoJsonSource>(ROUTE_PASSED_SOURCE_ID)
    val remainingSource = style.getSourceAs<GeoJsonSource>(ROUTE_REMAINING_SOURCE_ID)
    val currentRoadSource = style.getSourceAs<GeoJsonSource>(CURRENT_ROAD_SOURCE_ID)
    val currentRoadVisibility = if (hasReceivedRoute) Property.VISIBLE else Property.NONE

    style.getLayer(CURRENT_ROAD_GLOW_LAYER_ID)?.setProperties(visibility(currentRoadVisibility))
    style.getLayer(CURRENT_ROAD_LAYER_ID)?.setProperties(visibility(currentRoadVisibility))
    style.getLayer(DESTINATION_HALO_LAYER_ID)?.setProperties(visibility(currentRoadVisibility))
    style.getLayer(DESTINATION_PIN_LAYER_ID)?.setProperties(visibility(currentRoadVisibility))

    val destinationSource = style.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE_ID)
    if (hasReceivedRoute) {
        val slices = RoutePolylineCodec.sliceForVehicle(
            points = decodedRoutePoints,
            vehicleLat = navigation.latitude,
            vehicleLon = navigation.longitude,
        )
        setLineSource(passedSource, slices.passedPoints)
        setLineSource(remainingSource, slices.remainingPoints)
        setLineSource(currentRoadSource, slices.currentRoadPoints)
        val endPt = decodedRoutePoints.last()
        destinationSource?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(endPt.longitude, endPt.latitude)))
    } else {
        passedSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        remainingSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        currentRoadSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        destinationSource?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }
}

private fun updateVehicleGeoJson(
    style: Style,
    lat: Double?,
    lon: Double?,
    bearingDeg: Float?,
    compassBearingDeg: Float?,
) {
    val vehicleSource = style.getSourceAs<GeoJsonSource>(VEHICLE_SOURCE_ID) ?: return
    if (lat != null && lon != null) {
        val feature = Feature.fromGeometry(Point.fromLngLat(lon, lat))
        val effectiveCompass = compassBearingDeg ?: bearingDeg
        feature.addBooleanProperty(PROP_HAS_BEARING, bearingDeg != null)
        feature.addNumberProperty(PROP_BEARING, bearingDeg?.toDouble() ?: 0.0)
        feature.addBooleanProperty(PROP_HAS_COMPASS, effectiveCompass != null)
        feature.addNumberProperty(PROP_COMPASS_BEARING, effectiveCompass?.toDouble() ?: 0.0)
        vehicleSource.setGeoJson(feature)
    } else {
        vehicleSource.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }
}

private fun setLineSource(source: GeoJsonSource?, points: List<RouteGeoPoint>) {
    if (source == null) return
    if (points.size >= 2) {
        val line = LineString.fromLngLats(points.map { Point.fromLngLat(it.longitude, it.latitude) })
        source.setGeoJson(Feature.fromGeometry(line))
    } else {
        source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }
}

private fun createNavigationArrowBitmap(): Bitmap {
    val size = 64
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)

    val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#04131C".toColorInt()
        style = Paint.Style.FILL
    }
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#38BDF8".toColorInt()
        style = Paint.Style.FILL
    }

    val outerPath = Path().apply {
        moveTo(size * 0.5f, size * 0.06f)
        lineTo(size * 0.88f, size * 0.86f)
        lineTo(size * 0.5f, size * 0.68f)
        lineTo(size * 0.12f, size * 0.86f)
        close()
    }
    val innerPath = Path().apply {
        moveTo(size * 0.5f, size * 0.14f)
        lineTo(size * 0.80f, size * 0.79f)
        lineTo(size * 0.5f, size * 0.63f)
        lineTo(size * 0.20f, size * 0.79f)
        close()
    }

    canvas.drawPath(outerPath, outlinePaint)
    canvas.drawPath(innerPath, fillPaint)
    return bitmap
}

private fun createFacingConeBitmap(): Bitmap {
    val size = 144
    val center = size * 0.5f
    val radius = size * 0.48f
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)

    val shader = RadialGradient(
        center,
        center,
        radius,
        intArrayOf(
            "#8838BDF8".toColorInt(),
            "#3638BDF8".toColorInt(),
            "#0038BDF8".toColorInt(),
        ),
        floatArrayOf(0f, 0.45f, 1f),
        Shader.TileMode.CLAMP,
    )
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.shader = shader
    }
    val oval = RectF(center - radius, center - radius, center + radius, center + radius)
    // -90 deg is top/North; sweep +-36 deg for a crisp forward field-of-view beam
    canvas.drawArc(oval, -126f, 72f, true, paint)
    return bitmap
}

private class PuckMotionState {
    var displayLat: Double? = null
    var displayLon: Double? = null
    var displayBearing: Float? = null
    var displayCompass: Float? = null

    private var lastCameraLat: Double? = null
    private var lastCameraLon: Double? = null
    private var lastCameraBearing: Double? = null
    private var lastCameraZoom: Double? = null
    private var lastCameraTilt: Double? = null
    private var lastCameraInsets: MapHudInsets? = null

    fun clearPosition() {
        displayLat = null
        displayLon = null
        displayBearing = null
        displayCompass = null
    }

    fun shouldUpdateCamera(
        lat: Double,
        lon: Double,
        bearing: Double,
        zoom: Double,
        tilt: Double,
        insets: MapHudInsets,
    ): Boolean {
        val prevLat = lastCameraLat ?: return true
        val prevLon = lastCameraLon ?: return true
        val prevBearing = lastCameraBearing ?: return true
        val prevZoom = lastCameraZoom ?: return true
        val prevTilt = lastCameraTilt ?: return true
        if (lastCameraInsets != insets) return true

        val moved = haversineMeters(prevLat, prevLon, lat, lon)
        val bearingDelta = abs(((bearing - prevBearing + 540.0) % 360.0) - 180.0)
        return moved >= 0.4 ||
            bearingDelta >= 1.5 ||
            abs(zoom - prevZoom) >= 0.1 ||
            abs(tilt - prevTilt) >= 1.0
    }

    fun recordCamera(
        lat: Double,
        lon: Double,
        bearing: Double,
        zoom: Double,
        tilt: Double,
        insets: MapHudInsets,
    ) {
        lastCameraLat = lat
        lastCameraLon = lon
        lastCameraBearing = bearing
        lastCameraZoom = zoom
        lastCameraTilt = tilt
        lastCameraInsets = insets
    }
}

private fun interpolateAngle(startDeg: Float?, targetDeg: Float?, fraction: Float): Float? {
    val target = targetDeg ?: return null
    val start = startDeg ?: return target
    val delta = ((target - start + 540f) % 360f) - 180f
    return ((start + delta * fraction) % 360f + 360f) % 360f
}

private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
        sin(dLon / 2) * sin(dLon / 2)
    return 2.0 * r * atan2(sqrt(a), sqrt(1.0 - a))
}

private fun hasInternetCapability(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val activeNetwork = cm.activeNetwork ?: return false
    val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

private suspend fun fetchRemoteStyleJson(styleUri: String): String? = withContext(Dispatchers.IO) {
    runCatching {
        val connection = (URL(styleUri).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 6_000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (connection.responseCode in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}

private const val TAG = "ToxonMapLibre"
private const val TRAIL_SOURCE_ID = "toxon-trail-source"
private const val TRAIL_LAYER_ID = "toxon-trail-layer"
private const val ROUTE_PASSED_SOURCE_ID = "toxon-route-passed-source"
private const val ROUTE_PASSED_LAYER_ID = "toxon-route-passed-layer"
private const val ROUTE_REMAINING_SOURCE_ID = "toxon-route-remaining-source"
private const val ROUTE_CASING_LAYER_ID = "toxon-route-casing-layer"
private const val ROUTE_LAYER_ID = "toxon-route-layer"
private const val CURRENT_ROAD_SOURCE_ID = "toxon-current-road-source"
private const val CURRENT_ROAD_GLOW_LAYER_ID = "toxon-current-road-glow-layer"
private const val CURRENT_ROAD_LAYER_ID = "toxon-current-road-layer"
private const val DESTINATION_SOURCE_ID = "toxon-destination-source"
private const val DESTINATION_HALO_LAYER_ID = "toxon-destination-halo-layer"
private const val DESTINATION_PIN_LAYER_ID = "toxon-destination-pin-layer"
private const val VEHICLE_SOURCE_ID = "toxon-vehicle-source"
private const val VEHICLE_FACING_CONE_LAYER_ID = "toxon-vehicle-facing-cone"
private const val VEHICLE_HALO_LAYER_ID = "toxon-vehicle-halo"
private const val VEHICLE_DOT_LAYER_ID = "toxon-vehicle-dot"
private const val VEHICLE_ARROW_LAYER_ID = "toxon-vehicle-arrow"
private const val VEHICLE_ARROW_IMAGE_ID = "toxon-vehicle-arrow-img"
private const val FACING_CONE_IMAGE_ID = "toxon-facing-cone-img"
private const val PROP_HAS_BEARING = "hasBearing"
private const val PROP_BEARING = "bearing"
private const val PROP_HAS_COMPASS = "hasCompass"
private const val PROP_COMPASS_BEARING = "compassBearing"
private const val MIN_TRAIL_STEP_METERS = 8.0
private const val MAX_TRAIL_POINTS = 150
private const val SNAP_DISTANCE_METERS = 250.0
private const val PUCK_INTERPOLATION_MS = 240L
private const val CAMERA_ANIMATION_MS = 260

private const val OFFLINE_DARK_STYLE_JSON = """
{
  "version": 8,
  "name": "Toxon Offline Dark",
  "sources": {},
  "layers": [
    {
      "id": "toxon-offline-background",
      "type": "background",
      "paint": {
        "background-color": "#070C17"
      }
    }
  ]
}
"""
