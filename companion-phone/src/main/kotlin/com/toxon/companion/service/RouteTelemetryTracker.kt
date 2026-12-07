package com.toxon.companion.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.toxon.companion.state.CompanionBridge
import com.toxon.companion.state.GpsTelemetry

internal data class LocationFixCandidate(
    val provider: String,
    val accuracyMeters: Float,
    val elapsedRealtimeMs: Long,
)

/**
 * Streams high-precision live GPS speed, reliable travel bearing, and coordinates via Android's
 * built-in [LocationManager] (`GPS_PROVIDER` + `FUSED_PROVIDER` high-accuracy on API 31+, with
 * `NETWORK_PROVIDER` cold-start fallback — zero Google Play Services dependency).
 */
class RouteTelemetryTracker(
    private val context: Context,
) {
    private val locationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private var active = false
    private var startedWithFinePermission = false
    private val registeredListeners = mutableListOf<LocationListener>()
    private var currentBestFix: LocationFixCandidate? = null

    fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(): Boolean {
        if (hasFineLocationPermission()) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (!hasLocationPermission()) return
        val hasFine = hasFineLocationPermission()
        if (active) {
            if (hasFine != startedWithFinePermission) {
                Log.i(TAG, "Location precision upgraded (fine=$hasFine); restarting providers")
                stop(clearGps = false)
            } else {
                return
            }
        }

        startedWithFinePermission = hasFine
        val providers = selectActiveProviders(hasFine)
        if (providers.isEmpty()) {
            Log.w(TAG, "No location providers available")
            return
        }

        val seedLocation = bestLastKnownLocation()
        seedLocation?.let(::onCandidateLocation)

        val mainExecutor = ContextCompat.getMainExecutor(context)
        providers.forEach { provider ->
            val listener = LocationListener { location ->
                onCandidateLocation(location)
            }
            val registered = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val quality = if (hasFine && provider != LocationManager.NETWORK_PROVIDER) {
                        LocationRequest.QUALITY_HIGH_ACCURACY
                    } else {
                        LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
                    }
                    val intervalMs = if (provider == LocationManager.NETWORK_PROVIDER) {
                        FALLBACK_INTERVAL_MS
                    } else {
                        HIGH_RATE_INTERVAL_MS
                    }
                    val minIntervalMs = if (provider == LocationManager.NETWORK_PROVIDER) {
                        FALLBACK_INTERVAL_MS
                    } else {
                        MIN_UPDATE_INTERVAL_MS
                    }
                    val request = LocationRequest.Builder(intervalMs)
                        .setQuality(quality)
                        .setMinUpdateIntervalMillis(minIntervalMs)
                        .setMinUpdateDistanceMeters(0f)
                        .build()
                    locationManager.requestLocationUpdates(provider, request, mainExecutor, listener)
                } else {
                    val intervalMs = if (provider == LocationManager.NETWORK_PROVIDER) {
                        FALLBACK_INTERVAL_MS
                    } else {
                        HIGH_RATE_INTERVAL_MS
                    }
                    locationManager.requestLocationUpdates(
                        provider,
                        intervalMs,
                        0f,
                        listener,
                        Looper.getMainLooper(),
                    )
                }
                true
            }.onFailure { err ->
                Log.w(TAG, "Could not register provider=$provider: ${err.message}")
            }.getOrDefault(false)

            if (registered) {
                registeredListeners.add(listener)
            }
        }

        active = registeredListeners.isNotEmpty()
        Log.i(TAG, "Started precise location tracker (fine=$hasFine, providers=$providers)")
    }

    fun refreshIfPermissionsChanged() {
        if (!hasLocationPermission()) return
        if (!active || hasFineLocationPermission() != startedWithFinePermission) {
            start()
        }
    }

    fun stop(clearGps: Boolean = true) {
        registeredListeners.forEach { listener ->
            runCatching { locationManager.removeUpdates(listener) }
        }
        registeredListeners.clear()
        currentBestFix = null
        active = false
        if (clearGps) {
            CompanionBridge.updateGps(null)
        }
    }

    private fun selectActiveProviders(hasFine: Boolean): List<String> {
        val all = locationManager.allProviders
        return buildList {
            if (hasFine && all.contains(LocationManager.GPS_PROVIDER)) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (hasFine &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                all.contains(LocationManager.FUSED_PROVIDER)
            ) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (all.contains(LocationManager.NETWORK_PROVIDER)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
            if (isEmpty() && all.contains(LocationManager.PASSIVE_PROVIDER)) {
                add(LocationManager.PASSIVE_PROVIDER)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun bestLastKnownLocation(): Location? {
        val all = locationManager.allProviders
        val candidates = buildList {
            if (all.contains(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                all.contains(LocationManager.FUSED_PROVIDER)
            ) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (all.contains(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
            if (all.contains(LocationManager.PASSIVE_PROVIDER)) add(LocationManager.PASSIVE_PROVIDER)
        }
        return candidates
            .mapNotNull { runCatching { locationManager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    }

    private fun onCandidateLocation(location: Location) {
        val provider = location.provider ?: LocationManager.GPS_PROVIDER
        val accuracy = if (location.hasAccuracy()) location.accuracy else 100f
        val fixElapsedMs = location.elapsedRealtimeNanos / 1_000_000L
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val candidate = LocationFixCandidate(
            provider = provider,
            accuracyMeters = accuracy,
            elapsedRealtimeMs = fixElapsedMs,
        )
        if (!shouldAcceptLocationFix(candidate, currentBestFix, nowElapsedMs)) {
            return
        }
        currentBestFix = candidate
        publishLocation(location)
    }

    private fun publishLocation(location: Location) {
        val reliableBearing = extractReliableBearingDeg(
            hasBearing = location.hasBearing(),
            bearingDeg = location.bearing,
            hasBearingAccuracy = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                location.hasBearingAccuracy(),
            bearingAccuracyDeg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                location.hasBearingAccuracy()
            ) {
                location.bearingAccuracyDegrees
            } else {
                0f
            },
            hasSpeed = location.hasSpeed(),
            speedMps = location.speed.coerceAtLeast(0f),
        )
        CompanionBridge.updateGps(
            GpsTelemetry(
                speedMps = if (location.hasSpeed()) location.speed.coerceAtLeast(0f) else null,
                bearingDeg = reliableBearing,
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                updatedAtEpochMs = System.currentTimeMillis(),
            ),
        )
    }

    companion object {
        private const val TAG = "ToxonLocation"
        private const val HIGH_RATE_INTERVAL_MS = 500L
        private const val MIN_UPDATE_INTERVAL_MS = 250L
        private const val FALLBACK_INTERVAL_MS = 2_000L
        internal const val FRESH_FIX_WINDOW_MS = 2_500L
        internal const val FINE_HOLD_WINDOW_MS = 6_000L
        internal const val FINE_ACCURACY_THRESHOLD_METERS = 30f
        internal const val MAX_RELIABLE_BEARING_ACCURACY_DEG = 45f
        internal const val MIN_SPEED_FOR_GPS_BEARING_MPS = 1.5f

        private const val FUSED_PROVIDER_NAME = "fused"

        internal fun shouldAcceptLocationFix(
            candidate: LocationFixCandidate,
            currentBest: LocationFixCandidate?,
            nowElapsedMs: Long,
        ): Boolean {
            if (currentBest == null) return true

            val currentAgeMs = (nowElapsedMs - currentBest.elapsedRealtimeMs).coerceAtLeast(0L)
            val candidateIsHighAccuracySource =
                candidate.provider == LocationManager.GPS_PROVIDER ||
                    candidate.provider == FUSED_PROVIDER_NAME
            val currentIsHighAccuracySource =
                currentBest.provider == LocationManager.GPS_PROVIDER ||
                    currentBest.provider == FUSED_PROVIDER_NAME

            // Never let a coarse/network fix overwrite a recent fine GPS/Fused fix
            if (!candidateIsHighAccuracySource &&
                currentIsHighAccuracySource &&
                currentAgeMs <= FINE_HOLD_WINDOW_MS &&
                currentBest.accuracyMeters <= FINE_ACCURACY_THRESHOLD_METERS
            ) {
                return false
            }

            // Always accept a high-accuracy fix if current is stale or coarse
            if (candidateIsHighAccuracySource &&
                (!currentIsHighAccuracySource || currentAgeMs >= FRESH_FIX_WINDOW_MS)
            ) {
                return true
            }

            // If GPS and Fused arrive close together, prefer fresher GPS or significantly more accurate fix
            if (candidate.accuracyMeters <= currentBest.accuracyMeters * 0.85f) {
                return true
            }
            if (candidate.provider == LocationManager.GPS_PROVIDER &&
                currentBest.provider != LocationManager.GPS_PROVIDER &&
                candidate.accuracyMeters <= FINE_ACCURACY_THRESHOLD_METERS
            ) {
                return true
            }
            if (candidate.provider == currentBest.provider &&
                candidate.elapsedRealtimeMs >= currentBest.elapsedRealtimeMs
            ) {
                return true
            }
            return currentAgeMs >= FINE_HOLD_WINDOW_MS
        }

        internal fun extractReliableBearingDeg(
            hasBearing: Boolean,
            bearingDeg: Float,
            hasBearingAccuracy: Boolean,
            bearingAccuracyDeg: Float,
            hasSpeed: Boolean,
            speedMps: Float,
        ): Float? {
            if (!hasBearing) return null
            if (hasBearingAccuracy && bearingAccuracyDeg > MAX_RELIABLE_BEARING_ACCURACY_DEG) {
                return null
            }
            if (hasSpeed && speedMps < MIN_SPEED_FOR_GPS_BEARING_MPS) {
                return null
            }
            return ((bearingDeg % 360f) + 360f) % 360f
        }
    }
}
