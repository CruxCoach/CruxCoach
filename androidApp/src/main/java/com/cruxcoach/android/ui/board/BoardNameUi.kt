package com.cruxcoach.android.ui.board

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ble.ConnectionState
import com.cruxcoach.android.ble.DiscoveredBoard
import com.cruxcoach.android.data.RememberedBoardController
import com.cruxcoach.android.data.BoardSetup
import com.cruxcoach.android.data.SessionRole
import com.cruxcoach.android.data.limitBoardName
import com.cruxcoach.android.data.selectableSetups
import com.cruxcoach.android.data.setup
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.settings.boardSetupLabel
import com.cruxcoach.android.ui.theme.ErrorRed
import com.cruxcoach.android.ui.theme.OrangeAccent
import com.cruxcoach.android.ui.theme.SuccessGreen
import com.cruxcoach.android.ui.theme.WarningYellow
import com.cruxcoach.domain.board.BoardBrand
import kotlinx.coroutines.delay

/** A name inside a sentence: a right-to-left name must not reorder the words around it. */
internal fun isolated(name: String): String = "\u2068$name\u2069"

@Composable
internal fun EditBoardNameButton(shownName: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("board_name_edit")) {
        Icon(
            Icons.Default.Edit,
            contentDescription = stringResource(R.string.board_name_edit_cd, isolated(shownName)),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * The name and, where the brand has several, the kind of board. An empty name means what the app calls the
 * board by itself, which stands in the field as the placeholder. The kind is no duty: a board the app cannot
 * place stays without one until the climber says what it is.
 */
@Composable
internal fun BoardNameDialog(
    board: RememberedBoardController,
    /** The kind only if one was picked here. */
    onSave: (String, BoardSetup?) -> Unit,
    /** Null while the board is connected. */
    onForget: (() -> Unit)?,
    onDismiss: () -> Unit,
    setup: BoardSetup? = board.setup,
) {
    val kinds = remember(board.boardBrand) { selectableSetups(board.boardBrand) }
    var picked by rememberSaveable(board.address) { mutableStateOf<Int?>(null) }
    val pickedSetup = picked?.let(kinds::getOrNull)
    val shownSetup = pickedSetup ?: setup
    val nameless = boardRowText(board.copy(customName = null), shownSetup).title
    var value by rememberSaveable(board.address, stateSaver = TextFieldValue.Saver) {
        val name = board.customName.orEmpty()
        mutableStateOf(TextFieldValue(name, TextRange(name.length)))
    }
    val save = { onSave(value.text, pickedSetup); onDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.board_name_title), fontWeight = FontWeight.Bold) },
        text = {
            // Scrolls: with the keyboard open and a large font little height is left.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = value,
                    label = { Text(stringResource(R.string.board_name_label)) },
                    onValueChange = { typed ->
                        val text = limitBoardName(typed.text)
                        value = if (text == typed.text) typed else TextFieldValue(text, TextRange(text.length))
                    },
                    placeholder = { Text(nameless, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    modifier = Modifier.fillMaxWidth().testTag("board_name_field"),
                )
                if (kinds.isNotEmpty()) BoardKindField(kinds, shownSetup, onPick = { picked = it })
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BoardKindField(kinds: List<BoardSetup>, shown: BoardSetup?, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = shown?.let(::boardSetupLabel) ?: stringResource(R.string.board_kind_unknown),
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.board_kind_label)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.menuAnchor().fillMaxWidth().testTag("board_kind_field"),
        )
        ExposedDropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.heightIn(max = 280.dp).testTag("board_kind_menu"),
        ) {
            kinds.forEachIndexed { index, kind ->
                DropdownMenuItem(
                    text = { Text(boardSetupLabel(kind).orEmpty()) },
                    onClick = {
                        onPick(index)
                        open = false
                    },
                )
            }
        }
    }
}

/** What a list calls a board, and the line below it. */
internal data class BoardRowText(val title: String, val detail: String?)

/**
 * The climber's own name, else layout and size, else the Bluetooth name. Every
 * Kilter board advertises "Kilter Board" and a serial, and neither says to a
 * climber which wall that is; layout and size do. The serial only shows where
 * two boards would read the same ([toldApart]).
 */
internal fun boardRowText(bluetoothName: String, brand: BoardBrand, customName: String?, setup: BoardSetup?): BoardRowText {
    val kind = setup?.let(::boardSetupLabel)
    // These two advertise a code with the serial in it.
    val name = if (brand == BoardBrand.QUANTUM || brand == BoardBrand.SHINYWALL) brand.displayName else bluetoothName
    val title = customName ?: kind ?: name
    val detail = listOfNotNull(
        // "Kilter Board" beside "Kilter Homewall" says nothing new, "Gym wall" does.
        name.takeIf { it != title && kind?.startsWith(it.removeSuffix(" Board"), ignoreCase = true) != true },
        kind?.takeIf { it != title },
    )
    return BoardRowText(title, detail.joinToString(" · ").ifEmpty { null })
}

internal fun boardRowText(board: DiscoveredBoard, known: RememberedBoardController?, setup: BoardSetup?): BoardRowText =
    boardRowText(board.displayName, board.boardBrand, known?.customName, setup)

internal fun boardRowText(board: RememberedBoardController, setup: BoardSetup? = board.setup): BoardRowText =
    boardRowText(board.displayName, board.boardBrand, board.customName, setup)

/** The rows of a list that read like another one. */
internal fun List<BoardRowText>.twins(): Set<BoardRowText> = groupingBy { it }.eachCount().filterValues { it > 1 }.keys

internal fun BoardRowText.toldApart(twins: Set<BoardRowText>, serial: String): BoardRowText =
    if (this !in twins || serial.isBlank()) this else copy(detail = listOfNotNull(detail, serial).joinToString(" · "))

/** The gym list does not know every Kilter board, and "Kilter Board" alone would leave the climber guessing why. */
@Composable
internal fun BoardRowText.detailLine(brand: BoardBrand, setup: BoardSetup?): String? = listOfNotNull(
    stringResource(R.string.board_kind_unknown).takeIf { brand == BoardBrand.KILTER && setup == null },
    detail,
).joinToString(" · ").ifEmpty { null }

/** Whether the app is set to a board of the list. */
enum class SetupMatch { SAME, OTHER, UNKNOWN }

@Composable
internal fun SetupMatchMark(match: SetupMatch) {
    if (match == SetupMatch.UNKNOWN) return
    val same = match == SetupMatch.SAME
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.testTag(if (same) "board_setup_same" else "board_setup_other"),
    ) {
        Icon(
            if (same) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (same) SuccessGreen else WarningYellow,
            modifier = Modifier.size(16.dp),
        )
        Text(
            stringResource(if (same) R.string.board_setup_matches else R.string.board_setup_differs),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** What is connected, when the app is set to something else; null while that fits or is not known. */
internal fun BleConnectionState.wrongBoardLabel(): String? =
    setupMismatch?.let { boardSetupLabel(it.setup) } ?: connectedBoardShownName.takeIf {
        rememberedBoardControllersLoaded && sessionRole != SessionRole.PARTICIPANT &&
            (connectionState == ConnectionState.CONNECTED || connectionState == ConnectionState.SENDING) &&
            connectedBoardBrand != null && connectedBoardBrand != activeBoardBrand
    }

/**
 * On every screen that lights climbs, for as long as the wrong board is
 * connected: a link can come up without the sheet. A board that was just set
 * right is stored a moment after the app's setting changed, and the list must
 * not jump for that moment. Nor when it is shown again after a climb: the bar
 * that was there is there at once.
 */
@Composable
internal fun WrongBoardNotice(connected: String?, onClick: () -> Unit) {
    var settled by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(connected) {
        if (connected == settled) return@LaunchedEffect
        settled = null
        if (connected != null) {
            delay(WRONG_BOARD_SETTLE_MS)
            settled = connected
        }
    }
    if (connected != null && settled == connected) WrongBoardBar(connected, onClick)
}

internal const val WRONG_BOARD_SETTLE_MS = 1_000L

@Composable
internal fun WrongBoardBar(connected: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth().testTag("wrong_board_bar"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Default.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.board_setup_warning),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(R.string.board_setup_connected, isolated(connected)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

/** 3 near, 1 far. */
internal fun signalBars(rssi: Int): Int = when {
    rssi >= -60 -> 3
    rssi >= -75 -> 2
    else -> 1
}

/** How near a board is, without the reading behind it. */
@Composable
internal fun SignalBars(rssi: Int) {
    val bars = signalBars(rssi)
    val color = when (bars) {
        3 -> SuccessGreen
        2 -> WarningYellow
        else -> ErrorRed
    }
    val description = stringResource(
        when (bars) {
            3 -> R.string.board_signal_strong
            2 -> R.string.board_signal_medium
            else -> R.string.board_signal_weak
        },
    )
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.testTag("board_signal").semantics { contentDescription = description },
    ) {
        for (bar in 1..3) {
            Box(
                Modifier.size(width = 4.dp, height = (2 + bar * 4).dp)
                    .background(if (bar <= bars) color else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(1.dp)),
            )
        }
    }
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
    setup: BoardSetup? = board.setup,
    text: BoardRowText = boardRowText(board, setup),
    match: SetupMatch = SetupMatch.UNKNOWN,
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
                BoardNameText(text.title)
                text.detailLine(board.boardBrand, setup)?.let { BoardDetailText(it) }
                SetupMatchMark(match)
                if (isLastUsed) LastUsedBadge()
            }
            EditBoardNameButton(text.title, onClick = onEdit)
        }
    }
}

@Composable
internal fun BoardNameText(name: String) {
    Text(
        name,
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Bold,
        // Layout and size stand here too, and must not end in "…" on a small phone.
        maxLines = 4,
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
 * The warning that the app is set to another board than the connected one, and
 * where that is known from ([source]). One tap switches; nothing changes on its
 * own, because a wrong guess would light the wrong holds and swap the climb list
 * unasked.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RememberedSetupCard(
    here: BoardSetup,
    source: SetupSource,
    active: BoardSetup,
    /** Null where the climb list must not change now: something is being edited or played. */
    onSwitch: (() -> Unit)?,
    /** Null where the board itself is sure what it is. */
    onKeep: (() -> Unit)?,
    /** The only button without [onSwitch]. "Keep" beside nothing else would be tapped to get on,
     * and store the wrong setting for this board. */
    onClose: () -> Unit,
) {
    val hereLabel = boardSetupLabel(here) ?: return
    Card(
        modifier = Modifier.fillMaxWidth().testTag("board_setup_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = WarningYellow, modifier = Modifier.size(20.dp))
                Text(
                    stringResource(R.string.board_setup_warning),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            SetupLine(
                stringResource(
                    when (source) {
                        SetupSource.CHOSEN -> R.string.board_setup_chosen
                        SetupSource.LISTED -> R.string.board_setup_listed
                        SetupSource.REPORTED -> R.string.board_setup_reported
                    },
                ),
                hereLabel,
            )
            boardSetupLabel(active)?.let { SetupLine(stringResource(R.string.board_setup_active), it) }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onSwitch != null) {
                    Button(
                        onClick = onSwitch,
                        colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("board_setup_switch"),
                    ) { Text(stringResource(R.string.board_setup_switch), fontWeight = FontWeight.Bold) }
                    if (onKeep != null) {
                        OutlinedButton(
                            onClick = onKeep,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("board_setup_keep"),
                        ) { Text(stringResource(R.string.board_setup_keep)) }
                    }
                } else {
                    OutlinedButton(
                        onClick = onClose,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("board_setup_understood"),
                    ) { Text(stringResource(R.string.action_understood)) }
                }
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
