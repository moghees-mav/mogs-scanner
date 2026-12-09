package com.mogs.scanner.feature.camera.exif

import com.mogs.scanner.feature.camera.coords.SizePx
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * T-05: the EXIF orientation reader is the only place that interprets the stored JPEG's
 * orientation tag (spec 2.4, ADR 007 section 3). It must parse both TIFF byte orders and must not
 * throw on malformed input: a captured page is user data, and a parse failure must degrade to
 * "normal", not crash the capture.
 */
class ExifOrientationTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun parsesEveryOrientationValueInBothByteOrders() {
        for (value in 1..8) {
            for (littleEndian in listOf(true, false)) {
                val jpeg = TestJpeg.withOrientation(value, littleEndian)
                val orientation = ExifOrientation.fromJpeg(jpeg)

                assertEquals(
                    "value (littleEndian=$littleEndian)",
                    value,
                    orientation.value,
                )
            }
        }
    }

    @Test
    fun mapsEveryOrientationToItsRotationAndMirror() {
        // The pair is applied as "rotate clockwise, then mirror left-right" (see the enum doc), which
        // is the order `CoordinateMapper` and `PageThumbnails` use. For the two transposing values
        // that order matters: EXIF 5 (transpose) is 90 + mirror and EXIF 7 (transverse) is 270 +
        // mirror. The point-level check against cv::imread is
        // ExifImreadConsistencyTest; the JVM one is
        // CoordinateMapperTest.everyExifOrientationMapsTheStoredTopLeftQuadrantToItsUprightQuadrant.
        val expected = mapOf(
            1 to (0 to false),
            2 to (0 to true),
            3 to (180 to false),
            4 to (180 to true),
            5 to (90 to true),
            6 to (90 to false),
            7 to (270 to true),
            8 to (270 to false),
        )
        for ((value, spec) in expected) {
            val orientation = ExifOrientation.fromOrientationValue(value)
            assertEquals("rotation for $value", spec.first, orientation.rotationDegreesClockwise)
            assertEquals("mirror for $value", spec.second, orientation.isMirrored)
        }
    }

    @Test
    fun swapsDimensionsOnlyForQuarterTurns() {
        for (value in listOf(5, 6, 7, 8)) {
            assertEquals(
                "value $value",
                SizePx(3000, 4000),
                ExifOrientation.fromOrientationValue(value).normalizeSize(4000, 3000),
            )
        }
        for (value in listOf(1, 2, 3, 4)) {
            assertEquals(
                "value $value",
                SizePx(4000, 3000),
                ExifOrientation.fromOrientationValue(value).normalizeSize(4000, 3000),
            )
        }
    }

    @Test
    fun normalOrientationIsTheIdentity() {
        val orientation = ExifOrientation.NORMAL

        assertTrue(orientation.isNormal)
        assertEquals(0, orientation.rotationDegreesClockwise)
        assertFalse(orientation.isMirrored)
    }

    @Test
    fun jpegWithoutExifIsNormal() {
        // SOI + a minimal SOF0 + EOI: a valid JPEG header with no APP1 segment.
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x0B, 0xB8.toByte(), 0x0F, 0xA0.toByte(), 0x01, 0x01, 0x11,
            0xFF.toByte(), 0xD9.toByte(),
        )

        assertEquals(ExifOrientation.NORMAL, ExifOrientation.fromJpeg(jpeg))
    }

    @Test
    fun nonJpegInputIsNormal() {
        assertEquals(ExifOrientation.NORMAL, ExifOrientation.fromJpeg(ByteArray(0)))
        assertEquals(
            ExifOrientation.NORMAL,
            ExifOrientation.fromJpeg(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
        )
    }

    @Test
    fun truncatedExifDegradesToNormalInsteadOfThrowing() {
        val intact = TestJpeg.withOrientation(6, littleEndian = false)
        // Cut inside the APP1 length field, then inside the TIFF header, then inside IFD0.
        for (truncation in listOf(4, 12, 20)) {
            val truncated = intact.copyOfRange(0, truncation)
            assertEquals(
                "truncated at $truncation",
                ExifOrientation.NORMAL,
                ExifOrientation.fromJpeg(truncated),
            )
        }
    }

    @Test
    fun unknownOrientationValueIsNormal() {
        assertEquals(ExifOrientation.NORMAL, ExifOrientation.fromOrientationValue(0))
        assertEquals(ExifOrientation.NORMAL, ExifOrientation.fromOrientationValue(9))
        assertEquals(ExifOrientation.NORMAL, ExifOrientation.fromOrientationValue(-1))
    }

    @Test
    fun readsFromAFileAsWellAsFromBytes() {
        val file = temporaryFolder.newFile("page.jpg")
        file.writeBytes(TestJpeg.withOrientation(8, littleEndian = true))

        val orientation = ExifOrientation.fromJpeg(file)

        assertEquals(8, orientation.value)
        assertEquals(270, orientation.rotationDegreesClockwise)
        assertEquals(SizePx(3000, 4000), orientation.normalizeSize(4000, 3000))
    }

    @Test
    fun missingFileIsNormal() {
        val file = File(temporaryFolder.root, "absent.jpg")

        assertEquals(ExifOrientation.NORMAL, ExifOrientation.fromJpeg(file))
    }
}

/**
 * Test-only JPEG construction: a real JPEG would need an encoder, so these are minimal but
 * structurally valid marker streams with an EXIF APP1 segment carrying only the orientation tag.
 * Everything in this object lives in `src/test` (AGENT_RULES 3: fixtures never ship).
 */
internal object TestJpeg {

    fun withOrientation(value: Int, littleEndian: Boolean): ByteArray {
        val tiff = tiffWithOrientation(value, littleEndian)
        val app1Payload = "Exif".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x00, 0x00) + tiff
        val length = app1Payload.size + 2
        require(length < 0xFFFF) { "APP1 payload too large for a length field" }

        val out = ArrayList<Byte>(64)
        out.add(0xFF.toByte()); out.add(0xD8.toByte()) // SOI
        out.add(0xFF.toByte()); out.add(0xE1.toByte()) // APP1
        out.add((length shr 8 and 0xFF).toByte())
        out.add((length and 0xFF).toByte())
        out.addAll(app1Payload.toList())
        // A minimal SOF0 so the stream also looks like an image to a SOF reader.
        out.addAll(
            listOf(
                0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x0B, 0xB8.toByte(), 0x0F, 0xA0.toByte(),
                0x01, 0x01, 0x11,
            ),
        )
        out.add(0xFF.toByte()); out.add(0xD9.toByte()) // EOI
        return out.toByteArray()
    }

    /** TIFF header + IFD0 with exactly one entry: Orientation (0x0112), SHORT, count 1. */
    private fun tiffWithOrientation(value: Int, littleEndian: Boolean): ByteArray {
        val out = ArrayList<Byte>(26)
        fun byte(b: Int) = out.add(b.toByte())
        fun short(v: Int) = if (littleEndian) {
            byte(v and 0xFF); byte(v shr 8 and 0xFF)
        } else {
            byte(v shr 8 and 0xFF); byte(v and 0xFF)
        }
        fun long(v: Int) = if (littleEndian) {
            byte(v and 0xFF); byte(v shr 8 and 0xFF); byte(v shr 16 and 0xFF); byte(v shr 24 and 0xFF)
        } else {
            byte(v shr 24 and 0xFF); byte(v shr 16 and 0xFF); byte(v shr 8 and 0xFF); byte(v and 0xFF)
        }

        if (littleEndian) {
            byte(0x49); byte(0x49) // "II"
        } else {
            byte(0x4D); byte(0x4D) // "MM"
        }
        short(0x002A) // magic 42
        long(8) // IFD0 offset
        short(1) // one entry
        short(0x0112) // orientation
        short(3) // SHORT
        long(1) // count
        short(value) // value (already inline: 2 bytes + 2 pad)
        short(0)
        long(0) // next IFD
        return out.toByteArray()
    }
}
