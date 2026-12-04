package com.mogs.scanner.feature.camera.exif

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Android-test fixtures: real JPEG bytes with a controllable EXIF orientation.
 *
 * `Bitmap.compress` cannot write an EXIF tag, so the APP1 segment is spliced in directly after the
 * SOI marker. That is also why these fixtures are trustworthy for the consistency test: the pixels
 * are a normal encoder's output and only the orientation tag is synthetic.
 */
internal object TestJpegs {

    const val STORED_WIDTH = 320
    const val STORED_HEIGHT = 240

    /** The red marker occupies the stored top-left quarter; its centre is where the test looks. */
    const val MARKER_CENTER_X = STORED_WIDTH / 4.0
    const val MARKER_CENTER_Y = STORED_HEIGHT / 4.0

    /**
     * A white page with a red block in the stored top-left quarter, encoded as JPEG and tagged with
     * [orientation]. The block's position after rotation is what identifies the orientation.
     */
    fun markerJpeg(file: File, orientation: Int): File {
        val bitmap = Bitmap.createBitmap(STORED_WIDTH, STORED_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.RED }
        canvas.drawRect(
            0f,
            0f,
            STORED_WIDTH / 2f,
            STORED_HEIGHT / 2f,
            paint,
        )
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) { "JPEG encoding failed" }
        bitmap.recycle()

        file.parentFile?.mkdirs()
        file.writeBytes(withOrientation(out.toByteArray(), orientation))
        return file
    }

    /** Inserts an APP1/EXIF segment carrying only the orientation tag, after the SOI marker. */
    fun withOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        require(jpeg.size > 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) {
            "not a JPEG: missing SOI"
        }
        val tiff = tiffLittleEndianWithOrientation(orientation)
        val payload = "Exif".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x00, 0x00) + tiff
        val length = payload.size + 2
        require(length < 0xFFFF) { "APP1 payload too large" }

        val out = ByteArrayOutputStream(jpeg.size + payload.size + 4)
        out.write(0xFF)
        out.write(0xD8)
        out.write(0xFF)
        out.write(0xE1)
        out.write(length ushr 8 and 0xFF)
        out.write(length and 0xFF)
        out.write(payload)
        out.write(jpeg, 2, jpeg.size - 2)
        return out.toByteArray()
    }

    /**
     * TIFF header + IFD0 with a single entry: Orientation (0x0112), type SHORT, count 1, little
     * endian, value inline in the four-byte value field, no next IFD. 26 bytes.
     */
    private fun tiffLittleEndianWithOrientation(orientation: Int): ByteArray {
        val header = listOf(
            0x49, 0x49, // "II": little endian
            0x2A, 0x00, // magic 42
            0x08, 0x00, 0x00, 0x00, // IFD0 at offset 8
            0x01, 0x00, // one entry
            0x12, 0x01, // tag 0x0112 (orientation)
            0x03, 0x00, // type SHORT
            0x01, 0x00, 0x00, 0x00, // count 1
        )
        val value = listOf(
            orientation and 0xFF,
            orientation shr 8 and 0xFF,
            0x00,
            0x00, // inline value, padded to four bytes
        )
        val nextIfd = listOf(0x00, 0x00, 0x00, 0x00)
        return (header + value + nextIfd).map { it.toByte() }.toByteArray()
    }
}
