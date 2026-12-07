package com.toxon.dashboard.bluetooth

import android.bluetooth.BluetoothSocket
import android.os.SystemClock
import android.util.Log
import com.toxon.protocol.BluetoothConstants
import com.toxon.protocol.CommandPacket
import com.toxon.protocol.TelemetryPacket
import com.toxon.protocol.WireCodec
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Manages an accepted RFCOMM client connection on the dashboard device.
 *
 * Uses a single writer coroutine for outbound [CommandPacket] frames, a blocking reader loop for
 * inbound [TelemetryPacket] frames, and a watchdog timeout to detect silent out-of-range drops.
 */
class BluetoothServerSession(
    private val socket: BluetoothSocket,
    private val onTelemetry: (TelemetryPacket) -> Unit,
    private val onDisconnected: (Throwable?) -> Unit,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbound = Channel<CommandPacket>(capacity = Channel.BUFFERED)
    private val lastInboundElapsedMs = AtomicLong(SystemClock.elapsedRealtime())
    private val closed = AtomicBoolean(false)

    fun start() {
        lastInboundElapsedMs.set(SystemClock.elapsedRealtime())
        Log.i(TAG, "Server RFCOMM session started")

        scope.launch {
            try {
                val output = socket.outputStream
                for (command in outbound) {
                    WireCodec.writeCommand(output, command)
                }
            } catch (e: IOException) {
                Log.w(TAG, "Writer failed: ${e.message}")
                terminate(e)
            }
        }

        scope.launch {
            try {
                val input = socket.inputStream
                while (isActive && !closed.get()) {
                    val telemetry = WireCodec.readTelemetry(input) ?: break
                    lastInboundElapsedMs.set(SystemClock.elapsedRealtime())
                    onTelemetry(telemetry)
                }
                Log.i(TAG, "Reader reached EOF")
                terminate(null)
            } catch (e: IOException) {
                Log.w(TAG, "Reader failed: ${e.message}")
                terminate(e)
            }
        }

        scope.launch {
            while (isActive && !closed.get()) {
                delay(BluetoothConstants.HEARTBEAT_INTERVAL_MS)
                val silentMs = SystemClock.elapsedRealtime() - lastInboundElapsedMs.get()
                if (silentMs > BluetoothConstants.CONNECTION_TIMEOUT_MS) {
                    Log.w(TAG, "Phone silent for ${silentMs}ms; closing session")
                    terminate(IOException("Phone silent for ${silentMs}ms"))
                    break
                }
            }
        }
    }

    fun send(command: CommandPacket): Boolean {
        if (closed.get()) return false
        return outbound.trySend(command).isSuccess
    }

    private fun terminate(cause: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        Log.i(TAG, "Terminating server session: ${cause?.message ?: "closed"}")
        outbound.close()
        runCatching { socket.close() }
        scope.cancel()
        onDisconnected(cause)
    }

    override fun close() {
        terminate(null)
    }

    companion object {
        private const val TAG = "ToxonServer"
    }
}
