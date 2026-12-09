package com.mogs.scanner.core.model

/** A project: one container of ordered pages (spec 2.5). */
data class Project(
    val id: ProjectId,
    val name: String,
    val createdAt: Long,
)

/**
 * One captured page and its editable state.
 *
 * [contour] is normalized to [0,1] over the EXIF-corrected original (spec 2.4). [rotation] is the
 * clockwise rotation applied to the page for display/export, in degrees; a new page starts at its
 * capture EXIF rotation. [revision] identifies the content (contour, filter, rotation) and is what
 * derived artifacts are keyed by; it is bumped only by a real content change.
 *
 * [contourNeedsReview] is set when the stored contour JSON was corrupt and the default contour was
 * substituted on read (the corrupt text is left in the row until a real edit replaces it).
 * [originalMissing] is set by the startup orphan sweep when the JPEG is gone; the row is kept.
 */
data class Page(
    val id: PageId,
    val projectId: ProjectId,
    val originalPath: String,
    val contour: PageContour,
    val rotation: Int,
    val orderIndex: Int,
    val revision: Long,
    val createdAt: Long,
    val filterSpec: FilterSpec = FilterSpec.DEFAULT,
    val contourNeedsReview: Boolean = false,
    val originalMissing: Boolean = false,
) {
    init {
        require(rotation % FULL_TURN_DEGREES == 0) {
            "rotation must be a multiple of $FULL_TURN_DEGREES degrees, got $rotation"
        }
        require(revision >= 1) { "revision starts at 1, got $revision" }
        require(orderIndex >= 0) { "orderIndex starts at 0, got $orderIndex" }
    }

    private companion object {
        const val FULL_TURN_DEGREES = 90
    }
}
