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
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import com.cruxcoach.android.MainActivity
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.navigation.Routes
import com.cruxcoach.communityclient.ChannelType
import com.cruxcoach.communityclient.CommunityEndpoint
import com.cruxcoach.communityclient.MediaKind
import com.cruxcoach.communityclient.NotifyExcerpt
import com.cruxcoach.communityclient.NotifyText
import com.cruxcoach.communityclient.RoomNotice

/**
 * The community's notifications: one channel "Community", one notification per room under a
 * summary. A phone locked with a PIN, pattern or password shows at most "New message in the
 * community": the room notifications are secret on the lock screen, whatever the phone's setting
 * for sensitive content, and the summary says nothing else. Once unlocked, each shows the room's
 * name, the newest sender and a plain excerpt. A tap opens the room (the thread, when every
 * message counted is in one) inside the app; nothing points outside it.
 */
internal class CommunityNotifications(
    private val context: Context,
    /** The notifications on show, as the system lists them (a test lists them late, as the system can). */
    private val onShow: () -> List<StatusBarNotification> = { context.getSystemService(NotificationManager::class.java).activeNotifications.toList() },
) : CommunityNoticeSink {
    private val manager = NotificationManagerCompat.from(context)

    /**
     * The channel exists from the first look at the switch on, so the system settings can show it.
     * The lock screen is handled on each notification: Android ignores a lock-screen visibility the
     * app sets on its own channel.
     */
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
        // The system removes a notification after cancel() returns: what stays is decided before,
        // so the summary does not outlive its last room.
        val gone = rooms.map { TAG_ROOM + it }.toSet()
        val remaining = shownRooms().filterNot { it in gone }
        gone.forEach { manager.cancel(it, ID_ROOM) }
        if (remaining.isEmpty()) manager.cancel(TAG_SUMMARY, ID_SUMMARY)
    }

    override fun cancelAll() {
        shownRooms().forEach { manager.cancel(it, ID_ROOM) }
        manager.cancel(TAG_SUMMARY, ID_SUMMARY)
    }

    /** Tags of the room notifications on show. */
    private fun shownRooms(): List<String> =
        runCatching { onShow() }.getOrDefault(emptyList())
            .mapNotNull { it.tag?.takeIf { tag -> tag.startsWith(TAG_ROOM) } }

    /** [notice] as the room's notification. */
    fun build(endpoint: CommunityEndpoint, notice: RoomNotice): Notification {
        val latest = notice.latest
        val body = bodyOf(NotifyText.excerpt(latest.content, latest.tags, endpoint))
        val text = notice.senderName?.let(::cleanLabel)?.takeIf { it.isNotEmpty() }?.let { "$it: $body" } ?: body
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(ICON)
            // A DM has no name of its own here (the check keeps no person's name): "Direct message".
            .setContentTitle(
                if (notice.room.type == ChannelType.DM.wire) context.getString(R.string.community_dm_untitled)
                else cleanLabel(notice.room.name).ifEmpty { context.getString(R.string.community_notify_channel) },
            )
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
            // Hidden on a locked phone whatever its setting for sensitive content; the summary stands in.
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setPublicVersion(publicVersion())
            .setGroup(GROUP)
            .setContentIntent(open(routeOf(notice), notice.room.id.hashCode()))
            .setAutoCancel(true)
            .build()
    }

    /** Neutral words only (no room, no name, no count), so the lock screen may show it as it is. */
    private fun summary(): Notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(ICON)
        .setContentTitle(context.getString(R.string.community_notify_channel))
        .setContentText(context.getString(R.string.community_notify_public))
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setGroup(GROUP)
        .setGroupSummary(true)
        .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
        .setContentIntent(open(Routes.community(), REQUEST_SUMMARY))
        .setAutoCancel(true)
        .build()

    /** No room, no name, no words: for a lock screen that redacts the room notifications instead of hiding them. */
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
        return listOfNotNull(word, excerpt.text.filterNot { isDirectionMark(it) }.trim().ifEmpty { null }).joinToString(" · ")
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

        /** Marks that turn the reading direction: a name or a message could mix up the line with them. */
        private fun isDirectionMark(it: Char): Boolean =
            it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' || it == '\u200E' || it == '\u200F'

        /** A name or room name as one short line, without control and direction characters. */
        internal fun cleanLabel(raw: String): String =
            raw.filterNot { it.isISOControl() || isDirectionMark(it) }
                .trim().take(MAX_LABEL)
    }
}

private val ROOM_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
private val EVENT_ID = Regex("^[0-9a-f]{64}$")
private val ROOM_TYPES = setOf("stream", "forum", "dm")

/**
 * [raw] when it is a room or thread a community notification opens, else null: exactly
 * `community_room/<uuid>/<stream|forum|dm>` or `community_thread/<uuid>/<stream|forum|dm>/<event id>`.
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
 * A `navigate_to` extra MainActivity takes from outside: Community itself, or a notification's room
 * or thread ([communityNotificationRoute]). In every build.
 */
internal fun isCommunityNavigateTo(raw: String): Boolean = raw == Routes.COMMUNITY || communityNotificationRoute(raw) != null

/**
 * Opens a notification's room or thread: a fresh screen (the screens read their room once), unless
 * that very room or thread is on top already. Without the room list on the back stack (the app
 * started from the notification, or showed another screen), the list goes below it, and below a
 * thread its room: Back walks through the community as if the user had come that way. Only the
 * screen on top is built; the ones below are built when Back reaches them.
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
    if (shown == route) return
    if (runCatching { navController.getBackStackEntry(Routes.COMMUNITY) }.isFailure) {
        navController.navigate(Routes.COMMUNITY)
        roomOfThread(route)?.let { navController.navigate(it) }
    }
    navController.navigate(route)
}

/** The room of a notification's thread route; null for a room route. */
private fun roomOfThread(route: String): String? =
    route.split('/').takeIf { it.size == 4 && it[0] == "community_thread" }?.let { Routes.communityRoom(it[1], it[2]) }
