package com.toxon.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Packets streamed from the companion phone (`:companion-phone`)
 * to the driving/riding dashboard (`:dashboard-tablet`).
 */
@Serializable
sealed interface TelemetryPacket {

    @Serializable
    @SerialName("handshake")
    data class Handshake(
        val protocolVersion: Int = BluetoothConstants.PROTOCOL_VERSION,
        val deviceName: String,
        val appVersion: String = "1.0.0",
    ) : TelemetryPacket

    @Serializable
    @SerialName("heartbeat")
    data class Heartbeat(
        val timestampMs: Long,
        val batteryPercent: Int? = null,
        val isCharging: Boolean = false,
    ) : TelemetryPacket

    @Serializable
    @SerialName("media_state")
    data class MediaState(
        val hasActiveSession: Boolean = false,
        val packageName: String? = null,
        val appName: String? = null,
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val isPlaying: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val playbackSpeed: Float = 1f,
        val updatedAtEpochMs: Long = 0L,
    ) : TelemetryPacket

    @Serializable
    @SerialName("notification_event")
    data class NotificationEvent(
        val key: String,
        val packageName: String,
        val appName: String,
        val title: String,
        val text: String,
        val timestampMs: Long,
        val category: String? = null,
        val isDismissible: Boolean = true,
        val action: NotificationAction = NotificationAction.POSTED,
    ) : TelemetryPacket

    @Serializable
    @SerialName("notification_snapshot")
    data class NotificationSnapshot(
        val active: List<NotificationEvent> = emptyList(),
    ) : TelemetryPacket

    @Serializable
    @SerialName("navigation_state")
    data class NavigationState(
        val hasActiveRoute: Boolean = false,
        val maneuver: ManeuverType = ManeuverType.NONE,
        val primaryInstruction: String = "",
        val secondaryInstruction: String = "",
        val nextStepInstruction: String = "",
        val nextStepManeuver: ManeuverType = ManeuverType.NONE,
        val distanceToTurnText: String = "",
        val etaText: String = "",
        val remainingDistanceText: String = "",
        val routePolyline: String = "",
        val destinationLabel: String = "",
        val speedMps: Float? = null,
        val bearingDeg: Float? = null,
        val compassBearingDeg: Float? = null,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val accuracyMeters: Float? = null,
        val sourceApp: String? = null,
        val updatedAtEpochMs: Long = 0L,
    ) : TelemetryPacket
}

@Serializable
enum class NotificationAction {
    POSTED,
    REMOVED,
}

@Serializable
enum class ManeuverType {
    NONE,
    STRAIGHT,
    TURN_LEFT,
    TURN_RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    SHARP_LEFT,
    SHARP_RIGHT,
    U_TURN_LEFT,
    U_TURN_RIGHT,
    ROUNDABOUT,
    MERGE,
    RAMP_LEFT,
    RAMP_RIGHT,
    ARRIVE,
}
