package com.mogs.scanner.feature.camera.capture

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.mogs.scanner.feature.camera.coords.RectD
import java.nio.ByteBuffer

/**
 * One analysis frame, reduced to what this slice may touch: the Y plane's bytes and its geometry.
 *
 * The buffer is a *view* of the `ImageProxy`'s memory and is only valid during the callback; the
 * proxy is closed as soon as the callback returns (spec 2.4).
 */
class YPlaneFrame(
    val width: Int,
    val height: Int,
    val crop: RectD,
    val rotationDegrees: Int,
    val rowStride: Int,
    val pixelStride: Int,
    val y: ByteBuffer,
) {
    /**
     * Mean luma over the crop, sampling every [SAMPLE_STEP]th pixel. Cheap enough for the preview
     * path, and it proves the plane's stride layout is read correctly; no pixel is copied.
     */
    fun meanLumaInCrop(): Double {
        val startY = crop.top.toInt().coerceIn(0, height - 1)
        val endY = crop.bottom.toInt().coerceIn(startY + 1, height)
        val startX = crop.left.toInt().coerceIn(0, width - 1)
        val endX = crop.right.toInt().coerceIn(startX + 1, width)
        var sum = 0L
        var count = 0
        val buffer = y.duplicate()
        var row = startY
        while (row < endY) {
            var col = startX
            while (col < endX) {
                val index = row * rowStride + col * pixelStride
                if (index < buffer.capacity()) {
                    sum += buffer.get(index).toInt() and UNSIGNED_BYTE_MASK
                    count++
                }
                col += SAMPLE_STEP
            }
            row += SAMPLE_STEP
        }
        return if (count == 0) 0.0 else sum.toDouble() / count
    }

    private companion object {
        const val SAMPLE_STEP = 64

        /** The mask that turns a signed `Byte` from the Y plane into its unsigned 0..255 value. */
        const val UNSIGNED_BYTE_MASK = 0xFF
    }
}

/**
 * The narrow seam over an `ImageProxy` that the analyzer actually needs.
 *
 * It exists so the close contract can be asserted on the JVM with a fake, and so the analyzer cannot
 * reach the U/V planes at all: only the Y plane is exposed (spec 2.4).
 */
interface AnalysisFrameSource {
    val width: Int
    val height: Int
    val crop: RectD
    val rotationDegrees: Int
    val rowStride: Int
    val pixelStride: Int
    val y: ByteBuffer

    /** Releases the underlying `ImageProxy`. Must be idempotent. */
    fun close()

    companion object {
        /** The production adapter; the only place in this slice that touches `ImageProxy`. */
        fun from(image: ImageProxy): AnalysisFrameSource = object : AnalysisFrameSource {
            private val plane = image.planes[0]
            private val cropRect = image.cropRect

            override val width: Int = image.width
            override val height: Int = image.height
            override val crop: RectD = RectD(
                cropRect.left.toDouble(),
                cropRect.top.toDouble(),
                cropRect.right.toDouble(),
                cropRect.bottom.toDouble(),
            )
            override val rotationDegrees: Int = image.imageInfo.rotationDegrees
            override val rowStride: Int = plane.rowStride
            override val pixelStride: Int = plane.pixelStride
            override val y: ByteBuffer = plane.buffer

            override fun close() = image.close()
        }
    }
}

/**
 * The only `ImageAnalysis.Analyzer` in this slice.
 *
 * Two rules from spec 2.4 are enforced structurally rather than by discipline: only the Y plane is
 * reachable ([AnalysisFrameSource] exposes nothing else), and the proxy is closed in a `finally`,
 * so a throwing callback cannot stall the pipeline.
 */
class YPlaneAnalyzer(
    private val onFrame: (YPlaneFrame) -> Unit,
) : ImageAnalysis.Analyzer {

    override fun analyze(image: ImageProxy) {
        analyzeSource(AnalysisFrameSource.from(image))
    }

    /** Visible for tests: the close-on-every-path contract lives here. */
    fun analyzeSource(source: AnalysisFrameSource) {
        try {
            onFrame(
                YPlaneFrame(
                    width = source.width,
                    height = source.height,
                    crop = source.crop,
                    rotationDegrees = source.rotationDegrees,
                    rowStride = source.rowStride,
                    pixelStride = source.pixelStride,
                    y = source.y,
                ),
            )
        } finally {
            source.close()
        }
    }
}
