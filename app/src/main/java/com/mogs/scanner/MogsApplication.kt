package com.mogs.scanner

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * Application entry point. The Hilt dependency graph is created here (spec 2.2: Hilt for DI),
 * and it is app-scoped so that process-wide singletons never hold an Activity reference
 * (AGENT_RULES 7).
 */
@HiltAndroidApp
class MogsApplication : Application()
