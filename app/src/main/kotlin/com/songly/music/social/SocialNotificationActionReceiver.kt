package com.songly.music.social

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@AndroidEntryPoint
class SocialNotificationActionReceiver : BroadcastReceiver() {

    @Inject lateinit var socialSyncCoordinator: SocialSyncCoordinator
    @Inject lateinit var notificationManager: SocialNotificationManager

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                when (action) {
                    SocialNotificationManager.ACTION_BROADCAST_ALLOW_ENTRY -> {
                        val senderId = intent.getStringExtra(SocialNotificationManager.EXTRA_ENTRY_SENDER_ID)
                            ?.takeIf { it.isNotBlank() } ?: return@launch
                        notificationManager.cancelEntryApprovalNotification(senderId)
                        socialSyncCoordinator.approveJoinRequest(senderId)
                        delay(1_200L)
                    }
                    SocialNotificationManager.ACTION_BROADCAST_DECLINE_ENTRY -> {
                        val senderId = intent.getStringExtra(SocialNotificationManager.EXTRA_ENTRY_SENDER_ID)
                            ?.takeIf { it.isNotBlank() } ?: return@launch
                        notificationManager.cancelEntryApprovalNotification(senderId)
                        socialSyncCoordinator.declineJoinRequest(senderId)
                        delay(1_000L)
                    }
                    SocialNotificationManager.ACTION_BROADCAST_ACCEPT_FRIEND -> {
                        val handle = intent.getStringExtra(SocialNotificationManager.EXTRA_FRIEND_HANDLE)
                            ?.takeIf { it.isNotBlank() } ?: return@launch
                        notificationManager.cancelFriendRequestNotification(handle)
                        socialSyncCoordinator.acceptFriendRequest(handle)
                        delay(1_200L)
                    }
                    SocialNotificationManager.ACTION_BROADCAST_DECLINE_FRIEND -> {
                        val handle = intent.getStringExtra(SocialNotificationManager.EXTRA_FRIEND_HANDLE)
                            ?.takeIf { it.isNotBlank() } ?: return@launch
                        notificationManager.cancelFriendRequestNotification(handle)
                        socialSyncCoordinator.declineFriendRequest(handle)
                    }
                    SocialNotificationManager.ACTION_BROADCAST_DISMISS_INVITE -> {
                        val handle = intent.getStringExtra(SocialNotificationManager.EXTRA_FRIEND_HANDLE).orEmpty()
                        val inviteId = intent.getStringExtra(SocialNotificationManager.EXTRA_INVITE_ID).orEmpty()
                        if (handle.isNotBlank()) {
                            notificationManager.cancelPartyInviteNotification(handle)
                        }
                        if (inviteId.isNotBlank()) {
                            socialSyncCoordinator.dismissInvite(inviteId, handle)
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
