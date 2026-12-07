package com.toxon.dashboard.state

import com.toxon.protocol.CommandPacket
import com.toxon.protocol.MediaAction
import com.toxon.protocol.NotificationAction
import com.toxon.protocol.RerouteReason
import com.toxon.protocol.TelemetryPacket
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class SpeedUnit(val label: String) {
    KMH("km/h"),
    MPH("mph"),
}

enum class MapStyleOption(val label: String, val styleUri: String) {
    DARK("Night Dark", "https://tiles.openfreemap.org/styles/dark"),
    FIORD("Midnight Blue", "https://tiles.openfreemap.org/styles/fiord"),
    LIBERTY("Day Light", "https://tiles.openfreemap.org/styles/liberty"),
}

sealed interface DashboardConnectionState {
    data object Stopped : DashboardConnectionState
    data object Listening : DashboardConnectionState
    data class Connected(val phoneName: String) : DashboardConnectionState
    data object BluetoothDisabled : DashboardConnectionState
    data object PermissionRequired : DashboardConnectionState
    data class Error(val message: String) : DashboardConnectionState
}

data class DashboardUiState(
    val connectionState: DashboardConnectionState = DashboardConnectionState.Stopped,
    val serviceRunning: Boolean = false,
    val navigation: TelemetryPacket.NavigationState = TelemetryPacket.NavigationState(),
    val media: TelemetryPacket.MediaState = TelemetryPacket.MediaState(),
    val activeNotifications: List<TelemetryPacket.NotificationEvent> = emptyList(),
    val bannerNotification: TelemetryPacket.NotificationEvent? = null,
    val phoneBatteryPercent: Int? = null,
    val phoneIsCharging: Boolean = false,
    val speedUnit: SpeedUnit = SpeedUnit.KMH,
    val isMediaExpanded: Boolean = true,
    val showMapBackground: Boolean = true,
    val mapStyle: MapStyleOption = MapStyleOption.DARK,
    /** Epoch ms of the last automatic reroute request still waiting for a new route, else null. */
    val rerouteRequestedAtMs: Long? = null,
    val rerouteReason: RerouteReason? = null,
)

/**
 * Central process-scoped state holder driving the Compose dashboard UI and forwarding user
 * interactions as [CommandPacket]s back to [com.toxon.dashboard.service.DashboardLinkService].
 */
object DashboardStateHolder {

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private val _outboundCommands = MutableSharedFlow<CommandPacket>(extraBufferCapacity = 32)
    val outboundCommands: SharedFlow<CommandPacket> = _outboundCommands.asSharedFlow()

    private val offRouteMonitor = OffRouteMonitor()
    private var lastRoutePolyline: String = ""
    @Volatile
    var clock: () -> Long = System::currentTimeMillis

    fun setServiceRunning(running: Boolean) {
        _uiState.update { state ->
            state.copy(
                serviceRunning = running,
                connectionState = if (running) state.connectionState else DashboardConnectionState.Stopped,
            )
        }
    }

    fun updateConnectionState(connectionState: DashboardConnectionState) {
        _uiState.update { it.copy(connectionState = connectionState) }
    }

    fun onClientDisconnected() {
        _uiState.update { state ->
            state.copy(
                connectionState = if (state.serviceRunning) {
                    DashboardConnectionState.Listening
                } else {
                    DashboardConnectionState.Stopped
                },
                bannerNotification = null,
            )
        }
    }

    fun onTelemetryReceived(packet: TelemetryPacket) {
        when (packet) {
            is TelemetryPacket.Handshake -> {
                _uiState.update {
                    it.copy(
                        connectionState = DashboardConnectionState.Connected(
                            phoneName = packet.deviceName.ifBlank { "Companion Phone" },
                        ),
                    )
                }
            }
            is TelemetryPacket.Heartbeat -> {
                _uiState.update {
                    it.copy(
                        phoneBatteryPercent = packet.batteryPercent,
                        phoneIsCharging = packet.isCharging,
                    )
                }
            }
            is TelemetryPacket.MediaState -> {
                _uiState.update { it.copy(media = packet) }
            }
            is TelemetryPacket.NavigationState -> {
                val now = clock()
                val routeChanged = packet.routePolyline != lastRoutePolyline
                lastRoutePolyline = packet.routePolyline
                _uiState.update { state ->
                    val clearPending = routeChanged || !packet.hasActiveRoute
                    state.copy(
                        navigation = packet,
                        rerouteRequestedAtMs = if (clearPending) null else state.rerouteRequestedAtMs,
                        rerouteReason = if (clearPending) null else state.rerouteReason,
                    )
                }
                offRouteMonitor.evaluate(packet, now)?.let { decision ->
                    _outboundCommands.tryEmit(
                        CommandPacket.RerouteRequest(
                            reason = decision.reason,
                            timestampMs = now,
                            latitude = packet.latitude,
                            longitude = packet.longitude,
                            bearingDeg = packet.bearingDeg,
                            offRouteMeters = decision.offRouteMeters.toFloat(),
                        ),
                    )
                    _uiState.update {
                        it.copy(rerouteRequestedAtMs = now, rerouteReason = decision.reason)
                    }
                }
            }
            is TelemetryPacket.NotificationSnapshot -> {
                _uiState.update {
                    it.copy(
                        activeNotifications = packet.active.sortedByDescending { n -> n.timestampMs },
                    )
                }
            }
            is TelemetryPacket.NotificationEvent -> {
                _uiState.update { state ->
                    when (packet.action) {
                        NotificationAction.POSTED -> {
                            val updated = (listOf(packet) + state.activeNotifications.filterNot { it.key == packet.key })
                                .sortedByDescending { it.timestampMs }
                                .take(MAX_NOTIFICATIONS)
                            state.copy(
                                activeNotifications = updated,
                                bannerNotification = packet,
                            )
                        }
                        NotificationAction.REMOVED -> {
                            state.copy(
                                activeNotifications = state.activeNotifications.filterNot { it.key == packet.key },
                                bannerNotification = if (state.bannerNotification?.key == packet.key) null else state.bannerNotification,
                            )
                        }
                    }
                }
            }
        }
    }

    fun togglePlayPause() {
        _outboundCommands.tryEmit(CommandPacket.MediaCommand(MediaAction.TOGGLE_PLAY_PAUSE))
    }

    fun skipNext() {
        _outboundCommands.tryEmit(CommandPacket.MediaCommand(MediaAction.NEXT))
    }

    fun skipPrevious() {
        _outboundCommands.tryEmit(CommandPacket.MediaCommand(MediaAction.PREVIOUS))
    }

    fun dismissNotification(key: String) {
        _outboundCommands.tryEmit(CommandPacket.DismissNotification(key))
        _uiState.update { state ->
            state.copy(
                activeNotifications = state.activeNotifications.filterNot { it.key == key },
                bannerNotification = if (state.bannerNotification?.key == key) null else state.bannerNotification,
            )
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(bannerNotification = null) }
    }

    fun setSpeedUnit(unit: SpeedUnit) {
        _uiState.update { it.copy(speedUnit = unit) }
    }

    fun setMediaExpanded(expanded: Boolean) {
        _uiState.update { it.copy(isMediaExpanded = expanded) }
    }

    fun toggleMediaExpanded() {
        _uiState.update { it.copy(isMediaExpanded = !it.isMediaExpanded) }
    }

    fun setShowMapBackground(enabled: Boolean) {
        _uiState.update { it.copy(showMapBackground = enabled) }
    }

    fun setMapStyle(style: MapStyleOption) {
        _uiState.update { it.copy(mapStyle = style) }
    }

    fun resetForTest() {
        _uiState.value = DashboardUiState()
        offRouteMonitor.reset()
        lastRoutePolyline = ""
        clock = System::currentTimeMillis
    }

    private const val MAX_NOTIFICATIONS = 20
}
