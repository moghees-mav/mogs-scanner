package com.mogs.scanner.feature.camera.capture

import java.io.File
import java.util.UUID

/**
 * Where captures live on disk: `filesDir/pages/<uuid>/original.jpg` (spec 2.4 data flow, T-05).
 *
 * Deliberately not Room: page metadata is T-06's slice. The UUID directory is the page identity
 * this slice hands forward, and the JPEG is never rewritten after the camera writes it.
 */
class PageCaptureStore(rootDir: File) {

    /** `filesDir/pages`; owned by the store and created on demand. */
    val pagesDir: File = rootDir

    init {
        if (!pagesDir.isDirectory && !pagesDir.mkdirs()) {
            throw IllegalStateException("cannot create page directory ${pagesDir.absolutePath}")
        }
    }

    /**
     * Reserves a new page directory and returns the file to capture into. The directory is created
     * before the capture so a failed capture leaves an obviously empty page rather than a stray
     * file somewhere else.
     */
    fun createCaptureFile(): File {
        val pageDir = File(pagesDir, UUID.randomUUID().toString())
        if (!pageDir.mkdirs()) {
            throw IllegalStateException("cannot create page directory ${pageDir.absolutePath}")
        }
        return File(pageDir, ORIGINAL_FILE_NAME)
    }

    /** The page directory that owns [file], for cleanup and for T-06's metadata. */
    fun pageDirOf(file: File): File = file.parentFile
        ?: throw IllegalArgumentException("capture file has no parent: ${file.absolutePath}")

    companion object {
        const val ORIGINAL_FILE_NAME: String = "original.jpg"
        const val PAGES_DIR_NAME: String = "pages"

        /** The production location: `filesDir/pages`. */
        fun forFilesDir(filesDir: File): PageCaptureStore = PageCaptureStore(File(filesDir, PAGES_DIR_NAME))
    }
}
