package com.mogs.scanner.feature.camera.capture

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** T-05 AC: a capture is stored at `filesDir/pages/<uuid>/original.jpg`. */
@RunWith(AndroidJUnit4::class)
class PageCaptureStoreInstrumentedTest {

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun createsOneUuidDirectoryPerPageUnderFilesDir() {
        val store = PageCaptureStore.forFilesDir(context.filesDir)

        val first = store.createCaptureFile()
        val second = store.createCaptureFile()

        assertEquals("original.jpg", first.name)
        val pagesPath = File(context.filesDir, "pages").absolutePath + File.separator
        assertTrue("${first.absolutePath} is not under $pagesPath", first.absolutePath.startsWith(pagesPath))
        assertTrue("page directories are not siblings", first.parentFile != second.parentFile)
        assertTrue("page directory was not created", requireNotNull(first.parentFile).isDirectory)
        assertTrue("page directory name is not a UUID", isUuid(requireNotNull(first.parentFile).name))
        assertEquals(requireNotNull(first.parentFile), store.pageDirOf(first))
    }

    @Test
    fun neverWritesOutsideThePagesDirectory() {
        val store = PageCaptureStore.forFilesDir(context.filesDir)
        val file = store.createCaptureFile()

        file.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))

        assertTrue(file.isFile)
        assertTrue(file.absolutePath.startsWith(store.pagesDir.absolutePath))
        file.delete()
        requireNotNull(file.parentFile).delete()
    }

    private fun isUuid(value: String): Boolean = try {
        java.util.UUID.fromString(value)
        true
    } catch (e: IllegalArgumentException) {
        false
    }
}
