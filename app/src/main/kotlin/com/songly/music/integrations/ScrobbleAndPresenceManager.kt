package com.songly.music.integrations

import com.songly.music.core.database.UserPreferencesRepository
import com.songly.music.core.model.Track
import com.songly.music.playback.PlaybackCoordinator
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/** Coordinates ListenBrainz, Last.fm scrobbling, and Discord Gateway Rich Presence. */
@Singleton
class ScrobbleAndPresenceManager @Inject constructor(
    private val prefs: UserPreferencesRepository,
    private val playbackCoordinator: PlaybackCoordinator,
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var activeTrackId: String? = null
    private var trackStartedEpochSec: Long = 0L
    private var scrobbledActiveTrack: Boolean = false
    private var lastNowPlayingId: String? = null
    private var scrobbleTimerJob: Job? = null
    private var idleDiscordCloseJob: Job? = null

    private var discordWs: WebSocket? = null
    private var discordHeartbeatJob: Job? = null
    private var discordReady: Boolean = false
    private var discordLastToken: String? = null
    private var discordSeq: Int? = null

    private data class PendingDiscordUpdate(
        val settings: com.songly.music.core.database.SonglySettings,
        val track: Track,
        val posMs: Long,
        val durMs: Long
    )

    @Volatile
    private var pendingDiscordUpdate: PendingDiscordUpdate? = null

    init {
        observePlaybackAndSync()
        observeDiscordSettingsChanges()
    }

    private fun observeDiscordSettingsChanges() {
        scope.launch {
            prefs.settings
                .distinctUntilChanged { a, b ->
                    a.discordPresenceEnabled == b.discordPresenceEnabled &&
                        a.discordToken == b.discordToken &&
                        a.discordAppId == b.discordAppId
                }
                .collect { settings ->
                    val state = playbackCoordinator.uiState.value
                    val track = state.currentTrack
                    if (!settings.discordPresenceEnabled || settings.discordToken.isBlank()) {
                        pendingDiscordUpdate = null
                        if (settings.discordToken.isNotBlank()) {
                            clearDiscordPresence(settings.discordToken)
                        }
                        closeDiscordGateway()
                    } else if (track != null && state.isPlaying) {
                        val durMs = state.durationMs.takeIf { it > 0L } ?: track.durationMs
                        updateDiscordPresence(settings, track, state.positionMs, durMs)
                    }
                }
        }
    }

    private fun observePlaybackAndSync() {
        scope.launch {
            playbackCoordinator.uiState
                .distinctUntilChanged { a, b ->
                    a.currentTrack?.id == b.currentTrack?.id && a.isPlaying == b.isPlaying
                }
                .collect { state ->
                    val settings = runCatching { prefs.settings.first() }.getOrNull() ?: return@collect
                    val track = state.currentTrack

                    if (track == null || !state.isPlaying) {
                        scrobbleTimerJob?.cancel()
                        scrobbleTimerJob = null
                        pendingDiscordUpdate = null
                        if (settings.discordPresenceEnabled && settings.discordToken.isNotBlank()) {
                            clearDiscordPresence(settings.discordToken)
                            scheduleIdleDiscordShutdown()
                        }
                        return@collect
                    }

                    idleDiscordCloseJob?.cancel()
                    idleDiscordCloseJob = null

                    if (track.id != activeTrackId) {
                        activeTrackId = track.id
                        trackStartedEpochSec = System.currentTimeMillis() / 1000L
                        scrobbledActiveTrack = false
                    }

                    if (lastNowPlayingId != track.id) {
                        lastNowPlayingId = track.id
                        if (settings.listenBrainzToken.isNotBlank()) {
                            submitListenBrainz(settings.listenBrainzToken, track, playingNow = true)
                        }
                        if (settings.lastFmSessionKey.isNotBlank() && settings.lastFmApiKey.isNotBlank()) {
                            submitLastFm(
                                method = "track.updateNowPlaying",
                                apiKey = settings.lastFmApiKey,
                                secret = settings.lastFmApiSecret,
                                sessionKey = settings.lastFmSessionKey,
                                track = track,
                                timestampSec = trackStartedEpochSec
                            )
                        }
                    }

                    // Standard Scrobble rule: one-shot timer (50% duration OR >= 30s), zero background polling!
                    val durMs = state.durationMs.coerceAtLeast(track.durationMs)
                    val thresholdMs = if (durMs > 20_000L) (durMs / 2L).coerceAtMost(240_000L) else 30_000L
                    if (!scrobbledActiveTrack) {
                        scrobbleTimerJob?.cancel()
                        val remainingToScrobbleMs = (thresholdMs - state.positionMs).coerceAtLeast(0L)
                        val scheduledTrackId = track.id
                        val startedEpoch = trackStartedEpochSec
                        scrobbleTimerJob = scope.launch {
                            if (remainingToScrobbleMs > 0L) delay(remainingToScrobbleMs)
                            val latest = playbackCoordinator.uiState.value
                            if (!scrobbledActiveTrack && latest.isPlaying && latest.currentTrack?.id == scheduledTrackId) {
                                scrobbledActiveTrack = true
                                val latestSettings = runCatching { prefs.settings.first() }.getOrNull() ?: return@launch
                                if (latestSettings.listenBrainzToken.isNotBlank()) {
                                    submitListenBrainz(latestSettings.listenBrainzToken, track, playingNow = false, timestampSec = startedEpoch)
                                }
                                if (latestSettings.lastFmSessionKey.isNotBlank() && latestSettings.lastFmApiKey.isNotBlank()) {
                                    submitLastFm(
                                        method = "track.scrobble",
                                        apiKey = latestSettings.lastFmApiKey,
                                        secret = latestSettings.lastFmApiSecret,
                                        sessionKey = latestSettings.lastFmSessionKey,
                                        track = track,
                                        timestampSec = startedEpoch
                                    )
                                }
                            }
                        }
                    }

                    if (settings.discordPresenceEnabled && settings.discordToken.isNotBlank()) {
                        updateDiscordPresence(settings, track, state.positionMs, durMs)
                    }
                }
        }
    }

    private fun scheduleIdleDiscordShutdown() {
        idleDiscordCloseJob?.cancel()
        idleDiscordCloseJob = scope.launch {
            delay(35_000L)
            val s = playbackCoordinator.uiState.value
            if (!s.isPlaying) {
                closeDiscordGateway()
            }
        }
    }

    suspend fun verifyListenBrainzToken(token: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = token.trim()
            if (clean.isBlank()) error("Enter ListenBrainz user token")
            val req = Request.Builder()
                .url("https://api.listenbrainz.org/1/validate-token")
                .header("Authorization", "Token $clean")
                .build()
            val body = okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("ListenBrainz HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val obj = json.parseToJsonElement(body) as? JsonObject ?: error("Invalid response")
            val valid = obj["valid"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!valid) error("Invalid ListenBrainz token")
            val user = obj["user_name"]?.jsonPrimitive?.contentOrNull ?: "Verified"
            prefs.setListenBrainzToken(clean)
            "ListenBrainz connected as $user"
        }
    }

    suspend fun authenticateLastFmMobile(
        apiKey: String,
        apiSecret: String,
        username: String,
        password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val k = apiKey.trim()
            val s = apiSecret.trim()
            val u = username.trim()
            if (k.isBlank() || s.isBlank() || u.isBlank() || password.isBlank()) {
                error("Fill Last.fm API Key, Secret, Username & Password")
            }
            val params = sortedMapOf(
                "api_key" to k,
                "method" to "auth.getMobileSession",
                "password" to password,
                "username" to u
            )
            val sig = signLastFm(params, s)
            val form = FormBody.Builder().apply {
                params.forEach { (key, value) -> add(key, value) }
                add("api_sig", sig)
                add("format", "json")
            }.build()
            val req = Request.Builder()
                .url("https://ws.audioscrobbler.com/2.0/")
                .post(form)
                .build()
            val body = okHttpClient.newCall(req).execute().use { resp ->
                resp.body?.string().orEmpty()
            }
            val root = json.parseToJsonElement(body) as? JsonObject ?: error("Invalid Last.fm response")
            val errMsg = root["message"]?.jsonPrimitive?.contentOrNull
            if (errMsg != null) error(errMsg)
            val session = (root["session"] as? JsonObject) ?: error("Missing Last.fm session")
            val sk = session["key"]?.jsonPrimitive?.contentOrNull ?: error("Missing session key")
            val name = session["name"]?.jsonPrimitive?.contentOrNull ?: u
            prefs.setLastFmCredentials(k, s, sk, name)
            "Last.fm signed in as $name"
        }
    }

    private fun submitListenBrainz(
        token: String,
        track: Track,
        playingNow: Boolean,
        timestampSec: Long = System.currentTimeMillis() / 1000L
    ) {
        runCatching {
            val meta = JSONObject().apply {
                put("artist_name", track.artist.ifBlank { "Unknown Artist" })
                put("track_name", track.title)
                if (track.album.isNotBlank()) put("release_name", track.album)
                put(
                    "additional_info",
                    JSONObject().apply {
                        put("media_player", "Songly")
                        put("submission_client", "Songly")
                        if (track.durationMs > 0L) put("duration_ms", track.durationMs)
                    }
                )
            }
            val payloadObj = JSONObject().apply {
                if (!playingNow) put("listened_at", timestampSec)
                put("track_metadata", meta)
            }
            val rootJson = JSONObject().apply {
                put("listen_type", if (playingNow) "playing_now" else "single")
                put("payload", JSONArray().put(payloadObj))
            }
            val req = Request.Builder()
                .url("https://api.listenbrainz.org/1/submit-listens")
                .header("Authorization", "Token $token")
                .post(rootJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().close()
        }.onFailure { Timber.d(it, "ListenBrainz submit failed") }
    }

    private fun submitLastFm(
        method: String,
        apiKey: String,
        secret: String,
        sessionKey: String,
        track: Track,
        timestampSec: Long
    ) {
        if (secret.isBlank()) return
        runCatching {
            val params = sortedMapOf(
                "api_key" to apiKey,
                "artist" to track.artist.ifBlank { "Unknown Artist" },
                "method" to method,
                "sk" to sessionKey,
                "track" to track.title
            )
            if (track.album.isNotBlank()) params["album"] = track.album
            if (track.durationMs > 1000L) params["duration"] = (track.durationMs / 1000L).toString()
            if (method == "track.scrobble") params["timestamp"] = timestampSec.toString()

            val sig = signLastFm(params, secret)
            val form = FormBody.Builder().apply {
                params.forEach { (k, v) -> add(k, v) }
                add("api_sig", sig)
                add("format", "json")
            }.build()
            okHttpClient.newCall(
                Request.Builder().url("https://ws.audioscrobbler.com/2.0/").post(form).build()
            ).execute().close()
        }.onFailure { Timber.d(it, "Last.fm submit failed") }
    }

    private fun signLastFm(sortedParams: Map<String, String>, secret: String): String {
        val raw = buildString {
            sortedParams.toSortedMap().forEach { (k, v) -> append(k).append(v) }
            append(secret)
        }
        return MessageDigest.getInstance("MD5")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun updateDiscordPresence(
        settings: com.songly.music.core.database.SonglySettings,
        track: Track,
        posMs: Long,
        durMs: Long
    ) {
        val token = settings.discordToken.trim()
        if (token.isBlank()) return
        ensureDiscordGateway(token)
        pendingDiscordUpdate = PendingDiscordUpdate(settings, track, posMs, durMs)
        if (!discordReady) return

        val now = System.currentTimeMillis()
        val appId = settings.discordAppId.trim()
            .ifBlank { com.songly.music.BuildConfig.DISCORD_APPLICATION_ID.trim() }
            .takeIf { Regex("^\\d{17,20}$").matches(it) }
        val activity = JSONObject().apply {
            put("name", "Songly")
            put("type", 2) // Listening
            if (appId != null) {
                put("application_id", appId)
                put("status_display_type", 0)
            }
            put("details", track.title.take(120))
            put("state", track.artist.ifBlank { "Music" }.take(120))
            if (durMs > posMs && durMs > 0L) {
                put(
                    "timestamps",
                    JSONObject().apply {
                        put("start", now - posMs)
                        put("end", now + (durMs - posMs))
                    }
                )
            }
            put(
                "assets",
                JSONObject().apply {
                    if (appId != null) {
                        put("large_image", "songly_logo")
                    }
                    put("large_text", "Songly • Crafted by Sadik")
                }
            )
        }
        sendDiscordPresencePayload(JSONArray().put(activity))
    }

    private fun clearDiscordPresence(token: String) {
        if (discordLastToken != token || !discordReady) return
        sendDiscordPresencePayload(JSONArray())
    }

    private fun sendDiscordPresencePayload(activities: JSONArray) {
        val payload = JSONObject().apply {
            put("op", 3)
            put(
                "d",
                JSONObject().apply {
                    put("since", JSONObject.NULL)
                    put("activities", activities)
                    put("status", "online")
                    put("afk", false)
                }
            )
        }
        discordWs?.send(payload.toString())
    }

    private fun ensureDiscordGateway(token: String) {
        if (discordLastToken == token && discordWs != null) return
        closeDiscordGateway()
        discordLastToken = token
        val req = Request.Builder().url("wss://gateway.discord.gg/?v=10&encoding=json").build()
        discordWs = okHttpClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
                    val op = obj["op"]?.jsonPrimitive?.intOrNull ?: return
                    obj["s"]?.jsonPrimitive?.intOrNull?.let { discordSeq = it }
                    val t = obj["t"]?.jsonPrimitive?.contentOrNull

                    when (op) {
                        10 -> { // Hello -> Identify + start Heartbeat
                            val hbMs = (obj["d"] as? JsonObject)
                                ?.get("heartbeat_interval")?.jsonPrimitive?.longOrNull ?: 41_250L
                            val identify = JSONObject().apply {
                                put("op", 2)
                                put(
                                    "d",
                                    JSONObject().apply {
                                        put("token", token)
                                        put("intents", 0)
                                        put(
                                            "properties",
                                            JSONObject().apply {
                                                put("os", "android")
                                                put("browser", "Songly")
                                                put("device", "Songly")
                                            }
                                        )
                                    }
                                )
                            }
                            webSocket.send(identify.toString())
                            discordHeartbeatJob?.cancel()
                            discordHeartbeatJob = scope.launch {
                                while (isActive && discordWs === webSocket) {
                                    delay(hbMs)
                                    val hb = JSONObject().apply {
                                        put("op", 1)
                                        put("d", discordSeq ?: JSONObject.NULL)
                                    }
                                    webSocket.send(hb.toString())
                                }
                            }
                        }
                        0 -> if (t == "READY") {
                            discordReady = true
                            pendingDiscordUpdate?.let { p ->
                                updateDiscordPresence(p.settings, p.track, p.posMs, p.durMs)
                            }
                        }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (discordWs === webSocket) discordReady = false
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (discordWs === webSocket) discordReady = false
                }
            }
        )
    }

    private fun closeDiscordGateway() {
        discordHeartbeatJob?.cancel()
        discordHeartbeatJob = null
        discordWs?.close(1000, "Reset")
        discordWs = null
        discordReady = false
        discordLastToken = null
    }
}
