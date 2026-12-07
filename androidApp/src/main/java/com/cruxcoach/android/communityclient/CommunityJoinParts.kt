package com.cruxcoach.android.communityclient

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.CommunityProfile

/** The fix next to a status line: its word, or its symbol alone at a large font, so the text keeps room. */
internal class LineFix(val label: String, val icon: ImageVector, val onClick: () -> Unit, val enabled: Boolean = true)

/**
 * One status line: a red symbol, a short text and the button that fixes it. The text may wrap at a
 * large font on a narrow screen rather than lose its end. TalkBack reads it when it appears.
 */
@Composable
internal fun StatusLine(text: String, fix: LineFix?, modifier: Modifier = Modifier, tag: String = "community_status_line") {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        if (fix != null) {
            if (LocalDensity.current.fontScale > COMPACT_FONT_SCALE) {
                IconButton(onClick = fix.onClick, enabled = fix.enabled) { Icon(fix.icon, fix.label) }
            } else {
                TextButton(onClick = fix.onClick, enabled = fix.enabled) { Text(fix.label, maxLines = 1) }
            }
        }
    }
}

/** A point of a short list: its symbol in a tinted circle, then a few words. */
@Composable
internal fun PointRow(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(22.dp))
        }
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
    }
}

/** The text of a join problem; [waitSeconds] counts down after too many tries. */
@Composable
internal fun joinProblemText(problem: JoinProblem, waitSeconds: Int): String = when (problem) {
    JoinProblem.FULL -> stringResource(R.string.community_join_full)
    JoinProblem.PAUSED -> stringResource(R.string.community_join_paused)
    JoinProblem.OFFLINE -> stringResource(R.string.community_join_offline)
    JoinProblem.RATE_LIMITED -> if (waitSeconds > 0) {
        stringResource(R.string.community_join_rate_limited_wait, waitSeconds)
    } else {
        stringResource(R.string.community_join_rate_limited)
    }
    JoinProblem.POLICY_CHANGED -> stringResource(R.string.community_join_policy_changed)
    JoinProblem.INVALID -> stringResource(R.string.community_join_invalid)
    JoinProblem.SIGN_REFUSED -> stringResource(R.string.community_join_sign_refused)
    JoinProblem.SERVER -> stringResource(R.string.community_join_server)
}

/**
 * Initials on a colour from the key, or a person symbol without a name. Never a picture. The
 * same dark colours as the room's avatars (white letters at 5:1 or more).
 */
@Composable
internal fun InitialsAvatar(pubkey: String, label: String?, size: Dp = 48.dp) {
    val color = INITIALS_COLORS[(pubkey.hashCode() and Int.MAX_VALUE) % INITIALS_COLORS.size]
    Box(Modifier.size(size).background(color, CircleShape), contentAlignment = Alignment.Center) {
        val initials = label?.let(::initialsOf).orEmpty()
        if (initials.isEmpty()) {
            Icon(Icons.Outlined.Person, null, tint = Color.White, modifier = Modifier.size(size / 2))
        } else {
            // In dp, not sp: the circle does not grow with the font, so its letters must not either.
            val text = with(LocalDensity.current) { (size * 0.38f).toSp() }
            Text(
                initials,
                maxLines = 1,
                style = TextStyle(
                    color = Color.White,
                    fontSize = text,
                    lineHeight = text,
                    fontWeight = FontWeight.Bold,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                ),
            )
        }
    }
}

private val INITIALS_COLORS = listOf(
    Color(0xFF3949AB), Color(0xFF00796B), Color(0xFF6D4C41), Color(0xFF5E35B1),
    Color(0xFF1565C0), Color(0xFF2E7D32), Color(0xFFAD1457), Color(0xFF455A64),
)

/** The label of [pubkey]'s profile, if it has one. */
internal fun Map<String, CommunityProfile>.labelOf(pubkey: String): String? = this[pubkey]?.label?.takeIf { it.isNotBlank() }

/** A small chip without action: a symbol and a word, as state rather than a sentence. */
@Composable
internal fun StateChip(icon: ImageVector, text: String, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(
        Modifier.background(MaterialTheme.colorScheme.surfaceVariant, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
        // One word: never broken inside it.
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
