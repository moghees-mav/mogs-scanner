package com.mogs.scanner.core.model

/** Stable identity of a project (spec 2.5). Persisted as its [value]. */
@JvmInline
value class ProjectId(val value: String) {
    init {
        require(value.isNotBlank()) { "project id must not be blank" }
    }
}

/** Stable identity of a page (spec 2.5). Persisted as its [value]. */
@JvmInline
value class PageId(val value: String) {
    init {
        require(value.isNotBlank()) { "page id must not be blank" }
    }
}
