package com.mogs.scanner.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mogs.scanner.data.db.entity.PageEntity

/** Write side of the `pages` table (T-06). Reads live in [PageDao]. */
@Dao
interface PageWriteDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(page: PageEntity)

    @Query("UPDATE pages SET contourJson = :json, contourNeedsReview = 0, revision = :revision WHERE id = :id")
    suspend fun updateContourJson(id: String, json: String, revision: Long)

    @Query("UPDATE pages SET filterSpecJson = :json, revision = :revision WHERE id = :id")
    suspend fun updateFilterSpecJson(id: String, json: String, revision: Long)

    @Query("UPDATE pages SET rotation = :rotation, revision = :revision WHERE id = :id")
    suspend fun updateRotation(id: String, rotation: Int, revision: Long)

    @Query("UPDATE pages SET contourNeedsReview = 1 WHERE id = :id")
    suspend fun markContourNeedsReview(id: String)

    @Query("UPDATE pages SET originalMissing = :missing WHERE id = :id")
    suspend fun markOriginalMissing(id: String, missing: Boolean)

    @Query("DELETE FROM pages WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE pages SET orderIndex = :orderIndex WHERE id = :id")
    suspend fun updateOrderIndex(id: String, orderIndex: Int)
}
