package com.mogs.scanner.core.imaging

import android.graphics.PointF
import com.mogs.scanner.core.model.PageContour

// Native wire values. They are named here rather than inline so the Kotlin enums and the JNI
// switch statements cannot drift, and so detekt does not treat them as magic numbers.
private const val NATIVE_ASPECT_AUTO = 0
private const val NATIVE_ASPECT_A4 = 1
private const val NATIVE_ASPECT_LETTER = 2
private const val NATIVE_ASPECT_A5 = 3
private const val NATIVE_ASPECT_ORIGINAL = 4
private const val NATIVE_INTER_LINEAR = 1
private const val NATIVE_INTER_CUBIC = 2
private const val NATIVE_EDGE_TOP = 0
private const val NATIVE_EDGE_BOTTOM = 1
private const val NATIVE_EDGE_LEFT = 2
private const val NATIVE_EDGE_RIGHT = 3

/** Output aspect override (spec 3.1). Values must match `mogs::dewarp::Aspect`. */
enum class DewarpAspect(val nativeValue: Int) {
    AUTO(NATIVE_ASPECT_AUTO),
    A4(NATIVE_ASPECT_A4),
    LETTER(NATIVE_ASPECT_LETTER),
    A5(NATIVE_ASPECT_A5),
    ORIGINAL(NATIVE_ASPECT_ORIGINAL),
}

/** Remap interpolation. Values are the OpenCV flags used natively. */
enum class DewarpInterpolation(val nativeValue: Int) {
    LINEAR(NATIVE_INTER_LINEAR),
    CUBIC(NATIVE_INTER_CUBIC),
}

/** Boundary curves exposed for tests and the upcoming preview. */
enum class ContourEdge(val nativeValue: Int) {
    TOP(NATIVE_EDGE_TOP),
    BOTTOM(NATIVE_EDGE_BOTTOM),
    LEFT(NATIVE_EDGE_LEFT),
    RIGHT(NATIVE_EDGE_RIGHT),
}

/**
 * One native dewarp map plus its output size.
 *
 * The native handle owns only the precomputed curves and arc-length tables (kilobytes); the
 * source and destination images are owned by the native strip renderer for the duration of one
 * call. [close] is idempotent.
 */
class DewarpSession internal constructor(
    initialHandle: Long,
    val outputWidth: Int,
    val outputHeight: Int,
) : AutoCloseable {
    @Volatile private var handle: Long = initialHandle

    private fun liveHandle(): Long {
        val current = handle
        check(current != 0L) { "dewarp session is closed" }
        return current
    }

    /** Arc-length parameterized boundary sample in image pixels, flattened x,y pairs. */
    fun sampleBoundary(edge: ContourEdge, count: Int): FloatArray =
        NativeDewarp.nativeSampleBoundary(liveHandle(), edge.nativeValue, count)

    /** Coons map sampled on a `columns x rows` grid of (u, v), flattened x,y image pixels. */
    fun sampleMap(columns: Int, rows: Int): FloatArray =
        NativeDewarp.nativeSampleMap(liveHandle(), columns, rows)

    /**
     * Minimum coarse-cell area divided by the mean (ADR 005 amendment C1).
     *
     * The map constructor already rejects non-positive cells, so this is a near-degeneracy warning
     * signal for the editor (T-07); it is in `(0, 1]` for a valid map.
     */
    fun minCellAreaRatio(): Double = NativeDewarp.nativeMinCellAreaRatio(liveHandle())

    /**
     * Per-pixel bilinear-mesh vs exact-map error: `[max, p99.9]` in source px (amendment B1).
     *
     * Instrumented-test diagnostic; it evaluates the exact map at every output pixel, so it is
     * deliberately not on any UI path.
     */
    fun meshInterpolationError(): DoubleArray =
        NativeDewarp.nativeMeshInterpolationError(liveHandle())

    /**
     * Remap [sourcePath] into the flattened page and write PNG to [destinationPath].
     *
     * Pixels stay native: the paths go to `cv::imread`/`cv::imwrite`, never through JNI arrays.
     */
    fun dewarpFile(
        sourcePath: String,
        destinationPath: String,
        interpolation: DewarpInterpolation = DewarpInterpolation.LINEAR,
        stripRows: Int = DEFAULT_STRIP_ROWS,
    ) {
        NativeDewarp.nativeDewarpFile(
            liveHandle(),
            sourcePath,
            destinationPath,
            interpolation.nativeValue,
            stripRows,
        )
    }

    override fun close() {
        val current = synchronized(this) {
            val previous = handle
            handle = 0L
            previous
        }
        if (current != 0L) {
            NativeDewarp.nativeFreeDewarp(current)
        }
    }

    companion object {
        const val DEFAULT_STRIP_ROWS = 256
    }
}

/** Entry point for the T-04 dewarp engine. */
object DewarpEngine {
    /**
     * Build a map for [contour] over an image of [imageWidth] x [imageHeight].
     *
     * Throws [IllegalArgumentException] for a rejected contour or output size.
     */
    fun create(
        contour: PageContour,
        imageWidth: Int,
        imageHeight: Int,
        aspect: DewarpAspect = DewarpAspect.AUTO,
        targetDpi: Int = 0,
    ): DewarpSession {
        require(imageWidth >= 2 && imageHeight >= 2) {
            "image size ${imageWidth}x$imageHeight is too small"
        }
        val handle = NativeDewarp.nativeCreate(
            imageWidth,
            imageHeight,
            flatten(contour.top),
            flatten(contour.bottom),
            contour.left?.let(::flatten),
            contour.right?.let(::flatten),
            aspect.nativeValue,
            targetDpi,
        )
        check(handle != 0L) { "native dewarp session creation failed" }
        val size = NativeDewarp.nativeOutputSize(handle)
        return DewarpSession(handle, size[0], size[1])
    }

    private fun flatten(points: List<PointF>): FloatArray {
        val values = FloatArray(points.size * 2)
        points.forEachIndexed { index, point ->
            values[index * 2] = point.x
            values[index * 2 + 1] = point.y
        }
        return values
    }
}
