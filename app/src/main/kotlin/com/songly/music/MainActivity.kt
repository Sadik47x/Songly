package com.songly.music

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.MiniPlayerBar
import com.songly.music.core.ui.glass.AmbientMeshBackground
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.core.ui.theme.SonglyTheme
import com.songly.music.core.ui.theme.rememberArtworkAccentColor
import com.songly.music.playback.PlaybackCoordinator
import com.songly.music.social.SocialNotificationManager
import com.songly.music.social.SocialSyncCoordinator
import com.songly.music.social.SyncRole
import com.songly.music.ui.components.SonglyAboutModal
import com.songly.music.ui.screens.ArtistProfileScreen
import com.songly.music.ui.screens.AudioLabScreen
import com.songly.music.ui.screens.FlowScreen
import com.songly.music.ui.screens.FullPlayerSheet
import com.songly.music.ui.screens.HomeScreen
import com.songly.music.ui.screens.LibraryScreen
import com.songly.music.ui.screens.SearchScreen
import com.songly.music.ui.screens.SettingsScreen
import com.songly.music.ui.screens.SmartDjScreen
import com.songly.music.ui.screens.SocialSyncScreen
import com.songly.music.ui.screens.WrappedScreen
import com.songly.music.ui.viewmodel.ArtistViewModel
import com.songly.music.ui.viewmodel.AudioLabViewModel
import com.songly.music.ui.viewmodel.HomeViewModel
import com.songly.music.ui.viewmodel.LibraryViewModel
import com.songly.music.ui.viewmodel.PlaybackViewModel
import com.songly.music.ui.viewmodel.SearchViewModel
import com.songly.music.ui.viewmodel.SettingsViewModel
import com.songly.music.ui.viewmodel.SmartDjViewModel
import com.songly.music.ui.viewmodel.SocialSyncViewModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private enum class SonglyRoute(val route: String, val label: String, val icon: ImageVector) {
    HOME("home", "Home", Icons.Rounded.Home),
    FLOW("flow", "Flow", Icons.Rounded.GraphicEq),
    SEARCH("search", "Search", Icons.Rounded.Search),
    LIBRARY("library", "Library", Icons.Rounded.LibraryMusic)
}

private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_AUDIO_LAB = "audio_lab"
private const val ROUTE_SMART_DJ = "smart_dj"
private const val ROUTE_WRAPPED = "wrapped"
private const val ROUTE_SOCIAL = "social"
private const val ROUTE_ARTIST = "artist/{query}/{browseId}"

private data class PendingSocialLaunch(
    val action: String,
    val friendHandle: String?,
    val partyPin: String?,
    val inviteId: String?,
    val seq: Long = System.nanoTime()
)

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var playbackCoordinator: PlaybackCoordinator
    @Inject lateinit var socialSyncCoordinator: SocialSyncCoordinator

    private val pendingSocialLaunch = MutableStateFlow<PendingSocialLaunch?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleSocialIntent(intent)
        setContent {
            SonglyRoot(
                pendingSocialLaunchFlow = pendingSocialLaunch,
                onConsumeSocialLaunch = { cmd ->
                    pendingSocialLaunch.value = null
                    socialSyncCoordinator.handleNotificationLaunchAction(
                        action = cmd.action,
                        friendHandle = cmd.friendHandle,
                        partyPin = cmd.partyPin,
                        inviteId = cmd.inviteId
                    )
                },
                onMoveTaskToBack = { moveTaskToBack(true) }
            )
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) {
            val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager
            val noActiveAppTasks = runCatching { am?.appTasks?.isEmpty() == true }.getOrDefault(false)
            if (isFinishing || noActiveAppTasks) {
                playbackCoordinator.stopAllPlaybackOnTaskRemoved(fromService = false)
                socialSyncCoordinator.leaveOrStop()
            }
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSocialIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        playbackCoordinator.setUiVisible(true)
        socialSyncCoordinator.setAppForeground(true)
    }

    override fun onStop() {
        playbackCoordinator.setUiVisible(false)
        socialSyncCoordinator.setAppForeground(false)
        super.onStop()
    }

    private fun handleSocialIntent(intent: Intent?) {
        val action = intent?.getStringExtra(SocialNotificationManager.EXTRA_SOCIAL_ACTION) ?: return
        pendingSocialLaunch.value = PendingSocialLaunch(
            action = action,
            friendHandle = intent.getStringExtra(SocialNotificationManager.EXTRA_FRIEND_HANDLE),
            partyPin = intent.getStringExtra(SocialNotificationManager.EXTRA_PARTY_PIN),
            inviteId = intent.getStringExtra(SocialNotificationManager.EXTRA_INVITE_ID)
        )
        intent.removeExtra(SocialNotificationManager.EXTRA_SOCIAL_ACTION)
        intent.removeExtra(SocialNotificationManager.EXTRA_FRIEND_HANDLE)
        intent.removeExtra(SocialNotificationManager.EXTRA_PARTY_PIN)
        intent.removeExtra(SocialNotificationManager.EXTRA_INVITE_ID)
    }
}

@Composable
private fun SonglyRoot(
    pendingSocialLaunchFlow: StateFlow<PendingSocialLaunch?>,
    onConsumeSocialLaunch: (PendingSocialLaunch) -> Unit,
    onMoveTaskToBack: () -> Unit
) {
    val settingsVm: SettingsViewModel = hiltViewModel()
    val playbackVm: PlaybackViewModel = hiltViewModel()
    val homeVm: HomeViewModel = hiltViewModel()
    val searchVm: SearchViewModel = hiltViewModel()
    val libraryVm: LibraryViewModel = hiltViewModel()
    val socialVm: SocialSyncViewModel = hiltViewModel()

    val settings by settingsVm.settings.collectAsStateWithLifecycle()
    val addons by settingsVm.customAddons.collectAsStateWithLifecycle()
    val settingsStatus by settingsVm.statusMessage.collectAsStateWithLifecycle()
    val isSendingFeedback by settingsVm.isSendingFeedback.collectAsStateWithLifecycle()
    val updateState by settingsVm.updateState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                settingsVm.checkUpdatesOnLaunch()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val playbackState by playbackVm.uiState.collectAsStateWithLifecycle()
    val dspState by playbackVm.dspState.collectAsStateWithLifecycle()
    val bassLevelRms by playbackVm.bassLevelRms.collectAsStateWithLifecycle()
    val lyricsState by playbackVm.lyricsState.collectAsStateWithLifecycle()
    val downloads by playbackVm.downloads.collectAsStateWithLifecycle()
    val autoCutConfig by playbackVm.autoCutMixConfig.collectAsStateWithLifecycle()
    val djCrossmixTelemetry by playbackVm.crossmixTelemetry.collectAsStateWithLifecycle()
    val homeState by homeVm.uiState.collectAsStateWithLifecycle()
    val searchState by searchVm.uiState.collectAsStateWithLifecycle()
    val libraryState by libraryVm.uiState.collectAsStateWithLifecycle()
    val playlists by playbackVm.playlists.collectAsStateWithLifecycle()
    val socialState by socialVm.syncState.collectAsStateWithLifecycle()
    val appContext = LocalContext.current
    val isPartyHostOnlyLocked = socialState.role == SyncRole.GUEST &&
        socialState.isConnected &&
        !socialState.allowParticipantControl
    val lockedHostLabel = socialState.hostName.ifBlank { "Host" }

    fun guardPartyPlaybackLock(action: () -> Unit) {
        if (isPartyHostOnlyLocked) {
            Toast.makeText(
                appContext,
                "You are on $lockedHostLabel's Party (Host Only) — leave party to play solo",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            action()
        }
    }

    val accentColor = rememberArtworkAccentColor(
        artworkUrl = playbackState.currentTrack?.artworkUrl,
        enabled = settings.dynamicArtworkColors
    )

    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        libraryVm.onPermissionResult(granted)
    }

    var playerExpanded by remember { mutableStateOf(false) }
    var playlistTargetTrack by remember { mutableStateOf<Track?>(null) }
    val shouldShowWelcome by settingsVm.shouldShowWelcome.collectAsStateWithLifecycle()
    var welcomeDismissedThisSession by rememberSaveable { mutableStateOf(false) }
    val shouldPromptNotification by settingsVm.shouldPromptNotification.collectAsStateWithLifecycle()
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        settingsVm.markNotifPrompted()
    }

    LaunchedEffect(shouldPromptNotification, shouldShowWelcome, welcomeDismissedThisSession) {
        if (!shouldPromptNotification) return@LaunchedEffect
        if (shouldShowWelcome && !welcomeDismissedThisSession) return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                settingsVm.markNotifPrompted()
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                settingsVm.markNotifPrompted()
            }
        } else {
            settingsVm.markNotifPrompted()
        }
    }

    BackHandler(enabled = playerExpanded) {
        playerExpanded = false
    }

    val navController = rememberNavController()
    val pendingLaunch by pendingSocialLaunchFlow.collectAsStateWithLifecycle()

    LaunchedEffect(pendingLaunch) {
        val cmd = pendingLaunch ?: return@LaunchedEffect
        welcomeDismissedThisSession = true
        settingsVm.markWelcomeSeen(BuildConfig.VERSION_CODE)
        if (navController.currentDestination?.route != ROUTE_SOCIAL) {
            navController.navigate(ROUTE_SOCIAL) {
                launchSingleTop = true
            }
        }
        onConsumeSocialLaunch(cmd)
    }

    LaunchedEffect(playerExpanded, playbackState.currentTrack != null) {
        val active = playerExpanded && playbackState.currentTrack != null
        playbackVm.setHighPrecisionTicker(active)
        playbackVm.setPlayerGlowObserved(active)
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: SonglyRoute.HOME.route

    LaunchedEffect(currentRoute) {
        if (currentRoute == SonglyRoute.HOME.route) {
            homeVm.refreshIfStale()
        }
    }

    BackHandler(
        enabled = !playerExpanded &&
            currentRoute == SonglyRoute.HOME.route &&
            playbackState.isPlaying
    ) {
        onMoveTaskToBack()
    }
    val showBottomChrome = currentRoute != SonglyRoute.FLOW.route &&
        currentRoute != ROUTE_SETTINGS &&
        currentRoute != ROUTE_AUDIO_LAB &&
        currentRoute != ROUTE_SMART_DJ &&
        currentRoute != ROUTE_WRAPPED &&
        currentRoute != ROUTE_SOCIAL &&
        currentRoute != ROUTE_ARTIST

    val navigateToArtist: (String, String) -> Unit = { artistName, browseId ->
        val cleanName = artistName.split(",", "&", "feat.", "ft.", ignoreCase = true)
            .first()
            .trim()
            .ifBlank { artistName.trim() }
        if (cleanName.isNotBlank() || browseId.isNotBlank()) {
            playerExpanded = false
            val qEnc = Uri.encode(cleanName.ifBlank { "_" })
            val bEnc = Uri.encode(browseId.ifBlank { "_" })
            navController.navigate("artist/$qEnc/$bEnc") {
                launchSingleTop = true
            }
        }
    }

    val contentBottomPadding = PaddingValues(
        bottom = when {
            !showBottomChrome -> 0.dp
            playbackState.currentTrack != null -> 164.dp
            else -> 92.dp
        }
    )

    SonglyTheme(
        pureBlack = settings.pureBlackAmoled,
        accentColor = accentColor
    ) {
        AmbientMeshBackground(
            accentColor = accentColor,
            pureBlack = settings.pureBlackAmoled,
            modifier = Modifier.fillMaxSize()
        ) {
            NavHost(
                navController = navController,
                startDestination = SonglyRoute.HOME.route,
                modifier = Modifier.fillMaxSize()
            ) {
                composable(SonglyRoute.HOME.route) {
                    HomeScreen(
                        uiState = homeState,
                        currentTrackId = playbackState.currentTrack?.id,
                        downloads = downloads,
                        liquidGlass = settings.liquidGlassEnabled,
                        bottomPadding = contentBottomPadding,
                        onRefresh = homeVm::refresh,
                        onSelectMood = homeVm::selectMood,
                        onSelectChartCountry = homeVm::selectChartCountry,
                        onOpenFlow = { navController.navigate(SonglyRoute.FLOW.route) },
                        onOpenSmartDj = { navController.navigate(ROUTE_SMART_DJ) },
                        onOpenWrapped = { navController.navigate(ROUTE_WRAPPED) },
                        onOpenSocial = { navController.navigate(ROUTE_SOCIAL) },
                        onOpenAudioLab = { navController.navigate(ROUTE_AUDIO_LAB) },
                        onOpenSettings = { navController.navigate(ROUTE_SETTINGS) },
                        onPlayRadio = { track -> guardPartyPlaybackLock { playbackVm.playRadio(track) } },
                        onPlayQueue = { tracks, idx -> guardPartyPlaybackLock { playbackVm.playQueue(tracks, idx) } },
                        onPlayNext = { track -> guardPartyPlaybackLock { playbackVm.playNext(track) } },
                        onAddToPlaylist = { playlistTargetTrack = it },
                        onDownloadTrack = playbackVm::downloadTrack,
                        onRemoveDownload = playbackVm::removeDownload
                    )
                }

                composable(SonglyRoute.FLOW.route) {
                    FlowScreen(
                        initialTracks = homeState.flowFeed,
                        playbackState = playbackState,
                        lyricsState = lyricsState,
                        downloads = downloads,
                        onPlayTrackInFlow = { tracks, idx -> guardPartyPlaybackLock { playbackVm.playQueue(tracks, idx) } },
                        onTogglePlayPause = { guardPartyPlaybackLock { playbackVm.togglePlayPause() } },
                        onToggleLike = playbackVm::toggleLikeTrack,
                        onPlayNext = { track -> guardPartyPlaybackLock { playbackVm.playNext(track) } },
                        onAddToPlaylist = { playlistTargetTrack = it },
                        onDownloadTrack = playbackVm::downloadTrack,
                        onExpandRadio = homeVm::expandFlowRadio,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(SonglyRoute.SEARCH.route) {
                    SearchScreen(
                        uiState = searchState,
                        currentTrackId = playbackState.currentTrack?.id,
                        downloads = downloads,
                        liquidGlass = settings.liquidGlassEnabled,
                        bottomPadding = contentBottomPadding,
                        onQueryChange = searchVm::onQueryChanged,
                        onSubmitSearch = searchVm::onSubmitQuery,
                        onClearRecent = searchVm::clearHistory,
                        onFilterSelect = searchVm::onFilterSelected,
                        onOpenArtist = navigateToArtist,
                        onPlayRadio = { track ->
                            guardPartyPlaybackLock {
                                searchVm.recordCurrentQuery()
                                playbackVm.playRadio(track)
                            }
                        },
                        onPlayNext = { track -> guardPartyPlaybackLock { playbackVm.playNext(track) } },
                        onToggleLike = playbackVm::toggleLikeTrack,
                        onAddToPlaylist = { playlistTargetTrack = it },
                        onDownloadTrack = playbackVm::downloadTrack,
                        onRemoveDownload = playbackVm::removeDownload
                    )
                }

                composable(SonglyRoute.LIBRARY.route) {
                    LibraryScreen(
                        uiState = libraryState,
                        currentTrackId = playbackState.currentTrack?.id,
                        downloads = downloads,
                        liquidGlass = settings.liquidGlassEnabled,
                        bottomPadding = contentBottomPadding,
                        onSelectTab = libraryVm::selectTab,
                        onRequestAudioPermission = remember(permissionLauncher, audioPermission) {
                            { permissionLauncher.launch(audioPermission) }
                        },
                        onScanLocal = libraryVm::scanDeviceMusic,
                        onCreatePlaylist = remember(libraryVm) { { libraryVm.createPlaylist(it) } },
                        onRenamePlaylist = libraryVm::renamePlaylist,
                        onDeletePlaylist = libraryVm::deletePlaylist,
                        observePlaylistTracks = libraryVm::observePlaylistTracks,
                        onPlayQueue = { tracks, idx -> guardPartyPlaybackLock { playbackVm.playQueue(tracks, idx) } },
                        onPlayNext = { track -> guardPartyPlaybackLock { playbackVm.playNext(track) } },
                        onToggleLike = playbackVm::toggleLikeTrack,
                        onOpenArtist = navigateToArtist,
                        onAddToPlaylist = { playlistTargetTrack = it },
                        onDownloadTrack = playbackVm::downloadTrack,
                        onRemoveDownload = libraryVm::removeOfflineTrack,
                        onClearAllOffline = libraryVm::clearAllOffline,
                        onImportSpotifyLink = libraryVm::importSpotifyPlaylist,
                        onDismissImportMessage = libraryVm::clearImportMessage
                    )
                }

                composable(ROUTE_SETTINGS) {
                    SettingsScreen(
                        settings = settings,
                        addons = addons,
                        statusMessage = settingsStatus,
                        onClearStatus = settingsVm::clearStatusMessage,
                        onBack = { navController.popBackStack() },
                        onPureBlackChange = settingsVm::setPureBlackAmoled,
                        onLiquidGlassChange = settingsVm::setLiquidGlassEnabled,
                        onDynamicArtworkChange = settingsVm::setDynamicArtworkColors,
                        onQualityChange = settingsVm::setAudioQuality,
                        onCrossmixModeChange = settingsVm::setCrossmixMode,
                        onCrossfadeSecondsChange = settingsVm::setCrossfadeSeconds,
                        onPreferHqExtraChange = settingsVm::setPreferHighQualityExtraSources,
                        onJioSaavnChange = settingsVm::setJioSaavnEnabled,
                        onMonochromeChange = settingsVm::setMonochromeEnabled,
                        onTestBuiltInSources = settingsVm::testBuiltInSources,
                        onAddCustomAddon = settingsVm::addCustomAddon,
                        onRemoveCustomAddon = settingsVm::removeCustomAddon,
                        onSaveNavidrome = settingsVm::saveAndTestNavidrome,
                        onAutoDownloadLikedChange = settingsVm::setAutoDownloadLiked,
                        onAutoDownloadCapChange = settingsVm::setAutoDownloadCap,
                        onClearAllDownloads = settingsVm::clearAllDownloads,
                        onLyricsLangChange = settingsVm::setLyricsTranslationLanguage,
                        onLyricsAutoTranslateChange = settingsVm::setLyricsAutoTranslate,
                        onSaveAiConfig = settingsVm::setAiConfig,
                        onOpenAudioLab = { navController.navigate(ROUTE_AUDIO_LAB) },
                        onConnectListenBrainz = settingsVm::connectListenBrainz,
                        onLoginLastFm = settingsVm::loginLastFm,
                        onDisconnectLastFm = settingsVm::disconnectLastFm,
                        onSaveDiscordPresence = settingsVm::saveDiscordPresence,
                        onTelemetryEnabledChange = settingsVm::setTelemetryEnabled,
                        onCheckForUpdates = { settingsVm.checkForUpdates(manual = true) },
                        updateStatusText = updateState.statusMessage,
                        isSendingFeedback = isSendingFeedback,
                        onSendFeedback = settingsVm::sendFeedback,
                        onShareFeedbackFallback = settingsVm::shareFeedbackFallback,
                        onBuildDiagnosticText = settingsVm::buildDiagnosticText
                    )
                }

                composable(ROUTE_AUDIO_LAB) {
                    val audioLabVm: AudioLabViewModel = hiltViewModel()
                    val dspState by audioLabVm.dspState.collectAsStateWithLifecycle()
                    val labSettings by audioLabVm.settings.collectAsStateWithLifecycle()
                    val audioLevelRms by audioLabVm.audioLevelRms.collectAsStateWithLifecycle()
                    val crossmixTelemetry by audioLabVm.crossmixTelemetry.collectAsStateWithLifecycle()

                    AudioLabScreen(
                        dspState = dspState,
                        settings = labSettings,
                        audioLevelRms = audioLevelRms,
                        crossmixTelemetry = crossmixTelemetry,
                        onBack = { navController.popBackStack() },
                        onEqEnabledChange = audioLabVm::setEqEnabled,
                        onPresetSelect = audioLabVm::applyPreset,
                        onBandGainChange = audioLabVm::setBandGain,
                        onPreampChange = audioLabVm::setPreampDb,
                        onBassBoostChange = audioLabVm::setBassBoost,
                        onSpatialWidthChange = audioLabVm::setSpatialWidth,
                        onLoudnessChange = audioLabVm::setLoudnessNormalize,
                        onSkipSilenceChange = audioLabVm::setSkipSilence,
                        onSlowedReverbChange = audioLabVm::setSlowedReverbEnabled,
                        onEightDChange = audioLabVm::setEightDEnabled,
                        onKaraokeModeChange = audioLabVm::setKaraokeModeEnabled,
                        onBeatGlowChange = audioLabVm::setBeatGlowEnabled,
                        onCrossmixModeChange = audioLabVm::setCrossmixMode,
                        onCrossfadeSecondsChange = audioLabVm::setCrossfadeSeconds,
                        onResetDsp = audioLabVm::resetDsp
                    )
                }

                composable(ROUTE_SMART_DJ) {
                    val smartDjVm: SmartDjViewModel = hiltViewModel()
                    val djState by smartDjVm.djState.collectAsStateWithLifecycle()
                    val tasteSummary by smartDjVm.tasteSummary.collectAsStateWithLifecycle()
                    val exclusions by smartDjVm.exclusions.collectAsStateWithLifecycle()

                    SmartDjScreen(
                        djState = djState,
                        tasteSummary = tasteSummary,
                        exclusions = exclusions,
                        settings = settings,
                        autoCutConfig = autoCutConfig,
                        crossmixTelemetry = djCrossmixTelemetry,
                        currentTrackId = playbackState.currentTrack?.id,
                        downloads = downloads,
                        onBack = { navController.popBackStack() },
                        onOpenWrapped = { navController.navigate(ROUTE_WRAPPED) },
                        onPromptChange = smartDjVm::onPromptChanged,
                        onGenerateMix = smartDjVm::generateMix,
                        onPlayAutoCutMix = { tracks, cutSec, mixMode ->
                            guardPartyPlaybackLock {
                                playbackVm.playAutoCutMix(tracks, cutSec, mixMode = mixMode)
                            }
                        },
                        onPlayQueue = { tracks, idx -> guardPartyPlaybackLock { playbackVm.playQueue(tracks, idx) } },
                        onPlayRadio = { track -> guardPartyPlaybackLock { playbackVm.playRadio(track) } },
                        onPlayNext = { track -> guardPartyPlaybackLock { playbackVm.playNext(track) } },
                        onToggleLike = playbackVm::toggleLikeTrack,
                        onOpenArtist = navigateToArtist,
                        onAddToPlaylist = { playlistTargetTrack = it },
                        onExcludeTrack = smartDjVm::excludeTrack,
                        onUnexclude = smartDjVm::unexclude,
                        onDownloadTrack = playbackVm::downloadTrack,
                        onRemoveDownload = playbackVm::removeDownload
                    )
                }

                composable(ROUTE_WRAPPED) {
                    val smartDjVm: SmartDjViewModel = hiltViewModel()
                    val tasteSummary by smartDjVm.tasteSummary.collectAsStateWithLifecycle()

                    WrappedScreen(
                        summary = tasteSummary,
                        liquidGlass = settings.liquidGlassEnabled,
                        onPlayTrack = { track -> guardPartyPlaybackLock { playbackVm.playRadio(track) } },
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(ROUTE_SOCIAL) {
                    val socialPlaybackState by socialVm.playbackState.collectAsStateWithLifecycle()

                    SocialSyncScreen(
                        syncState = socialState,
                        playbackState = socialPlaybackState,
                        defaultDeviceName = socialVm.defaultDeviceName(),
                        liquidGlass = settings.liquidGlassEnabled,
                        onBack = { navController.popBackStack() },
                        onSetSocialUiOpen = socialVm::setSocialUiOpen,
                        onSetNotificationsEnabled = socialVm::setNotificationsEnabled,
                        onSetRequireEntryApproval = socialVm::setRequireEntryApproval,
                        onSetAllowParticipantControl = socialVm::setAllowParticipantControl,
                        onSetAllowGuestQueueSuggestions = socialVm::setAllowGuestQueueSuggestions,
                        onSearchTracksForPartyQueue = socialVm::searchTracksForPartyQueue,
                        onSuggestTrackToParty = socialVm::suggestTrackToParty,
                        onApproveQueueSuggestion = socialVm::approveQueueSuggestion,
                        onDeclineQueueSuggestion = socialVm::declineQueueSuggestion,
                        onApproveJoinRequest = socialVm::approveJoinRequest,
                        onDeclineJoinRequest = socialVm::declineJoinRequest,
                        onToggleRoomPlayPause = socialVm::toggleRoomPlayPause,
                        onSkipRoomNext = socialVm::skipRoomNext,
                        onSkipRoomPrevious = socialVm::skipRoomPrevious,
                        onClaimUsername = socialVm::claimUsername,
                        onSetRecoveryPin = socialVm::setRecoveryPin,
                        onRestoreUsernameWithPin = socialVm::restoreUsernameWithPin,
                        onSendFriendRequest = socialVm::sendFriendRequest,
                        onAcceptFriendRequest = socialVm::acceptFriendRequest,
                        onDeclineFriendRequest = socialVm::declineFriendRequest,
                        onRemoveFriend = socialVm::removeFriend,
                        onInviteFriend = socialVm::inviteFriendToParty,
                        onJoinFromInvite = socialVm::joinFromInvite,
                        onDismissInvite = socialVm::dismissInvite,
                        onRefreshInbox = socialVm::refreshInboxNow,
                        onStartOnlineParty = socialVm::startOnlineParty,
                        onJoinOnlineParty = socialVm::joinOnlineParty,
                        onSendReaction = socialVm::sendReaction,
                        onSendChat = socialVm::sendChat,
                        onLeaveOrStop = socialVm::leaveOrStop,
                        onSetPartyAudioOffsetMs = socialVm::setPartyAudioOffsetMs,
                        onOpenFriendBlend = socialVm::openFriendBlend,
                        onDismissBlendSheet = socialVm::dismissBlendSheet,
                        onPlayBlendTracks = socialVm::playBlendTracks,
                        onPlayPartyRoomBlend = socialVm::playPartyRoomBlend
                    )
                }

                composable(ROUTE_ARTIST) {
                    val artistVm: ArtistViewModel = hiltViewModel()
                    val artistState by artistVm.uiState.collectAsStateWithLifecycle()

                    ArtistProfileScreen(
                        uiState = artistState,
                        currentTrackId = playbackState.currentTrack?.id,
                        downloads = downloads,
                        bottomPadding = PaddingValues(bottom = 48.dp),
                        onBack = { navController.popBackStack() },
                        onOpenAlbum = artistVm::openCollection,
                        onDismissAlbum = artistVm::dismissCollection,
                        onOpenArtist = navigateToArtist,
                        onPlayQueue = { tracks, idx -> guardPartyPlaybackLock { playbackVm.playQueue(tracks, idx) } },
                        onPlayRadio = { track -> guardPartyPlaybackLock { playbackVm.playRadio(track) } },
                        onPlayNext = { track -> guardPartyPlaybackLock { playbackVm.playNext(track) } },
                        onToggleLike = playbackVm::toggleLikeTrack,
                        onAddToPlaylist = { playlistTargetTrack = it },
                        onDownloadTrack = playbackVm::downloadTrack,
                        onRemoveDownload = playbackVm::removeDownload
                    )
                }
            }

            if (showBottomChrome) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val activeTrack = playbackState.currentTrack
                    if (activeTrack != null) {
                        val progress = if (playbackState.durationMs > 0L) {
                            playbackState.positionMs.toFloat() / playbackState.durationMs.toFloat()
                        } else {
                            0f
                        }
                        MiniPlayerBar(
                            track = activeTrack,
                            audioBadge = playbackState.activeAudioBadge,
                            isPlaying = playbackState.isPlaying,
                            progress = progress,
                            liquidGlass = settings.liquidGlassEnabled,
                            onExpand = { playerExpanded = true },
                            onTogglePlayPause = playbackVm::togglePlayPause,
                            onSkipNext = playbackVm::skipNext,
                            onClose = playbackVm::dismissMiniPlayer,
                            isPartyControlLocked = isPartyHostOnlyLocked,
                            partyHostName = lockedHostLabel
                        )
                    }

                    GlassBottomNavBar(
                        currentRoute = currentRoute,
                        liquidGlass = settings.liquidGlassEnabled,
                        onSelectRoute = { dest ->
                            if (dest.route != currentRoute) {
                                navController.navigate(dest.route) {
                                    popUpTo(SonglyRoute.HOME.route) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        }
                    )
                }
            }

            AnimatedVisibility(
                visible = playerExpanded && playbackState.currentTrack != null,
                enter = slideInVertically { it },
                exit = slideOutVertically { it }
            ) {
                val activeId = playbackState.currentTrack?.id
                FullPlayerSheet(
                    playbackState = playbackState,
                    lyricsState = lyricsState,
                    downloadEntry = activeId?.let { downloads[it] },
                    accentColor = accentColor,
                    pureBlack = settings.pureBlackAmoled,
                    liquidGlass = settings.liquidGlassEnabled,
                    onCollapse = { playerExpanded = false },
                    onTogglePlayPause = playbackVm::togglePlayPause,
                    onSeekTo = playbackVm::seekTo,
                    onSkipNext = playbackVm::skipNext,
                    onSkipPrevious = playbackVm::skipPrevious,
                    onToggleShuffle = playbackVm::toggleShuffle,
                    onCycleRepeat = playbackVm::cycleRepeat,
                    onToggleLike = playbackVm::toggleLikeCurrent,
                    onDownloadClick = playbackVm::downloadTrack,
                    onRemoveDownloadClick = playbackVm::removeDownload,
                    onSelectQueueIndex = playbackVm::selectQueueIndex,
                    onRemoveFromQueue = playbackVm::removeFromQueue,
                    onMoveQueueItem = playbackVm::moveQueueItem,
                    onAddToPlaylist = { playlistTargetTrack = it },
                    onRefreshLyrics = playbackVm::refreshLyrics,
                    onTranslateLyrics = playbackVm::translateLyrics,
                    onToggleLyricsRomanize = playbackVm::toggleLyricsRomanize,
                    onToggleLyricsLargeText = playbackVm::toggleLyricsLargeText,
                    onOpenLyricsSources = playbackVm::loadAllLyricsSources,
                    onSelectLyricsSource = playbackVm::selectLyricsSource,
                    onSearchManualLyrics = playbackVm::searchManualLyrics,
                    onAdjustLyricsOffset = playbackVm::adjustLyricsOffset,
                    onResetLyricsOffset = playbackVm::resetLyricsOffset,
                    onOpenAudioLab = {
                        playerExpanded = false
                        navController.navigate(ROUTE_AUDIO_LAB)
                    },
                    friends = socialState.friends,
                    inRoomHandles = socialState.inRoomHandles,
                    invitedFriendHandles = socialState.invitedFriendHandles,
                    bassLevelRms = bassLevelRms,
                    beatGlowEnabled = dspState.beatGlowEnabled,
                    partyPin = socialState.pairingPin,
                    isInParty = socialState.role != SyncRole.NONE,
                    isPartyControlLocked = isPartyHostOnlyLocked,
                    partyHostName = lockedHostLabel,
                    queueRequesters = socialState.queueRequesters,
                    onInviteFriend = socialVm::inviteFriendToParty,
                    onSendFriendRequest = socialVm::sendFriendRequest,
                    onStartHostPartyForShare = socialVm::startOwnPartyFromCurrent,
                    onOpenPartyRoom = {
                        playerExpanded = false
                        navController.navigate(ROUTE_SOCIAL) {
                            launchSingleTop = true
                        }
                    },
                    onSetSleepTimerMinutes = playbackVm::setSleepTimerMinutes,
                    onSetSleepAfterCurrentTrack = playbackVm::setSleepAfterCurrentTrack,
                    onCancelSleepTimer = playbackVm::cancelSleepTimer,
                    onOpenArtist = navigateToArtist
                )
            }

            // Minimal clean floating Party Sync room notification pill
            val topBanner = socialState.topBannerEvent
            AnimatedVisibility(
                visible = topBanner != null,
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .zIndex(12f)
                    .statusBarsPadding()
                    .padding(top = 10.dp, start = 18.dp, end = 18.dp)
            ) {
                topBanner?.let { banner ->
                    Surface(
                        onClick = {
                            socialVm.dismissTopBanner()
                            if (currentRoute != ROUTE_SOCIAL) {
                                playerExpanded = false
                                navController.navigate(ROUTE_SOCIAL) {
                                    launchSingleTop = true
                                }
                            }
                        },
                        color = Color(0xFF15151E).copy(alpha = 0.94f),
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (banner.isAccent) Color(0xFF10B981) else MaterialTheme.colorScheme.primary)
                            )
                            Text(
                                text = banner.text,
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    val pendingTrack = playlistTargetTrack
    if (pendingTrack != null) {
        AlertDialog(
            onDismissRequest = { playlistTargetTrack = null },
            title = { Text("Add to Playlist") },
            text = {
                if (playlists.isEmpty()) {
                    Text("Create a playlist in Library first, then add tracks to it.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        playlists.forEach { playlist ->
                            Text(
                                text = playlist.name,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        playbackVm.addTrackToPlaylist(playlist.id, pendingTrack)
                                        playlistTargetTrack = null
                                    }
                                    .padding(12.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { playlistTargetTrack = null }) { Text("Close") }
            }
        )
    }

    val endedPrompt = socialState.endedPartyPrompt
    if (endedPrompt != null) {
        AlertDialog(
            onDismissRequest = socialVm::dismissEndedPartyPrompt,
            containerColor = Color(0xFF121218),
            title = {
                Text(
                    text = "Party Ended",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "${endedPrompt.reason}\n\nPlayback is paused. You can start your own room with this queue and invite others.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.80f)
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        socialVm.startOwnPartyFromCurrent()
                        playerExpanded = false
                        navController.navigate(ROUTE_SOCIAL) {
                            launchSingleTop = true
                        }
                    }
                ) { Text("Start Your Own Room") }
            },
            dismissButton = {
                TextButton(onClick = socialVm::dismissEndedPartyPrompt) { Text("Close") }
            }
        )
    }

    val pendingUpdate = updateState.updateInfo
    val showPendingUpdate = pendingUpdate != null && (pendingUpdate.isMandatory || !updateState.dismissedSoft)

    if (shouldShowWelcome && !welcomeDismissedThisSession && !showPendingUpdate) {
        SonglyAboutModal(
            versionName = BuildConfig.VERSION_NAME,
            onDismiss = {
                welcomeDismissedThisSession = true
                settingsVm.markWelcomeSeen(BuildConfig.VERSION_CODE)
            }
        )
    }

    if (showPendingUpdate) {
        val pendingUpdate = pendingUpdate ?: return@SonglyRoot
        AlertDialog(
            onDismissRequest = {
                if (!pendingUpdate.isMandatory) settingsVm.dismissSoftUpdate()
            },
            properties = DialogProperties(
                dismissOnBackPress = !pendingUpdate.isMandatory,
                dismissOnClickOutside = !pendingUpdate.isMandatory
            ),
            title = {
                Text(
                    text = if (pendingUpdate.isMandatory) {
                        "Required Update v${pendingUpdate.latestVersionName}"
                    } else {
                        "Update Available v${pendingUpdate.latestVersionName}"
                    },
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (pendingUpdate.isMandatory) {
                            "A critical Songly update is required to continue listening smoothly."
                        } else {
                            "A newer build of Songly is ready to install."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (pendingUpdate.releaseNotes.isNotBlank()) {
                        Text(
                            text = pendingUpdate.releaseNotes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (updateState.isDownloading) {
                        LinearProgressIndicator(
                            progress = { updateState.downloadProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (!updateState.statusMessage.isNullOrBlank()) {
                        Text(
                            text = updateState.statusMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = settingsVm::installAvailableUpdate,
                    enabled = !updateState.isDownloading
                ) {
                    Text(if (updateState.isDownloading) "Downloading…" else "Update Now")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (pendingUpdate.releaseUrl.isNotBlank()) {
                        TextButton(onClick = settingsVm::openUpdateReleasePage) {
                            Text("Browser")
                        }
                    }
                    if (!pendingUpdate.isMandatory && !updateState.isDownloading) {
                        TextButton(onClick = settingsVm::dismissSoftUpdate) {
                            Text("Later")
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun GlassBottomNavBar(
    currentRoute: String,
    liquidGlass: Boolean,
    onSelectRoute: (SonglyRoute) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .songlyGlass(
                enabled = liquidGlass,
                shape = RoundedCornerShape(32.dp),
                tintAlpha = 0.72f
            )
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        SonglyRoute.entries.forEach { dest ->
            val selected = currentRoute == dest.route
            val tint = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                Color.White.copy(alpha = 0.65f)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { onSelectRoute(dest) }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = dest.icon,
                    contentDescription = dest.label,
                    tint = tint,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = dest.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = tint,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
