package com.mogs.scanner.feature.camera.exif

import com.mogs.scanner.feature.camera.coords.SizePx
import java.io.File
import java.io.IOException

/**
 * Reads the pixel size of a JPEG from its SOF marker, without decoding it.
 *
 * This is the "actual capture size" source for spec 2.4: whatever `ImageCapture` was asked for,
 * the stored file is the truth, and it is read from the file rather than assumed.
 */
object JpegDimensions {

    /** Returns the stored (pre-EXIF-rotation) size, or null if [file] has no readable frame header. */
    fun read(file: File, onFailure: (IOException) -> Unit = {}): SizePx? {
        if (!file.isFile) return null
        return openJpegFile(file, onFailure) { source -> read(source) }
    }

    /**
     * Walks the marker chain to the first SOF header and reads the frame size from it.
     *
     * The loop has no early exit: [markerStep] says whether to advance and whether the scan is over,
     * which is what keeps every "give up" path in one place instead of in a chain of returns.
     */
    private fun read(source: JpegSource): SizePx? {
        var offset = JPEG_SOI_BYTES.toLong()
        var size: SizePx? = null
        var scanning = hasSoiHeader(source)
        while (scanning && offset + JPEG_SEGMENT_HEADER_BYTES <= source.length) {
            val step = markerStep(source, offset)
            size = step.size
            scanning = step.bytes > 0
            offset += step.bytes
        }
        return size
    }

    /** True when [source] starts with SOI, i.e. it is a JPEG at all. */
    private fun hasSoiHeader(source: JpegSource): Boolean {
        val header = source.read(0, JPEG_SOI_BYTES)
        return header != null && u8(header, 0) == JPEG_MARKER_PREFIX && u8(header, 1) == MARKER_SOI
    }

    /**
     * What the scan does after the marker at [offset]: advance by [MarkerStep.bytes], or stop (0),
     * carrying the frame size when this marker was the SOF header that ends the search.
     */
    private fun markerStep(source: JpegSource, offset: Long): MarkerStep {
        val marker = source.read(offset, JPEG_MARKER_BYTES)
        val kind = if (marker != null && u8(marker, 0) == JPEG_MARKER_PREFIX) u8(marker, 1) else null
        // Start of scan: the entropy-coded data follows, no more frame headers.
        val lengthBytes = if (kind == null || kind == MARKER_SOS) {
            null
        } else {
            source.read(offset + JPEG_MARKER_BYTES, JPEG_MARKER_BYTES)
        }
        val segmentLength = lengthBytes?.let(::jpegSegmentLength) ?: NOT_A_SEGMENT
        val end = offset + JPEG_SEGMENT_HEADER_BYTES + segmentLength
        return when {
            kind == null || kind == MARKER_SOS -> STOP
            // Standalone markers carry no length field.
            kind in STANDALONE_MARKERS || kind == MARKER_TEM -> MarkerStep(JPEG_MARKER_BYTES, null)
            segmentLength < 0 || end > source.length -> STOP
            kind in SOF_MARKERS -> MarkerStep(0, frameSize(source, offset, segmentLength))
            else -> MarkerStep(JPEG_SEGMENT_HEADER_BYTES + segmentLength, null)
        }
    }

    /** The frame size from a SOF payload: one sample-precision byte, then height and width. */
    private fun frameSize(source: JpegSource, offset: Long, segmentLength: Int): SizePx? {
        val payload = if (segmentLength < SOF_PAYLOAD_BYTES) {
            null
        } else {
            source.read(offset + JPEG_SEGMENT_HEADER_BYTES, SOF_PAYLOAD_BYTES)
        }
        return payload?.let(::sizeOfSofPayload)
    }

    /** The size in a SOF payload: precision, then height and width, both big-endian and non-zero. */
    private fun sizeOfSofPayload(payload: ByteArray): SizePx? {
        val height = u8(payload, SOF_HEIGHT_HIGH) shl BITS_PER_BYTE or u8(payload, SOF_HEIGHT_LOW)
        val width = u8(payload, SOF_WIDTH_HIGH) shl BITS_PER_BYTE or u8(payload, SOF_WIDTH_LOW)
        return if (width > 0 && height > 0) SizePx(width, height) else null
    }

    /** What the scan has to do after one marker: advance by [bytes] (0 = stop), and any frame size. */
    private class MarkerStep(val bytes: Int, val size: SizePx?)

    /** Stop the scan: the frame headers ended, or the file is not a readable JPEG. */
    private val STOP = MarkerStep(0, null)

    /** Start of image: the first two bytes of every JPEG. */
    private const val MARKER_SOI = 0xD8

    /** Start of scan: everything after it is entropy-coded data, so the scan stops there. */
    private const val MARKER_SOS = 0xDA

    /** TEM is the one standalone marker outside the restart-marker range. */
    private const val MARKER_TEM = 0x01

    /** RST0..RST7: standalone markers with no payload. */
    private val STANDALONE_MARKERS = 0xD0..0xD7

    /** SOF0..SOF15 except the three markers that are not frame headers (DHT, JPG, DAC). */
    private val SOF_MARKERS = setOf(
        0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF,
    )

    /** A SOF payload this reader needs: sample precision, height (2 bytes), width (2 bytes). */
    private const val SOF_PAYLOAD_BYTES = 5
    private const val SOF_HEIGHT_HIGH = 1
    private const val SOF_HEIGHT_LOW = 2
    private const val SOF_WIDTH_HIGH = 3
    private const val SOF_WIDTH_LOW = 4

    /** Sentinel for "this marker carries no length field"; never a valid segment length. */
    private const val NOT_A_SEGMENT = -1
}
