package com.cruxcoach.android.ui.board

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.data.GradeScale
import com.cruxcoach.android.ui.navigation.ActiveDualReference
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.util.GradeDisplayHelper
import com.cruxcoach.data.repository.ClimbWithStats
import com.cruxcoach.domain.board.BoulderSide
import com.cruxcoach.domain.board.DualBoulderConflictReason

/**
 * Compact strip shown above the board when two horizontally disjoint boulders
 * are displayed simultaneously. Renders Left and Right pills matching their
 * physical positions on the wall.
 */
@Composable
internal fun DualBoulderStrip(
    primaryClimb: ClimbWithStats,
    paired: PairedBoulderState,
    gradeScale: GradeScale,
    onChangePaired: () -> Unit,
    onRemovePaired: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasLeftRightSplit = paired.side != null
    val leftIsPaired = paired.side == BoulderSide.LEFT
    val firstClimb = if (hasLeftRightSplit && leftIsPaired) paired.climb else primaryClimb
    val secondClimb = if (hasLeftRightSplit && leftIsPaired) primaryClimb else paired.climb
    val firstIsPaired = hasLeftRightSplit && leftIsPaired
    val secondIsPaired = !firstIsPaired
    val firstLabel = stringResource(
        if (hasLeftRightSplit) R.string.dual_boulder_side_left_short
        else R.string.dual_boulder_slot_first_short
    )
    val secondLabel = stringResource(
        if (hasLeftRightSplit) R.string.dual_boulder_side_right_short
        else R.string.dual_boulder_slot_second_short
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("dual_boulder_strip"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DualBoulderSidePill(
                sideLabel = firstLabel,
                climb = firstClimb,
                gradeScale = gradeScale,
                isPaired = firstIsPaired,
                onClick = if (firstIsPaired) onChangePaired else null,
                modifier = Modifier.weight(1f),
            )
            DualBoulderSidePill(
                sideLabel = secondLabel,
                climb = secondClimb,
                gradeScale = gradeScale,
                isPaired = secondIsPaired,
                onClick = if (secondIsPaired) onChangePaired else null,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onRemovePaired,
                modifier = Modifier
                    .size(28.dp)
                    .testTag("dual_boulder_remove_button"),
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.dual_boulder_remove),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun DualBoulderSidePill(
    sideLabel: String,
    climb: ClimbWithStats,
    gradeScale: GradeScale,
    isPaired: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val grade = climb.difficultyAverage?.let { GradeDisplayHelper.formatDifficulty(it, gradeScale) }
    val bgColor = if (isPaired) {
        OrangeAccent.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
    }
    Row(
        modifier = modifier
            .background(bgColor, RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = sideLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (isPaired) OrangeAccent else MaterialTheme.colorScheme.primary,
        )
        Text(
            text = climb.name,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isPaired) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (grade != null) {
            Text(
                text = grade,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Modal bottom sheet listing only boulders that are strictly horizontally
 * disjoint from the current boulder (no horizontal overlap).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DualBoulderPickerSheet(
    pickerState: DualBoulderPickerState,
    allowOverlap: Boolean,
    gradeScale: GradeScale,
    onQueryChange: (String) -> Unit,
    onSelect: (ClimbWithStats) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("dual_boulder_picker_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.dual_boulder_picker_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            if (!pickerState.isLoading && pickerState.totalCompatible > 0) {
                Text(
                    text = stringResource(
                        if (allowOverlap) R.string.dual_boulder_picker_subtitle_overlap
                        else R.string.dual_boulder_picker_subtitle,
                        pickerState.totalCompatible,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = pickerState.query,
                onValueChange = onQueryChange,
                singleLine = true,
                placeholder = {
                    Text(stringResource(R.string.dual_boulder_picker_search_placeholder))
                },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null)
                },
                trailingIcon = if (pickerState.query.isNotEmpty()) {
                    {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = null)
                        }
                    }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dual_boulder_search_input"),
                shape = RoundedCornerShape(12.dp),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 420.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    pickerState.isLoading -> {
                        CircularProgressIndicator(color = OrangeAccent)
                    }
                    pickerState.candidates.isEmpty() -> {
                        val emptyText = if (pickerState.query.isNotBlank()) {
                            stringResource(
                                R.string.dual_boulder_picker_no_search_results,
                                pickerState.query.trim(),
                            )
                        } else {
                            stringResource(
                                if (allowOverlap) R.string.dual_boulder_picker_empty_overlap
                                else R.string.dual_boulder_picker_empty
                            )
                        }
                        Text(
                            text = emptyText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            items(
                                items = pickerState.candidates,
                                key = { it.climb.uuid },
                            ) { candidate ->
                                DualBoulderCandidateRow(
                                    candidate = candidate,
                                    gradeScale = gradeScale,
                                    onClick = { onSelect(candidate.climb) },
                                )
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DualBoulderCandidateRow(
    candidate: DualBoulderCandidate,
    gradeScale: GradeScale,
    onClick: () -> Unit,
) {
    val climb = candidate.climb
    val grade = climb.difficultyAverage?.let { GradeDisplayHelper.formatDifficulty(it, gradeScale) }
    val sideText = stringResource(
        when (candidate.side) {
            BoulderSide.LEFT -> R.string.dual_boulder_side_left
            BoulderSide.RIGHT -> R.string.dual_boulder_side_right
            null -> R.string.dual_boulder_side_overlap
        }
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = OrangeAccent.copy(alpha = 0.14f),
        ) {
            Text(
                text = sideText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = OrangeAccent,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = climb.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val setter = climb.setterUsername
            if (!setter.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = setter,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (grade != null) {
            Text(
                text = grade,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/**
 * Compact bar shown in the browser whenever a remote or local active boulder
 * exists for the current board, offering a 1-tap compatibility filter.
 */
@Composable
internal fun DualBoulderBrowserFilterBar(
    reference: BrowserDualBoulderReference,
    filterActive: Boolean,
    allowOverlap: Boolean,
    onToggleFilter: () -> Unit,
    onClearLocal: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("board_browser_dual_filter_bar"),
        shape = RoundedCornerShape(12.dp),
        color = if (filterActive) {
            OrangeAccent.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        },
        border = BorderStroke(
            1.dp,
            if (filterActive) OrangeAccent.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Default.ViewColumn,
                contentDescription = null,
                tint = if (filterActive) OrangeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        if (reference.isRemote) R.string.dual_boulder_browser_active_remote
                        else R.string.dual_boulder_browser_active_local,
                        reference.climbName,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (filterActive) {
                    Text(
                        text = stringResource(
                            if (allowOverlap) R.string.board_filter_dual_boulder_hint_active_overlap
                            else R.string.board_filter_dual_boulder_hint_active,
                            reference.climbName,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            FilterChip(
                selected = filterActive,
                onClick = onToggleFilter,
                label = {
                    Text(
                        stringResource(R.string.dual_boulder_browser_filter_chip),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = CruxCoachDesign.colors.brandAccentContainer,
                    selectedLabelColor = CruxCoachDesign.colors.onBrandAccentContainer,
                ),
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .testTag("board_browser_dual_filter_chip"),
            )
            if (onClearLocal != null) {
                IconButton(
                    onClick = onClearLocal,
                    modifier = Modifier
                        .size(28.dp)
                        .testTag("board_browser_dual_clear_active"),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.dual_boulder_browser_clear_active),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/**
 * Compact coexistence bar shown on the detail screen when another boulder
 * (from another CruxCoach user or from this app) is currently active on the
 * board, letting the user explicitly combine both or replace the other boulder.
 */
@Composable
internal fun DualBoulderCoexistenceBar(
    reference: ActiveDualReference,
    isRemote: Boolean,
    conflict: DualBoulderConflictReason?,
    onCombine: () -> Unit,
    onReplace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val compatible = conflict == null
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("dual_boulder_coexistence_bar"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Default.ViewColumn,
                    contentDescription = null,
                    tint = if (compatible) OrangeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(
                        if (isRemote) R.string.dual_boulder_browser_active_remote
                        else R.string.dual_boulder_browser_active_local,
                        reference.climbName,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!compatible) {
                Text(
                    text = stringResource(conflictMessageRes(conflict)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onCombine,
                    enabled = compatible,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("dual_boulder_coexist_combine"),
                ) {
                    Text(stringResource(R.string.dual_boulder_coexist_combine), maxLines = 1)
                }
                OutlinedButton(
                    onClick = onReplace,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("dual_boulder_coexist_replace"),
                ) {
                    Text(stringResource(R.string.dual_boulder_coexist_replace), maxLines = 1)
                }
            }
        }
    }
}

/**
 * Dialog shown when tapping the Lamp while another boulder is active on the
 * board, letting the user choose between showing both together or replacing it.
 */
@Composable
internal fun DualBoulderDeliveryChoiceDialog(
    reference: ActiveDualReference,
    conflict: DualBoulderConflictReason?,
    onCombine: () -> Unit,
    onReplace: () -> Unit,
    onDismiss: () -> Unit,
) {
    val compatible = conflict == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.dual_boulder_delivery_dialog_title),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(
                        if (compatible) R.string.dual_boulder_delivery_dialog_message_compatible
                        else R.string.dual_boulder_delivery_dialog_message_incompatible,
                        reference.climbName,
                    ),
                )
                if (!compatible) {
                    Text(
                        stringResource(conflictMessageRes(conflict)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (compatible) {
                Button(
                    onClick = onCombine,
                    modifier = Modifier.testTag("dual_boulder_dialog_combine"),
                ) {
                    Text(stringResource(R.string.dual_boulder_coexist_combine))
                }
            } else {
                Button(
                    onClick = onReplace,
                    modifier = Modifier.testTag("dual_boulder_dialog_replace"),
                ) {
                    Text(stringResource(R.string.dual_boulder_coexist_replace))
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (compatible) {
                    TextButton(
                        onClick = onReplace,
                        modifier = Modifier.testTag("dual_boulder_dialog_replace"),
                    ) {
                        Text(stringResource(R.string.dual_boulder_coexist_replace))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        },
    )
}

private fun conflictMessageRes(reason: DualBoulderConflictReason): Int = when (reason) {
    DualBoulderConflictReason.SHARED_HOLDS -> R.string.dual_boulder_conflict_shared_holds
    DualBoulderConflictReason.HORIZONTAL_OVERLAP -> R.string.dual_boulder_conflict_horizontal_overlap
    DualBoulderConflictReason.INVALID_GEOMETRY -> R.string.dual_boulder_conflict_invalid_geometry
}
