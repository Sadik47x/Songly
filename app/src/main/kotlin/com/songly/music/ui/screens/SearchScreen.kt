package com.songly.music.ui.screens

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songly.music.core.model.ArtistSearchMatch
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.ArtworkCover
import com.songly.music.core.ui.components.TrackListRow
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.ui.viewmodel.SearchFilter
import com.songly.music.ui.viewmodel.SearchUiState

private val QUICK_SEARCH_TOPICS = listOf(
    "Arijit Singh",
    "Kesariya",
    "Atif Aslam",
    "Pritam",
    "AP Dhillon",
    "English Top Hits",
    "Lo-Fi Chill"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    uiState: SearchUiState,
    currentTrackId: String?,
    downloads: Map<String, DownloadEntry>,
    liquidGlass: Boolean,
    bottomPadding: PaddingValues,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit = onQueryChange,
    onClearRecent: () -> Unit = {},
    onFilterSelect: (SearchFilter) -> Unit,
    onOpenArtist: (String, String) -> Unit = { _, _ -> },
    onPlayRadio: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onToggleLike: (Track) -> Unit = {},
    onAddToPlaylist: (Track) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onRemoveDownload: (String) -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var draftQuery by rememberSaveable { mutableStateOf(uiState.query) }
    var searchFocused by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.query) {
        if (uiState.query != draftQuery && (!searchFocused || uiState.query.isEmpty())) {
            draftQuery = uiState.query
        }
    }

    fun selectAndSubmit(text: String) {
        focusManager.clearFocus()
        draftQuery = text
        onSubmitSearch(text)
    }

    val voiceSearchLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotBlank()) {
                selectAndSubmit(spoken)
            }
        }
    }

    fun launchVoiceSearch() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak a song title, artist, or lyrics…")
        }
        runCatching { voiceSearchLauncher.launch(intent) }
            .onFailure {
                Toast.makeText(context, "Voice search isn't available on this device", Toast.LENGTH_SHORT).show()
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 12.dp)
    ) {
        Text(
            text = "Search",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 20.dp)
        )

        OutlinedTextField(
            value = draftQuery,
            onValueChange = { next ->
                draftQuery = next
                onQueryChange(next)
            },
            placeholder = { Text("Search songs, lyrics, artists...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::launchVoiceSearch) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Voice search",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (draftQuery.isNotEmpty()) {
                        IconButton(onClick = {
                            draftQuery = ""
                            onQueryChange("")
                        }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    selectAndSubmit(draftQuery)
                }
            ),
            shape = RoundedCornerShape(24.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                cursorColor = MaterialTheme.colorScheme.primary,
                focusedContainerColor = Color(0xFF15151D),
                unfocusedContainerColor = Color(0xFF121219),
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = Color.White.copy(alpha = 0.14f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .onFocusChanged { searchFocused = it.isFocused }
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(SearchFilter.entries) { filter ->
                FilterChip(
                    selected = uiState.filter == filter,
                    onClick = { onFilterSelect(filter) },
                    label = { Text(filter.label) }
                )
            }
        }

        val liveSuggestions = remember(uiState.suggestions, draftQuery) {
            val trimmed = draftQuery.trim()
            uiState.suggestions.filter { !it.equals(trimmed, ignoreCase = true) }
        }
        if (liveSuggestions.isNotEmpty() && draftQuery.trim().length >= 2) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(liveSuggestions, key = { it }) { suggestion ->
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF1A1A23),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
                        modifier = Modifier.clickable {
                            selectAndSubmit(suggestion)
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = suggestion,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Rounded.NorthWest,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
            }
        }

        uiState.didYouMeanQuery?.takeIf { it.isNotBlank() && !it.equals(draftQuery.trim(), true) }?.let { dym ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        selectAndSubmit(dym)
                    }
                    .padding(horizontal = 22.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Did you mean: ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = dym,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when {
                uiState.isSearching && uiState.results.isEmpty() && uiState.directSuggestionTracks.isEmpty() -> {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                uiState.query.isBlank() && draftQuery.isBlank() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (uiState.recentQueries.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recent Searches",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                TextButton(onClick = onClearRecent) {
                                    Text("Clear")
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                uiState.recentQueries.forEach { recent ->
                                    Surface(
                                        shape = CircleShape,
                                        color = Color(0xFF1A1A23),
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                                        modifier = Modifier.clickable {
                                            selectAndSubmit(recent)
                                        }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.History,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = recent,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Text(
                            text = "Tip: Search by song name, artist, rough spelling, or even a lyric line (e.g. \"hum tere bin ab reh nahi sakte\").",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Text(
                            text = "Quick Discover",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QUICK_SEARCH_TOPICS.forEach { topic ->
                                Surface(
                                    shape = CircleShape,
                                    color = Color(0xFF16161D),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                                    modifier = Modifier.clickable {
                                        selectAndSubmit(topic)
                                    }
                                ) {
                                    Text(
                                        text = topic,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                uiState.results.isEmpty() && uiState.directSuggestionTracks.isNotEmpty() -> {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            top = 8.dp,
                            bottom = bottomPadding.calculateBottomPadding() + 24.dp
                        )
                    ) {
                        item {
                            Text(
                                text = "TOP MATCH",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.0.sp
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                            )
                        }
                        items(uiState.directSuggestionTracks, key = { "instant_${it.id}" }) { track ->
                            TrackListRow(
                                track = track,
                                isCurrentTrack = track.id == currentTrackId,
                                onClick = {
                                    focusManager.clearFocus()
                                    onPlayRadio(track)
                                },
                                onPlayNext = { onPlayNext(track) },
                                onToggleLike = { onToggleLike(track) },
                                onViewArtist = {
                                    focusManager.clearFocus()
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
                uiState.results.isEmpty() -> {
                    Text(
                        text = uiState.error ?: "No tracks matched \"${uiState.query}\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(32.dp)
                    )
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            top = 8.dp,
                            bottom = bottomPadding.calculateBottomPadding() + 24.dp
                        )
                    ) {
                        if (uiState.artists.isNotEmpty()) {
                            item(key = "artists_strip_header") {
                                Text(
                                    text = "ARTISTS",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.0.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                                )
                            }
                            item(key = "artists_strip_row") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    items(uiState.artists, key = { it.browseId.ifBlank { it.name } }) { artist: ArtistSearchMatch ->
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier
                                                .width(88.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable {
                                                    focusManager.clearFocus()
                                                    onOpenArtist(artist.name, artist.browseId)
                                                }
                                                .padding(vertical = 4.dp)
                                        ) {
                                            ArtworkCover(
                                                artworkUrl = artist.artworkUrl,
                                                contentDescription = artist.name,
                                                modifier = Modifier
                                                    .size(72.dp)
                                                    .clip(CircleShape),
                                                cornerRadius = 36.dp
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                text = artist.name,
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                textAlign = TextAlign.Center
                                            )
                                            if (artist.subtitle.isNotBlank()) {
                                                Text(
                                                    text = artist.subtitle,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                        item(key = "best_match_header") {
                            Text(
                                text = "TOP RESULT",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.0.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                            )
                        }
                        itemsIndexed(uiState.results, key = { idx, it -> "${idx}_${it.id}" }) { index, track ->
                            if (index == 1) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "SONGS & MATCHES",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.0.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                                )
                            }
                            TrackListRow(
                                track = track,
                                isCurrentTrack = track.id == currentTrackId,
                                onClick = {
                                    focusManager.clearFocus()
                                    onPlayRadio(track)
                                },
                                onPlayNext = { onPlayNext(track) },
                                onToggleLike = { onToggleLike(track) },
                                onViewArtist = {
                                    focusManager.clearFocus()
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
    }
}
