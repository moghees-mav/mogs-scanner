package com.mogs.scanner.data.repo

import com.mogs.scanner.core.model.FilterSpec
import com.mogs.scanner.core.model.Page
import com.mogs.scanner.core.model.PageId
import com.mogs.scanner.core.model.ProjectId
import com.mogs.scanner.data.db.dao.PageDao
import com.mogs.scanner.data.db.dao.PageWriteDao
import com.mogs.scanner.data.db.entity.PageEntity
import com.mogs.scanner.data.json.ContourJson
import com.mogs.scanner.data.json.FilterSpecJson
import com.mogs.scanner.data.json.toPageContour

/**
 * Maps a row to the domain [Page], decoding the JSON and self-healing the `contourNeedsReview`
 * flag when the stored contour is corrupt (ADR 008 section 4.3). Shared by the read and write
 * repository halves so both read paths behave identically.
 */
internal class PageMapper(
    private val writeDao: PageWriteDao,
) {

    suspend fun toPage(entity: PageEntity): Page {
        val contour = ContourJson.decode(entity.contourJson)
        if (contour.needsReview && !entity.contourNeedsReview) {
            writeDao.markContourNeedsReview(entity.id)
        }
        return Page(
            id = PageId(entity.id),
            projectId = ProjectId(entity.projectId),
            originalPath = entity.originalPath,
            contour = contour.contour.toPageContour(),
            rotation = entity.rotation,
            orderIndex = entity.orderIndex,
            revision = entity.revision,
            createdAt = entity.createdAt,
            filterSpec = FilterSpecJson.decode(entity.filterSpecJson),
            contourNeedsReview = entity.contourNeedsReview || contour.needsReview,
            originalMissing = entity.originalMissing,
        )
    }
}
