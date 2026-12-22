package com.cruxcoach.android.ui.board

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.data.RememberedBoardController
import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.limitBoardName
import com.cruxcoach.android.data.setup
import com.cruxcoach.android.data.shownName
import com.cruxcoach.android.ui.settings.boardSetupLabel
import com.cruxcoach.android.ui.theme.OrangeAccent
import kotlinx.coroutines.flow.first

/** A name inside a sentence: a right-to-left name must not reorder the words around it. */
internal fun isolated(name: String): String = "\u2068$name\u2069"

@Composable
internal fun EditBoardNameButton(shownName: String, canForget: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("board_name_edit")) {
        Icon(
            Icons.Default.Edit,
            contentDescription = stringResource(
                if (canForget) R.string.board_name_edit_or_forget_cd else R.string.board_name_edit_cd,
                isolated(shownName),
            ),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** One field. Empty means the Bluetooth name, which stands in it as the placeholder. */
@Composable
internal fun BoardNameDialog(
    board: RememberedBoardController,
    onSave: (String) -> Unit,
    /** Null while the board is connected. */
    onForget: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var value by rememberSaveable(board.address, stateSaver = TextFieldValue.Saver) {
        val name = board.customName.orEmpty()
        mutableStateOf(TextFieldValue(name, TextRange(name.length)))
    }
    val focus = remember { FocusRequester() }
    val save = { onSave(value.text); onDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.board_name_title), fontWeight = FontWeight.Bold) },
        text = {
            // Not before the dialog's own window has the focus: earlier the keyboard may stay away.
            val window = LocalWindowInfo.current
            LaunchedEffect(window) {
                snapshotFlow { window.isWindowFocused }.first { it }
                focus.requestFocus()
            }
            // Scrolls: with the keyboard open and a large font little height is left.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { typed ->
                        val text = limitBoardName(typed.text)
                        value = if (text == typed.text) typed else TextFieldValue(text, TextRange(text.length))
                    },
                    placeholder = { Text(board.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = if (value.text.isEmpty()) null else {
                        {
                            IconButton(
                                onClick = { value = TextFieldValue("") },
                                modifier = Modifier.testTag("board_name_clear"),
                            ) {
                                Icon(Icons.Default.Clear, stringResource(R.string.board_name_clear_cd))
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("board_name_field"),
                )
                if (onForget != null) {
                    TextButton(
                        onClick = { onForget(); onDismiss() },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("board_name_forget"),
                    ) { Text(stringResource(R.string.board_name_forget)) }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = save,
                colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.testTag("board_name_save"),
            ) { Text(stringResource(R.string.action_save), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * What tells apart two boards with one Bluetooth name: that name once renamed, serial, layout and size.
 * A layout that starts with the Bluetooth name ("Tension Board 2 (Mirror)") says it already.
 */
internal fun RememberedBoardController.detailLine(): String? {
    val setupLabel = setup?.let(::boardSetupLabel)
    return listOfNotNull(
        displayName.takeIf { customName != null && setupLabel?.startsWith(it) != true },
        serial.takeIf(String::isNotBlank),
        setupLabel,
    ).joinToString(" · ").ifEmpty { null }
}

/** Not a Material badge: its round ends cut off the text once it wraps at a large font. */
@Composable
internal fun LastUsedBadge() {
    Surface(color = OrangeAccent, shape = RoundedCornerShape(8.dp)) {
        Text(
            stringResource(R.string.board_ble_last_used),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}

/** A remembered board: a tap connects without a search, the pencil renames or forgets it. */
@Composable
internal fun RememberedBoardRow(
    board: RememberedBoardController,
    isLastUsed: Boolean,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
) {
    Card(
        onClick = onConnect,
        modifier = Modifier.fillMaxWidth().testTag("ble_remembered_board_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                Icons.Default.BluetoothConnected,
                contentDescription = null,
                tint = OrangeAccent,
                modifier = Modifier.size(24.dp),
            )
            Column(
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BoardNameText(board.shownName)
                board.detailLine()?.let { BoardDetailText(it) }
                if (isLastUsed) LastUsedBadge()
            }
            EditBoardNameButton(board.shownName, canForget = true, onClick = onEdit)
        }
    }
}

@Composable
internal fun BoardNameText(name: String) {
    Text(
        name,
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun BoardDetailText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The connected board was last used with another layout or size than the app is
 * set to. One tap switches; nothing changes on its own, because a wrong guess
 * would light the wrong holds and swap the climb list unasked.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RememberedSetupCard(
    remembered: BoardSetup,
    active: BoardSetup,
    onSwitch: () -> Unit,
    onKeep: () -> Unit,
) {
    val here = boardSetupLabel(remembered) ?: return
    Card(
        modifier = Modifier.fillMaxWidth().testTag("board_setup_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SetupLine(stringResource(R.string.board_setup_here), here)
            boardSetupLabel(active)?.let { SetupLine(stringResource(R.string.board_setup_active), it) }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSwitch,
                    colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("board_setup_switch"),
                ) { Text(stringResource(R.string.board_setup_switch), fontWeight = FontWeight.Bold) }
                OutlinedButton(
                    onClick = onKeep,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("board_setup_keep"),
                ) { Text(stringResource(R.string.board_setup_keep)) }
            }
        }
    }
}

@Composable
private fun SetupLine(label: String, value: String) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
    }
}
