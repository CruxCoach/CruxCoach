package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ui.theme.CruxCoachDesign
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.data.GradeScale
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.theme.*
import com.cruxcoach.android.util.GradeDisplayHelper
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.domain.board.IntensityZones

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ClimbCard(
    climb: ClimbWithStats,
    gradeScale: GradeScale = GradeScale.V_SCALE,
    zones: IntensityZones? = null,
    onNavigateToSetter: ((pubkey: String) -> Unit)? = null,
    onClimbClick: (String) -> Unit,
    /** Long-press: add-to-list/playlist shortcut (browser context). */
    onClimbLongClick: ((String) -> Unit)? = null,
    /** One-tap append action, present only while a local playlist is running. */
    onAddToBoardPlaylist: (() -> Unit)? = null,
    /** Number of occurrences already queued at this angle. */
    boardPlaylistCount: Int = 0,
    /** The climber's own log of this climb at the browsed angle (#120); null = nothing logged, no badge. */
    logStatus: ClimbLogStatus? = null,
) {
    // Cache computed values — estimateMoveCount() parses the frames string (expensive),
    // and formatDifficulty() does a lookup + String.format. Both are stable across
    // recompositions for the same climb.
    val grade = remember(climb.difficultyAverage, gradeScale) {
        climb.difficultyAverage?.let { GradeDisplayHelper.formatDifficulty(it, gradeScale) } ?: "?"
    }
    val moveCount = climb.moveCount
    val qualityText = remember(climb.qualityAverage) {
        climb.qualityAverage?.let { "%.1f".format(it) + "★" }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            // combinedClickable instead of Card(onClick): long-press opens
            // the add-to-list dialog straight from the browse list.
            .combinedClickable(
                onClick = { onClimbClick(climb.uuid) },
                onLongClick = onClimbLongClick?.let { cb -> { cb(climb.uuid) } },
            )
            .testTag("board_climb_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Keep names and move counts clear of long catalogue totals at
            // narrow widths or large fonts; retain every action and value.
            val stackStats = maxWidth < 360.dp || LocalDensity.current.fontScale > 1.2f
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Grade badge
                    Surface(
                        color = zoneColorForDifficulty(climb.difficultyAverage ?: 0.0, zones),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                grade,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = DarkBackground
                            )
                            // The grade of another angle says which.
                            climb.statsAngle?.let {
                                Text("$it°", style = MaterialTheme.typography.labelSmall, color = DarkBackground)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                climb.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = if (stackStats) 2 else 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            // "Entwurf" (draft) badge: a community/own climb is a
                            // draft until it has a live Nostr publication. FEAT-024:
                            // nostr_event_id is the SINGLE canonical publish signal —
                            // the climb detail screen keys off the same column, so the
                            // browser and detail can never disagree. source=='local'
                            // scopes the badge to climbs authored on this device;
                            // sync_status is intentionally NOT consulted (it can drift
                            // from the real publish state).
                            val showDraftBadge = climb.source == "local" &&
                                climb.nostrEventId.isNullOrBlank()
                            if (showDraftBadge) {
                                Surface(
                                    color = CruxCoachDesign.colors.brandAccentContainer,
                                    contentColor = CruxCoachDesign.colors.onBrandAccentContainer,
                                    shape = RoundedCornerShape(4.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.climb_card_draft_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        // Setter line: prefer the Kind-0/setter_username already
                        // resolved into the row; else fall back to a short
                        // `npub:<…>` stub for cruxcoach/local rows so own drafts
                        // and own published climbs always show *something* even
                        // when the local Kind-0 profile hasn't been published
                        // yet (cache miss → setter_username column is NULL).
                        // Mirrors BoardClimbDetailViewModel.seedSetterProfile.
                        val setterDisplay = climb.setterUsername?.takeIf { it.isNotBlank() }
                            ?: if (climb.origin == "cruxcoach" || climb.source == "local") {
                                climb.createdByPubkey?.takeIf { it.isNotBlank() }
                                    ?.let { "npub:${it.take(16)}" }
                            } else null
                        // Click behaviour mirrors BoardClimbDetailScreen: only
                        // cruxcoach-origin rows with a known pubkey navigate to the
                        // setter's profile. Native Kilter rows render as plain
                        // unclickable text — no search-bar trigger, no link
                        // affordance.
                        val setterPubkey = climb.createdByPubkey?.takeIf { it.isNotBlank() }
                        val navigateToSetter = onNavigateToSetter
                        val onSetterClick: (() -> Unit)? =
                            if (climb.origin == "cruxcoach" && setterPubkey != null && navigateToSetter != null) {
                                { navigateToSetter(setterPubkey) }
                            } else null
                        ClimbMetaLine(
                            setter = setterDisplay,
                            isRoute = climb.isRoute,
                            framesCount = climb.framesCount,
                            moveCount = moveCount,
                            onSetterClick = onSetterClick,
                        )
                        // The own-log badge has its own line. Leading the setter line it cut the
                        // setter down to a few letters and pushed the move count against the
                        // catalogue totals at phone width; when the stats stack (narrow or large
                        // font) it joins their wrapping row instead.
                        if (logStatus != null && !stackStats) {
                            ClimbLogStatusBadge(logStatus, Modifier.padding(top = 4.dp))
                        }
                    }

                    if (onAddToBoardPlaylist != null) {
                        val queuedDescription = if (boardPlaylistCount > 0) {
                            pluralStringResource(
                                R.plurals.board_playlist_already_queued,
                                boardPlaylistCount,
                                boardPlaylistCount,
                            )
                        } else null
                        Box(contentAlignment = Alignment.TopEnd) {
                            IconButton(
                                onClick = onAddToBoardPlaylist,
                                modifier = Modifier
                                    .size(48.dp)
                                    .semantics {
                                        queuedDescription?.let { stateDescription = it }
                                    }
                                    .testTag("board_climb_add_to_playlist"),
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = stringResource(R.string.board_playlist_add),
                                    tint = OrangeAccent,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                            if (boardPlaylistCount > 0) {
                                Surface(
                                    color = OrangeAccent,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.padding(top = 2.dp).clearAndSetSemantics { },
                                ) {
                                    Text(
                                        "$boardPlaylistCount",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = CruxCoachDesign.colors.onBrandAccent,
                                        modifier = Modifier.padding(horizontal = 5.dp),
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.width(2.dp))
                    }

                    // The "+" keeps its own distance; without it a long setter pushed "6 moves" against the ascents.
                    if (!stackStats) {
                        ClimbCatalogueStats(climb, qualityText, modifier = Modifier.padding(start = if (onAddToBoardPlaylist == null) 8.dp else 0.dp))
                    }
                }
                if (stackStats && (logStatus != null || qualityText != null || climb.ascensionistCount != null || climb.benchmarkDifficulty > 0.0)) {
                    ClimbCatalogueStats(
                        climb, qualityText, stacked = true,
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        logStatus = logStatus,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClimbCatalogueStats(
    climb: ClimbWithStats,
    qualityText: String?,
    stacked: Boolean = false,
    modifier: Modifier = Modifier,
    /** Shown first, only in the [stacked] layout (the row form gives it a line under the setter). */
    logStatus: ClimbLogStatus? = null,
) {
    val content: @Composable () -> Unit = {
        if (stacked && logStatus != null) {
            ClimbLogStatusBadge(logStatus)
        }
        if (climb.benchmarkDifficulty > 0.0) {
            Icon(
                Icons.Default.Verified,
                contentDescription = stringResource(R.string.board_detail_benchmark),
                tint = OrangeAccent,
                modifier = Modifier.size(16.dp)
            )
        }
        qualityText?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = WarningYellow,
                fontWeight = FontWeight.Bold
            )
        }
        climb.ascensionistCount?.let {
            Text(
                pluralStringResource(R.plurals.board_climb_sends_count, it.toInt(), it),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (stacked) {
        FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) { content() }
    } else {
        Column(modifier, horizontalAlignment = Alignment.End) { content() }
    }
}

/**
 * The climber's own log of a browse row's climb (#120), always as an icon and a word or angle, never by colour
 * alone, and read out as one sentence. A log elsewhere is drawn weaker (outline, muted, no fill) than one at the
 * angle on screen, because the status filter still counts that climb as new here. Sent and tried elsewhere differ as
 * they do here: a check, or a dot.
 */
@Composable
internal fun ClimbLogStatusBadge(status: ClimbLogStatus, modifier: Modifier = Modifier) {
    val colors = CruxCoachDesign.colors
    when (status) {
        ClimbLogStatus.Sent -> LogStatusChip(
            icon = Icons.Filled.CheckCircle,
            iconTint = SuccessGreen,
            iconSize = 13.dp,
            label = stringResource(R.string.climb_log_status_sent),
            description = stringResource(R.string.cd_climb_log_status_sent),
            container = colors.positiveContainer,
            content = colors.onPositiveContainer,
            border = null,
            emphasized = true,
            modifier = modifier,
        )
        ClimbLogStatus.Attempted -> LogStatusChip(
            icon = Icons.Filled.FiberManualRecord,
            iconTint = OrangeAccent,
            iconSize = 11.dp,
            label = stringResource(R.string.climb_log_status_tried),
            description = stringResource(R.string.cd_climb_log_status_tried),
            container = colors.brandAccentContainer,
            content = colors.onBrandAccentContainer,
            border = null,
            emphasized = true,
            modifier = modifier,
        )
        is ClimbLogStatus.Elsewhere -> {
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            val sent = status is ClimbLogStatus.SentElsewhere
            LogStatusChip(
                icon = if (sent) Icons.Outlined.CheckCircle else Icons.Filled.FiberManualRecord,
                iconTint = if (sent) muted else OrangeAccent,
                iconSize = if (sent) 13.dp else 11.dp,
                label = formatLogAngles(status.shown) + if (status.more > 0) " +${status.more}" else "",
                description = stringResource(
                    if (sent) R.string.cd_climb_log_status_sent_elsewhere else R.string.cd_climb_log_status_tried_elsewhere,
                    formatLogAngles(status.angles),
                ),
                container = Color.Transparent,
                content = muted,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                emphasized = false,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun LogStatusChip(
    icon: ImageVector,
    iconTint: Color,
    iconSize: Dp,
    label: String,
    description: String,
    container: Color,
    content: Color,
    border: BorderStroke?,
    emphasized: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(4.dp),
        border = border,
        modifier = modifier
            .clearAndSetSemantics { contentDescription = description }
            .testTag("climb_card_log_status"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(iconSize))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
internal fun NoBoardDataCard(onSyncClick: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.padding(32.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    stringResource(R.string.board_climb_no_data_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    stringResource(R.string.board_climb_no_data_message),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onSyncClick,
                    modifier = Modifier.testTag("board_sync_navigate"),
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.board_sync_title), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * Compact match/no-match icon for climb cards.
 *
 * Gate any call site on `ClimbWithStats.isMatchStateKnown` — for community and
 * BoardSesh climbs the stored flag is a placeholder, and a green "Matching"
 * icon there would be invented information.
 */
@Composable
internal fun MatchIndicator(isNomatch: Boolean) {
    val color = if (isNomatch) ErrorRed else SuccessGreen
    Box(modifier = Modifier.size(16.dp)) {
        Icon(
            Icons.Default.PanTool,
            contentDescription = stringResource(if (isNomatch) R.string.board_detail_no_matching else R.string.board_detail_matching),
            tint = color,
            modifier = Modifier.size(16.dp)
        )
        if (isNomatch) {
            Canvas(modifier = Modifier.matchParentSize()) {
                drawLine(
                    color = color,
                    start = Offset(0f, size.height),
                    end = Offset(size.width, 0f),
                    strokeWidth = 2.dp.toPx()
                )
            }
        }
    }
}
