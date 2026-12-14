package com.songly.music.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track

/**
 * Converts between domain [Track] and Media3 [MediaItem] preserving source metadata in extras.
 */
object MediaItemMapper {

    private const val EXTRA_SOURCE_TYPE = "songly_source_type"
    private const val EXTRA_SOURCE_URI = "songly_source_uri"
    private const val EXTRA_ARTWORK_URL = "songly_artwork_url"
    private const val EXTRA_DURATION_MS = "songly_duration_ms"

    fun toMediaItem(track: Track): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_SOURCE_TYPE, track.sourceType.name)
            putString(EXTRA_SOURCE_URI, track.sourceUri)
            putString(EXTRA_ARTWORK_URL, track.artworkUrl)
            putLong(EXTRA_DURATION_MS, track.durationMs)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album.ifBlank { null })
            .setArtworkUri(track.artworkUrl?.let(Uri::parse))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(track.sourceUri)
            .setMediaMetadata(metadata)
            .build()
    }

    fun toTrack(item: MediaItem): Track {
        val meta = item.mediaMetadata
        val extras = meta.extras
        val sourceType = extras?.getString(EXTRA_SOURCE_TYPE)?.let {
            runCatching { AudioSourceType.valueOf(it) }.getOrNull()
        } ?: when {
            item.mediaId.startsWith("yt_") -> AudioSourceType.YOUTUBE_MUSIC
            item.mediaId.startsWith("saavn_") -> AudioSourceType.JIOSAAVN
            item.mediaId.startsWith("mono_") -> AudioSourceType.MONOCHROME
            item.mediaId.startsWith("navi_") -> AudioSourceType.NAVIDROME
            item.mediaId.startsWith("ext_") -> AudioSourceType.PLUGIN
            else -> AudioSourceType.LOCAL
        }
        val sourceUri = extras?.getString(EXTRA_SOURCE_URI)
            ?: item.localConfiguration?.uri?.toString()
            ?: item.mediaId

        return Track(
            id = item.mediaId,
            title = meta.title?.toString().orEmpty().ifBlank { "Unknown Track" },
            artist = meta.artist?.toString().orEmpty().ifBlank { "Unknown Artist" },
            album = meta.albumTitle?.toString().orEmpty(),
            durationMs = extras?.getLong(EXTRA_DURATION_MS) ?: 0L,
            artworkUrl = extras?.getString(EXTRA_ARTWORK_URL) ?: meta.artworkUri?.toString(),
            sourceType = sourceType,
            sourceUri = sourceUri
        )
    }
}
