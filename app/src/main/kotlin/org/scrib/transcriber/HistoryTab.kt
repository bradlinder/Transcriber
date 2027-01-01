package org.scrib.transcriber

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun RecordTab(
    state: TranscriberUiState,
    actions: Actions,
    searchQuery: String = "",
    searchResults: List<TranscriptHistory.SearchMatch>? = null,
    searchBusy: Boolean = false,
    onSearchQueryChange: (String) -> Unit = {},
    onOpenTab: (TranscriberTab) -> Unit,
    onRecord: () -> Unit,
    onOpenEntry: (TranscriptHistory.Summary) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onDeleteEntries: (Set<String>) -> Unit = {},
    onRenameEntry: (String, String) -> Unit = { _, _ -> },
    onShareEntries: (Set<String>) -> Unit = {},
    onExportEntriesZip: (Set<String>, Uri) -> Unit = { _, _ -> }
) {
    if (state.firstRun) {
        SingleCardColumn { NudgeCard(state, actions, onOpenSettings = { onOpenTab(TranscriberTab.Settings) }) }
        return
    }
    val cs = MaterialTheme.colorScheme
    var isSelectionMode by rememberSaveable { mutableStateOf(false) }
    val selectedIds = rememberSaveable(
        saver = listSaver(
            save = { it.toList() },
            restore = { it.toMutableStateList() }
        )
    ) { mutableStateListOf<String>() }
    var showBulkDeleteConfirm by rememberSaveable { mutableStateOf(false) }

    val zipExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null && selectedIds.isNotEmpty()) {
            onExportEntriesZip(selectedIds.toSet(), uri)
        }
    }

    val isSearching = searchQuery.isNotBlank()
    val displayedItems = remember(state.history, searchQuery, searchResults) {
        if (searchQuery.isNotBlank() && searchResults != null) {
            searchResults
        } else {
            state.history.map { TranscriptHistory.SearchMatch(it, null) }
        }
    }

    BackHandler(enabled = isSelectionMode) {
        isSelectionMode = false
        selectedIds.clear()
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)
    ) {
        item { Spacer(Modifier.height(16.dp)) }
        item {
            if (!isSelectionMode) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.history_section_title),
                        fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp,
                        color = cs.primary
                    )
                }
            } else {
                Surface(
                    color = cs.surfaceContainerHigh,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                isSelectionMode = false
                                selectedIds.clear()
                            }) {
                                Icon(
                                    painterResource(R.drawable.ic_close),
                                    contentDescription = "Cancel",
                                    tint = cs.onSurface,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Text(
                                "${selectedIds.size} selected",
                                fontSize = 14.sp, fontWeight = FontWeight.Bold, color = cs.onSurface
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val visibleIds = displayedItems.map { it.summary.id }
                            val allVisibleSelected = visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }
                            TextButton(onClick = {
                                if (allVisibleSelected) {
                                    selectedIds.removeAll(visibleIds.toSet())
                                } else {
                                    selectedIds.clear()
                                    selectedIds.addAll(visibleIds)
                                }
                            }) {
                                Text(
                                    if (allVisibleSelected) "Deselect All" else "Select All",
                                    fontSize = 12.sp, fontWeight = FontWeight.Bold
                                )
                            }
                            IconButton(
                                onClick = { zipExportLauncher.launch("transcripts-export.zip") },
                                enabled = selectedIds.isNotEmpty()
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_action_save),
                                    contentDescription = "Export ZIP",
                                    tint = if (selectedIds.isNotEmpty()) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.38f),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = { onShareEntries(selectedIds.toSet()) },
                                enabled = selectedIds.isNotEmpty()
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_action_share),
                                    contentDescription = "Share",
                                    tint = if (selectedIds.isNotEmpty()) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.38f),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = { showBulkDeleteConfirm = true },
                                enabled = selectedIds.isNotEmpty()
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_action_delete),
                                    contentDescription = "Delete",
                                    tint = if (selectedIds.isNotEmpty()) cs.error else cs.onSurfaceVariant.copy(alpha = 0.38f),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        if (state.history.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Search transcripts\u2026") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_action_search),
                            contentDescription = "Search",
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        when {
                            searchBusy -> CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            searchQuery.isNotBlank() -> IconButton(onClick = { onSearchQueryChange("") }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close),
                                    contentDescription = "Clear search",
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                )
            }
        }
        if (state.history.isEmpty()) {
            item {
                Text(
                    "No saved transcripts yet. Transcribe an audio file or start a recording from the Home tab to view saved transcripts here.",
                    fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurfaceVariant,
                    lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
                )
            }
        } else if (isSearching && !searchBusy && displayedItems.isEmpty()) {
            item {
                Text(
                    "No transcripts match \"$searchQuery\".",
                    fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurfaceVariant,
                    lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
                )
            }
        } else {
            items(displayedItems, key = { it.summary.id }) { match ->
                val summary = match.summary
                val isSelected = selectedIds.contains(summary.id)
                HistoryRowCard(
                    summary = summary,
                    matchSnippet = match.snippet,
                    isSelectionMode = isSelectionMode,
                    isSelected = isSelected,
                    onToggleSelect = {
                        if (isSelected) selectedIds.remove(summary.id) else selectedIds.add(summary.id)
                    },
                    onEnterSelection = {
                        isSelectionMode = true
                        selectedIds.clear()
                        selectedIds.add(summary.id)
                    },
                    onOpen = { onOpenEntry(summary) },
                    onDelete = { onDeleteEntry(summary.id) },
                    onRename = { newName -> onRenameEntry(summary.id, newName) }
                )
            }
        }
    }

    if (showBulkDeleteConfirm && selectedIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showBulkDeleteConfirm = false },
            title = { Text("Delete ${selectedIds.size} Transcripts?") },
            text = { Text("Are you sure you want to delete the selected transcripts? This action cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteEntries(selectedIds.toSet())
                    selectedIds.clear()
                    isSelectionMode = false
                    showBulkDeleteConfirm = false
                }) {
                    Text("Delete", color = cs.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBulkDeleteConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRowCard(
    summary: TranscriptHistory.Summary,
    matchSnippet: String? = null,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onEnterSelection: () -> Unit = {},
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onRename: (String) -> Unit = {},
    showMetadata: Boolean = true
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember(summary.fileName) { mutableStateOf(summary.fileName) }

    Surface(
        color = if (isSelected) cs.primaryContainer.copy(alpha = 0.45f) else cs.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .combinedClickable(
                onClick = {
                    if (isSelectionMode) {
                        onToggleSelect()
                    } else {
                        onOpen()
                    }
                },
                onLongClick = {
                    if (!isSelectionMode) {
                        onEnterSelection()
                    } else {
                        onToggleSelect()
                    }
                }
            )
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isSelectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelect() },
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            summary.fileName,
                            fontSize = 14.sp, fontWeight = FontWeight.Bold, color = cs.onSurface,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            historyTimestamp(summary.savedAtMs),
                            fontSize = 12.sp, fontWeight = FontWeight.Medium, color = cs.onSurfaceVariant
                        )
                    }

                    if (!isSelectionMode) {
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Text("\u22EE", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = cs.onSurfaceVariant)
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Open") },
                                    onClick = { menuExpanded = false; onOpen() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    onClick = {
                                        menuExpanded = false
                                        renameText = summary.fileName
                                        showRenameDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Delete") },
                                    onClick = { menuExpanded = false; onDelete() }
                                )
                            }
                        }
                    }
                }

                if (showMetadata && summary.speakerCount > 0) {
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(
                            onClick = if (isSelectionMode) onToggleSelect else onOpen,
                            label = { Text("${summary.speakerCount} Speakers", fontSize = 11.sp) }
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    matchSnippet ?: summary.preview,
                    fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurfaceVariant,
                    lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Transcript") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("File Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clean = renameText.trim()
                        if (clean.isNotBlank()) {
                            onRename(clean)
                        }
                        showRenameDialog = false
                    }
                ) {
                    Text("Save", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

internal fun historyTimestamp(timestampMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timestampMs))
