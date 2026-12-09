package com.mogs.scanner.feature.camera.exif

import com.mogs.scanner.feature.camera.coords.RotationDegrees
import com.mogs.scanner.feature.camera.coords.SizePx
import java.io.File
import java.io.IOException

/**
 * The EXIF orientation of a stored JPEG (spec 2.4, ADR 007 section 3).
 *
 * The capture pipeline writes the JPEG exactly as the camera produced it and never rewrites it, so
 * the orientation tag is the only record of how the stored buffer must be turned to be upright.
 * `cv::imread` applies that tag, which is why this class has to agree with it; the instrumented
 * test in `:feature:camera` proves the agreement for all eight values against `cv::imread`.
 *
 * The two values on each entry are a decomposition of that transform in the order the rest of the
 * pipeline applies it: **rotate clockwise first, then mirror horizontally** if [isMirrored]
 * (`CoordinateMapper` `display-normalized` space, `PageThumbnails`). For orientation 5 (transpose)
 * that is a 90-degree turn followed by a mirror; for 7 (transverse) a 270-degree turn followed by a
 * mirror. Swapping those two rotations would silently map 5 to 7 and 7 to 5 - checked against
 * `cv::imread` by `ExifImreadConsistencyTest` and on the JVM by
 * `CoordinateMapperTest.everyExifOrientationMapsTheStoredTopLeftQuadrantToItsUprightQuadrant`.
 *
 * Parsing is deliberately hand-written and lives in [ExifSegmentReader]: it reads only the marker
 * headers and IFD0, it does not decode pixels, and it never throws on malformed input (a page file
 * is user data; an unreadable tag means "normal", not a crash).
 */
enum class ExifOrientation(
    /** The raw EXIF tag value, 1..8. */
    val value: Int,
    /** Clockwise rotation applied first, before the optional horizontal mirror. */
    val rotationDegreesClockwise: Int,
    /** Whether the rotated buffer is then mirrored horizontally (left-right). */
    val isMirrored: Boolean,
) {
    /** 1: stored buffer is already upright. */
    NORMAL(EXIF_VALUE_NORMAL, RotationDegrees.NONE, false),

    /** 2: mirrored left-right. */
    MIRROR_HORIZONTAL(EXIF_VALUE_MIRROR_HORIZONTAL, RotationDegrees.NONE, true),

    /** 3: rotated 180 degrees. */
    ROTATE_180(EXIF_VALUE_ROTATE_180, RotationDegrees.HALF_TURN, false),

    /** 4: rotated 180 degrees, then mirrored left-right (a top-bottom flip). */
    MIRROR_VERTICAL(EXIF_VALUE_MIRROR_VERTICAL, RotationDegrees.HALF_TURN, true),

    /** 5: rotated 90 degrees clockwise, then mirrored left-right (transpose). */
    TRANSPOSE(EXIF_VALUE_TRANSPOSE, RotationDegrees.QUARTER_TURN, true),

    /** 6: rotated 90 degrees clockwise (the common portrait capture of a landscape sensor). */
    ROTATE_90(EXIF_VALUE_ROTATE_90, RotationDegrees.QUARTER_TURN, false),

    /** 7: rotated 270 degrees clockwise, then mirrored left-right (transverse). */
    TRANSVERSE(EXIF_VALUE_TRANSVERSE, RotationDegrees.THREE_QUARTER_TURN, true),

    /** 8: rotated 270 degrees clockwise. */
    ROTATE_270(EXIF_VALUE_ROTATE_270, RotationDegrees.THREE_QUARTER_TURN, false),
    ;

    val isNormal: Boolean get() = this == NORMAL

    /** True when this orientation exchanges the stored width and height. */
    val swapsDimensions: Boolean
        get() = this == TRANSPOSE || this == ROTATE_90 || this == TRANSVERSE || this == ROTATE_270

    /**
     * The pixel size of the EXIF-normalized image, which is the full-resolution space the
     * `CoordinateMapper` and `cv::imread` both work in.
     */
    fun normalizeSize(storedWidth: Int, storedHeight: Int): SizePx =
        if (swapsDimensions) SizePx(storedHeight, storedWidth) else SizePx(storedWidth, storedHeight)

    companion object {
        /** EXIF tag 0x0112, `Orientation`. */
        const val TAG_ORIENTATION: Int = 0x0112

        /** Maps a raw tag value to an orientation; anything unknown (including 0) is [NORMAL]. */
        fun fromOrientationValue(value: Int): ExifOrientation =
            entries.firstOrNull { it.value == value } ?: NORMAL

        /**
         * Reads the orientation of [file] without decoding it.
         *
         * A missing file is [NORMAL] and is not a failure. A file that exists but cannot be read is
         * also [NORMAL], but the reason goes to [onFailure] so a caller with a log can report it.
         */
        fun fromJpeg(file: File, onFailure: (IOException) -> Unit = {}): ExifOrientation {
            if (!file.isFile) return NORMAL
            val value = openJpegFile(file, onFailure, ExifSegmentReader::orientationValue)
            return value?.let(::fromOrientationValue) ?: NORMAL
        }

        /** Reads the orientation of an in-memory JPEG; empty, truncated or non-JPEG input: [NORMAL]. */
        fun fromJpeg(bytes: ByteArray): ExifOrientation =
            ExifSegmentReader.orientationValue(ByteArrayJpegSource(bytes))
                ?.let(::fromOrientationValue)
                ?: NORMAL
    }
}

// The raw values of the EXIF `Orientation` tag (EXIF 2.32, table 10), named so the enum's numbers
// say which orientation they are rather than sitting inline as literals.
private const val EXIF_VALUE_NORMAL = 1
private const val EXIF_VALUE_MIRROR_HORIZONTAL = 2
private const val EXIF_VALUE_ROTATE_180 = 3
private const val EXIF_VALUE_MIRROR_VERTICAL = 4
private const val EXIF_VALUE_TRANSPOSE = 5
private const val EXIF_VALUE_ROTATE_90 = 6
private const val EXIF_VALUE_TRANSVERSE = 7
private const val EXIF_VALUE_ROTATE_270 = 8
