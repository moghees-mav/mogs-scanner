package com.mogs.scanner.data.repo

import java.io.File

/**
 * File operations the repository performs outside Room. The interface exists so the
 * delete-order rule can be asserted at the moment files are removed (ADR 008 section 6.2), and so
 * the startup sweep has one seam.
 */
interface PageFileOps {

    /** True when [path] is an existing regular file. */
    suspend fun exists(path: String): Boolean

    /** Every file currently under the page root (the sweep's input). */
    suspend fun listPageFiles(): List<File>

    /** Removes a single file that no page row refers to. */
    suspend fun deleteFile(file: File)

    /** Removes the capture directory that owns [originalPath], if it is under the page root. */
    suspend fun deletePageDirectory(originalPath: String)

    /** Removes all cached artifacts of [pageId]. */
    suspend fun deleteDerivedDirectory(pageId: String)

    /** Removes page directories left empty after the sweep. */
    suspend fun pruneEmptyPageDirectories()

    /**
     * Removes every file under `cacheDir/import-tmp/` (T-07a). Import temp files are never user
     * data; a crash or cancel can leave one behind, and the next startup sweep collects it.
     */
    suspend fun clearImportTemp()
}
