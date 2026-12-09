package com.mogs.scanner.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import com.mogs.scanner.data.db.entity.PageEntity
import kotlinx.coroutines.flow.Flow

/** Read side of the `pages` table (T-06). Writes live in [PageWriteDao]. */
@Dao
interface PageDao {

    @Query("SELECT * FROM pages WHERE id = :id")
    suspend fun find(id: String): PageEntity?

    @Query("SELECT * FROM pages WHERE id = :id")
    fun observeById(id: String): Flow<PageEntity?>

    @Query("SELECT * FROM pages WHERE projectId = :projectId ORDER BY orderIndex, id")
    fun observeByProject(projectId: String): Flow<List<PageEntity>>

    @Query("SELECT * FROM pages WHERE projectId = :projectId ORDER BY orderIndex, id")
    suspend fun listByProject(projectId: String): List<PageEntity>

    @Query("SELECT COUNT(*) FROM pages WHERE projectId = :projectId")
    fun observeCount(projectId: String): Flow<Int>

    @Query("SELECT COALESCE(MAX(orderIndex), -1) + 1 FROM pages WHERE projectId = :projectId")
    suspend fun nextOrderIndex(projectId: String): Int

    @Query("SELECT id FROM pages WHERE projectId = :projectId ORDER BY orderIndex, id")
    suspend fun idsByProject(projectId: String): List<String>

    @Query("SELECT * FROM pages ORDER BY projectId, orderIndex, id")
    suspend fun all(): List<PageEntity>
}
