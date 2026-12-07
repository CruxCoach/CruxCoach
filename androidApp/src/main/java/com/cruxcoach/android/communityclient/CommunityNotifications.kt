package com.cruxcoach.android.communityclient

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import com.cruxcoach.android.MainActivity
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.navigation.Routes
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.NotifyExcerpt
import com.cruxcoach.communityclient.NotifyText
import com.cruxcoach.communityclient.RoomNotice

/**
 * The community's notifications: one channel "Community", one notification per room under a
 * summary. Each shows the room's name, the newest sender and a plain excerpt, but only once the
 * phone is unlocked: the lock screen shows "New message in the community". A tap opens the room
 * (the thread, when every message counted is in one) inside the app; nothing points outside it.
 */
internal class CommunityNotifications(private val context: Context) : CommunityNoticeSink {
    private val manager = NotificationManagerCompat.from(context)

    /** The channel exists from the first look at the switch on, so the system settings can show it. */
    fun ensureChannel() {
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.community_notify_channel))
                .setDescription(context.getString(R.string.community_notify_channel_desc))
                .build(),
        )
    }

    fun permission(): NotifyPermission {
        ensureChannel()
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!granted || !manager.areNotificationsEnabled()) return NotifyPermission.NOT_ALLOWED
        val channel = manager.getNotificationChannelCompat(CHANNEL_ID)
        return if (channel?.importance == NotificationManagerCompat.IMPORTANCE_NONE) NotifyPermission.CHANNEL_BLOCKED else NotifyPermission.ALLOWED
    }

    @SuppressLint("MissingPermission") // permission() checks POST_NOTIFICATIONS right before.
    override fun post(target: NotifyTarget, notices: List<RoomNotice>) {
        if (notices.isEmpty() || permission() != NotifyPermission.ALLOWED) return
        for (notice in notices) manager.notify(TAG_ROOM + notice.room.id, ID_ROOM, build(target.endpoint, notice))
        manager.notify(TAG_SUMMARY, ID_SUMMARY, summary())
    }

    override fun cancel(rooms: Set<String>) {
        rooms.forEach { manager.cancel(TAG_ROOM + it, ID_ROOM) }
        if (shownRooms().isEmpty()) manager.cancel(TAG_SUMMARY, ID_SUMMARY)
    }

    override fun cancelAll() {
        shownRooms().forEach { manager.cancel(it, ID_ROOM) }
        manager.cancel(TAG_SUMMARY, ID_SUMMARY)
    }

    /** Tags of the room notifications on show. */
    private fun shownRooms(): List<String> =
        runCatching { context.getSystemService(NotificationManager::class.java).activeNotifications.toList() }.getOrDefault(emptyList())
            .mapNotNull { it.tag?.takeIf { tag -> tag.startsWith(TAG_ROOM) } }

    /** [notice] as the room's notification. */
    fun build(endpoint: CommunityEndpoint, notice: RoomNotice): Notification {
        val latest = notice.latest
        val body = bodyOf(NotifyText.excerpt(latest.content, latest.tags, endpoint))
        val text = notice.senderName?.let(::cleanLabel)?.takeIf { it.isNotEmpty() }?.let { "$it: $body" } ?: body
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(ICON)
            .setContentTitle(cleanLabel(notice.room.name).ifEmpty { context.getString(R.string.community_notify_channel) })
            .setContentText(text)
            .apply {
                if (notice.count > 1) {
                    setSubText(context.resources.getQuantityString(R.plurals.community_notify_count, notice.count, notice.count))
                    setNumber(notice.count)
                }
            }
            .setWhen(latest.createdAt * 1000)
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion())
            .setGroup(GROUP)
            .setContentIntent(open(routeOf(notice), notice.room.id.hashCode()))
            .setAutoCancel(true)
            .build()
    }

    private fun summary(): Notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(ICON)
        .setContentTitle(context.getString(R.string.community_notify_channel))
        .setContentText(context.getString(R.string.community_notify_public))
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(publicVersion())
        .setGroup(GROUP)
        .setGroupSummary(true)
        .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
        .setContentIntent(open(Routes.community(), REQUEST_SUMMARY))
        .setAutoCancel(true)
        .build()

    /** What the lock screen shows: no room, no name, no words. */
    private fun publicVersion(): Notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(ICON)
        .setContentTitle(context.getString(R.string.community_notify_channel))
        .setContentText(context.getString(R.string.community_notify_public))
        .build()

    /** The excerpt with its attachment as a word: "Bild", "Bild · Schau mal". */
    private fun bodyOf(excerpt: NotifyExcerpt): String {
        val word = when (excerpt.attachment) {
            null -> null
            MediaKind.IMAGE -> context.getString(R.string.community_notify_picture)
            MediaKind.VIDEO -> context.getString(R.string.community_notify_video)
            MediaKind.VOICE -> context.getString(R.string.community_notify_voice)
            else -> context.getString(R.string.community_notify_file)
        }
        return listOfNotNull(word, excerpt.text.ifEmpty { null }).joinToString(" · ")
    }

    /** An explicit intent to the app's own activity, with a route MainActivity lets through ([communityNotificationRoute]). */
    private fun open(route: String, request: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ROUTE, route)
        }
        return PendingIntent.getActivity(context, request, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        const val CHANNEL_ID = "community"
        const val GROUP = "community"
        internal const val EXTRA_ROUTE = "navigate_to"
        private const val TAG_ROOM = "community:"
        private const val TAG_SUMMARY = "community_summary"
        private const val ID_ROOM = 1
        private const val ID_SUMMARY = 2
        private const val REQUEST_SUMMARY = 0x0c0de
        private val ICON = android.R.drawable.ic_dialog_email
        private const val MAX_LABEL = 60

        /** Where a tap goes: the thread, when every message counted is in one, else the room. */
        fun routeOf(notice: RoomNotice): String = notice.threadRoot
            ?.let { Routes.communityThread(notice.room.id, notice.room.type, it) }
            ?: Routes.communityRoom(notice.room.id, notice.room.type)

        /** A name or room name as one short line, without control and direction characters. */
        internal fun cleanLabel(raw: String): String =
            raw.filterNot { it.isISOControl() || it in '‪'..'‮' || it in '⁦'..'⁩' || it == '‎' || it == '‏' }
                .trim().take(MAX_LABEL)
    }
}

private val ROOM_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
private val EVENT_ID = Regex("^[0-9a-f]{64}$")
private val ROOM_TYPES = setOf("stream", "forum")

/**
 * [raw] when it is a room or thread a community notification opens, else null: exactly
 * `community_room/<uuid>/<stream|forum>` or `community_thread/<uuid>/<stream|forum>/<event id>`.
 * MainActivity is exported (the launcher needs it), so any app could send such a route; it opens a
 * screen of the app and nothing more.
 */
internal fun communityNotificationRoute(raw: String): String? {
    val parts = raw.split('/')
    val ok = when (parts.firstOrNull()) {
        "community_room" -> parts.size == 3 && ROOM_ID.matches(parts[1]) && parts[2] in ROOM_TYPES
        "community_thread" -> parts.size == 4 && ROOM_ID.matches(parts[1]) && parts[2] in ROOM_TYPES && EVENT_ID.matches(parts[3])
        else -> false
    }
    return raw.takeIf { ok }
}

/**
 * Opens a notification's room or thread: a fresh screen (the screens read their room once), unless
 * that very room or thread is on top already.
 */
internal fun openCommunityTarget(navController: NavController, route: String) {
    val top = navController.currentBackStackEntry
    val args = top?.arguments
    val id = args?.getString("channelId")
    val type = args?.getString("type").orEmpty()
    val shown = when {
        id == null -> null
        top?.destination?.route == Routes.COMMUNITY_ROOM -> Routes.communityRoom(id, type)
        top?.destination?.route == Routes.COMMUNITY_THREAD -> Routes.communityThread(id, type, args?.getString("rootId").orEmpty())
        else -> null
    }
    if (shown != route) navController.navigate(route)
}
