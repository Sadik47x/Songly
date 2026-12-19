package com.songly.music.source.innertube

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/**
 * Client profiles used when talking to YouTube Music InnerTube endpoints.
 */
enum class InnerTubeClientProfile(
    val clientName: String,
    val clientVersion: String,
    val userAgent: String,
    val clientIdHeader: String,
    val baseUrl: String
) {
    WEB_REMIX(
        clientName = "WEB_REMIX",
        clientVersion = "1.20260213.01.00",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36",
        clientIdHeader = "67",
        baseUrl = "https://music.youtube.com/youtubei/v1"
    ),
    VISIONOS(
        clientName = "VISIONOS",
        clientVersion = "0.1",
        userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",
        clientIdHeader = "101",
        baseUrl = "https://www.youtube.com/youtubei/v1"
    ),
    ANDROID_VR_1_65(
        clientName = "ANDROID_VR",
        clientVersion = "1.65.10",
        userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        clientIdHeader = "28",
        baseUrl = "https://www.youtube.com/youtubei/v1"
    ),
    IPADOS(
        clientName = "IOS",
        clientVersion = "21.03.3",
        userAgent = "com.google.ios.youtube/21.03.3 (iPad7,6; U; CPU iPadOS 17_7_10 like Mac OS X; en-US)",
        clientIdHeader = "5",
        baseUrl = "https://www.youtube.com/youtubei/v1"
    ),
    IOS(
        clientName = "IOS",
        clientVersion = "20.10.4",
        userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)",
        clientIdHeader = "5",
        baseUrl = "https://www.youtube.com/youtubei/v1"
    )
}

/**
 * Lightweight Ktor-based InnerTube API transport with automatic visitorData provisioning and
 * ranged stream validation.
 */
@Singleton
class InnerTubeClient @Inject constructor(
    private val httpClient: HttpClient,
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    @Volatile
    private var cachedVisitorData: String? = null
    private val visitorMutex = Mutex()

    fun clearVisitorData() {
        cachedVisitorData = null
    }

    suspend fun ensureVisitorData(): String? {
        cachedVisitorData?.takeIf { it.isNotBlank() }?.let { return it }
        return visitorMutex.withLock {
            cachedVisitorData?.takeIf { it.isNotBlank() }?.let { return@withLock it }
            postRaw(
                endpoint = "visitor_id",
                profile = InnerTubeClientProfile.WEB_REMIX,
                visitorData = null
            ) {}
            cachedVisitorData
        }
    }

    private fun contextJson(
        profile: InnerTubeClientProfile,
        visitorData: String?,
        glOverride: String? = null
    ): JsonObject {
        val locale = Locale.getDefault()
        val hl = locale.language.ifBlank { "en" }
        val gl = glOverride?.trim()?.uppercase()?.takeIf { it.length == 2 }
            ?: locale.country.ifBlank { "US" }
        return buildJsonObject {
            putJsonObject("client") {
                put("clientName", profile.clientName)
                put("clientVersion", profile.clientVersion)
                put("hl", hl)
                put("gl", gl)
                visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
                when (profile) {
                    InnerTubeClientProfile.VISIONOS -> {
                        put("deviceMake", "Apple")
                        put("deviceModel", "RealityDevice14,1")
                        put("osName", "visionOS")
                        put("osVersion", "1.3.21O771")
                    }
                    InnerTubeClientProfile.IPADOS -> {
                        put("deviceMake", "Apple")
                        put("deviceModel", "iPad7,6")
                        put("osName", "iPadOS")
                        put("osVersion", "17.7.10.21H450")
                    }
                    InnerTubeClientProfile.IOS -> {
                        put("deviceMake", "Apple")
                        put("deviceModel", "iPhone16,2")
                        put("osName", "iPhone")
                        put("osVersion", "18.3.2.22D82")
                    }
                    InnerTubeClientProfile.ANDROID_VR_1_65 -> {
                        put("deviceMake", "Oculus")
                        put("deviceModel", "Quest 3")
                        put("androidSdkVersion", 32)
                        put("osName", "Android")
                        put("osVersion", "12L")
                    }
                    InnerTubeClientProfile.WEB_REMIX -> Unit
                }
            }
        }
    }

    suspend fun post(
        endpoint: String,
        profile: InnerTubeClientProfile = InnerTubeClientProfile.WEB_REMIX,
        requireVisitorData: Boolean = false,
        glOverride: String? = null,
        payloadBuilder: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): Result<JsonElement> {
        val vd = if (requireVisitorData) ensureVisitorData() else cachedVisitorData
        return postRaw(endpoint, profile, vd, glOverride, payloadBuilder)
    }

    private suspend fun postRaw(
        endpoint: String,
        profile: InnerTubeClientProfile,
        visitorData: String?,
        glOverride: String? = null,
        payloadBuilder: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): Result<JsonElement> = runCatching {
        val body = buildJsonObject {
            put("context", contextJson(profile, visitorData, glOverride))
            payloadBuilder()
        }
        val response = httpClient.post("${profile.baseUrl}/$endpoint?prettyPrint=false") {
            contentType(ContentType.Application.Json)
            header("User-Agent", profile.userAgent)
            header("X-YouTube-Client-Name", profile.clientIdHeader)
            header("X-YouTube-Client-Version", profile.clientVersion)
            visitorData?.takeIf { it.isNotBlank() }?.let { header("X-Goog-Visitor-Id", it) }
            if (profile.baseUrl.contains("music.youtube.com")) {
                header("X-Goog-Api-Format-Version", "1")
                header("Origin", "https://music.youtube.com")
                header("Referer", "https://music.youtube.com/")
            }
            setBody(body.toString())
        }
        val raw = response.bodyAsText()
        if (!response.status.isSuccess()) {
            error("InnerTube HTTP ${response.status.value} for $endpoint")
        }
        val parsed = json.parseToJsonElement(raw)
        val vd = (parsed as? JsonObject)
            ?.get("responseContext")?.jsonObject
            ?.get("visitorData")?.jsonPrimitive?.contentOrNull
        if (!vd.isNullOrBlank()) {
            cachedVisitorData = vd
        }
        parsed
    }

    /**
     * Validates a candidate googlevideo stream URL past YouTube's ~1 MiB preview gate.
     * Clients like IOS/IPADOS/ANDROID_VR often return 206 on bytes=0-63 and 403 past 1 MiB,
     * causing playback to die halfway through the song. Probing the final bytes when
     * [contentLength] is known rejects truncated preview URLs immediately.
     */
    suspend fun validateStreamUrl(
        url: String,
        headers: Map<String, String>,
        contentLength: Long?
    ): Boolean = withContext(Dispatchers.IO) {
        val startOk = probeRange(url, headers, "bytes=0-63")
        if (startOk == false) return@withContext false

        if (contentLength != null && contentLength > 1_100_000L) {
            val tailStart = (contentLength - 64L).coerceAtLeast(0L)
            val tailRange = "bytes=$tailStart-${contentLength - 1L}"
            val tailOk = probeRange(url, headers, tailRange)
            if (tailOk == false) return@withContext false
        }
        true
    }

    private fun probeRange(
        url: String,
        headers: Map<String, String>,
        range: String
    ): Boolean? {
        val reqBuilder = Request.Builder()
            .get()
            .url(url)
            .header("Range", range)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        return runCatching {
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val ok = resp.isSuccessful
                if (!ok) {
                    Timber.w("Rejected stream URL HTTP ${resp.code} for range=$range")
                }
                ok
            }
        }.getOrNull()
    }

    suspend fun getJson(url: String): Result<JsonElement> = runCatching {
        val response = httpClient.get(url)
        val raw = response.bodyAsText()
        if (!response.status.isSuccess()) {
            error("HTTP ${response.status.value} for $url")
        }
        json.parseToJsonElement(raw)
    }
}
