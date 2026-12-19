package com.songly.music.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.songly.music.core.database.SonglySettings
import com.songly.music.core.model.AddonEndpoint
import com.songly.music.core.model.AudioQualityTier
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.ui.components.SonglyAboutShowcaseCard
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: SonglySettings,
    addons: List<AddonEndpoint>,
    statusMessage: String?,
    onClearStatus: () -> Unit,
    onBack: () -> Unit,
    onPureBlackChange: (Boolean) -> Unit,
    onLiquidGlassChange: (Boolean) -> Unit,
    onDynamicArtworkChange: (Boolean) -> Unit,
    onQualityChange: (AudioQualityTier) -> Unit,
    onCrossmixModeChange: (CrossmixMode) -> Unit,
    onCrossfadeSecondsChange: (Float) -> Unit,
    onPreferHqExtraChange: (Boolean) -> Unit,
    onJioSaavnChange: (Boolean) -> Unit,
    onMonochromeChange: (Boolean) -> Unit,
    onTestBuiltInSources: () -> Unit,
    onAddCustomAddon: (String, String) -> Unit,
    onRemoveCustomAddon: (String) -> Unit,
    onSaveNavidrome: (String, String, String) -> Unit,
    onAutoDownloadLikedChange: (Boolean) -> Unit,
    onAutoDownloadCapChange: (Int) -> Unit,
    onClearAllDownloads: () -> Unit,
    onLyricsLangChange: (String) -> Unit,
    onLyricsAutoTranslateChange: (Boolean) -> Unit,
    onSaveAiConfig: (String, String, String) -> Unit,
    onOpenAudioLab: () -> Unit,
    onConnectListenBrainz: (String) -> Unit,
    onLoginLastFm: (String, String, String, String) -> Unit,
    onDisconnectLastFm: () -> Unit,
    onSaveDiscordPresence: (String, Boolean) -> Unit,
    onTelemetryEnabledChange: (Boolean) -> Unit,
    onCheckForUpdates: () -> Unit,
    updateStatusText: String?,
    isSendingFeedback: Boolean = false,
    onSendFeedback: (category: String, message: String, includeDiagnostics: Boolean, onSuccess: () -> Unit) -> Unit,
    onShareFeedbackFallback: (String) -> Unit,
    onBuildDiagnosticText: (String) -> String
) {
    var showAddAddonDialog by remember { mutableStateOf(false) }
    var showNavidromeDialog by remember { mutableStateOf(false) }
    var showAiDialog by remember { mutableStateOf(false) }
    var showListenBrainzDialog by remember { mutableStateOf(false) }
    var showLastFmDialog by remember { mutableStateOf(false) }
    var showDiscordDialog by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                Text("Settings", style = MaterialTheme.typography.headlineMedium)
            }
        }

        if (statusMessage != null) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = settings.liquidGlassEnabled, shape = RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(statusMessage, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = onClearStatus, modifier = Modifier.align(Alignment.End)) {
                        Text("Dismiss")
                    }
                }
            }
        }

        item {
            SettingsCard(
                liquidGlass = settings.liquidGlassEnabled,
                title = "Cosmic Audio Engines"
            ) {
                SettingToggleRow(
                    title = "Prefer Mars 320k / Saturn FLAC",
                    subtitle = "Automatically upgrade Jupiter tracks via Mercury, Saturn, or Mars 320k when matched",
                    checked = settings.preferHighQualityExtraSources,
                    onCheckedChange = onPreferHqExtraChange
                )
                SettingToggleRow(
                    title = "Mars Engine (320 kbps AAC)",
                    subtitle = "High-speed global & Indian orbit streaming",
                    checked = settings.jioSaavnEnabled,
                    onCheckedChange = onJioSaavnChange
                )
                SettingToggleRow(
                    title = "Saturn Engine (FLAC Lossless)",
                    subtitle = "Check lossless studio stream when reachable",
                    checked = settings.monochromeEnabled,
                    onCheckedChange = onMonochromeChange
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(onClick = onTestBuiltInSources, modifier = Modifier.weight(1f)) {
                        Text("Test Engines")
                    }
                    Button(onClick = { showAddAddonDialog = true }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Text(" Add Mercury")
                    }
                }
                if (addons.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    addons.forEach { addon ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(addon.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = addon.baseUrl,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onRemoveCustomAddon(addon.id) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove extension")
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = { showNavidromeDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val label = if (settings.navidromeUrl.isNotBlank()) {
                        "Neptune Cloud (${settings.navidromeUrl})"
                    } else {
                        "Connect Neptune Private Cloud"
                    }
                    Text(label)
                }
            }
        }

        item {
            SettingsCard(
                liquidGlass = settings.liquidGlassEnabled,
                title = "Offline & Auto-Download"
            ) {
                SettingToggleRow(
                    title = "Auto-download Liked Songs",
                    subtitle = "Automatically cache liked tracks offline at highest available quality",
                    checked = settings.autoDownloadLiked,
                    onCheckedChange = onAutoDownloadLikedChange
                )
                Text("Auto-download Limit", style = MaterialTheme.typography.bodyLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(10, 25, 50, 100, 0).forEach { cap ->
                        val label = if (cap == 0) "Max" else cap.toString()
                        val selected = settings.autoDownloadCap == cap
                        if (selected) {
                            Button(
                                onClick = { onAutoDownloadCapChange(cap) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text(label) }
                        } else {
                            OutlinedButton(
                                onClick = { onAutoDownloadCapChange(cap) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text(label) }
                        }
                    }
                }
                OutlinedButton(onClick = onClearAllDownloads, modifier = Modifier.fillMaxWidth()) {
                    Text("Clear All Offline Downloads")
                }
            }
        }

        item {
            SettingsCard(
                liquidGlass = settings.liquidGlassEnabled,
                title = "Lyrics & AI Translation"
            ) {
                SettingToggleRow(
                    title = "Auto-Translate Lyrics",
                    subtitle = "Automatically translate foreign lyrics (works free out-of-the-box or with BYO AI key)",
                    checked = settings.lyricsAutoTranslate,
                    onCheckedChange = onLyricsAutoTranslateChange
                )
                Text("Target Translation Language", style = MaterialTheme.typography.bodyLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("en" to "EN", "hi" to "HI", "es" to "ES", "ja" to "JA", "ko" to "KO").forEach { (code, label) ->
                        val selected = settings.lyricsTranslationLanguage == code
                        if (selected) {
                            Button(
                                onClick = { onLyricsLangChange(code) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text(label) }
                        } else {
                            OutlinedButton(
                                onClick = { onLyricsLangChange(code) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) { Text(label) }
                        }
                    }
                }
                OutlinedButton(
                    onClick = { showAiDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val label = if (settings.aiApiKey.isNotBlank()) {
                        "Custom AI Provider Active (${settings.aiModel})"
                    } else {
                        "Configure Optional AI Key (OpenRouter / OpenAI)"
                    }
                    Text(label)
                }
            }
        }

        item {
            SettingsCard(liquidGlass = settings.liquidGlassEnabled, title = "Appearance & Liquid Glass") {
                SettingToggleRow(
                    title = "Liquid Glass Blur",
                    subtitle = "Frosted glass pills & hardware RenderEffect surfaces",
                    checked = settings.liquidGlassEnabled,
                    onCheckedChange = onLiquidGlassChange
                )
                SettingToggleRow(
                    title = "Pure Black AMOLED",
                    subtitle = "True #000000 canvas for OLED panels",
                    checked = settings.pureBlackAmoled,
                    onCheckedChange = onPureBlackChange
                )
                SettingToggleRow(
                    title = "Dynamic Artwork Theme",
                    subtitle = "Tint player & ambient backdrop from album cover",
                    checked = settings.dynamicArtworkColors,
                    onCheckedChange = onDynamicArtworkChange
                )
            }
        }

        item {
            SettingsCard(liquidGlass = settings.liquidGlassEnabled, title = "Jupiter Streaming Tier") {
                AudioQualityTier.entries.forEach { tier ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onQualityChange(tier) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.audioQuality == tier,
                            onClick = { onQualityChange(tier) }
                        )
                        Text(tier.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }

        item {
            SettingsCard(liquidGlass = settings.liquidGlassEnabled, title = "Smart DJ & Crossmix") {
                Button(
                    onClick = onOpenAudioLab,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Pro Audio Lab & 10-Band EQ")
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Transition Duration: ${settings.crossfadeSeconds.roundToInt()}s",
                    style = MaterialTheme.typography.bodyLarge
                )
                Slider(
                    value = settings.crossfadeSeconds,
                    onValueChange = onCrossfadeSecondsChange,
                    valueRange = 0f..12f
                )
                Spacer(Modifier.height(4.dp))
                CrossmixMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onCrossmixModeChange(mode) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.crossmixMode == mode,
                            onClick = { onCrossmixModeChange(mode) }
                        )
                        Column {
                            Text(mode.title, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = mode.subtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        item {
            SettingsCard(
                liquidGlass = settings.liquidGlassEnabled,
                title = "Ecosystem Sync & Scrobbling"
            ) {
                OutlinedButton(
                    onClick = { showListenBrainzDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (settings.listenBrainzToken.isNotBlank()) "ListenBrainz Connected"
                        else "Connect ListenBrainz Scrobbling"
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showLastFmDialog = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            if (settings.lastFmUsername.isNotBlank()) "Last.fm (${settings.lastFmUsername})"
                            else "Connect Last.fm"
                        )
                    }
                    if (settings.lastFmSessionKey.isNotBlank()) {
                        TextButton(onClick = onDisconnectLastFm) { Text("Sign Out") }
                    }
                }
                SettingToggleRow(
                    title = "Discord Rich Presence",
                    subtitle = if (settings.discordToken.isNotBlank()) "Show live track status on Discord" else "Optional • configure user token below",
                    checked = settings.discordPresenceEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled && settings.discordToken.isBlank()) {
                            showDiscordDialog = true
                        } else {
                            onSaveDiscordPresence(
                                settings.discordToken,
                                enabled
                            )
                        }
                    }
                )
                OutlinedButton(
                    onClick = { showDiscordDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (settings.discordToken.isNotBlank()) "Update Discord Token" else "Set Discord User Token")
                }
            }
        }

        item {
            SettingsCard(liquidGlass = settings.liquidGlassEnabled, title = "Updates & Privacy") {
                SettingToggleRow(
                    title = "Anonymous Crash & Usage Stats",
                    subtitle = "Helps improve stability without personal data or listening history",
                    checked = settings.telemetryEnabled,
                    onCheckedChange = onTelemetryEnabledChange
                )
                if (!updateStatusText.isNullOrBlank()) {
                    Text(
                        text = updateStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = onCheckForUpdates,
                        modifier = Modifier.weight(1f)
                    ) { Text("Check Updates") }
                    OutlinedButton(
                        onClick = { showFeedbackDialog = true },
                        modifier = Modifier.weight(1f)
                    ) { Text("Send Feedback") }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "About",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                SonglyAboutShowcaseCard(
                    versionName = com.songly.music.BuildConfig.VERSION_NAME
                )
            }
        }
    }

    if (showListenBrainzDialog) {
        var token by remember { mutableStateOf(settings.listenBrainzToken) }
        AlertDialog(
            onDismissRequest = { showListenBrainzDialog = false },
            title = { Text("ListenBrainz Scrobbling") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Paste your User Token from listenbrainz.org/settings/ (leave blank to disconnect).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SecretOutlinedField(
                        value = token,
                        onValueChange = { token = it },
                        label = "User Token"
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onConnectListenBrainz(token)
                        showListenBrainzDialog = false
                    }
                ) { Text("Verify & Save") }
            },
            dismissButton = {
                TextButton(onClick = { showListenBrainzDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showLastFmDialog) {
        var apiKey by remember { mutableStateOf(settings.lastFmApiKey) }
        var apiSecret by remember { mutableStateOf(settings.lastFmApiSecret) }
        var user by remember { mutableStateOf(settings.lastFmUsername) }
        var pass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showLastFmDialog = false },
            title = { Text("Last.fm Scrobbler Sign In") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("Last.fm API Key") }, singleLine = true)
                    SecretOutlinedField(value = apiSecret, onValueChange = { apiSecret = it }, label = "Shared Secret")
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Username") }, singleLine = true)
                    SecretOutlinedField(value = pass, onValueChange = { pass = it }, label = "Password")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onLoginLastFm(apiKey, apiSecret, user, pass)
                        showLastFmDialog = false
                    }
                ) { Text("Sign In") }
            },
            dismissButton = {
                TextButton(onClick = { showLastFmDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showDiscordDialog) {
        var dToken by remember { mutableStateOf(settings.discordToken) }
        AlertDialog(
            onDismissRequest = { showDiscordDialog = false },
            title = { Text("Discord Rich Presence") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Optional: paste your Discord User Token to display \"Listening to Songly\" on your profile (advanced feature, use at your own risk).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SecretOutlinedField(
                        value = dToken,
                        onValueChange = { dToken = it },
                        label = "Discord User Token"
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveDiscordPresence(dToken, dToken.isNotBlank())
                        showDiscordDialog = false
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscordDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showFeedbackDialog) {
        var selectedCategory by remember { mutableStateOf("feature") }
        var feedbackNote by remember { mutableStateOf("") }
        var includeDiagnostics by remember { mutableStateOf(true) }
        val ctx = LocalContext.current
        AlertDialog(
            onDismissRequest = { if (!isSendingFeedback) showFeedbackDialog = false },
            title = { Text("Send Feedback to Sadik") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Goes straight to Sadik's Applix inbox — zero email needed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "feature" to "Idea",
                            "bug" to "Bug",
                            "general" to "Other"
                        ).forEach { (slug, label) ->
                            FilterChip(
                                selected = selectedCategory == slug,
                                onClick = { if (!isSendingFeedback) selectedCategory = slug },
                                label = { Text(label) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = feedbackNote,
                        onValueChange = { feedbackNote = it },
                        label = { Text("Write suggestion or bug...") },
                        minLines = 3,
                        maxLines = 5,
                        enabled = !isSendingFeedback,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isSendingFeedback) {
                                includeDiagnostics = !includeDiagnostics
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Include device info & diagnostics",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Android version & non-personal errors only",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = includeDiagnostics,
                            onCheckedChange = { if (!isSendingFeedback) includeDiagnostics = it }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            enabled = !isSendingFeedback,
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(
                                    ClipData.newPlainText("Songly Diagnostics", onBuildDiagnosticText(feedbackNote))
                                )
                            }
                        ) { Text("Copy Diagnostics") }
                        TextButton(
                            enabled = !isSendingFeedback,
                            onClick = {
                                showFeedbackDialog = false
                                onShareFeedbackFallback(feedbackNote)
                            }
                        ) { Text("GitHub / Other") }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = feedbackNote.isNotBlank() && !isSendingFeedback,
                    onClick = {
                        onSendFeedback(selectedCategory, feedbackNote, includeDiagnostics) {
                            showFeedbackDialog = false
                        }
                    }
                ) {
                    Text(if (isSendingFeedback) "Sending..." else "Send Directly")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isSendingFeedback,
                    onClick = { showFeedbackDialog = false }
                ) { Text("Cancel") }
            }
        )
    }

    if (showAddAddonDialog) {
        var name by remember { mutableStateOf("320kbps Extension") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddAddonDialog = false },
            title = { Text("Add Extension Server") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Server URL (https://...)") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onAddCustomAddon(name, url)
                        showAddAddonDialog = false
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAddAddonDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showNavidromeDialog) {
        var url by remember { mutableStateOf(settings.navidromeUrl) }
        var user by remember { mutableStateOf(settings.navidromeUser) }
        var pass by remember { mutableStateOf(settings.navidromePassword) }
        AlertDialog(
            onDismissRequest = { showNavidromeDialog = false },
            title = { Text("Neptune Cloud Server") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Server URL") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("Username") },
                        singleLine = true
                    )
                    SecretOutlinedField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = "Password"
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveNavidrome(url, user, pass)
                        showNavidromeDialog = false
                    }
                ) { Text("Connect") }
            },
            dismissButton = {
                TextButton(onClick = { showNavidromeDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showAiDialog) {
        var baseUrl by remember { mutableStateOf(settings.aiBaseUrl) }
        var apiKey by remember { mutableStateOf(settings.aiApiKey) }
        var model by remember { mutableStateOf(settings.aiModel) }
        AlertDialog(
            onDismissRequest = { showAiDialog = false },
            title = { Text("AI Translation Provider (Optional)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("Model ID") },
                        singleLine = true
                    )
                    SecretOutlinedField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = "API Key (leave blank for free Translate)"
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveAiConfig(baseUrl, apiKey, model)
                        showAiDialog = false
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAiDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SettingsCard(
    liquidGlass: Boolean,
    title: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        content()
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SecretOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String
) {
    var revealed by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { revealed = !revealed }) {
                Icon(
                    imageVector = if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (revealed) "Hide secret" else "Show secret"
                )
            }
        }
    )
}
