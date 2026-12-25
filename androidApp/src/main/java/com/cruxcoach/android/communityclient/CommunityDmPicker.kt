package com.cruxcoach.android.communityclient

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.searchIsCramped
import com.cruxcoach.android.ui.theme.CruxCoachDesign
import com.cruxcoach.android.ui.theme.OrangeAccent

/** What the people picker can ask for. Each does nothing by default (design previews, tests). */
data class PickerActions(
    val onQuery: (String) -> Unit = {},
    val onToggle: (String) -> Unit = {},
    /** "Open" (a new DM) or "Add": with the people picked. */
    val onDone: () -> Unit = {},
    val onClose: () -> Unit = {},
)

/**
 * Whom to write to: the picks as chips (× takes one out), a search over names, and everyone the
 * user can see, ticked when picked; at most [PeoplePicker.limit], then the rest greys out. "Open"
 * starts the DM (an existing one with the same people opens instead); for a group DM it adds.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PeoplePickerSheet(picker: PeoplePicker, actions: PickerActions) {
    // While "Open" or "Add" runs the sheet stays (as the rules sheet does): hidden it would still take
    // every touch, and its answer (a problem line) would never be seen.
    val busy by rememberUpdatedState(picker.busy)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !busy },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!picker.busy) actions.onClose() },
        sheetState = sheetState,
        sheetGesturesEnabled = !picker.busy,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !picker.busy),
        modifier = Modifier.testTag("community_dm_picker"),
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            PickerHeader(picker, actions.onDone)
            picker.error?.let { error ->
                MessageLine(
                    text = publishErrorText(error),
                    icon = Icons.Outlined.ErrorOutline,
                    iconDescription = null,
                    button = stringResource(R.string.community_list_retry),
                    buttonIcon = Icons.Outlined.Refresh,
                    onClick = actions.onDone,
                    tag = "community_dm_picker_error",
                )
            }
            // The field keeps what is typed itself: the list comes back from the background a
            // moment later, and a field fed from it would lose letters typed in between.
            var query by rememberSaveable(stateSaver = LongTexts.FieldSaver) { mutableStateOf(TextFieldValue(picker.query, TextRange(picker.query.length))) }
            // One chip a line at a large font: above the keyboard they left nobody in sight. The count above still says how
            // many are picked, and the rows are ticked.
            if (picker.picked.isNotEmpty() && !searchIsCramped(query.text)) PickedChips(picker.picked, actions.onToggle)
            OutlinedTextField(
                value = query,
                onValueChange = { value ->
                    val changed = value.text != query.text
                    query = value
                    if (changed) actions.onQuery(value.text)
                },
                singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                placeholder = { Text(stringResource(R.string.community_dm_search), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("community_dm_search"),
            )
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("community_dm_people")) {
                if (picker.people.isEmpty()) item(key = "nobody") { EmptyLine(stringResource(R.string.community_dm_nobody), Icons.Outlined.SearchOff) }
                items(picker.people, key = { it.pubkey }) { person ->
                    val picked = picker.picked.any { it.pubkey == person.pubkey }
                    PersonPick(person, picked = picked, enabled = picked || !picker.full, onToggle = actions.onToggle)
                }
            }
        }
    }
}

/** Title, "2/8", and the button that opens the DM (its symbol alone at large font sizes). */
@Composable
private fun PickerHeader(picker: PeoplePicker, onDone: () -> Unit) {
    val adding = picker.addTo != null
    val done = stringResource(if (adding) R.string.community_dm_add_done else R.string.community_dm_open)
    val ready = picker.picked.isNotEmpty() && !picker.busy
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(if (adding) R.string.community_dm_add else R.string.community_dm_new),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            "${picker.picked.size}/${picker.limit}",
            style = MaterialTheme.typography.labelLarge,
            color = if (picker.full) OrangeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("community_dm_picked_count"),
        )
        when {
            picker.busy -> CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            LocalDensity.current.fontScale > COMPACT_FONT_SCALE -> FilledIconButton(
                onClick = onDone,
                enabled = ready,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = OrangeAccent, contentColor = CruxCoachDesign.colors.onBrandAccent),
                modifier = Modifier.testTag("community_dm_open"),
            ) { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = done) }
            else -> Button(
                onClick = onDone,
                enabled = ready,
                colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent, contentColor = CruxCoachDesign.colors.onBrandAccent),
                modifier = Modifier.testTag("community_dm_open"),
            ) { Text(done, maxLines = 1) }
        }
    }
}

/** The people picked, as chips with their initials; a tap takes one out again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickedChips(picked: List<PickPerson>, onToggle: (String) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("community_dm_picked"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        picked.forEach { person ->
            InputChip(
                selected = true,
                onClick = { onToggle(person.pubkey) },
                label = { Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                avatar = { Avatar(person.pubkey, person.label, size = 24.dp) },
                trailingIcon = { Icon(Icons.Outlined.Close, stringResource(R.string.community_dm_unpick, person.name), Modifier.size(18.dp)) },
                modifier = Modifier.testTag("community_dm_chip_${person.pubkey.take(8)}"),
            )
        }
    }
}

/** One person: initials, the name (a short key stays visible where two share one), a tick when picked. */
@Composable
private fun PersonPick(person: PickPerson, picked: Boolean, enabled: Boolean, onToggle: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = picked, enabled = enabled, role = Role.Checkbox) { onToggle(person.pubkey) }
            .alpha(if (enabled) 1f else 0.38f)
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .testTag("community_dm_person_${person.pubkey.take(8)}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Avatar(person.pubkey, person.label)
        NameText(person.name, person.suffix, MaterialTheme.typography.bodyLarge, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
        if (picked) Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = OrangeAccent)
    }
}
