package com.cruxcoach.android.communityclient

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.openUriOrToast
import com.cruxcoach.communityclient.SafeMarkdown
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.RichTextScope

/**
 * Markdown from other people (messages, posts, the server's rules): images show as links and
 * load nothing by themselves; a tap opens only web and mail links, and a phone without an app
 * for them shows a toast instead of crashing.
 */
@Composable
internal fun RichTextScope.CommunityMarkdown(content: String) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val safe = remember(content) { SafeMarkdown.withoutImages(content) }
    Markdown(
        content = safe,
        onLinkClicked = { url ->
            if (SafeMarkdown.isOpenable(url)) {
                uriHandler.openUriOrToast(context, url)
            } else {
                Toast.makeText(context, R.string.link_open_failed, Toast.LENGTH_SHORT).show()
            }
        },
    )
}
