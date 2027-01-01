package com.songly.music.ui.screens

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.songly.music.ai.TasteProfileSummary
import com.songly.music.core.database.SonglySettings
import com.songly.music.core.database.entity.ExclusionEntity
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.TrackListRow
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.playback.AutoCutMixConfig
import com.songly.music.playback.CrossmixTelemetry
import com.songly.music.ui.viewmodel.SmartDjUiState

private val DJ_QUICK_PROMPTS = listOf(
    "Rainy 2AM Highway Drive",
    "Gym PR Beast Mode",
    "90s Bollywood Nostalgia",
    "Deep Focus Coding Lo-Fi",
    "Saturday Club Warmup",
    "Soft Sunset Acoustic"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmartDjScreen(
    djState: SmartDjUiState,
    tasteSummary: TasteProfileSummary,
    exclusions: List<ExclusionEntity>,
    settings: SonglySettings,
    autoCutConfig: AutoCutMixConfig,
    crossmixTelemetry: CrossmixTelemetry,
    currentTrackId: String?,
    downloads: Map<String, DownloadEntry>,
    onBack: () -> Unit,
    onOpenWrapped: () -> Unit,
    onPromptChange: (String) -> Unit,
    onGenerateMix: (String?) -> Unit,
    onPlayAutoCutMix: (List<Track>, Int, CrossmixMode) -> Unit,
    onPlayQueue: (List<Track>, Int) -> Unit,
    onPlayRadio: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onToggleLike: (Track) -> Unit = {},
    onOpenArtist: (String, String) -> Unit = { _, _ -> },
    onAddToPlaylist: (Track) -> Unit,
    onExcludeTrack: (Track) -> Unit,
    onUnexclude: (String) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onRemoveDownload: (String) -> Unit
) {
    val liquidGlass = settings.liquidGlassEnabled
    val aiActive = settings.aiApiKey.isNotBlank()
    var selectedCutSeconds by remember { mutableIntStateOf(45) }
    var selectedMixMode by remember(autoCutConfig.crossmixMode) {
        mutableStateOf(
            if (autoCutConfig.crossmixMode == CrossmixMode.OFF) {
                CrossmixMode.DJ_PRO_MIX
            } else {
                autoCutConfig.crossmixMode
            }
        )
    }
    val djMixStyles = remember {
        listOf(
            CrossmixMode.DJ_PRO_MIX to "Pro Club Mix",
            CrossmixMode.ECHO_DROP to "Echo-Out Drop",
            CrossmixMode.FILTER_SWEEP to "Filter Sweep",
            CrossmixMode.BASS_SWAP to "Bass Swap"
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.onSurface)
                    }
                    Column {
                        Text("Smart Mix", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
                        Text("Custom playlists • Crafted by Sadik", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = if (aiActive) "Custom Model" else "Adaptive",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Local Taste Profile + Wrapped Launch Banner
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "LISTENING STATS",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = tasteSummary.personaTitle,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    OutlinedButton(onClick = onOpenWrapped) {
                        Icon(Icons.Rounded.Celebration, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Replay")
                    }
                }
                Text(
                    text = tasteSummary.personaDescription,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        text = "${tasteSummary.totalMinutesListened} min",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "${tasteSummary.totalPlays} plays",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "${tasteSummary.loyaltyPercent}% completion",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (tasteSummary.topArtists.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        tasteSummary.topArtists.take(5).forEach { artist ->
                            Surface(
                                color = Color.White.copy(alpha = 0.08f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = "${artist.artist} (${artist.totalMinutes}m)",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Prompt Console
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Prompt, Vibe or Genre",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                OutlinedTextField(
                    value = djState.prompt,
                    onValueChange = onPromptChange,
                    placeholder = { Text("e.g. Rainy late-night cruise with warm bass…") },
                    maxLines = 3,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.16f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(DJ_QUICK_PROMPTS) { preset ->
                        FilterChip(
                            selected = djState.prompt.equals(preset, ignoreCase = true),
                            onClick = { onGenerateMix(preset) },
                            label = { Text(preset) }
                        )
                    }
                }
                Button(
                    onClick = { onGenerateMix(null) },
                    enabled = !djState.isGenerating,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (djState.isGenerating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Blending Mix…")
                    } else {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Build Mix")
                    }
                }
                djState.error?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // Generated Mix Output
        djState.generatedMix?.let { mix ->
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = mix.poweredByLabel.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = mix.title,
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = mix.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (mix.tracks.isNotEmpty()) {
                        Surface(
                            color = Color.White.copy(alpha = 0.06f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.GraphicEq,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = if (autoCutConfig.enabled) "Auto-Cut DJ Active" else "DJ Auto-Cut Highlight Mix",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                            color = if (autoCutConfig.enabled) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                Text(
                                    text = "Skips slow intros, cues the ${selectedCutSeconds}s hook, detects BPM on both decks, and beat-matches or Echo-Drops Deck A -> Deck B live.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(listOf(30 to "Club 30s", 45 to "DJ Mix 45s", 60 to "Extended 60s")) { (sec, label) ->
                                        FilterChip(
                                            selected = selectedCutSeconds == sec,
                                            onClick = { selectedCutSeconds = sec },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                                Text(
                                    text = "DJ Transition Engine",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(djMixStyles) { (mode, label) ->
                                        FilterChip(
                                            selected = selectedMixMode == mode,
                                            onClick = { selectedMixMode = mode },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                                if (autoCutConfig.enabled || crossmixTelemetry.isCrossfading || crossmixTelemetry.isStandbyArmed) {
                                    Surface(
                                        color = Color(0xFF10B981).copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = buildString {
                                                        append(crossmixTelemetry.activeDeckLabel)
                                                        if (crossmixTelemetry.activeBpm > 0) {
                                                            append(" • ${crossmixTelemetry.activeBpm} BPM")
                                                        }
                                                    },
                                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                    color = Color(0xFF34D399)
                                                )
                                                if (crossmixTelemetry.standbyBpm > 0) {
                                                    Text(
                                                        text = "Cue • ${crossmixTelemetry.standbyBpm} BPM",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = MaterialTheme.colorScheme.onSurface
                                                    )
                                                }
                                            }
                                            if (crossmixTelemetry.transitionNote.isNotBlank()) {
                                                Text(
                                                    text = crossmixTelemetry.transitionNote,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                                val selectedStyleLabel = djMixStyles.firstOrNull { it.first == selectedMixMode }?.second ?: "Pro Club Mix"
                                Button(
                                    onClick = { onPlayAutoCutMix(mix.tracks, selectedCutSeconds, selectedMixMode) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Play Real DJ Mix (${selectedCutSeconds}s • $selectedStyleLabel)")
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = { onPlayQueue(mix.tracks, 0) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Full Songs (${mix.tracks.size})")
                            }
                            OutlinedButton(
                                onClick = { onPlayRadio(mix.tracks.first()) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Infinite Radio")
                            }
                        }
                    }
                }
            }

            itemsIndexed(mix.tracks, key = { _, t -> "dj_${t.id}" }) { idx, track ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TrackListRow(
                        track = track,
                        isCurrentTrack = track.id == currentTrackId,
                        onClick = { onPlayQueue(mix.tracks, idx) },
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
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { onExcludeTrack(track) }) {
                        Icon(
                            imageVector = Icons.Rounded.VisibilityOff,
                            contentDescription = "Never recommend again",
                            tint = Color.White.copy(alpha = 0.55f)
                        )
                    }
                }
            }
        }

        // Exclusions manager
        if (exclusions.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(22.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Block,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Hidden Tracks (${exclusions.size})",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    exclusions.take(8).forEach { ex ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = ex.normalizedKey.replace("|", " — "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { onUnexclude(ex.normalizedKey) }) {
                                Text("Restore")
                            }
                        }
                    }
                }
            }
        }
    }
}
