package com.mogs.scanner.feature.pages

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mogs.scanner.core.model.Page
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.core.model.ProjectId
import com.mogs.scanner.feature.camera.capture.PageThumbnails
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One cell of the pages grid: a downsampled thumbnail, never a full-resolution decode. */
data class PageGridItem(
    val id: PageId,
    val pageNumber: Int,
    val thumbnail: Bitmap?,
    val needsContourReview: Boolean,
)

/** Everything the pages screen renders. [pageCount] is the count shown in the header. */
data class PagesUiState(
    val loading: Boolean = true,
    val pages: List<PageGridItem> = emptyList(),
) {
    val pageCount: Int get() = pages.size
}

/**
 * State holder for the minimal pages screen (T-06): observes the default project's pages, decodes
 * one downsampled thumbnail per page off the main thread, and deletes with an explicit
 * confirmation step. Business logic stays here; the composable is stateless.
 */
class PagesViewModel(private val repository: PageRepository) : ViewModel() {

    private val projectId = MutableStateFlow<ProjectId?>(null)
    private val thumbnails = HashMap<PageId, Bitmap?>()
    private val _pendingDelete = MutableStateFlow<PageId?>(null)
    private val _errorMessage = MutableStateFlow<String?>(null)

    /** The page whose long-press is waiting for confirmation, if any. */
    val pendingDelete: StateFlow<PageId?> = _pendingDelete.asStateFlow()

    /** A user-visible failure (delete or project load), cleared by the screen's next action. */
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<PagesUiState> = projectId
        .filterNotNull()
        .flatMapLatest { id -> repository.observePages(id) }
        .map { pages -> toUiState(pages) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), PagesUiState())

    init {
        viewModelScope.launch {
            runCatching { repository.ensureDefaultProject().id }
                .onSuccess { projectId.value = it }
                .onFailure(::report)
        }
    }

    /** Long-press: ask before deleting. */
    fun requestDelete(pageId: PageId) {
        _pendingDelete.value = pageId
    }

    fun cancelDelete() {
        _pendingDelete.value = null
    }

    /** Confirmation accepted: delete the row and its files through the repository. */
    fun confirmDelete() {
        val pageId = _pendingDelete.value ?: return
        _pendingDelete.value = null
        viewModelScope.launch {
            runCatching { repository.deletePage(pageId) }.onFailure(::report)
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    private suspend fun toUiState(pages: List<Page>): PagesUiState {
        val items = pages.mapIndexed { index, page ->
            PageGridItem(
                id = page.id,
                pageNumber = index + 1,
                thumbnail = thumbnailFor(page),
                needsContourReview = page.contourNeedsReview,
            )
        }
        val liveIds = pages.map { it.id }.toSet()
        thumbnails.keys.retainAll(liveIds)
        return PagesUiState(loading = false, pages = items)
    }

    private suspend fun thumbnailFor(page: Page): Bitmap? {
        if (thumbnails.containsKey(page.id)) return thumbnails[page.id]
        val bitmap = withContext(Dispatchers.IO) {
            PageThumbnails.decode(File(page.originalPath), THUMBNAIL_MAX_EDGE)
        }
        thumbnails[page.id] = bitmap
        return bitmap
    }

    private fun report(failure: Throwable) {
        if (failure is CancellationException) throw failure
        _errorMessage.value = failure.message ?: failure::class.java.simpleName
    }

    companion object {
        /** Thumbnail long edge; the capture itself is never decoded at full resolution. */
        const val THUMBNAIL_MAX_EDGE: Int = 320

        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(repository: PageRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { PagesViewModel(repository) }
        }
    }
}
