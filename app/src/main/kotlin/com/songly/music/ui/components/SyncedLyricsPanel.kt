package com.songly.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.songly.music.core.model.LyricLine
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.lyrics.LyricsState
import com.songly.music.lyrics.LyricsSyncEngine

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SyncedLyricsPanel(
    lyricsState: LyricsState,
    positionMs: Long,
    liquidGlass: Boolean,
    onSeekTo: (Long) -> Unit,
    onRefresh: () -> Unit,
    onTranslate: () -> Unit,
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
        // Top toolbar: provider pill + offset + translate + refresh
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Text(
                    text = doc?.providerName ?: "Lyrics",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }

            Spacer(Modifier.width(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (doc?.isSynced == true) {
                    IconButton(onClick = { onAdjustOffset(-250L) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Remove, contentDescription = "Delay lyrics -250ms", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                    Text(
                        text = if (lyricsState.offsetMs == 0L) "Sync" else "${if (lyricsState.offsetMs > 0) "+" else ""}${lyricsState.offsetMs / 1000f}s",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onResetOffset)
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                    IconButton(onClick = { onAdjustOffset(250L) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Add, contentDescription = "Advance lyrics +250ms", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }

                if (doc != null && doc.lines.isNotEmpty()) {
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
                        }
                    ) {
                        Icon(
                            imageVector = if (selectingForCard) Icons.Rounded.Close else Icons.Rounded.Share,
                            contentDescription = if (selectingForCard) "Cancel selection" else "Share Lyric Card",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = onTranslate, enabled = !lyricsState.isTranslating) {
                        if (lyricsState.isTranslating) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp), color = Color.White)
                        } else {
                            Icon(Icons.Rounded.Translate, contentDescription = "Translate lyrics", tint = Color.White)
                        }
                    }
                }

                IconButton(onClick = onRefresh, enabled = !lyricsState.isLoading) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh lyrics", tint = Color.White)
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
                            text = "Searching Unison, BetterLyrics & LrcLib…",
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
                        TextButton(onClick = onRefresh) {
                            Text("Retry Search")
                        }
                    }
                }
                else -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(vertical = 24.dp, horizontal = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) {
                            itemsIndexed(doc.lines, key = { idx, line -> "${idx}_${line.startMs}" }) { idx, line ->
                                val isActive = !selectingForCard && doc.isSynced && idx == frame.activeLineIndex
                                val isPast = !selectingForCard && doc.isSynced && frame.activeLineIndex > idx
                                val isPicked = selectingForCard && idx in selectedIndices
                                KaraokeLyricRow(
                                    line = line,
                                    isSynced = doc.isSynced,
                                    isActive = isActive,
                                    isPast = isPast,
                                    isSelectedForShare = isPicked,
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
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KaraokeLyricRow(
    line: LyricLine,
    isSynced: Boolean,
    isActive: Boolean,
    isPast: Boolean,
    isSelectedForShare: Boolean,
    effectivePosMs: Long,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val alpha by animateFloatAsState(
        targetValue = when {
            isSelectedForShare -> 1.0f
            !isSynced -> 0.9f
            isActive -> 1.0f
            isPast -> 0.42f
            else -> 0.56f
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
                style = MaterialTheme.typography.headlineMedium
            )
        } else {
            Text(
                text = line.text,
                style = if (isActive) {
                    MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold)
                } else {
                    MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
                },
                color = baseColor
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
