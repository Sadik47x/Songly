package com.songly.music.lyrics

import com.songly.music.core.database.dao.LyricsDao
import com.songly.music.core.database.entity.LyricsCacheEntity
import com.songly.music.core.model.LyricsDocument
import com.songly.music.core.model.Track
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber

data class LyricsState(
    val document: LyricsDocument? = null,
    val offsetMs: Long = 0L,
    val isLoading: Boolean = false,
    val isTranslating: Boolean = false,
    val error: String? = null
)

/**
 * Orchestrates offline Room caching + multi-provider lyrics racing + per-song sync offsets.
 */
@Singleton
class LyricsRepository @Inject constructor(
    private val providers: Set<@JvmSuppressWildcards LyricsProvider>,
    private val lyricsDao: LyricsDao,
    private val translator: LyricsTranslator,
    private val json: Json
) {
    private val sortedProviders: List<LyricsProvider> by lazy {
        providers.sortedBy { it.priority }
    }

    suspend fun getLyrics(track: Track, forceRefresh: Boolean = false): LyricsState {
        val cached = lyricsDao.getByTrackId(track.id)
        val savedOffset = cached?.offsetMs ?: 0L

        if (!forceRefresh && cached != null) {
            val doc = runCatching { json.decodeFromString<LyricsDocument>(cached.rawPayloadJson) }.getOrNull()
            if (doc != null && doc.lines.isNotEmpty()) {
                return LyricsState(document = doc, offsetMs = savedOffset)
            }
        }

        // Race Tier 1 (Unison, BetterLyrics, LrcLib) in parallel with strict 4.5s timeout
        val tier1Providers = sortedProviders.filter { it.priority <= 3 }
        val tier1Results = coroutineScope {
            tier1Providers.map { provider ->
                async {
                    withTimeoutOrNull(4_500L) {
                        runCatching { provider.fetch(track) }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }

        var best = pickBestDocument(tier1Results)

        // Fallback to Tier 2 (SimpMusic, KuGou) if Tier 1 had nothing or only plain unsynced lyrics
        if (best == null || !best.isSynced) {
            val tier2Providers = sortedProviders.filter { it.priority > 3 }
            val tier2Results = coroutineScope {
                tier2Providers.map { provider ->
                    async {
                        withTimeoutOrNull(4_500L) {
                            runCatching { provider.fetch(track) }.getOrNull()
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            best = pickBestDocument(tier1Results + tier2Results)
        }

        if (best == null) {
            return LyricsState(
                document = null,
                offsetMs = savedOffset,
                error = "Lyrics unavailable for \"${track.title}\""
            )
        }

        cacheDocument(best, savedOffset)
        return LyricsState(document = best, offsetMs = savedOffset)
    }

    suspend fun updateOffset(trackId: String, offsetMs: Long) {
        val clamped = offsetMs.coerceIn(-10_000L, 10_000L)
        val existing = lyricsDao.getByTrackId(trackId)
        if (existing != null) {
            lyricsDao.updateOffset(trackId, clamped)
        }
    }

    suspend fun translate(document: LyricsDocument, targetLang: String): Result<LyricsDocument> {
        val result = translator.translate(document, targetLang)
        result.onSuccess { translatedDoc ->
            val existing = lyricsDao.getByTrackId(document.trackId)
            cacheDocument(translatedDoc, existing?.offsetMs ?: 0L)
        }
        return result
    }

    private suspend fun cacheDocument(doc: LyricsDocument, offsetMs: Long) {
        runCatching {
            lyricsDao.upsert(
                LyricsCacheEntity(
                    trackId = doc.trackId,
                    providerName = doc.providerName,
                    isSynced = doc.isSynced,
                    rawPayloadJson = json.encodeToString(doc),
                    offsetMs = offsetMs,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }.onFailure { Timber.w(it, "Failed caching lyrics") }
    }

    private fun pickBestDocument(docs: List<LyricsDocument>): LyricsDocument? {
        if (docs.isEmpty()) return null
        return docs.maxByOrNull { doc ->
            val hasWordSync = doc.lines.any { it.words.isNotEmpty() }
            when {
                hasWordSync -> 3_000 + doc.lines.size
                doc.isSynced -> 2_000 + doc.lines.size
                else -> 1_000 + doc.lines.size
            }
        }
    }
}
