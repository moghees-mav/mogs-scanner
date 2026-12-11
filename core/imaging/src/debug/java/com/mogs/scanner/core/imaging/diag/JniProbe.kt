package com.mogs.scanner.core.imaging.diag

/** Debug-only native probes for T-07a tests; absent from release builds (both halves). */
object JniProbe {
    init {
        System.loadLibrary("mogs_imaging")
    }

    /** Returns the Java class name of the exception that is still pending after the guard probe. */
    external fun nativeExceptionGuardProbe(): String?

    /** Writes a low-entropy, 1-channel JPEG with exactly [width] x [height] pixels. */
    external fun nativeWriteSyntheticJpeg(path: String, width: Int, height: Int)
}
