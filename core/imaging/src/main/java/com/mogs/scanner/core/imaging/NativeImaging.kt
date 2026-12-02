package com.mogs.scanner.core.imaging

/**
 * Thin Kotlin wrapper over the native smoke surface.
 *
 * This is intentionally the only JNI entry point for T-02a. Real imaging calls arrive with
 * OpenCV in T-02b.
 */
object NativeImaging {
    init {
        System.loadLibrary("mogs_imaging")
    }

    external fun nativeAdd(lhs: Int, rhs: Int): Int

    /** Allocates a stand-in buffer in native code and returns its byte size. */
    external fun nativeSmokeBuffer(width: Int, height: Int, channels: Int): Int

    /** Number of live native buffers; used by the leak test. */
    external fun nativeLiveBufferCount(): Int
}
