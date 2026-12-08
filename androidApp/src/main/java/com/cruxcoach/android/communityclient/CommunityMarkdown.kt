package com.cruxcoach.android.communityclient

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.openUriOrToast
import com.cruxcoach.communityclient.BuzzLinks
import com.cruxcoach.communityclient.SafeMarkdown
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.RichTextScope

/**
 * Markdown from other people (messages, posts, canvases, the server's rules): images show as
 * links and load nothing by themselves; a tap opens only web and mail links, and a phone without
 * an app for them shows a toast instead of crashing. buzz:// links go to [LocalBuzzLinks] (the
 * room screen opens the room or message in CruxCoach); elsewhere they show a short note.
 */
@Composable
internal fun RichTextScope.CommunityMarkdown(content: String) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val links = LocalBuzzLinks.current
    val names = links?.roomNames.orEmpty()
    val safe = remember(content, names) { communityMarkdownSource(content, names) }
    Markdown(
        content = safe,
        onLinkClicked = { url ->
            when {
                BuzzLinks.isBuzz(url) && links != null -> links.onLink(BuzzLinks.parse(url))
                BuzzLinks.isBuzz(url) -> Toast.makeText(context, R.string.community_room_link_unsupported, Toast.LENGTH_SHORT).show()
                SafeMarkdown.isOpenable(url) -> uriHandler.openUriOrToast(context, url)
                else -> Toast.makeText(context, R.string.link_open_failed, Toast.LENGTH_SHORT).show()
            }
        },
    )
}

/**
 * The Markdown [CommunityMarkdown] hands to the renderer: bare buzz:// addresses as links named
 * after their room, then every image turned into a link. Images go last, so nothing the link
 * step writes can open one.
 */
internal fun communityMarkdownSource(content: String, roomNames: Map<String, String>): String =
    SafeMarkdown.withoutImages(BuzzLinks.linkify(content) { buzzLinkLabel(it, roomNames) })
