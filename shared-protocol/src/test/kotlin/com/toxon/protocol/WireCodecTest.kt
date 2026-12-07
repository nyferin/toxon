package com.toxon.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class WireCodecTest {

    @Test
    fun roundTripMultipleTelemetryPacketsOverChunkedStream() {
        val packets = listOf(
            TelemetryPacket.Handshake(deviceName = "Pixel 9"),
            TelemetryPacket.Heartbeat(timestampMs = 1_700_000_000L, batteryPercent = 82, isCharging = true),
            TelemetryPacket.MediaState(
                hasActiveSession = true,
                packageName = "com.spotify.music",
                appName = "Spotify",
                title = "Nightcall",
                artist = "Kavinsky",
                album = "OutRun",
                isPlaying = true,
                positionMs = 42_000L,
                durationMs = 258_000L,
                playbackSpeed = 1f,
                updatedAtEpochMs = 1_700_000_123L,
            ),
            TelemetryPacket.NotificationEvent(
                key = "0|com.whatsapp|1|null|1000",
                packageName = "com.whatsapp",
                appName = "WhatsApp",
                title = "Alex",
                text = "See you at the gas station in 10 min",
                timestampMs = 1_700_000_500L,
            ),
            TelemetryPacket.NavigationState(
                hasActiveRoute = true,
                maneuver = ManeuverType.TURN_RIGHT,
                primaryInstruction = "Turn right onto Sunset Blvd",
                secondaryInstruction = "Toward Vine St",
                nextStepInstruction = "Turn left onto Highland Ave",
                nextStepManeuver = ManeuverType.TURN_LEFT,
                distanceToTurnText = "350 m",
                etaText = "12:45 PM",
                remainingDistanceText = "8.4 km",
                routePolyline = "_p~iF~ps|U_ulLnnqC_mqNvxq`@",
                destinationLabel = "Hollywood Bowl",
                speedMps = 18.5f,
                bearingDeg = 142f,
                compassBearingDeg = 138.5f,
                latitude = 34.098,
                longitude = -118.326,
                accuracyMeters = 4.5f,
                sourceApp = "Google Maps",
                updatedAtEpochMs = 1_700_000_999L,
            ),
        )

        val out = ByteArrayOutputStream()
        packets.forEach { WireCodec.writeTelemetry(out, it) }

        // Simulate fragmented RFCOMM reads returning at most 7 bytes per read()
        val chunkedInput = ChunkedInputStream(ByteArrayInputStream(out.toByteArray()), maxChunkSize = 7)
        val decoded = buildList {
            while (true) {
                val next = WireCodec.readTelemetry(chunkedInput) ?: break
                add(next)
            }
        }

        assertEquals(packets, decoded)
    }

    @Test
    fun roundTripCommandPackets() {
        val commands = listOf(
            CommandPacket.HandshakeAck(deviceName = "Toxon Tab"),
            CommandPacket.HeartbeatAck(timestampMs = 123_456L),
            CommandPacket.MediaCommand(MediaAction.TOGGLE_PLAY_PAUSE),
            CommandPacket.DismissNotification(key = "notif-1"),
            CommandPacket.SyncRequest,
            CommandPacket.RerouteRequest(
                reason = RerouteReason.WRONG_DIRECTION,
                timestampMs = 987_654L,
                latitude = -6.2,
                longitude = 106.8,
                bearingDeg = 182.5f,
                offRouteMeters = 41.5f,
            ),
            CommandPacket.RerouteRequest(reason = RerouteReason.OFF_ROUTE, timestampMs = 1L),
        )

        val out = ByteArrayOutputStream()
        commands.forEach { WireCodec.writeCommand(out, it) }

        val input = ByteArrayInputStream(out.toByteArray())
        commands.forEach { expected ->
            assertEquals(expected, WireCodec.readCommand(input))
        }
        assertNull(WireCodec.readCommand(input))
    }

    @Test
    fun ignoresUnknownJsonFieldsForForwardCompatibility() {
        val futureJson = """{"type":"heartbeat","timestampMs":999,"batteryPercent":50,"futureFlag":true}"""
        val decoded = WireCodec.decodeTelemetry(futureJson)
        assertEquals(TelemetryPacket.Heartbeat(timestampMs = 999L, batteryPercent = 50), decoded)
    }

    @Test
    fun rejectsOversizedFrameHeader() {
        val badLength = BluetoothConstants.MAX_FRAME_SIZE_BYTES + 1
        val bytes = byteArrayOf(
            ((badLength ushr 24) and 0xFF).toByte(),
            ((badLength ushr 16) and 0xFF).toByte(),
            ((badLength ushr 8) and 0xFF).toByte(),
            (badLength and 0xFF).toByte(),
        )
        assertFailsWith<IOException> {
            WireCodec.readTelemetry(ByteArrayInputStream(bytes))
        }
    }

    @Test
    fun throwsEofOnTruncatedFrame() {
        val out = ByteArrayOutputStream()
        WireCodec.writeCommand(out, CommandPacket.SyncRequest)
        val truncated = out.toByteArray().copyOfRange(0, out.size() - 3)
        assertFailsWith<EOFException> {
            WireCodec.readCommand(ByteArrayInputStream(truncated))
        }
    }

    private class ChunkedInputStream(
        private val delegate: InputStream,
        private val maxChunkSize: Int,
    ) : InputStream() {
        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            delegate.read(b, off, minOf(len, maxChunkSize))
    }
}
