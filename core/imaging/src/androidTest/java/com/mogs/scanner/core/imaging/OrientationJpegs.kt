package com.mogs.scanner.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Android-test-only JPEG fixtures with a controllable EXIF orientation. The pixels come from the
 * platform encoder; only the APP1 orientation tag is spliced in (the same approach as the T-05
 * camera fixture, kept local because `:core:imaging` must not depend on `:feature:camera`).
 */
internal object OrientationJpegs {
    const val WIDTH = 320
    const val HEIGHT = 240

    fun markerJpeg(file: File, orientation: Int): File {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawRect(
            0f,
            0f,
            WIDTH / 2f,
            HEIGHT / 2f,
            Paint().apply { color = Color.RED },
        )
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) { "JPEG encoding failed" }
        bitmap.recycle()
        file.parentFile?.mkdirs()
        file.writeBytes(withOrientation(out.toByteArray(), orientation))
        return file
    }

    private fun withOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = byteArrayOf(
            0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00,
            0x01, 0x00,
            0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00,
            (orientation and 0xFF).toByte(), (orientation shr 8 and 0xFF).toByte(), 0, 0,
            0, 0, 0, 0,
        )
        val payload = "Exif".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0) + tiff
        val length = payload.size + 2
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
}
