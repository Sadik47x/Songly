package com.songly.music.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.songly.music.core.model.ArtistCollectionItem
import com.songly.music.core.model.ArtistProfile
import com.songly.music.core.model.ArtworkUrlUpgrader
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.ArtworkCover
import com.songly.music.core.ui.components.TrackListRow

data class ArtistUiState(
    val isLoading: Boolean = true,
    val artistQuery: String = "",
    val profile: ArtistProfile? = null,
    val selectedAlbum: ArtistCollectionItem? = null,
    val isAlbumLoading: Boolean = false,
    val albumTracks: List<Track> = emptyList(),
    val error: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistProfileScreen(
    uiState: ArtistUiState,
    currentTrackId: String?,
    downloads: Map<String, DownloadEntry>,
    bottomPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenAlbum: (ArtistCollectionItem) -> Unit,
    onDismissAlbum: () -> Unit,
    onOpenArtist: (String, String) -> Unit,
    onPlayQueue: (List<Track>, Int) -> Unit,
    onPlayRadio: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onToggleLike: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onRemoveDownload: (String) -> Unit
) {
    val profile = uiState.profile

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomPadding.calculateBottomPadding() + 32.dp)
        ) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(280.dp)
                ) {
                    val bannerUrl = profile?.artworkUrl ?: profile?.topSongs?.firstOrNull()?.artworkUrl
                    if (!bannerUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = ArtworkUrlUpgrader.upgrade(bannerUrl) ?: bannerUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .blur(20.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xFF161622))
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color(0x6609090F),
                                    0.55f to Color(0x990A0A12),
                                    1.0f to MaterialTheme.colorScheme.background
                                )
                            )
                    )

                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.42f))
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }

                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            border = BorderStroke(2.dp, Color.White.copy(alpha = 0.28f)),
                            modifier = Modifier.size(92.dp)
                        ) {
                            ArtworkCover(
                                artworkUrl = bannerUrl,
                                contentDescription = profile?.name ?: uiState.artistQuery,
                                modifier = Modifier.fillMaxSize(),
                                cornerRadius = 46.dp
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = profile?.name ?: uiState.artistQuery,
                                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!profile?.subtitle.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = profile!!.subtitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            if (uiState.isLoading) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
            } else if (profile == null || (profile.topSongs.isEmpty() && profile.albums.isEmpty())) {
                item {
                    Text(
                        text = uiState.error ?: "Couldn't load artist details",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp)
                    )
                }
            } else {
                if (profile.topSongs.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { onPlayQueue(profile.topSongs, 0) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Play Popular")
                            }
                            FilledTonalButton(
                                onClick = { onPlayQueue(profile.topSongs.shuffled(), 0) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Shuffle")
                            }
                        }
                    }

                    item {
                        Text(
                            text = "Popular Songs (${profile.topSongs.size})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                        )
                    }

                    itemsIndexed(profile.topSongs, key = { idx, t -> "ap_${idx}_${t.id}" }) { idx, track ->
                        TrackListRow(
                            track = track,
                            isCurrentTrack = track.id == currentTrackId,
                            onClick = { onPlayQueue(profile.topSongs, idx) },
                            onPlayNext = { onPlayNext(track) },
                            onToggleLike = { onToggleLike(track) },
                            onAddToPlaylist = { onAddToPlaylist(track) },
                            downloadEntry = downloads[track.id],
                            onDownloadClick = { onDownloadTrack(track) },
                            onRemoveDownloadClick = { onRemoveDownload(track.id) },
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                }

                if (profile.albums.isNotEmpty()) {
                    item {
                        Text(
                            text = "Albums, EPs & Singles",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(profile.albums, key = { it.browseId }) { album ->
                                Column(
                                    modifier = Modifier
                                        .width(142.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { onOpenAlbum(album) }
                                ) {
                                    ArtworkCover(
                                        artworkUrl = album.artworkUrl,
                                        contentDescription = album.title,
                                        modifier = Modifier.size(142.dp),
                                        cornerRadius = 16.dp
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = album.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (album.subtitle.isNotBlank()) {
                                        Text(
                                            text = album.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (profile.similarArtists.isNotEmpty()) {
                    item {
                        Text(
                            text = "Fans Also Like",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(profile.similarArtists, key = { it.browseId }) { similar ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .width(104.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { onOpenArtist(similar.title, similar.browseId) }
                                        .padding(4.dp)
                                ) {
                                    ArtworkCover(
                                        artworkUrl = similar.artworkUrl,
                                        contentDescription = similar.title,
                                        modifier = Modifier.size(88.dp),
                                        cornerRadius = 44.dp
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = similar.title,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val selAlbum = uiState.selectedAlbum
    if (selAlbum != null) {
        ModalBottomSheet(
            onDismissRequest = onDismissAlbum,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF14141D),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ArtworkCover(
                        artworkUrl = selAlbum.artworkUrl,
                        contentDescription = selAlbum.title,
                        modifier = Modifier.size(56.dp),
                        cornerRadius = 12.dp
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selAlbum.title,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (selAlbum.subtitle.isNotBlank()) {
                            Text(
                                text = selAlbum.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (uiState.albumTracks.isNotEmpty()) {
                        Button(onClick = {
                            onPlayQueue(uiState.albumTracks, 0)
                            onDismissAlbum()
                        }) {
                            Icon(Icons.Rounded.Album, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Play")
                        }
                    }
                }

                when {
                    uiState.isAlbumLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    uiState.albumTracks.isEmpty() -> {
                        Text(
                            text = "No playable tracks loaded for this release.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 20.dp)
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                        ) {
                            itemsIndexed(uiState.albumTracks, key = { idx, t -> "alb_${idx}_${t.id}" }) { idx, track ->
                                TrackListRow(
                                    track = track,
                                    isCurrentTrack = track.id == currentTrackId,
                                    onClick = {
                                        onPlayQueue(uiState.albumTracks, idx)
                                        onDismissAlbum()
                                    },
                                    onPlayNext = { onPlayNext(track) },
                                    onToggleLike = { onToggleLike(track) },
                                    onAddToPlaylist = { onAddToPlaylist(track) },
                                    downloadEntry = downloads[track.id],
                                    onDownloadClick = { onDownloadTrack(track) },
                                    onRemoveDownloadClick = { onRemoveDownload(track.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
