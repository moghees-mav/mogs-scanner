package com.mogs.scanner

import com.mogs.scanner.core.model.PageAutosave
import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.data.cache.DerivedArtifactCache
import com.mogs.scanner.data.startup.PageStorageStartup
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * The app shell's read access to the Hilt-provided storage graph.
 *
 * `:feature:camera` and `:feature:pages` depend on the `:core:model` interface only; `:app` is the
 * one place that knows Hilt and wires the implementation (T-06, ADR 008 section 9).
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface StorageEntryPoint {
    fun pageRepository(): PageRepository

    fun pageAutosave(): PageAutosave

    fun pageStorageStartup(): PageStorageStartup

    fun derivedArtifactCache(): DerivedArtifactCache
}
