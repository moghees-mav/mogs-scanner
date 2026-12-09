package com.mogs.scanner.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mogs.scanner.StorageEntryPoint
import com.mogs.scanner.core.model.ProjectId
import com.mogs.scanner.data.db.MogsDatabase
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 2 of the T-06 process-death test (ADR 008 section 12): runs in a **new process** after the
 * host script force-stopped the app, and asserts that the pages and contours written by
 * [ProcessDeathSeedTest] are restored from disk.
 */
@RunWith(AndroidJUnit4::class)
class ProcessDeathVerifyTest {

    @Test
    fun pagesAndContoursAreRestoredInANewProcess() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences(ProcessDeathSeedTest.PREFS, Context.MODE_PRIVATE)
        val projectId = preferences.getString(ProcessDeathSeedTest.KEY_PROJECT, null)
        val expectedIds = preferences.getString(ProcessDeathSeedTest.KEY_IDS, null)
        assertNotNull("run ProcessDeathSeedTest before this test", projectId)
        assertNotNull("run ProcessDeathSeedTest before this test", expectedIds)

        assertTrue(
            "the database file must exist after the process restart",
            context.getDatabasePath(MogsDatabase.NAME).isFile,
        )

        val entryPoint = EntryPointAccessors.fromApplication(context, StorageEntryPoint::class.java)
        entryPoint.pageStorageStartup().awaitReady()
        val repository = entryPoint.pageRepository()
        assertEquals(projectId, repository.ensureDefaultProject().id.value)

        val pages = repository.pages(ProjectId(requireNotNull(projectId)))
        assertEquals(ProcessDeathSeedTest.PAGE_COUNT, pages.size)
        assertEquals(requireNotNull(expectedIds).split(","), pages.map { it.id.value })

        pages.forEachIndexed { index, page ->
            assertEquals(if (index == 0) 90 else 0, page.rotation)
            assertEquals(1L, page.revision)
            assertFalse("a restored contour must not be flagged for review", page.contourNeedsReview)
            assertFalse(page.originalMissing)
            assertEquals(5, page.contour.top.size)
            assertEquals(5, page.contour.bottom.size)
            assertEquals(0.08f, page.contour.top.first().x, TOLERANCE)
            assertEquals(0.08f, page.contour.top.first().y, TOLERANCE)
            assertEquals(0.92f, page.contour.bottom.first().y, TOLERANCE)
            assertTrue("the page's original JPEG must still exist", File(page.originalPath).isFile)
        }

        assertEquals(
            ProcessDeathSeedTest.PAGE_COUNT,
            repository.observePages(ProjectId(requireNotNull(projectId))).first().size,
        )
    }

    private companion object {
        const val TOLERANCE = 1e-5f
    }
}
