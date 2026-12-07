package com.toxon.companion.service

import android.app.Notification
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.content.ContextCompat
import com.toxon.companion.CompanionApp
import com.toxon.companion.state.CompanionBridge
import com.toxon.protocol.NotificationAction
import com.toxon.protocol.TelemetryPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class DriveNotificationListener : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dismissCollectorJob: Job? = null
    private var bluetoothReceiverRegistered = false

    private val bluetoothDaemonReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val app = applicationContext as? CompanionApp ?: return
            val targetAddress = app.preferences.targetDeviceAddress
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_ON) {
                        Log.i(TAG, "Dynamic BT STATE_ON received; waking link daemon")
                        CompanionLinkService.startFromDaemon(
                            this@DriveNotificationListener,
                            "listener_bt_on",
                            resetManualStop = true,
                        )
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val addr = runCatching { device?.address }.getOrNull()
                    if (!targetAddress.isNullOrBlank() && addr.equals(targetAddress, ignoreCase = true)) {
                        Log.i(TAG, "Dynamic ACL_CONNECTED for target ($addr); waking link daemon")
                        CompanionLinkService.startFromDaemon(
                            this@DriveNotificationListener,
                            "listener_acl_connected",
                            resetManualStop = true,
                        )
                    }
                }
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "NotificationListener connected; ensuring companion daemon state")
        activeInstance = this
        CompanionBridge.setListenerBound(true)
        registerBluetoothDaemonReceiver()
        snapshotActiveNotifications()

        dismissCollectorJob?.cancel()
        dismissCollectorJob = serviceScope.launch {
            CompanionBridge.dismissRequests.collect { key ->
                runCatching { cancelNotification(key) }
            }
        }

        CompanionLinkService.startFromDaemon(
            this,
            "notification_listener_connected",
            resetManualStop = false,
        )
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (activeInstance === this) activeInstance = null
        dismissCollectorJob?.cancel()
        unregisterBluetoothDaemonReceiver()
        CompanionBridge.setListenerBound(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance === this) activeInstance = null
        unregisterBluetoothDaemonReceiver()
        serviceScope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        handlePostedNotification(sbn, emitEvent = true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (NavigationNotificationParser.isNavigationPackage(sbn.packageName)) {
            CompanionBridge.updateNavNotification(null)
            return
        }
        CompanionBridge.onNotificationRemoved(sbn.key, sbn.packageName)
    }

    private fun registerBluetoothDaemonReceiver() {
        if (bluetoothReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
        }
        ContextCompat.registerReceiver(
            this,
            bluetoothDaemonReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        bluetoothReceiverRegistered = true
    }

    private fun unregisterBluetoothDaemonReceiver() {
        if (!bluetoothReceiverRegistered) return
        runCatching { unregisterReceiver(bluetoothDaemonReceiver) }
        bluetoothReceiverRegistered = false
    }

    private fun snapshotActiveNotifications() {
        val current = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
        val filtered = mutableListOf<TelemetryPacket.NotificationEvent>()
        var foundNav = false

        for (sbn in current) {
            if (NavigationNotificationParser.isNavigationPackage(sbn.packageName) && sbn.isOngoing) {
                val parsed = parseNavFromSbn(sbn)
                if (parsed != null) {
                    CompanionBridge.updateNavNotification(parsed)
                    foundNav = true
                }
                continue
            }

            toNotificationEvent(sbn)?.let(filtered::add)
        }

        if (!foundNav) {
            CompanionBridge.updateNavNotification(null)
        }
        CompanionBridge.replaceActiveNotifications(filtered)
    }

    private fun handlePostedNotification(sbn: StatusBarNotification, emitEvent: Boolean) {
        if (NavigationNotificationParser.isNavigationPackage(sbn.packageName)) {
            if (sbn.isOngoing) {
                parseNavFromSbn(sbn)?.let { CompanionBridge.updateNavNotification(it) }
            }
            return
        }

        val event = toNotificationEvent(sbn) ?: return
        if (emitEvent) {
            CompanionBridge.onNotificationPosted(event)
        }
    }

    private fun parseNavFromSbn(sbn: StatusBarNotification): com.toxon.companion.state.ParsedNavNotification? {
        val extras = sbn.notification.extras
        return NavigationNotificationParser.parse(
            packageName = sbn.packageName,
            appName = resolveAppName(sbn.packageName),
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            timestampMs = sbn.postTime,
            progress = extras.getInt(Notification.EXTRA_PROGRESS, -1),
            progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, -1),
            template = extras.getString(Notification.EXTRA_TEMPLATE),
            shortCriticalText = extras.getCharSequence("android.shortCriticalText")?.toString(),
        )
    }

    private fun toNotificationEvent(sbn: StatusBarNotification): TelemetryPacket.NotificationEvent? {
        val notification = sbn.notification
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val body = bigText.ifBlank { shortText }
        val isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0

        val forward = NotificationFilter.shouldForward(
            packageName = sbn.packageName,
            isOngoing = sbn.isOngoing,
            isGroupSummary = isGroupSummary,
            category = notification.category,
            title = title,
            text = body,
        )
        if (!forward) return null

        return TelemetryPacket.NotificationEvent(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = resolveAppName(sbn.packageName),
            title = title.ifBlank { resolveAppName(sbn.packageName) },
            text = body.take(MAX_NOTIFICATION_TEXT_LENGTH),
            timestampMs = sbn.postTime,
            category = notification.category,
            isDismissible = sbn.isClearable,
            action = NotificationAction.POSTED,
        )
    }

    private fun resolveAppName(packageName: String): String =
        runCatching {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)

    companion object {
        private const val TAG = "ToxonNotifListener"
        private const val MAX_NOTIFICATION_TEXT_LENGTH = 280

        @Volatile
        private var activeInstance: DriveNotificationListener? = null

        fun requestNavSnapshotNow(): Boolean {
            val listener = activeInstance ?: return false
            listener.serviceScope.launch {
                val current = runCatching { listener.activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
                val navSbn = current.firstOrNull {
                    NavigationNotificationParser.isNavigationPackage(it.packageName) && it.isOngoing
                }
                if (navSbn != null) {
                    listener.parseNavFromSbn(navSbn)?.let { CompanionBridge.updateNavNotification(it) }
                }
            }
            return true
        }
    }
}
