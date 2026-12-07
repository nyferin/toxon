package com.toxon.companion.service

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.toxon.companion.CompanionApp

/**
 * Starts [CompanionLinkService] in daemon mode on device boot, app updates, Bluetooth power-on,
 * or Bluetooth ACL connections to the configured dashboard device.
 */
class CompanionAutoStartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val app = context.applicationContext as? CompanionApp ?: return
        val targetAddress = app.preferences.targetDeviceAddress

        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> {
                Log.i(TAG, "Daemon trigger received: $action")
                CompanionLinkService.startFromDaemon(context, action, resetManualStop = true)
            }
            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_ON) {
                    Log.i(TAG, "Bluetooth turned ON; starting daemon link if configured")
                    CompanionLinkService.startFromDaemon(context, "bt_state_on", resetManualStop = true)
                }
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                val deviceAddress = runCatching { device?.address }.getOrNull()
                if (!targetAddress.isNullOrBlank() &&
                    deviceAddress.equals(targetAddress, ignoreCase = true)
                ) {
                    Log.i(TAG, "Target dashboard ACL connected ($deviceAddress); waking daemon")
                    CompanionLinkService.startFromDaemon(context, "acl_connected", resetManualStop = true)
                }
            }
        }
    }

    companion object {
        private const val TAG = "ToxonAutoStart"
    }
}
