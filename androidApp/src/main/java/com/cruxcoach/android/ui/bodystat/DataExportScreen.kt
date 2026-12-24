package com.cruxcoach.android.ui.bodystat

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.ErrorCard
import com.cruxcoach.android.ui.common.RestTimerBannerSlot
import com.cruxcoach.android.ui.common.SyncStatusBannerSlot
import com.cruxcoach.android.ui.theme.*
import com.cruxcoach.android.ui.training.LabelBesideOrAbove
import com.cruxcoach.data.CruxCoachBackup.Category
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DataExportScreen(
    onNavigateBack: () -> Unit,
    onNavigateToBugReport: (title: String, description: String) -> Unit = { _, _ -> },
    viewModel: DataExchangeViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val exportBugReportTitle = stringResource(R.string.error_bug_report_export_title)
    val snackbarHostState = remember { SnackbarHostState() }

    val jsonExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        uri?.let { viewModel.exportBackup(it) }
    }
    val csvExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        uri?.let { viewModel.exportBackup(it) }
    }
    val excelExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        )
    ) { uri: Uri? ->
        uri?.let { viewModel.exportBackup(it) }
    }

    LaunchedEffect(state.pendingShare) {
        state.pendingShare?.let { share ->
            try {
                context.startActivity(
                    Intent.createChooser(
                        dataExportShareIntent(share),
                        context.getString(R.string.export_share_chooser),
                    ),
                )
            } finally {
                viewModel.shareHandled()
            }
        }
    }

    // Success messages still use Snackbar
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it, duration = SnackbarDuration.Long)
            delay(1000)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.bodystat_export)) },
                    navigationIcon = {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.testTag("data_export_back")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                )
                RestTimerBannerSlot()
                SyncStatusBannerSlot()
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Error card (persistent, with bug report action)
            state.error?.let { error ->
                ErrorCard(
                    error = error,
                    onDismiss = { viewModel.clearMessage() },
                    onReportBug = {
                        onNavigateToBugReport(
                            exportBugReportTitle,
                            error
                        )
                        viewModel.clearMessage()
                    }
                )
            }

            Text(
                stringResource(R.string.export_format_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = state.exportFormat == DataExchangeFormat.JSON,
                    onClick = { viewModel.setExportFormat(DataExchangeFormat.JSON) },
                    label = { Text(stringResource(R.string.export_format_json)) },
                )
                FilterChip(
                    selected = state.exportFormat == DataExchangeFormat.CSV_ZIP,
                    onClick = { viewModel.setExportFormat(DataExchangeFormat.CSV_ZIP) },
                    label = { Text(stringResource(R.string.export_format_csv)) },
                )
                FilterChip(
                    selected = state.exportFormat == DataExchangeFormat.EXCEL,
                    onClick = { viewModel.setExportFormat(DataExchangeFormat.EXCEL) },
                    label = { Text(stringResource(R.string.export_format_excel)) },
                )
            }

            if (state.exportFormat == DataExchangeFormat.EXCEL) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("excel_not_backup_notice"),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.export_excel_not_backup),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // "All" leaves the opt-in health data out; the button says so (device test 2026-10-25).
                ExportSelectionButtons(
                    healthListed = categoriesFor(state.exportFormat).any { it in OPT_IN_CATEGORIES },
                    onSelectAll = { viewModel.selectAllExportCategories() },
                    onSelectNone = { viewModel.deselectAllExportCategories() },
                )

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(4.dp)) {
                        categoriesFor(state.exportFormat).forEach { category ->
                            CategoryCheckboxRow(
                                label = category.localizedLabel(),
                                checked = category in state.exportCategories,
                                onCheckedChange = { viewModel.toggleExportCategory(category) }
                            )
                            if (category in OPT_IN_CATEGORIES) {
                                Text(stringResource(R.string.cb_backup_category_hint), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 52.dp, bottom = 4.dp))
                            }
                        }
                    }
                }
            }

            if (state.exportFormat != DataExchangeFormat.JSON) {
                Text(
                    stringResource(R.string.export_json_only_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("export_json_only_hint"),
                )
            }

            val exportEnabled = !state.isExporting && state.writtenCategories.isNotEmpty()

            Button(
                onClick = {
                    when (state.exportFormat) {
                        DataExchangeFormat.JSON -> jsonExportLauncher.launch(viewModel.exportFilename())
                        DataExchangeFormat.CSV_ZIP -> csvExportLauncher.launch(viewModel.exportFilename())
                        DataExchangeFormat.EXCEL -> excelExportLauncher.launch(viewModel.exportFilename())
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("full_export_button"),
                enabled = exportEnabled,
                colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                shape = RoundedCornerShape(16.dp)
            ) {
                if (state.isExporting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(Icons.Default.Save, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.export_save_file), fontWeight = FontWeight.Bold)
                }
            }

            OutlinedButton(
                onClick = { viewModel.shareExport() },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("share_export_button"),
                enabled = exportEnabled,
                shape = RoundedCornerShape(16.dp),
            ) {
                Icon(Icons.Default.Share, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.export_share_app), fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

/**
 * Use a broad resolver type so Android offers all installed file-sharing apps.
 * The exact file type remains attached as metadata for targets that inspect it.
 */
internal fun dataExportShareIntent(share: ExportShare): Intent =
    Intent(Intent.ACTION_SEND).apply {
        type = "*/*"
        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(share.mimeType))
        putExtra(Intent.EXTRA_STREAM, share.uri)
        clipData = ClipData.newRawUri("CruxCoach export", share.uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

/**
 * "All" (or "All except health data") and "None" above the category list: side by side when they fit, else "None"
 * on the next line. In a Row, "Keine" broke into single letters beside "Alle außer Gesundheitsdaten" at 320 dp and
 * the largest font (RC1 walk).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExportSelectionButtons(healthListed: Boolean, onSelectAll: () -> Unit, onSelectNone: () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TextButton(onClick = onSelectAll, modifier = Modifier.testTag("export_select_all")) {
            Text(stringResource(if (healthListed) R.string.export_select_all_but_health else R.string.bodystat_all),
                style = MaterialTheme.typography.labelSmall)
        }
        TextButton(onClick = onSelectNone, modifier = Modifier.testTag("export_select_none")) {
            Text(stringResource(R.string.bodystat_none), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun CategoryCheckboxRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    count: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = CheckboxDefaults.colors(checkedColor = OrangeAccent)
        )
        // The count below the label when both do not fit: beside "3550 / 1651" a word of the label broke.
        LabelBesideOrAbove(
            modifier = Modifier.weight(1f),
            label = { Text(text = label, style = MaterialTheme.typography.bodyMedium) },
        ) {
            if (count != null) {
                Text(
                    text = count,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
