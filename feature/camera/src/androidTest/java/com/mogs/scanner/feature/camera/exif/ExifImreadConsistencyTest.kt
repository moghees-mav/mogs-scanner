package com.mogs.scanner.feature.camera.exif

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mogs.scanner.core.imaging.diag.ImreadProbe
import com.mogs.scanner.feature.camera.coords.CoordinateMapper
import com.mogs.scanner.feature.camera.coords.FrameSpec
import com.mogs.scanner.feature.camera.coords.Point2
import com.mogs.scanner.feature.camera.coords.SizePx
import com.mogs.scanner.feature.camera.coords.ViewSpec
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T-05 AC: prove that `cv::imread`'s EXIF normalization agrees with `ExifOrientation` +
 * `CoordinateMapper`, for all eight orientation values.
 *
 * This is the load-bearing assumption of the capture pipeline (ADR 007 section 4.7): the stored
 * JPEG is never rewritten, so if `imread` and the mapper disagreed about orientation, every stored
 * contour would be wrong. A failure here is a stop condition, not something to adjust the
 * expectation for.
 *
 * The check has three parts per orientation:
 * 1. the dimensions `imread` returns equal `ExifOrientation.normalizeSize(stored)`;
 * 2. the red marker's cell in `imread`'s output equals the cell the mapper predicts for the same
 *    stored pixel — this is what distinguishes "rotated" from "same size by coincidence", and it is
 *    what pins the two transposing values (5 = 90 + mirror, 7 = 270 + mirror);
 * 3. the parsed orientation is the one that was written.
 */
@RunWith(AndroidJUnit4::class)
class ExifImreadConsistencyTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun imreadAgreesWithTheExifOrientationAndTheMapper() {
        val cacheDir = File(context.cacheDir, "t05-exif")
        for (orientation in 1..8) {
            val file = TestJpegs.markerJpeg(File(cacheDir, "marker_$orientation.jpg"), orientation)

            val parsed = ExifOrientation.fromJpeg(file)
            assertEquals("orientation tag in $file", orientation, parsed.value)

            val probe = ImreadProbe.nativeProbe(file.absolutePath)
            assertTrue("probe returned too few values", probe.size >= 3)
            val decodedWidth = probe[0]
            val decodedHeight = probe[1]

            val expected = parsed.normalizeSize(TestJpegs.STORED_WIDTH, TestJpegs.STORED_HEIGHT)
            assertEquals("cv::imread width for orientation $orientation", expected.width, decodedWidth)
            assertEquals("cv::imread height for orientation $orientation", expected.height, decodedHeight)

            // Which 3x3 cell of imread's output is red?
            val redCell = reddestCell(probe)
            // Which cell does the mapper say the stored marker centre ends up in?
            val predictedCell = predictedCellOfStoredMarker(parsed)

            assertEquals(
                "orientation $orientation: imread puts the stored top-left marker in cell " +
                    "$redCell but the mapper predicts $predictedCell",
                predictedCell,
                redCell,
            )
        }
    }

    @Test
    fun aPlainJpegKeepsItsDimensionsAndOrientation() {
        val file = TestJpegs.markerJpeg(File(context.cacheDir, "t05-exif/plain.jpg"), 1)

        val probe = ImreadProbe.nativeProbe(file.absolutePath)

        assertEquals(TestJpegs.STORED_WIDTH, probe[0])
        assertEquals(TestJpegs.STORED_HEIGHT, probe[1])
        assertEquals(ExifOrientation.NORMAL, ExifOrientation.fromJpeg(file))
        // Orientation 1: the marker stays in the top-left cell.
        assertEquals(0, reddestCell(probe))
    }

    /**
     * Cell index (row-major, 3x3) with the strongest "redness" `R - (G + B) / 2`.
     *
     * The probe returns B, G, R per cell after the three header values.
     */
    private fun reddestCell(probe: IntArray): Int {
        var best = 0
        var bestScore = Int.MIN_VALUE
        for (cell in 0 until 9) {
            val base = 3 + cell * 3
            val blue = probe[base]
            val green = probe[base + 1]
            val red = probe[base + 2]
            val score = red - (green + blue) / 2
            if (score > bestScore) {
                bestScore = score
                best = cell
            }
        }
        return best
    }

    /** Maps the stored marker centre through the mapper and returns its 3x3 cell in upright space. */
    private fun predictedCellOfStoredMarker(orientation: ExifOrientation): Int {
        // The full-res frame is described as the *stored* buffer plus the EXIF rotation, which is
        // exactly how the capture pipeline configures it (ADR 007 section 3).
        val mapper = CoordinateMapper(
            analysis = FrameSpec(SizePx(TestJpegs.STORED_WIDTH, TestJpegs.STORED_HEIGHT)),
            fullRes = FrameSpec(
                bufferSize = SizePx(TestJpegs.STORED_WIDTH, TestJpegs.STORED_HEIGHT),
                rotationDegrees = orientation.rotationDegreesClockwise,
                mirrored = orientation.isMirrored,
            ),
            view = ViewSpec(100, 100),
        )
        val normalized = mapper.fullResToNormalized(
            Point2(TestJpegs.MARKER_CENTER_X, TestJpegs.MARKER_CENTER_Y),
        )
        val column = (normalized.x * CELLS).toInt().coerceIn(0, CELLS - 1)
        val row = (normalized.y * CELLS).toInt().coerceIn(0, CELLS - 1)
        return row * CELLS + column
    }

    private companion object {
        const val CELLS = 3
    }
}
