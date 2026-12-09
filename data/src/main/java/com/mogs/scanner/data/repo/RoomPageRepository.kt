package com.mogs.scanner.data.repo

import com.mogs.scanner.core.model.PageMutations
import com.mogs.scanner.core.model.PageQueries
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.data.db.MogsDatabase
import com.mogs.scanner.data.db.dao.PageDao
import com.mogs.scanner.data.db.dao.PageWriteDao
import com.mogs.scanner.data.db.dao.ProjectDao
import java.io.File

/**
 * The composed [PageRepository]: read and write halves are delegated to [RoomPageReader] and
 * [RoomPageWriter] (T-06, ADR 008 section 9). The class declares no storage functions itself, which
 * keeps each unit small and testable.
 */
class RoomPageRepository internal constructor(
    queries: PageQueries,
    mutations: PageMutations,
) : PageRepository, PageQueries by queries, PageMutations by mutations

/** Builds the Room-backed repository; the Hilt provider and the tests share this one wiring. */
fun roomPageRepository(
    database: MogsDatabase,
    projectDao: ProjectDao,
    pageDao: PageDao,
    pageWriteDao: PageWriteDao,
    fileOps: PageFileOps,
    pagesRoot: File,
    clock: () -> Long = System::currentTimeMillis,
): PageRepository {
    val mapper = PageMapper(pageWriteDao)
    return RoomPageRepository(
        queries = RoomPageReader(pageDao, mapper),
        mutations = RoomPageWriter(
            database = database,
            projectDao = projectDao,
            pageDao = pageDao,
            writeDao = pageWriteDao,
            fileOps = fileOps,
            pagesRoot = pagesRoot,
            clock = clock,
            mapper = mapper,
        ),
    )
}
