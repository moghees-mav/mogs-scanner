package com.mogs.scanner.feature.pages

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.feature.pages.imports.ImportProgress

/**
 * Pages screen (T-06 + T-07a): a grid of downsampled thumbnails, the page count, Photo Picker
 * import with progress/rejections, long-press delete, and tap-to-edit.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PagesScreen(
    viewModel: PagesViewModel,
    onBack: () -> Unit,
    onOpenPage: (PageId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val pendingDelete by viewModel.pendingDelete.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val importState by viewModel.importState.collectAsState()
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
        onResult = viewModel::importPhotos,
    )

    Column(modifier = modifier.fillMaxSize()) {
        PagesHeader(
            pageCount = state.pageCount,
            importing = importState is ImportUiState.Running,
            onImport = {
                picker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            },
            onBack = onBack,
        )
        ImportStatus(
            state = importState,
            onCancel = viewModel::cancelImport,
            onDismiss = viewModel::dismissImportSummary,
        )
        errorMessage?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        PagesBody(
            state = state,
            onOpenPage = onOpenPage,
            onLongPress = viewModel::requestDelete,
        )
    }

    pendingDelete?.let { pageId ->
        DeletePageDialog(
            pageNumber = state.pages.firstOrNull { it.id == pageId }?.pageNumber,
            onConfirm = viewModel::confirmDelete,
            onDismiss = viewModel::cancelDelete,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PagesBody(
    state: PagesUiState,
    onOpenPage: (PageId) -> Unit,
    onLongPress: (PageId) -> Unit,
) {
    if (state.loading) {
        CenteredMessage("Loading pages...")
    } else if (state.pages.isEmpty()) {
        CenteredMessage("No pages yet. Capture a page from the camera.")
    } else {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 120.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(state.pages, key = { it.id.value }) { item ->
                PageCell(
                    item = item,
                    onClick = { onOpenPage(item.id) },
                    onLongPress = { onLongPress(item.id) },
                )
            }
        }
    }
}

@Composable
private fun PagesHeader(
    pageCount: Int,
    importing: Boolean,
    onImport: () -> Unit,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack) { Text("Back") }
        Text(
            text = "Pages",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 4.dp),
        )
        Box(modifier = Modifier.weight(1f))
        TextButton(onClick = onImport, enabled = !importing) { Text("Import") }
        Text(
            text = if (pageCount == 1) "1 page" else "$pageCount pages",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(end = 8.dp),
        )
    }
}

@Composable
private fun ImportStatus(
    state: ImportUiState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (state) {
        ImportUiState.Idle -> Unit
        is ImportUiState.Running -> RunningImport(state.progress, onCancel)
        is ImportUiState.Finished -> FinishedImport(state, onDismiss)
    }
}

@Composable
private fun RunningImport(progress: ImportProgress, onCancel: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Importing ${importStep(progress)} of ${progress.total}: ${progress.fileName}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
        LinearProgressIndicator(
            progress = { progress.completed.toFloat() / progress.total.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FinishedImport(state: ImportUiState.Finished, onDismiss: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = state.summary.headline(),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
        state.summary.rejected.forEach { rejected ->
            Text(
                text = "${rejected.fileName}: ${rejected.reason}",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun importStep(progress: ImportProgress): Int =
    (progress.completed + 1).coerceAtMost(progress.total.coerceAtLeast(1))

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PageCell(item: PageGridItem, onClick: () -> Unit, onLongPress: () -> Unit) {
    Column {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(THUMBNAIL_ASPECT)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .combinedClickable(onClick = onClick, onLongClick = onLongPress),
            contentAlignment = Alignment.Center,
        ) {
            val thumbnail = item.thumbnail
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail.asImageBitmap(),
                    contentDescription = "Page ${item.pageNumber}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = "Page ${item.pageNumber}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (item.needsContourReview) {
                Text(
                    text = "Check contour",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
        Text(
            text = "Page ${item.pageNumber}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp, start = 2.dp),
        )
    }
}

@Composable
private fun CenteredMessage(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = message, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun DeletePageDialog(
    pageNumber: Int?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (pageNumber == null) "Delete this page?" else "Delete page $pageNumber?")
        },
        text = { Text("The captured image and its edits will be removed from this device.") },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/** 3:4, the shape of an upright capture (ADR 007 amendment 6). */
private const val THUMBNAIL_ASPECT: Float = 0.75f
