package com.toxon.companion.service

import com.toxon.protocol.ManeuverType
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class NavigationNotificationParserTest {

    @Test
    fun parsesGoogleMapsTurnAndEtaNotification() {
        val parsed = NavigationNotificationParser.parse(
            packageName = "com.google.android.apps.maps",
            appName = "Maps",
            title = "350 m · Turn right onto Sunset Blvd",
            text = "Toward Vine St",
            subText = "12 min · 8.4 km · 12:45 PM ETA",
            bigText = null,
            timestampMs = 1_700_000_000L,
        )

        assertNotNull(parsed)
        assertEquals(ManeuverType.TURN_RIGHT, parsed.maneuver)
        assertEquals("350 m", parsed.distanceToTurnText)
        assertEquals("Turn right onto Sunset Blvd", parsed.primaryInstruction)
        assertEquals("12:45 PM ETA", parsed.etaText)
        assertEquals("8.4 km", parsed.remainingDistanceText)
    }

    @Test
    fun parsesDistanceOnlyTitleAndInstructionBody() {
        val parsed = NavigationNotificationParser.parse(
            packageName = "com.google.android.apps.maps",
            appName = "Maps",
            title = "500 ft",
            text = "Take the roundabout onto Pacific Coast Hwy",
            subText = "18 min · 14.2 mi",
            bigText = null,
            timestampMs = 1_700_000_001L,
        )

        assertNotNull(parsed)
        assertEquals(ManeuverType.ROUNDABOUT, parsed.maneuver)
        assertEquals("500 ft", parsed.distanceToTurnText)
        assertEquals("Take the roundabout onto Pacific Coast Hwy", parsed.primaryInstruction)
        assertEquals("14.2 mi", parsed.remainingDistanceText)
    }

    @Test
    fun ignoresNonNavigationPackages() {
        val parsed = NavigationNotificationParser.parse(
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            title = "Alex",
            text = "Turn left after the bridge",
            subText = null,
            bigText = null,
            timestampMs = 1_700_000_002L,
        )
        assertNull(parsed)
    }

    @Test
    fun notificationFilterExcludesNoiseAndAllowsMessages() {
        assertTrue(
            NotificationFilter.shouldForward(
                packageName = "com.whatsapp",
                isOngoing = false,
                isGroupSummary = false,
                category = "msg",
                title = "Alex",
                text = "On my way!",
            ),
        )
        assertFalse(
            NotificationFilter.shouldForward(
                packageName = "com.google.android.apps.maps",
                isOngoing = true,
                isGroupSummary = false,
                category = "navigation",
                title = "350 m",
                text = "Turn right",
            ),
        )
        assertFalse(
            NotificationFilter.shouldForward(
                packageName = "com.android.systemui",
                isOngoing = true,
                isGroupSummary = false,
                category = "sys",
                title = "USB debugging connected",
                text = "Tap to turn off",
            ),
        )
    }

    @Test
    fun parsesAndroid16ProgressStyleGoogleMapsNotification() {
        val parsed = NavigationNotificationParser.parse(
            packageName = "com.google.android.apps.maps",
            appName = "Maps",
            title = "Head toward Jl. Pejuangan",
            text = null,
            subText = "Arrive 3:27 PM",
            bigText = null,
            timestampMs = 1_700_000_005L,
            progress = 1,
            progressMax = 24_351,
            template = "android.app.Notification\$ProgressStyle",
        )

        assertNotNull(parsed)
        assertEquals("Head toward Jl. Pejuangan", parsed.primaryInstruction)
        assertEquals("3:27 PM", parsed.etaText)
        assertEquals("24.4 km", parsed.remainingDistanceText)
        assertEquals(ManeuverType.STRAIGHT, parsed.maneuver)
    }

    @Test
    fun parsesThenNextStepFromBigText() {
        val parsed = NavigationNotificationParser.parse(
            packageName = "com.google.android.apps.maps",
            appName = "Maps",
            title = "350 m · Turn right onto Jl. Panjang",
            text = "Toward Kebon Jeruk · Then turn left onto Jl. Pesanggrahan",
            subText = "12 min · 8.4 km",
            bigText = null,
            timestampMs = 1_700_000_006L,
        )

        assertNotNull(parsed)
        assertEquals("350 m", parsed.distanceToTurnText)
        assertEquals(ManeuverType.TURN_RIGHT, parsed.maneuver)
        assertEquals("turn left onto Jl. Pesanggrahan", parsed.nextStepInstruction)
        assertEquals(ManeuverType.TURN_LEFT, parsed.nextStepManeuver)
    }
}
