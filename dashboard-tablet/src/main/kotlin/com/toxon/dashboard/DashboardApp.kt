package com.toxon.dashboard

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.toxon.dashboard.state.DashboardPreferences
import com.toxon.dashboard.state.DashboardStateHolder

class DashboardApp : Application() {

    lateinit var preferences: DashboardPreferences
        private set

    override fun onCreate() {
        super.onCreate()
        preferences = DashboardPreferences(this)
        DashboardStateHolder.setSpeedUnit(preferences.speedUnit)
        DashboardStateHolder.setMediaExpanded(preferences.isMediaExpanded)
        DashboardStateHolder.setShowMapBackground(preferences.showMapBackground)
        DashboardStateHolder.setMapStyle(preferences.mapStyle)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_DASHBOARD_LINK,
                "Toxon Dashboard Listener",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps the Bluetooth RFCOMM dashboard server listening for your phone"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_DASHBOARD_LINK = "toxon_dashboard_link"
    }
}
