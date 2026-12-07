package com.toxon.dashboard.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.toxon.dashboard.state.DashboardConnectionState
import com.toxon.dashboard.state.DashboardUiState
import com.toxon.dashboard.state.SpeedUnit
import com.toxon.protocol.ManeuverType
import com.toxon.protocol.TelemetryPacket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(
    state: DashboardUiState,
    onPreviousTrack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onToggleMediaExpanded: () -> Unit,
    onDismissBanner: () -> Unit,
    onDismissNotification: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var followCamera by remember { mutableStateOf(true) }
    val buildMapSlot: (@Composable (MapHudInsets) -> Unit)? = if (state.showMapBackground) {
        { hudInsets ->
            MapLibreNavigationBackground(
                navigation = state.navigation,
                mapStyle = state.mapStyle,
                followCamera = followCamera,
                onFollowCameraChanged = { followCamera = it },
                modifier = Modifier.fillMaxSize(),
                hudInsets = hudInsets,
            )
        }
    } else {
        null
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(DashboardPalette.Canvas)
            .safeDrawingPadding(),
    ) {
        val isCompactHeight = maxHeight < 480.dp
        val isCompactWidth = maxWidth < 480.dp
        val outerPadding = if (isCompactHeight || isCompactWidth) 10.dp else 16.dp
        val sectionSpacing = if (isCompactHeight || isCompactWidth) 10.dp else 16.dp
        val useSideBySide = maxWidth >= 600.dp

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(outerPadding),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(sectionSpacing),
            ) {
                DashboardStatusBar(
                    state = state,
                    compact = isCompactHeight || isCompactWidth,
                    onOpenSettings = onOpenSettings,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    if (useSideBySide) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .animateContentSize(),
                            horizontalArrangement = Arrangement.spacedBy(sectionSpacing),
                        ) {
                            MapTurnCard(
                                navigation = state.navigation,
                                speedUnit = state.speedUnit,
                                isFollowingCamera = followCamera,
                                onRecenterMap = { followCamera = true },
                    rerouteReason = state.rerouteReason,
                                mapSlot = buildMapSlot,
                                modifier = Modifier
                                    .weight(if (state.isMediaExpanded) 1.35f else 1f)
                                    .fillMaxHeight(),
                            )
                            MediaCard(
                                media = state.media,
                                expanded = state.isMediaExpanded,
                                collapsedStyle = MediaCollapsedStyle.VerticalRail,
                                onToggleExpanded = onToggleMediaExpanded,
                                onPrevious = onPreviousTrack,
                                onTogglePlayPause = onTogglePlayPause,
                                onNext = onNextTrack,
                                modifier = if (state.isMediaExpanded) {
                                    Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                } else {
                                    Modifier
                                        .width(86.dp)
                                        .fillMaxHeight()
                                },
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .animateContentSize(),
                            verticalArrangement = Arrangement.spacedBy(sectionSpacing),
                        ) {
                            MapTurnCard(
                                navigation = state.navigation,
                                speedUnit = state.speedUnit,
                                isFollowingCamera = followCamera,
                                onRecenterMap = { followCamera = true },
                    rerouteReason = state.rerouteReason,
                                mapSlot = buildMapSlot,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(if (state.isMediaExpanded) 1.15f else 1f),
                            )
                            MediaCard(
                                media = state.media,
                                expanded = state.isMediaExpanded,
                                collapsedStyle = MediaCollapsedStyle.HorizontalBar,
                                onToggleExpanded = onToggleMediaExpanded,
                                onPrevious = onPreviousTrack,
                                onTogglePlayPause = onTogglePlayPause,
                                onNext = onNextTrack,
                                modifier = if (state.isMediaExpanded) {
                                    Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                } else {
                                    Modifier
                                        .fillMaxWidth()
                                        .wrapContentHeight()
                                },
                            )
                        }
                    }
                }
            }

            // Glanceable notification overlay — anchored over the secondary pane on landscape
            // dashboards so the turn-by-turn maneuver card remains unobstructed.
            NotificationBanner(
                notification = state.bannerNotification,
                onAutoHide = onDismissBanner,
                onDismissRemote = onDismissNotification,
                modifier = Modifier
                    .align(if (useSideBySide) Alignment.TopEnd else Alignment.TopCenter)
                    .fillMaxWidth(
                        when {
                            useSideBySide && state.isMediaExpanded -> 0.43f
                            useSideBySide -> 0.56f
                            else -> 1f
                        },
                    )
                    .padding(top = if (isCompactHeight) 48.dp else 62.dp),
            )
        }
    }
}

@Composable
private fun DashboardStatusBar(
    state: DashboardUiState,
    compact: Boolean,
    onOpenSettings: () -> Unit,
) {
    var timeText by remember { mutableStateOf(formatCurrentTime()) }
    LaunchedEffect(Unit) {
        while (true) {
            timeText = formatCurrentTime()
            delay(15_000L)
        }
    }

    val (statusLabel, statusColor, statusIcon) = when (val conn = state.connectionState) {
        is DashboardConnectionState.Connected -> Triple(
            conn.phoneName,
            DashboardPalette.NavGreen,
            Icons.Rounded.BluetoothConnected,
        )
        DashboardConnectionState.Listening -> Triple(
            "Waiting for Phone…",
            DashboardPalette.PrimaryCyan,
            Icons.Rounded.Bluetooth,
        )
        DashboardConnectionState.BluetoothDisabled -> Triple(
            "Bluetooth Off",
            DashboardPalette.AlertAmber,
            Icons.Rounded.BluetoothDisabled,
        )
        DashboardConnectionState.PermissionRequired -> Triple(
            "Grant Bluetooth Permission",
            DashboardPalette.AlertAmber,
            Icons.Rounded.BluetoothDisabled,
        )
        DashboardConnectionState.Stopped -> Triple(
            "Listener Stopped",
            DashboardPalette.TextSecondary,
            Icons.Rounded.BluetoothDisabled,
        )
        is DashboardConnectionState.Error -> Triple(
            conn.message,
            DashboardPalette.DangerRed,
            Icons.Rounded.BluetoothDisabled,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (compact) 42.dp else 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
        ) {
            Text(
                text = timeText,
                style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                color = DashboardPalette.TextPrimary,
                maxLines = 1,
                softWrap = false,
            )

            Surface(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clickable(onClick = onOpenSettings),
                shape = RoundedCornerShape(999.dp),
                color = statusColor.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.55f)),
            ) {
                Row(
                    modifier = Modifier.padding(
                        horizontal = if (compact) 10.dp else 12.dp,
                        vertical = if (compact) 6.dp else 8.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(if (compact) 16.dp else 18.dp),
                    )
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
        ) {
            if (state.activeNotifications.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = DashboardPalette.CardElevated,
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = if (compact) 8.dp else 10.dp,
                            vertical = if (compact) 6.dp else 8.dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Notifications,
                            contentDescription = null,
                            tint = DashboardPalette.AlertAmber,
                            modifier = Modifier.size(if (compact) 16.dp else 18.dp),
                        )
                        Text(
                            text = "${state.activeNotifications.size}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = DashboardPalette.TextPrimary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            state.phoneBatteryPercent?.let { pct ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = if (state.phoneIsCharging) {
                            Icons.Rounded.BatteryChargingFull
                        } else {
                            Icons.Rounded.BatteryStd
                        },
                        contentDescription = null,
                        tint = when {
                            state.phoneIsCharging -> DashboardPalette.NavGreen
                            pct <= 20 -> DashboardPalette.DangerRed
                            else -> DashboardPalette.TextPrimary
                        },
                        modifier = Modifier.size(if (compact) 18.dp else 20.dp),
                    )
                    Text(
                        text = "$pct%",
                        style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = DashboardPalette.TextPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            FilledTonalIconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(if (compact) 40.dp else 48.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = DashboardPalette.CardElevated,
                    contentColor = DashboardPalette.TextPrimary,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Dashboard settings",
                )
            }
        }
    }
}

private fun formatCurrentTime(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

private fun sampleDrivingState(isMediaExpanded: Boolean = true): DashboardUiState = DashboardUiState(
    connectionState = DashboardConnectionState.Connected("Infinix X6853"),
    serviceRunning = true,
    navigation = TelemetryPacket.NavigationState(
        hasActiveRoute = true,
        maneuver = ManeuverType.TURN_RIGHT,
        primaryInstruction = "Turn right onto Sunset Blvd",
        secondaryInstruction = "Toward Vine St",
        distanceToTurnText = "350 m",
        etaText = "12:45 PM",
        remainingDistanceText = "8.4 km",
        speedMps = 33.4f,
        bearingDeg = 312f,
        latitude = -6.1927,
        longitude = 106.7633,
        sourceApp = "Maps",
    ),
    media = TelemetryPacket.MediaState(
        hasActiveSession = true,
        appName = "YT Music ReVanced",
        title = "Nightcall",
        artist = "Kavinsky",
        album = "OutRun",
        isPlaying = true,
        positionMs = 84_000L,
        durationMs = 258_000L,
        updatedAtEpochMs = System.currentTimeMillis(),
    ),
    activeNotifications = listOf(
        TelemetryPacket.NotificationEvent(
            key = "1",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            title = "Alex",
            text = "Meet at the summit overlook in 15 mins!",
            timestampMs = System.currentTimeMillis(),
        ),
    ),
    phoneBatteryPercent = 96,
    phoneIsCharging = false,
    speedUnit = SpeedUnit.KMH,
    isMediaExpanded = isMediaExpanded,
)

@Preview(
    name = "Tablet Landscape Driving HUD",
    widthDp = 960,
    heightDp = 540,
    showBackground = true,
    backgroundColor = 0xFF05080F,
)
@Composable
fun DashboardDrivingPreview() {
    ToxonDashboardTheme {
        DashboardScreen(
            state = sampleDrivingState(isMediaExpanded = true).copy(
                bannerNotification = sampleDrivingState().activeNotifications.firstOrNull(),
            ),
            onPreviousTrack = {},
            onTogglePlayPause = {},
            onNextTrack = {},
            onToggleMediaExpanded = {},
            onDismissBanner = {},
            onDismissNotification = {},
            onOpenSettings = {},
        )
    }
}

@Preview(
    name = "Phone Landscape (800x360)",
    widthDp = 800,
    heightDp = 360,
    showBackground = true,
    backgroundColor = 0xFF05080F,
)
@Composable
fun DashboardPhoneLandscapePreview() {
    ToxonDashboardTheme {
        DashboardScreen(
            state = sampleDrivingState(isMediaExpanded = true),
            onPreviousTrack = {},
            onTogglePlayPause = {},
            onNextTrack = {},
            onToggleMediaExpanded = {},
            onDismissBanner = {},
            onDismissNotification = {},
            onOpenSettings = {},
        )
    }
}

@Preview(
    name = "Phone Landscape Collapsed Media",
    widthDp = 800,
    heightDp = 360,
    showBackground = true,
    backgroundColor = 0xFF05080F,
)
@Composable
fun DashboardPhoneLandscapeCollapsedPreview() {
    ToxonDashboardTheme {
        DashboardScreen(
            state = sampleDrivingState(isMediaExpanded = false),
            onPreviousTrack = {},
            onTogglePlayPause = {},
            onNextTrack = {},
            onToggleMediaExpanded = {},
            onDismissBanner = {},
            onDismissNotification = {},
            onOpenSettings = {},
        )
    }
}

@Preview(
    name = "Phone Portrait (360x800)",
    widthDp = 360,
    heightDp = 800,
    showBackground = true,
    backgroundColor = 0xFF05080F,
)
@Composable
fun DashboardPhonePortraitPreview() {
    ToxonDashboardTheme {
        DashboardScreen(
            state = sampleDrivingState(isMediaExpanded = true),
            onPreviousTrack = {},
            onTogglePlayPause = {},
            onNextTrack = {},
            onToggleMediaExpanded = {},
            onDismissBanner = {},
            onDismissNotification = {},
            onOpenSettings = {},
        )
    }
}

@Preview(
    name = "Phone Portrait Collapsed Media",
    widthDp = 360,
    heightDp = 800,
    showBackground = true,
    backgroundColor = 0xFF05080F,
)
@Composable
fun DashboardPhonePortraitCollapsedPreview() {
    ToxonDashboardTheme {
        DashboardScreen(
            state = sampleDrivingState(isMediaExpanded = false),
            onPreviousTrack = {},
            onTogglePlayPause = {},
            onNextTrack = {},
            onToggleMediaExpanded = {},
            onDismissBanner = {},
            onDismissNotification = {},
            onOpenSettings = {},
        )
    }
}

@Preview(
    name = "Waiting For Phone",
    widthDp = 960,
    heightDp = 540,
    showBackground = true,
    backgroundColor = 0xFF05080F,
)
@Composable
fun DashboardWaitingPreview() {
    ToxonDashboardTheme {
        DashboardScreen(
            state = DashboardUiState(
                connectionState = DashboardConnectionState.Listening,
                serviceRunning = true,
            ),
            onPreviousTrack = {},
            onTogglePlayPause = {},
            onNextTrack = {},
            onToggleMediaExpanded = {},
            onDismissBanner = {},
            onDismissNotification = {},
            onOpenSettings = {},
        )
    }
}
