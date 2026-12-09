package com.mogs.scanner.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import com.mogs.scanner.data.db.dao.DerivedArtifactDao
import com.mogs.scanner.data.db.dao.PageDao
import com.mogs.scanner.data.db.dao.PageWriteDao
import com.mogs.scanner.data.db.dao.ProjectDao
import com.mogs.scanner.data.db.entity.DerivedArtifactEntity
import com.mogs.scanner.data.db.entity.PageEntity
import com.mogs.scanner.data.db.entity.ProjectEntity

/**
 * The app database, version 1 (ADR 008 section 3).
 *
 * `exportSchema = true` and the committed `data/schemas/` directory are the migration contract.
 * There is deliberately no `fallbackToDestructiveMigration()` anywhere: a future schema change must
 * ship a `Migration`, or opening the database fails instead of deleting the user's pages.
 */
@Database(
    entities = [ProjectEntity::class, PageEntity::class, DerivedArtifactEntity::class],
    version = MogsDatabase.VERSION,
    exportSchema = true,
)
abstract class MogsDatabase : RoomDatabase() {

    abstract fun projectDao(): ProjectDao

    abstract fun pageDao(): PageDao

    abstract fun pageWriteDao(): PageWriteDao

    abstract fun derivedArtifactDao(): DerivedArtifactDao

    companion object {
        const val NAME: String = "mogs.db"
        const val VERSION: Int = 1
    }
}
