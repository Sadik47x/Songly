package com.songly.music.core.model

import kotlinx.serialization.Serializable

/**
 * Origin provider for a playable audio track.
 */
@Serializable
enum class AudioSourceType(val planetName: String, val planetBadge: String) {
    LOCAL("Earth", "EARTH"),
    YOUTUBE_MUSIC("Jupiter", "JUPITER"),
    JIOSAAVN("Mars", "MARS"),
    MONOCHROME("Saturn", "SATURN"),
    NAVIDROME("Neptune", "NEPTUNE"),
    PLUGIN("Mercury", "MERCURY")
}

/**
 * Preferred streaming quality tier selected by the user.
 */
@Serializable
enum class AudioQualityTier(val label: String, val targetBitrateKbps: Int) {
    DATA_SAVER("Data Saver (96 kbps)", 96),
    BALANCED("Balanced (160 kbps)", 160),
    HIGH("High (320 kbps)", 320),
    LOSSLESS("Hi-Res / Auto Best", 1411)
}

/**
 * Immutable domain model representing a track across local files, InnerTube, and plugins.
 */
@Serializable
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val artworkUrl: String? = null,
    val sourceType: AudioSourceType,
    val sourceUri: String,
    val artistId: String? = null,
    val albumId: String? = null,
    val isExplicit: Boolean = false,
    val isLiked: Boolean = false,
    val mimeType: String? = null,
    val bitrateKbps: Int? = null
) {
    /**
     * Normalized matching key for deduplication and taste scoring across sources.
     */
    val normalizedKey: String
        get() = "${title.trim().lowercase()}|${artist.trim().lowercase()}"

    val formattedDuration: String
        get() {
            if (durationMs <= 0L) return "0:00"
            val totalSeconds = durationMs / 1000L
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return "$minutes:${seconds.toString().padStart(2, '0')}"
        }
}

/**
 * Resolved audio stream descriptor returned by a [MusicSource].
 */
@Serializable
data class StreamInfo(
    val streamUrl: String,
    val mimeType: String = "audio/mp4",
    val bitrateKbps: Int = 128,
    val sourceName: String = "",
    val qualityLabel: String = "",
    val expiresAtEpochMs: Long = 0L,
    val headers: Map<String, String> = emptyMap()
)

/**
 * Live audio source & codec badge displayed in MiniPlayer and FullPlayer.
 */
@Serializable
data class AudioBadge(
    val sourceName: String,
    val qualityLabel: String,
    val isOffline: Boolean = false
)

/**
 * Status of an offline track download.
 */
@Serializable
enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED
}

/**
 * Immutable snapshot of an offline download entry.
 */
@Serializable
data class DownloadEntry(
    val trackId: String,
    val status: DownloadStatus,
    val progressPercent: Int = 0,
    val localFilePath: String? = null,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val codec: String = "",
    val bitrateKbps: Int = 0,
    val isAutoDownload: Boolean = false,
    val errorMessage: String? = null
)

/**
 * User-configured external extension server endpoint.
 */
@Serializable
data class AddonEndpoint(
    val id: String,
    val name: String,
    val baseUrl: String,
    val enabled: Boolean = true
)

/**
 * Home feed or discovery section containing curated or personalized tracks.
 */
@Serializable
data class HomeSection(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val tracks: List<Track>
)
