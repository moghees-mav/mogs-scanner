package com.mogs.scanner.feature.camera.exif

/**
 * Reads the `Orientation` tag from a JPEG's first APP1 segment (spec 2.4, ADR 007 section 3).
 *
 * Hand-written and deliberately narrow: it walks the marker chain, checks the `Exif\0\0` prefix and
 * reads IFD0 only. It decodes no pixels, and every read is bounds-checked, because a stored page is
 * user data: a truncated or hostile file must mean "no readable tag", never a crash.
 *
 * The parser lives outside [ExifOrientation] so the enum stays a model of the eight orientations
 * while the container format is handled in one place.
 */
internal object ExifSegmentReader {

    /** The raw `Orientation` value of the JPEG in [source], or null when it carries none. */
    fun orientationValue(source: JpegSource): Int? = app1Segment(source)?.let(::ifd0Orientation)

    /** The first APP1 payload in the marker chain, or null at SOS or at a malformed marker. */
    private fun app1Segment(source: JpegSource): ByteArray? {
        val header = source.read(0, JPEG_SOI_BYTES)
        val jpeg = header != null && u8(header, 0) == JPEG_MARKER_PREFIX && u8(header, 1) == MARKER_SOI
        var offset = JPEG_SOI_BYTES.toLong()
        var app1: ByteArray? = null
        var scanning = jpeg
        while (scanning && app1 == null && offset + JPEG_SEGMENT_HEADER_BYTES <= source.length) {
            val marker = source.read(offset, JPEG_MARKER_BYTES)
            val kind = markerKind(marker)
            val lengthBytes = if (kind == null || kind == MARKER_SOS) {
                null
            } else {
                source.read(offset + JPEG_MARKER_BYTES, JPEG_MARKER_BYTES)
            }
            val segmentLength = lengthBytes?.let(::jpegSegmentLength) ?: NOT_A_SEGMENT
            val end = offset + JPEG_SEGMENT_HEADER_BYTES + segmentLength
            scanning = kind != null && kind != MARKER_SOS && segmentLength >= 0 && end <= source.length
            if (scanning) {
                if (kind == MARKER_APP1) {
                    app1 = source.read(offset + JPEG_SEGMENT_HEADER_BYTES, segmentLength)
                }
                offset = end
            }
        }
        return app1
    }

    /** The marker kind of the two bytes just read, or null when they are not a marker. */
    private fun markerKind(marker: ByteArray?): Int? =
        if (marker != null && u8(marker, 0) == JPEG_MARKER_PREFIX) u8(marker, 1) else null

    /** The `Orientation` value from IFD0, or null when the payload is not EXIF or has no entry. */
    private fun ifd0Orientation(segment: ByteArray): Int? {
        val header = tiffHeader(segment) ?: return null
        return orientationEntry(segment, header)
    }

    /** The TIFF header of an APP1 payload: byte order plus the absolute IFD0 offset. */
    private fun tiffHeader(segment: ByteArray): TiffHeader? {
        val littleEndian = byteOrderOf(segment) ?: return null
        val magic = uint(segment, TIFF_OFFSET + TIFF_MAGIC_OFFSET, TIFF_SHORT_BYTES, littleEndian)
        val ifd0 = uint(segment, TIFF_OFFSET + TIFF_IFD_OFFSET, TIFF_LONG_BYTES, littleEndian).toInt()
        val ifdOffset = TIFF_OFFSET + ifd0
        val valid = magic.toInt() == TIFF_MAGIC && ifd0 >= 0 &&
            ifdOffset + IFD_COUNT_BYTES <= segment.size
        return if (valid) TiffHeader(littleEndian, ifdOffset) else null
    }

    /** The TIFF byte order of an APP1 payload: true for `II` (little-endian), false for `MM`. */
    private fun byteOrderOf(segment: ByteArray): Boolean? {
        if (segment.size < MIN_APP1_BYTES || !hasExifPrefix(segment)) return null
        val order = when {
            u8(segment, TIFF_OFFSET) == TIFF_LITTLE_ENDIAN &&
                u8(segment, TIFF_OFFSET + 1) == TIFF_LITTLE_ENDIAN -> true
            u8(segment, TIFF_OFFSET) == TIFF_BIG_ENDIAN &&
                u8(segment, TIFF_OFFSET + 1) == TIFF_BIG_ENDIAN -> false
            else -> null
        }
        return order
    }

    /** True when the payload starts with the six bytes of the EXIF identifier, `Exif\0\0`. */
    private fun hasExifPrefix(segment: ByteArray): Boolean =
        EXIF_PREFIX.indices.all {
            u8(segment, it) == (EXIF_PREFIX[it].toInt() and UNSIGNED_BYTE_MASK)
        }

    /**
     * The `Orientation` entry of IFD0, or null when there is none.
     *
     * The first entry with the orientation tag decides, and only a `SHORT` type has a value, which
     * is the rule the previous implementation applied (duplicated tags are invalid EXIF).
     */
    private fun orientationEntry(segment: ByteArray, header: TiffHeader): Int? {
        val entryCount = uint(segment, header.ifd0, IFD_COUNT_BYTES, header.littleEndian).toInt()
        var entry = header.ifd0 + IFD_COUNT_BYTES
        var found = false
        var value: Int? = null
        var index = 0
        while (!found && index < entryCount && entry + IFD_ENTRY_BYTES <= segment.size) {
            val tag = uint(segment, entry, TIFF_SHORT_BYTES, header.littleEndian).toInt()
            if (tag == ExifOrientation.TAG_ORIENTATION) {
                found = true
                val type = uint(segment, entry + IFD_TYPE_OFFSET, TIFF_SHORT_BYTES, header.littleEndian)
                val raw = uint(segment, entry + IFD_VALUE_OFFSET, TIFF_SHORT_BYTES, header.littleEndian)
                value = if (type.toInt() == TIFF_TYPE_SHORT) raw.toInt() else null
            }
            entry += IFD_ENTRY_BYTES
            index++
        }
        return value
    }

    /**
     * An unsigned integer of [width] bytes at [index], in the given TIFF byte order.
     *
     * A loop rather than four hand-written shift chains per width: the format uses only 2-byte
     * (SHORT) and 4-byte (LONG) values here, and the byte order is a parameter for the same reason.
     */
    private fun uint(bytes: ByteArray, index: Int, width: Int, littleEndian: Boolean): Long {
        var value = 0L
        var offset = 0
        while (offset < width) {
            val shift = if (littleEndian) offset else width - 1 - offset
            value = value or (u8(bytes, index + offset).toLong() shl (shift * BITS_PER_BYTE))
            offset++
        }
        return value
    }

    /** Where IFD0 starts inside an APP1 payload, and which byte order to read it with. */
    private class TiffHeader(val littleEndian: Boolean, val ifd0: Int)

    /** Marker kinds this reader has to recognise. */
    private const val MARKER_SOI = 0xD8
    private const val MARKER_APP1 = 0xE1
    private const val MARKER_SOS = 0xDA

    /** Sentinel for "this marker carries no length field"; never a valid segment length. */
    private const val NOT_A_SEGMENT = -1

    /** Offset of the TIFF header inside an APP1 payload: `Exif\0\0` is 6 bytes. */
    private const val TIFF_OFFSET = 6

    /** TIFF header layout: byte order (2), magic (2), IFD0 offset (4). */
    private const val TIFF_MAGIC_OFFSET = 2
    private const val TIFF_IFD_OFFSET = 4
    private const val TIFF_SHORT_BYTES = 2
    private const val TIFF_LONG_BYTES = 4

    /** The TIFF magic number, 42, and the two byte-order markers, `II` and `MM`. */
    private const val TIFF_MAGIC = 42
    private const val TIFF_LITTLE_ENDIAN = 0x49
    private const val TIFF_BIG_ENDIAN = 0x4D

    /** IFD entry layout: tag (2), type (2), count (4), then a 4-byte value field. */
    private const val IFD_COUNT_BYTES = 2
    private const val IFD_ENTRY_BYTES = 12
    private const val IFD_TYPE_OFFSET = 2
    private const val IFD_VALUE_OFFSET = 8

    /** TIFF type 3 is `SHORT`, the type EXIF mandates for `Orientation`. */
    private const val TIFF_TYPE_SHORT = 3

    /** The 8-byte TIFF header, after the EXIF identifier, that IFD0 is addressed from. */
    private const val TIFF_HEADER_BYTES = 8

    /** The `Exif\0\0` identifier that starts every APP1 EXIF payload. */
    private val EXIF_PREFIX: ByteArray =
        "Exif".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0)

    /** No payload shorter than the identifier plus the TIFF header can carry an IFD. */
    private val MIN_APP1_BYTES: Int = EXIF_PREFIX.size + TIFF_HEADER_BYTES
}
