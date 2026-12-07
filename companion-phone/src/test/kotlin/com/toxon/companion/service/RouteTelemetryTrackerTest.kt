package com.toxon.companion.service

import android.location.LocationManager
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class RouteTelemetryTrackerTest {

    @Test
    fun coarseNetworkFixDoesNotOverwriteRecentPreciseGpsFix() {
        val fineGps = LocationFixCandidate(
            provider = LocationManager.GPS_PROVIDER,
            accuracyMeters = 7.5f,
            elapsedRealtimeMs = 10_000L,
        )
        val coarseNetwork = LocationFixCandidate(
            provider = LocationManager.NETWORK_PROVIDER,
            accuracyMeters = 80f,
            elapsedRealtimeMs = 12_000L,
        )
        assertFalse(
            RouteTelemetryTracker.shouldAcceptLocationFix(
                candidate = coarseNetwork,
                currentBest = fineGps,
                nowElapsedMs = 12_500L,
            ),
        )
    }

    @Test
    fun acceptsFusedHighAccuracyWhenGpsIsStaleAndPrefersBetterAccuracy() {
        val staleGps = LocationFixCandidate(
            provider = LocationManager.GPS_PROVIDER,
            accuracyMeters = 18f,
            elapsedRealtimeMs = 10_000L,
        )
        val freshFused = LocationFixCandidate(
            provider = "fused",
            accuracyMeters = 9f,
            elapsedRealtimeMs = 13_000L,
        )
        assertTrue(
            RouteTelemetryTracker.shouldAcceptLocationFix(
                candidate = freshFused,
                currentBest = staleGps,
                nowElapsedMs = 13_000L,
            ),
        )
    }

    @Test
    fun rejectsStationaryOrWildlyInaccurateGpsBearing() {
        // Stationary GPS with bAcc=179.9 deg (observed on device) must be rejected so compass drives heading
        assertNull(
            RouteTelemetryTracker.extractReliableBearingDeg(
                hasBearing = true,
                bearingDeg = 357.53f,
                hasBearingAccuracy = true,
                bearingAccuracyDeg = 179.9f,
                hasSpeed = true,
                speedMps = 0f,
            ),
        )
        assertNull(
            RouteTelemetryTracker.extractReliableBearingDeg(
                hasBearing = true,
                bearingDeg = 120f,
                hasBearingAccuracy = true,
                bearingAccuracyDeg = 12f,
                hasSpeed = true,
                speedMps = 0.6f,
            ),
        )
        assertEquals(
            120f,
            RouteTelemetryTracker.extractReliableBearingDeg(
                hasBearing = true,
                bearingDeg = 120f,
                hasBearingAccuracy = true,
                bearingAccuracyDeg = 12f,
                hasSpeed = true,
                speedMps = 4.5f,
            ),
        )
    }
}
