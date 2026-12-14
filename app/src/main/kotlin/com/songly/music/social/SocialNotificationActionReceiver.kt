package com.songly.music.social

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class SocialNotificationActionReceiver : BroadcastReceiver() {

    @Inject lateinit var socialSyncCoordinator: SocialSyncCoordinator
    @Inject lateinit var notificationManager: SocialNotificationManager

    override fun onReceive(context: Context, intent: Intent) {
        val senderId = intent.getStringExtra(SocialNotificationManager.EXTRA_ENTRY_SENDER_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return

        when (intent.action) {
            SocialNotificationManager.ACTION_BROADCAST_ALLOW_ENTRY -> {
                notificationManager.cancelEntryApprovalNotification(senderId)
                socialSyncCoordinator.approveJoinRequest(senderId)
            }
            SocialNotificationManager.ACTION_BROADCAST_DECLINE_ENTRY -> {
                notificationManager.cancelEntryApprovalNotification(senderId)
                socialSyncCoordinator.declineJoinRequest(senderId)
            }
        }
    }
}
