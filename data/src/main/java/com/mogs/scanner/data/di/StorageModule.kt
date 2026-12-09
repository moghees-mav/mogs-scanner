package com.mogs.scanner.data.di

import android.content.Context
import androidx.room.Room
import com.mogs.scanner.core.model.PageAutosave
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.data.cache.DerivedArtifactCache
import com.mogs.scanner.data.db.MogsDatabase
import com.mogs.scanner.data.db.dao.DerivedArtifactDao
import com.mogs.scanner.data.db.dao.PageDao
import com.mogs.scanner.data.db.dao.PageWriteDao
import com.mogs.scanner.data.db.dao.ProjectDao
import com.mogs.scanner.data.repo.LocalPageFileOps
import com.mogs.scanner.data.repo.PageFileOps
import com.mogs.scanner.data.repo.roomPageRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Hilt wiring for page storage (T-06, ADR 008 section 9). All of it is application-scoped; the
 * database is opened lazily by Room on first use.
 */
@Module
@InstallIn(SingletonComponent::class)
object StorageModule {

    /** Page captures: `filesDir/pages` (T-05's layout). */
    const val PAGES_DIR_NAME: String = "pages"

    /** Derived artifacts: `cacheDir/derived`. */
    const val DERIVED_DIR_NAME: String = "derived"

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): MogsDatabase =
        Room.databaseBuilder(context, MogsDatabase::class.java, MogsDatabase.NAME).build()

    @Provides
    fun projectDao(database: MogsDatabase): ProjectDao = database.projectDao()

    @Provides
    fun pageDao(database: MogsDatabase): PageDao = database.pageDao()

    @Provides
    fun pageWriteDao(database: MogsDatabase): PageWriteDao = database.pageWriteDao()

    @Provides
    fun derivedArtifactDao(database: MogsDatabase): DerivedArtifactDao = database.derivedArtifactDao()

    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun pageFileOps(@ApplicationContext context: Context): PageFileOps = LocalPageFileOps(
        pagesRoot = pagesRoot(context),
        derivedRoot = File(context.cacheDir, DERIVED_DIR_NAME),
    )

    @Provides
    @Singleton
    fun pageRepository(
        database: MogsDatabase,
        projectDao: ProjectDao,
        pageDao: PageDao,
        pageWriteDao: PageWriteDao,
        fileOps: PageFileOps,
        @ApplicationContext context: Context,
    ): PageRepository = roomPageRepository(
        database = database,
        projectDao = projectDao,
        pageDao = pageDao,
        pageWriteDao = pageWriteDao,
        fileOps = fileOps,
        pagesRoot = pagesRoot(context),
    )

    @Provides
    @Singleton
    fun derivedArtifactCache(
        dao: DerivedArtifactDao,
        @ApplicationContext context: Context,
    ): DerivedArtifactCache = DerivedArtifactCache(
        dao = dao,
        root = File(context.cacheDir, DERIVED_DIR_NAME),
    )

    @Provides
    @Singleton
    fun pageAutosave(
        repository: PageRepository,
        @ApplicationScope scope: CoroutineScope,
    ): PageAutosave = PageAutosave(repository, scope)

    private fun pagesRoot(context: Context): File = File(context.filesDir, PAGES_DIR_NAME)
}
