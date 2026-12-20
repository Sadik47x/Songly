package com.songly.music.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.songly.music.core.model.ArtworkUrlUpgrader
import com.songly.music.core.model.ChartRegions
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.HomeSection
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.ArtworkCover
import com.songly.music.core.ui.components.SonglyLogoBadge
import com.songly.music.core.ui.components.SourceBadge
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.ui.viewmodel.HomeMood
import com.songly.music.ui.viewmodel.HomeUiState
import java.util.Calendar
import kotlin.math.absoluteValue

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    uiState: HomeUiState,
    currentTrackId: String?,
    downloads: Map<String, DownloadEntry>,
    liquidGlass: Boolean,
    bottomPadding: PaddingValues,
    onRefresh: () -> Unit,
    onSelectMood: (HomeMood) -> Unit,
    onSelectChartCountry: (String) -> Unit,
    onOpenFlow: () -> Unit,
    onOpenSmartDj: () -> Unit,
    onOpenWrapped: () -> Unit,
    onOpenSocial: () -> Unit,
    onOpenAudioLab: () -> Unit,
    onOpenSettings: () -> Unit,
    onPlayRadio: (Track) -> Unit,
    onPlayQueue: (List<Track>, Int) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onRemoveDownload: (String) -> Unit
) {
    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good Morning"
            in 12..16 -> "Good Afternoon"
            in 17..21 -> "Good Evening"
            else -> "Late Night Vibe"
        }
    }

    val activeRegion = remember(uiState.effectiveCountryCode) {
        ChartRegions.find(uiState.effectiveCountryCode)
    }
    var showCountrySheet by remember { mutableStateOf(false) }

    val trendingFirst = remember(uiState.sections) {
        uiState.sections.firstOrNull { it.title.contains("Trending", true) }
    }
    val remainingSections = remember(uiState.sections, trendingFirst) {
        if (trendingFirst == null) uiState.sections
        else uiState.sections.filterNot { it.id == trendingFirst.id }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            top = 10.dp,
            bottom = bottomPadding.calculateBottomPadding() + 20.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Bold Brand Header ("Songly" + greeting nicely stacked on 2 lines)
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    SonglyLogoBadge(size = 46.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "Songly",
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontSize = 26.sp,
                                fontWeight = FontWeight.ExtraBold
                            ),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1
                        )
                        Text(
                            text = greeting,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HeaderGlassAction(
                        icon = Icons.Rounded.Tune,
                        contentDescription = "Pro Audio Lab",
                        liquidGlass = liquidGlass,
                        onClick = onOpenAudioLab
                    )
                    HeaderGlassAction(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Refresh feed",
                        liquidGlass = liquidGlass,
                        onClick = onRefresh
                    )
                    HeaderGlassAction(
                        icon = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        liquidGlass = liquidGlass,
                        onClick = onOpenSettings
                    )
                }
            }
        }

        // Mood Chips Row
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(HomeMood.entries) { mood ->
                    FilterChip(
                        selected = uiState.selectedMood == mood,
                        onClick = { onSelectMood(mood) },
                        label = { Text(mood.label) }
                    )
                }
            }
        }

        if (uiState.selectedMood != HomeMood.FOR_YOU) {
            if (uiState.isMoodLoading) {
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
            } else if (uiState.moodTracks.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .songlyGlass(enabled = liquidGlass)
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Couldn't load ${uiState.selectedMood.label} right now.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                item {
                    HeroPeekingBannerCarousel(
                        tracks = uiState.moodTracks.take(8),
                        badgePrefix = uiState.selectedMood.label.uppercase(),
                        onPlayRadio = onPlayRadio
                    )
                }
                item {
                    HorizontalSongSection(
                        title = "${uiState.selectedMood.label} Mix",
                        subtitle = "Similar vibe • Tap to play",
                        tracks = uiState.moodTracks,
                        currentTrackId = currentTrackId,
                        showRankBadges = false,
                        onPlayAll = { onPlayQueue(uiState.moodTracks, 0) },
                        onTrackClick = { idx -> onPlayQueue(uiState.moodTracks, idx) }
                    )
                }
            }
        } else {
            // 1) VERY TOP: Big Live TOP 50 Hero Banner Carousel (tight, clean peeking ratio)
            if (uiState.heroTracks.isNotEmpty()) {
                item {
                    HeroPeekingBannerCarousel(
                        tracks = uiState.heroTracks,
                        badgePrefix = "TOP 50 • ${activeRegion.code}",
                        onPlayRadio = onPlayRadio
                    )
                }
            }

            // 2) IMMEDIATELY BELOW TOP 50 BANNER: Live Trending 20 Horizontal Carousel with Smart Country Picker
            if (trendingFirst != null) {
                item(key = "trending_top_shelf") {
                    HorizontalSongSection(
                        title = trendingFirst.title,
                        subtitle = trendingFirst.subtitle ?: "Updated live",
                        tracks = trendingFirst.tracks,
                        currentTrackId = currentTrackId,
                        showRankBadges = true,
                        headerBadge = {
                            ChartCountryChip(
                                flagEmoji = activeRegion.flagEmoji,
                                code = activeRegion.code,
                                isRefreshing = uiState.isChartsRefreshing,
                                onClick = { showCountrySheet = true }
                            )
                        },
                        onPlayAll = { onPlayQueue(trendingFirst.tracks, 0) },
                        onTrackClick = { idx -> onPlayQueue(trendingFirst.tracks, idx) }
                    )
                }
            }

            // 3) Spacious Fitted Party Sync Banner + Bigger Smart Mix & Listening Stats Row
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PartySyncFeatureBanner(
                        liquidGlass = liquidGlass,
                        onClick = onOpenSocial
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CompactStudioTile(
                            title = "Smart Mix",
                            subtitle = "Instant radio sets",
                            icon = Icons.AutoMirrored.Rounded.QueueMusic,
                            liquidGlass = liquidGlass,
                            onClick = onOpenSmartDj,
                            modifier = Modifier.weight(1f)
                        )
                        CompactStudioTile(
                            title = "Listening Stats",
                            subtitle = "Top artists & hours",
                            icon = Icons.Rounded.BarChart,
                            liquidGlass = liquidGlass,
                            onClick = onOpenWrapped,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Loading / Empty Fallback
            if (uiState.isLoading && uiState.sections.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
            } else if (uiState.sections.isEmpty() && uiState.recentTracks.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .songlyGlass(enabled = liquidGlass)
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Ready to listen", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = uiState.error ?: "Search any song worldwide or scan your local library.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Button(onClick = onRefresh) {
                            Text("Load Music Feed")
                        }
                    }
                }
            }

            // Jump Back In Horizontal Carousel
            if (uiState.recentTracks.isNotEmpty()) {
                item {
                    HorizontalSongSection(
                        title = "Jump Back In",
                        subtitle = "Recently played",
                        tracks = uiState.recentTracks,
                        currentTrackId = currentTrackId,
                        showRankBadges = false,
                        onPlayAll = { onPlayQueue(uiState.recentTracks, 0) },
                        onTrackClick = { idx -> onPlayQueue(uiState.recentTracks, idx) }
                    )
                }
            }

            // All Remaining Live Charts, New Releases, Seasonal Festivals, Bridal, 90s, Old School Romance -> Horizontal
            items(remainingSections, key = { it.id }) { section: HomeSection ->
                val isTail50 = section.id == "yt_chart_tail_top50"
                val isRanked = isTail50 ||
                    section.title.contains("top 50", ignoreCase = true) ||
                    section.title.contains("trending", ignoreCase = true) ||
                    section.title.contains("daily top", ignoreCase = true) ||
                    section.title.contains("chart", ignoreCase = true)

                HorizontalSongSection(
                    title = section.title,
                    subtitle = section.subtitle,
                    tracks = section.tracks,
                    currentTrackId = currentTrackId,
                    showRankBadges = isRanked,
                    rankStart = if (isTail50) 11 else 1,
                    onPlayAll = { onPlayQueue(section.tracks, 0) },
                    onTrackClick = { idx -> onTrackClickOrPlay(onPlayQueue, section.tracks, idx) }
                )
            }

            item(key = "home_crafted_footer") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp, bottom = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Crafted with ❤️ by Sadik",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    if (showCountrySheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showCountrySheet = false },
            sheetState = sheetState,
            containerColor = Color(0xFF14141C)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Charts & Trending Country",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Updates live Top 50 & Trending 20 charts cleanly for any region.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChartRegions.ALL.forEach { region ->
                        val selected = uiState.selectedCountryCode.equals(region.code, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onSelectChartCountry(region.code)
                                showCountrySheet = false
                            },
                            leadingIcon = {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            },
                            label = { Text("${region.flagEmoji} ${region.displayName}") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f),
                                selectedLabelColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroPeekingBannerCarousel(
    tracks: List<Track>,
    badgePrefix: String,
    onPlayRadio: (Track) -> Unit
) {
    if (tracks.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { tracks.size })

    HorizontalPager(
        state = pagerState,
        contentPadding = PaddingValues(horizontal = 24.dp),
        pageSpacing = 12.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(238.dp)
    ) { page ->
        val track = tracks[page]
        val offset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).absoluteValue
        val scale = (1f - 0.06f * offset.coerceIn(0f, 1f))

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF14141C))
                .clickable { onPlayRadio(track) }
        ) {
            AsyncImage(
                model = ArtworkUrlUpgrader.upgrade(track.artworkUrl) ?: track.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(24.dp)
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to Color(0xD80A0A12),
                            0.58f to Color(0xA60A0A12),
                            1.0f to Color(0x660A0A12)
                        )
                    )
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(
                        color = Color.White.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                    ) {
                        Text(
                            text = "#${page + 1} • $badgePrefix",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.84f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        shape = CircleShape
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play Radio",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Play Radio",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color.White
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color.Black.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                    modifier = Modifier.size(164.dp)
                ) {
                    ArtworkCover(
                        artworkUrl = track.artworkUrl,
                        contentDescription = track.title,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 18.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun PartySyncFeatureBanner(
    liquidGlass: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF16161D).copy(alpha = if (liquidGlass) 0.90f else 0.98f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Groups,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Party Sync",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Listen with friends • Host approval & shared controls",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Open Party Sync",
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun CompactStudioTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    liquidGlass: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF16161D).copy(alpha = if (liquidGlass) 0.88f else 0.96f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private inline fun onTrackClickOrPlay(
    crossinline onPlayQueue: (List<Track>, Int) -> Unit,
    tracks: List<Track>,
    idx: Int
) = onPlayQueue(tracks, idx)

@Composable
private fun ChartCountryChip(
    flagEmoji: String,
    code: String,
    isRefreshing: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = Color(0xFF1A1A24),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (isRefreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.6.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Text(
                    text = flagEmoji,
                    fontSize = 12.sp
                )
            }
            Text(
                text = code,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Change charts country",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun HorizontalSongSection(
    title: String,
    subtitle: String?,
    tracks: List<Track>,
    currentTrackId: String?,
    showRankBadges: Boolean,
    rankStart: Int = 1,
    headerBadge: (@Composable () -> Unit)? = null,
    onPlayAll: () -> Unit,
    onTrackClick: (Int) -> Unit
) {
    if (tracks.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                headerBadge?.invoke()
                TextButton(
                    onClick = onPlayAll,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("Play All", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(
                items = tracks,
                key = { idx, t -> "${title}_${idx}_${t.id}" }
            ) { index, track ->
                HomeTrackCard(
                    track = track,
                    isCurrent = track.id == currentTrackId,
                    rankNumber = if (showRankBadges) rankStart + index else null,
                    onClick = { onTrackClick(index) }
                )
            }
        }
    }
}

@Composable
private fun HeaderGlassAction(
    icon: ImageVector,
    contentDescription: String,
    liquidGlass: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .songlyGlass(enabled = liquidGlass, shape = CircleShape, tintAlpha = 0.62f)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun HomeTrackCard(
    track: Track,
    isCurrent: Boolean,
    rankNumber: Int? = null,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(142.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Box {
            ArtworkCover(
                artworkUrl = track.artworkUrl,
                contentDescription = track.title,
                modifier = Modifier.size(142.dp),
                cornerRadius = 16.dp
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
            if (rankNumber != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "#${rankNumber.toString().padStart(2, '0')}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.ExtraBold),
                        color = if (rankNumber <= 3) MaterialTheme.colorScheme.primary else Color.White
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(7.dp)
            ) {
                SourceBadge(sourceType = track.sourceType)
            }
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .size(142.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Playing",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = track.title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
        Text(
            text = track.artist,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}
