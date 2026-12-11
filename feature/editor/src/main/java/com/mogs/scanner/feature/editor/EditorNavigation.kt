package com.mogs.scanner.feature.editor

import androidx.lifecycle.viewModelScope
import com.mogs.scanner.feature.editor.model.EditorContourMappings.toEditorContour
import com.mogs.scanner.feature.editor.model.replace
import kotlinx.coroutines.launch

fun EditorViewModel.copyOutlineFromPreviousPage() {
    val index = currentIndex()
    if (index != null) {
        if (index <= 0) {
            mutableState.value = mutableState.value.copy(error = "There is no previous page")
        } else {
            viewModelScope.launch {
                val previous = runCatching { repository.getPage(pages[index - 1].id) }.getOrNull()
                if (previous == null) {
                    mutableState.value = mutableState.value.copy(error = "The previous page is unavailable")
                } else {
                    editor.replace(previous.contour.toEditorContour())
                    persistAndValidate()
                }
            }
        }
    }
}

fun EditorViewModel.previousPage() {
    val index = currentIndex()
    if (index != null && index > 0) switchPage(pages[index - 1].id)
}

fun EditorViewModel.nextPage() {
    val index = currentIndex()
    if (index != null && index < pages.lastIndex) switchPage(pages[index + 1].id)
}
