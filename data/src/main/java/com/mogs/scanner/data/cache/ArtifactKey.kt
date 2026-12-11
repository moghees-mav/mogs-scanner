package com.mogs.scanner.data.cache

import com.mogs.scanner.core.model.PageId

/** The kinds of derived artifact the app caches. `proxy` is the T-07a editor source. */
enum class ArtifactKind(val key: String) {
    THUMBNAIL("thumbnail"),
    PREVIEW("preview"),
    PROXY("proxy"),
}

/** Cache identity: `(pageId, revision, filterHash, kind)` (spec 2.5, ADR 008 section 7). */
data class ArtifactKey(
    val pageId: PageId,
    val revision: Long,
    val filterHash: String,
    val kind: ArtifactKind,
) {
    init {
        require(revision >= 1) { "revision starts at 1, got $revision" }
        require(filterHash.isNotBlank()) { "filterHash must not be blank" }
    }
}
