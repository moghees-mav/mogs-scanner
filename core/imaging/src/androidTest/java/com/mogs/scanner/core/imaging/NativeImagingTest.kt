package com.mogs.scanner.core.imaging

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun openCvVersionIsReportedByTheLinkedLibrary() {
        val version = NativeImaging.nativeOpenCvVersion()

        // The linked library must be the version the build script pins; a mismatch means the
        // packaged .so is stale or built against a different OpenCV.
        assertEquals(NativeImaging.OPENCV_VERSION, version)
        assertTrue(
            "expected an OpenCV 4.x version string, got '$version'",
            version.startsWith("4."),
        )
    }

    @Test
    fun smokeBufferUsesRealNumberOfChannels() {
        val baseline = NativeImaging.nativeLiveBufferCount()

        // A real cv::Mat of 2x3x3 is 18 bytes; the stand-in buffer is gone.
        assertEquals(18, NativeImaging.nativeSmokeBuffer(width = 2, height = 3, channels = 3))
        assertEquals(baseline, NativeImaging.nativeLiveBufferCount())
    }
}
