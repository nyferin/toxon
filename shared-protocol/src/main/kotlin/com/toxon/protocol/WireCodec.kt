package com.toxon.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * Length-prefixed UTF-8 JSON framing over RFCOMM byte streams.
 *
 * Frame layout:
 * - 4-byte big-endian signed integer length `N` (`1..MAX_FRAME_SIZE_BYTES`)
 * - `N` bytes of UTF-8 encoded JSON payload
 */
object WireCodec {

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "type"
    }

    fun encodeTelemetry(packet: TelemetryPacket): String =
        json.encodeToString(TelemetryPacket.serializer(), packet)

    fun decodeTelemetry(payload: String): TelemetryPacket =
        json.decodeFromString(TelemetryPacket.serializer(), payload)

    fun encodeCommand(packet: CommandPacket): String =
        json.encodeToString(CommandPacket.serializer(), packet)

    fun decodeCommand(payload: String): CommandPacket =
        json.decodeFromString(CommandPacket.serializer(), payload)

    @Throws(IOException::class)
    fun writeTelemetry(output: OutputStream, packet: TelemetryPacket) {
        writePacket(output, TelemetryPacket.serializer(), packet)
    }

    /**
     * Reads the next [TelemetryPacket] frame, or returns `null` if the stream closed cleanly at a frame boundary.
     */
    @Throws(IOException::class)
    fun readTelemetry(input: InputStream): TelemetryPacket? =
        readPacket(input, TelemetryPacket.serializer())

    @Throws(IOException::class)
    fun writeCommand(output: OutputStream, packet: CommandPacket) {
        writePacket(output, CommandPacket.serializer(), packet)
    }

    /**
     * Reads the next [CommandPacket] frame, or returns `null` if the stream closed cleanly at a frame boundary.
     */
    @Throws(IOException::class)
    fun readCommand(input: InputStream): CommandPacket? =
        readPacket(input, CommandPacket.serializer())

    @Throws(IOException::class)
    private fun <T> writePacket(
        output: OutputStream,
        serializer: KSerializer<T>,
        packet: T,
    ) {
        val payloadBytes = json.encodeToString(serializer, packet).toByteArray(Charsets.UTF_8)
        val length = payloadBytes.size
        if (length <= 0 || length > BluetoothConstants.MAX_FRAME_SIZE_BYTES) {
            throw IOException("Frame size out of bounds: $length bytes")
        }

        val header = byteArrayOf(
            ((length ushr 24) and 0xFF).toByte(),
            ((length ushr 16) and 0xFF).toByte(),
            ((length ushr 8) and 0xFF).toByte(),
            (length and 0xFF).toByte(),
        )
        output.write(header)
        output.write(payloadBytes)
        output.flush()
    }

    @Throws(IOException::class)
    private fun <T> readPacket(
        input: InputStream,
        serializer: KSerializer<T>,
    ): T? {
        val header = ByteArray(4)
        val firstByte = input.read()
        if (firstByte == -1) {
            return null // Clean EOF at frame boundary
        }
        header[0] = firstByte.toByte()
        readFully(input, header, offset = 1, length = 3)

        val length = ((header[0].toInt() and 0xFF) shl 24) or
            ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or
            (header[3].toInt() and 0xFF)

        if (length <= 0 || length > BluetoothConstants.MAX_FRAME_SIZE_BYTES) {
            throw IOException("Invalid frame length: $length")
        }

        val payloadBytes = ByteArray(length)
        readFully(input, payloadBytes, offset = 0, length = length)

        val payload = payloadBytes.toString(Charsets.UTF_8)
        return try {
            json.decodeFromString(serializer, payload)
        } catch (e: Exception) {
            throw IOException("Failed to decode wire frame", e)
        }
    }

    @Throws(IOException::class)
    private fun readFully(input: InputStream, buffer: ByteArray, offset: Int, length: Int) {
        var remaining = length
        var currentOffset = offset
        while (remaining > 0) {
            val read = input.read(buffer, currentOffset, remaining)
            if (read == -1) {
                throw EOFException("Stream ended unexpectedly while reading frame ($remaining bytes remaining)")
            }
            currentOffset += read
            remaining -= read
        }
    }
}
