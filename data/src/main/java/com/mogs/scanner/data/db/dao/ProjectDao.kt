package com.mogs.scanner.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mogs.scanner.data.db.entity.ProjectEntity

@Dao
interface ProjectDao {

    /** Inserts the project unless it already exists (the default project is created this way). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(project: ProjectEntity): Long

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun find(id: String): ProjectEntity?

    @Query("SELECT * FROM projects ORDER BY createdAt, id LIMIT 1")
    suspend fun first(): ProjectEntity?
}
