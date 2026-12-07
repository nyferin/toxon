package com.toxon.companion.service

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import com.toxon.companion.state.CompanionBridge
import com.toxon.companion.state.CompassTelemetry
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Streams tilt-compensated True-North compass headings from the phone's hardware sensors
 * (`TYPE_ROTATION_VECTOR` preferred, falling back to `TYPE_GEOMAGNETIC_ROTATION_VECTOR` or
 * accelerometer + magnetometer) so the dashboard reflects where the user is facing in real time.
 */
class CompassTelemetryTracker(
    private val context: Context,
) {
    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val displayManager =
        context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private var active = false
    private var usingDualSensorFallback = false

    private val rotationMatrix = FloatArray(9)
    private var lastAccelValues: FloatArray? = null
    private var lastMagValues: FloatArray? = null

    private var smoothedAzimuthDeg: Float? = null
    private var lastEmittedDeg: Float? = null
    private var lastEmittedMs: Long = 0L

    private var cachedDeclinationDeg: Float = 0f
    private var cachedDeclinationLat: Double = Double.NaN
    private var cachedDeclinationLon: Double = Double.NaN
    private var cachedDeclinationMs: Long = 0L

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR,
                Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
                -> {
                    val ok = runCatching {
                        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                        true
                    }.getOrDefault(false)
                    if (ok) {
                        processRotationMatrix(rotationMatrix)
                    }
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    if (!usingDualSensorFallback) return
                    val copy = lastAccelValues ?: FloatArray(3).also { lastAccelValues = it }
                    System.arraycopy(event.values, 0, copy, 0, minOf(3, event.values.size))
                    val mag = lastMagValues ?: return
                    if (SensorManager.getRotationMatrix(rotationMatrix, null, copy, mag)) {
                        processRotationMatrix(rotationMatrix)
                    }
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    if (!usingDualSensorFallback) return
                    val copy = lastMagValues ?: FloatArray(3).also { lastMagValues = it }
                    System.arraycopy(event.values, 0, copy, 0, minOf(3, event.values.size))
                    val accel = lastAccelValues ?: return
                    if (SensorManager.getRotationMatrix(rotationMatrix, null, accel, copy)) {
                        processRotationMatrix(rotationMatrix)
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun start() {
        if (active) return
        val sm = sensorManager ?: return
        val handler = Handler(Looper.getMainLooper())

        val rotationVector = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)

        if (rotationVector != null) {
            usingDualSensorFallback = false
            val registered = sm.registerListener(
                sensorListener,
                rotationVector,
                SensorManager.SENSOR_DELAY_UI,
                handler,
            )
            if (registered) {
                active = true
                Log.i(TAG, "Compass started using ${rotationVector.name}")
                return
            }
        }

        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        if (accel != null && mag != null) {
            usingDualSensorFallback = true
            val okA = sm.registerListener(sensorListener, accel, SensorManager.SENSOR_DELAY_UI, handler)
            val okM = sm.registerListener(sensorListener, mag, SensorManager.SENSOR_DELAY_UI, handler)
            if (okA && okM) {
                active = true
                Log.i(TAG, "Compass started using accel + magnetometer fallback")
                return
            }
            sm.unregisterListener(sensorListener)
        }

        Log.w(TAG, "No compatible compass sensors available on this device")
    }

    fun stop() {
        if (!active) return
        runCatching { sensorManager?.unregisterListener(sensorListener) }
        active = false
        usingDualSensorFallback = false
        lastAccelValues = null
        lastMagValues = null
        smoothedAzimuthDeg = null
        lastEmittedDeg = null
        lastEmittedMs = 0L
        CompanionBridge.updateCompass(null)
    }

    private fun processRotationMatrix(r: FloatArray) {
        val displayRotation = runCatching {
            displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        }.getOrDefault(Surface.ROTATION_0)

        val magneticDeg = computeMagneticAzimuthFromMatrix(r, displayRotation) ?: return
        val nowMs = System.currentTimeMillis()
        val trueDeg = applyDeclination(magneticDeg, currentDeclinationDeg(nowMs))
        val smoothed = smoothAzimuthDeg(smoothedAzimuthDeg, trueDeg)
        smoothedAzimuthDeg = smoothed

        if (shouldEmitCompassUpdate(lastEmittedDeg, lastEmittedMs, smoothed, nowMs)) {
            lastEmittedDeg = smoothed
            lastEmittedMs = nowMs
            CompanionBridge.updateCompass(
                CompassTelemetry(
                    azimuthDeg = smoothed,
                    updatedAtEpochMs = nowMs,
                ),
            )
        }
    }

    private fun currentDeclinationDeg(nowMs: Long): Float {
        val latLon = CompanionBridge.currentGpsLatLon() ?: return cachedDeclinationDeg
        val movedFar = cachedDeclinationLat.isNaN() ||
            abs(latLon.latitude - cachedDeclinationLat) > 0.1 ||
            abs(latLon.longitude - cachedDeclinationLon) > 0.1
        if (movedFar || nowMs - cachedDeclinationMs > DECLINATION_REFRESH_MS) {
            cachedDeclinationDeg = runCatching {
                GeomagneticField(
                    latLon.latitude.toFloat(),
                    latLon.longitude.toFloat(),
                    0f,
                    nowMs,
                ).declination
            }.getOrDefault(cachedDeclinationDeg)
            cachedDeclinationLat = latLon.latitude
            cachedDeclinationLon = latLon.longitude
            cachedDeclinationMs = nowMs
        }
        return cachedDeclinationDeg
    }

    companion object {
        private const val TAG = "ToxonCompass"
        private const val DECLINATION_REFRESH_MS = 5 * 60_000L
        internal const val SMOOTHING_ALPHA = 0.28f
        internal const val FAST_EMIT_MIN_INTERVAL_MS = 120L
        internal const val FAST_EMIT_MIN_DELTA_DEG = 2.0f
        internal const val HEARTBEAT_EMIT_INTERVAL_MS = 1_000L
        internal const val HEARTBEAT_EMIT_MIN_DELTA_DEG = 0.8f

        /**
         * Computes magnetic azimuth `[0, 360)` from a row-major 3x3 world rotation matrix `R`
         * (device coordinates -> East, North, Up).
         *
         * Automatically switches from device top-edge forward vector (flat handheld) to
         * out-of-back-camera `-Z` forward vector when the phone is tilted upright (e.g., on a
         * handlebar/dashboard mount), avoiding gimbal lock near 90° pitch.
         */
        internal fun computeMagneticAzimuthFromMatrix(
            r: FloatArray,
            displayRotation: Int = Surface.ROTATION_0,
        ): Float? {
            if (r.size < 9) return null
            val east: Float
            val north: Float
            if (abs(r[8]) < 0.7071f) {
                // Phone is upright: back of phone (-Z) points in the user's facing direction
                east = -r[2]
                north = -r[5]
            } else {
                // Phone is flat (screen up or down): use screen top edge adjusted for rotation
                val sign = if (r[8] >= 0f) 1f else -1f
                when (displayRotation) {
                    Surface.ROTATION_90 -> {
                        east = -r[0] * sign
                        north = -r[3] * sign
                    }
                    Surface.ROTATION_180 -> {
                        east = -r[1] * sign
                        north = -r[4] * sign
                    }
                    Surface.ROTATION_270 -> {
                        east = r[0] * sign
                        north = r[3] * sign
                    }
                    else -> {
                        east = r[1] * sign
                        north = r[4] * sign
                    }
                }
            }
            if ((east * east + north * north) < 1e-4f) return null
            val rawDeg = Math.toDegrees(atan2(east.toDouble(), north.toDouble())).toFloat()
            return normalizeDegrees(rawDeg)
        }

        internal fun applyDeclination(magneticAzimuthDeg: Float, declinationDeg: Float): Float =
            normalizeDegrees(magneticAzimuthDeg + declinationDeg)

        internal fun smoothAzimuthDeg(
            previousDeg: Float?,
            rawDeg: Float,
            alpha: Float = SMOOTHING_ALPHA,
        ): Float {
            val target = normalizeDegrees(rawDeg)
            val prev = previousDeg ?: return target
            val delta = shortestSignedAngleDeg(prev, target)
            return normalizeDegrees(prev + delta * alpha)
        }

        internal fun shouldEmitCompassUpdate(
            lastEmittedDeg: Float?,
            lastEmittedMs: Long,
            candidateDeg: Float,
            nowMs: Long,
        ): Boolean {
            val prev = lastEmittedDeg ?: return true
            val elapsed = (nowMs - lastEmittedMs).coerceAtLeast(0L)
            val delta = abs(shortestSignedAngleDeg(prev, candidateDeg))
            return (elapsed >= FAST_EMIT_MIN_INTERVAL_MS && delta >= FAST_EMIT_MIN_DELTA_DEG) ||
                (elapsed >= HEARTBEAT_EMIT_INTERVAL_MS && delta >= HEARTBEAT_EMIT_MIN_DELTA_DEG)
        }

        internal fun shortestSignedAngleDeg(fromDeg: Float, toDeg: Float): Float =
            ((toDeg - fromDeg + 540f) % 360f) - 180f

        internal fun normalizeDegrees(deg: Float): Float {
            val mod = deg % 360f
            return if (mod < 0f) mod + 360f else mod
        }
    }
}
