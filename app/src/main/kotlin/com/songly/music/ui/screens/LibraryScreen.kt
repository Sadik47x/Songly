package com.songly.music.ui.screens

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.Playlist
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.TrackListRow
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.ui.viewmodel.LibraryTab
import com.songly.music.ui.viewmodel.LibraryUiState
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow

@Composable
fun LibraryScreen(
    uiState: LibraryUiState,
    currentTrackId: String?,
    downloads: Map<String, DownloadEntry>,
    liquidGlass: Boolean,
    bottomPadding: PaddingValues,
    onSelectTab: (LibraryTab) -> Unit,
    onRequestAudioPermission: () -> Unit,
    onScanLocal: () -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onRenamePlaylist: (String, String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    observePlaylistTracks: (String) -> StateFlow<List<Track>>,
    onPlayQueue: (List<Track>, Int) -> Unit,
    onPlayNext: (Track) -> Unit,
    onToggleLike: (Track) -> Unit = {},
    onOpenArtist: (String, String) -> Unit = { _, _ -> },
    onAddToPlaylist: (Track) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onRemoveDownload: (String) -> Unit,
    onClearAllOffline: () -> Unit,
    onImportSpotifyLink: (String, String?) -> Unit,
    onDismissImportMessage: () -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var showSpotifyImportDialog by remember { mutableStateOf(false) }
    var selectedPlaylistId by remember { mutableStateOf<String?>(null) }
    var renameTargetPlaylist by remember { mutableStateOf<Playlist?>(null) }
    val selectedPlaylist = remember(uiState.playlists, selectedPlaylistId) {
        selectedPlaylistId?.let { id -> uiState.playlists.firstOrNull { it.id == id } }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = selectedPlaylist?.name ?: "Library",
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Row {
                if (selectedPlaylist != null) {
                    TextButton(onClick = { renameTargetPlaylist = selectedPlaylist }) {
                        Text("Rename")
                    }
                    TextButton(onClick = { selectedPlaylistId = null }) {
                        Text("Back")
                    }
                } else {
                    IconButton(onClick = onScanLocal) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Rescan local audio")
                    }
                    IconButton(onClick = { showCreateDialog = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = "New playlist")
                    }
                }
            }
        }

        val activePlaylist = selectedPlaylist
        if (activePlaylist != null) {
            val playlistTracksFlow = remember(activePlaylist.id) { observePlaylistTracks(activePlaylist.id) }
            val playlistTracks by playlistTracksFlow.collectAsStateWithLifecycle()
            var settledEmpty by remember(activePlaylist.id) { mutableStateOf(false) }
            LaunchedEffect(activePlaylist.id, playlistTracks.isEmpty()) {
                settledEmpty = if (playlistTracks.isNotEmpty()) {
                    false
                } else {
                    kotlinx.coroutines.delay(140L)
                    true
                }
            }
            if (playlistTracks.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (settledEmpty) {
                        Text(
                            text = "No songs in ${activePlaylist.name} yet",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = bottomPadding.calculateBottomPadding() + 24.dp)
                ) {
                    itemsIndexed(playlistTracks, key = { _, t -> t.id }) { idx, track ->
                        TrackListRow(
                            track = track,
                            isCurrentTrack = track.id == currentTrackId,
                            onClick = { onPlayQueue(playlistTracks, idx) },
                            onPlayNext = { onPlayNext(track) },
                            onToggleLike = { onToggleLike(track) },
                            onViewArtist = {
                                val primary = track.artist.split(",", "&", "feat.", "ft.", ignoreCase = true).first().trim()
                                if (primary.isNotBlank()) onOpenArtist(primary, "")
                            },
                            downloadEntry = downloads[track.id],
                            onDownloadClick = { onDownloadTrack(track) },
                            onRemoveDownloadClick = { onRemoveDownload(track.id) },
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                }
            }
        } else {

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(LibraryTab.entries) { tab ->
                FilterChip(
                    selected = uiState.selectedTab == tab,
                    onClick = { onSelectTab(tab) },
                    label = {
                        val suffix = if (tab == LibraryTab.OFFLINE && uiState.offlineTracks.isNotEmpty()) {
                            " (${uiState.offlineTracks.size})"
                        } else {
                            ""
                        }
                        Text("${tab.label}$suffix")
                    }
                )
            }
        }

        if (uiState.selectedTab == LibraryTab.LOCAL && !uiState.hasStoragePermission) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .songlyGlass(enabled = liquidGlass)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                Text("Access On-Device Audio", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "Grant audio permission to scan FLAC, MP3, M4A, and Hi-Res tracks stored on your phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = onRequestAudioPermission) {
                    Text("Grant Audio Access")
                }
            }
        }

        if (uiState.selectedTab == LibraryTab.OFFLINE && uiState.offlineTracks.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "%d offline tracks • %.1f MB",
                        uiState.offlineTracks.size,
                        uiState.downloadedMb
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                TextButton(onClick = onClearAllOffline) {
                    Text("Clear All")
                }
            }
        }

        val tracksForTab = when (uiState.selectedTab) {
            LibraryTab.LOCAL -> uiState.localTracks
            LibraryTab.OFFLINE -> uiState.offlineTracks
            LibraryTab.LIKED -> uiState.likedTracks
            LibraryTab.RECENT -> uiState.recentTracks
            LibraryTab.PLAYLISTS -> emptyList()
        }

        if (uiState.selectedTab == LibraryTab.PLAYLISTS) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
                    .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(20.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { showCreateDialog = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Text(" New Playlist")
                    }
                    OutlinedButton(
                        onClick = { showSpotifyImportDialog = true },
                        enabled = !uiState.importProgress.isImporting,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Link, contentDescription = null)
                        Text(" Import Spotify")
                    }
                }
                if (uiState.importProgress.isImporting) {
                    val targetFraction = if (uiState.importProgress.totalCount > 0) {
                        (uiState.importProgress.completedCount.toFloat() / uiState.importProgress.totalCount)
                            .coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    val animatedFraction by animateFloatAsState(
                        targetValue = targetFraction,
                        label = "spotifyImportProgress"
                    )
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = uiState.importProgress.statusText.ifBlank { "Importing playlist…" },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1
                            )
                        }
                        if (uiState.importProgress.totalCount > 0) {
                            LinearProgressIndicator(
                                progress = { animatedFraction },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                } else if (uiState.importMessage != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = uiState.importMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onDismissImportMessage) { Text("OK") }
                        }
                    }
                }
            }

            if (uiState.playlists.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Create a playlist or paste any public Spotify playlist link above.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp)
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = 8.dp,
                        bottom = bottomPadding.calculateBottomPadding() + 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(uiState.playlists, key = { it.id }) { pl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(20.dp))
                                .clickable { selectedPlaylistId = pl.id }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.LibraryMusic, contentDescription = null)
                                Text(
                                    text = pl.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { renameTargetPlaylist = pl }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Rename playlist")
                                }
                                IconButton(onClick = { onDeletePlaylist(pl.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete playlist")
                                }
                            }
                        }
                    }
                }
            }
        } else if (tracksForTab.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = when {
                        uiState.isScanning -> "Scanning audio files…"
                        uiState.selectedTab == LibraryTab.OFFLINE -> "Download any track from Search, Home or Player to listen offline."
                        else -> "Nothing here yet"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp)
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = bottomPadding.calculateBottomPadding() + 24.dp)
            ) {
                itemsIndexed(tracksForTab, key = { _, t -> t.id }) { idx, track ->
                    TrackListRow(
                        track = track,
                        isCurrentTrack = track.id == currentTrackId,
                        onClick = { onPlayQueue(tracksForTab, idx) },
                        onPlayNext = { onPlayNext(track) },
                        onToggleLike = { onToggleLike(track) },
                        onViewArtist = {
                            val primary = track.artist.split(",", "&", "feat.", "ft.", ignoreCase = true).first().trim()
                            if (primary.isNotBlank()) onOpenArtist(primary, "")
                        },
                        onAddToPlaylist = { onAddToPlaylist(track) },
                        downloadEntry = downloads[track.id],
                        onDownloadClick = { onDownloadTrack(track) },
                        onRemoveDownloadClick = { onRemoveDownload(track.id) },
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
            }
        }
        }
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("New Playlist") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Playlist name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onCreatePlaylist(name)
                        showCreateDialog = false
                    }
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showSpotifyImportDialog) {
        var link by remember { mutableStateOf("") }
        var customName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSpotifyImportDialog = false },
            title = { Text("Import Spotify Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Paste any public Spotify playlist or album link — Songly loads all tracks and resolves playable audio automatically.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = link,
                        onValueChange = { link = it },
                        placeholder = { Text("https://open.spotify.com/playlist/...") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        placeholder = { Text("Playlist name (optional)") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onImportSpotifyLink(link, customName.trim().ifBlank { null })
                        showSpotifyImportDialog = false
                    }
                ) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { showSpotifyImportDialog = false }) { Text("Cancel") }
            }
        )
    }

    renameTargetPlaylist?.let { target ->
        var newName by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTargetPlaylist = null },
            title = { Text("Rename Playlist") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("Playlist name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenamePlaylist(target.id, newName)
                        renameTargetPlaylist = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTargetPlaylist = null }) { Text("Cancel") }
            }
        )
    }
}
