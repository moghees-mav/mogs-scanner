package com.mogs.scanner.feature.camera.exif

import com.mogs.scanner.feature.camera.coords.SizePx
import java.io.File
import java.io.RandomAccessFile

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
 * Parsing is deliberately hand-written: it reads only the marker headers and IFD0, it does not
 * decode pixels, and it never throws on malformed input (a page file is user data; an unreadable
 * tag means "normal", not a crash).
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
    NORMAL(1, 0, false),

    /** 2: mirrored left-right. */
    MIRROR_HORIZONTAL(2, 0, true),

    /** 3: rotated 180 degrees. */
    ROTATE_180(3, 180, false),

    /** 4: rotated 180 degrees, then mirrored left-right (a top-bottom flip). */
    MIRROR_VERTICAL(4, 180, true),

    /** 5: rotated 90 degrees clockwise, then mirrored left-right (transpose). */
    TRANSPOSE(5, 90, true),

    /** 6: rotated 90 degrees clockwise (the common portrait capture of a landscape sensor). */
    ROTATE_90(6, 90, false),

    /** 7: rotated 270 degrees clockwise, then mirrored left-right (transverse). */
    TRANSVERSE(7, 270, true),

    /** 8: rotated 270 degrees clockwise. */
    ROTATE_270(8, 270, false),
    ;

    val isNormal: Boolean get() = this == NORMAL

    /** True when this orientation exchanges the stored width and height. */
    val swapsDimensions: Boolean get() = this == TRANSPOSE || this == ROTATE_90 || this == TRANSVERSE || this == ROTATE_270

    /**
     * The pixel size of the EXIF-normalized image, which is the full-resolution space the
     * `CoordinateMapper` and `cv::imread` both work in.
     */
    fun normalizeSize(storedWidth: Int, storedHeight: Int): SizePx =
        if (swapsDimensions) SizePx(storedHeight, storedWidth) else SizePx(storedWidth, storedHeight)

    companion object {
        /** EXIF tag 0x0112, `Orientation`. */
        const val TAG_ORIENTATION: Int = 0x0112

        private const val SOI = 0xD8
        private const val APP1 = 0xE1
        private const val SOS = 0xDA

        /** Maps a raw tag value to an orientation; anything unknown (including 0) is [NORMAL]. */
        fun fromOrientationValue(value: Int): ExifOrientation =
            entries.firstOrNull { it.value == value } ?: NORMAL

        /** Reads the orientation of [file] without decoding it. Missing/unreadable file: [NORMAL]. */
        fun fromJpeg(file: File): ExifOrientation {
            if (!file.isFile) return NORMAL
            return try {
                RandomAccessFile(file, "r").use { handle ->
                    readOrientation(handle.length()) { offset, length ->
                        handle.seek(offset)
                        val buffer = ByteArray(length)
                        handle.readFully(buffer)
                        buffer
                    }
                }
            } catch (e: java.io.IOException) {
                NORMAL
            }
        }

        /** Reads the orientation of an in-memory JPEG; empty, truncated or non-JPEG input: [NORMAL]. */
        fun fromJpeg(bytes: ByteArray): ExifOrientation = readOrientation(bytes.size.toLong()) { offset, length ->
            val from = offset.toInt()
            if (from < 0 || from + length > bytes.size) throw java.io.EOFException("out of range")
            bytes.copyOfRange(from, from + length)
        }

        /**
         * Walks the marker chain to the first APP1 segment and reads IFD0's orientation entry.
         * Bounded by [length] on every read, so a truncated or hostile file cannot run away.
         */
        private fun readOrientation(length: Long, read: (Long, Int) -> ByteArray): ExifOrientation {
            if (length < 4) return NORMAL
            val header = try {
                read(0L, 2)
            } catch (e: java.io.IOException) {
                return NORMAL
            }
            if (u8(header, 0) != 0xFF || u8(header, 1) != SOI) return NORMAL

            var offset = 2L
            while (offset + 4 <= length) {
                val marker = try {
                    read(offset, 2)
                } catch (e: java.io.IOException) {
                    return NORMAL
                }
                if (u8(marker, 0) != 0xFF) return NORMAL
                val kind = u8(marker, 1)
                // APP1 is the only segment that can carry EXIF; SOS starts the entropy-coded data.
                if (kind == SOS) return NORMAL
                val lengthBytes = try {
                    read(offset + 2, 2)
                } catch (e: java.io.IOException) {
                    return NORMAL
                }
                val segmentLength = (u8(lengthBytes, 0) shl 8 or u8(lengthBytes, 1)) - 2
                if (segmentLength < 0 || offset + 4 + segmentLength > length) return NORMAL
                if (kind == APP1) {
                    val segment = try {
                        read(offset + 4, segmentLength)
                    } catch (e: java.io.IOException) {
                        return NORMAL
                    }
                    val orientation = readExifSegment(segment)
                    if (orientation != null) return fromOrientationValue(orientation)
                }
                offset += 4 + segmentLength
            }
            return NORMAL
        }

        /** Returns the raw orientation value from an APP1 payload, or null if it carries none. */
        private fun readExifSegment(segment: ByteArray): Int? {
            if (segment.size < 14) return null
            val exifPrefix = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00) // "Exif\0\0"
            for (i in exifPrefix.indices) {
                if (u8(segment, i) != (exifPrefix[i].toInt() and 0xFF)) return null
            }

            val tiff = 6
            val littleEndian = when {
                u8(segment, tiff) == 0x49 && u8(segment, tiff + 1) == 0x49 -> true
                u8(segment, tiff) == 0x4D && u8(segment, tiff + 1) == 0x4D -> false
                else -> return null
            }
            val magic = if (littleEndian) {
                u16le(segment, tiff + 2)
            } else {
                u16be(segment, tiff + 2)
            }
            if (magic != 42) return null

            val ifd0 = (if (littleEndian) {
                u32le(segment, tiff + 4)
            } else {
                u32be(segment, tiff + 4)
            }).toInt()
            val ifdOffset = tiff + ifd0
            if (ifd0 < 0 || ifdOffset + 2 > segment.size) return null
            val entryCount = if (littleEndian) u16le(segment, ifdOffset) else u16be(segment, ifdOffset)
            var entry = ifdOffset + 2
            repeat(entryCount) {
                if (entry + 12 > segment.size) return null
                val tag = if (littleEndian) u16le(segment, entry) else u16be(segment, entry)
                if (tag == TAG_ORIENTATION) {
                    val type = if (littleEndian) u16le(segment, entry + 2) else u16be(segment, entry + 2)
                    // SHORT (3) values are stored inline in the 4-byte value field.
                    if (type != 3) return null
                    return if (littleEndian) u16le(segment, entry + 8) else u16be(segment, entry + 8)
                }
                entry += 12
            }
            return null
        }

        private fun u8(bytes: ByteArray, index: Int): Int = bytes[index].toInt() and 0xFF

        private fun u16le(bytes: ByteArray, index: Int): Int = u8(bytes, index) or (u8(bytes, index + 1) shl 8)

        private fun u16be(bytes: ByteArray, index: Int): Int = (u8(bytes, index) shl 8) or u8(bytes, index + 1)

        private fun u32le(bytes: ByteArray, index: Int): Long =
            u8(bytes, index).toLong() or
                (u8(bytes, index + 1).toLong() shl 8) or
                (u8(bytes, index + 2).toLong() shl 16) or
                (u8(bytes, index + 3).toLong() shl 24)

        private fun u32be(bytes: ByteArray, index: Int): Long =
            (u8(bytes, index).toLong() shl 24) or
                (u8(bytes, index + 1).toLong() shl 16) or
                (u8(bytes, index + 2).toLong() shl 8) or
                u8(bytes, index + 3).toLong()
    }
}
