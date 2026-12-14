package com.songly.music.ai

import com.songly.music.core.database.dao.StatsDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.ExclusionEntity
import com.songly.music.core.database.entity.PlayEventEntity
import com.songly.music.core.database.entity.TrackStatsEntity
import com.songly.music.core.database.entity.toDomain
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class RankedTrackStat(
    val track: Track,
    val playCount: Int,
    val totalMinutes: Long
)

data class RankedArtistStat(
    val artist: String,
    val totalMinutes: Long,
    val trackCount: Int,
    val score: Double
)

data class SourceShare(
    val label: String,
    val percent: Int
)

data class TasteProfileSummary(
    val totalMinutesListened: Long = 0L,
    val totalListenedSeconds: Long = 0L,
    val totalPlays: Int = 0,
    val uniqueTracksCount: Int = 0,
    val loyaltyPercent: Int = 0,
    val peakTimeWindow: String = "Evening",
    val personaTitle: String = "Sonic Explorer",
    val personaDescription: String = "Start listening to build your on-device taste profile — zero account required.",
    val topTracks: List<RankedTrackStat> = emptyList(),
    val topArtists: List<RankedArtistStat> = emptyList(),
    val sourceBreakdown: List<SourceShare> = emptyList()
)

/**
 * Pure, deterministic on-device taste analyzer turning Room listening events & exclusions
 * into Wrapped insights, listener personas, and personalized mix seeds.
 */
object LocalTasteAnalyzer {

    fun analyze(
        tracks: List<Track>,
        stats: List<TrackStatsEntity>,
        events: List<PlayEventEntity>,
        excludedKeys: Set<String>
    ): TasteProfileSummary {
        if (stats.isEmpty() && events.isEmpty()) {
            return TasteProfileSummary()
        }

        val trackById = tracks.associateBy { it.id }
        val trackByKey = tracks.associateBy { it.normalizedKey }

        var totalListenedMs = 0L
        var totalPlays = 0
        var totalSkips = 0
        val sourceBuckets = mutableMapOf<AudioSourceType, Int>()
        val artistAcc = mutableMapOf<String, MutableArtistBucket>()
        val rankedTracks = ArrayList<RankedTrackStat>()

        val includedStats = stats.filter { it.normalizedKey !in excludedKeys }
        val excludedTrackIds = stats.asSequence()
            .filter { it.normalizedKey in excludedKeys }
            .map { it.trackId }
            .toSet()
        val includedEvents = events.filter { it.trackId !in excludedTrackIds }

        for (st in includedStats) {
            val safeMs = st.totalListenedMs.coerceAtLeast(0L)
            totalListenedMs += safeMs
            totalPlays += st.playCount
            totalSkips += st.skipCount

            val track = trackById[st.trackId] ?: trackByKey[st.normalizedKey] ?: continue
            val minutes = msToRoundedMinutes(safeMs)
            rankedTracks += RankedTrackStat(track, st.playCount, minutes)

            sourceBuckets[track.sourceType] = (sourceBuckets[track.sourceType] ?: 0) + st.playCount.coerceAtLeast(1)

            val primaryArtist = track.artist.split(",", "&", "feat.", "ft.")
                .firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("unknown artist", true) && !it.equals("unknown", true) }
                ?: continue

            val bucket = artistAcc.getOrPut(primaryArtist.lowercase()) { MutableArtistBucket(primaryArtist) }
            bucket.totalMs += safeMs
            bucket.trackIds.add(track.id)
            // Completion boosts affinity; heavy skip penalizes slightly.
            bucket.score += st.playCount * 2.5 + (safeMs / 60_000.0) - (st.skipCount * 0.75)
        }

        val sortedTracks = rankedTracks
            .filter { it.playCount > 0 || it.totalMinutes > 0L }
            .ifEmpty { rankedTracks }
            .sortedWith(compareByDescending<RankedTrackStat> { it.playCount }.thenByDescending { it.totalMinutes })
            .take(10)

        val sortedArtists = artistAcc.values
            .sortedByDescending { it.score }
            .take(8)
            .map { b ->
                RankedArtistStat(
                    artist = b.displayName,
                    totalMinutes = msToRoundedMinutes(b.totalMs),
                    trackCount = b.trackIds.size,
                    score = b.score
                )
            }

        val completedEvents = includedEvents.count { it.completed }
        val loyaltyPercent = if (includedEvents.isNotEmpty()) {
            ((completedEvents.toDouble() / includedEvents.size) * 100.0).toInt().coerceIn(0, 100)
        } else if (totalPlays + totalSkips > 0) {
            ((totalPlays.toDouble() / (totalPlays + totalSkips)) * 100.0).toInt().coerceIn(0, 100)
        } else {
            100
        }

        val timeCounts = IntArray(4) // 0=Morning, 1=Afternoon, 2=Evening, 3=Late Night
        val cal = Calendar.getInstance()
        for (ev in includedEvents) {
            cal.timeInMillis = ev.playedAtMs
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            when (hour) {
                in 5..11 -> timeCounts[0]++
                in 12..16 -> timeCounts[1]++
                in 17..21 -> timeCounts[2]++
                else -> timeCounts[3]++
            }
        }
        val peakBucket = timeCounts.indices.maxByOrNull { timeCounts[it] } ?: 2
        val peakTimeWindow = when (peakBucket) {
            0 -> "Morning (5AM–12PM)"
            1 -> "Afternoon (12PM–5PM)"
            2 -> "Evening (5PM–10PM)"
            else -> "Late Night (10PM–4AM)"
        }

        val totalSourceWeight = sourceBuckets.values.sum().coerceAtLeast(1)
        val sourceShares = sourceBuckets.entries
            .sortedByDescending { it.value }
            .map { (src, count) ->
                val label = when (src) {
                    AudioSourceType.JIOSAAVN -> "${src.planetName} 320k"
                    AudioSourceType.YOUTUBE_MUSIC -> src.planetName
                    AudioSourceType.LOCAL -> "${src.planetName} Hi-Fi"
                    AudioSourceType.MONOCHROME -> "${src.planetName} FLAC"
                    AudioSourceType.NAVIDROME -> src.planetName
                    AudioSourceType.PLUGIN -> src.planetName
                }
                SourceShare(label, ((count * 100.0) / totalSourceWeight).toInt().coerceIn(1, 100))
            }

        val (personaTitle, personaDesc) = derivePersona(
            peakBucket = peakBucket,
            loyaltyPercent = loyaltyPercent,
            uniqueArtists = artistAcc.size,
            topSource = sourceBuckets.maxByOrNull { it.value }?.key
        )

        val uniqueTracksCount = includedStats.count { it.playCount > 0 || it.totalListenedMs >= 5_000L }

        return TasteProfileSummary(
            totalMinutesListened = msToRoundedMinutes(totalListenedMs),
            totalListenedSeconds = (totalListenedMs / 1_000L).coerceAtLeast(0L),
            totalPlays = totalPlays,
            uniqueTracksCount = uniqueTracksCount,
            loyaltyPercent = loyaltyPercent,
            peakTimeWindow = peakTimeWindow,
            personaTitle = personaTitle,
            personaDescription = personaDesc,
            topTracks = sortedTracks,
            topArtists = sortedArtists,
            sourceBreakdown = sourceShares
        )
    }

    private fun msToRoundedMinutes(ms: Long): Long =
        if (ms < 30_000L) 0L else (ms + 30_000L) / 60_000L

    private fun derivePersona(
        peakBucket: Int,
        loyaltyPercent: Int,
        uniqueArtists: Int,
        topSource: AudioSourceType?
    ): Pair<String, String> = when {
        topSource == AudioSourceType.LOCAL || topSource == AudioSourceType.MONOCHROME ->
            "Hi-Fi Purist" to "You value lossless local audio and bit-accurate detail over casual compression."
        peakBucket == 3 ->
            "Midnight Voyager" to "Your speakers come alive after 10 PM with deep late-night immersion."
        loyaltyPercent >= 78 && uniqueArtists <= 8 ->
            "Repeat Devotee" to "Once a track locks in, you ride it front-to-back with $loyaltyPercent% full-track completion."
        uniqueArtists >= 12 ->
            "Sonic Nomad" to "Always hunting fresh vibes across genres with $uniqueArtists+ favorite artists in rotation."
        peakBucket == 0 ->
            "Sunrise Selector" to "You set the tone early — crisp morning playlists power your day."
        else ->
            "Studio Curator" to "Balanced energy across artists with $loyaltyPercent% track completion discipline."
    }

    private class MutableArtistBucket(val displayName: String) {
        var totalMs: Long = 0L
        var score: Double = 0.0
        val trackIds = HashSet<String>()
    }
}

@Singleton
class LocalTasteEngine @Inject constructor(
    private val statsDao: StatsDao,
    private val trackDao: TrackDao
) {
    val tasteSummary: Flow<TasteProfileSummary> = combine(
        trackDao.observeAllRecent(400),
        statsDao.observeAllStats(),
        statsDao.observeRecentEvents(sinceMs = 0L, limit = 1_000),
        statsDao.observeExcludedKeys()
    ) { trackEntities, statsEntities, eventEntities, excluded ->
        LocalTasteAnalyzer.analyze(
            tracks = trackEntities.map { it.toDomain() },
            stats = statsEntities,
            events = eventEntities,
            excludedKeys = excluded.toSet()
        )
    }

    val exclusions: Flow<List<ExclusionEntity>> = statsDao.observeExclusions()

    suspend fun getCurrentSummary(): TasteProfileSummary = tasteSummary.first()

    suspend fun excludeTrack(track: Track, reason: String = "Hidden by user") {
        statsDao.excludeTrack(
            ExclusionEntity(
                normalizedKey = track.normalizedKey,
                reason = reason
            )
        )
    }

    suspend fun unexclude(normalizedKey: String) {
        statsDao.removeExclusion(normalizedKey)
    }
}
