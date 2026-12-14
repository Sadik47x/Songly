package com.songly.music.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.DownloadStatus
import com.songly.music.core.model.PlaybackUiState
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.ArtworkCover
import com.songly.music.core.ui.glass.artworkBlurBackdrop
import com.songly.music.lyrics.LyricsState
import com.songly.music.lyrics.LyricsSyncEngine
import kotlinx.coroutines.launch

/**
 * Full-screen vertical swipe discovery with live synced lyrics overlay.
 */
@Composable
fun FlowScreen(
    initialTracks: List<Track>,
    playbackState: PlaybackUiState,
    lyricsState: LyricsState,
    downloads: Map<String, DownloadEntry>,
    onPlayTrackInFlow: (List<Track>, Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleLike: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onExpandRadio: suspend (Track) -> List<Track>,
    onBack: () -> Unit
) {
    val feed = remember { mutableStateListOf<Track>() }
    val scope = rememberCoroutineScope()
    var showLiveLyrics by remember { mutableStateOf(true) }

    LaunchedEffect(initialTracks) {
        if (feed.isEmpty() && initialTracks.isNotEmpty()) {
            feed.addAll(initialTracks)
        }
    }

    if (feed.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Flow needs a starting track",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Play or search any song first, then swipe into Flow.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.65f)
                )
            }
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
        }
        return
    }

    val pagerState = rememberPagerState(pageCount = { feed.size })

    LaunchedEffect(pagerState.settledPage, feed.size) {
        val page = pagerState.settledPage
        if (page in feed.indices) {
            val active = feed[page]
            if (playbackState.currentTrack?.id != active.id) {
                onPlayTrackInFlow(feed.toList(), page)
            }
            if (page >= feed.size - 3) {
                scope.launch {
                    val more = onExpandRadio(active)
                    val existingIds = feed.map { it.id }.toSet()
                    val fresh = more.filter { it.id !in existingIds }
                    if (fresh.isNotEmpty()) feed.addAll(fresh)
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { index ->
            val track = feed[index]
            val isCurrent = playbackState.currentTrack?.id == track.id
            val isThisPlaying = isCurrent && playbackState.isPlaying
            val progress = if (isCurrent && playbackState.durationMs > 0L) {
                playbackState.positionMs.toFloat() / playbackState.durationMs.toFloat()
            } else {
                0f
            }

            FlowTrackPage(
                track = track,
                isCurrent = isCurrent,
                lyricsState = if (isCurrent && showLiveLyrics) lyricsState else LyricsState(),
                positionMs = if (isCurrent) playbackState.positionMs else 0L,
                downloadEntry = downloads[track.id],
                isPlaying = isThisPlaying,
                progress = progress,
                onTogglePlayPause = {
                    if (isCurrent) {
                        onTogglePlayPause()
                    } else {
                        onPlayTrackInFlow(feed.toList(), index)
                    }
                },
                onToggleLike = { onToggleLike(track) },
                onPlayNext = { onPlayNext(track) },
                onAddToPlaylist = { onAddToPlaylist(track) },
                onDownload = { onDownloadTrack(track) }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }
                Text(
                    text = "Songly Flow",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
            }
            IconButton(onClick = { showLiveLyrics = !showLiveLyrics }) {
                Icon(
                    imageVector = Icons.Rounded.Lyrics,
                    contentDescription = "Toggle Flow lyrics",
                    tint = if (showLiveLyrics) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.6f)
                )
            }
        }
    }
}

@Composable
private fun FlowTrackPage(
    track: Track,
    isCurrent: Boolean,
    lyricsState: LyricsState,
    positionMs: Long,
    downloadEntry: DownloadEntry?,
    isPlaying: Boolean,
    progress: Float,
    onTogglePlayPause: () -> Unit,
    onToggleLike: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDownload: () -> Unit
) {
    val frame = remember(lyricsState.document, positionMs, lyricsState.offsetMs) {
        if (isCurrent && lyricsState.document?.isSynced == true) {
            LyricsSyncEngine.computeFrame(lyricsState.document, positionMs, lyricsState.offsetMs)
        } else {
            null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTogglePlayPause
            )
    ) {
        if (!track.artworkUrl.isNullOrBlank()) {
            AsyncImage(
                model = track.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .artworkBlurBackdrop(56.dp)
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.58f),
                            Color.Black.copy(alpha = 0.32f),
                            Color.Black.copy(alpha = 0.92f)
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp)
        ) {
            Spacer(Modifier.height(54.dp))

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                val coverSize = minOf(maxWidth, maxHeight, 320.dp)
                Box(
                    modifier = Modifier.size(coverSize),
                    contentAlignment = Alignment.Center
                ) {
                    ArtworkCover(
                        artworkUrl = track.artworkUrl,
                        contentDescription = track.title,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 28.dp
                    )
                    if (!isPlaying) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(RoundedCornerShape(36.dp))
                                .background(Color.Black.copy(alpha = 0.35f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(48.dp)
                            )
                        }
                    }
                }
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                if (frame != null && (frame.activeLine != null || frame.nextLine != null)) {
                    AnimatedContent(
                        targetState = frame.activeLineIndex,
                        transitionSpec = {
                            (slideInVertically { it / 2 } + fadeIn()) togetherWith
                                (slideOutVertically { -it / 2 } + fadeOut())
                        },
                        label = "flow_lyric_transition"
                    ) { _ ->
                        Column(modifier = Modifier.padding(bottom = 14.dp)) {
                            frame.activeLine?.let { curr ->
                                Text(
                                    text = curr.text,
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                                    color = Color.White,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            frame.nextLine?.let { nxt ->
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = nxt.text,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White.copy(alpha = 0.48f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Text(
                    text = track.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee()
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(onClick = onToggleLike) {
                            Icon(
                                imageVector = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "Like",
                                tint = if (track.isLiked) MaterialTheme.colorScheme.primary else Color.White
                            )
                        }
                        IconButton(onClick = onAddToPlaylist) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                contentDescription = "Add to playlist",
                                tint = Color.White
                            )
                        }
                        IconButton(onClick = onPlayNext) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = "Play next",
                                tint = Color.White
                            )
                        }
                        IconButton(onClick = onDownload) {
                            when (downloadEntry?.status) {
                                DownloadStatus.COMPLETED -> Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Downloaded",
                                    tint = Color(0xFF10B981)
                                )
                                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> CircularProgressIndicator(
                                    progress = { (downloadEntry.progressPercent / 100f).coerceIn(0.1f, 1f) },
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                                else -> Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "Download offline",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                    Text(
                        text = track.formattedDuration,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.5.dp),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.25f)
                )
            }
        }
    }
}
