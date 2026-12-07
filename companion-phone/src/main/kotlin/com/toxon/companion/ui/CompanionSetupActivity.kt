package com.toxon.companion.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.toxon.companion.CompanionApp
import com.toxon.companion.service.ActiveRoute
import com.toxon.companion.service.CompanionDeviceHelper
import com.toxon.companion.service.CompanionLinkService
import com.toxon.companion.service.GeocodedPlace
import com.toxon.companion.service.MapsAccessibilityService
import com.toxon.companion.service.OsmTravelProfile
import com.toxon.companion.service.OsrmRouteEngine
import com.toxon.companion.state.CompanionBridge
import com.toxon.companion.state.CompanionConnectionState
import com.toxon.protocol.TelemetryPacket
import kotlin.math.roundToInt

private val CompanionColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF04131C),
    secondary = Color(0xFF22C55E),
    background = Color(0xFF0B1120),
    surface = Color(0xFF131C31),
    surfaceVariant = Color(0xFF1E293B),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8),
    error = Color(0xFFEF4444),
)

data class PairedDeviceItem(
    val name: String,
    val address: String,
)

class CompanionSetupActivity : ComponentActivity() {

    private var lastCheckedClipTimestampMs: Long = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleDestinationIntent(intent)
        setContent {
            MaterialTheme(colorScheme = CompanionColors) {
                CompanionSetupRoute()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDestinationIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            tryImportMapsLinkFromClipboard()
        }
    }

    private fun tryImportMapsLinkFromClipboard() {
        val clipText = readMapsLinkFromClipboard(this, forceRead = false, lastCheckedClipTimestampMs) { newTs ->
            lastCheckedClipTimestampMs = newTs
        } ?: return
        if (!CompanionBridge.shouldAutoImportClipboard(clipText)) return
        CompanionBridge.setRouteDestinationQuery(clipText, manual = true)
        Toast.makeText(this, "Captured Google Maps route link", Toast.LENGTH_SHORT).show()
    }

    private fun handleDestinationIntent(intent: Intent?) {
        if (intent == null) return
        val candidate = when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
                listOf(subject, text).filter { it.isNotBlank() }.joinToString("\n")
            }
            Intent.ACTION_VIEW -> intent.dataString.orEmpty()
            else -> ""
        }.trim()
        if (candidate.isNotBlank()) {
            CompanionBridge.setRouteDestinationQuery(candidate, manual = true)
            Toast.makeText(this, "Resolving route for shared destination…", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun CompanionSetupRoute() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = context.applicationContext as CompanionApp

    var refreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshTick++
    }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        refreshTick++
    }

    val selectedAddress by CompanionBridge.selectedDeviceAddress.collectAsStateWithLifecycle()
    val selectedName by CompanionBridge.selectedDeviceName.collectAsStateWithLifecycle()

    val companionAssociationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            CompanionDeviceHelper.syncDevicePresenceObservation(context, selectedAddress)
        }
        refreshTick++
    }

    val settingsResultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        refreshTick++
    }

    val connectionState by CompanionBridge.connectionState.collectAsStateWithLifecycle()
    val serviceRunning by CompanionBridge.serviceRunning.collectAsStateWithLifecycle()
    val daemonEnabled by CompanionBridge.daemonEnabled.collectAsStateWithLifecycle()
    val accessibilityBound by CompanionBridge.accessibilityServiceBound.collectAsStateWithLifecycle()
    val routeDestinationQuery by CompanionBridge.routeDestinationQuery.collectAsStateWithLifecycle()
    val routeStatusText by CompanionBridge.routeStatusText.collectAsStateWithLifecycle()
    val travelProfile by CompanionBridge.travelProfile.collectAsStateWithLifecycle()
    val autoImportFromMaps by CompanionBridge.autoImportFromMaps.collectAsStateWithLifecycle()
    val routeAlternatives by CompanionBridge.routeAlternatives.collectAsStateWithLifecycle()
    val selectedRouteIndex by CompanionBridge.selectedRouteIndex.collectAsStateWithLifecycle()
    val placeSearchResults by CompanionBridge.placeSearchResults.collectAsStateWithLifecycle()
    val isFetchingRoute by CompanionBridge.isFetchingRoute.collectAsStateWithLifecycle()
    val latestMedia by CompanionBridge.latestMedia.collectAsStateWithLifecycle()
    val latestNav by CompanionBridge.latestNavigation.collectAsStateWithLifecycle()
    val activeNotifications by CompanionBridge.activeNotifications.collectAsStateWithLifecycle()

    val hasBluetoothConnect = remember(refreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
    }
    val hasPostNotifications = remember(refreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }
    val hasFineLocation = remember(refreshTick) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }
    val hasCoarseLocation = remember(refreshTick) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }
    val hasAnyLocation = hasFineLocation || hasCoarseLocation
    val hasBackgroundLocation = remember(refreshTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
    }
    val hasNotificationAccess = remember(refreshTick) {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }
    val hasMapsAccessibility = remember(refreshTick, accessibilityBound) {
        accessibilityBound || isMapsAccessibilityEnabled(context)
    }
    val isIgnoringBatteryOptimizations = remember(refreshTick) {
        CompanionDeviceHelper.isIgnoringBatteryOptimizations(context)
    }
    val isDeviceAssociated = remember(refreshTick, selectedAddress) {
        CompanionDeviceHelper.isDeviceAssociated(context, selectedAddress)
    }

    val pairedDevices = remember(refreshTick, hasBluetoothConnect) {
        if (hasBluetoothConnect) loadPairedDevices(context) else emptyList()
    }

    // Automatically start or upgrade the foreground link (e.g., after Precise GPS is granted)
    LaunchedEffect(
        refreshTick,
        selectedAddress,
        hasBluetoothConnect,
        hasFineLocation,
        hasCoarseLocation,
        daemonEnabled,
        serviceRunning,
    ) {
        val addr = selectedAddress
        val shouldEnsureStarted = !addr.isNullOrBlank() &&
            hasBluetoothConnect &&
            ((daemonEnabled && !app.preferences.userManuallyStopped) || (serviceRunning && hasAnyLocation))
        if (shouldEnsureStarted) {
            CompanionLinkService.start(context, addr, selectedName ?: addr)
        }
    }

    CompanionSetupScreen(
        connectionState = connectionState,
        serviceRunning = serviceRunning,
        daemonEnabled = daemonEnabled,
        selectedAddress = selectedAddress,
        selectedName = selectedName,
        pairedDevices = pairedDevices,
        hasBluetoothConnect = hasBluetoothConnect,
        hasPostNotifications = hasPostNotifications,
        hasFineLocation = hasFineLocation,
        hasCoarseLocation = hasCoarseLocation,
        hasBackgroundLocation = hasBackgroundLocation,
        hasNotificationAccess = hasNotificationAccess,
        hasMapsAccessibility = hasMapsAccessibility,
        isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
        isDeviceAssociated = isDeviceAssociated,
        latestMedia = latestMedia,
        latestNav = latestNav,
        routeDestinationQuery = routeDestinationQuery,
        routeStatusText = routeStatusText,
        travelProfile = travelProfile,
        autoImportFromMaps = autoImportFromMaps,
        routeAlternatives = routeAlternatives,
        selectedRouteIndex = selectedRouteIndex,
        placeSearchResults = placeSearchResults,
        isFetchingRoute = isFetchingRoute,
        notificationCount = activeNotifications.size,
        onRequestRuntimePermissions = {
            val needed = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothConnect) {
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasPostNotifications) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
                // Android 12+ requires requesting FINE and COARSE together to grant Precise location.
                if (!hasFineLocation) {
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            }
            if (needed.isNotEmpty()) {
                permissionLauncher.launch(needed.toTypedArray())
            }
        },
        onOpenAppSettings = {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            )
            settingsResultLauncher.launch(intent)
        },
        onRequestBackgroundLocation = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasAnyLocation && !hasBackgroundLocation) {
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        },
        onOpenNotificationAccess = {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        },
        onOpenMapsAccessibility = {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        },
        onFetchRoute = { draft ->
            if (draft.isBlank()) {
                val clipLink = readMapsLinkFromClipboard(context, forceRead = true, lastSeenTimestampMs = -1L) {}
                if (!clipLink.isNullOrBlank()) {
                    CompanionBridge.setRouteDestinationQuery(clipLink, manual = true)
                    Toast.makeText(context, "Captured route link from clipboard", Toast.LENGTH_SHORT).show()
                } else {
                    CompanionBridge.requestRouteFetchNow(draft)
                }
            } else {
                CompanionBridge.requestRouteFetchNow(draft)
            }
        },
        onSetRouteDestination = { query ->
            if (query == null) {
                val currentClip = readMapsLinkFromClipboard(context, forceRead = true, lastSeenTimestampMs = -1L) {}
                CompanionBridge.clearRouteAndRememberClipboard(currentClip)
            } else {
                CompanionBridge.setRouteDestinationQuery(query, manual = true)
            }
        },
        onSelectTravelProfile = { profile ->
            app.preferences.osmTravelProfileName = profile.name
            CompanionBridge.setTravelProfile(profile)
        },
        onSelectRouteAlternative = { index ->
            CompanionBridge.selectRouteAlternative(index)
        },
        onSelectPlaceCandidate = { place ->
            CompanionBridge.selectPlaceCandidate(place)
        },
        onToggleAutoImportFromMaps = { enabled ->
            app.preferences.autoImportFromMaps = enabled
            CompanionBridge.setAutoImportFromMaps(enabled)
        },
        onToggleDaemon = { enabled ->
            app.preferences.daemonAutoStartEnabled = enabled
            CompanionBridge.setDaemonEnabled(enabled)
            if (enabled) {
                app.preferences.userManuallyStopped = false
                val addr = selectedAddress
                if (hasBluetoothConnect && !addr.isNullOrBlank()) {
                    CompanionLinkService.start(context, addr, selectedName ?: addr)
                }
            }
        },
        onRequestBatteryUnrestricted = {
            val intent = if (!isIgnoringBatteryOptimizations) {
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}"),
                )
            } else {
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }
            runCatching {
                settingsResultLauncher.launch(intent)
            }.onFailure {
                runCatching {
                    settingsResultLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        },
        onAssociateCompanionDevice = {
            val addr = selectedAddress
            if (addr.isNullOrBlank()) {
                Toast.makeText(context, "Select a paired dashboard device first", Toast.LENGTH_SHORT).show()
                return@CompanionSetupScreen
            }
            CompanionDeviceHelper.associateDevice(
                context = context,
                address = addr,
                onIntentSender = { sender ->
                    companionAssociationLauncher.launch(IntentSenderRequest.Builder(sender).build())
                },
                onAssociated = {
                    refreshTick++
                },
                onFailure = { reason ->
                    Toast.makeText(context, "Companion link: $reason", Toast.LENGTH_SHORT).show()
                },
            )
        },
        onOpenBluetoothSettings = {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        },
        onRefreshDevices = { refreshTick++ },
        onSelectDevice = { device ->
            app.preferences.setTargetDevice(device.address, device.name)
            CompanionBridge.restoreSelectedDevice(device.address, device.name)
            CompanionDeviceHelper.syncDevicePresenceObservation(context, device.address)
            refreshTick++
        },
        onToggleLink = {
            if (serviceRunning) {
                CompanionLinkService.stop(context)
            } else {
                val addr = selectedAddress ?: return@CompanionSetupScreen
                val name = selectedName ?: addr
                CompanionLinkService.start(context, addr, name)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompanionSetupScreen(
    connectionState: CompanionConnectionState,
    serviceRunning: Boolean,
    daemonEnabled: Boolean,
    selectedAddress: String?,
    selectedName: String?,
    pairedDevices: List<PairedDeviceItem>,
    hasBluetoothConnect: Boolean,
    hasPostNotifications: Boolean,
    hasFineLocation: Boolean,
    hasCoarseLocation: Boolean,
    hasBackgroundLocation: Boolean,
    hasNotificationAccess: Boolean,
    hasMapsAccessibility: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    isDeviceAssociated: Boolean,
    latestMedia: TelemetryPacket.MediaState,
    latestNav: TelemetryPacket.NavigationState,
    routeDestinationQuery: String?,
    routeStatusText: String,
    travelProfile: OsmTravelProfile,
    autoImportFromMaps: Boolean,
    routeAlternatives: List<ActiveRoute>,
    selectedRouteIndex: Int,
    placeSearchResults: List<GeocodedPlace>,
    isFetchingRoute: Boolean,
    notificationCount: Int,
    onRequestRuntimePermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestBackgroundLocation: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenMapsAccessibility: () -> Unit,
    onFetchRoute: (String) -> Unit,
    onSetRouteDestination: (String?) -> Unit,
    onSelectTravelProfile: (OsmTravelProfile) -> Unit,
    onSelectRouteAlternative: (Int) -> Unit,
    onSelectPlaceCandidate: (GeocodedPlace) -> Unit,
    onToggleAutoImportFromMaps: (Boolean) -> Unit,
    onToggleDaemon: (Boolean) -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onAssociateCompanionDevice: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onRefreshDevices: () -> Unit,
    onSelectDevice: (PairedDeviceItem) -> Unit,
    onToggleLink: () -> Unit,
) {
    var navExpanded by rememberSaveable { mutableStateOf(true) }
    var daemonExpanded by rememberSaveable { mutableStateOf(true) }
    var permissionsExpanded by rememberSaveable { mutableStateOf(true) }
    var telemetryExpanded by rememberSaveable { mutableStateOf(true) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Toxon Companion", fontWeight = FontWeight.Bold)
                        Text(
                            "Phone-to-Dashboard Daemon Bridge",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                LinkStatusCard(
                    connectionState = connectionState,
                    serviceRunning = serviceRunning,
                    selectedName = selectedName,
                    canStart = hasBluetoothConnect && !selectedAddress.isNullOrBlank(),
                    onToggleLink = onToggleLink,
                )
            }

            item {
                OsmNavigationCard(
                    expanded = navExpanded,
                    onToggleExpanded = { navExpanded = !navExpanded },
                    navigation = latestNav,
                    routeDestinationQuery = routeDestinationQuery,
                    routeStatusText = routeStatusText,
                    travelProfile = travelProfile,
                    autoImportFromMaps = autoImportFromMaps,
                    routeAlternatives = routeAlternatives,
                    selectedRouteIndex = selectedRouteIndex,
                    placeSearchResults = placeSearchResults,
                    isFetchingRoute = isFetchingRoute,
                    onFetchRoute = onFetchRoute,
                    onClearRoute = { onSetRouteDestination(null) },
                    onSelectTravelProfile = onSelectTravelProfile,
                    onSelectRouteAlternative = onSelectRouteAlternative,
                    onSelectPlaceCandidate = onSelectPlaceCandidate,
                    onToggleAutoImportFromMaps = onToggleAutoImportFromMaps,
                )
            }

            item {
                BackgroundDaemonCard(
                    expanded = daemonExpanded,
                    onToggleExpanded = { daemonExpanded = !daemonExpanded },
                    daemonEnabled = daemonEnabled,
                    isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                    isDeviceAssociated = isDeviceAssociated,
                    hasSelectedDevice = !selectedAddress.isNullOrBlank(),
                    onToggleDaemon = onToggleDaemon,
                    onRequestBatteryUnrestricted = onRequestBatteryUnrestricted,
                    onAssociateCompanionDevice = onAssociateCompanionDevice,
                )
            }

            item {
                PermissionsCard(
                    expanded = permissionsExpanded,
                    onToggleExpanded = { permissionsExpanded = !permissionsExpanded },
                    hasBluetoothConnect = hasBluetoothConnect,
                    hasPostNotifications = hasPostNotifications,
                    hasFineLocation = hasFineLocation,
                    hasCoarseLocation = hasCoarseLocation,
                    hasBackgroundLocation = hasBackgroundLocation,
                    hasNotificationAccess = hasNotificationAccess,
                    hasMapsAccessibility = hasMapsAccessibility,
                    onRequestRuntimePermissions = onRequestRuntimePermissions,
                    onOpenAppSettings = onOpenAppSettings,
                    onRequestBackgroundLocation = onRequestBackgroundLocation,
                    onOpenNotificationAccess = onOpenNotificationAccess,
                    onOpenMapsAccessibility = onOpenMapsAccessibility,
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Paired Dashboard Device",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onRefreshDevices) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh devices")
                        }
                        OutlinedButton(onClick = onOpenBluetoothSettings) {
                            Text("Pair New", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            if (!hasBluetoothConnect) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Text(
                            text = "Grant Bluetooth permission above to list paired devices.",
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (pairedDevices.isEmpty()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Text(
                            text = "No paired Bluetooth devices found. Pair your dashboard tablet in Android Bluetooth settings first.",
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(pairedDevices, key = { it.address }) { device ->
                    val isSelected = device.address == selectedAddress
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectDevice(device) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (isSelected) Icons.Rounded.BluetoothConnected else Icons.Rounded.Bluetooth,
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = device.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = device.address,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                LiveTelemetryPreviewCard(
                    expanded = telemetryExpanded,
                    onToggleExpanded = { telemetryExpanded = !telemetryExpanded },
                    media = latestMedia,
                    navigation = latestNav,
                    notificationCount = notificationCount,
                )
            }
        }
    }
}

@Composable
private fun LinkStatusCard(
    connectionState: CompanionConnectionState,
    serviceRunning: Boolean,
    selectedName: String?,
    canStart: Boolean,
    onToggleLink: () -> Unit,
) {
    val (headline, subtitle, accent) = when (connectionState) {
        CompanionConnectionState.Idle -> Triple(
            "Disconnected",
            selectedName?.let { "Ready to link with $it" } ?: "Select a paired dashboard device below",
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        is CompanionConnectionState.Connecting -> Triple(
            "Connecting…",
            "Opening RFCOMM link to ${connectionState.targetName}",
            MaterialTheme.colorScheme.primary,
        )
        is CompanionConnectionState.Connected -> Triple(
            "Connected",
            "Streaming telemetry to ${connectionState.remoteName}",
            MaterialTheme.colorScheme.secondary,
        )
        is CompanionConnectionState.Reconnecting -> Triple(
            "Reconnecting (attempt ${connectionState.attempt})",
            "${connectionState.targetName}: ${connectionState.reason}",
            Color(0xFFF59E0B),
        )
        is CompanionConnectionState.Error -> Triple(
            "Link Error",
            connectionState.message,
            MaterialTheme.colorScheme.error,
        )
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.BluetoothConnected,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Button(
                onClick = onToggleLink,
                enabled = serviceRunning || canStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                colors = if (serviceRunning) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.White,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Text(
                    text = if (serviceRunning) "Stop Dashboard Link" else "Start Dashboard Link",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun CollapsibleSectionCard(
    title: String,
    collapsedSummary: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    summaryAccent: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    contentSpacing: androidx.compose.ui.unit.Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!expanded) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = collapsedSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = summaryAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(contentSpacing),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun BackgroundDaemonCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    daemonEnabled: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    isDeviceAssociated: Boolean,
    hasSelectedDevice: Boolean,
    onToggleDaemon: (Boolean) -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onAssociateCompanionDevice: () -> Unit,
) {
    val summaryParts = listOf(
        if (daemonEnabled) "Daemon On" else "Daemon Off",
        if (isIgnoringBatteryOptimizations) "Battery OK" else "Battery Restricted",
        if (isDeviceAssociated) "Companion Linked" else "Not Bound",
    )
    val summaryAccent = if (daemonEnabled && isIgnoringBatteryOptimizations && isDeviceAssociated) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    CollapsibleSectionCard(
        title = "Background Daemon & Power",
        collapsedSummary = summaryParts.joinToString(" · "),
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        summaryAccent = summaryAccent,
        contentSpacing = 12.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Sync,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Auto-Connect Daemon",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "Auto-start on boot, Bluetooth on, or dashboard nearby",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = daemonEnabled,
                onCheckedChange = onToggleDaemon,
            )
        }

        PermissionRow(
            icon = Icons.Rounded.BatteryChargingFull,
            label = "Unrestricted Battery (Prevent App Freeze)",
            granted = isIgnoringBatteryOptimizations,
        )
        PermissionRow(
            icon = Icons.Rounded.DevicesOther,
            label = "System Companion Device Binding",
            granted = isDeviceAssociated,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onRequestBatteryUnrestricted,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = if (isIgnoringBatteryOptimizations) "Battery Settings" else "Allow Unrestricted",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(
                onClick = onAssociateCompanionDevice,
                enabled = hasSelectedDevice && !isDeviceAssociated,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = if (isDeviceAssociated) "Linked" else "Bind Companion",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Text(
            text = "Tip: On phones with aggressive app hibernation (e.g., XOS/MIUI), also set Toxon Companion to Unrestricted / Background Run in Phone Battery settings.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PermissionsCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    hasBluetoothConnect: Boolean,
    hasPostNotifications: Boolean,
    hasFineLocation: Boolean,
    hasCoarseLocation: Boolean,
    hasBackgroundLocation: Boolean,
    hasNotificationAccess: Boolean,
    hasMapsAccessibility: Boolean,
    onRequestRuntimePermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRequestBackgroundLocation: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenMapsAccessibility: () -> Unit,
) {
    val hasAnyLocation = hasFineLocation || hasCoarseLocation
    val needsRuntimePermissions = !hasBluetoothConnect || !hasPostNotifications || !hasFineLocation
    val canRequestBackgroundLocation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        hasAnyLocation &&
        !hasBackgroundLocation

    val checks = buildList {
        add(hasBluetoothConnect)
        add(hasPostNotifications)
        add(hasFineLocation)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasAnyLocation) {
            add(hasBackgroundLocation)
        }
        add(hasNotificationAccess)
        add(hasMapsAccessibility)
    }
    val grantedCount = checks.count { it }
    val allGranted = grantedCount == checks.size
    val summaryText = when {
        hasCoarseLocation && !hasFineLocation -> "Approximate GPS only — enable Precise location"
        allGranted -> "All $grantedCount/${checks.size} permissions granted"
        else -> "$grantedCount/${checks.size} granted — review access"
    }

    CollapsibleSectionCard(
        title = "Permissions & System Access",
        collapsedSummary = summaryText,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        summaryAccent = if (allGranted) MaterialTheme.colorScheme.secondary else Color(0xFFF59E0B),
        contentSpacing = 10.dp,
    ) {
        PermissionRow(Icons.Rounded.Bluetooth, "Bluetooth Connect", hasBluetoothConnect)
        PermissionRow(Icons.Rounded.Notifications, "Foreground Service Notification", hasPostNotifications)
        PermissionRow(
            Icons.Rounded.LocationOn,
            if (hasCoarseLocation && !hasFineLocation) {
                "Precise GPS Location (Currently Approximate)"
            } else {
                "Precise GPS Location"
            },
            hasFineLocation,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasAnyLocation) {
            PermissionRow(
                Icons.Rounded.LocationOn,
                "Background GPS (Daemon Mode)",
                hasBackgroundLocation,
            )
        }
        PermissionRow(Icons.Rounded.MusicNote, "Notification & Media Listener Access", hasNotificationAccess)
        PermissionRow(Icons.Rounded.Map, "Google Maps Auto-Capture (Optional)", hasMapsAccessibility)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (needsRuntimePermissions) {
                Button(
                    onClick = onRequestRuntimePermissions,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (hasCoarseLocation && !hasFineLocation) "Enable Precise GPS" else "Grant Permissions",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else if (canRequestBackgroundLocation) {
                Button(
                    onClick = onRequestBackgroundLocation,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Allow Always GPS", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedButton(
                onClick = onOpenNotificationAccess,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = if (hasNotificationAccess) "Notification Settings" else "Enable Listener",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (hasCoarseLocation && !hasFineLocation) {
            OutlinedButton(
                onClick = onOpenAppSettings,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Open App Location Settings (Switch to Precise)",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        OutlinedButton(
            onClick = onOpenMapsAccessibility,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = if (hasMapsAccessibility) {
                    "Maps Auto-Capture Accessibility Settings"
                } else {
                    "Enable Maps Auto-Capture (Optional)"
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PermissionRow(icon: ImageVector, label: String, granted: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
            contentDescription = null,
            tint = if (granted) Color(0xFF22C55E) else Color(0xFFF59E0B),
            modifier = Modifier.size(20.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OsmNavigationCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    navigation: TelemetryPacket.NavigationState,
    routeDestinationQuery: String?,
    routeStatusText: String,
    travelProfile: OsmTravelProfile,
    autoImportFromMaps: Boolean,
    routeAlternatives: List<ActiveRoute>,
    selectedRouteIndex: Int,
    placeSearchResults: List<GeocodedPlace>,
    isFetchingRoute: Boolean,
    onFetchRoute: (String) -> Unit,
    onClearRoute: () -> Unit,
    onSelectTravelProfile: (OsmTravelProfile) -> Unit,
    onSelectRouteAlternative: (Int) -> Unit,
    onSelectPlaceCandidate: (GeocodedPlace) -> Unit,
    onToggleAutoImportFromMaps: (Boolean) -> Unit,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    var destinationDraft by rememberSaveable(routeDestinationQuery) {
        mutableStateOf(routeDestinationQuery.orEmpty())
    }
    val hasActiveOverlay = navigation.routePolyline.isNotEmpty()
    val summaryText = when {
        hasActiveOverlay && navigation.remainingDistanceText.isNotBlank() ->
            "${travelProfile.shortLabel} · ${navigation.destinationLabel.ifBlank { "Route active" }} (${navigation.remainingDistanceText})"
        routeDestinationQuery != null -> "${travelProfile.shortLabel} · $routeDestinationQuery"
        else -> "Valhalla OSM · ${travelProfile.fullLabel}"
    }
    val summaryAccent = if (hasActiveOverlay) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    CollapsibleSectionCard(
        title = "Toxon OSM Navigation",
        collapsedSummary = summaryText,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        summaryAccent = summaryAccent,
        contentSpacing = 10.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = routeStatusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (hasActiveOverlay) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            ) {
                Text(
                    text = navigation.sourceApp?.takeIf { it.isNotBlank() } ?: "Valhalla",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    maxLines = 1,
                )
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OsmTravelProfile.entries.forEach { profile ->
                FilterChip(
                    selected = travelProfile == profile,
                    onClick = { onSelectTravelProfile(profile) },
                    label = {
                        Text(
                            text = profile.shortLabel,
                            maxLines = 1,
                        )
                    },
                )
            }
        }

        OutlinedTextField(
            value = destinationDraft,
            onValueChange = { destinationDraft = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Destination, coordinates, or shared link") },
            placeholder = { Text("e.g. Vega Hotel Gading Serpong or -6.24,106.62") },
            leadingIcon = {
                Icon(Icons.Rounded.Search, contentDescription = null)
            },
            trailingIcon = {
                if (destinationDraft.isNotEmpty()) {
                    IconButton(onClick = { destinationDraft = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear text")
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    keyboardController?.hide()
                    onFetchRoute(destinationDraft.trim())
                },
            ),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    keyboardController?.hide()
                    onFetchRoute(destinationDraft.trim())
                },
                enabled = !isFetchingRoute,
                modifier = Modifier.weight(1f),
            ) {
                if (isFetchingRoute) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Routing…")
                } else {
                    Text(
                        text = when {
                            destinationDraft.isBlank() -> "Paste Link"
                            hasActiveOverlay && destinationDraft.trim().equals(routeDestinationQuery, ignoreCase = true) -> "Reroute"
                            else -> "Navigate"
                        },
                        maxLines = 1,
                    )
                }
            }
            OutlinedButton(
                onClick = {
                    keyboardController?.hide()
                    destinationDraft = ""
                    onClearRoute()
                },
                enabled = routeDestinationQuery != null || destinationDraft.isNotBlank() || hasActiveOverlay,
                modifier = Modifier.weight(1f),
            ) {
                Text("Stop Route", maxLines = 1)
            }
        }

        if (placeSearchResults.size > 1) {
            Text(
                text = "Place Matches (${placeSearchResults.size})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                placeSearchResults.take(4).forEach { place ->
                    val isCurrent = navigation.destinationLabel.equals(place.name, ignoreCase = true)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                destinationDraft = place.name
                                onSelectPlaceCandidate(place)
                            },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isCurrent) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = place.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (place.subtitle.isNotBlank()) {
                                    Text(
                                        text = place.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            place.distanceMeters?.let { dist ->
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = OsrmRouteEngine.formatDistance(dist),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (routeAlternatives.isNotEmpty()) {
            Text(
                text = "Route Options (${routeAlternatives.size})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                routeAlternatives.forEachIndexed { index, route ->
                    val isSelected = index == selectedRouteIndex
                    val distText = OsrmRouteEngine.formatDistance(route.totalDistanceMeters)
                    val durText = if (route.totalDurationSeconds > 0.0) {
                        OsrmRouteEngine.formatDurationShort(route.totalDurationSeconds)
                    } else {
                        ""
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectRouteAlternative(index) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        },
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                val metrics = listOfNotNull(
                                    "Route ${index + 1}",
                                    distText,
                                    durText.takeIf { it.isNotBlank() },
                                ).joinToString(" · ")
                                Text(
                                    text = metrics,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.secondary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                val detail = listOfNotNull(
                                    route.summary.takeIf { it.isNotBlank() },
                                    route.routingSource,
                                ).joinToString(" · ")
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = if (isSelected) {
                                    Icons.Rounded.CheckCircle
                                } else {
                                    Icons.Rounded.RadioButtonUnchecked
                                },
                                contentDescription = null,
                                tint = if (isSelected) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Auto-import Google Maps destination",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "Optional: pick up destination from active Maps notifications",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = autoImportFromMaps,
                onCheckedChange = onToggleAutoImportFromMaps,
            )
        }
    }
}

@Composable
private fun LiveTelemetryPreviewCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    media: TelemetryPacket.MediaState,
    navigation: TelemetryPacket.NavigationState,
    notificationCount: Int,
) {
    val speedText = navigation.speedMps?.let { "${(it * 3.6f).roundToInt()} km/h" } ?: "-- km/h"
    val mediaSummary = if (media.hasActiveSession && media.title.isNotBlank()) {
        media.title
    } else {
        "No media"
    }
    val collapsedSummary = "$speedText · $mediaSummary · $notificationCount alert(s)"

    CollapsibleSectionCard(
        title = "Live Telemetry Preview",
        collapsedSummary = collapsedSummary,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        contentSpacing = 8.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.MusicNote, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (media.hasActiveSession && media.title.isNotBlank()) {
                    "${media.title} — ${media.artist.ifBlank { media.appName.orEmpty() }}"
                } else {
                    "No active media session"
                },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Navigation, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            val navSummary = if (navigation.hasActiveRoute) {
                buildString {
                    append(navigation.distanceToTurnText)
                    if (navigation.primaryInstruction.isNotBlank()) {
                        if (isNotEmpty()) append(' ')
                        append(navigation.primaryInstruction)
                    }
                    if (navigation.remainingDistanceText.isNotBlank()) {
                        append(" · ${navigation.remainingDistanceText}")
                    }
                    if (navigation.etaText.isNotBlank()) {
                        append(" · ETA ${navigation.etaText}")
                    }
                }.trim()
            } else {
                "No active route"
            }
            Text(
                text = "$speedText · $navSummary",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (navigation.nextStepInstruction.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Route, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Then: ${navigation.nextStepInstruction}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Explore, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            val gpsText = if (navigation.latitude != null && navigation.longitude != null) {
                val acc = navigation.accuracyMeters?.let { "±${it.roundToInt()}m" } ?: "GPS"
                String.format(java.util.Locale.US, "%s (%.4f, %.4f)", acc, navigation.latitude, navigation.longitude)
            } else {
                "Waiting for GPS fix"
            }
            val compassDeg = navigation.compassBearingDeg ?: navigation.bearingDeg
            val compassText = compassDeg?.let { deg ->
                "Facing ${cardinalDirectionShort(deg)} (${deg.roundToInt()}°)"
            } ?: "No compass"
            Text(
                text = "$gpsText · $compassText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Notifications, null, tint = Color(0xFFF59E0B), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = "$notificationCount active forwarded notification(s)",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private fun cardinalDirectionShort(deg: Float): String {
    val normalized = ((deg % 360f) + 360f) % 360f
    val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    return dirs[((normalized + 22.5f) / 45f).toInt() % dirs.size]
}

private fun isMapsAccessibilityEnabled(context: Context): Boolean {
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    val expected = ComponentName(context, MapsAccessibilityService::class.java)
    val splitter = TextUtils.SimpleStringSplitter(':')
    splitter.setString(enabledServices)
    while (splitter.hasNext()) {
        val component = ComponentName.unflattenFromString(splitter.next())
        if (component == expected) return true
    }
    return false
}

@SuppressLint("MissingPermission")
private fun loadPairedDevices(context: Context): List<PairedDeviceItem> {
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val adapter = manager?.adapter ?: return emptyList()
    return runCatching {
        adapter.bondedDevices.orEmpty()
            .map { device ->
                PairedDeviceItem(
                    name = device.name?.takeIf { it.isNotBlank() } ?: "Unknown Device",
                    address = device.address,
                )
            }
            .sortedBy { it.name.lowercase() }
    }.getOrDefault(emptyList())
}

private fun readMapsLinkFromClipboard(
    context: Context,
    forceRead: Boolean,
    lastSeenTimestampMs: Long,
    onTimestampRead: (Long) -> Unit,
): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    if (!clipboard.hasPrimaryClip()) return null
    val desc = clipboard.primaryClipDescription ?: return null
    val hasText = desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
        desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
    if (!hasText) return null

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val ts = desc.timestamp
        if (!forceRead && ts > 0L && ts == lastSeenTimestampMs) {
            return null
        }
        if (ts > 0L) onTimestampRead(ts)
    }

    val item = runCatching { clipboard.primaryClip?.getItemAt(0) }.getOrNull() ?: return null
    val text = item.coerceToText(context)?.toString()?.trim().orEmpty()
    return text.takeIf { OsrmRouteEngine.looksLikeMapsLinkOrGeo(it) }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1120)
@Composable
private fun CompanionSetupPreview() {
    MaterialTheme(colorScheme = CompanionColors) {
        CompanionSetupScreen(
            connectionState = CompanionConnectionState.Connected("Galaxy Tab S9", "Toxon Dashboard"),
            serviceRunning = true,
            daemonEnabled = true,
            selectedAddress = "AA:BB:CC:DD:EE:FF",
            selectedName = "Galaxy Tab S9",
            pairedDevices = listOf(
                PairedDeviceItem("Galaxy Tab S9", "AA:BB:CC:DD:EE:FF"),
                PairedDeviceItem("Helmet Sena 50S", "11:22:33:44:55:66"),
            ),
            hasBluetoothConnect = true,
            hasPostNotifications = true,
            hasFineLocation = true,
            hasCoarseLocation = true,
            hasBackgroundLocation = true,
            hasNotificationAccess = true,
            hasMapsAccessibility = true,
            isIgnoringBatteryOptimizations = true,
            isDeviceAssociated = false,
            latestMedia = TelemetryPacket.MediaState(
                hasActiveSession = true,
                title = "Nightcall",
                artist = "Kavinsky",
                isPlaying = true,
            ),
            latestNav = TelemetryPacket.NavigationState(
                hasActiveRoute = true,
                distanceToTurnText = "350 m",
                primaryInstruction = "Turn right onto Sunset Blvd",
                nextStepInstruction = "Turn left onto Highland Ave",
                remainingDistanceText = "8.4 km",
                etaText = "18:15 · 18m",
                routePolyline = "abc",
                sourceApp = "Valhalla-Motorcycle#1",
                speedMps = 16.5f,
                bearingDeg = 42f,
                compassBearingDeg = 42f,
                latitude = -6.1927,
                longitude = 106.7633,
                accuracyMeters = 6f,
            ),
            routeDestinationQuery = "Hollywood Bowl",
            routeStatusText = "Valhalla-Motorcycle#1: Hollywood Bowl (8.4 km · 18 min)",
            travelProfile = OsmTravelProfile.MOTORCYCLE,
            autoImportFromMaps = false,
            routeAlternatives = emptyList(),
            selectedRouteIndex = 0,
            placeSearchResults = emptyList(),
            isFetchingRoute = false,
            notificationCount = 2,
            onRequestRuntimePermissions = {},
            onOpenAppSettings = {},
            onRequestBackgroundLocation = {},
            onOpenNotificationAccess = {},
            onOpenMapsAccessibility = {},
            onFetchRoute = {},
            onSetRouteDestination = {},
            onSelectTravelProfile = {},
            onSelectRouteAlternative = {},
            onSelectPlaceCandidate = {},
            onToggleAutoImportFromMaps = {},
            onToggleDaemon = {},
            onRequestBatteryUnrestricted = {},
            onAssociateCompanionDevice = {},
            onOpenBluetoothSettings = {},
            onRefreshDevices = {},
            onSelectDevice = {},
            onToggleLink = {},
        )
    }
}
