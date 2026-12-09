package com.mogs.scanner.core.model

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A user edit that autosave can persist. One variant per independently editable field. */
sealed interface PageEdit {
    val pageId: PageId

    data class Contour(override val pageId: PageId, val contour: PageContour) : PageEdit

    data class Filter(override val pageId: PageId, val filterSpec: FilterSpec) : PageEdit

    data class Rotation(override val pageId: PageId, val rotation: Int) : PageEdit
}

/**
 * Debounced writes for editor edits (spec 2.5 "autosave on every edit", T-06).
 *
 * Edits are merged per `(page, field)`: the newest value for each field wins, so a fast
 * contour-then-rotation sequence persists both fields, while dragging one handle produces one
 * write. A quiet period of [debounceMillis] triggers the write; [flush] persists immediately (the
 * editor calls it from `ON_STOP`, so a backgrounded or killed process cannot lose an edit that the
 * debounce already accepted).
 *
 * The class is thread-safe and does not assume a dispatcher: [scope] runs the debounce timer, and
 * repository calls happen from the flushing coroutine.
 */
class PageAutosave(
    private val repository: PageRepository,
    private val scope: CoroutineScope,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
) {

    private val stateMutex = Mutex()
    private val writeMutex = Mutex()
    private val pending = LinkedHashMap<EditKey, PendingEdit>()
    private val latestGeneration = HashMap<EditKey, Long>()
    private var scheduled: Job? = null
    private var nextGeneration = 0L

    /** Queues [edit] and (re)starts the quiet-period timer. */
    suspend fun submit(edit: PageEdit) {
        stateMutex.withLock {
            val key = EditKey(edit.pageId, fieldOf(edit))
            val generation = ++nextGeneration
            pending[key] = PendingEdit(key, edit, generation)
            latestGeneration[key] = generation
            scheduled?.cancel()
            scheduled = scope.launch {
                delay(debounceMillis)
                flushScheduled(coroutineContext[Job])
            }
        }
    }

    /** Persists everything queued so far immediately, without waiting for the timer. */
    suspend fun flush() {
        saveBatch(takePending())
    }

    private suspend fun flushScheduled(ownJob: Job?) {
        val batch = stateMutex.withLock {
            if (scheduled !== ownJob) {
                // A newer submit replaced this timer; its edit is queued and will be flushed.
                return
            }
            scheduled = null
            drainPending()
        }
        saveBatch(batch)
    }

    private suspend fun takePending(): List<PendingEdit> = stateMutex.withLock { drainPending() }

    private fun drainPending(): List<PendingEdit> {
        val batch = pending.values.toList()
        pending.clear()
        return batch
    }

    private suspend fun saveBatch(batch: List<PendingEdit>) {
        if (batch.isEmpty()) return
        writeMutex.withLock {
            batch.forEach { item -> saveIfStillLatest(item) }
        }
    }

    private suspend fun saveIfStillLatest(item: PendingEdit) {
        val isLatest = stateMutex.withLock { latestGeneration[item.key] == item.generation }
        if (!isLatest) {
            // A newer edit for the same field arrived while this batch waited; the newer batch wins.
            return
        }
        save(item.edit)
        stateMutex.withLock {
            if (latestGeneration[item.key] == item.generation) {
                latestGeneration.remove(item.key)
            }
        }
    }

    private suspend fun save(edit: PageEdit) {
        when (edit) {
            is PageEdit.Contour -> repository.updateContour(edit.pageId, edit.contour)
            is PageEdit.Filter -> repository.updateFilterSpec(edit.pageId, edit.filterSpec)
            is PageEdit.Rotation -> repository.updateRotation(edit.pageId, edit.rotation)
        }
    }

    private fun fieldOf(edit: PageEdit): EditField = when (edit) {
        is PageEdit.Contour -> EditField.CONTOUR
        is PageEdit.Filter -> EditField.FILTER
        is PageEdit.Rotation -> EditField.ROTATION
    }

    private data class EditKey(val pageId: PageId, val field: EditField)

    private data class PendingEdit(val key: EditKey, val edit: PageEdit, val generation: Long)

    private enum class EditField { CONTOUR, FILTER, ROTATION }

    companion object {
        /** The quiet period before an edit is written (T-06 requirement: 300 ms). */
        const val DEFAULT_DEBOUNCE_MILLIS: Long = 300L
    }
}
