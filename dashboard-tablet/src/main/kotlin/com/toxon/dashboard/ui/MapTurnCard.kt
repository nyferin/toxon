package com.toxon.dashboard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.RampLeft
import androidx.compose.material.icons.rounded.RampRight
import androidx.compose.material.icons.rounded.RoundaboutRight
import androidx.compose.material.icons.rounded.Straight
import androidx.compose.material.icons.rounded.TurnLeft
import androidx.compose.material.icons.rounded.TurnRight
import androidx.compose.material.icons.rounded.TurnSharpLeft
import androidx.compose.material.icons.rounded.TurnSharpRight
import androidx.compose.material.icons.rounded.TurnSlightLeft
import androidx.compose.material.icons.rounded.TurnSlightRight
import androidx.compose.material.icons.rounded.UTurnLeft
import androidx.compose.material.icons.rounded.UTurnRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.toxon.dashboard.state.SpeedUnit
import com.toxon.protocol.ManeuverType
import com.toxon.protocol.TelemetryPacket
import java.util.Locale
import com.toxon.protocol.RerouteReason
import kotlin.math.roundToInt

/** Extra breathing room between a HUD block and the clear map area. */
private val HUD_CLEAR_MARGIN = 8.dp
private const val PUCK_BOTTOM_CLEAR_FRACTION = 1f / 3f
private const val MIN_CLEAR_HEIGHT_PX = 48f
private const val INSET_STEP_PX = 4

/**
 * Computes MapLibre camera padding (`topPx`, `bottomPx`) so the vehicle puck lands at
 * [bottomFraction] (default 1/3) up from the bottom HUD inside the clear map region between
 * the top and bottom HUD overlays.
 */
internal fun computeHudCameraPadding(
    cardHeightPx: Float,
    topEdgePx: Float,
    bottomEdgePx: Float,
    marginPx: Float,
    bottomFraction: Float = PUCK_BOTTOM_CLEAR_FRACTION,
): MapHudInsets {
    if (cardHeightPx <= 0f) return MapHudInsets()
    val topHud = (topEdgePx + marginPx).coerceAtLeast(0f)
    val bottomHud = (bottomEdgePx + marginPx).coerceAtLeast(0f)
    val clearHeight = cardHeightPx - topHud - bottomHud
    val minClearPx = minOf(MIN_CLEAR_HEIGHT_PX, cardHeightPx * 0.15f)

    val (padTop, padBottom) = if (clearHeight >= minClearPx) {
        val delta = (1f - 2f * bottomFraction) * clearHeight
        if (delta >= 0f) {
            (topHud + delta) to bottomHud
        } else {
            topHud to (bottomHud - delta)
        }
    } else {
        val delta = (1f - 2f * bottomFraction) * cardHeightPx
        if (delta >= 0f) delta to 0f else 0f to -delta
    }

    return MapHudInsets(
        topPx = (padTop / INSET_STEP_PX).roundToInt() * INSET_STEP_PX,
        bottomPx = (padBottom / INSET_STEP_PX).roundToInt() * INSET_STEP_PX,
    )
}

/**
 * Collects the card / top-HUD / bottom-HUD bounds (in root coordinates) and reports camera
 * padding so the vehicle puck sits 1/3 up from the bottom HUD inside the unobstructed map area.
 */
private class HudMeasure(private val onInsets: (MapHudInsets) -> Unit) {
    var marginPx: Float = 0f
    private var cardTop = 0f
    private var cardBottom = 0f
    private var topEdge = Float.NaN
    private var bottomEdge = Float.NaN
    private var last = MapHudInsets()

    fun onCard(c: LayoutCoordinates) {
        cardTop = c.positionInRoot().y
        cardBottom = cardTop + c.size.height
        publish()
    }

    fun onTop(c: LayoutCoordinates) {
        topEdge = c.positionInRoot().y + c.size.height
        publish()
    }

    fun onBottom(c: LayoutCoordinates) {
        bottomEdge = c.positionInRoot().y
        publish()
    }

    private fun publish() {
        if (topEdge.isNaN() || bottomEdge.isNaN() || cardBottom <= cardTop) return
        val next = computeHudCameraPadding(
            cardHeightPx = cardBottom - cardTop,
            topEdgePx = topEdge - cardTop,
            bottomEdgePx = cardBottom - bottomEdge,
            marginPx = marginPx,
        )
        if (next != last) {
            last = next
            onInsets(next)
        }
    }
}

/**
 * High-contrast turn-by-turn maneuver + digital speedometer HUD card that adapts to compact
 * phone viewports as well as wide tablet dashboards without clipping speed or telemetry.
 *
 * Accepts an optional [mapSlot] background composable reserved for Phase 5 MapLibre integration.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MapTurnCard(
    navigation: TelemetryPacket.NavigationState,
    speedUnit: SpeedUnit,
    modifier: Modifier = Modifier,
    isFollowingCamera: Boolean = true,
    onRecenterMap: (() -> Unit)? = null,
    rerouteReason: RerouteReason? = null,
    mapSlot: (@Composable (MapHudInsets) -> Unit)? = null,
) {
    var hudInsets by remember { mutableStateOf(MapHudInsets()) }
    val density = LocalDensity.current
    val hudMeasure = remember { HudMeasure { hudInsets = it } }
    hudMeasure.marginPx = with(density) { HUD_CLEAR_MARGIN.toPx() }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = DashboardPalette.CardSurface,
        border = BorderStroke(1.5.dp, DashboardPalette.CardBorder),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { hudMeasure.onCard(it) },
        ) {
            if (mapSlot != null) {
                mapSlot(hudInsets)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to DashboardPalette.Canvas.copy(alpha = 0.78f),
                                0.24f to Color.Transparent,
                                0.68f to Color.Transparent,
                                1.0f to DashboardPalette.Canvas.copy(alpha = 0.82f),
                            ),
                        ),
                )
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isLandscape = maxWidth > maxHeight * 1.15f
                val isUltraCompactHeight = maxHeight < 310.dp
                val isCompactHeight = maxHeight < 360.dp
                val isLandscapeCompact = isCompactHeight && isLandscape
                val isNarrowWidth = maxWidth < 370.dp
                val cardPadding = when {
                    isUltraCompactHeight -> 10.dp
                    isCompactHeight || isNarrowWidth -> 12.dp
                    else -> 22.dp
                }
                val innerWidth = (maxWidth - cardPadding * 2).coerceAtLeast(0.dp)
                val innerHeight = (maxHeight - cardPadding * 2).coerceAtLeast(0.dp)
                val stackFooterTelemetry = innerWidth < (if (isLandscapeCompact) 350.dp else 410.dp)

                val speedFontSize = when {
                    innerWidth < 300.dp -> 42.sp
                    isUltraCompactHeight -> if (innerWidth < 460.dp) 44.sp else 48.sp
                    isCompactHeight -> if (innerWidth < 480.dp) 48.sp else 54.sp
                    innerWidth < 430.dp -> 64.sp
                    else -> 84.sp
                }

                // Avoid intercepting touch drags over the open map area unless viewport is ultra-short.
                val columnModifier = if (mapSlot == null || innerHeight < 170.dp) {
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(cardPadding)
                        .heightIn(min = innerHeight)
                } else {
                    Modifier
                        .fillMaxSize()
                        .padding(cardPadding)
                }

                Column(
                    modifier = columnModifier,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    // Top: Maneuver Banner + Optional Map Re-center Pill
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { hudMeasure.onTop(it) },
                        verticalArrangement = Arrangement.spacedBy(if (isLandscapeCompact) 6.dp else 8.dp),
                    ) {
                        if (navigation.hasActiveRoute) {
                            ManeuverHeader(
                                navigation = navigation,
                                compact = isCompactHeight || isNarrowWidth,
                                landscapeCompact = isLandscapeCompact,
                                inlineNextStep = isLandscapeCompact && innerWidth >= 480.dp,
                            )
                        } else {
                            IdleNavigationHeader(
                                navigation = navigation,
                                compact = isCompactHeight || isNarrowWidth,
                                landscapeCompact = isLandscapeCompact,
                            )
                        }

                        if (rerouteReason != null) {
                            Surface(
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                                shape = RoundedCornerShape(999.dp),
                                color = DashboardPalette.CardElevated.copy(alpha = 0.94f),
                                border = BorderStroke(1.dp, DashboardPalette.PrimaryCyan.copy(alpha = 0.7f)),
                            ) {
                                Text(
                                    text = when (rerouteReason) {
                                        RerouteReason.OFF_ROUTE -> "Off route · Rerouting…"
                                        RerouteReason.WRONG_DIRECTION -> "Wrong way · Rerouting…"
                                    },
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = DashboardPalette.TextPrimary,
                                )
                            }
                        }

                        if (mapSlot != null && !isFollowingCamera && onRecenterMap != null) {
                            Surface(
                                onClick = onRecenterMap,
                                modifier = Modifier.align(Alignment.End),
                                shape = RoundedCornerShape(999.dp),
                                color = DashboardPalette.CardElevated.copy(alpha = 0.94f),
                                border = BorderStroke(1.dp, DashboardPalette.PrimaryCyan.copy(alpha = 0.7f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MyLocation,
                                        contentDescription = "Re-center map",
                                        tint = DashboardPalette.PrimaryCyan,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Re-center",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = DashboardPalette.TextPrimary,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(if (isCompactHeight) 6.dp else 16.dp))

                    // Bottom: Digital Speedometer + ETA/Route Pills + Compass/Coordinates
                    if (stackFooterTelemetry) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { hudMeasure.onBottom(it) },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                SpeedometerReadout(
                                    speedMps = navigation.speedMps,
                                    unit = speedUnit,
                                    speedFontSize = speedFontSize,
                                )

                                if (navigation.etaText.isNotBlank() || navigation.remainingDistanceText.isNotBlank()) {
                                    FlowRow(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(start = 10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (navigation.remainingDistanceText.isNotBlank()) {
                                            TelemetryPill(
                                                label = "REM",
                                                value = navigation.remainingDistanceText,
                                                accent = DashboardPalette.PrimaryCyan,
                                                compact = true,
                                            )
                                        }
                                        if (navigation.etaText.isNotBlank()) {
                                            TelemetryPill(
                                                label = "ETA",
                                                value = navigation.etaText,
                                                accent = DashboardPalette.NavGreen,
                                                compact = true,
                                            )
                                        }
                                    }
                                }
                            }

                            HeadingAndCoordsBadge(
                                navigation = navigation,
                                endAligned = false,
                                compact = isCompactHeight || isNarrowWidth,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { hudMeasure.onBottom(it) },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            SpeedometerReadout(
                                speedMps = navigation.speedMps,
                                unit = speedUnit,
                                speedFontSize = speedFontSize,
                            )

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 12.dp),
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 4.dp else 8.dp),
                            ) {
                                if (navigation.etaText.isNotBlank() || navigation.remainingDistanceText.isNotBlank()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (navigation.remainingDistanceText.isNotBlank()) {
                                            TelemetryPill(
                                                label = "REM",
                                                value = navigation.remainingDistanceText,
                                                accent = DashboardPalette.PrimaryCyan,
                                                compact = isCompactHeight,
                                            )
                                        }
                                        if (navigation.etaText.isNotBlank()) {
                                            TelemetryPill(
                                                label = "ETA",
                                                value = navigation.etaText,
                                                accent = DashboardPalette.NavGreen,
                                                compact = isCompactHeight,
                                            )
                                        }
                                    }
                                }

                                HeadingAndCoordsBadge(
                                    navigation = navigation,
                                    endAligned = true,
                                    compact = isCompactHeight,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ManeuverHeader(
    navigation: TelemetryPacket.NavigationState,
    compact: Boolean,
    landscapeCompact: Boolean = false,
    inlineNextStep: Boolean = false,
) {
    val hasNext = navigation.nextStepInstruction.isNotBlank()
    if (inlineNextStep && hasNext) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrimaryManeuverBanner(
                navigation = navigation,
                compact = compact,
                landscapeCompact = landscapeCompact,
                modifier = Modifier.weight(1f),
            )
            NextStepPill(
                navigation = navigation,
                compact = true,
                maxLines = 2,
                modifier = Modifier.widthIn(max = 220.dp),
            )
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(if (landscapeCompact) 4.dp else 6.dp),
        ) {
            PrimaryManeuverBanner(
                navigation = navigation,
                compact = compact,
                landscapeCompact = landscapeCompact,
                modifier = Modifier.fillMaxWidth(),
            )
            if (hasNext) {
                NextStepPill(
                    navigation = navigation,
                    compact = compact,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PrimaryManeuverBanner(
    navigation: TelemetryPacket.NavigationState,
    compact: Boolean,
    landscapeCompact: Boolean,
    modifier: Modifier = Modifier,
) {
    val boxSize = when {
        landscapeCompact -> 44.dp
        compact -> 56.dp
        else -> 84.dp
    }
    val iconSize = when {
        landscapeCompact -> 30.dp
        compact -> 38.dp
        else -> 56.dp
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(if (compact) 14.dp else 18.dp))
            .background(DashboardPalette.CardSurface.copy(alpha = 0.88f))
            .background(DashboardPalette.NavGreen.copy(alpha = 0.16f))
            .padding(
                horizontal = if (compact) 12.dp else 18.dp,
                vertical = if (landscapeCompact) 8.dp else if (compact) 12.dp else 18.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(boxSize)
                .clip(RoundedCornerShape(if (landscapeCompact) 12.dp else if (compact) 14.dp else 18.dp))
                .background(DashboardPalette.NavGreen),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = maneuverIcon(navigation.maneuver),
                contentDescription = navigation.maneuver.name,
                tint = Color(0xFF041A0D),
                modifier = Modifier.size(iconSize),
            )
        }

        Spacer(Modifier.width(if (landscapeCompact) 10.dp else if (compact) 12.dp else 18.dp))

        Column(modifier = Modifier.weight(1f)) {
            if (navigation.distanceToTurnText.isNotBlank()) {
                Text(
                    text = navigation.distanceToTurnText,
                    fontSize = if (landscapeCompact) 20.sp else if (compact) 24.sp else 36.sp,
                    lineHeight = if (landscapeCompact) 22.sp else if (compact) 28.sp else 40.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = DashboardPalette.NavGreen,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = navigation.primaryInstruction.ifBlank { "Follow route" },
                style = when {
                    landscapeCompact -> MaterialTheme.typography.titleMedium
                    compact -> MaterialTheme.typography.titleLarge
                    else -> MaterialTheme.typography.headlineSmall
                },
                fontWeight = FontWeight.Bold,
                color = DashboardPalette.TextPrimary,
                maxLines = if (landscapeCompact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = navigation.secondaryInstruction.ifBlank {
                navigation.destinationLabel.takeIf { it.isNotBlank() }?.let { "To $it" }.orEmpty()
            }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = when {
                        landscapeCompact -> MaterialTheme.typography.bodySmall
                        compact -> MaterialTheme.typography.bodyMedium
                        else -> MaterialTheme.typography.bodyLarge
                    },
                    color = DashboardPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun NextStepPill(
    navigation: TelemetryPacket.NavigationState,
    compact: Boolean,
    maxLines: Int,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = DashboardPalette.CardSurface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, DashboardPalette.NavGreen.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 10.dp else 14.dp,
                vertical = if (compact) 5.dp else 8.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Then",
                style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = DashboardPalette.NavGreen,
                maxLines = 1,
                softWrap = false,
            )
            Icon(
                imageVector = maneuverIcon(navigation.nextStepManeuver),
                contentDescription = navigation.nextStepManeuver.name,
                tint = DashboardPalette.TextPrimary,
                modifier = Modifier.size(if (compact) 16.dp else 22.dp),
            )
            Text(
                text = navigation.nextStepInstruction,
                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = DashboardPalette.TextPrimary,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun IdleNavigationHeader(
    navigation: TelemetryPacket.NavigationState,
    compact: Boolean,
    landscapeCompact: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 14.dp else 18.dp))
            .background(DashboardPalette.CardElevated)
            .padding(
                horizontal = if (compact) 12.dp else 18.dp,
                vertical = if (landscapeCompact) 10.dp else if (compact) 12.dp else 18.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(if (landscapeCompact) 42.dp else if (compact) 46.dp else 64.dp)
                .clip(RoundedCornerShape(if (compact) 12.dp else 14.dp))
                .background(DashboardPalette.PrimaryCyan.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Navigation,
                contentDescription = null,
                tint = DashboardPalette.PrimaryCyan,
                modifier = Modifier.size(if (landscapeCompact) 24.dp else if (compact) 28.dp else 36.dp),
            )
        }
        Spacer(Modifier.width(if (landscapeCompact) 10.dp else if (compact) 12.dp else 16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Free Ride Mode",
                style = if (landscapeCompact) MaterialTheme.typography.titleMedium else if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = DashboardPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (navigation.latitude != null) {
                    val accSuffix = navigation.accuracyMeters?.let { " (±${it.roundToInt()} m)" }.orEmpty()
                    val lockLabel = if ((navigation.accuracyMeters ?: Float.MAX_VALUE) <= 25f) {
                        "Precise GPS locked$accSuffix"
                    } else {
                        "GPS locked$accSuffix"
                    }
                    "$lockLabel — choose a destination in Toxon Companion for turn cues"
                } else {
                    "Search a destination in Toxon Companion for turn-by-turn cues"
                },
                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                color = DashboardPalette.TextSecondary,
                maxLines = if (landscapeCompact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SpeedometerReadout(
    speedMps: Float?,
    unit: SpeedUnit,
    speedFontSize: TextUnit,
) {
    val speedValue = speedMps?.let { mps ->
        when (unit) {
            SpeedUnit.KMH -> (mps * 3.6f).roundToInt()
            SpeedUnit.MPH -> (mps * 2.2369363f).roundToInt()
        }
    }
    val isCompact = speedFontSize <= 56.sp

    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = speedValue?.toString() ?: "--",
            fontSize = speedFontSize,
            lineHeight = speedFontSize,
            fontWeight = FontWeight.Black,
            color = DashboardPalette.TextPrimary,
            maxLines = 1,
            softWrap = false,
        )
        Spacer(Modifier.width(if (isCompact) 6.dp else 10.dp))
        Text(
            text = unit.label,
            style = if (isCompact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = DashboardPalette.PrimaryCyan,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(bottom = if (isCompact) 5.dp else 14.dp),
        )
    }
}

@Composable
private fun TelemetryPill(
    label: String,
    value: String,
    accent: Color,
    compact: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = DashboardPalette.CardElevated,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 9.dp else 12.dp,
                vertical = if (compact) 4.dp else 8.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = value,
                style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = DashboardPalette.TextPrimary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeadingAndCoordsBadge(
    navigation: TelemetryPacket.NavigationState,
    endAligned: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val facingDeg = navigation.compassBearingDeg ?: navigation.bearingDeg
    val headingText = facingDeg?.let { deg ->
        "${cardinalDirection(deg)} (${deg.roundToInt()}°)"
    } ?: "No Heading"
    val accuracyText = navigation.accuracyMeters?.let { "±${it.roundToInt()}m" }
    val coordsText = if (navigation.latitude != null && navigation.longitude != null) {
        String.format(Locale.US, "%.4f, %.4f", navigation.latitude, navigation.longitude)
    } else {
        null
    }
    val textStyle = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(
            space = 6.dp,
            alignment = if (endAligned) Alignment.End else Alignment.Start,
        ),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Explore,
                contentDescription = null,
                tint = DashboardPalette.TextSecondary,
                modifier = Modifier.size(if (compact) 16.dp else 18.dp),
            )
            Text(
                text = headingText,
                style = textStyle,
                fontWeight = FontWeight.SemiBold,
                color = DashboardPalette.TextSecondary,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (accuracyText != null) {
            Text(
                text = "· $accuracyText",
                style = textStyle,
                color = DashboardPalette.PrimaryCyan,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (coordsText != null) {
            Text(
                text = "· $coordsText",
                style = textStyle,
                color = DashboardPalette.TextSecondary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private fun maneuverIcon(maneuver: ManeuverType): ImageVector = when (maneuver) {
    ManeuverType.TURN_LEFT -> Icons.Rounded.TurnLeft
    ManeuverType.TURN_RIGHT -> Icons.Rounded.TurnRight
    ManeuverType.SLIGHT_LEFT -> Icons.Rounded.TurnSlightLeft
    ManeuverType.SLIGHT_RIGHT -> Icons.Rounded.TurnSlightRight
    ManeuverType.SHARP_LEFT -> Icons.Rounded.TurnSharpLeft
    ManeuverType.SHARP_RIGHT -> Icons.Rounded.TurnSharpRight
    ManeuverType.U_TURN_LEFT -> Icons.Rounded.UTurnLeft
    ManeuverType.U_TURN_RIGHT -> Icons.Rounded.UTurnRight
    ManeuverType.ROUNDABOUT -> Icons.Rounded.RoundaboutRight
    ManeuverType.MERGE -> Icons.Rounded.MergeType
    ManeuverType.RAMP_LEFT -> Icons.Rounded.RampLeft
    ManeuverType.RAMP_RIGHT -> Icons.Rounded.RampRight
    ManeuverType.ARRIVE -> Icons.Rounded.Flag
    ManeuverType.STRAIGHT, ManeuverType.NONE -> Icons.Rounded.Straight
}

private fun cardinalDirection(bearingDeg: Float): String {
    val normalized = ((bearingDeg % 360f) + 360f) % 360f
    val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val index = ((normalized + 22.5f) / 45f).toInt() % dirs.size
    return dirs[index]
}
