package com.mogs.scanner.feature.editor

import androidx.lifecycle.viewModelScope
import com.mogs.scanner.core.imaging.DewarpEngine
import com.mogs.scanner.core.model.PageEdit
import com.mogs.scanner.feature.editor.model.EditorContourMappings.toPageContour
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun EditorViewModel.persistAndValidate() {
    publish()
    val current = page ?: return
    val contour = editor.contour
    viewModelScope.launch {
        runCatching {
            autosave.submit(PageEdit.Contour(current.id, contour.toPageContour()))
        }.onFailure { failure ->
            mutableState.value = mutableState.value.copy(error = failure.message ?: "Autosave failed")
        }
    }
    scheduleValidation(this)
}

/** Debounced native validation; never runs from a drag frame and never on the main thread. */
internal fun scheduleValidation(viewModel: EditorViewModel) {
    val bitmap = viewModel.mutableState.value.proxy ?: return
    val contour = viewModel.editor.contour.toPageContour()
    viewModel.validationJob?.cancel()
    viewModel.validationJob = viewModel.viewModelScope.launch {
        delay(EditorViewModel.VALIDATION_DEBOUNCE_MILLIS)
        val validity = withContext(Dispatchers.Default) {
            runCatching {
                DewarpEngine.create(
                    contour = contour,
                    imageWidth = bitmap.width.coerceAtLeast(2),
                    imageHeight = bitmap.height.coerceAtLeast(2),
                ).use { session ->
                    if (session.minCellAreaRatio() < EditorViewModel.TIGHT_CELL_RATIO) {
                        OutlineValidity.TIGHT
                    } else {
                        OutlineValidity.OK
                    }
                }
            }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                OutlineValidity.FOLDS
            }
        }
        viewModel.mutableState.value = viewModel.mutableState.value.copy(validity = validity)
    }
}
