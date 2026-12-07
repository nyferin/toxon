package com.toxon.companion.state

import android.content.Context

class CompanionPreferences(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var targetDeviceAddress: String?
        get() = prefs.getString(KEY_TARGET_ADDRESS, null)
        set(value) {
            prefs.edit().putString(KEY_TARGET_ADDRESS, value).apply()
        }

    var targetDeviceName: String?
        get() = prefs.getString(KEY_TARGET_NAME, null)
        set(value) {
            prefs.edit().putString(KEY_TARGET_NAME, value).apply()
        }

    var daemonAutoStartEnabled: Boolean
        get() = prefs.getBoolean(KEY_DAEMON_AUTO_START, true)
        set(value) {
            prefs.edit().putBoolean(KEY_DAEMON_AUTO_START, value).apply()
        }

    var userManuallyStopped: Boolean
        get() = prefs.getBoolean(KEY_USER_MANUALLY_STOPPED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_USER_MANUALLY_STOPPED, value).apply()
        }

    var osmTravelProfileName: String?
        get() = prefs.getString(KEY_OSM_TRAVEL_PROFILE, null)
        set(value) {
            prefs.edit().putString(KEY_OSM_TRAVEL_PROFILE, value).apply()
        }

    var autoImportFromMaps: Boolean
        get() = prefs.getBoolean(KEY_AUTO_IMPORT_MAPS, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_IMPORT_MAPS, value).apply()
        }

    fun setTargetDevice(address: String?, name: String?) {
        prefs.edit()
            .putString(KEY_TARGET_ADDRESS, address)
            .putString(KEY_TARGET_NAME, name)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "toxon_companion_prefs"
        private const val KEY_TARGET_ADDRESS = "target_device_address"
        private const val KEY_TARGET_NAME = "target_device_name"
        private const val KEY_DAEMON_AUTO_START = "daemon_auto_start_enabled"
        private const val KEY_USER_MANUALLY_STOPPED = "user_manually_stopped"
        private const val KEY_OSM_TRAVEL_PROFILE = "osm_travel_profile"
        private const val KEY_AUTO_IMPORT_MAPS = "auto_import_from_maps"
    }
}
