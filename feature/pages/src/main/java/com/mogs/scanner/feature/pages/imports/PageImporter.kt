package com.mogs.scanner.feature.pages.imports

import android.content.Context
import android.net.Uri
import com.mogs.scanner.core.imaging.NormalizeEngine
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.core.model.ProjectId
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Seam for the native normaliser so import orchestration can be tested without JNI. */
fun interface PageImageNormalizer {
    fun normalize(sourcePath: String, destinationPath: String, maxPixels: Long, reduced: Int)
}

/** Production normaliser: native `cv::imread` (EXIF applied) + quality-95 JPEG write. */
object NativePageImageNormalizer : PageImageNormalizer {
    override fun normalize(sourcePath: String, destinationPath: String, maxPixels: Long, reduced: Int) {
        NormalizeEngine.normalize(sourcePath, destinationPath, maxPixels, reduced)
    }
}

/**
 * Sequential Photo Picker import (T-07a).
 *
 * Every URI is copied to `cacheDir/import-tmp/` first, type-sniffed from the copied bytes, then
 * either moved untouched (small JPEG) or normalised natively. Only one file is in flight, pages
 * already created are never rolled back by a later rejection or a cancel, and the temp file is
 * removed on every path.
 */
class PageImporter(
    private val context: Context,
    private val repository: PageRepository,
    private val pagesRoot: File,
    private val importTempRoot: File,
    private val normalizer: PageImageNormalizer = NativePageImageNormalizer,
) {

    suspend fun import(
        uris: List<Uri>,
        onProgress: (ImportProgress) -> Unit,
        shouldCancel: () -> Boolean = { false },
    ): ImportSummary {
        val project = repository.ensureDefaultProject()
        var added = 0
        val rejected = mutableListOf<RejectedImport>()
        var cancelled = false
        val total = uris.size

        for ((index, uri) in uris.withIndex()) {
            if (cancelled || shouldCancel()) {
                cancelled = true
                break
            }
            val fileName = displayName(uri, index)
            onProgress(ImportProgress(completed = index, total = total, fileName = fileName))
            val result = importOne(project.id.value, uri)
            if (result == null) {
                added++
            } else {
                rejected += RejectedImport(fileName, result)
            }
        }

        onProgress(ImportProgress(completed = total, total = total, fileName = ""))
        return ImportSummary(added = added, rejected = rejected, cancelled = cancelled)
    }

    /** Returns null on success, or the per-file rejection reason. */
    private suspend fun importOne(projectId: String, uri: Uri): String? = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        ensureDirectory(importTempRoot)
        val temporary = File(importTempRoot, "${UUID.randomUUID()}.tmp")
        var destination: File? = null
        val outcome = try {
            runCatching {
                copyToTemporary(uri, temporary)
                val image = ImageTypeSniffer.sniff(temporary)
                when (val decision = ImportPlanner.decide(image)) {
                    is ImportDecision.Reject -> decision.reason

                    is ImportDecision.KeepAsIs -> {
                        val pageId = UUID.randomUUID().toString()
                        destination = originalFile(pageId)
                        ensureDirectory(requireNotNull(destination.parentFile))
                        moveOrCopy(temporary, destination)
                        addPage(projectId, pageId, destination, decision.rotation)
                        null
                    }

                    is ImportDecision.Normalize -> {
                        val pageId = UUID.randomUUID().toString()
                        destination = originalFile(pageId)
                        ensureDirectory(requireNotNull(destination.parentFile))
                        normalizer.normalize(
                            temporary.absolutePath,
                            destination.absolutePath,
                            NormalizeEngine.MAX_IMPORT_PIXELS,
                            decision.reduced,
                        )
                        addPage(projectId, pageId, destination, rotation = 0)
                        null
                    }
                }
            }
        } finally {
            temporary.delete()
        }

        val failure = outcome.exceptionOrNull()
        var rejection = outcome.getOrNull()
        if (failure != null) {
            destination?.parentFile?.deleteRecursively()
            if (failure is CancellationException) throw failure
            // Native OpenCV failures and Room/runtime I/O failures are per-file rejections with the
            // same product wording as an unrecognised file (the detail is not shown to the user).
            rejection = ImportPlanner.UNREADABLE_MESSAGE
        }
        return@withContext rejection
    }

    private suspend fun addPage(projectId: String, pageId: String, file: File, rotation: Int) {
        val failure = runCatching {
            repository.addPage(
                projectId = ProjectId(projectId),
                originalPath = file.absolutePath,
                exifRotation = rotation,
            )
        }.exceptionOrNull()
        if (failure != null) {
            // T-06 open issue 7: a retry after the row was created must not insert twice or delete
            // the user's page. If the row exists, the import succeeded.
            if (failure is CancellationException) throw failure
            if (repository.getPage(PageId(pageId)) == null) throw failure
        }
    }

    private fun originalFile(pageId: String): File =
        File(File(pagesRoot, pageId), ORIGINAL_NAME)

    private fun copyToTemporary(uri: Uri, destination: File) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("cannot open $uri")
        input.use { source ->
            destination.outputStream().buffered().use { target -> source.copyTo(target) }
        }
    }

    private fun moveOrCopy(source: File, destination: File) {
        if (source.renameTo(destination)) return
        source.inputStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        source.delete()
    }

    private fun displayName(uri: Uri, index: Int): String {
        val last = uri.lastPathSegment?.substringAfterLast('/')
        return if (last.isNullOrBlank()) "Photo ${index + 1}" else last
    }

    private fun ensureDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("cannot create ${directory.absolutePath}")
        }
    }

    private companion object {
        const val ORIGINAL_NAME = "original.jpg"
    }
}
