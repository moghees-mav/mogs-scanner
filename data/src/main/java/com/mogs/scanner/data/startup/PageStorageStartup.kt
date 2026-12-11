package com.mogs.scanner.data.startup

import com.mogs.scanner.core.model.PageRepository
import com.mogs.scanner.data.di.ApplicationScope
import com.mogs.scanner.data.repo.PageFileOps
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * First-launch and startup storage work (T-06):
 * 1. make sure the default project exists, then
 * 2. sweep orphan files and flag pages whose original JPEG is missing (ADR 008 section 6.3).
 *
 * It runs on the application scope, so it neither blocks `Application.onCreate` nor depends on a
 * screen. [awaitReady] is how a caller that needs a settled store (tests, a future import flow)
 * waits for the sweep to finish; normal UI reads simply observe Room and do not need it. The sweep
 * deleting a capture that has no row yet is only possible while it is still running, which is why
 * the seed path waits instead of racing it.
 */
@Singleton
class PageStorageStartup @Inject constructor(
    private val repository: PageRepository,
    private val fileOps: PageFileOps,
    @ApplicationScope private val scope: CoroutineScope,
) {

    private val ready = CompletableDeferred<Unit>()

    fun start() {
        scope.launch {
            try {
                repository.ensureDefaultProject()
                repository.sweepOrphans()
                // Import temp files are not user data; a killed import must not leave them.
                fileOps.clearImportTemp()
            } finally {
                ready.complete(Unit)
            }
        }
    }

    /** Suspends until the default project exists and the startup sweep has finished. */
    suspend fun awaitReady() {
        ready.await()
    }
}
