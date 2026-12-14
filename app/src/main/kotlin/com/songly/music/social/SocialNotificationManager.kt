package com.songly.music.social

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.songly.music.MainActivity
import com.songly.music.playback.R as PlaybackR
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class SocialNotificationManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val manager: NotificationManagerCompat = NotificationManagerCompat.from(context)

    init {
        ensureChannel()
    }

    fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureChannel() {
        val sys = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val existing = sys.getNotificationChannel(CHANNEL_ID)
        if (existing == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Party Sync & Friends",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Friend requests, acceptances, and instant Party Sync invites"
                enableVibration(true)
            }
            sys.createNotificationChannel(ch)
        }
    }

    fun showFriendRequestNotification(request: IncomingFriendRequest) {
        if (!hasNotificationPermission()) return
        ensureChannel()
        val notifId = friendReqNotifId(request.fromHandle)

        val openIntent = PendingIntent.getActivity(
            context,
            notifId,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SOCIAL_ACTION, ACTION_OPEN_SOCIAL)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val acceptIntent = PendingIntent.getBroadcast(
            context,
            notifId + 1,
            Intent(context, SocialNotificationActionReceiver::class.java).apply {
                action = ACTION_BROADCAST_ACCEPT_FRIEND
                putExtra(EXTRA_FRIEND_HANDLE, request.fromHandle)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val declineIntent = PendingIntent.getBroadcast(
            context,
            notifId + 2,
            Intent(context, SocialNotificationActionReceiver::class.java).apply {
                action = ACTION_BROADCAST_DECLINE_FRIEND
                putExtra(EXTRA_FRIEND_HANDLE, request.fromHandle)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val who = listOf(request.fromDisplayName, "@${request.fromHandle}")
            .filter { it.isNotBlank() }
            .joinToString(" · ")

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(PlaybackR.drawable.ic_songly_notification)
            .setColor(0xFF9333EA.toInt())
            .setContentTitle("New Friend Request")
            .setContentText("$who wants to add you on Songly")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(0, "Accept", acceptIntent)
            .addAction(0, "Decline", declineIntent)
            .build()

        runCatching { manager.notify(notifId, notif) }
    }

    fun showFriendAcceptedNotification(handle: String, displayName: String) {
        if (!hasNotificationPermission()) return
        ensureChannel()
        val notifId = friendReqNotifId("acc_$handle")
        val openIntent = PendingIntent.getActivity(
            context,
            notifId,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SOCIAL_ACTION, ACTION_OPEN_SOCIAL)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(PlaybackR.drawable.ic_songly_notification)
            .setColor(0xFF9333EA.toInt())
            .setContentTitle("Friend Connected")
            .setContentText("$displayName (@$handle) is now your friend on Songly")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        runCatching { manager.notify(notifId, notif) }
    }

    fun showPartyInviteNotification(invite: IncomingPartyInvite) {
        if (!hasNotificationPermission()) return
        ensureChannel()
        val notifId = partyInviteNotifId(invite.hostHandle)

        val openIntent = PendingIntent.getActivity(
            context,
            notifId,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SOCIAL_ACTION, ACTION_OPEN_SOCIAL)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val joinIntent = PendingIntent.getActivity(
            context,
            notifId + 1,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SOCIAL_ACTION, ACTION_JOIN_PARTY)
                putExtra(EXTRA_PARTY_PIN, invite.pin)
                putExtra(EXTRA_INVITE_ID, invite.inviteId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = PendingIntent.getBroadcast(
            context,
            notifId + 2,
            Intent(context, SocialNotificationActionReceiver::class.java).apply {
                action = ACTION_BROADCAST_DISMISS_INVITE
                putExtra(EXTRA_FRIEND_HANDLE, invite.hostHandle)
                putExtra(EXTRA_INVITE_ID, invite.inviteId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val body = if (invite.trackTitle.isNotBlank()) {
            "Listening to ${invite.trackTitle} • Tap to sync live"
        } else {
            "${invite.hostDisplayName} invited you to listen together"
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(PlaybackR.drawable.ic_songly_notification)
            .setColor(0xFF9333EA.toInt())
            .setContentTitle("Party Invite from @${invite.hostHandle}")
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(0, "Join Party", joinIntent)
            .addAction(0, "Dismiss", dismissIntent)
            .build()

        runCatching { manager.notify(notifId, notif) }
    }

    fun cancelFriendRequestNotification(handle: String) {
        manager.cancel(friendReqNotifId(handle))
    }

    fun cancelPartyInviteNotification(hostHandle: String) {
        manager.cancel(partyInviteNotifId(hostHandle))
    }

    fun showEntryApprovalNotification(senderId: String, guestName: String, pin: String) {
        if (!hasNotificationPermission()) return
        ensureChannel()
        val notifId = entryNotifId(senderId)

        val openIntent = PendingIntent.getActivity(
            context,
            notifId,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SOCIAL_ACTION, ACTION_OPEN_SOCIAL)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val allowPendingIntent = PendingIntent.getBroadcast(
            context,
            notifId + 1,
            Intent(context, SocialNotificationActionReceiver::class.java).apply {
                action = ACTION_BROADCAST_ALLOW_ENTRY
                putExtra(EXTRA_ENTRY_SENDER_ID, senderId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val declinePendingIntent = PendingIntent.getBroadcast(
            context,
            notifId + 2,
            Intent(context, SocialNotificationActionReceiver::class.java).apply {
                action = ACTION_BROADCAST_DECLINE_ENTRY
                putExtra(EXTRA_ENTRY_SENDER_ID, senderId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(PlaybackR.drawable.ic_songly_notification)
            .setColor(0xFF9333EA.toInt())
            .setContentTitle("Party Entry Request")
            .setContentText("$guestName wants to join Party PIN $pin")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(0, "Allow", allowPendingIntent)
            .addAction(0, "Decline", declinePendingIntent)
            .build()

        runCatching { manager.notify(notifId, notif) }
    }

    fun cancelEntryApprovalNotification(senderId: String) {
        manager.cancel(entryNotifId(senderId))
    }

    fun cancelAllNotifications() {
        val sys = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            sys.activeNotifications
                .filter { it.id in 40_000..75_000 }
                .forEach { sys.cancel(it.tag, it.id) }
        }
    }

    private fun entryNotifId(senderId: String): Int =
        61_000 + (abs(senderId.hashCode()) % 3_000) * 4

    private fun friendReqNotifId(handle: String): Int =
        41_000 + (abs(handle.hashCode()) % 3_000) * 4

    private fun partyInviteNotifId(hostHandle: String): Int =
        51_000 + (abs(hostHandle.hashCode()) % 3_000) * 4

    companion object {
        const val CHANNEL_ID = "songly_social"
        const val EXTRA_SOCIAL_ACTION = "songly_social_action"
        const val EXTRA_FRIEND_HANDLE = "songly_friend_handle"
        const val EXTRA_PARTY_PIN = "songly_party_pin"
        const val EXTRA_INVITE_ID = "songly_invite_id"

        const val ACTION_OPEN_SOCIAL = "open_social"
        const val ACTION_ACCEPT_FRIEND = "accept_friend"
        const val ACTION_JOIN_PARTY = "join_party"
        const val EXTRA_ENTRY_SENDER_ID = "songly_entry_sender_id"
        const val ACTION_BROADCAST_ALLOW_ENTRY = "com.songly.music.ACTION_ALLOW_ENTRY"
        const val ACTION_BROADCAST_DECLINE_ENTRY = "com.songly.music.ACTION_DECLINE_ENTRY"
        const val ACTION_BROADCAST_ACCEPT_FRIEND = "com.songly.music.ACTION_ACCEPT_FRIEND"
        const val ACTION_BROADCAST_DECLINE_FRIEND = "com.songly.music.ACTION_DECLINE_FRIEND"
        const val ACTION_BROADCAST_DISMISS_INVITE = "com.songly.music.ACTION_DISMISS_INVITE"
    }
}
