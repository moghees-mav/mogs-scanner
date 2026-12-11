package com.mogs.scanner.feature.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mogs.scanner.feature.editor.EditorUiState
import com.mogs.scanner.feature.editor.EditorViewModel
import com.mogs.scanner.feature.editor.OutlineValidity
import com.mogs.scanner.feature.editor.copyOutlineFromPreviousPage
import com.mogs.scanner.feature.editor.nextPage
import com.mogs.scanner.feature.editor.previousPage
import com.mogs.scanner.feature.editor.redo
import com.mogs.scanner.feature.editor.reset
import com.mogs.scanner.feature.editor.togglePairLock
import com.mogs.scanner.feature.editor.undo

/**
 * T-07a editor screen: a downsampled proxy, the two contour curves and straight sides, draggable
 * handles, insert/delete, pinch zoom/pan, undo/redo, reset, carry-forward, pair-lock, page arrows,
 * zoom-to-fit, autosave and a debounced native shape-validity chip. No loupe or live preview.
 */
@Composable
fun EditorScreen(
    viewModel: EditorViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    Column(modifier = modifier.fillMaxSize()) {
        EditorTopBar(state, onBack, viewModel)
        EditorActions(state, viewModel)
        ErrorRow(state)
        StatusChip(state)
        EditorCanvas(
            state = state,
            viewModel = viewModel,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun EditorTopBar(state: EditorUiState, onBack: () -> Unit, viewModel: EditorViewModel) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack) { Text("Back") }
        Text(
            text = "Page ${state.pageNumber} of ${state.pageCount}",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.weight(1f))
        TextButton(onClick = viewModel::previousPage, enabled = state.pageNumber > 1) {
            Text("Prev")
        }
        TextButton(onClick = viewModel::nextPage, enabled = state.pageNumber < state.pageCount) {
            Text("Next")
        }
    }
}

@Composable
private fun EditorActions(state: EditorUiState, viewModel: EditorViewModel) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = viewModel::undo, enabled = state.canUndo) { Text("Undo") }
        TextButton(onClick = viewModel::redo, enabled = state.canRedo) { Text("Redo") }
        TextButton(onClick = viewModel::reset) { Text("Reset") }
        TextButton(onClick = viewModel::copyOutlineFromPreviousPage) { Text("Copy outline") }
        TextButton(onClick = viewModel::togglePairLock) {
            Text(if (state.pairLock) "Pair lock: on" else "Pair lock: off")
        }
    }
}

@Composable
private fun ErrorRow(state: EditorUiState) {
    state.error?.let { message ->
        Text(
            text = message,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun StatusChip(state: EditorUiState) {
    if (state.loading || state.proxy == null) return
    val (label, color) = when (state.validity) {
        OutlineValidity.NONE -> "Checking shape..." to MaterialTheme.colorScheme.onSurfaceVariant
        OutlineValidity.OK -> "Shape OK" to MaterialTheme.colorScheme.primary
        OutlineValidity.TIGHT -> "shape is very tight" to TIGHT_COLOR
        OutlineValidity.FOLDS -> "outline folds over; move a point" to MaterialTheme.colorScheme.error
    }
    Text(
        text = label,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

private val TIGHT_COLOR = Color(0xFF8A6D00)
