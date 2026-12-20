package com.songly.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songly.music.core.model.LyricLine
import com.songly.music.core.model.LyricsDocument
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.lyrics.LyricsState
import com.songly.music.lyrics.LyricsSyncEngine

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SyncedLyricsPanel(
    lyricsState: LyricsState,
    trackTitle: String,
    trackArtist: String,
    positionMs: Long,
    liquidGlass: Boolean,
    onSeekTo: (Long) -> Unit,
    onRefresh: () -> Unit,
    onTranslate: () -> Unit,
    onToggleRomanize: () -> Unit,
    onToggleLargeText: () -> Unit,
    onOpenSources: () -> Unit,
    onSelectSource: (LyricsDocument) -> Unit,
    onSearchManual: (String, String) -> Unit,
    onAdjustOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onShareLyricsLines: (List<String>) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val doc = lyricsState.document
    val frame = remember(doc, positionMs, lyricsState.offsetMs) {
        LyricsSyncEngine.computeFrame(doc, positionMs, lyricsState.offsetMs)
    }
    val listState = rememberLazyListState()
    var selectingForCard by remember(doc?.trackId) { mutableStateOf(false) }
    var selectedIndices by remember(doc?.trackId) { mutableStateOf<Set<Int>>(emptySet()) }
    var showSourcesSheet by remember { mutableStateOf(false) }
    var manualTitle by remember(trackTitle) { mutableStateOf(trackTitle) }
    var manualArtist by remember(trackArtist) { mutableStateOf(trackArtist) }

    LaunchedEffect(frame.activeLineIndex, doc?.trackId) {
        if (!selectingForCard && doc != null && doc.isSynced && frame.activeLineIndex >= 0 && !listState.isScrollInProgress) {
            listState.animateScrollToItem(
                index = (frame.activeLineIndex - 1).coerceAtLeast(0)
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
            .padding(14.dp)
    ) {
        // Top toolbar: tappable provider pill + offset + romanize + size + share + translate + refresh
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                shape = RoundedCornerShape(10.dp),
                onClick = {
                    onOpenSources()
                    showSourcesSheet = true
                },
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = doc?.providerName ?: "Sources",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Switch lyrics source",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(Modifier.width(4.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (doc?.isSynced == true) {
                    IconButton(onClick = { onAdjustOffset(-250L) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Remove, contentDescription = "Delay lyrics -250ms", tint = Color.White, modifier = Modifier.size(15.dp))
                    }
                    Text(
                        text = if (lyricsState.offsetMs == 0L) "Sync" else "${if (lyricsState.offsetMs > 0) "+" else ""}${lyricsState.offsetMs / 1000f}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onResetOffset)
                            .padding(horizontal = 3.dp, vertical = 2.dp)
                    )
                    IconButton(onClick = { onAdjustOffset(250L) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Add, contentDescription = "Advance lyrics +250ms", tint = Color.White, modifier = Modifier.size(15.dp))
                    }
                }

                if (doc != null && doc.lines.isNotEmpty()) {
                    Surface(
                        color = if (lyricsState.showRomanized) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                        } else {
                            Color.Transparent
                        },
                        shape = RoundedCornerShape(8.dp),
                        onClick = onToggleRomanize
                    ) {
                        Text(
                            text = "Aa",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (lyricsState.showRomanized) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)
                        )
                    }

                    IconButton(onClick = onToggleLargeText, modifier = Modifier.size(30.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.TextFields,
                            contentDescription = "Toggle lyric font size",
                            tint = if (lyricsState.largeText) MaterialTheme.colorScheme.primary else Color.White,
                            modifier = Modifier.size(17.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            if (selectingForCard) {
                                selectingForCard = false
                                selectedIndices = emptySet()
                            } else {
                                val start = frame.activeLineIndex.coerceAtLeast(0)
                                val picked = (start until minOf(doc.lines.size, start + 4))
                                    .map { doc.lines[it].text }
                                    .filter { it.isNotBlank() }
                                    .ifEmpty { doc.lines.take(4).map { it.text }.filter { it.isNotBlank() } }
                                if (picked.isNotEmpty()) onShareLyricsLines(picked)
                            }
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = if (selectingForCard) Icons.Rounded.Close else Icons.Rounded.Share,
                            contentDescription = if (selectingForCard) "Cancel selection" else "Share Lyric Card",
                            tint = Color.White,
                            modifier = Modifier.size(17.dp)
                        )
                    }

                    IconButton(
                        onClick = onTranslate,
                        enabled = !lyricsState.isTranslating,
                        modifier = Modifier.size(30.dp)
                    ) {
                        if (lyricsState.isTranslating) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp), color = Color.White)
                        } else {
                            Icon(Icons.Rounded.Translate, contentDescription = "Translate lyrics", tint = Color.White, modifier = Modifier.size(17.dp))
                        }
                    }
                }

                IconButton(
                    onClick = onRefresh,
                    enabled = !lyricsState.isLoading,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh lyrics", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                lyricsState.isLoading -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Searching Unison, BetterLyrics, YouLyPlus & YouTube…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.72f),
                            textAlign = TextAlign.Center
                        )
                    }
                }
                doc == null || doc.lines.isEmpty() -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lyrics,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.45f),
                            modifier = Modifier.size(40.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = lyricsState.error ?: "No lyrics found for this track",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.7f),
                            textAlign = TextAlign.Center
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = onRefresh) {
                                Text("Retry Auto")
                            }
                            TextButton(
                                onClick = {
                                    onOpenSources()
                                    showSourcesSheet = true
                                }
                            ) {
                                Text("Manual Search")
                            }
                        }
                    }
                }
                else -> {
                    val showIntroInterlude = doc.isSynced &&
                        doc.lines.firstOrNull()?.let { it.startMs >= 4_000L && frame.effectivePositionMs < it.startMs } == true

                    Column(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(vertical = 24.dp, horizontal = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            if (showIntroInterlude) {
                                item(key = "intro_interlude") {
                                    InstrumentalInterludeDots()
                                }
                            }
                            itemsIndexed(doc.lines, key = { idx, line -> "${idx}_${line.startMs}" }) { idx, line ->
                                val isActive = !selectingForCard && doc.isSynced && idx == frame.activeLineIndex
                                val isPast = !selectingForCard && doc.isSynced && frame.activeLineIndex > idx
                                val isPicked = selectingForCard && idx in selectedIndices

                                val nextLineStart = doc.lines.getOrNull(idx + 1)?.startMs
                                val gapAfterMs = if (nextLineStart != null) nextLineStart - line.startMs else 0L
                                val inBreakAfter = doc.isSynced &&
                                    nextLineStart != null &&
                                    gapAfterMs >= 4_000L &&
                                    frame.effectivePositionMs in (line.startMs + 2_200L) until nextLineStart

                                KaraokeLyricRow(
                                    line = line,
                                    isSynced = doc.isSynced,
                                    isActive = isActive,
                                    isPast = isPast,
                                    isSelectedForShare = isPicked,
                                    showRomanized = lyricsState.showRomanized,
                                    largeText = lyricsState.largeText,
                                    effectivePosMs = frame.effectivePositionMs,
                                    onClick = {
                                        if (selectingForCard) {
                                            selectedIndices = if (idx in selectedIndices) {
                                                selectedIndices - idx
                                            } else if (selectedIndices.size < 4 && line.text.isNotBlank()) {
                                                selectedIndices + idx
                                            } else {
                                                selectedIndices
                                            }
                                            if (selectedIndices.isEmpty()) selectingForCard = false
                                        } else if (doc.isSynced) {
                                            onSeekTo((line.startMs - lyricsState.offsetMs).coerceAtLeast(0L))
                                        }
                                    },
                                    onLongClick = {
                                        if (line.text.isNotBlank()) {
                                            selectingForCard = true
                                            selectedIndices = setOf(idx)
                                        }
                                    }
                                )
                                if (inBreakAfter) {
                                    Spacer(Modifier.height(10.dp))
                                    InstrumentalInterludeDots()
                                }
                            }
                        }

                        if (selectingForCard) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = {
                                        selectingForCard = false
                                        selectedIndices = emptySet()
                                    }
                                ) { Text("Cancel") }
                                Button(
                                    onClick = {
                                        val picked = selectedIndices.sorted()
                                            .mapNotNull { doc.lines.getOrNull(it)?.text?.takeIf { t -> t.isNotBlank() } }
                                        selectingForCard = false
                                        selectedIndices = emptySet()
                                        if (picked.isNotEmpty()) onShareLyricsLines(picked)
                                    },
                                    enabled = selectedIndices.isNotEmpty()
                                ) {
                                    Text("Create Card (${selectedIndices.size}/4)")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSourcesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSourcesSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF14141C),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Lyrics Sources & Search",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )

                if (lyricsState.alternatives.isNotEmpty()) {
                    Text(
                        text = "Detected Sources (${lyricsState.alternatives.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp)
                    ) {
                        items(
                            lyricsState.alternatives,
                            key = { "${it.providerName}_${it.isSynced}_${it.lines.size}" }
                        ) { alt ->
                            LyricsSourceChoiceRow(
                                candidate = alt,
                                isActive = doc?.providerName == alt.providerName && doc.lines.size == alt.lines.size,
                                onSelect = {
                                    onSelectSource(alt)
                                    showSourcesSheet = false
                                }
                            )
                        }
                    }
                }

                Text(
                    text = "Manual Song Search",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.72f)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = manualTitle,
                        onValueChange = { manualTitle = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.weight(1.1f)
                    )
                    OutlinedTextField(
                        value = manualArtist,
                        onValueChange = { manualArtist = it },
                        label = { Text("Artist") },
                        singleLine = true,
                        modifier = Modifier.weight(0.9f)
                    )
                    Button(
                        onClick = { onSearchManual(manualTitle, manualArtist) },
                        enabled = !lyricsState.isSearchingManual && manualTitle.isNotBlank()
                    ) {
                        if (lyricsState.isSearchingManual) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp), color = Color.White)
                        } else {
                            Icon(Icons.Rounded.Search, contentDescription = "Search lyrics")
                        }
                    }
                }

                if (lyricsState.manualSearchResults.isNotEmpty()) {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp)
                    ) {
                        items(
                            lyricsState.manualSearchResults,
                            key = { "m_${it.providerName}_${it.isSynced}_${it.lines.size}" }
                        ) { hit ->
                            LyricsSourceChoiceRow(
                                candidate = hit,
                                isActive = false,
                                onSelect = {
                                    onSelectSource(hit)
                                    showSourcesSheet = false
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
private fun LyricsSourceChoiceRow(
    candidate: LyricsDocument,
    isActive: Boolean,
    onSelect: () -> Unit
) {
    val hasWordSync = candidate.lines.any { it.words.isNotEmpty() }
    val tag = when {
        hasWordSync -> "Word Sync"
        candidate.isSynced -> "Synced"
        else -> "Plain"
    }
    Surface(
        onClick = onSelect,
        color = if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            1.dp,
            if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.1f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = candidate.providerName,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$tag • ${candidate.lines.size} lines",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.7f)
                )
            }
            if (isActive) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Active",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun InstrumentalInterludeDots() {
    val transition = rememberInfiniteTransition(label = "interlude_dots")
    val p0 by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "d0"
    )
    val p1 by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(650, delayMillis = 190), RepeatMode.Reverse),
        label = "d1"
    )
    val p2 by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(650, delayMillis = 380), RepeatMode.Reverse),
        label = "d2"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        listOf(p0, p1, p2).forEach { pulse ->
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .scale(0.8f + pulse * 0.32f)
                    .alpha(pulse)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KaraokeLyricRow(
    line: LyricLine,
    isSynced: Boolean,
    isActive: Boolean,
    isPast: Boolean,
    isSelectedForShare: Boolean,
    showRomanized: Boolean,
    largeText: Boolean,
    effectivePosMs: Long,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val alpha by animateFloatAsState(
        targetValue = when {
            isSelectedForShare -> 1.0f
            !isSynced -> 0.88f
            isActive -> 1.0f
            isPast -> 0.34f
            else -> 0.42f
        },
        animationSpec = tween(220),
        label = "lyric_alpha"
    )
    val baseColor by animateColorAsState(
        targetValue = when {
            isSelectedForShare -> MaterialTheme.colorScheme.primary
            isActive -> Color.White
            else -> Color.White.copy(alpha = alpha)
        },
        animationSpec = tween(220),
        label = "lyric_color"
    )

    val activeStyle = if (largeText) {
        MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.ExtraBold)
    } else {
        MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold)
    }
    val inactiveStyle = if (largeText) {
        MaterialTheme.typography.titleLarge.copy(fontSize = 23.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
    } else {
        MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (isSelectedForShare) {
                    Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                } else {
                    Modifier
                }
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        if (isActive && line.words.isNotEmpty()) {
            val annotated = buildAnnotatedString {
                line.words.forEachIndexed { idx, word ->
                    val prog = LyricsSyncEngine.wordProgress(line, idx, effectivePosMs)
                    val wordColor = lerp(
                        Color.White.copy(alpha = 0.42f),
                        Color.White,
                        prog
                    )
                    withStyle(
                        SpanStyle(
                            color = wordColor,
                            fontWeight = if (prog > 0.1f) FontWeight.ExtraBold else FontWeight.Bold
                        )
                    ) {
                        append(word.text)
                    }
                }
            }
            Text(
                text = annotated,
                style = activeStyle
            )
        } else {
            Text(
                text = line.text,
                style = if (isActive) activeStyle else inactiveStyle,
                color = baseColor
            )
        }

        if (showRomanized && !line.romanized.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = line.romanized!!,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = if (isActive) 0.85f else 0.56f)
            )
        }

        if (!line.translation.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = line.translation!!,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary.copy(alpha = if (isActive) 0.95f else 0.72f)
            )
        }
    }
}
