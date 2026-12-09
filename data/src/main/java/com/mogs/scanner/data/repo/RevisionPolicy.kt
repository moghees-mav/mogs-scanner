package com.mogs.scanner.data.repo

/** The page content that a revision identifies (ADR 008 section 5). */
data class PageContent(
    val contourJson: String,
    val filterSpecJson: String,
    val rotation: Int,
)

/** Revision rule: a content change bumps, an identical write does not. */
object RevisionPolicy {
    fun nextRevision(current: PageContent, updated: PageContent, currentRevision: Long): Long =
        if (current == updated) currentRevision else currentRevision + 1
}
