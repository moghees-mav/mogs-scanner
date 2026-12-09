package com.mogs.scanner.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mogs.scanner.StorageEntryPoint
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 1 of the T-06 process-death test (ADR 008 section 12).
 *
 * Seeds three real pages through the real `PageRepository` and records the expected ids. The host
 * script (`tools/process_death_check.py`) then force-stops `com.mogs.scanner` and runs
 * [ProcessDeathVerifyTest] in a **new process**. This class never asserts restoration itself; it
 * runs in the first process on purpose.
 */
@RunWith(AndroidJUnit4::class)
class ProcessDeathSeedTest {

    @Test
    fun seedsThreePagesAndRecordsTheirIds() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entryPoint = EntryPointAccessors.fromApplication(context, StorageEntryPoint::class.java)
        // The startup sweep deletes files that have no row; waiting for it removes the only
        // window where a freshly written seed file could be treated as an orphan.
        entryPoint.pageStorageStartup().awaitReady()
        val repository = entryPoint.pageRepository()
        val project = repository.ensureDefaultProject()

        repository.pages(project.id).forEach { repository.deletePage(it.id) }

        val pagesRoot = File(context.filesDir, PAGES_DIR)
        val ids = mutableListOf<String>()
        repeat(PAGE_COUNT) { index ->
            val directory = File(pagesRoot, "seed-$index").apply { mkdirs() }
            val original = File(directory, "original.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val page = repository.addPage(
                projectId = project.id,
                originalPath = original.absolutePath,
                exifRotation = if (index == 0) 90 else 0,
            )
            ids += page.id.value
        }

        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        preferences.putString(KEY_PROJECT, project.id.value)
        preferences.putString(KEY_IDS, ids.joinToString(separator = ","))
        assertTrue(preferences.commit())
        assertEquals(PAGE_COUNT, repository.pages(project.id).size)
        assertTrue("the repository must own the seeded files", ids.all {
            File(pagesRoot, "$it/original.jpg").isFile
        })
    }

    companion object {        const val PREFS: String = "process-death-test"
        const val KEY_PROJECT: String = "projectId"
        const val KEY_IDS: String = "pageIds"
        const val PAGE_COUNT: Int = 3
        const val PAGES_DIR: String = "pages"
    }
}
