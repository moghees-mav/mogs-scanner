package com.mogs.scanner.feature.camera.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * Downsampled previews of a captured page (AGENT_RULES: never decode a full-resolution capture into
 * a Java `Bitmap`; a 12 MP RGBA bitmap is 48 MB of heap).
 *
 * `inSampleSize` is used rather than `BitmapRegionDecoder` because the thumbnail needs the whole
 * page, not a region, and one in-bounds decode plus one subsampled decode is the cheapest way to
 * get it.
 */
object PageThumbnails {

    /** Decodes [file] so its long edge is at most [maxEdge] px; null if the file is not an image. */
    fun decode(file: File, maxEdge: Int): Bitmap? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxEdge)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, options)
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
