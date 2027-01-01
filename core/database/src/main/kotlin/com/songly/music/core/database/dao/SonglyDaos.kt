package com.songly.music.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.songly.music.core.database.entity.DownloadEntity
import com.songly.music.core.database.entity.ExclusionEntity
import com.songly.music.core.database.entity.LyricsCacheEntity
import com.songly.music.core.database.entity.PlayEventEntity
import com.songly.music.core.database.entity.PlaylistEntity
import com.songly.music.core.database.entity.PlaylistTrackCrossRef
import com.songly.music.core.database.entity.TrackEntity
import com.songly.music.core.database.entity.TrackStatsEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    // Use @Upsert (ON CONFLICT DO UPDATE) instead of REPLACE; REPLACE deletes rows first,
    // which cascades ON DELETE CASCADE and wipes playlist_tracks entries on playback/like.
    @Upsert
    suspend fun upsertAll(tracks: List<TrackEntity>)

    @Upsert
    suspend fun upsert(track: TrackEntity)

    @Query("SELECT * FROM tracks WHERE sourceType = :sourceType ORDER BY title COLLATE NOCASE ASC")
    fun observeBySource(sourceType: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isLiked = 1 ORDER BY addedAtMs DESC")
    fun observeLiked(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY addedAtMs DESC LIMIT :limit")
    fun observeAllRecent(limit: Int = 200): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getById(trackId: String): TrackEntity?

    @Query("UPDATE tracks SET isLiked = :liked WHERE id = :trackId")
    suspend fun setLiked(trackId: String, liked: Boolean)

    @Query(
        "SELECT * FROM tracks WHERE title LIKE '%' || :query || '%' OR artist LIKE '%' || :query || '%' OR album LIKE '%' || :query || '%' LIMIT :limit"
    )
    suspend fun search(query: String, limit: Int = 50): List<TrackEntity>
}

@Dao
interface PlaylistDao {
    @Upsert
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTrackToPlaylist(ref: PlaylistTrackCrossRef)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String)

    @Query("UPDATE playlists SET name = :newName WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: String, newName: String)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Query("SELECT * FROM playlists ORDER BY createdAtMs DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playlist_tracks pt ON pt.trackId = t.id
        WHERE pt.playlistId = :playlistId
        ORDER BY pt.position ASC, pt.addedAtMs ASC
        """
    )
    fun observePlaylistTracks(playlistId: String): Flow<List<TrackEntity>>

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun nextPosition(playlistId: String): Int
}

@Dao
interface StatsDao {
    @Insert
    suspend fun insertEvent(event: PlayEventEntity)

    @Query("SELECT * FROM track_stats WHERE normalizedKey = :key LIMIT 1")
    suspend fun getStats(key: String): TrackStatsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStats(stats: TrackStatsEntity)

    @Transaction
    suspend fun recordListen(
        trackId: String,
        normalizedKey: String,
        listenedMs: Long,
        completed: Boolean,
        wasSkipped: Boolean
    ) {
        val now = System.currentTimeMillis()
        insertEvent(
            PlayEventEntity(
                trackId = trackId,
                playedAtMs = now,
                listenedMs = listenedMs,
                completed = completed
            )
        )
        val countedPlay = if (completed || listenedMs >= 25_000L) 1 else 0
        val existing = getStats(normalizedKey)
        val updated = if (existing == null) {
            TrackStatsEntity(
                normalizedKey = normalizedKey,
                trackId = trackId,
                playCount = countedPlay,
                skipCount = if (wasSkipped) 1 else 0,
                totalListenedMs = listenedMs.coerceAtLeast(0L),
                lastPlayedAtMs = now
            )
        } else {
            existing.copy(
                trackId = trackId,
                playCount = existing.playCount + countedPlay,
                skipCount = existing.skipCount + if (wasSkipped) 1 else 0,
                totalListenedMs = existing.totalListenedMs + listenedMs.coerceAtLeast(0L),
                lastPlayedAtMs = now
            )
        }
        upsertStats(updated)
    }

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN play_events pe ON pe.trackId = t.id
        GROUP BY t.id
        ORDER BY MAX(pe.playedAtMs) DESC
        LIMIT :limit
        """
    )
    fun observeRecentlyPlayed(limit: Int = 30): Flow<List<TrackEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun excludeTrack(exclusion: ExclusionEntity)

    @Query("SELECT normalizedKey FROM recommendation_exclusions")
    fun observeExcludedKeys(): Flow<List<String>>

    @Query("SELECT * FROM recommendation_exclusions ORDER BY createdAtMs DESC")
    fun observeExclusions(): Flow<List<ExclusionEntity>>

    @Query("DELETE FROM recommendation_exclusions WHERE normalizedKey = :normalizedKey")
    suspend fun removeExclusion(normalizedKey: String)

    @Query("SELECT * FROM track_stats ORDER BY totalListenedMs DESC")
    fun observeAllStats(): Flow<List<TrackStatsEntity>>

    @Query("SELECT * FROM play_events WHERE playedAtMs >= :sinceMs ORDER BY playedAtMs DESC LIMIT :limit")
    fun observeRecentEvents(sinceMs: Long = 0L, limit: Int = 800): Flow<List<PlayEventEntity>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN track_stats ts ON ts.trackId = t.id
        ORDER BY ts.playCount DESC, ts.totalListenedMs DESC
        LIMIT :limit
        """
    )
    fun observeTopPlayedTracks(limit: Int = 20): Flow<List<TrackEntity>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN play_events pe ON pe.trackId = t.id
        WHERE pe.playedAtMs >= :sinceMs
        GROUP BY t.id
        ORDER BY COUNT(pe.eventId) DESC, SUM(pe.listenedMs) DESC
        LIMIT :limit
        """
    )
    fun observeOnRepeatSince(sinceMs: Long, limit: Int = 20): Flow<List<TrackEntity>>
}

@Dao
interface DownloadDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(download: DownloadEntity)

    @Query("SELECT * FROM downloads WHERE trackId = :trackId LIMIT 1")
    suspend fun getById(trackId: String): DownloadEntity?

    @Query("SELECT * FROM downloads ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN downloads d ON d.trackId = t.id
        WHERE d.status = 'COMPLETED'
        ORDER BY d.updatedAtMs DESC
        """
    )
    fun observeCompletedTracks(): Flow<List<TrackEntity>>

    @Query("SELECT COUNT(*) FROM downloads WHERE isAutoDownload = 1 AND status IN ('QUEUED', 'DOWNLOADING', 'COMPLETED')")
    suspend fun countAutoDownloads(): Int

    @Query(
        "SELECT * FROM downloads WHERE isAutoDownload = 1 AND status = 'COMPLETED' ORDER BY updatedAtMs ASC LIMIT 1"
    )
    suspend fun getOldestAutoDownload(): DownloadEntity?

    @Query("DELETE FROM downloads WHERE trackId = :trackId")
    suspend fun deleteById(trackId: String)

    @Query("DELETE FROM downloads")
    suspend fun deleteAll()
}

@Dao
interface LyricsDao {
    @Query("SELECT * FROM lyrics_cache WHERE trackId = :trackId LIMIT 1")
    suspend fun getByTrackId(trackId: String): LyricsCacheEntity?

    @Query("SELECT * FROM lyrics_cache WHERE trackId = :trackId LIMIT 1")
    fun observeByTrackId(trackId: String): Flow<LyricsCacheEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: LyricsCacheEntity)

    @Query("UPDATE lyrics_cache SET offsetMs = :offsetMs WHERE trackId = :trackId")
    suspend fun updateOffset(trackId: String, offsetMs: Long)

    @Query("DELETE FROM lyrics_cache WHERE trackId = :trackId")
    suspend fun deleteByTrackId(trackId: String)
}
