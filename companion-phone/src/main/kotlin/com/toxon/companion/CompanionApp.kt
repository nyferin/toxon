package com.toxon.companion

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.toxon.companion.service.CompanionDeviceHelper
import com.toxon.companion.service.OsmTravelProfile
import com.toxon.companion.state.CompanionBridge
import com.toxon.companion.state.CompanionPreferences

class CompanionApp : Application() {

    lateinit var preferences: CompanionPreferences
        private set

    override fun onCreate() {
        super.onCreate()
        preferences = CompanionPreferences(this)
        CompanionBridge.restoreSelectedDevice(
            address = preferences.targetDeviceAddress,
            name = preferences.targetDeviceName,
        )
        CompanionBridge.setDaemonEnabled(preferences.daemonAutoStartEnabled)
        CompanionBridge.restoreNavigationPreferences(
            travelProfile = OsmTravelProfile.fromStorageKey(preferences.osmTravelProfileName),
            autoImportFromMaps = preferences.autoImportFromMaps,
        )
        CompanionDeviceHelper.syncDevicePresenceObservation(this, preferences.targetDeviceAddress)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_LINK_SERVICE,
                "Toxon Bluetooth Link",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps the Bluetooth dashboard link active while driving or riding"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_LINK_SERVICE = "toxon_companion_link"
    }
}
