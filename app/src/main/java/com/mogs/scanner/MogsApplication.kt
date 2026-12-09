package com.mogs.scanner

import android.app.Application
import com.mogs.scanner.data.startup.PageStorageStartup
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Application entry point. The Hilt dependency graph is created here (spec 2.2: Hilt for DI),
 * and it is app-scoped so that process-wide singletons never hold an Activity reference
 * (AGENT_RULES 7).
 *
 * T-06: startup storage work (default project, orphan sweep) runs on the application scope from
 * here, never on the main thread and never tied to a screen.
 */
@HiltAndroidApp
class MogsApplication : Application() {

    @Inject
    lateinit var storageStartup: PageStorageStartup

    override fun onCreate() {
        super.onCreate()
        storageStartup.start()
    }
}
