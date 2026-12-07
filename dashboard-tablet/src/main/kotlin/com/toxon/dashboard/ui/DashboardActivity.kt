package com.toxon.dashboard.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.toxon.dashboard.DashboardApp
import com.toxon.dashboard.service.DashboardLinkService
import com.toxon.dashboard.state.DashboardConnectionState
import com.toxon.dashboard.state.DashboardStateHolder

class DashboardActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enterImmersiveMode()

        setContent {
            ToxonDashboardTheme {
                val uiState by DashboardStateHolder.uiState.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current
                var showSettings by remember { mutableStateOf(false) }
                var hasPermissions by remember { mutableStateOf(hasRequiredPermissions()) }
                var isIgnoringBattery by remember { mutableStateOf(isIgnoringBatteryOptimizations()) }
                var networkStatus by remember { mutableStateOf(queryNetworkAccessStatus()) }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) {
                    hasPermissions = hasRequiredPermissions()
                    if (hasPermissions) {
                        DashboardLinkService.start(this@DashboardActivity)
                    } else {
                        DashboardStateHolder.updateConnectionState(
                            DashboardConnectionState.PermissionRequired,
                        )
                    }
                }

                val batteryLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult(),
                ) {
                    isIgnoringBattery = isIgnoringBatteryOptimizations()
                }

                val networkSettingsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult(),
                ) {
                    networkStatus = queryNetworkAccessStatus()
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            hasPermissions = hasRequiredPermissions()
                            isIgnoringBattery = isIgnoringBatteryOptimizations()
                            networkStatus = queryNetworkAccessStatus()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                LaunchedEffect(hasPermissions) {
                    if (hasPermissions) {
                        DashboardLinkService.start(this@DashboardActivity)
                    } else {
                        DashboardStateHolder.updateConnectionState(
                            DashboardConnectionState.PermissionRequired,
                        )
                        permissionLauncher.launch(requiredRuntimePermissions())
                    }
                }

                DashboardScreen(
                    state = uiState,
                    onPreviousTrack = DashboardStateHolder::skipPrevious,
                    onTogglePlayPause = DashboardStateHolder::togglePlayPause,
                    onNextTrack = DashboardStateHolder::skipNext,
                    onToggleMediaExpanded = {
                        val next = !uiState.isMediaExpanded
                        (application as DashboardApp).preferences.isMediaExpanded = next
                        DashboardStateHolder.setMediaExpanded(next)
                    },
                    onDismissBanner = DashboardStateHolder::dismissBanner,
                    onDismissNotification = DashboardStateHolder::dismissNotification,
                    onOpenSettings = {
                        isIgnoringBattery = isIgnoringBatteryOptimizations()
                        networkStatus = queryNetworkAccessStatus()
                        showSettings = true
                    },
                )

                if (showSettings) {
                    DashboardSettingsSheet(
                        state = uiState,
                        hasBluetoothPermissions = hasPermissions,
                        isIgnoringBatteryOptimizations = isIgnoringBattery,
                        hasInternetAccess = networkStatus.hasInternetAccess,
                        isBackgroundDataRestricted = networkStatus.isBackgroundDataRestricted,
                        onDismiss = { showSettings = false },
                        onRequestPermissions = {
                            permissionLauncher.launch(requiredRuntimePermissions())
                        },
                        onRequestBatteryUnrestricted = {
                            val intent = if (!isIgnoringBattery) {
                                Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    "package:$packageName".toUri(),
                                )
                            } else {
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            }
                            runCatching { batteryLauncher.launch(intent) }
                                .onFailure {
                                    runCatching {
                                        batteryLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                    }
                                }
                        },
                        onOpenNetworkSettings = {
                            val primaryIntent = if (networkStatus.isBackgroundDataRestricted && networkStatus.hasInternetAccess) {
                                Intent(
                                    Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS,
                                    "package:$packageName".toUri(),
                                )
                            } else {
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    "package:$packageName".toUri(),
                                )
                            }
                            runCatching { networkSettingsLauncher.launch(primaryIntent) }
                                .onFailure {
                                    runCatching {
                                        networkSettingsLauncher.launch(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                "package:$packageName".toUri(),
                                            ),
                                        )
                                    }
                                }
                        },
                        onMakeDiscoverable = {
                            val discoverableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180)
                            }
                            runCatching { startActivity(discoverableIntent) }
                        },
                        onToggleServer = {
                            if (uiState.serviceRunning) {
                                DashboardLinkService.stop(this@DashboardActivity)
                            } else if (hasPermissions) {
                                DashboardLinkService.start(this@DashboardActivity)
                            }
                        },
                        onSelectSpeedUnit = { unit ->
                            (application as DashboardApp).preferences.speedUnit = unit
                            DashboardStateHolder.setSpeedUnit(unit)
                        },
                        onToggleMapBackground = { enabled ->
                            (application as DashboardApp).preferences.showMapBackground = enabled
                            DashboardStateHolder.setShowMapBackground(enabled)
                        },
                        onSelectMapStyle = { style ->
                            (application as DashboardApp).preferences.mapStyle = style
                            DashboardStateHolder.setMapStyle(style)
                        },
                    )
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enterImmersiveMode()
        }
    }

    private fun enterImmersiveMode() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun requiredRuntimePermissions(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    private fun hasRequiredPermissions(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val powerManager = getSystemService(POWER_SERVICE) as? PowerManager ?: return true
        return powerManager.isIgnoringBatteryOptimizations(packageName)
    }

    private fun queryNetworkAccessStatus(): NetworkAccessStatus {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkAccessStatus(hasInternetAccess = false, isBackgroundDataRestricted = false)
        val activeNetwork = cm.activeNetwork
        val capabilities = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val hasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val isBackgroundRestricted =
            cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        return NetworkAccessStatus(
            hasInternetAccess = hasInternet,
            isBackgroundDataRestricted = isBackgroundRestricted,
        )
    }

    private data class NetworkAccessStatus(
        val hasInternetAccess: Boolean,
        val isBackgroundDataRestricted: Boolean,
    )
}
