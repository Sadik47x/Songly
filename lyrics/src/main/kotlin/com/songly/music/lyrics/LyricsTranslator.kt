package com.songly.music.lyrics

import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.model.LyricsDocument
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber

/**
 * Translates & transliterates (Romanized/Hinglish) lyric lines via optional user LLM or
 * zero-config Google endpoint.
 */
@Singleton
class LyricsTranslator @Inject constructor(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val prefs: UserPreferencesRepository
) {
    suspend fun romanize(document: LyricsDocument): Result<LyricsDocument> =
        withContext(Dispatchers.IO) {
            runCatching {
                val lines = document.lines
                if (lines.isEmpty()) return@runCatching document
                if (lines.any { !it.romanized.isNullOrBlank() }) return@runCatching document

                val romanized = romanizeViaGoogleFree(lines.map { it.text })
                    ?: error("Romanization unavailable offline")
                val updated = lines.mapIndexed { idx, line ->
                    val r = romanized.getOrNull(idx)?.trim()
                        ?.takeIf { it.isNotBlank() && !it.equals(line.text, ignoreCase = true) }
                    line.copy(romanized = r)
                }
                document.copy(lines = updated)
            }
        }
    suspend fun translate(document: LyricsDocument, targetLanguageCode: String): Result<LyricsDocument> =
        withContext(Dispatchers.IO) {
            runCatching {
                val lines = document.lines
                if (lines.isEmpty()) return@runCatching document

                val settings = prefs.settings.first()
                val translated = if (settings.aiApiKey.isNotBlank()) {
                    translateViaLlm(
                        lines = lines.map { it.text },
                        targetLang = targetLanguageCode,
                        baseUrl = settings.aiBaseUrl,
                        apiKey = settings.aiApiKey,
                        model = settings.aiModel
                    )
                } else {
                    null
                } ?: translateViaGoogleFree(
                    lines = lines.map { it.text },
                    targetLang = targetLanguageCode
                ) ?: error("Translation unavailable offline or service error")

                val updatedLines = lines.mapIndexed { index, line ->
                    line.copy(translation = translated.getOrNull(index)?.takeIf { it.isNotBlank() && !it.equals(line.text, true) })
                }
                document.copy(lines = updatedLines)
            }
        }

    private fun translateViaLlm(
        lines: List<String>,
        targetLang: String,
        baseUrl: String,
        apiKey: String,
        model: String
    ): List<String>? = runCatching {
        val prompt = buildString {
            append("Translate each lyric line into language code '$targetLang'. ")
            append("Return ONLY a valid JSON array of strings of exact length ${lines.size}, keeping order.\n\n")
            lines.forEachIndexed { idx, l -> append("${idx + 1}. $l\n") }
        }
        val payload = buildJsonObject {
            put("model", model.ifBlank { "openai/gpt-4o-mini" })
            put("temperature", 0.2)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", prompt)
                        }
                    )
                }
            )
        }.toString()

        val endpoint = "${baseUrl.trimEnd('/')}/chat/completions"
        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        val raw = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("LLM HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val root = json.parseToJsonElement(raw) as JsonObject
        val content = root["choices"]?.jsonArray?.firstOrNull()
            ?.let { it as? JsonObject }
            ?.get("message")?.let { it as? JsonObject }
            ?.get("content")?.jsonPrimitive?.contentOrNull
            .orEmpty()

        val jsonArraySlice = content.substringAfter("[").substringBeforeLast("]")
        val arr = json.parseToJsonElement("[$jsonArraySlice]") as JsonArray
        arr.map { it.jsonPrimitive.contentOrNull.orEmpty() }
            .takeIf { it.size == lines.size }
    }.onFailure { Timber.w(it, "LLM translation fallback triggered") }.getOrNull()

    private fun translateViaGoogleFree(lines: List<String>, targetLang: String): List<String>? = runCatching {
        val joined = lines.joinToString("\n")
        val encoded = URLEncoder.encode(joined, "UTF-8")
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t&q=$encoded"
        val body = httpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("Translate HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val root = json.parseToJsonElement(body) as JsonArray
        val sentences = root[0] as JsonArray
        val combined = buildString {
            for (item in sentences) {
                val pair = item as? JsonArray ?: continue
                append(pair[0].jsonPrimitive.contentOrNull.orEmpty())
            }
        }
        combined.split("\n")
    }.onFailure { Timber.w(it, "Google Translate free call failed") }.getOrNull()

    private fun romanizeViaGoogleFree(lines: List<String>): List<String>? = runCatching {
        val joined = lines.joinToString("\n")
        val encoded = URLEncoder.encode(joined, "UTF-8")
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=en&dt=rm&q=$encoded"
        val body = httpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("Romanize HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val root = json.parseToJsonElement(body) as JsonArray
        val sentences = root[0] as JsonArray
        val combined = buildString {
            for (item in sentences) {
                val arr = item as? JsonArray ?: continue
                val rm = arr.getOrNull(3)?.jsonPrimitive?.contentOrNull
                    ?: arr.getOrNull(2)?.jsonPrimitive?.contentOrNull
                    ?: arr.getOrNull(0)?.jsonPrimitive?.contentOrNull
                if (!rm.isNullOrEmpty()) append(rm)
            }
        }
        combined.split("\n")
    }.onFailure { Timber.d(it, "Romanize call skipped") }.getOrNull()
}
