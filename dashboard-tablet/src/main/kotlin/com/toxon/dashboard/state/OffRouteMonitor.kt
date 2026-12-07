package com.toxon.dashboard.state

import com.toxon.dashboard.ui.RouteGeoPoint
import com.toxon.dashboard.ui.RoutePolylineCodec
import com.toxon.protocol.RerouteReason
import com.toxon.protocol.TelemetryPacket
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Result of a positive off-route / wrong-direction detection. */
data class RerouteDecision(
    val reason: RerouteReason,
    val offRouteMeters: Double,
    val headingDivergenceDeg: Double?,
)

/**
 * Pure, clock-injectable detector deciding when the dashboard should ask the companion phone for
 * a new route.
 *
 * It combines three independent indicators instead of a single threshold so it reacts quickly to
 * clear deviations yet ignores GPS jitter, parallel-road snapping and standing still:
 *
 * 1. **Distance** - cross-track distance to the route line, adaptive to the reported GPS accuracy.
 *    * `HARD` (far away) for [HARD_SUSTAIN_MS], or
 *    * `SOFT` (clearly beside the route) for a long [SOFT_SUSTAIN_MS] time.
 * 2. **Direction** - while moving (GPS course is only trusted above [MIN_HEADING_SPEED_MPS]) the
 *    travel course is compared with the route tangent. Beside the route *and* diverging
 *    ([LATERAL_DIVERGENCE_DEG]) is a fast trigger; travelling against the route
 *    ([WRONG_WAY_DIVERGENCE_DEG]) for [WRONG_WAY_SUSTAIN_MS] and [WRONG_WAY_MIN_METERS] triggers
 *    even when still on the road line (driving the opposite way).
 * 3. **Time / distance travelled** - every condition must persist (with a short hysteresis grace)
 *    so one noisy fix never triggers a reroute. After a request there is a cool-down; a new route
 *    polyline clears all state.
 *
 * The compass is deliberately not used for triggering: standing still and facing another way is
 * normal (the driver is about to start moving), only the actual course of travel matters.
 */
class OffRouteMonitor {

    private var polyline: String = ""
    private var points: List<RouteGeoPoint> = emptyList()
    private var lastSegmentIndex = 0
    private var cooldownUntilMs = 0L
    private var lastRequestMs = Long.MIN_VALUE / 2

    private val hardOff = Sustain()
    private val lateralOff = Sustain()
    private val softOff = Sustain()
    private val wrongWay = Sustain()

    @Synchronized
    fun reset() {
        polyline = ""
        points = emptyList()
        lastSegmentIndex = 0
        cooldownUntilMs = 0L
        lastRequestMs = Long.MIN_VALUE / 2
        resetTimers()
    }

    @Synchronized
    fun evaluate(nav: TelemetryPacket.NavigationState, nowMs: Long): RerouteDecision? {
        if (nav.routePolyline != polyline) {
            polyline = nav.routePolyline
            points = RoutePolylineCodec.decode(polyline)
            lastSegmentIndex = 0
            cooldownUntilMs = 0L
            resetTimers()
        }

        val lat = nav.latitude
        val lon = nav.longitude
        if (!nav.hasActiveRoute || points.size < 2 || lat == null || lon == null) {
            resetTimers()
            return null
        }

        val accuracy = (nav.accuracyMeters ?: DEFAULT_ACCURACY_METERS).toDouble()
        // Unreliable fix: neither accumulate nor reset evidence.
        if (accuracy > MAX_USABLE_ACCURACY_METERS) return null

        val match = matchRoute(lat, lon)
        lastSegmentIndex = match.index

        // Arrived (or very close to the end): wandering around the destination is not an off-route.
        if (match.distanceToEndMeters < ARRIVAL_SUPPRESS_METERS) {
            resetTimers()
            return null
        }

        val speed = (nav.speedMps ?: 0f).toDouble().coerceAtLeast(0.0)
        val course = nav.bearingDeg?.toDouble()?.takeIf { speed >= MIN_HEADING_SPEED_MPS }
        val divergence = if (course != null && match.routeBearingsDeg.isNotEmpty()) {
            match.routeBearingsDeg.minOf { angularDifference(course, it) }
        } else {
            null
        }

        val soft = max(SOFT_MIN_METERS, accuracy * SOFT_ACCURACY_FACTOR)
        val hard = max(HARD_MIN_METERS, accuracy * HARD_ACCURACY_FACTOR)
        val d = match.distanceMeters

        hardOff.update(d >= hard, nowMs, speed)
        lateralOff.update(d >= soft && divergence != null && divergence >= LATERAL_DIVERGENCE_DEG, nowMs, speed)
        softOff.update(d >= soft, nowMs, speed)
        wrongWay.update(
            speed >= WRONG_WAY_MIN_SPEED_MPS && divergence != null && divergence >= WRONG_WAY_DIVERGENCE_DEG,
            nowMs,
            speed,
        )

        if (nowMs < cooldownUntilMs || nowMs - lastRequestMs < MIN_REQUEST_GAP_MS) return null

        val softRequiredMs = if (speed >= MIN_HEADING_SPEED_MPS) SOFT_SUSTAIN_MS else SOFT_SUSTAIN_STATIONARY_MS
        val reason = when {
            hardOff.elapsedMs(nowMs) >= HARD_SUSTAIN_MS -> RerouteReason.OFF_ROUTE
            lateralOff.elapsedMs(nowMs) >= LATERAL_SUSTAIN_MS -> RerouteReason.OFF_ROUTE
            softOff.elapsedMs(nowMs) >= softRequiredMs -> RerouteReason.OFF_ROUTE
            wrongWay.elapsedMs(nowMs) >= WRONG_WAY_SUSTAIN_MS &&
                wrongWay.distanceMeters >= WRONG_WAY_MIN_METERS -> RerouteReason.WRONG_DIRECTION
            else -> null
        } ?: return null

        cooldownUntilMs = nowMs + COOLDOWN_MS
        lastRequestMs = nowMs
        resetTimers()
        return RerouteDecision(reason = reason, offRouteMeters = d, headingDivergenceDeg = divergence)
    }

    private fun resetTimers() {
        hardOff.reset()
        lateralOff.reset()
        softOff.reset()
        wrongWay.reset()
    }

    private data class RouteMatch(
        val index: Int,
        val distanceMeters: Double,
        /** Tangent(s) of the matched segment (plus neighbour near a vertex); empty if degenerate. */
        val routeBearingsDeg: List<Double>,
        val distanceToEndMeters: Double,
    )

    private data class SegmentHit(
        val index: Int,
        val distanceMeters: Double,
        val t: Double,
        val lengthMeters: Double,
    )

    private fun matchRoute(lat: Double, lon: Double): RouteMatch {
        val mPerDegLat = METERS_PER_DEGREE
        val mPerDegLon = METERS_PER_DEGREE * cos(Math.toRadians(lat)).coerceAtLeast(0.01)

        fun scan(from: Int, to: Int): SegmentHit? {
            var best: SegmentHit? = null
            for (i in from..to) {
                val a = points[i]
                val b = points[i + 1]
                val ax = (a.longitude - lon) * mPerDegLon
                val ay = (a.latitude - lat) * mPerDegLat
                val dx = (b.longitude - a.longitude) * mPerDegLon
                val dy = (b.latitude - a.latitude) * mPerDegLat
                val lenSq = dx * dx + dy * dy
                val t = if (lenSq > 1e-6) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
                val dist = hypot(ax + t * dx, ay + t * dy)
                if (best == null || dist < best.distanceMeters) {
                    best = SegmentHit(i, dist, t, kotlin.math.sqrt(lenSq))
                }
            }
            return best
        }

        val lastSeg = points.size - 2
        val lo = max(0, lastSegmentIndex - WINDOW_BACK_SEGMENTS)
        val hi = min(lastSeg, lastSegmentIndex + WINDOW_AHEAD_SEGMENTS)
        var hit = scan(min(lo, lastSeg), max(min(hi, lastSeg), min(lo, lastSeg)))
        if (hit == null || hit.distanceMeters > GLOBAL_RESEARCH_METERS) {
            val global = scan(0, lastSeg)
            if (global != null && (hit == null || global.distanceMeters < hit.distanceMeters)) hit = global
        }
        val best = hit ?: SegmentHit(0, Double.MAX_VALUE, 0.0, 0.0)

        // Route tangent; near a vertex also accept the neighbouring segment so sharp corners do not
        // read as a heading divergence.
        val along = best.t * best.lengthMeters
        val candidates = ArrayList<Int>(3)
        candidates.add(best.index)
        if (along < VERTEX_BLEND_METERS && best.index > 0) candidates.add(best.index - 1)
        if (best.lengthMeters - along < VERTEX_BLEND_METERS && best.index < lastSeg) candidates.add(best.index + 1)
        val bearings = candidates.mapNotNull { segmentBearing(it, mPerDegLon) }

        val toEnd = run {
            val end = points.last()
            hypot((end.longitude - lon) * mPerDegLon, (end.latitude - lat) * mPerDegLat)
        }
        return RouteMatch(best.index, best.distanceMeters, bearings, toEnd)
    }

    private fun segmentBearing(index: Int, mPerDegLon: Double): Double? {
        val a = points[index]
        val b = points[index + 1]
        val dx = (b.longitude - a.longitude) * mPerDegLon
        val dy = (b.latitude - a.latitude) * METERS_PER_DEGREE
        if (hypot(dx, dy) < MIN_SEGMENT_METERS) return null
        return (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
    }

    private fun angularDifference(a: Double, b: Double): Double =
        abs((((a - b) % 360.0) + 540.0) % 360.0 - 180.0)

    /** Tracks how long / how far a condition has continuously held, with a short hysteresis grace. */
    private class Sustain {
        private var startMs: Long? = null
        private var lastTrueMs = 0L
        private var lastTickMs = 0L
        var distanceMeters = 0.0
            private set

        fun update(active: Boolean, nowMs: Long, speedMps: Double) {
            if (active) {
                if (startMs == null) {
                    startMs = nowMs
                    distanceMeters = 0.0
                } else {
                    val dt = (nowMs - lastTickMs).coerceIn(0L, MAX_TICK_MS)
                    distanceMeters += speedMps * dt / 1000.0
                }
                lastTrueMs = nowMs
            } else if (startMs != null && nowMs - lastTrueMs > GRACE_MS) {
                reset()
            }
            lastTickMs = nowMs
        }

        fun elapsedMs(nowMs: Long): Long = startMs?.let { nowMs - it } ?: 0L

        fun reset() {
            startMs = null
            distanceMeters = 0.0
        }
    }

    companion object {
        const val SOFT_MIN_METERS = 35.0
        const val SOFT_ACCURACY_FACTOR = 2.5
        const val HARD_MIN_METERS = 90.0
        const val HARD_ACCURACY_FACTOR = 3.5
        const val HARD_SUSTAIN_MS = 2_000L
        const val LATERAL_SUSTAIN_MS = 3_000L
        const val SOFT_SUSTAIN_MS = 10_000L
        const val SOFT_SUSTAIN_STATIONARY_MS = 20_000L
        const val WRONG_WAY_SUSTAIN_MS = 4_000L
        const val WRONG_WAY_MIN_METERS = 40.0
        const val LATERAL_DIVERGENCE_DEG = 50.0
        const val WRONG_WAY_DIVERGENCE_DEG = 135.0
        const val MIN_HEADING_SPEED_MPS = 2.5
        const val WRONG_WAY_MIN_SPEED_MPS = 3.0
        const val COOLDOWN_MS = 15_000L
        const val MIN_REQUEST_GAP_MS = 5_000L
        const val DEFAULT_ACCURACY_METERS = 10f
        const val MAX_USABLE_ACCURACY_METERS = 50.0
        const val ARRIVAL_SUPPRESS_METERS = 40.0

        private const val GRACE_MS = 2_500L
        private const val MAX_TICK_MS = 3_000L
        private const val METERS_PER_DEGREE = 111_320.0
        private const val WINDOW_BACK_SEGMENTS = 5
        private const val WINDOW_AHEAD_SEGMENTS = 80
        private const val GLOBAL_RESEARCH_METERS = 150.0
        private const val VERTEX_BLEND_METERS = 12.0
        private const val MIN_SEGMENT_METERS = 0.5
    }
}
