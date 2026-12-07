package com.toxon.companion.service

import android.annotation.SuppressLint
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Wraps [CompanionDeviceManager] association, device presence observation, and battery exemption
 * checks so the companion app receives OS-level background execution and wakeup support.
 */
object CompanionDeviceHelper {

    private const val TAG = "ToxonCDM"

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isDeviceAssociated(context: Context, address: String?): Boolean {
        if (address.isNullOrBlank() || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val normalized = address.uppercase()
        val manager = context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
            ?: return false

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.myAssociations.any { info ->
                    info.deviceMacAddress?.toString()?.equals(normalized, ignoreCase = true) == true
                }
            } else {
                @Suppress("DEPRECATION")
                manager.associations.any { it.equals(normalized, ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    fun associateDevice(
        context: Context,
        address: String,
        onIntentSender: (IntentSender) -> Unit,
        onAssociated: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            onFailure("CompanionDeviceManager requires Android 8.0+")
            return
        }
        val manager = context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
        if (manager == null) {
            onFailure("CompanionDeviceManager unavailable on this device")
            return
        }

        val normalized = address.uppercase()
        if (isDeviceAssociated(context, normalized)) {
            syncDevicePresenceObservation(context, normalized)
            onAssociated()
            return
        }

        val filter = BluetoothDeviceFilter.Builder()
            .setAddress(normalized)
            .build()

        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) {
                    onIntentSender(intentSender)
                }

                override fun onAssociationCreated(associationInfo: AssociationInfo) {
                    Log.i(TAG, "Companion association created: id=${associationInfo.id} addr=${associationInfo.deviceMacAddress}")
                    syncDevicePresenceObservation(context, normalized)
                    onAssociated()
                }

                override fun onFailure(errorCode: Int, error: CharSequence?) {
                    val msg = error?.toString().orEmpty().ifBlank { "Error code $errorCode" }
                    Log.w(TAG, "Association failed ($errorCode): $msg")
                    onFailure(msg)
                }

                override fun onFailure(error: CharSequence?) {
                    val msg = error?.toString().orEmpty().ifBlank { "Association failed" }
                    Log.w(TAG, "Association failed: $msg")
                    onFailure(msg)
                }
            }
            manager.associate(request, ContextCompat.getMainExecutor(context), callback)
        } else {
            @Suppress("DEPRECATION")
            manager.associate(
                request,
                object : CompanionDeviceManager.Callback() {
                    @Deprecated("Deprecated in Java")
                    override fun onDeviceFound(chooserLauncher: IntentSender) {
                        onIntentSender(chooserLauncher)
                    }

                    override fun onFailure(error: CharSequence?) {
                        onFailure(error?.toString().orEmpty().ifBlank { "Association failed" })
                    }
                },
                null,
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun syncDevicePresenceObservation(context: Context, address: String?) {
        if (address.isNullOrBlank() || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val manager = context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
            ?: return
        val normalized = address.uppercase()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                val info = manager.myAssociations.firstOrNull {
                    it.deviceMacAddress?.toString()?.equals(normalized, ignoreCase = true) == true
                } ?: return
                val request = ObservingDevicePresenceRequest.Builder()
                    .setAssociationId(info.id)
                    .build()
                manager.startObservingDevicePresence(request)
                Log.i(TAG, "Started device presence observation for association ${info.id}")
            } else {
                if (isDeviceAssociated(context, normalized)) {
                    @Suppress("DEPRECATION")
                    manager.startObservingDevicePresence(normalized)
                    Log.i(TAG, "Started legacy device presence observation for $normalized")
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Could not start observing device presence: ${err.message}")
        }
    }
}
