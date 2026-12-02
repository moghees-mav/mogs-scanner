package com.mogs.scanner.core.imaging

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeImagingTest {
    @Test
    fun nativeAddReturnsSum() {
        assertEquals(5, NativeImaging.nativeAdd(2, 3))
    }

    @Test
    fun smokeBufferIsReleasedBeforeReturning() {
        val baseline = NativeImaging.nativeLiveBufferCount()

        assertEquals(24, NativeImaging.nativeSmokeBuffer(width = 2, height = 3, channels = 4))
        assertEquals(baseline, NativeImaging.nativeLiveBufferCount())
    }
}
