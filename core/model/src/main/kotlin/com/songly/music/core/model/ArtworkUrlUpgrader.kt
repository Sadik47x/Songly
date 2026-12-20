package com.songly.music.core.model

/**
 * Rewrites music CDN thumbnail URLs to high-resolution album artwork and provides
 * deterministic fallback candidates for YouTube `i.ytimg.com` thumbnails where `maxresdefault`
 * does not exist (HTTP 404).
 */
object ArtworkUrlUpgrader {

    private val GOOGLE_SIZE_REGEX = Regex("=(?:w\\d+(?:-h\\d+)?|s\\d+)(?:-[a-zA-Z0-9_]+)*$")
    private val MZSTATIC_SIZE_REGEX = Regex("/\\d+x\\d+(?:bb|cc|bf)?\\.(jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE)
    private val SAAVN_SIZE_REGEX = Regex("_(?:50|150)x(?:50|150)\\.")
    private val YTIMG_PATH_REGEX = Regex("^(https?://(?:i\\d*\\.ytimg|img\\.youtube)\\.com/vi/[^/]+/)([^/?#]+)(\\.(?:jpg|webp))(.*)$", RegexOption.IGNORE_CASE)
    private val GOOGLE_CDN_HOSTS = setOf(
        "lh3.googleusercontent.com",
        "lh4.googleusercontent.com",
        "lh5.googleusercontent.com",
        "yt3.ggpht.com",
        "yt3.googleusercontent.com"
    )
    private val YTIMG_FALLBACK_VARIANTS = listOf("maxresdefault", "hq720", "sddefault", "hqdefault")

    fun upgrade(rawUrl: String?, targetPx: Int = 1200): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotBlank() } ?: return rawUrl
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return trimmed

        val qIdx = trimmed.indexOf('?')
        val base = if (qIdx >= 0) trimmed.substring(0, qIdx) else trimmed
        val query = if (qIdx >= 0) trimmed.substring(qIdx) else ""
        val host = extractHost(base)

        if (host in GOOGLE_CDN_HOSTS) {
            val cleaned = base.replace(GOOGLE_SIZE_REGEX, "")
            return "$cleaned=w${targetPx}-h${targetPx}-l95-rj$query"
        }

        if (host.endsWith("mzstatic.com")) {
            val upgraded = base.replace(MZSTATIC_SIZE_REGEX, "/${targetPx}x${targetPx}bb.jpg")
            return "$upgraded$query"
        }

        if (host.contains("saavncdn.com")) {
            return base.replace(SAAVN_SIZE_REGEX, "_500x500.") + query
        }

        val ytMatch = YTIMG_PATH_REGEX.matchEntire(trimmed)
        if (ytMatch != null) {
            val prefix = ytMatch.groupValues[1]
            val variant = ytMatch.groupValues[2].lowercase()
            val tail = ytMatch.groupValues[4]
            if (variant in setOf("default", "mqdefault", "hqdefault", "sddefault", "hq720", "maxresdefault")) {
                return "${prefix}maxresdefault.jpg$tail"
            }
        }

        return trimmed
    }

    /**
     * Returns fallback `i.ytimg.com` variants in descending quality when the current URL 404s.
     */
    fun ytimgFallbackChain(rawUrl: String?): List<String> {
        val url = rawUrl?.trim().orEmpty()
        val ytMatch = YTIMG_PATH_REGEX.matchEntire(url) ?: return emptyList()
        val prefix = ytMatch.groupValues[1]
        val current = ytMatch.groupValues[2].lowercase()
        val tail = ytMatch.groupValues[4]
        val startIdx = YTIMG_FALLBACK_VARIANTS.indexOf(current)
        if (startIdx < 0) return emptyList()
        return YTIMG_FALLBACK_VARIANTS.drop(startIdx + 1).map { nextVariant ->
            "${prefix}${nextVariant}.jpg$tail"
        }
    }

    /**
     * Candidate URLs in order of preference (upgraded first, followed by graceful fallbacks).
     */
    fun candidateUrls(rawUrl: String?, targetPx: Int = 1200): List<String> {
        val upgraded = upgrade(rawUrl, targetPx) ?: return emptyList()
        val out = linkedSetOf(upgraded)
        out += ytimgFallbackChain(upgraded)
        rawUrl?.trim()?.takeIf { it.isNotBlank() }?.let { out += it }
        return out.toList()
    }

    private fun extractHost(url: String): String {
        val afterScheme = url.substringAfter("://", "")
        val authority = afterScheme.substringBefore('/').substringBefore(':')
        return authority.lowercase()
    }
}
