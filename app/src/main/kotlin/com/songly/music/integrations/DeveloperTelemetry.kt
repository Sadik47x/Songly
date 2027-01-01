package com.songly.music.integrations

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import com.songly.music.BuildConfig
import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.playback.PlaybackCoordinator
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import timber.log.Timber

/**
 * Opt-in anonymous daily usage summary and non-fatal diagnostics using an opaque install hash.
 * Batches <= 1-2 requests/user/day so Cloudflare free tier scales cleanly with zero PII or song history.
 */
@Singleton
class DeveloperTelemetry @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: UserPreferencesRepository,
    private val okHttpClient: OkHttpClient,
    private val remoteConfigManager: RemoteConfigManager,
    private val playbackCoordinator: PlaybackCoordinator
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val localPrefs = context.getSharedPreferences("songly_telemetry", Context.MODE_PRIVATE)
    private val recentNonFatalNotes = ArrayDeque<String>(6)
    private val counterLock = Any()

    private var activeTickerJob: Job? = null
    private var lastObservedTrackId: String? = null

    @Volatile
    private var isPartySyncActive: Boolean = false

    private val anonymousInstallHash: String by lazy {
        val rawId = localPrefs.getString("anon_seed", null)
            ?: UUID.randomUUID().toString().also { generated ->
                localPrefs.edit().putString("anon_seed", generated).apply()
            }
        MessageDigest.getInstance("SHA-256")
            .digest("songly:anon:$rawId".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
    }

    init {
        observePlaybackStats()
    }

    fun setPartySyncActive(active: Boolean) {
        isPartySyncActive = active
    }

    private fun telemetryEndpoint(): String =
        remoteConfigManager.config.value.telemetryUrl.trim()
            .ifBlank { BuildConfig.TELEMETRY_ENDPOINT.trim() }

    private fun istToday(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        }.format(Date())

    private fun observePlaybackStats() {
        scope.launch {
            playbackCoordinator.uiState
                .map { Triple(it.isPlaying, it.currentTrack?.id, isPartySyncActive) }
                .distinctUntilChanged()
                .collect { (isPlaying, trackId, _) ->
                    if (isPlaying && !trackId.isNullOrBlank()) {
                        if (trackId != lastObservedTrackId) {
                            lastObservedTrackId = trackId
                            incrementDailyCounters(addPlayedSec = 0L, addPartySec = 0L, addTrack = 1)
                        }
                        if (activeTickerJob?.isActive != true) {
                            startPlaybackTicker()
                        }
                    } else {
                        stopPlaybackTickerAndMaybeFlush()
                    }
                }
        }
    }

    private fun startPlaybackTicker() {
        activeTickerJob?.cancel()
        activeTickerJob = scope.launch {
            var lastTickElapsed = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(20_000L)
                val nowElapsed = SystemClock.elapsedRealtime()
                val deltaSec = ((nowElapsed - lastTickElapsed) / 1000L).coerceIn(1L, 60L)
                lastTickElapsed = nowElapsed
                if (playbackCoordinator.uiState.value.isPlaying) {
                    incrementDailyCounters(
                        addPlayedSec = deltaSec,
                        addPartySec = if (isPartySyncActive) deltaSec else 0L,
                        addTrack = 0
                    )
                }
            }
        }
    }

    private fun stopPlaybackTickerAndMaybeFlush() {
        activeTickerJob?.cancel()
        activeTickerJob = null
        scope.launch {
            flushDailyUsageIfNeeded(onPause = true)
        }
    }

    private fun rollDayLocked(today: String) {
        val storedDate = localPrefs.getString("usage_date", "").orEmpty()
        if (storedDate != today) {
            localPrefs.edit()
                .putString("usage_date", today)
                .putLong("played_seconds", 0L)
                .putLong("party_seconds", 0L)
                .putInt("tracks_played", 0)
                .putInt("launches", 0)
                .putInt("last_flushed_min", -1)
                .putLong("last_flush_ms", 0L)
                .apply()
        }
    }

    private fun incrementDailyCounters(
        addPlayedSec: Long,
        addPartySec: Long,
        addTrack: Int,
        addLaunch: Int = 0
    ) {
        synchronized(counterLock) {
            val today = istToday()
            rollDayLocked(today)
            val playedSec = localPrefs.getLong("played_seconds", 0L) + addPlayedSec
            val partySec = localPrefs.getLong("party_seconds", 0L) + addPartySec
            val tracks = localPrefs.getInt("tracks_played", 0) + addTrack
            val launches = localPrefs.getInt("launches", 0) + addLaunch
            localPrefs.edit()
                .putLong("played_seconds", playedSec)
                .putLong("party_seconds", partySec)
                .putInt("tracks_played", tracks)
                .putInt("launches", launches.coerceAtLeast(1))
                .apply()
        }
    }

    fun recordLaunchPing() {
        scope.launch {
            incrementDailyCounters(addPlayedSec = 0L, addPartySec = 0L, addTrack = 0, addLaunch = 1)
            flushDailyUsageIfNeeded(onPause = false)
        }
    }

    private suspend fun flushDailyUsageIfNeeded(onPause: Boolean) {
        val endpoint = telemetryEndpoint()
        if (!endpoint.startsWith("https://")) return

        val settings = runCatching { prefs.settings.first() }.getOrNull() ?: return
        if (!settings.telemetryEnabled) return

        val now = System.currentTimeMillis()
        val snapshot = synchronized(counterLock) {
            val today = istToday()
            rollDayLocked(today)
            val playedMin = (localPrefs.getLong("played_seconds", 0L) / 60L).toInt()
            val partyMin = (localPrefs.getLong("party_seconds", 0L) / 60L).toInt()
            val tracks = localPrefs.getInt("tracks_played", 0)
            val launches = localPrefs.getInt("launches", 1).coerceAtLeast(1)
            val lastFlushedMin = localPrefs.getInt("last_flushed_min", -1)
            val lastFlushMs = localPrefs.getLong("last_flush_ms", 0L)

            val shouldFlush = if (onPause) {
                (playedMin - lastFlushedMin) >= 10 && (now - lastFlushMs) >= 3 * 60 * 60 * 1_000L
            } else {
                lastFlushedMin < 0 || (now - lastFlushMs) >= 12 * 60 * 60 * 1_000L
            }

            if (!shouldFlush) return
            DailySnapshot(today, playedMin, tracks, partyMin, launches)
        }

        val payload = JSONObject().apply {
            put("event", "daily_usage")
            put("usage_date", snapshot.date)
            put("install_hash", anonymousInstallHash)
            put("app_version", BuildConfig.VERSION_NAME)
            put("version_code", BuildConfig.VERSION_CODE)
            put("android_sdk", Build.VERSION.SDK_INT)
            put("device_brand", Build.BRAND.take(32))
            put("played_minutes", snapshot.playedMinutes)
            put("tracks_played", snapshot.tracksPlayed)
            put("party_minutes", snapshot.partyMinutes)
            put("launches", snapshot.launches)
            put("ts_ms", now)
        }

        if (postEvent(endpoint, payload)) {
            synchronized(counterLock) {
                localPrefs.edit()
                    .putInt("last_flushed_min", snapshot.playedMinutes)
                    .putLong("last_flush_ms", now)
                    .apply()
            }
        }
    }

    private data class DailySnapshot(
        val date: String,
        val playedMinutes: Int,
        val tracksPlayed: Int,
        val partyMinutes: Int,
        val launches: Int
    )

    fun recordNonFatalError(area: String, summary: String) {
        val cleanEntry = "[${BuildConfig.VERSION_NAME}] ${area.take(32)}: ${summary.take(140)}"
        synchronized(recentNonFatalNotes) {
            if (recentNonFatalNotes.size >= 5) recentNonFatalNotes.removeFirst()
            recentNonFatalNotes.addLast(cleanEntry)
        }
        val endpoint = telemetryEndpoint()
        if (!endpoint.startsWith("https://")) return
        scope.launch {
            val settings = runCatching { prefs.settings.first() }.getOrNull() ?: return@launch
            if (!settings.telemetryEnabled) return@launch
            val payload = JSONObject().apply {
                put("event", "non_fatal_error")
                put("install_hash", anonymousInstallHash)
                put("app_version", BuildConfig.VERSION_NAME)
                put("version_code", BuildConfig.VERSION_CODE)
                put("android_sdk", Build.VERSION.SDK_INT)
                put("area", area.take(40))
                put("summary", summary.take(180))
                put("ts_ms", System.currentTimeMillis())
            }
            postEvent(endpoint, payload)
        }
    }

    fun buildDiagnosticReport(userMessage: String): String {
        val diagLines = synchronized(recentNonFatalNotes) { recentNonFatalNotes.toList() }
        return buildString {
            appendLine("Songly v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
            appendLine("Android API ${Build.VERSION.SDK_INT} • ${Build.BRAND} ${Build.MODEL}")
            if (userMessage.isNotBlank()) {
                appendLine()
                appendLine("Feedback:")
                appendLine(userMessage.trim())
            }
            if (diagLines.isNotEmpty()) {
                appendLine()
                appendLine("Recent Diagnostics (no personal data):")
                diagLines.forEach { appendLine("- $it") }
            }
        }.trim()
    }

    suspend fun submitFeedbackToCloudflare(
        category: String,
        userMessage: String,
        includeDiagnostics: Boolean = true
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleaned = userMessage.trim()
        if (cleaned.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Please enter a short note first."))
        }
        val endpoint = remoteConfigManager.config.value.feedbackUrl.trim()
            .ifBlank { BuildConfig.CLOUD_FEEDBACK_URL.trim() }
        if (!endpoint.startsWith("https://")) {
            return@withContext Result.failure(IllegalStateException("Feedback endpoint unavailable."))
        }

        val diagLines = if (includeDiagnostics) {
            synchronized(recentNonFatalNotes) { recentNonFatalNotes.toList() }
        } else {
            emptyList()
        }
        val fullMessage = buildString {
            append(cleaned)
            if (diagLines.isNotEmpty()) {
                appendLine()
                appendLine()
                appendLine("Diagnostics:")
                diagLines.forEach { appendLine("- $it") }
            }
        }.trim().take(2000)

        val payload = JSONObject().apply {
            put("appId", "songly")
            put("category", category.trim().lowercase().ifBlank { "general" })
            put("message", fullMessage)
            put("appVersion", BuildConfig.VERSION_NAME)
            put("source", "android-app")
            put(
                "deviceInfo",
                if (includeDiagnostics) {
                    "Android ${Build.VERSION.RELEASE} • ${Build.BRAND} ${Build.MODEL}".take(80)
                } else {
                    "Android ${Build.VERSION.RELEASE}"
                }
            )
        }

        runCatching {
            val req = Request.Builder()
                .url(endpoint)
                .header("Accept", "application/json")
                .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Server returned HTTP ${resp.code}")
                }
                val ok = runCatching { JSONObject(raw).optBoolean("ok", false) }.getOrDefault(false)
                if (!ok) error("Server rejected submission")
                "Feedback sent! Thank you for helping improve Songly."
            }
        }.onFailure {
            Timber.w(it, "Cloudflare feedback submission failed")
        }
    }

    fun shareFeedback(userMessage: String) {
        val body = buildDiagnosticReport(userMessage)
        val feedbackUrl = BuildConfig.FEEDBACK_URL.trim()
        if (feedbackUrl.startsWith("https://") || feedbackUrl.startsWith("http://")) {
            val encodedTitle = Uri.encode("[v${BuildConfig.VERSION_NAME}] App Feedback")
            val encodedBody = Uri.encode(body)
            val fullUrl = if (feedbackUrl.contains("github.com") && feedbackUrl.endsWith("/issues")) {
                "$feedbackUrl/new?title=$encodedTitle&body=$encodedBody"
            } else {
                feedbackUrl
            }
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(fullUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(browserIntent) }.isSuccess) return
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Songly v${BuildConfig.VERSION_NAME} Feedback")
            putExtra(Intent.EXTRA_TEXT, body)
        }
        val chooser = Intent.createChooser(shareIntent, "Send Feedback to Developer").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
    }

    private fun postEvent(endpoint: String, payload: JSONObject): Boolean =
        runCatching {
            val req = Request.Builder()
                .url(endpoint)
                .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().use { it.isSuccessful }
        }.onFailure {
            Timber.d(it, "Anonymous telemetry skipped")
        }.getOrDefault(false)
}
