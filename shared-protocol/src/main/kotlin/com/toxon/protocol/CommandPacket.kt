package com.toxon.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Commands sent from the dashboard (`:dashboard-tablet`) back to the companion phone (`:companion-phone`).
 */
@Serializable
sealed interface CommandPacket {

    @Serializable
    @SerialName("handshake_ack")
    data class HandshakeAck(
        val protocolVersion: Int = BluetoothConstants.PROTOCOL_VERSION,
        val deviceName: String,
    ) : CommandPacket

    @Serializable
    @SerialName("heartbeat_ack")
    data class HeartbeatAck(
        val timestampMs: Long,
    ) : CommandPacket

    @Serializable
    @SerialName("media_command")
    data class MediaCommand(
        val action: MediaAction,
    ) : CommandPacket

    @Serializable
    @SerialName("dismiss_notification")
    data class DismissNotification(
        val key: String,
    ) : CommandPacket

    @Serializable
    @SerialName("sync_request")
    data object SyncRequest : CommandPacket

    /**
     * Dashboard detected the vehicle left (or is heading away from) the designated route and asks
     * the companion phone to compute a fresh route from the current position.
     */
    @Serializable
    @SerialName("reroute_request")
    data class RerouteRequest(
        val reason: RerouteReason,
        val timestampMs: Long,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val bearingDeg: Float? = null,
        val offRouteMeters: Float? = null,
    ) : CommandPacket
}

@Serializable
enum class RerouteReason {
    /** Vehicle is laterally far from the route line. */
    OFF_ROUTE,

    /** Vehicle is near the route but moving against / away from the route direction. */
    WRONG_DIRECTION,
}

@Serializable
enum class MediaAction {
    PLAY,
    PAUSE,
    TOGGLE_PLAY_PAUSE,
    NEXT,
    PREVIOUS,
}
