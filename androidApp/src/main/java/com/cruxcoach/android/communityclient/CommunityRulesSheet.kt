package com.cruxcoach.android.communityclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cruxcoach.android.R
import com.halilibo.richtext.ui.material3.RichText

/**
 * The rules as a sheet: three short points in German (English in the English app), the server's
 * own rules folded away under "Rules (English)" and rendered by the safe Markdown renderer, the
 * age confirmation where the policy asks for it, and "Accept". A problem of the claim shows as one
 * line above the button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RulesSheet(
    step: RulesStep,
    waitSeconds: Int,
    onAccept: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    startExpanded: Boolean = false,
) {
    // While the claim runs the sheet stays: hidden it would still take every touch, and its answer
    // (a problem line) would never be seen. A running claim is never cancelled from here.
    val working by rememberUpdatedState(step.working)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !working },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!step.working) onClose() },
        sheetState = sheetState,
        sheetGesturesEnabled = !step.working,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !step.working),
    ) {
        RulesContent(step, waitSeconds, onAccept, onRetry, startExpanded)
    }
}

@Composable
private fun RulesContent(step: RulesStep, waitSeconds: Int, onAccept: (Boolean) -> Unit, onRetry: () -> Unit, startExpanded: Boolean) {
    val policy = step.policy
    var expanded by rememberSaveable { mutableStateOf(startExpanded) }
    // New rules (another version) ask again.
    var ageConfirmed by rememberSaveable(policy?.version) { mutableStateOf(false) }
    val texts = listOfNotNull(
        policy?.termsMarkdown?.takeIf { it.isNotBlank() }?.let { R.string.community_client_rules_terms to it },
        policy?.privacyMarkdown?.takeIf { it.isNotBlank() }?.let { R.string.community_client_rules_privacy to it },
    )
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp)
            .testTag("community_rules_sheet"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.community_rules_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PointRow(Icons.Outlined.VolunteerActivism, stringResource(R.string.community_rules_point_kind))
            PointRow(Icons.Outlined.Block, stringResource(R.string.community_rules_point_spam))
            PointRow(Icons.Outlined.Gavel, stringResource(R.string.community_rules_point_mods))
        }
        if (texts.isNotEmpty()) {
            val stateText = stringResource(if (expanded) R.string.account_section_expanded else R.string.account_section_collapsed)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { expanded = !expanded }
                    .semantics { stateDescription = stateText }.testTag("community_rules_full"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.Translate, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Text(
                    stringResource(R.string.community_rules_full),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = MaterialTheme.colorScheme.primary)
            }
            if (expanded) texts.forEach { (title, markdown) -> MarkdownBlock(stringResource(title), markdown) }
        }
        if (policy?.ageAttestationRequired == true) {
            // One node for TalkBack: the statement with its checked state.
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(value = ageConfirmed, role = Role.Checkbox, onValueChange = { ageConfirmed = it })
                    .testTag("community_rules_age"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = ageConfirmed, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                Text(stringResource(R.string.community_client_rules_age), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
        }
        step.problem?.let { problem ->
            StatusLine(
                joinProblemText(problem),
                joinFix(problem, waitSeconds, onRetry),
                tag = "community_rules_problem",
                detail = joinProblemDetail(problem, waitSeconds),
            )
        }
        Button(
            onClick = { onAccept(ageConfirmed) },
            enabled = !step.working && waitSeconds == 0 && (policy?.ageAttestationRequired != true || ageConfirmed),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("community_rules_accept"),
        ) {
            if (step.working) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
            } else {
                Text(stringResource(R.string.community_rules_accept))
            }
        }
    }
}

/**
 * One of the server's texts, as it wrote it (Markdown, no remote images, links only on tap). Our
 * own [title] only when the text does not open with a heading of its own.
 */
@Composable
private fun MarkdownBlock(title: String, markdown: String) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!markdown.trimStart().startsWith("#")) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            RichText(style = linkStyle()) { CommunityMarkdown(markdown) }
        }
    }
}
