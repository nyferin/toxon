package com.toxon.companion.service

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.toxon.companion.CompanionApp

/**
 * Bound automatically by the Android system whenever an associated dashboard device appears or
 * connects over Bluetooth, waking the companion daemon without opening the UI.
 */
@RequiresApi(Build.VERSION_CODES.S)
class ToxonCompanionDeviceService : CompanionDeviceService() {

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "CompanionDeviceService created; ensuring daemon link")
        CompanionLinkService.startFromDaemon(this, "companion_service_created", resetManualStop = false)
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        super.onDevicePresenceEvent(event)
        Log.i(TAG, "DevicePresenceEvent association=${event.associationId} event=${event.event}")
        when (event.event) {
            DevicePresenceEvent.EVENT_BT_CONNECTED,
            DevicePresenceEvent.EVENT_BLE_APPEARED,
            DevicePresenceEvent.EVENT_SELF_MANAGED_APPEARED,
            DevicePresenceEvent.EVENT_SELF_MANAGED_NEARBY,
            -> {
                CompanionLinkService.startFromDaemon(this, "cdm_presence_${event.event}", resetManualStop = true)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    @Deprecated("Deprecated in Java")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        @Suppress("DEPRECATION")
        super.onDeviceAppeared(associationInfo)
        val addr = associationInfo.deviceMacAddress?.toString()
        val app = application as CompanionApp
        if (addr == null || addr.equals(app.preferences.targetDeviceAddress, ignoreCase = true)) {
            Log.i(TAG, "Associated device appeared: $addr")
            CompanionLinkService.startFromDaemon(this, "cdm_device_appeared", resetManualStop = true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceAppeared(address: String) {
        @Suppress("DEPRECATION")
        super.onDeviceAppeared(address)
        val app = application as CompanionApp
        if (address.equals(app.preferences.targetDeviceAddress, ignoreCase = true)) {
            Log.i(TAG, "Associated device appeared (legacy): $address")
            CompanionLinkService.startFromDaemon(this, "cdm_device_appeared_legacy", resetManualStop = true)
        }
    }

    companion object {
        private const val TAG = "ToxonCDMService"
    }
}
