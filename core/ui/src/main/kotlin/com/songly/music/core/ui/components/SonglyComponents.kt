package com.songly.music.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.songly.music.core.model.ArtworkUrlUpgrader
import com.songly.music.core.model.AudioBadge
import com.songly.music.core.model.AudioSourceType
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.DownloadStatus
import com.songly.music.core.model.Track
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.core.ui.theme.SonglyPaletteDefaults

@Composable
fun ArtworkCover(
    artworkUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        SonglyPaletteDefaults.AccentRose.copy(alpha = 0.25f),
                        SonglyPaletteDefaults.AccentViolet.copy(alpha = 0.25f)
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.size(26.dp)
        )
        if (!artworkUrl.isNullOrBlank()) {
            AsyncImage(
                model = ArtworkUrlUpgrader.upgrade(artworkUrl) ?: artworkUrl,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}

@Composable
fun TrackListRow(
    track: Track,
    isCurrentTrack: Boolean,
    onClick: () -> Unit,
    onPlayNext: () -> Unit,
    onToggleLike: (() -> Unit)? = null,
    onViewArtist: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    downloadEntry: DownloadEntry? = null,
    onDownloadClick: (() -> Unit)? = null,
    onRemoveDownloadClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val titleColor by animateColorAsState(
        targetValue = if (isCurrentTrack) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        label = "track_title_color"
    )
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val swipeOffsetX = remember { Animatable(0f) }
    val maxDragPx = with(density) { 96.dp.toPx() }
    val triggerPx = with(density) { 54.dp.toPx() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
    ) {
        if (swipeOffsetX.value > 8f) {
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .background(Color(0xFF10B981).copy(alpha = 0.22f))
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = "Play Next",
                    tint = Color(0xFF34D399)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Play Next",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color(0xFF34D399)
                )
            }
        } else if (swipeOffsetX.value < -8f && onToggleLike != null) {
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .background(Color(0xFFF43F5E).copy(alpha = 0.22f))
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    text = if (track.isLiked) "Unlike" else "Like",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color(0xFFFB7185)
                )
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = "Like",
                    tint = Color(0xFFFB7185)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(swipeOffsetX.value.roundToInt(), 0) }
                .clip(RoundedCornerShape(16.dp))
                .background(
                    if (isCurrentTrack) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                    } else if (swipeOffsetX.value != 0f) {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    } else {
                        Color.Transparent
                    }
                )
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        val minX = if (onToggleLike != null) -maxDragPx else 0f
                        val next = (swipeOffsetX.value + delta).coerceIn(minX, maxDragPx)
                        scope.launch { swipeOffsetX.snapTo(next) }
                    },
                    onDragStopped = {
                        val settled = swipeOffsetX.value
                        if (settled >= triggerPx) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onPlayNext()
                        } else if (settled <= -triggerPx && onToggleLike != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleLike()
                        }
                        scope.launch {
                            swipeOffsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(contentAlignment = Alignment.Center) {
                ArtworkCover(
                    artworkUrl = track.artworkUrl,
                    contentDescription = track.title,
                    modifier = Modifier.size(52.dp),
                    cornerRadius = 12.dp
                )
                if (isCurrentTrack) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.48f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Now Playing",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SourceBadge(sourceType = track.sourceType)
                    if (downloadEntry?.status == DownloadStatus.COMPLETED) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Downloaded",
                            tint = Color(0xFF10B981),
                            modifier = Modifier.size(14.dp)
                        )
                    } else if (downloadEntry?.status == DownloadStatus.DOWNLOADING ||
                        downloadEntry?.status == DownloadStatus.QUEUED
                    ) {
                        CircularProgressIndicator(
                            progress = { (downloadEntry.progressPercent / 100f).coerceIn(0.05f, 1f) },
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(13.dp),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = if (track.durationMs > 0L) {
                            "${track.artist} • ${track.formattedDuration}"
                        } else {
                            track.artist
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }

            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Track options",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Play Next") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onPlayNext()
                        }
                    )
                    if (onToggleLike != null) {
                        DropdownMenuItem(
                            text = { Text(if (track.isLiked) "Remove from Liked" else "Like Song") },
                            leadingIcon = { Icon(Icons.Rounded.Favorite, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onToggleLike()
                            }
                        )
                    }
                    if (onViewArtist != null && track.artist.isNotBlank() && !track.artist.equals("Unknown Artist", true)) {
                        DropdownMenuItem(
                            text = { Text("View Artist") },
                            leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onViewArtist()
                            }
                        )
                    }
                    if (onAddToPlaylist != null) {
                        DropdownMenuItem(
                            text = { Text("Add to Playlist") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onAddToPlaylist()
                            }
                        )
                    }
                    if (track.sourceType != AudioSourceType.LOCAL) {
                        if (downloadEntry?.status == DownloadStatus.COMPLETED && onRemoveDownloadClick != null) {
                            DropdownMenuItem(
                                text = { Text("Remove Download") },
                                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onRemoveDownloadClick()
                                }
                            )
                        } else if (onDownloadClick != null) {
                            DropdownMenuItem(
                                text = { Text("Download Offline") },
                                leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onDownloadClick()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SourceBadge(sourceType: AudioSourceType) {
    val (label, color) = when (sourceType) {
        AudioSourceType.LOCAL -> sourceType.planetBadge to Color(0xFF10B981)
        AudioSourceType.YOUTUBE_MUSIC -> sourceType.planetBadge to Color(0xFFF59E0B)
        AudioSourceType.JIOSAAVN -> sourceType.planetBadge to SonglyPaletteDefaults.AccentRose
        AudioSourceType.MONOCHROME -> sourceType.planetBadge to Color(0xFF22D3EE)
        AudioSourceType.NAVIDROME -> sourceType.planetBadge to Color(0xFF3B82F6)
        AudioSourceType.PLUGIN -> sourceType.planetBadge to SonglyPaletteDefaults.AccentViolet
    }
    Surface(
        color = color.copy(alpha = 0.18f),
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

@Composable
fun QualityBadgePill(badge: AudioBadge, modifier: Modifier = Modifier) {
    val accent = if (badge.isOffline) Color(0xFF10B981) else MaterialTheme.colorScheme.primary
    Surface(
        color = accent.copy(alpha = 0.2f),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    ) {
        Text(
            text = "${badge.sourceName} • ${badge.qualityLabel}",
            color = accent,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun MiniPlayerBar(
    track: Track,
    audioBadge: AudioBadge?,
    isPlaying: Boolean,
    progress: Float,
    liquidGlass: Boolean,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    isPartyControlLocked: Boolean = false,
    partyHostName: String = ""
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .songlyGlass(
                enabled = liquidGlass,
                shape = RoundedCornerShape(22.dp),
                tintAlpha = 0.78f
            )
            .clickable(onClick = onExpand)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ArtworkCover(
                artworkUrl = track.artworkUrl,
                contentDescription = track.title,
                modifier = Modifier.size(44.dp),
                cornerRadius = 11.dp
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee()
                )
                val subtitle = when {
                    isPartyControlLocked -> "🔒 On ${partyHostName.ifBlank { "Host" }}'s Party • Host Only"
                    audioBadge != null -> "${track.artist} • ${audioBadge.qualityLabel}"
                    else -> track.artist
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isPartyControlLocked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isPartyControlLocked) {
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.12f)
                ) {
                    Box(
                        modifier = Modifier.size(38.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "Locked in Party Sync",
                            tint = Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable(onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = Color.White
                    )
                }
                IconButton(onClick = onSkipNext, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next track",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss mini player",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, bottom = 5.dp)
                .height(3.dp)
                .clip(CircleShape),
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color.White.copy(alpha = 0.12f)
        )
    }
}

/**
 * Matching SONGLY brand emblem featuring the iridescent obsidian squircle and
 * 5-bar kinetic S-wave sound crest.
 */
@Composable
fun SonglyLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 40.dp
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val corner = w * 0.28f

        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF0E0B1A), Color(0xFF1D102E), Color(0xFF2B0B21)),
                start = Offset.Zero,
                end = Offset(w, h)
            ),
            cornerRadius = CornerRadius(corner, corner)
        )
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFFFF4B72), Color(0xFFA855F7), Color(0xFF22D3EE)),
                start = Offset.Zero,
                end = Offset(w, h)
            ),
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(width = w * 0.042f)
        )

        val barsTop = listOf(0.38f, 0.24f, 0.19f, 0.39f, 0.47f)
        val barsBottom = listOf(0.57f, 0.65f, 0.81f, 0.76f, 0.67f)
        val xCenters = listOf(0.26f, 0.38f, 0.50f, 0.62f, 0.74f)
        val barWidth = w * 0.088f
        val barRadius = barWidth / 2f

        for (i in 0..4) {
            val topY = h * barsTop[i]
            val bottomY = h * barsBottom[i]
            val leftX = w * xCenters[i] - barWidth / 2f
            val brush = if (i == 2) {
                Brush.verticalGradient(
                    colors = listOf(Color.White, Color(0xFFFFD6E3), Color(0xFFC4B5FD)),
                    startY = topY,
                    endY = bottomY
                )
            } else {
                Brush.linearGradient(
                    colors = listOf(Color(0xFFFF5C80), Color(0xFFC084FC), Color(0xFF22D3EE)),
                    start = Offset(w * 0.2f, h * 0.25f),
                    end = Offset(w * 0.8f, h * 0.75f)
                )
            }
            drawRoundRect(
                brush = brush,
                topLeft = Offset(leftX, topY),
                size = Size(barWidth, (bottomY - topY).coerceAtLeast(barWidth)),
                cornerRadius = CornerRadius(barRadius, barRadius)
            )
        }
    }
}
