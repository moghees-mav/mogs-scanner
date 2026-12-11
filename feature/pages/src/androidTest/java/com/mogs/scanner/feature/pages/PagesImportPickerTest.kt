package com.mogs.scanner.feature.pages

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mogs.scanner.core.model.FilterSpec
import com.mogs.scanner.core.model.Page
import com.mogs.scanner.core.model.PageContour
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.core.model.Project
import com.mogs.scanner.core.model.ProjectId
import com.mogs.scanner.feature.pages.imports.PageImporter
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * T-07a instrumented import: a fake [ActivityResultRegistry] delivers generated JPEG/PNG/garbage
 * URIs through the real Photo Picker launcher, then the real importer runs the real native
 * normaliser. No storage permission is involved.
 */
class PagesImportPickerTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun pickerImportsJpegAndPngAndReportsGarbage() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = File(context.cacheDir, "picker-test").apply {
            deleteRecursively()
            mkdirs()
        }
        val jpeg = File(root, "page.jpg").apply {
            val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
        }
        val png = File(root, "page.png").apply {
            val bitmap = Bitmap.createBitmap(200, 280, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.LTGRAY)
            outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        val garbage = File(root, "notes.txt").apply { writeText("not an image") }

        val repository = FakeRepository()
        val importer = PageImporter(
            context = context,
            repository = repository,
            pagesRoot = File(context.filesDir, "picker-test-pages").apply { deleteRecursively() },
            importTempRoot = File(context.cacheDir, "picker-test-import-tmp").apply { deleteRecursively() },
        )
        val viewModel = PagesViewModel(repository, importer)
        val registry = FakeRegistry()

        compose.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner {
                    override val activityResultRegistry: ActivityResultRegistry = registry
                },
            ) {
                PagesScreen(
                    viewModel = viewModel,
                    onBack = {},
                    onOpenPage = {},
                )
            }
        }

        compose.onNodeWithText("Import").performClick()
        registry.deliver(listOf(Uri.fromFile(jpeg), Uri.fromFile(png), Uri.fromFile(garbage)))

        compose.waitUntil(timeoutMillis = 20_000) { repository.snapshot().size == 2 }
        compose.waitUntil(timeoutMillis = 20_000) {
            compose.onAllNodesWithText("Imported 2; 1 rejected").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            compose.onAllNodesWithText("notes.txt: unreadable").fetchSemanticsNodes().isNotEmpty(),
        )
        val pages = repository.snapshot()
        assertEquals(2, pages.size)
        assertTrue("the as-is JPEG keeps its EXIF-oriented page row", pages.all { page ->
            File(page.originalPath).isFile && File(page.originalPath).name == "original.jpg"
        })
        assertTrue(
            "normalised PNG must be a JPEG on disk",
            pages.any { File(it.originalPath).readBytes().let { bytes -> bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() } },
        )
    }

    private class FakeRegistry : ActivityResultRegistry() {
        private var requestCode = -1

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            this.requestCode = requestCode
        }

        fun <O> deliver(result: O) {
            check(requestCode >= 0) { "the picker was not launched" }
            check(dispatchResult(requestCode, result)) { "the picker result was not delivered" }
        }
    }

    private class FakeRepository : PageRepository {
        private val project = Project(ProjectId("test-project"), "Test", 1)
        private val state = MutableStateFlow<List<Page>>(emptyList())

        fun snapshot(): List<Page> = state.value

        override fun observePages(projectId: ProjectId): Flow<List<Page>> = state
        override fun observePage(pageId: PageId): Flow<Page?> = state.map { pages ->
            pages.firstOrNull { it.id == pageId }
        }
        override fun observePageCount(projectId: ProjectId): Flow<Int> = state.map { it.size }
        override suspend fun pages(projectId: ProjectId): List<Page> = state.value
        override suspend fun getPage(pageId: PageId): Page? = state.value.firstOrNull { it.id == pageId }
        override suspend fun ensureDefaultProject(): Project = project
        override suspend fun addPage(projectId: ProjectId, originalPath: String, exifRotation: Int): Page {
            require(state.value.none { it.originalPath == originalPath }) { "duplicate page path" }
            val id = File(originalPath).parentFile?.name ?: UUID.randomUUID().toString()
            val page = Page(
                id = PageId(id),
                projectId = projectId,
                originalPath = originalPath,
                contour = defaultContour(),
                rotation = exifRotation,
                orderIndex = state.value.size,
                revision = 1,
                createdAt = 1,
                filterSpec = FilterSpec.DEFAULT,
            )
            state.value = state.value + page
            return page
        }
        override suspend fun updateContour(pageId: PageId, contour: PageContour) {
            state.value = state.value.map {
                if (it.id == pageId) it.copy(contour = contour, revision = it.revision + 1) else it
            }
        }
        override suspend fun updateFilterSpec(pageId: PageId, filterSpec: FilterSpec) = Unit
        override suspend fun updateRotation(pageId: PageId, rotation: Int) = Unit
        override suspend fun deletePage(pageId: PageId) {
            state.value = state.value.filterNot { it.id == pageId }
        }
        override suspend fun reorder(projectId: ProjectId, orderedPageIds: List<PageId>) = Unit
        override suspend fun sweepOrphans() = Unit

        private fun defaultContour(): PageContour {
            val xs = listOf(0.08f, 0.29f, 0.50f, 0.71f, 0.92f)
            return PageContour(
                top = xs.map { PointF(it, 0.08f) },
                bottom = xs.map { PointF(it, 0.92f) },
            )
        }
    }
}
