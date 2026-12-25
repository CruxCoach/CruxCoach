package com.cruxcoach.android.communityclient

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.cruxcoach.communityclient.MAX_DISPLAY_NAME_LENGTH

/**
 * Right after joining: the nickname. The field starts empty, nothing comes from the public profile
 * or from this phone. "Not now" leaves it for the account screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommunityNameScreen(name: NameEdit, onSave: (String) -> Unit, onSkip: () -> Unit, onBack: () -> Unit, startText: String = "") {
    var text by rememberSaveable { mutableStateOf(startText) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.community_client_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp)
                .testTag("community_name_step"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape).align(Alignment.CenterHorizontally),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Badge, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(36.dp))
            }
            Text(
                stringResource(R.string.community_name_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            NameField(text, onChange = { text = it }, error = name.error)
            Button(
                onClick = { onSave(text) },
                enabled = text.isNotBlank() && !name.saving,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("community_name_save"),
            ) {
                if (name.saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.action_save))
            }
            TextButton(onClick = onSkip, enabled = !name.saving, modifier = Modifier.fillMaxWidth().testTag("community_name_skip")) {
                Text(stringResource(R.string.community_client_name_skip))
            }
        }
    }
}

/**
 * The nickname field: capped at the length Buzz allows; under it, who sees it, or why it was not saved.
 * It opens with [text] and the cursor behind it; from then on it keeps its own value and tells [onChange].
 */
@Composable
internal fun NameField(text: String, onChange: (String) -> Unit, error: PublishError?) {
    var value by rememberFieldValue(text)
    OutlinedTextField(
        value = value,
        onValueChange = {
            if (it.text.length <= MAX_DISPLAY_NAME_LENGTH) {
                val changed = it.text != value.text
                value = it
                if (changed) onChange(it.text)
            }
        },
        label = { Text(stringResource(R.string.community_name_label)) },
        singleLine = true,
        isError = error != null,
        supportingText = {
            Text(
                if (error != null) {
                    stringResource(R.string.community_client_name_failed, publishErrorText(error))
                } else {
                    stringResource(R.string.community_name_visible)
                },
            )
        },
        modifier = Modifier.fillMaxWidth().testTag("community_name_field"),
    )
}

/**
 * The value of a field that opens with [text], the cursor behind it. A field of a plain String has it
 * before the text, and the first tap only focuses the field: what is typed would land at the start.
 */
@Composable
internal fun rememberFieldValue(text: String): MutableState<TextFieldValue> =
    rememberSaveable(stateSaver = LongTexts.FieldSaver) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
