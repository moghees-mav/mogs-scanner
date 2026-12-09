package com.mogs.scanner.data.di

import javax.inject.Qualifier

/** The application-wide [kotlinx.coroutines.CoroutineScope] for work that outlives a screen. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
