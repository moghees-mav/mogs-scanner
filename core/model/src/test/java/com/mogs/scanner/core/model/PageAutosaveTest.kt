package com.mogs.scanner.core.model

import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-06 autosave tests, written before the debouncer's implementation behaviour was relied on.
 *
 * The real timer is used (300 ms in production, 100 ms here); the waits are several times the
 * debounce so the test is about the contract, not scheduling jitter. Contour edits are not used
 * because `PageContour` needs `android.graphics.PointF`, which a plain JVM test cannot construct
 * meaningfully (ADR 008 section 10); rotation and filter exercise the same merge path
 * independently.
 */
class PageAutosaveTest {

    private val repository = RecordingPageRepository()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun rapidEditsToOneFieldCollapseIntoOneWrite() = runBlocking {
        val autosave = PageAutosave(repository, scope, debounceMillis = DEBOUNCE)
        val page = PageId("page-1")

        repeat(5) { index -> autosave.submit(PageEdit.Rotation(page, index * 90)) }
        delay(SETTLE)

        assertEquals(listOf(360), repository.rotations())
    }

    @Test
    fun differentFieldsOfTheSamePageAreAllPersisted() = runBlocking {
        val autosave = PageAutosave(repository, scope, debounceMillis = DEBOUNCE)
        val page = PageId("page-1")

        autosave.submit(PageEdit.Rotation(page, 90))
        autosave.submit(PageEdit.Filter(page, FilterSpec(FilterName.BW)))
        delay(SETTLE)

        assertEquals(listOf(90), repository.rotations())
        assertEquals(listOf(FilterName.BW), repository.filters())
    }

    @Test
    fun flushWritesImmediatelyWithoutWaitingForTheDebounce() = runBlocking {
        val autosave = PageAutosave(repository, scope, debounceMillis = LONG_DEBOUNCE)
        val page = PageId("page-1")

        autosave.submit(PageEdit.Rotation(page, 270))
        assertEquals("nothing may be written before the debounce", 0, repository.rotations().size)

        autosave.flush()

        assertEquals(listOf(270), repository.rotations())
    }

    @Test
    fun anEditIsWrittenAfterTheDebounceWithoutAnExplicitFlush() = runBlocking {
        val autosave = PageAutosave(repository, scope, debounceMillis = DEBOUNCE)
        val page = PageId("page-1")

        autosave.submit(PageEdit.Rotation(page, 180))
        delay(SETTLE)

        assertEquals(listOf(180), repository.rotations())
    }

    @Test
    fun flushAfterTheDebouncedWriteDoesNotWriteTwice() = runBlocking {
        val autosave = PageAutosave(repository, scope, debounceMillis = DEBOUNCE)
        val page = PageId("page-1")

        autosave.submit(PageEdit.Rotation(page, 90))
        delay(SETTLE)
        autosave.flush()

        assertEquals(listOf(90), repository.rotations())
    }

    @Test
    fun staleBatchCannotOverwriteANewerEditOfTheSameField() = runBlocking {
        val autosave = PageAutosave(repository, scope, debounceMillis = DEBOUNCE)
        val page = PageId("page-1")

        autosave.submit(PageEdit.Rotation(page, 90))
        autosave.flush()
        autosave.submit(PageEdit.Rotation(page, 180))
        autosave.flush()

        assertEquals(listOf(90, 180), repository.rotations())
        assertTrue(repository.rotations().last() == 180)
    }

    private class RecordingPageRepository : PageRepository {
        private val rotationWrites = Collections.synchronizedList(mutableListOf<Int>())
        private val filterWrites = Collections.synchronizedList(mutableListOf<FilterName>())

        fun rotations(): List<Int> = synchronized(rotationWrites) { rotationWrites.toList() }

        fun filters(): List<FilterName> = synchronized(filterWrites) { filterWrites.toList() }

        override fun observePages(projectId: ProjectId): Flow<List<Page>> = emptyFlow()

        override fun observePage(pageId: PageId): Flow<Page?> = emptyFlow()

        override fun observePageCount(projectId: ProjectId): Flow<Int> = emptyFlow()

        override suspend fun ensureDefaultProject(): Project = error("not used by the autosave test")

        override suspend fun pages(projectId: ProjectId): List<Page> = emptyList()

        override suspend fun getPage(pageId: PageId): Page? = null

        override suspend fun addPage(
            projectId: ProjectId,
            originalPath: String,
            exifRotation: Int,
        ): Page = error("not used by the autosave test")

        override suspend fun updateContour(pageId: PageId, contour: PageContour) {
            error("contour edits need PointF and are covered by the instrumented tests")
        }

        override suspend fun updateFilterSpec(pageId: PageId, filterSpec: FilterSpec) {
            filterWrites.add(filterSpec.name)
        }

        override suspend fun updateRotation(pageId: PageId, rotation: Int) {
            rotationWrites.add(rotation)
        }

        override suspend fun deletePage(pageId: PageId) = Unit

        override suspend fun reorder(projectId: ProjectId, orderedPageIds: List<PageId>) = Unit

        override suspend fun sweepOrphans() = Unit
    }

    private companion object {
        const val DEBOUNCE = 100L
        const val LONG_DEBOUNCE = 10_000L
        const val SETTLE = 600L
    }
}
