package com.songly.music.playback

import com.songly.music.core.model.Track

/**
 * Cleans and ranks similar-genre radio suggestions so Search/Up-Next mixes avoid low-value
 * spam edits (slowed/reverb, 8D, karaoke, ringtones, full-album jukeboxes) unless the seed
 * track intentionally belongs to that style.
 */
object RadioTrackFilter {

    private val VIEW_LIKE_METADATA_REGEX =
        Regex("""(?i)\b\d+(?:\.\d+)?[KMB]?\s*(views?|likes?|subscribers?|plays?)\b""")

    private val DURATION_TOKEN_REGEX = Regex("""^\d{1,2}:\d{2}(?::\d{2})?$""")

    private val STYLE_MODIFIERS = listOf(
        "slowed",
        "reverb",
        "8d audio",
        "8d ",
        "sped up",
        "nightcore",
        "karaoke",
        "instrumental",
        "mashup",
        "lofi",
        "lo-fi"
    )

    private val HARD_NOISE_MARKERS = listOf(
        "ringtone",
        "whatsapp status",
        "full jukebox",
        "audio jukebox",
        "video jukebox",
        "nonstop jukebox",
        "full album",
        "#shorts",
        "reaction",
        "interview",
        "making of",
        "behind the scenes",
        "official trailer",
        "official teaser"
    )

    fun cleanTrackMetadata(track: Track): Track {
        val cleanedArtist = track.artist
            .split(" • ", " · ")
            .map { it.trim() }
            .filter { segment ->
                segment.isNotBlank() &&
                    !VIEW_LIKE_METADATA_REGEX.containsMatchIn(segment) &&
                    !DURATION_TOKEN_REGEX.matches(segment)
            }
            .joinToString(", ")
            .ifBlank { track.artist.trim() }

        return if (cleanedArtist == track.artist) track else track.copy(artist = cleanedArtist)
    }

    fun filterCandidates(
        seed: Track,
        candidates: List<Track>,
        existingTracks: List<Track> = emptyList(),
        excludedKeys: Set<String> = emptySet(),
        minimumPreferredCount: Int = 5
    ): List<Track> {
        if (candidates.isEmpty()) return emptyList()

        val seedTitleLower = seed.title.lowercase()
        val seenIds = HashSet<String>(existingTracks.size + 1).apply {
            add(seed.id)
            existingTracks.forEach { add(it.id) }
        }
        val seenKeys = HashSet<String>(existingTracks.size + 1).apply {
            add(seed.normalizedKey)
            existingTracks.forEach { add(it.normalizedKey) }
        }

        val preferred = ArrayList<Track>(candidates.size)
        val softFallback = ArrayList<Track>()

        for (raw in candidates) {
            val clean = cleanTrackMetadata(raw)
            if (clean.title.isBlank()) continue
            val key = clean.normalizedKey
            if (key in excludedKeys || clean.id in seenIds || key in seenKeys) continue
            seenIds.add(clean.id)
            seenKeys.add(key)

            val lowerTitle = clean.title.lowercase()
            if (HARD_NOISE_MARKERS.any { lowerTitle.contains(it) }) {
                continue
            }

            // Skip absurdly long compilations/podcasts (> 15 min) unless seed itself is long.
            val seedIsLong = seed.durationMs > 900_000L
            if (!seedIsLong && clean.durationMs > 900_000L) {
                continue
            }

            val unwantedModifier = STYLE_MODIFIERS.any { mod ->
                lowerTitle.contains(mod) && !seedTitleLower.contains(mod.trim())
            }
            if (unwantedModifier) {
                softFallback.add(clean)
            } else {
                preferred.add(clean)
            }
        }

        return if (preferred.size >= minimumPreferredCount || softFallback.isEmpty()) {
            preferred
        } else {
            preferred + softFallback
        }
    }
}
