package com.mogs.scanner.core.imaging

/**
 * Narrow JNI surface for the T-04 dewarp. Pixels never cross JNI: handles are `long`, contours are
 * small `FloatArray`s, and page images are exchanged as file paths (see [DewarpSession]).
 */
internal object NativeDewarp {
    init {
        System.loadLibrary("mogs_imaging")
    }

    external fun nativeCreate(
        imageWidth: Int,
        imageHeight: Int,
        top: FloatArray,
        bottom: FloatArray,
        left: FloatArray?,
        right: FloatArray?,
        aspect: Int,
        targetDpi: Int,
    ): Long

    external fun nativeFreeDewarp(handle: Long)

    external fun nativeOutputSize(handle: Long): IntArray

    external fun nativeSampleBoundary(handle: Long, edge: Int, count: Int): FloatArray

    external fun nativeSampleMap(handle: Long, columns: Int, rows: Int): FloatArray

    external fun nativeDewarpFile(
        handle: Long,
        sourcePath: String,
        destinationPath: String,
        interpolation: Int,
        stripRows: Int,
    )
}
