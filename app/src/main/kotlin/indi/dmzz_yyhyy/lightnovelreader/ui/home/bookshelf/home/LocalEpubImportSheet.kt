package indi.dmzz_yyhyy.lightnovelreader.ui.home.bookshelf.home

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import indi.dmzz_yyhyy.lightnovelreader.R
import indi.dmzz_yyhyy.lightnovelreader.data.epub.MergeableEpubGroup
import indi.dmzz_yyhyy.lightnovelreader.data.epub.ScannedEpubFile
import indi.dmzz_yyhyy.lightnovelreader.data.epub.ScannedMergeGroup
import indi.dmzz_yyhyy.lightnovelreader.ui.components.CompactCheckOption
import indi.dmzz_yyhyy.lightnovelreader.utils.formatSize

data class LocalEpubImportUiState(
    val visible: Boolean = false,
    val folderName: String = "",
    val isScanning: Boolean = false,
    val isImporting: Boolean = false,
    val importCurrent: Int = 0,
    val importTotal: Int = 0,
    val importCurrentName: String = "",
    val scannedFiles: List<ScannedEpubFile> = emptyList(),
    val selectedDocIds: Set<String> = emptySet()
)

data class LocalEpubImportActions(
    val onOpen: () -> Unit,
    val onDismiss: () -> Unit,
    val onPickFolder: () -> Unit,
    val onPickSingleFile: () -> Unit,
    val onRescan: () -> Unit,
    val onToggleSelect: (String) -> Unit,
    val onToggleSelectAll: () -> Unit,
    val onImportSelected: () -> Unit,
    val onCheckMergeSeries: () -> Unit = {}
)

data class LocalEpubMergeUiState(
    val groups: List<MergeableEpubGroup> = emptyList(),
    val scannedGroups: List<ScannedMergeGroup> = emptyList(),
    val isMerging: Boolean = false,
    val mergeCurrent: Int = 0,
    val mergeTotal: Int = 0,
    val mergeCurrentTitle: String = ""
) {
    val hasPending: Boolean get() = groups.isNotEmpty() || scannedGroups.isNotEmpty()
    val isPreImport: Boolean get() = scannedGroups.isNotEmpty()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalEpubImportSheet(
    state: LocalEpubImportUiState,
    actions: LocalEpubImportActions
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Expanded)
    val selectedCount = state.selectedDocIds.size
    val allSelected = state.scannedFiles.isNotEmpty() && selectedCount == state.scannedFiles.size

    ModalBottomSheet(
        onDismissRequest = { if (!state.isImporting) actions.onDismiss() },
        sheetState = sheetState,
        tonalElevation = 16.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    modifier = Modifier.weight(1f),
                    text = stringResource(R.string.local_epub_import_title),
                    style = typography.displayMedium
                )
                TextButton(
                    enabled = !state.isImporting,
                    onClick = actions.onCheckMergeSeries
                ) {
                    Text(stringResource(R.string.local_epub_merge_action_short))
                }
                TextButton(
                    enabled = !state.isImporting,
                    onClick = actions.onPickSingleFile
                ) {
                    Text(stringResource(R.string.local_epub_pick_single_file))
                }
            }

            Spacer(Modifier.height(8.dp))

            // Folder bar
            if (state.folderName.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.drive_file_move_24px),
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.folderName,
                            style = typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.local_epub_found_count, state.scannedFiles.size),
                            style = typography.labelMedium,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        enabled = !state.isScanning && !state.isImporting,
                        onClick = actions.onRescan
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.refresh_24px),
                            contentDescription = stringResource(R.string.local_epub_rescan)
                        )
                    }
                    TextButton(
                        enabled = !state.isImporting,
                        onClick = actions.onPickFolder
                    ) {
                        Text(stringResource(R.string.local_epub_change_folder))
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colorScheme.surfaceContainerLow)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.drive_file_move_24px),
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = stringResource(R.string.local_epub_choose_folder_hint),
                        style = typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                    Button(
                        enabled = !state.isImporting,
                        onClick = actions.onPickFolder
                    ) {
                        Text(stringResource(R.string.local_epub_choose_folder))
                    }
                }
            }

            // Progress indicator while importing
            if (state.isImporting) {
                Spacer(Modifier.height(12.dp))
                val progress = if (state.importTotal > 0) {
                    state.importCurrent.toFloat() / state.importTotal.toFloat()
                } else 0f
                Text(
                    text = stringResource(
                        R.string.local_epub_importing_progress,
                        state.importCurrent,
                        state.importTotal,
                        state.importCurrentName
                    ),
                    style = typography.bodyMedium,
                    color = colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Scanned EPUB list
            if (state.isScanning) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else if (state.folderName.isNotEmpty() && state.scannedFiles.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.local_epub_folder_empty),
                        style = typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            } else if (state.scannedFiles.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.local_epub_selected_count, selectedCount),
                        style = typography.labelLarge,
                        color = colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        enabled = !state.isImporting,
                        onClick = actions.onToggleSelectAll
                    ) {
                        Text(
                            text = if (allSelected) {
                                stringResource(R.string.local_epub_deselect_all)
                            } else {
                                stringResource(R.string.select_all)
                            }
                        )
                    }
                }
                HorizontalDivider()
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                ) {
                    items(state.scannedFiles, key = { it.documentId }) { file ->
                        val checked = file.documentId in state.selectedDocIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !state.isImporting) {
                                    actions.onToggleSelect(file.documentId)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                enabled = !state.isImporting,
                                onCheckedChange = { actions.onToggleSelect(file.documentId) }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = file.titleHint,
                                    style = typography.bodyLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (file.sizeBytes > 0L) {
                                        Text(
                                            text = formatSize(file.sizeBytes),
                                            style = typography.labelMedium,
                                            color = colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (file.isImported) {
                                        Text(
                                            text = stringResource(R.string.local_epub_already_imported),
                                            style = typography.labelMedium,
                                            color = colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FilledTonalButton(
                        modifier = Modifier.weight(1f),
                        enabled = !state.isImporting,
                        onClick = actions.onDismiss
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                    Button(
                        modifier = Modifier.weight(2f),
                        enabled = !state.isImporting && selectedCount > 0,
                        onClick = actions.onImportSelected
                    ) {
                        Text(
                            text = stringResource(R.string.local_epub_import_now, selectedCount),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LocalEpubMergeDialog(
    state: LocalEpubMergeUiState,
    onConfirm: (dontAskAgain: Boolean) -> Unit,
    onDismiss: (dontAskAgain: Boolean) -> Unit
) {
    if (!state.hasPending) return
    var dontAskAgain by remember(state.groups, state.scannedGroups) { mutableStateOf(false) }

    val displayItems: List<Pair<String, Int>> = remember(state.groups, state.scannedGroups) {
        if (state.isPreImport) {
            state.scannedGroups.map { it.displayTitle to it.items.size }
        } else {
            state.groups.map { it.displayTitle to it.candidates.size }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!state.isMerging) onDismiss(dontAskAgain) },
        title = { Text(stringResource(R.string.local_epub_merge_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(
                        if (state.isPreImport) R.string.local_epub_merge_preimport_desc
                        else R.string.local_epub_merge_dialog_desc
                    ),
                    style = typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colorScheme.surfaceContainerHigh)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    displayItems.forEach { (title, count) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colorScheme.secondaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.outline_book_24px),
                                    contentDescription = null,
                                    tint = colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Text(
                                text = title,
                                style = typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                color = colorScheme.primaryContainer,
                                contentColor = colorScheme.onPrimaryContainer,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.local_epub_merge_vol_badge, count),
                                    style = typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
                if (state.isMerging) {
                    val progress = if (state.mergeTotal > 0) {
                        state.mergeCurrent.toFloat() / state.mergeTotal.toFloat()
                    } else 0f
                    Text(
                        text = stringResource(
                            R.string.local_epub_merging_progress,
                            state.mergeCurrent,
                            state.mergeTotal,
                            state.mergeCurrentTitle
                        ),
                        style = typography.labelMedium,
                        color = colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    CompactCheckOption(
                        checked = dontAskAgain,
                        label = stringResource(R.string.dont_ask_again),
                        onCheckedChange = { dontAskAgain = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !state.isMerging,
                onClick = { onConfirm(dontAskAgain) }
            ) {
                Text(
                    stringResource(
                        if (state.isPreImport) R.string.local_epub_merge_import_confirm
                        else R.string.local_epub_merge_confirm
                    )
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !state.isMerging,
                onClick = { onDismiss(dontAskAgain) }
            ) {
                Text(stringResource(R.string.local_epub_merge_skip))
            }
        }
    )
}
