package com.toxon.companion.service

import com.toxon.companion.state.ParsedNavNotification
import com.toxon.protocol.ManeuverType
import java.util.Locale

/**
 * Pure Kotlin parser extracting turn-by-turn navigation cues, Android 16 ProgressStyle
 * remaining distance, and next-step hints from ongoing notifications posted by navigation apps.
 */
object NavigationNotificationParser {

    val NAVIGATION_PACKAGES: Set<String> = setOf(
        "com.google.android.apps.maps",
        "com.waze",
        "net.osmand",
        "net.osmand.plus",
        "com.here.app.maps",
        "com.sygic.aura",
    )

    private val DISTANCE_REGEX = Regex(
        pattern = """\b(\d+(?:[.,]\d+)?\s?(?:km|m|mi|ft|yd))\b""",
        option = RegexOption.IGNORE_CASE,
    )

    private val ETA_REGEX = Regex(
        pattern = """\b((?:Arrive\s+)?\d{1,2}:\d{2}(?:\s?[AP]M)?(?:\s?ETA)?)\b""",
        option = RegexOption.IGNORE_CASE,
    )

    private val DURATION_REGEX = Regex(
        pattern = """\b(\d+\s?(?:hr|h|min))\b""",
        option = RegexOption.IGNORE_CASE,
    )

    private val THEN_STEP_REGEX = Regex(
        pattern = """(?:^|[·•\n|]\s*|,\s*)then\s+(.+?)(?:$|[·•\n|])""",
        option = RegexOption.IGNORE_CASE,
    )

    private val DEST_HINT_REGEX = Regex(
        pattern = """^(?:arriving at|destination:?|to)\s+(.+)$""",
        option = RegexOption.IGNORE_CASE,
    )

    fun isNavigationPackage(packageName: String): Boolean = packageName in NAVIGATION_PACKAGES

    fun parse(
        packageName: String,
        appName: String,
        title: String?,
        text: String?,
        subText: String?,
        bigText: String?,
        timestampMs: Long,
        progress: Int = -1,
        progressMax: Int = -1,
        template: String? = null,
        shortCriticalText: String? = null,
    ): ParsedNavNotification? {
        if (!isNavigationPackage(packageName)) return null

        val cleanTitle = title?.trim().orEmpty()
        val cleanText = text?.trim().orEmpty()
        val cleanSubText = subText?.trim().orEmpty()
        val cleanBigText = bigText?.trim().orEmpty()
        val cleanShortCritical = shortCriticalText?.trim().orEmpty()

        val allSegments = listOf(cleanTitle, cleanText, cleanSubText, cleanBigText, cleanShortCritical)
            .filter { it.isNotBlank() }

        if (allSegments.isEmpty()) return null

        val combinedText = allSegments.joinToString(" · ")
        if (combinedText.contains("Exit navigation", ignoreCase = true) && cleanTitle.isBlank()) {
            return null
        }

        val titleParts = splitDelimiters(cleanTitle)
        val textParts = splitDelimiters(cleanText)
        val subParts = splitDelimiters(cleanSubText)

        var distanceToTurn = ""
        var primaryInstruction = ""
        var secondaryInstruction = ""

        if (titleParts.size >= 2 && DISTANCE_REGEX.containsMatchIn(titleParts[0])) {
            distanceToTurn = DISTANCE_REGEX.find(titleParts[0])?.value ?: titleParts[0]
            primaryInstruction = titleParts.drop(1).joinToString(" · ")
            secondaryInstruction = cleanText
        } else if (DISTANCE_REGEX.matches(cleanTitle)) {
            distanceToTurn = cleanTitle
            primaryInstruction = cleanText.ifBlank { cleanBigText }
        } else {
            val firstDist = DISTANCE_REGEX.find(cleanTitle)?.value
                ?: DISTANCE_REGEX.find(cleanText)?.value
                ?: cleanShortCritical.takeIf { DISTANCE_REGEX.matches(it) }
            distanceToTurn = firstDist.orEmpty()
            primaryInstruction = cleanTitle.ifBlank { cleanText }
            secondaryInstruction = if (cleanTitle.isNotBlank()) cleanText else ""
        }

        // Extract "Then ..." next-step hint if present in body/bigText
        val thenMatch = THEN_STEP_REGEX.find(cleanBigText)
            ?: THEN_STEP_REGEX.find(cleanText)
        val nextStepInstruction = thenMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val nextStepManeuver = if (nextStepInstruction.isNotBlank()) {
            inferManeuver(nextStepInstruction)
        } else {
            ManeuverType.NONE
        }

        // Parse ETA & remaining distance from subText / secondary segments
        val metadataPool = (subParts + textParts + listOf(cleanShortCritical)).filter { it.isNotBlank() }
        val rawEta = metadataPool.firstNotNullOfOrNull { segment ->
            ETA_REGEX.find(segment)?.value
        } ?: metadataPool.firstOrNull { DURATION_REGEX.containsMatchIn(it) }.orEmpty()
        val etaText = rawEta.replace(Regex("""^Arrive\s+""", RegexOption.IGNORE_CASE), "").trim()

        val remainingFromText = metadataPool
            .mapNotNull { DISTANCE_REGEX.find(it)?.value }
            .firstOrNull { !it.equals(distanceToTurn, ignoreCase = true) }
            .orEmpty()

        // Android 16 ProgressStyle stores remaining distance in (progressMax - progress) meters
        val remainingFromProgress = computeRemainingDistanceFromProgress(
            progress = progress,
            progressMax = progressMax,
            template = template,
        )
        val remainingDistance = remainingFromText.ifBlank { remainingFromProgress }

        val destinationHint = (subParts + textParts)
            .firstNotNullOfOrNull { segment ->
                DEST_HINT_REGEX.find(segment)?.groupValues?.getOrNull(1)?.trim()
            }
            .orEmpty()

        val primaryManeuver = inferManeuver(primaryInstruction).let { m ->
            if (m != ManeuverType.STRAIGHT) {
                m
            } else {
                val secondaryWithoutThen = THEN_STEP_REGEX.replace(secondaryInstruction, "").trim()
                inferManeuver("$primaryInstruction $secondaryWithoutThen")
            }
        }

        if (primaryInstruction.isBlank() && distanceToTurn.isBlank()) return null

        return ParsedNavNotification(
            maneuver = primaryManeuver,
            primaryInstruction = primaryInstruction.ifBlank { "Continue" },
            secondaryInstruction = secondaryInstruction,
            nextStepInstruction = nextStepInstruction,
            nextStepManeuver = nextStepManeuver,
            distanceToTurnText = distanceToTurn,
            etaText = etaText,
            remainingDistanceText = remainingDistance,
            destinationHint = destinationHint,
            sourceApp = appName.ifBlank { packageName },
            updatedAtEpochMs = timestampMs,
        )
    }

    internal fun computeRemainingDistanceFromProgress(
        progress: Int,
        progressMax: Int,
        template: String?,
    ): String {
        if (progressMax <= 0) return ""
        val isProgressStyle = template?.contains("ProgressStyle", ignoreCase = true) == true
        // Navigation routes report total route meters in progressMax (typically > 50 m)
        if (!isProgressStyle && progressMax <= 100) return ""
        val safeProgress = progress.coerceAtLeast(0).coerceAtMost(progressMax)
        val remainingMeters = (progressMax - safeProgress).coerceAtLeast(0)
        return when {
            remainingMeters >= 100_000 -> String.format(Locale.US, "%.0f km", remainingMeters / 1000.0)
            remainingMeters >= 1_000 -> String.format(Locale.US, "%.1f km", remainingMeters / 1000.0)
            else -> "$remainingMeters m"
        }
    }

    internal fun inferManeuver(text: String): ManeuverType {
        val lower = text.lowercase(Locale.US)
        return when {
            lower.contains("u-turn") || lower.contains("u turn") || lower.contains("make a u") -> {
                if (lower.contains("right")) ManeuverType.U_TURN_RIGHT else ManeuverType.U_TURN_LEFT
            }
            lower.contains("roundabout") || lower.contains("rotary") -> ManeuverType.ROUNDABOUT
            lower.contains("arrive") || lower.contains("destination") -> ManeuverType.ARRIVE
            lower.contains("sharp left") -> ManeuverType.SHARP_LEFT
            lower.contains("sharp right") -> ManeuverType.SHARP_RIGHT
            lower.contains("slight left") || lower.contains("keep left") || lower.contains("bear left") -> ManeuverType.SLIGHT_LEFT
            lower.contains("slight right") || lower.contains("keep right") || lower.contains("bear right") -> ManeuverType.SLIGHT_RIGHT
            (lower.contains("ramp") || lower.contains("exit")) && lower.contains("left") -> ManeuverType.RAMP_LEFT
            (lower.contains("ramp") || lower.contains("exit")) && lower.contains("right") -> ManeuverType.RAMP_RIGHT
            lower.contains("merge") -> ManeuverType.MERGE
            lower.contains("left") -> ManeuverType.TURN_LEFT
            lower.contains("right") -> ManeuverType.TURN_RIGHT
            lower.contains("straight") || lower.contains("continue") || lower.contains("head ") -> ManeuverType.STRAIGHT
            else -> ManeuverType.STRAIGHT
        }
    }

    private fun splitDelimiters(input: String): List<String> =
        input.split("·", "•", " - ", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
