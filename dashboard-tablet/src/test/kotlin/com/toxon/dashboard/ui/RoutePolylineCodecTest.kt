package com.toxon.dashboard.ui

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class RoutePolylineCodecTest {

    @Test
    fun decodesStandardGooglePolyline() {
        val points = RoutePolylineCodec.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, points.size)
        assertEquals(38.5, points[0].latitude, 0.001)
        assertEquals(-120.2, points[0].longitude, 0.001)
        assertEquals(40.7, points[1].latitude, 0.001)
        assertEquals(-120.95, points[1].longitude, 0.001)
        assertEquals(43.252, points[2].latitude, 0.001)
        assertEquals(-126.453, points[2].longitude, 0.001)
    }

    @Test
    fun slicesPassedRemainingAndCurrentRoadAroundVehicle() {
        val points = listOf(
            RouteGeoPoint(-6.2000, 106.8000),
            RouteGeoPoint(-6.1990, 106.8000),
            RouteGeoPoint(-6.1980, 106.8000),
            RouteGeoPoint(-6.1970, 106.8000),
            RouteGeoPoint(-6.1960, 106.8000),
        )

        val slices = RoutePolylineCodec.sliceForVehicle(
            points = points,
            vehicleLat = -6.1990,
            vehicleLon = 106.8000,
            currentRoadHorizonMeters = 150.0,
        )

        assertEquals(2, slices.passedPoints.size)
        assertEquals(4, slices.remainingPoints.size)
        assertTrue(slices.currentRoadPoints.size in 2..3)
        assertEquals(points[1], slices.currentRoadPoints.first())
    }

    @Test
    fun projectsVehicleMidSegmentSoRemainingStartsUnderVehicle() {
        val points = listOf(
            RouteGeoPoint(-6.2000, 106.8000),
            RouteGeoPoint(-6.1980, 106.8000),
            RouteGeoPoint(-6.1960, 106.8000),
        )

        val slices = RoutePolylineCodec.sliceForVehicle(
            points = points,
            vehicleLat = -6.1990,
            vehicleLon = 106.8000,
            currentRoadHorizonMeters = 150.0,
        )

        assertEquals(2, slices.passedPoints.size)
        assertEquals(-6.1990, slices.passedPoints.last().latitude, 0.00005)
        assertEquals(3, slices.remainingPoints.size)
        assertEquals(-6.1990, slices.remainingPoints.first().latitude, 0.00005)
        assertEquals(-6.1990, slices.currentRoadPoints.first().latitude, 0.00005)
    }
}
