package com.songly.music.source.innertube

import com.songly.music.core.model.AudioQualityTier
import com.songly.music.core.model.StreamInfo
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.StreamInfo as NpStreamInfo
import timber.log.Timber

/**
 * Fallback YouTube stream resolver powered by TeamNewPipe's Extractor (solves live player.js
 * signature ciphers & n-parameter throttling when direct InnerTube clients are blocked on mobile IPs).
 */
@Singleton
class NewPipeStreamResolver @Inject constructor(
    private val httpClient: OkHttpClient
) {
    @Volatile
    private var initialized = false

    private val downloader = object : Downloader() {
        override fun execute(request: Request): Response {
            val method = request.httpMethod()
            val bodyBytes = request.dataToSend()
            val reqBody = when {
                bodyBytes != null -> bodyBytes.toRequestBody()
                method.equals("POST", true) || method.equals("PUT", true) -> ByteArray(0).toRequestBody()
                else -> null
            }
            val builder = okhttp3.Request.Builder()
                .method(method, reqBody)
                .url(request.url())
                .header("User-Agent", WEB_USER_AGENT)

            request.headers().forEach { (headerName, headerValues) ->
                if (headerValues.size > 1) {
                    builder.removeHeader(headerName)
                    headerValues.forEach { builder.addHeader(headerName, it) }
                } else if (headerValues.size == 1) {
                    builder.header(headerName, headerValues[0])
                }
            }

            httpClient.newCall(builder.build()).execute().use { resp ->
                val code = resp.code
                val msg = resp.message
                val headers = resp.headers.toMultimap()
                val latestUrl = resp.request.url.toString()
                val body = resp.body?.string().orEmpty()
                if (code == 429) {
                    throw ReCaptchaException("reCaptcha Challenge requested", latestUrl)
                }
                return Response(code, msg, headers, body, latestUrl)
            }
        }
    }

    @Synchronized
    private fun ensureInit() {
        if (!initialized) {
            NewPipe.init(downloader)
            initialized = true
        }
    }

    suspend fun resolveAudioStreams(
        videoId: String,
        tier: AudioQualityTier
    ): List<Pair<StreamInfo, Long?>> = withContext(Dispatchers.IO) {
        ensureInit()
        runCatching {
            val info = NpStreamInfo.getInfo(
                NewPipe.getService(0),
                "https://www.youtube.com/watch?v=$videoId"
            )
            val expiresAt = System.currentTimeMillis() + 5L * 3600_000L
            val candidates = info.audioStreams.mapNotNull { stream ->
                val url = stream.content?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                val mime = stream.format?.mimeType?.substringBefore(";")?.takeIf { it.isNotBlank() }
                    ?: "audio/mp4"
                val kbps = stream.averageBitrate.takeIf { it in 32..640 } ?: 128
                val codecTag = if (mime.contains("webm")) "OPUS" else "AAC"
                val clen = extractClenFromUrl(url)
                StreamInfo(
                    streamUrl = url,
                    mimeType = mime,
                    bitrateKbps = kbps,
                    expiresAtEpochMs = expiresAt,
                    headers = headersForStreamUrl(url),
                    sourceName = "Jupiter",
                    qualityLabel = "$codecTag $kbps"
                ) to clen
            }
            candidates.sortedWith(
                compareBy<Pair<StreamInfo, Long?>> { (s, _) ->
                    val diff = s.bitrateKbps - tier.targetBitrateKbps
                    if (diff <= 0) -diff else diff * 2
                }.thenByDescending { (s, _) -> s.mimeType.contains("webm") }
            )
        }.onFailure {
            Timber.w(it, "NewPipe extraction failed for $videoId")
        }.getOrDefault(emptyList())
    }

    private fun headersForStreamUrl(url: String): Map<String, String> {
        val client = Regex("[?&]c=([^&]+)").find(url)?.groupValues?.getOrNull(1)?.uppercase().orEmpty()
        return when {
            client.startsWith("ANDROID_VR") -> mapOf("User-Agent" to InnerTubeClientProfile.ANDROID_VR_1_65.userAgent)
            client.startsWith("IOS") -> mapOf("User-Agent" to InnerTubeClientProfile.IOS.userAgent)
            client == "VISIONOS" -> mapOf("User-Agent" to InnerTubeClientProfile.VISIONOS.userAgent)
            client.startsWith("ANDROID") -> mapOf(
                "User-Agent" to "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"
            )
            else -> mapOf("User-Agent" to WEB_USER_AGENT)
        }
    }

    private fun extractClenFromUrl(url: String): Long? =
        CLEN_REGEX.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()

    companion object {
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        private val CLEN_REGEX = Regex("[?&]clen=(\\d+)")
    }
}
