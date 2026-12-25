package com.cruxcoach.android.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.R
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cruxcoach.android.data.BleShareUiState
import com.cruxcoach.android.data.BoardMismatch
import com.cruxcoach.android.data.OnBoardClimbEntry
import com.cruxcoach.android.data.OnBoardSource
import com.cruxcoach.android.data.OwnSessionState
import com.cruxcoach.android.data.SessionVisibility
import com.cruxcoach.android.ui.board.QueueDeliveryPolicy
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.ErrorRed
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.ui.theme.SuccessGreen
import com.cruxcoach.android.ui.theme.WarningYellow

private const val BLINKS = 3

/** Climb and angle of somebody else that blinked last: on the next page the same one is not new any more. */
private var lastBlinked: Pair<String, Int>? = null

/**
 * The opacity of the icon: it blinks [BLINKS] times when a [climb] of somebody else is new or changes, then it stands
 * still. A climb often hangs on a wall for hours, and every step of an animation wakes the phone. Read the value only
 * while drawing, so the chip is not composed anew for each step.
 */
@Composable
private fun blinkForNew(climb: Pair<String, Int>?): Animatable<Float, AnimationVector1D> {
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(climb) {
        alpha.snapTo(1f)
        if (climb == null || climb == lastBlinked) return@LaunchedEffect
        lastBlinked = climb
        repeat(BLINKS) {
            alpha.animateTo(0.4f, tween(500))
            alpha.animateTo(1f, tween(500))
        }
    }
    return alpha
}

@Composable
internal fun BleStatusChip(
    state: BleShareUiState,
    effectiveOnBoard: OnBoardClimbEntry?,
    onExpand: () -> Unit,
    onAddToQueue: (() -> Unit)?,
    onRandomToQueue: (() -> Unit)? = null,
) {
    val session = state.ownSession

    // Session mode: show session chip with inline controls
    if (session != null) {
        SessionChipContent(
            session = session,
            effectiveOnBoard = effectiveOnBoard,
            onExpand = onExpand,
            onAddToQueue = onAddToQueue,
            onRandomToQueue = onRandomToQueue,
            boardShowsInstead = state.boardShowsInstead,
        )
        return
    }

    // Normal BLE sharing chip
    val blink = blinkForNew(
        effectiveOnBoard?.takeIf { it.source == OnBoardSource.REMOTE_ACTIVE }?.let { it.climbUuid to it.angle },
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable { onExpand() },
        colors = CardDefaults.cardColors(
            containerColor = OrangeAccent.copy(alpha = 0.10f)
        ),
        shape = RoundedCornerShape(14.dp)
    ) {
      Column {
        val summary = if (effectiveOnBoard == null) buildChipSummary(state) else ""
        if (effectiveOnBoard != null || summary.isNotBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.CellTower,
                contentDescription = null,
                tint = OrangeAccent,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { alpha = blink.value }
            )
            Spacer(Modifier.width(8.dp))

            if (effectiveOnBoard != null) {
                // On-board climb is the primary info — skip secondary session/occupied counts
                ClimbLine(
                    name = "\"${effectiveOnBoard.name ?: stringResource(R.string.ble_unknown_climb)}\"",
                    detail = gradeAndAngle(effectiveOnBoard.grade, effectiveOnBoard.angle),
                    status = onBoardStatus(effectiveOnBoard),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Icon(
                Icons.Default.ExpandMore,
                contentDescription = stringResource(R.string.cd_expand),
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        }
      }
    }
}

/**
 * Mini-player: the compact "playlist is running" line. One glance
 * (timer, position, climb, participants), one shortcut (Next) — every
 * other control lives in the player screen, which a tap opens. Replaces
 * the old inline Prev/Pause/Stop strip that crowded the chip.
 */
@Composable
internal fun SessionChipContent(
    session: OwnSessionState,
    effectiveOnBoard: OnBoardClimbEntry?,
    onExpand: () -> Unit,
    onAddToQueue: (() -> Unit)?,
    onRandomToQueue: (() -> Unit)? = null,
    boardShowsInstead: BoardMismatch? = null,
) {
    val playback = LocalPlaylistPlayback.current
    val playbackState by playback.state.collectAsStateWithLifecycle()

    val sessionManager = LocalBoardSessionManager.current
    val sessionState by sessionManager.state.collectAsStateWithLifecycle()
    val openPlayer = LocalOpenPlaylistPlayer.current

    val timerColor = when {
        !sessionState.isActive -> OrangeAccent
        sessionState.isPaused -> WarningYellow
        else -> SuccessGreen
    }

    // The climb shares its line with the timer and up to four buttons. Where that leaves no room
    // for it, it gets a line of its own.
    val ownClimbLine = climbNeedsOwnLine()
    val queueClimb: @Composable (Modifier) -> Unit = { modifier ->
        ClimbLine(
            name = session.currentClimbName ?: "",
            detail = session.currentClimbGrade ?: "",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier,
        )
    }

    Column {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { openPlayer() }
                .testTag("ble_mini_player"),
            colors = CardDefaults.cardColors(containerColor = timerColor.copy(alpha = 0.12f)),
            shape = RoundedCornerShape(0.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {

                // Timer
                if (sessionState.isActive) {
                    Icon(Icons.Default.Timer, null, tint = timerColor, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        formatSessionTime(sessionState.elapsedSeconds),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (sessionState.isPaused) {
                        Text(" ⏸", style = MaterialTheme.typography.bodySmall, color = CruxCoachDesign.colors.caution)
                    }
                    Spacer(Modifier.width(10.dp))
                }

                // The playlist keeps this line. It used to lose it to whatever
                // was on the wall, in a row that otherwise carries only session
                // things — timer, participant count, next button — so an
                // unrelated climb read as "this is what you are playing". What
                // the wall shows is a statement about the wall; it belongs in
                // the line below, and only when the two disagree.
                Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = OrangeAccent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(5.dp))
                if (session.queue.isEmpty()) {
                    Text(stringResource(R.string.common_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                } else {
                    Text(
                        "${session.currentIndex + 1}/${session.queue.size}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = CruxCoachDesign.colors.onBrandAccentContainer
                    )
                    Spacer(Modifier.width(5.dp))
                    if (ownClimbLine) Spacer(Modifier.weight(1f)) else queueClimb(Modifier.weight(1f))
                    // Re-sending the queue's climb used to live in the conflict
                    // line, so it was reachable only once something had already
                    // gone wrong — though wanting the wall to show your climb
                    // again is an ordinary wish.
                    if (QueueDeliveryPolicy.canSend(playbackState.isHost, playbackState.boardConnected)) {
                        IconButton(
                            onClick = { playback.resendCurrentClimb() },
                            modifier = Modifier.size(28.dp).testTag("ble_queue_resend")
                        ) {
                            Icon(
                                Icons.Default.Lightbulb,
                                stringResource(R.string.ble_queue_resend),
                                tint = OrangeAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Random button on browser, Add button on detail screen
                if (onRandomToQueue != null) {
                    IconButton(onClick = onRandomToQueue, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Casino, stringResource(R.string.cd_random_add), modifier = Modifier.size(22.dp), tint = OrangeAccent)
                    }
                } else if (onAddToQueue != null) {
                    IconButton(onClick = onAddToQueue, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Add, stringResource(R.string.cd_add), modifier = Modifier.size(22.dp), tint = OrangeAccent)
                    }
                }

                // Single shortcut: Next — the one control you want at the
                // wall without opening the player. Routed through the
                // coordinator so it stays phase-aware (skips a running
                // rest instead of jumping past the upcoming climb).
                IconButton(
                    onClick = { playback.next() },
                    enabled = playbackState.hasNext,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Default.SkipNext, stringResource(R.string.cd_next), modifier = Modifier.size(22.dp))
                }
                // Open-player affordance.
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = stringResource(R.string.cd_open),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(4.dp))
            }
            if (ownClimbLine && session.queue.isNotEmpty()) {
                queueClimb(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp))
            }
        }

        Text(
            stringResource(
                if (session.visibility == SessionVisibility.JOINABLE) {
                    R.string.ble_session_visibility_status_joinable
                } else {
                    R.string.ble_session_visibility_status_local
                },
            ),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Second line: the wall, and only when it disagrees with the queue.
        // These two were the other way round — the queue was banished here and
        // appeared only during a conflict, while the wall took the line above.
        // Compared by UUID, never by name: names resolve asynchronously, so a
        // name comparison would report a mismatch for a moment on every advance.
        val boardDiffers = effectiveOnBoard != null &&
            effectiveOnBoard.climbUuid.isNotBlank() &&
            effectiveOnBoard.climbUuid != session.queue.getOrNull(session.currentIndex)?.climbUuid
        // A climb the board refused for its size says why the wall shows another one.
        val tooBig = playbackState.currentClimbTooBig
        val onWall = boardShowsInstead ?: effectiveOnBoard?.takeIf { boardDiffers }
            ?.let { BoardMismatch(it.climbUuid, it.angle, it.name, it.grade) }
        if (tooBig || session.externalBoardOverride || onWall != null) {
            WallShowsInstead(onWall, tooBig = tooBig)
        }
    }
}

/**
 * The wall shows something else than the playlist or session expects: [climb], or, when nobody
 * knows it, only that another app changed the lights. [tooBig]: the board refused the climb.
 */
@Composable
internal fun WallShowsInstead(
    climb: BoardMismatch?,
    tooBig: Boolean,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth().testTag("ble_wall_shows_instead"),
        colors = CardDefaults.cardColors(containerColor = WarningYellow.copy(alpha = 0.10f)),
        shape = RoundedCornerShape(0.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.SignalCellularAlt, null, tint = WarningYellow, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            if (tooBig || climb == null) {
                Text(
                    stringResource(if (tooBig) R.string.ble_queue_too_big else R.string.ble_external_board_override),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            } else {
                ClimbLine(
                    name = stringResource(
                        R.string.ble_board_shows_instead,
                        climb.name ?: stringResource(R.string.ble_unknown),
                    ),
                    detail = gradeAndAngle(climb.grade, climb.angle),
                    nameLines = if (climbNeedsOwnLine()) 2 else 1,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}


@Composable
private fun onBoardStatus(onBoard: OnBoardClimbEntry): String = stringResource(
    when (onBoard.source) {
        OnBoardSource.REMOTE_ACTIVE -> R.string.ble_climbing_now
        OnBoardSource.REMOTE_LAST, OnBoardSource.LOCAL_MANAGER ->
            if (onBoard.isStillProjected) R.string.ble_still_visible else R.string.ble_last_climb
        OnBoardSource.LOCAL_ACTIVE -> R.string.ble_your_climb
        OnBoardSource.SESSION_REMOTE -> R.string.ble_session_climb
    }
)

/** What the chip says when no climb is named: a taken board, playlists nearby. */
@Composable
internal fun buildChipSummary(state: BleShareUiState): String = buildString {
    if (state.boardOccupiedCount > 0) {
        append(stringResource(R.string.ble_board_occupied))
    }
    if (state.nearbySessions.isNotEmpty()) {
        if (isNotEmpty()) append(" · ")
        append(
            pluralStringResource(
                R.plurals.ble_nearby_playlists,
                state.nearbySessions.size,
                state.nearbySessions.size,
            )
        )
    }
}

internal fun formatSessionTime(totalSeconds: Int): String {
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}

/**
 * FEAT-044 §12: "board is shared" status with a one-tap stop.
 *
 * Rides inside the regular BLE status block rather than as a card of its own.
 * As a separate strip it read as unrelated to the board state directly above
 * it, and on a screen with nothing else to show the block below it collapsed
 * entirely — the host then saw sharing but not the climb on the board.
 *
 * Stopping affects only relay transport; queue and board ownership stay intact.
 */
@Composable
internal fun RelaySharingLine(
    boardName: String?,
    clientCount: Int,
    onStop: () -> Unit,
    /** Off when this line is the only content of its block. */
    showDivider: Boolean = true,
) {
    if (showDivider) {
        HorizontalDivider(
            color = SuccessGreen.copy(alpha = 0.25f),
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("relay_status_chip")
            .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
            Icon(
                Icons.Default.CellTower,
                contentDescription = null,
                tint = SuccessGreen,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(
                    R.string.relay_chip_text,
                    boardName ?: stringResource(R.string.ble_unknown),
                    clientCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                // Two lines: inside a card the German text plus the stop button
                // never fit on one, and it was cut mid-word ("1 verbund…") —
                // hiding the very number the line exists to report.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        TextButton(onClick = onStop, modifier = Modifier.testTag("relay_chip_stop")) {
            Text(
                stringResource(R.string.relay_chip_stop),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * FEAT-044 §12: terminal relay errors (board lost, failed start) rendered by
 * [BleStatusArea] once sharing is off — the sheet's error surface only exists
 * while its CONNECTED branch shows, which is gone by then. Dismiss clears the
 * error on the manager.
 */
@Composable
internal fun RelayErrorRow(
    text: String,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("relay_error_row"),
        colors = CardDefaults.cardColors(
            containerColor = ErrorRed.copy(alpha = 0.10f)
        ),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = ErrorRed,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("relay_error_dismiss")) {
                Text(
                    stringResource(R.string.action_ok),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
