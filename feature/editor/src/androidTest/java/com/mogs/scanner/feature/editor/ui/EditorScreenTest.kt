package com.mogs.scanner.feature.editor.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import com.mogs.scanner.core.model.FilterSpec
import com.mogs.scanner.core.model.Page
import com.mogs.scanner.core.model.PageAutosave
import com.mogs.scanner.core.model.PageContour
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.core.model.Project
import com.mogs.scanner.core.model.ProjectId
import com.mogs.scanner.data.cache.DerivedArtifactCache
import com.mogs.scanner.data.db.dao.DerivedArtifactDao
import com.mogs.scanner.data.db.entity.DerivedArtifactEntity
import com.mogs.scanner.feature.editor.EditorViewModel
import com.mogs.scanner.feature.editor.model.ContourEditor
import com.mogs.scanner.feature.editor.proxy.PageProxy
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** T-07a Compose editor interactions on the emulator. */
class EditorScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun dragChangesTheContourAndUndoRedoRestores() {
        val fixture = fixture()
        compose.setContent { EditorScreen(viewModel = fixture.viewModel, onBack = {}) }
        waitForEditor(fixture)

        val before = fixture.viewModel.state.value.contour.top[1]
        compose.onNodeWithContentDescription("Top edge point 2 of 5").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        val after = fixture.viewModel.state.value.contour.top[1]
        assertNotEquals(before, after)

        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertEquals(before, fixture.viewModel.state.value.contour.top[1])
        compose.onNodeWithText("Redo").performClick()
        compose.waitForIdle()
        assertEquals(after, fixture.viewModel.state.value.contour.top[1])
    }

    @Test
    fun longPressDeletesButNeverBelowFourPoints() {
        val fixture = fixture()
        compose.setContent { EditorScreen(viewModel = fixture.viewModel, onBack = {}) }
        waitForEditor(fixture)

        compose.onNodeWithContentDescription("Top edge point 2 of 5").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(ContourEditor.MIN_POINTS, fixture.viewModel.state.value.contour.top.size)

        compose.onNodeWithContentDescription("Top edge point 2 of 4").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(ContourEditor.MIN_POINTS, fixture.viewModel.state.value.contour.top.size)
    }

    @Test
    fun zoomKeepsTheHandleTouchTargetAtAConstantSize() {
        val fixture = fixture()
        compose.setContent { EditorScreen(viewModel = fixture.viewModel, onBack = {}) }
        waitForEditor(fixture)

        val before = compose.onNodeWithContentDescription("Top edge point 2 of 5").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("+").performClick()
        compose.onNodeWithText("+").performClick()
        compose.waitForIdle()
        val after = compose.onNodeWithContentDescription("Top edge point 2 of 5").fetchSemanticsNode().boundsInRoot
        assertEquals(before.width, after.width, 0.5f)
        assertEquals(before.height, after.height, 0.5f)
    }

    @Test
    fun aFoldedOutlineShowsTheFoldChip() {
        val fixture = fixture()
        compose.setContent { EditorScreen(viewModel = fixture.viewModel, onBack = {}) }
        waitForEditor(fixture)

        compose.onNodeWithContentDescription("Top edge point 3 of 5").performTouchInput {
            swipe(
                start = center,
                end = Offset(center.x, center.y + height * 10f),
                durationMillis = 400,
            )
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText("outline folds over; move a point").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForEditor(fixture: Fixture) {
        compose.waitUntil(timeoutMillis = 20_000) {
            fixture.viewModel.state.value.proxy != null && !fixture.viewModel.state.value.loading
        }
        compose.waitForIdle()
        assertTrue(fixture.viewModel.state.value.pageNumber > 0)
    }

    private fun fixture(): Fixture {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val directory = File(context.cacheDir, "editor-ui-test").apply {
            deleteRecursively()
            mkdirs()
        }
        val source = File(directory, "original.jpg").apply {
            val bitmap = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
        }
        val page = Page(
            id = PageId("editor-page"),
            projectId = ProjectId("editor-project"),
            originalPath = source.absolutePath,
            contour = defaultPageContour(),
            rotation = 0,
            orderIndex = 0,
            revision = 1,
            createdAt = 1,
            filterSpec = FilterSpec.DEFAULT,
        )
        val repository = SinglePageRepository(page)
        val cache = DerivedArtifactCache(FakeDao(), File(directory, "derived"))
        val viewModel = EditorViewModel(
            repository = repository,
            autosave = PageAutosave(repository, CoroutineScope(SupervisorJob() + Dispatchers.Main)),
            proxy = PageProxy(cache),
        )
        viewModel.openPage(page.id)
        return Fixture(viewModel)
    }

    private fun defaultPageContour(): PageContour {
        val xs = listOf(0.08f, 0.29f, 0.50f, 0.71f, 0.92f)
        return PageContour(
            top = xs.map { PointF(it, 0.08f) },
            bottom = xs.map { PointF(it, 0.92f) },
        )
    }

    private data class Fixture(val viewModel: EditorViewModel)

    private class SinglePageRepository(private val page: Page) : PageRepository {
        private val pages = MutableStateFlow(listOf(page))

        override fun observePages(projectId: ProjectId): Flow<List<Page>> = pages
        override fun observePage(pageId: PageId): Flow<Page?> = pages.map { list ->
            list.firstOrNull { it.id == pageId }
        }
        override fun observePageCount(projectId: ProjectId): Flow<Int> = pages.map { it.size }
        override suspend fun pages(projectId: ProjectId): List<Page> = pages.value
        override suspend fun getPage(pageId: PageId): Page? = pages.value.firstOrNull { it.id == pageId }
        override suspend fun ensureDefaultProject(): Project = Project(ProjectId("editor-project"), "Test", 1)
        override suspend fun addPage(projectId: ProjectId, originalPath: String, exifRotation: Int): Page =
            error("not used")
        override suspend fun updateContour(pageId: PageId, contour: PageContour) {
            pages.value = pages.value.map {
                if (it.id == pageId) it.copy(contour = contour, revision = it.revision + 1) else it
            }
        }
        override suspend fun updateFilterSpec(pageId: PageId, filterSpec: FilterSpec) = Unit
        override suspend fun updateRotation(pageId: PageId, rotation: Int) = Unit
        override suspend fun deletePage(pageId: PageId) = Unit
        override suspend fun reorder(projectId: ProjectId, orderedPageIds: List<PageId>) = Unit
        override suspend fun sweepOrphans() = Unit
    }

    private class FakeDao : DerivedArtifactDao {
        private val rows = mutableMapOf<String, DerivedArtifactEntity>()

        private fun key(pageId: String, revision: Long, filterHash: String, kind: String) =
            "$pageId|$revision|$filterHash|$kind"

        override suspend fun upsert(artifact: DerivedArtifactEntity) {
            rows[key(artifact.pageId, artifact.revision, artifact.filterHash, artifact.kind)] = artifact
        }

        override suspend fun find(
            pageId: String,
            revision: Long,
            filterHash: String,
            kind: String,
        ): DerivedArtifactEntity? = rows[key(pageId, revision, filterHash, kind)]

        override suspend fun touch(
            pageId: String,
            revision: Long,
            filterHash: String,
            kind: String,
            lastUsedAt: Long,
        ) = Unit

        override suspend fun delete(pageId: String, revision: Long, filterHash: String, kind: String) {
            rows.remove(key(pageId, revision, filterHash, kind))
        }

        override suspend fun olderRevisions(pageId: String, revision: Long): List<DerivedArtifactEntity> =
            rows.values.filter { it.pageId == pageId && it.revision < revision }

        override suspend fun deleteOlderRevisions(pageId: String, revision: Long) {
            rows.entries.removeIf { it.value.pageId == pageId && it.value.revision < revision }
        }

        override suspend fun all(): List<DerivedArtifactEntity> =
            rows.values.sortedWith(compareBy({ it.lastUsedAt }, { it.pageId }, { it.revision }, { it.filterHash }, { it.kind }))

        override suspend fun totalBytes(): Long = rows.values.sumOf { it.bytes }

        override suspend fun deleteAll() {
            rows.clear()
        }
    }
}
