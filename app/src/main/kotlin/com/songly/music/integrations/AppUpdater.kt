package com.songly.music.integrations

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.songly.music.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

data class AppUpdateInfo(
    val latestVersionCode: Int,
    val latestVersionName: String,
    val minVersionCode: Int,
    val apkUrl: String,
    val releaseUrl: String,
    val releaseNotes: String,
    val isMandatory: Boolean
)

data class AppUpdateUiState(
    val updateInfo: AppUpdateInfo? = null,
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val dismissedSoft: Boolean = false,
    val statusMessage: String? = null
)

object UpdateManifestParser {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses either a custom Songly `update.json` manifest or a GitHub `/releases/latest` JSON payload.
     */
    fun parse(rawJson: String, currentVersionCode: Int): AppUpdateInfo? = runCatching {
        val obj = json.parseToJsonElement(rawJson) as? JsonObject ?: return@runCatching null

        // Custom compact update.json format
        val customLatestCode = obj["latestVersionCode"]?.jsonPrimitive?.intOrNull
        if (customLatestCode != null) {
            val latestName = obj["latestVersionName"]?.jsonPrimitive?.contentOrNull
                ?.ifBlank { null } ?: "$customLatestCode"
            val forceFlag = obj["force"]?.jsonPrimitive?.booleanOrNull == true
            val minCode = obj["minVersionCode"]?.jsonPrimitive?.intOrNull
                ?: if (forceFlag) customLatestCode else currentVersionCode
            val apkUrl = obj["apkUrl"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val releaseUrl = obj["releaseUrl"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                .ifBlank { apkUrl }
            val notes = obj["notes"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (customLatestCode <= currentVersionCode) return@runCatching null
            if (apkUrl.isBlank() && releaseUrl.isBlank()) return@runCatching null
            return@runCatching AppUpdateInfo(
                latestVersionCode = customLatestCode,
                latestVersionName = latestName,
                minVersionCode = minCode,
                apkUrl = apkUrl,
                releaseUrl = releaseUrl,
                releaseNotes = notes,
                isMandatory = forceFlag || minCode > currentVersionCode
            )
        }

        // GitHub Releases `/releases/latest` JSON fallback
        val tagName = obj["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty().removePrefix("v").trim()
        val parsedCode = obj["name"]?.jsonPrimitive?.contentOrNull
            ?.let { Regex("""\[vc:(\d+)]""").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
            ?: tagName.split('.').mapNotNull { it.filter(Char::isDigit).toIntOrNull() }.let { parts ->
                if (parts.isNotEmpty()) {
                    parts.getOrElse(0) { 0 } * 10000 +
                        parts.getOrElse(1) { 0 } * 100 +
                        parts.getOrElse(2) { 0 }
                } else {
                    null
                }
            }
            ?: return@runCatching null
        if (parsedCode <= currentVersionCode) return@runCatching null

        val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val body = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val isMandatory = body.contains("[FORCE_UPDATE]", ignoreCase = true)
        val apkAssetUrl = (obj["assets"] as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { asset ->
                asset["name"]?.jsonPrimitive?.contentOrNull?.endsWith(".apk", ignoreCase = true) == true
            }
            ?.get("browser_download_url")?.jsonPrimitive?.contentOrNull.orEmpty().trim()

        if (apkAssetUrl.isBlank() && htmlUrl.isBlank()) return@runCatching null
        AppUpdateInfo(
            latestVersionCode = parsedCode,
            latestVersionName = tagName.ifBlank { "$parsedCode" },
            minVersionCode = if (isMandatory) parsedCode else currentVersionCode,
            apkUrl = apkAssetUrl,
            releaseUrl = htmlUrl.ifBlank { apkAssetUrl },
            releaseNotes = body.replace("[FORCE_UPDATE]", "", ignoreCase = true).trim(),
            isMandatory = isMandatory
        )
    }.getOrNull()
}

@Singleton
class AppUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val remoteConfigManager: RemoteConfigManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(AppUpdateUiState())
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    @Volatile
    private var lastCheckedAtMs: Long = 0L

    @Volatile
    private var lastCheckSucceeded: Boolean = false

    fun checkOnAppLaunch() {
        remoteConfigManager.refreshIfStale(force = false)
        val now = System.currentTimeMillis()
        // Never throttle if no successful check has completed in this session yet
        if (lastCheckSucceeded && (now - lastCheckedAtMs) < 5 * 60_000L && _state.value.updateInfo == null) {
            return
        }
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean = false) {
        remoteConfigManager.config.value.forceUpdateOverride?.let { over ->
            if (over.latestVersionCode > BuildConfig.VERSION_CODE &&
                (over.apkUrl.isNotBlank() || over.releaseUrl.isNotBlank())
            ) {
                val forcedInfo = AppUpdateInfo(
                    latestVersionCode = over.latestVersionCode,
                    latestVersionName = over.latestVersionName.ifBlank { "${over.latestVersionCode}" },
                    minVersionCode = over.minVersionCode.takeIf { it > 0 } ?: over.latestVersionCode,
                    apkUrl = over.apkUrl,
                    releaseUrl = over.releaseUrl.ifBlank { over.apkUrl },
                    releaseNotes = over.notes,
                    isMandatory = over.force || over.minVersionCode > BuildConfig.VERSION_CODE
                )
                _state.update {
                    it.copy(
                        updateInfo = forcedInfo,
                        dismissedSoft = if (forcedInfo.isMandatory) false else it.dismissedSoft
                    )
                }
            }
        }

        val manifestUrl = remoteConfigManager.config.value.updateManifestUrl.trim()
            .ifBlank { BuildConfig.UPDATE_MANIFEST_URL.trim() }
        if (manifestUrl.isBlank()) {
            if (manual) {
                _state.update {
                    it.copy(statusMessage = "You are on latest v${BuildConfig.VERSION_NAME} (no update feed configured yet)")
                }
            }
            return
        }
        if (_state.value.isChecking || _state.value.isDownloading) return

        scope.launch {
            _state.update {
                it.copy(
                    isChecking = true,
                    statusMessage = if (manual) "Checking for updates…" else it.statusMessage
                )
            }
            val result = fetchUpdateFeedWithRetry(manifestUrl, allowRetry = !manual)
            result.fold(
                onSuccess = { parsed ->
                    lastCheckedAtMs = System.currentTimeMillis()
                    lastCheckSucceeded = true
                    _state.update {
                        it.copy(
                            updateInfo = parsed ?: it.updateInfo?.takeIf { u -> u.isMandatory },
                            isChecking = false,
                            dismissedSoft = if (parsed?.isMandatory == true) false else it.dismissedSoft,
                            statusMessage = when {
                                parsed != null -> "Update v${parsed.latestVersionName} available"
                                manual -> "Songly v${BuildConfig.VERSION_NAME} is up to date"
                                else -> null
                            }
                        )
                    }
                },
                onFailure = { err ->
                    Timber.d(err, "Update check skipped cleanly")
                    _state.update {
                        it.copy(
                            isChecking = false,
                            statusMessage = if (manual) "Could not check updates: ${err.message}" else it.statusMessage
                        )
                    }
                }
            )
        }
    }

    private suspend fun fetchUpdateFeedWithRetry(
        manifestUrl: String,
        allowRetry: Boolean
    ): Result<AppUpdateInfo?> {
        val attempt1 = runCatching { queryFeedAndParse(manifestUrl) }
        if (attempt1.isSuccess) return attempt1
        if (allowRetry) {
            delay(2_200L)
            val attempt2 = runCatching { queryFeedAndParse(manifestUrl) }
            if (attempt2.isSuccess) return attempt2
        }
        // Fallback directly to GitHub Releases API if raw CDN or primary manifest failed
        val ghFallback = runCatching {
            queryFeedAndParse("https://api.github.com/repos/Sadik47x/Songly/releases/latest")
        }
        return if (ghFallback.isSuccess) ghFallback else attempt1
    }

    private fun queryFeedAndParse(url: String): AppUpdateInfo? {
        val bustBucket = System.currentTimeMillis() / 30_000L
        val sep = if (url.contains('?')) '&' else '?'
        val finalUrl = if (url.contains("raw.githubusercontent.com")) "$url${sep}t=$bustBucket" else url
        val req = Request.Builder()
            .url(finalUrl)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
            .build()
        val body = okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Update server returned HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        return UpdateManifestParser.parse(body, BuildConfig.VERSION_CODE)
    }

    fun dismissSoftUpdate() {
        val info = _state.value.updateInfo
        if (info?.isMandatory == true) return
        _state.update { it.copy(dismissedSoft = true) }
    }

    fun clearStatusMessage() {
        _state.update { it.copy(statusMessage = null) }
    }

    fun downloadAndInstallUpdate() {
        val info = _state.value.updateInfo ?: return
        val apkUrl = info.apkUrl
        if (!apkUrl.endsWith(".apk", ignoreCase = true) && info.releaseUrl.isNotBlank()) {
            openDownloadPage(info.releaseUrl)
            return
        }
        if (apkUrl.isBlank()) return
        if (_state.value.isDownloading) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(permIntent) }
            _state.update {
                it.copy(statusMessage = "Allow 'Install unknown apps' for Songly, then tap Update Now again.")
            }
            return
        }

        scope.launch {
            _state.update { it.copy(isDownloading = true, downloadProgress = 0f, statusMessage = "Downloading v${info.latestVersionName}…") }
            val result = runCatching {
                val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
                val targetFile = File(updatesDir, "songly-v${info.latestVersionName}.apk")
                val req = Request.Builder()
                    .url(apkUrl)
                    .header("User-Agent", "Songly-Android/${BuildConfig.VERSION_NAME}")
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                    val body = resp.body ?: error("Empty download response")
                    val totalBytes = body.contentLength()
                    var downloaded = 0L
                    var lastEmit = 0f
                    body.byteStream().use { input ->
                        FileOutputStream(targetFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (totalBytes > 0L) {
                                    val p = (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
                                    if (p - lastEmit >= 0.03f || p >= 1f) {
                                        lastEmit = p
                                        _state.update { it.copy(downloadProgress = p) }
                                    }
                                }
                            }
                        }
                    }
                }
                check(targetFile.length() > 100_000L) { "Downloaded APK appears incomplete" }
                targetFile
            }

            result.fold(
                onSuccess = { apkFile ->
                    _state.update { it.copy(isDownloading = false, downloadProgress = 1f, statusMessage = "Opening installer…") }
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(installIntent) }
                        .onFailure { openDownloadPage(info.releaseUrl.ifBlank { apkUrl }) }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = 0f,
                            statusMessage = "Download failed: ${err.message}. Try Browser Download."
                        )
                    }
                }
            )
        }
    }

    fun openDownloadPage(url: String) {
        val clean = url.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}
