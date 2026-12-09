package com.mogs.scanner.data.cache

/**
 * A cache row as the eviction rule sees it. Kept separate from the Room entity so the least-
 * recently-used selection is a pure function and JVM-testable.
 */
data class CacheEntry(
    val pageId: String,
    val revision: Long,
    val filterHash: String,
    val kind: String,
    val path: String,
    val bytes: Long,
    val lastUsedAt: Long,
) {
    /** Deterministic tie-break for entries written in the same millisecond. */
    val sortKey: String
        get() = cacheSortKey(pageId, revision, filterHash, kind)
}

/** The one key format used by both [CacheEntry.sortKey] and the cache's keep-set. */
internal fun cacheSortKey(pageId: String, revision: Long, filterHash: String, kind: String): String =
    "$pageId\u0000$revision\u0000$filterHash\u0000$kind"

/**
 * Least-recently-used eviction selection (ADR 008 section 7). Pure: it returns the entries to
 * remove and never touches files or the database.
 *
 * [keep] holds [CacheEntry.sortKey]s that must not be evicted (the artifact just written); if the
 * cap cannot be met without it, the remaining overage is left in place rather than deleting the
 * only copy of fresh output.
 */
object LruEviction {

    fun selectEvictions(
        entries: List<CacheEntry>,
        maxBytes: Long,
        keep: Set<String> = emptySet(),
    ): List<CacheEntry> {
        var total = entries.sumOf { it.bytes }
        if (total <= maxBytes) return emptyList()
        val oldestFirst = entries
            .filter { it.sortKey !in keep }
            .sortedWith(compareBy({ it.lastUsedAt }, { it.sortKey }))
        val evicted = mutableListOf<CacheEntry>()
        for (entry in oldestFirst) {
            if (total <= maxBytes) break
            evicted += entry
            total -= entry.bytes
        }
        return evicted
    }
}
