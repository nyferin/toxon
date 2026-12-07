package com.toxon.dashboard.state

import android.content.Context

class DashboardPreferences(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var speedUnit: SpeedUnit
        get() {
            val stored = prefs.getString(KEY_SPEED_UNIT, SpeedUnit.KMH.name)
            return SpeedUnit.entries.firstOrNull { it.name == stored } ?: SpeedUnit.KMH
        }
        set(value) {
            prefs.edit().putString(KEY_SPEED_UNIT, value.name).apply()
        }

    var isMediaExpanded: Boolean
        get() = prefs.getBoolean(KEY_MEDIA_EXPANDED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_MEDIA_EXPANDED, value).apply()
        }

    var showMapBackground: Boolean
        get() = prefs.getBoolean(KEY_SHOW_MAP_BACKGROUND, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_MAP_BACKGROUND, value).apply()
        }

    var mapStyle: MapStyleOption
        get() {
            val stored = prefs.getString(KEY_MAP_STYLE, MapStyleOption.DARK.name)
            return MapStyleOption.entries.firstOrNull { it.name == stored } ?: MapStyleOption.DARK
        }
        set(value) {
            prefs.edit().putString(KEY_MAP_STYLE, value.name).apply()
        }

    companion object {
        private const val PREFS_NAME = "toxon_dashboard_prefs"
        private const val KEY_SPEED_UNIT = "speed_unit"
        private const val KEY_MEDIA_EXPANDED = "media_expanded"
        private const val KEY_SHOW_MAP_BACKGROUND = "show_map_background"
        private const val KEY_MAP_STYLE = "map_style"
    }
}
