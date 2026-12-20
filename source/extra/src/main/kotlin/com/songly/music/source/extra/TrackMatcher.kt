package com.songly.music.source.extra

import kotlin.math.abs

/**
 * Shared cross-source track matching utilities preventing wrong covers, previews, or remixes.
 */
object TrackMatcher {

    private val noiseParenRegex = Regex(
        "\\([^)]*(?:official|audio|video|lyric|visualizer|hd|4k|8k|explicit|remaster|feat\\.|ft\\.|from\\s+\"|full\\s+song)[^)]*\\)",
        RegexOption.IGNORE_CASE
    )
    private val noiseBracketRegex = Regex(
        "\\[[^\\]]*(?:official|audio|video|lyric|visualizer|hd|4k|8k|explicit|remaster|feat\\.|ft\\.)[^\\]]*]",
        RegexOption.IGNORE_CASE
    )
    private val trailingChannelRegex = Regex("\\s*\\|.*$")
    private val trailingFromMovieRegex = Regex("\\s*-\\s*From\\s+\"?[^\"]+\"?$", RegexOption.IGNORE_CASE)
    private val nonWordRegex = Regex("[^\\p{L}\\p{N}\\s]")

    fun normalizeTitle(raw: String): String =
        raw.replace(trailingChannelRegex, " ")
            .replace(trailingFromMovieRegex, " ")
            .replace(noiseParenRegex, " ")
            .replace(noiseBracketRegex, " ")
            .replace(nonWordRegex, " ")
            .lowercase()
            .replace(Regex("\\s+"), " ")
            .trim()

    fun primaryArtist(raw: String): String {
        val cleaned = normalizeArtist(raw)
        return raw.split(",", "&", " feat.", " ft.", " x ", ignoreCase = true)
            .firstOrNull()
            ?.let(::normalizeArtist)
            ?.takeIf { it.isNotBlank() }
            ?: cleaned
    }

    fun normalizeArtist(raw: String): String =
        raw.replace(" - Topic", "", ignoreCase = true)
            .replace(nonWordRegex, " ")
            .lowercase()
            .replace(Regex("\\s+"), " ")
            .trim()

    /**
     * Returns match score in 0.0..1.0, or null if candidate fails duration/title sanity gates.
     */
    fun scoreCandidate(
        targetTitle: String,
        targetArtist: String,
        targetDurationMs: Long,
        candidateTitle: String,
        candidateArtist: String,
        candidateDurationMs: Long
    ): Double? {
        if (targetDurationMs > 25_000L && candidateDurationMs > 0L) {
            if (abs(candidateDurationMs - targetDurationMs) > 15_000L) {
                return null
            }
        }
        val tTokens = normalizeTitle(targetTitle).split(" ").filter { it.length > 1 }.toSet()
        val cTokens = normalizeTitle(candidateTitle).split(" ").filter { it.length > 1 }.toSet()
        if (tTokens.isEmpty() || cTokens.isEmpty()) return null

        val titleOverlap = tTokens.intersect(cTokens).size.toDouble() / tTokens.size.toDouble()
        if (titleOverlap < 0.55) return null

        val aTarget = normalizeArtist(targetArtist).split(" ").filter { it.length > 1 }.toSet()
        val aCand = normalizeArtist(candidateArtist).split(" ").filter { it.length > 1 }.toSet()
        val artistOverlap = if (aTarget.isEmpty() || aCand.isEmpty()) {
            0.5
        } else {
            aTarget.intersect(aCand).size.toDouble() / aTarget.size.toDouble()
        }
        if (aTarget.isNotEmpty() && aCand.isNotEmpty() && artistOverlap == 0.0) {
            return null
        }

        val durationBonus = if (targetDurationMs > 0L && candidateDurationMs > 0L) {
            val deltaSec = abs(candidateDurationMs - targetDurationMs) / 1000.0
            (1.0 - (deltaSec / 15.0)).coerceIn(0.0, 1.0) * 0.2
        } else {
            0.1
        }
        return (titleOverlap * 0.5 + artistOverlap * 0.3 + durationBonus).coerceIn(0.0, 1.0)
    }
}
