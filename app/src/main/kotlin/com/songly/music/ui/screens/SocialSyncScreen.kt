package com.songly.music.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HowToReg
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songly.music.core.model.PlaybackUiState
import com.songly.music.core.model.Track
import com.songly.music.core.ui.components.ArtworkCover
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.social.FriendStatus
import com.songly.music.social.IncomingPartyInvite
import com.songly.music.social.RoomMemberInfo
import com.songly.music.social.SocialHandleHelper
import com.songly.music.social.SocialSyncUiState
import com.songly.music.social.SyncRole
import kotlin.math.roundToInt

private val QUICK_REACTIONS = listOf("🔥", "❤️", "🎧", "✨", "⚡")

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SocialSyncScreen(
    syncState: SocialSyncUiState,
    playbackState: PlaybackUiState,
    defaultDeviceName: String,
    liquidGlass: Boolean,
    onBack: () -> Unit,
    onSetSocialUiOpen: (Boolean) -> Unit,
    onSetNotificationsEnabled: (Boolean) -> Unit,
    onSetRequireEntryApproval: (Boolean) -> Unit,
    onSetAllowParticipantControl: (Boolean) -> Unit,
    onSetAllowGuestQueueSuggestions: (Boolean) -> Unit = {},
    onSearchTracksForPartyQueue: suspend (String) -> List<Track> = { emptyList() },
    onSuggestTrackToParty: (Track) -> Unit = {},
    onApproveQueueSuggestion: (String, Boolean) -> Unit = { _, _ -> },
    onDeclineQueueSuggestion: (String) -> Unit = {},
    onApproveJoinRequest: (String) -> Unit,
    onDeclineJoinRequest: (String) -> Unit,
    onToggleRoomPlayPause: () -> Unit,
    onSkipRoomNext: () -> Unit,
    onSkipRoomPrevious: () -> Unit,
    onClaimUsername: (String, String) -> Unit,
    onSetRecoveryPin: (String) -> Unit = {},
    onRestoreUsernameWithPin: (String, String) -> Unit = { _, _ -> },
    onSendFriendRequest: (String) -> Unit,
    onAcceptFriendRequest: (String) -> Unit,
    onDeclineFriendRequest: (String) -> Unit,
    onRemoveFriend: (String) -> Unit,
    onInviteFriend: (String) -> Unit,
    onJoinFromInvite: (IncomingPartyInvite) -> Unit,
    onDismissInvite: (String, String) -> Unit,
    onRefreshInbox: () -> Unit,
    onStartOnlineParty: (String, String) -> Unit,
    onJoinOnlineParty: (String, String) -> Unit,
    onSendReaction: (String) -> Unit,
    onSendChat: (String) -> Unit,
    onLeaveOrStop: () -> Unit,
    onSetPartyAudioOffsetMs: (Int) -> Unit = {},
    onOpenFriendBlend: (String) -> Unit = {},
    onDismissBlendSheet: () -> Unit = {},
    onPlayBlendTracks: (List<Track>, Int) -> Unit = { _, _ -> },
    onPlayPartyRoomBlend: () -> Unit = {}
) {
    val context = LocalContext.current
    val profile = syncState.profile
    var displayNameDraft by remember(profile.displayName) {
        mutableStateOf(profile.displayName.ifBlank { defaultDeviceName })
    }
    var handleDraft by remember(profile.handle) {
        mutableStateOf(profile.handle)
    }
    var editingProfile by remember { mutableStateOf(false) }
    var inviteFriendsExpanded by remember { mutableStateOf(false) }
    var showRecoveryPinDialog by remember { mutableStateOf(false) }
    var showRestoreDialog by remember { mutableStateOf(false) }
    var recoveryPinDraft by remember { mutableStateOf("") }
    var restoreHandleDraft by remember { mutableStateOf("") }
    var restorePinDraft by remember { mutableStateOf("") }
    var addFriendHandle by remember { mutableStateOf("") }
    var friendSearchQuery by remember { mutableStateOf("") }
    var showFriendsSheet by remember { mutableStateOf(false) }
    var showSuggestSongSheet by remember { mutableStateOf(false) }
    var suggestQuery by remember { mutableStateOf("") }
    var suggestResults by remember { mutableStateOf<List<Track>>(emptyList()) }
    var isSearchingSuggest by remember { mutableStateOf(false) }
    var showAudioOffsetControls by remember { mutableStateOf(false) }
    var pinInput by remember { mutableStateOf("") }
    var chatDraft by remember { mutableStateOf("") }

    val lifecycleOwner = LocalLifecycleOwner.current
    var hasNotificationPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasRequestedNotifOnce by remember { mutableStateOf(false) }

    fun openAppNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted
        if (granted) {
            onSetNotificationsEnabled(true)
        } else if (hasRequestedNotifOnce && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activity = context as? Activity
            val canShowRationale = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.POST_NOTIFICATIONS
            )
            if (!canShowRationale) {
                openAppNotificationSettings()
            }
        }
        hasRequestedNotifOnce = true
    }

    fun requestOrOpenNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onSetNotificationsEnabled(true)
        }
    }

    DisposableEffect(lifecycleOwner) {
        onSetSocialUiOpen(true)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onSetSocialUiOpen(false)
        }
    }

    fun copyPin() {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cb.setPrimaryClip(ClipData.newPlainText("Songly Party PIN", syncState.pairingPin))
    }

    fun sharePin() {
        val sender = if (profile.handle.isNotBlank()) " (@${profile.handle})" else ""
        val text = "Join my Songly Party Sync$sender!\nOpen Songly -> Party Sync -> Enter PIN: ${syncState.pairingPin}"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, "Invite to Songly Party"))
    }

    fun shareMyUsername() {
        if (profile.handle.isBlank()) return
        val text = "Add me as a friend on Songly! My username: @${profile.handle}"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, "Share Songly Username"))
    }

    val acceptedFriends = remember(syncState.friends) {
        syncState.friends.filter { it.status == FriendStatus.ACCEPTED }
    }
    val canControlRoomPlayback = syncState.role == SyncRole.HOST ||
        (syncState.role == SyncRole.GUEST && syncState.isConnected && syncState.allowParticipantControl)
    val isGuestLocked = syncState.role == SyncRole.GUEST && syncState.isConnected && !syncState.allowParticipantControl
    val uiScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val pinBringIntoView = remember { BringIntoViewRequester() }
    val chatBringIntoView = remember { BringIntoViewRequester() }
    val handleBringIntoView = remember { BringIntoViewRequester() }
    val addFriendBringIntoView = remember { BringIntoViewRequester() }

    fun Modifier.scrollIntoViewOnFocus(requester: BringIntoViewRequester): Modifier =
        this
            .bringIntoViewRequester(requester)
            .onFocusEvent { evt ->
                if (evt.isFocused) {
                    uiScope.launch {
                        delay(260L)
                        requester.bringIntoView()
                    }
                }
            }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Column {
                        Text(
                            text = "Party Sync",
                            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Shared control, host approval & live friends",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (profile.handle.isNotBlank()) {
                    IconButton(onClick = onRefreshInbox, enabled = !syncState.isRefreshingInbox) {
                        if (syncState.isRefreshingInbox) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = "Refresh invites",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Status Feedback
        syncState.statusMessage?.let { msg ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        // Host Entry Review Card (Large & High-Priority when friends request entry!)
        if (syncState.role == SyncRole.HOST && syncState.pendingJoinRequests.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.HowToReg,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Reviewing Entry Requests (${syncState.pendingJoinRequests.size})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    syncState.pendingJoinRequests.forEach { req ->
                        Surface(
                            color = Color(0xFF171720),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "${req.name} wants to enter your Party Sync",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(
                                        onClick = { onApproveJoinRequest(req.senderId) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFF10B981),
                                            contentColor = Color.Black
                                        ),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Allow", fontWeight = FontWeight.Bold)
                                    }
                                    OutlinedButton(
                                        onClick = { onDeclineJoinRequest(req.senderId) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Decline")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Guest Waiting for Host Approval Card
        if (syncState.role == SyncRole.GUEST && syncState.isWaitingApproval && !syncState.isConnected) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                        .padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Text(
                        text = "Waiting for Host Approval",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "The Host reviews every entry in this room (${syncState.pairingPin}). Once allowed, playback will start automatically.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(onClick = onLeaveOrStop, modifier = Modifier.fillMaxWidth()) {
                        Text("Cancel Request")
                    }
                }
            }
        }

        // Active Party Room (Spacious Controls, Shared Music Bar & Host Settings)
        if (syncState.role != SyncRole.NONE && (!syncState.isWaitingApproval || syncState.isConnected)) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Public, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                text = if (syncState.role == SyncRole.HOST) "Hosting Online" else "Party Room",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                color = Color.White.copy(alpha = 0.11f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Headphones,
                                        contentDescription = "Listeners in room",
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "${syncState.members.size.coerceAtLeast(1)}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White,
                                        maxLines = 1
                                    )
                                }
                            }

                            val isWifiLan = syncState.transportMode.contains("Wi-Fi", ignoreCase = true)
                            Surface(
                                color = if (syncState.isConnected) Color(0xFF10B981).copy(alpha = 0.2f) else Color.White.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    when {
                                        isWifiLan -> {
                                            Icon(
                                                imageVector = Icons.Rounded.Wifi,
                                                contentDescription = "Wi-Fi LAN",
                                                tint = Color(0xFF10B981),
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Text(
                                                text = if (syncState.networkRttMs > 0L) "Wi-Fi · ${syncState.networkRttMs}ms" else "Wi-Fi",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = Color(0xFF10B981),
                                                maxLines = 1
                                            )
                                        }
                                        syncState.isConnected -> {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0xFF10B981))
                                            )
                                            Text(
                                                text = if (syncState.networkRttMs > 0L) "${syncState.networkRttMs}ms" else "Live",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = Color(0xFF10B981),
                                                maxLines = 1
                                            )
                                        }
                                        else -> {
                                            Text(
                                                text = "Connecting",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color.White,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Live Room Music Control Bar (Host always, Participants when allowed by Host!)
                    Surface(
                        color = Color(0xFF16161D),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "LIVE ROOM MUSIC",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Surface(
                                    color = if (syncState.allowParticipantControl || syncState.role == SyncRole.HOST) {
                                        Color(0xFF10B981).copy(alpha = 0.16f)
                                    } else {
                                        Color.White.copy(alpha = 0.08f)
                                    },
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (!canControlRoomPlayback) {
                                            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(12.dp))
                                        }
                                        Text(
                                            text = when {
                                                syncState.allowParticipantControl -> "Everyone Can Control"
                                                syncState.role == SyncRole.HOST -> "Host Control"
                                                else -> "Locked • Host Only"
                                            },
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }

                            if (isGuestLocked) {
                                Surface(
                                    color = Color.White.copy(alpha = 0.08f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.16f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Lock,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "You are on ${syncState.hostName.ifBlank { "Host" }}'s Party • Controls Locked",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            val activeTrack = playbackState.currentTrack
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (activeTrack != null) {
                                    ArtworkCover(
                                        artworkUrl = activeTrack.artworkUrl,
                                        contentDescription = activeTrack.title,
                                        modifier = Modifier.size(52.dp),
                                        cornerRadius = 12.dp
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(52.dp)
                                            .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Rounded.MusicNote, contentDescription = null)
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = activeTrack?.title ?: "No song playing yet",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = activeTrack?.artist ?: if (canControlRoomPlayback) "Play any song to sync everyone" else "Waiting for Host to pick a track",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = onSkipRoomPrevious,
                                    enabled = canControlRoomPlayback
                                ) {
                                    Icon(
                                        Icons.Rounded.SkipPrevious,
                                        contentDescription = "Previous",
                                        tint = if (canControlRoomPlayback) Color.White else Color.White.copy(alpha = 0.3f),
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Surface(
                                    onClick = { if (canControlRoomPlayback) onToggleRoomPlayPause() },
                                    enabled = canControlRoomPlayback,
                                    shape = CircleShape,
                                    color = if (canControlRoomPlayback) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.14f)
                                ) {
                                    Box(
                                        modifier = Modifier.size(48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                !canControlRoomPlayback -> Icons.Rounded.Lock
                                                playbackState.isPlaying -> Icons.Rounded.Pause
                                                else -> Icons.Rounded.PlayArrow
                                            },
                                            contentDescription = if (canControlRoomPlayback) "Play or Pause" else "Locked by Host",
                                            tint = if (canControlRoomPlayback) Color.White else Color.White.copy(alpha = 0.78f),
                                            modifier = Modifier.size(if (canControlRoomPlayback) 28.dp else 22.dp)
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = onSkipRoomNext,
                                    enabled = canControlRoomPlayback
                                ) {
                                    Icon(
                                        Icons.Rounded.SkipNext,
                                        contentDescription = "Next",
                                        tint = if (canControlRoomPlayback) Color.White else Color.White.copy(alpha = 0.3f),
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Host Permissions Controls
                    if (syncState.role == SyncRole.HOST) {
                        Surface(
                            color = Color.White.copy(alpha = 0.05f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Allow Participants Control Music",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                        Text(
                                            text = "Friends in room can play, pause, skip & pick tracks",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = syncState.allowParticipantControl,
                                        onCheckedChange = onSetAllowParticipantControl
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Guests Can Add to Queue",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                        Text(
                                            text = "Friends can suggest tracks up next even when playback is locked",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = syncState.allowGuestQueueSuggestions,
                                        onCheckedChange = onSetAllowGuestQueueSuggestions
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Review Unknown PIN Entries",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                        Text(
                                            text = "Invited friends auto-join; toggle on to review PIN strangers",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = syncState.requireEntryApproval,
                                        onCheckedChange = onSetRequireEntryApproval
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF16161D), RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "PARTY PIN",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = syncState.pairingPin,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold
                            )
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = ::copyPin, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy PIN")
                        }
                        Button(onClick = ::sharePin, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share PIN")
                        }
                    }

                    if (syncState.role == SyncRole.HOST && syncState.pendingQueueSuggestions.isNotEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "GUEST SONG SUGGESTIONS (${syncState.pendingQueueSuggestions.size})",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                syncState.pendingQueueSuggestions.forEach { sugg ->
                                    val who = sugg.senderHandle.takeIf { it.isNotBlank() }?.let { "@$it" } ?: sugg.senderName
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(Color.Black.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            ArtworkCover(
                                                artworkUrl = sugg.track.artworkUrl,
                                                contentDescription = sugg.track.title,
                                                modifier = Modifier.size(40.dp),
                                                cornerRadius = 8.dp
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = sugg.track.title,
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${sugg.track.artist} · from $who",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = { onApproveQueueSuggestion(sugg.id, true) },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Play Next", maxLines = 1)
                                            }
                                            FilledTonalButton(
                                                onClick = { onApproveQueueSuggestion(sugg.id, false) },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("Add Queue", maxLines = 1)
                                            }
                                            IconButton(onClick = { onDeclineQueueSuggestion(sugg.id) }) {
                                                Icon(Icons.Rounded.Close, contentDescription = "Decline suggestion")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (syncState.role == SyncRole.HOST || syncState.allowParticipantControl || syncState.allowGuestQueueSuggestions) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    suggestQuery = ""
                                    suggestResults = emptyList()
                                    showSuggestSongSheet = true
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (syncState.role == SyncRole.HOST || syncState.allowParticipantControl) {
                                        "Add Song"
                                    } else {
                                        "Suggest Song"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            FilledTonalButton(
                                onClick = onPlayPartyRoomBlend,
                                enabled = !syncState.isGeneratingBlend,
                                modifier = Modifier.weight(1f)
                            ) {
                                if (syncState.isGeneratingBlend) {
                                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                val pctSuffix = syncState.roomBlendPreview?.let { " · ${it.matchPercent}%" }.orEmpty()
                                Text(
                                    text = "Room Blend$pctSuffix",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Single Collapsible Invite & Add Friends section + Sync Offset control
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            onClick = { inviteFriendsExpanded = !inviteFriendsExpanded },
                            color = Color.White.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PersonAdd,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = if (acceptedFriends.isEmpty()) "Invite & Add Friends" else "Invite & Add Friends (${acceptedFriends.size})",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = if (inviteFriendsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (inviteFriendsExpanded) "Collapse" else "Expand",
                                    tint = Color.White.copy(alpha = 0.78f),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = { showAudioOffsetControls = !showAudioOffsetControls }
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = "Audio Sync Offset", modifier = Modifier.size(16.dp))
                        }
                    }

                    AnimatedVisibility(visible = inviteFriendsExpanded) {
                        Surface(
                            color = Color(0xFF15151E),
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = addFriendHandle,
                                        onValueChange = { addFriendHandle = SocialHandleHelper.filterTyping(it) },
                                        prefix = { Text("@") },
                                        placeholder = { Text("add friend_username") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(
                                        onClick = {
                                            onSendFriendRequest(addFriendHandle)
                                            addFriendHandle = ""
                                        },
                                        enabled = profile.handle.isNotBlank() && SocialHandleHelper.isValidHandle(addFriendHandle)
                                    ) {
                                        Text("Add")
                                    }
                                }

                                if (acceptedFriends.isEmpty()) {
                                    Text(
                                        text = "Add friends by @username above to invite them into this live party.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    acceptedFriends.take(5).forEach { friend ->
                                        val normHandle = friend.handle.lowercase()
                                        val inRoom = normHandle in syncState.inRoomHandles
                                        val invited = normHandle in syncState.invitedFriendHandles
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(14.dp))
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = friend.displayName.ifBlank { "@${friend.handle}" },
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val inlineBlend = syncState.friendBlendMap[normHandle]
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = "@${friend.handle}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                    if (inlineBlend != null) {
                                                        Surface(
                                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                                            shape = RoundedCornerShape(8.dp)
                                                        ) {
                                                            Text(
                                                                text = "${inlineBlend.matchPercent}% Blend",
                                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                                color = MaterialTheme.colorScheme.primary,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            when {
                                                inRoom -> Surface(
                                                    color = Color(0xFF10B981).copy(alpha = 0.16f),
                                                    shape = RoundedCornerShape(12.dp)
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        Icon(Icons.Rounded.Check, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(14.dp))
                                                        Text("In Room", style = MaterialTheme.typography.labelMedium, color = Color(0xFF10B981))
                                                    }
                                                }
                                                invited -> TextButton(onClick = { onInviteFriend(friend.handle) }) {
                                                    Text("Invited ✓")
                                                }
                                                else -> FilledTonalButton(onClick = { onInviteFriend(friend.handle) }) {
                                                    Text("Invite")
                                                }
                                            }
                                        }
                                    }
                                    if (acceptedFriends.size > 5) {
                                        TextButton(
                                            onClick = { showFriendsSheet = true },
                                            modifier = Modifier.align(Alignment.End)
                                        ) {
                                            Text("View all (${acceptedFriends.size})")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (showAudioOffsetControls) {
                        val offset = syncState.partyAudioOffsetMs
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Earbud / BT Sync Offset",
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Text(
                                    text = if (offset > 0) "+${offset}ms" else "${offset}ms",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = offset.toFloat(),
                                onValueChange = { raw ->
                                    val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(-250, 250)
                                    onSetPartyAudioOffsetMs(snapped)
                                },
                                valueRange = -250f..250f,
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = MaterialTheme.colorScheme.primary
                                )
                            )
                        }
                    }

                    val displayMembers = remember(syncState.roomMembers, syncState.members) {
                        if (syncState.roomMembers.isNotEmpty()) {
                            syncState.roomMembers
                        } else {
                            syncState.members.mapIndexed { idx, raw ->
                                RoomMemberInfo(
                                    senderId = "m_$idx",
                                    displayName = raw.removeSuffix(" (Host)").trim(),
                                    isHost = raw.endsWith("(Host)")
                                )
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        displayMembers.forEach { member ->
                            val cleanName = member.displayName.removeSuffix(" (Host)").trim()
                                .ifBlank { member.handle.ifBlank { "Friend" } }
                            val initial = cleanName.firstOrNull()?.uppercaseChar()?.toString() ?: "S"
                            Surface(
                                color = Color.White.copy(alpha = 0.09f),
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (member.isHost) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                    else Color.White.copy(alpha = 0.10f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 7.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(CircleShape)
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(Color(0xFFFF3B5C), Color(0xFF8B5CF6))
                                                )
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = initial,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            color = Color.White
                                        )
                                    }
                                    Text(
                                        text = cleanName,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (member.isHost) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                            shape = RoundedCornerShape(8.dp)
                                        ) {
                                            Text(
                                                text = "Host",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        QUICK_REACTIONS.forEach { emoji ->
                            Surface(
                                color = Color.White.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(14.dp),
                                onClick = { onSendReaction(emoji) }
                            ) {
                                Text(
                                    text = emoji,
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = chatDraft,
                            onValueChange = { chatDraft = it },
                            placeholder = { Text("Send message to party…") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (chatDraft.isNotBlank()) {
                                        onSendChat(chatDraft)
                                        chatDraft = ""
                                    }
                                    focusManager.clearFocus()
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .scrollIntoViewOnFocus(chatBringIntoView)
                        )
                        IconButton(
                            onClick = {
                                if (chatDraft.isNotBlank()) {
                                    onSendChat(chatDraft)
                                    chatDraft = ""
                                }
                                focusManager.clearFocus()
                            }
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send")
                        }
                    }

                    OutlinedButton(onClick = onLeaveOrStop, modifier = Modifier.fillMaxWidth()) {
                        Text(if (syncState.role == SyncRole.HOST) "End Party" else "Leave Party")
                    }
                }
            }

            if (syncState.feed.isNotEmpty()) {
                item {
                    Text("Live Room Activity", style = MaterialTheme.typography.titleMedium)
                }
                items(syncState.feed.asReversed(), key = { it.id }) { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (msg.isSystem) msg.body else "${msg.sender}: ${msg.body}",
                            style = if (msg.isSystem) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                            color = if (msg.isSystem) MaterialTheme.colorScheme.primary else Color.Unspecified
                        )
                    }
                }
            }
        }

        // Quick Host or Join Party Card (Right at top when idle so PIN field never gets lost or blocked)
        if (syncState.role == SyncRole.NONE) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Public, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = "Start or Join Party",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    Text(
                        text = "Anyone with your PIN (or invite) syncs right away. Toggle options below anytime.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { raw ->
                            pinInput = raw.filter { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' }.take(16)
                        },
                        label = { Text("Party PIN (blank to auto-generate)") },
                        placeholder = { Text("e.g. 8899 or SADIK1") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = { focusManager.clearFocus() }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .scrollIntoViewOnFocus(pinBringIntoView)
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                onStartOnlineParty(pinInput.trim(), displayNameDraft.trim())
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Groups, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Host Party")
                        }
                        OutlinedButton(
                            onClick = {
                                focusManager.clearFocus()
                                onJoinOnlineParty(pinInput.trim(), displayNameDraft.trim())
                            },
                            enabled = pinInput.trim().length >= 3,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Join by PIN")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Everyone Can Control Music",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = syncState.allowParticipantControl,
                            onCheckedChange = onSetAllowParticipantControl
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Review Unknown PIN Entries",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = syncState.requireEntryApproval,
                            onCheckedChange = onSetRequireEntryApproval
                        )
                    }
                }
            }
        }

        // Notifications Toggle Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(22.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (profile.notificationsEnabled && hasNotificationPermission) {
                                Icons.Rounded.NotificationsActive
                            } else {
                                Icons.Rounded.Notifications
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "Friend & Party Notifications",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "1-tap notification alerts when a friend invites you",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = profile.notificationsEnabled && hasNotificationPermission,
                        onCheckedChange = { wantEnable ->
                            if (wantEnable && !hasNotificationPermission &&
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                            ) {
                                requestOrOpenNotificationPermission()
                            } else {
                                onSetNotificationsEnabled(wantEnable)
                            }
                        }
                    )
                }
                if (!hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    FilledTonalButton(
                        onClick = ::requestOrOpenNotificationPermission,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Allow Notifications Permission")
                    }
                }
            }
        }

        // Unique Username Identity Card
        item {
            val nowMs = System.currentTimeMillis()
            val cooldownRemainingMs = (profile.nextHandleChangeAvailableAtMs - nowMs).coerceAtLeast(0L)
            val isRenameLocked = profile.handle.isNotBlank() && !syncState.handleMigrationConflict && cooldownRemainingMs > 0L

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (syncState.handleMigrationConflict) {
                    Surface(
                        color = Color(0xFFF59E0B).copy(alpha = 0.18f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = "Another account claimed your old @username first — pick a free new @username once!",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFDE68A),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                if (profile.handle.isBlank() || editingProfile) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.AlternateEmail,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = if (profile.handle.isBlank()) "Create Your Unique Username" else "Edit Profile & Username",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                        if (editingProfile && profile.handle.isNotBlank()) {
                            IconButton(onClick = { editingProfile = false }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Cancel")
                            }
                        }
                    }
                    Text(
                        text = "Usernames are permanent globally and stay locked for 24 hours after each change.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isRenameLocked) {
                        val remHours = ((cooldownRemainingMs / 60_000L) / 60L).toInt()
                        val remMins = ((cooldownRemainingMs / 60_000L) % 60L).toInt()
                        Surface(
                            color = Color.White.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = "Username locked for ${remHours}h ${remMins}m (Display Name can still be updated anytime)",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFFBBF24),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = displayNameDraft,
                        onValueChange = { displayNameDraft = it.take(28) },
                        label = { Text("Display Name") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        modifier = Modifier
                            .fillMaxWidth()
                            .scrollIntoViewOnFocus(handleBringIntoView)
                    )
                    OutlinedTextField(
                        value = if (isRenameLocked) profile.handle else handleDraft,
                        onValueChange = { if (!isRenameLocked) handleDraft = SocialHandleHelper.filterTyping(it) },
                        enabled = !isRenameLocked,
                        prefix = { Text("@") },
                        label = { Text("Unique Username") },
                        placeholder = { Text("sadik_07") },
                        supportingText = { Text("3-20 lowercase letters, numbers, or _ · Locked 24h on save") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .scrollIntoViewOnFocus(handleBringIntoView)
                    )
                    val targetHandleToSubmit = if (isRenameLocked) profile.handle else handleDraft
                    Button(
                        onClick = {
                            onClaimUsername(targetHandleToSubmit, displayNameDraft)
                            editingProfile = false
                        },
                        enabled = !syncState.isCheckingHandle && SocialHandleHelper.isValidHandle(targetHandleToSubmit),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (syncState.isCheckingHandle) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            when {
                                profile.handle.isBlank() -> "Claim Unique @username"
                                isRenameLocked -> "Save Display Name"
                                else -> "Save @username"
                            }
                        )
                    }
                    if (profile.handle.isBlank()) {
                        TextButton(
                            onClick = {
                                restoreHandleDraft = ""
                                restorePinDraft = ""
                                showRestoreDialog = true
                            },
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        ) {
                            Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Already had an @username? Restore with PIN")
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Rounded.Verified,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = "@${profile.handle}",
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = profile.displayName.ifBlank { defaultDeviceName },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Row {
                            IconButton(onClick = ::shareMyUsername) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share username")
                            }
                            IconButton(onClick = { editingProfile = true }) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Edit username")
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = if (profile.hasRecoveryPin) Color(0xFF10B981) else Color(0xFFFBBF24),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (profile.hasRecoveryPin) {
                                    "Recovery PIN protected"
                                } else {
                                    "Set a Recovery PIN to never lose @${profile.handle}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (profile.hasRecoveryPin) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = {
                                recoveryPinDraft = ""
                                showRecoveryPinDialog = true
                            }
                        ) {
                            Text(if (profile.hasRecoveryPin) "Change PIN" else "Set PIN")
                        }
                    }
                }
            }
        }

        // Incoming Party Invites
        if (syncState.incomingInvites.isNotEmpty() && syncState.role == SyncRole.NONE) {
            items(syncState.incomingInvites, key = { it.inviteId }) { invite ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Party Invite · @${invite.hostHandle}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    val detail = if (invite.trackTitle.isNotBlank()) {
                        "Listening to ${invite.trackTitle}" +
                            if (invite.trackArtist.isNotBlank()) " — ${invite.trackArtist}" else ""
                    } else {
                        "${invite.hostDisplayName} wants to listen together"
                    }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onJoinFromInvite(invite) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Join Party")
                        }
                        OutlinedButton(
                            onClick = { onDismissInvite(invite.inviteId, invite.hostHandle) },
                            modifier = Modifier.weight(0.7f)
                        ) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }

        // Incoming Friend Requests
        if (syncState.incomingRequests.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Friend Requests",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    syncState.incomingRequests.forEach { req ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = req.fromDisplayName.ifBlank { "@${req.fromHandle}" },
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "@${req.fromHandle}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                IconButton(onClick = { onDeclineFriendRequest(req.fromHandle) }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Decline")
                                }
                                FilledTonalButton(onClick = { onAcceptFriendRequest(req.fromHandle) }) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Accept")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (syncState.role == SyncRole.NONE) {
            // Friends Card
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .songlyGlass(enabled = liquidGlass, shape = RoundedCornerShape(24.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.PersonAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = "Friends",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = addFriendHandle,
                            onValueChange = { addFriendHandle = SocialHandleHelper.filterTyping(it) },
                            prefix = { Text("@") },
                            placeholder = { Text("friend_username") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                            modifier = Modifier
                                .weight(1f)
                                .scrollIntoViewOnFocus(addFriendBringIntoView)
                        )
                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                onSendFriendRequest(addFriendHandle)
                                addFriendHandle = ""
                            },
                            enabled = profile.handle.isNotBlank() && SocialHandleHelper.isValidHandle(addFriendHandle)
                        ) {
                            Text("Add")
                        }
                    }

                    if (syncState.friends.isEmpty()) {
                        Text(
                            text = if (profile.handle.isBlank()) {
                                "Claim your @username above to add friends and send 1-tap invites."
                            } else {
                                "No friends added yet. Enter a friend's @username above to connect!"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        if (syncState.friends.size > 4) {
                            OutlinedTextField(
                                value = friendSearchQuery,
                                onValueChange = { friendSearchQuery = it },
                                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                placeholder = { Text("Search ${syncState.friends.size} friends…") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        val filteredInlineFriends = remember(syncState.friends, friendSearchQuery) {
                            val q = friendSearchQuery.trim().lowercase()
                            val base = if (q.isBlank()) syncState.friends else syncState.friends.filter {
                                it.handle.contains(q, ignoreCase = true) ||
                                    it.displayName.contains(q, ignoreCase = true)
                            }
                            base.take(5)
                        }
                        filteredInlineFriends.forEach { friend ->
                            val inRoom = friend.handle.lowercase() in syncState.inRoomHandles
                            val invited = friend.handle.lowercase() in syncState.invitedFriendHandles
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = friend.displayName.ifBlank { "@${friend.handle}" },
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sub = if (friend.status == FriendStatus.PENDING_OUTGOING) {
                                        "@${friend.handle} · Request sent"
                                    } else {
                                        "@${friend.handle}"
                                    }
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (friend.status == FriendStatus.ACCEPTED) {
                                        val blendPreview = syncState.friendBlendMap[friend.handle.lowercase()]
                                        if (blendPreview != null) {
                                            IconButton(
                                                onClick = { onOpenFriendBlend(friend.handle) },
                                                enabled = !syncState.isGeneratingBlend
                                            ) {
                                                Icon(
                                                    Icons.Rounded.AutoAwesome,
                                                    contentDescription = "Open ${blendPreview.matchPercent}% Blend",
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                        when {
                                            inRoom -> Surface(
                                                color = Color(0xFF10B981).copy(alpha = 0.16f),
                                                shape = RoundedCornerShape(12.dp)
                                            ) {
                                                Text(
                                                    text = "In Room",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = Color(0xFF10B981),
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                )
                                            }
                                            invited -> TextButton(onClick = { onInviteFriend(friend.handle) }) {
                                                Text("Invited ✓")
                                            }
                                            else -> FilledTonalButton(onClick = { onInviteFriend(friend.handle) }) {
                                                Text("Invite")
                                            }
                                        }
                                    }
                                    IconButton(onClick = { onRemoveFriend(friend.handle) }) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "Remove friend",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        if (syncState.friends.size > 5) {
                            OutlinedButton(
                                onClick = { showFriendsSheet = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("View All Friends (${syncState.friends.size})")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFriendsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFriendsSheet = false },
            sheetState = sheetState,
            containerColor = Color(0xFF121218)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (syncState.role != SyncRole.NONE) "Invite & Add Friends" else "All Friends (${syncState.friends.size})",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    if (syncState.pairingPin.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = "PIN ${syncState.pairingPin}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                // Inline Add Friend while keeping party live
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = addFriendHandle,
                        onValueChange = { addFriendHandle = SocialHandleHelper.filterTyping(it) },
                        prefix = { Text("@") },
                        placeholder = { Text("add friend_username") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onSendFriendRequest(addFriendHandle)
                            addFriendHandle = ""
                        },
                        enabled = profile.handle.isNotBlank() && SocialHandleHelper.isValidHandle(addFriendHandle)
                    ) {
                        Text("Add")
                    }
                }

                if (syncState.friends.size > 4) {
                    OutlinedTextField(
                        value = friendSearchQuery,
                        onValueChange = { friendSearchQuery = it },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        placeholder = { Text("Search friends…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val filteredSheetFriends = remember(syncState.friends, friendSearchQuery) {
                    val q = friendSearchQuery.trim().lowercase()
                    if (q.isBlank()) syncState.friends else syncState.friends.filter {
                        it.handle.contains(q, ignoreCase = true) ||
                            it.displayName.contains(q, ignoreCase = true)
                    }
                }

                if (filteredSheetFriends.isEmpty()) {
                    Text(
                        text = if (syncState.friends.isEmpty()) {
                            "No friends added yet. Enter their @username above to send a friend request."
                        } else {
                            "No friends matching \"$friendSearchQuery\""
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredSheetFriends, key = { it.handle }) { friend ->
                            val inRoom = friend.handle.lowercase() in syncState.inRoomHandles
                            val invited = friend.handle.lowercase() in syncState.invitedFriendHandles
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = friend.displayName.ifBlank { "@${friend.handle}" },
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (friend.status == FriendStatus.PENDING_OUTGOING) {
                                            "@${friend.handle} · Request sent"
                                        } else {
                                            "@${friend.handle}"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (friend.status == FriendStatus.ACCEPTED) {
                                        val blendPreview = syncState.friendBlendMap[friend.handle.lowercase()]
                                        if (blendPreview != null) {
                                            IconButton(
                                                onClick = { onOpenFriendBlend(friend.handle) },
                                                enabled = !syncState.isGeneratingBlend
                                            ) {
                                                Icon(
                                                    Icons.Rounded.AutoAwesome,
                                                    contentDescription = "Open ${blendPreview.matchPercent}% Blend",
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                        when {
                                            inRoom -> Surface(
                                                color = Color(0xFF10B981).copy(alpha = 0.16f),
                                                shape = RoundedCornerShape(12.dp)
                                            ) {
                                                Text(
                                                    text = "In Room",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = Color(0xFF10B981),
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                )
                                            }
                                            invited -> TextButton(onClick = { onInviteFriend(friend.handle) }) {
                                                Text("Invited ✓")
                                            }
                                            else -> FilledTonalButton(onClick = { onInviteFriend(friend.handle) }) {
                                                Text("Invite")
                                            }
                                        }
                                    }
                                    IconButton(onClick = { onRemoveFriend(friend.handle) }) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "Remove friend",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    if (showSuggestSongSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSuggestSongSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF14141D),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (syncState.role == SyncRole.HOST || syncState.allowParticipantControl) {
                        "Add Song to Party Queue"
                    } else {
                        "Suggest Song for Party Queue"
                    },
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = suggestQuery,
                        onValueChange = { suggestQuery = it },
                        placeholder = { Text("Search song title or artist…") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val q = suggestQuery.trim()
                            if (q.length >= 2) {
                                isSearchingSuggest = true
                                uiScope.launch {
                                    suggestResults = onSearchTracksForPartyQueue(q)
                                    isSearchingSuggest = false
                                }
                            }
                        },
                        enabled = !isSearchingSuggest && suggestQuery.trim().length >= 2
                    ) {
                        if (isSearchingSuggest) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp), color = Color.White)
                        } else {
                            Icon(Icons.Rounded.Search, contentDescription = "Search")
                        }
                    }
                }
                if (suggestResults.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(suggestResults, key = { it.id }) { cand ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(14.dp))
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ArtworkCover(
                                    artworkUrl = cand.artworkUrl,
                                    contentDescription = cand.title,
                                    modifier = Modifier.size(44.dp),
                                    cornerRadius = 10.dp
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cand.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = cand.artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        onSuggestTrackToParty(cand)
                                        showSuggestSongSheet = false
                                    }
                                ) {
                                    Text(
                                        if (syncState.role == SyncRole.HOST || syncState.allowParticipantControl) "Add"
                                        else "Suggest"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRecoveryPinDialog) {
        AlertDialog(
            onDismissRequest = { showRecoveryPinDialog = false },
            title = { Text("Recovery PIN for @${profile.handle}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Your PIN encrypts your identity key locally on-device. Even Songly cannot read your PIN, so write it down safely to restore @${profile.handle} after reinstalling or switching phones.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = recoveryPinDraft,
                        onValueChange = { recoveryPinDraft = it.take(12) },
                        label = { Text("4-12 character PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSetRecoveryPin(recoveryPinDraft)
                        showRecoveryPinDialog = false
                    },
                    enabled = recoveryPinDraft.trim().length in 4..12
                ) {
                    Text("Save PIN")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRecoveryPinDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showRestoreDialog) {
        AlertDialog(
            onDismissRequest = { showRestoreDialog = false },
            title = { Text("Restore @username") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter the @username and Recovery PIN from your previous install.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = restoreHandleDraft,
                        onValueChange = { restoreHandleDraft = SocialHandleHelper.filterTyping(it) },
                        prefix = { Text("@") },
                        label = { Text("Your @username") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = restorePinDraft,
                        onValueChange = { restorePinDraft = it.take(12) },
                        label = { Text("Recovery PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRestoreUsernameWithPin(restoreHandleDraft, restorePinDraft)
                        showRestoreDialog = false
                    },
                    enabled = SocialHandleHelper.isValidHandle(restoreHandleDraft) &&
                        restorePinDraft.trim().length in 4..12
                ) {
                    Text("Restore Account")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    syncState.activeBlendSheet?.let { blend ->
        ModalBottomSheet(
            onDismissRequest = onDismissBlendSheet,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF14141D),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = blend.title,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = blend.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "${blend.matchPercent}% Match",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                if (blend.sharedArtists.isNotEmpty()) {
                    Text(
                        text = "Shared favorites: ${blend.sharedArtists.take(4).joinToString(", ")}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF34D399)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { onPlayBlendTracks(blend.tracks, 0) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Play Blend")
                    }
                    FilledTonalButton(
                        onClick = { onPlayBlendTracks(blend.tracks.shuffled(), 0) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Shuffle")
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(blend.tracks, key = { idx, t -> "blend_${idx}_${t.id}" }) { idx, track ->
                        val sourceLabel = blend.sourceTagsByTrackId[track.id]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .clickable { onPlayBlendTracks(blend.tracks, idx) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ArtworkCover(
                                artworkUrl = track.artworkUrl,
                                contentDescription = track.title,
                                modifier = Modifier.size(44.dp),
                                cornerRadius = 10.dp
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = track.artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!sourceLabel.isNullOrBlank()) {
                                Surface(
                                    color = if (sourceLabel == "Both Love") Color(0xFF10B981).copy(alpha = 0.18f) else Color.White.copy(alpha = 0.1f),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = sourceLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (sourceLabel == "Both Love") Color(0xFF34D399) else Color.White.copy(alpha = 0.8f),
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
