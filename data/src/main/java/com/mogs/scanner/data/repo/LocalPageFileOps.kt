package com.mogs.scanner.data.repo

import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Production [PageFileOps]: `filesDir/pages` for captures and `cacheDir/derived` for artifacts.
 *
 * Paths that come from the database are confined to the page root before a recursive delete, so a
 * corrupted row cannot turn into an arbitrary directory removal.
 */
class LocalPageFileOps(
    private val pagesRoot: File,
    private val derivedRoot: File,
    private val importTempRoot: File = File(derivedRoot.parentFile ?: derivedRoot, "import-tmp"),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PageFileOps {

    override suspend fun exists(path: String): Boolean = withContext(ioDispatcher) {
        File(path).isFile
    }

    override suspend fun listPageFiles(): List<File> = withContext(ioDispatcher) {
        if (!pagesRoot.isDirectory) {
            emptyList()
        } else {
            pagesRoot.walkTopDown().filter { it.isFile }.toList()
        }
    }

    override suspend fun deleteFile(file: File) {
        withContext(ioDispatcher) { file.delete() }
    }

    override suspend fun deletePageDirectory(originalPath: String) {
        withContext(ioDispatcher) {
            val file = File(originalPath)
            val directory = file.parentFile ?: return@withContext
            if (isDirectlyUnderPagesRoot(directory)) {
                directory.deleteRecursively()
            } else {
                file.delete()
            }
        }
    }

    override suspend fun deleteDerivedDirectory(pageId: String) {
        if (!isSafeSegment(pageId)) return
        withContext(ioDispatcher) { File(derivedRoot, pageId).deleteRecursively() }
    }

    override suspend fun clearImportTemp() {
        withContext(ioDispatcher) {
            if (importTempRoot.isDirectory) {
                importTempRoot.listFiles()?.forEach { it.deleteRecursively() }
            }
        }
    }

    override suspend fun pruneEmptyPageDirectories() {
        withContext(ioDispatcher) {
            if (!pagesRoot.isDirectory) return@withContext
            pagesRoot.walkBottomUp()
                .filter { it.isDirectory && it != pagesRoot }
                .forEach { directory ->
                    if (directory.listFiles().isNullOrEmpty()) directory.delete()
                }
        }
    }

    private fun isDirectlyUnderPagesRoot(directory: File): Boolean =
        directory.absoluteFile.parentFile == pagesRoot.absoluteFile

    private fun isSafeSegment(value: String): Boolean =
        value.isNotBlank() && File(value).name == value && value != "." && value != ".."
}
