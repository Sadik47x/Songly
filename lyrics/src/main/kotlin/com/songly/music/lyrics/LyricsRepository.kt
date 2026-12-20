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
    val alternatives: List<LyricsDocument> = emptyList(),
    val manualSearchResults: List<LyricsDocument> = emptyList(),
    val isSearchingManual: Boolean = false,
    val showRomanized: Boolean = false,
    val largeText: Boolean = false,
    val offsetMs: Long = 0L,
    val isLoading: Boolean = false,
    val isTranslating: Boolean = false,
    val error: String? = null
)

/**
 * Orchestrates offline Room caching, multi-provider lyrics racing, alternative source switching,
 * manual search fallback, and per-song sync offsets.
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
                return LyricsState(document = doc, alternatives = listOf(doc), offsetMs = savedOffset)
            }
        }

        // Batch 1 (priority <= 5): Unison, BetterLyrics, YouLyPlus, LrcLib, YouTube Official, Paxsenix
        val batch1Providers = sortedProviders.filter { it.priority <= 5 }
        val batch1Results = coroutineScope {
            batch1Providers.map { provider ->
                async {
                    withTimeoutOrNull(4_800L) {
                        runCatching { provider.fetch(track) }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }

        val combined = mutableListOf<LyricsDocument>().apply { addAll(batch1Results) }

        // Fallback Batch 2 (SimpMusic, YouTube Captions, KuGou) when Batch 1 lacked synced lyrics
        if (combined.none { it.isSynced }) {
            val batch2Providers = sortedProviders.filter { it.priority > 5 }
            val batch2Results = coroutineScope {
                batch2Providers.map { provider ->
                    async {
                        withTimeoutOrNull(4_500L) {
                            runCatching { provider.fetch(track) }.getOrNull()
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            combined += batch2Results
        }

        val ranked = rankDocuments(combined)
        val best = ranked.firstOrNull()

        if (best == null) {
            return LyricsState(
                document = null,
                alternatives = emptyList(),
                offsetMs = savedOffset,
                error = "Lyrics unavailable for \"${track.title}\""
            )
        }

        cacheDocument(best, savedOffset)
        return LyricsState(document = best, alternatives = ranked, offsetMs = savedOffset)
    }

    suspend fun fetchAllSources(track: Track): List<LyricsDocument> = coroutineScope {
        val docs = sortedProviders.map { provider ->
            async {
                withTimeoutOrNull(5_000L) {
                    runCatching { provider.fetch(track) }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
        rankDocuments(docs)
    }

    suspend fun searchManual(trackId: String, title: String, artist: String): List<LyricsDocument> =
        coroutineScope {
            val docs = sortedProviders.map { provider ->
                async {
                    withTimeoutOrNull(5_500L) {
                        runCatching { provider.searchManual(title, artist, trackId) }.getOrDefault(emptyList())
                    } ?: emptyList()
                }
            }.awaitAll().flatten()
            rankDocuments(docs)
        }

    suspend fun selectAlternative(doc: LyricsDocument) {
        val existing = lyricsDao.getByTrackId(doc.trackId)
        cacheDocument(doc, existing?.offsetMs ?: 0L)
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

    suspend fun romanize(document: LyricsDocument): Result<LyricsDocument> {
        val result = translator.romanize(document)
        result.onSuccess { romanizedDoc ->
            val existing = lyricsDao.getByTrackId(document.trackId)
            cacheDocument(romanizedDoc, existing?.offsetMs ?: 0L)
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

    private fun rankDocuments(docs: List<LyricsDocument>): List<LyricsDocument> {
        return docs
            .filter { it.lines.isNotEmpty() }
            .distinctBy { "${it.providerName}|${it.isSynced}|${it.lines.size}" }
            .sortedByDescending { doc ->
                val hasWordSync = doc.lines.any { it.words.isNotEmpty() }
                when {
                    hasWordSync -> 30_000 + doc.lines.size
                    doc.isSynced -> 20_000 + doc.lines.size
                    else -> 10_000 + doc.lines.size
                }
            }
    }
}
