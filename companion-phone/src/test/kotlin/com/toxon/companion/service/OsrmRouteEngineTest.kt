package com.toxon.companion.service

import com.toxon.companion.state.CompanionBridge
import com.toxon.companion.state.GpsTelemetry
import com.toxon.protocol.ManeuverType
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test

class OsrmRouteEngineTest {

    @Test
    fun parsesSharedMapsTextAndGeoUris() {
        val sharedShort = OsrmRouteEngine.parseDestinationInput(
            "Monas Jakarta\nJl. Medan Merdeka\nhttps://maps.app.goo.gl/AbCdEf123",
        )
        assertIs<ParsedDestinationInput.ShortMapsUrl>(sharedShort)
        assertEquals("https://maps.app.goo.gl/AbCdEf123", sharedShort.url)
        assertEquals("Monas Jakarta", sharedShort.labelHint)

        val geoUri = OsrmRouteEngine.parseDestinationInput("geo:-6.1754,106.8272?q=-6.1754,106.8272(Monas)")
        assertIs<ParsedDestinationInput.Coordinates>(geoUri)
        assertEquals(-6.1754, geoUri.latLon.latitude, 0.0001)
        assertEquals(106.8272, geoUri.latLon.longitude, 0.0001)
        assertEquals("Monas", geoUri.label)

        val mapsDataUrl = OsrmRouteEngine.parseDestinationInput(
            "https://www.google.com/maps/place/Central+Park/@-6.1774,106.7907,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d-6.1774!4d106.7907",
        )
        assertIs<ParsedDestinationInput.Coordinates>(mapsDataUrl)
        assertEquals(-6.1774, mapsDataUrl.latLon.latitude, 0.0001)
        assertEquals(106.7907, mapsDataUrl.latLon.longitude, 0.0001)
        assertEquals("Central Park", mapsDataUrl.label)
    }

    @Test
    fun parsesGoogleMapsDirRouteLinksAndShareDirectionsText() {
        val dirWithData = OsrmRouteEngine.parseDestinationInput(
            "https://www.google.com/maps/dir/Current+Location/Central+Park+Mall/@-6.1850,106.7770,13z/data=!4m9!4m8!1m1!4e1!1m5!1m1!1s0x2e69f65f:0x123!2m2!1d106.7907!2d-6.1774!3e0",
        )
        assertIs<ParsedDestinationInput.Coordinates>(dirWithData)
        assertEquals(-6.1774, dirWithData.latLon.latitude, 0.0001)
        assertEquals(106.7907, dirWithData.latLon.longitude, 0.0001)
        assertEquals("Central Park Mall", dirWithData.label)

        // Multi-waypoint /maps/dir/ must pick the LAST stop, not origin
        val multiStopDir = OsrmRouteEngine.parseDestinationInput(
            "https://www.google.com/maps/dir/Origin+Spot/Monas+Jakarta/@-6.18,106.81,13z/data=!4m14!4m13!1m5!1m1!1s0x1:0x1!2m2!1d106.7633!2d-6.1925!1m5!1m1!1s0x2:0x2!2m2!1d106.8272!2d-6.1754!3e0",
        )
        assertIs<ParsedDestinationInput.Coordinates>(multiStopDir)
        assertEquals(-6.1754, multiStopDir.latLon.latitude, 0.0001)
        assertEquals(106.8272, multiStopDir.latLon.longitude, 0.0001)
        assertEquals("Monas Jakarta", multiStopDir.label)

        // /maps/dir/ without data= must NOT mistake viewport @lat,lon for destination
        val dirNoData = OsrmRouteEngine.parseDestinationInput(
            "https://www.google.com/maps/dir/Current+Location/Grand+Indonesia/@-6.1900,106.7600,13z",
        )
        assertIs<ParsedDestinationInput.Query>(dirNoData)
        assertEquals("Grand Indonesia", dirNoData.query)

        // Multi-line Google Maps "Share directions" text
        val shareDirectionsText = """
            Shared route
            From Current Location to Taman Mini Indonesia Indah via Jl. Tol Lingkar Luar.

            32 min (18 km)
            1. Head west
            To see this route visit https://maps.app.goo.gl/RouteShare99
        """.trimIndent()
        val parsedShare = OsrmRouteEngine.parseDestinationInput(shareDirectionsText)
        assertIs<ParsedDestinationInput.ShortMapsUrl>(parsedShare)
        assertEquals("https://maps.app.goo.gl/RouteShare99", parsedShare.url)
        assertEquals("Taman Mini Indonesia Indah", parsedShare.labelHint)

        assertTrue(OsrmRouteEngine.looksLikeMapsLinkOrGeo(shareDirectionsText))
        assertTrue(OsrmRouteEngine.looksLikeMapsLinkOrGeo("https://www.google.com/maps/dir/?api=1&destination=-6.1754,106.8272"))
        assertFalse(OsrmRouteEngine.looksLikeMapsLinkOrGeo("https://example.com/hello"))
    }

    @Test
    fun extractsDestinationFromMapsHtmlMetadata() {
        val htmlWithOgUrl = """
            <html>
              <head>
                <meta property="og:title" content="Kota Tua Jakarta - Google Maps">
                <meta property="og:url" content="https://www.google.com/maps/dir//Kota+Tua+Jakarta/@-6.1352,106.8133,15z/data=!4m8!4m7!1m0!1m5!1m1!1s0x0:0x0!2m2!1d106.8133!2d-6.1352">
              </head>
            </html>
        """.trimIndent()
        val parsed = OsrmRouteEngine.extractDestinationFromHtml(htmlWithOgUrl)
        assertIs<ParsedDestinationInput.Coordinates>(parsed)
        assertEquals(-6.1352, parsed.latLon.latitude, 0.0001)
        assertEquals(106.8133, parsed.latLon.longitude, 0.0001)
        assertEquals("Kota Tua Jakarta", parsed.label)

        val htmlWithTitleOnly = """
            <html>
              <head><title>Monumen Nasional · Google Maps</title></head>
              <body></body>
            </html>
        """.trimIndent()
        val parsedTitle = OsrmRouteEngine.extractDestinationFromHtml(htmlWithTitleOnly)
        assertIs<ParsedDestinationInput.Query>(parsedTitle)
        assertEquals("Monumen Nasional", parsedTitle.query)
    }

    @Test
    fun unwrapsIntentAndConsentRedirectUrlsSafely() {
        val intentWithFallback = "intent://maps.app.goo.gl/?link=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FMonas%2F%40-6.1754%2C106.8272#Intent;scheme=https;package=com.google.android.apps.maps;S.browser_fallback_url=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FMonas;end"
        assertEquals(
            "https://www.google.com/maps/place/Monas/@-6.1754,106.8272",
            OsrmRouteEngine.unwrapRedirectUrl(intentWithFallback),
        )

        val intentFallbackOnly = "intent://www.google.com/maps/dir//Monas#Intent;scheme=https;S.browser_fallback_url=https%3A%2F%2Fwww.google.com%2Fmaps%2Fdir%2F%2FMonas%2F%40-6.1754%2C106.8272;end"
        assertEquals(
            "https://www.google.com/maps/dir//Monas/@-6.1754,106.8272",
            OsrmRouteEngine.unwrapRedirectUrl(intentFallbackOnly),
        )

        val intentHostPathOnly = "intent://www.google.com/maps/place/Monas#Intent;scheme=https;package=com.google.android.apps.maps;end"
        assertEquals(
            "https://www.google.com/maps/place/Monas",
            OsrmRouteEngine.unwrapRedirectUrl(intentHostPathOnly),
        )

        val consentUrl = "https://consent.google.com/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FMonas"
        assertEquals(
            "https://www.google.com/maps/place/Monas",
            OsrmRouteEngine.unwrapRedirectUrl(consentUrl),
        )

        val tripProgressShare = OsrmRouteEngine.parseDestinationInput(
            "I’m on my way. See my trip progress and arrival time on Maps: https://maps.app.goo.gl/svPWWCMKukmBazcCA",
        )
        assertIs<ParsedDestinationInput.ShortMapsUrl>(tripProgressShare)
        assertEquals("", tripProgressShare.labelHint)
    }

    @Test
    fun parsesOsrmRouteAndComputesLiveTurnAndNextStepProgress() {
        // Polyline points: (-6.2000, 106.8000) -> (-6.1950, 106.8000) -> (-6.1950, 106.8050)
        // Encoded polyline5 for those 3 coordinates:
        val osrmJson = """
            {
              "code": "Ok",
              "routes": [
                {
                  "geometry": "~xnd@ckgkS_}@??_}@?",
                  "distance": 1110.0,
                  "duration": 140.0,
                  "legs": [
                    {
                      "steps": [
                        {
                          "name": "Jl. Pejuangan",
                          "distance": 556.0,
                          "maneuver": { "type": "depart", "modifier": "straight", "location": [106.8000, -6.2000] }
                        },
                        {
                          "name": "Jl. Panjang",
                          "distance": 554.0,
                          "maneuver": { "type": "turn", "modifier": "right", "location": [106.8000, -6.1950] }
                        },
                        {
                          "name": "",
                          "distance": 0.0,
                          "maneuver": { "type": "arrive", "location": [106.8050, -6.1950] }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        // Use valid encoded polyline from our test helper coordinates
        val sampleEncoded = encodeTestPolyline(
            listOf(
                LatLon(-6.2000, 106.8000),
                LatLon(-6.1950, 106.8000),
                LatLon(-6.1950, 106.8050),
            ),
        )
        val normalizedJson = osrmJson.replace("~xnd@ckgkS_}@??_}@?", sampleEncoded)

        val route = OsrmRouteEngine.parseOsrmRouteJson(
            jsonText = normalizedJson,
            destination = LatLon(-6.1950, 106.8050),
            destinationLabel = "Central Park",
        )
        assertNotNull(route)
        assertEquals(3, route.points.size)
        assertEquals(3, route.steps.size)

        val progress = OsrmRouteEngine.computeProgress(route, -6.2000, 106.8000)
        assertNotNull(progress)
        assertEquals(ManeuverType.TURN_RIGHT, progress.immediateManeuver)
        assertEquals("Turn right onto Jl. Panjang", progress.immediateInstruction)
        assertEquals(ManeuverType.ARRIVE, progress.followingManeuver)
        assertEquals("Arrive at Central Park", progress.followingInstruction)
        assertFalse(progress.isOffRoute)
        assertTrue(progress.distanceToTurnMeters in 500.0..600.0)

        val offRoute = OsrmRouteEngine.computeProgress(route, -6.2500, 106.8500)
        assertNotNull(offRoute)
        assertTrue(offRoute.isOffRoute)
    }

    @Test
    fun parsesNominatimJson() {
        val json = """
            [
              {
                "lat": "-6.1753924",
                "lon": "106.8271528",
                "name": "Monumen Nasional",
                "display_name": "Monumen Nasional, Gambir, Jakarta"
              }
            ]
        """.trimIndent()
        val parsed = OsrmRouteEngine.parseNominatimJson(json)
        assertNotNull(parsed)
        assertEquals(-6.1753924, parsed.first.latitude, 0.00001)
        assertEquals(106.8271528, parsed.first.longitude, 0.00001)
        assertEquals("Monumen Nasional", parsed.second)
    }

    @Test
    fun parsesValhallaPolyline6AndSelectsCandidateMatchingMapsCues() {
        val points = listOf(
            LatLon(-6.19251, 106.76331),
            LatLon(-6.19259, 106.76238),
            LatLon(-6.19350, 106.76220),
        )
        val encoded6 = encodeTestPolyline(points, precision = 1e6)
        val valhallaJson = """
            {
              "trip": {
                "summary": { "length": 24.4, "time": 2460.0 },
                "legs": [
                  {
                    "shape": "$encoded6",
                    "maneuvers": [
                      {
                        "type": 3,
                        "instruction": "Drive west on Jalan Melati.",
                        "length": 0.11,
                        "begin_shape_index": 0
                      },
                      {
                        "type": 15,
                        "instruction": "Turn left onto Jalan Pejuangan.",
                        "length": 2.1,
                        "begin_shape_index": 1
                      },
                      {
                        "type": 4,
                        "instruction": "Arrive at destination.",
                        "length": 0.0,
                        "begin_shape_index": 2
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val valhallaRoutes = OsrmRouteEngine.parseValhallaRouteJson(
            jsonText = valhallaJson,
            destination = LatLon(-6.24356, 106.62538),
            destinationLabel = "Vega Hotel Gading Serpong",
            sourcePrefix = "Valhalla-motorcycle",
        )
        assertEquals(1, valhallaRoutes.size)
        val motorcycleRoute = valhallaRoutes.first()
        assertEquals(3, motorcycleRoute.points.size)
        assertEquals(-6.19259, motorcycleRoute.points[1].latitude, 0.0001)
        assertEquals(106.76238, motorcycleRoute.points[1].longitude, 0.0001)
        assertEquals(24_400.0, motorcycleRoute.totalDistanceMeters, 1.0)
        assertEquals(ManeuverType.TURN_LEFT, motorcycleRoute.steps[1].maneuver)

        val tollCarRoute = ActiveRoute(
            destinationLabel = "Vega Hotel Gading Serpong",
            destination = LatLon(-6.24356, 106.62538),
            encodedPolyline = motorcycleRoute.encodedPolyline,
            points = points,
            totalDistanceMeters = 20_340.0,
            totalDurationSeconds = 1074.0,
            steps = listOf(
                RouteStep("Head toward Jl. Pejuangan", ManeuverType.STRAIGHT, points[0], 110.0),
                RouteStep("Turn right onto Jalan Pejuangan Raya", ManeuverType.TURN_RIGHT, points[1], 569.0),
            ),
            fetchedAtEpochMs = 0L,
            routingSource = "OSRM#1",
        )

        val selected = OsrmRouteEngine.selectBestRoute(
            candidates = listOf(tollCarRoute, motorcycleRoute),
            hints = RouteMatchHints(
                expectedRemainingMeters = OsrmRouteEngine.parseDistanceMeters("24.2 km"),
                primaryInstruction = "Head toward Jl. Pejuangan",
                nextInstruction = "Turn left",
                nextManeuver = ManeuverType.TURN_LEFT,
            ),
        )
        assertEquals(motorcycleRoute.routingSource, selected?.routingSource)

        // When Google Maps is in car mode on the 20.3 km toll route, OSRM#1 wins
        val selectedCar = OsrmRouteEngine.selectBestRoute(
            candidates = listOf(tollCarRoute, motorcycleRoute),
            hints = RouteMatchHints(
                expectedRemainingMeters = OsrmRouteEngine.parseDistanceMeters("20.3 km"),
                primaryInstruction = "Head toward Jl. Pejuangan",
                nextInstruction = "Turn right",
                nextManeuver = ManeuverType.TURN_RIGHT,
            ),
        )
        assertEquals("OSRM#1", selectedCar?.routingSource)
    }

    @Test
    fun extractsTravelModeAndViaRoadFromMapsUrlsAndShareText() {
        val shareText = """
            Shared route
            From Current Location to Vega Hotel Gading Serpong via Jl. Meruya Ilir.
            To see this route visit https://maps.app.goo.gl/Test123
        """.trimIndent()
        val parsedShare = OsrmRouteEngine.parseDestinationInput(shareText)
        assertIs<ParsedDestinationInput.ShortMapsUrl>(parsedShare)
        assertEquals("Vega Hotel Gading Serpong", parsedShare.labelHint)
        assertEquals("Jl. Meruya Ilir", parsedShare.viaRoadHint)

        val twoWheelerUrl = OsrmRouteEngine.parseDestinationInput(
            "https://www.google.com/maps/dir/Current+Location/Vega+Hotel/@-6.21,106.70,13z/data=!4m4!4m3!1m0!1m0!3e9",
        )
        assertNotNull(twoWheelerUrl)
        assertEquals(RouteTravelModeHint.TWO_WHEELER, twoWheelerUrl.travelModeHint)
    }

    @Test
    fun extractsCorridorRoadsAndSelectsMatchingNorthernCorridorOverCloserSouthernDistance() {
        val mapsTexts = listOf(
            "41 min (24 km) · via Jl. Daan Mogot",
            "Head west on Jl. Melati",
            "Turn left onto Jl. Pejuangan",
            "Turn right onto Jl. Kebon Jeruk Raya/Jl. Arjuna",
            "Continue onto Jl. Panjang",
            "Turn left onto Jl. Daan Mogot",
            "Continue onto Jl. Jenderal Sudirman",
            "Keep right to continue on Jl. MH. Thamrin",
            "Turn right onto Jl. Gading Serpong Boulevard",
            "Pass by Indomaret (on the right in 500 m)",
            "Turn right",
        )

        val viaHint = OsrmRouteEngine.extractViaRoadHint(mapsTexts)
        assertEquals("Jl. Daan Mogot", viaHint)

        val extractedRoads = OsrmRouteEngine.extractRoadHintsFromTexts(
            mapsTexts + listOf("Jl. Taman Aries", "Jl. Aries Utama III"),
            allowStandaloneRoads = false,
        )
        assertTrue(extractedRoads.contains("Jl. Melati"))
        assertTrue(extractedRoads.contains("Jl. Pejuangan"))
        assertTrue(extractedRoads.contains("Jl. Kebon Jeruk Raya"))
        assertTrue(extractedRoads.contains("Jl. Arjuna"))
        assertTrue(extractedRoads.contains("Jl. Panjang"))
        assertTrue(extractedRoads.contains("Jl. Daan Mogot"))
        assertTrue(extractedRoads.contains("Jl. Jenderal Sudirman"))
        assertTrue(extractedRoads.contains("Jl. MH. Thamrin"))
        assertTrue(extractedRoads.contains("Jl. Gading Serpong Boulevard"))
        assertFalse(extractedRoads.any { it.contains("the right", ignoreCase = true) })
        assertFalse(extractedRoads.any { it.contains("Taman Aries", ignoreCase = true) })

        val cueOnlyRoads = OsrmRouteEngine.extractRoadHintsFromTexts(
            listOf("Jl. Daan Mogot"),
            allowStandaloneRoads = true,
        )
        assertEquals(listOf("Jl. Daan Mogot"), cueOnlyRoads)

        val samplePoints = listOf(
            LatLon(-6.19251, 106.76331),
            LatLon(-6.24356, 106.62538),
        )
        val encoded = encodeTestPolyline(samplePoints)

        // Southern Ciledug/Meruya route: closer in OSM distance (24.6 km vs Maps' 24.2 km)
        val southernRoute = ActiveRoute(
            destinationLabel = "Vega Hotel Gading Serpong",
            destination = samplePoints.last(),
            encodedPolyline = encoded,
            points = samplePoints,
            totalDistanceMeters = 24_625.0,
            totalDurationSeconds = 2_400.0,
            steps = listOf(
                RouteStep("Head west on Jalan Melati", ManeuverType.STRAIGHT, samplePoints[0], 110.0),
                RouteStep("Turn left onto Jalan Pejuangan", ManeuverType.TURN_LEFT, samplePoints[0], 450.0),
                RouteStep("Continue onto Jalan Meruya Ilir", ManeuverType.STRAIGHT, samplePoints[0], 3_000.0),
                RouteStep("Continue onto Jalan Ciledug Raya", ManeuverType.STRAIGHT, samplePoints[0], 8_000.0),
                RouteStep("Continue onto Jalan Graha Raya Bintaro", ManeuverType.STRAIGHT, samplePoints[1], 5_000.0),
            ),
            fetchedAtEpochMs = 0L,
            routingSource = "Valhalla-motorcycle-short#2",
        )

        // Northern Daan Mogot -> Sudirman -> Thamrin -> Gading Serpong route: 30.19 km in OSM
        val northernRoute = ActiveRoute(
            destinationLabel = "Vega Hotel Gading Serpong",
            destination = samplePoints.last(),
            encodedPolyline = encoded,
            points = samplePoints,
            totalDistanceMeters = 30_190.0,
            totalDurationSeconds = 2_500.0,
            steps = listOf(
                RouteStep("Drive west on Jalan Melati", ManeuverType.STRAIGHT, samplePoints[0], 110.0),
                RouteStep("Turn right onto Jalan Panjang Raya", ManeuverType.TURN_RIGHT, samplePoints[0], 1_600.0),
                RouteStep("Turn left onto Jalan Daan Mogot", ManeuverType.TURN_LEFT, samplePoints[0], 7_100.0),
                RouteStep("Continue onto Jalan Jend. Sudirman", ManeuverType.STRAIGHT, samplePoints[0], 2_500.0),
                RouteStep(
                    instruction = "Keep right onto Jalan Muhammad Husni Thamrin",
                    maneuver = ManeuverType.SLIGHT_RIGHT,
                    location = samplePoints[0],
                    distanceMeters = 2_600.0,
                    streetName = "Jalan Muhammad Husni Thamrin",
                ),
                RouteStep("Turn right onto Jalan Boulevard Gading Serpong", ManeuverType.TURN_RIGHT, samplePoints[1], 2_400.0),
            ),
            fetchedAtEpochMs = 0L,
            routingSource = "Valhalla-motorcycle#1",
        )

        // Cross-provider abbreviation & word-order matching
        assertTrue(OsrmRouteEngine.routeMatchesCorridorRoad(northernRoute, "Jl. MH. Thamrin"))
        assertTrue(OsrmRouteEngine.routeMatchesCorridorRoad(northernRoute, "Jl. Jenderal Sudirman"))
        assertTrue(OsrmRouteEngine.routeMatchesCorridorRoad(northernRoute, "Jl. Gading Serpong Boulevard"))
        assertFalse(OsrmRouteEngine.routeMatchesCorridorRoad(southernRoute, "Jl. Daan Mogot"))

        // Even with only "via Jl. Daan Mogot" from Route Preview, northern corridor wins
        val selectedByVia = OsrmRouteEngine.selectBestRoute(
            candidates = listOf(southernRoute, northernRoute),
            hints = RouteMatchHints(
                expectedRemainingMeters = 24_200.0,
                viaRoadHint = viaHint,
            ),
        )
        assertEquals("Valhalla-motorcycle#1", selectedByVia?.routingSource)

        // With full Directions corridor roads, northern corridor wins decisively
        val selectedByCorridor = OsrmRouteEngine.selectBestRoute(
            candidates = listOf(southernRoute, northernRoute),
            hints = RouteMatchHints(
                expectedRemainingMeters = 24_200.0,
                corridorRoads = extractedRoads,
            ),
        )
        assertEquals("Valhalla-motorcycle#1", selectedByCorridor?.routingSource)
    }

    @Test
    fun parsesMultiPlaceNominatimResultsAndValhallaAlternatesWithEtaAndSummary() {
        val nominatimMultiJson = """
            [
              {
                "lat": "-6.24356",
                "lon": "106.62538",
                "name": "Vega Hotel Gading Serpong",
                "display_name": "Vega Hotel Gading Serpong, Jalan CBD Barat, Kelapa Dua, Tangerang"
              },
              {
                "lat": "-6.23000",
                "lon": "106.64000",
                "name": "Vega Residence",
                "display_name": "Vega Residence, Serpong, Tangerang"
              }
            ]
        """.trimIndent()
        val places = OsrmRouteEngine.parseNominatimPlacesJson(
            nominatimMultiJson,
            origin = LatLon(-6.1925, 106.7633),
        )
        assertEquals(2, places.size)
        assertEquals("Vega Hotel Gading Serpong", places[0].name)
        assertEquals("Jalan CBD Barat, Kelapa Dua, Tangerang", places[0].subtitle)
        assertNotNull(places[0].distanceMeters)
        assertTrue(places[0].distanceMeters!! > 10_000.0)

        val altPoints = listOf(
            LatLon(-6.1925, 106.7633),
            LatLon(-6.1925, 106.7500),
            LatLon(-6.2435, 106.6254),
        )
        val encoded6 = encodeTestPolyline(altPoints, precision = 1e6)
        val valhallaWithAlternates = """
            {
              "trip": {
                "summary": { "length": 24.4, "time": 2400.0 },
                "legs": [
                  {
                    "shape": "$encoded6",
                    "maneuvers": [
                      {
                        "type": 3,
                        "instruction": "Drive west on Jalan Pejuangan.",
                        "length": 1.4,
                        "time": 120.0,
                        "street_names": ["Jalan Pejuangan"],
                        "begin_shape_index": 0
                      },
                      {
                        "type": 15,
                        "instruction": "Turn left onto Jalan Panjang.",
                        "length": 23.0,
                        "time": 2280.0,
                        "street_names": ["Jalan Panjang"],
                        "begin_shape_index": 1
                      },
                      {
                        "type": 4,
                        "instruction": "Arrive at destination.",
                        "length": 0.0,
                        "time": 0.0,
                        "begin_shape_index": 2
                      }
                    ]
                  }
                ]
              },
              "alternates": [
                {
                  "trip": {
                    "summary": { "length": 26.8, "time": 2640.0 },
                    "legs": [
                      {
                        "shape": "$encoded6",
                        "maneuvers": [
                          {
                            "type": 3,
                            "instruction": "Drive north on Jalan Daan Mogot.",
                            "length": 26.8,
                            "time": 2640.0,
                            "street_names": ["Jalan Daan Mogot"],
                            "begin_shape_index": 0
                          },
                          {
                            "type": 4,
                            "instruction": "Arrive at destination.",
                            "length": 0.0,
                            "time": 0.0,
                            "begin_shape_index": 2
                          }
                        ]
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsedRoutes = OsrmRouteEngine.parseValhallaRouteJson(
            jsonText = valhallaWithAlternates,
            destination = altPoints.last(),
            destinationLabel = "Vega Hotel Gading Serpong",
            sourcePrefix = "Valhalla-Motorcycle",
            travelProfile = OsmTravelProfile.MOTORCYCLE,
        )
        assertEquals(2, parsedRoutes.size)
        assertEquals("via Jalan Panjang · Jalan Pejuangan", parsedRoutes[0].summary)
        assertEquals("via Jalan Daan Mogot", parsedRoutes[1].summary)
        assertEquals(OsmTravelProfile.MOTORCYCLE, parsedRoutes[0].travelProfile)

        // Segment projection halfway along long straight segment (~735m between vertex 0 and 1)
        // must NOT trigger false off-route despite being >120m from both vertices!
        val midpointLat = -6.1925
        val midpointLon = (106.7633 + 106.7500) / 2.0
        val progress = OsrmRouteEngine.computeProgress(
            route = parsedRoutes[0],
            currentLat = midpointLat,
            currentLon = midpointLon,
            nowEpochMs = 1_700_000_000_000L,
        )
        assertNotNull(progress)
        assertFalse(progress.isOffRoute)
        assertFalse(progress.isArrived)
        assertEquals(ManeuverType.TURN_LEFT, progress.immediateManeuver)
        assertTrue(progress.etaText.contains("·"))
        assertEquals("Jalan Pejuangan", progress.currentStreetName)

        // Pure OSM navigation state preserves Valhalla route + ETA + next step
        val navState = CompanionBridge.buildPureOsmNavigationState(
            route = parsedRoutes[0],
            progress = progress,
            gps = GpsTelemetry(
                speedMps = 12f,
                bearingDeg = 270f,
                latitude = midpointLat,
                longitude = midpointLon,
                accuracyMeters = 5f,
                updatedAtEpochMs = 1_700_000_000_000L,
            ),
        )
        assertTrue(navState.hasActiveRoute)
        assertEquals("Valhalla-Motorcycle#1", navState.sourceApp)
        assertEquals("Turn left onto Jalan Panjang", navState.primaryInstruction)
        assertEquals("Arrive at destination", navState.nextStepInstruction)
        assertEquals(progress.etaText, navState.etaText)
        assertEquals(parsedRoutes[0].encodedPolyline, navState.routePolyline)

        // Arrival detection at destination endpoint
        val arrived = OsrmRouteEngine.computeProgress(
            route = parsedRoutes[0],
            currentLat = altPoints.last().latitude,
            currentLon = altPoints.last().longitude,
        )
        assertNotNull(arrived)
        assertTrue(arrived.isArrived)
        assertEquals(ManeuverType.ARRIVE, arrived.immediateManeuver)
        assertEquals("Arrived", arrived.distanceToTurnText)
        assertEquals("Arrived", arrived.etaText)
    }

    private fun encodeTestPolyline(
        points: List<LatLon>,
        precision: Double = 1e5,
    ): String {
        val out = StringBuilder()
        var lastLat = 0
        var lastLng = 0
        for (p in points) {
            val lat = (p.latitude * precision).roundToInt()
            val lng = (p.longitude * precision).roundToInt()
            encodeValue(lat - lastLat, out)
            encodeValue(lng - lastLng, out)
            lastLat = lat
            lastLng = lng
        }
        return out.toString()
    }

    private fun encodeValue(value: Int, out: StringBuilder) {
        var v = if (value < 0) (value shl 1).inv() else (value shl 1)
        while (v >= 0x20) {
            out.append(((0x20 or (v and 0x1f)) + 63).toChar())
            v = v shr 5
        }
        out.append((v + 63).toChar())
    }
}
