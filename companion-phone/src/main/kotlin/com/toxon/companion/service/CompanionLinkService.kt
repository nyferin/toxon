package com.toxon.companion.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.toxon.companion.CompanionApp
import com.toxon.companion.R
import com.toxon.companion.bluetooth.BluetoothClientSession
import com.toxon.companion.media.MediaControllerBridge
import com.toxon.companion.state.CompanionBridge
import com.toxon.companion.state.CompanionConnectionState
import com.toxon.companion.ui.CompanionSetupActivity
import com.toxon.protocol.BluetoothConstants
import com.toxon.protocol.CommandPacket
import com.toxon.protocol.TelemetryPacket
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Background daemon & foreground service running on the companion phone that maintains the Classic
 * Bluetooth RFCOMM connection to the dashboard, holds a partial wake lock while active, handles
 * exponential reconnect backoff, streams telemetry, and executes remote commands.
 */
class CompanionLinkService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var mediaBridge: MediaControllerBridge
    private lateinit var routeTracker: RouteTelemetryTracker
    private lateinit var compassTracker: CompassTelemetryTracker
    private var wakeLock: PowerManager.WakeLock? = null

    private var connectionLoopJob: Job? = null
    private var activeTargetAddress: String? = null
    private var locationFgsGranted = false

    @Volatile
    private var activeSession: BluetoothClientSession? = null
    private val reconnectSignal = Channel<Unit>(capacity = Channel.CONFLATED)

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_ON) {
                        Log.i(TAG, "Bluetooth ON detected; waking reconnect loop")
                        reconnectSignal.trySend(Unit)
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    reconnectSignal.trySend(Unit)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "CompanionLinkService created")
        mediaBridge = MediaControllerBridge(this)
        routeTracker = RouteTelemetryTracker(this)
        compassTracker = CompassTelemetryTracker(this)
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG)?.apply {
            setReferenceCounted(false)
        }
        registerBluetoothReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as CompanionApp
        val action = intent?.action

        if (action == ACTION_STOP) {
            Log.i(TAG, "Explicit stop requested")
            app.preferences.userManuallyStopped = true
            stopSelf()
            return START_NOT_STICKY
        }

        val launchedFromDaemon = action == ACTION_DAEMON_START || intent == null
        if (launchedFromDaemon && (!app.preferences.daemonAutoStartEnabled || app.preferences.userManuallyStopped)) {
            Log.i(
                TAG,
                "Ignoring daemon start (autoStart=${app.preferences.daemonAutoStartEnabled}, manualStop=${app.preferences.userManuallyStopped})",
            )
            stopSelf()
            return START_NOT_STICKY
        }

        if (!hasBluetoothConnectPermission()) {
            Log.w(TAG, "BLUETOOTH_CONNECT missing; stopping")
            CompanionBridge.updateConnectionState(
                CompanionConnectionState.Error("Bluetooth Connect permission is required"),
            )
            stopSelf()
            return START_NOT_STICKY
        }

        val targetAddress = intent?.getStringExtra(EXTRA_DEVICE_ADDRESS)
            ?: app.preferences.targetDeviceAddress
        val targetName = intent?.getStringExtra(EXTRA_DEVICE_NAME)
            ?: app.preferences.targetDeviceName
            ?: targetAddress

        if (targetAddress.isNullOrBlank()) {
            CompanionBridge.updateConnectionState(
                CompanionConnectionState.Error("Select a paired dashboard device first"),
            )
            stopSelf()
            return START_NOT_STICKY
        }

        if (!launchedFromDaemon) {
            app.preferences.userManuallyStopped = false
        }

        app.preferences.setTargetDevice(targetAddress, targetName)
        CompanionBridge.restoreSelectedDevice(targetAddress, targetName)
        CompanionDeviceHelper.syncDevicePresenceObservation(this, targetAddress)

        // Never downgrade an already-active location FGS when a background trigger fires
        val includeLocationType = locationFgsGranted ||
            !launchedFromDaemon ||
            hasBackgroundLocationPermission()
        val fgsStarted = startAsForeground(
            statusText = "Starting link to ${targetName ?: targetAddress}…",
            allowLocationType = includeLocationType,
        )
        if (!fgsStarted) {
            stopSelf()
            return START_NOT_STICKY
        }

        CompanionBridge.setServiceRunning(true)
        mediaBridge.start()
        compassTracker.start()
        if (locationFgsGranted) {
            routeTracker.refreshIfPermissionsChanged()
        } else {
            Log.i(TAG, "Running without location FGS type in background; GPS updates deferred until UI foreground")
        }

        val targetChanged = !targetAddress.equals(activeTargetAddress, ignoreCase = true)
        if (connectionLoopJob?.isActive != true || targetChanged) {
            activeTargetAddress = targetAddress
            activeSession?.close()
            connectionLoopJob?.cancel()
            connectionLoopJob = serviceScope.launch {
                runReconnectLoop(targetAddress, targetName ?: targetAddress)
            }
        } else {
            reconnectSignal.trySend(Unit)
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "CompanionLinkService destroyed")
        unregisterBluetoothReceiver()
        activeSession?.close()
        activeSession = null
        mediaBridge.stop()
        routeTracker.stop()
        compassTracker.stop()
        releaseWakeLock()
        CompanionBridge.setServiceRunning(false)
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    private suspend fun runReconnectLoop(targetAddress: String, targetName: String) {
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = btManager.adapter
        if (adapter == null) {
            CompanionBridge.updateConnectionState(CompanionConnectionState.Error("Bluetooth unavailable"))
            updateForegroundNotification("Bluetooth unavailable on this device")
            return
        }

        var attempt = 0
        while (serviceScope.isActive) {
            if (!adapter.isEnabled) {
                attempt++
                releaseWakeLock()
                CompanionBridge.updateConnectionState(
                    CompanionConnectionState.Reconnecting(targetName, attempt, "Bluetooth is off"),
                )
                updateForegroundNotification("Waiting for Bluetooth to turn on…")
                waitForRetryDelay(BACKOFF_MS.last())
                continue
            }

            acquireWakeLock()
            CompanionBridge.updateConnectionState(CompanionConnectionState.Connecting(targetName))
            updateForegroundNotification("Connecting to $targetName…")
            Log.i(TAG, "Attempting RFCOMM connect to $targetAddress (attempt=${attempt + 1})")

            val socket = try {
                val remote = adapter.getRemoteDevice(targetAddress)
                remote.createRfcommSocketToServiceRecord(BluetoothConstants.SERVICE_UUID).also {
                    it.connect()
                }
            } catch (e: IOException) {
                attempt++
                val delayMs = BACKOFF_MS[(attempt - 1).coerceAtMost(BACKOFF_MS.lastIndex)]
                Log.w(TAG, "RFCOMM connect failed (attempt=$attempt): ${e.message}")
                CompanionBridge.updateConnectionState(
                    CompanionConnectionState.Reconnecting(
                        targetName = targetName,
                        attempt = attempt,
                        reason = e.message ?: "Dashboard unreachable",
                    ),
                )
                updateForegroundNotification("Reconnecting to $targetName (attempt $attempt)…")
                waitForRetryDelay(delayMs)
                continue
            } catch (e: SecurityException) {
                Log.e(TAG, "SecurityException on RFCOMM connect: ${e.message}")
                CompanionBridge.updateConnectionState(
                    CompanionConnectionState.Error("Bluetooth permission denied: ${e.message}"),
                )
                stopSelf()
                return
            }

            // Connected! Reset backoff counter and run the session until it disconnects.
            attempt = 0
            Log.i(TAG, "RFCOMM connected to $targetAddress")
            val disconnected = CompletableDeferred<Throwable?>()
            val session = BluetoothClientSession(
                socket = socket,
                batteryProvider = ::readBatteryStatus,
                onCommand = { command -> handleRemoteCommand(targetName, command) },
                onDisconnected = { cause -> disconnected.complete(cause) },
            )
            activeSession = session
            session.start()

            CompanionBridge.updateConnectionState(
                CompanionConnectionState.Connected(targetName = targetName, remoteName = targetName),
            )
            updateForegroundNotification("Connected to $targetName")

            // Send handshake & initial state snapshot immediately
            session.send(
                TelemetryPacket.Handshake(
                    deviceName = Build.MODEL ?: "Android Phone",
                    appVersion = "1.0.0",
                ),
            )
            pushFullSnapshot(session)

            val streamJobs = launchTelemetryForwarders(session)

            val disconnectCause = disconnected.await()
            streamJobs.forEach { it.cancel() }
            activeSession = null

            if (serviceScope.isActive) {
                attempt++
                val delayMs = BACKOFF_MS[(attempt - 1).coerceAtMost(BACKOFF_MS.lastIndex)]
                Log.w(TAG, "RFCOMM disconnected: ${disconnectCause?.message ?: "closed"}; retrying in ${delayMs}ms")
                CompanionBridge.updateConnectionState(
                    CompanionConnectionState.Reconnecting(
                        targetName = targetName,
                        attempt = attempt,
                        reason = disconnectCause?.message ?: "Link dropped",
                    ),
                )
                updateForegroundNotification("Link lost — reconnecting to $targetName…")
                waitForRetryDelay(delayMs)
            }
        }
    }

    private fun launchTelemetryForwarders(session: BluetoothClientSession): List<Job> = listOf(
        serviceScope.launch {
            CompanionBridge.latestMedia.drop(1).collect { media ->
                session.send(media)
            }
        },
        serviceScope.launch {
            CompanionBridge.latestNavigation.drop(1).collect { nav ->
                session.send(nav)
            }
        },
        serviceScope.launch {
            CompanionBridge.notificationEvents.collect { event ->
                session.send(event)
            }
        },
    )

    private fun pushFullSnapshot(session: BluetoothClientSession) {
        val (batteryPct, isCharging) = readBatteryStatus()
        session.send(
            TelemetryPacket.Heartbeat(
                timestampMs = System.currentTimeMillis(),
                batteryPercent = batteryPct,
                isCharging = isCharging,
            ),
        )
        session.send(CompanionBridge.latestMedia.value)
        session.send(CompanionBridge.latestNavigation.value)
        session.send(TelemetryPacket.NotificationSnapshot(active = CompanionBridge.activeNotifications.value))
    }

    private fun handleRemoteCommand(targetName: String, command: CommandPacket) {
        when (command) {
            is CommandPacket.HandshakeAck -> {
                CompanionBridge.updateConnectionState(
                    CompanionConnectionState.Connected(
                        targetName = targetName,
                        remoteName = command.deviceName.ifBlank { targetName },
                    ),
                )
                updateForegroundNotification("Connected to ${command.deviceName.ifBlank { targetName }}")
            }
            is CommandPacket.HeartbeatAck -> Unit
            is CommandPacket.MediaCommand -> mediaBridge.handleCommand(command)
            is CommandPacket.DismissNotification -> CompanionBridge.requestDismissNotification(command.key)
            is CommandPacket.RerouteRequest ->
                CompanionBridge.requestRerouteFromDashboard(command.reason, command.offRouteMeters)
            CommandPacket.SyncRequest -> activeSession?.let(::pushFullSnapshot)
        }
    }

    private suspend fun waitForRetryDelay(delayMs: Long) {
        withTimeoutOrNull(delayMs) {
            reconnectSignal.receive()
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        val lock = wakeLock ?: return
        if (!lock.isHeld) {
            runCatching { lock.acquire() }
                .onSuccess { Log.i(TAG, "Acquired partial WakeLock") }
                .onFailure { Log.w(TAG, "Failed to acquire WakeLock: ${it.message}") }
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) {
            runCatching { lock.release() }
            Log.i(TAG, "Released partial WakeLock")
        }
    }

    private fun readBatteryStatus(): Pair<Int?, Boolean> {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return percent to charging
    }

    private fun startAsForeground(statusText: String, allowLocationType: Boolean): Boolean {
        val notification = buildNotification(statusText)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            locationFgsGranted = routeTracker.hasLocationPermission()
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0)
            return true
        }

        val wantsLocation = allowLocationType && routeTracker.hasLocationPermission()
        val primaryType = if (wantsLocation) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, primaryType)
            locationFgsGranted = wantsLocation
            return true
        } catch (e: SecurityException) {
            if (wantsLocation) {
                Log.w(TAG, "Location FGS not eligible from background; falling back to CONNECTED_DEVICE: ${e.message}")
                return startConnectedDeviceOnly(notification)
            }
            Log.e(TAG, "FGS SecurityException: ${e.message}")
            return false
        } catch (e: Throwable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                Log.w(TAG, "ForegroundServiceStartNotAllowedException: ${e.message}")
                if (wantsLocation) {
                    return startConnectedDeviceOnly(notification)
                }
                return false
            }
            throw e
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun startConnectedDeviceOnly(notification: Notification): Boolean {
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
            locationFgsGranted = false
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Fallback CONNECTED_DEVICE FGS failed: ${e.message}")
            false
        }
    }

    private fun updateForegroundNotification(statusText: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, CompanionSetupActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, CompanionLinkService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CompanionApp.CHANNEL_LINK_SERVICE)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Toxon Companion")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "Disconnect", stopPending)
            .build()
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasBackgroundLocationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun registerBluetoothReceiver() {
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
        }
        ContextCompat.registerReceiver(
            this,
            bluetoothReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    private fun unregisterBluetoothReceiver() {
        runCatching { unregisterReceiver(bluetoothReceiver) }
    }

    companion object {
        private const val TAG = "ToxonLinkService"
        private const val WAKELOCK_TAG = "Toxon:CompanionLink"
        private const val NOTIFICATION_ID = 2001
        private val BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)

        const val ACTION_START = "com.toxon.companion.action.START"
        const val ACTION_DAEMON_START = "com.toxon.companion.action.DAEMON_START"
        const val ACTION_STOP = "com.toxon.companion.action.STOP"
        const val EXTRA_DEVICE_ADDRESS = "extra_device_address"
        const val EXTRA_DEVICE_NAME = "extra_device_name"

        fun start(context: Context, address: String, name: String) {
            val intent = Intent(context, CompanionLinkService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_DEVICE_ADDRESS, address)
                putExtra(EXTRA_DEVICE_NAME, name)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startFromDaemon(context: Context, reason: String, resetManualStop: Boolean) {
            val app = context.applicationContext as? CompanionApp ?: return
            val prefs = app.preferences
            val address = prefs.targetDeviceAddress
            if (address.isNullOrBlank()) return
            if (!prefs.daemonAutoStartEnabled) return
            if (resetManualStop) {
                prefs.userManuallyStopped = false
            } else if (prefs.userManuallyStopped) {
                Log.i(TAG, "Daemon trigger '$reason' skipped because user stopped link")
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "Daemon trigger '$reason' skipped: missing BLUETOOTH_CONNECT")
                return
            }

            val intent = Intent(context, CompanionLinkService::class.java).apply {
                action = ACTION_DAEMON_START
                putExtra(EXTRA_DEVICE_ADDRESS, address)
                putExtra(EXTRA_DEVICE_NAME, prefs.targetDeviceName ?: address)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
                Log.i(TAG, "Daemon started CompanionLinkService (reason=$reason)")
            }.onFailure { err ->
                Log.w(TAG, "Daemon could not start FGS (reason=$reason): ${err.message}")
            }
        }

        fun stop(context: Context) {
            (context.applicationContext as? CompanionApp)?.preferences?.userManuallyStopped = true
            val intent = Intent(context, CompanionLinkService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
