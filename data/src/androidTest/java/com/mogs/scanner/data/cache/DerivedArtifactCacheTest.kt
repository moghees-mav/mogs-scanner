package com.mogs.scanner.data.cache

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.data.db.MogsDatabase
import com.mogs.scanner.data.db.entity.PageEntity
import com.mogs.scanner.data.db.entity.ProjectEntity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Derived-artifact cache behaviour with fake files (T-06): miss on a deleted file, revision
 * invalidation and LRU eviction under a small cap. No production artifact producer exists.
 */
@RunWith(AndroidJUnit4::class)
class DerivedArtifactCacheTest {

    private lateinit var database: MogsDatabase
    private lateinit var root: File
    private var now = 1_000L

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        runBlocking {
            database = Room.inMemoryDatabaseBuilder(context, MogsDatabase::class.java).build()
            database.projectDao().insert(ProjectEntity(PROJECT, "Project", 1))
            database.pageWriteDao().insert(
                PageEntity(
                    id = PAGE,
                    projectId = PROJECT,
                    originalPath = "/pages/$PAGE/original.jpg",
                    contourJson = "{}",
                    filterSpecJson = "{}",
                    rotation = 0,
                    orderIndex = 0,
                    revision = 1,
                    createdAt = 1,
                ),
            )
        }
        root = File(context.cacheDir, "derived-test-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        database.close()
        root.deleteRecursively()
    }

    @Test
    fun putWritesTheFileAndGetTouchesIt() = runBlocking {
        val cache = cache()
        val key = key(revision = 1)

        val file = cache.put(key, ByteArray(BYTES))

        assertTrue(file.isFile)
        assertEquals(BYTES.toLong(), file.length())
        now = 2_000L
        assertEquals(file, cache.get(key))
        assertEquals(2_000L, artifactRow(key)?.lastUsedAt)
    }

    @Test
    fun aFileRemovedByTheOsIsAMissAndItsRowIsDeleted() = runBlocking {
        val cache = cache()
        val key = key(revision = 1)
        val file = cache.put(key, ByteArray(BYTES))

        assertTrue(file.delete())
        assertNull(cache.get(key))
        assertNull(artifactRow(key))
    }

    @Test
    fun writingANewerRevisionDeletesOlderRevisionsAndTheirFiles() = runBlocking {
        val cache = cache()
        val older = cache.put(key(revision = 1), ByteArray(BYTES))
        val newer = cache.put(key(revision = 2), ByteArray(BYTES))

        assertFalse("older revision file must be gone", older.exists())
        assertNull(artifactRow(key(revision = 1)))
        assertTrue(newer.exists())
        assertNotNull(artifactRow(key(revision = 2)))
    }

    @Test
    fun theCapEvictsTheLeastRecentlyUsedArtifact() = runBlocking {
        val cache = cache(maxBytes = CAP)
        val first = cache.put(filterKey(FILTER_ONE), ByteArray(UNIT))
        now = 2_000L
        val second = cache.put(filterKey(FILTER_TWO), ByteArray(UNIT))
        now = 3_000L
        val third = cache.put(filterKey(FILTER_THREE), ByteArray(UNIT))

        assertFalse("oldest artifact must be evicted", first.exists())
        assertTrue(second.exists())
        assertTrue(third.exists())
        assertNull(artifactRow(filterKey(FILTER_ONE)))
    }

    @Test
    fun aRecentlyUsedArtifactSurvivesEvictionOrder() = runBlocking {
        val cache = cache(maxBytes = CAP)
        val first = cache.put(filterKey(FILTER_ONE), ByteArray(UNIT))
        now = 2_000L
        val second = cache.put(filterKey(FILTER_TWO), ByteArray(UNIT))
        now = 3_000L
        cache.get(filterKey(FILTER_ONE))
        val third = cache.put(filterKey(FILTER_THREE), ByteArray(UNIT))

        assertTrue("touched artifact must survive", first.exists())
        assertFalse("least recently used artifact must be evicted", second.exists())
        assertTrue(third.exists())
    }

    @Test
    fun aFreshArtifactLargerThanTheCapIsStillWritten() = runBlocking {
        val cache = cache(maxBytes = SMALL_CAP)
        val key = key(revision = 1)

        val file = cache.put(key, ByteArray(BYTES))

        assertTrue(file.exists())
        assertNotNull(cache.get(key))
    }

    @Test
    fun writesLeaveNoTemporaryFileBehind() = runBlocking {
        val cache = cache()
        val file = cache.put(key(revision = 1), ByteArray(BYTES))

        assertFalse(File(file.parentFile, file.name + ".part").exists())
    }

    private fun cache(maxBytes: Long = DerivedArtifactCache.DEFAULT_MAX_BYTES): DerivedArtifactCache =
        DerivedArtifactCache(
            dao = database.derivedArtifactDao(),
            root = root,
            maxBytes = maxBytes,
            clock = { now },
        )

    private fun key(revision: Long): ArtifactKey =
        ArtifactKey(PageId(PAGE), revision, FILTER, ArtifactKind.THUMBNAIL)

    private fun filterKey(filterHash: String): ArtifactKey =
        ArtifactKey(PageId(PAGE), 1, filterHash, ArtifactKind.THUMBNAIL)

    private suspend fun artifactRow(key: ArtifactKey) =
        database.derivedArtifactDao().find(key.pageId.value, key.revision, key.filterHash, key.kind.key)

    private companion object {
        const val PROJECT = "project"
        const val PAGE = "page"
        const val FILTER = "filter-hash"
        const val FILTER_ONE = "filter-one"
        const val FILTER_TWO = "filter-two"
        const val FILTER_THREE = "filter-three"
        const val BYTES = 40
        const val UNIT = 40
        const val CAP = 100L
        const val SMALL_CAP = 10L
    }
}
