package com.toxon.companion.bluetooth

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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Manages a single active RFCOMM client [BluetoothSocket] session on the companion phone.
 *
 * All outbound packets are funneled through a single writer coroutine so frames are never interleaved.
 * A watchdog monitors inbound traffic and closes the socket if no packet arrives within
 * [BluetoothConstants.CONNECTION_TIMEOUT_MS].
 */
class BluetoothClientSession(
    private val socket: BluetoothSocket,
    private val batteryProvider: () -> Pair<Int?, Boolean>,
    private val onCommand: (CommandPacket) -> Unit,
    private val onDisconnected: (Throwable?) -> Unit,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbound = Channel<TelemetryPacket>(capacity = Channel.BUFFERED)
    private val lastInboundElapsedMs = AtomicLong(SystemClock.elapsedRealtime())
    private val closed = AtomicBoolean(false)

    private var readerJob: Job? = null
    private var writerJob: Job? = null
    private var heartbeatJob: Job? = null

    fun start() {
        lastInboundElapsedMs.set(SystemClock.elapsedRealtime())
        Log.i(TAG, "Client RFCOMM session started")

        writerJob = scope.launch {
            try {
                val output = socket.outputStream
                for (packet in outbound) {
                    WireCodec.writeTelemetry(output, packet)
                }
            } catch (e: IOException) {
                Log.w(TAG, "Writer failed: ${e.message}")
                terminate(e)
            }
        }

        readerJob = scope.launch {
            try {
                val input = socket.inputStream
                while (isActive && !closed.get()) {
                    val command = WireCodec.readCommand(input) ?: break
                    lastInboundElapsedMs.set(SystemClock.elapsedRealtime())
                    onCommand(command)
                }
                Log.i(TAG, "Reader reached EOF")
                terminate(null)
            } catch (e: IOException) {
                Log.w(TAG, "Reader failed: ${e.message}")
                terminate(e)
            }
        }

        heartbeatJob = scope.launch {
            while (isActive && !closed.get()) {
                delay(BluetoothConstants.HEARTBEAT_INTERVAL_MS)
                val silentForMs = SystemClock.elapsedRealtime() - lastInboundElapsedMs.get()
                if (silentForMs > BluetoothConstants.CONNECTION_TIMEOUT_MS) {
                    Log.w(TAG, "Heartbeat watchdog timed out after ${silentForMs}ms")
                    terminate(IOException("Connection timed out after ${silentForMs}ms without response"))
                    break
                }
                val (batteryPct, isCharging) = batteryProvider()
                send(
                    TelemetryPacket.Heartbeat(
                        timestampMs = System.currentTimeMillis(),
                        batteryPercent = batteryPct,
                        isCharging = isCharging,
                    ),
                )
            }
        }
    }

    fun send(packet: TelemetryPacket): Boolean {
        if (closed.get()) return false
        return outbound.trySend(packet).isSuccess
    }

    private fun terminate(cause: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        Log.i(TAG, "Terminating client session: ${cause?.message ?: "closed"}")
        outbound.close()
        runCatching { socket.close() }
        scope.cancel()
        onDisconnected(cause)
    }

    override fun close() {
        terminate(null)
    }

    companion object {
        private const val TAG = "ToxonClient"
    }
}
