package com.toxon.dashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.toxon.dashboard.state.DashboardUiState
import com.toxon.dashboard.state.MapStyleOption
import com.toxon.dashboard.state.SpeedUnit

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DashboardSettingsSheet(
    state: DashboardUiState,
    hasBluetoothPermissions: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    hasInternetAccess: Boolean,
    isBackgroundDataRestricted: Boolean,
    onDismiss: () -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onMakeDiscoverable: () -> Unit,
    onToggleServer: () -> Unit,
    onSelectSpeedUnit: (SpeedUnit) -> Unit,
    onToggleMapBackground: (Boolean) -> Unit,
    onSelectMapStyle: (MapStyleOption) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DashboardPalette.CardSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Toxon Dashboard Settings",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = DashboardPalette.TextPrimary,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Speed Units",
                    style = MaterialTheme.typography.titleMedium,
                    color = DashboardPalette.TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SpeedUnit.entries.forEach { unit ->
                        FilterChip(
                            selected = state.speedUnit == unit,
                            onClick = { onSelectSpeedUnit(unit) },
                            label = {
                                Text(
                                    text = unit.label,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Live Map Background",
                            style = MaterialTheme.typography.titleMedium,
                            color = DashboardPalette.TextPrimary,
                        )
                        Text(
                            text = "MapLibre vector map following phone GPS",
                            style = MaterialTheme.typography.bodySmall,
                            color = DashboardPalette.TextSecondary,
                        )
                    }
                    Switch(
                        checked = state.showMapBackground,
                        onCheckedChange = onToggleMapBackground,
                    )
                }

                if (state.showMapBackground) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MapStyleOption.entries.forEach { option ->
                            FilterChip(
                                selected = state.mapStyle == option,
                                onClick = { onSelectMapStyle(option) },
                                label = { Text(option.label) },
                            )
                        }
                    }
                }
            }

            if (!hasBluetoothPermissions) {
                Button(
                    onClick = onRequestPermissions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Text("Grant Bluetooth & Notification Permissions")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onMakeDiscoverable,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                    ) {
                        Text("Make Discoverable (Pairing)")
                    }
                    Button(
                        onClick = onToggleServer,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        colors = if (state.serviceRunning) {
                            ButtonDefaults.buttonColors(
                                containerColor = DashboardPalette.DangerRed,
                                contentColor = Color.White,
                            )
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                    ) {
                        Text(if (state.serviceRunning) "Stop Listener" else "Start Listener")
                    }
                }
            }

            OutlinedButton(
                onClick = onRequestBatteryUnrestricted,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    if (isIgnoringBatteryOptimizations) {
                        "Battery Optimization: Unrestricted ✓"
                    } else {
                        "Allow Unrestricted Battery"
                    },
                )
            }

            OutlinedButton(
                onClick = onOpenNetworkSettings,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    when {
                        !hasInternetAccess -> "Network Restricted / Offline — Open Settings"
                        isBackgroundDataRestricted -> "Allow Unrestricted Data Usage"
                        else -> "Network Access: Unrestricted ✓"
                    },
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
