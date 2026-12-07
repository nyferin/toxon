package com.toxon.dashboard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toxon.protocol.TelemetryPacket
import java.util.Locale
import kotlinx.coroutines.delay

enum class MediaCollapsedStyle {
    HorizontalBar,
    VerticalRail,
}

/**
 * Driving-friendly now-playing card that scales to compact viewports and supports collapsing into
 * a slim dock (horizontal bar in portrait, vertical rail in landscape) to free HUD space.
 */
@Composable
fun MediaCard(
    media: TelemetryPacket.MediaState,
    expanded: Boolean,
    collapsedStyle: MediaCollapsedStyle,
    onToggleExpanded: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var displayedPositionMs by remember(media.updatedAtEpochMs, media.positionMs) {
        mutableLongStateOf(media.positionMs)
    }

    LaunchedEffect(media.isPlaying, media.positionMs, media.updatedAtEpochMs, media.durationMs) {
        if (!media.isPlaying || media.durationMs <= 0L) {
            displayedPositionMs = media.positionMs
            return@LaunchedEffect
        }
        while (true) {
            val elapsed = (System.currentTimeMillis() - media.updatedAtEpochMs).coerceAtLeast(0L)
            val estimated = (media.positionMs + (elapsed * media.playbackSpeed).toLong())
                .coerceIn(0L, media.durationMs)
            displayedPositionMs = estimated
            delay(1_000L)
        }
    }

    val progress = if (media.durationMs > 0L) {
        (displayedPositionMs.toFloat() / media.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = DashboardPalette.CardSurface,
        border = BorderStroke(1.5.dp, DashboardPalette.CardBorder),
    ) {
        if (!expanded) {
            when (collapsedStyle) {
                MediaCollapsedStyle.HorizontalBar -> CollapsedHorizontalMediaBar(
                    media = media,
                    progress = progress,
                    onToggleExpanded = onToggleExpanded,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                )
                MediaCollapsedStyle.VerticalRail -> CollapsedVerticalMediaRail(
                    media = media,
                    progress = progress,
                    onToggleExpanded = onToggleExpanded,
                    onPrevious = onPrevious,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                )
            }
        } else {
            ExpandedMediaContent(
                media = media,
                displayedPositionMs = displayedPositionMs,
                progress = progress,
                collapseDirectionIcon = if (collapsedStyle == MediaCollapsedStyle.VerticalRail) {
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight
                } else {
                    Icons.Rounded.KeyboardArrowDown
                },
                onToggleExpanded = onToggleExpanded,
                onPrevious = onPrevious,
                onTogglePlayPause = onTogglePlayPause,
                onNext = onNext,
            )
        }
    }
}

@Composable
private fun ExpandedMediaContent(
    media: TelemetryPacket.MediaState,
    displayedPositionMs: Long,
    progress: Float,
    collapseDirectionIcon: androidx.compose.ui.graphics.vector.ImageVector,
    onToggleExpanded: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isCompactHeight = maxHeight < 290.dp
        val isCompactWidth = maxWidth < 310.dp
        val cardPadding = if (isCompactHeight || isCompactWidth) 14.dp else 20.dp
        val innerHeight = (maxHeight - cardPadding * 2).coerceAtLeast(0.dp)

        val playSize = when {
            isCompactHeight -> 60.dp
            isCompactWidth -> 70.dp
            else -> 84.dp
        }
        val skipSize = when {
            isCompactHeight -> 48.dp
            isCompactWidth -> 56.dp
            else -> 68.dp
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(cardPadding)
                .heightIn(min = innerHeight),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // App source badge + Collapse toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = DashboardPalette.PrimaryCyan,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = media.appName?.takeIf { it.isNotBlank() } ?: "MEDIA",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = DashboardPalette.PrimaryCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                FilledTonalIconButton(
                    onClick = onToggleExpanded,
                    modifier = Modifier.size(if (isCompactHeight) 36.dp else 42.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = DashboardPalette.CardElevated,
                        contentColor = DashboardPalette.TextSecondary,
                    ),
                ) {
                    Icon(
                        imageVector = collapseDirectionIcon,
                        contentDescription = "Collapse media player",
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            // Track Metadata
            Column(verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 2.dp else 4.dp)) {
                Text(
                    text = if (media.hasActiveSession && media.title.isNotBlank()) {
                        media.title
                    } else {
                        "Nothing Playing"
                    },
                    style = if (isCompactHeight) {
                        MaterialTheme.typography.titleLarge
                    } else {
                        MaterialTheme.typography.headlineSmall
                    },
                    fontWeight = FontWeight.Bold,
                    color = DashboardPalette.TextPrimary,
                    maxLines = if (isCompactHeight) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (media.hasActiveSession) {
                        listOf(media.artist, media.album)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .ifBlank { "Ready for playback" }
                    } else {
                        "Start music or podcasts on your phone"
                    },
                    style = if (isCompactHeight) {
                        MaterialTheme.typography.bodyMedium
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                    color = DashboardPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Progress Bar
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (isCompactHeight) 6.dp else 8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = DashboardPalette.PrimaryCyan,
                    trackColor = DashboardPalette.CardElevated,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = formatDuration(displayedPositionMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = DashboardPalette.TextSecondary,
                    )
                    Text(
                        text = formatDuration(media.durationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = DashboardPalette.TextSecondary,
                    )
                }
            }

            // Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(
                    onClick = onPrevious,
                    modifier = Modifier.size(skipSize),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = DashboardPalette.CardElevated,
                        contentColor = DashboardPalette.TextPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous track",
                        modifier = Modifier.size(if (isCompactHeight) 28.dp else 36.dp),
                    )
                }

                FilledIconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(playSize),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = DashboardPalette.PrimaryCyan,
                        contentColor = DashboardPalette.Canvas,
                    ),
                ) {
                    Icon(
                        imageVector = if (media.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (media.isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(if (isCompactHeight) 34.dp else 44.dp),
                    )
                }

                FilledTonalIconButton(
                    onClick = onNext,
                    modifier = Modifier.size(skipSize),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = DashboardPalette.CardElevated,
                        contentColor = DashboardPalette.TextPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next track",
                        modifier = Modifier.size(if (isCompactHeight) 28.dp else 36.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsedHorizontalMediaBar(
    media: TelemetryPacket.MediaState,
    progress: Float,
    onToggleExpanded: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpanded),
    ) {
        val showNext = maxWidth >= 310.dp

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(DashboardPalette.PrimaryCyan.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = DashboardPalette.PrimaryCyan,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (media.hasActiveSession && media.title.isNotBlank()) {
                            media.title
                        } else {
                            "Nothing Playing"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = DashboardPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (media.hasActiveSession) {
                            listOfNotNull(
                                media.artist.takeIf { it.isNotBlank() },
                                media.appName?.takeIf { it.isNotBlank() },
                            ).joinToString(" · ").ifBlank { "Ready for playback" }
                        } else {
                            "Tap to expand media player"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = DashboardPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                FilledIconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(46.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = DashboardPalette.PrimaryCyan,
                        contentColor = DashboardPalette.Canvas,
                    ),
                ) {
                    Icon(
                        imageVector = if (media.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (media.isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(26.dp),
                    )
                }

                if (showNext) {
                    FilledTonalIconButton(
                        onClick = onNext,
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = DashboardPalette.CardElevated,
                            contentColor = DashboardPalette.TextPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Next track",
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                FilledTonalIconButton(
                    onClick = onToggleExpanded,
                    modifier = Modifier.size(42.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = DashboardPalette.CardElevated,
                        contentColor = DashboardPalette.TextSecondary,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = "Expand media player",
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            if (media.hasActiveSession && media.durationMs > 0L) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = DashboardPalette.PrimaryCyan,
                    trackColor = DashboardPalette.CardElevated,
                )
            }
        }
    }
}

@Composable
private fun CollapsedVerticalMediaRail(
    media: TelemetryPacket.MediaState,
    progress: Float,
    onToggleExpanded: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .clickable(onClick = onToggleExpanded),
    ) {
        val showPrevious = maxHeight >= 330.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            FilledTonalIconButton(
                onClick = onToggleExpanded,
                modifier = Modifier.size(42.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = DashboardPalette.CardElevated,
                    contentColor = DashboardPalette.TextSecondary,
                ),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = "Expand media player",
                    modifier = Modifier.size(24.dp),
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = DashboardPalette.PrimaryCyan,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = if (media.hasActiveSession && media.title.isNotBlank()) {
                        media.title
                    } else {
                        "Media"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = DashboardPalette.TextSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showPrevious) {
                    FilledTonalIconButton(
                        onClick = onPrevious,
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = DashboardPalette.CardElevated,
                            contentColor = DashboardPalette.TextPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous track",
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                FilledIconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(54.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = DashboardPalette.PrimaryCyan,
                        contentColor = DashboardPalette.Canvas,
                    ),
                ) {
                    Icon(
                        imageVector = if (media.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (media.isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(30.dp),
                    )
                }

                FilledTonalIconButton(
                    onClick = onNext,
                    modifier = Modifier.size(42.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = DashboardPalette.CardElevated,
                        contentColor = DashboardPalette.TextPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next track",
                        modifier = Modifier.size(24.dp),
                    )
                }

                if (media.hasActiveSession && media.durationMs > 0L) {
                    Spacer(Modifier.height(2.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = DashboardPalette.PrimaryCyan,
                        trackColor = DashboardPalette.CardElevated,
                    )
                }
            }
        }
    }
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSeconds = ms / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
