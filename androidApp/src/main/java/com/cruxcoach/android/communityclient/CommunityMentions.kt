package com.cruxcoach.android.communityclient

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.communityclient.CommunityMessage
import com.cruxcoach.communityclient.MentionCandidate
import com.cruxcoach.communityclient.MentionSpan
import com.cruxcoach.communityclient.Mentions
import com.cruxcoach.communityclient.Npub
import com.halilibo.richtext.ui.RichTextStyle
import com.halilibo.richtext.ui.string.RichTextString
import com.halilibo.richtext.ui.string.RichTextStringStyle
import com.halilibo.richtext.ui.string.richTextString
import com.halilibo.richtext.ui.string.withFormat

/** Opens the sheet of a person whose name is tapped in a message; null where there is none (a preview). */
internal val LocalOpenPerson = staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * The names the people a message tags (`p`) may be written with in its text: the profile's names,
 * the name the composer writes for them, the one the room shows, and their short or whole npub.
 * Only tagged people count, so nobody can make a text look like a mention that reached someone.
 */
internal fun mentionNames(message: CommunityMessage, people: RoomPeople): Map<String, List<String>> =
    if ('@' !in message.displayContent) emptyMap()
    else message.mentions.associateWith { key ->
        val profile = people.profiles[key]
        listOfNotNull(
            profile?.label, profile?.name, profile?.label?.let(Mentions::safeLabel), people.name(key), shortNpubOf(key), Npub.of(key),
        ).filter { it.isNotBlank() }.distinct()
    }

/**
 * Whether [text] has nothing but mentions that would show as a link: its links then look like
 * names on a tint, without the underline other links keep. Unsure counts as no.
 */
internal fun onlyMentionsAreLinks(text: String): Boolean =
    LINK_SIGNS.none { text.contains(it, ignoreCase = true) } && text.indices.none { text[it] == '@' && it > 0 && text[it - 1].isLetterOrDigit() }

private val LINK_SIGNS = listOf("](", "][", "]:", "://", "www.", "<")

/** [linkStyle] for a text whose only links are mentions ([onlyMentionsAreLinks]): the name on the quiet orange of a selected chip. */
@Composable
internal fun mentionStyle(): RichTextStyle {
    val look = mentionLook()
    val base = linkStyle()
    return remember(base, look) { base.copy(stringStyle = (base.stringStyle ?: RichTextStringStyle.Default).copy(linkStyle = look)) }
}

@Composable
private fun mentionLook(): SpanStyle {
    val colors = CruxCoachDesign.colors
    return SpanStyle(
        color = colors.onBrandAccentContainer,
        background = colors.brandAccentContainer,
        fontWeight = FontWeight.SemiBold,
        textDecoration = TextDecoration.None,
    )
}

/** [text] (a line of plain words, [isPlainParagraph]) with its names as links, as Markdown would draw them, without waiting for its parse. */
internal fun plainWithMentions(text: String, spans: List<MentionSpan>, onPerson: (String) -> Unit): RichTextString = richTextString {
    var from = 0
    for (span in spans) {
        append(text.substring(from, span.start))
        withFormat(RichTextString.Format.Link { onPerson(span.pubkeys.first()) }) {
            withFormat(RichTextString.Format.Bold) { append(text.substring(span.start, span.end)) }
        }
        from = span.end
    }
    append(text.substring(from))
}

/**
 * The names in a text being written that will tag someone when it is sent ([Mentions.named]), on
 * the same tint as in a message: whoever writes sees that the name was understood.
 */
@Composable
internal fun rememberMentionHighlight(chosen: List<MentionCandidate>, mentionable: List<MentionCandidate>): VisualTransformation {
    val look = mentionLook()
    return remember(chosen, mentionable, look) { MentionHighlight(chosen, mentionable, look) }
}

private data class MentionHighlight(val chosen: List<MentionCandidate>, val mentionable: List<MentionCandidate>, val look: SpanStyle) : VisualTransformation {
    private val members = mentionable.mapTo(HashSet()) { it.pubkey }

    override fun filter(text: AnnotatedString): TransformedText {
        val spans = if ('@' in text.text) Mentions.named(text.text, chosen, members, mentionable) else emptyList()
        if (spans.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val styled = AnnotatedString.Builder(text).apply { spans.forEach { addStyle(look, it.start, it.end) } }.toAnnotatedString()
        return TransformedText(styled, OffsetMapping.Identity)
    }
}
