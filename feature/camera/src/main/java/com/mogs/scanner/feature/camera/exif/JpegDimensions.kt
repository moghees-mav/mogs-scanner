package com.mogs.scanner.feature.camera.exif

import com.mogs.scanner.feature.camera.coords.SizePx
import java.io.File
import java.io.RandomAccessFile

/**
 * Reads the pixel size of a JPEG from its SOF marker, without decoding it.
 *
 * This is the "actual capture size" source for spec 2.4: whatever `ImageCapture` was asked for,
 * the stored file is the truth, and it is read from the file rather than assumed.
 */
object JpegDimensions {

    /** Returns the stored (pre-EXIF-rotation) size, or null if [file] has no readable frame header. */
    fun read(file: File): SizePx? {
        if (!file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { handle -> read(handle.length()) { offset, length ->
                handle.seek(offset)
                val buffer = ByteArray(length)
                handle.readFully(buffer)
                buffer
            } }
        } catch (e: java.io.IOException) {
            null
        }
    }

    private fun read(length: Long, read: (Long, Int) -> ByteArray): SizePx? {
        if (length < 4) return null
        val header = try {
            read(0L, 2)
        } catch (e: java.io.IOException) {
            return null
        }
        if (u8(header, 0) != 0xFF || u8(header, 1) != 0xD8) return null

        var offset = 2L
        while (offset + 4 <= length) {
            val marker = try {
                read(offset, 2)
            } catch (e: java.io.IOException) {
                return null
            }
            if (u8(marker, 0) != 0xFF) return null
            val kind = u8(marker, 1)
            // Start of scan: the entropy-coded data follows, no more frame headers.
            if (kind == 0xDA) return null
            // Standalone markers carry no length field.
            if (kind in 0xD0..0xD7 || kind == 0x01) {
                offset += 2
                continue
            }
            val lengthBytes = try {
                read(offset + 2, 2)
            } catch (e: java.io.IOException) {
                return null
            }
            val segmentLength = (u8(lengthBytes, 0) shl 8 or u8(lengthBytes, 1)) - 2
            if (segmentLength < 0 || offset + 4 + segmentLength > length) return null
            if (kind in SOF_MARKERS) {
                if (segmentLength < 5) return null
                val payload = try {
                    read(offset + 4, 5)
                } catch (e: java.io.IOException) {
                    return null
                }
                val height = u8(payload, 1) shl 8 or u8(payload, 2)
                val width = u8(payload, 3) shl 8 or u8(payload, 4)
                if (width <= 0 || height <= 0) return null
                return SizePx(width, height)
            }
            offset += 4 + segmentLength
        }
        return null
    }

    /** SOF0..SOF15 except the three markers that are not frame headers (DHT, JPG, DAC). */
    private val SOF_MARKERS = setOf(
        0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF,
    )

    private fun u8(bytes: ByteArray, index: Int): Int = bytes[index].toInt() and 0xFF
}
