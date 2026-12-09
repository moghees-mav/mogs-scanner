package com.mogs.scanner.data.repo

import androidx.room.withTransaction
import com.mogs.scanner.core.model.FilterSpec
import com.mogs.scanner.core.model.Page
import com.mogs.scanner.core.model.PageContour
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.PageMutations
import com.mogs.scanner.core.model.Project
import com.mogs.scanner.core.model.ProjectId
import com.mogs.scanner.data.db.MogsDatabase
import com.mogs.scanner.data.db.dao.PageDao
import com.mogs.scanner.data.db.dao.PageWriteDao
import com.mogs.scanner.data.db.dao.ProjectDao
import com.mogs.scanner.data.db.entity.PageEntity
import com.mogs.scanner.data.db.entity.ProjectEntity
import com.mogs.scanner.data.json.ContourJson
import com.mogs.scanner.data.json.FilterSpecJson
import com.mogs.scanner.data.json.toContourDto
import java.io.File
import java.util.UUID

/**
 * Write half of the Room repository (T-06). Every multi-row mutation is one transaction; the
 * revision decision and its write are always in the same transaction (ADR 008 section 5), and file
 * work happens outside transactions through [PageFileOps].
 */
internal class RoomPageWriter(
    private val database: MogsDatabase,
    private val projectDao: ProjectDao,
    private val pageDao: PageDao,
    private val writeDao: PageWriteDao,
    private val fileOps: PageFileOps,
    private val pagesRoot: File,
    private val clock: () -> Long,
    private val mapper: PageMapper,
) : PageMutations {

    override suspend fun ensureDefaultProject(): Project {
        projectDao.insert(ProjectEntity(DEFAULT_PROJECT_ID.value, DEFAULT_PROJECT_NAME, clock()))
        val entity = requireNotNull(projectDao.find(DEFAULT_PROJECT_ID.value)) {
            "the default project could not be created"
        }
        return Project(
            id = ProjectId(entity.id),
            name = entity.name,
            createdAt = entity.createdAt,
        )
    }

    override suspend fun addPage(
        projectId: ProjectId,
        originalPath: String,
        exifRotation: Int,
    ): Page {
        require(exifRotation % ROTATION_STEP_DEGREES == 0) {
            "exif rotation must be a multiple of $ROTATION_STEP_DEGREES degrees, got $exifRotation"
        }
        val pageId = pageIdFor(originalPath)
        val now = clock()
        val entity = database.withTransaction {
            requireNotNull(projectDao.find(projectId.value)) {
                "project ${projectId.value} does not exist"
            }
            val page = PageEntity(
                id = pageId,
                projectId = projectId.value,
                originalPath = originalPath,
                contourJson = ContourJson.encode(ContourJson.default()),
                filterSpecJson = FilterSpecJson.encode(FilterSpec.DEFAULT),
                rotation = exifRotation,
                orderIndex = pageDao.nextOrderIndex(projectId.value),
                revision = INITIAL_REVISION,
                createdAt = now,
            )
            writeDao.insert(page)
            page
        }
        return mapper.toPage(entity)
    }

    override suspend fun updateContour(pageId: PageId, contour: PageContour) {
        val encoded = ContourJson.encode(contour.toContourDto())
        database.withTransaction {
            val current = pageDao.find(pageId.value) ?: return@withTransaction
            val revision = RevisionPolicy.nextRevision(
                current = PageContent(current.contourJson, current.filterSpecJson, current.rotation),
                updated = PageContent(encoded, current.filterSpecJson, current.rotation),
                currentRevision = current.revision,
            )
            writeDao.updateContourJson(current.id, encoded, revision)
        }
    }

    override suspend fun updateFilterSpec(pageId: PageId, filterSpec: FilterSpec) {
        val encoded = FilterSpecJson.encode(filterSpec)
        database.withTransaction {
            val current = pageDao.find(pageId.value) ?: return@withTransaction
            val revision = RevisionPolicy.nextRevision(
                current = PageContent(current.contourJson, current.filterSpecJson, current.rotation),
                updated = PageContent(current.contourJson, encoded, current.rotation),
                currentRevision = current.revision,
            )
            writeDao.updateFilterSpecJson(current.id, encoded, revision)
        }
    }

    override suspend fun updateRotation(pageId: PageId, rotation: Int) {
        require(rotation % ROTATION_STEP_DEGREES == 0) {
            "rotation must be a multiple of $ROTATION_STEP_DEGREES degrees, got $rotation"
        }
        database.withTransaction {
            val current = pageDao.find(pageId.value) ?: return@withTransaction
            val revision = RevisionPolicy.nextRevision(
                current = PageContent(current.contourJson, current.filterSpecJson, current.rotation),
                updated = PageContent(current.contourJson, current.filterSpecJson, rotation),
                currentRevision = current.revision,
            )
            writeDao.updateRotation(current.id, rotation, revision)
        }
    }

    override suspend fun deletePage(pageId: PageId) {
        val deleted = database.withTransaction {
            val row = pageDao.find(pageId.value)
            if (row != null) {
                writeDao.delete(pageId.value)
            }
            row
        } ?: return
        fileOps.deletePageDirectory(deleted.originalPath)
        fileOps.deleteDerivedDirectory(deleted.id)
    }

    override suspend fun reorder(projectId: ProjectId, orderedPageIds: List<PageId>) {
        val ids = orderedPageIds.map { it.value }
        require(ids.size == ids.distinct().size) { "reorder contains duplicate page ids" }
        database.withTransaction {
            val currentIds = pageDao.idsByProject(projectId.value)
            require(currentIds.size == ids.size && currentIds.toSet() == ids.toSet()) {
                "reorder must cover exactly the project's pages"
            }
            ids.forEachIndexed { index, id -> writeDao.updateOrderIndex(id, index) }
        }
    }

    override suspend fun sweepOrphans() {
        val rows = pageDao.all()
        val knownPaths = rows.map { File(it.originalPath).absolutePath }.toSet()
        fileOps.listPageFiles().forEach { file ->
            if (file.absolutePath !in knownPaths) {
                fileOps.deleteFile(file)
            }
        }
        fileOps.pruneEmptyPageDirectories()
        rows.forEach { row ->
            val missing = !fileOps.exists(row.originalPath)
            if (missing != row.originalMissing) {
                writeDao.markOriginalMissing(row.id, missing)
            }
        }
    }

    /**
     * The T-05 capture directory is the page identity when the path is exactly
     * `pages/<name>/original.jpg`; any other path gets a fresh id.
     */
    private fun pageIdFor(originalPath: String): String {
        val parent = File(originalPath).absoluteFile.parentFile ?: return UUID.randomUUID().toString()
        val isCaptureLayout = parent.parentFile == pagesRoot.absoluteFile && parent.name.isNotBlank()
        return if (isCaptureLayout) parent.name else UUID.randomUUID().toString()
    }

    companion object {
        /** Stable id of the project created on first launch. */
        val DEFAULT_PROJECT_ID: ProjectId = ProjectId("default")

        const val DEFAULT_PROJECT_NAME: String = "My scans"

        private const val INITIAL_REVISION = 1L
        private const val ROTATION_STEP_DEGREES = 90
    }
}
