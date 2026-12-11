package com.mogs.scanner.data.repo

import android.content.Context
import android.graphics.PointF
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mogs.scanner.core.model.FilterName
import com.mogs.scanner.core.model.FilterSpec
import com.mogs.scanner.core.model.PageContour
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.data.db.MogsDatabase
import com.mogs.scanner.data.db.entity.PageEntity
import com.mogs.scanner.data.json.ContourJson
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Transactional repository rules against an in-memory database (T-06): append order, revision
 * bumps, corrupt-contour recovery, delete order, orphan sweep and atomic reorder.
 */
@RunWith(AndroidJUnit4::class)
class PageRepositoryTest {

    private lateinit var database: MogsDatabase
    private lateinit var testRoot: File
    private lateinit var pagesRoot: File
    private lateinit var derivedRoot: File
    private lateinit var importTempRoot: File

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, MogsDatabase::class.java).build()
        testRoot = File(context.cacheDir, "repository-test-${UUID.randomUUID()}").apply { mkdirs() }
        pagesRoot = File(testRoot, "pages").apply { mkdirs() }
        derivedRoot = File(testRoot, "derived").apply { mkdirs() }
        importTempRoot = File(testRoot, "import-tmp").apply { mkdirs() }
    }

    @Test
    fun startupCleanupRemovesImportTemporaryFiles() = runBlocking {
        File(importTempRoot, "in-flight.tmp").writeText("partial")
        File(importTempRoot, "nested").mkdirs()
        File(importTempRoot, "nested/other.tmp").writeText("partial")

        LocalPageFileOps(pagesRoot, derivedRoot, importTempRoot).clearImportTemp()

        assertTrue(importTempRoot.listFiles().isNullOrEmpty())
    }

    @After
    fun tearDown() {
        database.close()
        testRoot.deleteRecursively()
    }

    @Test
    fun addPageAppendsWithTheDefaultContourFilterAndRevision() = runBlocking {
        val repository = repository()
        val project = repository.ensureDefaultProject()

        val first = repository.addPage(project.id, captureFile("page-a"), exifRotation = 90)
        val second = repository.addPage(project.id, captureFile("page-b"), exifRotation = 0)

        assertEquals("page-a", first.id.value)
        assertEquals(0, first.orderIndex)
        assertEquals(1L, first.revision)
        assertEquals(90, first.rotation)
        assertEquals(FilterSpec.DEFAULT, first.filterSpec)
        assertEquals(5, first.contour.top.size)
        assertEquals(5, first.contour.bottom.size)
        assertEquals(0.08f, first.contour.top.first().x, TOLERANCE)
        assertEquals(0.92f, first.contour.bottom.first().y, TOLERANCE)
        assertEquals(1, second.orderIndex)

        assertEquals(listOf("page-a", "page-b"), repository.pages(project.id).map { it.id.value })
    }

    @Test
    fun revisionsBumpOnlyWhenContentActuallyChanges() = runBlocking {
        val repository = repository()
        val page = repository.addPage(repository.ensureDefaultProject().id, captureFile("page"), 0)
        assertEquals(1L, page.revision)

        repository.updateContour(page.id, page.contour)
        assertEquals(1L, repository.getPage(page.id)?.revision)

        val edited = contour(offset = 0.02f)
        repository.updateContour(page.id, edited)
        assertEquals(2L, repository.getPage(page.id)?.revision)

        repository.updateContour(page.id, edited)
        assertEquals(2L, repository.getPage(page.id)?.revision)

        repository.updateFilterSpec(page.id, FilterSpec(FilterName.MagicColor, mapOf("strength" to "0.4")))
        assertEquals(3L, repository.getPage(page.id)?.revision)

        repository.updateFilterSpec(page.id, FilterSpec(FilterName.MagicColor, mapOf("strength" to "0.4")))
        assertEquals(3L, repository.getPage(page.id)?.revision)

        repository.updateRotation(page.id, 180)
        assertEquals(4L, repository.getPage(page.id)?.revision)

        repository.updateRotation(page.id, 180)
        assertEquals(4L, repository.getPage(page.id)?.revision)
    }

    @Test
    fun aCorruptContourIsReplacedByTheDefaultAndThePageIsFlagged() = runBlocking {
        val repository = repository()
        val project = repository.ensureDefaultProject()
        val brokenJson = """{"version":1,"top":[],"bottom":[]}"""
        database.pageWriteDao().insert(
            PageEntity(
                id = "broken",
                projectId = project.id.value,
                originalPath = File(pagesRoot, "broken/original.jpg").absolutePath,
                contourJson = brokenJson,
                filterSpecJson = "{}",
                rotation = 0,
                orderIndex = 0,
                revision = 1,
                createdAt = 1,
            ),
        )

        val observed = repository.observePages(project.id).first().single()
        val fetched = requireNotNull(repository.getPage(PageId("broken")))

        assertEquals(5, observed.contour.top.size)
        assertTrue(observed.contourNeedsReview)
        assertTrue(fetched.contourNeedsReview)
        assertEquals(ContourJson.default().top.size, fetched.contour.top.size)
        assertEquals(true, database.pageDao().find("broken")?.contourNeedsReview)
    }

    @Test
    fun deletePageDeletesTheRowBeforeTheFiles() = runBlocking {
        val pageFile = captureFile("page")
        var rowWhenDirectoryDeleted: PageEntity? = null
        val fileOps = RecordingFileOps {
            rowWhenDirectoryDeleted = database.pageDao().find("page")
        }
        val repository = repository(fileOps)
        val page = repository.addPage(repository.ensureDefaultProject().id, pageFile, 0)

        repository.deletePage(page.id)

        assertNull("the row must already be gone when files are removed", rowWhenDirectoryDeleted)
        assertNull(repository.getPage(page.id))
        assertEquals(listOf(PAGE_DIRECTORY, DERIVED_DIRECTORY), fileOps.calls)
    }

    @Test
    fun deletePageAlsoDeletesTheCaptureFileAndItsDerivedDirectory() = runBlocking {
        val repository = repository()
        val pageFile = captureFile("page")
        File(derivedRoot, "page").mkdirs()
        val page = repository.addPage(repository.ensureDefaultProject().id, pageFile, 0)

        repository.deletePage(page.id)

        assertFalse(File(pageFile).exists())
        assertFalse(File(derivedRoot, "page").exists())
    }

    @Test
    fun sweepRemovesFilesWithoutRowsAndFlagsRowsWithoutFiles() = runBlocking {
        val repository = repository()
        val project = repository.ensureDefaultProject()
        val known = repository.addPage(project.id, captureFile("known"), 0)
        val orphan = File(pagesRoot, "orphan/original.jpg").apply {
            parentFile?.mkdirs()
            writeText("orphan")
        }
        val missing = PageEntity(
            id = "missing",
            projectId = project.id.value,
            originalPath = File(pagesRoot, "missing/original.jpg").absolutePath,
            contourJson = ContourJson.encode(ContourJson.default()),
            filterSpecJson = "{}",
            rotation = 0,
            orderIndex = 1,
            revision = 1,
            createdAt = 1,
        )
        database.pageWriteDao().insert(missing)

        repository.sweepOrphans()

        assertFalse("the orphan file must be deleted", orphan.exists())
        assertTrue("the known page's file must survive", File(known.originalPath).exists())
        val missingRow = database.pageDao().find("missing")
        assertNotNull("the missing-file row must not be deleted", missingRow)
        assertEquals(true, missingRow?.originalMissing)
        assertEquals(false, database.pageDao().find("known")?.originalMissing)
    }

    @Test
    fun reorderIsAtomicAndRejectsAnIncompleteOrDuplicatedList() = runBlocking {
        val repository = repository()
        val project = repository.ensureDefaultProject()
        val a = repository.addPage(project.id, captureFile("a"), 0)
        val b = repository.addPage(project.id, captureFile("b"), 0)
        val c = repository.addPage(project.id, captureFile("c"), 0)

        repository.reorder(project.id, listOf(c.id, a.id, b.id))
        assertEquals(listOf("c", "a", "b"), repository.pages(project.id).map { it.id.value })

        val incomplete = runCatching {
            repository.reorder(project.id, listOf(c.id, a.id))
        }
        assertTrue(incomplete.isFailure)
        assertEquals(listOf("c", "a", "b"), repository.pages(project.id).map { it.id.value })

        val duplicated = runCatching {
            repository.reorder(project.id, listOf(c.id, c.id, a.id))
        }
        assertTrue(duplicated.isFailure)
        assertEquals(listOf("c", "a", "b"), repository.pages(project.id).map { it.id.value })
    }

    @Test
    fun observePagesAndCountFollowTheRepositoryWrites() = runBlocking {
        val repository = repository()
        val project = repository.ensureDefaultProject()
        repository.addPage(project.id, captureFile("a"), 0)
        repository.addPage(project.id, captureFile("b"), 0)

        assertEquals(2, repository.observePages(project.id).first().size)
        assertEquals(2, repository.observePageCount(project.id).first())
        assertEquals("a", repository.observePages(project.id).first().first().id.value)
    }

    private fun repository(fileOps: PageFileOps = LocalPageFileOps(pagesRoot, derivedRoot)): PageRepository =
        roomPageRepository(
            database = database,
            projectDao = database.projectDao(),
            pageDao = database.pageDao(),
            pageWriteDao = database.pageWriteDao(),
            fileOps = fileOps,
            pagesRoot = pagesRoot,
            clock = { 1_000L },
        )

    private fun captureFile(pageId: String): String {
        val directory = File(pagesRoot, pageId).apply { mkdirs() }
        return File(directory, "original.jpg").apply { writeText("jpeg-bytes") }.absolutePath
    }

    private fun contour(offset: Float): PageContour = PageContour(
        top = listOf(
            PointF(0.08f + offset, 0.08f),
            PointF(0.36f + offset, 0.08f),
            PointF(0.64f + offset, 0.08f),
            PointF(0.92f, 0.08f),
        ),
        bottom = listOf(
            PointF(0.08f + offset, 0.92f),
            PointF(0.36f + offset, 0.92f),
            PointF(0.64f + offset, 0.92f),
            PointF(0.92f, 0.92f),
        ),
    )

    private class RecordingFileOps(
        private val onPageDirectoryDeleted: suspend () -> Unit,
    ) : PageFileOps {

        val calls = mutableListOf<String>()

        override suspend fun exists(path: String): Boolean = true

        override suspend fun listPageFiles(): List<File> = emptyList()

        override suspend fun deleteFile(file: File) {
            calls += "file"
        }

        override suspend fun deletePageDirectory(originalPath: String) {
            calls += PAGE_DIRECTORY
            onPageDirectoryDeleted()
        }

        override suspend fun deleteDerivedDirectory(pageId: String) {
            calls += DERIVED_DIRECTORY
        }

        override suspend fun pruneEmptyPageDirectories() {
            calls += "prune"
        }

        override suspend fun clearImportTemp() {
            calls += "import-temp"
        }
    }

    private companion object {
        const val TOLERANCE = 1e-5f
        const val PAGE_DIRECTORY = "page-directory"
        const val DERIVED_DIRECTORY = "derived-directory"
    }
}
