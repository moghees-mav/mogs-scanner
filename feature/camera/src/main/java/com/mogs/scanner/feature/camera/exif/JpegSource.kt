package com.mogs.scanner.feature.camera.exif

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** The mask that turns a signed `Byte` into its unsigned value, 0..255. */
internal const val UNSIGNED_BYTE_MASK = 0xFF

/** Every JPEG marker starts with this prefix byte. */
internal const val JPEG_MARKER_PREFIX = 0xFF

/** A marker is 2 bytes: the prefix and the marker kind. */
internal const val JPEG_MARKER_BYTES = 2

/** A length-carrying segment adds its own 2-byte length field to the marker. */
internal const val JPEG_SEGMENT_HEADER_BYTES = JPEG_MARKER_BYTES + JPEG_MARKER_BYTES

/** SOI, the start-of-image marker, is 2 bytes long. */
internal const val JPEG_SOI_BYTES = JPEG_MARKER_BYTES

/** Bits in one byte: the shift per byte when assembling a multi-byte integer. */
internal const val BITS_PER_BYTE = 8

/** The unsigned value of byte [index] of [bytes]. */
internal fun u8(bytes: ByteArray, index: Int): Int = bytes[index].toInt() and UNSIGNED_BYTE_MASK

/** The segment payload length from its 2-byte big-endian length field, which counts itself. */
internal fun jpegSegmentLength(lengthBytes: ByteArray): Int =
    (u8(lengthBytes, 0) shl BITS_PER_BYTE or u8(lengthBytes, 1)) - JPEG_MARKER_BYTES

/**
 * Bounded random access to the bytes of one JPEG.
 *
 * The parsers in this package read marker headers and IFD entries only; they never decode pixels.
 * Going through this interface keeps the bounds rule in one place and lets the same parser run over
 * a file (streamed, so a 12 MP capture is never loaded into memory) and over an in-memory fixture.
 */
internal interface JpegSource {

    /** The total number of bytes; a read may not cross this. */
    val length: Long

    /** Exactly [length] bytes at [offset], or null when the range is outside the source. */
    fun read(offset: Long, length: Int): ByteArray?
}

/** A [JpegSource] over an in-memory JPEG. */
internal class ByteArrayJpegSource(private val bytes: ByteArray) : JpegSource {

    override val length: Long get() = bytes.size.toLong()

    override fun read(offset: Long, length: Int): ByteArray? {
        val inRange = offset >= 0 && length >= 0 && offset + length <= bytes.size
        return if (inRange) {
            bytes.copyOfRange(offset.toInt(), (offset + length).toInt())
        } else {
            null
        }
    }
}

/** A [JpegSource] over an already-open handle; only [openJpegFile] constructs one. */
private class RandomAccessFileJpegSource(private val handle: RandomAccessFile) : JpegSource {

    override val length: Long = handle.length()

    override fun read(offset: Long, length: Int): ByteArray? {
        val inRange = offset >= 0 && length >= 0 && offset + length <= this.length
        if (!inRange) return null
        handle.seek(offset)
        return ByteArray(length).also { handle.readFully(it) }
    }
}

/**
 * Opens [file] and runs [read] over it, turning any I/O failure into a null result.
 *
 * A stored page is user data: a file that vanished, is locked or is truncated must mean "no tag",
 * not a crash. The failure itself is handed to [onFailure] instead of being dropped, so a caller
 * that has a log can report why the tag is missing.
 */
internal fun <T> openJpegFile(
    file: File,
    onFailure: (IOException) -> Unit,
    read: (JpegSource) -> T?,
): T? = try {
    RandomAccessFile(file, "r").use { handle -> read(RandomAccessFileJpegSource(handle)) }
} catch (e: IOException) {
    onFailure(e)
    null
}
