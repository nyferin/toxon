package com.toxon.dashboard.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.toxon.dashboard.DashboardApp
import com.toxon.dashboard.R
import com.toxon.dashboard.bluetooth.BluetoothServerSession
import com.toxon.dashboard.state.DashboardConnectionState
import com.toxon.dashboard.state.DashboardStateHolder
import com.toxon.dashboard.ui.DashboardActivity
import com.toxon.protocol.BluetoothConstants
import com.toxon.protocol.CommandPacket
import com.toxon.protocol.TelemetryPacket
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground service running on the dashboard device that listens on an RFCOMM server socket
 * for the companion phone, routes incoming telemetry to [DashboardStateHolder], and sends
 * user commands back over the active socket.
 */
class DashboardLinkService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverLoopJob: Job? = null
    private var commandForwarderJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var serverSocket: BluetoothServerSocket? = null

    @Volatile
    private var activeSession: BluetoothServerSession? = null

    private val bluetoothStateSignal = Channel<Unit>(capacity = Channel.CONFLATED)

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    closeServerSocket()
                    activeSession?.close()
                }
                bluetoothStateSignal.trySend(Unit)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)?.apply {
            setReferenceCounted(false)
        }
        ContextCompat.registerReceiver(
            this,
            bluetoothReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!hasBluetoothConnectPermission()) {
            DashboardStateHolder.updateConnectionState(DashboardConnectionState.PermissionRequired)
            stopSelf()
            return START_NOT_STICKY
        }

        startAsForeground("Waiting for companion phone…")
        DashboardStateHolder.setServiceRunning(true)

        if (commandForwarderJob == null || commandForwarderJob?.isActive != true) {
            commandForwarderJob = serviceScope.launch {
                DashboardStateHolder.outboundCommands.collect { command ->
                    activeSession?.send(command)
                }
            }
        }

        if (serverLoopJob == null || serverLoopJob?.isActive != true) {
            serverLoopJob = serviceScope.launch {
                runServerLoop()
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(bluetoothReceiver) }
        closeServerSocket()
        activeSession?.close()
        activeSession = null
        releaseWakeLock()
        DashboardStateHolder.setServiceRunning(false)
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    private suspend fun runServerLoop() {
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = btManager.adapter
        if (adapter == null) {
            DashboardStateHolder.updateConnectionState(
                DashboardConnectionState.Error("Bluetooth unavailable on this device"),
            )
            updateNotification("Bluetooth unavailable")
            return
        }

        while (serviceScope.isActive) {
            if (!adapter.isEnabled) {
                releaseWakeLock()
                DashboardStateHolder.updateConnectionState(DashboardConnectionState.BluetoothDisabled)
                updateNotification("Bluetooth is turned off")
                withTimeoutOrNull(3_000L) { bluetoothStateSignal.receive() }
                continue
            }

            val listeningSocket = try {
                adapter.listenUsingRfcommWithServiceRecord(
                    BluetoothConstants.SERVICE_NAME,
                    BluetoothConstants.SERVICE_UUID,
                )
            } catch (e: IOException) {
                DashboardStateHolder.updateConnectionState(
                    DashboardConnectionState.Error(e.message ?: "Failed to open RFCOMM server"),
                )
                delay(2_000L)
                continue
            } catch (e: SecurityException) {
                DashboardStateHolder.updateConnectionState(DashboardConnectionState.PermissionRequired)
                stopSelf()
                return
            }

            serverSocket = listeningSocket
            if (activeSession == null) {
                DashboardStateHolder.updateConnectionState(DashboardConnectionState.Listening)
                updateNotification("Waiting for companion phone…")
            }

            try {
                while (serviceScope.isActive) {
                    val clientSocket = listeningSocket.accept()
                    val remoteFallbackName = runCatching { clientSocket.remoteDevice.name }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: "Companion Phone"
                    Log.i(TAG, "Accepted RFCOMM client: $remoteFallbackName")

                    // Replace any stale session with the newly accepted connection
                    activeSession?.close()

                    lateinit var session: BluetoothServerSession
                    session = BluetoothServerSession(
                        socket = clientSocket,
                        onTelemetry = { packet -> handleTelemetry(session, packet) },
                        onDisconnected = { cause ->
                            if (activeSession === session) {
                                Log.w(TAG, "Active client disconnected: ${cause?.message ?: "closed"}")
                                activeSession = null
                                releaseWakeLock()
                                DashboardStateHolder.onClientDisconnected()
                                updateNotification("Waiting for companion phone…")
                            }
                        },
                    )
                    activeSession = session
                    acquireWakeLock()
                    DashboardStateHolder.updateConnectionState(
                        DashboardConnectionState.Connected(remoteFallbackName),
                    )
                    updateNotification("Connected to $remoteFallbackName")
                    session.start()
                    session.send(
                        CommandPacket.HandshakeAck(
                            deviceName = Build.MODEL ?: "Toxon Dashboard",
                        ),
                    )
                    session.send(CommandPacket.SyncRequest)
                }
            } catch (_: IOException) {
                // Server socket closed (e.g. Bluetooth toggled or service stopping); loop will retry.
                closeServerSocket()
                delay(1_000L)
            }
        }
    }

    private fun handleTelemetry(session: BluetoothServerSession, packet: TelemetryPacket) {
        when (packet) {
            is TelemetryPacket.Handshake -> {
                session.send(
                    CommandPacket.HandshakeAck(
                        deviceName = Build.MODEL ?: "Toxon Dashboard",
                    ),
                )
                session.send(CommandPacket.SyncRequest)
                updateNotification("Connected to ${packet.deviceName.ifBlank { "Companion Phone" }}")
            }
            is TelemetryPacket.Heartbeat -> {
                session.send(CommandPacket.HeartbeatAck(timestampMs = packet.timestampMs))
            }
            else -> Unit
        }
        DashboardStateHolder.onTelemetryReceived(packet)
    }

    private fun closeServerSocket() {
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        val lock = wakeLock ?: return
        if (!lock.isHeld) {
            runCatching { lock.acquire() }
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) {
            runCatching { lock.release() }
        }
    }

    private fun startAsForeground(statusText: String) {
        val notification = buildNotification(statusText)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
    }

    private fun updateNotification(statusText: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, DashboardActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, DashboardLinkService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, DashboardApp.CHANNEL_DASHBOARD_LINK)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Toxon Dashboard")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val TAG = "ToxonDashboardSvc"
        private const val WAKELOCK_TAG = "Toxon:DashboardLink"
        private const val NOTIFICATION_ID = 3001
        const val ACTION_START = "com.toxon.dashboard.action.START"
        const val ACTION_STOP = "com.toxon.dashboard.action.STOP"

        fun start(context: Context) {
            val intent = Intent(context, DashboardLinkService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, DashboardLinkService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
