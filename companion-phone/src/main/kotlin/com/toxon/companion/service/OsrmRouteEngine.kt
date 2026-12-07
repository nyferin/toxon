package com.toxon.companion.service

import android.util.Log
import com.toxon.protocol.ManeuverType
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class LatLon(
    val latitude: Double,
    val longitude: Double,
)

data class RouteStep(
    val instruction: String,
    val maneuver: ManeuverType,
    val location: LatLon,
    val distanceMeters: Double,
    val streetName: String = "",
    val durationSeconds: Double = 0.0,
)

enum class OsmTravelProfile(
    val shortLabel: String,
    val fullLabel: String,
    val valhallaCosting: String,
    val osrmProfile: String,
    val useTolls: Double?,
    val useHighways: Double?,
    val maneuverPenalty: Int?,
) {
    MOTORCYCLE(
        shortLabel = "Motorcycle",
        fullLabel = "Motorcycle (No Tolls)",
        valhallaCosting = "motorcycle",
        osrmProfile = "driving",
        useTolls = 0.0,
        useHighways = 0.85,
        maneuverPenalty = 20,
    ),
    CAR_FASTEST(
        shortLabel = "Car",
        fullLabel = "Car (Fastest)",
        valhallaCosting = "auto",
        osrmProfile = "driving",
        useTolls = 1.0,
        useHighways = 1.0,
        maneuverPenalty = 15,
    ),
    CAR_NO_TOLLS(
        shortLabel = "Car No Toll",
        fullLabel = "Car (No Tolls)",
        valhallaCosting = "auto",
        osrmProfile = "driving",
        useTolls = 0.0,
        useHighways = 0.80,
        maneuverPenalty = 15,
    ),
    BICYCLE(
        shortLabel = "Bicycle",
        fullLabel = "Bicycle",
        valhallaCosting = "bicycle",
        osrmProfile = "bike",
        useTolls = null,
        useHighways = null,
        maneuverPenalty = 10,
    ),
    WALKING(
        shortLabel = "Walk",
        fullLabel = "Walking",
        valhallaCosting = "pedestrian",
        osrmProfile = "foot",
        useTolls = null,
        useHighways = null,
        maneuverPenalty = null,
    );

    companion object {
        fun fromStorageKey(key: String?): OsmTravelProfile =
            entries.firstOrNull { it.name == key } ?: MOTORCYCLE
    }
}

data class GeocodedPlace(
    val latLon: LatLon,
    val name: String,
    val subtitle: String = "",
    val distanceMeters: Double? = null,
)

enum class RouteTravelModeHint {
    AUTO,
    DRIVING,
    TWO_WHEELER,
    BICYCLE,
    WALKING,
}

data class RouteMatchHints(
    val expectedRemainingMeters: Double? = null,
    val primaryInstruction: String = "",
    val primaryManeuver: ManeuverType = ManeuverType.NONE,
    val nextInstruction: String = "",
    val nextManeuver: ManeuverType = ManeuverType.NONE,
    val viaRoadHint: String = "",
    val corridorRoads: List<String> = emptyList(),
    val travelModeHint: RouteTravelModeHint = RouteTravelModeHint.AUTO,
)

data class ActiveRoute(
    val destinationLabel: String,
    val destination: LatLon,
    val encodedPolyline: String,
    val points: List<LatLon>,
    val totalDistanceMeters: Double,
    val totalDurationSeconds: Double,
    val steps: List<RouteStep>,
    val fetchedAtEpochMs: Long,
    val routingSource: String = "OSRM",
    val summary: String = "",
    val travelProfile: OsmTravelProfile = OsmTravelProfile.MOTORCYCLE,
) {
    val cumulativeDistancesMeters: DoubleArray by lazy {
        OsrmRouteEngine.computeCumulativeDistances(points)
    }

    val stepPointIndices: IntArray by lazy {
        OsrmRouteEngine.mapStepsToPointIndices(points, steps)
    }
}

data class RouteAlternativesResult(
    val destinationLabel: String,
    val destination: LatLon,
    val routes: List<ActiveRoute>,
    val placeCandidates: List<GeocodedPlace> = emptyList(),
)

data class RouteProgress(
    val immediateInstruction: String,
    val immediateManeuver: ManeuverType,
    val distanceToTurnMeters: Double,
    val distanceToTurnText: String,
    val followingInstruction: String,
    val followingManeuver: ManeuverType,
    val remainingDistanceMeters: Double,
    val remainingDistanceText: String,
    val remainingDurationSeconds: Double = 0.0,
    val etaText: String = "",
    val distanceFromRouteMeters: Double,
    val isOffRoute: Boolean,
    val isArrived: Boolean = false,
    val currentStreetName: String = "",
)

sealed interface ParsedDestinationInput {
    val travelModeHint: RouteTravelModeHint
    val viaRoadHint: String

    data class Coordinates(
        val latLon: LatLon,
        val label: String,
        override val travelModeHint: RouteTravelModeHint = RouteTravelModeHint.AUTO,
        override val viaRoadHint: String = "",
    ) : ParsedDestinationInput

    data class Query(
        val query: String,
        val label: String = query,
        override val travelModeHint: RouteTravelModeHint = RouteTravelModeHint.AUTO,
        override val viaRoadHint: String = "",
    ) : ParsedDestinationInput

    data class ShortMapsUrl(
        val url: String,
        val labelHint: String = "",
        override val travelModeHint: RouteTravelModeHint = RouteTravelModeHint.AUTO,
        override val viaRoadHint: String = "",
    ) : ParsedDestinationInput
}

/**
 * Resolves shared/captured destinations (coordinates, Google Maps URLs, or place queries)
 * via Nominatim and fetches turn-by-turn road geometry from OSRM + Valhalla without API keys,
 * scoring candidate routes against Google Maps' live distance and maneuver cues.
 */
object OsrmRouteEngine {

    private const val TAG = "ToxonRouteEngine"
    private val json = Json { ignoreUnknownKeys = true }

    private val COORD_PAIR_REGEX = Regex("""(-?\d{1,2}\.\d{3,})\s*,\s*(-?\d{1,3}\.\d{3,})""")
    private val MAPS_AT_REGEX = Regex("""@(-?\d{1,2}\.\d+),\s*(-?\d{1,3}\.\d+)""")
    private val MAPS_DATA_3D4D_REGEX = Regex("""!3d(-?\d{1,2}\.\d+)!4d(-?\d{1,3}\.\d+)""")
    private val MAPS_DATA_1D2D_REGEX = Regex("""!1d(-?\d{1,3}\.\d+)!2d(-?\d{1,2}\.\d+)""")
    private val MAPS_DATA_MODE_REGEX = Regex("""!3e(\d+)""")
    private val URL_EXTRACT_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val FROM_TO_VIA_REGEX = Regex(
        """\bFrom\s+.+?\s+to\s+(.+?)(?:\s+via\s+(.+?))?[.!]?$""",
        RegexOption.IGNORE_CASE,
    )
    private val DISTANCE_PARSE_REGEX = Regex(
        """(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft|yd)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val OG_URL_REGEX = Regex(
        """<meta[^>]+property=["']og:url["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val CANONICAL_URL_REGEX = Regex(
        """<link[^>]+rel=["']canonical["'][^>]+href=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val OG_TITLE_REGEX = Regex(
        """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val HTML_TITLE_REGEX = Regex(
        """<title[^>]*>([^<]+)</title>""",
        RegexOption.IGNORE_CASE,
    )
    private val EMBEDDED_MAPS_URL_REGEX = Regex(
        """https://(?:www\.)?google\.[a-z.]+/maps/(?:dir|place|search)/[^"'\s<>\\]+""",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_HTML_BYTES = 512 * 1024

    fun looksLikeMapsLinkOrGeo(rawInput: String): Boolean {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return false
        if (trimmed.startsWith("geo:", ignoreCase = true)) return true
        val url = URL_EXTRACT_REGEX.find(trimmed)?.value?.lowercase(Locale.US) ?: return false
        return url.contains("maps.app.goo.gl") ||
            url.contains("goo.gl/maps") ||
            url.contains("maps.google.") ||
            url.contains("google.com/maps") ||
            url.contains("/maps/dir/") ||
            url.contains("/maps/place/") ||
            url.contains("/maps/search/")
    }

    fun parseDestinationInput(rawInput: String): ParsedDestinationInput? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null

        if (trimmed.startsWith("geo:", ignoreCase = true)) {
            return parseGeoUri(trimmed)
        }

        val urlMatch = URL_EXTRACT_REGEX.find(trimmed)
        if (urlMatch != null) {
            val url = urlMatch.value.trimEnd('.', ',', ';', ')')
            val (labelHint, viaRoadHint) = extractShareLabelAndViaHint(trimmed.substring(0, urlMatch.range.first))
            return parseMapsUrl(url, labelHint, viaRoadHint)
        }

        val directCoords = COORD_PAIR_REGEX.matchEntire(trimmed)
        if (directCoords != null) {
            val lat = directCoords.groupValues[1].toDoubleOrNull()
            val lon = directCoords.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                return ParsedDestinationInput.Coordinates(
                    latLon = LatLon(lat, lon),
                    label = String.format(Locale.US, "%.4f, %.4f", lat, lon),
                )
            }
        }

        return ParsedDestinationInput.Query(query = trimmed, label = trimmed)
    }

    private fun extractShareLabelAndViaHint(prefixText: String): Pair<String, String> {
        val lines = prefixText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()
        for (line in lines) {
            val match = FROM_TO_VIA_REGEX.find(line)
            val fromTo = match?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val via = match?.groupValues?.getOrNull(2)?.trim().orEmpty()
            if (fromTo.isNotBlank() && !isOriginPlaceholder(fromTo)) {
                return fromTo to via
            }
        }
        val fallbackLabel = lines.firstOrNull { line ->
            val lower = line.lowercase(Locale.US)
            lower != "shared route" &&
                lower != "dropped pin" &&
                !lower.startsWith("to see this route") &&
                !lower.startsWith("from ") &&
                !lower.contains("see my trip progress") &&
                !lower.startsWith("i'm on my way") &&
                !lower.startsWith("i’m on my way") &&
                !Regex("""^\d+\s?(?:hr|h|min)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower) &&
                !Regex("""^\d+\.\s""").containsMatchIn(lower)
        }.orEmpty()
        return fallbackLabel to ""
    }

    private fun parseGeoUri(uriText: String): ParsedDestinationInput? {
        val afterScheme = uriText.removePrefix("geo:").removePrefix("GEO:")
        val queryStart = afterScheme.indexOf('?')
        val coordsPart = if (queryStart >= 0) afterScheme.substring(0, queryStart) else afterScheme
        val queryPart = if (queryStart >= 0) afterScheme.substring(queryStart + 1) else ""
        val params = parseQueryParams(queryPart)
        val qParam = params["q"].orEmpty().trim()

        val coords = COORD_PAIR_REGEX.find(coordsPart)
        if (coords != null) {
            val lat = coords.groupValues[1].toDoubleOrNull()
            val lon = coords.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && !(lat == 0.0 && lon == 0.0) && isValidCoordinate(lat, lon)) {
                val label = extractLabelFromGeoQuery(qParam).ifBlank {
                    String.format(Locale.US, "%.4f, %.4f", lat, lon)
                }
                return ParsedDestinationInput.Coordinates(LatLon(lat, lon), label)
            }
        }

        if (qParam.isNotBlank()) {
            val qCoords = COORD_PAIR_REGEX.find(qParam)
            if (qCoords != null) {
                val lat = qCoords.groupValues[1].toDoubleOrNull()
                val lon = qCoords.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                    val label = extractLabelFromGeoQuery(qParam).ifBlank { qParam }
                    return ParsedDestinationInput.Coordinates(LatLon(lat, lon), label)
                }
            }
            return ParsedDestinationInput.Query(qParam, qParam)
        }
        return null
    }

    private fun extractLabelFromGeoQuery(qParam: String): String {
        val parenStart = qParam.indexOf('(')
        val parenEnd = qParam.lastIndexOf(')')
        if (parenStart >= 0 && parenEnd > parenStart) {
            return qParam.substring(parenStart + 1, parenEnd).trim()
        }
        return qParam
    }

    internal fun parseMapsUrl(
        url: String,
        labelHint: String = "",
        viaRoadHint: String = "",
    ): ParsedDestinationInput {
        val lower = url.lowercase(Locale.US)
        if (lower.contains("maps.app.goo.gl") || lower.contains("goo.gl/maps")) {
            return ParsedDestinationInput.ShortMapsUrl(url, labelHint, RouteTravelModeHint.AUTO, viaRoadHint)
        }

        val queryPart = url.substringAfter('?', "")
        val params = parseQueryParams(queryPart)
        val travelModeHint = parseTravelModeFromMapsUrl(url, params)
        val candidateParam = params["destination"]
            ?: params["daddr"]
            ?: params["q"]
            ?: params["query"]

        val dirDestination = extractDirDestinationSegment(url)

        val placeMatch = Regex("""/maps/place/([^/?@]+)""").find(url)
        val placeLabel = placeMatch?.groupValues?.getOrNull(1)
            ?.let(::decodeUrlSegment)
            .orEmpty()

        val label = labelHint.ifBlank {
            candidateParam?.takeUnless { COORD_PAIR_REGEX.matches(it) }.orEmpty()
        }.ifBlank {
            dirDestination.takeUnless { COORD_PAIR_REGEX.matches(it) }.orEmpty()
        }.ifBlank {
            placeLabel
        }

        // In /maps/dir/ routes, waypoint data uses !1d<lon>!2d<lat> (last match = final destination),
        // while /maps/place/ pins use !3d<lat>!4d<lon>. Prefer last match so multi-stop/origin routes pick destination.
        val last1d2d = MAPS_DATA_1D2D_REGEX.findAll(url).lastOrNull()
        val last3d4d = MAPS_DATA_3D4D_REGEX.findAll(url).lastOrNull()

        val dataCoords: LatLon? = when {
            last3d4d != null && (last1d2d == null || last3d4d.range.first > last1d2d.range.first) -> {
                val lat = last3d4d.groupValues[1].toDoubleOrNull()
                val lon = last3d4d.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null && isValidCoordinate(lat, lon)) LatLon(lat, lon) else null
            }
            last1d2d != null -> {
                val lon = last1d2d.groupValues[1].toDoubleOrNull()
                val lat = last1d2d.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null && isValidCoordinate(lat, lon)) LatLon(lat, lon) else null
            }
            else -> null
        }

        if (dataCoords != null) {
            return ParsedDestinationInput.Coordinates(
                latLon = dataCoords,
                label = label.ifBlank { String.format(Locale.US, "%.4f, %.4f", dataCoords.latitude, dataCoords.longitude) },
                travelModeHint = travelModeHint,
                viaRoadHint = viaRoadHint,
            )
        }

        if (!candidateParam.isNullOrBlank()) {
            val coordMatch = COORD_PAIR_REGEX.find(candidateParam)
            if (coordMatch != null) {
                val lat = coordMatch.groupValues[1].toDoubleOrNull()
                val lon = coordMatch.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                    return ParsedDestinationInput.Coordinates(
                        latLon = LatLon(lat, lon),
                        label = label.ifBlank { candidateParam },
                        travelModeHint = travelModeHint,
                        viaRoadHint = viaRoadHint,
                    )
                }
            }
            return ParsedDestinationInput.Query(
                query = candidateParam,
                label = label.ifBlank { candidateParam },
                travelModeHint = travelModeHint,
                viaRoadHint = viaRoadHint,
            )
        }

        if (dirDestination.isNotBlank()) {
            val dirCoords = COORD_PAIR_REGEX.matchEntire(dirDestination)
            if (dirCoords != null) {
                val lat = dirCoords.groupValues[1].toDoubleOrNull()
                val lon = dirCoords.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                    return ParsedDestinationInput.Coordinates(
                        latLon = LatLon(lat, lon),
                        label = label.ifBlank { dirDestination },
                        travelModeHint = travelModeHint,
                        viaRoadHint = viaRoadHint,
                    )
                }
            }
            return ParsedDestinationInput.Query(
                query = dirDestination,
                label = label.ifBlank { dirDestination },
                travelModeHint = travelModeHint,
                viaRoadHint = viaRoadHint,
            )
        }

        if (placeLabel.isNotBlank()) {
            val atMatch = MAPS_AT_REGEX.find(url)
            if (atMatch != null) {
                val lat = atMatch.groupValues[1].toDoubleOrNull()
                val lon = atMatch.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                    return ParsedDestinationInput.Coordinates(
                        latLon = LatLon(lat, lon),
                        label = label.ifBlank { placeLabel },
                        travelModeHint = travelModeHint,
                        viaRoadHint = viaRoadHint,
                    )
                }
            }
            return ParsedDestinationInput.Query(
                query = placeLabel,
                label = label.ifBlank { placeLabel },
                travelModeHint = travelModeHint,
                viaRoadHint = viaRoadHint,
            )
        }

        val atMatch = MAPS_AT_REGEX.find(url)
        if (atMatch != null) {
            val lat = atMatch.groupValues[1].toDoubleOrNull()
            val lon = atMatch.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                return ParsedDestinationInput.Coordinates(
                    latLon = LatLon(lat, lon),
                    label = label.ifBlank { String.format(Locale.US, "%.4f, %.4f", lat, lon) },
                    travelModeHint = travelModeHint,
                    viaRoadHint = viaRoadHint,
                )
            }
        }

        val rawFallback = label.ifBlank { url }
        return ParsedDestinationInput.Query(
            query = rawFallback,
            label = rawFallback,
            travelModeHint = travelModeHint,
            viaRoadHint = viaRoadHint,
        )
    }

    private fun parseTravelModeFromMapsUrl(
        url: String,
        params: Map<String, String>,
    ): RouteTravelModeHint {
        val dataMode = MAPS_DATA_MODE_REGEX.findAll(url).lastOrNull()?.groupValues?.getOrNull(1)
        when (dataMode) {
            "0" -> return RouteTravelModeHint.DRIVING
            "1" -> return RouteTravelModeHint.BICYCLE
            "2" -> return RouteTravelModeHint.WALKING
            "9" -> return RouteTravelModeHint.TWO_WHEELER
        }
        val travelModeParam = params["travelmode"]?.lowercase(Locale.US)
        when (travelModeParam) {
            "driving" -> return RouteTravelModeHint.DRIVING
            "two-wheeler", "two_wheeler", "motorcycle" -> return RouteTravelModeHint.TWO_WHEELER
            "bicycling", "bicycle" -> return RouteTravelModeHint.BICYCLE
            "walking" -> return RouteTravelModeHint.WALKING
        }
        return when (params["dirflg"]?.lowercase(Locale.US)) {
            "d" -> RouteTravelModeHint.DRIVING
            "b" -> RouteTravelModeHint.BICYCLE
            "w" -> RouteTravelModeHint.WALKING
            else -> RouteTravelModeHint.AUTO
        }
    }

    private fun isNonGeocodeableUrlOrEmpty(query: String): Boolean {
        val trimmed = query.trim()
        return trimmed.isBlank() || trimmed.startsWith("http", ignoreCase = true)
    }

    private fun extractDirDestinationSegment(url: String): String {
        val dirMarkerIdx = url.indexOf("/maps/dir/", ignoreCase = true)
        if (dirMarkerIdx < 0) return ""
        val afterDir = url.substring(dirMarkerIdx + "/maps/dir/".length)
            .substringBefore('?')
        val rawSegments = afterDir.split('/')
            .takeWhile { seg -> !seg.startsWith("@") && !seg.startsWith("data=", ignoreCase = true) }
            .map(::decodeUrlSegment)
        val nonEmpty = rawSegments.filter { it.isNotBlank() }
        if (nonEmpty.isEmpty()) return ""
        val last = nonEmpty.last()
        return if (isOriginPlaceholder(last)) "" else last
    }

    private fun decodeUrlSegment(segment: String): String =
        runCatching { URLDecoder.decode(segment, "UTF-8") }
            .getOrDefault(segment)
            .replace('+', ' ')
            .trim()

    private fun isOriginPlaceholder(value: String): Boolean {
        val lower = value.trim().lowercase(Locale.US)
        return lower == "current location" ||
            lower == "my location" ||
            lower == "your location" ||
            lower == "lokasi anda" ||
            lower == "lokasi saya" ||
            lower == "start"
    }

    suspend fun resolveAndFetchRoutes(
        rawInput: String,
        origin: LatLon,
        profile: OsmTravelProfile = OsmTravelProfile.MOTORCYCLE,
    ): RouteAlternativesResult? = withContext(Dispatchers.IO) {
        val parsed = parseDestinationInput(rawInput) ?: return@withContext null
        var placeCandidates: List<GeocodedPlace> = emptyList()
        val resolvedTarget: Pair<LatLon, String> = when (parsed) {
            is ParsedDestinationInput.Coordinates -> parsed.latLon to parsed.label
            is ParsedDestinationInput.ShortMapsUrl -> {
                val (expandedUrl, htmlBody) = expandShortUrlWithHtml(parsed.url)
                val expandedParsed = parseMapsUrl(expandedUrl, parsed.labelHint, parsed.viaRoadHint).let { direct ->
                    val needsHtmlFallback = direct is ParsedDestinationInput.ShortMapsUrl ||
                        (direct is ParsedDestinationInput.Query && direct.query.startsWith("http", ignoreCase = true))
                    if (needsHtmlFallback && !htmlBody.isNullOrBlank()) {
                        extractDestinationFromHtml(htmlBody, parsed.labelHint) ?: direct
                    } else {
                        direct
                    }
                }
                when (expandedParsed) {
                    is ParsedDestinationInput.Coordinates -> expandedParsed.latLon to expandedParsed.label
                    is ParsedDestinationInput.Query -> {
                        if (isNonGeocodeableUrlOrEmpty(expandedParsed.query)) {
                            return@withContext null
                        }
                        placeCandidates = searchPlaces(expandedParsed.query, origin, limit = 5)
                        val first = placeCandidates.firstOrNull() ?: return@withContext null
                        first.latLon to expandedParsed.label.ifBlank { first.name }
                    }
                    is ParsedDestinationInput.ShortMapsUrl -> return@withContext null
                }
            }
            is ParsedDestinationInput.Query -> {
                val finalParsed = if (parsed.query.startsWith("http", ignoreCase = true)) {
                    val html = httpGet(parsed.query, accept = "text/html,application/xhtml+xml", maxBytes = MAX_HTML_BYTES)
                    if (!html.isNullOrBlank()) {
                        extractDestinationFromHtml(html, parsed.label.takeUnless { it.startsWith("http", ignoreCase = true) }.orEmpty())
                            ?: parsed
                    } else {
                        parsed
                    }
                } else {
                    parsed
                }
                when (finalParsed) {
                    is ParsedDestinationInput.Coordinates -> finalParsed.latLon to finalParsed.label
                    is ParsedDestinationInput.Query -> {
                        if (isNonGeocodeableUrlOrEmpty(finalParsed.query)) {
                            return@withContext null
                        }
                        placeCandidates = searchPlaces(finalParsed.query, origin, limit = 5)
                        val first = placeCandidates.firstOrNull() ?: return@withContext null
                        first.latLon to first.name.ifBlank { finalParsed.label }
                    }
                    is ParsedDestinationInput.ShortMapsUrl -> return@withContext null
                }
            }
        }

        val routes = fetchNativeRoutes(
            origin = origin,
            destination = resolvedTarget.first,
            destinationLabel = resolvedTarget.second,
            profile = profile,
        )
        if (routes.isEmpty()) return@withContext null
        RouteAlternativesResult(
            destinationLabel = resolvedTarget.second,
            destination = resolvedTarget.first,
            routes = routes,
            placeCandidates = placeCandidates,
        )
    }

    suspend fun searchPlaces(
        query: String,
        biasOrigin: LatLon?,
        limit: Int = 5,
    ): List<GeocodedPlace> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.length < 2) return@withContext emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val viewboxParam = if (biasOrigin != null) {
            String.format(
                Locale.US,
                "&viewbox=%.4f,%.4f,%.4f,%.4f",
                biasOrigin.longitude - 0.8,
                biasOrigin.latitude + 0.8,
                biasOrigin.longitude + 0.8,
                biasOrigin.latitude - 0.8,
            )
        } else {
            ""
        }
        val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=1&limit=$limit&q=$encoded$viewboxParam"
        val body = httpGet(url) ?: return@withContext emptyList()
        parseNominatimPlacesJson(body, biasOrigin)
    }

    /**
     * Fetches OSM turn-by-turn routes using Valhalla (Bidirectional A* + costing models + polyline6 +
     * up to 2 alternates) as primary engine, falling back cleanly to OSRM (MLD/CH) if Valhalla is
     * unreachable or rate-limited.
     */
    suspend fun fetchNativeRoutes(
        origin: LatLon,
        destination: LatLon,
        destinationLabel: String,
        profile: OsmTravelProfile = OsmTravelProfile.MOTORCYCLE,
    ): List<ActiveRoute> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val valhallaRoutes = fetchValhallaCandidates(
            origin = origin,
            destination = destination,
            destinationLabel = destinationLabel,
            costing = profile.valhallaCosting,
            useTolls = profile.useTolls,
            useHighways = profile.useHighways,
            maneuverPenalty = profile.maneuverPenalty,
            useTrails = if (profile == OsmTravelProfile.MOTORCYCLE) 0.0 else null,
            shortest = false,
            alternates = 2,
            sourcePrefixOverride = "Valhalla-${profile.shortLabel}",
            travelProfile = profile,
            fetchedAtEpochMs = now,
        )
        if (valhallaRoutes.isNotEmpty()) {
            val distinct = deduplicateRoutes(valhallaRoutes).take(3)
            runCatching {
                val summary = distinct.joinToString {
                    "${it.routingSource}:${formatDistance(it.totalDistanceMeters)}/${formatDurationShort(it.totalDurationSeconds)}"
                }
                Log.i(TAG, "Valhalla native routes (${profile.shortLabel}): [$summary]")
            }
            return@withContext distinct
        }

        val osrmUrl = String.format(
            Locale.US,
            "https://router.project-osrm.org/route/v1/%s/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=polyline&steps=true&alternatives=3",
            profile.osrmProfile,
            origin.longitude,
            origin.latitude,
            destination.longitude,
            destination.latitude,
        )
        val osrmBody = httpGet(osrmUrl) ?: return@withContext emptyList()
        val osrmRoutes = parseOsrmRouteCandidatesJson(
            jsonText = osrmBody,
            destination = destination,
            destinationLabel = destinationLabel,
            travelProfile = profile,
            sourcePrefix = "OSRM-${profile.osrmProfile}",
            fetchedAtEpochMs = now,
        )
        val distinct = deduplicateRoutes(osrmRoutes).take(3)
        runCatching {
            val summary = distinct.joinToString {
                "${it.routingSource}:${formatDistance(it.totalDistanceMeters)}/${formatDurationShort(it.totalDurationSeconds)}"
            }
            Log.i(TAG, "OSRM fallback routes (${profile.osrmProfile}): [$summary]")
        }
        distinct
    }

    private fun deduplicateRoutes(routes: List<ActiveRoute>): List<ActiveRoute> {
        if (routes.size <= 1) return routes
        val accepted = ArrayList<ActiveRoute>(routes.size)
        for (candidate in routes) {
            val isDuplicate = accepted.any { existing ->
                val distDiff = abs(existing.totalDistanceMeters - candidate.totalDistanceMeters)
                val closeDist = distDiff <= max(120.0, existing.totalDistanceMeters * 0.015)
                val sameSummary = existing.summary.isNotBlank() &&
                    existing.summary.equals(candidate.summary, ignoreCase = true)
                closeDist && (sameSummary || existing.steps.size == candidate.steps.size)
            }
            if (!isDuplicate) {
                accepted += candidate
            }
        }
        return accepted.ifEmpty { listOf(routes.first()) }
    }

    suspend fun resolveAndFetchRoute(
        rawInput: String,
        origin: LatLon,
        hints: RouteMatchHints = RouteMatchHints(),
    ): ActiveRoute? = withContext(Dispatchers.IO) {
        val parsed = parseDestinationInput(rawInput) ?: return@withContext null
        val resolvedTarget: Triple<LatLon, String, ParsedDestinationInput> = when (parsed) {
            is ParsedDestinationInput.Coordinates -> Triple(parsed.latLon, parsed.label, parsed)
            is ParsedDestinationInput.ShortMapsUrl -> {
                val (expandedUrl, htmlBody) = expandShortUrlWithHtml(parsed.url)
                val expandedParsed = parseMapsUrl(expandedUrl, parsed.labelHint, parsed.viaRoadHint).let { direct ->
                    val needsHtmlFallback = direct is ParsedDestinationInput.ShortMapsUrl ||
                        (direct is ParsedDestinationInput.Query && direct.query.startsWith("http", ignoreCase = true))
                    if (needsHtmlFallback && !htmlBody.isNullOrBlank()) {
                        extractDestinationFromHtml(htmlBody, parsed.labelHint) ?: direct
                    } else {
                        direct
                    }
                }
                when (expandedParsed) {
                    is ParsedDestinationInput.Coordinates -> Triple(expandedParsed.latLon, expandedParsed.label, expandedParsed)
                    is ParsedDestinationInput.Query -> {
                        if (isNonGeocodeableUrlOrEmpty(expandedParsed.query)) {
                            return@withContext null
                        }
                        val geo = geocodeQuery(expandedParsed.query, origin) ?: return@withContext null
                        Triple(geo.first, expandedParsed.label.ifBlank { geo.second }, expandedParsed)
                    }
                    is ParsedDestinationInput.ShortMapsUrl -> return@withContext null
                }
            }
            is ParsedDestinationInput.Query -> {
                val finalParsed = if (parsed.query.startsWith("http", ignoreCase = true)) {
                    val html = httpGet(parsed.query, accept = "text/html,application/xhtml+xml", maxBytes = MAX_HTML_BYTES)
                    if (!html.isNullOrBlank()) {
                        extractDestinationFromHtml(html, parsed.label.takeUnless { it.startsWith("http", ignoreCase = true) }.orEmpty())
                            ?: parsed
                    } else {
                        parsed
                    }
                } else {
                    parsed
                }
                when (finalParsed) {
                    is ParsedDestinationInput.Coordinates -> Triple(finalParsed.latLon, finalParsed.label, finalParsed)
                    is ParsedDestinationInput.Query -> {
                        if (isNonGeocodeableUrlOrEmpty(finalParsed.query)) {
                            return@withContext null
                        }
                        val geo = geocodeQuery(finalParsed.query, origin) ?: return@withContext null
                        Triple(geo.first, finalParsed.label.ifBlank { geo.second }, finalParsed)
                    }
                    is ParsedDestinationInput.ShortMapsUrl -> return@withContext null
                }
            }
        }

        val mergedHints = hints.copy(
            viaRoadHint = hints.viaRoadHint.ifBlank { parsed.viaRoadHint.ifBlank { resolvedTarget.third.viaRoadHint } },
            travelModeHint = if (hints.travelModeHint != RouteTravelModeHint.AUTO) {
                hints.travelModeHint
            } else if (resolvedTarget.third.travelModeHint != RouteTravelModeHint.AUTO) {
                resolvedTarget.third.travelModeHint
            } else {
                parsed.travelModeHint
            },
        )

        fetchRoute(
            origin = origin,
            destination = resolvedTarget.first,
            destinationLabel = resolvedTarget.second,
            hints = mergedHints,
        )
    }

    internal fun extractDestinationFromHtml(
        html: String,
        labelHint: String = "",
    ): ParsedDestinationInput? {
        val unescaped = html
            .replace("\\u0021", "!")
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\/", "/")

        val embeddedUrl = OG_URL_REGEX.find(unescaped)?.groupValues?.getOrNull(1)
            ?.takeIf { it.contains("/maps/", ignoreCase = true) }
            ?: CANONICAL_URL_REGEX.find(unescaped)?.groupValues?.getOrNull(1)
                ?.takeIf { it.contains("/maps/", ignoreCase = true) }
            ?: EMBEDDED_MAPS_URL_REGEX.find(unescaped)?.value

        val rawTitle = (OG_TITLE_REGEX.find(unescaped)?.groupValues?.getOrNull(1)
            ?: HTML_TITLE_REGEX.find(unescaped)?.groupValues?.getOrNull(1))
            ?.replace(Regex("""\s*[-·|]\s*Google\s+Maps\s*$""", RegexOption.IGNORE_CASE), "")
            ?.trim()
            ?.takeUnless {
                it.isBlank() ||
                    it.equals("Google Maps", ignoreCase = true) ||
                    it.startsWith("Before you continue", ignoreCase = true)
            }
            .orEmpty()

        val effectiveHint = labelHint.ifBlank { rawTitle }

        if (!embeddedUrl.isNullOrBlank()) {
            val fromUrl = parseMapsUrl(embeddedUrl, effectiveHint)
            if (fromUrl is ParsedDestinationInput.Coordinates) return fromUrl
            if (fromUrl is ParsedDestinationInput.Query && !fromUrl.query.startsWith("http", ignoreCase = true)) {
                return fromUrl
            }
        }

        val last3d4d = MAPS_DATA_3D4D_REGEX.findAll(unescaped).lastOrNull()
        if (last3d4d != null) {
            val lat = last3d4d.groupValues[1].toDoubleOrNull()
            val lon = last3d4d.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                return ParsedDestinationInput.Coordinates(
                    latLon = LatLon(lat, lon),
                    label = effectiveHint.ifBlank { String.format(Locale.US, "%.4f, %.4f", lat, lon) },
                )
            }
        }

        val last1d2d = MAPS_DATA_1D2D_REGEX.findAll(unescaped).lastOrNull()
        if (last1d2d != null) {
            val lon = last1d2d.groupValues[1].toDoubleOrNull()
            val lat = last1d2d.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinate(lat, lon)) {
                return ParsedDestinationInput.Coordinates(
                    latLon = LatLon(lat, lon),
                    label = effectiveHint.ifBlank { String.format(Locale.US, "%.4f, %.4f", lat, lon) },
                )
            }
        }

        if (effectiveHint.isNotBlank()) {
            return ParsedDestinationInput.Query(query = effectiveHint, label = effectiveHint)
        }
        return null
    }

    suspend fun fetchRoute(
        origin: LatLon,
        destination: LatLon,
        destinationLabel: String,
        hints: RouteMatchHints = RouteMatchHints(),
    ): ActiveRoute? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val initialCandidates = coroutineScope {
            val osrmDeferred = async {
                val url = String.format(
                    Locale.US,
                    "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=polyline&steps=true&alternatives=3",
                    origin.longitude,
                    origin.latitude,
                    destination.longitude,
                    destination.latitude,
                )
                val body = httpGet(url) ?: return@async emptyList()
                parseOsrmRouteCandidatesJson(
                    jsonText = body,
                    destination = destination,
                    destinationLabel = destinationLabel,
                    fetchedAtEpochMs = now,
                )
            }

            val valhallaMotorcycleArterialDeferred = async {
                if (hints.travelModeHint == RouteTravelModeHint.BICYCLE ||
                    hints.travelModeHint == RouteTravelModeHint.WALKING
                ) {
                    return@async emptyList()
                }
                fetchValhallaCandidates(
                    origin = origin,
                    destination = destination,
                    destinationLabel = destinationLabel,
                    costing = "motorcycle",
                    useTolls = 0.0,
                    useHighways = 0.85,
                    maneuverPenalty = 25,
                    shortest = false,
                    alternates = 3,
                    fetchedAtEpochMs = now,
                )
            }

            val valhallaMotorcycleShortDeferred = async {
                if (hints.travelModeHint == RouteTravelModeHint.BICYCLE ||
                    hints.travelModeHint == RouteTravelModeHint.WALKING ||
                    hints.travelModeHint == RouteTravelModeHint.DRIVING
                ) {
                    return@async emptyList()
                }
                delay(450L)
                fetchValhallaCandidates(
                    origin = origin,
                    destination = destination,
                    destinationLabel = destinationLabel,
                    costing = "motorcycle",
                    useTolls = 0.0,
                    shortest = true,
                    alternates = 1,
                    fetchedAtEpochMs = now,
                )
            }

            val valhallaSecondaryDeferred = async {
                delay(220L)
                when (hints.travelModeHint) {
                    RouteTravelModeHint.BICYCLE -> fetchValhallaCandidates(
                        origin = origin,
                        destination = destination,
                        destinationLabel = destinationLabel,
                        costing = "bicycle",
                        useTolls = null,
                        shortest = false,
                        alternates = 2,
                        fetchedAtEpochMs = now,
                    )
                    RouteTravelModeHint.WALKING -> fetchValhallaCandidates(
                        origin = origin,
                        destination = destination,
                        destinationLabel = destinationLabel,
                        costing = "pedestrian",
                        useTolls = null,
                        shortest = false,
                        alternates = 1,
                        fetchedAtEpochMs = now,
                    )
                    RouteTravelModeHint.TWO_WHEELER -> emptyList()
                    RouteTravelModeHint.AUTO, RouteTravelModeHint.DRIVING -> fetchValhallaCandidates(
                        origin = origin,
                        destination = destination,
                        destinationLabel = destinationLabel,
                        costing = "auto",
                        useTolls = 0.0,
                        alternates = 3,
                        fetchedAtEpochMs = now,
                    )
                }
            }

            osrmDeferred.await() +
                valhallaMotorcycleArterialDeferred.await() +
                valhallaSecondaryDeferred.await() +
                valhallaMotorcycleShortDeferred.await()
        }

        val allCorridorHints = buildList {
            if (hints.viaRoadHint.isNotBlank()) add(hints.viaRoadHint)
            addAll(hints.corridorRoads)
        }.distinctBy(::corridorRoadKey)

        var candidates = initialCandidates
        val initialBest = selectBestRoute(candidates, hints)

        if (allCorridorHints.isNotEmpty() &&
            hints.travelModeHint != RouteTravelModeHint.BICYCLE &&
            hints.travelModeHint != RouteTravelModeHint.WALKING
        ) {
            val matchedInitial = if (initialBest != null) {
                allCorridorHints.count { routeMatchesCorridorRoad(initialBest, it) }
            } else {
                0
            }
            val needsCorridorFallback = initialBest == null ||
                matchedInitial == 0 ||
                (allCorridorHints.size >= 3 && matchedInitial * 2 < allCorridorHints.size)
            if (needsCorridorFallback) {
                val unmatched = if (initialBest == null) {
                    allCorridorHints
                } else {
                    allCorridorHints.filterNot { routeMatchesCorridorRoad(initialBest, it) }
                }
                val waypointCandidates = fetchCorridorWaypointCandidates(
                    origin = origin,
                    destination = destination,
                    destinationLabel = destinationLabel,
                    unmatchedRoads = unmatched,
                    hints = hints,
                    fetchedAtEpochMs = now,
                )
                if (waypointCandidates.isNotEmpty()) {
                    candidates += waypointCandidates
                }
            }
        }

        if (candidates.isEmpty()) return@withContext null
        val selected = selectBestRoute(candidates, hints)
        runCatching {
            val matchedCount = if (selected != null && allCorridorHints.isNotEmpty()) {
                allCorridorHints.count { routeMatchesCorridorRoad(selected, it) }
            } else {
                0
            }
            val summary = candidates.joinToString { "${it.routingSource}:${formatDistance(it.totalDistanceMeters)}" }
            Log.i(
                TAG,
                "Selected ${selected?.routingSource} (${formatDistance(selected?.totalDistanceMeters ?: 0.0)}) from [$summary]; expected=${hints.expectedRemainingMeters?.let(::formatDistance) ?: "none"}; corridorMatch=$matchedCount/${allCorridorHints.size}",
            )
        }
        selected
    }

    internal fun parseOsrmRouteJson(
        jsonText: String,
        destination: LatLon,
        destinationLabel: String,
        fetchedAtEpochMs: Long = System.currentTimeMillis(),
    ): ActiveRoute? = parseOsrmRouteCandidatesJson(
        jsonText = jsonText,
        destination = destination,
        destinationLabel = destinationLabel,
        fetchedAtEpochMs = fetchedAtEpochMs,
    ).firstOrNull()

    internal fun parseOsrmRouteCandidatesJson(
        jsonText: String,
        destination: LatLon,
        destinationLabel: String,
        fetchedAtEpochMs: Long = System.currentTimeMillis(),
        travelProfile: OsmTravelProfile = OsmTravelProfile.CAR_FASTEST,
        sourcePrefix: String = "OSRM",
    ): List<ActiveRoute> {
        val root = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return emptyList()
        if (root["code"]?.jsonPrimitive?.content != "Ok") return emptyList()
        val routesArray = root["routes"] as? JsonArray ?: return emptyList()

        return routesArray.mapIndexedNotNull { idx, routeEl ->
            val routeObj = routeEl as? JsonObject ?: return@mapIndexedNotNull null
            val encoded = routeObj["geometry"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                ?: return@mapIndexedNotNull null
            val points = decodePolyline(encoded)
            if (points.size < 2) return@mapIndexedNotNull null

            val totalDistance = routeObj["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0
            val totalDuration = routeObj["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0

            val steps = buildList {
                val legs = routeObj["legs"] as? JsonArray ?: return@buildList
                for (legEl in legs) {
                    val legObj = legEl as? JsonObject ?: continue
                    val stepArray = legObj["steps"] as? JsonArray ?: continue
                    for (stepEl in stepArray) {
                        val stepObj = stepEl as? JsonObject ?: continue
                        val streetName = stepObj["name"]?.jsonPrimitive?.content.orEmpty().trim()
                        val stepDist = stepObj["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                        val stepDur = stepObj["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                        val maneuverObj = stepObj["maneuver"] as? JsonObject ?: continue
                        val mType = maneuverObj["type"]?.jsonPrimitive?.content.orEmpty()
                        val mModifier = maneuverObj["modifier"]?.jsonPrimitive?.content.orEmpty()
                        val locArr = maneuverObj["location"] as? JsonArray
                        val lon = locArr?.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: continue
                        val lat = locArr.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: continue

                        val maneuver = mapOsrmManeuver(mType, mModifier)
                        val instruction = formatOsrmInstruction(
                            type = mType,
                            modifier = mModifier,
                            streetName = streetName,
                            destinationLabel = destinationLabel,
                        )
                        add(
                            RouteStep(
                                instruction = instruction,
                                maneuver = maneuver,
                                location = LatLon(lat, lon),
                                distanceMeters = stepDist,
                                streetName = streetName,
                                durationSeconds = stepDur,
                            ),
                        )
                    }
                }
            }

            ActiveRoute(
                destinationLabel = destinationLabel,
                destination = destination,
                encodedPolyline = encoded,
                points = points,
                totalDistanceMeters = totalDistance,
                totalDurationSeconds = totalDuration,
                steps = steps,
                fetchedAtEpochMs = fetchedAtEpochMs,
                routingSource = "$sourcePrefix#${idx + 1}",
                summary = summarizeMajorRoads(steps),
                travelProfile = travelProfile,
            )
        }
    }

    private fun fetchCorridorWaypointCandidates(
        origin: LatLon,
        destination: LatLon,
        destinationLabel: String,
        unmatchedRoads: List<String>,
        hints: RouteMatchHints,
        fetchedAtEpochMs: Long,
    ): List<ActiveRoute> {
        if (unmatchedRoads.isEmpty()) return emptyList()
        val chosenRoads = buildList {
            val via = hints.viaRoadHint.trim()
            if (via.isNotBlank() && unmatchedRoads.any { corridorRoadKey(it) == corridorRoadKey(via) }) {
                add(via)
            }
            // Prefer middle-corridor roads rather than just the immediate starting lane
            val middleFirst = if (unmatchedRoads.size > 2) {
                listOf(unmatchedRoads[unmatchedRoads.size / 2]) + unmatchedRoads
            } else {
                unmatchedRoads
            }
            for (r in middleFirst) {
                if (size >= 2) break
                if (none { corridorRoadKey(it) == corridorRoadKey(r) }) {
                    add(r)
                }
            }
        }
        val directDist = haversineMeters(origin.latitude, origin.longitude, destination.latitude, destination.longitude)
        val waypoints = chosenRoads.mapNotNull { road ->
            geocodeRoadInCorridor(road, origin, destination, directDist)
        }.filter { wp ->
            val viaDist = haversineMeters(origin.latitude, origin.longitude, wp.latitude, wp.longitude) +
                haversineMeters(wp.latitude, wp.longitude, destination.latitude, destination.longitude)
            viaDist <= max(directDist * 1.45, directDist + 4_000.0)
        }.sortedBy { wp ->
            haversineMeters(origin.latitude, origin.longitude, wp.latitude, wp.longitude)
        }
        if (waypoints.isEmpty()) return emptyList()

        val costing = if (hints.travelModeHint == RouteTravelModeHint.DRIVING) "auto" else "motorcycle"
        return fetchValhallaCandidates(
            origin = origin,
            destination = destination,
            destinationLabel = destinationLabel,
            costing = costing,
            useTolls = 0.0,
            useHighways = 0.85,
            maneuverPenalty = 25,
            shortest = false,
            alternates = 1,
            throughWaypoints = waypoints,
            sourcePrefixOverride = "Valhalla-corridor",
            fetchedAtEpochMs = fetchedAtEpochMs,
        )
    }

    private fun geocodeRoadInCorridor(
        roadQuery: String,
        origin: LatLon,
        destination: LatLon,
        directDistMeters: Double,
    ): LatLon? {
        val marginDeg = 0.08
        val minLat = minOf(origin.latitude, destination.latitude) - marginDeg
        val maxLat = maxOf(origin.latitude, destination.latitude) + marginDeg
        val minLon = minOf(origin.longitude, destination.longitude) - marginDeg
        val maxLon = maxOf(origin.longitude, destination.longitude) + marginDeg
        val expandedQuery = normalizeRoadName(roadQuery)
        if (expandedQuery.length < 4) return null
        val encoded = URLEncoder.encode(expandedQuery, "UTF-8")
        val url = String.format(
            Locale.US,
            "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&bounded=1&viewbox=%.5f,%.5f,%.5f,%.5f&q=%s",
            minLon,
            maxLat,
            maxLon,
            minLat,
            encoded,
        )
        val body = httpGet(url) ?: return null
        val wp = parseNominatimJson(body)?.first ?: return null
        val detourDist = haversineMeters(origin.latitude, origin.longitude, wp.latitude, wp.longitude) +
            haversineMeters(wp.latitude, wp.longitude, destination.latitude, destination.longitude)
        val maxReasonable = max(directDistMeters * 2.2, directDistMeters + 12_000.0)
        return wp.takeIf { detourDist <= maxReasonable }
    }

    private fun fetchValhallaCandidates(
        origin: LatLon,
        destination: LatLon,
        destinationLabel: String,
        costing: String,
        useTolls: Double?,
        useHighways: Double? = null,
        maneuverPenalty: Int? = null,
        useTrails: Double? = null,
        shortest: Boolean = false,
        alternates: Int = 0,
        throughWaypoints: List<LatLon> = emptyList(),
        sourcePrefixOverride: String? = null,
        travelProfile: OsmTravelProfile = OsmTravelProfile.MOTORCYCLE,
        fetchedAtEpochMs: Long,
    ): List<ActiveRoute> {
        val payload = buildJsonObject {
            put(
                "locations",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("lat", origin.latitude)
                            put("lon", origin.longitude)
                            put("type", "break")
                        },
                    )
                    for (wp in throughWaypoints) {
                        add(
                            buildJsonObject {
                                put("lat", wp.latitude)
                                put("lon", wp.longitude)
                                put("type", "through")
                            },
                        )
                    }
                    add(
                        buildJsonObject {
                            put("lat", destination.latitude)
                            put("lon", destination.longitude)
                            put("type", "break")
                        },
                    )
                },
            )
            put("costing", costing)
            if (useTolls != null || useHighways != null || maneuverPenalty != null || useTrails != null || shortest) {
                put(
                    "costing_options",
                    buildJsonObject {
                        put(
                            costing,
                            buildJsonObject {
                                if (useTolls != null) put("use_tolls", useTolls)
                                if (useHighways != null) put("use_highways", useHighways)
                                if (maneuverPenalty != null) put("maneuver_penalty", maneuverPenalty)
                                if (useTrails != null) put("use_trails", useTrails)
                                if (shortest) put("shortest", true)
                            },
                        )
                    },
                )
            }
            if (alternates > 0) {
                put("alternates", alternates)
            }
            put(
                "directions_options",
                buildJsonObject {
                    put("units", "kilometers")
                    put("language", "en-US")
                },
            )
        }.toString()

        val body = httpPostJson("https://valhalla1.openstreetmap.de/route", payload) ?: return emptyList()
        val prefix = sourcePrefixOverride ?: ("Valhalla-$costing" + if (shortest) "-short" else "")
        return parseValhallaRouteJson(
            jsonText = body,
            destination = destination,
            destinationLabel = destinationLabel,
            sourcePrefix = prefix,
            travelProfile = travelProfile,
            fetchedAtEpochMs = fetchedAtEpochMs,
        )
    }

    internal fun parseValhallaRouteJson(
        jsonText: String,
        destination: LatLon,
        destinationLabel: String,
        sourcePrefix: String = "Valhalla",
        travelProfile: OsmTravelProfile = OsmTravelProfile.MOTORCYCLE,
        fetchedAtEpochMs: Long = System.currentTimeMillis(),
    ): List<ActiveRoute> {
        val root = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return emptyList()
        val tripObjects = buildList {
            root["trip"]?.let { it as? JsonObject }?.let(::add)
            val alts = root["alternates"] as? JsonArray
            if (alts != null) {
                for (altEl in alts) {
                    val altTrip = (altEl as? JsonObject)?.get("trip") as? JsonObject
                    if (altTrip != null) add(altTrip)
                }
            }
        }

        return tripObjects.mapIndexedNotNull { idx, tripObj ->
            val legs = tripObj["legs"] as? JsonArray ?: return@mapIndexedNotNull null
            val mergedPoints = ArrayList<LatLon>()
            val steps = ArrayList<RouteStep>()

            for (legEl in legs) {
                val legObj = legEl as? JsonObject ?: continue
                val shape = legObj["shape"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: continue
                // Valhalla encodes geometry at polyline6 (1e-6)
                val legPoints = decodePolyline(shape, precisionFactor = 1e-6)
                if (legPoints.size < 2) continue
                if (mergedPoints.isEmpty()) {
                    mergedPoints.addAll(legPoints)
                } else {
                    mergedPoints.addAll(legPoints.drop(1))
                }

                val maneuvers = legObj["maneuvers"] as? JsonArray ?: continue
                for (mEl in maneuvers) {
                    val mObj = mEl as? JsonObject ?: continue
                    val valhallaType = mObj["type"]?.jsonPrimitive?.intOrNull ?: 0
                    val instruction = mObj["instruction"]?.jsonPrimitive?.content.orEmpty()
                        .trim()
                        .removeSuffix(".")
                    val lengthKm = mObj["length"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                    val stepDurationSec = mObj["time"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                    val beginIdx = (mObj["begin_shape_index"]?.jsonPrimitive?.intOrNull ?: 0)
                        .coerceIn(0, legPoints.lastIndex)
                    val stepLoc = legPoints[beginIdx]
                    val maneuver = mapValhallaManeuver(valhallaType, instruction)
                    val streetNamesJoined = (mObj["street_names"] as? JsonArray)
                        ?.mapNotNull { it.jsonPrimitive.content.takeIf(String::isNotBlank) }
                        ?.joinToString(" / ")
                        .orEmpty()
                    val firstStreet = streetNamesJoined.substringBefore(" / ").trim()
                    val finalInstruction = instruction.ifBlank {
                        if (firstStreet.isNotBlank()) "Continue onto $firstStreet" else "Continue"
                    }
                    steps.add(
                        RouteStep(
                            instruction = finalInstruction,
                            maneuver = maneuver,
                            location = stepLoc,
                            distanceMeters = lengthKm * 1000.0,
                            streetName = streetNamesJoined,
                            durationSeconds = stepDurationSec,
                        ),
                    )
                }
            }

            if (mergedPoints.size < 2) return@mapIndexedNotNull null
            val summaryObj = tripObj["summary"] as? JsonObject
            val summaryDistKm = summaryObj?.get("length")?.jsonPrimitive?.doubleOrNull
            val totalDistMeters = if (summaryDistKm != null && summaryDistKm > 0.0) {
                summaryDistKm * 1000.0
            } else {
                computeCumulativeDistances(mergedPoints).lastOrNull() ?: 0.0
            }
            val totalDurationSeconds = summaryObj?.get("time")?.jsonPrimitive?.doubleOrNull ?: 0.0
            val encoded5 = encodePolyline(mergedPoints)

            ActiveRoute(
                destinationLabel = destinationLabel,
                destination = destination,
                encodedPolyline = encoded5,
                points = mergedPoints,
                totalDistanceMeters = totalDistMeters,
                totalDurationSeconds = totalDurationSeconds,
                steps = steps,
                fetchedAtEpochMs = fetchedAtEpochMs,
                routingSource = "$sourcePrefix#${idx + 1}",
                summary = summarizeMajorRoads(steps),
                travelProfile = travelProfile,
            )
        }
    }

    private fun summarizeMajorRoads(steps: List<RouteStep>): String {
        if (steps.isEmpty()) return ""
        val roadDistances = LinkedHashMap<String, Double>()
        for (step in steps) {
            if (step.maneuver == ManeuverType.ARRIVE || step.distanceMeters < 120.0) continue
            val candidate = step.streetName.substringBefore(" / ").trim()
            if (candidate.length < 4) continue
            val key = corridorRoadKey(candidate)
            val existingName = roadDistances.keys.firstOrNull { corridorRoadKey(it) == key }
            val label = existingName ?: candidate
            roadDistances[label] = (roadDistances[label] ?: 0.0) + step.distanceMeters
        }
        val top = roadDistances.entries
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key }
        return if (top.isNotEmpty()) "via ${top.joinToString(" · ")}" else ""
    }

    internal fun selectBestRoute(
        candidates: List<ActiveRoute>,
        hints: RouteMatchHints,
    ): ActiveRoute? {
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()

        val expectedMeters = hints.expectedRemainingMeters?.takeIf { it > 100.0 }
        val streetHints = extractStreetTokens(
            hints.primaryInstruction,
            hints.nextInstruction,
        )
        val corridorHints = hints.corridorRoads.distinctBy(::corridorRoadKey)
        val hasViaHint = hints.viaRoadHint.isNotBlank() &&
            distinctiveRoadTokens(hints.viaRoadHint).isNotEmpty()
        val expectedNext = hints.nextManeuver
        val expectedNextTurnSide = turnSide(expectedNext)

        return candidates.minByOrNull { route ->
            var penalty = 0.0

            // 1. Distance similarity to Google Maps' live remaining distance
            if (expectedMeters != null) {
                val diffMeters = abs(route.totalDistanceMeters - expectedMeters)
                val absKmDiff = diffMeters / 1000.0
                val relDiff = diffMeters / max(expectedMeters, 500.0)
                penalty += absKmDiff * 18.0 + relDiff * 120.0
            }

            // 2. Travel mode preference when explicitly known
            val srcLower = route.routingSource.lowercase(Locale.US)
            when (hints.travelModeHint) {
                RouteTravelModeHint.TWO_WHEELER -> {
                    if (srcLower.contains("motorcycle")) penalty -= 12.0
                }
                RouteTravelModeHint.DRIVING -> {
                    if (srcLower.contains("osrm") || srcLower.contains("auto")) penalty -= 8.0
                }
                RouteTravelModeHint.BICYCLE -> {
                    if (srcLower.contains("bicycle")) penalty -= 15.0
                }
                RouteTravelModeHint.WALKING -> {
                    if (srcLower.contains("pedestrian")) penalty -= 15.0
                }
                RouteTravelModeHint.AUTO -> Unit
            }

            // 3. Early steps alignment with Google Maps primary/next turn cues (first ~800m / 8 steps)
            var earlyDist = 0.0
            var matchedStreet = false
            var matchedNextManeuver = false
            var sawOppositeTurnOnly = false
            for ((idx, step) in route.steps.withIndex()) {
                if (idx >= 8 || earlyDist > 850.0) break
                val normStep = normalizeRoadName("${step.instruction} ${step.streetName}")
                if (!matchedStreet && streetHints.isNotEmpty() &&
                    streetHints.any { token -> normStep.contains(token) }
                ) {
                    matchedStreet = true
                }
                if (idx > 0 && earlyDist <= 450.0 && expectedNext != ManeuverType.NONE &&
                    expectedNext != ManeuverType.STRAIGHT
                ) {
                    if (step.maneuver == expectedNext) {
                        matchedNextManeuver = true
                    } else if (expectedNextTurnSide != 0) {
                        val side = turnSide(step.maneuver)
                        if (side == expectedNextTurnSide) {
                            matchedNextManeuver = true
                        } else if (side == -expectedNextTurnSide && idx <= 2) {
                            sawOppositeTurnOnly = true
                        }
                    }
                }
                earlyDist += step.distanceMeters
            }
            if (matchedStreet) penalty -= 15.0
            if (matchedNextManeuver) penalty -= 12.0
            if (sawOppositeTurnOnly && !matchedNextManeuver) penalty += 8.0

            // 4. Strong corridor weighting for "via <road>" and observed Google Maps step roads
            if (hasViaHint && routeMatchesCorridorRoad(route, hints.viaRoadHint)) {
                penalty -= 160.0
            }
            if (corridorHints.isNotEmpty()) {
                val matchedCorridorCount = corridorHints.count { routeMatchesCorridorRoad(route, it) }
                penalty -= minOf(matchedCorridorCount, 16) * 80.0
            }

            penalty
        }
    }

    fun extractViaRoadHint(texts: Iterable<String>): String {
        for (raw in texts) {
            val match = VIA_ROAD_REGEX.find(raw) ?: continue
            val candidate = sanitizeRoadCandidate(match.groupValues[1])
            if (candidate.isNotBlank()) return candidate
        }
        return ""
    }

    fun extractRoadHintsFromTexts(
        texts: Iterable<String>,
        allowStandaloneRoads: Boolean = false,
    ): List<String> {
        val seenKeys = HashSet<String>()
        val result = ArrayList<String>()

        fun addCandidate(rawCandidate: String) {
            for (part in rawCandidate.split('/')) {
                val clean = sanitizeRoadCandidate(part)
                if (clean.isBlank()) continue
                val key = corridorRoadKey(clean)
                if (key.length < 4 || !seenKeys.add(key)) continue
                result += clean
                if (result.size >= MAX_CORRIDOR_ROADS) return
            }
        }

        for (raw in texts) {
            if (result.size >= MAX_CORRIDOR_ROADS) break
            for (line in raw.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.length < 4) continue
                val lower = trimmed.lowercase(Locale.US)
                if (lower.startsWith("pass by") ||
                    lower.startsWith("you have arrived") ||
                    lower.startsWith("destination will be")
                ) {
                    continue
                }
                for (match in VIA_ROAD_REGEX.findAll(trimmed)) {
                    addCandidate(match.groupValues[1])
                    if (result.size >= MAX_CORRIDOR_ROADS) break
                }
                for (match in INSTRUCTION_ROAD_REGEX.findAll(trimmed)) {
                    addCandidate(match.groupValues[1])
                    if (result.size >= MAX_CORRIDOR_ROADS) break
                }
                if (allowStandaloneRoads && STANDALONE_ROAD_REGEX.containsMatchIn(trimmed)) {
                    addCandidate(trimmed)
                }
            }
        }
        return result
    }

    fun routeMatchesCorridorRoad(route: ActiveRoute, roadHint: String): Boolean {
        val requiredTokens = distinctiveRoadTokens(roadHint)
        if (requiredTokens.isEmpty()) return false
        return route.steps.any { step ->
            val stepText = normalizeRoadName("${step.instruction} ${step.streetName}")
            val stepTokens = stepText.split(' ').filter { it.isNotBlank() }.toSet()
            requiredTokens.all { req -> req in stepTokens }
        }
    }

    internal fun corridorRoadKey(road: String): String {
        val tokens = distinctiveRoadTokens(road)
        return if (tokens.isNotEmpty()) {
            tokens.sorted().joinToString("_")
        } else {
            normalizeRoadName(road)
        }
    }

    private fun distinctiveRoadTokens(road: String): List<String> {
        val allTokens = normalizeRoadName(road)
            .split(' ')
            .filter { it.length >= 3 }
        val nonGeneric = allTokens.filterNot { it in GENERIC_ROAD_TOKENS }
        val chosen = if (nonGeneric.isNotEmpty()) {
            nonGeneric
        } else {
            allTokens.filterNot { it in BASIC_STREET_WORDS }
        }
        return chosen.distinct()
    }

    private fun sanitizeRoadCandidate(raw: String): String {
        var cleaned = raw.replace('\u00A0', ' ').trim()
        cleaned = cleaned
            .replace(Regex("""\s+(?:in|for)\s+\d+(?:[.,]\d+)?\s*(?:km|m|mi|ft|yd|min|hr|hrs)\b.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+\d+(?:[.,]\d+)?\s*(?:km|m|mi|ft|yd|min|hr|hrs)\b.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+\bto\s+stay\s+on\b.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+\btoward\b.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .trimEnd('.', ',', ':', ';', '-', ' ')
        if (cleaned.length < 4) return ""
        val lower = cleaned.lowercase(Locale.US)
        if (IGNORED_ROAD_FRAGMENTS.any { lower == it || lower.startsWith("$it ") || lower.contains("($it") }) {
            return ""
        }
        if (lower.startsWith("the left") ||
            lower.startsWith("the right") ||
            lower.startsWith("your destination") ||
            lower.startsWith("current location") ||
            lower.startsWith("unnamed") ||
            lower.startsWith("exit ") ||
            lower == "exit" ||
            lower == "ramp" ||
            lower == "roundabout"
        ) {
            return ""
        }
        val hasRealWord = Regex("""[A-Za-z]{3,}""").containsMatchIn(cleaned)
        if (!hasRealWord) return ""
        val distinctive = distinctiveRoadTokens(cleaned)
        if (distinctive.isEmpty()) return ""
        return cleaned
    }

    fun parseDistanceMeters(text: String?): Double? {
        if (text.isNullOrBlank()) return null
        val match = DISTANCE_PARSE_REGEX.find(text.replace('\u00A0', ' ')) ?: return null
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return when (match.groupValues[2].lowercase(Locale.US)) {
            "km" -> value * 1000.0
            "mi" -> value * 1609.344
            "yd" -> value * 0.9144
            "ft" -> value * 0.3048
            else -> value
        }
    }

    private fun extractStreetTokens(vararg instructions: String): List<String> =
        instructions.asSequence()
            .map(::normalizeRoadName)
            .map { cleaned ->
                cleaned
                    .replace(Regex("""^(?:head|turn|slight|sharp|keep|bear|continue|merge|take|stay|onto|on|toward|to|drive|west|east|north|south|left|right|ramp|exit|the|a|an)\b\s*"""), "")
                    .trim()
            }
            .flatMap { line ->
                val parts = mutableListOf<String>()
                val roadIdx = line.indexOf("jalan ")
                if (roadIdx >= 0) {
                    parts += line.substring(roadIdx).trim()
                } else if (line.length >= 4) {
                    parts += line
                }
                parts.asSequence()
            }
            .map { it.trim() }
            .filter { it.length >= 4 }
            .distinct()
            .toList()

    private fun normalizeRoadName(raw: String): String =
        raw.lowercase(Locale.US)
            .replace(Regex("""\bjl\.?\s+"""), "jalan ")
            .replace(Regex("""\bjln\.?\s+"""), "jalan ")
            .replace(Regex("""\bjend\.?\b"""), "jenderal")
            .replace(Regex("""\bmoh\.?\b"""), "mohammad")
            .replace(Regex("""\bblvd\.?\b"""), "boulevard")
            .replace(Regex("""\bst\.?\b"""), "street")
            .replace(Regex("""\brd\.?\b"""), "road")
            .replace(Regex("""\bave\.?\b"""), "avenue")
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun turnSide(maneuver: ManeuverType): Int = when (maneuver) {
        ManeuverType.TURN_LEFT,
        ManeuverType.SLIGHT_LEFT,
        ManeuverType.SHARP_LEFT,
        ManeuverType.RAMP_LEFT,
        ManeuverType.U_TURN_LEFT,
        -> -1

        ManeuverType.TURN_RIGHT,
        ManeuverType.SLIGHT_RIGHT,
        ManeuverType.SHARP_RIGHT,
        ManeuverType.RAMP_RIGHT,
        ManeuverType.U_TURN_RIGHT,
        -> 1

        else -> 0
    }

    internal fun parseNominatimJson(jsonText: String): Pair<LatLon, String>? =
        parseNominatimPlacesJson(jsonText).firstOrNull()?.let { it.latLon to it.name }

    internal fun parseNominatimPlacesJson(
        jsonText: String,
        origin: LatLon? = null,
    ): List<GeocodedPlace> {
        val array = runCatching { json.parseToJsonElement(jsonText).jsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val lat = obj["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lon = obj["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            if (!isValidCoordinate(lat, lon)) return@mapNotNull null
            val fullDisplay = obj["display_name"]?.jsonPrimitive?.content.orEmpty()
            val name = obj["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                ?: fullDisplay.substringBefore(',').trim().takeIf { it.isNotBlank() }
                ?: String.format(Locale.US, "%.4f, %.4f", lat, lon)
            val subtitle = fullDisplay.substringAfter(',', "").trim()
                .removePrefix("$name,").trim()
            val dist = origin?.let { haversineMeters(it.latitude, it.longitude, lat, lon) }
            GeocodedPlace(
                latLon = LatLon(lat, lon),
                name = name,
                subtitle = subtitle,
                distanceMeters = dist,
            )
        }
    }

    fun computeProgress(
        route: ActiveRoute,
        currentLat: Double,
        currentLon: Double,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): RouteProgress? {
        val pts = route.points
        if (pts.size < 2) return null

        val cumDist = route.cumulativeDistancesMeters
        var bestSegIdx = 0
        var bestT = 0.0
        var bestDist = Double.MAX_VALUE

        for (i in 0 until pts.lastIndex) {
            val a = pts[i]
            val b = pts[i + 1]
            val midLatRad = Math.toRadians((a.latitude + b.latitude) * 0.5)
            val cosLat = cos(midLatRad).coerceAtLeast(0.01)
            val ax = a.longitude * cosLat
            val ay = a.latitude
            val bx = b.longitude * cosLat
            val by = b.latitude
            val px = currentLon * cosLat
            val py = currentLat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq > 1e-16) {
                (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val projLat = a.latitude + t * (b.latitude - a.latitude)
            val projLon = a.longitude + t * (b.longitude - a.longitude)
            val d = haversineMeters(currentLat, currentLon, projLat, projLon)
            if (d < bestDist) {
                bestDist = d
                bestSegIdx = i
                bestT = t
            }
        }

        val segLength = cumDist[bestSegIdx + 1] - cumDist[bestSegIdx]
        val currentCumDist = cumDist[bestSegIdx] + bestT * segLength
        val remainingMeters = (cumDist.last() - currentCumDist).coerceAtLeast(0.0)
        val nearestIndex = if (bestT >= 0.5) bestSegIdx + 1 else bestSegIdx

        val isArrived = remainingMeters <= ARRIVAL_THRESHOLD_METERS && bestDist <= OFF_ROUTE_THRESHOLD_METERS
        if (isArrived) {
            return RouteProgress(
                immediateInstruction = "Arrived at ${route.destinationLabel.ifBlank { "destination" }}",
                immediateManeuver = ManeuverType.ARRIVE,
                distanceToTurnMeters = 0.0,
                distanceToTurnText = "Arrived",
                followingInstruction = "",
                followingManeuver = ManeuverType.NONE,
                remainingDistanceMeters = 0.0,
                remainingDistanceText = "0 m",
                remainingDurationSeconds = 0.0,
                etaText = "Arrived",
                distanceFromRouteMeters = bestDist,
                isOffRoute = false,
                isArrived = true,
                currentStreetName = "",
            )
        }

        val steps = route.steps
        val stepIndices = route.stepPointIndices
        var immediateStepPos = -1
        for (i in steps.indices) {
            if (i == 0 && steps.size > 1) continue // Skip depart origin
            if (stepIndices[i] > nearestIndex ||
                (stepIndices[i] == bestSegIdx && bestT < 0.05 && i > 0) ||
                (i == steps.lastIndex)
            ) {
                immediateStepPos = i
                break
            }
        }

        val immediateStep = if (immediateStepPos >= 0) steps[immediateStepPos] else steps.lastOrNull()
        val immediateDist = if (immediateStepPos >= 0) {
            (cumDist[stepIndices[immediateStepPos]] - currentCumDist).coerceAtLeast(0.0)
        } else {
            remainingMeters
        }
        val followingStep = if (immediateStepPos >= 0) steps.getOrNull(immediateStepPos + 1) else null
        val activeSegmentStep = if (immediateStepPos > 0) steps[immediateStepPos - 1] else steps.firstOrNull()
        val currentStreet = activeSegmentStep?.streetName?.substringBefore(" / ")?.trim().orEmpty()

        val remainingDurationSec = computeRemainingDurationSeconds(
            route = route,
            immediateStepPos = immediateStepPos,
            distanceToImmediateStepMeters = immediateDist,
            remainingMeters = remainingMeters,
        )

        return RouteProgress(
            immediateInstruction = immediateStep?.instruction.orEmpty(),
            immediateManeuver = immediateStep?.maneuver ?: ManeuverType.STRAIGHT,
            distanceToTurnMeters = immediateDist,
            distanceToTurnText = formatDistance(immediateDist),
            followingInstruction = followingStep?.instruction.orEmpty(),
            followingManeuver = followingStep?.maneuver ?: ManeuverType.NONE,
            remainingDistanceMeters = remainingMeters,
            remainingDistanceText = formatDistance(remainingMeters),
            remainingDurationSeconds = remainingDurationSec,
            etaText = formatEtaText(remainingDurationSec, nowEpochMs),
            distanceFromRouteMeters = bestDist,
            isOffRoute = bestDist > OFF_ROUTE_THRESHOLD_METERS,
            isArrived = false,
            currentStreetName = currentStreet,
        )
    }

    private fun computeRemainingDurationSeconds(
        route: ActiveRoute,
        immediateStepPos: Int,
        distanceToImmediateStepMeters: Double,
        remainingMeters: Double,
    ): Double {
        val steps = route.steps
        val stepDurationSum = steps.sumOf { it.durationSeconds }
        if (stepDurationSum > 0.5 && immediateStepPos >= 0) {
            var remainingSec = 0.0
            if (immediateStepPos > 0) {
                val prevStep = steps[immediateStepPos - 1]
                val fraction = if (prevStep.distanceMeters > 1.0) {
                    (distanceToImmediateStepMeters / prevStep.distanceMeters).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
                remainingSec += prevStep.durationSeconds * fraction
            }
            for (j in immediateStepPos until steps.size) {
                remainingSec += steps[j].durationSeconds
            }
            return remainingSec.coerceAtLeast(0.0)
        }
        if (route.totalDurationSeconds > 0.0 && route.totalDistanceMeters > 1.0) {
            return (route.totalDurationSeconds * (remainingMeters / route.totalDistanceMeters))
                .coerceAtLeast(0.0)
        }
        return 0.0
    }

    fun formatDurationShort(durationSeconds: Double): String {
        val totalMinutes = (durationSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return when {
            hours > 0 && mins > 0 -> "${hours}h ${mins}m"
            hours > 0 -> "${hours}h"
            else -> "$totalMinutes min"
        }
    }

    fun formatEtaText(
        remainingDurationSeconds: Double,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): String {
        if (remainingDurationSeconds <= 0.0) return ""
        val arrivalMs = nowEpochMs + (remainingDurationSeconds * 1000.0).toLong()
        val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(arrivalMs))
        val durMinutes = (remainingDurationSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val durCompact = if (durMinutes >= 60) {
            val h = durMinutes / 60
            val m = durMinutes % 60
            if (m > 0) "${h}h ${m}m" else "${h}h"
        } else {
            "${durMinutes}m"
        }
        return "$timeText · $durCompact"
    }

    fun formatDistance(meters: Double): String {
        val clamped = meters.coerceAtLeast(0.0)
        return when {
            clamped >= 100_000.0 -> String.format(Locale.US, "%.0f km", clamped / 1000.0)
            clamped >= 1_000.0 -> String.format(Locale.US, "%.1f km", clamped / 1000.0)
            clamped >= 100.0 -> "${((clamped / 10.0).roundToInt() * 10)} m"
            else -> "${clamped.roundToInt().coerceAtLeast(10)} m"
        }
    }

    fun decodePolyline(
        encoded: String,
        precisionFactor: Double = 1e-5,
    ): List<LatLon> {
        val path = ArrayList<LatLon>(encoded.length / 4)
        var index = 0
        var lat = 0
        var lng = 0
        while (index < encoded.length) {
            var result = 1
            var shift = 0
            var b: Int
            do {
                if (index >= encoded.length) return path
                b = encoded[index++].code - 63 - 1
                result += b shl shift
                shift += 5
            } while (b >= 0x1f)
            lat += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            result = 1
            shift = 0
            do {
                if (index >= encoded.length) return path
                b = encoded[index++].code - 63 - 1
                result += b shl shift
                shift += 5
            } while (b >= 0x1f)
            lng += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            path.add(LatLon(lat * precisionFactor, lng * precisionFactor))
        }
        return path
    }

    internal fun encodePolyline(points: List<LatLon>): String {
        val out = StringBuilder(points.size * 4)
        var lastLat = 0
        var lastLng = 0
        for (p in points) {
            val lat = (p.latitude * 1e5).roundToInt()
            val lng = (p.longitude * 1e5).roundToInt()
            encodePolylineValue(lat - lastLat, out)
            encodePolylineValue(lng - lastLng, out)
            lastLat = lat
            lastLng = lng
        }
        return out.toString()
    }

    private fun encodePolylineValue(value: Int, out: StringBuilder) {
        var v = if (value < 0) (value shl 1).inv() else (value shl 1)
        while (v >= 0x20) {
            out.append(((0x20 or (v and 0x1f)) + 63).toChar())
            v = v shr 5
        }
        out.append((v + 63).toChar())
    }

    private fun mapValhallaManeuver(type: Int, instruction: String): ManeuverType = when (type) {
        4, 5, 6 -> ManeuverType.ARRIVE
        7, 8 -> ManeuverType.STRAIGHT
        9 -> ManeuverType.SLIGHT_RIGHT
        10 -> ManeuverType.TURN_RIGHT
        11 -> ManeuverType.SHARP_RIGHT
        12 -> ManeuverType.U_TURN_LEFT
        13 -> ManeuverType.U_TURN_RIGHT
        14 -> ManeuverType.SHARP_LEFT
        15 -> ManeuverType.TURN_LEFT
        16 -> ManeuverType.SLIGHT_LEFT
        18, 20 -> ManeuverType.RAMP_RIGHT
        19, 21 -> ManeuverType.RAMP_LEFT
        22 -> ManeuverType.STRAIGHT
        23 -> ManeuverType.SLIGHT_RIGHT
        24 -> ManeuverType.SLIGHT_LEFT
        25 -> ManeuverType.MERGE
        26, 27 -> ManeuverType.ROUNDABOUT
        else -> NavigationNotificationParser.inferManeuver(instruction)
    }

    internal fun computeCumulativeDistances(points: List<LatLon>): DoubleArray {
        val out = DoubleArray(points.size)
        var acc = 0.0
        for (i in 1 until points.size) {
            acc += haversineMeters(
                points[i - 1].latitude,
                points[i - 1].longitude,
                points[i].latitude,
                points[i].longitude,
            )
            out[i] = acc
        }
        return out
    }

    internal fun mapStepsToPointIndices(points: List<LatLon>, steps: List<RouteStep>): IntArray {
        if (points.isEmpty() || steps.isEmpty()) return IntArray(steps.size)
        val indices = IntArray(steps.size)
        var minSearchIdx = 0
        for (s in steps.indices) {
            val target = steps[s].location
            var bestIdx = minSearchIdx
            var bestDist = Double.MAX_VALUE
            for (i in minSearchIdx until points.size) {
                val d = haversineMeters(target.latitude, target.longitude, points[i].latitude, points[i].longitude)
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = i
                } else if (d > bestDist + 250.0 && bestDist < 60.0) {
                    break
                }
            }
            indices[s] = bestIdx
            minSearchIdx = bestIdx
        }
        return indices
    }

    private fun mapOsrmManeuver(type: String, modifier: String): ManeuverType {
        val t = type.lowercase(Locale.US)
        val m = modifier.lowercase(Locale.US)
        return when {
            t == "arrive" -> ManeuverType.ARRIVE
            t == "roundabout" || t == "rotary" || t == "roundabout turn" || t == "exit roundabout" -> ManeuverType.ROUNDABOUT
            t == "merge" -> ManeuverType.MERGE
            t == "on ramp" || t == "off ramp" -> {
                if (m.contains("left")) ManeuverType.RAMP_LEFT else ManeuverType.RAMP_RIGHT
            }
            m == "uturn" -> if (m.contains("right")) ManeuverType.U_TURN_RIGHT else ManeuverType.U_TURN_LEFT
            m == "sharp left" -> ManeuverType.SHARP_LEFT
            m == "sharp right" -> ManeuverType.SHARP_RIGHT
            m == "slight left" -> ManeuverType.SLIGHT_LEFT
            m == "slight right" -> ManeuverType.SLIGHT_RIGHT
            m == "left" -> ManeuverType.TURN_LEFT
            m == "right" -> ManeuverType.TURN_RIGHT
            t == "fork" -> if (m.contains("left")) ManeuverType.SLIGHT_LEFT else ManeuverType.SLIGHT_RIGHT
            else -> ManeuverType.STRAIGHT
        }
    }

    private fun formatOsrmInstruction(
        type: String,
        modifier: String,
        streetName: String,
        destinationLabel: String,
    ): String {
        val t = type.lowercase(Locale.US)
        val m = modifier.lowercase(Locale.US)
        val roadSuffix = if (streetName.isNotBlank()) " onto $streetName" else ""
        return when (t) {
            "arrive" -> "Arrive at ${destinationLabel.ifBlank { "destination" }}"
            "depart" -> if (streetName.isNotBlank()) "Head toward $streetName" else "Head along route"
            "roundabout", "rotary", "roundabout turn" -> "Take roundabout$roadSuffix"
            "merge" -> "Merge ${m.ifBlank { "" }}$roadSuffix".replace("  ", " ").trim()
            "on ramp", "off ramp" -> "Take ramp ${m.ifBlank { "" }}$roadSuffix".replace("  ", " ").trim()
            "fork" -> "Keep ${m.ifBlank { "straight" }}$roadSuffix".trim()
            "continue", "new name" -> if (streetName.isNotBlank()) "Continue onto $streetName" else "Continue"
            else -> when (m) {
                "left" -> "Turn left$roadSuffix"
                "right" -> "Turn right$roadSuffix"
                "slight left" -> "Slight left$roadSuffix"
                "slight right" -> "Slight right$roadSuffix"
                "sharp left" -> "Sharp left$roadSuffix"
                "sharp right" -> "Sharp right$roadSuffix"
                "uturn" -> "Make a U-turn$roadSuffix"
                else -> if (streetName.isNotBlank()) "Continue onto $streetName" else "Continue straight"
            }
        }
    }

    private fun geocodeQuery(query: String, biasOrigin: LatLon?): Pair<LatLon, String>? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val viewboxParam = if (biasOrigin != null) {
            String.format(
                Locale.US,
                "&viewbox=%.4f,%.4f,%.4f,%.4f",
                biasOrigin.longitude - 0.8,
                biasOrigin.latitude + 0.8,
                biasOrigin.longitude + 0.8,
                biasOrigin.latitude - 0.8,
            )
        } else {
            ""
        }
        val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&q=$encoded$viewboxParam"
        val body = httpGet(url) ?: return null
        return parseNominatimJson(body)
    }

    private fun expandShortUrlWithHtml(shortUrl: String): Pair<String, String?> {
        var current = unwrapRedirectUrl(shortUrl)
        repeat(6) {
            if (!current.startsWith("http://", ignoreCase = true) &&
                !current.startsWith("https://", ignoreCase = true)
            ) {
                return current to null
            }
            val conn = runCatching {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 6_000
                    readTimeout = 6_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", BROWSER_USER_AGENT)
                    setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                }
            }.getOrNull() ?: return current to null

            try {
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (code in 300..399 && !location.isNullOrBlank()) {
                    val resolved = resolveLocationSafely(current, location)
                    current = unwrapRedirectUrl(resolved)
                } else if (code in 200..299) {
                    val body = runCatching {
                        readBoundedText(conn, MAX_HTML_BYTES)
                    }.getOrNull()
                    return current to body
                } else {
                    return current to null
                }
            } catch (_: Throwable) {
                return current to null
            } finally {
                conn.disconnect()
            }
        }
        return current to null
    }

    private fun resolveLocationSafely(baseUrl: String, location: String): String {
        val trimmed = location.trim()
        if (trimmed.contains("://")) return trimmed
        return runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

    internal fun unwrapRedirectUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.startsWith("intent://", ignoreCase = true)) {
            return unwrapIntentUri(trimmed)
        }
        if (trimmed.contains("consent.google.", ignoreCase = true)) {
            val continueParam = parseQueryParams(trimmed.substringAfter('?', ""))["continue"]
            if (!continueParam.isNullOrBlank() && continueParam.startsWith("http", ignoreCase = true)) {
                return continueParam
            }
        }
        return trimmed
    }

    private fun unwrapIntentUri(intentUri: String): String {
        val beforeFragment = intentUri.substringBefore("#Intent")
        val queryPart = beforeFragment.substringAfter('?', "")
        val params = parseQueryParams(queryPart)
        val linkParam = params["link"]
        if (!linkParam.isNullOrBlank() && linkParam.startsWith("http", ignoreCase = true)) {
            return linkParam
        }

        val fallbackMatch = Regex("""S\.browser_fallback_url=([^;]+)""", RegexOption.IGNORE_CASE)
            .find(intentUri)?.groupValues?.getOrNull(1)
        if (!fallbackMatch.isNullOrBlank()) {
            val decoded = runCatching { URLDecoder.decode(fallbackMatch, "UTF-8") }.getOrDefault(fallbackMatch)
            if (decoded.startsWith("http", ignoreCase = true)) {
                return decoded
            }
        }

        val scheme = Regex("""scheme=([a-zA-Z][a-zA-Z0-9+.-]*)""", RegexOption.IGNORE_CASE)
            .find(intentUri)?.groupValues?.getOrNull(1)
            ?.takeIf { it.equals("http", ignoreCase = true) || it.equals("https", ignoreCase = true) }
            ?: "https"
        val body = beforeFragment.removePrefix("intent://").removePrefix("INTENT://")
        return "$scheme://$body"
    }

    private fun httpGet(
        urlString: String,
        accept: String = "application/json",
        maxBytes: Int = 2 * 1024 * 1024,
    ): String? {
        val conn = runCatching {
            (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7_000
                readTimeout = 7_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", accept)
            }
        }.getOrNull() ?: return null

        return try {
            if (conn.responseCode in 200..299) {
                readBoundedText(conn, maxBytes)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(
        urlString: String,
        jsonBody: String,
        maxBytes: Int = 2 * 1024 * 1024,
    ): String? {
        repeat(2) { attempt ->
            val conn = runCatching {
                (URL(urlString).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6_000
                    readTimeout = 7_000
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("Accept", "application/json")
                }
            }.getOrNull() ?: return null

            var retryable = false
            try {
                conn.outputStream.use { os ->
                    os.write(jsonBody.toByteArray(Charsets.UTF_8))
                    os.flush()
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    return readBoundedText(conn, maxBytes)
                }
                runCatching { Log.w(TAG, "POST $urlString -> HTTP $code (attempt ${attempt + 1})") }
                retryable = (code == 429 || code == 503) && attempt == 0
            } catch (t: Throwable) {
                runCatching { Log.w(TAG, "POST $urlString failed: ${t.message}") }
            } finally {
                conn.disconnect()
            }
            if (retryable) {
                runCatching { Thread.sleep(500L) }
            } else {
                return null
            }
        }
        return null
    }

    private fun readBoundedText(conn: HttpURLConnection, maxBytes: Int): String {
        val input = conn.inputStream
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (total < maxBytes) {
            val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - total))
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toString("UTF-8")
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&')
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val k = pair.substring(0, idx).lowercase(Locale.US)
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }
                    .getOrDefault(pair.substring(idx + 1))
                k to v
            }
            .toMap()
    }

    private fun isValidCoordinate(lat: Double, lon: Double): Boolean =
        lat in -90.0..90.0 && lon in -180.0..180.0 && !lat.isNaN() && !lon.isNaN()

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2.0 * r * atan2(sqrt(a), sqrt(1.0 - a))
    }

    private const val OFF_ROUTE_THRESHOLD_METERS = 120.0
    private const val ARRIVAL_THRESHOLD_METERS = 35.0
    private const val MAX_CORRIDOR_ROADS = 24
    private const val USER_AGENT = "ToxonCompanion/1.0"
    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private val VIA_ROAD_REGEX = Regex(
        """\bvia\s+([^·•\n\r,();]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val INSTRUCTION_ROAD_REGEX = Regex(
        """\b(?:onto|stay on|continue on|head\s+[a-z]+\s+on|follow|toward|towards)\s+([^·•\n\r,();]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val STANDALONE_ROAD_REGEX = Regex(
        """^(?:jl\.?|jln\.?|jalan)\s+.{3,}$""",
        RegexOption.IGNORE_CASE,
    )
    private val BASIC_STREET_WORDS = setOf(
        "jalan", "street", "road", "avenue", "boulevard", "drive", "lane", "way", "highway",
    )
    private val GENERIC_ROAD_TOKENS = setOf(
        "jalan", "raya", "street", "road", "avenue", "boulevard", "drive", "lane", "way",
        "highway", "tol", "toll", "blok", "gang", "barat", "timur", "utara", "selatan",
        "west", "east", "north", "south", "jenderal", "jend", "muhammad", "mohammad",
        "husni", "haji", "prof", "dokter",
    )
    private val IGNORED_ROAD_FRAGMENTS = setOf(
        "left", "right", "straight", "destination", "traffic", "toll road", "tolls",
        "route", "current location", "your location",
    )
}
