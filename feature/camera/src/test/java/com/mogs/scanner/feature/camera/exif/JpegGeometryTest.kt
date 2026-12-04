package com.mogs.scanner.feature.camera.exif

import com.mogs.scanner.feature.camera.capture.PageThumbnails
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The JPEG header readers used to learn the *actual* capture geometry (spec 2.4). */
class JpegGeometryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun readsTheStoredSizeFromTheFrameHeader() {
        val file = temporaryFolder.newFile("page.jpg")
        file.writeBytes(TestJpeg.withOrientation(1, littleEndian = true))

        // TestJpeg writes a 4000x3000 SOF0; EXIF orientation is not applied here on purpose.
        assertEquals(com.mogs.scanner.feature.camera.coords.SizePx(4000, 3000), JpegDimensions.read(file))
    }

    @Test
    fun returnsNullForSomethingThatIsNotAJpeg() {
        val file = temporaryFolder.newFile("not-an-image.bin")
        file.writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05))

        assertNull(JpegDimensions.read(file))
        assertNull(JpegDimensions.read(File(temporaryFolder.root, "absent.jpg")))
    }

    @Test
    fun returnsNullForATruncatedJpeg() {
        val intact = TestJpeg.withOrientation(6, littleEndian = true)
        val file = temporaryFolder.newFile("truncated.jpg")
        file.writeBytes(intact.copyOfRange(0, 12))

        assertNull(JpegDimensions.read(file))
    }

    @Test
    fun thumbnailSubsamplingIsTheSmallestPowerOfTwoThatFits() {
        // 4000x3000 -> /16 = 250x187, the first sample that fits a 256 px long edge.
        assertEquals(16, PageThumbnails.sampleSizeFor(4000, 3000, 256))
        // 640x480 -> /4 = 160x120.
        assertEquals(4, PageThumbnails.sampleSizeFor(640, 480, 256))
        // Already small: no subsampling.
        assertEquals(1, PageThumbnails.sampleSizeFor(200, 150, 256))
        assertThrows(IllegalArgumentException::class.java) { PageThumbnails.sampleSizeFor(100, 100, 0) }
    }

    @Test
    fun orientationAndDimensionsComposeTheWayTheMapperAssumes() {
        // The stored 4000x3000 buffer with orientation 6 must present as 3000x4000 upright: this is
        // exactly the pair (SOF size, EXIF rotation) the CoordinateMapper is configured with in the
        // capture pipeline, and the instrumented test checks it against cv::imread.
        val stored = JpegDimensions.read(
            temporaryFolder.newFile("stored.jpg").also {
                it.writeBytes(TestJpeg.withOrientation(6, littleEndian = false))
            },
        )
        val orientation = ExifOrientation.ROTATE_90

        assertEquals(com.mogs.scanner.feature.camera.coords.SizePx(4000, 3000), stored)
        assertEquals(
            com.mogs.scanner.feature.camera.coords.SizePx(3000, 4000),
            orientation.normalizeSize(requireNotNull(stored).width, stored.height),
        )
    }
}
