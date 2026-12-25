package com.cruxcoach.android.communityclient

import androidx.compose.runtime.compositionLocalOf
import com.cruxcoach.communityclient.BuzzLink
import com.cruxcoach.communityclient.ChannelType

/** Where a tapped buzz:// link goes inside CruxCoach. */
sealed interface LinkTarget {
    /** A message in the room on screen, already loaded. */
    data class ScrollTo(val messageId: String) : LinkTarget

    /** Another room; [focus] is a message to show first if the room has it on its first page. */
    data class OpenRoom(val channelId: String, val type: String, val focus: String? = null) : LinkTarget

    data class OpenThread(val channelId: String, val type: String, val rootId: String) : LinkTarget

    /** The room on screen (or a message in it that is not loaded): nothing to do. */
    data object Here : LinkTarget

    /** A link this app does not open: a one-line note at most. */
    data object Unsupported : LinkTarget
}

/**
 * Routes [link], tapped in room [here] (null outside a room), like the phone app's
 * message_content.dart: a room link opens the room (a link to the room on screen does nothing);
 * a message link with a thread opens the thread; a message in the room on screen scrolls to it
 * if it is in [loaded], else stays; a message elsewhere opens its room. [typeOf] knows the type
 * of the rooms in the list; an unknown room opens as a stream room.
 */
fun routeBuzzLink(link: BuzzLink, here: String?, loaded: Set<String>, typeOf: (String) -> ChannelType?): LinkTarget {
    fun type(id: String) = (typeOf(id) ?: ChannelType.STREAM).wire
    fun message(channelId: String, messageId: String, threadRoot: String?): LinkTarget = when {
        threadRoot != null && threadRoot != messageId -> LinkTarget.OpenThread(channelId, type(channelId), threadRoot)
        channelId == here && messageId in loaded -> LinkTarget.ScrollTo(messageId)
        channelId == here -> LinkTarget.Here
        else -> LinkTarget.OpenRoom(channelId, type(channelId), messageId)
    }
    return when (link) {
        is BuzzLink.Channel -> when {
            link.messageId != null -> message(link.channelId, link.messageId!!, null)
            link.channelId == here -> LinkTarget.Here
            else -> LinkTarget.OpenRoom(link.channelId, type(link.channelId))
        }
        is BuzzLink.Message -> message(link.channelId, link.messageId, link.threadRootId)
        is BuzzLink.Unsupported, BuzzLink.Invalid -> LinkTarget.Unsupported
    }
}

/**
 * Routes [link], tapped in the thread (or forum topic) [rootId] of room [channelId], whose rows
 * [loaded] are on screen: a message of this thread scrolls there (else nothing happens); this
 * room, or a message of it outside the thread, opens the room (at that message); everything else
 * goes as in the room ([routeBuzzLink]).
 */
fun routeInThread(link: BuzzLink, channelId: String, rootId: String, loaded: Set<String>, typeOf: (String) -> ChannelType?): LinkTarget {
    val messageId = when (link) {
        is BuzzLink.Message -> link.messageId
        is BuzzLink.Channel -> link.messageId
        else -> null
    }
    return when (val target = routeBuzzLink(link, channelId, loaded, typeOf)) {
        is LinkTarget.OpenThread ->
            if (target.channelId != channelId || target.rootId != rootId) target
            else if (messageId != null && messageId in loaded) LinkTarget.ScrollTo(messageId)
            else LinkTarget.Here
        LinkTarget.Here -> LinkTarget.OpenRoom(channelId, (typeOf(channelId) ?: ChannelType.STREAM).wire, messageId)
        else -> target
    }
}

/**
 * The text a buzz:// link shows in place of its address: `#room`, or `#room · ab12cd` for a
 * message (the phone app's link pill), when the room's name is known.
 */
fun buzzLinkLabel(link: BuzzLink, roomNames: Map<String, String>): String? = when (link) {
    is BuzzLink.Channel -> roomNames[link.channelId]?.let { name ->
        link.messageId?.let { "#$name · ${it.take(6)}" } ?: "#$name"
    }
    is BuzzLink.Message -> roomNames[link.channelId]?.let { "#$it · ${link.messageId.take(6)}" }
    else -> null
}

/** Room names for buzz:// links, and what a tap on one does. The room screen provides it. */
class BuzzLinkHandler(val roomNames: Map<String, String>, val onLink: (BuzzLink) -> Unit)

/** Null outside the room screen: there buzz:// links show a short note when tapped. */
val LocalBuzzLinks = compositionLocalOf<BuzzLinkHandler?> { null }
