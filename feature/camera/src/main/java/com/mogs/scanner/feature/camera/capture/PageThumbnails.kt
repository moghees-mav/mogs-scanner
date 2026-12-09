package com.mogs.scanner.feature.camera.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import com.mogs.scanner.feature.camera.exif.ExifOrientation
import java.io.File

/**
 * Downsampled previews of a captured page (AGENT_RULES: never decode a full-resolution capture into
 * a Java `Bitmap`; a 12 MP RGBA bitmap is 48 MB of heap).
 *
 * `inSampleSize` is used rather than `BitmapRegionDecoder` because the thumbnail needs the whole
 * page, not a region, and one in-bounds decode plus one subsampled decode is the cheapest way to
 * get it.
 *
 * The stored JPEG is never rewritten (ADR 007 section 3), so its EXIF orientation has to be applied
 * here or the thumbnail shows the page on its side. Only the already-downsampled bitmap is
 * transformed; the full-resolution decode this class exists to avoid is still never done, and the
 * transform is the same one `cv::imread` and `CoordinateMapper` apply (rotate clockwise, then
 * mirror for the mirrored EXIF values - the `ExifOrientation` model).
 */
object PageThumbnails {

    /** Decodes [file] so its long edge is at most [maxEdge] px, upright; null if not an image. */
    fun decode(file: File, maxEdge: Int): Bitmap? {
        val bounds = readBounds(file)
        return bounds?.let { (width, height) ->
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(width, height, maxEdge)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, options)
        }?.let { decoded -> applyOrientation(decoded, ExifOrientation.fromJpeg(file)) }
    }

    /** The stored size from the JPEG header only, or null when [file] is not a readable image. */
    private fun readBounds(file: File): Pair<Int, Int>? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            bounds.outWidth to bounds.outHeight
        } else {
            null
        }
    }

    /**
     * Turns a decoded (possibly downsampled) bitmap upright: rotate clockwise by the EXIF rotation,
     * then mirror horizontally for the mirrored orientations, matching `CoordinateMapper`'s
     * `display-normalized` space. The input bitmap is recycled when a new one is produced.
     */
    fun applyOrientation(bitmap: Bitmap, orientation: ExifOrientation): Bitmap {
        if (orientation.isNormal) return bitmap
        val matrix = Matrix().apply {
            postRotate(orientation.rotationDegreesClockwise.toFloat())
            if (orientation.isMirrored) postScale(-1f, 1f)
        }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (upright !== bitmap) bitmap.recycle()
        return upright
    }

    /**
     * Smallest power of two that brings both edges within [maxEdge]. Public-in-module so it can be
     * asserted without decoding a bitmap.
     */
    fun sampleSizeFor(width: Int, height: Int, maxEdge: Int): Int {
        require(maxEdge > 0) { "maxEdge must be positive, was $maxEdge" }
        var sample = 1
        while (width / sample > maxEdge || height / sample > maxEdge) {
            sample *= 2
        }
        return sample
    }
}
