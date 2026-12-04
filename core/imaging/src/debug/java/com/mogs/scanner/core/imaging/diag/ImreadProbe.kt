package com.mogs.scanner.core.imaging.diag

/**
 * Debug-only probe over `cv::imread`, used by the T-05 instrumented EXIF-consistency test.
 *
 * Why this exists: the capture pipeline stores the JPEG exactly as the camera produced it and
 * relies on `cv::imread` applying the EXIF orientation tag, so the stored file's
 * `ExifOrientation` + `CoordinateMapper` must agree with what OpenCV actually returns. If they
 * disagree, every page's contour would be wrong, so the test must be able to ask OpenCV directly.
 *
 * The native half is compiled only when `MOGS_BUILD_DIAGNOSTIC_JNI=ON`, which
 * `core/imaging/build.gradle.kts` sets for the debug variant only, and this class lives in
 * `src/debug`, so release builds carry neither.
 */
object ImreadProbe {

    init {
        System.loadLibrary("mogs_imaging")
    }

    /**
     * Decodes [path] with `cv::imread(IMREAD_COLOR)` and returns
     *
     * `[width, height, channels, then 9 cell means x 3 channels (B, G, R)]`
     *
     * where the 9 cells are a 3x3 grid of the decoded image in row-major order. The cell means are
     * what let the test tell "the image was rotated" from "the dimensions happen to match".
     */
    external fun nativeProbe(path: String): IntArray
}
