package com.mogs.scanner.data.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LruEvictionTest {

    @Test
    fun nothingIsEvictedBelowTheCap() {
        val entries = listOf(entry("a", bytes = 10, lastUsedAt = 1), entry("b", bytes = 10, lastUsedAt = 2))

        assertTrue(LruEviction.selectEvictions(entries, maxBytes = 100).isEmpty())
    }

    @Test
    fun nothingIsEvictedExactlyAtTheCap() {
        val entries = listOf(entry("a", bytes = 10, lastUsedAt = 1), entry("b", bytes = 10, lastUsedAt = 2))

        assertTrue(LruEviction.selectEvictions(entries, maxBytes = 20).isEmpty())
    }

    @Test
    fun oldestEntriesAreEvictedUntilTheTotalFits() {
        val entries = listOf(
            entry("oldest", bytes = 40, lastUsedAt = 1),
            entry("middle", bytes = 40, lastUsedAt = 2),
            entry("newest", bytes = 40, lastUsedAt = 3),
        )

        val evicted = LruEviction.selectEvictions(entries, maxBytes = 50).map { it.pageId }

        assertEquals(listOf("oldest", "middle"), evicted)
    }

    @Test
    fun theEntryJustWrittenIsNeverEvictedByItsOwnWrite() {
        val entries = listOf(
            entry("oldest", bytes = 40, lastUsedAt = 1),
            entry("fresh", bytes = 40, lastUsedAt = 3),
        )

        val evicted = LruEviction.selectEvictions(entries, maxBytes = 40, keep = setOf(entries[1].sortKey))

        assertEquals(listOf("oldest"), evicted.map { it.pageId })
    }

    @Test
    fun tiesAreBrokenDeterministicallyBySortKey() {
        val entries = listOf(
            entry("b", bytes = 10, lastUsedAt = 7),
            entry("a", bytes = 10, lastUsedAt = 7),
        )

        val firstRun = LruEviction.selectEvictions(entries, maxBytes = 10)
        val secondRun = LruEviction.selectEvictions(entries.reversed(), maxBytes = 10)

        assertEquals(listOf("a"), firstRun.map { it.pageId })
        assertEquals(firstRun.map { it.sortKey }, secondRun.map { it.sortKey })
    }

    @Test
    fun anArtifactLargerThanTheCapIsKeptWhenItIsTheOneJustWritten() {
        val fresh = entry("huge", bytes = 100, lastUsedAt = 1)

        assertTrue(LruEviction.selectEvictions(listOf(fresh), maxBytes = 10, keep = setOf(fresh.sortKey)).isEmpty())
    }

    @Test
    fun anOversizedArtifactThatIsNotProtectedIsEvicted() {
        val huge = entry("huge", bytes = 100, lastUsedAt = 1)

        assertEquals(listOf("huge"), LruEviction.selectEvictions(listOf(huge), maxBytes = 10).map { it.pageId })
    }

    private fun entry(pageId: String, bytes: Long, lastUsedAt: Long): CacheEntry = CacheEntry(
        pageId = pageId,
        revision = 1,
        filterHash = "filter",
        kind = ArtifactKind.THUMBNAIL.key,
        path = "/cache/$pageId",
        bytes = bytes,
        lastUsedAt = lastUsedAt,
    )
}
