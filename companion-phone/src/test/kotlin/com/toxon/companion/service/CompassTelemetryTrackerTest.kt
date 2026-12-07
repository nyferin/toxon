package com.toxon.companion.service

import android.view.Surface
import com.toxon.companion.state.CompanionBridge
import com.toxon.companion.state.CompassTelemetry
import com.toxon.companion.state.GpsTelemetry
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class CompassTelemetryTrackerTest {

    @Test
    fun computesNorthEastWestAndUprightAzimuthFromRotationMatrix() {
        // Flat on table, top edge (+Y) pointing North
        val flatNorth = floatArrayOf(
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f,
        )
        assertEquals(0f, CompassTelemetryTracker.computeMagneticAzimuthFromMatrix(flatNorth)!!, 0.5f)

        // Flat on table, rotated 90 deg clockwise so top edge (+Y) points East (1, 0, 0)
        val flatEast = floatArrayOf(
            0f, 1f, 0f,
            -1f, 0f, 0f,
            0f, 0f, 1f,
        )
        assertEquals(90f, CompassTelemetryTracker.computeMagneticAzimuthFromMatrix(flatEast)!!, 0.5f)

        // Flat on table in landscape (ROTATION_90), left edge (-X) points North -> East=(-r[0], -r[3])=(0, 1)
        val flatLandscapeNorth = floatArrayOf(
            0f, 1f, 0f,
            -1f, 0f, 0f,
            0f, 0f, 1f,
        )
        assertEquals(
            0f,
            CompassTelemetryTracker.computeMagneticAzimuthFromMatrix(flatLandscapeNorth, Surface.ROTATION_90)!!,
            0.5f,
        )

        // Mounted upright facing user, back of phone (-Z) pointing East (1, 0, 0)
        // Col0(+X)=South(0,-1,0), Col1(+Y)=Up(0,0,1), Col2(+Z)=West(-1,0,0)
        val uprightFacingEast = floatArrayOf(
            0f, 0f, -1f,
            -1f, 0f, 0f,
            0f, 1f, 0f,
        )
        assertEquals(90f, CompassTelemetryTracker.computeMagneticAzimuthFromMatrix(uprightFacingEast)!!, 0.5f)
    }

    @Test
    fun smoothsAcrossNorthWrapWithoutSpinningBackward() {
        val smoothedAcrossZero = CompassTelemetryTracker.smoothAzimuthDeg(
            previousDeg = 355f,
            rawDeg = 5f,
            alpha = 0.5f,
        )
        assertEquals(0f, smoothedAcrossZero, 0.1f)

        val smoothedReverse = CompassTelemetryTracker.smoothAzimuthDeg(
            previousDeg = 3f,
            rawDeg = 353f,
            alpha = 0.5f,
        )
        assertEquals(358f, smoothedReverse, 0.1f)
    }

    @Test
    fun appliesDeclinationAndThrottlesJitter() {
        assertEquals(2f, CompassTelemetryTracker.applyDeclination(359f, 3f), 0.1f)
        assertEquals(358f, CompassTelemetryTracker.applyDeclination(1f, -3f), 0.1f)

        // First sample always emits
        assertTrue(CompassTelemetryTracker.shouldEmitCompassUpdate(null, 0L, 45f, 1_000L))
        // Tiny 0.5 deg jitter after 150ms is suppressed
        assertFalse(CompassTelemetryTracker.shouldEmitCompassUpdate(45f, 1_000L, 45.5f, 1_150L))
        // >= 2 deg turn after >= 120ms emits immediately
        assertTrue(CompassTelemetryTracker.shouldEmitCompassUpdate(45f, 1_000L, 47.5f, 1_150L))
        // Small 1 deg drift emits on 1s heartbeat
        assertTrue(CompassTelemetryTracker.shouldEmitCompassUpdate(45f, 1_000L, 46.0f, 2_050L))
    }

    @Test
    fun companionBridgeUsesCompassWhenStationaryAndGpsCourseWhenMovingFast() {
        val compass = CompassTelemetry(azimuthDeg = 128f, updatedAtEpochMs = 2_000L)
        val stationaryGps = GpsTelemetry(
            speedMps = 0.4f,
            bearingDeg = null,
            latitude = -6.1927,
            longitude = 106.7633,
            accuracyMeters = 6f,
            updatedAtEpochMs = 2_000L,
        )
        val stationaryBearing = CompanionBridge.effectiveBearingDeg(stationaryGps, compass)
        assertNotNull(stationaryBearing)
        assertEquals(128f, stationaryBearing, 0.1f)

        val ridingGps = stationaryGps.copy(speedMps = 8.5f, bearingDeg = 270f)
        assertEquals(270f, CompanionBridge.effectiveBearingDeg(ridingGps, compass)!!, 0.1f)

        assertNull(CompanionBridge.effectiveBearingDeg(stationaryGps, null))
    }
}
