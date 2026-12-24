package com.cruxcoach.android.ui.board

import com.cruxcoach.android.ui.theme.CruxCoachDesign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.cruxcoach.android.ui.common.RestTimerBannerSlot
import com.cruxcoach.android.ui.common.SyncStatusBannerSlot
import com.cruxcoach.android.ui.common.BleStatusArea
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.cruxcoach.android.R
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.ui.common.InfoButton
import com.cruxcoach.android.ui.theme.*
import com.cruxcoach.data.repository.Climb_lists

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoardListsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToListDetail: (Long) -> Unit,
    onNavigateToSetters: () -> Unit = {},
    onNavigateToMyClimbs: () -> Unit = {},
    onNavigateToHistory: () -> Unit,
    onNavigateToGenerator: () -> Unit = {},
    viewModel: BoardListsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var fabMenuExpanded by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(false)
    }

    // Refresh list counts when returning from detail screen
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (state.showCreateDialog) {
        CreateListDialog(
            name = state.newListName,
            // The same rule createList() applies. It used to refuse a taken name
            // without a word: the button stayed active and simply did nothing.
            nameTaken = state.lists.any { it.name.equals(state.newListName.trim(), ignoreCase = true) },
            onNameChanged = { viewModel.updateNewListName(it) },
            onCreate = viewModel::createList,
            onDismiss = { viewModel.dismissCreateDialog() }
        )
    }

    state.deleteConfirmListId?.let { deleteId ->
        // Name the list: a generic "Delete list?" does not say which one is about to go.
        val deleteName = state.lists.firstOrNull { it.id == deleteId }?.name.orEmpty()
        AlertDialog(
            onDismissRequest = { viewModel.dismissDeleteConfirm() },
            title = { Text(stringResource(R.string.board_lists_delete_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.board_lists_delete_message, deleteName)) },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmDeleteList() },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(stringResource(R.string.action_delete), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissDeleteConfirm() }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.board_lists_title)) },
                    actions = {
                        InfoButton(stringResource(R.string.board_lists_title), stringResource(R.string.ux_lists_help))
                    },
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                )
                RestTimerBannerSlot()
                SyncStatusBannerSlot()
                BleStatusArea()
            }
        },
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End) {
                DropdownMenu(
                    expanded = fabMenuExpanded,
                    onDismissRequest = { fabMenuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.playlist_create_generated)) },
                        leadingIcon = {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = OrangeAccent)
                        },
                        onClick = {
                            fabMenuExpanded = false
                            onNavigateToGenerator()
                        },
                        modifier = Modifier.testTag("lists_fab_generator"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.board_lists_new_list)) },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                        },
                        onClick = {
                            fabMenuExpanded = false
                            viewModel.showCreateDialog()
                        },
                        modifier = Modifier.testTag("lists_fab_list"),
                    )
                }
                FloatingActionButton(
                    onClick = { fabMenuExpanded = true },
                    containerColor = OrangeAccent,
                    modifier = Modifier.testTag("board_lists_fab")
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.cd_create_list), tint = CruxCoachDesign.colors.onBrandAccent)
                }
            }
        }
    ) { padding ->
        // Single LazyColumn so the community banner sits above the lists
        // (or above the empty-state). Banner is visually distinct from
        // the user-owned lists below — different color, leading icon,
        // trailing chevron — to communicate "this is a different kind
        // of thing: not your lists, but the broader CruxCoach community."
        LazyColumn(
            modifier = Modifier.padding(padding),
            // Scaffold overlays its FAB on the content instead of including it
            // in [padding]. Reserve a full FAB + margin at the end so the last
            // card can always scroll above it; this also fixes the short-list
            // case where the FAB covered the card's delete action but there was
            // previously no remaining content to scroll.
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = 88.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "community-banner") {
                CommunitySettersBanner(onClick = onNavigateToSetters)
                Spacer(modifier = Modifier.height(8.dp))
                // "Meine Climbs" — the user's own authored Kilter climbs +
                // their CruxCoach-community publish state. Sits with the
                // community banner: same "not your lists" family.
                MyClimbsBanner(onClick = onNavigateToMyClimbs)
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }

            // All collections are lists. An optional training plan is shown
            // on the same card instead of creating a second object type.
            item(key = "lists-header") {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    stringResource(R.string.board_lists_section_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item(key = "history") {
                HistoryCard(onClick = onNavigateToHistory)
            }

            if (state.lists.isEmpty()) {
                item(key = "empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.board_lists_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.board_lists_empty_message),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                items(state.lists, key = { it.id }) { list ->
                    ListCard(
                        list = list,
                        onClick = { onNavigateToListDetail(list.id) },
                        onDelete = if (!list.isBuiltin) {
                            { viewModel.requestDeleteList(list.id) }
                        } else null,
                    )
                }
            }
        }
    }
}

/**
 * "Discover community setters" banner above the user's own lists. Visual
 * distinction from [ListCard]: filled primary container (vs surfaceVariant
 * tint), a Groups icon (vs PlaylistAdd/Star), and a forward-chevron — all
 * cues that this leads somewhere bigger than a single list.
 */
@Composable
private fun CommunitySettersBanner(onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("community_setters_banner"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Groups,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.board_lists_community_banner_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    stringResource(R.string.board_lists_community_banner_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
            )
        }
    }
}

/**
 * Entry to the "Meine Climbs" screen (own AUTHORED Kilter climbs + their
 * CruxCoach-community publish state). Visually a quieter sibling of
 * [CommunitySettersBanner] — secondaryContainer instead of primary.
 */
@Composable
private fun MyClimbsBanner(onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("my_climbs_banner"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Star,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.my_climbs_banner_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    stringResource(R.string.my_climbs_banner_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f),
            )
        }
    }
}

@Composable
private fun ListCard(
    list: Climb_lists,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("board_list_card_${list.id}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                when {
                    list.isIgnored -> Icons.Default.VisibilityOff
                    list.isBuiltin -> Icons.Default.Star
                    list.generatorParams != null -> Icons.Default.AutoAwesome
                    else -> Icons.AutoMirrored.Filled.PlaylistAdd
                },
                contentDescription = null,
                tint = when {
                    list.isIgnored -> MaterialTheme.colorScheme.onSurfaceVariant
                    list.isBuiltin -> WarningYellow
                    else -> OrangeAccent
                },
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    list.displayName(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    if (list.hasPlaybackPlan) {
                        pluralStringResource(R.plurals.board_list_climb_count_with_plan, list.climbCount.toInt(), list.climbCount)
                    } else {
                        pluralStringResource(R.plurals.board_list_climb_count, list.climbCount.toInt(), list.climbCount)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = ErrorRed,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

/**
 * "Verlauf" (recently-sent climbs) entry at the top of the lists. Same card
 * style as [ListCard] — surfaceVariant tint, leading icon, title + subtitle —
 * but with a History icon and no delete action, since it isn't a user list.
 */
@Composable
private fun HistoryCard(onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("board_history_card"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.History,
                contentDescription = null,
                tint = OrangeAccent,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.history_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    // The Verlauf is populated on send-to-board (BoardSendController),
                    // not only on a logged send — "geschaffte" (accomplished) was
                    // misleading.
                    stringResource(R.string.history_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CreateListDialog(
    name: String,
    nameTaken: Boolean,
    onNameChanged: (String) -> Unit,
    onCreate: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.board_lists_new_list), fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = onNameChanged,
                placeholder = { Text(stringResource(R.string.board_lists_list_name)) },
                singleLine = true,
                isError = nameTaken,
                supportingText = if (nameTaken) {
                    { Text(stringResource(R.string.board_lists_name_taken)) }
                } else null,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("board_lists_name_field")
            )
        },
        confirmButton = {
            Button(
                onClick = onCreate,
                enabled = name.isNotBlank() && !nameTaken,
                colors = ButtonDefaults.buttonColors(containerColor = OrangeAccent),
                shape = RoundedCornerShape(12.dp)
            ) { Text(stringResource(R.string.board_lists_create), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}
