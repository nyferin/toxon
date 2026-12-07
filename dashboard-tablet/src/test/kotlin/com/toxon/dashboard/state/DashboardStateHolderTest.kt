package com.toxon.dashboard.state

import com.toxon.protocol.CommandPacket
import com.toxon.protocol.ManeuverType
import com.toxon.protocol.MediaAction
import com.toxon.protocol.NotificationAction
import com.toxon.protocol.RerouteReason
import com.toxon.protocol.TelemetryPacket
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test

class DashboardStateHolderTest {

    @Before
    fun setUp() {
        DashboardStateHolder.resetForTest()
    }

    @Test
    fun updatesConnectionMediaNavigationAndNotificationsFromTelemetry() {
        DashboardStateHolder.onTelemetryReceived(TelemetryPacket.Handshake(deviceName = "Pixel 9"))
        DashboardStateHolder.onTelemetryReceived(
            TelemetryPacket.Heartbeat(timestampMs = 100L, batteryPercent = 88, isCharging = true),
        )
        DashboardStateHolder.onTelemetryReceived(
            TelemetryPacket.MediaState(
                hasActiveSession = true,
                title = "Nightcall",
                artist = "Kavinsky",
                isPlaying = true,
            ),
        )
        DashboardStateHolder.onTelemetryReceived(
            TelemetryPacket.NavigationState(
                hasActiveRoute = true,
                maneuver = ManeuverType.TURN_LEFT,
                primaryInstruction = "Turn left onto Main St",
                distanceToTurnText = "200 m",
                speedMps = 15f,
            ),
        )
        val notif = TelemetryPacket.NotificationEvent(
            key = "k1",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            title = "Sam",
            text = "On my way",
            timestampMs = 500L,
            action = NotificationAction.POSTED,
        )
        DashboardStateHolder.onTelemetryReceived(notif)

        val state = DashboardStateHolder.uiState.value
        assertEquals(DashboardConnectionState.Connected("Pixel 9"), state.connectionState)
        assertEquals(88, state.phoneBatteryPercent)
        assertTrue(state.phoneIsCharging)
        assertEquals("Nightcall", state.media.title)
        assertEquals(ManeuverType.TURN_LEFT, state.navigation.maneuver)
        assertEquals(1, state.activeNotifications.size)
        assertEquals(notif, state.bannerNotification)

        DashboardStateHolder.onTelemetryReceived(notif.copy(action = NotificationAction.REMOVED))
        assertTrue(DashboardStateHolder.uiState.value.activeNotifications.isEmpty())
        assertNull(DashboardStateHolder.uiState.value.bannerNotification)
    }

    @Test
    fun emitsOutboundCommandsForMediaAndDismiss(): Unit = runBlocking {
        val emitted = mutableListOf<CommandPacket>()
        val job = launch {
            emitted.add(DashboardStateHolder.outboundCommands.first())
        }
        // Let collector start
        kotlinx.coroutines.yield()
        DashboardStateHolder.togglePlayPause()
        job.join()

        assertEquals(listOf<CommandPacket>(CommandPacket.MediaCommand(MediaAction.TOGGLE_PLAY_PAUSE)), emitted)
    }

    @Test
    fun emitsRerouteRequestWhenVehicleLeavesRoute(): Unit = runBlocking {
        var now = 0L
        DashboardStateHolder.clock = { now }
        val emitted = mutableListOf<CommandPacket>()
        val job = launch { emitted.add(DashboardStateHolder.outboundCommands.first()) }
        kotlinx.coroutines.yield()

        val offRoute = TelemetryPacket.NavigationState(
            hasActiveRoute = true,
            routePolyline = "_p~iF~ps|U_ulLnnqC_mqNvxq`@",
            latitude = 39.0,
            longitude = -119.0,
            speedMps = 10f,
            bearingDeg = 0f,
            accuracyMeters = 5f,
        )
        listOf(0L, 1_000L, 2_000L).forEach { t ->
            now = t
            DashboardStateHolder.onTelemetryReceived(offRoute)
        }
        job.join()

        val request = emitted.single() as CommandPacket.RerouteRequest
        assertEquals(RerouteReason.OFF_ROUTE, request.reason)
        assertNotNull(DashboardStateHolder.uiState.value.rerouteRequestedAtMs)

        // A freshly delivered route clears the pending-reroute indicator.
        DashboardStateHolder.onTelemetryReceived(offRoute.copy(routePolyline = "_p~iF~ps|U_ulLnnqC"))
        assertNull(DashboardStateHolder.uiState.value.rerouteRequestedAtMs)
    }

    @Test
    fun togglesAndSetsMediaExpandedState() {
        assertTrue(DashboardStateHolder.uiState.value.isMediaExpanded)
        DashboardStateHolder.toggleMediaExpanded()
        assertEquals(false, DashboardStateHolder.uiState.value.isMediaExpanded)
        DashboardStateHolder.setMediaExpanded(true)
        assertTrue(DashboardStateHolder.uiState.value.isMediaExpanded)
    }

    @Test
    fun updatesMapBackgroundAndStyleState() {
        assertTrue(DashboardStateHolder.uiState.value.showMapBackground)
        assertEquals(MapStyleOption.DARK, DashboardStateHolder.uiState.value.mapStyle)

        DashboardStateHolder.setShowMapBackground(false)
        DashboardStateHolder.setMapStyle(MapStyleOption.FIORD)

        assertEquals(false, DashboardStateHolder.uiState.value.showMapBackground)
        assertEquals(MapStyleOption.FIORD, DashboardStateHolder.uiState.value.mapStyle)
    }
}
