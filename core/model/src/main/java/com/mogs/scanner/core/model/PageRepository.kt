package com.mogs.scanner.core.model

import kotlinx.coroutines.flow.Flow

/**
 * Read side of page storage (T-06): live streams and snapshots. Implementations are main-safe.
 *
 * This is a super-interface of [PageRepository] only so no single interface or class has to declare
 * every storage operation (detekt `TooManyFunctions` is fixed by design, not by configuration).
 */
interface PageQueries {

    /** The project's pages, ordered by [Page.orderIndex], as a live stream. */
    fun observePages(projectId: ProjectId): Flow<List<Page>>

    /** One page as a live stream, or `null` when it does not exist (yet/anymore). */
    fun observePage(pageId: PageId): Flow<Page?>

    /** The project's page count as a live stream. */
    fun observePageCount(projectId: ProjectId): Flow<Int>

    /** A snapshot of the project's pages, ordered by [Page.orderIndex]. */
    suspend fun pages(projectId: ProjectId): List<Page>

    /** A snapshot of one page, or `null` when it does not exist. */
    suspend fun getPage(pageId: PageId): Page?
}

/**
 * Write side of page storage (T-06). Every function is a `suspend` main-safe operation.
 *
 * Editing methods ([updateContour], [updateFilterSpec], [updateRotation]) are content changes: they
 * bump [Page.revision] when (and only when) the value actually changes, so derived artifacts keyed
 * by revision are invalidated exactly when the content changes.
 */
interface PageMutations {

    /**
     * Returns the application's default project, creating it on first use. Idempotent: concurrent
     * callers get the same project.
     */
    suspend fun ensureDefaultProject(): Project

    /**
     * Appends a newly captured page to [projectId]. The page id is the capture directory's name
     * when [originalPath] is `pages/<id>/original.jpg` under the app's page root, so the row and
     * the T-05 directory stay one identity. The new page starts at revision 1 with the default
     * contour, the default filter and [exifRotation] as its rotation.
     */
    suspend fun addPage(projectId: ProjectId, originalPath: String, exifRotation: Int): Page

    /** Stores an edited contour; bumps the revision only when it differs from the stored one. */
    suspend fun updateContour(pageId: PageId, contour: PageContour)

    /** Stores an edited filter spec; bumps the revision only when it differs. */
    suspend fun updateFilterSpec(pageId: PageId, filterSpec: FilterSpec)

    /** Stores an edited rotation (clockwise degrees, multiple of 90); bumps on change only. */
    suspend fun updateRotation(pageId: PageId, rotation: Int)

    /**
     * Deletes the page row first and its files afterwards (ADR 008 section 6.2). A file that
     * cannot be deleted is collected by the next [sweepOrphans].
     */
    suspend fun deletePage(pageId: PageId)

    /**
     * Atomically rewrites the project's order. [orderedPageIds] must be a permutation of exactly
     * the project's current page ids; otherwise nothing changes and an exception is thrown.
     */
    suspend fun reorder(projectId: ProjectId, orderedPageIds: List<PageId>)

    /**
     * Startup maintenance (ADR 008 section 6.3): deletes files under the page root that no row
     * refers to, and flags rows whose original file is missing without deleting them. Idempotent.
     */
    suspend fun sweepOrphans()
}

/**
 * Storage contract for projects and pages (spec 2.5, T-06).
 *
 * Implementations must be main-safe: every function is safe to call from the main thread, and the
 * returned [Flow]s emit on the caller's context while the database/file work happens off it.
 * `:feature:camera` and the future editor depend on this interface only, never on Room.
 */
interface PageRepository : PageQueries, PageMutations
