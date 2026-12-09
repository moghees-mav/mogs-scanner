package com.mogs.scanner.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mogs.scanner.data.db.entity.DerivedArtifactEntity

@Dao
interface DerivedArtifactDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(artifact: DerivedArtifactEntity)

    @Query(
        "SELECT * FROM derived_artifacts WHERE pageId = :pageId AND revision = :revision " +
            "AND filterHash = :filterHash AND kind = :kind",
    )
    suspend fun find(pageId: String, revision: Long, filterHash: String, kind: String): DerivedArtifactEntity?

    @Query(
        "UPDATE derived_artifacts SET lastUsedAt = :lastUsedAt WHERE pageId = :pageId " +
            "AND revision = :revision AND filterHash = :filterHash AND kind = :kind",
    )
    suspend fun touch(pageId: String, revision: Long, filterHash: String, kind: String, lastUsedAt: Long)

    @Query(
        "DELETE FROM derived_artifacts WHERE pageId = :pageId AND revision = :revision " +
            "AND filterHash = :filterHash AND kind = :kind",
    )
    suspend fun delete(pageId: String, revision: Long, filterHash: String, kind: String)

    @Query("SELECT * FROM derived_artifacts WHERE pageId = :pageId AND revision < :revision")
    suspend fun olderRevisions(pageId: String, revision: Long): List<DerivedArtifactEntity>

    @Query("DELETE FROM derived_artifacts WHERE pageId = :pageId AND revision < :revision")
    suspend fun deleteOlderRevisions(pageId: String, revision: Long)

    @Query("SELECT * FROM derived_artifacts ORDER BY lastUsedAt, pageId, revision, filterHash, kind")
    suspend fun all(): List<DerivedArtifactEntity>

    @Query("SELECT COALESCE(SUM(bytes), 0) FROM derived_artifacts")
    suspend fun totalBytes(): Long

    @Query("DELETE FROM derived_artifacts")
    suspend fun deleteAll()
}
