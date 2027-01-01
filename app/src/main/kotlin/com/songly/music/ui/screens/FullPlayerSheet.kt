package com.songly.music.ui.screens

import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.songly.music.ai.LyricCardTheme
import com.songly.music.ai.LyricsShareCardRenderer
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.DownloadStatus
import com.songly.music.core.model.LyricsDocument
import com.songly.music.core.model.PlaybackUiState
import com.songly.music.core.model.RepeatMode
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.ArtworkCover
import com.songly.music.core.ui.components.QualityBadgePill
import com.songly.music.core.ui.components.SourceBadge
import com.songly.music.core.ui.glass.AmbientMeshBackground
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.lyrics.LyricsState
import com.songly.music.social.FriendRecord
import com.songly.music.social.FriendStatus
import com.songly.music.social.SocialHandleHelper
import com.songly.music.ui.components.SyncedLyricsPanel
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private enum class PlayerViewMode(val label: String) {
    ARTWORK("Player"),
    QUEUE("Queue"),
    LYRICS("Lyrics")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerSheet(
    playbackState: PlaybackUiState,
    lyricsState: LyricsState,
    downloadEntry: DownloadEntry?,
    accentColor: Color,
    pureBlack: Boolean,
    liquidGlass: Boolean,
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLike: () -> Unit,
    onDownloadClick: (Track) -> Unit,
    onRemoveDownloadClick: (String) -> Unit,
    onSelectQueueIndex: (Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit = { _, _ -> },
    onAddToPlaylist: (Track) -> Unit,
    onRefreshLyrics: () -> Unit,
    onTranslateLyrics: () -> Unit,
    onToggleLyricsRomanize: () -> Unit = {},
    onToggleLyricsLargeText: () -> Unit = {},
    onOpenLyricsSources: () -> Unit = {},
    onSelectLyricsSource: (LyricsDocument) -> Unit = {},
    onSearchManualLyrics: (String, String) -> Unit = { _, _ -> },
    onAdjustLyricsOffset: (Long) -> Unit,
    onResetLyricsOffset: () -> Unit,
    onOpenAudioLab: () -> Unit,
    friends: List<FriendRecord> = emptyList(),
    inRoomHandles: Set<String> = emptySet(),
    invitedFriendHandles: Set<String> = emptySet(),
    bassLevelRms: Float = 0f,
    beatGlowEnabled: Boolean = true,
    partyPin: String = "",
    isInParty: Boolean = false,
    isPartyControlLocked: Boolean = false,
    partyHostName: String = "",
    queueRequesters: Map<String, String> = emptyMap(),
    onInviteFriend: (String) -> Unit = {},
    onSendFriendRequest: (String) -> Unit = {},
    onStartHostPartyForShare: () -> String = { "" },
    onOpenPartyRoom: () -> Unit = {},
    onSetSleepTimerMinutes: (Int) -> Unit = {},
    onSetSleepAfterCurrentTrack: (Boolean) -> Unit = {},
    onCancelSleepTimer: () -> Unit = {},
    onOpenArtist: (String, String) -> Unit = { _, _ -> }
) {
    val track = playbackState.currentTrack ?: return
    val context = LocalContext.current
    var mode by remember { mutableStateOf(PlayerViewMode.ARTWORK) }
    var scrubbingPosition by remember(track.id) { mutableFloatStateOf(-1f) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var selectedLyricsForShare by remember(track.id) { mutableStateOf<List<String>?>(null) }
    var lyricsTheme by remember { mutableStateOf(LyricCardTheme.OBSIDIAN) }
    var isRenderingLyricsCard by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dragOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = with(LocalDensity.current) { 120.dp.toPx() }

    fun finishVerticalDrag(velocityY: Float = 0f) {
        scope.launch {
            if (dragOffsetY.value > dismissThresholdPx || velocityY > 900f) {
                onCollapse()
            } else {
                dragOffsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
                )
            }
        }
    }

    val sheetDragModifier = Modifier.pointerInput(Unit) {
        val velocityTracker = VelocityTracker()
        detectVerticalDragGestures(
            onDragStart = { velocityTracker.resetTracking() },
            onDragEnd = {
                val velocity = velocityTracker.calculateVelocity().y
                finishVerticalDrag(velocity)
            },
            onDragCancel = { finishVerticalDrag(0f) },
            onVerticalDrag = { change, dragAmount ->
                change.consume()
                velocityTracker.addPosition(change.uptimeMillis, change.position)
                val next = (dragOffsetY.value + dragAmount).coerceAtLeast(0f)
                scope.launch { dragOffsetY.snapTo(next) }
            }
        )
    }

    val nestedSheetScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && dragOffsetY.value > 0f && available.y < 0f) {
                    val next = (dragOffsetY.value + available.y).coerceAtLeast(0f)
                    val consumed = next - dragOffsetY.value
                    scope.launch { dragOffsetY.snapTo(next) }
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    val next = (dragOffsetY.value + available.y).coerceAtLeast(0f)
                    scope.launch { dragOffsetY.snapTo(next) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (dragOffsetY.value > 0f) {
                    finishVerticalDrag(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    val durationMs = playbackState.durationMs.coerceAtLeast(1L)
    val sliderFraction = if (scrubbingPosition >= 0f) {
        scrubbingPosition
    } else {
        (playbackState.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }
    val dragFadeAlpha = (1f - (dragOffsetY.value / (dismissThresholdPx * 4f))).coerceIn(0.68f, 1f)

    AmbientMeshBackground(
        accentColor = accentColor,
        pureBlack = pureBlack,
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(0, dragOffsetY.value.roundToInt()) }
            .alpha(dragFadeAlpha)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(sheetDragModifier),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp, bottom = 8.dp)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.36f))
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = onCollapse, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Collapse player",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.58f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PlayerViewMode.entries.forEach { item ->
                                val isSelected = mode == item
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(CircleShape)
                                        .background(if (isSelected) Color.White else Color.Transparent)
                                        .clickable { mode = item }
                                        .padding(vertical = 7.dp, horizontal = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = item.label,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        ),
                                        color = if (isSelected) Color(0xFF0A0A0F) else Color.White.copy(alpha = 0.78f),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { showInviteDialog = true }, modifier = Modifier.size(38.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.GroupAdd,
                                contentDescription = "Invite friends to listen together",
                                tint = if (isInParty) MaterialTheme.colorScheme.primary else Color.White
                            )
                        }
                        IconButton(onClick = { onAddToPlaylist(track) }, modifier = Modifier.size(38.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                contentDescription = "Add to playlist",
                                tint = Color.White
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (mode == PlayerViewMode.ARTWORK) sheetDragModifier else Modifier.nestedScroll(nestedSheetScroll)),
                contentAlignment = Alignment.Center
            ) {
                val squareSize = minOf(maxWidth, maxHeight)
                when (mode) {
                    PlayerViewMode.ARTWORK -> {
                        val targetBass = if (beatGlowEnabled && playbackState.isPlaying) bassLevelRms else 0f
                        val smoothedBass by animateFloatAsState(
                            targetValue = targetBass,
                            animationSpec = tween(durationMillis = 120),
                            label = "beat_glow"
                        )
                        Box(
                            modifier = Modifier.size(squareSize),
                            contentAlignment = Alignment.Center
                        ) {
                            if (beatGlowEnabled && smoothedBass > 0.015f) {
                                val coreAlpha = (0.34f + smoothedBass * 0.50f).coerceIn(0f, 0.86f)
                                val midAlpha = (0.24f + smoothedBass * 0.42f).coerceIn(0f, 0.68f)
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            val sc = 1.16f + smoothedBass * 0.14f
                                            scaleX = sc
                                            scaleY = sc
                                        }
                                        .background(
                                            brush = Brush.radialGradient(
                                                0.0f to accentColor.copy(alpha = coreAlpha),
                                                0.58f to accentColor.copy(alpha = midAlpha),
                                                0.84f to accentColor.copy(alpha = midAlpha * 0.38f),
                                                1.0f to Color.Transparent
                                            ),
                                            shape = RoundedCornerShape(44.dp)
                                        )
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(26.dp),
                                color = Color.Transparent,
                                border = if (beatGlowEnabled && smoothedBass > 0.02f) {
                                    BorderStroke(
                                        width = (1.dp + (smoothedBass * 2.5f).dp),
                                        color = accentColor.copy(alpha = (0.22f + smoothedBass * 0.62f).coerceIn(0f, 0.86f))
                                    )
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxSize(0.88f)
                                    .graphicsLayer {
                                        if (beatGlowEnabled && smoothedBass > 0.02f) {
                                            val artPulse = 1f + smoothedBass * 0.028f
                                            scaleX = artPulse
                                            scaleY = artPulse
                                        }
                                    }
                            ) {
                                ArtworkCover(
                                    artworkUrl = track.artworkUrl,
                                    contentDescription = track.title,
                                    modifier = Modifier.fillMaxSize(),
                                    cornerRadius = 26.dp
                                )
                            }
                        }
                    }
                    PlayerViewMode.QUEUE -> {
                        val haptics = LocalHapticFeedback.current
                        var draggingIdx by remember { mutableStateOf<Int?>(null) }
                        var dragDeltaY by remember { mutableFloatStateOf(0f) }
                        val defaultRowHeightPx = with(LocalDensity.current) { 70.dp.toPx() }
                        val rowSpacingPx = with(LocalDensity.current) { 6.dp.toPx() }
                        var itemHeightPx by remember { mutableFloatStateOf(defaultRowHeightPx) }
                        val stableKeys = remember(playbackState.queue) {
                            val seen = HashMap<String, Int>()
                            playbackState.queue.map { t ->
                                val occ = (seen[t.id] ?: 0) + 1
                                seen[t.id] = occ
                                "${t.id}#$occ"
                            }
                        }

                        fun stepDrag(deltaY: Float) {
                            val currentIdx = draggingIdx ?: return
                            if (playbackState.queue.isEmpty()) return
                            dragDeltaY += deltaY
                            val step = (itemHeightPx + rowSpacingPx).coerceAtLeast(80f)
                            val threshold = step * 0.55f
                            var idx = currentIdx
                            while (dragDeltaY > threshold && idx < playbackState.queue.lastIndex) {
                                val next = idx + 1
                                onMoveQueueItem(idx, next)
                                idx = next
                                dragDeltaY -= step
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            while (dragDeltaY < -threshold && idx > 0) {
                                val prev = idx - 1
                                onMoveQueueItem(idx, prev)
                                idx = prev
                                dragDeltaY += step
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            draggingIdx = idx
                        }

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item(key = "radio_header") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = when {
                                            isPartyControlLocked -> "🔒 On ${partyHostName.ifBlank { "Host" }}'s Party • Host Controls Playback"
                                            playbackState.isRadioActive -> "Up Next • Hold or drag ≡ to reorder"
                                            else -> "Up Next • Hold or drag ≡ to reorder"
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (isPartyControlLocked) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            Color.White.copy(alpha = 0.72f)
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "${playbackState.queue.size} tracks",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White.copy(alpha = 0.54f)
                                    )
                                }
                            }
                            itemsIndexed(
                                playbackState.queue,
                                key = { idx, _ -> stableKeys.getOrElse(idx) { idx.toString() } }
                            ) { idx, qTrack ->
                                val active = idx == playbackState.currentIndex
                                val isDragging = draggingIdx == idx
                                val stableKey = stableKeys.getOrElse(idx) { idx.toString() }
                                Row(
                                    modifier = Modifier
                                        .then(if (isDragging) Modifier else Modifier.animateItem())
                                        .zIndex(if (isDragging) 10f else 0f)
                                        .graphicsLayer {
                                            if (isDragging) {
                                                translationY = dragDeltaY
                                                scaleX = 1.02f
                                                scaleY = 1.02f
                                            }
                                        }
                                        .onSizeChanged { sz ->
                                            if (sz.height > 0) itemHeightPx = sz.height.toFloat()
                                        }
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(
                                            when {
                                                isDragging -> Color(0xFF282834)
                                                active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                                else -> Color.Transparent
                                            }
                                        )
                                        .then(
                                            if (isPartyControlLocked) Modifier else Modifier.pointerInput(stableKey, playbackState.queue.size) {
                                                detectDragGesturesAfterLongPress(
                                                    onDragStart = {
                                                        val latestIdx = stableKeys.indexOf(stableKey)
                                                        if (latestIdx >= 0) {
                                                            draggingIdx = latestIdx
                                                            dragDeltaY = 0f
                                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        }
                                                    },
                                                    onDrag = { change, dragAmount ->
                                                        change.consume()
                                                        stepDrag(dragAmount.y)
                                                    },
                                                    onDragEnd = {
                                                        draggingIdx = null
                                                        dragDeltaY = 0f
                                                    },
                                                    onDragCancel = {
                                                        draggingIdx = null
                                                        dragDeltaY = 0f
                                                    }
                                                )
                                            }
                                        )
                                        .clickable(enabled = !isPartyControlLocked) {
                                            if (draggingIdx == null) onSelectQueueIndex(idx)
                                        }
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (!isPartyControlLocked) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .pointerInput(stableKey, playbackState.queue.size) {
                                                    detectDragGestures(
                                                        onDragStart = {
                                                            val latestIdx = stableKeys.indexOf(stableKey)
                                                            if (latestIdx >= 0) {
                                                                draggingIdx = latestIdx
                                                                dragDeltaY = 0f
                                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            }
                                                        },
                                                        onDrag = { change, dragAmount ->
                                                            change.consume()
                                                            stepDrag(dragAmount.y)
                                                        },
                                                        onDragEnd = {
                                                            draggingIdx = null
                                                            dragDeltaY = 0f
                                                        },
                                                        onDragCancel = {
                                                            draggingIdx = null
                                                            dragDeltaY = 0f
                                                        }
                                                    )
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DragHandle,
                                                contentDescription = "Reorder track",
                                                tint = if (isDragging) Color.White else Color.White.copy(alpha = 0.45f),
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                    ArtworkCover(
                                        artworkUrl = qTrack.artworkUrl,
                                        contentDescription = null,
                                        modifier = Modifier.size(42.dp),
                                        cornerRadius = 10.dp
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 10.dp)
                                    ) {
                                        val requestedBy = queueRequesters[qTrack.id]
                                        Text(
                                            text = qTrack.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (active) MaterialTheme.colorScheme.primary else Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (!requestedBy.isNullOrBlank()) {
                                                "${qTrack.artist} · Requested by $requestedBy"
                                            } else {
                                                qTrack.artist
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Color.White.copy(alpha = 0.7f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (!isPartyControlLocked) {
                                        IconButton(onClick = { onRemoveFromQueue(idx) }) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Remove from queue",
                                                tint = Color.White.copy(alpha = 0.65f)
                                            )
                                        }
                                    }
                                }
                            }
                            if (playbackState.isRadioExtending) {
                                item(key = "radio_loading_footer") {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Finding similar tracks…",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White.copy(alpha = 0.7f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    PlayerViewMode.LYRICS -> {
                        SyncedLyricsPanel(
                            lyricsState = lyricsState,
                            trackTitle = track.title,
                            trackArtist = track.artist,
                            positionMs = playbackState.positionMs,
                            liquidGlass = liquidGlass,
                            onSeekTo = { ms -> if (!isPartyControlLocked) onSeekTo(ms) },
                            onRefresh = onRefreshLyrics,
                            onTranslate = onTranslateLyrics,
                            onToggleRomanize = onToggleLyricsRomanize,
                            onToggleLargeText = onToggleLyricsLargeText,
                            onOpenSources = onOpenLyricsSources,
                            onSelectSource = onSelectLyricsSource,
                            onSearchManual = onSearchManualLyrics,
                            onAdjustOffset = onAdjustLyricsOffset,
                            onResetOffset = onResetLyricsOffset,
                            onShareLyricsLines = { lines -> selectedLyricsForShare = lines }
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(sheetDragModifier),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val badge = playbackState.activeAudioBadge
                        if (badge != null) {
                            QualityBadgePill(badge = badge)
                        } else {
                            SourceBadge(sourceType = track.sourceType)
                        }
                        if (playbackState.isCrossfading) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = "DJ Mix ${(playbackState.crossfadeProgress * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (playbackState.errorMessage != null) {
                            Text(
                                text = playbackState.errorMessage!!,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee()
                    )
                    val clickableArtist = track.artist.isNotBlank() && !track.artist.equals("Unknown Artist", ignoreCase = true)
                    Text(
                        text = if (clickableArtist) "${track.artist} ›" else track.artist,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White.copy(alpha = if (clickableArtist) 0.86f else 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (clickableArtist) {
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    val primary = track.artist.split(",", "&", "feat.", "ft.", ignoreCase = true).first().trim()
                                    if (primary.isNotBlank()) onOpenArtist(primary, "")
                                }
                                .padding(vertical = 2.dp)
                        } else {
                            Modifier
                        }
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val hasSleepTimer = playbackState.sleepTimerRemainingMs > 0L || playbackState.sleepAfterCurrentTrack
                    IconButton(onClick = { showSleepTimerDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Bedtime,
                            contentDescription = "Sleep Timer",
                            tint = if (hasSleepTimer) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.88f)
                        )
                    }
                    IconButton(onClick = onOpenAudioLab) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = "Pro Audio Lab and Equalizer",
                            tint = Color.White.copy(alpha = 0.88f)
                        )
                    }
                    if (track.sourceType != AudioSourceType.LOCAL) {
                        IconButton(
                            onClick = {
                                if (downloadEntry?.status == DownloadStatus.COMPLETED) {
                                    onRemoveDownloadClick(track.id)
                                } else {
                                    onDownloadClick(track)
                                }
                            }
                        ) {
                            when (downloadEntry?.status) {
                                DownloadStatus.COMPLETED -> Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Offline downloaded",
                                    tint = Color(0xFF10B981)
                                )
                                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> CircularProgressIndicator(
                                    progress = { (downloadEntry.progressPercent / 100f).coerceIn(0.1f, 1f) },
                                    strokeWidth = 2.5.dp,
                                    color = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                                else -> Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "Download offline",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                    IconButton(onClick = onToggleLike) {
                        Icon(
                            imageVector = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Like track",
                            tint = if (track.isLiked) MaterialTheme.colorScheme.primary else Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }

            if (isInParty) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    onClick = onOpenPartyRoom,
                    shape = RoundedCornerShape(12.dp),
                    color = if (isPartyControlLocked) {
                        Color.White.copy(alpha = 0.11f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isPartyControlLocked) Color.White.copy(alpha = 0.22f)
                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = if (isPartyControlLocked) Color.White else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = if (isPartyControlLocked) {
                                "You are on ${partyHostName.ifBlank { "Host" }}'s Party • Controls Locked"
                            } else {
                                "Shared Party Sync Active • Tap to open"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Slider(
                value = sliderFraction,
                enabled = !isPartyControlLocked,
                onValueChange = { if (!isPartyControlLocked) scrubbingPosition = it },
                onValueChangeFinished = {
                    if (!isPartyControlLocked) {
                        val target = (scrubbingPosition * durationMs).toLong()
                        scrubbingPosition = -1f
                        onSeekTo(target)
                    } else {
                        scrubbingPosition = -1f
                    }
                },
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                    disabledThumbColor = Color.White.copy(alpha = 0.45f),
                    disabledActiveTrackColor = Color.White.copy(alpha = 0.35f)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp)
                    .then(sheetDragModifier),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val displayedMs = if (scrubbingPosition >= 0f) {
                    (scrubbingPosition * durationMs).toLong()
                } else {
                    playbackState.positionMs
                }
                Text(
                    text = formatTime(displayedMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.72f)
                )
                Text(
                    text = formatTime(durationMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.72f)
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val playerHaptics = LocalHapticFeedback.current
                IconButton(
                    onClick = {
                        playerHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val nextState = if (!playbackState.shuffleEnabled) "Shuffle On" else "Shuffle Off"
                        android.widget.Toast.makeText(context, nextState, android.widget.Toast.LENGTH_SHORT).show()
                        onToggleShuffle()
                    },
                    enabled = !isPartyControlLocked
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(
                                if (playbackState.shuffleEnabled && !isPartyControlLocked) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                } else {
                                    Color.Transparent
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Shuffle",
                            tint = when {
                                isPartyControlLocked -> Color.White.copy(alpha = 0.28f)
                                playbackState.shuffleEnabled -> MaterialTheme.colorScheme.primary
                                else -> Color.White.copy(alpha = 0.72f)
                            }
                        )
                    }
                }
                IconButton(
                    onClick = onSkipPrevious,
                    enabled = !isPartyControlLocked,
                    modifier = Modifier.size(52.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous",
                        tint = if (isPartyControlLocked) Color.White.copy(alpha = 0.3f) else Color.White,
                        modifier = Modifier.size(36.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(
                            if (isPartyControlLocked) Color.White.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.primary
                        )
                        .clickable(enabled = !isPartyControlLocked, onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        isPartyControlLocked -> Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "Controls locked by Host",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(30.dp)
                        )
                        playbackState.isBuffering -> CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(30.dp)
                        )
                        else -> Icon(
                            imageVector = if (playbackState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play or Pause",
                            tint = Color.White,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onSkipNext,
                    enabled = !isPartyControlLocked,
                    modifier = Modifier.size(52.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next",
                        tint = if (isPartyControlLocked) Color.White.copy(alpha = 0.3f) else Color.White,
                        modifier = Modifier.size(36.dp)
                    )
                }
                IconButton(
                    onClick = {
                        playerHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val nextLabel = when (playbackState.repeatMode) {
                            RepeatMode.OFF -> "Repeat Queue"
                            RepeatMode.ALL -> "Repeat Current Song"
                            RepeatMode.ONE -> "Repeat Off"
                        }
                        android.widget.Toast.makeText(context, nextLabel, android.widget.Toast.LENGTH_SHORT).show()
                        onCycleRepeat()
                    },
                    enabled = !isPartyControlLocked
                ) {
                    val icon = if (playbackState.repeatMode == RepeatMode.ONE) {
                        Icons.Rounded.RepeatOne
                    } else {
                        Icons.Rounded.Repeat
                    }
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(
                                if (playbackState.repeatMode != RepeatMode.OFF && !isPartyControlLocked) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                } else {
                                    Color.Transparent
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = "Repeat mode",
                            tint = when {
                                isPartyControlLocked -> Color.White.copy(alpha = 0.28f)
                                playbackState.repeatMode != RepeatMode.OFF -> MaterialTheme.colorScheme.primary
                                else -> Color.White.copy(alpha = 0.72f)
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }

    if (showInviteDialog) {
        val acceptedFriends = remember(friends) { friends.filter { it.status == FriendStatus.ACCEPTED } }
        var inviteQuery by remember { mutableStateOf("") }
        var quickAddHandle by remember { mutableStateOf("") }
        val filteredInviteFriends = remember(acceptedFriends, inviteQuery) {
            val q = inviteQuery.trim().lowercase()
            if (q.isBlank()) acceptedFriends else acceptedFriends.filter {
                it.handle.contains(q, ignoreCase = true) ||
                    it.displayName.contains(q, ignoreCase = true)
            }
        }
        val inviteSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showInviteDialog = false },
            sheetState = inviteSheetState,
            containerColor = Color(0xFF121218)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Listen Together",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = Color.White
                    )
                    if (partyPin.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = "PIN $partyPin",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
                Text(
                    text = "Invite friends to sync \"${track.title}\" live without leaving or pausing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f)
                )

                // Quick Add @username directly from player sheet
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = quickAddHandle,
                        onValueChange = { quickAddHandle = SocialHandleHelper.filterTyping(it) },
                        prefix = { Text("@") },
                        placeholder = { Text("add friend_username") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onSendFriendRequest(quickAddHandle)
                            quickAddHandle = ""
                        },
                        enabled = SocialHandleHelper.isValidHandle(quickAddHandle)
                    ) { Text("Add") }
                }

                if (acceptedFriends.size > 4) {
                    OutlinedTextField(
                        value = inviteQuery,
                        onValueChange = { inviteQuery = it },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        placeholder = { Text("Search ${acceptedFriends.size} friends…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (filteredInviteFriends.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredInviteFriends, key = { it.handle }) { friend ->
                            val inRoom = friend.handle.lowercase() in inRoomHandles
                            val invited = friend.handle.lowercase() in invitedFriendHandles
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0xFF1A1A23),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = friend.displayName,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "@${friend.handle}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White.copy(alpha = 0.58f)
                                        )
                                    }
                                    when {
                                        inRoom -> Surface(
                                            color = Color(0xFF10B981).copy(alpha = 0.16f),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = Color(0xFF10B981),
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Text(
                                                    text = "In Room",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = Color(0xFF10B981)
                                                )
                                            }
                                        }
                                        invited -> TextButton(onClick = { onInviteFriend(friend.handle) }) {
                                            Text("Invited ✓")
                                        }
                                        else -> FilledTonalButton(onClick = { onInviteFriend(friend.handle) }) {
                                            Text("Invite")
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = if (acceptedFriends.isEmpty()) {
                            "Add friends by @username above, or share a Room PIN right now."
                        } else {
                            "No friends matching \"$inviteQuery\""
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.58f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val pin = partyPin.ifBlank { onStartHostPartyForShare() }
                            if (pin.isNotBlank()) {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(
                                        Intent.EXTRA_TEXT,
                                        "Join my Songly Party Sync! Room PIN: $pin — listening to ${track.title}"
                                    )
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share Party PIN"))
                            }
                            showInviteDialog = false
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share PIN")
                    }
                    Button(
                        onClick = {
                            showInviteDialog = false
                            onOpenPartyRoom()
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Party Room") }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    val lyricsLinesToShare = selectedLyricsForShare
    if (lyricsLinesToShare != null && lyricsLinesToShare.isNotEmpty()) {
        val shareSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { if (!isRenderingLyricsCard) selectedLyricsForShare = null },
            sheetState = shareSheetState,
            containerColor = Color(0xFF121218)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Lyrics Story Card",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )

                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = Color(lyricsTheme.cardColor),
                    border = BorderStroke(
                        1.dp,
                        if (lyricsTheme == LyricCardTheme.PAPER) Color.Black.copy(alpha = 0.1f)
                        else Color.White.copy(alpha = 0.14f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "${track.title} · ${track.artist}",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(lyricsTheme.subTextColor),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = lyricsLinesToShare.joinToString("\n"),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color(lyricsTheme.textColor)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LyricCardTheme.entries.forEach { t ->
                        val active = t == lyricsTheme
                        Surface(
                            onClick = { lyricsTheme = t },
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(
                                1.dp,
                                if (active) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.12f)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = t.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) MaterialTheme.colorScheme.primary else Color.White,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp)
                            )
                        }
                    }
                }

                Button(
                    onClick = {
                        if (isRenderingLyricsCard) return@Button
                        isRenderingLyricsCard = true
                        scope.launch {
                            val uri = LyricsShareCardRenderer.renderAndGetShareUri(
                                context = context,
                                track = track,
                                lines = lyricsLinesToShare,
                                theme = lyricsTheme
                            )
                            isRenderingLyricsCard = false
                            selectedLyricsForShare = null
                            if (uri != null) {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "image/png"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, "Share Lyrics Story"))
                            }
                        }
                    },
                    enabled = !isRenderingLyricsCard,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isRenderingLyricsCard) "Rendering Card…" else "Share to Instagram / WhatsApp")
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    if (showSleepTimerDialog) {
        val activeRemaining = playbackState.sleepTimerRemainingMs
        val activeAfterTrack = playbackState.sleepAfterCurrentTrack
        AlertDialog(
            onDismissRequest = { showSleepTimerDialog = false },
            containerColor = Color(0xFF121218),
            title = {
                Text(
                    text = "Sleep Timer",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val statusLabel = when {
                        activeAfterTrack -> "Stops after current song finishes"
                        activeRemaining > 0L -> "Stopping in ${formatTime(activeRemaining)} (smooth fade)"
                        else -> "Pause playback automatically after a set time"
                    }
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                    listOf(10, 15, 30, 45, 60).chunked(3).forEach { rowMins ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            rowMins.forEach { mins ->
                                OutlinedButton(
                                    onClick = {
                                        onSetSleepTimerMinutes(mins)
                                        showSleepTimerDialog = false
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("${mins}m", color = Color.White)
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            onSetSleepAfterCurrentTrack(!activeAfterTrack)
                            showSleepTimerDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (activeAfterTrack) "End of Song (Active)" else "End of Current Song",
                            color = if (activeAfterTrack) MaterialTheme.colorScheme.primary else Color.White
                        )
                    }
                }
            },
            confirmButton = {
                if (activeRemaining > 0L || activeAfterTrack) {
                    TextButton(
                        onClick = {
                            onCancelSleepTimer()
                            showSleepTimerDialog = false
                        }
                    ) { Text("Turn Off") }
                } else {
                    TextButton(onClick = { showSleepTimerDialog = false }) { Text("Close") }
                }
            }
        )
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "$min:${sec.toString().padStart(2, '0')}"
}
