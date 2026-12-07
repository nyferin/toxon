package com.toxon.protocol

import java.util.UUID

object BluetoothConstants {
    const val SERVICE_NAME: String = "ToxonLink"
    const val SERVICE_UUID_STRING: String = "7c8c5b40-9f12-4a6b-9d3e-8f2a1b4c6d01"
    val SERVICE_UUID: UUID = UUID.fromString(SERVICE_UUID_STRING)

    const val PROTOCOL_VERSION: Int = 1
    const val MAX_FRAME_SIZE_BYTES: Int = 256 * 1024

    const val HEARTBEAT_INTERVAL_MS: Long = 5_000L
    const val CONNECTION_TIMEOUT_MS: Long = 15_000L
}
