package com.mogs.scanner.data.repo

import com.mogs.scanner.core.model.Page
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageQueries
import com.mogs.scanner.core.model.Project
import com.mogs.scanner.core.model.ProjectId
import com.mogs.scanner.data.db.dao.PageDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Read half of the Room repository (T-06). */
internal class RoomPageReader(
    private val pageDao: PageDao,
    private val mapper: PageMapper,
) : PageQueries {

    override fun observePages(projectId: ProjectId): Flow<List<Page>> =
        pageDao.observeByProject(projectId.value).map { rows -> rows.map { mapper.toPage(it) } }

    override fun observePage(pageId: PageId): Flow<Page?> =
        pageDao.observeById(pageId.value).map { row -> row?.let { mapper.toPage(it) } }

    override fun observePageCount(projectId: ProjectId): Flow<Int> =
        pageDao.observeCount(projectId.value)

    override suspend fun pages(projectId: ProjectId): List<Page> =
        pageDao.listByProject(projectId.value).map { mapper.toPage(it) }

    override suspend fun getPage(pageId: PageId): Page? =
        pageDao.find(pageId.value)?.let { mapper.toPage(it) }
}
