package com.cruxcoach.android.ui.board

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.ui.theme.WarningYellow
import com.cruxcoach.data.repository.Climb_lists

/**
 * Standalone host: backs the dialog with [AddToListViewModel] so any
 * screen (browser long-press, detail, player) can offer add-to-list
 * without carrying the toggle logic itself.
 */
@Composable
fun AddToListDialogHost(
    climbUuid: String,
    angle: Int,
    onDismiss: () -> Unit,
    viewModel: AddToListViewModel = androidx.hilt.navigation.compose.hiltViewModel(),
) {
    androidx.compose.runtime.LaunchedEffect(climbUuid, angle) {
        viewModel.open(climbUuid, angle)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    AddToListDialog(
        lists = state.lists,
        climbInListIds = state.climbInListIds,
        newListName = state.newListName,
        onToggleList = viewModel::toggleList,
        onNewListNameChanged = viewModel::updateNewListName,
        onCreateAndAdd = viewModel::createNewListAndAdd,
        onDismiss = onDismiss,
        showAddToRunning = state.playbackActive,
        addedToRunning = state.addedToRunning,
        onAddToRunning = viewModel::addToRunningPlaylist,
    )
}

@Composable
internal fun AddToListDialog(
    lists: List<Climb_lists>,
    climbInListIds: Set<Long>,
    newListName: String,
    onToggleList: (Long) -> Unit,
    onNewListNameChanged: (String) -> Unit,
    onCreateAndAdd: () -> Unit,
    onDismiss: () -> Unit,
    /** Running-playlist shortcut row (browser/detail long-press context). */
    showAddToRunning: Boolean = false,
    addedToRunning: Boolean = false,
    onAddToRunning: (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.board_addtolist_title), fontWeight = FontWeight.Bold) },
        textScrolls = false,
        text = {
            // The keyboard stayed up after an inline create and covered
            // "Done", so the next tap meant for it typed into the name field.
            // Read here: the dialog is its own window with its own focus.
            val focusManager = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            val createAndCloseKeyboard = {
                if (newListName.isNotBlank()) onCreateAndAdd()
                keyboard?.hide()
                focusManager.clearFocus()
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showAddToRunning && onAddToRunning != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !addedToRunning) { onAddToRunning() }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (addedToRunning) Icons.Default.Check
                            else Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = null,
                            tint = OrangeAccent,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            stringResource(
                                if (addedToRunning) R.string.playlist_added_to_running
                                else R.string.playlist_add_to_running
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = OrangeAccent
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }
                // Only the lists scroll. With a dozen lists the column ran past
                // the dialog, clipping the last ones and pushing the "New
                // list" field out of sight below "Done".
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                ) {
                    lists.forEach { list ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = climbInListIds.contains(list.id),
                                onCheckedChange = { onToggleList(list.id) },
                                colors = CheckboxDefaults.colors(checkedColor = OrangeAccent)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                when {
                                    list.isBuiltin -> Icons.Default.Star
                                    list.hasPlaybackPlan -> Icons.AutoMirrored.Filled.PlaylistPlay
                                    else -> Icons.AutoMirrored.Filled.PlaylistAdd
                                },
                                contentDescription = null,
                                tint = when {
                                    list.isBuiltin -> WarningYellow
                                    list.hasPlaybackPlan -> OrangeAccent
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(list.displayName(), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newListName,
                        onValueChange = onNewListNameChanged,
                        placeholder = { Text(stringResource(R.string.board_addtolist_new_list)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { createAndCloseKeyboard() }),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                        textStyle = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    IconButton(
                        onClick = createAndCloseKeyboard,
                        enabled = newListName.isNotBlank()
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = stringResource(R.string.cd_create),
                            tint = if (newListName.isNotBlank()) OrangeAccent
                                   else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (newListName.isNotBlank()) onCreateAndAdd()
                onDismiss()
            }) {
                Text(stringResource(R.string.board_addtolist_done), fontWeight = FontWeight.Bold, color = OrangeAccent)
            }
        }
    )
}
