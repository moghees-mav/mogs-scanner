package com.mogs.scanner.core.imaging

/**
 * Thin Kotlin wrapper over the native imaging surface.
 *
 * Kept deliberately narrow (AGENT_RULES: narrow JNI surface): pixels never cross JNI as
 * `ByteArray`, and `Mat` handles will travel as `long` once real imaging calls land in T-04.
 */
object NativeImaging {
    /** The OpenCV version this slice was built against, pinned in tools/build_opencv.py. */
    const val OPENCV_VERSION = "4.14.0"

    init {
        System.loadLibrary("mogs_imaging")
    }

    external fun nativeAdd(lhs: Int, rhs: Int): Int

    /** Allocates a native cv::Mat and returns its byte size. */
    external fun nativeSmokeBuffer(width: Int, height: Int, channels: Int): Int

    /** Number of live native Mat holders; used by the leak test. */
    external fun nativeLiveBufferCount(): Int

    /** Version string reported by the linked OpenCV library itself (not the header macro). */
    external fun nativeOpenCvVersion(): String

    /**
     * T-07a import: writes an upright, EXIF-free JPEG of at most [maxPixels] pixels.
     *
     * [reduced] is 1, 2, 4 or 8 and selects OpenCV's reduced JPEG decode (chosen by the caller
     * from the header-declared size). `cv::imread` applies EXIF orientation; the output has no
     * orientation tag.
     */
    external fun nativeNormalizeFile(
        sourcePath: String,
        destinationPath: String,
        maxPixels: Long,
        reduced: Int,
    )
}
