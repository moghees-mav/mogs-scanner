package com.mogs.scanner.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mogs.scanner.data.db.dao.PageDao
import com.mogs.scanner.data.db.dao.PageWriteDao
import com.mogs.scanner.data.db.entity.DerivedArtifactEntity
import com.mogs.scanner.data.db.entity.PageEntity
import com.mogs.scanner.data.db.entity.ProjectEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** DAO behaviour against an in-memory database (T-06 instrumented tests). */
@RunWith(AndroidJUnit4::class)
class PageDaoTest {

    private lateinit var database: MogsDatabase
    private lateinit var pageDao: PageDao
    private lateinit var writeDao: PageWriteDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MogsDatabase::class.java).build()
        pageDao = database.pageDao()
        writeDao = database.pageWriteDao()
        runBlocking { database.projectDao().insert(ProjectEntity(PROJECT, "Project", 1)) }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun pagesAreOrderedByOrderIndexAndCountIsLive() = runBlocking {
        writeDao.insert(page("second", orderIndex = 1))
        writeDao.insert(page("first", orderIndex = 0))

        val ordered = pageDao.observeByProject(PROJECT).first()
        val count = pageDao.observeCount(PROJECT).first()

        assertEquals(listOf("first", "second"), ordered.map { it.id })
        assertEquals(2, count)
    }

    @Test
    fun nextOrderIndexIsZeroForAnEmptyProjectAndMaxPlusOneOtherwise() = runBlocking {
        assertEquals(0, pageDao.nextOrderIndex(PROJECT))

        writeDao.insert(page("a", orderIndex = 0))
        writeDao.insert(page("b", orderIndex = 1))

        assertEquals(2, pageDao.nextOrderIndex(PROJECT))
    }

    @Test
    fun contentUpdatesWriteTheRevisionAndTheFlags() = runBlocking {
        writeDao.insert(page("a", orderIndex = 0))

        writeDao.updateContourJson("a", "contour", 2)
        writeDao.markContourNeedsReview("a")
        writeDao.markOriginalMissing("a", true)

        val updated = pageDao.find("a")
        assertEquals("contour", updated?.contourJson)
        assertEquals(2L, updated?.revision)
        assertEquals(true, updated?.contourNeedsReview)
        assertEquals(true, updated?.originalMissing)

        writeDao.markOriginalMissing("a", false)
        assertEquals(false, pageDao.find("a")?.originalMissing)
    }

    @Test
    fun deletingAPageCascadesToItsArtifacts() = runBlocking {
        writeDao.insert(page("a", orderIndex = 0))
        database.derivedArtifactDao().upsert(
            DerivedArtifactEntity("a", 1, "filter", "thumbnail", "/tmp/a", 4, 10),
        )

        writeDao.delete("a")

        assertNull(pageDao.find("a"))
        assertNull(database.derivedArtifactDao().find("a", 1, "filter", "thumbnail"))
    }

    private fun page(id: String, orderIndex: Int): PageEntity = PageEntity(
        id = id,
        projectId = PROJECT,
        originalPath = "/pages/$id/original.jpg",
        contourJson = "{}",
        filterSpecJson = "{}",
        rotation = 0,
        orderIndex = orderIndex,
        revision = 1,
        createdAt = 1,
    )

    private companion object {
        const val PROJECT = "project"
    }
}
