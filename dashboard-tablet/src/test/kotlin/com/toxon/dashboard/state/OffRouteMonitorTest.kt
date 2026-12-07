package com.toxon.dashboard.state

import com.toxon.protocol.RerouteReason
import com.toxon.protocol.TelemetryPacket
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class OffRouteMonitorTest {

    private val baseLat = -6.2000
    private val lon0 = 106.8000
    private val mPerDegLat = 111_320.0
    private val mPerDegLon = 111_320.0 * cos(Math.toRadians(baseLat))

    /** Straight route running due north for ~1.1 km (segments every ~50 m). */
    private val routePolyline: String = encode(
        (0..22).map { i -> (baseLat + i * 50.0 / mPerDegLat) to lon0 },
    )

    private fun latAt(northMeters: Double) = baseLat + northMeters / mPerDegLat
    private fun lonAt(eastMeters: Double) = lon0 + eastMeters / mPerDegLon

    private fun nav(
        northM: Double,
        eastM: Double = 0.0,
        courseDeg: Float? = 0f,
        speed: Float = 10f,
        accuracy: Float = 8f,
        polyline: String = routePolyline,
        active: Boolean = true,
    ) = TelemetryPacket.NavigationState(
        hasActiveRoute = active,
        routePolyline = polyline,
        latitude = latAt(northM),
        longitude = lonAt(eastM),
        bearingDeg = courseDeg,
        speedMps = speed,
        accuracyMeters = accuracy,
    )

    @Test
    fun drivingAlongRouteNeverTriggers() {
        val monitor = OffRouteMonitor()
        for (t in 0..60) {
            assertNull(monitor.evaluate(nav(northM = 150.0 + t * 10.0), t * 1_000L), "tick $t")
        }
    }

    @Test
    fun gpsJitterBesideRouteNeverTriggers() {
        val monitor = OffRouteMonitor()
        for (t in 0..60) {
            val jitter = if (t % 2 == 0) 14.0 else -14.0
            assertNull(
                monitor.evaluate(nav(northM = 150.0 + t * 10.0, eastM = jitter), t * 1_000L),
                "tick $t",
            )
        }
    }

    @Test
    fun farFromRouteTriggersAfterHardSustain() {
        val monitor = OffRouteMonitor()
        assertNull(monitor.evaluate(nav(northM = 500.0, eastM = 150.0), 0L))
        assertNull(monitor.evaluate(nav(northM = 510.0, eastM = 150.0), 1_000L))
        val decision = monitor.evaluate(nav(northM = 520.0, eastM = 150.0), 2_000L)
        assertNotNull(decision)
        assertEquals(RerouteReason.OFF_ROUTE, decision.reason)
        assertTrue(decision.offRouteMeters > 140.0)
    }

    @Test
    fun turningAwayFromRouteTriggersFasterThanPureDistance() {
        val monitor = OffRouteMonitor()
        // 45 m beside the route (> soft 35 m, < hard 90 m) travelling east (90 deg off the route).
        assertNull(monitor.evaluate(nav(500.0, 45.0, courseDeg = 90f), 0L))
        assertNull(monitor.evaluate(nav(500.0, 45.0, courseDeg = 90f), 1_000L))
        assertNull(monitor.evaluate(nav(500.0, 45.0, courseDeg = 90f), 2_000L))
        val decision = monitor.evaluate(nav(500.0, 45.0, courseDeg = 90f), 3_000L)
        assertNotNull(decision)
        assertEquals(RerouteReason.OFF_ROUTE, decision.reason)
        assertNotNull(decision.headingDivergenceDeg)
    }

    @Test
    fun parallelOffsetOnlyTriggersAfterLongSoftSustain() {
        val monitor = OffRouteMonitor()
        // 45 m beside the route but driving parallel to it (e.g. service road) -> slow trigger.
        for (t in 0 until 10) {
            assertNull(monitor.evaluate(nav(200.0 + t * 10.0, 45.0, courseDeg = 0f), t * 1_000L), "tick $t")
        }
        val decision = monitor.evaluate(nav(300.0, 45.0, courseDeg = 0f), 10_000L)
        assertNotNull(decision)
        assertEquals(RerouteReason.OFF_ROUTE, decision.reason)
    }

    @Test
    fun drivingAgainstRouteDirectionTriggersWrongWay() {
        val monitor = OffRouteMonitor()
        var decision: RerouteDecision? = null
        var firedAt = -1
        for (t in 0..8) {
            val d = monitor.evaluate(nav(northM = 800.0 - t * 10.0, courseDeg = 180f), t * 1_000L)
            if (d != null && decision == null) {
                decision = d
                firedAt = t
            }
        }
        assertNotNull(decision)
        assertEquals(RerouteReason.WRONG_DIRECTION, decision.reason)
        assertEquals(4, firedAt)
    }

    @Test
    fun standingStillFacingAnotherWayDoesNotTrigger() {
        val monitor = OffRouteMonitor()
        for (t in 0..90) {
            assertNull(
                monitor.evaluate(nav(northM = 300.0, courseDeg = 180f, speed = 0f), t * 1_000L),
                "tick $t",
            )
        }
    }

    @Test
    fun sharpCornerOnRouteDoesNotReadAsWrongWay() {
        val corner = encode(
            listOf(
                latAt(0.0) to lon0,
                latAt(500.0) to lon0,
                latAt(500.0) to lonAt(500.0),
            ),
        )
        val monitor = OffRouteMonitor()
        // Driving north up to the corner, then east along the second leg.
        for (t in 0..40) {
            val n = if (t <= 20) nav(northM = 50.0 + t * 20.0 - 0.0, courseDeg = 0f, polyline = corner)
            else nav(northM = 500.0, eastM = (t - 20) * 10.0, courseDeg = 90f, polyline = corner)
            assertNull(monitor.evaluate(n, t * 1_000L), "tick $t")
        }
    }

    @Test
    fun cooldownSuppressesRepeatedRequestsUntilExpiryOrNewRoute() {
        val monitor = OffRouteMonitor()
        monitor.evaluate(nav(500.0, 150.0), 0L)
        monitor.evaluate(nav(500.0, 150.0), 1_000L)
        assertNotNull(monitor.evaluate(nav(500.0, 150.0), 2_000L))

        for (t in 3..16) {
            assertNull(monitor.evaluate(nav(500.0, 150.0), t * 1_000L), "cooldown tick $t")
        }
        // Cool-down (15 s) expired and the vehicle is still far away -> next request allowed.
        assertNotNull(monitor.evaluate(nav(500.0, 150.0), 17_000L))
        assertNull(monitor.evaluate(nav(500.0, 150.0), 18_000L))
    }

    @Test
    fun newRoutePolylineResetsState() {
        val monitor = OffRouteMonitor()
        monitor.evaluate(nav(500.0, 150.0), 0L)
        monitor.evaluate(nav(500.0, 150.0), 1_000L)
        assertNotNull(monitor.evaluate(nav(500.0, 150.0), 2_000L))

        // Phone answered with a route starting at the vehicle's new position (150 m east).
        val fresh = encode((0..22).map { i -> latAt(i * 50.0) to lonAt(150.0) })
        for (t in 8..40) {
            assertNull(
                monitor.evaluate(nav(500.0, 150.0, polyline = fresh), t * 1_000L),
                "tick $t",
            )
        }
    }

    @Test
    fun unreliableFixesAndMissingRouteAreIgnored() {
        val monitor = OffRouteMonitor()
        for (t in 0..30) {
            assertNull(monitor.evaluate(nav(500.0, 500.0, accuracy = 90f), t * 1_000L))
            assertNull(monitor.evaluate(nav(500.0, 500.0, active = false), t * 1_000L + 500L))
        }
    }

    @Test
    fun arrivalAreaIsIgnored() {
        val monitor = OffRouteMonitor()
        // Beside the destination (within the 40 m arrival zone) but 38 m sideways.
        for (t in 0..30) {
            assertNull(monitor.evaluate(nav(northM = 1_100.0, eastM = 38.0, courseDeg = 90f), t * 1_000L))
        }
    }

    private fun encode(points: List<Pair<Double, Double>>): String {
        val sb = StringBuilder()
        var prevLat = 0
        var prevLon = 0
        for ((lat, lon) in points) {
            val la = (lat * 1e5).roundToInt()
            val lo = (lon * 1e5).roundToInt()
            encodeValue(la - prevLat, sb)
            encodeValue(lo - prevLon, sb)
            prevLat = la
            prevLon = lo
        }
        return sb.toString()
    }

    private fun encodeValue(value: Int, sb: StringBuilder) {
        var v = if (value < 0) (value shl 1).inv() else value shl 1
        while (v >= 0x20) {
            sb.append((((v and 0x1f) or 0x20) + 63).toChar())
            v = v shr 5
        }
        sb.append((v + 63).toChar())
    }
}
