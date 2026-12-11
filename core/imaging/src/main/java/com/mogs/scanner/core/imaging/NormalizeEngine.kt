package com.mogs.scanner.core.imaging

/**
 * Native image normalisation for imported photos (T-07a).
 *
 * The call keeps all pixels in native `cv::Mat`s: no `Bitmap` or `ByteArray` carries the image.
 * `reduced` is selected from the header size, so a very large JPEG is decoded at 1/2, 1/4 or 1/8
 * scale rather than at full resolution.
 */
object NormalizeEngine {

    /** The 12 MP cap from spec 2.4. */
    const val MAX_IMPORT_PIXELS: Long = 12_000_000L

    /**
     * Writes [destinationPath] from [sourcePath] as an upright, quality-95 JPEG with no EXIF
     * orientation and at most [maxPixels] pixels.
     */
    fun normalize(
        sourcePath: String,
        destinationPath: String,
        maxPixels: Long = MAX_IMPORT_PIXELS,
        reduced: Int = 1,
    ) {
        require(maxPixels > 0) { "maxPixels must be positive" }
        require(reduced in REDUCED_FLAGS) { "reduced must be one of $REDUCED_FLAGS" }
        NativeImaging.nativeNormalizeFile(sourcePath, destinationPath, maxPixels, reduced)
    }

    /**
     * The reduced-decode flag for a header-declared pixel count. Keeping this pure makes the
     * memory decision testable on the JVM.
     */
    fun reducedFlagFor(width: Int, height: Int): Int {
        require(width > 0 && height > 0) { "image size must be positive" }
        val pixels = width.toLong() * height.toLong()
        return when {
            pixels <= MAX_IMPORT_PIXELS * FULL_DECODE_MULTIPLIER -> REDUCE_NONE
            pixels <= MAX_IMPORT_PIXELS * HALF_DECODE_MULTIPLIER -> REDUCE_HALF
            pixels <= MAX_IMPORT_PIXELS * QUARTER_DECODE_MULTIPLIER -> REDUCE_QUARTER
            else -> REDUCE_EIGHTH
        }
    }

    private const val REDUCE_NONE = 1
    private const val REDUCE_HALF = 2
    private const val REDUCE_QUARTER = 4
    private const val REDUCE_EIGHTH = 8
    private const val FULL_DECODE_MULTIPLIER = 2L
    private const val HALF_DECODE_MULTIPLIER = 8L
    private const val QUARTER_DECODE_MULTIPLIER = 32L
    private val REDUCED_FLAGS = setOf(REDUCE_NONE, REDUCE_HALF, REDUCE_QUARTER, REDUCE_EIGHTH)
}
