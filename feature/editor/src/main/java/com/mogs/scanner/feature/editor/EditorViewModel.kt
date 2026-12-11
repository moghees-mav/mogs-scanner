package com.mogs.scanner.feature.editor

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mogs.scanner.core.model.Page
import com.mogs.scanner.core.model.PageAutosave
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.feature.editor.model.ContourEditor
import com.mogs.scanner.feature.editor.model.EditorContourMappings.toEditorContour
import com.mogs.scanner.feature.editor.model.EditorContourMappings.toPageContour
import com.mogs.scanner.feature.editor.model.EditorHandle
import com.mogs.scanner.feature.editor.proxy.PageProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Native shape-validation result shown in the status chip. */
enum class OutlineValidity { NONE, OK, TIGHT, FOLDS }

/** Everything the editor renders. [proxy] is always a downsampled bitmap (<= 2048 px). */
data class EditorUiState(
    val loading: Boolean = true,
    val pageNumber: Int = 0,
    val pageCount: Int = 0,
    val contour: com.mogs.scanner.feature.editor.model.EditorContour = ContourEditor.defaultContour(),
    val selected: EditorHandle? = null,
    val pairLock: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val proxy: Bitmap? = null,
    val validity: OutlineValidity = OutlineValidity.NONE,
    val error: String? = null,
)

/**
 * State holder for T-07a. The editing/navigation operations live in
 * `EditorViewModelOperations.kt` as extensions so this class stays a small coordinator: load a
 * page/proxy, publish state, and own the debounced native validation job.
 */
class EditorViewModel(
    internal val repository: PageRepository,
    internal val autosave: PageAutosave,
    internal val proxy: PageProxy,
) : ViewModel() {

    internal val mutableState = MutableStateFlow(EditorUiState())
    val state: StateFlow<EditorUiState> = mutableState.asStateFlow()

    internal var editor = ContourEditor()
    internal var page: Page? = null
    internal var pages: List<Page> = emptyList()
    internal var validationJob: Job? = null
    private var loadedPageId: PageId? = null

    /** Opens [pageId]; safe to call again for the page that is already open. */
    fun openPage(pageId: PageId) {
        if (loadedPageId != pageId || page == null) {
            loadPage(pageId)
        }
    }

    fun clearError() {
        mutableState.value = mutableState.value.copy(error = null)
    }

    internal fun switchPage(pageId: PageId) {
        viewModelScope.launch {
            runCatching { autosave.flush() }.onFailure { failure ->
                mutableState.value = mutableState.value.copy(error = failure.message ?: "Autosave failed")
            }
            loadPage(pageId)
        }
    }

    internal fun loadPage(pageId: PageId) {
        mutableState.value = mutableState.value.copy(loading = true, error = null, validity = OutlineValidity.NONE)
        viewModelScope.launch {
            val outcome = runCatching {
                val loaded = repository.getPage(pageId)
                if (loaded == null) {
                    mutableState.value = mutableState.value.copy(loading = false, error = "Page not found")
                } else {
                    pages = repository.pages(loaded.projectId)
                    page = loaded
                    loadedPageId = loaded.id
                    editor = ContourEditor(loaded.contour.toEditorContour())
                    val bitmap = proxy.load(loaded)
                    publish(
                        proxy = bitmap,
                        loading = false,
                        error = if (bitmap == null) "Cannot decode this page's image" else null,
                    )
                    if (bitmap != null) scheduleValidation(this@EditorViewModel)
                }
            }
            val failure = outcome.exceptionOrNull()
            if (failure != null) {
                if (failure is CancellationException) throw failure
                mutableState.value = mutableState.value.copy(
                    loading = false,
                    error = failure.message ?: failure::class.java.simpleName,
                )
            }
        }
    }

    internal fun publish(
        proxy: Bitmap? = mutableState.value.proxy,
        loading: Boolean = false,
        error: String? = mutableState.value.error,
    ) {
        val index = currentIndex() ?: pages.indexOfFirst { it.id == page?.id }
        mutableState.value = EditorUiState(
            loading = loading,
            pageNumber = if (index >= 0) index + 1 else 0,
            pageCount = pages.size,
            contour = editor.contour,
            selected = editor.selected,
            pairLock = editor.pairLock,
            canUndo = editor.canUndo,
            canRedo = editor.canRedo,
            proxy = proxy,
            validity = mutableState.value.validity,
            error = error,
        )
    }

    internal fun currentIndex(): Int? {
        val current = page ?: return null
        return pages.indexOfFirst { it.id == current.id }.takeIf { it >= 0 }
    }

    override fun onCleared() {
        validationJob?.cancel()
    }

    companion object {
        internal const val VALIDATION_DEBOUNCE_MILLIS = 250L
        internal const val TIGHT_CELL_RATIO = 0.1

        fun factory(
            repository: PageRepository,
            autosave: PageAutosave,
            proxy: PageProxy,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { EditorViewModel(repository, autosave, proxy) }
        }
    }
}

