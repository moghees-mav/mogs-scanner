package com.mogs.scanner.data.cache

import com.mogs.scanner.data.db.dao.DerivedArtifactDao
import com.mogs.scanner.data.db.entity.DerivedArtifactEntity
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Disk cache for derived artifacts (ADR 008 section 7).
 *
 * Layout: `cacheDir/derived/<pageId>/<revision>/<filterHash>/<kind>`. The database row is the
 * index; the file is disposable at any time, so a missing file is reported as a miss and its row
 * is dropped. Writes are atomic (temp file + rename), older revisions are invalidated by a new
 * revision's write, and a 200 MB cap is enforced with LRU eviction.
 *
 * No artifact producer exists in this slice; the cache is exercised with fake bytes/files.
 */
class DerivedArtifactCache(
    private val dao: DerivedArtifactDao,
    private val root: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    init {
        require(maxBytes > 0) { "cache cap must be positive, got $maxBytes" }
    }

    /** The file that would hold [key]; deterministic and confined to [root]. */
    fun fileFor(key: ArtifactKey): File {
        val pageDirectory = File(root, safeSegment(key.pageId.value))
        val revisionDirectory = File(pageDirectory, key.revision.toString())
        val filterDirectory = File(revisionDirectory, safeSegment(key.filterHash))
        return File(filterDirectory, key.kind.key)
    }

    /**
     * Returns the cached file, or `null` when there is no row or the OS removed the file. A missing
     * file removes its row (the miss is permanent unless the producer writes it again).
     */
    suspend fun get(key: ArtifactKey): File? {
        val row = dao.find(key.pageId.value, key.revision, key.filterHash, key.kind.key)
            ?: return null
        val file = File(row.path)
        return if (withContext(ioDispatcher) { file.isFile }) {
            dao.touch(key.pageId.value, key.revision, key.filterHash, key.kind.key, clock())
            file
        } else {
            dao.delete(key.pageId.value, key.revision, key.filterHash, key.kind.key)
            null
        }
    }

    /**
     * Stores [bytes] for [key], invalidates older revisions of the same page, and enforces the cap.
     * The target directory and file are created before the row, so an insert failure cannot leave a
     * row pointing at nothing.
     */
    suspend fun put(key: ArtifactKey, bytes: ByteArray): File {
        val target = withContext(ioDispatcher) { writeAtomically(fileFor(key), bytes) }
        dao.upsert(
            DerivedArtifactEntity(
                pageId = key.pageId.value,
                revision = key.revision,
                filterHash = key.filterHash,
                kind = key.kind.key,
                path = target.absolutePath,
                bytes = bytes.size.toLong(),
                lastUsedAt = clock(),
            ),
        )
        invalidateOlderRevisions(key)
        evict(keep = key)
        return target
    }

    private suspend fun invalidateOlderRevisions(key: ArtifactKey) {
        val superseded = dao.olderRevisions(key.pageId.value, key.revision)
        if (superseded.isEmpty()) return
        dao.deleteOlderRevisions(key.pageId.value, key.revision)
        withContext(ioDispatcher) { superseded.forEach { File(it.path).delete() } }
    }

    private suspend fun evict(keep: ArtifactKey) {
        val rows = dao.all()
        if (rows.isEmpty()) return
        val entries = rows.map {
            CacheEntry(
                pageId = it.pageId,
                revision = it.revision,
                filterHash = it.filterHash,
                kind = it.kind,
                path = it.path,
                bytes = it.bytes,
                lastUsedAt = it.lastUsedAt,
            )
        }
        val keepKey = cacheSortKey(keep.pageId.value, keep.revision, keep.filterHash, keep.kind.key)
        val evicted = LruEviction.selectEvictions(entries, maxBytes, keep = setOf(keepKey))
        evicted.forEach { entry ->
            dao.delete(entry.pageId, entry.revision, entry.filterHash, entry.kind)
            withContext(ioDispatcher) { File(entry.path).delete() }
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray): File {
        val directory = target.parentFile
        if (directory == null) {
            throw IOException("cache path has no parent: ${target.absolutePath}")
        }
        ensureDirectory(directory)
        val temporary = File(directory, target.name + TEMP_SUFFIX)
        temporary.writeBytes(bytes)
        val replaced = !target.exists() || target.delete()
        if (!replaced || !temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("cannot publish cache file ${target.absolutePath}")
        }
        return target
    }

    private fun ensureDirectory(directory: File) {
        val usable = directory.isDirectory || directory.mkdirs() || directory.isDirectory
        if (!usable) {
            throw IOException("cannot create cache directory ${directory.absolutePath}")
        }
    }

    private fun safeSegment(segment: String): String {
        require(segment.isNotBlank()) { "cache path segment must not be blank" }
        val sanitized = buildString(segment.length) {
            segment.forEach { character ->
                append(if (character.isLetterOrDigit() || character in SAFE_PUNCTUATION) character else '_')
            }
        }
        require(sanitized != "." && sanitized != "..") { "cache path segment is not usable: $segment" }
        return sanitized
    }

    companion object {
        /** The cap required by T-06. */
        const val DEFAULT_MAX_BYTES: Long = 200L * 1024L * 1024L

        private const val TEMP_SUFFIX = ".part"
        private const val SAFE_PUNCTUATION = "._-"
    }
}
