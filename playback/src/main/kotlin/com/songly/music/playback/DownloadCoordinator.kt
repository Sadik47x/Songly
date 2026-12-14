package com.songly.music.playback

import android.content.Context
import com.songly.music.core.database.SonglySettings
import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.database.dao.DownloadDao
import com.songly.music.core.database.dao.TrackDao
import com.songly.music.core.database.entity.DownloadEntity
import com.songly.music.core.database.entity.toDomain
import com.songly.music.core.database.entity.toEntity
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.DownloadEntry
import com.songly.music.core.model.DownloadStatus
import com.songly.music.core.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/**
 * Manages offline audio downloads using [UniversalPlaybackResolver] so downloaded tracks
 * capture the highest available quality (FLAC / 320 kbps AAC / YouTube audio).
 */
@Singleton
class DownloadCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadDao: DownloadDao,
    private val trackDao: TrackDao,
    private val resolver: UniversalPlaybackResolver,
    private val httpClient: OkHttpClient,
    private val prefs: UserPreferencesRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(2)
    private val downloadDir: File by lazy {
        File(context.filesDir, "downloads").apply { mkdirs() }
    }

    val downloadsByTrackId: StateFlow<Map<String, DownloadEntry>> = downloadDao.observeAll()
        .map { list -> list.associate { it.trackId to it.toDomain() } }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val completedTracks: Flow<List<Track>> = downloadDao.observeCompletedTracks()
        .map { list -> list.map { it.toDomain() } }

    fun enqueueDownload(track: Track, isAutoDownload: Boolean = false) {
        if (track.sourceType == AudioSourceType.LOCAL) return
        scope.launch {
            val existing = downloadDao.getById(track.id)
            if (existing?.status == DownloadStatus.COMPLETED.name &&
                existing.localFilePath?.let(::File)?.exists() == true
            ) {
                return@launch
            }
            if (existing?.status == DownloadStatus.DOWNLOADING.name ||
                existing?.status == DownloadStatus.QUEUED.name
            ) {
                return@launch
            }

            if (isAutoDownload) {
                enforceAutoDownloadCap()
            }

            trackDao.upsert(track.toEntity())
            downloadDao.upsert(
                DownloadEntity(
                    trackId = track.id,
                    status = DownloadStatus.QUEUED.name,
                    progressPercent = 0,
                    isAutoDownload = isAutoDownload
                )
            )

            semaphore.withPermit {
                performDownload(track, isAutoDownload)
            }
        }
    }

    fun removeDownload(trackId: String) {
        scope.launch {
            downloadDao.getById(trackId)?.localFilePath?.let { path ->
                runCatching { File(path).delete() }
            }
            downloadDao.deleteById(trackId)
        }
    }

    fun clearAllDownloads() {
        scope.launch {
            downloadDir.listFiles()?.forEach { runCatching { it.delete() } }
            downloadDao.deleteAll()
        }
    }

    fun getDownloadedBytesTotal(): Long =
        downloadDir.listFiles()?.sumOf { it.length() } ?: 0L

    private suspend fun enforceAutoDownloadCap() {
        val settings = runCatching { prefs.settings.first() }.getOrDefault(SonglySettings())
        val cap = settings.autoDownloadCap
        if (cap <= 0) return
        while (downloadDao.countAutoDownloads() >= cap) {
            val oldest = downloadDao.getOldestAutoDownload() ?: break
            oldest.localFilePath?.let { runCatching { File(it).delete() } }
            downloadDao.deleteById(oldest.trackId)
        }
    }

    private suspend fun performDownload(track: Track, isAutoDownload: Boolean) {
        try {
            val resolved = resolver.resolve(track, bypassCache = true).getOrThrow()
            val stream = resolved.streamInfo
            if (stream.streamUrl.startsWith("file:") || stream.streamUrl.startsWith("content:")) {
                return
            }

            val ext = when {
                stream.mimeType.contains("flac", true) -> "flac"
                stream.mimeType.contains("webm", true) -> "webm"
                stream.mimeType.contains("mpeg", true) -> "mp3"
                else -> "m4a"
            }
            val codecLabel = when (ext) {
                "flac" -> "FLAC"
                "webm" -> "OPUS"
                "mp3" -> "MP3"
                else -> "AAC"
            }

            val safeName = track.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val tempFile = File(downloadDir, "$safeName.$ext.part").apply { if (exists()) delete() }
            val targetFile = File(downloadDir, "$safeName.$ext")

            downloadDao.upsert(
                DownloadEntity(
                    trackId = track.id,
                    status = DownloadStatus.DOWNLOADING.name,
                    progressPercent = 0,
                    codec = codecLabel,
                    bitrateKbps = stream.bitrateKbps,
                    isAutoDownload = isAutoDownload
                )
            )

            val clen = ChunkedStreamDataSource.extractClen(stream.streamUrl)?.takeIf { it > 0L }
            if (clen != null) {
                downloadChunked(
                    trackId = track.id,
                    streamUrl = stream.streamUrl,
                    headers = stream.headers,
                    totalBytes = clen,
                    tempFile = tempFile,
                    codecLabel = codecLabel,
                    bitrateKbps = stream.bitrateKbps,
                    isAutoDownload = isAutoDownload
                )
            } else {
                downloadDirect(
                    trackId = track.id,
                    streamUrl = stream.streamUrl,
                    headers = stream.headers,
                    tempFile = tempFile,
                    codecLabel = codecLabel,
                    bitrateKbps = stream.bitrateKbps,
                    isAutoDownload = isAutoDownload
                )
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            downloadDao.upsert(
                DownloadEntity(
                    trackId = track.id,
                    status = DownloadStatus.COMPLETED.name,
                    progressPercent = 100,
                    localFilePath = targetFile.absolutePath,
                    bytesDownloaded = targetFile.length(),
                    totalBytes = targetFile.length(),
                    codec = codecLabel,
                    bitrateKbps = stream.bitrateKbps,
                    isAutoDownload = isAutoDownload
                )
            )
        } catch (t: Throwable) {
            Timber.e(t, "Offline download failed for ${track.id}")
            val safeName = track.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            downloadDir.listFiles { _, name -> name.startsWith("$safeName.") && name.endsWith(".part") }
                ?.forEach { runCatching { it.delete() } }
            downloadDao.upsert(
                DownloadEntity(
                    trackId = track.id,
                    status = DownloadStatus.FAILED.name,
                    progressPercent = 0,
                    isAutoDownload = isAutoDownload,
                    errorMessage = t.message ?: "Download failed"
                )
            )
        }
    }

    private suspend fun downloadChunked(
        trackId: String,
        streamUrl: String,
        headers: Map<String, String>,
        totalBytes: Long,
        tempFile: File,
        codecLabel: String,
        bitrateKbps: Int,
        isAutoDownload: Boolean
    ) {
        val chunks = ChunkedStreamDataSource.planChunkOffsets(
            totalBytes = totalBytes,
            startPosition = 0L,
            requestedLength = -1L,
            chunkBytes = ChunkedStreamDataSource.DEFAULT_CHUNK_BYTES
        )
        var downloaded = 0L
        var lastReportedPct = -1
        FileOutputStream(tempFile).use { output ->
            for ((offset, len) in chunks) {
                val endByte = offset + len - 1L
                var attempt = 0
                var writtenForChunk = 0L
                while (true) {
                    val rangeStart = offset + writtenForChunk
                    if (rangeStart > endByte) break
                    val reqBuilder = Request.Builder()
                        .url(streamUrl)
                        .header("Range", "bytes=$rangeStart-$endByte")
                    headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                    try {
                        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                            if (!resp.isSuccessful) error("Download HTTP ${resp.code}")
                            val body = resp.body ?: error("Empty response body")
                            val delta = copyStreamWithProgress(
                                input = body.byteStream(),
                                output = output,
                                baseDownloaded = downloaded,
                                totalBytes = totalBytes,
                                lastReportedPct = lastReportedPct
                            ) { nextDownloaded, nextPct ->
                                lastReportedPct = nextPct
                                updateProgress(trackId, nextPct, nextDownloaded, totalBytes, codecLabel, bitrateKbps, isAutoDownload)
                            }
                            writtenForChunk += delta
                            downloaded += delta
                        }
                        break
                    } catch (e: Throwable) {
                        attempt += 1
                        if (attempt >= 2) throw e
                    }
                }
            }
        }
    }

    private suspend fun downloadDirect(
        trackId: String,
        streamUrl: String,
        headers: Map<String, String>,
        tempFile: File,
        codecLabel: String,
        bitrateKbps: Int,
        isAutoDownload: Boolean
    ) {
        val reqBuilder = Request.Builder().url(streamUrl)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("Download HTTP ${resp.code}")
            val body = resp.body ?: error("Empty response body")
            val totalBytes = body.contentLength()
            var lastReportedPct = -1
            FileOutputStream(tempFile).use { output ->
                copyStreamWithProgress(
                    input = body.byteStream(),
                    output = output,
                    baseDownloaded = 0L,
                    totalBytes = totalBytes,
                    lastReportedPct = lastReportedPct
                ) { nextDownloaded, nextPct ->
                    lastReportedPct = nextPct
                    updateProgress(trackId, nextPct, nextDownloaded, totalBytes, codecLabel, bitrateKbps, isAutoDownload)
                }
            }
        }
    }

    private suspend inline fun copyStreamWithProgress(
        input: java.io.InputStream,
        output: FileOutputStream,
        baseDownloaded: Long,
        totalBytes: Long,
        lastReportedPct: Int,
        onProgress: suspend (downloadedBytes: Long, pct: Int) -> Unit
    ): Long {
        val buffer = ByteArray(16 * 1024)
        var copied = 0L
        var lastPct = lastReportedPct
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
            copied += read
            val currentTotal = baseDownloaded + copied
            val pct = if (totalBytes > 0L) {
                ((currentTotal * 100L) / totalBytes).toInt().coerceIn(0, 99)
            } else {
                0
            }
            if (pct >= lastPct + 5) {
                lastPct = pct
                onProgress(currentTotal, pct)
            }
        }
        return copied
    }

    private suspend fun updateProgress(
        trackId: String,
        pct: Int,
        downloaded: Long,
        totalBytes: Long,
        codecLabel: String,
        bitrateKbps: Int,
        isAutoDownload: Boolean
    ) {
        downloadDao.upsert(
            DownloadEntity(
                trackId = trackId,
                status = DownloadStatus.DOWNLOADING.name,
                progressPercent = pct,
                bytesDownloaded = downloaded,
                totalBytes = totalBytes,
                codec = codecLabel,
                bitrateKbps = bitrateKbps,
                isAutoDownload = isAutoDownload
            )
        )
    }
}
