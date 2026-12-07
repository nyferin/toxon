package com.toxon.companion.state

import com.toxon.companion.service.ActiveRoute
import com.toxon.companion.service.DriveNotificationListener
import com.toxon.companion.service.GeocodedPlace
import com.toxon.companion.service.LatLon
import com.toxon.companion.service.MapsAccessibilityService
import com.toxon.companion.service.NavigationNotificationParser
import com.toxon.companion.service.OsmTravelProfile
import com.toxon.companion.service.OsrmRouteEngine
import com.toxon.companion.service.RouteMatchHints
import com.toxon.companion.service.RouteProgress
import com.toxon.protocol.ManeuverType
import kotlin.math.abs
import kotlin.math.max
import com.toxon.protocol.NotificationAction
import com.toxon.protocol.RerouteReason
import com.toxon.protocol.TelemetryPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface CompanionConnectionState {
    data object Idle : CompanionConnectionState
    data class Connecting(val targetName: String) : CompanionConnectionState
    data class Connected(val targetName: String, val remoteName: String) : CompanionConnectionState
    data class Reconnecting(
        val targetName: String,
        val attempt: Int,
        val reason: String,
    ) : CompanionConnectionState
    data class Error(val message: String) : CompanionConnectionState
}

data class ParsedNavNotification(
    val maneuver: ManeuverType,
    val primaryInstruction: String,
    val secondaryInstruction: String = "",
    val nextStepInstruction: String = "",
    val nextStepManeuver: ManeuverType = ManeuverType.NONE,
    val distanceToTurnText: String = "",
    val etaText: String = "",
    val remainingDistanceText: String = "",
    val destinationHint: String = "",
    val sourceApp: String,
    val updatedAtEpochMs: Long,
)

data class MapsUiCue(
    val distanceToTurnText: String = "",
    val primaryInstruction: String = "",
    val secondaryInstruction: String = "",
    val nextStepInstruction: String = "",
    val nextStepManeuver: ManeuverType = ManeuverType.NONE,
    val etaText: String = "",
    val remainingDistanceText: String = "",
    val destinationLabel: String = "",
    val updatedAtEpochMs: Long,
)

data class GpsTelemetry(
    val speedMps: Float?,
    val bearingDeg: Float?,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val updatedAtEpochMs: Long,
)

data class CompassTelemetry(
    val azimuthDeg: Float,
    val updatedAtEpochMs: Long,
)

enum class RouteSourceMode {
    AUTO_MAPS,
    MANUAL_OR_SHARED,
}

/**
 * Process-scoped reactive bus connecting [com.toxon.companion.service.DriveNotificationListener],
 * [com.toxon.companion.service.MapsAccessibilityService],
 * [com.toxon.companion.media.MediaControllerBridge],
 * [com.toxon.companion.service.RouteTelemetryTracker],
 * [com.toxon.companion.service.CompanionLinkService], and the setup UI.
 */
object CompanionBridge {

    private val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow<CompanionConnectionState>(CompanionConnectionState.Idle)
    val connectionState: StateFlow<CompanionConnectionState> = _connectionState.asStateFlow()

    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val _selectedDeviceAddress = MutableStateFlow<String?>(null)
    val selectedDeviceAddress: StateFlow<String?> = _selectedDeviceAddress.asStateFlow()

    private val _selectedDeviceName = MutableStateFlow<String?>(null)
    val selectedDeviceName: StateFlow<String?> = _selectedDeviceName.asStateFlow()

    private val _daemonEnabled = MutableStateFlow(true)
    val daemonEnabled: StateFlow<Boolean> = _daemonEnabled.asStateFlow()

    private val _notificationListenerBound = MutableStateFlow(false)
    val notificationListenerBound: StateFlow<Boolean> = _notificationListenerBound.asStateFlow()

    private val _accessibilityServiceBound = MutableStateFlow(false)
    val accessibilityServiceBound: StateFlow<Boolean> = _accessibilityServiceBound.asStateFlow()

    private val _routeDestinationQuery = MutableStateFlow<String?>(null)
    val routeDestinationQuery: StateFlow<String?> = _routeDestinationQuery.asStateFlow()

    private val _activeRoute = MutableStateFlow<ActiveRoute?>(null)
    val activeRoute: StateFlow<ActiveRoute?> = _activeRoute.asStateFlow()

    private val _routeAlternatives = MutableStateFlow<List<ActiveRoute>>(emptyList())
    val routeAlternatives: StateFlow<List<ActiveRoute>> = _routeAlternatives.asStateFlow()

    private val _selectedRouteIndex = MutableStateFlow(0)
    val selectedRouteIndex: StateFlow<Int> = _selectedRouteIndex.asStateFlow()

    private val _placeSearchResults = MutableStateFlow<List<GeocodedPlace>>(emptyList())
    val placeSearchResults: StateFlow<List<GeocodedPlace>> = _placeSearchResults.asStateFlow()

    private val _travelProfile = MutableStateFlow(OsmTravelProfile.MOTORCYCLE)
    val travelProfile: StateFlow<OsmTravelProfile> = _travelProfile.asStateFlow()

    private val _autoImportFromMaps = MutableStateFlow(false)
    val autoImportFromMaps: StateFlow<Boolean> = _autoImportFromMaps.asStateFlow()

    private val _isFetchingRoute = MutableStateFlow(false)
    val isFetchingRoute: StateFlow<Boolean> = _isFetchingRoute.asStateFlow()

    private val _routeStatusText = MutableStateFlow("Enter destination to start Valhalla OSM navigation")
    val routeStatusText: StateFlow<String> = _routeStatusText.asStateFlow()

    private val _latestMedia = MutableStateFlow(TelemetryPacket.MediaState(hasActiveSession = false))
    val latestMedia: StateFlow<TelemetryPacket.MediaState> = _latestMedia.asStateFlow()

    private val _latestNavigation = MutableStateFlow(TelemetryPacket.NavigationState())
    val latestNavigation: StateFlow<TelemetryPacket.NavigationState> = _latestNavigation.asStateFlow()

    private val _activeNotifications = MutableStateFlow<List<TelemetryPacket.NotificationEvent>>(emptyList())
    val activeNotifications: StateFlow<List<TelemetryPacket.NotificationEvent>> = _activeNotifications.asStateFlow()

    private val _notificationEvents = MutableSharedFlow<TelemetryPacket.NotificationEvent>(
        extraBufferCapacity = 64,
    )
    val notificationEvents: SharedFlow<TelemetryPacket.NotificationEvent> = _notificationEvents.asSharedFlow()

    private val _dismissRequests = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val dismissRequests: SharedFlow<String> = _dismissRequests.asSharedFlow()

    @Volatile
    private var latestNavNotification: ParsedNavNotification? = null

    @Volatile
    private var latestMapsUiCue: MapsUiCue? = null

    @Volatile
    private var latestGps: GpsTelemetry? = null

    @Volatile
    private var latestCompass: CompassTelemetry? = null

    @Volatile
    private var routeSourceMode: RouteSourceMode = RouteSourceMode.MANUAL_OR_SHARED

    @Volatile
    private var pinnedDestination: Pair<LatLon, String>? = null

    @Volatile
    private var lastRerouteRequestMs: Long = 0L

    @Volatile
    private var routeFetchJob: Job? = null

    @Volatile
    private var periodicRouteSyncJob: Job? = null

    @Volatile
    private var lastAttemptedRouteKey: String? = null

    @Volatile
    private var lastRouteAttemptMs: Long = 0L

    @Volatile
    private var pendingNavClearJob: Job? = null

    @Volatile
    private var dismissedClipboardText: String? = null

    @Volatile
    private var lastFetchedHintsSignature: String = ""

    @Volatile
    private var lastHintRematchMs: Long = 0L

    private val corridorLock = Any()
    private val observedCorridorRoads = LinkedHashMap<String, String>()

    @Volatile
    private var observedViaRoadHint: String = ""

    fun restoreNavigationPreferences(
        travelProfile: OsmTravelProfile,
        autoImportFromMaps: Boolean,
    ) {
        _travelProfile.value = travelProfile
        _autoImportFromMaps.value = autoImportFromMaps
        if (_activeRoute.value == null && _routeDestinationQuery.value.isNullOrBlank()) {
            _routeStatusText.value = idleRouteStatusText()
        }
        recomputeNavigationState()
    }

    fun setTravelProfile(profile: OsmTravelProfile) {
        if (_travelProfile.value == profile) return
        _travelProfile.value = profile
        if (pinnedDestination != null || !_routeDestinationQuery.value.isNullOrBlank()) {
            maybeFetchOsrmRoute(force = true)
        }
    }

    fun setAutoImportFromMaps(enabled: Boolean) {
        if (_autoImportFromMaps.value == enabled) return
        _autoImportFromMaps.value = enabled
        if (_activeRoute.value == null && _routeDestinationQuery.value.isNullOrBlank()) {
            _routeStatusText.value = idleRouteStatusText()
        }
        recomputeNavigationState()
        ensurePeriodicRouteSyncRunning()
    }

    fun selectRouteAlternative(index: Int) {
        val routes = _routeAlternatives.value
        val selected = routes.getOrNull(index) ?: return
        _selectedRouteIndex.value = index
        updateActiveRoute(selected)
    }

    fun selectPlaceCandidate(place: GeocodedPlace) {
        pendingNavClearJob?.cancel()
        dismissedClipboardText = null
        routeSourceMode = RouteSourceMode.MANUAL_OR_SHARED
        pinnedDestination = place.latLon to place.name
        lastAttemptedRouteKey = null
        lastRouteAttemptMs = 0L
        _activeRoute.value = null
        _routeAlternatives.value = emptyList()
        _selectedRouteIndex.value = 0
        _routeDestinationQuery.value = place.name
        _routeStatusText.value = "Fetching ${_travelProfile.value.shortLabel} route to ${place.name}…"
        recomputeNavigationState()
        maybeFetchOsrmRoute(force = true)
    }

    fun restoreSelectedDevice(address: String?, name: String?) {
        _selectedDeviceAddress.value = address
        _selectedDeviceName.value = name
    }

    fun setDaemonEnabled(enabled: Boolean) {
        _daemonEnabled.value = enabled
    }

    fun updateConnectionState(state: CompanionConnectionState) {
        _connectionState.value = state
    }

    fun setServiceRunning(running: Boolean) {
        _serviceRunning.value = running
        if (running) {
            ensurePeriodicRouteSyncRunning()
        } else {
            _connectionState.value = CompanionConnectionState.Idle
            periodicRouteSyncJob?.cancel()
            periodicRouteSyncJob = null
        }
    }

    fun setListenerBound(bound: Boolean) {
        _notificationListenerBound.value = bound
        if (bound) {
            ensurePeriodicRouteSyncRunning()
        }
    }

    fun setAccessibilityBound(bound: Boolean) {
        _accessibilityServiceBound.value = bound
        if (bound) {
            ensurePeriodicRouteSyncRunning()
        }
    }

    fun updateMedia(media: TelemetryPacket.MediaState) {
        _latestMedia.value = media
    }

    fun shouldAutoImportClipboard(candidateText: String): Boolean {
        val clean = candidateText.trim()
        if (clean.isBlank()) return false
        if (clean == dismissedClipboardText) return false
        if (clean.equals(_routeDestinationQuery.value, ignoreCase = true)) return false
        return true
    }

    fun clearRouteAndRememberClipboard(currentClipboardText: String?) {
        dismissedClipboardText = currentClipboardText?.trim()?.takeIf { it.isNotBlank() }
        setRouteDestinationQuery(null, manual = true)
    }

    fun setRouteDestinationQuery(
        query: String?,
        manual: Boolean = true,
        initialCorridorRoads: List<String> = emptyList(),
        initialViaRoadHint: String = "",
    ) {
        val clean = query?.trim()?.takeIf { it.isNotBlank() }
        if (clean == null) {
            pendingNavClearJob?.cancel()
            routeFetchJob?.cancel()
            pinnedDestination = null
            lastAttemptedRouteKey = null
            lastRouteAttemptMs = 0L
            clearObservedCorridorHints()
            _isFetchingRoute.value = false
            _routeDestinationQuery.value = null
            _activeRoute.value = null
            _routeAlternatives.value = emptyList()
            _selectedRouteIndex.value = 0
            _placeSearchResults.value = emptyList()
            _routeStatusText.value = idleRouteStatusText()
            routeSourceMode = RouteSourceMode.MANUAL_OR_SHARED
            recomputeNavigationState()
            ensurePeriodicRouteSyncRunning()
            return
        }
        if (!manual && !_autoImportFromMaps.value) {
            return
        }
        pendingNavClearJob?.cancel()
        if (manual) {
            dismissedClipboardText = null
        }
        routeSourceMode = if (manual) RouteSourceMode.MANUAL_OR_SHARED else RouteSourceMode.AUTO_MAPS
        val changed = !clean.equals(_routeDestinationQuery.value, ignoreCase = true)
        if (changed || manual) {
            pinnedDestination = null
            lastAttemptedRouteKey = null
            lastRouteAttemptMs = 0L
            clearObservedCorridorHints()
            _activeRoute.value = null
            _routeAlternatives.value = emptyList()
            _selectedRouteIndex.value = 0
            _placeSearchResults.value = emptyList()
            _routeStatusText.value = "Resolving ${_travelProfile.value.shortLabel} route to $clean…"
        }
        recordObservedCorridorHints(initialCorridorRoads, initialViaRoadHint)
        _routeDestinationQuery.value = clean
        recomputeNavigationState()
        maybeFetchOsrmRoute(force = changed || manual)
        ensurePeriodicRouteSyncRunning()
    }

    fun requestRouteFetchNow(manualDraft: String?) {
        val clean = manualDraft?.trim()?.takeIf { it.isNotBlank() }
        if (clean != null) {
            setRouteDestinationQuery(clean, manual = true)
            return
        }
        if (_autoImportFromMaps.value) {
            val polledA11y = MapsAccessibilityService.requestPollNow()
            val polledNotif = DriveNotificationListener.requestNavSnapshotNow()
            ensurePeriodicRouteSyncRunning()
            val existingQuery = _routeDestinationQuery.value
            if (!existingQuery.isNullOrBlank()) {
                maybeFetchOsrmRoute(force = true)
            } else {
                _routeStatusText.value = when {
                    latestNavNotification != null || latestMapsUiCue != null ->
                        "Maps nav active — open Directions/Steps or Share/Copy route link"
                    polledA11y || polledNotif -> "Polling Google Maps for destination…"
                    else -> idleRouteStatusText()
                }
            }
        } else {
            val existingQuery = _routeDestinationQuery.value
            if (!existingQuery.isNullOrBlank() || pinnedDestination != null) {
                maybeFetchOsrmRoute(force = true)
            } else {
                _routeStatusText.value = idleRouteStatusText()
            }
        }
    }

    fun onMapsDestinationObserved(
        candidate: String,
        corridorRoads: List<String> = emptyList(),
        viaRoadHint: String = "",
    ) {
        if (!_autoImportFromMaps.value) return
        val clean = candidate.trim()
        if (clean.length < 3) return
        if (routeSourceMode == RouteSourceMode.MANUAL_OR_SHARED && _activeRoute.value != null) {
            return
        }
        if (clean.equals(_routeDestinationQuery.value, ignoreCase = true)) {
            onMapsCorridorRoadsObserved(corridorRoads, viaRoadHint)
            return
        }
        setRouteDestinationQuery(
            query = clean,
            manual = false,
            initialCorridorRoads = corridorRoads,
            initialViaRoadHint = viaRoadHint,
        )
    }

    fun onMapsCorridorRoadsObserved(
        roads: List<String>,
        viaRoadHint: String = "",
    ) {
        if (!_autoImportFromMaps.value) return
        if (_activeRoute.value != null && routeSourceMode == RouteSourceMode.MANUAL_OR_SHARED) return
        if (roads.isEmpty() && viaRoadHint.isBlank()) return
        val changed = recordObservedCorridorHints(roads, viaRoadHint)
        if (changed) {
            maybeRematchDivergentRoute()
        }
    }

    fun updateActiveRoute(route: ActiveRoute?) {
        _activeRoute.value = route
        _routeStatusText.value = if (route != null) {
            val distText = OsrmRouteEngine.formatDistance(route.totalDistanceMeters)
            val durText = if (route.totalDurationSeconds > 0.0) {
                " · ${OsrmRouteEngine.formatDurationShort(route.totalDurationSeconds)}"
            } else {
                ""
            }
            "${route.routingSource}: ${route.destinationLabel} ($distText$durText)"
        } else {
            ensurePeriodicRouteSyncRunning()
            _routeDestinationQuery.value?.let { "Waiting for route to $it" } ?: idleRouteStatusText()
        }
        recomputeNavigationState()
    }

    fun updateNavNotification(nav: ParsedNavNotification?) {
        val wasActive = latestNavNotification != null
        latestNavNotification = nav
        if (!_autoImportFromMaps.value) {
            return
        }
        if (nav == null) {
            if (wasActive && routeSourceMode == RouteSourceMode.AUTO_MAPS) {
                pendingNavClearJob?.cancel()
                pendingNavClearJob = bridgeScope.launch {
                    delay(NAV_CLEAR_GRACE_MS)
                    if (latestNavNotification == null && routeSourceMode == RouteSourceMode.AUTO_MAPS) {
                        latestMapsUiCue = null
                        routeFetchJob?.cancel()
                        pinnedDestination = null
                        lastAttemptedRouteKey = null
                        lastRouteAttemptMs = 0L
                        clearObservedCorridorHints()
                        _activeRoute.value = null
                        _routeAlternatives.value = emptyList()
                        _selectedRouteIndex.value = 0
                        _placeSearchResults.value = emptyList()
                        _routeDestinationQuery.value = null
                        _routeStatusText.value = idleRouteStatusText()
                        recomputeNavigationState()
                    }
                }
            }
        } else {
            pendingNavClearJob?.cancel()
            ensurePeriodicRouteSyncRunning()
            val navRoads = OsrmRouteEngine.extractRoadHintsFromTexts(
                listOf(nav.primaryInstruction, nav.secondaryInstruction, nav.nextStepInstruction),
            )
            if (nav.destinationHint.isNotBlank() && _routeDestinationQuery.value.isNullOrBlank()) {
                setRouteDestinationQuery(
                    query = nav.destinationHint,
                    manual = false,
                    initialCorridorRoads = navRoads,
                )
            } else if (_activeRoute.value == null) {
                recordObservedCorridorHints(navRoads)
                if (_routeDestinationQuery.value.isNullOrBlank()) {
                    _routeStatusText.value = idleRouteStatusText()
                } else {
                    maybeRematchDivergentRoute()
                }
            }
        }
        recomputeNavigationState()
    }

    fun updateMapsUiCue(cue: MapsUiCue?) {
        latestMapsUiCue = cue
        if (!_autoImportFromMaps.value) {
            return
        }
        if (cue != null) {
            pendingNavClearJob?.cancel()
            ensurePeriodicRouteSyncRunning()
            val cueRoads = OsrmRouteEngine.extractRoadHintsFromTexts(
                listOf(cue.primaryInstruction, cue.secondaryInstruction, cue.nextStepInstruction),
            )
            if (cue.destinationLabel.isNotBlank() && _routeDestinationQuery.value.isNullOrBlank()) {
                setRouteDestinationQuery(
                    query = cue.destinationLabel,
                    manual = false,
                    initialCorridorRoads = cueRoads,
                )
            } else if (_activeRoute.value == null) {
                recordObservedCorridorHints(cueRoads)
                if (_routeDestinationQuery.value.isNullOrBlank()) {
                    _routeStatusText.value = idleRouteStatusText()
                } else {
                    maybeRematchDivergentRoute()
                }
            }
        }
        recomputeNavigationState()
    }

    private fun idleRouteStatusText(): String {
        if (!_autoImportFromMaps.value) {
            return "Enter a destination or share a place to navigate with Valhalla OSM"
        }
        val navActive = latestNavNotification != null || latestMapsUiCue != null
        return when {
            navActive && _accessibilityServiceBound.value ->
                "Maps nav active — open Directions/Steps or Share/Copy link"
            navActive ->
                "Maps nav active — enable Maps Reader or Share/Copy link"
            else -> "Enter destination or auto-capture from Google Maps"
        }
    }

    fun updateGps(gps: GpsTelemetry?) {
        latestGps = gps
        if (gps != null && _routeDestinationQuery.value != null && _activeRoute.value == null) {
            maybeFetchOsrmRoute(force = false)
        }
        recomputeNavigationState()
    }

    fun updateCompass(compass: CompassTelemetry?) {
        latestCompass = compass
        recomputeNavigationState()
    }

    fun currentGpsLatLon(): LatLon? =
        latestGps?.let { LatLon(it.latitude, it.longitude) }

    fun replaceActiveNotifications(items: List<TelemetryPacket.NotificationEvent>) {
        _activeNotifications.value = items
            .sortedByDescending { it.timestampMs }
            .take(MAX_TRACKED_NOTIFICATIONS)
    }

    fun onNotificationPosted(event: TelemetryPacket.NotificationEvent) {
        _activeNotifications.update { current ->
            (listOf(event) + current.filterNot { it.key == event.key })
                .sortedByDescending { it.timestampMs }
                .take(MAX_TRACKED_NOTIFICATIONS)
        }
        _notificationEvents.tryEmit(event)
    }

    fun onNotificationRemoved(key: String, packageName: String) {
        val existing = _activeNotifications.value.firstOrNull { it.key == key }
        _activeNotifications.update { current -> current.filterNot { it.key == key } }
        val removedEvent = existing?.copy(action = NotificationAction.REMOVED)
            ?: TelemetryPacket.NotificationEvent(
                key = key,
                packageName = packageName,
                appName = "",
                title = "",
                text = "",
                timestampMs = System.currentTimeMillis(),
                action = NotificationAction.REMOVED,
            )
        _notificationEvents.tryEmit(removedEvent)
    }

    fun requestDismissNotification(key: String) {
        _dismissRequests.tryEmit(key)
    }

    /**
     * Dashboard-driven reroute (off route / wrong direction). Recomputes the route from the latest
     * GPS fix to the pinned destination. Debounced so a burst of requests (or one racing the
     * phone's own off-route detection) results in a single fetch.
     */
    fun requestRerouteFromDashboard(reason: RerouteReason, offRouteMeters: Float?) {
        if (_routeDestinationQuery.value.isNullOrBlank() && pinnedDestination == null) return
        if (latestGps == null) return
        val now = System.currentTimeMillis()
        if (now - lastRerouteRequestMs < DASHBOARD_REROUTE_MIN_GAP_MS) return
        if (routeFetchJob?.isActive == true && now - lastRouteAttemptMs < DASHBOARD_REROUTE_INFLIGHT_MS) return

        lastRerouteRequestMs = now
        val why = when (reason) {
            RerouteReason.OFF_ROUTE -> {
                val meters = offRouteMeters?.let { " (${it.toInt()} m)" }.orEmpty()
                "off route$meters"
            }
            RerouteReason.WRONG_DIRECTION -> "wrong direction"
        }
        _routeStatusText.value = "Dashboard: $why — recalculating ${_travelProfile.value.shortLabel} route…"
        maybeFetchOsrmRoute(force = true)
    }

    private fun ensurePeriodicRouteSyncRunning() {
        if (periodicRouteSyncJob?.isActive == true) return
        periodicRouteSyncJob = bridgeScope.launch {
            while (isActive) {
                delay(PERIODIC_ROUTE_SYNC_MS)
                if (_activeRoute.value != null) continue
                val shouldPollMaps = _autoImportFromMaps.value && (
                    _serviceRunning.value ||
                        _accessibilityServiceBound.value ||
                        _notificationListenerBound.value ||
                        latestNavNotification != null ||
                        latestMapsUiCue != null
                    )
                if (shouldPollMaps) {
                    MapsAccessibilityService.requestPollNow()
                    DriveNotificationListener.requestNavSnapshotNow()
                }

                val query = _routeDestinationQuery.value
                if ((!query.isNullOrBlank() || pinnedDestination != null) &&
                    latestGps != null &&
                    routeFetchJob?.isActive != true
                ) {
                    val now = System.currentTimeMillis()
                    if (now - lastRouteAttemptMs >= RETRY_ROUTE_FETCH_INTERVAL_MS) {
                        maybeFetchOsrmRoute(force = true)
                    }
                }
            }
        }
    }

    private fun clearObservedCorridorHints() {
        synchronized(corridorLock) {
            observedCorridorRoads.clear()
        }
        observedViaRoadHint = ""
    }

    private fun recordObservedCorridorHints(
        roads: Iterable<String>,
        viaRoadHint: String = "",
    ): Boolean {
        var changed = false
        val cleanVia = viaRoadHint.trim()
        if (cleanVia.isNotBlank() && !cleanVia.equals(observedViaRoadHint, ignoreCase = true)) {
            observedViaRoadHint = cleanVia
            changed = true
        }
        synchronized(corridorLock) {
            for (road in roads) {
                val clean = road.trim()
                if (clean.length < 4) continue
                val key = OsrmRouteEngine.corridorRoadKey(clean)
                if (key.length < 4) continue
                if (!observedCorridorRoads.containsKey(key) && observedCorridorRoads.size < MAX_CORRIDOR_HINTS) {
                    observedCorridorRoads[key] = clean
                    changed = true
                }
            }
        }
        return changed
    }

    private fun buildRouteMatchHints(): RouteMatchHints {
        val nav = latestNavNotification
        val uiCue = latestMapsUiCue?.takeIf {
            System.currentTimeMillis() - it.updatedAtEpochMs <= UI_CUE_STALE_MS || nav != null
        }
        val expectedMeters = OsrmRouteEngine.parseDistanceMeters(nav?.remainingDistanceText)
            ?: OsrmRouteEngine.parseDistanceMeters(uiCue?.remainingDistanceText)
        val primary = uiCue?.primaryInstruction?.trim()?.ifBlank { null }
            ?: nav?.primaryInstruction?.trim().orEmpty()
        val primaryManeuver = when {
            uiCue != null && uiCue.primaryInstruction.isNotBlank() ->
                NavigationNotificationParser.inferManeuver(uiCue.primaryInstruction)
            nav != null -> nav.maneuver
            else -> ManeuverType.NONE
        }
        val next = uiCue?.nextStepInstruction?.trim()?.ifBlank { null }
            ?: nav?.nextStepInstruction?.trim().orEmpty()
        val nextManeuver = when {
            uiCue != null && uiCue.nextStepManeuver != ManeuverType.NONE -> uiCue.nextStepManeuver
            nav != null && nav.nextStepManeuver != ManeuverType.NONE -> nav.nextStepManeuver
            next.isNotBlank() -> NavigationNotificationParser.inferManeuver(next)
            else -> ManeuverType.NONE
        }
        val corridorSnapshot = synchronized(corridorLock) {
            observedCorridorRoads.values.toList()
        }
        return RouteMatchHints(
            expectedRemainingMeters = expectedMeters,
            primaryInstruction = primary,
            primaryManeuver = primaryManeuver,
            nextInstruction = next,
            nextManeuver = nextManeuver,
            viaRoadHint = observedViaRoadHint,
            corridorRoads = corridorSnapshot,
        )
    }

    private fun hintsSignature(hints: RouteMatchHints): String {
        val bucket = hints.expectedRemainingMeters?.let { (it / 250.0).toInt() } ?: -1
        val viaKey = hints.viaRoadHint.takeIf { it.isNotBlank() }?.let(OsrmRouteEngine::corridorRoadKey).orEmpty()
        val corridorKeys = hints.corridorRoads.joinToString(",") { OsrmRouteEngine.corridorRoadKey(it) }
        return "$bucket|${hints.primaryInstruction}|${hints.nextInstruction}|${hints.nextManeuver}|$viaKey|$corridorKeys"
    }

    private fun maybeRematchDivergentRoute() {
        if (!_autoImportFromMaps.value) return
        if (routeSourceMode == RouteSourceMode.MANUAL_OR_SHARED) return
        val route = _activeRoute.value ?: return
        val gps = latestGps ?: return
        if (_routeDestinationQuery.value.isNullOrBlank()) return

        val hints = buildRouteMatchHints()
        val sig = hintsSignature(hints)
        if (sig == lastFetchedHintsSignature) return

        val allCorridor = buildList {
            if (hints.viaRoadHint.isNotBlank()) add(hints.viaRoadHint)
            addAll(hints.corridorRoads)
        }.distinctBy { OsrmRouteEngine.corridorRoadKey(it) }
        val hasCorridorMismatch = allCorridor.any { !OsrmRouteEngine.routeMatchesCorridorRoad(route, it) }

        val expected = hints.expectedRemainingMeters?.takeIf { it > 200.0 }
        val distanceDiverged = if (expected != null) {
            val progress = OsrmRouteEngine.computeProgress(route, gps.latitude, gps.longitude)
            val routeRemaining = progress?.remainingDistanceMeters ?: route.totalDistanceMeters
            val diff = abs(routeRemaining - expected)
            val threshold = max(1200.0, expected * 0.12)
            diff > threshold
        } else {
            false
        }

        if (!hasCorridorMismatch && !distanceDiverged) return

        val now = System.currentTimeMillis()
        val cooldown = if (hasCorridorMismatch) CORRIDOR_REMATCH_COOLDOWN_MS else HINT_REMATCH_COOLDOWN_MS
        if (now - lastHintRematchMs < cooldown) return
        if (routeFetchJob?.isActive == true && !hasCorridorMismatch) return

        lastHintRematchMs = now
        maybeFetchOsrmRoute(force = true)
    }

    private fun maybeFetchOsrmRoute(force: Boolean) {
        val query = _routeDestinationQuery.value
        val pinned = pinnedDestination
        if (query.isNullOrBlank() && pinned == null) return
        val gps = latestGps
        if (gps == null) {
            _routeStatusText.value = "Waiting for GPS lock to route to ${pinned?.second ?: query}…"
            return
        }
        val profile = _travelProfile.value
        val requestKey = "${profile.name}|${pinned?.first?.latitude},${pinned?.first?.longitude}|${query.orEmpty()}"
        if (!force && lastAttemptedRouteKey == requestKey && (routeFetchJob?.isActive == true || _activeRoute.value != null)) {
            return
        }
        lastAttemptedRouteKey = requestKey
        lastRouteAttemptMs = System.currentTimeMillis()
        routeFetchJob?.cancel()
        routeFetchJob = bridgeScope.launch {
            _isFetchingRoute.value = true
            try {
                val targetLabel = pinned?.second ?: query.orEmpty()
                _routeStatusText.value = "Calculating ${profile.shortLabel} route to $targetLabel…"
                val origin = LatLon(gps.latitude, gps.longitude)

                val result = if (pinned != null) {
                    val routes = runCatching {
                        OsrmRouteEngine.fetchNativeRoutes(
                            origin = origin,
                            destination = pinned.first,
                            destinationLabel = pinned.second,
                            profile = profile,
                        )
                    }.getOrDefault(emptyList())
                    if (routes.isNotEmpty()) {
                        com.toxon.companion.service.RouteAlternativesResult(
                            destinationLabel = pinned.second,
                            destination = pinned.first,
                            routes = routes,
                            placeCandidates = _placeSearchResults.value,
                        )
                    } else {
                        null
                    }
                } else {
                    runCatching {
                        OsrmRouteEngine.resolveAndFetchRoutes(
                            rawInput = query.orEmpty(),
                            origin = origin,
                            profile = profile,
                        )
                    }.getOrNull()
                }

                if (query != _routeDestinationQuery.value || pinned != pinnedDestination) return@launch

                if (result != null && result.routes.isNotEmpty()) {
                    pinnedDestination = result.destination to result.destinationLabel
                    if (result.placeCandidates.isNotEmpty()) {
                        _placeSearchResults.value = result.placeCandidates
                    }
                    _routeAlternatives.value = result.routes
                    _selectedRouteIndex.value = 0
                    updateActiveRoute(result.routes.first())
                } else if (query?.contains("trip progress", ignoreCase = true) == true) {
                    _routeStatusText.value =
                        "Trip-progress link has no destination — share a Place or Directions link"
                } else {
                    _routeStatusText.value = "No route found for \"$targetLabel\" — retrying"
                }
            } finally {
                _isFetchingRoute.value = false
            }
        }
    }

    private fun recomputeNavigationState() {
        val gps = latestGps
        val compass = latestCompass
        val route = _activeRoute.value
        val progress = if (route != null && gps != null) {
            OsrmRouteEngine.computeProgress(route, gps.latitude, gps.longitude)
        } else {
            null
        }

        if (progress?.isOffRoute == true) {
            val now = System.currentTimeMillis()
            if (now - lastRerouteRequestMs > REROUTE_COOLDOWN_MS) {
                lastRerouteRequestMs = now
                _routeStatusText.value = "Off route — recalculating ${_travelProfile.value.shortLabel} route…"
                maybeFetchOsrmRoute(force = true)
            }
        }

        if (route != null) {
            _latestNavigation.value = buildPureOsmNavigationState(
                route = route,
                progress = progress,
                gps = gps,
                compass = compass,
            )
            return
        }

        val nav = if (_autoImportFromMaps.value) latestNavNotification else null
        val uiCue = if (_autoImportFromMaps.value) {
            latestMapsUiCue?.takeIf {
                System.currentTimeMillis() - it.updatedAtEpochMs <= UI_CUE_STALE_MS || nav != null
            }
        } else {
            null
        }

        val uiPrimary = uiCue?.primaryInstruction?.trim().orEmpty()
        val navPrimary = nav?.primaryInstruction?.trim().orEmpty()
        val primaryInstruction = when {
            uiPrimary.isNotBlank() && navPrimary.isNotBlank() &&
                navPrimary.contains(uiPrimary, ignoreCase = true) -> navPrimary
            uiPrimary.isNotBlank() -> uiPrimary
            navPrimary.isNotBlank() -> navPrimary
            else -> ""
        }

        val maneuver = when {
            nav != null && navPrimary == primaryInstruction -> nav.maneuver
            uiPrimary.isNotBlank() -> NavigationNotificationParser.inferManeuver(uiPrimary)
            nav != null -> nav.maneuver
            else -> ManeuverType.NONE
        }

        val distanceToTurnText = uiCue?.distanceToTurnText?.ifBlank { null }
            ?: nav?.distanceToTurnText.orEmpty()
        val nextStepText = uiCue?.nextStepInstruction?.ifBlank { null }
            ?: nav?.nextStepInstruction.orEmpty()
        val nextStepManeuver = when {
            uiCue != null && uiCue.nextStepManeuver != ManeuverType.NONE -> uiCue.nextStepManeuver
            nav != null -> nav.nextStepManeuver
            else -> ManeuverType.NONE
        }
        val remainingDistanceText = uiCue?.remainingDistanceText?.ifBlank { null }
            ?: nav?.remainingDistanceText.orEmpty()
        val hasActive = nav != null || uiCue != null
        val destLabel = uiCue?.destinationLabel?.ifBlank { null }
            ?: nav?.destinationHint?.ifBlank { null }
            ?: _routeDestinationQuery.value.orEmpty()

        _latestNavigation.value = TelemetryPacket.NavigationState(
            hasActiveRoute = hasActive,
            maneuver = maneuver,
            primaryInstruction = primaryInstruction,
            secondaryInstruction = uiCue?.secondaryInstruction?.ifBlank { null }
                ?: nav?.secondaryInstruction.orEmpty(),
            nextStepInstruction = nextStepText,
            nextStepManeuver = nextStepManeuver,
            distanceToTurnText = distanceToTurnText,
            etaText = uiCue?.etaText?.ifBlank { null } ?: nav?.etaText.orEmpty(),
            remainingDistanceText = remainingDistanceText,
            routePolyline = "",
            destinationLabel = destLabel,
            speedMps = gps?.speedMps,
            bearingDeg = effectiveBearingDeg(gps, compass),
            compassBearingDeg = compass?.azimuthDeg,
            latitude = gps?.latitude,
            longitude = gps?.longitude,
            accuracyMeters = gps?.accuracyMeters,
            sourceApp = nav?.sourceApp,
            updatedAtEpochMs = maxOf(
                nav?.updatedAtEpochMs ?: 0L,
                uiCue?.updatedAtEpochMs ?: 0L,
                gps?.updatedAtEpochMs ?: 0L,
                compass?.updatedAtEpochMs ?: 0L,
            ),
        )
    }

    internal fun buildPureOsmNavigationState(
        route: ActiveRoute,
        progress: RouteProgress?,
        gps: GpsTelemetry?,
        compass: CompassTelemetry? = latestCompass,
    ): TelemetryPacket.NavigationState {
        val firstTurnStep = route.steps.getOrNull(1) ?: route.steps.firstOrNull()
        val followingFallbackStep = if (route.steps.size > 2) route.steps.getOrNull(2) else null

        val primaryInstruction = progress?.immediateInstruction?.ifBlank { null }
            ?: firstTurnStep?.instruction
            ?: "Follow route"
        val maneuver = progress?.immediateManeuver
            ?: firstTurnStep?.maneuver
            ?: ManeuverType.STRAIGHT
        val distanceToTurnText = progress?.distanceToTurnText?.ifBlank { null }
            ?: route.steps.firstOrNull()?.takeIf { route.steps.size > 1 }
                ?.let { OsrmRouteEngine.formatDistance(it.distanceMeters) }
            ?: OsrmRouteEngine.formatDistance(route.totalDistanceMeters)
        val nextStepText = if (progress != null) {
            progress.followingInstruction
        } else {
            followingFallbackStep?.instruction.orEmpty()
        }
        val nextStepManeuver = if (progress != null) {
            progress.followingManeuver
        } else {
            followingFallbackStep?.maneuver ?: ManeuverType.NONE
        }
        val remainingDistanceText = progress?.remainingDistanceText?.ifBlank { null }
            ?: OsrmRouteEngine.formatDistance(route.totalDistanceMeters)
        val etaText = progress?.etaText?.ifBlank { null }
            ?: OsrmRouteEngine.formatEtaText(route.totalDurationSeconds)
        val secondaryStreet = progress?.currentStreetName
            ?.takeIf { it.isNotBlank() && !primaryInstruction.contains(it, ignoreCase = true) }
            .orEmpty()

        return TelemetryPacket.NavigationState(
            hasActiveRoute = true,
            maneuver = maneuver,
            primaryInstruction = primaryInstruction,
            secondaryInstruction = secondaryStreet,
            nextStepInstruction = nextStepText,
            nextStepManeuver = nextStepManeuver,
            distanceToTurnText = distanceToTurnText,
            etaText = etaText,
            remainingDistanceText = remainingDistanceText,
            routePolyline = route.encodedPolyline,
            destinationLabel = route.destinationLabel,
            speedMps = gps?.speedMps,
            bearingDeg = effectiveBearingDeg(gps, compass),
            compassBearingDeg = compass?.azimuthDeg,
            latitude = gps?.latitude,
            longitude = gps?.longitude,
            accuracyMeters = gps?.accuracyMeters,
            sourceApp = route.routingSource,
            updatedAtEpochMs = maxOf(
                gps?.updatedAtEpochMs ?: 0L,
                compass?.updatedAtEpochMs ?: 0L,
                route.fetchedAtEpochMs,
            ),
        )
    }

    internal fun effectiveBearingDeg(
        gps: GpsTelemetry?,
        compass: CompassTelemetry?,
    ): Float? {
        val gpsCourse = gps?.bearingDeg
        val speed = gps?.speedMps ?: 0f
        if (gpsCourse != null && speed >= COMPASS_TO_GPS_COURSE_SPEED_MPS) {
            return gpsCourse
        }
        return compass?.azimuthDeg ?: gpsCourse
    }

    private const val COMPASS_TO_GPS_COURSE_SPEED_MPS = 2.2f
    private const val MAX_TRACKED_NOTIFICATIONS = 25
    private const val MAX_CORRIDOR_HINTS = 24
    private const val UI_CUE_STALE_MS = 15_000L
    private const val REROUTE_COOLDOWN_MS = 10_000L
private const val DASHBOARD_REROUTE_MIN_GAP_MS = 4_000L
private const val DASHBOARD_REROUTE_INFLIGHT_MS = 8_000L
    private const val CORRIDOR_REMATCH_COOLDOWN_MS = 4_000L
    private const val HINT_REMATCH_COOLDOWN_MS = 20_000L
    private const val PERIODIC_ROUTE_SYNC_MS = 5_000L
    private const val RETRY_ROUTE_FETCH_INTERVAL_MS = 10_000L
    private const val NAV_CLEAR_GRACE_MS = 4_500L
}
